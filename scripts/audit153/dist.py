"""Comprobar el payload real, perfiles y permisos; no instala ni publica."""
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tarfile
import tempfile
import zipfile

payload=Path(sys.argv[1]).resolve(strict=True)
data=payload.read_bytes()
with tarfile.open(payload) as tar:
    assert not any(n.endswith("/.env") for n in tar.getnames())
    print("native",hashlib.sha256(data).hexdigest(),"manifest bundled:",
          any(n.endswith("/manifest.json") for n in tar.getnames()))
with tempfile.TemporaryDirectory() as tmp:
    d=Path(tmp)
    subprocess.run([sys.executable,"scripts/portable/package.py",payload,d/"portable"],check=True)
    subprocess.run(["bash","scripts/package-extension.sh","--ref","23dc7fd3027b626b41e803b19959740accad7d86",
                    "--out",d/"extension"],check=True)
    for folder in ("portable","extension"):
        subprocess.run(["sha256sum","-c","SHA256SUMS"],cwd=d/folder,check=True)
    zips=list((d/"portable").glob("*.zip"))
    assert len(zips)==6
    for z in zips:
        with zipfile.ZipFile(z) as archive:
            assert archive.read("algora.tar.gz")==data
            assert ".env" not in archive.namelist()
    for profile,port in (("native",8741),("portable",18741)):
        file,=(d/"extension").glob(f"*-{profile}-*.zip")
        with zipfile.ZipFile(file) as archive:
            m=json.loads(archive.read("manifest.json"))
            assert m["permissions"]==["storage"]
            assert m["host_permissions"]==[f"http://127.0.0.1:{port}/*"]
            assert not any("tests/" in n for n in archive.namelist())
            print(profile,hashlib.sha256(file.read_bytes()).hexdigest())
