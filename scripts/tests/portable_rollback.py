"""Disposable PostgreSQL + released JARs. Only the guest service manager is simulated."""
import argparse
import contextlib
import hashlib
import io
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import tarfile
import tempfile
import uuid
from datetime import date

ROOT = Path(__file__).resolve().parents[2]
sys.path[:0] = [str(ROOT / "scripts/ci"), str(ROOT / "scripts/portable")]
import activate
import upgrade

PREVIOUS = {ver: sha for ver, (sha, _) in upgrade.PUBLISHED.items()}
CANDIDATE_VERSION = max(
    int(match.group(1))
    for path in (ROOT / "backend/src/main/resources/db/migration").glob("V*__*.sql")
    if (match := re.match(r"^V(\d+)__", path.name))
)


def extract(archive, base):
    digest = hashlib.sha256(archive.read_bytes()).hexdigest()
    with tarfile.open(archive) as tar:
        entry, = [e for e in tar if e.name.endswith("/backend/algora.jar")]
        jar = base / digest / "backend/algora.jar"
        jar.parent.mkdir(parents=True)
        jar.write_bytes(tar.extractfile(entry).read())
    return digest


def seed(api):
    ws = api("workspace")
    ws = api("workspace/preferences", "PUT", {**ws["preferences"], "minutes": 42}, ws)
    practice = api("sessions", "POST", {"problemId": 116, "goal": "Práctica", "minutes": 25}, ws)
    code = {"code": "// árbol 🌲\r\n", "language": "CPP"}
    api("problems/116/draft?language=CPP", "PUT", {**code, "version": None}, ws)
    rev = api("problems/116/revisions", "POST", {**code, "name": "Versión 1"}, ws)
    api("problems/116/official", "POST", {"revisionId": rev["id"], "verdict": "AC",
        "date": date.today().isoformat(), "reference": "Sintética", "clientOperationId": str(uuid.uuid4()),
        "sessionId": practice["id"]}, ws)
    api(f"sessions/{practice['id']}", "PUT", {**code, "reflection": "Prueba de actualización",
        "autonomous": False, "scheduleReview": True}, ws)
    backup = api("backup")
    assert all(backup["tables"][t] for t in ("draft", "revision", "official_result", "practice_session",
                                            "learning_observation"))
    return ws, backup, upgrade.adaptive(api)


