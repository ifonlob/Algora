"""Pruebas del instalador Native Messaging (`desktop/native_messaging.py`) y su integración en `algora.py`."""
import json
import os
from pathlib import Path
import tempfile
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
        (self.cfg_home / "BraveSoftware" / "Brave-Browser").mkdir(parents=True)
        (self.cfg_home / "google-chrome").mkdir(parents=True)
        self.host_bin = self.root / "algora-bridge-host"
        self.host_bin.write_bytes(b"#!/bin/sh\nexit 0\n")
        self.host_bin.chmod(0o700)

    def test_install_update_and_remove_preserves_foreign_manifests(self):
        written = nm.install_manifests(self.host_bin, [EXT_A], config_home=self.cfg_home)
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
        nm.install_manifests(self.host_bin, [EXT_A, EXT_B], config_home=self.cfg_home)
        brave_manifest = self.cfg_home / "BraveSoftware/Brave-Browser/NativeMessagingHosts" / nm.MANIFEST_FILENAME
        self.assertEqual(
            json.loads(brave_manifest.read_text(encoding="utf-8"))["allowed_origins"],
            [f"chrome-extension://{EXT_A}/", f"chrome-extension://{EXT_B}/"],
        )

        # Manifiesto ajeno en chrome no debe borrarse
        chrome_manifest = self.cfg_home / "google-chrome/NativeMessagingHosts" / nm.MANIFEST_FILENAME
        chrome_manifest.write_text(json.dumps({"name": "com.other.host"}), encoding="utf-8")

        removed = nm.remove_manifests(config_home=self.cfg_home)
        self.assertEqual(removed, [brave_manifest])
        self.assertFalse(brave_manifest.exists())
        self.assertTrue(chrome_manifest.exists())

    def test_rejects_unsafe_host_binary_invalid_extension_id_and_symlinks(self):
        with self.assertRaises(ValueError):
            nm.install_manifests(self.host_bin, ["*"], config_home=self.cfg_home)
        with self.assertRaises(ValueError):
            nm.install_manifests(self.host_bin, ["z" * 32], config_home=self.cfg_home)
        with self.assertRaises(ValueError):
            nm.install_manifests(self.host_bin, [], config_home=self.cfg_home)
        with self.assertRaises(ValueError):
            nm.install_manifests("relative/algora-bridge-host", [EXT_A], config_home=self.cfg_home)

        # Host escribible por grupo/otros
        self.host_bin.chmod(0o777)
        with self.assertRaises(ValueError):
            nm.install_manifests(self.host_bin, [EXT_A], config_home=self.cfg_home)
        self.host_bin.chmod(0o700)

        # Symlink de host (mensaje específico para detectar omisión de S_ISREG/is_symlink)
        link_bin = self.root / "link-host"
        link_bin.symlink_to(self.host_bin)
        with self.assertRaisesRegex(ValueError, "archivo regular|enlace simbólico"):
            nm.install_manifests(link_bin, [EXT_A], config_home=self.cfg_home)

        # No-regular con permisos privados 0700 (evita enmascaramiento por bits 0o022 en Linux)
        fifo_bin = self.root / "fifo-host"
        os.mkfifo(fifo_bin, 0o700)
        with self.assertRaisesRegex(ValueError, "archivo regular|enlace simbólico"):
            nm.install_manifests(fifo_bin, [EXT_A], config_home=self.cfg_home)
        fifo_bin.unlink()

        dir_bin = self.root / "dir-host"
        dir_bin.mkdir(mode=0o700)
        with self.assertRaisesRegex(ValueError, "archivo regular|enlace simbólico"):
            nm.install_manifests(dir_bin, [EXT_A], config_home=self.cfg_home)
        dir_bin.rmdir()

        # Hardlink de host
        hard_bin = self.root / "hard-host"
        os.link(self.host_bin, hard_bin)
        with self.assertRaises(ValueError):
            nm.install_manifests(hard_bin, [EXT_A], config_home=self.cfg_home)
        hard_bin.unlink()

        # Symlink en NativeMessagingHosts
        evil_dir = self.root / "evil-hosts"
        evil_dir.mkdir()
        (self.cfg_home / "BraveSoftware/Brave-Browser/NativeMessagingHosts").symlink_to(evil_dir)
        with self.assertRaises(ValueError):
            nm.install_manifests(self.host_bin, [EXT_A], browsers=["brave"], config_home=self.cfg_home)

    def test_algora_register_and_remove_manages_bridge_host_and_manifests(self):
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
            app.write(desktop.config / "bridge.json", json.dumps({"extensionId": EXT_A}).encode(), 0o600)
            with patch.object(desktop, "shell_binary", return_value=None), \
                 patch.object(desktop, "bridge_host_binary", return_value=self.host_bin):
                desktop.register()
            installed_host = desktop.bin / "algora-bridge-host"
            self.assertTrue(installed_host.is_file())
            manifest = self.cfg_home / "BraveSoftware/Brave-Browser/NativeMessagingHosts" / nm.MANIFEST_FILENAME
            self.assertTrue(manifest.is_file())
            self.assertEqual(json.loads(manifest.read_text(encoding="utf-8"))["path"], str(installed_host))

            with patch.object(desktop, "shell_binary", return_value=None), \
                 patch.object(desktop, "bridge_host_binary", return_value=installed_host):
                desktop.register(remove=True)
            self.assertFalse(installed_host.exists())
            self.assertFalse(manifest.exists())

    def test_p3_dot_segment_duplicate_json_tampered_uninstall_and_package_includes_module(self):
        # 1. Rechazar segmento './' literal en ruta del host
        dotted = str(self.root) + "/./algora-bridge-host"
        with self.assertRaises(ValueError):
            nm.install_manifests(dotted, [EXT_A], config_home=self.cfg_home)

        # 2. Claves JSON duplicadas en bridge.json se rechazan en _configured_bridge_extension_ids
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
            self.assertEqual(desktop._configured_bridge_extension_ids(), [])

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


if __name__ == "__main__":
    unittest.main()
