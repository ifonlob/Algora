"""Root-only, under the guest installer lock. Migrate a restored copy, never the original."""
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import signal
import subprocess
import sys
import zipfile


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def sync(directory):
    fd = os.open(directory, os.O_DIRECTORY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def write(path, data, mode=0o600):
    temp = path.with_name(path.name + ".tmp")
    with temp.open("wb") as stream:
        stream.write(data)
        os.fchmod(stream.fileno(), mode)
        os.fsync(stream.fileno())
    temp.replace(path)
    sync(path.parent)


def schema(jar):
    with zipfile.ZipFile(jar) as archive:
        return max(int(m[1]) for name in archive.namelist()
                   if (m := re.fullmatch(r"BOOT-INF/classes/db/migration/V(\d+)__.+\.sql", name)))


class Installer:
    def __init__(self, base, unit):
        self.base = base
        self.unit = unit
        self.control = base / "control"
        self.pending = base / "pending"

    def postgres(self, *args, **kwargs):
        return subprocess.run(["runuser", "-u", "postgres", "--", *args], cwd="/", check=True, **kwargs)

    def sql(self, db, statement):
        return self.postgres("psql", "-XAtq", "-v", "ON_ERROR_STOP=1", "-d", db,
                             input=statement.encode(), stdout=subprocess.PIPE).stdout.decode().strip()

    def oid(self, db):
        return int(self.sql("postgres", f"SELECT oid FROM pg_database WHERE datname='{db}'"))

    def identity(self, db):
        generation, version = self.sql(db, """
            SELECT generation, (SELECT max(version::int) FROM flyway_schema_history WHERE success)
            FROM workspace""").split("|")
        return {"oid": self.oid(db), "generation": generation, "version": int(version)}

    def contents(self, db):
        # Compare every public table, independently of physical row order. No user data in logs.
        return self.sql(db, r"""
            SELECT format($query$
                SELECT %L, count(*), md5(string_agg(digest, '' ORDER BY digest))
                FROM (SELECT md5(to_jsonb(t)::text) AS digest FROM public.%I t) rows
            $query$, tablename, tablename)
            FROM pg_tables WHERE schemaname='public' ORDER BY tablename
            \gexec
        """)

    def clone(self, token, original):
        backup = self.base / f"backup-{token}.dump"
        partial = backup.with_suffix(".part")
        with partial.open("xb") as stream:
            os.fchmod(stream.fileno(), 0o600)
            self.postgres("pg_dump", "-Fc", "algora", stdout=stream)
            os.fsync(stream.fileno())
        partial.rename(backup)
        with backup.open("rb") as stream:
            digest = hashlib.file_digest(stream, "sha256").hexdigest()
        write(backup.with_suffix(".sha256"), f"{digest}  {backup.name}\n".encode())
        stage = "algora_stage_" + token
        self.sql("postgres", f"CREATE DATABASE {stage} OWNER algora TEMPLATE template0")
        with backup.open("rb") as stream:
            self.postgres("pg_restore", "--single-transaction", "--exit-on-error", "--no-owner",
                          "--role=algora", "-d", stage, stdin=stream)
        candidate = self.identity(stage)
        require(candidate == dict(original, oid=candidate["oid"]) and
                self.contents(stage) == self.contents("algora"), "La copia no reproduce la base original")
        write(self.pending / "stage", str(candidate["oid"]).encode())
        self.swap(stage, "algora_saved_" + token)
        return candidate

    def swap(self, source, target):
        # Both renames commit together. Never drop or overwrite either database.
        self.sql("postgres", f"""
            BEGIN;
            ALTER DATABASE algora ALLOW_CONNECTIONS false;
            ALTER DATABASE algora RENAME TO {target};
            ALTER DATABASE {source} RENAME TO algora;
            ALTER DATABASE algora ALLOW_CONNECTIONS true;
            COMMIT;
        """)

    def systemctl(self, action):
        subprocess.run(["systemctl", action, *([] if action == "daemon-reload" else ["algora.service"])],
                       check=True)

    def block(self):
        # Also blocks "start" from older launchers and the service's ExecStart during a swap.
        try:
            write(self.control, b"#!/bin/bash\necho 'Recuperacion pendiente: repite update' >&2\nexit 1\n", 0o755)
        finally:
            self.systemctl("stop")

    def start(self):
        subprocess.run([self.control, "start"], check=True)
        generation = subprocess.check_output([self.control, "generation"], text=True).strip()
        pid = int(subprocess.check_output(["systemctl", "show", "algora.service", "-p", "MainPID", "--value"]))
        require(pid > 0 and (Path("/proc") / str(pid) / "cwd").samefile(self.base / "current"),
                "La unidad activa no corresponde al paquete seleccionado")
        return generation

    def select(self, binary, jdk, control, unit, expected):
        for name, value in (("current", binary), ("jdk", jdk)):
            require(re.fullmatch("[0-9a-f]{64}", value), "Enlace de instalación no válido")
            temp = self.base / (name + ".new")
            temp.unlink(missing_ok=True)
            temp.symlink_to(value)
            temp.replace(self.base / name)
        sync(self.base)
        write(self.unit, unit.read_bytes(), 0o644)
        self.systemctl("daemon-reload")
        write(self.control, control.read_bytes(), 0o755)
        generation = self.start()
        actual = self.identity("algora")
        require(actual["generation"] == generation
                and actual["version"] == schema(self.base / binary / "backend/algora.jar")
                and (expected is None or actual == expected), "No coincide la base de datos del servicio activo")

    def finish(self, token):
        self.pending.rename(self.base / ("history-" + token))
        sync(self.base)

    def recover(self):
        try:
            self.block()
            state = json.loads((self.pending / "state").read_text())
            token = state["token"]
            require(re.fullmatch("[0-9a-f]{24}", token), "Diario de recuperación inválido")
            original = state["original"]
            if self.oid("algora") != original["oid"]:
                saved = "algora_saved_" + token
                require(self.oid(saved) == original["oid"] and
                        self.oid("algora") == int((self.pending / "stage").read_text()),
                        "No se identifican las bases del cambio")
                self.swap(saved, "algora_failed_" + token)
            require(self.identity("algora") == original and
                    schema(self.base / state["binary"] / "backend/algora.jar") == original["version"],
                    "La base anterior no corresponde al binario anterior")
            self.select(state["binary"], state["jdk"], self.pending / "control", self.pending / "unit", original)
            self.finish(token)
        except BaseException:
            print(f"Recuperación incompleta. No arranques Algora. Conserva {self.pending} y "
                  f"{self.base}/backup-*.dump. Revisa PostgreSQL, espacio y journalctl -u algora; "
                  "repite update desde el mismo ZIP para recuperar.", file=sys.stderr)
            self.block()
            raise
        print("Se recuperó la instalación anterior: esquema, generación y servicio comprobados.", file=sys.stderr)

    def install(self, binary, jdk, package):
        require(not self.pending.exists(), "Primero hay que recuperar la instalación anterior")
        current = self.base / "current"
        if not current.is_symlink():
            # Uninstall preserves the notebook, but removes the previous binary.
            if self.sql("algora", "SELECT to_regclass('public.flyway_schema_history')"):
                require(self.identity("algora")["version"] == schema(self.base / binary / "backend/algora.jar"),
                        "Reinstala primero la versión del cuaderno conservado y después ejecuta update.")
            try:
                self.select(binary, jdk, package / "run.sh", package / "next-unit", None)
            except BaseException:
                self.systemctl("stop")
                current.unlink(missing_ok=True)
                raise
            return
        self.systemctl("stop")
        original = self.identity("algora")
        prior = os.readlink(current)
        require(schema(self.base / prior / "backend/algora.jar") == original["version"],
                "La base y el binario de origen no coinciden. Verifica tu copia previa antes de continuar.")
        token = secrets.token_hex(12)
        journal = self.base / ("prepare-" + token)
        journal.mkdir(mode=0o700)
        write(journal / "control", self.control.read_bytes())
        write(journal / "unit", self.unit.read_bytes())
        write(journal / "state", json.dumps(dict(token=token, binary=prior, jdk=os.readlink(self.base / "jdk"),
                                                 original=original)).encode())
        journal.rename(self.pending)
        sync(self.base)
        try:
            self.block()
            candidate = self.clone(token, original)
            candidate["version"] = schema(self.base / binary / "backend/algora.jar")
            self.select(binary, jdk, package / "run.sh", package / "next-unit", candidate)
        except BaseException:
            self.recover()
            raise
        self.finish(token)


if __name__ == "__main__":
    def interrupted(signum, frame):
        raise InterruptedError(f"Señal {signum}")

    for sig in (signal.SIGTERM, signal.SIGHUP):
        signal.signal(sig, interrupted)
    installer = Installer(Path("/opt/algora"), Path("/etc/systemd/system/algora.service"))
    if installer.pending.exists():
        installer.recover()
        sys.exit("Actualización interrumpida recuperada. Repite update para instalar la versión nueva.")
    installer.install(sys.argv[1], sys.argv[2], Path.cwd())
