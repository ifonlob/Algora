#!/usr/bin/env python3
"""Check resource accounting and idle cleanup with one disposable runner."""

import argparse
from pathlib import Path
import subprocess
import time

from eval_signatures import analyze


CASES = (
    {"language": "JAVA", "source": "class A { int add(int a,int b){return a+b;} int f(){return add(1,¦2);} }"},
    {"language": "C", "source": "#include <stdio.h>\nvoid f(){printf(\"%d,%d\", 1, ¦2);}"},
    {"language": "CPP", "source": "#include <vector>\nvoid f(){std::vector<int> v; v.push_back(¦2);}"},
)


def systemctl(*args):
    return subprocess.check_output(["systemctl", "--user", *args], text=True)


def worker_units():
    rows = systemctl("list-units", "--type=service", "--plain", "--no-legend", "retolab-editor-*.service")
    return [row.split()[0] for row in rows.splitlines() if row.strip()]


def process_identity(pid):
    try:
        # Field 22, after the parenthesized comm (which can contain spaces).
        return Path(f"/proc/{pid}/stat").read_text().rsplit(")", 1)[1].split()[19]
    except FileNotFoundError:
        return None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", required=True, type=int)
    args = parser.parse_args()
    assert not worker_units(), "Esperar la caducidad de workers previos y no usar otros editores."
    observed = set()

    def sample(case):
        response, status, _ = analyze(args.port, case)
        assert status == 200 and response["signatures"], (status, response)
        unit, = worker_units()
        group = systemctl("show", "-p", "ControlGroup", "--value", unit).strip()
        path = Path("/sys/fs/cgroup") / group.lstrip("/")
        read = lambda field: int((path / field).read_text())
        assert read("memory.max") <= 512 * 1024**2
        assert read("memory.swap.max") == 0
        assert read("pids.max") <= 32
        quota, period = map(int, (path / "cpu.max").read_text().split())
        assert quota <= period
        for pid in (path / "cgroup.procs").read_text().split():
            identity = process_identity(pid)
            if identity is not None:
                observed.add((pid, identity))
        return unit, read("memory.current"), read("memory.peak"), read("pids.current")

    for case in CASES:
        samples = []
        for _ in range(60):
            samples.append(sample(case))
            time.sleep(.15)
        units, current, peak, tasks = zip(*samples)
        assert len(set(units)) == 1, "El worker caliente se debe reutilizar"
        assert max(peak) <= 512 * 1024**2 and max(tasks) <= 32
        mib = lambda value: round(value / 1024**2, 1)
        print(f"{case['language']} 60 solicitudes, worker=1, "
              f"memoria inicial/final/pico={mib(current[0])}/{mib(current[-1])}/{mib(max(peak))} MiB, "
              f"tareas máx={max(tasks)}", flush=True)

    switched = [sample(case)[0] for _ in range(6) for case in CASES]
    assert len(set(switched)) == len(switched)
    print(f"{len(switched)} cambios de lenguaje, un solo worker por muestra", flush=True)
    time.sleep(12)
    orphaned = [pid for pid, identity in observed if process_identity(pid) == identity]
    remaining = worker_units()
    assert not remaining and not orphaned, (remaining, orphaned)
    print(f"Tras caducidad: unidades={len(remaining)}, huérfanos={len(orphaned)} "
          f"({len(observed)} identidades observadas)")


if __name__ == "__main__":
    main()
