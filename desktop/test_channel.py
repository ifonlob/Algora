"""Ataques simulados exclusivamente con claves efímeras y XDG desechable."""
import errno
import json
import os
from pathlib import Path
import subprocess as sp
import tarfile
import tempfile
import unittest
from unittest.mock import patch

import algora
from test_recovery import crash, fixture


class Channel(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.home = Path(temp.name)
        env = patch.dict(os.environ, {"HOME": temp.name, "PATH": "/usr/bin:/bin"}, clear=True)
        env.start()
        self.addCleanup(env.stop)
        self.d = algora.Desktop()
        file, self.old = fixture(self.home, 1)
        self.d.install([file, self.old["digest"]])
        self.file, self.next = fixture(self.home, 2)
        self.before = self.d.committed.read_bytes()

    def tearDown(self):
        self.assertEqual(self.d.committed.read_bytes(), self.before)
        self.d.select_release(self.old)

    def key(self, label):
        path = self.home/label
        # La privada de prueba solo circula por una tubería local.
        secret = sp.check_output(["openssl", "genpkey", "-algorithm", "Ed25519"])
        algora.write(path, sp.check_output(["openssl", "pkey", "-pubout"], input=secret))
        return algora.public_key(path)[1], path

    def test_root_ceremony(self):
        a, pa = self.key("first")
        b, pb = self.key("second")
        with self.assertRaises(RuntimeError):
            self.d.trust("pin", a, pb, "1.2.0", "b"*64)
        self.d.trust("pin", a, pa, "1.2.0", "b"*64)
        self.d.trusted("1.2.0")
        with self.assertRaises(RuntimeError):
            self.d.trusted("1.1.9")
        with self.assertRaises(RuntimeError):
            self.d.trust("rotate", b, pb, "1.1.9", "a"*64)
        algora.write(self.d.config/"release.pub", pb.read_bytes())
        with self.assertRaises(RuntimeError):
            self.d.trusted("1.2.1")
        self.d.trust("revoke", a)
        algora.write(self.d.config/"release.pub", pa.read_bytes())
        with self.assertRaises(RuntimeError):
            self.d.trusted("1.2.1")
        with self.assertRaises(RuntimeError):
            self.d.trust("rotate", a, pa, "1.2.1", "c"*64)
        self.d.trust("rotate", b, pb, "1.2.1", "c"*64)
        self.assertEqual(self.d.trusted("1.2.1")[1]["revoked"], [a])
        with self.assertRaises(RuntimeError):
            self.d.trust("pin", a, pa, "1.2.2", "d"*64)

    def test_interrupted_download(self):
        fingerprint, key = self.key("first")
        self.d.trust("pin", fingerprint, key, "1.2.0", "a"*64)
        release = dict(draft=False, prerelease=False, tag_name="v1.2.0")
        with patch("algora.fetch", side_effect=[json.dumps(release), b"{}", ConnectionResetError()]):
            with self.assertRaises(ConnectionResetError):
                self.d.action("update")

    def test_actual_extraction_cut(self):
        real = tarfile.TarFile.extract
        def partial(*args, **kwargs):
            real(*args, **kwargs)
            os._exit(91)
        def cut():
            with patch.object(tarfile.TarFile, "extract", partial):
                self.d.unpack(self.file, self.next["version"], self.next["digest"])
        crash(cut)
        self.assertFalse((self.d.base/self.next["digest"]).exists())
        self.d.unpack(self.file, self.next["version"], self.next["digest"])

    def test_no_space_or_access(self):
        for error in (OSError(errno.ENOSPC, "disk"), PermissionError(errno.EACCES, "permission")):
            with patch("algora.os.fsync", side_effect=error), self.assertRaises(OSError):
                self.d.commit_release(self.next)
            with patch("algora.os.replace", side_effect=error), self.assertRaises(OSError):
                self.d.unpack(self.file, self.next["version"], self.next["digest"])
        self.assertFalse(list(self.d.base.glob(".algora-*")))

    def test_concurrent_update(self):
        with self.d.lock():
            pid = os.fork()
            if not pid:
                try:
                    with patch("algora.fetch", side_effect=AssertionError):
                        algora.Desktop().action("update")
                except BlockingIOError:
                    os._exit(0)
                finally:
                    os._exit(1)
            self.assertEqual(os.waitpid(pid, 0)[1], 0)

    def test_space_preflight(self):
        self.d.select_release(self.old)
        with patch.object(self.d, "sql", return_value="5000"), patch.object(self.d, "postgres") as pg:
            pg.return_value.stdout = b"Filesystem blocks used available capacity mounted\nvolume 1024 900 124 90% /"
            with self.assertRaisesRegex(RuntimeError, "Espacio"):
                self.d.backup()
        self.assertFalse(list(self.d.state.glob("backup-*")))

    def test_replaced_cluster(self):
        with patch.object(self.d, "sql", side_effect=["123", "t", "123", "456"]):
            self.d.check_cluster()
            self.d.check_cluster()
            with self.assertRaisesRegex(RuntimeError, "distinto"):
                self.d.check_cluster()
        self.assertEqual(self.d.cluster.read_text(), "123")
        self.d.cluster.unlink()
        with self.assertRaisesRegex(RuntimeError, "identidad"):
            self.d.check_cluster()

    def test_backup_corruption(self):
        self.d.select_release(self.old)
        def pg(command, *args, **kw):
            if command == "pg_dump":
                kw["stdout"].write(b"test")
        with patch.object(self.d, "postgres", pg), patch.object(self.d, "api", return_value={"tables": {}}), \
                patch.object(self.d, "inventory", return_value={"identity": {}}), \
                patch.object(self.d, "identity", return_value={}):
            dump = self.d.backup()
            self.d.verified_backup(dump)
            dump.write_bytes(b"wrong")
            with self.assertRaisesRegex(RuntimeError, "alterada"):
                self.d.verified_backup(dump)
