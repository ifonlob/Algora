import hashlib
import io
import json
import os
from pathlib import Path
import socket
import subprocess
import tarfile
import tempfile
import unittest
from unittest.mock import patch

import algora as app


class Desktop(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.home = Path(tmp.name)
        env = patch.dict(os.environ, {"HOME": tmp.name, "PATH": "/usr/bin:/bin",
                                      "RETOLAB_JUDGE_LOOKUP_ENABLED": "true"}, clear=True)
        env.start()
        self.addCleanup(env.stop)
        self.d = app.Desktop()

    def test_isolation(self):
        self.assertNotIn("RETOLAB_JUDGE_LOOKUP_ENABLED", self.d.env)
        self.assertEqual(self.d.env["RETOLAB_LOAD_SAMPLES"], "false")
        self.assertEqual(self.d.env["RETOLAB_API_PORT"], "18741")
        self.assertNotEqual(self.d.env["COMPOSE_PROJECT_NAME"], "retolab")
        self.assertEqual(app.Desktop().env["COMPOSE_PROJECT_NAME"], self.d.env["COMPOSE_PROJECT_NAME"])
        with self.d.lock(), self.assertRaises(BlockingIOError):
            with app.Desktop().lock():
                self.fail()

    def test_port(self):
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            with self.assertRaisesRegex(RuntimeError, "Puerto"):
                app.free(sock.getsockname()[1])

    def test_archive(self):
        file = self.home / "a.tar.gz"
        with tarfile.open(file, "w:gz") as tar:
            entry = tarfile.TarInfo("../outside")
            entry.size = 1
            tar.addfile(entry, io.BytesIO(b"x"))
        with self.assertRaisesRegex(RuntimeError, "SHA"):
            self.d.unpack(file, "1.2.0", "0"*64)
        with self.assertRaisesRegex(RuntimeError, "Ruta"):
            self.d.unpack(file, "1.2.0", hashlib.sha256(file.read_bytes()).hexdigest())

    def test_channel(self):
        self.assertGreater(app.version("1.10.0"), app.version("1.9.9"))
        for invalid in ("develop", "1.2.0-rc", "../x", "1.2.0+build"):
            with self.assertRaises(RuntimeError):
                app.version(invalid)

    def test_offline(self):
        with patch("algora.fetch", side_effect=OSError("offline")):
            with self.assertRaises(OSError):
                self.d.latest()
        self.assertFalse(self.d.current.exists())

    def test_registration(self):
        self.d.register()
        self.d.register()
        for path in (self.d.data / "applications").glob("*.desktop"):
            subprocess.run(["desktop-file-validate", path], check=True)
        self.d.register(remove=True)
        self.assertTrue((self.d.config / "installation").exists())
        self.assertFalse((self.d.bin / "algora.py").exists())

    def test_foreign_desktop_entry(self):
        self.d.register()
        f = self.d.data / "applications/algora.desktop"
        f.write_text("externo")
        with self.assertRaisesRegex(RuntimeError, "ajeno"):
            self.d.register(remove=True)
        self.assertEqual(f.read_text(), "externo")

    def test_tampering(self):
        root = self.d.base / ("1" * 64)
        root.mkdir()
        (root / "SHA256SUMS").write_text("")
        (root / ".env").write_text("RETOLAB_API_PORT=12345")
        with self.assertRaisesRegex(RuntimeError, "alterada"):
            self.d.validate(root)

    def test_failure_to_start(self):
        self.d.root = self.home
        self.d.db = "retolab"
        with patch("algora.sp.Popen") as popen, patch("algora.free"):
            popen.return_value.pid = os.getpid()
            popen.return_value.poll.return_value = 1
            with self.assertRaisesRegex(RuntimeError, "arranque"):
                with self.d.server():
                    self.fail()
            self.assertEqual(popen.return_value.wait.call_count, 2)

    def test_signature_and_ci(self):
        key = self.home / "temp"
        doc = self.home / "doc"
        subprocess.run(["openssl", "genpkey", "-algorithm", "Ed25519", "-out", key], check=True)
        subprocess.run(["openssl", "pkey", "-in", key, "-pubout",
                        "-out", self.d.config / "release.pub"], check=True)
        (self.d.config / "release.pub").chmod(0o600)
        digest = "f"*64
        pub = self.d.config/"release.pub"
        self.d.trust("pin", app.public_key(pub)[1], pub, "1.2.0", digest)
        sha = "a"*40
        doc.write_text(json.dumps(dict(certified=True, version="1.2.0", repository=app.REPO,
                                       desktop_protocol=1, platform="linux-x86_64", report_sha256=sha[:1]*64,
                                       commit=sha, run=12, sha256=digest, kit_sha256="c"*64,
                                       artifact_sha256="b"*64)))
        sig = subprocess.check_output(["openssl", "pkeyutl", "-sign", "-rawin", "-inkey", key, "-in", doc])
        run = dict(id=12, path=".github/workflows/release.yml", event="push", head_branch="v1.2.0",
                   head_sha=sha, status="completed", conclusion="success", repository=dict(full_name=app.REPO))
        release = dict(tag_name="v1.2.0", draft=False, prerelease=False,
                       assets=[dict(name="algora-1.2.0.tar.gz", digest="sha256:" + digest),
                               dict(name="desktop-kit.tgz", digest="sha256:" + "c"*64)])
        with patch("algora.fetch", side_effect=[doc.read_bytes()+b" ", sig]):
            with self.assertRaises(subprocess.CalledProcessError):
                self.d.verified("1.2.0", release)
        with patch("algora.fetch", side_effect=[doc.read_bytes(), sig, json.dumps(dict(run, conclusion="failure"))]):
            with self.assertRaisesRegex(RuntimeError, "CI"):
                self.d.verified("1.2.0", release)
        listing = json.dumps(dict(total_count=0, artifacts=[]))
        with patch("algora.fetch", side_effect=[doc.read_bytes(), sig, json.dumps(run), listing, b"alterado"]):
            with self.assertRaisesRegex(RuntimeError, "SHA"):
                self.d.verified("1.2.0", release)
        (self.home / "CHANGELOG.md").write_text(f"# Algora 1.2.0\n\nRevisión: {sha}.")
        with patch("algora.fetch", side_effect=[doc.read_bytes(), sig, json.dumps(run), listing, b"tar"]), \
             patch.object(self.d, "unpack", return_value=self.home):
            self.assertEqual(self.d.verified("1.2.0", release)["digest"], digest)

    def test_candidate_promotion(self):
        self.d.commit_release(dict(version="1.2.0-desktop.1"))
        with patch.object(self.d, "latest", return_value=("1.2.0", {"body": "Novedad"})):
            self.assertIn("Novedad", self.d.check())

    def test_critical(self):
        self.d.db = "retolab"
        with patch.object(self.d, "sql", side_effect=["f", "t", "t"]):
            self.assertTrue(self.d.busy())

    def test_interrupted_check_does_not_launch(self):
        self.d.commit_release(dict(version="1.2.0"))
        (self.d.config / "release.pub").touch()
        (self.d.config / "automatic").touch()
        with patch.object(self.d, "check", side_effect=InterruptedError):
            with self.assertRaises(InterruptedError):
                self.d.periodic()

    def test_remove_broken_installation(self):
        self.d.register()
        self.d.current.write_bytes(b"corrupt")
        self.d.action("uninstall")
        self.assertTrue(self.d.current.exists())

    def test_shutdown_timeout(self):
        self.d.root = self.home
        self.d.db = "retolab"
        with patch("algora.sp.Popen") as popen, patch("algora.free"):
            child = popen.return_value
            child.pid = os.getpid()
            child.poll.side_effect = [1, None, None, -9, -15]
            child.wait.side_effect = [subprocess.TimeoutExpired("backend", 45), 0, 0]
            with self.assertRaisesRegex(RuntimeError, "arranque"):
                with self.d.server():
                    self.fail()
            child.kill.assert_called_once()


if __name__ == "__main__":
    unittest.main()
