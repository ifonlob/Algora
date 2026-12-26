"""Cierre real en PG17 efímero: abortar escritura, competir y repetir."""
import concurrent.futures
import os
from pathlib import Path
import secrets
import subprocess
import sys
import threading
import uuid

sys.path.insert(0,"scripts/ci")
import upgrade as u

assert not os.getenv("DOCKER_HOST")
assert u.command("docker","context","inspect","--format","{{.Endpoints.docker.Host}}")=="unix:///var/run/docker.sock"
jar=Path(sys.argv[1]).resolve(strict=True)
pw=secrets.token_hex(24)
cid=subprocess.check_output(["docker","run","-d","--rm","--tmpfs","/var/lib/postgresql/data",
    "-p","127.0.0.1::5432","-e","POSTGRES_PASSWORD","postgres:17-alpine"],
    env=os.environ|{"POSTGRES_PASSWORD":pw},text=True).strip()

def sql(query):
    return u.command("docker","exec",cid,"psql","-XAt","-v","ON_ERROR_STOP=1","-U","postgres","-c",query)

try:
    u.wait(lambda:subprocess.call(["docker","exec",cid,"pg_isready","-U","postgres","-h","127.0.0.1"],
                                  stdout=subprocess.DEVNULL)==0)
    with u.backend(jar,cid,pw,"postgres") as api:
        w=api("workspace")
        flags=api("services")["judge"]
        assert not flags["lookup"] and not flags["assist"]
        s=api("sessions","POST",dict(problemId=116,goal="Auditoría",minutes=25),w)
        def revision(code):
            return api("problems/116/revisions","POST",dict(language="JAVA",code=code,name=code),w)
        a=revision("// A")
        b=revision("// B")
        body=dict(revisionId=a["id"],sessionId=s["id"],clientOperationId=str(uuid.uuid4()),
                  reference="Sintética",date=u.date.today().isoformat(),verdict="AC",
                  reflection="",autonomous=False,scheduleReview=False)
        path="problems/116/official?includeClose=true"
        def counts():
            return sql("""select (select count(*) from official_result),
                (select count(*) from practice_session where finished_at is not null),
                (select count(*) from learning_observation),
                (select count(*) from practice_session where review_rating is not null)""")
        sql("""create function fail_observation() returns trigger language plpgsql as
            $$ begin raise exception 'audit-only'; end $$;
            create trigger fail153 before insert on learning_observation for each row execute function fail_observation()""")
        try:
            api(path,"POST",body,w)
        except AssertionError as ex:
            assert ex.args[0]==(path,500),ex
        else:
            raise AssertionError("El fallo inyectado no abortó la confirmación")
        assert counts()=="0|0|0|0" and api("dashboard")["active"]["id"]==s["id"]
        print("AUDIT injected failure rollback",counts(),flush=True)
        sql("drop trigger fail153 on learning_observation")
        barrier=threading.Barrier(12,timeout=10)
        def submit(_):
            barrier.wait()
            return api(path,"POST",body,w)
        with concurrent.futures.ThreadPoolExecutor(12) as pool:
            results=list(pool.map(submit,range(12)))
        assert len({r["official"]["id"] for r in results})==1
        assert all(r["official"]["revisionId"]==a["id"] for r in results)
        assert sum(r["fresh"] and r["closedSessionId"]==s["id"] and r["closeReason"]=="CLOSED" for r in results)==1
        assert sum(not r["fresh"] and not r.get("closedSessionId") and r["closeReason"]=="REPLAY" for r in results)==11
        assert counts()=="1|1|1|0"
        assert sql("select r.code from practice_session s join revision r on r.id=s.revision_id")=="// A"
        model=u.adaptive(api)
        try:
            api(path,"POST",dict(body,revisionId=b["id"]),w)
        except AssertionError as ex:
            assert ex.args[0]==(path,409),ex
        else:
            raise AssertionError("Reutilización conflictiva aceptada")
        assert counts()=="1|1|1|0" and model==u.adaptive(api)
        assert all(x["ratingCount"]==0 for x in api("learning/fsrs/shadow")["problems"])
        print("AUDIT 1 CLOSED + 11 REPLAY; changed revision 409; official|closed|observation|rated",counts())
finally:
    subprocess.run(["docker","rm","-f",cid],check=True)
