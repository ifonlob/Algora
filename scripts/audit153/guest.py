"""Instalación portable real en un contenedor systemd desechable.

Uso:
    python3 scripts/audit153/guest.py OLD.zip CANDIDATE.zip CANDIDATE.tar.gz

El contenedor es privilegiado porque Bubblewrap/systemd lo requieren en Docker.
Monta copias temporales escribibles de los ZIP (el instalador descarga en su
directorio). El dominio del juez se redirige a loopback dentro del invitado y,
tras la primera activación, se desactiva la carga de muestras para no repetir
intentos locales. Se comprueba que lookup y assist permanecen apagados. La red
solo se usa para paquetes Debian/JDK/clangd durante la instalación; el
contenedor se elimina al terminar. La API se ejercita con curl dentro del
propio invitado, sobre su loopback 18741.
"""
import hashlib
import json
import os
from pathlib import Path
import secrets
import subprocess as sp
import sys
import tempfile
import time
import uuid
import zipfile
from datetime import date

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts/ci"))
import upgrade  # noqa: E402

IMAGE = "algora-audit153-systemd:debian13-r5"
DOCKERFILE = """FROM debian:trixie
RUN apt-get update && apt-get install -y --no-install-recommends systemd systemd-sysv sudo iproute2 curl ca-certificates procps dbus \
 && ln -sf ../dbus.service /etc/systemd/system/multi-user.target.wants/dbus.service \
 && rm -rf /var/lib/apt/lists/*
STOPSIGNAL SIGRTMIN+3
CMD ["/lib/systemd/systemd"]
"""


def command(*args, **kwargs):
    return sp.run(args, text=True, capture_output=True, **kwargs)


def checked(*args, timeout=1800):
    result = command(*args, timeout=timeout)
    if result.returncode:
        raise RuntimeError(f"{args[0]} falló ({result.returncode}):\n{result.stdout[-4000:]}\n{result.stderr[-4000:]}")
    return result


