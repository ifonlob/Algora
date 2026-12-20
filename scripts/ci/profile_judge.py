#!/usr/bin/env python3
"""Profile judge-restriction checks and read worker cgroup resources."""

import argparse
import json
from pathlib import Path
import subprocess

from eval_judge import decode, send
from eval_signatures import percentile
from profile_navigation import resources, worker


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, required=True)
    parser.add_argument("--rounds", type=int, default=8)
    parser.add_argument("--json", type=Path, required=True)
    args = parser.parse_args()
    user_group = subprocess.check_output(
        ["systemctl", "--user", "show", "-p", "ControlGroup", "--value"], text=True).strip()
    root = Path("/sys/fs/cgroup") / user_group.lstrip("/")
    cases = {case["id"]: case for case in json.loads(
        Path(__file__).with_name("editor_judge.json").read_bytes())}
    selected = [("JAVA", cases["thread-sleep"]), ("C", cases["system"]), ("CPP", cases["cin-sync"])]
    records = []
    for language, case in selected:
        code, _ranges = decode(case["source"])
        for repetition in range(args.rounds + 1):
            phase = "cold" if repetition == 0 else "warm"
            try:
                group_before = worker(root)
                cpu_before = resources(group_before)["cpu_ms"]
            except Exception:
                group_before, cpu_before = None, 0
            payload, status, ms = send(args.port, language, code)
            assert status == 200 and isinstance(payload, list) and payload, (language, status, payload)
            group = worker(root)
            after = resources(group)
            cpu = after["cpu_ms"] - cpu_before if group == group_before else after["cpu_ms"]
            records.append(dict(language=language, phase=phase, repetition=repetition, ms=ms,
                                findings=len(payload), cpu_ms=max(0, cpu),
                                ram_mib=after["ram_mib"], peak_mib=after["peak_mib"]))
    args.json.write_text(json.dumps(records, indent=2) + "\n")
    for language, _case in selected:
        for phase in ("cold", "warm"):
            batch = [r for r in records if r["language"] == language and r["phase"] == phase]
            times = [r["ms"] for r in batch]
            print(f"{language} {phase} n={len(batch)} p50/p95/p99 ms="
                  f"{percentile(times, .50)}/{percentile(times, .95)}/{percentile(times, .99)}; "
                  f"cpu_ms={percentile([r['cpu_ms'] for r in batch], .50)} "
                  f"ram_mib={percentile([r['ram_mib'] for r in batch], .50)} "
                  f"peak_mib={percentile([r['peak_mib'] for r in batch], .50)}")


if __name__ == "__main__":
    main()
