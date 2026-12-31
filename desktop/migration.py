"""Ensayo V23 sintético en un proyecto nuevo; nunca acepta una base origen."""
from datetime import date
import argparse
import hashlib
import json
import os
from pathlib import Path
import sys
import tempfile
import time
import urllib.error
from unittest.mock import patch
import uuid

import algora

sys.path.insert(0, str(Path(__file__).resolve().parents[1]/"scripts/ci"))
from upgrade import compare


def seed(d):
    ws = d.api("workspace")

    def save(route, body, method="POST"):
        req = algora.web.Request(d.url+"/api/v1/"+route, json.dumps(body).encode(), {
            "X-RetoLab": "1", "Content-Type": "application/json",
            "X-RetoLab-Workspace": ws["generation"],
            "X-RetoLab-Preferences-Version": ws["preferencesVersion"]}, method=method)
        with algora.web.build_opener(algora.web.ProxyHandler({}), algora.LocalOnly()).open(req, timeout=15) as r:
            return json.load(r)

    try:
        save("judge/bridge/pair", {"extensionId": "a"*32})
    except urllib.error.HTTPError as error:
        assert error.code == 403 and b"puente_desactivado" in error.read()
    else:
        raise AssertionError("Emparejamiento inesperado")
    bridge = d.api("judge/bridge/pair")
    assert not bridge["enabled"] and not bridge["paired"] and not bridge.get("pendingChallengeId")
    print("G1: 403 puente_desactivado, sin sesión ni reto", flush=True)
    ws = save("workspace/preferences", {**ws["preferences"], "goal": "UAT 🌲", "minutes": 42}, "PUT")
    session = save("sessions", dict(problemId=116, goal="UAT", minutes=25))
    for language in ("JAVA", "CPP", "C"):
        code = dict(language=language, code="// UAT " + language + "\n")
        if language == "C":
            code["code"] += '#include <stdio.h>\nint main(void){puts("Hola mundo.");return 0;}'
        save("problems/116/draft?language="+language, dict(code, version=None), "PUT")
        rev = save("problems/116/revisions", dict(code, name="UAT"))
    # Declaración manual sintética exclusivamente en la API de loopback.
    save("problems/116/official", dict(revisionId=rev["id"], verdict="AC", date=str(date.today()),
         reference="Sintética", clientOperationId=str(uuid.uuid4()), sessionId=session["id"]))
    end = dict(code, reflection="UAT", autonomous=False, scheduleReview=True)
    save("sessions/"+session["id"], end, "PUT")
    review = save("sessions", dict(problemId=116, goal="Repaso", minutes=25, review=True))
    save("sessions/"+review["id"], dict(end, reviewRating="GOOD"), "PUT")
    test = save("problems/116/tests", dict(origin="PERSONAL", name="UAT", stdin="1\n", expected="Hola mundo.\n"))
    run = save("problems/116/runs", dict(code, tests=[test["id"]], id=str(uuid.uuid4())))
    for _ in range(120):
        result = d.api("runs/"+run["id"])
        if result["run"]["finishedAt"]:
            break
        time.sleep(.2)
    assert result["cases"][0]["result"]["outcome"] == "MATCH", result


def snapshot(d):
    def normalize(obj):
        if isinstance(obj, dict):
            return {k: normalize(v) for k, v in obj.items() if k != "computedAt"}
        if isinstance(obj, list):
            return list(map(normalize, obj))
        return obj
    states = normalize(d.api("learning/bkt/shadow")["states"])
    elo = normalize(d.api("learning/elo/shadow"))
    fsrs = normalize(d.api("learning/fsrs/shadow?problemId=116"))
    assert states and elo["counts"]["applied"] and fsrs["problems"][0]["ratingCount"]
    return d.api("backup"), (d.api("workspace"), states, elo, fsrs)


def verify(d, package, jdk, candidate, source_sha, target_sha):
    d.env.update(RETOLAB_API_PORT="29651", RETOLAB_WEB_PORT="29651",
                 RETOLAB_DB_PORT="59651", RETOLAB_RUNNER_PORT="29652", RETOLAB_SANDBOX_JDK=str(jdk))
    d.install([package, source_sha])
    d.select_release(d.selected())
    try:
        with d.database(), d.server():
            judge = d.api("services")["judge"]
            assert not any(judge[k] for k in ("lookup", "receipt", "assist", "autoSubmit", "verdictObserve",
                                               "backgroundTab"))
            seed(d)
            before, models = snapshot(d)
            print("MATCH local; 3 borradores, BKT, Elo y FSRS con evidencia", flush=True)
        original = d.selected()
        target = original
        if candidate:
            version = candidate.name.removeprefix("algora-").removesuffix(".tar.gz")
            d.unpack(candidate, version, target_sha)
            target = dict(version=version, digest=target_sha, db=original["db"])
        d.activate(original, target)
        seen = {original["db"]}
        for expected in ([target, original] if candidate else [target]):
            if len(seen) == 2:
                d.action("rollback")
            active = d.selected()
            d.select_release(active)
            assert active["digest"] == expected["digest"] and d.db not in seen
            seen.add(d.db)
            with d.database(), d.server():
                after, restored = snapshot(d)
                compare(before, after)
                for name, a, b in zip(("workspace", "BKT", "Elo", "FSRS"), models, restored):
                    assert a == b, name
                if candidate and active["digest"] == target_sha:
                    d.sql(d.db, """insert into revision(problem_id,code,name,kind)
                          values(116,'// UAT posterior','posterior','MANUAL')""")
                    before, models = snapshot(d)
                    assert any(r["code"] == "// UAT posterior" for r in before["tables"]["revision"])
            print("Reconciliación correcta:", active["version"], flush=True)
        for path in d.state.glob("backup-*"):
            print(path.suffix, hashlib.sha256(path.read_bytes()).hexdigest())
        print("Restauración en copia y comparación de modelos correctas")
    finally:
        d.compose("down", "-v")


if __name__ == "__main__":
    from uat import DIGEST
    from acceptance_upgrade import RELEASE
    if not __debug__:
        sys.exit("Se requieren aserciones")
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("package", "jdk"):
        parser.add_argument(arg, type=Path)
    parser.add_argument("candidate", type=Path, nargs="?")
    parser.add_argument("--source-sha", default=DIGEST)
    parser.add_argument("--target-sha", default=RELEASE)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as home, patch.dict(os.environ, {
            "HOME": home, "PATH": "/usr/bin:/bin", "XDG_RUNTIME_DIR": os.environ["XDG_RUNTIME_DIR"],
            "DBUS_SESSION_BUS_ADDRESS": os.environ["DBUS_SESSION_BUS_ADDRESS"]}, clear=True):
        with tempfile.TemporaryDirectory(dir=os.environ["XDG_RUNTIME_DIR"]) as runtime:
            algora.Desktop.runtime_name = Path(runtime).name
            verify(algora.Desktop(), args.package.resolve(), args.jdk.resolve(),
                   args.candidate.resolve() if args.candidate else None, args.source_sha, args.target_sha)
