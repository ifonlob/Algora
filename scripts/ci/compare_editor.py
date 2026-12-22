"""Replay the frozen #89–#101 observations on a dedicated, idle backend."""

import argparse
import hashlib
import json
import re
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


VOLATILE_TOOLCHAIN = re.compile(r"/usr/lib/gcc/\S+")


def volatile_toolchain_replacement(match):
    # Solo se borran los segmentos de versión mayor y la posición línea:columna;
    # el triplet, los ../ y el nombre de la cabecera se conservan.
    token = re.sub(r"(/\d+)(?=/)", "/<ver>", match.group(0))
    return re.sub(r":\d+:\d+(?=:|$)", ":<línea>:<columna>", token)


def observations(report):
    return [{k: v for k, v in row.items() if k not in ("ms", "pms", "rms")}
            for row in report["observations"]]


def normalized_observations(report):
    # La nota «declared here» de clangd incluye ruta y línea de la cabecera
    # libstdc++ del GCC anfitrión (p. ej. .../c++/15/iostream:65:18 en #105,
    # .../c++/14/iostream:63:18 en Debian). Solo ese fragmento se normaliza;
    # el resto de la observación se compara byte a byte.
    rows = []
    for row in observations(report):
        text = json.dumps(row, sort_keys=True, ensure_ascii=False)
        rows.append(json.loads(VOLATILE_TOOLCHAIN.sub(volatile_toolchain_replacement, text)))
    return rows


def fingerprint(report):
    normalized = {"sha256": report["sha256"], "observations": normalized_observations(report)}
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
    total = gains = 0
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
            print(f"{name}: {count}/{count} identical to #105", flush=True)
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
    print(f"Identical: {total}; rank gains: {gains}; compared: {total + gains}")
    if failures:
        raise SystemExit("Failed suites: " + ", ".join(failures))


if __name__ == "__main__":
    main()
