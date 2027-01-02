import contextlib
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

    def test_browser_isolation(self):
        self.d.url = "http://127.0.0.1:18741"
        self.assertEqual(self.d.bridge_args(), [])
        with patch("algora.shutil.which", return_value="/usr/bin/chromium"):
            cmd = self.d.browser()
        self.assertFalse(any(arg.startswith(("--host-resolver-rules", "--no-sandbox",
                                             "--test-type", "--disable-infobars",
                                             "--retolab.judge.")) for arg in cmd))
        self.assertIn("--proxy-server=socks5://127.0.0.1:0", cmd)
        self.assertIn(
            "--proxy-bypass-list=<-loopback>;http://127.0.0.1:18741;https://aceptaelreto.com:443;https://code.jquery.com:443",
            cmd,
        )
        self.assertIn("--force-webrtc-ip-handling-policy=disable_non_proxied_udp", cmd)
        # Comprueba que la transformación de UAT mantiene el perfil exclusivamente en loopback.
        uat_source = (app.HERE / "uat.py").read_text()
        self.assertIn('.replace(";https://aceptaelreto.com:443;https://code.jquery.com:443", "")', uat_source)
        self.d.url = "http://127.0.0.1:29641"
        with patch("algora.shutil.which", return_value="/usr/bin/google-chrome"):
            uat_cmd = [
                arg.replace("=Algora", "=AlgoraUAT206")
                .replace(";https://aceptaelreto.com:443;https://code.jquery.com:443", "")
                for arg in self.d.browser()
            ] + ["--disable-extensions"]
        self.assertIn("--proxy-bypass-list=<-loopback>;http://127.0.0.1:29641", uat_cmd)
        self.assertFalse(any("aceptaelreto" in arg or "jquery" in arg for arg in uat_cmd))

    def test_desktop_bridge_opt_in(self):
        d = self.d
        self.assertEqual(d.bridge_args(), [])
        ext = "a" * 32
        d.options["browser"] = "brave-browser"
        app.write(d.config/"settings.json", json.dumps(d.options).encode())
        d.TRUSTED_BROWSER_DIRS = (self.home,)
        binary = self.home / "brave-browser"
        app.write(binary, b"fixture", 0o700)
        app.write(d.config/"desktop-browser.json", json.dumps(dict(browserId="brave", executable=str(binary))).encode())
        d.config.parent.chmod(0o700)
        (d.config.parent / "BraveSoftware").mkdir(mode=0o700)
        (d.config.parent / "BraveSoftware/Brave-Browser").mkdir(mode=0o700)
        d.bin.mkdir()
        app.write(d.bin / "algora-bridge-host", b"fixture", 0o700)
        auth = dict(schemaVersion=1, gate="G1", mode="G2_A_EXPERIMENTAL", operator="aceptaelreto.com",
                    provenance="https://aceptaelreto.com/doc/contact.php",
                    status="ACTIVE", revoked=False, lookupAllowed=False, manualSubmitOnly=True,
                    allowedExtensionIds=[ext], browsers=["brave"], languages=["JAVA","C","CPP"],
                    receivedDate="2026-12-28", validUntil="2027-03-27T23:00:00Z",
                    scopes=["form_autofill","passive_submission_id",
                    "direct_ce_only","local_private_storage","passive_submission_verdict",
                    "user_initiated_auto_submit","background_submission_tab"])
        raw = json.dumps(auth).encode()
        d.root = d.base / ("1"*64)
        d.commit_release(dict(version="1.2.0", digest=d.root.name, db="retolab"))

        @contextlib.contextmanager
        def rejected(error=RuntimeError):
            with self.assertRaises(error):
                yield
            self.assertEqual(d.bridge_args(), [])

        approval = dict(mode="G2-A++", browser="brave-browser", extensionId=ext, coreSha256=d.root.name,
                        g1Sha256=hashlib.sha256(raw).hexdigest())
        app.write(d.config/"bridge.json", json.dumps(approval).encode())
        with rejected(FileNotFoundError):
            d._bridge_approval()
        app.write(d.config/"g1.json", raw)
        with patch("algora.time.time", return_value=1798675200):
            args = d.bridge_args()
            self.assertIn("--retolab.judge.bridge-g1-sha256=" + approval["g1Sha256"], args)
            self.assertIn("--retolab.judge.bridge-auto-submit-enabled=true", args)
            self.assertIn("--retolab.judge.bridge-auto-pair-enabled=true", args)
            self.assertIn("--retolab.judge.lookup-enabled=false", args)
            self.assertIn("--retolab.judge.receipt.enabled=false", args)
            for mode in ("G2-A", "G2-A+"):
                app.write(d.config/"bridge.json", json.dumps(dict(approval, mode=mode)).encode())
                self.assertNotIn("--retolab.judge.bridge-auto-submit-enabled=true", d.bridge_args())
                self.assertEqual("--retolab.judge.bridge-verdict-observe-enabled=true" in d.bridge_args(),
                                 mode == "G2-A+")
            for changes in (dict(extensionId="b"*32), dict(browser="chromium"),
                            dict(mode="G2-B"), dict(lookup=True), dict(coreSha256="2"*64)):
                app.write(d.config/"bridge.json", json.dumps(dict(approval, **changes)).encode())
                with rejected():
                    d._bridge_approval()
            app.write(d.config/"bridge.json", json.dumps(approval).encode())
            app.write(d.config/"g1.json", raw+b" ")
            with rejected():
                d._bridge_approval()
            # Rechazar constantes JSON no estándar (NaN/Infinity) y ventanas > 90 días o receivedDate futuro
            for bad_raw in (
                raw[:-1] + b', "extra": NaN}',
                json.dumps(dict(auth, validUntil="2027-03-29T23:00:00Z")).encode(),
                json.dumps(dict(auth, receivedDate="2027-01-05")).encode(),
                json.dumps({k: v for k, v in auth.items() if k != "receivedDate"}).encode(),
            ):
                app.write(d.config/"g1.json", bad_raw)
                app.write(d.config/"bridge.json", json.dumps(dict(approval,
                          g1Sha256=hashlib.sha256(bad_raw).hexdigest())).encode())
                with rejected():
                    d._bridge_approval()
            app.write(d.config/"bridge.json", (json.dumps(approval)[:-1] + ', "x": Infinity}').encode())
            with rejected():
                d._bridge_approval()
            # Una nueva autorización de 90 días emitida posteriormente también se acepta dentro del techo de 90 días
            fresh = json.dumps(dict(auth, receivedDate="2026-12-30", validUntil="2027-03-30T23:00:00Z")).encode()
            app.write(d.config/"g1.json", fresh)
            app.write(d.config/"bridge.json", json.dumps(dict(approval,
                      g1Sha256=hashlib.sha256(fresh).hexdigest())).encode())
            self.assertIn("--retolab.judge.bridge-auto-submit-enabled=true", d.bridge_args())
            app.write(d.config/"bridge.json", json.dumps(approval).encode())
            app.write(d.config/"g1.json", raw)
            # Rechazar permisos inseguros, enlaces simbólicos, enlaces duros, tamaño excedido y claves duplicadas
            os.chmod(d.config/"g1.json", 0o644)
            with rejected():
                d._bridge_approval()
            os.chmod(d.config/"g1.json", 0o600)
            dup_link = d.config / "g1-hardlink.json"
            os.link(d.config/"g1.json", dup_link)
            try:
                with rejected():
                    d._bridge_approval()
            finally:
                dup_link.unlink()
            (d.config/"bridge.json").unlink()
            os.symlink(d.config/"missing.json", d.config/"bridge.json")
            with rejected(OSError):
                d._bridge_approval()
            (d.config/"bridge.json").unlink()
            app.write(d.config/"bridge.json", b" " * 4097)
            with rejected():
                d._bridge_approval()
            dup_approval = (json.dumps(approval)[:-1] + ', "mode":"G2-A"}').encode()
            app.write(d.config/"bridge.json", dup_approval)
            with rejected():
                d._bridge_approval()
            # Rechazar revocación y alcances insuficientes para G2-A+ / G2-A++
            for bad_g1 in (
                dict(auth, revoked=True),
                dict(auth, revokedAt="2026-12-30T10:00:00Z"),
                dict(auth, scopes=["form_autofill","passive_submission_id","direct_ce_only","local_private_storage"]),
            ):
                bad_bytes = json.dumps(bad_g1).encode()
                app.write(d.config/"g1.json", bad_bytes)
                app.write(d.config/"bridge.json", json.dumps(dict(approval, mode="G2-A+",
                          g1Sha256=hashlib.sha256(bad_bytes).hexdigest())).encode())
                with rejected():
                    d._bridge_approval()
            app.write(d.config/"bridge.json", json.dumps(approval).encode())
            app.write(d.config/"g1.json", raw)
            # Rechazar runtime ajeno o puerto distinto de 18741
            d.runtime_name = "algora-uat"
            with rejected():
                d._bridge_approval()
            d.runtime_name = "algora-desktop"
            d.env["RETOLAB_API_PORT"] = "29641"
            with rejected():
                d._bridge_approval()
            d.env["RETOLAB_API_PORT"] = "18741"
        with patch("algora.time.time", return_value=1810000000), rejected():
            d._bridge_approval()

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
        with patch.object(self.d, "shell_binary", return_value=None):
            self.d.register()
            self.d.register()
            for path in (self.d.data / "applications").glob("*.desktop"):
                subprocess.run(["desktop-file-validate", path], check=True)
            self.d.register(remove=True)
        self.assertTrue((self.d.config / "installation").exists())
        self.assertFalse((self.d.bin / "algora.py").exists())

    def test_pairing_window_needs_live_desktop(self):
        with patch.object(self.d, "shell_binary", return_value=None), patch("algora.sp.run") as run:
            with self.assertRaisesRegex(RuntimeError, "Abre Algora"):
                self.d.action("bridge")
            # Incluso con SingletonLock vivo y backend.pid, exige session.lock ocupado y ausencia de close-pending/draining
            os.symlink(f"{socket.gethostname()}-{os.getpid()}", self.d.profile / "SingletonLock")
            app.write(self.d.state / "backend.pid", str(os.getpid()).encode())
            with self.assertRaisesRegex(RuntimeError, "Abre Algora"):
                self.d.action("bridge")
            # Con session.lock ocupado desde otro proceso (simulado por BlockingIOError) pero close-pending o draining -> rechaza
            app.write(self.d.state / "close-pending", b"1")
            with patch.object(self.d, "lock", side_effect=[app.contextlib.nullcontext(), BlockingIOError()]):
                with self.assertRaisesRegex(RuntimeError, "Abre Algora"):
                    self.d.action("bridge")
            (self.d.state / "close-pending").unlink()
            app.write(self.d.draining, b"1")
            with patch.object(self.d, "lock", side_effect=[app.contextlib.nullcontext(), BlockingIOError()]):
                with self.assertRaisesRegex(RuntimeError, "Abre Algora"):
                    self.d.action("bridge")
            self.d.draining.unlink()
            # PID obsoleto en SingletonLock -> rechaza
            (self.d.profile / "SingletonLock").unlink()
            os.symlink(f"{socket.gethostname()}-99999999", self.d.profile / "SingletonLock")
            with patch.object(self.d, "lock", side_effect=[app.contextlib.nullcontext(), BlockingIOError()]):
                with self.assertRaisesRegex(RuntimeError, "Abre Algora"):
                    self.d.action("bridge")
            run.assert_not_called()
        self.d.url = "http://127.0.0.1:18741"
        with patch("algora.shutil.which", return_value="/usr/bin/chromium"):
            cmd = self.d.browser(toolbar=True)
            self.assertEqual(self.d.browser()[:-1], cmd[:-2])
            self.assertEqual(cmd[-2:], ["--new-window", self.d.url + "/#/ajustes"])
            self.assertIn("--profile-directory=Algora", cmd)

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
        with patch.object(self.d, "sql", side_effect=["t", "t"]) as sql:
            self.assertTrue(self.d.busy())
            self.assertIn("from judge_intent", sql.call_args.args[1])
            self.assertIn("from pg_stat_activity", sql.call_args.args[1])
        with patch.object(self.d, "sql", side_effect=["f", "f"]) as sql:
            self.assertFalse(self.d.busy())
            self.assertNotIn("from judge_intent", sql.call_args.args[1])
            self.assertIn("from pg_stat_activity", sql.call_args.args[1])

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
