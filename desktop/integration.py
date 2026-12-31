"""Prueba destructiva confinada a un HOME nuevo y un proyecto Compose aleatorio."""
import hashlib
import contextlib
import json
import os
import signal
from pathlib import Path
import subprocess as sp
import sys
import tempfile
import urllib.error
from unittest.mock import patch

import algora


def verify(d, package, legacy, installed=False):
    digest = hashlib.sha256(package.read_bytes()).hexdigest()
    if installed:
        assert d.selected()["digest"] == digest
    else:
        d.install([package, digest])
        d.install([package, digest])
    for path in (d.data / "applications").glob("*.desktop"):
        sp.run(["desktop-file-validate", path], check=True)
    target = json.loads(d.current.read_text())
    old = dict(version="1.1.1", db="retolab",
               digest="8c8a3b1e3e14b6715d426dd3853689249ef05c184babfc959be50097bc5fd83c")
    d.unpack(legacy, old["version"], old["digest"])
    d.commit_release(old)
    d.select_release(old)
    try:
        with patch.object(d, "backup", side_effect=InterruptedError):
            try:
                d.activate(old, target)
            except InterruptedError:
                pass
            else:
                raise AssertionError("Falta interrupción en instalación nueva")
        print("Instalación vacía: inicialización previa a la actualización", flush=True)
        with d.database(), d.server():
            assert d.identity(d.db)["version"] == 19
            assert d.sql(d.db, "select count(*) from import_job") == "0"
            d.sql(d.db, """insert into revision(problem_id,code,name,kind)
                  select min(id),'// desktop','desktop','MANUAL' from problem""")
        print("V19 + revisión sintética", flush=True)
        original = d.current.read_bytes()
        with patch.object(d, "contents", side_effect=InterruptedError):
            try:
                d.activate(old, target)
            except InterruptedError:
                pass
            else:
                raise AssertionError("Falta interrupción")
        assert d.current.read_bytes() == original
        print("Interrupción antes de migrar: selector intacto", flush=True)
        # Solo en la copia desechable: interrumpir la transacción V20 al
        # terminar su primer ALTER TABLE, antes de registrar la migración.
        server = d.server
        failed = []

        @contextlib.contextmanager
        def abort_ddl():
            if d.db.startswith("stage_"):
                failed.append(d.db)
                d.sql(d.db, """
                    CREATE FUNCTION interrupt_ddl() RETURNS event_trigger LANGUAGE plpgsql AS $$
                    BEGIN RAISE EXCEPTION 'UAT_STOP_DDL'; END $$;
                    CREATE EVENT TRIGGER stop_ddl ON ddl_command_end
                    WHEN TAG IN ('ALTER TABLE') EXECUTE FUNCTION interrupt_ddl();
                """)
            with server():
                yield

        with patch.object(d, "server", abort_ddl):
            try:
                d.activate(old, target)
            except RuntimeError:
                assert failed and "UAT_STOP_DDL" in d.log.read_text(errors="replace")
            else:
                raise AssertionError("El corte DDL no se produjo")
        assert d.selected() == old
        d.select_release(old)
        with d.database():
            assert d.identity(failed[0])["version"] == 19
            assert d.sql(failed[0], """select count(*) from pg_constraint where
                         conname='revision_problem_id_language_unique'""") == "0"
            assert d.sql(d.db, "select count(*) from revision where code='// desktop'") == "1"
        print("V20 interrumpida en DDL: transacción revertida; original intacto", flush=True)
        # Corte real del supervisor desechable tras Flyway, con procesos aún vivos.
        child = os.fork()
        if child == 0:
            api = d.api
            def cut(route):
                result = api(route)
                if route == "workspace" and d.db.startswith("stage_"):
                    os.kill(os.getpid(), signal.SIGKILL)
                return result
            try:
                d.api = cut
                d.activate(old, target)
            finally:
                os._exit(25)
        _, status = os.waitpid(child, 0)
        assert os.waitstatus_to_exitcode(status) == -signal.SIGKILL
        assert d.lease.exists() and d.db_intent.exists() and d.selected() == old
        d.recover_services()
        assert not d.lease.exists() and not d.db_intent.exists()
        d.select_release(old)
        with d.database():
            assert d.identity(d.db)["version"] == 19
            assert d.sql(d.db, "select count(*) from revision where code='// desktop'") == "1"
        print("SIGKILL después de Flyway: procesos recuperados y V19 intacta", flush=True)
        d.activate(old, target)
        active = json.loads(d.current.read_text())
        d.select_release(active)
        with d.database(), d.server():
            assert d.identity(d.db)["version"] == 23
            assert d.sql(d.db, "select count(*) from revision where code='// desktop'") == "1"
            pid = d.sql(d.db, "select min(id) from problem")
            assert d.api("problems/" + pid)
            req = algora.web.Request(d.url + "/api/v1/problems/" + pid,
                                     headers={"Sec-Fetch-Site": "same-site"})
            try:
                algora.web.build_opener(algora.web.ProxyHandler({})).open(req)
            except urllib.error.HTTPError as error:
                assert error.code == 403 and b"solo_local" in error.read()
            else:
                raise AssertionError("Filtro local inactivo")
        print("V23, persistencia, ficha y filtro confirmados", flush=True)
        # Spring desaparece con trabajo en curso. El runner sobrevive al supervisor.
        child = os.fork()
        if child == 0:
            try:
                with d.database(), d.server():
                    lease = json.loads(d.lease.read_bytes())
                    backend, = [c for c in lease["children"] if c["role"] == "backend"]
                    os.kill(backend["pid"], signal.SIGKILL)
                    os.waitpid(backend["pid"], 0)
                    d.sql(d.db, """insert into execution(id,problem_id,revision_id,request_hash,state,comparator)
                          select gen_random_uuid(),problem_id,id,'synthetic','RUNNING','EXACT'
                          from revision where code='// desktop' limit 1""")
                    assert d.busy()
                    os._exit(91)
            finally:
                os._exit(26)
        assert os.waitstatus_to_exitcode(os.waitpid(child, 0)[1]) == 91
        d.recover_services()
        d.select_release(active)
        with d.database(), d.server():
            assert d.sql(d.db, "select state from execution where request_hash='synthetic'") == "FAILED"
            if installed:
                from migration import seed, snapshot, compare
                seed(d)
                export, models = snapshot(d)
        print("Spring interrumpido: runner recuperado y ejecución marcada FAILED", flush=True)
        try:
            d.activate(active, old, rollback=True)
        except RuntimeError as error:
            assert "incompatible" in str(error)
        else:
            raise AssertionError("Downgrade indebido")
        d.activate(active, target, rollback=True)
        with d.database():
            assert d.sql(d.db, "select count(*) from revision where code='// desktop'") == "1"
            if installed:
                with d.server():
                    restored, current = snapshot(d)
                    compare(export, restored)
                    assert models == current
                    print("KVM: datos, ajustes, BKT, Elo y FSRS reconciliados", flush=True)
        d.action("uninstall")
        assert d.current.exists() and not (d.bin / "algora.py").exists()
        d.install([])
        print("Rollback mismo esquema, rechazo V19 y reinstalación correctos", flush=True)
    finally:
        d.compose("down", "-v")


if __name__ == "__main__":
    os.umask(0o077)
    package, legacy, jdk = map(lambda value: Path(value).resolve(), sys.argv[1:])
    with tempfile.TemporaryDirectory() as tmp:
        bus = os.environ["DBUS_SESSION_BUS_ADDRESS"]
        with patch.dict(os.environ, {"HOME": tmp, "PATH": "/usr/bin:/bin",
                                    "DBUS_SESSION_BUS_ADDRESS": bus}, clear=True):
            d = algora.Desktop()
            d.env.update(RETOLAB_API_PORT="29751", RETOLAB_WEB_PORT="29751",
                         RETOLAB_RUNNER_PORT="29752", RETOLAB_DB_PORT="59451",
                         RETOLAB_SANDBOX_JDK=str(jdk))
            try:
                verify(d, package, legacy)
            except Exception:
                if d.log.exists():
                    print(d.log.read_text()[-2500:])
                raise
