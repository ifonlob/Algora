#!/usr/bin/env python3
"""Verify diagnostics, compare real compilers and sample the isolated worker."""

import argparse
from collections import defaultdict
import hashlib
import itertools
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time
import urllib.error
import urllib.request

from check_signature_worker import process_identity, systemctl, worker_units
from eval_signatures import LANGUAGES, percentile


def utf16(text):
    return len(text.encode("utf-16-le")) // 2


def analyze(port, language, code):
    data = json.dumps(dict(language=language, operation="diagnostics", code=code, offset=0)).encode()
    request = urllib.request.Request(f"http://127.0.0.1:{port}/api/v1/editor/analyze", data,
                                     {"Content-Type": "application/json", "X-RetoLab": "1"})
    started = time.monotonic()
    try:
        with urllib.request.urlopen(request, timeout=9) as response:
            result, status = json.load(response), response.status
    except urllib.error.HTTPError as error:
        result, status = [], error.code
    return result, status, (time.monotonic() - started) * 1000


def expected_span(code, entry):
    at = entry.get("at")
    if at == "eof":
        return (utf16(code),) * 2
    matches = list(re.finditer(re.escape(entry["text"]), code))
    match = matches[-1 if entry.get("last") else entry.get("occurrence", 1) - 1]
    start, stop = match.span()
    if at == "final":
        start = stop - 1
    if at == "before":
        stop = start
    if at == "after":
        start = stop
    return utf16(code[:start]), utf16(code[:stop])


def span(entry):
    return entry["from"], entry["to"]


def quality(language, code, expected, result):
    encoded = code.encode("utf-16-le")
    remaining = list(result)
    for row in result:
        assert row["source"] == ("javac" if language == "JAVA" else "clangd")
        for item in [row, *row.get("related", [])]:
            if "from" in item:
                start, stop = span(item)
                assert 0 <= start <= stop <= len(encoded) // 2
                encoded[:start * 2].decode("utf-16-le")
                encoded[:stop * 2].decode("utf-16-le")
    matches = correct_levels = correct_ranges = context = notes = 0
    for label in expected:
        target = expected_span(code, label)
        candidates = [row for row in remaining if row["code"] == label["code"]]
        if not candidates:
            continue
        chosen = next((row for row in candidates if span(row) == target), candidates[0])
        remaining.remove(chosen)
        matches += 1
        correct_levels += chosen["severity"] == label.get("severity", "error")
        correct_ranges += span(chosen) == target
        context += chosen.get("context") == label.get("context")
        positions = [span(note) for note in chosen.get("related", []) if "from" in note]
        notes += positions == [expected_span(code, note) for note in label.get("related", [])]
        assert label.get("message", "") in chosen["message"], (label, chosen)
    return dict(expected=len(expected), obtained=len(result), matches=matches, severity=correct_levels,
                ranges=correct_ranges, context=context, related=notes, false_positive=len(remaining))


def compiler_oracle(cases):
    javac = Path(os.environ.get("RETOLAB_SANDBOX_JDK", "/usr/lib/jvm/java-17-openjdk-amd64")) / "bin/javac"
    commands = {
        "JAVA": [str(javac), "--release", "7", "-proc:none", "-Xlint:unchecked,deprecation,-options",
                 "-XDrawDiagnostics", "-classpath", ".", "-sourcepath", ".", "-d", "."],
        "C": ["gcc", "-std=c17", "-O2", "-fsyntax-only", "-fdiagnostics-format=json"],
        "CPP": ["g++", "-std=c++11", "-O2", "-fsyntax-only", "-fdiagnostics-format=json"],
    }
    extensions = {"JAVA": "java", "C": "c", "CPP": "cpp"}
    observations = []
    for language, case_id, code, expected in cases:
        # The inputs are versioned fixtures; no compiler output is executed.
        with tempfile.TemporaryDirectory(prefix="algora-compiler-") as directory:
            file = Path(directory) / f"solution.{extensions[language]}"
            file.write_text(code, encoding="utf-8")
            run = subprocess.run([*commands[language], file.name], cwd=directory, text=True, capture_output=True,
                                 timeout=15, env={**os.environ, "LC_ALL": "C.UTF-8"})
        if language == "JAVA":
            codes = re.findall(r"compiler\.(?:err|warn)\.[\w.]+", run.stderr)
            warnings = sum(code.startswith("compiler.warn.") for code in codes)
        else:
            entries = json.loads(run.stderr)
            codes = [item.get("option", item["kind"]) for item in entries]
            warnings = sum(item["kind"] == "warning" for item in entries)
        record = {"language": language, "case": case_id, "compiler_error": run.returncode != 0,
                  "compiler_warnings": warnings, "compiler_codes": codes,
                  "editor_error": any(item.get("severity", "error") == "error" for item in expected),
                  "editor_warnings": sum(item.get("severity") == "warning" for item in expected)}
        observations.append(record)
        if record["compiler_error"] != record["editor_error"] or warnings != record["editor_warnings"]:
            print(f"DIFERENCIA motor/compilador: {record}")
    return observations