def exercise(base, old, new, container, password, source_version, target_version=CANDIDATE_VERSION):
    def backend(binary):
        return upgrade.backend(base / binary / "backend/algora.jar", container, password, "algora", user="algora")

    def pg(*args, **kwargs):
        return subprocess.run(["docker", "exec", "-i", "-u", "postgres", container, *args], check=True, **kwargs)

    upgrade.wait(lambda: subprocess.call(["docker", "exec", container, "pg_isready", "-h", "127.0.0.1",
                                          "-U", "postgres"], stdout=subprocess.DEVNULL) == 0)
    pg("psql", "-Xq", "-v", "ON_ERROR_STOP=1", input=f"CREATE ROLE algora LOGIN PASSWORD '{password}'".encode())
    pg("createdb", "-U", "postgres", "-O", "algora", "algora")
    with backend(old) as api:
        ws, before, model = seed(api)
    (base / "current").symlink_to(old)
    (base / "jdk").symlink_to("1" * 64)
    for name in ("unit", "control", "next-unit", "run.sh"):
        (base / name).write_text(name)

    class Guest(activate.Installer):
        fault = ""
        running = False
        migrated = False

        def postgres(self, *args, **kwargs):
            if args[0] == "pg_dump" and self.fault == "dump":
                raise OSError("dump")
            if args[0] == "pg_restore" and self.fault == "truncated":
                kwargs["stdin"].seek(512)
            return pg(*args, **kwargs)

        def systemctl(self, action):
            assert action in ("stop", "daemon-reload")
            if action == "stop":
                self.running = False

        def swap(self, source, target):
            if self.fault == "restore" and source.startswith("algora_saved_"):
                raise OSError("restore")
            super().swap(source, target)
            if self.fault == "kill" and source.startswith("algora_stage_"):
                os._exit(79)
            if self.fault == "kill-restore" and source.startswith("algora_saved_"):
                os._exit(79)

        def start(self):
            binary = os.readlink(base / "current")
            self.running = True
            if binary == old:
                # This assertion is BEFORE starting the old backend.
                assert self.identity("algora") == original
                assert (base / "unit").read_text() == "unit"
                assert (base / "control").read_text() == "control"
                if self.fault == "old-health":
                    raise OSError("old-health")
            if binary == new and self.fault == "migration":
                self.sql("algora", """
                    CREATE SEQUENCE ddl_seen;
                    GRANT USAGE ON SEQUENCE ddl_seen TO algora;
                    CREATE FUNCTION interrupt() RETURNS event_trigger LANGUAGE plpgsql AS
                    $$ BEGIN
                        PERFORM nextval('ddl_seen');
                        RAISE EXCEPTION 'injected ALTER TABLE failure';
                    END $$;
                    CREATE EVENT TRIGGER fail_ddl ON ddl_command_end
                    WHEN TAG IN ('ALTER TABLE') EXECUTE FUNCTION interrupt()""")
                try:
                    with backend(new):
                        raise RuntimeError("unexpected startup")
                except AssertionError:
                    assert self.sql("algora", "SELECT is_called FROM ddl_seen") == "t"
                    assert self.identity("algora")["version"] == source_version
                    self.migrated = True
                    raise OSError("migration") from None
            with backend(binary) as api:
                assert api("workspace") == ws
                after_backup = api("backup")
                upgrade.compare(before, after_backup)
                assert upgrade.adaptive(api) == model
                assert self.identity("algora")["version"] == (source_version if binary == old else target_version)
                if binary == new and source_version >= 19:
                    assert any(r.get("close_fingerprint_v1") for r in after_backup["tables"]["official_result"])
                if binary == new:
                    self.migrated = True
                if binary == new and self.fault:
                    if self.fault == "generation":
                        return str(uuid.uuid4())
                    raise OSError("after migration")
                return api("workspace")["generation"]

    guest = Guest(base, base / "unit")
    original = guest.identity("algora")
    assert original["version"] == source_version, (original["version"], source_version)
    for fault in ("dump", "truncated", "migration", "after", "generation", "restore", "old-health",
                  "kill", "kill-restore", ""):
        guest.fault = fault
        guest.migrated = False
        if fault.startswith("kill"):
            pid = os.fork()
            if not pid:
                guest.install(new, "2" * 64, base)
                os._exit(1)
            assert os.waitpid(pid, 0)[1] == 79 << 8
        else:
            with contextlib.redirect_stderr(io.StringIO()) as messages:
                try:
                    guest.install(new, "2" * 64, base)
                except (OSError, RuntimeError, subprocess.CalledProcessError) as error:
                    assert fault, error
                    print("Injected:", fault, error)
                else:
                    assert not fault
            assert guest.migrated == (fault not in ("dump", "truncated"))
            if fault in ("restore", "old-health"):
                assert "Se recuperó" not in messages.getvalue() and "repite update" in messages.getvalue()
            elif fault:
                assert "Se recuperó" in messages.getvalue()
        if fault in ("restore", "old-health", "kill", "kill-restore"):
            assert guest.pending.exists()
            assert b"pendiente" in (base / "control").read_bytes()
            if not fault.startswith("kill"):
                assert not guest.running
            guest.fault = ""
            guest.recover()
        assert not guest.pending.exists() and guest.running
        assert os.readlink(base / "current") == (old if fault else new)
        assert guest.identity("algora")["version"] == (source_version if fault else target_version)
        print("PASS", fault or "retry/upgrade", guest.identity("algora"), flush=True)
    assert guest.identity("algora")["oid"] != original["oid"]
    backups = list(base.glob("backup-*.dump"))
    assert len(backups) == 9
    for dump in backups:
        assert dump.stat().st_mode & 0o077 == 0
        assert hashlib.sha256(dump.read_bytes()).hexdigest() == dump.with_suffix(".sha256").read_text().split()[0]


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("old", type=Path)
    parser.add_argument("new", type=Path)
    parser.add_argument("--target-version", type=int, default=CANDIDATE_VERSION)
    args = parser.parse_args()
    if not __debug__:
        parser.error("Enable assertions")
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        old_sha = hashlib.sha256(args.old.read_bytes()).hexdigest()
        assert old_sha in upgrade.BY_SHA256, f"SHA-256 histórico no reconocido: {old_sha}"
        source_label, source_version = upgrade.BY_SHA256[old_sha]
        previous = extract(args.old, root)
        candidate = extract(args.new, root)
        print(f"Testing v{source_label} (V{source_version}) {previous} -> V{args.target_version} {candidate}", flush=True)
        secret = secrets.token_hex(32)
        cid = upgrade.command("docker", "run", "--rm", "-d", "--tmpfs", "/var/lib/postgresql/data",
                              "-e", f"POSTGRES_PASSWORD={secret}", "-p", "127.0.0.1::5432", upgrade.POSTGRES)
        try:
            exercise(root, previous, candidate, cid, secret, source_version, args.target_version)
        finally:
            upgrade.command("docker", "rm", "-f", cid)
