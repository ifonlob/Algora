"""Replay the frozen #89–#101 observations on a dedicated, idle backend."""

import argparse
import json
from pathlib import Path
import subprocess
import sys


SUITES = (
    ("pr89-principal", "editor", 212, []),
    ("pr89-holdout", "editor", 30, ["--holdout-only"]),
    ("pr90-firmas", "signatures", 456, ["--rounds", "2"]),
    ("pr91-hover", "hover", 464, []),
    ("pr92-diagnosticos", "diagnostics", 504, []),
    ("pr94-correcciones", "quickfix", 124, []),
    ("pr95-auditoria", "quickfix", 44, ["--audit-only"]),
    ("navigation", "navigation", 102, []),
    ("corpus-refactor", "refactoring", 78, []),
    ("corpus-judge", "judge", 64, []),
)


def observations(report):
    return [{k: v for k, v in row.items() if k not in ("ms", "pms", "rms")}
            for row in report["observations"]]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, required=True)
    parser.add_argument("--reference", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    if not 20000 <= args.port <= 65535:
        parser.error("Use a dedicated high port for the disposable backend")
    args.output.mkdir()
    total = 0
    for name, script, count, flags in SUITES:
        dest = args.output / f"{name}.json"
        baseline = json.loads((args.reference / dest.name).read_bytes())
        with dest.with_suffix(".log").open("x") as log:
            subprocess.run([sys.executable, Path(__file__).with_name(f"eval_{script}.py"),
                            "--port", str(args.port), "--json", dest, *flags],
                           stdout=log, stderr=subprocess.STDOUT, check=True)
        candidate = json.loads(dest.read_bytes())
        if not baseline["sha256"] or baseline["sha256"] != candidate["sha256"]:
            raise ValueError(f"{name}: corpus hash mismatch")
        expected, actual = observations(baseline), observations(candidate)
        if len(actual) != count or expected != actual:
            index = next((i for i, pair in enumerate(zip(expected, actual)) if pair[0] != pair[1]),
                         min(len(expected), len(actual)))
            raise ValueError(f"{name}: {len(actual)} observations, mismatch at {index}")
        total += count
        print(f"{name}: hashes OK, {count} matched", flush=True)
    print(f"Matched: {total}")


if __name__ == "__main__":
    main()
