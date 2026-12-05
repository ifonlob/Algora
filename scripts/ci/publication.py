"""Revisa el índice Git que se publicará, sin abrir archivos locales ni seguir enlaces."""

import os
import posixpath
import re
import subprocess
import sys
from pathlib import PurePosixPath
from urllib.parse import unquote, urlsplit


PRIVATE_SUFFIXES = {".pem", ".key", ".p12", ".pfx", ".jks", ".dump", ".pgpass"}
PRIVATE_NAMES = {".netrc", ".pgpass", ".npmrc", "id_rsa", "id_ed25519"}
SECRET = re.compile(
    rb"-----BEGIN (?:[A-Z0-9]+ )*PRIVATE KEY-----"
    rb"|\bgh[pousr]_[A-Za-z0-9]{36,}\b|\bgithub_pat_[A-Za-z0-9_]{80,}\b"
    rb"|\bsk-(?:proj-|svcacct-)?[A-Za-z0-9_-]{32,}\b"
    rb"|\b(?:AKIA|ASIA)[A-Z0-9]{16}\b"
)
# Destinos inline y definiciones de referencia empleadas por la documentación.
LINK = re.compile(r"(?:\]\(\s*|^\s*\[[^\]]+\]:\s*)(?:<([^>]+)>|([^\s)]+))", re.M)


def main(revision=None) -> int:
    entries = {}
    directories = set()
    command = ["git", "ls-files", "--stage", "-z"]
    if revision is not None:
        if not re.fullmatch(r"[a-f0-9]{40,64}", revision):
            raise SystemExit("Se esperaba un identificador de commit completo.")
        command = ["git", "ls-tree", "-rz", revision]
    for row in subprocess.check_output(command).split(b"\0"):
        if not row:
            continue
        meta, name = row.split(b"\t", 1)
        if revision is None:
            mode, digest, _ = meta.split()
        else:
            mode, _, digest = meta.split()
        path = PurePosixPath(os.fsdecode(name))
        entries[path] = mode, digest
        directories.update(path.parents)

    errors = 0
    for path, (mode, digest) in entries.items():
        if (path.name in PRIVATE_NAMES or path.suffix.lower() in PRIVATE_SUFFIXES
                or ((path.name == ".env" or path.name.startswith(".env.")) and path != PurePosixPath(".env.example"))
                or any(part in {".retolab", ".retolab-setup-backups", ".ssh"} for part in path.parts)):
            print(f"Ruta privada en el índice: {str(path)!r}")
            errors += 1
            continue
        if mode not in (b"100644", b"100755"):
            print(f"Entrada no regular: {str(path)!r}")
            errors += 1
            continue
        data = subprocess.check_output(["git", "cat-file", "blob", digest])
        if SECRET.search(data):
            print(f"Posible credencial en {str(path)!r}; contenido omitido.")
            errors += 1
        if path.suffix.lower() == ".json" and re.search(rb'"format"\s*:\s*"retolab-workspace"', data):
            print(f"Copia privada en {str(path)!r}; contenido omitido.")
            errors += 1
        if revision is not None or path.suffix.lower() != ".md":
            continue
        text = re.sub(r"^```[^\n]*\n.*?^```[ \t]*$", "", data.decode(), flags=re.M | re.S)
        for angle, bare in LINK.findall(text):
            url = urlsplit(angle or bare)
            if url.scheme or url.netloc or not url.path:
                continue
            target = unquote(url.path)
            base = PurePosixPath(".") if target.startswith("/") else path.parent
            destination = PurePosixPath(posixpath.normpath(base / target.lstrip("/")))
            if destination not in entries and destination not in directories:
                print(f"Enlace relativo sin destino versionado en {str(path)!r}.")
                errors += 1
    return int(errors > 0)


if __name__ == "__main__":
    raise SystemExit(main(*sys.argv[1:]))
