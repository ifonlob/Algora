"""Verifica los activos publicados de GitHub y extrae sus JAR.

Uso sin red si el directorio ya contiene las descargas:

    python3 scripts/audit153/published.py /ruta/activos

Con red y gh instalado, --download descarga solo los activos indicados.
No arranca ningún JAR ni contacta con el juez.
"""
import hashlib
import io
from pathlib import Path
import re
import subprocess as sp
import sys
import tarfile
import zipfile

EXPECTED = {
    "v1.0.0": {
        "algora-1.0.0.tar.gz": "51e23c5ce3db90a148184a649792a92dc996b98179acc1ad71661968a9d21dc9",
    },
    "v1.1.0": {
        "algora-1.1.0.tar.gz": "f55f8ec5f2048611900b5273f59593d6ae8fbfc1246a21a9103829f3db0cb0b2",
        "algora-1.1.0-linux-x86_64.zip": "519d1cc472a38cd9a949f3b151b8daf45b674b8afe4d2b80da435d4f15de7332",
    },
    "v1.1.1": {
        "algora-1.1.1.tar.gz": "8c8a3b1e3e14b6715d426dd3853689249ef05c184babfc959be50097bc5fd83c",
        "algora-1.1.1-linux-x86_64.zip": "9e3cc2a16553b029d28da5a90a822978fc752622f801576c2d1497e76673bf10",
    },
}


def jar_from_tar(data):
    with tarfile.open(fileobj=io.BytesIO(data)) as tar:
        entry, = [item for item in tar.getmembers() if item.name.endswith("/backend/algora.jar")]
        return tar.extractfile(entry).read()


def schema(jar_bytes):
    with zipfile.ZipFile(io.BytesIO(jar_bytes)) as archive:
        versions = [int(match.group(1)) for name in archive.namelist()
                    if (match := re.fullmatch(r"BOOT-INF/classes/db/migration/V(\d+)__.+\.sql", name))]
    return max(versions)


def main():
    args = [arg for arg in sys.argv[1:] if arg != "--download"]
    assert len(args) == 1, "Indica un directorio de activos"
    root = Path(args[0]).resolve()
    root.mkdir(parents=True, exist_ok=True)
    if "--download" in sys.argv:
        for tag, files in EXPECTED.items():
            dest = root / tag
            dest.mkdir(parents=True, exist_ok=True)
            sp.run(["gh", "release", "download", tag, "--dir", str(dest), "--clobber",
                    "--pattern", "SHA256SUMS", *[arg for name in files for arg in ("--pattern", name)]],
                   check=True)
    out = root / "jars"
    out.mkdir(exist_ok=True)
    for tag, files in EXPECTED.items():
        dest = root / tag
        sums = (dest / "SHA256SUMS").read_text().splitlines()
        for name, expected in files.items():
            archive = dest / name
            assert archive.is_file(), archive
            digest = hashlib.sha256(archive.read_bytes()).hexdigest()
            assert digest == expected, (name, digest)
            assert f"{digest}  {name}" in sums, (name, "SHA256SUMS")
            print("ASSET", tag, name, digest)
        tar_name = f"algora-{tag[1:]}.tar.gz"
        jar = jar_from_tar((dest / tar_name).read_bytes())
        zip_name = f"algora-{tag[1:]}-linux-x86_64.zip"
        zip_path = dest / zip_name
        if zip_path.is_file():
            with zipfile.ZipFile(zip_path) as archive:
                payload = archive.read("algora.tar.gz")
            assert payload == (dest / tar_name).read_bytes(), zip_name
            assert jar_from_tar(payload) == jar, zip_name
        target = out / f"{tag}.jar"
        target.write_bytes(jar)
        print("JAR", tag, hashlib.sha256(jar).hexdigest(), "schema=V" + str(schema(jar)))


if __name__ == "__main__":
    main()
