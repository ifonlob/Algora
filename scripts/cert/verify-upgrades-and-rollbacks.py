#!/usr/bin/env python3
"""Verifica actualización, backup (v5/v6), restauración y rollback desde v1.0.0, v1.1.0 y v1.1.1 hacia v1.2.0."""

import argparse
import contextlib
from datetime import date
import hashlib
import io
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import tarfile
import tempfile
import urllib.request
import uuid

ROOT = Path(__file__).resolve().parents[2]
sys.path[:0] = [str(ROOT / "scripts/ci"), str(ROOT / "scripts/portable")]
import activate  # noqa: E402
import upgrade  # noqa: E402

RELEASES = {
    "1.0.0": {
        "sha256": "51e23c5ce3db90a148184a649792a92dc996b98179acc1ad71661968a9d21dc9",
        "flyway": 18,
        "url": "https://github.com/ifonlob/Algora/releases/download/v1.0.0/algora-1.0.0.tar.gz",
    },
    "1.1.0": {
        "sha256": "f55f8ec5f2048611900b5273f59593d6ae8fbfc1246a21a9103829f3db0cb0b2",
        "flyway": 18,
        "url": "https://github.com/ifonlob/Algora/releases/download/v1.1.0/algora-1.1.0.tar.gz",
    },
    "1.1.1": {
        "sha256": "8c8a3b1e3e14b6715d426dd3853689249ef05c184babfc959be50097bc5fd83c",
        "flyway": 19,
        "url": "https://github.com/ifonlob/Algora/releases/download/v1.1.1/algora-1.1.1.tar.gz",
    },
}

CANDIDATE_VERSION = max(
    int(match.group(1))
    for path in (ROOT / "backend/src/main/resources/db/migration").glob("V*__*.sql")
    if (match := re.match(r"^V(\d+)__", path.name))
)


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def ensure_release_tarball(version: str, cache_dir: Path) -> Path:
    meta = RELEASES[version]
    cache_dir.mkdir(parents=True, exist_ok=True)
    target = cache_dir / f"algora-{version}.tar.gz"
    if target.is_file() and sha256_file(target) == meta["sha256"]:
        return target
    tmp = target.with_suffix(".part")
    urllib.request.urlretrieve(meta["url"], tmp)
    digest = sha256_file(tmp)
    if digest != meta["sha256"]:
        tmp.unlink(missing_ok=True)
        raise RuntimeError(f"SHA-256 inválido para v{version}: {digest} != {meta['sha256']}")
    tmp.replace(target)
    return target


def extract_jar(archive: Path, base: Path) -> tuple[str, Path]:
    digest = sha256_file(archive)
    jar = base / digest / "backend/algora.jar"
    if not jar.is_file():
        with tarfile.open(archive) as tar:
            entry, = [e for e in tar if e.isfile() and e.name.endswith("/backend/algora.jar")]
            jar.parent.mkdir(parents=True, exist_ok=True)
            jar.write_bytes(tar.extractfile(entry).read())
    return digest, jar


def seed_release(api, version: str):
    ws = api("workspace")
    ws = api("workspace/preferences", "PUT", {**ws["preferences"], "minutes": 42}, ws)
    practice = api("sessions", "POST", {"problemId": 116, "goal": f"Práctica {version}", "minutes": 25}, ws)
    for lang, code in (
        ("JAVA", "// árbol 🌲\nclass Main { public static void main(String[] a) {} }\n"),
        ("C", "#include <stdio.h>\nint main(void){return 0;}\n"),
        ("CPP", "#include <iostream>\nint main(){return 0;}\n"),
    ):
        api(f"problems/116/draft?language={lang}", "PUT", {"code": code, "language": lang, "version": None}, ws)
    rev = api(
        "problems/116/revisions",
        "POST",
        {"code": "// árbol 🌲\r\n", "language": "CPP", "name": f"Rev {version}"},
        ws,
    )
    api(
        "problems/116/official",
        "POST",
        {
            "revisionId": rev["id"],
            "verdict": "AC",
            "date": date.today().isoformat(),
            "reference": f"Sintética-{version}",
            "clientOperationId": str(uuid.uuid4()),
            "sessionId": practice["id"],
        },
        ws,
    )
    api(
        f"sessions/{practice['id']}",
        "PUT",
        {
            "code": "// árbol 🌲\r\n",
            "language": "CPP",
            "reflection": f"Prueba actualización {version}",
            "autonomous": False,
            "scheduleReview": True,
        },
        ws,
    )
    paused = api("sessions", "POST", {"problemId": 621, "goal": "Repaso", "minutes": 20, "review": True}, ws)
    api(f"sessions/{paused['id']}/pause", "PUT", None, ws)
    backup = api("backup")
    for table in ("draft", "revision", "official_result", "practice_session", "learning_observation"):
        assert backup["tables"][table], f"{version}: tabla vacía {table}"
    assert len(backup["tables"]["draft"]) >= 3
    return ws, backup, upgrade.adaptive(api)


