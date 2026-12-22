#!/usr/bin/env python3
"""Measure signature quality and isolated worker latency on a disposable instance."""

import argparse
from collections import defaultdict
import hashlib
import json
import math
from pathlib import Path
import re
import time
import urllib.error
import urllib.request


LANGUAGES = ("JAVA", "C", "CPP")


def analyze(port, case):
    pre, post = case["source"].split("¦")
    data = json.dumps(dict(language=case["language"], operation="signature", code=pre + post,
                           offset=len(pre.encode("utf-16-le")) // 2)).encode()
    request = urllib.request.Request(f"http://127.0.0.1:{port}/api/v1/editor/analyze", data,
                                     {"Content-Type": "application/json", "X-RetoLab": "1"})
    started = time.monotonic()
    try:
        with urllib.request.urlopen(request, timeout=9) as response:
            result = json.load(response)
            status = response.status
    except urllib.error.HTTPError as error:
        status, result = error.code, {"signatures": []}
    elapsed = (time.monotonic() - started) * 1000
    return result, status, elapsed


def validate(result):
    entries = result["signatures"]
    if not entries:
        assert result.get("activeSignature") is None
        assert result.get("activeParameter") is None
        return
    assert 0 <= result["activeSignature"] < len(entries)
    for signature in entries:
        label = signature["label"].encode("utf-16-le")
        previous = 0
        for parameter in signature["parameters"]:
            start, end = parameter["from"], parameter["to"]
            assert previous <= start < end <= len(label) // 2
            text = label[2 * start:2 * end].decode("utf-16-le")
            if "type" in parameter and "name" in parameter:
                assert text == f"{parameter['type']} {parameter['name']}"
            previous = end
        active = signature.get("activeParameter")
        assert active is None or 0 <= active < len(signature["parameters"])
    assert result.get("activeParameter") == entries[result["activeSignature"]].get("activeParameter")


def quality(case, result):
    validate(result)
    labels = [entry["label"] for entry in result["signatures"]]
    required = case.get("required", [])
    if "expect" not in case:
        return {"negative": not labels, "incorrect": labels}
    allowed = [case["expect"], *case.get("other", []), *required]
    selected = result.get("activeSignature")
    exact = selected is not None and bool(re.fullmatch(case["expect"], labels[selected]))
    return {
        "exact": exact,
        "active": exact and result.get("activeParameter") in case["active"],
        "recovered": sum(any(re.fullmatch(pattern, label) for label in labels) for pattern in required),
        "required": len(required),
        "incorrect": [label for label in labels if not any(re.fullmatch(pattern, label) for pattern in allowed)],
        "incomplete": case.get("incomplete", False),
        "documentation": ("documentation" not in case or exact and
                          case["documentation"] in result["signatures"][selected].get("documentation", "")),
    }


def percentile(values, proportion):
    return round(sorted(values)[math.ceil(len(values) * proportion) - 1], 1)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", required=True, type=int)
    parser.add_argument("--json", type=Path, help="Guardar métricas y observaciones sin código fuente.")
    parser.add_argument("--rounds", default=1, type=int)
    parser.add_argument("--warm-repeats", default=3, type=int)
    args = parser.parse_args()
    if min(args.rounds, args.warm_repeats) < 1:
        parser.error("Se necesita al menos una ronda y una repetición caliente.")
    observations, hashes = [], {}
    data = Path(__file__).with_name("editor_signatures.json").read_bytes()
    initial = next(case for case in json.loads(data) if case["language"] == LANGUAGES[-1])
    _, status, _ = analyze(args.port, initial)
    if status != 200:
        raise SystemExit(f"No se pudo preparar el cambio inicial de motor: HTTP {status}")
    previous_language = initial["language"]
    for split in ("editor_signatures", "editor_signatures_holdout"):
        data = Path(__file__).with_name(split + ".json").read_bytes()
        hashes[split] = hashlib.sha256(data).hexdigest()
        print(f"{split} sha256={hashes[split]}", flush=True)
        cases = json.loads(data)
        per_language = {language: [case for case in cases if case["language"] == language]
                        for language in LANGUAGES}
        assert len({len(group) for group in per_language.values()}) == 1, "Alternar los tres motores"
        ordered = [case for group in zip(*per_language.values(), strict=True) for case in group]
        for iteration in range(args.rounds):
            for case in ordered:
                language = case["language"]
                assert previous_language != language
                previous_language = language
                for repetition in range(args.warm_repeats + 1):
                    result, status, ms = analyze(args.port, case)
                    observations.append({
                        "split": split, "language": language, "id": case["id"], "iteration": iteration,
                        "phase": "hot" if repetition else "cold", "repetition": repetition,
                        "status": status, "ms": round(ms, 2), "result": result,
                        "quality": quality(case, result),
                    })
    scores = defaultdict(list)
    timings = defaultdict(list)
    failures = 0
    for row in observations:
        q = row["quality"]
        timings[row["language"], row["phase"]].append(row["ms"])
        if row["iteration"] == 0 and row["repetition"] == 1:
            scores[row["split"], row["language"]].append(q)
        if (row["status"] != 200 or q.get("negative") is False or q.get("active") is False
                or q.get("documentation") is False or q.get("recovered") != q.get("required") or q["incorrect"]):
            failures += 1
            print(f"FALLO {row['split']} {row['language']} {row['id']} "
                  f"{row['phase']} HTTP={row['status']}: {row['result']}")
    for (split, language), values in scores.items():
        positives = [q for q in values if "exact" in q]
        negatives = [q for q in values if "negative" in q]
        incomplete = [q for q in positives if q["incomplete"]]
        print(f"{split} {language}: firma={sum(q['exact'] for q in positives)}/{len(positives)}, "
              f"parámetro={sum(q['active'] for q in positives)}/{len(positives)}, "
              f"sobrecargas={sum(q['recovered'] for q in positives)}/{sum(q['required'] for q in positives)}, "
              f"negativas={sum(q['negative'] for q in negatives)}/{len(negatives)}, "
              f"incompletas={sum(q['active'] for q in incomplete)}/{len(incomplete)}, "
              f"incorrectas={sum(len(q['incorrect']) for q in values)}")
    for (language, phase), ms in timings.items():
        print(f"{language} {phase} n={len(ms)} ms "
              f"p50/p95/p99={'/'.join(str(percentile(ms, p)) for p in (.50, .95, .99))}")
    if args.json:
        args.json.write_text(json.dumps({"sha256": hashes, "observations": observations}, indent=2) + "\n")
    return bool(failures)


if __name__ == "__main__":
    raise SystemExit(main())
