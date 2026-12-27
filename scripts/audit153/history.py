"""Matriz local; desde raíz, tras compilar el candidato. Nunca usa una BD del host."""
import hashlib
import os
from pathlib import Path
import secrets
import subprocess as sp
import sys
import tempfile
import uuid

sys.path.insert(0, "scripts/ci")
import upgrade as u

tags = {
    "v1.0.0": "d2ecbec715f7fe31d2058d3e6cea8ea6a772a655",
    "v1.1.0": "e37c753a1ee535928af1e4f5a5a57da53483e0c5",
    "v1.1.1": "61b445c95564445b14bd0e29249772493bee60fa",
}
env = {k: os.environ[k] for k in ("PATH", "HOME")}
assert u.command("docker", "context", "inspect", "--format", "{{.Endpoints.docker.Host}}") == "unix:///var/run/docker.sock"
assert not os.getenv("DOCKER_HOST")
new = Path(sys.argv[1]).resolve(strict=True)
published = Path(sys.argv[2]).resolve(strict=True) if len(sys.argv) > 2 else None
expected_tar = {
    "v1.0.0": "51e23c5ce3db90a148184a649792a92dc996b98179acc1ad71661968a9d21dc9",
    "v1.1.0": "f55f8ec5f2048611900b5273f59593d6ae8fbfc1246a21a9103829f3db0cb0b2",
    "v1.1.1": "8c8a3b1e3e14b6715d426dd3853689249ef05c184babfc959be50097bc5fd83c",
}


def published_jar(tag, d):
    version = tag[1:]
    candidates = sorted(published.rglob(f"algora-{version}.tar.gz"))
    assert candidates, f"Falta el tar publicado de {tag} en {published}"
    archive = candidates[0]
    assert hashlib.sha256(archive.read_bytes()).hexdigest() == expected_tar[tag]
    import tarfile
    with tarfile.open(archive) as tar:
        entry, = [item for item in tar.getmembers() if item.name.endswith("/backend/algora.jar")]
        data = tar.extractfile(entry).read()
    out = d / f"published-{tag}.jar"
    out.write_bytes(data)
    print("PUBLISHED", tag, archive.name, hashlib.sha256(data).hexdigest(), flush=True)
    return out


def run(tag, commit, d):
    assert u.command("git", "rev-parse", tag+"^{commit}") == commit
    if published:
        old = published_jar(tag, d)
    else:
        sp.run(["tar", "-x", "-C", d], input=sp.check_output(["git", "archive", commit, "backend"]), check=True)
        sp.run(["./mvnw", "-ntp", "-B", "-DskipTests", "package"], cwd=d/"backend", env=env, check=True)
        old, = (d/"backend/target").glob("retolab-*.jar")
    pw = secrets.token_hex(24)
    cid = sp.check_output(["docker", "run", "--rm", "-d", "--tmpfs", "/var/lib/postgresql/data",
                           "-p", "127.0.0.1::5432", "-e", "POSTGRES_PASSWORD", "postgres:17-alpine"],
                          env=env | {"POSTGRES_PASSWORD": pw}, text=True).strip()
    prefix = ["docker", "exec", cid]
    def sql(db, query):
        return u.command(*prefix, "psql", "-XAt", "-U", "postgres", "-d", db, "-v", "ON_ERROR_STOP=1", "-c", query)
    version = "select max(version::int),bool_and(success) from flyway_schema_history"
    try:
        u.wait(lambda: sp.call([*prefix, "pg_isready", "-h", "127.0.0.1", "-U", "postgres"], stdout=sp.DEVNULL)==0)
        for db in ("source", "rollback", "logical"):
            u.command(*prefix, "createdb", "-U", "postgres", db)
        with u.backend(old, cid, pw, "source") as api:
            w = api("workspace")
            session = api("sessions", "POST", {"problemId":116,"minutes":25,"goal":"Sintético"}, w)
            for lang in ("JAVA","C","CPP"):
                code = dict(code="// árbol 🌲\r\n", language=lang)
                api("problems/116/draft?language="+lang, "PUT", dict(code,version=None), w)
                rev = api("problems/116/revisions","POST",dict(code,name="A"),w)
            api("problems/116/official","POST",dict(revisionId=rev["id"],verdict="AC",date=u.date.today().isoformat(),
                reference="Sintética",clientOperationId=str(uuid.uuid4()),sessionId=session["id"]),w)
            if api("dashboard")["active"]:
                api("sessions/"+session["id"],"PUT",dict(code,reflection="OK",autonomous=False,scheduleReview=True),w)
            before = api("backup")
            model = u.adaptive(api)
            start = sql("source",version)
            assert start.endswith("|t")
        dump = sp.check_output([*prefix,"pg_dump","-Fc","-U","postgres","source"])
        for db in ("source","logical","rollback"):
            if db=="rollback":
                sp.run(["docker","exec","-i",cid,"pg_restore","-U","postgres","--exit-on-error","-d",db],input=dump,check=True)
            with u.backend(old if db=="rollback" else new,cid,pw,db) as api:
                if db=="logical":
                    empty = api("workspace")
                    restored = api("backup","POST",before,empty)
                    assert restored["generation"] not in (empty["generation"],w["generation"])
                else:
                    assert api("workspace")==w
                if db!="rollback":
                    judge=api("services")["judge"]
                    assert not judge["assist"] and not judge["lookup"]
                end=sql(db,version)
                assert end==(start if db=="rollback" else "23|t")
                u.compare(before,api("backup"))
                assert u.adaptive(api)==model
                print("AUDIT",tag,db,start,"=>",end,"tables+BKT+Elo OK",flush=True)
    finally:
        sp.run(["docker","rm","-f",cid],check=True)


only = sys.argv[3] if len(sys.argv) > 3 else None
for name, sha in tags.items():
    if only and name != only:
        continue
    with tempfile.TemporaryDirectory() as tmp:
        run(name,sha,Path(tmp))
