"""Verificar antes de extraer. Ejecutar desde una copia de confianza independiente."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tempfile


def verify(folder, key, expected, fingerprint):
    doc = folder / "desktop.json"
    raw = doc.read_bytes()
    der = subprocess.check_output(["openssl", "pkey", "-pubin", "-in", key, "-outform", "DER"])
    if (len(der) != 44 or not der.startswith(bytes.fromhex("302a300506032b6570032100"))
            or hashlib.sha256(der).hexdigest() != fingerprint):
        raise ValueError("Huella Ed25519 distinta del canal independiente")
    with tempfile.TemporaryDirectory() as tmp:
        message = Path(tmp)/"manifest"
        message.write_bytes(raw)
        pub = Path(tmp)/"public.der"
        pub.write_bytes(der)
        subprocess.run(["openssl", "pkeyutl", "-verify", "-rawin", "-pubin", "-keyform", "DER", "-inkey", pub,
                        "-sigfile", folder/"desktop.sig", "-in", message], check=True)
    data = json.loads(raw)
    if (doc.read_bytes() != raw or data["repository"] != "ifonlob/Algora"
            or data["version"] != expected or not re.fullmatch(r"(?:0|[1-9]\d*)(?:\.(?:0|[1-9]\d*)){2}", expected, re.ASCII)
            or type(data["desktop_protocol"]) is not int or data["desktop_protocol"] != 1
            or data["platform"] != "linux-x86_64"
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
    parser.add_argument("fingerprint", help="SHA-256 hexadecimal del SPKI Ed25519 confirmado fuera de banda")
    args = parser.parse_args()
    verify(args.folder, args.key, args.version, args.fingerprint)
    print("Kit y núcleo verificados para", args.version)
