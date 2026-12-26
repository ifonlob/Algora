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
for sha,version in [("d2ecbec715f7fe31d2058d3e6cea8ea6a772a655",18),
                    ("e37c753a1ee535928af1e4f5a5a57da53483e0c5",18),
                    ("61b445c95564445b14bd0e29249772493bee60fa",19)]:
    scope=vars(portable_rollback).copy()
    scope["PREVIOUS_SCHEMA"]=version
    exec(compile(src.replace("== 18","== PREVIOUS_SCHEMA").replace("(18 if","(PREVIOUS_SCHEMA if"),"guest-test","exec"),scope)
    with tempfile.TemporaryDirectory() as tmp:
        root=Path(tmp)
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
