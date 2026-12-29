"""Crear un kit independiente del checkout, sin clave ni datos del usuario."""
from pathlib import Path
import hashlib
import sys
import tarfile

from algora import HERE, SIZES


def main(output):
    files = ("install", "algora.py", "algora.desktop", "algora.svg", "README.md",
             *(f"{n}.png" for n in SIZES))
    def public(entry):
        entry.uid = entry.gid = entry.mtime = 0
        entry.uname = entry.gname = ""
        return entry

    with tarfile.open(output, "x:gz") as archive:
        for name in files:
            archive.add(HERE / name, "algora-desktop/" + name, recursive=False, filter=public)
        archive.add(HERE.parent / "scripts/portable/activate.py", "algora-desktop/portable/activate.py", filter=public)
        archive.add(HERE.parent / "LICENSE", "algora-desktop/LICENSE", filter=public)
    print(hashlib.sha256(output.read_bytes()).hexdigest(), output.name)


if __name__ == "__main__":
    main(Path(sys.argv[1]))