def digest(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def request_factory(container):
    # La API escucha en el loopback del invitado. Se ejercita con curl dentro del
    # contenedor, sin depender de la publicación de puertos de Docker.
    def request(path, method="GET", body=None, workspace=None):
        args = ["docker", "exec", "-i", container, "curl", "-sS", "-X", method,
                "-H", "Content-Type: application/json", "-H", "X-RetoLab: 1"]
        if workspace:
            args += ["-H", f"X-RetoLab-Workspace: {workspace['generation']}",
                     "-H", f"X-RetoLab-Preferences-Version: {workspace['preferencesVersion']}"]
        if body is not None:
            args += ["--data-binary", "@-"]
        args += ["-w", "\n%{http_code}", f"http://127.0.0.1:18741/api/v1/{path}"]
        result = sp.run(args, input=json.dumps(body) if body is not None else None,
                        capture_output=True, text=True, timeout=60)
        assert result.returncode == 0, (path, result.returncode, result.stderr[:500])
        payload, status = result.stdout.rsplit("\n", 1)
        assert 200 <= int(status) < 300, (path, status, payload[:500])
        return json.loads(payload) if payload else None
    return request


def main():
    assert len(sys.argv) == 4, "Uso: guest.py OLD.zip CANDIDATE.zip CANDIDATE.tar.gz"
    old_zip, candidate_zip, candidate_tar = map(Path, sys.argv[1:4])
    for path in (old_zip, candidate_zip, candidate_tar):
        assert path.is_file(), path
    assert not os.getenv("DOCKER_HOST") and not os.getenv("DOCKER_CONTEXT")
    assert command("docker", "context", "inspect", "--format", "{{.Endpoints.docker.Host}}").stdout.strip() == \
        "unix:///var/run/docker.sock"
    built = False
    if command("docker", "image", "inspect", IMAGE).returncode:
        with tempfile.TemporaryDirectory() as tmp:
            Path(tmp, "Dockerfile").write_text(DOCKERFILE)
            checked("docker", "build", "-t", IMAGE, tmp, timeout=600)
        built = True

    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        for name, archive in (("old", old_zip), ("new", candidate_zip), ("newfail", candidate_zip)):
            dest = root / name
            dest.mkdir()
            with zipfile.ZipFile(archive) as package:
                package.extractall(dest)
        candidate_digest = digest(candidate_tar)
        with zipfile.ZipFile(candidate_zip) as package:
            assert package.read("algora.tar.gz") == candidate_tar.read_bytes()
        with zipfile.ZipFile(old_zip) as package:
            old_digest = hashlib.sha256(package.read("algora.tar.gz")).hexdigest()
        run_sh = root / "newfail" / "run.sh"
        script = run_sh.read_text()
        assert script.count("then exit 0; fi") == 1
        run_sh.write_text(script.replace("then exit 0; fi", """then
                cd /
                version=$(runuser -u postgres -- psql -XAt -d algora -c \
                    'SELECT max(version::int) FROM flyway_schema_history WHERE success')
                [[ $version == 23 ]]
                echo 'Fallo inducido después de V23' >&2
                exit 42
            fi"""))

        name = "algora-audit153-" + secrets.token_hex(6)
        checked("docker", "run", "-d", "--privileged", "--cgroupns=host", "--name", name,
                "-v", "/sys/fs/cgroup:/sys/fs/cgroup:rw", "-e", "container=docker",
                "-v", f"{root}/old:/work/old", "-v", f"{root}/new:/work/new",
                "-v", f"{root}/newfail:/work/newfail", IMAGE)
        try:
            def guest(*args, timeout=1800):
                return checked("docker", "exec", name, *args, timeout=timeout)

            def guest_shell(script_text, timeout=1800):
                return guest("bash", "-ec", script_text, timeout=timeout)

            for _ in range(60):
                result = command("docker", "exec", name, "systemctl", "is-system-running")
                if result.stdout.strip() in ("running", "degraded"):
                    break
                time.sleep(1)
            else:
                raise TimeoutError("systemd del invitado")
            guest_shell("printf '127.0.0.1 aceptaelreto.com\\n' >> /etc/hosts")
            assert guest("getent", "hosts", "aceptaelreto.com").stdout.startswith("127.0.0.1")

            print("GUEST install published old", flush=True)
            guest_shell("cd /work/old && bash install.sh", timeout=1800)
            guest_shell("""systemctl stop algora.service
sed -i 's/^RETOLAB_LOAD_SAMPLES=true$/RETOLAB_LOAD_SAMPLES=false/' /etc/algora.env
runuser -u postgres -- psql -XAt -d algora -c "UPDATE import_job SET state='FAILED', errors=jsonb_build_array('audit-disabled') WHERE mode='STARTER' AND state IN ('QUEUED','RUNNING')"
/opt/algora/control start""")

            api = request_factory(name)

            def wait_ready():
                for _ in range(120):
                    try:
                        return api("workspace")
                    except Exception:
                        time.sleep(1)
                for label, cmd in [
                    ("status", "systemctl status algora.service --no-pager -l"),
                    ("journal", "journalctl --no-pager -u algora -n 80"),
                    ("ports", "ss -ltnp"),
                    ("local", "curl -sS -m 5 http://127.0.0.1:18741/api/v1/services || true"),
                ]:
                    result = command("docker", "exec", name, "bash", "-ec", cmd)
                    print("DIAG", label, (result.stdout + result.stderr)[-3000:], flush=True)
                raise TimeoutError("API del invitado")

            def check_flags(label):
                services = api("services")
                assert set(services["runner"]["profiles"]) == {"JAVA", "C", "CPP"}, services
                judge = services.get("judge")
                if judge is None:
                    # 1.1.1 aún no exponía el estado del puente en /services.
                    print("GUEST", label, "profiles=C/CPP/JAVA sin campo judge (sin lookup/assist)", flush=True)
                else:
                    assert judge["manual"] is True and judge["lookup"] is False and judge["assist"] is False, judge
                    print("GUEST", label, "profiles=C/CPP/JAVA manual=true lookup=false assist=false", flush=True)
                return services

            def identity():
                row = guest_shell("""runuser -u postgres -- psql -XAt -d algora -c \
                    "SELECT oid FROM pg_database WHERE datname='algora'" """).stdout.strip()
                version = guest_shell("""runuser -u postgres -- psql -XAt -d algora -c \
                    "SELECT max(version::int) FROM flyway_schema_history WHERE success" """).stdout.strip()
                return int(row), int(version)

            def current():
                return guest("readlink", "/opt/algora/current").stdout.strip()

            wait_ready()
            check_flags("old")
            assert current() == old_digest
            ws = api("workspace")
            practice = api("sessions", "POST", {"problemId": 116, "goal": "Práctica", "minutes": 25}, ws)
            code = {"code": "// árbol 🌲\r\n", "language": "JAVA"}
            for language in ("JAVA", "C", "CPP"):
                item = {"code": code["code"], "language": language}
                api(f"problems/116/draft?language={language}", "PUT", {**item, "version": None}, ws)
                rev = api("problems/116/revisions", "POST", {**item, "name": "Antes"}, ws)
            api("problems/116/official", "POST", {
                "revisionId": rev["id"], "verdict": "AC", "date": date.today().isoformat(),
                "reference": "Sintética", "clientOperationId": str(uuid.uuid4()), "sessionId": practice["id"]}, ws)
            if api("dashboard")["active"]:
                api(f"sessions/{practice['id']}", "PUT",
                    {**code, "reflection": "Rollback", "autonomous": False, "scheduleReview": True}, ws)
            before = api("backup")
            model = upgrade.adaptive(api)
            original_identity = identity()
            assert original_identity[1] == 19, original_identity
            print("GUEST seed", original_identity, "generation preserved", flush=True)

            print("GUEST induced failure after V23", flush=True)
            failed = command("docker", "exec", name, "bash", "-ec", "cd /work/newfail && bash install.sh", timeout=1800)
            diagnostic = failed.stdout + failed.stderr
            assert failed.returncode != 0 and "Fallo inducido después de V23" in diagnostic, diagnostic[-4000:]
            assert "Se recuperó la instalación anterior" in diagnostic, diagnostic[-4000:]
            assert current() == old_digest and identity() == original_identity
            assert api("workspace")["generation"] == ws["generation"]
            upgrade.compare(before, api("backup"))
            assert upgrade.adaptive(api) == model
            check_flags("recovered-old")
            print("GUEST recovery old digest/OID/V19/generation/tables/BKT+Elo OK", flush=True)

            print("GUEST update candidate", flush=True)
            guest_shell("cd /work/new && bash install.sh", timeout=1800)
            assert current() == candidate_digest
            updated_identity = identity()
            assert updated_identity[0] != original_identity[0] and updated_identity[1] == 23, updated_identity
            assert api("workspace")["generation"] == ws["generation"]
            upgrade.compare(before, api("backup"))
            assert upgrade.adaptive(api) == model
            check_flags("candidate")
            print("GUEST update", updated_identity, "generation/tables/BKT+Elo OK", flush=True)

            guest_shell("/opt/algora/control uninstall")
            for _ in range(30):
                try:
                    api("workspace")
                except Exception:
                    break
                time.sleep(1)
            else:
                raise AssertionError("El puerto siguió abierto tras uninstall")
            print("GUEST uninstall port closed", flush=True)
            guest_shell("rm -rf /work/new/app && cd /work/new && bash install.sh", timeout=1800)
            assert current() == candidate_digest and identity() == updated_identity
            assert api("workspace")["generation"] == ws["generation"]
            upgrade.compare(before, api("backup"))
            assert upgrade.adaptive(api) == model
            check_flags("reinstalled")
            print("GUEST reinstall preserves generation/tables/BKT+Elo", flush=True)
            print("PASS guest systemd old->failed-V23->recovery->V23->uninstall/reinstall")
        finally:
            # El instalador deja directorios de root en las copias montadas;
            # se retiran desde dentro para que el temporal del host se pueda borrar.
            command("docker", "exec", name, "bash", "-ec",
                    "rm -rf /work/old/app /work/new/app /work/newfail/app")
            command("docker", "rm", "-f", name)
            if built:
                command("docker", "image", "rm", IMAGE)


if __name__ == "__main__":
    main()
