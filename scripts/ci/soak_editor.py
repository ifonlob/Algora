"""Cross three worker rotations in a private runner, then check idle retirement."""

from contextlib import closing
from pathlib import Path
import time

from verify_debug import Fixture, eventually


def resources(proc):
    status = dict(line.split(":", 1) for line in (proc / "status").read_text().splitlines())
    return dict(rss_kib=int(status["VmRSS"].split()[0]), threads=int(status["Threads"]),
                fds=len(list((proc / "fd").iterdir())))


def children(proc):
    result = set()
    for path in (proc / "task").glob("*/children"):
        try:
            result.update(path.read_text().split())
        except ProcessLookupError:
            continue
        except FileNotFoundError:
            continue
    return result


def main():
    with closing(Fixture()) as fixture:
        fixture.start()
        proc = Path("/proc") / str(fixture.process.pid)
        eventually(lambda: not children(proc))
        before = resources(proc)
        start = time.monotonic()
        requests = 0
        workers = set()
        peak = before.copy()
        while time.monotonic() - start < 190:
            name = f"field{requests}"
            code = "class Example {" + " " * (requests % 31) + f"int {name}; int get(){{return {name};}}}}"
            body = dict(language="JAVA", operation="definition", code=code, offset=code.rindex(name))
            status, result = fixture.http("/editor/analyze", body)
            assert status == 200 and [(r["from"], r["to"]) for r in result] == [
                (code.index(name), code.index(name) + len(name))], (requests, status, result)
            requests += 1
            if requests % 20 == 1:
                running = children(proc)
                assert len(running) == 1, running
                workers.update(running)
                for key, value in resources(proc).items():
                    peak[key] = max(peak[key], value)
            time.sleep(.075)
        idle = time.monotonic()
        eventually(lambda: not children(proc) and resources(proc)["threads"] <= before["threads"]
                   and resources(proc)["fds"] <= before["fds"], 15)
        print(f"requests={requests} workers={len(workers)} idle_s={time.monotonic()-idle:.2f}",
              "before", before, "peak", peak, "after", resources(proc))
        assert len(workers) >= 4


if __name__ == "__main__":
    main()