def flyway_state(container: str, dbname: str) -> tuple[int, bool]:
    out = upgrade.command(
        "docker", "exec", "-u", "postgres", container,
        "psql", "-XAt", "-d", dbname, "-c",
        "SELECT max(version::int), bool_and(success) FROM flyway_schema_history",
    )
    ver_s, ok_s = out.strip().split("|")
    return int(ver_s), ok_s == "t"


def verify_native_upgrade_restore_rollback(version: str, old_jar: Path, new_jar: Path, work_dir: Path) -> dict:
    expected_old_v = RELEASES[version]["flyway"]
    secret = secrets.token_hex(24)
    cid = upgrade.command(
        "docker", "run", "--rm", "-d", "--tmpfs", "/var/lib/postgresql/data",
        "-e", f"POSTGRES_PASSWORD={secret}", "-p", "127.0.0.1::5432", upgrade.POSTGRES,
    )
    try:
        upgrade.wait(lambda: subprocess.call(
            ["docker", "exec", cid, "pg_isready", "-h", "127.0.0.1", "-U", "postgres"],
            stdout=subprocess.DEVNULL,
        ) == 0)
        for db in ("upgrade_db", "restore_db", "rollback_db"):
            upgrade.command("docker", "exec", "-u", "postgres", cid, "createdb", "-U", "postgres", db)

        with upgrade.backend(old_jar, cid, secret, "upgrade_db") as api:
            ws_old, before, model_before = seed_release(api, version)
        old_v, old_ok = flyway_state(cid, "upgrade_db")
        assert old_v == expected_old_v and old_ok, (old_v, old_ok)

        dump = work_dir / f"before-{version}.dump"
        with dump.open("wb") as stream:
            subprocess.run(
                ["docker", "exec", "-u", "postgres", cid, "pg_dump", "-U", "postgres", "-Fc", "upgrade_db"],
                stdout=stream, check=True,
            )
        dump_sha = sha256_file(dump)

        with upgrade.backend(new_jar, cid, secret, "upgrade_db") as api:
            assert api("workspace") == ws_old
            after_upgrade = api("backup")
            upgrade.compare(before, after_upgrade)
            assert upgrade.adaptive(api) == model_before
            svc = api("services")
            assert svc["judge"]["manual"] is True
            assert svc["judge"]["lookup"] is False
            assert svc["judge"]["assist"] is False
            if version == "1.1.1":
                fp_rows = [r.get("close_fingerprint_v1") for r in after_upgrade["tables"]["official_result"]]
                assert any(fp_rows), "v1.1.1 -> v1.2.0 debe conservar close_fingerprint_v1"
        new_v, new_ok = flyway_state(cid, "upgrade_db")
        assert new_v == CANDIDATE_VERSION and new_ok, (new_v, new_ok)

        with upgrade.backend(new_jar, cid, secret, "restore_db") as api:
            empty = api("workspace")
            restored = api("backup", "POST", before, empty)
            assert restored["generation"] not in (ws_old["generation"], empty["generation"])
            upgrade.compare(before, api("backup"))
            assert upgrade.adaptive(api) == model_before

        with dump.open("rb") as stream:
            subprocess.run(
                ["docker", "exec", "-i", "-u", "postgres", cid, "pg_restore", "-U", "postgres", "--exit-on-error", "-d", "rollback_db"],
                stdin=stream, check=True,
            )
        with upgrade.backend(old_jar, cid, secret, "rollback_db") as api:
            assert api("workspace") == ws_old
            upgrade.compare(before, api("backup"))
            assert upgrade.adaptive(api) == model_before
        rb_v, rb_ok = flyway_state(cid, "rollback_db")
        assert rb_v == expected_old_v and rb_ok, (rb_v, rb_ok)

        return {
            "old_flyway": old_v,
            "new_flyway": new_v,
            "rollback_flyway": rb_v,
            "backup_version_in": before["version"],
            "backup_version_after_upgrade": after_upgrade["version"],
            "dump_sha256": dump_sha,
            "direct_upgrade": "PASS",
            "json_restore": "PASS",
            "native_rollback": "PASS",
        }
    finally:
        upgrade.command("docker", "rm", "-f", cid)


