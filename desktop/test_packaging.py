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

DESKTOP_DIR = Path(__file__).resolve().parent
if str(DESKTOP_DIR) not in sys.path:
    sys.path.insert(0, str(DESKTOP_DIR))

from packaging import linux_packages, sbom  # noqa: E402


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

        linux_packages.build_all(ver, self.algora_bin, self.host_bin, out_a)
        linux_packages.build_all(ver, self.algora_bin, self.host_bin, out_b)

        expected = [
            f"algora-desktop_{ver}_amd64.deb",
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

        # Verificar SHA256SUMS
        subprocess.run(
            ["sha256sum", "--strict", "-c", "SHA256SUMS"],
            cwd=out_a,
            check=True,
            stdout=subprocess.DEVNULL,
        )

        # Verificar metadatos y extracción limpia del .deb
        deb = out_a / f"algora-desktop_{ver}_amd64.deb"
        info = subprocess.check_output(["dpkg-deb", "-I", str(deb)], text=True)
        self.assertIn("Package: algora-desktop", info)
        self.assertIn(f"Version: {ver}", info)
        self.assertIn("Architecture: amd64", info)

        contents = subprocess.check_output(["dpkg-deb", "-c", str(deb)], text=True)
        self.assertIn("./usr/lib/algora-desktop/algora", contents)
        self.assertIn("./usr/lib/algora-desktop/algora-bridge-host", contents)
        self.assertIn("./usr/bin/algora", contents)
        self.assertIn("./usr/share/applications/algora.desktop", contents)
        self.assertIn("./usr/share/icons/hicolor/256x256/apps/algora.png", contents)

        extracted = self.root / "deb-extracted"
        subprocess.run(["dpkg-deb", "-x", str(deb), str(extracted)], check=True)
        if shutil.which("desktop-file-validate"):
            subprocess.run(
                ["desktop-file-validate", str(extracted / "usr/share/applications/algora.desktop")],
                check=True,
            )

        # Verificar SBOM CycloneDX 1.5 sin rutas privadas
        sbom_raw = (out_a / f"algora-desktop-{ver}.cdx.json").read_text(encoding="utf-8")
        self.assertNotIn("/home/", sbom_raw)
        self.assertNotIn("/tmp/", sbom_raw)
        bom = json.loads(sbom_raw)
        self.assertEqual(bom["bomFormat"], "CycloneDX")
        self.assertEqual(bom["specVersion"], "1.5")
        purls = {c.get("purl", "") for c in bom["components"]}
        self.assertTrue(any(p.startswith("pkg:cargo/") for p in purls))
        self.assertTrue(any(p.startswith("pkg:npm/") for p in purls))
        self.assertTrue(any(p.startswith("pkg:maven/") for p in purls))
        self.assertIn(f"pkg:generic/algora-desktop@{ver}", purls)

    def test_fail_closed_inputs_and_missing_appimagetool(self) -> None:
        with self.assertRaises(ValueError):
            linux_packages.build_all("../evil", self.algora_bin, self.host_bin, self.root / "bad1")

        sym = self.root / "sym-algora"
        sym.symlink_to(self.algora_bin)
        with self.assertRaises(ValueError):
            linux_packages.build_all("1.2.0", sym, self.host_bin, self.root / "bad2")

        # Si appimagetool no está en PATH, --build-appimage debe fallar explícitamente.
        env_orig = os.environ.get("PATH")
        try:
            os.environ["PATH"] = "/usr/bin:/bin"
            if shutil.which("appimagetool") is None:
                with self.assertRaisesRegex(RuntimeError, "appimagetool"):
                    linux_packages.build_all(
                        "1.2.0",
                        self.algora_bin,
                        self.host_bin,
                        self.root / "bad3",
                        build_appimage=True,
                    )
        finally:
            if env_orig is None:
                os.environ.pop("PATH", None)
            else:
                os.environ["PATH"] = env_orig

    def test_sbom_excludes_dev_npm_and_test_maven(self) -> None:
        bom = sbom.build_sbom("1.2.0")
        names = {c["name"] for c in bom["components"]}
        self.assertNotIn("@playwright/test", names)
        self.assertNotIn("h2", names)
        self.assertNotIn("testcontainers", names)


if __name__ == "__main__":
    unittest.main()
