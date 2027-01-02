"""Pruebas deterministas del empaquetador Linux (.deb, AppDir) y SBOM CycloneDX 1.5."""
from __future__ import annotations

import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

DESKTOP_DIR = Path(__file__).resolve().parent
if str(DESKTOP_DIR) not in sys.path:
    sys.path.insert(0, str(DESKTOP_DIR))

from dist_pkg import linux_packages, sbom  # noqa: E402
import algora as algora_mod  # noqa: E402


class DesktopPackagingTest(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory(prefix="algora-pkg-test-")
        self.root = Path(self.tmp.name)
        self.algora_bin = self.root / "algora"
        self.host_bin = self.root / "algora-bridge-host"
        self.algora_bin.write_bytes(b"#!/bin/sh\nexit 0\n")
        self.host_bin.write_bytes(b"#!/bin/sh\nexit 0\n")
        self.algora_bin.chmod(0o755)
        self.host_bin.chmod(0o755)

    def tearDown(self) -> None:
        self.tmp.cleanup()

    def test_reproducible_deb_appdir_and_sbom_with_checksums(self) -> None:
        out_a = self.root / "out-a"
        out_b = self.root / "out-b"
        ver = "1.2.0-test.1"

        linux_packages.build_all(ver, self.algora_bin, self.host_bin, out_a, require_desktop_validate=True)
        linux_packages.build_all(ver, self.algora_bin, self.host_bin, out_b, require_desktop_validate=True)

        expected = [
            "algora-desktop_1.2.0~test.1_amd64.deb",
            f"algora-desktop-{ver}-linux-x86_64.appdir.tar.gz",
            f"algora-desktop-{ver}.cdx.json",
            "SHA256SUMS",
        ]
        for name in expected:
            self.assertEqual(
                (out_a / name).read_bytes(),
                (out_b / name).read_bytes(),
                f"Artefacto no reproducible byte a byte: {name}",
            )

        subprocess.run(
            ["sha256sum", "--strict", "-c", "SHA256SUMS"],
            cwd=out_a,
            check=True,
            stdout=subprocess.DEVNULL,
        )

        deb = out_a / "algora-desktop_1.2.0~test.1_amd64.deb"
        info = subprocess.check_output(["dpkg-deb", "-I", str(deb)], text=True)
        self.assertIn("Package: algora-desktop", info)
        self.assertIn("Version: 1.2.0~test.1", info)
        self.assertIn("Architecture: amd64", info)
        recommends = subprocess.check_output(["dpkg-deb", "-f", str(deb), "Recommends"], text=True)
        self.assertIn("python3-gi", recommends)
        self.assertIn("gir1.2-gtk-4.0", recommends)

        contents = subprocess.check_output(["dpkg-deb", "-c", str(deb)], text=True)
        self.assertIn("./usr/lib/algora-desktop/algora", contents)
        self.assertIn("./usr/lib/algora-desktop/algora-bridge-host", contents)
        self.assertIn("./usr/bin/algora", contents)
        self.assertIn("./usr/share/applications/algora.desktop", contents)
        self.assertIn("./usr/share/icons/hicolor/256x256/apps/algora.png", contents)

        extracted = self.root / "deb-extracted"
        subprocess.run(["dpkg-deb", "-x", str(deb), str(extracted)], check=True)
        subprocess.run(
            ["desktop-file-validate", str(extracted / "usr/share/applications/algora.desktop")],
            check=True,
        )

        # Verificar que algora.py bajo python3 -I importa native_messaging y activate desde el payload extraído.
        lib_dir = extracted / "usr/lib/algora-desktop"
        proc = subprocess.run(
            [
                sys.executable,
                "-I",
                "-c",
                f"import sys; sys.path.insert(0, {str(lib_dir)!r}); import algora, native_messaging; "
                "assert hasattr(native_messaging, 'HOST_NAME')",
            ],
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(proc.returncode, 0, proc.stderr)

        # Verificar SBOM CycloneDX 1.5 sin rutas privadas y con versiones Maven honestas
        sbom_raw = (out_a / f"algora-desktop-{ver}.cdx.json").read_text(encoding="utf-8")
        self.assertNotIn("/home/", sbom_raw)
        self.assertNotIn("/tmp/", sbom_raw)
        bom = json.loads(sbom_raw)
        self.assertEqual(bom["bomFormat"], "CycloneDX")
        self.assertEqual(bom["specVersion"], "1.5")
        self.assertRegex(bom["serialNumber"], r"^urn:uuid:[0-9a-f]{8}-[0-9a-f]{4}-5[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
        purls = {c.get("purl", "") for c in bom["components"]}
        self.assertTrue(any(p.startswith("pkg:cargo/") for p in purls))
        self.assertTrue(any(p.startswith("pkg:npm/") for p in purls))
        self.assertTrue(any(p.startswith("pkg:maven/") for p in purls))
        self.assertIn(f"pkg:generic/algora-desktop@{ver}", purls)

        # Ninguna dependencia gestionada por BOM (postgresql, flyway) debe heredar 3.5.16 del parent.
        by_name = {c["name"]: c for c in bom["components"]}
        self.assertEqual(by_name["postgresql"]["version"], sbom.MAVEN_MANAGED_VERSION)
        self.assertEqual(by_name["postgresql"]["purl"], "pkg:maven/org.postgresql/postgresql")
        self.assertEqual(by_name["flyway-database-postgresql"]["version"], sbom.MAVEN_MANAGED_VERSION)
        self.assertNotIn("@3.5.16", by_name["postgresql"]["purl"])
        # Las librerías npm de producción conservan hashes SHA-512.
        react_comp = by_name["react"]
        self.assertEqual(react_comp["hashes"][0]["alg"], "SHA-512")

    def test_deb_version_ordering_and_umask_independent_modes(self) -> None:
        out_a = self.root / "out-umask-a"
        out_b = self.root / "out-umask-b"
        ver = "1.2.0-autonomous.1"
        previous = os.umask(0o002)
        try:
            linux_packages.build_all(ver, self.algora_bin, self.host_bin, out_a, require_desktop_validate=True)
        finally:
            os.umask(0o077)
        try:
            linux_packages.build_all(ver, self.algora_bin, self.host_bin, out_b, require_desktop_validate=True)
        finally:
            os.umask(previous)

        deb_a = out_a / "algora-desktop_1.2.0~autonomous.1_amd64.deb"
        deb_b = out_b / "algora-desktop_1.2.0~autonomous.1_amd64.deb"
        self.assertEqual(deb_a.read_bytes(), deb_b.read_bytes(), "el .deb no debe depender de la umask")

        info = subprocess.check_output(["dpkg-deb", "-I", str(deb_a)], text=True)
        self.assertIn("Version: 1.2.0~autonomous.1", info)
        ordered = subprocess.run(
            ["dpkg", "--compare-versions", "1.2.0~autonomous.1", "lt", "1.2.0"],
            check=False,
        )
        self.assertEqual(ordered.returncode, 0, "~autonomous debe ordenar antes que la estable")

        contents = subprocess.check_output(["dpkg-deb", "-c", str(deb_a)], text=True)
        for line in contents.splitlines():
            mode = line.split(" ", 1)[0]
            if line.rstrip().endswith("/"):
                self.assertTrue(mode.startswith("drwxr-xr-x"), f"directorio sin 0755 en .deb: {line}")

        import tarfile

        tar_path = out_a / f"algora-desktop-{ver}-linux-x86_64.appdir.tar.gz"
        with tarfile.open(tar_path, "r:gz") as archive:
            for member in archive.getmembers():
                if member.isdir():
                    self.assertEqual(member.mode, 0o755, f"directorio sin 0755 en AppDir: {member.name}")

    def test_owner_ok_allows_root_only_in_system_lib_dir(self) -> None:
        fake_root_bin = Path("/usr/lib/algora-desktop/algora")
        fake_root_info = mock.Mock(st_uid=0, st_mode=0o100755)
        fake_dir_info = mock.Mock(st_mode=0o040755, st_uid=0)
        with mock.patch.object(Path, "lstat", return_value=fake_dir_info), \
             mock.patch.object(Path, "is_symlink", return_value=False):
            self.assertTrue(algora_mod.Desktop._owner_ok(fake_root_bin, fake_root_info))

        # Directorio escribible por terceros -> rechazado
        bad_dir_info = mock.Mock(st_mode=0o040777, st_uid=0)
        with mock.patch.object(Path, "lstat", return_value=bad_dir_info), \
             mock.patch.object(Path, "is_symlink", return_value=False):
            self.assertFalse(algora_mod.Desktop._owner_ok(fake_root_bin, fake_root_info))

        # Binario root fuera de /usr/lib/algora-desktop -> rechazado
        other_root_bin = Path("/tmp/algora")
        self.assertFalse(algora_mod.Desktop._owner_ok(other_root_bin, fake_root_info))

    def test_fail_closed_inputs_epoch_and_early_missing_appimagetool(self) -> None:
        with self.assertRaises(ValueError):
            linux_packages.build_all("../evil", self.algora_bin, self.host_bin, self.root / "bad1")

        sym = self.root / "sym-algora"
        sym.symlink_to(self.algora_bin)
        with self.assertRaises(ValueError):
            linux_packages.build_all("1.2.0", sym, self.host_bin, self.root / "bad2")

        sym_host = self.root / "sym-host"
        sym_host.symlink_to(self.host_bin)
        with self.assertRaises(ValueError):
            linux_packages.build_all("1.2.0", self.algora_bin, sym_host, self.root / "bad-host")

        empty_bin = self.root / "empty"
        empty_bin.write_bytes(b"")
        empty_bin.chmod(0o755)
        with self.assertRaises(ValueError):
            linux_packages.build_all("1.2.0", empty_bin, self.host_bin, self.root / "bad-empty")

        no_exec = self.root / "no-exec"
        no_exec.write_bytes(b"#!/bin/sh\n")
        no_exec.chmod(0o644)
        with self.assertRaises(ValueError):
            linux_packages.build_all("1.2.0", no_exec, self.host_bin, self.root / "bad-noexec")

        with mock.patch.dict(os.environ, {"SOURCE_DATE_EPOCH": "abc"}):
            with self.assertRaises(ValueError):
                linux_packages._source_date_epoch()
        with mock.patch.dict(os.environ, {"SOURCE_DATE_EPOCH": "²"}):
            with self.assertRaises(ValueError):
                linux_packages._source_date_epoch()

        # Falla antes de escribir ningún artefacto si falta appimagetool.
        out_missing = self.root / "bad-appimage"
        with mock.patch.object(shutil, "which", return_value=None):
            with self.assertRaisesRegex(RuntimeError, "appimagetool"):
                linux_packages.build_all(
                    "1.2.0",
                    self.algora_bin,
                    self.host_bin,
                    out_missing,
                    build_appimage=True,
                )
        self.assertFalse(out_missing.exists())

    def test_sbom_excludes_dev_npm_and_test_maven(self) -> None:
        bom = sbom.build_sbom("1.2.0")
        names = {c["name"] for c in bom["components"]}
        self.assertNotIn("@playwright/test", names)
        self.assertNotIn("@types/react", names)
        self.assertNotIn("h2", names)
        self.assertNotIn("testcontainers", names)
        with self.assertRaises(ValueError):
            sbom.build_sbom("../bad")


if __name__ == "__main__":
    unittest.main()
