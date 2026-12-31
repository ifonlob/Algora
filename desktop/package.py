"""Crear un kit independiente del checkout, sin clave ni datos del usuario."""
from pathlib import Path
import hashlib
import gzip
import sys
import tarfile

from algora import HERE, SIZES


def main(output):
    files = ("install", "algora.py", "native_messaging.py", "algora.desktop", "algora.svg", "README.md", "UAT.md",
             *(f"{n}.png" for n in SIZES))
    def public(entry):
        entry.uid = entry.gid = entry.mtime = 0
        entry.mode = 0o755 if entry.name.endswith(("/install", "/algora.py")) else 0o644
        entry.uname = entry.gname = ""
        return entry

    with output.open("xb") as raw, gzip.GzipFile(filename="", mode="wb", fileobj=raw, mtime=0) as zipped, \
            tarfile.open(fileobj=zipped, mode="w") as archive:
        for name in files:
            archive.add(HERE / name, "algora-desktop/" + name, recursive=False, filter=public)
        archive.add(HERE.parent / "scripts/portable/activate.py", "algora-desktop/portable/activate.py", filter=public)
        archive.add(HERE.parent / "LICENSE", "algora-desktop/LICENSE", filter=public)
    print(hashlib.sha256(output.read_bytes()).hexdigest(), output.name)


if __name__ == "__main__":
    main(Path(sys.argv[1]))
