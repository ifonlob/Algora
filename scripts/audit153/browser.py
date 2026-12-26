"""Parte de browser.sh que no habilita assist, con el JAR nativo y solo loopback."""
import os
from pathlib import Path
import shutil
import subprocess as sp
import sys
import tempfile
import time

sha="23dc7fd3027b626b41e803b19959740accad7d86"
env=dict(PATH=os.environ["PATH"],HOME=os.environ["HOME"])
assert not os.getenv("DOCKER_HOST") and not os.getenv("DOCKER_CONTEXT")
assert sp.check_output(["docker","context","inspect","--format","{{.Endpoints.docker.Host}}"],
                       env=env,text=True).strip()=="unix:///var/run/docker.sock"
with tempfile.TemporaryDirectory() as tmp, tempfile.TemporaryDirectory(dir=tmp) as sock:
    root=Path(tmp)
    sp.run(["tar","-x","-C",tmp],input=sp.check_output(["git","archive",sha]),check=True)
    script=root/"scripts/ci/browser.sh"
    first,marker,_=script.read_text().partition("# Contrato real Spring Boot")
    assert marker and "real-bridge-contract" not in first
    ready='generation=$(psql'
    assert first.count(ready)==1
    script.write_text(first.replace(ready,'''curl -q --noproxy '*' -fsS "$RETOLAB_E2E_URL/api/v1/services" |
  jq -e '.judge | select(.lookup == false and .assist == false) | {manual,lookup,assist}'
'''+ready))
    (root/"backend/target").mkdir()
    shutil.copyfile(sys.argv[1],root/"backend/target/retolab-audit.jar")
    for folder in ("node_modules","dist"):
        shutil.copytree(Path("frontend")/folder,root/"frontend"/folder,symlinks=True)
    cid=sp.check_output(["docker","run","--rm","-d","--network=none","--tmpfs","/var/lib/postgresql/data",
        "-v",sock+":/var/run/postgresql","-e","POSTGRES_USER=algora_ci","-e","POSTGRES_PASSWORD=ci-only",
        "postgres:17-alpine"],env=env,text=True).strip()
    try:
        for _ in range(60):
            if not sp.call(["docker","exec",cid,"pg_isready","-h","127.0.0.1","-U","algora_ci"],
                           env=env,stdout=sp.DEVNULL):
                break
            time.sleep(.5)
        else:
            raise TimeoutError("PostgreSQL")
        sp.run(["unshare","--user","--map-root-user","--net","--pid","--fork","--kill-child","--mount-proc",
                "bash","-ec",'''
ip link set lo up
socat TCP4-LISTEN:5432,bind=127.0.0.1,reuseaddr,fork UNIX-CONNECT:"$1/.s.PGSQL.5432" &
exec bash scripts/ci/browser.sh
''',"ci",sock],env=env|{"CI":"true","ALGORA_REQUIRE_BRAVE":"1"},cwd=root,check=True)
    finally:
        sp.run(["docker","stop",cid],env=env,check=True)