def verify_portable_fault_rollback(version: str, old_archive: Path, new_archive: Path) -> dict:
    expected_old_v = RELEASES[version]["flyway"]
    with tempfile.TemporaryDirectory(prefix=f"algora-rb-{version}-") as tmp:
        base = Path(tmp)
        old_digest, _ = extract_jar(old_archive, base)
        new_digest, _ = extract_jar(new_archive, base)
        secret = secrets.token_hex(24)
        cid = upgrade.command(
            "docker", "run", "--rm", "-d", "--tmpfs", "/var/lib/postgresql/data",
            "-e", f"POSTGRES_PASSWORD={secret}", "-p", "127.0.0.1::5432", upgrade.POSTGRES,
        )
        try:
            def backend(binary):
                return upgrade.backend(base / binary / "backend/algora.jar", cid, secret, "algora", user="algora")

            def pg(*args, **kwargs):
                return subprocess.run(["docker", "exec", "-i", "-u", "postgres", cid, *args], check=True, **kwargs)

            upgrade.wait(lambda: subprocess.call(
                ["docker", "exec", cid, "pg_isready", "-h", "127.0.0.1", "-U", "postgres"],
                stdout=subprocess.DEVNULL,
            ) == 0)
            pg("psql", "-Xq", "-v", "ON_ERROR_STOP=1", input=f"CREATE ROLE algora LOGIN PASSWORD '{secret}'".encode())
            pg("createdb", "-U", "postgres", "-O", "algora", "algora")
            with backend(old_digest) as api:
                ws, before, model = seed_release(api, version)
            (base / "current").symlink_to(old_digest)
            (base / "jdk").symlink_to("1" * 64)
            for name in ("unit", "control", "next-unit", "run.sh"):
                (base / name).write_text(name)

            class Guest(activate.Installer):
                fault = ""
                running = False
                migrated = False

                def postgres(self, *args, **kwargs):
                    if args[0] == "pg_dump" and self.fault == "dump":
                        raise OSError("dump")
                    if args[0] == "pg_restore" and self.fault == "truncated":
                        kwargs["stdin"].seek(512)
                    return pg(*args, **kwargs)

                def systemctl(self, action):
                    assert action in ("stop", "daemon-reload")
                    if action == "stop":
                        self.running = False

                def swap(self, source, target):
                    if self.fault == "restore" and source.startswith("algora_saved_"):
                        raise OSError("restore")
                    super().swap(source, target)
                    if self.fault == "kill" and source.startswith("algora_stage_"):
                        os._exit(79)
                    if self.fault == "kill-restore" and source.startswith("algora_saved_"):
                        os._exit(79)

                def start(self):
                    binary = os.readlink(base / "current")
                    self.running = True
                    if binary == old_digest:
                        assert self.identity("algora") == original
                        assert (base / "unit").read_text() == "unit"
                        assert (base / "control").read_text() == "control"
                        if self.fault == "old-health":
                            raise OSError("old-health")
                    if binary == new_digest and self.fault == "migration":
                        self.sql("algora", """
                            CREATE SEQUENCE ddl_seen;
                            GRANT USAGE ON SEQUENCE ddl_seen TO algora;
                            CREATE FUNCTION interrupt() RETURNS event_trigger LANGUAGE plpgsql AS
                            $$ BEGIN
                                PERFORM nextval('ddl_seen');
                                RAISE EXCEPTION 'injected ALTER TABLE failure';
                            END $$;
                            CREATE EVENT TRIGGER fail_ddl ON ddl_command_end
                            WHEN TAG IN ('ALTER TABLE') EXECUTE FUNCTION interrupt()""")
                        try:
                            with backend(new_digest):
                                raise RuntimeError("unexpected startup")
                        except AssertionError:
                            assert self.sql("algora", "SELECT is_called FROM ddl_seen") == "t"
                            assert self.identity("algora")["version"] == expected_old_v
                            self.migrated = True
                            raise OSError("migration") from None
                    with backend(binary) as api:
                        assert api("workspace") == ws
                        upgrade.compare(before, api("backup"))
                        assert upgrade.adaptive(api) == model
                        assert self.identity("algora")["version"] == (
                            expected_old_v if binary == old_digest else CANDIDATE_VERSION
                        )
                        if binary == new_digest:
                            self.migrated = True
                        if binary == new_digest and self.fault:
                            if self.fault == "generation":
                                return str(uuid.uuid4())
                            raise OSError("after migration")
                        return api("workspace")["generation"]

            guest = Guest(base, base / "unit")
            original = guest.identity("algora")
            assert original["version"] == expected_old_v, original
            faults = ("dump", "truncated", "migration", "after", "generation", "restore", "old-health",
                      "kill", "kill-restore", "")
            for fault in faults:
                guest.fault = fault
                guest.migrated = False
                if fault.startswith("kill"):
                    pid = os.fork()
                    if not pid:
                        guest.install(new_digest, "2" * 64, base)
                        os._exit(1)
                    assert os.waitpid(pid, 0)[1] == 79 << 8
                else:
                    with contextlib.redirect_stderr(io.StringIO()) as messages:
                        try:
                            guest.install(new_digest, "2" * 64, base)
                        except (OSError, RuntimeError, subprocess.CalledProcessError) as error:
                            assert fault, error
                        else:
                            assert not fault
                    assert guest.migrated == (fault not in ("dump", "truncated"))
                    if fault in ("restore", "old-health"):
                        assert "Se recuperó" not in messages.getvalue() and "repite update" in messages.getvalue()
                    elif fault:
                        assert "Se recuperó" in messages.getvalue()
                if fault in ("restore", "old-health", "kill", "kill-restore"):
                    assert guest.pending.exists()
                    assert b"pendiente" in (base / "control").read_bytes()
                    if not fault.startswith("kill"):
                        assert not guest.running
                    guest.fault = ""
                    guest.recover()
                assert not guest.pending.exists() and guest.running
                assert os.readlink(base / "current") == (old_digest if fault else new_digest)
                assert guest.identity("algora")["version"] == (expected_old_v if fault else CANDIDATE_VERSION)
            assert guest.identity("algora")["oid"] != original["oid"]
            backups = list(base.glob("backup-*.dump"))
            assert len(backups) == 9
            for dump in backups:
                assert dump.stat().st_mode & 0o077 == 0
                assert sha256_file(dump) == dump.with_suffix(".sha256").read_text().split()[0]
            return {
                "old_flyway": expected_old_v,
                "new_flyway": CANDIDATE_VERSION,
                "faults_verified": list(faults[:-1]) + ["clean-upgrade"],
                "dump_files_0600_verified": len(backups),
                "portable_fault_rollback": "PASS",
            }
        finally:
            upgrade.command("docker", "rm", "-f", cid)