def resources(port):
    fixtures = {"JAVA": "class A { int f(){return nope;} }",
                "C": "#include <stdio.h>\nint f(){return printf();}",
                "CPP": "#include <vector>\nint f(){std::vector<int> v; return v.nope();}"}
    assert not worker_units(), "Esperar la caducidad de workers previos y no usar otros editores."
    processes = set()

    def sample(language):
        result, status, _ = analyze(port, language, fixtures[language])
        assert status == 200 and result, (language, status, result)
        unit, = worker_units()
        group = systemctl("show", "-p", "ControlGroup", "--value", unit).strip()
        path = Path("/sys/fs/cgroup") / group.lstrip("/")
        read = lambda field: int((path / field).read_text())
        assert read("memory.max") <= 512 * 1024**2 and read("memory.swap.max") == 0
        assert read("pids.max") <= 32
        quota, period = map(int, (path / "cpu.max").read_text().split())
        assert quota <= period
        for pid in (path / "cgroup.procs").read_text().split():
            identity = process_identity(pid)
            if identity is not None:
                processes.add((pid, identity))
        return unit, read("memory.current"), read("memory.peak"), read("pids.current")

    for language in LANGUAGES:
        samples = []
        for _ in range(60):
            samples.append(sample(language))
            time.sleep(.15)
        units, memory, peak, tasks = zip(*samples)
        assert len(set(units)) == 1 and max(peak) <= 512 * 1024**2 and max(tasks) <= 32
        print(f"{language}: 60 consultas, worker=1, memoria inicial/final/pico="
              f"{memory[0]/1024**2:.1f}/{memory[-1]/1024**2:.1f}/{max(peak)/1024**2:.1f} MiB; "
              f"tareas máx={max(tasks)}", flush=True)
    switches = [sample(language)[0] for _ in range(6) for language in LANGUAGES]
    assert len(set(switches)) == len(switches)
    print(f"{len(switches)} cambios de perfil, un único worker por muestra.", flush=True)
    time.sleep(12)
    orphaned = [pid for pid, identity in processes if process_identity(pid) == identity]
    units = worker_units()
    assert not units and not orphaned, (units, orphaned)
    print(f"Tras caducidad: unidades={len(units)}, huérfanos={len(orphaned)} ({len(processes)} identidades observadas)")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, required=True)
    parser.add_argument("--rounds", default=2, type=int)
    parser.add_argument("--warm-repeats", default=3, type=int)
    parser.add_argument("--json", type=Path)
    parser.add_argument("--compilers", action="store_true")
    parser.add_argument("--resources", action="store_true")
    args = parser.parse_args()
    if args.resources:
        resources(args.port)
        return False
    if min(args.rounds, args.warm_repeats) < 1:
        parser.error("Se necesita al menos una ronda y una repetición caliente.")
    records, hashes, compiler_cases = [], {}, []
    previous_language = None
    for split in ("editor_diagnostics", "editor_diagnostics_holdout"):
        data = Path(__file__).with_name(split + ".json").read_bytes()
        hashes[split] = hashlib.sha256(data).hexdigest()
        print(f"{split} sha256={hashes[split]}", flush=True)
        rows = json.loads(data)
        compiler_cases.extend(rows)
        groups = {language: [case for case in rows if case[0] == language] for language in LANGUAGES}
        cases = [case for group in itertools.zip_longest(*groups.values()) for case in group if case is not None]
        for iteration in range(args.rounds):
            for language, case_id, code, expected in cases:
                if previous_language in (None, language):
                    other = next(lang for lang in LANGUAGES if lang != language)
                    _, status, _ = analyze(args.port, other, groups[other][0][2])
                    assert status == 200, (other, status)
                previous_language = language
                for repetition in range(args.warm_repeats + 1):
                    result, status, ms = analyze(args.port, language, code)
                    records.append({
                        "split": split, "language": language, "case": case_id, "round": iteration,
                        "repetition": repetition, "phase": "hot" if repetition else "cold",
                        "status": status, "ms": round(ms, 2), "result": result,
                        "quality": quality(language, code, expected, result),
                    })
    scores = defaultdict(list)
    times = defaultdict(list)
    failed = False
    for row in records:
        stats = row["quality"]
        times[row["language"], row["phase"]].append(row["ms"])
        if row["round"] == 0 and row["repetition"] == 1:
            scores[row["split"], row["language"]].append(stats)
        exact = all(stats[key] == stats["expected"] for key in ("matches", "severity", "ranges", "context", "related"))
        if row["status"] != 200 or not exact or stats["false_positive"]:
            failed = True
            print(f"FALLO {row['split']} {row['language']} {row['case']} HTTP {row['status']}: {stats} {row['result']}")
    for (split, language), values in scores.items():
        total = {field: sum(item[field] for item in values) for field in values[0]}
        valid = [item for item in values if not item["expected"]]
        print(f"{split} {language}: precisión={total['matches']}/{total['obtained']}, "
              f"recall={total['matches']}/{total['expected']}, severidad={total['severity']}/{total['expected']}, "
              f"rangos={total['ranges']}/{total['expected']}, contexto={total['context']}/{total['expected']}, "
              f"relacionados={total['related']}/{total['expected']}, "
              f"válidos sin avisos={sum(not item['obtained'] for item in valid)}/{len(valid)}, "
              f"falsos positivos={total['false_positive']}")
    for (language, phase), ms in times.items():
        distribution = "/".join(str(percentile(ms, p)) for p in (.50, .95, .99))
        print(f"{language} {phase} n={len(ms)} ms p50/p95/p99={distribution}")
    compilers = compiler_oracle(compiler_cases) if args.compilers else []
    if compilers:
        print(f"Contraste de aceptación sintáctica: "
              f"{sum(row['compiler_error'] == row['editor_error'] for row in compilers)}/{len(compilers)}")
    if args.json:
        args.json.write_text(json.dumps({"sha256": hashes, "observations": records, "compilers": compilers},
                                       indent=2, ensure_ascii=False) + "\n")
    return failed


if __name__ == "__main__":
    raise SystemExit(main())
