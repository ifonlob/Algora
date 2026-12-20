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
    parser.add_argument("--allow-rank-gains", action="store_true",
                        help="Report strictly better ranks on the main completion set separately")
    args = parser.parse_args()
    if not 20000 <= args.port <= 65535:
        parser.error("Use a dedicated high port for the disposable backend")
    args.output.mkdir()
    total = gains = 0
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
        if len(actual) != count or len(expected) != count:
            raise ValueError(f"{name}: expected {count}, observed {len(expected)} and {len(actual)}")
        matched = 0
        for index, (old, new) in enumerate(zip(expected, actual)):
            if old == new:
                matched += 1
            elif (args.allow_rank_gains and name == "pr89-principal"
                  and 0 < new["rank"] < old["rank"] and old == {**new, "rank": old["rank"]}):
                print(f"{name}: {old['tag']} {old['rank']} -> {new['rank']}")
                gains += 1
            else:
                raise ValueError(f"{name}: mismatch at {index}")
        total += matched
        print(f"{name}: hashes OK, {matched}/{count} identical", flush=True)
    print(f"Identical: {total}; rank gains: {gains}; compared: {total + gains}")


if __name__ == "__main__":
    main()
