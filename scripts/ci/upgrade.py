"""Use published Algora releases (v1.0.0, v1.1.0, v1.1.1) and the candidate on private, disposable databases."""
import argparse
from contextlib import contextmanager
import hashlib
import http.client
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import tarfile
import tempfile
import time
import uuid
from datetime import date


OLD = "51e23c5ce3db90a148184a649792a92dc996b98179acc1ad71661968a9d21dc9"
PUBLISHED = {
    "1.0.0": (OLD, 18),
    "1.1.0": ("f55f8ec5f2048611900b5273f59593d6ae8fbfc1246a21a9103829f3db0cb0b2", 18),
    "1.1.1": ("8c8a3b1e3e14b6715d426dd3853689249ef05c184babfc959be50097bc5fd83c", 19),
}
BY_SHA256 = {sha: (ver, schema) for ver, (sha, schema) in PUBLISHED.items()}
POSTGRES = "postgres:17-alpine@sha256:69bacad2d537e24ac7f3e54cf875c3f0c2e8a985a40db3f63d27ab777748cd67"


def command(*args):
    return subprocess.check_output(args, text=True).strip()


def wait(probe):
    for _ in range(120):
        if probe():
            return
        time.sleep(.5)
    raise TimeoutError("La instancia desechable no arrancó")


@contextmanager
def backend(jar, container, password, database, user="postgres"):
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        api = sock.getsockname()[1]
    port = (command("docker", "port", container, "5432/tcp").split(":")[1]
            if container else os.environ["PGPORT"])
    env = dict(LANG="C.UTF-8", PATH=os.environ["PATH"], HOME=str(jar.parent), RETOLAB_API_PORT=str(api),
               RETOLAB_JDBC_URL=f"jdbc:postgresql://127.0.0.1:{port}/{database}",
               RETOLAB_DB_USER=user, RETOLAB_DB_PASSWORD=password,
               RETOLAB_LOAD_SAMPLES="false", RETOLAB_RUNNER_PORT="1", RETOLAB_RUNNER_TOKEN=secrets.token_hex())
    process = subprocess.Popen(["java", "-jar", str(jar)], cwd=jar.parent, env=env, stdout=subprocess.DEVNULL)

    def request(path, method="GET", body=None, workspace=None):
        headers = {"Content-Type": "application/json", "X-RetoLab": "1"}
        if workspace:
            headers["X-RetoLab-Workspace"] = workspace["generation"]
            headers["X-RetoLab-Preferences-Version"] = workspace["preferencesVersion"]
        connection = http.client.HTTPConnection("127.0.0.1", api, timeout=15)
        try:
            connection.request(method, "/api/v1/" + path, json.dumps(body) if body else None, headers)
            response = connection.getresponse()
            assert 200 <= response.status < 300, (path, response.status)
            return json.load(response)
        finally:
            connection.close()

    def ready():
        assert process.poll() is None
        try:
            return request("workspace")
        except ConnectionRefusedError:
            return False

    try:
        wait(ready)
        prefix = ["docker", "exec", container] if container else []
        actual = command(*prefix, "psql", "-U", "postgres", "-d", database,
                         "-Atc", "select generation from workspace")
        assert actual == request("workspace")["generation"]
        yield request
    finally:
        process.terminate()
        try:
            process.wait(25)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()


def adaptive(api):
    states = api("learning/bkt/shadow")["states"]
    # Time of computation changes even on two consecutive reads of the same model.
    for state in states:
        state.pop("computedAt")
    counts = api("learning/elo/shadow")["counts"]
    assert states and counts["applied"] == 1
    return states, counts


def flyway_version(prefix, database):
    row = command(*prefix, "psql", "-U", "postgres", "-d", database, "-Atc",
                  "SELECT max(version::int), bool_and(success) FROM flyway_schema_history")
    ver, ok = row.strip().split("|")
    assert ok == "t", row
    return int(ver)


