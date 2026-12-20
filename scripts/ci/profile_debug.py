"""HTTP round trips and cgroup costs using only a new disposable runner."""
import argparse
import math
import time

from verify_debug import Fixture


def summary(values):
    ordered = sorted(values)
    return "/".join(f"{ordered[math.ceil(p*len(values))-1]:.1f}" for p in (.5, .95, .99))


def profile(fixture, language, rounds, steps):
    prefix = ("public class solution { public static void main(String[] args) {" if language == "JAVA"
              else "int main() {")
    suffix = "}}" if language == "JAVA" else "return 0;\n}"
    code = prefix + "\n int i=0;\n while(i<1000){\n  i++;\n }\n" + suffix
    cold, times, cpu, memory = [], [], [], []
    for _ in range(rounds):
        start = time.monotonic()
        token, state = fixture.begin(dict(language=language, code=code))
        cold.append((time.monotonic() - start)*1000)
        try:
            group = fixture.group()
            for i in range(steps):
                start = time.monotonic()
                state = fixture.send(action="over", token=token, seq=state["seq"])
                while state["state"] == "RUNNING":
                    time.sleep(.005)
                    state = fixture.send(action="poll", token=token)
                times.append((time.monotonic() - start)*1000)
                assert state["state"] == "PAUSED" and state["frames"][0]["line"] in (3, 4), state
            cpu.append(int((group/"cpu.stat").read_text().split()[1])/1000)
            memory.append(int((group/"memory.peak").read_text())/1024**2)
        finally:
            fixture.send(action="stop", token=token)
    print(language, "p50/p95/p99", f"start_ms n={len(cold)} {summary(cold)}",
          f"step_ms n={len(times)} {summary(times)}",
          f"cpu_ms/session {summary(cpu)} memory_peak_MiB {summary(memory)}", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rounds", type=int, default=5)
    parser.add_argument("--steps", type=int, default=24)
    args = parser.parse_args()
    fixture = Fixture()
    try:
        fixture.start()
        for language in ("JAVA", "C", "CPP"):
            profile(fixture, language, args.rounds, args.steps)
    finally:
        fixture.close()
