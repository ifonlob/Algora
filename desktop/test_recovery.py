"""Cortes bruscos sobre archivos reales. Los servicios se sustituyen en esta matriz."""
import contextlib
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
import tarfile
import tempfile
import threading
import unittest
from unittest.mock import patch
import zipfile

import algora


def fixture(home, number):
    version = f"1.2.0-desktop.{number}"
    file = home / f"algora-{version}.tar.gz"
    jar = io.BytesIO()
    with zipfile.ZipFile(jar, "w") as archive:
        archive.writestr("BOOT-INF/classes/db/migration/V23__test.sql", "select 1")
    files = {"backend/algora.jar": jar.getvalue(), "CHANGELOG.md": version.encode(),
             "compose.yaml": b"{}", "runner/server.py": b"", "frontend/index.html": b"test"}
    files["SHA256SUMS"] = "".join(f"{hashlib.sha256(data).hexdigest()}  ./{name}\n"
                                  for name, data in files.items()).encode()
    with tarfile.open(file, "w:gz") as archive:
        for name, data in files.items():
            info = tarfile.TarInfo(f"algora-{version}/{name}")
            info.size = len(data)
            archive.addfile(info, io.BytesIO(data))
    return file, dict(version=version, digest=hashlib.sha256(file.read_bytes()).hexdigest(), db="retolab")


def crash(child):
    pid = os.fork()
    if pid == 0:
        try:
            child()
        finally:
            os._exit(22)
    _, status = os.waitpid(pid, 0)
    assert os.waitstatus_to_exitcode(status) == 91, status


