#!/usr/bin/env python3
"""Verify worker reuse, cgroup limits and idle cleanup using hover requests."""

import argparse
from pathlib import Path
import time

from check_signature_worker import process_identity, systemctl, worker_units
from eval_hover import analyze


CASES = (
    ("JAVA", "class A { int count; int f(){return co¦unt;} }"),
    ("C", "#include <stdio.h>\nvoid f(){pri¦ntf(\"hi\");}"),
    ("CPP", "#include <vector>\nvoid f(std::vector<int>& v){v.push_b¦ack(1);}"),
)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, required=True)
    args = parser.parse_args()
    assert not worker_units(), "Esperar la caducidad de workers previos y no usar otros editores."
    observed = set()

    def sample(language, code):
        result, status, _ = analyze(args.port, language, code)
        assert status == 200 and result, (language, status, result)
        unit, = worker_units()
        group = systemctl("show", "-p", "ControlGroup", "--value", unit).strip()
        path = Path("/sys/fs/cgroup") / group.lstrip("/")
        read = lambda field: int((path / field).read_text())
        assert read("memory.max") <= 512 * 1024**2 and read("memory.swap.max") == 0
        assert read("pids.max") <= 32
        quota, period = map(int, (path / "cpu.max").read_text().split())
        assert quota <= period
        for pid in (path / "cgroup.procs").read_text().split():
            identity = process_identity(pid)
            if identity is not None:
                observed.add((pid, identity))
        return unit, read("memory.current"), read("memory.peak"), read("pids.current")

    for language, code in CASES:
        samples = []
        for _ in range(60):
            samples.append(sample(language, code))
            time.sleep(.15)
        units, memory, peak, tasks = zip(*samples)
        assert len(set(units)) == 1 and max(peak) <= 512 * 1024**2 and max(tasks) <= 32
        print(f"{language}: 60 consultas, worker=1, memoria inicial/final/pico="
              f"{memory[0]/1024**2:.1f}/{memory[-1]/1024**2:.1f}/{max(peak)/1024**2:.1f} MiB; "
              f"tareas máx={max(tasks)}", flush=True)

    switches = [sample(*case)[0] for _ in range(6) for case in CASES]
    assert len(set(switches)) == len(switches)
    print(f"{len(switches)} cambios de perfil, un único worker por muestra.", flush=True)
    time.sleep(12)
    orphaned = [pid for pid, identity in observed if process_identity(pid) == identity]
    units = worker_units()
    assert not units and not orphaned, (units, orphaned)
    print(f"Tras caducidad: unidades={len(units)}, huérfanos={len(orphaned)} ({len(observed)} identidades observadas)")


if __name__ == "__main__":
    main()
