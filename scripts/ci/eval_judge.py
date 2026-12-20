#!/usr/bin/env python3
"""Exact oracle for judge-restriction findings.

Sources mark every expected finding token with «...» and the case lists the
rule+severity for those tokens in source order.  A case named limit-81 has
81 marked calls but expects the whole set to be discarded.
"""

import argparse
import hashlib
import json
from pathlib import Path
import re
import time
from urllib.error import HTTPError
from urllib.request import Request, urlopen

SPLITS = ("editor_judge", "editor_judge_regression", "editor_judge_holdout", "editor_judge_audit")
PROFILE = "aceptaelreto-public-v1"


def decode(marked):
    code = ""
    ranges = []
    start = None
    units = 0
    starts = []
    for part in re.split(r"([«»])", marked):
        if part == "«":
            start = units
        elif part == "»":
            ranges.append((start, units))
        else:
            code += part
            units += len(part.encode("utf-16-le")) // 2
    return code, ranges


def send(port, language, code):
    request = Request(f"http://127.0.0.1:{port}/api/v1/editor/analyze",
                      json.dumps(dict(language=language, operation="judge", code=code, offset=0)).encode(),
                      {"Content-Type": "application/json", "X-RetoLab": "1"})
    started = time.monotonic()
    try:
        with urlopen(request, timeout=25) as response:
            return json.load(response), 200, (time.monotonic() - started) * 1000
    except HTTPError as error:
        return [], error.code, (time.monotonic() - started) * 1000


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, required=True)
    parser.add_argument("--split", action="append", choices=SPLITS)
    parser.add_argument("--json", type=Path)
    parser.add_argument("--rounds", type=int, default=1)
    args = parser.parse_args()
    hashes, observations = {}, []
    for split in args.split or list(SPLITS):
        data = Path(__file__).with_name(split + ".json").read_bytes()
        hashes[split] = hashlib.sha256(data).hexdigest()
        for case in json.loads(data):
            code, ranges = decode(case["source"])
            expected = [] if case["id"] == "limit-81" else [
                {"from": start, "to": end, "rule": finding["rule"], "severity": finding["severity"],
                 "category": "incompatible" if finding["severity"] == "error" else "recommendation"}
                for (start, end), finding in zip(ranges, case["findings"])]
            for repetition in range(args.rounds):
                payload, status, ms = send(args.port, case["language"], code)
                actual = []
                shape_ok = status == 200 and isinstance(payload, list)
                if isinstance(payload, list):
                    for item in payload:
                        if not isinstance(item, dict):
                            shape_ok = False
                            continue
                        actual.append({key: item.get(key) for key in ("from", "to", "rule", "severity", "category")})
                        shape_ok &= (item.get("source") == "aceptaelreto" and item.get("profile") == PROFILE
                                     and isinstance(item.get("url"), str)
                                     and item["url"].startswith("https://aceptaelreto.com/")
                                     and isinstance(item.get("message"), str) and bool(item["message"]))
                actual = sorted(actual, key=lambda item: (item.get("from", 0), item.get("rule", "")))
                exact = shape_ok and actual == expected
                if not exact:
                    print(split, case["language"], case["id"], "HTTP", status,
                          "actual", actual, "!=", "expected", expected, flush=True)
                observations.append(dict(split=split, language=case["language"], case=case["id"],
                                         repetition=repetition, status=status, ms=ms, exact=exact,
                                         expected=expected, actual=actual))
    count = sum(row["exact"] for row in observations)
    # Per-finding precision/recall over all observations (limit-81 expects none).
    tp = fp = fn = 0
    for row in observations:
        got = {(x["from"], x["to"], x["rule"]) for x in row["actual"]}
        want = {(x["from"], x["to"], x["rule"]) for x in row["expected"]}
        tp += len(got & want); fp += len(got - want); fn += len(want - got)
    print(f"{count}/{len(observations)} exactos; TP={tp} FP={fp} FN={fn}; hashes: {hashes}")
    if args.json:
        args.json.write_text(json.dumps(dict(sha256=hashes, observations=observations), indent=2) + "\n")
    return int(count != len(observations))


if __name__ == "__main__":
    raise SystemExit(main())
