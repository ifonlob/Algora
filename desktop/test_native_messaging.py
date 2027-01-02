"""Pruebas del instalador Native Messaging (`desktop/native_messaging.py`) y su integración en `algora.py`."""
import errno
import hashlib
import json
import os
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import algora as app
import native_messaging as nm

EXT_A = "a" * 32
EXT_B = "b" * 32


class NativeMessagingInstallerTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.cfg_home = self.root / "config"
        self.cfg_home.mkdir(mode=0o700)
        for folder in ("BraveSoftware", "BraveSoftware/Brave-Browser", "google-chrome"):
            (self.cfg_home / folder).mkdir(mode=0o700)
        self.host_bin = self.root / "algora-bridge-host"
        self.host_bin.write_bytes(b"#!/bin/sh\nexit 0\n")
        self.host_bin.chmod(0o700)
        self.brave = self.cfg_home / "BraveSoftware/Brave-Browser/NativeMessagingHosts" / nm.MANIFEST_FILENAME
        self.chrome = self.cfg_home / "google-chrome/NativeMessagingHosts" / nm.MANIFEST_FILENAME

    def test_install_update_and_remove_preserves_foreign_manifests(self):
        written = []
        for browser in ("brave", "chrome"):
            written += nm.install_manifests(self.host_bin, [EXT_A], browsers=[browser], config_home=self.cfg_home)
        self.assertEqual(len(written), 2)
        for path in written:
            self.assertEqual(path.stat().st_mode & 0o777, 0o600)
            data = json.loads(path.read_text(encoding="utf-8"))
            self.assertEqual(data["name"], nm.HOST_NAME)
            self.assertEqual(data["path"], str(self.host_bin))
            self.assertEqual(data["type"], "stdio")
            self.assertEqual(data["allowed_origins"], [f"chrome-extension://{EXT_A}/"])
        # Navegadores no instalados no reciben directorios artificiales
        self.assertFalse((self.cfg_home / "chromium").exists())

        # Actualización idempotente a dos IDs autorizados
        nm.install_manifests(self.host_bin, [EXT_A, EXT_B], browsers=["brave"], config_home=self.cfg_home)
        brave_manifest = self.cfg_home / "BraveSoftware/Brave-Browser/NativeMessagingHosts" / nm.MANIFEST_FILENAME
        self.assertEqual(
            json.loads(brave_manifest.read_text(encoding="utf-8"))["allowed_origins"],
            [f"chrome-extension://{EXT_A}/", f"chrome-extension://{EXT_B}/"],
        )

        # Manifiesto ajeno en chrome no debe borrarse
        chrome_manifest = self.cfg_home / "google-chrome/NativeMessagingHosts" / nm.MANIFEST_FILENAME
        chrome_manifest.write_text(json.dumps({"name": "com.other.host"}), encoding="utf-8")

        removed = nm.remove_manifests(host_binary=self.host_bin, config_home=self.cfg_home)
        self.assertEqual(removed, [brave_manifest])
        self.assertFalse(brave_manifest.exists())
        self.assertTrue(chrome_manifest.exists())

    def test_no_implicit_or_multiple_browsers(self):
        for browsers in (None, [], ["brave", "chrome"]):
            with self.subTest(browsers=browsers), self.assertRaises(ValueError):
                nm.install_manifests(self.host_bin, [EXT_A], browsers=browsers, config_home=self.cfg_home)
        self.assertFalse(self.brave.exists())
        self.assertFalse(self.chrome.exists())

    def test_no_removal_through_ancestor_symlink_or_hardlink(self):
        nm.install_manifests(self.host_bin, [EXT_A], browsers=["brave"], config_home=self.cfg_home)
        other = self.root / "other"
        parent = self.cfg_home / "BraveSoftware"
        parent.rename(other)
        parent.symlink_to(other)
        self.assertEqual(nm.remove_manifests(host_binary=self.host_bin, config_home=self.cfg_home), [])
        self.assertTrue(self.brave.is_file())
        parent.unlink()
        other.rename(parent)
        os.link(self.brave, self.root / "linked")
        self.assertEqual(nm.remove_manifests(host_binary=self.host_bin, config_home=self.cfg_home), [])
        self.assertTrue(self.brave.is_file())

    def test_rejects_unsafe_host_binary_invalid_extension_id_and_symlinks(self):
        with self.assertRaises(ValueError):
            nm.install_manifests(self.host_bin, ["*"], browsers=["brave"], config_home=self.cfg_home)
        with self.assertRaises(ValueError):
            nm.install_manifests(self.host_bin, ["z" * 32], browsers=["brave"], config_home=self.cfg_home)
        with self.assertRaises(ValueError):
            nm.install_manifests(self.host_bin, [], browsers=["brave"], config_home=self.cfg_home)
        with self.assertRaises(ValueError):
            nm.install_manifests("relative/algora-bridge-host", [EXT_A], browsers=["brave"], config_home=self.cfg_home)

        # Host escribible por grupo/otros
        self.host_bin.chmod(0o777)
        with self.assertRaises(ValueError):
            nm.install_manifests(self.host_bin, [EXT_A], browsers=["brave"], config_home=self.cfg_home)
        self.host_bin.chmod(0o700)

        # Symlink de host (mensaje específico para detectar omisión de S_ISREG/is_symlink)
        link_bin = self.root / "link-host"
        link_bin.symlink_to(self.host_bin)
        with self.assertRaisesRegex(ValueError, "archivo regular|enlace simbólico"):
            nm.install_manifests(link_bin, [EXT_A], browsers=["brave"], config_home=self.cfg_home)

        # No-regular con permisos privados 0700 (evita enmascaramiento por bits 0o022 en Linux)
        fifo_bin = self.root / "fifo-host"
        os.mkfifo(fifo_bin, 0o700)
        with self.assertRaisesRegex(ValueError, "archivo regular|enlace simbólico"):
            nm.install_manifests(fifo_bin, [EXT_A], browsers=["brave"], config_home=self.cfg_home)
        fifo_bin.unlink()

        dir_bin = self.root / "dir-host"
        dir_bin.mkdir(mode=0o700)
        with self.assertRaisesRegex(ValueError, "archivo regular|enlace simbólico"):
            nm.install_manifests(dir_bin, [EXT_A], browsers=["brave"], config_home=self.cfg_home)
        dir_bin.rmdir()

        # Hardlink de host
        hard_bin = self.root / "hard-host"
        os.link(self.host_bin, hard_bin)
        with self.assertRaises(ValueError):
            nm.install_manifests(hard_bin, [EXT_A], browsers=["brave"], config_home=self.cfg_home)
        hard_bin.unlink()

        # Symlink en NativeMessagingHosts
        evil_dir = self.root / "evil-hosts"
        evil_dir.mkdir()
        (self.cfg_home / "BraveSoftware/Brave-Browser/NativeMessagingHosts").symlink_to(evil_dir)
        with self.assertRaises(ValueError):
            nm.install_manifests(self.host_bin, [EXT_A], browsers=["brave"], config_home=self.cfg_home)

    def desktop(self):
        env = {
            "HOME": str(self.root),
            "XDG_DATA_HOME": str(self.root / "data"),
            "XDG_CONFIG_HOME": str(self.cfg_home),
            "XDG_STATE_HOME": str(self.root / "state"),
            "XDG_RUNTIME_DIR": str(self.root / "run"),
        }
        (self.root / "run").mkdir(mode=0o700, exist_ok=True)
        self.enterContext(patch.dict(os.environ, env))
        self.enterContext(patch("algora.time.time", return_value=1798675200))
        self.enterContext(patch.object(app.Desktop, "shell_binary", return_value=None))
        self.enterContext(patch.object(app.Desktop, "bridge_host_binary", return_value=self.host_bin))
        self.enterContext(patch.object(app.Desktop, "TRUSTED_BROWSER_DIRS", (self.root,)))
        self.enterContext(patch("algora.shutil.which", return_value="/usr/bin/brave-browser"))
        desktop = app.Desktop()
        desktop.commit_release(dict(version="1.2.0", digest="1"*64, db="retolab"))
        self.config = desktop.config
        self.approve()
        return app.Desktop()

    def approve(self, browser="brave", exe="brave-browser", **changes):
        binary = self.root / exe
        app.write(binary, b"fixture", 0o700)
        selection = dict(browserId=browser, executable=str(binary), wizardCompleted=True,
                         wizardSkipped=False, updatedAt="2026-12-30T12:00Z")
        app.write(self.config / "desktop-browser.json", json.dumps(selection).encode())
        app.write(self.config / "settings.json", json.dumps(dict(browser=exe)).encode())
        auth = dict(schemaVersion=1, gate="G1", mode="G2_A_EXPERIMENTAL", operator="aceptaelreto.com",
                    provenance="https://aceptaelreto.com/doc/contact.php", status="ACTIVE", revoked=False,
                    lookupAllowed=False, manualSubmitOnly=True, allowedExtensionIds=[EXT_A],
                    browsers=["brave", "chrome", "chromium"], languages=["JAVA", "C", "CPP"],
                    receivedDate="2026-12-28", validUntil="2027-03-27T23:00:00Z",
                    scopes=["form_autofill", "passive_submission_id", "direct_ce_only", "local_private_storage"])
        raw = json.dumps(dict(auth, **changes)).encode()
        app.write(self.config / "g1.json", raw)
        approval = dict(mode="G2-A", browser=exe, extensionId=EXT_A, coreSha256="1"*64,
                        g1Sha256=hashlib.sha256(raw).hexdigest())
        app.write(self.config / "bridge.json", json.dumps(approval).encode())

    def test_algora_register_and_remove_manages_bridge_host_and_manifests(self):
        desktop = self.desktop()
        desktop.register()  # instalación inicial: aún no se ha llamado a select_release
        installed_host = desktop.bin / "algora-bridge-host"
        self.assertTrue(installed_host.is_file())
        self.assertEqual(json.loads(self.brave.read_bytes())["path"], str(installed_host))
        self.assertFalse(self.chrome.exists())
        self.approve("chrome", "google-chrome")
        desktop = app.Desktop()
        desktop.register()
        self.assertFalse(self.brave.exists())
        self.assertTrue(self.chrome.is_file())
        desktop.register(remove=True)
        self.assertFalse(installed_host.exists())
        self.assertFalse(self.chrome.exists())

    def test_extension_id_alone_and_withdrawn_approval_stay_local(self):
        d = self.desktop()
        app.write(self.config / "bridge.json", json.dumps(dict(extensionId=EXT_A)).encode())
        d.register()
        self.assertFalse(self.brave.exists())
        self.assertFalse(self.chrome.exists())
        self.assertEqual(d.bridge_args(), [])
        self.approve()
        d.register()
        self.assertTrue(self.brave.is_file())
        (self.config / "bridge.json").unlink()
        d.register()
        self.assertFalse(self.brave.exists())
        self.assertEqual(d.bridge_args(), [])
        self.assertTrue((d.bin / "algora.py").is_file())

    def test_restart_reconciles_real_selection_without_fallback(self):
        d = self.desktop()
        d.root = d.base / ("1"*64)
        d.register()
        self.assertIn("--retolab.judge.bridge-enabled=true", d.bridge_args())
        cfg = self.config / "desktop-browser.json"
        original = json.loads(cfg.read_bytes())
        chrome = self.root / "google-chrome"
        app.write(chrome, b"fixture", 0o700)
        for selection in (None, dict(browserId=None, executable=None),
                          dict(browserId="chrome", executable=str(chrome)),
                          dict(original, browserId="chrome"), dict(original, executable=str(chrome)),
                          dict(original, executable=str(self.root / "missing/brave-browser")),
                          dict(original, unexpected=True)):
            with self.subTest(selection=selection):
                if selection is None:
                    cfg.unlink()
                else:
                    app.write(cfg, json.dumps(selection).encode())
                self.assertEqual(d.bridge_args(), [])
                self.assertFalse(self.brave.exists())
                self.assertFalse(self.chrome.exists())
                if selection is None:
                    self.assertIsNone(d._selected_external_browser())
                app.write(cfg, json.dumps(original).encode())
                self.assertIn("--retolab.judge.bridge-enabled=true", d.bridge_args())
                self.assertTrue(self.brave.is_file())

    def test_registration_rechecks_settings_selection_and_digests(self):
        d = self.desktop()
        for file in ("settings.json", "desktop-browser.json", "g1.json", "bridge.json"):
            for change in ("missing", "duplicate", "permissions"):
                with self.subTest(file=file, change=change):
                    self.approve()
                    d.register()
                    self.assertTrue(self.brave.is_file())
                    cfg = self.config / file
                    if change == "missing":
                        cfg.unlink()
                    elif change == "duplicate":
                        raw = cfg.read_bytes()
                        app.write(cfg, raw[:-1] + b"," + raw[1:])
                    else:
                        cfg.chmod(0o644)
                    d.register()
                    self.assertFalse(self.brave.exists())
                    self.assertEqual(d.bridge_args(), [])
        self.approve()
        cfg = self.config / "g1.json"
        app.write(cfg, cfg.read_bytes() + b" ")
        d.register()
        self.assertFalse(self.brave.exists())
        self.approve()
        app.write(self.config / "settings.json", b'{"browser":"google-chrome"}')
        d.register()
        self.assertFalse(self.brave.exists())
        self.approve()
        d.commit_release(dict(version="1.2.1", digest="2"*64, db="retolab"))
        d.root = d.base / ("1"*64)
        d.register()
        self.assertFalse(self.brave.exists())

    def test_full_g1_required_even_with_matching_hash(self):
        d = self.desktop()
        d.root = d.base / ("1"*64)
        for changes in (dict(schemaVersion=True), dict(gate="G2"), dict(operator="other"),
                        dict(provenance=""), dict(mode="G2-B"), dict(lookupEnabled=True),
                        dict(revoked=True), dict(validUntil="2026-12-29T00:00:00Z"),
                        dict(browsers=["brave", "other"]), dict(languages=["JAVA", {}]),
                        dict(allowedExtensionIds=[EXT_B]), dict(token="invalid"),
                        dict(scopes=["form_autofill", "passive_submission_id", "direct_ce_only",
                                     "local_private_storage", "background_submission_tab"])):
            with self.subTest(changes=changes):
                self.approve(**changes)
                d.register()
                self.assertFalse(self.brave.exists())
                self.assertEqual(d.bridge_args(), [])

    def test_foreign_manifest_same_name_never_overwritten_or_removed(self):
        d = self.desktop()
        nm.install_manifests(self.host_bin, [EXT_B], browsers=["brave"], config_home=self.cfg_home)
        original = self.brave.read_bytes()
        d.register()
        self.assertEqual(self.brave.read_bytes(), original)
        self.assertEqual(d.bridge_args(), [])
        d.register(remove=True)
        self.assertEqual(self.brave.read_bytes(), original)

    def test_change_during_publication_disables_bridge_and_removes_manifest(self):
        d = self.desktop()
        d.register()
        install = nm.install_manifests

        def change_selection(*args, **kwargs):
            written = install(*args, **kwargs)
            (self.config / "desktop-browser.json").unlink()
            return written

        with patch.object(nm, "install_manifests", side_effect=change_selection):
            self.assertEqual(d.bridge_args(), [])
        self.assertFalse(self.brave.exists())

    def test_failed_cleanup_prevents_switch(self):
        d = self.desktop()
        d.register()
        self.approve("chrome", "google-chrome")
        d = app.Desktop()
        unlink = os.unlink

        def deny_manifest(name, *args, **kwargs):
            if name == nm.MANIFEST_FILENAME:
                raise PermissionError
            return unlink(name, *args, **kwargs)

        with patch("os.unlink", side_effect=deny_manifest):
            self.assertEqual(d.bridge_args(), [])
        self.assertTrue(self.brave.exists())
        self.assertFalse(self.chrome.exists())

    def test_invalid_selection_metadata_or_cross_browser_link_stay_local(self):
        d = self.desktop()
        cfg = self.config / "desktop-browser.json"
        original = json.loads(cfg.read_bytes())
        for change in (dict(wizardCompleted={}), dict(wizardSkipped="true"), dict(updatedAt=[])):
            app.write(cfg, json.dumps(dict(original, **change)).encode())
            self.assertIsNone(d._selected_external_browser())
        app.write(cfg, json.dumps(original).encode())
        chrome = self.root / "google-chrome"
        app.write(chrome, b"fixture", 0o700)
        brave = self.root / "brave-browser"
        brave.unlink()
        brave.symlink_to(chrome)
        self.assertIsNone(d._selected_external_browser())
        d.register()
        self.assertFalse(self.brave.exists())

    def test_fifo_selection_does_not_block_local_launch(self):
        d = self.desktop()
        cfg = self.config / "desktop-browser.json"
        cfg.unlink()
        os.mkfifo(cfg, 0o600)
        with patch("algora.read_private_bounded", side_effect=AssertionError("lectura bloqueante de FIFO")):
            self.assertIsNone(d._selected_external_browser())

    def test_no_host_or_no_browser_directory_stays_local(self):
        d = self.desktop()
        d.register()
        self.assertTrue(self.brave.exists())
        (d.bin / "algora-bridge-host").unlink()
        self.assertEqual(d.bridge_args(), [])
        self.assertFalse(self.brave.exists())
        self.approve("chromium", "chromium")
        d = app.Desktop()
        d.register()
        self.assertEqual(d.bridge_args(), [])
        self.assertFalse((self.cfg_home / "chromium").exists())

    def test_p3_dot_segment_duplicate_json_tampered_uninstall_and_package_includes_module(self):
        # 1. Rechazar segmento './' literal en ruta del host
        dotted = str(self.root) + "/./algora-bridge-host"
        with self.assertRaises(ValueError):
            nm.install_manifests(dotted, [EXT_A], browsers=["brave"], config_home=self.cfg_home)

        # 2. Claves JSON duplicadas en bridge.json no habilitan el puente.
        env = {
            "HOME": str(self.root),
            "XDG_DATA_HOME": str(self.root / "data"),
            "XDG_CONFIG_HOME": str(self.cfg_home),
            "XDG_STATE_HOME": str(self.root / "state"),
            "XDG_RUNTIME_DIR": str(self.root / "run"),
        }
        (self.root / "run").mkdir(mode=0o700, exist_ok=True)
        with patch.dict(os.environ, env, clear=False):
            desktop = app.Desktop()
            dup = f'{{"extensionId":"{EXT_A}","extensionId":"{EXT_B}"}}'
            app.write(desktop.config / "bridge.json", dup.encode("utf-8"), 0o600)
            self.assertEqual(desktop.bridge_args(), [])

            # 3. register(remove=True) no aborta aunque algora-bridge-host esté manipulado (0777)
            desktop.bin.mkdir(parents=True, exist_ok=True)
            bad_host = desktop.bin / "algora-bridge-host"
            bad_host.write_bytes(b"tampered")
            bad_host.chmod(0o777)
            with patch.object(desktop, "shell_binary", return_value=None):
                desktop.register(remove=True)
            self.assertFalse(bad_host.exists())

        # 4. package.py incluye algora-desktop/native_messaging.py en el kit
        import subprocess
        import sys
        import tarfile
        archive_path = self.root / "desktop-kit.tar.gz"
        subprocess.run(
            [sys.executable, str(Path(__file__).with_name("package.py")), str(archive_path)],
            check=True,
            stdout=subprocess.DEVNULL,
        )
        with tarfile.open(archive_path, "r:gz") as tar:
            self.assertIn("algora-desktop/native_messaging.py", tar.getnames())

    def test_manifest_dir_allows_private_user_group_0775_and_rejects_shared_or_world_writable(self):
        uid = os.getuid()
        gid = self.cfg_home.stat().st_gid
        pw = SimpleNamespace(pw_uid=uid, pw_gid=gid, pw_name="algora_upg")
        gr = SimpleNamespace(gr_gid=gid, gr_name="algora_upg", gr_mem=[])
        other_pw = SimpleNamespace(pw_uid=uid + 1, pw_gid=gid, pw_name="other")

        def run_upg_case(
            *,
            mode=0o775,
            pw_rec=pw,
            gr_rec=gr,
            gr_error=None,
            pwall=None,
            xattrs=(),
            xattr_error=None,
        ):
            self.cfg_home.chmod(mode)
            getgrgid_kwargs = {"side_effect": gr_error} if gr_error is not None else {"return_value": gr_rec}
            listxattr_kwargs = (
                {"side_effect": xattr_error} if xattr_error is not None else {"return_value": list(xattrs)}
            )
            with (
                patch("pwd.getpwuid", return_value=pw_rec),
                patch("grp.getgrgid", **getgrgid_kwargs),
                patch("pwd.getpwall", return_value=[pw] if pwall is None else pwall),
                patch("os.listxattr", **listxattr_kwargs),
            ):
                written = nm.install_manifests(self.host_bin, [EXT_A], browsers=["brave"], config_home=self.cfg_home)
                self.assertEqual(written, [self.brave])
                self.assertEqual(self.brave.stat().st_mode & 0o777, 0o600)
                removed = nm.remove_manifests(host_binary=self.host_bin, config_home=self.cfg_home)
                self.assertEqual(removed, [self.brave])
                self.assertFalse(self.brave.exists())

        try:
            # 1. UPG exclusivo con 0775 y sin ACL POSIX -> permitido en install/remove y Desktop.bridge_args()
            run_upg_case()
            with (
                patch("pwd.getpwuid", return_value=pw),
                patch("grp.getgrgid", return_value=gr),
                patch("pwd.getpwall", return_value=[pw]),
                patch("os.listxattr", return_value=[]),
            ):
                d = self.desktop()
                d.root = d.base / ("1" * 64)
                d.register()
                self.assertIn("--retolab.judge.bridge-enabled=true", d.bridge_args())
                self.assertTrue(self.brave.is_file())
                self.brave.unlink()

            # 2. UPG exclusivo con ENOTSUP en listxattr -> permitido
            run_upg_case(xattr_error=OSError(errno.ENOTSUP, "not supported"))

            # 3. Grupos compartidos o no-UPG en 0775 -> rechazados
            shared_cases = [
                ("group_name_mismatch", dict(gr_rec=SimpleNamespace(gr_gid=gid, gr_name="users", gr_mem=[]))),
                ("not_primary_group", dict(pw_rec=SimpleNamespace(pw_uid=uid, pw_gid=gid + 1, pw_name="algora_upg"))),
                ("foreign_gr_mem", dict(gr_rec=SimpleNamespace(gr_gid=gid, gr_name="algora_upg", gr_mem=["other"]))),
                ("shared_primary_gid", dict(pwall=[pw, other_pw])),
                ("missing_group", dict(gr_error=KeyError(gid))),
            ]
            for label, kwargs in shared_cases:
                with self.subTest(case=label), self.assertRaisesRegex(ValueError, "Directorio de manifiestos inseguro"):
                    run_upg_case(**kwargs)

            # 4. ACL POSIX o error inesperado de xattr en 0775 -> rechazados
            for label, kwargs in (
                ("posix_acl_present", dict(xattrs=["system.posix_acl_access"])),
                ("xattr_permission_error", dict(xattr_error=PermissionError("denied"))),
            ):
                with self.subTest(case=label), self.assertRaisesRegex(ValueError, "Directorio de manifiestos inseguro"):
                    run_upg_case(**kwargs)

            # 5. Directorios world-writable -> siempre rechazados incluso con UPG exclusivo
            for mode in (0o777, 0o702):
                with self.subTest(mode=oct(mode)), self.assertRaisesRegex(ValueError, "Directorio de manifiestos inseguro"):
                    run_upg_case(mode=mode)
        finally:
            self.cfg_home.chmod(0o700)


if __name__ == "__main__":
    unittest.main()
