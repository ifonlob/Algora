"""Verify the actual portable archive. Only run VM lifecycle on an ephemeral CI host."""
import argparse
from datetime import date
from functools import partial
import hashlib
import http.client
import http.server
import json
import os
from pathlib import Path
import platform
import re
import subprocess
import sys
import tarfile
import tempfile
import threading
import uuid
from urllib.request import build_opener, ProxyHandler
import zipfile

import upgrade

ROOT = Path(__file__).resolve().parents[2]
CANDIDATE_VERSION = max(
    int(match.group(1))
    for path in (ROOT / "backend/src/main/resources/db/migration").glob("V*__*.sql")
    if (match := re.match(r"^V(\d+)__", path.name))
)


def extract(folder, dest):
    system = platform.system()
    arch = platform.machine().lower()
    os_name = {"Linux": "linux", "Darwin": "macos", "Windows": "windows"}[system]
    if system == "Windows":
        arch = {"amd64": "x64", "aarch64": "arm64"}.get(arch, arch)
    print(platform.platform(), arch, flush=True)
    archive, = folder.glob(f"*-{os_name}-{arch}.zip")
    digest = hashlib.sha256(archive.read_bytes()).hexdigest()
    print(archive.name, "SHA-256", digest, flush=True)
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


def failed_upgrade(guest, env, package, target_version=CANDIDATE_VERSION):
    """Wait for the real JAR, runner and committed migration before failing activation."""
    with tempfile.TemporaryFile() as tests, tempfile.TemporaryDirectory() as work:
        control = Path(work) / "run.sh"
        script = (package / "run.sh").read_text()
        assert script.count("then exit 0; fi") == 1
        control.write_text(script.replace("then exit 0; fi", f"""then
                cd /
                version=$(runuser -u postgres -- psql -XAt -d algora -c \\
                    'SELECT max(version::int) FROM flyway_schema_history WHERE success')
                [[ $version == {target_version} ]]
                echo 'Fallo inducido después de V{target_version}' >&2
                exit 42
            fi"""))
        with tarfile.open(fileobj=tests, mode="w") as archive:
            for file in ("install.sh", "activate.py", "algora.tar.gz"):
                archive.add(package / file, arcname=file)
            archive.add(control, arcname="run.sh")
        tests.seek(0)
        result = subprocess.run([*guest, "bash", "-ec", """
            d=$(mktemp -d)
            trap 'rm -rf -- "$d"' EXIT
            cd "$d"
            tar -xf -
            bash install.sh
        """], env=env, stdin=tests, capture_output=True)
    diagnostic = result.stderr.decode(errors="replace")
    assert result.returncode != 0 and f"Fallo inducido después de V{target_version}" in diagnostic, diagnostic
    assert "Se recuperó la instalación anterior" in diagnostic, diagnostic


def database(guest, env):
    row = subprocess.check_output([*guest, "runuser", "-u", "postgres", "--", "psql", "-XAt", "-d", "algora",
                                   "-c", """SELECT oid, (SELECT max(version::int) FROM flyway_schema_history
                                   WHERE success) FROM pg_database WHERE datname=current_database()"""],
                                  env=env, text=True)
    return tuple(map(int, row.strip().split("|")))


def certify_x64(guest, env, request, control, package, legacy_archives, generation):
    subprocess.run([*guest, "bash", "-ec",
                    "systemctl is-active algora postgresql@17-main; java -version; /opt/algora/jdk/bin/javac -version; "
                    "python3 -V; uname -a; test -c /dev/kvm && echo nested-kvm || echo no-nested-kvm"],
                   env=env, check=True)
    for old in legacy_archives:
        with tempfile.TemporaryFile() as tests:
            with tarfile.open(fileobj=tests, mode="w") as archive:
                archive.add(old, arcname="old.tar.gz")
                archive.add("scripts/ci/upgrade.py", arcname="upgrade.py")
                archive.add(package / "algora.tar.gz", arcname="new.tar.gz")
            tests.seek(0)
            subprocess.run([*guest, "runuser", "-u", "algora", "--", "bash", "-ec", """
                d=$(mktemp -d)
                trap 'rm -rf -- "$d"' EXIT
                cd "$d"
                tar -xf -
                python3 upgrade.py old.tar.gz new.tar.gz --guest
            """], env=env, stdin=tests, check=True, timeout=360)
    with tempfile.TemporaryDirectory() as output:
        subprocess.run(["node", "node_modules/@playwright/test/cli.js", "test", "confirm-ac.spec.ts",
                        "--forbid-only", "--retries=0", "--reporter=list", f"--output={output}"],
                       cwd="frontend", env=dict(env, RETOLAB_E2E_URL="http://127.0.0.1:18741",
                                                ALGORA_E2E_GENERATION=generation), check=True, timeout=480)
    def snapshot():
        return (request("problems/595/official"), request("learning-observations?problemId=595"),
                request("learning/elo/shadow")["counts"])
    before = snapshot()
    assert before[0] and before[1] and before[2]["applied"] > 0
    control("stop", package)
    control("start", package)
    assert request("workspace")["generation"] == generation and snapshot() == before
    print("AC y observaciones conservados tras reinicio del invitado", flush=True)


