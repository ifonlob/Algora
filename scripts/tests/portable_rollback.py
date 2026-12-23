"""Disposable PostgreSQL + released JARs. Only the guest service manager is simulated."""
import argparse
import hashlib
import os
from pathlib import Path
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

PREVIOUS = {"1.0.0": upgrade.OLD, "1.1.0": "f55f8ec5f2048611900b5273f59593d6ae8fbfc1246a21a9103829f3db0cb0b2"}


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


def exercise(base, old, new, container, password):
    def backend(binary):
        return upgrade.backend(base / binary / "backend/algora.jar", container, password, "algora")

    def pg(*args, **kwargs):
        return subprocess.run(["docker", "exec", "-i", container, *args], check=True, **kwargs)

    upgrade.wait(lambda: subprocess.call(["docker", "exec", container, "pg_isready", "-h", "127.0.0.1",
                                          "-U", "postgres"], stdout=subprocess.DEVNULL) == 0)
    pg("createuser", "-U", "postgres", "algora")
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
                    CREATE FUNCTION interrupt() RETURNS event_trigger LANGUAGE plpgsql AS
                    $$ BEGIN RAISE EXCEPTION 'injected ALTER TABLE failure'; END $$;
                    CREATE EVENT TRIGGER fail_ddl ON ddl_command_end
                    WHEN TAG IN ('ALTER TABLE') EXECUTE FUNCTION interrupt()""")
                try:
                    with backend(new):
                        raise RuntimeError("unexpected startup")
                except AssertionError:
                    assert self.identity("algora")["version"] == 18
                    raise OSError("migration") from None
            with backend(binary) as api:
                assert api("workspace") == ws
                upgrade.compare(before, api("backup"))
                assert upgrade.adaptive(api) == model
                assert self.identity("algora")["version"] == (18 if binary == old else 19)
                if binary == new and self.fault:
                    if self.fault == "generation":
                        return str(uuid.uuid4())
                    raise OSError("after migration")
                return api("workspace")["generation"]

    guest = Guest(base, base / "unit")
    original = guest.identity("algora")
    assert original["version"] == 18
    for fault in ("dump", "truncated", "migration", "after", "generation", "restore", "old-health", "kill", ""):
        guest.fault = fault
        if fault == "kill":
            pid = os.fork()
            if not pid:
                guest.install(new, "2" * 64, base)
                os._exit(1)
            assert os.waitpid(pid, 0)[1] == 79 << 8
        else:
            try:
                guest.install(new, "2" * 64, base)
            except (OSError, RuntimeError, subprocess.CalledProcessError) as error:
                assert fault, error
                print("Injected:", fault, error)
            else:
                assert not fault
        if fault in ("restore", "old-health", "kill"):
            assert guest.pending.exists()
            if fault != "kill":
                assert not guest.running
            guest.fault = ""
            guest.recover()
        assert not guest.pending.exists() and guest.running
        assert os.readlink(base / "current") == (old if fault else new)
        assert guest.identity("algora")["version"] == (18 if fault else 19)
        print("PASS", fault or "retry/upgrade", guest.identity("algora"), flush=True)
    assert guest.identity("algora")["oid"] != original["oid"]
    assert list(base.glob("backup-*.dump"))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("old", type=Path)
    parser.add_argument("new", type=Path)
    args = parser.parse_args()
    if not __debug__:
        parser.error("Enable assertions")
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        previous = extract(args.old, root)
        assert previous in PREVIOUS.values()
        candidate = extract(args.new, root)
        print("Testing", previous, "->", candidate, flush=True)
        secret = secrets.token_hex(32)
        cid = upgrade.command("docker", "run", "--rm", "-d", "--tmpfs", "/var/lib/postgresql/data",
                              "-e", f"POSTGRES_PASSWORD={secret}", "-p", "127.0.0.1::5432", upgrade.POSTGRES)
        try:
            exercise(root, previous, candidate, cid, secret)
        finally:
            upgrade.command("docker", "rm", "-f", cid)
