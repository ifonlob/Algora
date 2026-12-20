"""Disposable private runner only. Never attaches to or stops a pre-existing server."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack
import json
import os
from pathlib import Path
import secrets
import select
import signal
import socket
import subprocess
import sys
import time
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen
import uuid

from eval_debug import launch, oracle, run, wait


def eventually(check, timeout=20):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        value = check()
        if value:
            return value
        time.sleep(.075)
    raise AssertionError(check)


class Fixture:
    def __init__(self):
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            self.port = sock.getsockname()[1]
        self.dir = Path(os.environ["XDG_RUNTIME_DIR"]) / "retolab-runner"
        self.pattern = f"job-{self.port}-*"
        assert not list(self.dir.glob(self.pattern))
        self.process = None

    def start(self):
        self.auth = secrets.token_hex(32)
        env = {k: os.environ[k] for k in ("PATH", "XDG_RUNTIME_DIR", "DBUS_SESSION_BUS_ADDRESS",
               "RETOLAB_CLANGD_HOME") if k in os.environ}
        self.process = subprocess.Popen([sys.executable, "runner/server.py"], env=dict(
            env, RETOLAB_RUNNER_PORT=str(self.port), RETOLAB_RUNNER_TOKEN=self.auth))

        def ready():
            assert self.process.poll() is None
            try:
                status, response = self.http("/debug", launch(dict(language="C", code="int main(){}")))
            except (URLError, TimeoutError, ConnectionError):
                return False
            if status == 429:
                return False  # There can be a gap between the three startup probes.
            assert status == 200, status
            self.send(action="stop", token=response["token"])
            assert not list(self.dir.glob(self.pattern))
            return True
        eventually(ready, 30)

    def http(self, path, body=None, auth=True):
        request = Request(f"http://127.0.0.1:{self.port}{path}",
                          None if body is None else json.dumps(body).encode(),
                          {"Content-Type": "application/json",
                           "Authorization": "Bearer " + (self.auth if auth else "invalid")})
        try:
            with urlopen(request, timeout=10) as response:
                return response.status, json.load(response)
        except HTTPError as error:
            return error.code, {}

    def send(self, **q):
        status, response = self.http("/debug", q)
        assert status == 200, (q["action"], status)
        return response

    def begin(self, case):
        def attempt():
            status, response = self.http("/debug", launch(case))
            if status == 429:
                return None
            assert status == 200, status
            return response
        result = eventually(attempt)
        token = result["token"]
        paused = wait(self.send, token, result)
        assert paused["state"] == "PAUSED", paused
        return token, paused

    def group(self):
        work, = self.dir.glob(self.pattern)
        identifier = work.name[len(self.pattern)-1:][:36]
        unit = f"retolab-job-{self.port}-{uuid.UUID(identifier)}.service"
        path = subprocess.check_output(["systemctl", "--user", "show", unit, "-p", "ControlGroup", "--value"],
                                       text=True, timeout=2).strip()
        assert path.startswith("/") and path.endswith(unit)
        return Path("/sys/fs/cgroup" + path)

    def removed(self, group):
        eventually(lambda: not group.exists() and not list(self.dir.glob(self.pattern)), 8)
        state = subprocess.run(["systemctl", "--user", "is-active", group.name],
                               text=True, capture_output=True, timeout=3)
        assert state.stdout.strip() in {"inactive", "unknown"}, state.stdout

    def kill(self):
        self.process.kill()
        self.process.wait(timeout=3)

    @staticmethod
    def java_progress(group):
        # RUNNING only confirms that continue was queued. Observe the target JVM
        # (not the JDI adapter) consuming user CPU in the unbounded loop.
        for pid in (group / "cgroup.procs").read_text().split():
            proc = Path("/proc") / pid
            if b"-agentlib:jdwp=" in (proc / "cmdline").read_bytes():
                def ticks():
                    return int((proc / "stat").read_text().rsplit(")", 1)[1].split()[11])
                start = ticks()
                hz = os.sysconf("SC_CLK_TCK")
                eventually(lambda: ticks() - start >= hz / 5, 4)
                print(f"Target JVM progressed: {ticks() - start}/{hz} user CPU ticks before SIGKILL")
                return
        raise AssertionError("Missing target JVM")

    def crash(self, group, phase):
        work, = self.dir.glob(self.pattern)
        assert (work / "stdin").is_file() and len(list(work.glob("solution.*"))) == 1
        assert work.stat().st_mode & 0o077 == 0
        with ExitStack() as stack:
            exited = select.poll()
            members = []
            roles = []
            for pid in (group / "cgroup.procs").read_text().split():
                try:
                    fd = os.pidfd_open(int(pid))
                except ProcessLookupError:
                    continue
                stack.callback(os.close, fd)
                exited.register(fd, select.POLLIN)
                members.append(fd)
                try:
                    role = Path(f"/proc/{pid}/comm").read_text().strip()
                except FileNotFoundError:
                    continue
                roles.append(role)
                if phase == "stalled" and role == "gdb":
                    signal.pidfd_send_signal(fd, signal.SIGSTOP)
                    eventually(lambda: "T" in Path(f"/proc/{pid}/status").read_text().split("State:")[1].split()[0], 1)
            assert members
            if phase == "starting":
                assert "javac" in roles, roles
            if phase == "stalled":
                assert "gdb" in roles, roles
            if phase == "descendants":
                assert roles.count("program") == 2, roles
            start = time.monotonic()
            self.kill()
            # Do not start a replacement or issue a stop: recovery must be autonomous.
            def retired():
                return (len(exited.poll(0)) == len(members) and not group.exists()
                        and not work.exists() and not list(self.dir.glob(self.pattern)))
            try:
                eventually(retired, 7)
            except AssertionError:
                raise AssertionError(f"{phase}: exited={len(exited.poll(0))}/{len(members)} "
                                     f"group={group.exists()} work={work.exists()}") from None
            state = subprocess.check_output(["systemctl", "--user", "show", group.name, "-p",
                                             "LoadState", "--value"], timeout=1, text=True).strip()
            elapsed = time.monotonic() - start
            assert state == "not-found" and self.process.returncode == -9 and elapsed <= 8, (state, elapsed)
            print(f"SIGKILL without restart {phase}: {len(members)}/{len(members)} pidfds exited, "
                  f"unit={state}, cgroup and inputs removed in {elapsed:.3f}s", flush=True)

    def close(self):
        if self.process and self.process.poll() is None:
            self.process.terminate()
            self.process.wait(timeout=12)


SAMPLE = "public class solution{public static void main(String[] args){int x=4;System.out.println(x);}}"
OPERATIONS = ("completion", "signature", "hover", "diagnostics", "codeaction", "definition", "references",
              "declaration", "documentHighlight", "typeDefinition", "documentSymbol", "prepareRename",
              "rename", "judge")


def semantic(fixture, language="JAVA"):
    code = SAMPLE if language == "JAVA" else "int main(){int x=4;return x-4;}"
    for operation in OPERATIONS:
        body = dict(language=language, operation=operation, code=code, offset=code.index("x="))
        if operation == "rename":
            body["name"] = "count"
        status, _ = fixture.http("/editor/analyze", body)
        assert status == 200, (operation, status)
    return len(OPERATIONS)


def compile_run(fixture):
    job = "/jobs/" + str(uuid.uuid4())
    assert fixture.http(job, dict(language="JAVA", code=SAMPLE, stdin=""))[0] == 202
    result = eventually(lambda: fixture.http(job)[1]["result"])
    assert result["outcome"] == "OK" and result["stdout"] == "4\n"


def concurrent(fixture, token, stopped):
    with ThreadPoolExecutor(max_workers=2) as pool:
        analysis = pool.submit(semantic, fixture)
        execution = pool.submit(compile_run, fixture)
        running = fixture.send(action="continue", token=token, seq=stopped["seq"])
        def pause():
            r = fixture.send(action="poll", token=token)
            if r["state"] != "RUNNING":
                return None
            status, result = fixture.http("/debug", dict(action="pause", token=token, seq=running["seq"]))
            return result if status == 200 else None
        result = wait(fixture.send, token, eventually(pause, 3))
        assert result["reason"] == "pause" and result["frames"][0]["line"] == 3, result
        execution.result()
        print("Pause C: line 3; concurrent compilation and execution OK; semantic", analysis.result(), "/14")


def java_starts(fixture):
    case = next(c for c in oracle("regression") if c["id"] == "exception")
    peaks = []
    starts = 0

    def observe(**q):
        nonlocal starts
        state = fixture.send(**q)
        if state.get("reason") == "entry":
            starts += 1
            group = fixture.group()
            events = dict(line.split() for line in (group / "pids.events").read_text().splitlines())
            assert events["max"] == "0", events
            counter = group / "pids.peak"
            if counter.exists():
                peaks.append(int(counter.read_text()))
        return state

    for _ in range(12):
        run(case, observe)
    assert starts == 12, starts
    print("JDI: 12/12 exception traces, no rejected tasks; peak at entry:", max(peaks, default="n/a"))


def check(fixture):
    java_starts(fixture)
    for language in ("JAVA", "C", "CPP"):
        java = language == "JAVA"
        code = (("public class solution { static " if java else "") +
                "int f(int x){\n x++;\n return x;\n}\n" +
                ("public static void main(String[] args){" if java else "int main(){") +
                "\n int y=f(5);\n y++;\n" + ("}}" if java else " return 0;\n}"))
        run(dict(language=language, code=code, breakpoints={"2": "x == 8"},
                 steps=[["over", 7, {"y": "6"}, ["main"], "step"]]), fixture.send)
        print(language, "Step Over did not enter guarded callee")
    spin = next(c for c in oracle("adversarial") if c["id"] == "spin")
    token, paused = fixture.begin(spin)
    group = fixture.group()
    limits = {name: (group / name).read_text().strip() for name in
              ("memory.max", "memory.swap.max", "cpu.max", "pids.max")}
    assert limits["memory.max"] == str(384*1024**2) and limits["memory.swap.max"] == "0"
    quota, period = map(int, limits["cpu.max"].split())
    assert quota == period and limits["pids.max"] == "48"
    print("Cgroup", limits)
    assert fixture.http("/debug", launch(spin))[0] == 429
    assert fixture.http("/debug", {"action": "poll", "token": token}, auth=False)[0] == 403
    for action in ("poll", "continue", "watch", "stop"):
        assert fixture.http("/debug", {"action": action, "token": secrets.token_hex(32)})[0] == 404
    assert fixture.http("/debug", dict(action="over", token=token, seq=1))[0] == 409
    print("Foreign token 4/4 rejected; authentication 403; capacity 429; stale 409")
    concurrent(fixture, token, paused)
    fixture.send(action="stop", token=token)
    fixture.removed(group)
    fork = dict(language="C", code="#include <unistd.h>\nint main(){\n if(fork()<0) return 1;\n"
                " for(;;) pause();\n}")
    token, paused = fixture.begin(fork)
    group = fixture.group()
    fixture.send(action="continue", token=token, seq=paused["seq"])

    def descendants():
        pids = []
        for pid in (group/"cgroup.procs").read_text().split():
            try:
                if Path(f"/proc/{pid}/comm").read_text().strip() == "program":
                    pids.append(int(pid))
            except FileNotFoundError:
                pass
        return pids if len(pids) == 2 else None
    fds = []
    try:
        exited = select.poll()
        for pid in eventually(descendants, 4):
            fds.append(os.pidfd_open(pid))
            exited.register(fds[-1], select.POLLIN)
        fixture.send(action="stop", token=token)
        fixture.removed(group)
        assert len(exited.poll(0)) == 2
        print("Parent and child exited (pidfd); unit inactive; capacity recovered")
    finally:
        for fd in fds:
            os.close(fd)
    java = dict(language="JAVA", code="public class solution { public static void main(String[] a){\n"
                " int i=0;\n while(true) i=1-i;\n }}")
    result = fixture.send(**launch(java))
    eventually(lambda: list(fixture.dir.glob(fixture.pattern)))
    time.sleep(.15)
    group = fixture.group()
    fixture.send(action="stop", token=result["token"])
    fixture.removed(group)
    print("Cancel during startup OK")
    token, paused = fixture.begin(java)
    group = fixture.group()
    r = fixture.send(action="continue", token=token, seq=paused["seq"])
    time.sleep(.2)
    r = wait(fixture.send, token, fixture.send(action="pause", token=token, seq=r["seq"]))
    assert r["reason"] == "pause" and r["frames"][0]["line"] == 3, r
    fixture.send(action="continue", token=token, seq=r["seq"])
    fixture.send(action="stop", token=token)
    fixture.removed(group)
    print("Pause Java: line 3; cancel during execution OK")
    token, _ = fixture.begin(spin)
    group = fixture.group()
    eventually(lambda: not group.exists(), 20)
    fixture.removed(group)
    assert fixture.http("/debug", dict(action="poll", token=token))[0] == 404
    print("Disconnected client expired; token and group removed")
    for case, phase in ((spin, "paused"), (java, "running"), (java, "starting"),
                        (fork, "descendants"), (spin, "stalled")):
        if phase == "starting":
            fixture.send(**launch(case))
            eventually(lambda: list(fixture.dir.glob(fixture.pattern)))
            time.sleep(.15)
        else:
            token, paused = fixture.begin(case)
            if phase in ("running", "descendants"):
                fixture.send(action="continue", token=token, seq=paused["seq"])
        group = fixture.group()
        if phase == "running":
            fixture.java_progress(group)
            assert fixture.send(action="poll", token=token)["state"] == "RUNNING"
        if phase == "descendants":
            eventually(descendants, 4)
        fixture.crash(group, phase)
        fixture.start()
    token, _ = fixture.begin(spin)
    group = fixture.group()
    fixture.close()
    fixture.removed(group)
    print("Graceful shutdown OK, no remaining artifacts")


if __name__ == "__main__":
    fixture = Fixture()
    try:
        fixture.start()
        check(fixture)
    finally:
        fixture.close()