def vm(dest, launch, disposable, upgrade_dest, reports, legacy=None):
    hosted = os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted"
    if not hosted and not disposable:
        raise SystemExit("Use --disposable only on a fresh machine/account dedicated to certification")
    system = platform.system()
    if legacy:
        if platform.machine() != "x86_64" or system != "Linux":
            raise SystemExit("Require Linux x86_64")
        print(platform.freedesktop_os_release(), flush=True)
        subprocess.run(["qemu-system-x86_64", "--version"], check=True)
    if system != "Windows" and (Path.home() / ".algora").exists():
        raise SystemExit("Refusing to use an existing .algora directory")
    if system == "Windows":
        wsl = Path(os.environ["SystemRoot"]) / "System32/wsl.exe"
        distros = subprocess.run([wsl, "--list", "--quiet"], capture_output=True)
        if b"Algora-Debian-1" in distros.stdout.replace(b"\0", b""):
            raise SystemExit("Refusing to use an existing Algora WSL distribution")
    env = dict(os.environ, LIMA_HOME=str(Path.home() / ".algora/lima"))
    lima = Path.home() / ".algora/tools/2.3.1/bin/limactl"
    opener = build_opener(ProxyHandler({}))

    def control(action, package=dest):
        # La ACL sobre /dev/kvm del runner alojado puede no persistir toda la
        # ejecución; se reaplica antes de cada acción en este host efímero.
        if hosted and system == "Linux" and not os.access("/dev/kvm", os.R_OK | os.W_OK):
            user = subprocess.check_output(["id", "-un"], text=True).strip()
            subprocess.run(["sudo", "setfacl", "-m", f"u:{user}:rw", "/dev/kvm"], check=True)
        subprocess.run([*launch, action], cwd=package, check=True, env=env)

    def request(path, method="GET", body=None, generation=None):
        headers = {"Content-Type": "application/json", "X-RetoLab": "1"}
        if generation:
            headers["X-RetoLab-Workspace"] = generation
        conn = http.client.HTTPConnection("127.0.0.1", 18741, timeout=15)
        try:
            conn.request(method, f"/api/v1/{path}", json.dumps(body) if body is not None else None, headers)
            response = conn.getresponse()
            assert 200 <= response.status < 300, (path, response.status)
            return json.load(response)
        finally:
            conn.close()

    def offline():
        try:
            with opener.open("http://127.0.0.1:18741/api/v1/workspace", timeout=3):
                raise AssertionError("The host port still serves the workspace")
        except OSError as error:
            if not isinstance(getattr(error, "reason", error), ConnectionRefusedError):
                raise

    offline()
    guest = ([wsl, "-d", "Algora-Debian-1", "-u", "root", "--cd", "/", "--exec"] if system == "Windows"
             else [lima, "shell", "--workdir", "/", "algora", "sudo", "-n"])

    def installed(package):
        digest = hashlib.sha256((package / "algora.tar.gz").read_bytes()).hexdigest()
        current = subprocess.check_output([*guest, "readlink", "/opt/algora/current"], env=env)
        assert current.decode("ascii").strip() == digest, current
        print(f"Paquete activo: sha256:{digest}", flush=True)

    try:
        control("install")
        installed(dest)
        generation = request("workspace")["generation"]
        assert generation and set(request("services")["runner"]["profiles"]) == {"JAVA", "C", "CPP"}
        code = "// certificación ñ 🌲\r\n"
        for language in ("JAVA", "C", "CPP"):
            request(f"problems/116/draft?language={language}", "PUT",
                    {"code": code, "language": language, "version": None}, generation)
        before = request("backup")["tables"]["draft"]
        assert len(before) == 3 and all("certificación ñ 🌲" in draft["code"] for draft in before)
        control("stop")
        offline()
        control("start")
        assert request("workspace")["generation"] == generation
        if upgrade_dest:
            oid, source_version = database(guest, env)
            assert 18 <= source_version < CANDIDATE_VERSION, (source_version, CANDIDATE_VERSION)
            # The first restart requeues STARTER. It can still update problem,
            # problem_source and samples between the snapshot and systemctl stop.
            upgrade.wait(lambda: request("imports/latest")["state"] not in ("QUEUED", "RUNNING"))
            initial = request("imports/latest")
            assert initial["mode"] == "STARTER"
            print("Importación antes de la referencia:", initial["state"], initial["processed"], flush=True)
            practice = request("sessions", "POST", {"problemId": 116, "goal": "Práctica", "minutes": 25}, generation)
            source = {"code": code, "language": "CPP"}
            rev = request("problems/116/revisions", "POST", {**source, "name": f"Antes de V{CANDIDATE_VERSION}"}, generation)
            request("problems/116/official", "POST", {"revisionId": rev["id"], "verdict": "AC",
                    "date": date.today().isoformat(), "reference": "Sintética", "clientOperationId": str(uuid.uuid4()),
                    "sessionId": practice["id"]}, generation)
            request(f"sessions/{practice['id']}", "PUT", {**source, "reflection": "Rollback",
                    "autonomous": False, "scheduleReview": True}, generation)
            snapshot = request("backup")
            model = upgrade.adaptive(request)
            before = snapshot["tables"]["draft"]
            failed_upgrade(guest, env, upgrade_dest, CANDIDATE_VERSION)
            installed(dest)
            assert database(guest, env) == (oid, source_version)
            assert request("workspace")["generation"] == generation and upgrade.adaptive(request) == model
            upgrade.compare(snapshot, request("backup"))
            print(f"Fallo tras V{CANDIDATE_VERSION}: binario anterior, OID original, V{source_version}, generación, tablas, BKT y Elo verificados.",
                  flush=True)
        control("update", upgrade_dest or dest)
        installed(upgrade_dest or dest)
        assert request("workspace")["generation"] == generation
        judge_caps = request("services")["judge"]
        assert judge_caps["lookup"] is False and judge_caps["assist"] is False, judge_caps
        if upgrade_dest:
            updated_oid, version = database(guest, env)
            assert updated_oid != oid and version == CANDIDATE_VERSION and upgrade.adaptive(request) == model
            upgrade.compare(snapshot, request("backup"))
            print(f"Reintento: base nueva V{CANDIDATE_VERSION}, generación, tablas, BKT y Elo verificados.", flush=True)
        else:
            assert request("backup")["tables"]["draft"] == before
        print("Persistencia: misma generación y tres borradores Unicode/CRLF después de reiniciar y actualizar.",
              flush=True)

        for suite, args in [("verify_editor", []), ("verify_navigation", ["--generation", generation]),
                            ("eval_debug", [])]:
            subprocess.run([sys.executable, f"scripts/ci/{suite}.py", "--port", "18741", *args], check=True)
        with tempfile.TemporaryFile() as tests:
            subprocess.run(["tar", "-cf", "-", "scripts/ci"], stdout=tests, check=True)
            tests.seek(0)
            subprocess.run([*guest, "bash", "-ec", """
                set -eu
                dir=$(mktemp -d)
                trap 'rm -rf -- "$dir"' EXIT
                cd "$dir"
                tar -xf -
                uname -a
                cat /etc/os-release
                dpkg-query -W bubblewrap gcc g++ gdb postgresql-17
                if [[ -x /usr/lib/llvm-19/bin/clangd ]]; then /usr/lib/llvm-19/bin/clangd --version; fi
                for clangd in /opt/algora/*/bin/clangd; do
                  if [[ -x $clangd ]]; then "$clangd" --version; fi
                done
                if [[ $(uname -m) != "$1" ]]; then exit 1; fi
                ln -s /opt/algora/current/runner runner
                chmod 755 "$dir"
                uid=$(id -u algora)
                for check in isolation profiles cancellation; do
                  runuser -u algora -- env XDG_RUNTIME_DIR=/run/user/$uid \
                    DBUS_SESSION_BUS_ADDRESS=unix:path=/run/user/$uid/bus \
                    RETOLAB_SANDBOX_JDK=/opt/algora/jdk python3 scripts/ci/verify_runner_$check.py
                done
            """, "certify", "aarch64" if platform.machine().lower() in {"arm64", "aarch64"} else "x86_64"],
                           env=env, stdin=tests, check=True)
        if legacy:
            certify_x64(guest, env, request, control, upgrade_dest or dest, legacy, generation)
            before = request("backup")["tables"]["draft"]
            learned = request("learning-observations?problemId=595")
        control("uninstall", upgrade_dest or dest)
        offline()
        control("install", upgrade_dest or dest)
        assert request("workspace")["generation"] == generation and request("backup")["tables"]["draft"] == before
        if legacy:
            assert request("learning-observations?problemId=595") == learned
        print("Desinstalación: puerto cerrado; reinstalación conserva el cuaderno.", flush=True)
        parity = 0
        if reports:
            reports.mkdir(parents=True, exist_ok=True)
            with tempfile.TemporaryFile() as tests, (reports / "frozen.tar").open("xb") as results:
                subprocess.run(["tar", "-cf", "-", "scripts/ci"], stdout=tests, check=True)
                tests.seek(0)
                parity = subprocess.run([*guest, "bash", "-ec", """
                    dir=$(mktemp -d)
                    legacy=/usr/lib/jvm/java-17-openjdk-amd64
                    if [[ -e "$legacy" || -L "$legacy" ]]; then exit 2; fi
                    ln -s /opt/algora/jdk "$legacy"
                    trap 'tar -cf - -C "$dir/results" .; rm -- "$legacy"; rm -rf -- "$dir"' EXIT
                    cd "$dir"
                    tar -xf -
                    chmod 755 "$dir"
                    install -d -o algora results
                    runuser -u algora -- env LANG=C.UTF-8 \\
                      python3 scripts/ci/compare_editor.py --portable-guest --port 18741 \\
                      --fingerprints scripts/ci/editor-105-fingerprints.json --output results/frozen >&2
                """], env=env, stdin=tests, stdout=results).returncode
            with tarfile.open(reports / "frozen.tar") as archive:
                archive.extractall(reports, filter="data")
        control("uninstall", upgrade_dest or dest)
        offline()
        if parity:
            raise SystemExit("El ciclo de instalación terminó, pero no se acreditó el corpus congelado.")
    except Exception:
        if system == "Windows" or lima.exists():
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
                try:
                    subprocess.run([*guest, "bash", "-ec", diagnostic], env=env, timeout=30)
                except subprocess.TimeoutExpired:
                    print("Diagnóstico sin respuesta", file=sys.stderr)
        raise


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("mode", choices=["host", "vm"])
    parser.add_argument("--folder", type=Path, default=Path("entrega/candidatos"))
    parser.add_argument("--disposable", action="store_true", help="Confirm a fresh dedicated test host/account")
    parser.add_argument("--upgrade-from", type=Path, help="Candidate folder to install before updating to --folder")
    parser.add_argument("--legacy", type=Path, action="append",
                        help="Official published tarball(s) to check with upgrade.py --guest (repeatable)")
    parser.add_argument("--frozen", action="store_true", help="Require exact parity of the 2,078 observations in the guest")
    parser.add_argument("--reports", type=Path, default=Path("evidencia-candidato"),
                        help="Directory for synthetic corpus reports when using --frozen")
    args = parser.parse_args()
    if not __debug__ or (args.legacy and (args.mode != "vm" or not all(p.is_file() for p in args.legacy))):
        parser.error("Enable assertions; --legacy requires vm and existing release archives")
    if args.legacy and not args.frozen:
        print("Validación dirigida del paquete; no repite el corpus histórico.", flush=True)
    reports = args.reports if args.frozen else None
    with tempfile.TemporaryDirectory(prefix="Algora edición ñ ") as work:
        directory = Path(work)
        command = extract(args.folder, directory)
        if args.mode == "host":
            browser(directory, command)
        elif args.upgrade_from:
            with tempfile.TemporaryDirectory(prefix="Algora anterior ñ ") as old:
                previous = Path(old)
                extract(args.upgrade_from, previous)
                if (previous / "algora.tar.gz").read_bytes() == (directory / "algora.tar.gz").read_bytes():
                    parser.error("--upgrade-from must contain a distinct package")
                vm(previous, command, args.disposable, directory, reports, args.legacy)
        else:
            print("Actualización: reinstalación de la misma versión; no acredita cambio de versión.", flush=True)
            vm(directory, command, args.disposable, None, reports, args.legacy)
