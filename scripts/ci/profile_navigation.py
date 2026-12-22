#!/usr/bin/env python3
"""Profile cold launches and warm replies in the isolated editor worker cgroup."""

import argparse
import json
from pathlib import Path
import subprocess

from eval_navigation import analyze, span
from eval_signatures import percentile


def worker(root):
    groups = list(root.rglob("retolab-editor-*.service"))
    if len(groups) != 1:
        raise RuntimeError(f"Se esperaba un solo trabajador del entorno desechable: {groups}")
    return groups[0]


def resources(group):
    cpu = dict(line.split() for line in (group / "cpu.stat").read_text().splitlines())
    return {
        "cpu_ms": int(cpu["usage_usec"]) / 1000,
        "ram_mib": int((group / "memory.current").read_text()) / 2**20,
        "peak_mib": int((group / "memory.peak").read_text()) / 2**20,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, required=True)
    parser.add_argument("--rounds", default=8, type=int)
    parser.add_argument("--json", type=Path, required=True)
    args = parser.parse_args()
    user_group = subprocess.check_output(
        ["systemctl", "--user", "show", "-p", "ControlGroup", "--value"], text=True).strip()
    root = Path("/sys/fs/cgroup") / user_group.lstrip("/")
    cases = json.loads(Path(__file__).with_name("editor_navigation.json").read_bytes())
    records = []
    previous_group = None
    for repetition in range(args.rounds):
        for language, case, code, queries in cases:
            operation, token, index, targets = next(query for query in queries if query[0] == "definition")
            expected = sorted(span(code, *target) for target in targets)
            before = {"cpu_ms": 0}
            for phase in ("cold", "warm"):
                result, status, ms = analyze(args.port, language, code, operation, span(code, token, index)[0])
                actual = sorted((item["from"], item["to"]) for item in result)
                assert status == 200 and actual == expected, (language, case, status, actual)
                group = worker(root)
                assert (group == previous_group) == (phase == "warm"), (phase, group, previous_group)
                after = resources(group)
                records.append(dict(language=language, phase=phase, repetition=repetition, ms=ms,
                                    **{**after, "cpu_ms": after["cpu_ms"] - before["cpu_ms"]}))
                previous_group, before = group, after
    args.json.write_text(json.dumps(records, indent=2) + "\n")
    for language, *_ in cases:
        for phase in ("cold", "warm"):
            batch = [r for r in records if r["language"] == language and r["phase"] == phase]
            medians = ", ".join(f"{key}={percentile([r[key] for r in batch], .50)}" for key in
                                ("cpu_ms", "ram_mib", "peak_mib"))
            times = [r["ms"] for r in batch]
            print(f"{language} {phase} n={len(batch)} p50/p95/p99 ms="
                  f"{percentile(times, .50)}/{percentile(times, .95)}/{percentile(times, .99)}; {medians}")


if __name__ == "__main__":
    main()
