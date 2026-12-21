"""Verify the actual portable archive. Only run VM lifecycle on an ephemeral CI host."""
import argparse
from functools import partial
import hashlib
import http.server
import json
import os
from pathlib import Path
import platform
import subprocess
import sys
import tarfile
import tempfile
import threading
from urllib.request import build_opener, ProxyHandler
import zipfile


def extract(folder, dest):
    system = platform.system()
    arch = platform.machine().lower()
    os_name = {"Linux": "linux", "Darwin": "macos", "Windows": "windows"}[system]
    if system == "Windows" and arch == "amd64":
        arch = "x64"
    print(platform.platform(), arch, flush=True)
    archive, = folder.glob(f"*-{os_name}-{arch}.zip")
    digest = hashlib.sha256(archive.read_bytes()).hexdigest()
    assert f"{digest}  {archive.name}" in (folder / "SHA256SUMS").read_text().splitlines()
    with zipfile.ZipFile(archive) as package:
        package.extractall(dest)
    return (["powershell.exe", "-NoProfile", "-File", "Algora.ps1"] if system == "Windows"
            else ["bash", "Algora.command"])


def browser(dest, launch):
    result = subprocess.run([*launch, "doctor"], cwd=dest, capture_output=True)
    print(result.stdout.decode(errors="replace"), result.stderr.decode(errors="replace"))
    if result.returncode:
        if platform.system() != "Linux" or not any(reason in result.stderr for reason in (b"KVM", b"QEMU")):
            result.check_returncode()
        print("Prerequisito de virtualización ausente; solo se verifica la interfaz.")
    with tarfile.open(dest / "algora.tar.gz") as tar:
        for item in tar:
            if item.isfile() and "/frontend/" in item.name:
                tar.extract(item, dest, filter="data")
    web, = dest.glob("algora-*/frontend")
    handler = partial(http.server.SimpleHTTPRequestHandler, directory=str(web))
    with http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler) as server:
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            subprocess.run(["node", "node_modules/@playwright/test/cli.js", "test",
                            "editor-intelligence.spec.ts", "editor-queue.spec.ts", "editor-quickfix.spec.ts",
                            "--grep", "@sin-runner", "--forbid-only", "--retries=0",
                            f"--output={dest / 'traces'}"], cwd="frontend",
                           env=dict(os.environ, RETOLAB_E2E_URL=f"http://127.0.0.1:{server.server_port}"),
                           check=True)
        finally:
            server.shutdown()


def vm(dest, launch):
    if os.environ.get("GITHUB_ACTIONS") != "true" or os.environ.get("RUNNER_ENVIRONMENT") != "github-hosted":
        raise SystemExit("VM test requires a fresh GitHub-hosted runner")
    assert not (Path.home() / ".algora").exists()
    env = dict(os.environ, LIMA_HOME=str(Path.home() / ".algora/lima"))
    lima = Path.home() / ".algora/tools/2.3.1/bin/limactl"
    opener = build_opener(ProxyHandler({}))

    def get(path):
        with opener.open(f"http://127.0.0.1:18741/api/v1/{path}", timeout=15) as response:
            return json.load(response)

    def control(action):
        # La ACL sobre /dev/kvm del runner alojado puede no persistir toda la
        # ejecución; se reaplica antes de cada acción en este host efímero.
        if not os.access("/dev/kvm", os.R_OK | os.W_OK):
            subprocess.run(["sudo", "setfacl", "-m", f"u:{os.environ.get('USER', 'runner')}:rw", "/dev/kvm"],
                           check=False)
        subprocess.run([*launch, action], cwd=dest, check=True, env=env)

    guest = [lima, "shell", "--workdir", "/", "algora", "sudo", "-n"]
    try:
        control("install")
        generation = get("workspace")["generation"]
        assert generation and get("services")["runner"]["available"]
        for suite, args in [("verify_editor", []), ("verify_navigation", ["--generation", generation]),
                            ("eval_debug", [])]:
            subprocess.run([sys.executable, f"scripts/ci/{suite}.py", "--port", "18741", *args], check=True)
        with tempfile.TemporaryFile() as tests:
            subprocess.run(["tar", "-cf", "-", "scripts/ci"], stdout=tests, check=True)
            tests.seek(0)
            subprocess.run([*guest, "bash", "-ec", """
                set -eu
                dir=$(mktemp -d)
                cd "$dir"
                tar -xf -
                ln -s /opt/algora/current/runner runner
                chmod 755 "$dir"
                uid=$(id -u algora)
                for check in isolation profiles cancellation; do
                  runuser -u algora -- env XDG_RUNTIME_DIR=/run/user/$uid \
                    DBUS_SESSION_BUS_ADDRESS=unix:path=/run/user/$uid/bus \
                    RETOLAB_SANDBOX_JDK=/opt/algora/jdk python3 scripts/ci/verify_runner_$check.py
                done
            """], env=env, stdin=tests, check=True)
        control("stop")
        control("update")
        assert get("workspace")["generation"] == generation
        control("uninstall")
    except Exception:
        if lima.exists():
            for diagnostic in (
                "journalctl --no-pager -u algora -n 300",
                "cat /var/lib/algora/runner.log",
                "curl -s http://127.0.0.1:18741/api/v1/services; echo",
                "ls -la /usr/bin/gcc /usr/bin/as /usr/bin/ld /lib64 /usr/lib/gcc/*/* /opt/algora/jdk/bin/javac; ls -la /usr/lib/llvm-19/bin/clangd /usr/lib/llvm-19/lib/clang/*/include 2>&1 | head -20",
                "runuser -u algora -- bash -ec 'printf \"#include <iostream>\\nint main(){std::cout<<6;}\" | g++ -std=c++11 -x c++ - -o /tmp/probe-cpp && /tmp/probe-cpp; echo; ls -la /usr/include/x86_64-linux-gnu /usr/include/x86_64-linux-gnu/asm/types.h; readlink -f /usr/include/x86_64-linux-gnu/asm/types.h; g++ -E -v -x c++ /dev/null 2>&1 | sed -n \"/#include <...>/,/End of search/p\"'",
                "runuser -u algora -- env PATH=/usr/bin:/bin XDG_RUNTIME_DIR=/run/user/$(id -u algora) "
                "RETOLAB_SANDBOX_JDK=/opt/algora/jdk RETOLAB_CLANGD_HOME=/usr/lib/llvm-19 python3 /opt/algora/current/runner/server.py --check",
            ):
                print(f"--- diagnóstico: {diagnostic}", flush=True)
                subprocess.run([*guest, "bash", "-ec", diagnostic], env=env, timeout=90)
        raise


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("mode", choices=["host", "vm"])
    parser.add_argument("--folder", type=Path, default=Path("entrega/candidatos"))
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="Algora edición ñ ") as work:
        directory = Path(work)
        command = extract(args.folder, directory)
        (vm if args.mode == "vm" else browser)(directory, command)
