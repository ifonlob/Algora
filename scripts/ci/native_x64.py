"""Exercise the shipped native tarball in a fresh, isolated Compose project."""
import argparse
from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path
import platform
import secrets
import socket
import subprocess
import sys
import tarfile
import tempfile
import time
import urllib.request

from upgrade import OLD


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("legacy", type=Path)
    parser.add_argument("reports", type=Path)
    args = parser.parse_args()
    if not __debug__ or platform.system() != "Linux" or platform.machine() != "x86_64" or os.getuid() == 0:
        parser.error("Linux x86_64, non-root and Python assertions required")
    digest = hashlib.sha256(args.archive.read_bytes()).hexdigest()
    assert f"{digest}  {args.archive.name}" in (args.archive.parent / "SHA256SUMS").read_text().splitlines()
    assert hashlib.sha256(args.legacy.read_bytes()).hexdigest() == OLD
    print(platform.freedesktop_os_release(), platform.release(), digest, flush=True)
    for port in (18743, 18744, 18747, 26721, 26722, 26723):
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", port))
    out = args.reports.resolve()
    out.mkdir(mode=0o700)
    env = {k: os.environ[k] for k in ("PATH", "HOME", "XDG_RUNTIME_DIR", "DBUS_SESSION_BUS_ADDRESS",
                                     "RETOLAB_CLANGD_HOME", "RETOLAB_SANDBOX_JDK") if k in os.environ}
    project = "algora-cert-" + secrets.token_hex(10)
    env.update(LANG="C.UTF-8", COMPOSE_PROJECT_NAME=project, RETOLAB_API_PORT="26721",
               RETOLAB_RUNNER_PORT="26722", RETOLAB_DB_PORT="26723", RETOLAB_DB_PASSWORD=secrets.token_hex(24),
               RETOLAB_E2E_URL="http://127.0.0.1:26721")
    with tempfile.TemporaryDirectory(prefix="Algora x64 ñ ") as work:
        with tarfile.open(args.archive) as tar:
            tar.extractall(work, filter="data")
        root, = Path(work).glob("algora-*")
        assert not (root / ".env").exists()
        subprocess.run(["sha256sum", "--quiet", "-c", "SHA256SUMS"], cwd=root, check=True)
        print((root / "CHANGELOG.md").read_text().splitlines()[2], flush=True)
        compose = ["docker", "compose", "-p", project]
        config = json.loads(subprocess.check_output([*compose, "config", "--format", "json"], cwd=root, env=env))
        assert config["name"] == project and config["volumes"]["data"]["name"] == project + "_data"
        assert config["services"]["db"]["ports"][0]["published"] == "26723"
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))

        def get(path):
            with opener.open(env["RETOLAB_E2E_URL"] + "/api/v1/" + path, timeout=5) as response:
                return json.load(response)

        @contextmanager
        def running(label):
            with (out / (label + ".log")).open("w") as log:
                proc = subprocess.Popen(["scripts/start-release.sh"], cwd=root, env=env,
                                        stdout=log, stderr=subprocess.STDOUT)
                try:
                    for _ in range(120):
                        if proc.poll() is not None:
                            raise RuntimeError(f"Launcher exited: {log.name}")
                        try:
                            if set(get("services")["runner"]["profiles"]) == {"JAVA", "C", "CPP"}:
                                break
                        except OSError:
                            pass
                        time.sleep(1)
                    else:
                        raise TimeoutError(label)
                    generation = get("workspace")["generation"]
                    actual = subprocess.check_output([*compose, "exec", "-T", "db", "psql", "-U", "retolab",
                                                      "-Atc", "select generation from workspace"],
                                                     cwd=root, env=env, text=True).strip()
                    assert actual == generation
                    yield generation
                finally:
                    proc.terminate()
                    proc.wait(40)

        def suite(name, *flags, cwd=None):
            with (out / (name + ".log")).open("w") as log:
                subprocess.run([sys.executable, Path(__file__).with_name(name + ".py").resolve(), *flags],
                               env=env, cwd=cwd, stdout=log, stderr=subprocess.STDOUT,
                               check=True, timeout=1500)
            print(name, "OK", flush=True)

        try:
            with running("install") as generation:
                for name in ("verify_editor", "verify_navigation", "eval_debug"):
                    extra = ["--generation", generation] if name == "verify_navigation" else []
                    suite(name, "--port", "26721", *extra)
                for check in ("isolation", "profiles", "cancellation"):
                    suite("verify_runner_" + check, cwd=root)
                subprocess.run(["node", "node_modules/@playwright/test/cli.js", "test", "confirm-ac.spec.ts",
                                "--retries=0", "--forbid-only", "--reporter=list", f"--output={out / 'browser'}"],
                               cwd="frontend", env=env, check=True, timeout=300)
                learned = get("learning-observations?problemId=595")
                assert learned
                suite("compare_editor", "--port", "26721", "--fingerprints",
                      "scripts/ci/editor-105-fingerprints.json", "--output", out / "frozen")
            subprocess.run([*compose, "down"], cwd=root, env=env, check=True)
            with running("restart") as after:
                assert after == generation and get("learning-observations?problemId=595") == learned
                print("Recreated services, generation and AC observations retained", flush=True)
            suite("upgrade", args.legacy, args.archive)
        finally:
            subprocess.run([*compose, "down", "-v"], cwd=root, env=env, check=True)


if __name__ == "__main__":
    main()
