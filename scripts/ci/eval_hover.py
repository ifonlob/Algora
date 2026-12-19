#!/usr/bin/env python3
"""Reproduce the hover corpus and benchmark the isolated analysis endpoint."""

import argparse
from collections import defaultdict
import hashlib
import itertools
import json
from pathlib import Path
import time
import urllib.error
import urllib.request

from eval_signatures import LANGUAGES, percentile


def utf16(text):
    return len(text.encode("utf-16-le")) // 2


def analyze(port, language, marked):
    pre, post = marked.split("¦")
    data = json.dumps(dict(language=language, operation="hover", code=pre + post, offset=utf16(pre))).encode()
    request = urllib.request.Request(f"http://127.0.0.1:{port}/api/v1/editor/analyze", data,
                                     {"Content-Type": "application/json", "X-RetoLab": "1"})
    started = time.monotonic()
    try:
        with urllib.request.urlopen(request, timeout=9) as response:
            result, status = json.load(response), response.status
    except urllib.error.HTTPError as error:
        result, status = [], error.code
    return result, status, (time.monotonic() - started) * 1000


def quality(language, marked, expected, result):
    if expected is None:
        return {"negative": not result}
    symbol = result[0] if len(result) == 1 else {}
    pre, post = marked.split("¦")
    name = expected["name"]
    start = (pre + post).rfind(name, max(0, len(pre) - len(name) + 1), len(pre) + len(name))
    assert 0 <= start <= len(pre) < start + len(name), (name, marked)
    declared = symbol.get("declaration", "")
    scores = {
        "symbol": (symbol.get("name") == name and symbol.get("kind") == expected["kind"]
                   and symbol.get("engine") == ("javac" if language == "JAVA" else "clangd")),
        "range": (symbol.get("from"), symbol.get("to")) == (utf16(pre[:start]), utf16((pre + post)[:start + len(name)])),
        "declaration": (declared == expected["decl"] if "decl" in expected
                        else declared.startswith(expected["declPrefix"])),
    }
    for key in ("type", "returnType", "value", "scope", "origin"):
        if key in expected:
            scores[key] = symbol.get(key) == expected[key]
    if "doc" in expected:
        scores["documentation"] = expected["doc"] in symbol.get("documentation", "")
    if expected.get("incomplete"):
        scores["incomplete"] = all(scores.values())
    return scores


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, required=True)
    parser.add_argument("--rounds", default=2, type=int)
    parser.add_argument("--warm-repeats", default=3, type=int)
    parser.add_argument("--json", type=Path)
    args = parser.parse_args()
    if min(args.rounds, args.warm_repeats) < 1:
        parser.error("Se necesita al menos una ronda y una repetición caliente.")
    records, hashes = [], {}
    previous_language = None
    for split in ("editor_hover", "editor_hover_holdout"):
        data = Path(__file__).with_name(split + ".json").read_bytes()
        hashes[split] = hashlib.sha256(data).hexdigest()
        print(f"{split} sha256={hashes[split]}", flush=True)
        groups = {language: [case for case in json.loads(data) if case[0] == language] for language in LANGUAGES}
        cases = [case for group in itertools.zip_longest(*groups.values()) for case in group if case is not None]
        for iteration in range(args.rounds):
            for language, case_id, marked, expected in cases:
                if previous_language in (None, language):
                    other = next(lang for lang in LANGUAGES if lang != language)
                    prep, status, _ = analyze(args.port, other, groups[other][0][2])
                    assert prep and status == 200, (other, status, prep)
                previous_language = language
                for repetition in range(args.warm_repeats + 1):
                    result, status, ms = analyze(args.port, language, marked)
                    records.append({
                        "split": split, "language": language, "case": case_id, "round": iteration,
                        "repetition": repetition, "phase": "hot" if repetition else "cold",
                        "status": status, "ms": round(ms, 2), "result": result,
                        "quality": quality(language, marked, expected, result),
                    })
    scores = defaultdict(lambda: defaultdict(list))
    times = defaultdict(list)
    failed = False
    for row in records:
        split, language, phase = row["split"], row["language"], row["phase"]
        times[language, phase].append(row["ms"])
        if row["round"] == 0 and row["repetition"] == 1:
            for metric, correct in row["quality"].items():
                scores[split, language][metric].append(correct)
        if row["status"] != 200 or not all(row["quality"].values()):
            failed = True
            print(f"FALLO {split} {language} {row['case']} HTTP {row['status']}: {row['quality']} {row['result']}")
    for (split, language), metrics in scores.items():
        counts = " ".join(f"{key}={sum(values)}/{len(values)}" for key, values in metrics.items())
        print(f"{split} {language}: {counts}; falsos positivos={metrics['negative'].count(False)}")
    for (language, phase), ms in times.items():
        distribution = "/".join(str(percentile(ms, p)) for p in (.50, .95, .99))
        print(f"{language} {phase} n={len(ms)} ms p50/p95/p99={distribution}")
    if args.json:
        args.json.write_text(json.dumps({"sha256": hashes, "observations": records}, indent=2) + "\n")
    return failed


if __name__ == "__main__":
    raise SystemExit(main())
