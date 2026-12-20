#!/usr/bin/env python3
"""Compare navigation ranges with independently labelled source spans."""

import argparse
from collections import Counter, defaultdict
import hashlib
import json
from pathlib import Path
import re
import time
from urllib.error import HTTPError
from urllib.request import Request, urlopen

from eval_signatures import percentile


def span(code, word, index):
    match = list(re.finditer(r"(?<!\w)" + re.escape(word) + r"(?!\w)", code))[index]
    return tuple(len(code[:position].encode("utf-16-le")) // 2 for position in match.span())


def analyze(port, language, code, operation, offset):
    request = Request(f"http://127.0.0.1:{port}/api/v1/editor/analyze",
                      json.dumps(dict(language=language, operation=operation, code=code, offset=offset)).encode(),
                      {"Content-Type": "application/json", "X-RetoLab": "1"})
    started = time.monotonic()
    try:
        with urlopen(request, timeout=20) as response:
            return json.load(response), 200, (time.monotonic() - started) * 1000
    except HTTPError as error:
        return [], error.code, (time.monotonic() - started) * 1000


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, required=True)
    parser.add_argument("--rounds", default=2, type=int)
    parser.add_argument("--json", type=Path)
    args = parser.parse_args()
    hashes, observations = {}, []
    timing = defaultdict(list)
    for split in ("editor_navigation", "editor_navigation_regression", "editor_navigation_holdout"):
        data = Path(__file__).with_name(split + ".json").read_bytes()
        hashes[split] = hashlib.sha256(data).hexdigest()
        for language, case, code, queries in json.loads(data):
            for operation, token, index, targets in queries:
                expected = sorted(span(code, *label) for label in targets)
                offset = span(code, token, index)[0] if token else 0
                for repetition in range(args.rounds):
                    items, status, ms = analyze(args.port, language, code, operation, offset)
                    actual = sorted((item["from"], item["to"]) for item in items)
                    extra = list((Counter(actual) - Counter(expected)).elements())
                    missing = list((Counter(expected) - Counter(actual)).elements())
                    exact = status == 200 and actual == expected
                    if not exact:
                        print(f"{split} {language} {case} {operation}: HTTP {status}, {actual} != {expected}", flush=True)
                    observations.append(dict(split=split, language=language, case=case, operation=operation,
                                             repetition=repetition, status=status, ms=ms, exact=exact,
                                             expected=expected, actual=actual, extra=extra, missing=missing))
                    timing[language, "first" if repetition == 0 else "repeat"].append(ms)
    for (language, phase), ms in sorted(timing.items()):
        print(language, phase, "p50/p95/p99 ms", *(percentile(ms, p) for p in (.50, .95, .99)))
    count = sum(row["exact"] for row in observations)
    for language in ("JAVA", "C", "CPP"):
        for operation in ("definition", "declaration", "typeDefinition", "references", "documentHighlight", "documentSymbol"):
            batch = [r for r in observations if r["language"] == language and r["operation"] == operation]
            print(f"{language} {operation}: {sum(r['exact'] for r in batch)}/{len(batch)} exactos; "
                  f"{sum(len(r['extra']) for r in batch)} incorrectos; {sum(len(r['missing']) for r in batch)} omitidos")
    print(f"{count}/{len(observations)} exact; hashes: {hashes}")
    if args.json:
        args.json.write_text(json.dumps(dict(sha256=hashes, observations=observations), indent=2) + "\n")
    return int(count != len(observations))


if __name__ == "__main__":
    raise SystemExit(main())
