"""Adaptador del huésped de pruebas: etiquetas compiladas + fallo tras migrar + reintento."""
from pathlib import Path
import hashlib
import os
import secrets
import shutil
import subprocess as sp
import sys
import tempfile

sys.path[:0] = ["scripts/ci","scripts/portable","scripts/tests"]
import upgrade
import portable_rollback

assert not os.getenv("DOCKER_HOST")
assert upgrade.command("docker","context","inspect","--format","{{.Endpoints.docker.Host}}")=="unix:///var/run/docker.sock"
src=Path("scripts/tests/portable_rollback.py").read_text()
src=src[src.index("def seed("):src.index('if __name__')]
src=src.replace('    api(f"sessions/', '    if api("dashboard")["active"]: api(f"sessions/')
src=src[:src.index('    for fault in (')]+'    for fault in ("after",""):\n'+src[src.index('        guest.fault = fault'):]
src=src.replace('len(backups) == 9','len(backups) == 2')
published = Path(sys.argv[2]).resolve(strict=True) if len(sys.argv) > 2 else None
expected_tar = {
    "d2ecbec715f7fe31d2058d3e6cea8ea6a772a655": "51e23c5ce3db90a148184a649792a92dc996b98179acc1ad71661968a9d21dc9",
    "e37c753a1ee535928af1e4f5a5a57da53483e0c5": "f55f8ec5f2048611900b5273f59593d6ae8fbfc1246a21a9103829f3db0cb0b2",
    "61b445c95564445b14bd0e29249772493bee60fa": "8c8a3b1e3e14b6715d426dd3853689249ef05c184babfc959be50097bc5fd83c",
}
tag_by_sha = {
    "d2ecbec715f7fe31d2058d3e6cea8ea6a772a655": "v1.0.0",
    "e37c753a1ee535928af1e4f5a5a57da53483e0c5": "v1.1.0",
    "61b445c95564445b14bd0e29249772493bee60fa": "v1.1.1",
}


def published_jar(sha, root):
    tag = tag_by_sha[sha]
    archive, = sorted(published.rglob(f"algora-{tag[1:]}.tar.gz"))
    assert hashlib.sha256(archive.read_bytes()).hexdigest() == expected_tar[sha]
    import tarfile
    with tarfile.open(archive) as tar:
        entry, = [item for item in tar.getmembers() if item.name.endswith("/backend/algora.jar")]
        data = tar.extractfile(entry).read()
    out = root / f"published-{tag}.jar"
    out.write_bytes(data)
    print("PUBLISHED", tag, hashlib.sha256(data).hexdigest(), flush=True)
    return out


for sha,version in [("d2ecbec715f7fe31d2058d3e6cea8ea6a772a655",18),
                    ("e37c753a1ee535928af1e4f5a5a57da53483e0c5",18),
                    ("61b445c95564445b14bd0e29249772493bee60fa",19)]:
    scope=vars(portable_rollback).copy()
    scope["PREVIOUS_SCHEMA"]=version
    exec(compile(src.replace("== 18","== PREVIOUS_SCHEMA").replace("(18 if","(PREVIOUS_SCHEMA if"),"guest-test","exec"),scope)
    with tempfile.TemporaryDirectory() as tmp:
        root=Path(tmp)
        if published:
            old = published_jar(sha, root)
        else:
            sp.run(["tar","-x","-C",tmp],input=sp.check_output(["git","archive",sha,"backend"]),check=True)
            sp.run(["./mvnw","-ntp","-B","-DskipTests","package"],cwd=root/"backend",check=True,
                   env={k:os.environ[k] for k in ("PATH","HOME")})
            old,=(root/"backend/target").glob("retolab-*.jar")
        def place(jar):
            key=hashlib.sha256(jar.read_bytes()).hexdigest()
            (root/key/"backend").mkdir(parents=True)
            shutil.copyfile(jar,root/key/"backend/algora.jar")
            return key
        prior=place(old)
        candidate=place(Path(sys.argv[1]))
        pw=secrets.token_hex(24)
        cid=sp.check_output(["docker","run","-d","--rm","--tmpfs","/var/lib/postgresql/data",
            "-p","127.0.0.1::5432","-e","POSTGRES_PASSWORD",upgrade.POSTGRES],
            env=os.environ|{"POSTGRES_PASSWORD":pw},text=True).strip()
        try:
            print("PORTABLE",sha,flush=True)
            scope["exercise"](root,prior,candidate,cid,pw)
        finally:
            sp.run(["docker","rm","-f",cid],check=True)
