"""Wrap the deterministic Linux payload; never walk the checkout or the user's home."""
import hashlib
from pathlib import Path
import re
import stat
import sys
import zipfile

HERE = Path(__file__).resolve().parent
LIMA = {
    ("Linux", "x86_64"): "7689effbf7725295236084c620d8f6c53e3a5a8d262f14c92fd2e19459e51f13",
    ("Linux", "aarch64"): "95860913c46c8e6be92c56fa12e878fd81d37f072edae4456bde10433146e1fc",
    ("Darwin", "x86_64"): "56a2c9f6a78267d333ebd48da3e254898dc5dce81eb16757e8908404de909baf",
    ("Darwin", "arm64"): "79d2b6c357cfd1c4a93ead440d7f545c5b5e159d1c2090c4a2b418cfa4198bc1",
}


def build(payload, dest):
    if not re.fullmatch(r"algora-[0-9][A-Za-z0-9.+-]*\.tar\.gz", payload.name):
        raise ValueError("Nombre de distribución inválido")
    data = payload.read_bytes()
    digest = hashlib.sha256(data).hexdigest()
    dest.mkdir()
    sums = []
    for system, arch in [*LIMA, ("Windows", "X64"), ("Windows", "Arm64")]:
        windows = system == "Windows"
        files = ["install.sh", "activate.py", "run.sh", "LEEME.txt"]
        files += ["Algora.ps1", "Algora.cmd"] if windows else ["Algora.command", "debian.yaml"]
        label = {"Windows": "windows", "Darwin": "macos", "Linux": "linux"}[system]
        path = dest / f"{payload.name[:-7]}-{label}-{arch.lower()}.zip"
        with zipfile.ZipFile(path, "x") as archive:
            for name in sorted(files + ["algora.tar.gz"]):
                content = data
                if name != "algora.tar.gz":
                    text = (HERE / name).read_text(encoding="utf-8")
                    for key, value in {"SYSTEM": system, "ARCH": arch, "SHA": digest,
                                       "LIMA": LIMA.get((system, arch), "")}.items():
                        text = text.replace(f"@{key}@", value)
                    content = text.encode("utf-8")
                    if name.endswith(".ps1"):
                        content = b"\xef\xbb\xbf" + content
                    if name.endswith(".cmd"):
                        content = content.replace(b"\n", b"\r\n")
                info = zipfile.ZipInfo(name)
                info.create_system = 3
                info.external_attr = (stat.S_IFREG | (0o755 if name.endswith(".command") else 0o644)) << 16
                archive.writestr(info, content)
        sums.append(f"{hashlib.sha256(path.read_bytes()).hexdigest()}  {path.name}\n")
    (dest / "SHA256SUMS").write_bytes("".join(sorted(sums)).encode())


if __name__ == "__main__":
    build(Path(sys.argv[1]), Path(sys.argv[2]))
