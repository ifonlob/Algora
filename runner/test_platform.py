import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from editor_analysis import EditorAnalysis
from server import Sandbox


class PlatformTest(unittest.TestCase):
    def test_guest_loader_and_compiler_match_the_guest_not_the_host(self):
        for arch, suffix, triplet, loader in (
            ("aarch64", "arm64", "aarch64-linux-gnu", "/lib/ld-linux-aarch64.so.1"),
            ("x86_64", "amd64", "x86_64-linux-gnu", "/lib64"),
        ):
            with self.subTest(arch=arch), tempfile.TemporaryDirectory() as root, \
                    patch("platform.machine", return_value=arch), patch.dict(os.environ, {}, clear=False), \
                    patch("server.os.geteuid", return_value=1000), patch("server.shutil.which", return_value="/usr/bin/tool"), \
                    patch.object(Path, "is_file", return_value=True):
                os.environ.pop("RETOLAB_SANDBOX_JDK", None)
                os.environ["RETOLAB_CLANGD_HOME"] = root
                (Path(root) / "lib/clang/19/include").mkdir(parents=True)
                box = Sandbox(Path(root))
                self.assertEqual(box.jdk.name, f"java-17-openjdk-{suffix}")
                with patch("server.subprocess.check_output", return_value="14.2.0"):
                    _, mounts = box.tools("C")
                self.assertIn(f"/usr/lib/gcc/{triplet}/14", mounts)
                for language in ("JAVA", "C", "CPP"):
                    command = EditorAnalysis(box).command("test", language)
                    self.assertIn(loader, command)
                    self.assertIn(f"/lib/{triplet}", command)
                    self.assertNotIn("/usr/lib", command)
                    if arch == "aarch64":
                        self.assertNotIn("/lib64", command)

    def test_unknown_guest_cannot_fall_back_to_x86(self):
        with tempfile.TemporaryDirectory() as root, patch("platform.machine", return_value="unknown"), self.assertRaises(RuntimeError):
            Sandbox(Path(root))
