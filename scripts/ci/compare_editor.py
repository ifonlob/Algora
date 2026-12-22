"""Replay the frozen #89–#101 observations on a dedicated, idle backend."""

import argparse
import hashlib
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


COUT_CASES = {56: "cout-namespace", 57: "cout-namespace", 78: "crlf-cout", 79: "crlf-cout"}
COUT_MESSAGE = (
    "Use of undeclared identifier 'cout'; did you mean 'std::cout'? (fix available)\n\n"
    "/usr/lib/gcc/x86_64-linux-gnu/{0}/../../../../include/c++/{0}/iostream:{1}:18:\n"
    "note: 'std::cout' declared here"
)


def canonical_row(index, row):
    if (index not in COUT_CASES or row.get("case") != COUT_CASES[index]
            or row.get("split") != "editor_quickfix" or row.get("language") != "CPP"
            or len(row.get("actions") or []) != 1):
        return row
    action = row["actions"][0]
    diagnostic = action.get("diagnostic") or {}
    if diagnostic.get("message") != COUT_MESSAGE.format(14, 63):
        return row
    # Keep every other field intact; the fingerprint must match strict #105.
    fixed = {**diagnostic, "message": COUT_MESSAGE.format(15, 65)}
    return {**row, "actions": [{**action, "diagnostic": fixed}]}


def observations(report):
    return [{k: v for k, v in row.items() if k not in ("ms", "pms", "rms")}
            for row in report["observations"]]


def normalized_observations(report):
    return [canonical_row(i, row) for i, row in enumerate(observations(report))]


def fingerprint(report, *, strict=False):
    rows = observations(report) if strict else normalized_observations(report)
    normalized = {"sha256": report["sha256"], "observations": rows}
    return hashlib.sha256(json.dumps(normalized, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, required=True)
    baseline_source = parser.add_mutually_exclusive_group(required=True)
    baseline_source.add_argument("--reference", type=Path)
    baseline_source.add_argument("--fingerprints", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--allow-rank-gains", action="store_true",
                        help="Report strictly better ranks on the main completion set separately")
    parser.add_argument("--portable-guest", action="store_true", help="Dedicated Algora guest at port 18741")
    args = parser.parse_args()
    if not (20000 <= args.port <= 65535 or (args.port == 18741 and args.portable_guest)):
        parser.error("Use a dedicated high port for the disposable backend")
    if args.fingerprints and args.allow_rank_gains:
        parser.error("--allow-rank-gains requires the full JSON reference reports")
    fingerprints = json.loads(args.fingerprints.read_bytes()) if args.fingerprints else None
    args.output.mkdir()
    total = gains = normalized_count = 0
    failures = []
    for name, script, count, flags in SUITES:
        dest = args.output / f"{name}.json"
        with dest.with_suffix(".log").open("x") as log:
            result = subprocess.run([sys.executable, Path(__file__).with_name(f"eval_{script}.py"),
                                     "--port", str(args.port), "--json", dest, *flags],
                                    stdout=log, stderr=subprocess.STDOUT, check=fingerprints is None)
        if result.returncode or not dest.is_file():
            failures.append(name)
            print(f"{name}: evaluator exit={result.returncode}; see {dest.with_suffix('.log')}", flush=True)
            continue
        candidate = json.loads(dest.read_bytes())
        if fingerprints is not None:
            if len(observations(candidate)) != count or fingerprint(candidate) != fingerprints[name]:
                failures.append(name)
                print(f"{name}: frozen fingerprint mismatch ({fingerprint(candidate)}); see {dest}", flush=True)
                continue
            total += count
            changed = sum(a != b for a, b in zip(observations(candidate), normalized_observations(candidate)))
            normalized_count += changed
            print(f"{name}: {count - changed}/{count} identical to #105; normalized only: {changed}", flush=True)
            continue
        baseline = json.loads((args.reference / dest.name).read_bytes())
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
    print(f"Identical: {total - normalized_count}; normalized only: {normalized_count}; "
          f"rank gains: {gains}; compared: {total + gains}")
    if failures:
        raise SystemExit("Failed suites: " + ", ".join(failures))


if __name__ == "__main__":
    main()
