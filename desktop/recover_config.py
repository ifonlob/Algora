"""Reconstruir una copia privada para inspección, sin activar ningún selector."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import tempfile

from algora import private, require, write


def recover(inventory, expected, destination):
    require(inventory.suffix == ".inventory" and not os.path.lexists(destination),
            "Se necesita un inventario y un destino nuevo.")
    raw = private(inventory).read_bytes()
    require(hashlib.sha256(raw).hexdigest() == expected, "Inventario incorrecto.")
    record = json.loads(raw)
    for suffix in (".dump", ".json", ".recovery"):
        path = inventory.with_suffix(suffix)
        with private(path).open("rb") as stream:
            data = stream.read() if suffix == ".recovery" else None
            digest = hashlib.sha256(data) if data is not None else hashlib.file_digest(stream, "sha256")
            require(digest.hexdigest() == record["sha256"][path.name], "Copia alterada: " + suffix)
    files = json.loads(data)
    require(set(files) == {"committed.json", "cluster", "installation"}
            and re.fullmatch("[0-9a-f]{64}", files["installation"])
            and re.fullmatch("[0-9]{1,20}", files["cluster"]), "Configuración incompleta.")
    selector = json.loads(files["committed.json"])
    release = json.dumps(selector["release"], sort_keys=True).encode()
    project = "algoradesktop" + hashlib.sha256(files["installation"].encode()).hexdigest()[:16]
    require(selector["project"] == project and selector["checksum"] == hashlib.sha256(release).hexdigest(),
            "Selector incompatible.")
    destination.mkdir(mode=0o700)
    with tempfile.TemporaryDirectory(dir=destination) as tmp:
        folder = Path(tmp)/"inspection"
        folder.mkdir(mode=0o700)
        for name, value in files.items():
            write(folder/name, value.encode())
        folder.rename(destination/"inspection")


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("inventory", type=Path)
    parser.add_argument("sha256")
    parser.add_argument("destination", type=Path)
    args = parser.parse_args()
    recover(args.inventory, args.sha256, args.destination)
    print("Configuración preparada en inspection/. Falta revisar el volumen y reconciliar el progreso.")
