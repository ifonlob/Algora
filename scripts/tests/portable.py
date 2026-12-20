"""Exercise the actual candidate archives without starting a VM on the developer's host."""
import hashlib
import io
from pathlib import Path
import subprocess
import sys
import tarfile
import tempfile
import unittest
import zipfile


ROOT = Path(__file__).resolve().parents[2]


class Packages(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory(prefix="Algora ñ ")
        self.addCleanup(work.cleanup)
        self.dir = Path(work.name)
        self.payload = self.dir / "algora-1.1.0-rc.1.tar.gz"
        with tarfile.open(self.payload, "w:gz") as archive:
            data = b"example"
            item = tarfile.TarInfo("algora-1.1.0-rc.1/backend/algora.jar")
            item.size = len(data)
            archive.addfile(item, io.BytesIO(data))
        (self.dir / ".env").write_text("PRIVATE")

    def build(self, path):
        return subprocess.run([sys.executable, ROOT / "scripts/portable/package.py", self.payload, path],
                              check=True, capture_output=True)

    def test_build_twice_and_detect_corrupt_payload_before_vm(self):
        first, second = self.dir / "one", self.dir / "two"
        self.build(first)
        self.build(second)
        targets = {p.name for p in first.glob("*.zip")}
        self.assertEqual(len(targets), 6)
        for name in sorted(targets):
            self.assertEqual((first / name).read_bytes(), (second / name).read_bytes())
            with zipfile.ZipFile(first / name) as archive:
                self.assertNotIn(".env", archive.namelist())
                self.assertEqual(archive.read("algora.tar.gz"), self.payload.read_bytes())
                digest = hashlib.sha256(self.payload.read_bytes()).hexdigest()
                self.assertIn(digest, archive.read("install.sh").decode())
                if "linux-x86_64" in name:
                    archive.extractall(self.dir / "prueba ñ")
        dest = self.dir / "prueba ñ"
        (dest / "algora.tar.gz").write_bytes(b"corrupt")
        result = subprocess.run(["bash", "Algora.command", "install"], cwd=dest, capture_output=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(b"SHA-256", result.stderr)

    def test_never_overwrite_an_existing_directory(self):
        with self.assertRaises(subprocess.CalledProcessError):
            self.build(self.dir)
        self.assertEqual((self.dir / ".env").read_text(), "PRIVATE")


if __name__ == "__main__":
    unittest.main()
