"""Adaptador privado de Bubblewrap. Ningún ajuste de la caja llega por HTTP."""

import fcntl
import hmac
import json
import logging
import os
import platform
import re
import selectors
import shutil
import signal
import subprocess
import sys
import tempfile
import threading
import time
import uuid
from dataclasses import dataclass, field
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from logging.handlers import RotatingFileHandler
from pathlib import Path
from editor_analysis import EditorAnalysis, OPERATIONS, lone_carriage_return
from debug_session import Debugger

SOURCE_LIMIT = 65536
OUTPUT_LIMIT = 65536
COMPILE_SECONDS = 8
RUN_SECONDS = 2.5
MEMORY_MIB = 384
TASK_LIMIT = 48
WORKER_JOBS = 1
UUID_PATH = re.compile(r"/jobs/([0-9a-f-]{36})")
SCRIPT = Path(__file__).with_name("sandbox.sh").resolve()
GUEST_ABIS = {
    "x86_64": ("amd64", "x86_64-linux-gnu", "/lib64"),
    "aarch64": ("arm64", "aarch64-linux-gnu", "/lib/ld-linux-aarch64.so.1"),
}
SOURCES = {"JAVA": "solution.java", "C": "solution.c", "CPP": "solution.cpp"}
NATIVE = {"C": ("gcc", "c17"), "CPP": ("g++", "c++11")}
PROBES = {
    "JAVA": b'public class solution { public static void main(String[] args) { '
            b'System.out.println(new java.util.Scanner(System.in).nextInt() + 1); } }',
    "C": b'#include <stdio.h>\n#include <math.h>\n'
         b'int main(void) { double n; if (scanf("%lf", &n) != 1) return 1; printf("%.0f\\n", sqrt(n)); }',
    "CPP": b'#include <iostream>\n#include <vector>\n'
           b'int main() { std::vector<int> n(1); if (!(std::cin >> n[0])) return 1; std::cout << n[0] + 1 << "\\n"; }',
}
LOG = logging.getLogger("algora.runner")
RECOVERY_LOCK_SECONDS = 17


@dataclass
class Job:
    state: str = "COMPILING"
    cancel: threading.Event = field(default_factory=threading.Event)
    result: dict | None = None
    finished: float | None = None
    thread: threading.Thread | None = None