class Recovery(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.home = Path(temp.name)
        env = patch.dict(os.environ, {"HOME": temp.name, "PATH": "/usr/bin:/bin"}, clear=True)
        env.start()
        self.addCleanup(env.stop)
        self.d = algora.Desktop()
        self.file, self.old = fixture(self.home, 1)
        self.next_file, self.new = fixture(self.home, 2)

    def install(self):
        self.d.install([self.file, self.old["digest"]])

    def test_install_cutpoints(self):
        d = self.d
        checkpoints = [d.base / (self.old["digest"]+".tar.gz"), d.config / self.old["digest"],
                       d.committed, d.current, d.bin / "algora.py", d.data / "applications/algora.desktop",
                       d.config / "registered.json"]
        for point in checkpoints:
            with self.subTest(point=point):
                original = algora.write
                def stop(path, *args):
                    original(path, *args)
                    if path == point:
                        os._exit(91)
                def child():
                    with patch("algora.write", stop):
                        self.install()
                crash(child)
        self.install()
        d.select_release(d.selected())
        self.assertEqual(self.old, d.selected())
        self.assertTrue(os.access(d.bin / "algora.py", os.X_OK))

    def test_activation_cutpoints(self):
        self.install()
        d = self.d
        d.unpack(self.next_file, self.new["version"], self.new["digest"])
        for backward in (False, True):
            for phase in ("database", "origin", "json", "dump", "create", "restore",
                          "compare", "migration", "health", "shutdown", "commit", "mirror"):
                with self.subTest(backward=backward, phase=phase):
                    old, new = (self.new, self.old) if backward else (self.old, self.new)
                    d.commit_release(old)

                    def child():
                        def cut(name, result=None):
                            if name == phase:
                                os._exit(91)
                            return result

                        @contextlib.contextmanager
                        def server():
                            cut("origin" if d.db == "retolab" else "migration")
                            yield
                            if d.db != "retolab":
                                cut("shutdown")

                        original = algora.write
                        def publish(path, *args):
                            if path == d.committed:
                                cut("commit")
                            if path == d.current:
                                cut("mirror")
                            original(path, *args)

                        def postgres(cmd, *args, **kwargs):
                            if cmd == "pg_dump":
                                kwargs["stdout"].write(b"test")
                                cut("dump")
                            else:
                                cut("restore")

                        d.database = lambda: cut("database", contextlib.nullcontext())
                        d.server = server
                        d.busy = lambda: False
                        d.identity = lambda db: dict(generation="test", version=23)
                        d.api = lambda route: cut("json" if route == "backup" else "health",
                                                  dict(generation="test", tables={}))
                        d.inventory = lambda: dict(identity=d.identity(d.db))
                        d.sql = lambda db, sql: cut("create" if "CREATE" in sql else "read", "t")
                        d.postgres = lambda cmd, *args, **kw: None if "--list" in args else postgres(cmd, *args, **kw)
                        d.contents = lambda db: cut("compare", "test")
                        with patch("algora.write", publish):
                            d.activate(old, new, rollback=backward)
                    crash(child)
                    restarted = algora.Desktop()
                    restarted.install([])
                    expected = new if phase == "mirror" else old
                    self.assertEqual(restarted.selected()["digest"], expected["digest"])
                    self.assertEqual(json.loads(d.current.read_bytes()), restarted.selected())
                    self.assertEqual(restarted.selected()["db"] == "retolab", phase != "mirror")

    def test_exclusion_between_processes(self):
        with self.d.lock():
            for _ in range(4):
                def other():
                    try:
                        self.install()
                    except BlockingIOError:
                        os._exit(91)
                crash(other)
        self.assertFalse(self.d.current.exists())
        self.install()

    def test_config_permissions(self):
        p = self.d.config / "installation"
        p.chmod(0o644)
        with self.assertRaises(RuntimeError):
            algora.Desktop()
        p.chmod(0o600)
        self.d.base.chmod(0o755)
        with self.assertRaises(RuntimeError):
            algora.Desktop()

    def test_symlink_and_lock(self):
        target = self.home / "other"
        target.write_text("unchanged")
        (self.d.base / "session.lock").symlink_to(target)
        with self.assertRaises(OSError):
            self.install()
        self.assertEqual(target.read_text(), "unchanged")

    def test_repair_after_quarantine(self):
        self.install()
        d = self.d
        d.select_release(self.old)
        (d.root / "runner/server.py").write_text("unexpected")
        original = algora.write

        def stop(path, *args):
            if path.name == self.old["digest"]:
                os._exit(91)
            original(path, *args)

        def child():
            with patch("algora.write", stop):
                d.action("repair")
        crash(child)
        self.assertFalse(d.root.exists())
        algora.Desktop().action("repair")
        self.assertEqual((d.root / "runner/server.py").read_text(), "")

    def test_bad_cache_no_replacement(self):
        self.install()
        d = self.d
        (d.base / (self.old["digest"]+".tar.gz")).write_bytes(b"modified")
        with self.assertRaisesRegex(RuntimeError, "SHA"):
            d.action("repair")
        d.select_release(d.selected())

    def test_wrong_project(self):
        self.install()
        algora.write(self.d.config / "installation", b"0"*64)
        with self.assertRaises(RuntimeError):
            algora.Desktop().selected()

    def test_missing_commit_rejects_stale_replica(self):
        self.install()
        self.d.committed.unlink()
        with self.assertRaisesRegex(RuntimeError, "committed"):
            self.d.selected()

    def test_interrupted_drain_keeps_lease(self):
        self.install()
        d = self.d
        d.select_release(d.selected())
        with patch("algora.sp.Popen") as popen, patch("algora.free"), \
                patch.object(d, "healthy", return_value=True), patch("algora.listening", return_value=True), \
                patch.object(d, "busy", side_effect=InterruptedError):
            popen.return_value.pid = os.getpid()
            popen.return_value.poll.return_value = None
            with self.assertRaises(InterruptedError), d.server():
                pass
            self.assertTrue(d.lease.exists())
            popen.return_value.terminate.assert_not_called()

    def test_browser_lock(self):
        self.install()
        lock = self.d.profile / "SingletonLock"
        lock.symlink_to(f"{algora.socket.gethostname()}-{os.getpid()}")
        with self.assertRaisesRegex(RuntimeError, "ocupado"):
            self.d.action("open")
        lock.unlink()
        lock.symlink_to(f"{algora.socket.gethostname()}-99999999")
        with patch.object(self.d, "launch") as launch:
            self.d.action("open")
            launch.assert_called_once()
            self.assertFalse(lock.is_symlink())

    def test_cancel_before_activation(self):
        self.install()
        cancel = threading.Event()
        cancel.set()
        with self.assertRaises(InterruptedError):
            algora.Desktop(cancel).activate(self.old, self.new)
        self.assertEqual(self.d.selected(), self.old)

    def test_no_redirect(self):
        for url in ("http://github.com/x", "https://other.invalid", "https://github.com@other.invalid/"):
            with self.assertRaises(RuntimeError):
                algora.ReleaseRedirect().redirect_request(None, None, 302, "", {}, url)
        with self.assertRaises(RuntimeError):
            algora.LocalOnly().redirect_request()

    def test_damaged_binary_with_pending_database(self):
        self.install()
        d = self.d
        d.select_release(self.old)
        (d.root / "backend/algora.jar").unlink()
        algora.write(d.config / "recovery.yaml", b"{}")
        algora.write(d.db_intent, json.dumps(dict(project=d.env["COMPOSE_PROJECT_NAME"], owns_db=True,
                     digest=hashlib.sha256(b"{}").hexdigest())).encode())
        algora.write(d.cluster, b"123")
        with patch.object(d, "compose") as command, patch.object(d, "sql", return_value="456"):
            command.return_value.stdout = b"other"
            with self.assertRaisesRegex(RuntimeError, "distinto"):
                d.action("repair")
            self.assertEqual(command.call_count, 1)
            self.assertTrue(d.db_intent.exists())
        with patch.object(d, "compose") as command, patch.object(d, "sql", return_value="123"):
            command.return_value.stdout = b"original"
            d.action("repair")
            command.assert_called_with("stop", "db")
        d.validate(d.root)

    def test_missing_both_selectors(self):
        self.install()
        self.d.current.unlink()
        self.d.committed.unlink()
        with self.assertRaisesRegex(RuntimeError, "selectores"):
            self.install()
        self.assertFalse(self.d.current.exists())

    def test_uat_reconcile_after_commit(self):
        import acceptance_upgrade as upgrade
        import shutil
        self.install()
        d = self.d
        kit = shutil.copytree(d.bin, self.home/"kit")
        d.unpack(self.next_file, self.new["version"], self.new["digest"])
        d.commit_release(dict(self.new, db="stage_1234567890abcdef"))
        confirmed = d.committed.read_bytes()
        d.current.unlink()
        (d.bin/"algora.py").unlink()
        (d.base/self.new["digest"]/"backend/algora.jar").unlink()
        entry = self.home/"uat.desktop"
        with patch.object(upgrade, "VERSION", self.new["version"]), \
                patch.object(upgrade, "RELEASE", self.new["digest"]), \
                patch.object(upgrade.uat, "entries", return_value=[(entry, "UAT")]):
            upgrade.recover(d, kit, self.next_file)
        self.assertEqual(confirmed, d.committed.read_bytes())
        self.assertEqual(entry.read_text(), "UAT")
        d.validate(d.root)

    def test_channel_after_manual_rollback(self):
        self.install()
        self.d.commit_release(dict(self.old, highest="1.4.0"))
        with patch.object(self.d, "latest", return_value=("1.3.0", {})), \
                self.assertRaisesRegex(RuntimeError, "Retroceso"):
            self.d.check(True)

    def test_preexisting_postgres_and_damaged_jar(self):
        self.install()
        d = self.d
        d.select_release(self.old)
        nonce = "only-this-test"
        algora.write(d.cluster, b"123")
        with subprocess.Popen(["sleep", "60"], cwd=d.root, env=dict(ALGORA_DESKTOP_OWNER=nonce)) as child:
            try:
                with patch.object(d, "compose") as command, patch("algora.free"), \
                        patch.object(d, "sql", side_effect=["0", "123", "123", "t"]), patch.object(d, "busy", return_value=False):
                    command.return_value.stdout = b"existing"
                    with d.database():
                        lease = dict(self.old, project=d.env["COMPOSE_PROJECT_NAME"], nonce=nonce, owns_db=False,
                                     children=[dict(pid=child.pid, stamp=algora.process_stamp(child.pid))])
                        algora.write(d.lease, json.dumps(lease).encode())
                        (d.root / "backend/algora.jar").unlink()
                    d.action("repair")
                    self.assertEqual(child.wait(timeout=2), -15)
                    self.assertEqual(command.call_count, 2)
                    self.assertEqual(command.call_args.args[0], "ps")
                    d.validate(d.root)
            finally:
                child.terminate()

    def test_gate_parent_failure(self):
        self.install()
        d = self.d
        d.select_release(self.old)
        real = subprocess.Popen
        children = []
        def watch(command, **kwargs):
            marker = self.home / "should-not-run"
            command = command[:5] + ["/usr/bin/touch", str(marker)]
            children.append(real(command, **kwargs))
            return children[-1]
        with patch("algora.sp.Popen", watch), patch("algora.free"), \
                patch("algora.write", side_effect=OSError("disk")):
            with self.assertRaises(OSError), d.server():
                pass
        self.assertEqual(children[0].wait(timeout=3), 1)
        self.assertFalse((self.home / "should-not-run").exists())

    def test_no_default_network(self):
        with patch("algora.fetch", side_effect=AssertionError):
            self.install()
            self.d.periodic()
            self.d.action("repair")

    def test_drain_reentry(self):
        d = self.d
        reopened = []
        def request(_):
            d.action("open")
        with d.lock(), patch.object(d, "busy", side_effect=[True, True, False]), \
                patch("algora.time.sleep", request):
            d.drain(lambda: reopened.append(True))
        self.assertEqual(reopened, [True])
        self.assertFalse(d.draining.exists())

    def test_child_signal(self):
        with subprocess.Popen(["sleep", "60"]) as unrelated:
            try:
                with patch("algora.free"), patch.object(self.d, "healthy", return_value=True), \
                        patch("algora.listening", return_value=True), patch.object(self.d, "busy", return_value=False):
                    original = subprocess.Popen
                    children = []
                    def start(*args, **kwargs):
                        proc = original(["sleep", "60"])
                        children.append(proc)
                        return proc
                    self.d.root = self.home
                    self.d.db = "retolab"
                    with patch("algora.sp.Popen", start), self.assertRaises(InterruptedError):
                        with self.d.server():
                            raise InterruptedError
                    self.assertEqual([p.returncode for p in children], [-15, -15])
                    self.assertIsNone(unrelated.poll())
            finally:
                unrelated.terminate()

    def test_deferred_recovery(self):
        self.install()
        d = self.d
        d.select_release(d.selected())
        children = []
        original = subprocess.Popen

        def start(command, **kwargs):
            proc = original(["sleep", "180"], **kwargs)
            children.append(proc)
            return proc

        try:
            with patch("algora.sp.Popen", start), patch("algora.free"), \
                    patch.object(d, "healthy", return_value=True), patch("algora.listening", return_value=True), \
                    patch.object(d, "busy", return_value=True), patch("algora.time.monotonic", side_effect=[0, 61]):
                with self.assertRaises(algora.Deferred), d.server():
                    pass
            self.assertTrue(d.lease.exists())
            algora.write(d.cluster, b"123")
            with patch.object(d, "sql", side_effect=["123", "t"]), patch.object(d, "busy", return_value=True):
                with self.assertRaisesRegex(RuntimeError, "activa"):
                    d.recover_services()
            self.assertTrue(all(c.poll() is None for c in children))
            with patch.object(d, "sql", side_effect=["123", "t"]), patch.object(d, "busy", return_value=False):
                d.recover_services()
            self.assertFalse(d.lease.exists())
            self.assertEqual([p.wait(timeout=2) for p in children], [-15, -15])
        finally:
            for child in children:
                if child.poll() is None:
                    child.terminate()
                child.wait()

    def test_foreign_process_rejected(self):
        self.install()
        d = self.d
        with subprocess.Popen(["sleep", "60"]) as other:
            try:
                lease = dict(self.old, project=d.env["COMPOSE_PROJECT_NAME"], nonce="other", owns_db=False,
                             children=[dict(pid=other.pid, stamp=algora.process_stamp(other.pid))])
                algora.write(d.lease, json.dumps(lease).encode())
                with self.assertRaisesRegex(RuntimeError, "identidad"):
                    d.recover_services()
                self.assertIsNone(other.poll())
            finally:
                other.terminate()


if __name__ == "__main__":
    unittest.main()