def check(old, new, container, password, source_label="1.0.0", expected_old_schema=18):
    prefix = ["docker", "exec", container] if container else []
    wait(lambda: subprocess.call([*prefix, "pg_isready", "-h", "127.0.0.1", "-U", "postgres"],
                                 stdout=subprocess.DEVNULL) == 0)
    for db in ("upgrade", "restore"):
        command(*prefix, "createdb", "-U", "postgres", db)
    with backend(old, container, password, "upgrade") as api:
        ws = api("workspace")
        original = api("workspace/preferences", "PUT",
                       {**ws["preferences"], "goal": "Árboles 🌲", "minutes": 42}, ws)
        practice = api("sessions", "POST", {"problemId": 116, "goal": "Práctica", "minutes": 25}, original)
        for language in ("JAVA", "C", "CPP"):
            code = {"code": f"// sesión 🌲 {language}\r\n", "language": language}
            api(f"problems/116/draft?language={language}", "PUT", {**code, "version": None}, original)
            revision = api("problems/116/revisions", "POST", {**code, "name": "Versión 1"}, original)
        api("problems/116/official", "POST", {"revisionId": revision["id"], "verdict": "AC",
                                              "date": date.today().isoformat(), "reference": "Sintética",
                                              "clientOperationId": str(uuid.uuid4()), "sessionId": practice["id"]}, original)
        api(f"sessions/{practice['id']}", "PUT", {**code, "reflection": "Prueba de actualización",
                                                  "autonomous": False, "scheduleReview": True}, original)
        session = api("sessions", "POST", {"problemId": 621, "goal": "Repaso", "minutes": 25, "review": True}, original)
        api(f"sessions/{session['id']}/pause", "PUT", None, original)
        before = api("backup")
        assert len(before["tables"]["draft"]) >= 3 and before["tables"]["official_result"]
        assert before["tables"]["learning_observation"]
        model = adaptive(api)
        print(f"v{source_label}:", {k: len(v) for k, v in before["tables"].items() if v}, flush=True)
    assert flyway_version(prefix, "upgrade") == expected_old_schema
    dump = old.parent / "before.dump"
    with dump.open("xb") as stream:
        subprocess.run([*prefix, "pg_dump", "-U", "postgres", "-Fc", "upgrade"], stdout=stream, check=True)
    print("Backup PostgreSQL SHA-256:", hashlib.sha256(dump.read_bytes()).hexdigest())
    with backend(new, container, password, "upgrade") as api:
        assert api("workspace") == original
        after_upgrade = api("backup")
        compare(before, after_upgrade)
        assert adaptive(api) == model
        if expected_old_schema >= 19:
            assert any(r.get("close_fingerprint_v1") for r in after_upgrade["tables"]["official_result"])
        print(f"Actualización directa v{source_label}: misma generación, preferencias y tablas")
    assert flyway_version(prefix, "upgrade") > expected_old_schema
    with backend(new, container, password, "restore") as api:
        empty = api("workspace")
        restored = api("backup", "POST", before, empty)
        assert restored["generation"] not in (original["generation"], empty["generation"])
        compare(before, api("backup"))
        assert adaptive(api) == model
        print(f"Importación en base vacía desde v{source_label}: generación renovada y contenido equivalente")
    command(*prefix, "createdb", "-U", "postgres", "rollback")
    restore = ["docker", "exec", "-i", container] if container else []
    with dump.open("rb") as stream:
        subprocess.run([*restore, "pg_restore", "-U", "postgres", "--exit-on-error", "-d", "rollback"],
                       stdin=stream, check=True)
    with backend(old, container, password, "rollback") as api:
        assert api("workspace") == original
        compare(before, api("backup"))
        assert adaptive(api) == model
        print(f"Rollback: v{source_label} (V{expected_old_schema}) sobre copia restaurada, generación, tablas y aprendizaje verificados")
    assert flyway_version(prefix, "rollback") == expected_old_schema


def compare(before, after):
    assert before["settings"] == after["settings"] and before["version"] == after["version"]
    assert before["tables"].keys() == after["tables"].keys()
    for name, rows in before["tables"].items():
        def normalized(values):
            return sorted(json.dumps(row, sort_keys=True) for row in values)
        assert normalized(rows) == normalized(after["tables"][name]), name


def guest_check(old, new, secret, source_label="1.0.0", expected_old_schema=18):
    # Separate from both the installed application's cluster and the host.
    pg = Path("/usr/lib/postgresql/17/bin")
    data = old.parent / "cluster"
    password = old.parent / "password"
    password.write_text(secret + "\n")
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = str(sock.getsockname()[1])
    os.environ.update(PGHOST="127.0.0.1", PGPORT=port, PGUSER="postgres", PGPASSWORD=secret)
    command(pg / "initdb", "-D", data, "-U", "postgres", "-A", "scram-sha-256",
            "--pwfile", password, "--locale=C.UTF-8")
    password.unlink()
    command(pg / "pg_ctl", "-D", data, "-l", old.parent / "postgres.log",
            "-o", f"-p {port} -h 127.0.0.1 -c unix_socket_directories=''", "-w", "start")
    try:
        check(old, new, None, secret, source_label, expected_old_schema)
    finally:
        command(pg / "pg_ctl", "-D", data, "-m", "fast", "-w", "stop")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("old", type=Path)
    parser.add_argument("new", type=Path)
    parser.add_argument("--guest", action="store_true", help="Use a temporary PostgreSQL cluster in the disposable guest")
    args = parser.parse_args()
    old_digest = hashlib.sha256(args.old.read_bytes()).hexdigest()
    assert old_digest in BY_SHA256, f"Versión histórica no reconocida: {old_digest}"
    source_label, expected_old_schema = BY_SHA256[old_digest]
    if not __debug__ or (args.guest and os.getuid() == 0):
        raise SystemExit("Require assertions and a non-root disposable guest user")
    with tempfile.TemporaryDirectory(prefix="Algora actualización ñ ") as directory:
        jars = []
        for index, archive in enumerate((args.old, args.new)):
            with tarfile.open(archive) as tar:
                item, = [entry for entry in tar if entry.isfile() and entry.name.endswith("/backend/algora.jar")]
                jar = Path(directory) / f"versión {index}.jar"
                jar.write_bytes(tar.extractfile(item).read())
                jars.append(jar)
        secret = secrets.token_hex(32)
        if args.guest:
            guest_check(*jars, secret, source_label, expected_old_schema)
            raise SystemExit(0)
        container = command("docker", "run", "--rm", "-d", "--tmpfs", "/var/lib/postgresql/data",
                            "-e", f"POSTGRES_PASSWORD={secret}", "-p", "127.0.0.1::5432", POSTGRES)
        try:
            check(*jars, container, secret, source_label, expected_old_schema)
        finally:
            command("docker", "rm", "-f", container)