class Sandbox:
    def __init__(self, artifact_root: Path | None = None):
        machine = platform.machine()
        if sys.platform != "linux" or machine not in GUEST_ABIS:
            raise RuntimeError("El ejecutor necesita Linux x86-64 o ARM64 dentro del entorno aislado.")
        suffix, self.triplet, loader = GUEST_ABIS[machine]
        self.jdk = Path(os.environ.get("RETOLAB_SANDBOX_JDK") or f"/usr/lib/jvm/java-17-openjdk-{suffix}").resolve()
        configured7 = os.environ.get("RETOLAB_SANDBOX_JDK7", "")
        self.jdk7 = Path(configured7).resolve() if configured7 else None
        self.config = Path("/etc/java-17-openjdk")
        self.lib = Path("/usr/lib") / self.triplet
        self.runtime_mounts = ["--ro-bind", str(self.lib), f"/lib/{self.triplet}",
                               "--ro-bind", loader, loader]
        root = artifact_root if artifact_root is not None else Path(os.environ["XDG_RUNTIME_DIR"])
        self.runtime = root / "retolab-runner"
        self.runtime.mkdir(mode=0o700, exist_ok=True)
        if self.runtime.is_symlink() or self.runtime.stat().st_mode & 0o077:
            raise RuntimeError("El directorio temporal del ejecutor debe ser privado.")
        if os.geteuid() == 0 or not Path("/sys/fs/cgroup/cgroup.controllers").is_file():
            raise RuntimeError("El ejecutor requiere un usuario sin privilegios y cgroups v2.")
        if not all(shutil.which(x) for x in ("systemd-run", "systemctl", "bwrap")):
            raise RuntimeError("Falta Bubblewrap o systemd.")
        self.profiles = {}
        self.mounts = {}
        self.job_prefix = "job-"
        self.unit_prefix = "retolab-job-"
        self.launcher_fds: tuple[int, ...] = ()

    def recover(self, port: int, lock_fd: int) -> None:
        # A launcher inherited the same lock if Python was killed during unit creation.
        # Wait for it before resolving stale unit names; never start without the lock.
        deadline = time.monotonic() + RECOVERY_LOCK_SECONDS
        while True:
            try:
                fcntl.flock(lock_fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
                break
            except BlockingIOError:
                if time.monotonic() >= deadline:
                    raise RuntimeError("No se liberó el bloqueo del ejecutor anterior.") from None
                time.sleep(.05)
        self.job_prefix = f"job-{port}-"
        self.unit_prefix = f"retolab-job-{port}-"
        self.launcher_fds = (lock_fd,)
        for work in self.runtime.glob(f"{self.job_prefix}*"):
            identifier = work.name[len(self.job_prefix):][:36]
            try:
                canonical = str(uuid.UUID(identifier))
            except ValueError:
                continue
            if canonical != identifier or not work.name.startswith(f"{self.job_prefix}{identifier}-"):
                continue
            if work.is_symlink() or not work.is_dir():
                continue
            unit = self.unit_name(identifier)
            command = ["systemctl", "--user"]
            state = subprocess.check_output(
                [*command, "show", "-p", "LoadState", "--value", unit],
                text=True, timeout=3,
            ).strip()
            if state != "not-found":
                subprocess.run([*command, "stop", unit], capture_output=True, timeout=3, check=True)
            shutil.rmtree(work)
            LOG.info("intento=%s evento=reinicio estado=RETIRADO", identifier)

    def unit_name(self, identifier):
        return f"{self.unit_prefix}{identifier}.service"

    def profile(self, language, compiler):
        return {
            "engine": "Bubblewrap + systemd (local)",
            "compiler": compiler,
            "file": SOURCES[language],
            "memoryMib": MEMORY_MIB,
            "compileSeconds": COMPILE_SECONDS,
            "wallSeconds": RUN_SECONDS,
            "outputBytes": OUTPUT_LIMIT,
            "tasks": TASK_LIMIT,
            "cpu": "1 CPU, cuota de cgroup",
        }

    def tools(self, language):
        if language == "JAVA":
            if self.jdk7 is not None:
                version = re.search(r'^JAVA_VERSION="(1\.7\.[^"]+)"$',
                                    (self.jdk7 / "release").read_text(), re.MULTILINE)
                if not version or not (self.jdk7 / "bin" / "javac").is_file() or not (self.jdk7 / "bin" / "java").is_file():
                    raise ValueError("RETOLAB_SANDBOX_JDK7 no es un JDK 7 completo.")
                # Sin ejecutar el binario fuera de la caja: la versión sale del
                # fichero release y la sonda verify() acredita el probe dentro.
                return (f"OpenJDK {version[1]} · javac/java 1.7 reales · -source/-target 7 "
                        f"· compatible con el juez (verificado)"), [
                    "--ro-bind", str(self.jdk7), "/jdk7",
                    "--setenv", "RETOLAB_JAVA7", "1",
                ]
            release = re.search(r'^JAVA_VERSION="(17\.[^"]+)"$', (self.jdk / "release").read_text(), re.MULTILINE)
            if not release:
                raise ValueError("Configura un OpenJDK 17 para las soluciones.")
            return f"OpenJDK {release[1]} · javac --release 7 (bytecode/API 7, JVM moderna) · aproximada", [
                "--ro-bind", str(self.jdk), "/jdk",
                "--ro-bind-try", str(self.config), str(self.config),
            ]

        driver, standard = NATIVE[language]
        binary = f"/usr/bin/{driver}"
        version = subprocess.check_output([binary, "-dumpfullversion"], text=True, timeout=2).strip()
        if not re.fullmatch(r"[0-9]+(?:\.[0-9]+)*", version):
            raise ValueError("Versión de GCC no reconocida.")
        major = version.split(".")[0]
        mounts = ["--setenv", "PATH", "/usr/bin:/bin"]
        for path in (binary, "/usr/bin/as", "/usr/bin/ld", str(self.lib),
                     f"/usr/lib/gcc/{self.triplet}/{major}"):
            mounts.extend(("--ro-bind", path, path))
        # Debian y Ubuntu pueden instalar los programas internos separados de las bibliotecas de GCC.
        programs = f"/usr/libexec/gcc/{self.triplet}/{major}"
        mounts.extend(("--ro-bind-try", programs, programs))
        library = " -lm" if language == "C" else ""
        return (f"{driver} {version} · -std={standard} -O2{library} "
                f"· aproximada (versión oficial no publicada)"), mounts + self.native_headers()

    def native_headers(self):
        mounts = ["--ro-bind", "/usr/include", "/usr/include"]
        # Debian's multiarch asm/*.h headers link to the Linux UAPI tree.
        for path in (Path("/usr/include") / self.triplet, Path("/usr/lib/linux/uapi")):
            if path.is_dir():
                mounts.extend(("--ro-bind", str(path), str(path)))
        return mounts

    def verify(self):
        for language, code in PROBES.items():
            try:
                compiler, self.mounts[language] = self.tools(language)
                probe = self.run(uuid.uuid4(), Job(), language, code, b"36\n" if language == "C" else b"5\n")
                if probe["outcome"] == "TIME_LIMIT":
                    # Un arranque en frío bajo carga puede exceder el plazo de
                    # compilación sin que el motor esté roto; un solo reintento
                    # acotado, sin cambiar plazos ni cuotas de los trabajos.
                    LOG.warning("perfil=%s evento=REINTENTO_SONDA causa=TIME_LIMIT wallMs=%s",
                                language, probe.get("wallMs"))
                    probe = self.run(uuid.uuid4(), Job(), language, code, b"36\n" if language == "C" else b"5\n")
                if probe["outcome"] != "OK" or probe["stdout"] != "6\n":
                    raise ValueError(f"{probe['outcome']} wallMs={probe.get('wallMs')}: {probe['stderr']}")
                self.profiles[language] = self.profile(language, compiler)
            except (OSError, ValueError, subprocess.SubprocessError) as error:
                lines = [line.strip() for line in str(error).splitlines() if line.strip()]
                detail = " | ".join(lines[-3:])
                LOG.warning("perfil=%s estado=NO_DISPONIBLE causa=%s detalle=%s",
                            language, type(error).__name__, detail[:400])

    def command(self, work, unit, language, *, debug=False):
        mounts = self.mounts[language]
        script = SCRIPT
        guard = []
        if debug:
            if (work.parent != Path(os.environ["XDG_RUNTIME_DIR"]) / "retolab-runner"
                    or not re.fullmatch(r"job-(?:[0-9]+-)?[a-f0-9-]{36}-debug", work.name)
                    or os.path.lexists(work)):
                raise ValueError("Directorio de depuración no disponible")
            guard = ["-p", f"RuntimeDirectory=retolab-runner/{work.name}",
                     "-p", "RuntimeDirectoryMode=0700", "-p", "RuntimeDirectoryPreserve=no",
                     "/usr/bin/python3", "-I", "-S", str(SCRIPT.with_name("debug_guard.py"))]
            script = SCRIPT.with_name("debug.sh")
            if language == "JAVA":
                mounts = ["--ro-bind", str(self.jdk), "/jdk",
                          "--ro-bind-try", str(self.config), str(self.config),
                          "--ro-bind", str(SCRIPT.with_name("Debug.java")), "/adapter/Debug.java"]
            else:
                python = f"/usr/lib/python{sys.version_info.major}.{sys.version_info.minor}"
                mounts = [*mounts, "--ro-bind", "/usr/bin/gdb", "/usr/bin/gdb",
                          "--ro-bind", "/usr/share/gdb/python", "/usr/share/gdb/python",
                          "--ro-bind", python, python, "--setenv", "PYTHONSAFEPATH", "1",
                          "--ro-bind", str(SCRIPT.with_name("debug_gdb.py")), "/adapter/debug_gdb.py"]
        return [
            "systemd-run", "--user", "--quiet", "--wait", "--pipe", "--collect",
            "--service-type=exec", "--unit=" + unit,
            "-p", "WorkingDirectory=/", "-p", "NoNewPrivileges=yes",
            "-p", f"MemoryMax={MEMORY_MIB}M", "-p", "MemorySwapMax=0",
            "-p", "OOMPolicy=kill", "-p", f"TasksMax={TASK_LIMIT}",
            "-p", "CPUQuota=100%", "-p", f"RuntimeMaxSec={305 if debug else 13}s", "-p", "TimeoutStopSec=1s",
            "-p", "KillMode=control-group", "-p", "LimitCORE=0", "-p", "LimitFSIZE=4M",
            *guard,
            "/usr/bin/bwrap", "--unshare-user", "--unshare-all", "--disable-userns",
            "--assert-userns-disabled", "--cap-drop", "ALL", "--new-session", "--die-with-parent",
            "--clearenv", "--setenv", "LANG", "C.UTF-8", "--setenv", "HOME", "/tmp",
            *self.runtime_mounts,
            *mounts,
            "--ro-bind", "/usr/bin/dash", "/bin/sh",
            "--ro-bind", "/usr/bin/cat", "/bin/cat",
            "--ro-bind", str(script), "/sandbox.sh",
            "--ro-bind", str(work), "/inputs",
            "--proc", "/proc", "--dev", "/dev",
            "--size", "16777216", "--tmpfs", "/tmp",
            "--size", "16777216", "--tmpfs", "/work",
            "--remount-ro", "/", "--chdir", "/work",
            "--", "/bin/sh", "/sandbox.sh", language,
        ]

    @staticmethod
    def debug_limits(group):
        try:
            quota, period = map(int, (group / "cpu.max").read_text().split())
            return (0 < quota <= period
                    and int((group / "memory.max").read_text()) == MEMORY_MIB * 1024**2
                    and int((group / "memory.swap.max").read_text()) == 0
                    and int((group / "pids.max").read_text()) == TASK_LIMIT)
        except (OSError, ValueError):
            return False

    def allow_debug(self, unit, process, work, filename, code, stdin):
        deadline = time.monotonic() + 2
        while process.poll() is None and time.monotonic() < deadline:
            group = self.accounting(unit)
            if group and group.name == unit and group.resolve().is_relative_to("/sys/fs/cgroup") and work.is_dir():
                if self.debug_limits(group) and not work.is_symlink() and not work.stat().st_mode & 0o077:
                    # Never create the directory ourselves: systemd must own it before
                    # the first byte of source or input is materialized.
                    for name, data in ((filename, code), ("stdin", stdin)):
                        with (work / name).open("xb") as target:
                            target.write(data.encode())
                    process.stdin.write(b"GO\n")
                    process.stdin.flush()
                    return
                break
            time.sleep(.025)
        raise OSError("No se confirmaron los límites del depurador")

    @staticmethod
    def stop(unit, process, *, verify=False):
        try:
            if verify:
                # Do not race a launch that has not yet registered its transient unit.
                deadline = time.monotonic() + 1
                while process.poll() is None and not Sandbox.accounting(unit):
                    if time.monotonic() >= deadline:
                        raise TimeoutError()
                    time.sleep(.025)
            stopped = subprocess.run(
                ["systemctl", "--user", "stop", unit], capture_output=True, timeout=3, check=False,
            )
            if verify:
                # --collect can unload a normally exited unit between show and stop (exit 5).
                if stopped.returncode not in (0, 5):
                    raise OSError("Falló la parada del depurador")
                state = subprocess.check_output(["systemctl", "--user", "show", unit, "-p", "ActiveState",
                                                 "--value"], timeout=1, text=True).strip()
                if state not in {"inactive", "failed"}:
                    raise OSError("No se pudo confirmar la retirada de la unidad")
        finally:
            if process.poll() is None:
                process.kill()
            process.wait(timeout=2)

    @staticmethod
    def accounting(unit):
        group = subprocess.run(
            ["systemctl", "--user", "show", unit, "-p", "ControlGroup", "--value"],
            capture_output=True, text=True, timeout=1, check=False,
        ).stdout.strip()
        return Path("/sys/fs/cgroup" + group) if group.startswith("/") else None

    def run(self, identifier, job, language, code, stdin):
        unit = self.unit_name(identifier)
        prefix = f"{self.job_prefix}{identifier}-" if self.launcher_fds else self.job_prefix
        with tempfile.TemporaryDirectory(prefix=prefix, dir=self.runtime) as temporary:
            work = Path(temporary)
            (work / SOURCES[language]).write_bytes(code)
            (work / "stdin").write_bytes(stdin)
            with subprocess.Popen(self.command(work, unit, language), stdin=subprocess.DEVNULL,
                                  stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                  pass_fds=self.launcher_fds) as process:
                try:
                    return self.capture(unit, process, job)
                finally:
                    if process.poll() is None:
                        self.stop(unit, process)

    def capture(self, unit, process, job):
        started = time.monotonic()
        deadline = started + COMPILE_SECONDS
        run_started = None
        result = None
        stage = None
        peak = None
        oom_killed = False
        group = None
        group_checked = False
        stdout, stderr = bytearray(), bytearray()
        with selectors.DefaultSelector() as selector:
            selector.register(process.stdout, selectors.EVENT_READ, stdout)
            selector.register(process.stderr, selectors.EVENT_READ, stderr)
            while not result and (selector.get_map() or process.poll() is None):
                now = time.monotonic()
                if job.cancel.is_set():
                    result = "CANCELED"
                    break
                if now >= deadline:
                    result = "TIME_LIMIT"
                    break
                if not group_checked and now - started > .10:
                    group_checked = True
                    group = self.accounting(unit)
                if group:
                    try:
                        peak = int((group / "memory.peak").read_text()) // 1024
                        oom_killed = bool(re.search(r"^oom_kill [1-9]", (group / "memory.events").read_text(), re.M))
                    except (OSError, ValueError):
                        pass
                for key, _ in selector.select(.05):
                    data = os.read(key.fd, 8192)
                    if not data:
                        selector.unregister(key.fileobj)
                        continue
                    remaining = OUTPUT_LIMIT - len(stdout) - len(stderr)
                    key.data.extend(data[:remaining])
                    if key.data is stdout and stage is None and b"\n" in stdout:
                        control, _, output = stdout.partition(b"\n")
                        stdout[:] = output
                        stage = bytes(control)
                        if stage == b"RUNNING":
                            run_started = time.monotonic()
                            deadline = run_started + RUN_SECONDS
                            job.state = "RUNNING"
                    if len(data) > remaining:
                        result = "OUTPUT_LIMIT"
                        break
        if result:
            self.stop(unit, process)
        exit_code = process.wait(timeout=2)
        phase = "RUNNING" if run_started is not None else "COMPILING"
        if result is None:
            if stage == b"COMPILATION_ERROR":
                result = "COMPILE_ERROR"
            elif oom_killed:
                result = "MEMORY_LIMIT"
            elif stage != b"RUNNING":
                result = "SERVICE_ERROR"
            else:
                result = "OK" if exit_code == 0 else "RUNTIME_ERROR"
        try:
            text = bytes(stdout).decode("utf-8", errors="strict")
        except UnicodeDecodeError:
            text = bytes(stdout).decode("utf-8", errors="replace")
            if result == "OK":
                result = "INVALID_OUTPUT"
        if "\0" in text:
            text = text.replace("\0", "␀")
            if result == "OK":
                result = "INVALID_OUTPUT"
        return {
            "outcome": result, "phase": phase, "stdout": text,
            "stderr": bytes(stderr).decode("utf-8", errors="replace").replace("\0", "␀"),
            "exitCode": exit_code if result not in ("TIME_LIMIT", "OUTPUT_LIMIT", "CANCELED") else None,
            "wallMs": round((time.monotonic() - (run_started or started)) * 1000),
            "peakKiB": peak,
        }


class Runner:
    def __init__(self, sandbox):
        self.sandbox = sandbox
        self.jobs = {}
        self.lock = threading.Lock()
        self.stopping = False

    def start(self, identifier, language, code, stdin):
        with self.lock:
            if self.stopping:
                return None
            now = time.monotonic()
            self.jobs = {k: v for k, v in self.jobs.items() if not v.finished or now - v.finished < 300}
            existing = self.jobs.get(identifier)
            if existing is not None:
                return existing
            if sum(job.finished is None for job in self.jobs.values()) >= WORKER_JOBS or len(self.jobs) >= 300:
                return None
            job = Job()
            self.jobs[identifier] = job
            job.thread = threading.Thread(target=self.work, args=(identifier, job, language, code, stdin), daemon=True)
            job.thread.start()
            return job

    def work(self, identifier, job, language, code, stdin):
        started = time.monotonic()
        try:
            result = self.sandbox.run(identifier, job, language, code, stdin)
        except (OSError, subprocess.SubprocessError):
            result = {"outcome": "SERVICE_ERROR", "phase": job.state, "stdout": "",
                      "stderr": "El entorno aislado no pudo completar el trabajo."}
        with self.lock:
            job.result = result
            job.state = "DONE"
            job.finished = time.monotonic()
        LOG.info("intento=%s lenguaje=%s resultado=%s duracion_ms=%d",
                 identifier, language, result["outcome"], round((job.finished - started) * 1000))

    def stop(self):
        with self.lock:
            self.stopping = True
            active = [job for job in self.jobs.values() if job.finished is None]
            for job in active:
                job.cancel.set()
        for job in active:
            if job.thread:
                job.thread.join(timeout=8)


class RunnerServer(ThreadingHTTPServer):
    def service_actions(self):
        self.debugger.reap()


def valid_editor_offset(code, offset):
    """Match the API: UTF-16 boundaries cannot split CRLF or surrogate pairs."""
    data = code.encode("utf-16-le")
    pos = offset * 2
    return (0 <= pos <= len(data)
            and not (pos and data[pos - 2:pos] == b"\r\x00")
            and not (pos < len(data) and 0xDC <= data[pos + 1] <= 0xDF))


class Handler(BaseHTTPRequestHandler):
    server_version = "AlgoraRunner"

    def setup(self):
        self.request.settimeout(4)
        super().setup()

    def log_message(self, *_):
        pass

    def reply(self, status, body):
        raw = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(raw)

    def dispatch(self, method):
        auth = self.headers.get("Authorization", "").encode()
        if not hmac.compare_digest(auth, self.server.authorization):
            return self.reply(403, {})
        runner = self.server.runner
        if method == "GET" and self.path == "/profiles":
            return self.reply(200, runner.sandbox.profiles)
        if method == "POST" and self.path == "/editor/analyze":
            return self.analyze()
        if method == "POST" and self.path == "/debug":
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 800000:
                    return self.reply(413, {})
                query = json.loads(self.rfile.read(length))
            except (ValueError, RecursionError):
                return self.reply(400, {})
            return self.reply(*self.server.debugger.handle(query))
        match = UUID_PATH.fullmatch(self.path)
        if not match:
            return self.reply(404, {})
        try:
            identifier = str(uuid.UUID(match[1]))
        except ValueError:
            return self.reply(400, {})
        if method == "POST":
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 800000:
                    return self.reply(413, {})
                body = json.loads(self.rfile.read(length))
                code, stdin = body["code"].encode("utf-8"), body["stdin"].encode("utf-8")
                language = body["language"]
                if (set(body) != {"language", "code", "stdin"} or language not in SOURCES
                        or max(len(code), len(stdin)) > SOURCE_LIMIT):
                    return self.reply(400, {})
            except (ValueError, KeyError, TypeError, AttributeError, RecursionError):
                return self.reply(400, {})
            if language not in runner.sandbox.profiles:
                return self.reply(503, {})
            job = runner.start(identifier, language, code, stdin)
            return self.reply(202 if job else 429, {})
        with runner.lock:
            job = runner.jobs.get(identifier)
            if not job:
                return self.reply(404, {})
            if method == "DELETE":
                job.cancel.set()
            response = {"state": job.state, "result": job.result}
        self.reply(200, response)

    def analyze(self):
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= 512 * 1024:
                return self.reply(413, {})
            body = json.loads(self.rfile.read(length))
            allowed = {"language", "operation", "code", "offset"}
            if set(body) not in (allowed, allowed | {"name"}) or not allowed <= set(body):
                return self.reply(400, {})
            language, operation, code, offset = (body[key] for key in ("language", "operation", "code", "offset"))
            name = body.get("name")
            if (language not in SOURCES or operation not in OPERATIONS or type(offset) is not int
                    or name is not None and (not isinstance(name, str) or len(name) > 256 or "\0" in name)
                    or operation == "rename" and name is None
                    or operation != "rename" and name is not None
                    or not isinstance(code, str) or "\0" in code or lone_carriage_return(code)
                    or len(code.encode()) > SOURCE_LIMIT
                    or not valid_editor_offset(code, offset)):
                return self.reply(400, {})
        except (ValueError, KeyError, TypeError, RecursionError):
            return self.reply(400, {})
        analyzer = self.server.analyzer
        if not analyzer.slot.acquire(blocking=False):
            return self.reply(429, {})
        try:
            result = analyzer.run(language, operation, code, offset, name)
        except (OSError, ValueError, subprocess.SubprocessError) as error:
            LOG.info("editor=%s resultado=NO_DISPONIBLE causa=%s", language, type(error).__name__)
            return self.reply(503, {})
        finally:
            analyzer.slot.release()
        return self.reply(200, result)

    def do_GET(self):
        self.dispatch("GET")

    def do_POST(self):
        self.dispatch("POST")

    def do_DELETE(self):
        self.dispatch("DELETE")


def main(artifact_root: Path | None = None):
    os.umask(0o077)
    log_path = os.environ.get("RETOLAB_RUNNER_LOG")
    handler = (RotatingFileHandler(log_path, maxBytes=1024 * 1024, backupCount=2, encoding="utf-8")
               if log_path else logging.StreamHandler())
    logging.basicConfig(level=logging.INFO, handlers=[handler], format="%(asctime)s %(levelname)s %(message)s")
    if "--check" in sys.argv:
        sandbox = Sandbox(artifact_root)
        sandbox.verify()
        print(json.dumps(sandbox.profiles, ensure_ascii=False))
        return 0 if sandbox.profiles.keys() == SOURCES.keys() else 1
    token = os.environ.get("RETOLAB_RUNNER_TOKEN", "")
    if len(token) < 32:
        LOG.error("Configura un RETOLAB_RUNNER_TOKEN aleatorio de al menos 32 caracteres.")
        return 1
    port = int(os.environ.get("RETOLAB_RUNNER_PORT", "8742"))

    def terminate(*_):
        raise KeyboardInterrupt()

    try:
        sandbox = Sandbox(artifact_root)
        with RunnerServer(("127.0.0.1", port), Handler) as server, \
                (sandbox.runtime / f"runner-{port}.lock").open("a") as lock:
            sandbox.recover(port, lock.fileno())
            sandbox.verify()
            if not sandbox.profiles:
                LOG.error("No se pudo iniciar ningún compilador en el entorno aislado.")
                return 1
            server.authorization = ("Bearer " + token).encode()
            server.runner = Runner(sandbox)
            server.analyzer = EditorAnalysis(sandbox)
            server.debugger = Debugger(sandbox)
            # A custom artifact root (isolated ordinary-job tests) is outside the
            # user manager's RuntimeDirectory tree. Never fall back to manual creation.
            probes = PROBES if sandbox.runtime == Path(os.environ["XDG_RUNTIME_DIR"]) / "retolab-runner" else {}
            debug_profiles = threading.Thread(target=server.debugger.verify, args=(probes,), daemon=True)
            debug_profiles.start()
            signal.signal(signal.SIGTERM, terminate)
            message = f"Ejecutor privado disponible en 127.0.0.1:{port}."
            LOG.info("%s", message)
            if not log_path:
                print(message, flush=True)
            try:
                server.serve_forever()
            except KeyboardInterrupt:
                server.runner.stop()
            finally:
                server.debugger.close()
                debug_profiles.join(timeout=6)
                with server.analyzer.slot:
                    server.analyzer.close()
    except (OSError, RuntimeError, subprocess.SubprocessError) as error:
        LOG.error("No se pudo preparar el ejecutor privado (puerto=%s, causa=%s).", port, type(error).__name__)
        return 1


if __name__ == "__main__":
    sys.exit(main())
