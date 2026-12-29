"""Verificar antes de extraer. Ejecutar desde una copia de confianza independiente."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tempfile


def verify(folder, key, expected):
    doc = folder / "desktop.json"
    raw = doc.read_bytes()
    with tempfile.TemporaryDirectory() as tmp:
        message = Path(tmp)/"manifest"
        message.write_bytes(raw)
        subprocess.run(["openssl", "pkeyutl", "-verify", "-rawin", "-pubin", "-inkey", key,
                        "-sigfile", folder/"desktop.sig", "-in", message], check=True)
    data = json.loads(raw)
    if (doc.read_bytes() != raw or data["repository"] != "ifonlob/Algora"
            or data["version"] != expected or not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", expected)
            or data["desktop_protocol"] != 1 or data["platform"] != "linux-x86_64"
            or type(data.get("run")) is not int or data["run"] <= 0
            or not re.fullmatch("[a-f0-9]{40}", data.get("commit", ""))
            or not re.fullmatch("[a-f0-9]{64}", data.get("artifact_sha256", ""))
            or not re.fullmatch("[a-f0-9]{64}", data.get("report_sha256", ""))
            or data["certified"] is not True):
        raise ValueError("Identidad, versión o certificación incorrectas")
    for name, field in (("desktop-kit.tgz", "kit_sha256"), (f"algora-{expected}.tar.gz", "sha256")):
        with (folder/name).open("rb") as src:
            if hashlib.file_digest(src, "sha256").hexdigest() != data[field]:
                raise ValueError("Contenido incorrecto: " + name)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("key", type=Path)
    parser.add_argument("version")
    args = parser.parse_args()
    verify(args.folder, args.key, args.version)
    print("Kit y núcleo verificados para", args.version)