def verify_backup_v6_roundtrip(new_jar: Path) -> dict:
    secret = secrets.token_hex(24)
    cid = upgrade.command(
        "docker", "run", "--rm", "-d", "--tmpfs", "/var/lib/postgresql/data",
        "-e", f"POSTGRES_PASSWORD={secret}", "-p", "127.0.0.1::5432", upgrade.POSTGRES,
    )
    try:
        upgrade.wait(lambda: subprocess.call(
            ["docker", "exec", cid, "pg_isready", "-h", "127.0.0.1", "-U", "postgres"],
            stdout=subprocess.DEVNULL,
        ) == 0)
        for db in ("v6_src", "v6_dst"):
            upgrade.command("docker", "exec", "-u", "postgres", cid, "createdb", "-U", "postgres", db)

        with upgrade.backend(new_jar, cid, secret, "v6_src") as api:
            ws = api("workspace")
            practice = api("sessions", "POST", {"problemId": 116, "goal": "Prueba v6", "minutes": 25}, ws)
            code = {"code": "class Main { public static void main(String[] a) {} }\n", "language": "JAVA"}
            api("problems/116/draft?language=JAVA", "PUT", {**code, "version": None}, ws)
            rev = api("problems/116/revisions", "POST", {**code, "name": "Rev v6"}, ws)
            intent = api(
                "problems/116/judge-submissions",
                "POST",
                {
                    "clientOperationId": str(uuid.uuid4()),
                    "revisionId": rev["id"],
                    "language": "JAVA",
                    "channel": "D_PLUS",
                    "sessionId": practice["id"],
                },
                ws,
            )
            api(
                f"judge-submissions/{intent['id']}/confirm",
                "POST",
                {
                    "version": intent["version"],
                    "clientOperationId": str(uuid.uuid4()),
                    "attested": True,
                    "remoteId": "987654",
                    "verdict": "AC",
                    "date": date.today().isoformat(),
                    "reference": "Sintética v6",
                    "sessionId": practice["id"],
                    "close": True,
                    "reflection": "Prueba roundtrip v6",
                    "autonomous": True,
                    "scheduleReview": True,
                    "reviewRating": None,
                },
                ws,
            )
            b6 = api("backup")
            model_v6 = upgrade.adaptive(api)
            assert b6["version"] == 6, b6["version"]
            assert len(b6["tables"]["judge_link"]) == 1
            link = b6["tables"]["judge_link"][0]
            assert link["channel"] == "D_PLUS" and link["binding"] == "DECLARADO"
            assert "imported_history" not in link
            forbidden = {"judge_profile", "judge_intent", "judge_intent_event",
                         "judge_poll_scope", "judge_request_gate", "judge_submission_budget"}
            assert forbidden.isdisjoint(b6["tables"].keys())

        with upgrade.backend(new_jar, cid, secret, "v6_dst") as api:
            empty = api("workspace")
            restored = api("backup", "POST", b6, empty)
            assert restored["generation"] not in (ws["generation"], empty["generation"])
            upgrade.compare(b6, api("backup"))
            assert upgrade.adaptive(api) == model_v6

        return {
            "backup_version": b6["version"],
            "judge_link_rows": len(b6["tables"]["judge_link"]),
            "operational_tables_excluded": True,
            "v6_roundtrip": "PASS",
        }
    finally:
        upgrade.command("docker", "rm", "-f", cid)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True, help="Ruta a algora-1.2.0-*.tar.gz")
    parser.add_argument("--cache", type=Path, default=ROOT / ".retolab/g2/releases-cache")
    parser.add_argument("--versions", nargs="+", default=["1.0.0", "1.1.0", "1.1.1"], choices=list(RELEASES))
    parser.add_argument("--skip-v6", action="store_true", help="Omite la prueba adicional de Backup v6")
    parser.add_argument("--only-v6", action="store_true", help="Ejecuta solo el roundtrip de Backup v6")
    args = parser.parse_args()

    if not __debug__:
        parser.error("Requiere aserciones activas (no usar python -O).")
    if not args.candidate.is_file():
        parser.error(f"No existe el tarball candidato: {args.candidate}")

    summary = {"candidate": str(args.candidate), "candidate_flyway": CANDIDATE_VERSION, "versions": {}}
    with tempfile.TemporaryDirectory(prefix="algora-cert-upgrades-") as tmp:
        work = Path(tmp)
        _, new_jar = extract_jar(args.candidate, work)
        for version in ([] if args.only_v6 else args.versions):
            print(f"=== Verificando v{version} -> v1.2.0 (V{CANDIDATE_VERSION}) ===", flush=True)
            old_tar = ensure_release_tarball(version, args.cache)
            _, old_jar = extract_jar(old_tar, work)
            native_res = verify_native_upgrade_restore_rollback(version, old_jar, new_jar, work)
            portable_res = verify_portable_fault_rollback(version, old_tar, args.candidate)
            summary["versions"][version] = {"native": native_res, "portable": portable_res}
            print(f"[PASS] v{version}: nativo + portátil rollback OK", flush=True)

        if not args.skip_v6:
            print("=== Verificando Backup v6 roundtrip (judge_link sin secretos) ===", flush=True)
            summary["backup_v6"] = verify_backup_v6_roundtrip(new_jar)
            print("[PASS] Backup v6 roundtrip OK", flush=True)

    print(json.dumps(summary, indent=2, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
