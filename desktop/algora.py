#!/usr/bin/python3
"""Adaptador personal del tarball Linux de Algora."""
import contextlib
from datetime import date, datetime, timezone
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import select
import shutil
import signal
import socket
import stat
import subprocess as sp
import sys
import tarfile
import tempfile
import threading
import time
import urllib.request as web

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))
sys.path.insert(0, str(HERE / "portable" if (HERE / "portable").exists()
                       else HERE.parent / "scripts/portable"))
from activate import Installer, require, schema, sync

REPO = "ifonlob/Algora"
API = f"https://api.github.com/repos/{REPO}"
SIZES = (16, 24, 32, 48, 64, 128, 256, 512)
APP_IDS = ("algora", "chrome-127.0.0.1__-Algora", "brave-127.0.0.1__-Algora",
           "chromium-127.0.0.1__-Algora")


def write(path, data, mode=0o600):
    """Publicar sin reutilizar un .tmp predecible ni seguir enlaces."""
    fd, tmp = tempfile.mkstemp(dir=path.parent, prefix=".algora-")
    try:
        with os.fdopen(fd, "wb") as stream:
            stream.write(data)
            stream.flush()
            os.fchmod(fd, mode)
            os.fsync(fd)
        os.replace(tmp, path)
        sync(path.parent)
    finally:
        Path(tmp).unlink(missing_ok=True)


def private(path):
    info = path.lstat()
    require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1 and info.st_uid == os.getuid()
            and not info.st_mode & 0o077, f"Archivo no privado: {path.name}")
    return path


def read_private_bounded(path, limit):
    """Leer un archivo privado sin seguir enlaces y con cota de tamaño en el propio descriptor."""
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW)
    try:
        info = os.fstat(fd)
        require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1 and info.st_uid == os.getuid()
                and not info.st_mode & 0o077, f"Archivo no privado: {path.name}")
        require(info.st_size <= limit, "Configuración del puente demasiado grande.")
        with os.fdopen(fd, "rb") as stream:
            fd = -1
            data = stream.read(limit + 1)
        require(len(data) <= limit, "Configuración del puente demasiado grande.")
        return data
    finally:
        if fd >= 0:
            os.close(fd)


class Deferred(RuntimeError):
    """La sesión sigue siendo propietaria de los procesos hasta el siguiente intento."""


def process_stamp(pid):
    # Campo 22 de /proc/pid/stat; el nombre del proceso puede contener espacios.
    return (Path("/proc") / str(pid) / "stat").read_text().rsplit(")", 1)[1].split()[19]


def version(v):
    require(re.fullmatch(r"(?:0|[1-9]\d*)(?:\.(?:0|[1-9]\d*)){2}", v, re.ASCII),
            "Se necesita una versión estable.")
    return tuple(map(int, v.split(".")))


def public_key(path):
    """Canonical SubjectPublicKeyInfo. Never accept another key type."""
    info = path.lstat()
    require(stat.S_ISREG(info.st_mode) and info.st_uid == os.getuid()
            and not info.st_mode & 0o022 and info.st_size <= 4096,
            "Clave de certificación insegura.")
    pem = path.read_bytes()
    require(pem.startswith(b"-----BEGIN PUBLIC KEY-----") and pem.count(b"-----BEGIN") == 1,
            "Se necesita una clave pública PEM.")
    der = sp.check_output(["openssl", "pkey", "-pubin", "-outform", "DER"], input=pem)
    require(len(der) == 44 and der.startswith(bytes.fromhex("302a300506032b6570032100")),
            "La clave debe ser Ed25519.")
    return der, hashlib.sha256(der).hexdigest()


def free(port):
    with socket.socket() as sock:
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            sock.bind(("127.0.0.1", port))
            sock.listen()
        except OSError:
            raise RuntimeError(f"Puerto {port} ocupado. No se ha cerrado ningún servicio ajeno.") from None


def listening(pid, port):
    """Linux: el socket de escucha debe pertenecer al proceso lanzado."""
    inodes = set()
    for table in ("tcp", "tcp6"):
        path = Path("/proc/net") / table
        if path.exists():
            for line in path.read_text().splitlines()[1:]:
                row = line.split()
                if row[3] == "0A" and int(row[1].split(":")[1], 16) == int(port):
                    inodes.add("socket:[" + row[9] + "]")
    if not inodes:
        return False
    try:
        for fd in (Path("/proc") / str(pid) / "fd").iterdir():
            try:
                if os.readlink(fd) in inodes:
                    return True
            except FileNotFoundError:
                continue
    except FileNotFoundError:
        pass
    return False


class ReleaseRedirect(web.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        from urllib.parse import urlsplit
        parts = urlsplit(newurl)
        require(parts.scheme == "https" and parts.netloc in (
            "github.com", "api.github.com", "release-assets.githubusercontent.com",
            "objects.githubusercontent.com"), "Destino de descarga no autorizado.")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


class LocalOnly(web.HTTPRedirectHandler):
    def redirect_request(self, *args):
        raise RuntimeError("La API local intentó redirigir la petición.")


def fetch(url, limit=2**20):
    with web.build_opener(ReleaseRedirect()).open(url, timeout=15) as response:
        require(response.url.startswith("https://"), "Redirección insegura.")
        data = response.read(limit + 1)
        require(len(data) <= limit, "Descarga demasiado grande.")
        return data


def directory(name, default):
    base = Path(os.environ.get("XDG_" + name, ""))
    return base if base.is_absolute() else Path.home() / default


class Desktop(Installer):
    runtime_name = "algora-desktop"

    def __init__(self, cancel=None):
        self.cancel = cancel
        self.data = directory("DATA_HOME", ".local/share")
        self.base = self.data / "algora-desktop"
        self.config = directory("CONFIG_HOME", ".config") / "algora-desktop"
        self.state = directory("STATE_HOME", ".local/state") / "algora-desktop"
        runtime = directory("RUNTIME_DIR", ".cache")
        self.tmp = runtime / self.runtime_name
        self.current = self.base / "current.json"
        self.committed = self.config / "committed.json"
        self.format = self.base / "selector-v2"
        self.bin = self.base / "launcher"
        self.profile = self.base / "profile"
        self.log = self.state / "desktop.log"
        self.draining = self.state / "draining"
        self.reopen = self.state / "reopen"
        self.lease = self.state / "services.json"
        self.db_intent = self.state / "database.json"
        self.owns_db = False
        for folder in (self.base, self.config, self.state, self.tmp, self.profile):
            folder.mkdir(mode=0o700, parents=True, exist_ok=True)
            require(not folder.is_symlink() and folder.stat().st_uid == os.getuid()
                    and not folder.stat().st_mode & 0o077, f"Directorio no privado: {folder}")
        secret = self.config / "installation"
        self.cluster = self.config / "cluster"
        with self.lock("init"):
            if not secret.exists():
                require(not self.current.exists() and not self.committed.exists() and
                        not any(self.base.glob("[a-f0-9]" * 64)),
                        "Falta la configuración original. Recupera installation.")
                write(self.cluster, b"new")
                write(secret, secrets.token_hex(32).encode())
        password = private(secret).read_text()
        require(re.fullmatch("[0-9a-f]{64}", password), "Configuración incompleta.")
        prefs = self.config / "settings.json"
        self.options = json.loads(private(prefs).read_text()) if prefs.exists() else {}
        self.env = dict(PATH="/usr/local/bin:/usr/bin:/bin", HOME=str(Path.home()),
                        LANG="C.UTF-8", TMPDIR=str(self.tmp), XDG_RUNTIME_DIR=str(self.tmp),
                        DBUS_SESSION_BUS_ADDRESS=os.getenv("DBUS_SESSION_BUS_ADDRESS", f"unix:path={runtime}/bus"),
                        RETOLAB_SANDBOX_JDK=self.options.get("jdk", ""),
                        RETOLAB_CLANGD_HOME=self.options.get("clangd", ""),
                        RETOLAB_DB_PASSWORD=password, RETOLAB_DB_PORT="58435", RETOLAB_LOAD_SAMPLES="false",
                        RETOLAB_API_PORT="18741", RETOLAB_WEB_PORT="18741", RETOLAB_RUNNER_PORT="28742",
                        COMPOSE_PROJECT_NAME="algoradesktop" + hashlib.sha256(password.encode()).hexdigest()[:16],
                        COMPOSE_DISABLE_ENV_FILE="1", JAVA_TOOL_OPTIONS=f'-Djava.io.tmpdir="{self.tmp}"')
        self.url = "http://127.0.0.1:" + self.env["RETOLAB_API_PORT"]

    def checkpoint(self):
        if self.cancel is not None and self.cancel.is_set():
            raise InterruptedError("Acción cancelada en un punto seguro.")

    @contextlib.contextmanager
    def lock(self, name="session"):
        path = self.base / (name + ".lock")
        with os.fdopen(os.open(path, os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600), "r+") as stream:
            private(path)
            fcntl.flock(stream, fcntl.LOCK_EX | fcntl.LOCK_NB)
            yield

    def commit_release(self, release):
        data = json.dumps(release, sort_keys=True).encode()
        record = dict(release=release, checksum=hashlib.sha256(data).hexdigest(),
                      project=self.env["COMPOSE_PROJECT_NAME"])
        # Único punto de confirmación. current.json es la réplica recuperable.
        write(self.committed, json.dumps(record).encode())
        write(self.format, b"2")
        write(self.current, data)

    def selected(self):
        if not self.committed.exists():
            require(not self.format.exists() and not any(self.base.glob("*.tar.gz")),
                    "Falta committed.json. Recupera el selector confirmado de la copia privada.")
            return json.loads(private(self.current).read_text())  # instalaciones de 89166e8
        record = json.loads(private(self.committed).read_text())
        data = json.dumps(record["release"], sort_keys=True).encode()
        require(record["project"] == self.env["COMPOSE_PROJECT_NAME"] and
                hashlib.sha256(data).hexdigest() == record["checksum"], "Selector o identidad dañados.")
        return record["release"]

    def unpack(self, file, v, digest, repair=False):
        require(re.fullmatch(r"\d+\.\d+\.\d+(?:-[0-9A-Za-z.-]+)?(?:\+[0-9A-Za-z.-]+)?", v, re.ASCII),
                "Versión no admitida.")
        with file.open("rb") as stream:
            data = stream.read(180*1024**2 + 1)
        require(len(data) <= 180*1024**2 and hashlib.sha256(data).hexdigest() == digest, "SHA-256 incorrecto.")
        dest = self.base / digest
        cache = self.base / (digest + ".tar.gz")
        write(cache, data)
        del data
        with tempfile.TemporaryDirectory(dir=self.base) as tmp, tarfile.open(cache, "r:gz") as archive:
            size = 0
            seen = set()
            for entry in archive:
                parts = Path(entry.name).parts
                size += entry.size
                require(parts and parts[0] == "algora-" + v and ".." not in parts
                        and parts not in seen and len(seen) < 10000
                        and (entry.isfile() or entry.isdir()) and size < 512*1024**2,
                        "Ruta o tipo no permitido en el paquete.")
                seen.add(parts)
                archive.extract(entry, tmp, filter="data")
            root = Path(tmp) / ("algora-" + v)
            self.validate(root, extracted=True)
            schema(root / "backend/algora.jar")
            if dest.exists() and not repair:
                require((root / "SHA256SUMS").read_bytes() == (dest / "SHA256SUMS").read_bytes(),
                        "Instalación alterada.")
                self.validate(dest)
                return dest
            if dest.exists() or dest.is_symlink():
                dest.rename(self.base / ("quarantine-" + secrets.token_hex(12)))
            write(self.config / digest, hashlib.sha256((root / "SHA256SUMS").read_bytes()).digest())
            root.rename(dest)
            sync(self.base)
        return dest

    def validate(self, root, extracted=False):
        require(not root.is_symlink() and not (root / ".env").exists(), "Instalación alterada.")
        manifest = root / "SHA256SUMS"
        require(not manifest.is_symlink() and manifest.is_file(), "Falta el manifiesto.")
        if not extracted:
            require(hashlib.sha256(manifest.read_bytes()).digest() ==
                    private(self.config / root.name).read_bytes(), "Manifiesto modificado.")
        expected = set()
        for line in manifest.read_text().splitlines():
            match = re.fullmatch(r"[a-f0-9]{64}  \./(.+)", line)
            require(match and ".." not in Path(match[1]).parts and
                    Path(match[1]).as_posix() == match[1] and not match[1].startswith("/")
                    and match[1] not in expected, "Entrada de manifiesto incorrecta.")
            expected.add(match[1])
        require({"backend/algora.jar", "compose.yaml", "frontend/index.html", "runner/server.py",
                 "CHANGELOG.md"} <= expected, "Paquete incompleto.")
        for path in root.rglob("*"):
            name = path.relative_to(root).as_posix()
            require(not path.is_symlink() and (path.is_dir() or (path.is_file() and
                    path.stat().st_nlink == 1 and (name in expected or name == "SHA256SUMS"))),
                    "Archivo inesperado: " + name)
        sp.run(["sha256sum", "--quiet", "-c", "SHA256SUMS"], cwd=root, check=True)

    def repair(self, release, source=None):
        digest = release["digest"]
        require(re.fullmatch("[a-f0-9]{64}", digest), "Selector dañado.")
        cache = self.base / (digest + ".tar.gz")
        if source is None:
            require(cache.is_file(), "Falta el paquete local. Repite el instalador con el tarball original y su SHA-256.")
            source = private(cache)
        self.checkpoint()
        self.unpack(source, release["version"], digest, repair=True)
        self.select_release(release)
        self.commit_release(release)
        self.register()
        return "Versión reparada. Se conservan la base, las copias y el perfil."

    def register(self, remove=False):
        require(not self.bin.is_symlink() and not (self.bin / "portable").is_symlink(),
                "Directorio de lanzador enlazado.")
        path = str(self.bin / "algora.py")
        require(not re.search(r'[\n\r%`"\\$]', path), "Ruta XDG no compatible.")
        shell = self.shell_binary(prefer_source=not remove)
        apps = self.data / "applications"
        template = (HERE / "algora.desktop").read_text().replace("@COMMAND@", f'"{path}"')
        files = {apps / "algora.desktop": template.encode(),
                 apps / "algora-maintenance.desktop": (
                     "[Desktop Entry]\nType=Application\nName=Algora · Mantenimiento\nIcon=algora\n"
                     f'Exec="{path}" manage\nTerminal=false\nCategories=Utility;\n').encode()}
        legacy_browser_entries = [apps / (app_id + ".desktop") for app_id in APP_IDS[1:]]
        if shell is None:
            for app_id in APP_IDS[1:]:
                files[apps / (app_id + ".desktop")] = template.replace(
                    "StartupWMClass=algora", f"NoDisplay=true\nStartupWMClass={app_id}").encode()
        icons = self.data / "icons/hicolor"
        svg = HERE / "algora.svg"
        files[icons / "scalable/apps/algora.svg"] = svg.read_bytes()
        for n in SIZES:
            files[icons / f"{n}x{n}/apps/algora.png"] = (HERE / f"{n}.png").read_bytes()
        inventory = self.config / "registered.json"
        previous = json.loads(inventory.read_text()) if inventory.exists() else {}
        for f, data in files.items():
            require(not f.is_symlink() and (not f.exists() or f.read_bytes() == data or
                    hashlib.sha256(f.read_bytes()).hexdigest() == previous.get(str(f))),
                    f"Archivo ajeno o modificado: {f}")
        obsolete_managed = []
        if shell is not None:
            for old_entry in legacy_browser_entries:
                if os.path.lexists(old_entry):
                    require(not old_entry.is_symlink()
                            and hashlib.sha256(old_entry.read_bytes()).hexdigest() == previous.get(str(old_entry)),
                            f"Archivo ajeno o modificado: {old_entry}")
                    obsolete_managed.append(old_entry)
        installed_shell = self.bin / "algora"
        bridge_host = None if remove else self.bridge_host_binary(prefer_source=True)
        installed_host = self.bin / "algora-bridge-host"
        if not remove:
            self.bin.mkdir(exist_ok=True)
            (self.bin / "portable").mkdir(exist_ok=True)
            for f in ("algora.py", "algora.desktop", "algora.svg", *(f"{n}.png" for n in SIZES)):
                write(self.bin / f, (HERE / f).read_bytes(), 0o700 if f.endswith(".py") else 0o600)
            if (HERE / "native_messaging.py").is_file():
                write(self.bin / "native_messaging.py", (HERE / "native_messaging.py").read_bytes(), 0o600)
            write(self.bin / "portable/activate.py", Path(sys.modules["activate"].__file__).read_bytes())
            if shell is not None and (not installed_shell.exists() or shell.resolve() != installed_shell.resolve()):
                write(installed_shell, shell.read_bytes(), 0o700)
            if bridge_host is not None and (not installed_host.exists() or bridge_host.resolve() != installed_host.resolve()):
                write(installed_host, bridge_host.read_bytes(), 0o700)
            if (HERE / "native_messaging.py").is_file():
                self.bridge_args()  # reconciliar también al reparar o retirar la aprobación
        for old_entry in obsolete_managed:
            old_entry.unlink(missing_ok=True)
        for f, data in files.items():
            if remove:
                f.unlink(missing_ok=True)
            else:
                f.parent.mkdir(parents=True, exist_ok=True)
                write(f, data)
        if remove:
            if (HERE / "native_messaging.py").is_file():
                import native_messaging
                native_messaging.remove_manifests(host_binary=installed_host, config_home=self.config.parent)
            for name in ("algora.py", "native_messaging.py", "algora.desktop", "algora.svg", "portable/activate.py",
                         "algora", "algora-bridge-host", *(f"{n}.png" for n in SIZES)):
                (self.bin / name).unlink(missing_ok=True)
            inventory.unlink(missing_ok=True)
        else:
            write(inventory, json.dumps({str(f): hashlib.sha256(data).hexdigest()
                                         for f, data in files.items()}).encode())

    def select_release(self, release):
        require(re.fullmatch("[0-9a-f]{64}", release["digest"]), "Identificador incorrecto.")
        self.root = self.base / release["digest"]
        self.validate(self.root)
        self.db = release["db"]
        require(re.fullmatch("retolab|stage_[a-f0-9]{16}", self.db), "Base no válida.")
        override = self.config / "compose.json"
        if not override.exists() or override.is_symlink() or override.read_bytes() != b'{"services":{"db":{"restart":"no"}}}':
            write(override, b'{"services":{"db":{"restart":"no"}}}')
        self.env["COMPOSE_FILE"] = f"{self.root}/compose.yaml:{override}"
        self.env["RETOLAB_JDBC_URL"] = f"jdbc:postgresql://127.0.0.1:{self.env['RETOLAB_DB_PORT']}/{self.db}"
        self.url = "http://127.0.0.1:" + self.env["RETOLAB_API_PORT"]

    def compose(self, *args, **kwargs):
        return sp.run(["docker", "compose", *args], env=self.env, cwd=self.root, check=True,
                      timeout=180, **kwargs)

    def postgres(self, *args, **kwargs):
        return self.compose("exec", "-T", "-e", "PGUSER=retolab", "db", *args, **kwargs)

    def api(self, endpoint):
        request = web.Request(self.url + "/api/v1/" + endpoint,
                              headers={"Origin": self.url, "Sec-Fetch-Site": "same-origin"})
        with web.build_opener(web.ProxyHandler({}), LocalOnly()).open(request, timeout=8) as response:
            return json.load(response)

    def healthy(self):
        runner = self.api("services")["runner"]
        return runner["available"] and set(runner["profiles"]) == {"JAVA", "C", "CPP"}

    def busy(self):
        # V19 aún no tiene judge_intent. Comprobar actividad y ventana temporal
        # en la misma sentencia, incluso al atravesar el límite de observación.
        has_judge = self.sql(self.db, "select to_regclass('judge_intent') is not null")
        require(has_judge in ("t", "f"), "No se pudo identificar el esquema del juez.")
        judge_work = ""
        if has_judge == "t":
            # JudgeSubmissions admite un veredicto pasivo hasta expires_at + 5 min,
            # inclusive. CHANGED puede promover un IQ a OBSERVED antes del veredicto.
            judge_work = """union all select from judge_intent where
                state in ('CLAIMED','POLLING') or (channel='BRIDGE' and state='PREPARED')
                or (state='OBSERVED' and channel='BRIDGE' and remote_verdict is null
                    and (statement_timestamp() <= expires_at + interval '5 minutes'
                         or lease_owner is not null or lease_until is not null))
                or (state='CANDIDATE' and (
                    channel='BRIDGE' and observed_phase='PAGE_VERDICT_PENDING'
                    and remote_verdict_raw='IQ' and remote_verdict is null
                    and claimed_at is not null and observed_remote_id is not null
                    and lease_owner is null and lease_until is null
                    and statement_timestamp() > expires_at + interval '5 minutes'
                ) is not true)"""
        return self.sql(self.db, f"""
            select exists(select from execution where state in ('QUEUED','COMPILING','RUNNING','CANCELING')
            union all select from import_job where state in ('QUEUED','RUNNING')
            union all select from tutoring where state in ('QUEUED','RUNNING')
            union all select from pg_stat_activity where datname=current_database()
                and pid<>pg_backend_pid() and xact_start is not null
            {judge_work})""") != "f"

    def check_cluster(self, recovering=False):
        require(self.cluster.exists(), "Falta la identidad del clúster. Recupera la configuración privada.")
        expected = private(self.cluster).read_text()
        actual = self.sql("postgres", "select system_identifier from pg_control_system()")
        require(re.fullmatch("[0-9]{1,20}", actual), "Identidad PostgreSQL inválida.")
        if expected == "new":
            require(not recovering, "Primer arranque interrumpido: verifica el volumen antes de continuar.")
            require(self.sql("retolab", "select to_regclass('workspace') is null") == "t",
                    "Volumen ocupado en una instalación nueva.")
            write(self.cluster, actual.encode())
        else:
            require(expected == actual, "Clúster PostgreSQL distinto. Recupera el volumen original.")

    @contextlib.contextmanager
    def database(self):
        for name in ("API", "RUNNER"):
            free(int(self.env[f"RETOLAB_{name}_PORT"]))
        running = self.compose("ps", "-q", "db", stdout=sp.PIPE).stdout.strip()
        if running:
            require(private(self.cluster).read_text() != "new",
                    "Clúster activo sin identidad registrada. Verifica el volumen antes de continuar.")
            require(self.sql("postgres", """select count(*) from pg_stat_activity where
                    backend_type='client backend' and pid<>pg_backend_pid()""") == "0",
                    "PostgreSQL tiene conexiones activas. No se reiniciará.")
        else:
            free(int(self.env["RETOLAB_DB_PORT"]))
        snapshot = (self.root / "compose.yaml").read_bytes()
        write(self.config / "recovery.yaml", snapshot)
        write(self.db_intent, json.dumps(dict(project=self.env["COMPOSE_PROJECT_NAME"],
              owns_db=not running, digest=hashlib.sha256(snapshot).hexdigest())).encode())
        self.owns_db = not running
        try:
            if self.owns_db:
                self.compose("up", "-d", "--wait", "db")
            self.check_cluster()
            yield
        finally:
            if not self.lease.exists():
                if self.owns_db:
                    self.compose("stop", "db")
                self.db_intent.unlink(missing_ok=True)
            self.owns_db = False

    def recover_services(self):
        """Solo pidfd de hijos acreditados. No reutilizar un PID ni inferir propiedad por puerto."""
        if not self.lease.exists() and not self.db_intent.exists():
            return
        if self.db_intent.exists():
            intent = json.loads(private(self.db_intent).read_text())
            snapshot = private(self.config / "recovery.yaml")
            require(intent["project"] == self.env["COMPOSE_PROJECT_NAME"] and
                    hashlib.sha256(snapshot.read_bytes()).hexdigest() == intent["digest"],
                    "No se puede confirmar la identidad de PostgreSQL.")
            self.env["COMPOSE_FILE"] = str(snapshot)
            self.root = self.config
            active = self.compose("ps", "-q", "db", stdout=sp.PIPE).stdout.strip()
            if active:
                require(private(self.cluster).read_text() != "new",
                        "Primer arranque interrumpido: verifica el volumen antes de continuar.")
                self.check_cluster(recovering=True)
            if not self.lease.exists():
                if active and intent["owns_db"]:
                    self.compose("stop", "db")
                self.db_intent.unlink()
                return
        record = json.loads(private(self.lease).read_text())
        require(record["project"] == self.env["COMPOSE_PROJECT_NAME"], "Sesión de otra instalación.")
        require(re.fullmatch("[a-f0-9]{64}", record["digest"]) and
                re.fullmatch("retolab|stage_[a-f0-9]{16}", record["db"]), "Sesión dañada.")
        self.db = record["db"]
        service_root = self.base / record["digest"]
        with contextlib.ExitStack() as stack:
            handles = []
            roles = []
            for entry in reversed(record["children"]):
                pid = entry["pid"]
                try:
                    fd = os.pidfd_open(pid)
                    stack.callback(os.close, fd)
                    if select.select([fd], [], [], 0)[0] or process_stamp(pid) != entry["stamp"]:
                        continue
                    proc = Path("/proc") / str(pid)
                    require((proc / "cwd").resolve(strict=True) == service_root and
                            (b"ALGORA_DESKTOP_OWNER=" + record["nonce"].encode()) in
                            (proc / "environ").read_bytes().split(b"\0"), "Proceso sin identidad confirmada.")
                    handles.append(fd)
                    roles.append(entry.get("role"))
                except (FileNotFoundError, ProcessLookupError):
                    continue
            if handles:
                if not self.db_intent.exists():
                    # PostgreSQL ya estaba activo y no nos pertenece su ciclo de vida.
                    self.select_release(record)
                    self.check_cluster(recovering=True)
                else:
                    require(active, "PostgreSQL detenido durante la recuperación.")
                # Sin respuesta del motor o trabajo crítico: no tocar los procesos.
                if roles == ["runner"]:
                    # Sin Spring nadie puede resolver las filas RUNNING hasta el reinicio.
                    free(int(self.env["RETOLAB_API_PORT"]))
                    require(self.sql("postgres", """select count(*) from pg_stat_activity where
                        backend_type='client backend' and pid<>pg_backend_pid()""") == "0",
                        "Aún hay conexiones al clúster. Reintenta más tarde.")
                elif self.sql(self.db, "select to_regclass('workspace') is not null") == "t":
                    require(not self.busy(), "Cierre pendiente: operación activa. Reintenta más tarde.")
                for fd in handles:
                    try:
                        signal.pidfd_send_signal(fd, signal.SIGTERM)
                    except ProcessLookupError:
                        continue
                    require(select.select([fd], [], [], 45)[0], "El servicio aún no ha terminado.")
            if record["owns_db"]:
                require(self.db_intent.exists() and intent["owns_db"], "Falta la identidad de la base.")
                if active:
                    self.compose("stop", "db")
        self.lease.unlink()
        self.db_intent.unlink(missing_ok=True)
        (self.state / "backend.pid").unlink(missing_ok=True)

    @contextlib.contextmanager
    def server(self, reopen=None, *, bridge=()):
        for name in ("API", "RUNNER"):
            free(int(self.env[f"RETOLAB_{name}_PORT"]))
        if self.log.exists() and self.log.stat().st_size > 2**20:
            self.log.replace(self.state / "desktop.previous.log")
        # Mismo contrato que start-release.sh, con propiedad individual y parada ordenada.
        with self.log.open("ab") as log, contextlib.ExitStack() as stack:
            token = secrets.token_hex(32)
            session = dict(project=self.env["COMPOSE_PROJECT_NAME"], db=self.db,
                           digest=self.root.name, owns_db=self.owns_db, children=[], nonce=secrets.token_hex(24))
            deferred = False
            children = []

            def clear():
                if not deferred and all(child.poll() is not None for child in children):
                    self.lease.unlink(missing_ok=True)
            stack.callback(clear)

            def start(command, env):
                # El hijo no ejecuta el servicio hasta que su identidad queda en disco.
                # Si el padre muere antes, la tubería devuelve EOF.
                read_fd, send_fd = os.pipe()
                gate = ("import os,sys; f=int(sys.argv[1]); ok=os.read(f,1); os.close(f); "
                        "os.execvp(sys.argv[2],sys.argv[2:]) if ok==b'1' else sys.exit(1)")
                with contextlib.ExitStack() as pipes:
                    pipes.callback(os.close, read_fd)
                    pipes.callback(os.close, send_fd)
                    proc = sp.Popen(["/usr/bin/python3", "-I", "-c", gate, str(read_fd), *command],
                                    cwd=self.root, env=dict(env, RETOLAB_RUNNER_TOKEN=token,
                                    ALGORA_DESKTOP_OWNER=session["nonce"]), pass_fds=(read_fd,),
                                    stdout=log, stderr=sp.STDOUT, start_new_session=True)
                    children.append(proc)
                    session["children"].append(dict(pid=proc.pid, stamp=process_stamp(proc.pid),
                                                    role="backend" if command[0] == "java" else "runner"))
                    write(self.lease, json.dumps(session).encode())
                    os.write(send_fd, b"1")
                def stop():
                    if deferred:
                        return
                    if proc.poll() is None:
                        proc.terminate()
                    try:
                        proc.wait(timeout=45)
                    except sp.TimeoutExpired:
                        # Solo procesos propios, tras drenar operaciones y agotar el cierre graceful.
                        proc.kill()
                        proc.wait(timeout=10)
                stack.callback(stop)
                return proc

            runner_env = {k: self.env[k] for k in ("PATH", "XDG_RUNTIME_DIR", "DBUS_SESSION_BUS_ADDRESS",
                          "TMPDIR", "RETOLAB_RUNNER_PORT", "RETOLAB_CLANGD_HOME", "RETOLAB_SANDBOX_JDK")}
            # RuntimeDirectory= lo crea systemd bajo el runtime real del usuario.
            # El ejecutor distingue sus trabajos y bloqueos por puerto.
            if os.environ.get("XDG_RUNTIME_DIR"):
                runner_env["XDG_RUNTIME_DIR"] = os.environ["XDG_RUNTIME_DIR"]
            runner_env["RETOLAB_RUNNER_LOG"] = str(self.state / "runner.log")
            runner = start(["python3", "-B", "runner/server.py"], runner_env)
            backend = start(["java", "-jar", "backend/algora.jar",
                              "--spring.web.resources.static-locations=file:./frontend/",
                              "--retolab.desktop.config-dir=" + str(self.config),
                              "--retolab.desktop.bridge-socket=" + str(self.tmp / "bridge.sock"), *bridge],
                            dict(self.env, LOGGING_FILE_NAME=str(self.state / "backend.log")))
            for _ in range(120):
                require(runner.poll() is None and backend.poll() is None, "Falló el arranque. Consulta el registro.")
                try:
                    if (listening(backend.pid, self.env["RETOLAB_API_PORT"]) and
                            listening(runner.pid, self.env["RETOLAB_RUNNER_PORT"]) and self.healthy()):
                        break
                except InterruptedError:
                    raise
                except OSError:
                    pass
                time.sleep(1)
            else:
                raise RuntimeError("Sin respuesta de Spring o faltan perfiles Java, C y C++. Consulta el registro.")
            marker = self.state / "backend.pid"
            write(marker, str(backend.pid).encode())
            try:
                try:
                    yield
                finally:
                    try:
                        self.drain(reopen)
                    except BaseException:
                        deferred = True
                        raise
            except Deferred:
                deferred = True
                raise
            finally:
                if not deferred:
                    marker.unlink(missing_ok=True)

    def drain(self, reopen=None):
        """Mantener la sesión recuperable sin interrumpir una operación ni bloquear un diálogo."""
        deadline = time.monotonic() + 60
        try:
            while True:
                try:
                    if not self.busy():
                        return
                except InterruptedError:
                    raise
                except (sp.SubprocessError, OSError):
                    if not (self.state / "backend.pid").exists():
                        raise
                if reopen is not None:
                    write(self.draining, str(os.getpid()).encode())
                    if self.reopen.exists():
                        self.reopen.unlink()
                        self.draining.unlink(missing_ok=True)
                        reopen()
                        deadline = time.monotonic() + 60
                        continue
                if time.monotonic() >= deadline:
                    raise Deferred("Cierre aplazado por seguridad. Consulta Estado y vuelve a abrir Algora para reintentar.")
                time.sleep(2)
        finally:
            self.draining.unlink(missing_ok=True)
            self.reopen.unlink(missing_ok=True)

    def sequences(self, db):
        return self.sql(db, r"""
            SELECT format('SELECT %L, last_value, is_called FROM public.%I', sequencename, sequencename)
            FROM pg_sequences WHERE schemaname='public' ORDER BY sequencename
            \gexec
        """)

    def inventory(self):
        size = int(self.sql(self.db, "select pg_database_size(current_database())"))
        df = self.postgres("df", "-Pk", "/var/lib/postgresql/data", stdout=sp.PIPE).stdout
        volume_free = int(df.splitlines()[-1].split()[-3])*1024
        state_free = shutil.disk_usage(self.state).free
        # Los volcados, la copia restaurada y el WAL pueden compartir disco.
        required = 5*size + 256*1024**2
        require(min(state_free, volume_free) >= required,
                f"Espacio insuficiente para copias y restauración. Se necesitan {required} bytes libres.")
        return dict(database_bytes=size, volume_free=volume_free, state_free=state_free,
                    required=required, identity=self.identity(self.db))

    def backup(self):
        self.checkpoint()
        inventory = self.inventory()
        prefix = self.state / ("backup-" + time.strftime("%Y%m%d-%H%M%S-") + secrets.token_hex(4))
        data = self.api("backup")
        inventory["rows"] = {name: len(rows) for name, rows in data["tables"].items()}
        document = prefix.with_suffix(".json")
        write(document, json.dumps(data).encode())
        partial = prefix.with_suffix(".part")
        with partial.open("xb") as stream:
            os.fchmod(stream.fileno(), 0o600)
            self.postgres("pg_dump", "-Fc", self.db, stdout=stream)
            os.fsync(stream.fileno())
        dump = prefix.with_suffix(".dump")
        partial.rename(dump)
        with dump.open("rb") as stream:
            self.postgres("pg_restore", "--list", stdin=stream, stdout=sp.DEVNULL)
        sums = {}
        recovery = prefix.with_suffix(".recovery")
        write(recovery, json.dumps({name: private(self.config/name).read_text()
                                    for name in ("committed.json", "installation", "cluster")}).encode())
        for path in (document, dump, recovery):
            with path.open("rb") as stream:
                sums[path.name] = hashlib.file_digest(stream, "sha256").hexdigest()
        inventory["sha256"] = sums
        write(prefix.with_suffix(".inventory"), json.dumps(inventory, sort_keys=True).encode())
        sync(self.state)
        return dump

    def verified_backup(self, dump):
        inventory = json.loads(private(dump.with_suffix(".inventory")).read_bytes())
        require(inventory["identity"] == self.identity(self.db), "La copia pertenece a otra base.")
        for path in (dump.with_suffix(".json"), dump, dump.with_suffix(".recovery")):
            with private(path).open("rb") as stream:
                require(hashlib.file_digest(stream, "sha256").hexdigest() == inventory["sha256"][path.name],
                        "Copia de seguridad alterada.")

    def activate(self, old, target, rollback=False):
        self.checkpoint()
        self.select_release(target)
        self.select_release(old)
        jar = self.base / target["digest"] / "backend/algora.jar"
        with self.database():
            if self.sql(self.db, "select to_regclass('workspace') is not null") == "t":
                require(not self.busy(), "Actualización aplazada: hay operaciones pendientes.")
            with self.server():
                # Spring sigue abriendo transacciones breves tras el primer health check.
                for _ in range(6):
                    if not self.busy():
                        break
                    time.sleep(.5)
                else:
                    raise RuntimeError("Hay operaciones pendientes.")
                original = self.identity(self.db)
                require(schema(jar) >= original["version"], "Esquema incompatible. Se conserva la versión actual.")
                require(not rollback or schema(jar) == original["version"],
                        "Esquema incompatible. Se conserva la versión actual y todo el progreso.")
                dump = self.backup()
            self.checkpoint()
            require(not self.busy(), "Hay operaciones pendientes.")
            self.verified_backup(dump)
            stage = "stage_" + secrets.token_hex(8)
            self.sql("postgres", f"CREATE DATABASE {stage} TEMPLATE template0")
            with dump.open("rb") as stream:
                self.postgres("pg_restore", "-1", "--no-owner", "-d", stage, stdin=stream)
            baseline = self.contents(self.db)
            require(self.contents(stage) == baseline, "La restauración difiere del original.")
            sequences = self.sequences(self.db)
            require(self.sequences(stage) == sequences, "Secuencias restauradas diferentes.")
            self.checkpoint()
            target = dict(target, db=stage)
            self.select_release(target)
            with self.server():
                actual = self.identity(stage)
                require(actual["generation"] == original["generation"] == self.api("workspace")["generation"]
                        and actual["version"] == schema(jar), "Migración no verificada.")
            # V19→V23 añade tablas y restricciones, sin reescribir filas existentes.
            rows = {line for line in baseline.splitlines() if not line.startswith("flyway_schema_history|")}
            require(rows <= set(self.contents(stage).splitlines()) and self.contents(old["db"]) == baseline,
                    "Datos modificados durante la migración. Se conserva el origen.")
            require(set(sequences.splitlines()) <= set(self.sequences(stage).splitlines())
                    and self.sequences(old["db"]) == sequences, "Secuencias modificadas durante la migración.")
        target["previous"] = {k: old[k] for k in ("digest", "version", "db")}
        if rollback:
            target["highest"] = old.get("highest", old["version"].split("-")[0])
            target["highest_digest"] = old.get("highest_digest", old["digest"])
            target["paused_after_rollback"] = True
        elif "-" not in target["version"]:
            target["highest"] = target["version"]
        self.checkpoint()
        self.commit_release(target)

    def latest(self):
        release = json.loads(fetch(API + "/releases/latest"))
        tag = release["tag_name"]
        require(not release["draft"] and not release["prerelease"] and tag.startswith("v"),
                "Entrega no estable.")
        version(tag[1:])
        return tag[1:], release

    def trust(self, operation, fingerprint, source=None, minimum=None, digest=None):
        """Local, explicit ceremony. Never learn a key from release metadata."""
        with self.lock():
            path = self.config / "trust.json"
            require(re.fullmatch("[0-9a-f]{64}", fingerprint), "Huella incorrecta.")
            if operation == "pin":
                require(not os.path.lexists(path), "Ya existe una raíz. Usa rotación explícita.")
                policy = dict(revoked=[], active=None)
            else:
                policy = json.loads(private(path).read_bytes())
            previous = policy["active"]
            automatic = self.config/"automatic"
            if operation == "revoke":
                require(fingerprint == previous, "La huella no coincide con la raíz activa.")
                automatic.unlink(missing_ok=True)
                policy.update(active=None, revoked=policy["revoked"]+[previous])
                write(path, json.dumps(policy).encode())
            else:
                require(operation in ("pin", "rotate") and source and minimum and digest,
                        "Indica huella, clave pública, versión mínima y SHA-256.")
                der, actual = public_key(Path(source))
                require(actual == fingerprint and actual not in policy["revoked"] and actual != previous,
                        "Huella diferente, repetida o revocada.")
                require(re.fullmatch("[0-9a-f]{64}", digest), "SHA-256 incorrecto.")
                floor = version(minimum)
                if operation == "rotate":
                    require(floor >= version(policy["minimum"]) and
                            (minimum != policy["minimum"] or digest == policy["digest"]),
                            "No se permite retroceder o sustituir una versión.")
                if previous:
                    policy["revoked"].append(previous)
                policy.update(active=actual, minimum=minimum, digest=digest)
                pem = sp.check_output(["openssl", "pkey", "-pubin", "-inform", "DER"], input=der)
                automatic.unlink(missing_ok=True)
                # Entre ambas escrituras cualquier discrepancia bloquea el canal.
                write(self.config/"release.pub", pem)
                write(path, json.dumps(policy).encode())

    def trusted(self, v):
        policy = json.loads(private(self.config/"trust.json").read_bytes())
        der, actual = public_key(self.config/"release.pub")
        require(actual == policy["active"] and actual not in policy["revoked"],
                "Canal revocado o clave sustituida.")
        require(version(v) >= version(policy["minimum"]), "Versión por debajo de la raíz de confianza.")
        return der, policy

    def verified(self, v, release):
        key, policy = self.trusted(v)
        version(v)
        require(release.get("tag_name") == "v" + v and release.get("draft") is False
                and release.get("prerelease") is False, "Entrega incompatible.")
        url = f"https://github.com/{REPO}/releases/download/v{v}/"
        manifest = fetch(url + "desktop.json", 16384)
        self.checkpoint()
        signature = fetch(url + "desktop.sig", 512)
        with tempfile.TemporaryDirectory(dir=self.tmp) as tmp:
            doc, sig = Path(tmp)/"m", Path(tmp)/"s"
            pub = Path(tmp)/"public.der"
            pub.write_bytes(key)
            doc.write_bytes(manifest)
            sig.write_bytes(signature)
            sp.run(["openssl", "pkeyutl", "-verify", "-pubin", "-keyform", "DER", "-inkey", pub, "-rawin",
                    "-in", doc, "-sigfile", sig], check=True, capture_output=True)
        m = json.loads(manifest)
        name = f"algora-{v}.tar.gz"
        require(type(m.get("desktop_protocol")) is int and m["desktop_protocol"] == 1
                and m.get("platform") == "linux-x86_64"
                and os.uname().machine == "x86_64" and re.fullmatch("[0-9a-f]{64}", m.get("report_sha256", ""))
                and m["repository"] == REPO and m["version"] == v and m["certified"] is True
                and re.fullmatch("[0-9a-f]{40}", m["commit"])
                and re.fullmatch("[0-9a-f]{64}", m["sha256"])
                and re.fullmatch("[0-9a-f]{64}", m.get("artifact_sha256", ""))
                and (v != policy["minimum"] or m["sha256"] == policy["digest"])
                and type(m["run"]) is int and m["run"] > 0
                and re.fullmatch("[0-9a-f]{64}", m.get("kit_sha256", ""))
                and [a["digest"] for a in release["assets"] if a["name"] == "desktop-kit.tgz"]
                    == ["sha256:" + m["kit_sha256"]]
                and [a["digest"] for a in release["assets"] if a["name"] == name]
                    == ["sha256:" + m["sha256"]], "Certificación incompatible.")
        run = json.loads(fetch(API + f"/actions/runs/{m['run']}"))
        self.checkpoint()
        require(run.get("id") == m["run"] and run["path"] == ".github/workflows/release.yml" and run["event"] == "push"
                and run["head_branch"] == "v" + v and run["head_sha"] == m["commit"]
                and run["status"] == "completed" and run["conclusion"] == "success"
                and run["repository"]["full_name"] == REPO, "CI de distribución no acreditada.")
        listing = json.loads(fetch(API + f"/actions/runs/{m['run']}/artifacts?name=algora-distribucion"))
        # Tras la retención de Actions quedan la firma y los hashes de los assets.
        if listing["total_count"] or listing["artifacts"]:
            require(listing["total_count"] == len(listing["artifacts"]) == 1,
                    "Artefacto de CI ambiguo.")
            item = listing["artifacts"][0]
            require(item["name"] == "algora-distribucion" and item["workflow_run"]["id"] == m["run"]
                    and item["workflow_run"]["head_sha"] == m["commit"]
                    and item["digest"] == "sha256:" + m["artifact_sha256"], "ZIP de CI diferente.")
        with tempfile.TemporaryDirectory(dir=self.tmp) as tmp:
            file = Path(tmp) / name
            file.write_bytes(fetch(url + name, 180*1024**2))
            self.checkpoint()
            root = self.unpack(file, v, m["sha256"])
            require((root / "CHANGELOG.md").read_text().startswith(
                f"# Algora {v}\n\nRevisión: {m['commit']}."), "El paquete no corresponde a la CI.")
        require(self.trusted(v) == (key, policy), "La raíz cambió durante la descarga.")
        return {"version": v, "digest": m["sha256"], "db": "retolab"}

    def install(self, args):
        with self.lock():
            self.recover_services()
            if not self.current.exists() and not self.committed.exists():
                require(not self.format.exists() and not (self.config / "registered.json").exists(),
                        "Faltan los selectores de una instalación existente. Restaura committed.json.")
                if args:
                    require(len(args) == 2, "Indica tarball candidato y SHA-256.")
                    file, digest = Path(args[0]), args[1]
                    match = re.fullmatch(r"algora-(\d+\.\d+\.\d+-desktop\.\d+)\.tar\.gz", file.name)
                    require(match, "Solo se permite instalación local de laboratorio -desktop.N.")
                    self.unpack(file, match[1], digest)
                    release = dict(version=match[1], digest=digest, db="retolab")
                else:
                    policy = json.loads(private(self.config/"trust.json").read_bytes())
                    first = policy["minimum"]
                    self.trusted(first)
                    release = self.verified(first, json.loads(fetch(API + "/releases/tags/v" + first)))
                self.commit_release(release)
            else:
                selected = self.selected()
                if args:
                    require(len(args) == 2 and args[1] == selected["digest"],
                            "La reparación exige el mismo paquete y SHA-256.")
                    return self.repair(selected, Path(args[0]))
                try:
                    self.select_release(selected)
                except (RuntimeError, OSError, sp.CalledProcessError):
                    return self.repair(selected)
                self.commit_release(selected)
            self.register()
        return "Instalación registrada. Abre Algora desde Aplicaciones."

    def check(self, install=False):
        old = self.selected()
        v, release = self.latest()
        self.checkpoint()
        installed = version(old["version"].split("-")[0])
        if "highest" in old:
            require(version(v) >= version(old["highest"]), "Retroceso del canal rechazado.")
        if version(v) < installed or (version(v) == installed and "-" not in old["version"]):
            return "No hay una versión estable posterior."
        if not install:
            return f"Disponible: {v}\n{release['body'][:1500]}"
        target = self.verified(v, release)
        if old.get("highest") == v and "highest_digest" in old:
            require(old["highest_digest"] == target["digest"], "La versión ya aceptada ha cambiado.")
        self.activate(old, target)
        return f"Actualización verificada: {v}."

    def periodic(self):
        if not (self.config / "release.pub").is_file() or not (self.config / "automatic").exists():
            return
        if self.selected().get("paused_after_rollback"):
            return
        stamp = self.state / "last-check"
        if stamp.exists() and time.time() - stamp.stat().st_mtime < 86400:
            return
        try:
            result = self.check((self.config / "automatic").exists())
            write(stamp, result.encode())
            if not result.startswith("No hay"):
                dialog(result)
        except InterruptedError:
            raise
        except Deferred:
            raise
        except Exception as error:
            write(stamp, str(error).encode())
            if (self.config / "automatic").exists():
                dialog("Actualización aplazada: " + str(error))

    @staticmethod
    def _bridge_read(path: Path, limit: int) -> bytes:
        # Descartar FIFO antes de abrir. El lector vuelve a validar el descriptor y los permisos.
        if not stat.S_ISREG(path.lstat().st_mode):
            raise OSError("La configuración del puente debe ser un archivo regular.")
        return read_private_bounded(path, limit)

    @staticmethod
    def _bridge_json(raw: bytes) -> dict:
        def unique(pairs):
            obj = dict(pairs)
            require(len(obj) == len(pairs), "Clave duplicada en la configuración del puente.")
            return obj

        def reject_constant(token):
            raise RuntimeError(f"Constante JSON no estándar en la configuración del puente: {token}")

        data = json.loads(raw.decode("utf-8"), object_pairs_hook=unique, parse_constant=reject_constant)
        require(isinstance(data, dict), "Configuración del puente inválida.")
        return data

    def _bridge_approval(self) -> tuple[str, str, list[str]]:
        """Validación común de registro y activación. Spring relee G1 en caliente."""
        auth = self.config / "g1.json"
        opt = self._bridge_json(self._bridge_read(self.config / "bridge.json", 4096))
        raw = self._bridge_read(auth, 16384)
        # La primera instalación confirma el selector antes de cargar self.root.
        digest = self.selected()["digest"]
        require(set(opt) == {"mode", "browser", "extensionId", "g1Sha256", "coreSha256"}
                and isinstance(digest, str) and re.fullmatch("[0-9a-f]{64}", digest)
                and opt["coreSha256"] == digest
                and getattr(self, "root", self.base / digest) == self.base / digest
                and opt["g1Sha256"] == hashlib.sha256(raw).hexdigest(),
                "Revisa la aprobación específica de Desktop y la huella de G1.")
        g1 = self._bridge_json(raw)
        lookup_keys = {"lookup", "lookupEnabled", "enableLookup"}
        require(g1.keys() <= {"schemaVersion", "gate", "mode", "operator", "provenance", "status",
                              "revoked", "revokedAt", "receivedDate", "validUntil", "lookupAllowed",
                              "manualSubmitOnly", "browsers", "languages", "scopes", "allowedExtensionIds"} | lookup_keys
                and type(g1.get("schemaVersion")) is int and g1["schemaVersion"] == 1
                and g1.get("gate") == "G1" and g1.get("mode") == "G2_A_EXPERIMENTAL"
                and g1.get("operator") == "aceptaelreto.com"
                and g1.get("provenance") == "https://aceptaelreto.com/doc/contact.php"
                and all(g1.get(key) is None or g1[key] is False for key in lookup_keys),
                "Manifiesto G1 inválido.")
        settings = self._bridge_json(self._bridge_read(self.config / "settings.json", 16384))
        selected = self._selected_external_browser()
        browsers = {"google-chrome": "chrome", "brave-browser": "brave",
                    "chromium": "chromium", "chromium-browser": "chromium"}
        ext, mode, browser = opt["extensionId"], opt["mode"], opt["browser"]
        g1_browsers, g1_langs, g1_scopes = g1.get("browsers"), g1.get("languages"), g1.get("scopes")
        require(self.env["RETOLAB_API_PORT"] == self.env["RETOLAB_WEB_PORT"] == "18741"
                and self.runtime_name == "algora-desktop"
                and mode in ("G2-A", "G2-A+", "G2-A++")
                and isinstance(browser, str) and browser in browsers
                and selected and Path(selected).name == browser == settings.get("browser") == self.options.get("browser")
                and isinstance(g1_browsers, list) and browsers[browser] in g1_browsers
                and all(b in browsers.values() for b in g1_browsers)
                and isinstance(g1_langs, list) and all(isinstance(s, str) for s in g1_langs)
                and set(g1_langs) == {"JAVA", "C", "CPP"}
                and isinstance(g1_scopes, list) and all(isinstance(s, str) for s in g1_scopes)
                and isinstance(ext, str) and re.fullmatch("[a-p]{32}", ext)
                and g1.get("allowedExtensionIds") == [ext],
                "Perfil, puerto, modalidad o extensión fuera de la aprobación Desktop.")
        received, until = g1.get("receivedDate"), g1.get("validUntil")
        now_ts = time.time()
        today_utc = datetime.fromtimestamp(now_ts, tz=timezone.utc).date()
        require(isinstance(received, str) and re.fullmatch(r"\d{4}-\d\d-\d\d", received)
                and isinstance(until, str) and re.fullmatch(r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ", until),
                "Fechas de autorización experimental inválidas.")
        received_date = date.fromisoformat(received)
        until_dt = datetime.fromisoformat(until)
        received_start = datetime(received_date.year, received_date.month, received_date.day, tzinfo=timezone.utc)
        require(received_date <= today_utc
                and until_dt >= received_start
                and (until_dt.date() - received_date).days <= 90
                and now_ts < until_dt.timestamp()
                and g1.get("status") == "ACTIVE" and g1.get("revoked") is False and g1.get("revokedAt") is None
                and g1.get("lookupAllowed") is False and g1.get("manualSubmitOnly") is True,
                "Autorización experimental ausente, revocada o fuera de plazo.")
        base = {"form_autofill", "passive_submission_id", "local_private_storage", "direct_ce_only"}
        observe = base | {"passive_submission_verdict"}
        auto = observe | {"background_submission_tab", "user_initiated_auto_submit"}
        allowed = {"G2-A": base, "G2-A+": observe, "G2-A++": auto}
        require(set(g1_scopes) in allowed.values() and allowed[mode] <= set(g1_scopes),
                "Alcances G1 inválidos o insuficientes para la modalidad solicitada.")
        args = ["--retolab.judge.lookup-enabled=false", "--retolab.judge.receipt.enabled=false",
                "--retolab.judge.bridge-enabled=true", "--retolab.judge.bridge-extension-ids=" + ext,
                "--retolab.judge.bridge-g1-sha256=" + opt["g1Sha256"],
                "--retolab.judge.bridge-g1-auth-file=" + str(auth)]
        if mode != "G2-A":
            args.append("--retolab.judge.bridge-verdict-observe-enabled=true")
        if mode == "G2-A++":
            args.extend(("--retolab.judge.bridge-background-tab-enabled=true",
                         "--retolab.judge.bridge-auto-submit-enabled=true"))
        args.append("--retolab.judge.bridge-auto-pair-enabled=true")
        return browsers[browser], ext, args

    def bridge_args(self) -> list[str]:
        """Reconciliar el registro al instalar y al arrancar; sin aprobación solo queda el modo local."""
        if self.runtime_name != "algora-desktop":
            return []
        import native_messaging

        host = self.bin / "algora-bridge-host"
        root = self.config.parent
        try:
            browser, ext, args = self._bridge_approval()
            native_messaging.remove_manifests(host_binary=host, config_home=root,
                                              browsers=[b for b in native_messaging.CHROMIUM_MANIFEST_DIRS
                                                        if b != browser])
            written = native_messaging.install_manifests(host, [ext], browsers=[browser], config_home=root)
            # La selección y G1 pueden cambiar mientras se publica el manifiesto.
            if written and self._bridge_approval() == (browser, ext, args):
                return args
        except (OSError, ValueError, RuntimeError, KeyError, TypeError):
            pass
        with contextlib.suppress(OSError):
            native_messaging.remove_manifests(host_binary=host, config_home=root)
        return []

    EXTERNAL_BROWSERS = {
        "brave": ("brave-browser",), "chrome": ("google-chrome", "google-chrome-stable"),
        "chromium": ("chromium", "chromium-browser"), "edge": ("microsoft-edge", "microsoft-edge-stable"),
        "vivaldi": ("vivaldi", "vivaldi-stable"), "opera": ("opera",), "firefox": ("firefox",),
    }
    TRUSTED_BROWSER_DIRS = ("/usr/bin", "/usr/local/bin", "/opt", "/snap/bin", "/var/lib/flatpak/exports/bin")

    def _safe_child_env(self, extra_env=None):
        env = dict(os.environ)
        for key in ("ALGORA_EXTERNAL_LOG", "ALGORA_EXTERNAL_BROWSER", "ALGORA_DESKTOP_URL", "ALGORA_DOWNLOAD_DIR"):
            env.pop(key, None)
        env["TMPDIR"] = str(self.tmp)
        if extra_env:
            env.update(extra_env)
        return env

    def _window_running(self):
        marker = self.state / "window.pid"
        try:
            raw = private(marker).read_text().strip()
        except FileNotFoundError:
            return False
        except RuntimeError:
            return False
        return bool(re.fullmatch(r"[1-9][0-9]*", raw)) and (Path("/proc") / raw).exists()

    @staticmethod
    def _owner_ok(candidate, info):
        if info.st_uid == os.getuid():
            return True
        if info.st_uid == 0 and candidate.parent == Path("/usr/lib/algora-desktop"):
            try:
                pinfo = candidate.parent.lstat()
                return (stat.S_ISDIR(pinfo.st_mode)
                        and not candidate.parent.is_symlink()
                        and pinfo.st_uid == 0
                        and not (pinfo.st_mode & 0o022))
            except OSError:
                return False
        return False

    def bridge_host_binary(self, *, prefer_source=False):
        """Localiza el binario nativo algora-bridge-host si está instalado o compilado localmente (fail-closed)."""
        installed = self.bin / "algora-bridge-host"
        sources = (HERE / "algora-bridge-host", HERE / "tauri/target/release/algora-bridge-host")
        order = (*sources, installed) if prefer_source else (installed, *sources)
        for candidate in order:
            if not os.path.lexists(candidate):
                continue
            info = candidate.lstat()
            is_dev_build = candidate == HERE / "tauri/target/release/algora-bridge-host"
            forbidden_mode = 0o002 if is_dev_build else 0o022
            require(stat.S_ISREG(info.st_mode)
                    and not candidate.is_symlink()
                    and (is_dev_build or info.st_nlink == 1)
                    and self._owner_ok(candidate, info)
                    and not info.st_mode & forbidden_mode
                    and os.access(candidate, os.X_OK),
                    "Binario de host Native Messaging inseguro o manipulado.")
            return candidate
        return None

    def shell_binary(self, *, prefer_source=False):
        """Localiza el binario autónomo Tauri 2 si está instalado o compilado localmente (fail-closed)."""
        installed = self.bin / "algora"
        sources = (HERE / "algora", HERE / "tauri/target/release/algora")
        order = (*sources, installed) if prefer_source else (installed, *sources)
        for candidate in order:
            if not os.path.lexists(candidate):
                continue
            info = candidate.lstat()
            is_dev_build = candidate == HERE / "tauri/target/release/algora"
            forbidden_mode = 0o002 if is_dev_build else 0o022
            require(stat.S_ISREG(info.st_mode)
                    and not candidate.is_symlink()
                    and (is_dev_build or info.st_nlink == 1)
                    and self._owner_ok(candidate, info)
                    and not info.st_mode & forbidden_mode
                    and os.access(candidate, os.X_OK),
                    "Binario de escritorio inseguro o manipulado.")
            return candidate
        return None

    def _selected_external_browser(self) -> str | None:
        """Usar solo la elección explícita del asistente, sin buscar sustitutos en PATH."""
        try:
            data = self._bridge_json(self._bridge_read(self.config / "desktop-browser.json", 8192))
            browser, exe = data.get("browserId"), data.get("executable")
            if (data.keys() - {"browserId", "executable", "wizardCompleted", "wizardSkipped", "updatedAt"}
                    or not all(isinstance(data.get(key, False), bool) for key in ("wizardCompleted", "wizardSkipped"))
                    or (data.get("updatedAt") is not None and not isinstance(data["updatedAt"], str))
                    or not isinstance(browser, str) or not isinstance(exe, str)):
                return None
            candidate = Path(exe)
            if (candidate.name not in self.EXTERNAL_BROWSERS.get(browser, ())
                    or not candidate.is_absolute() or str(candidate) != exe or ".." in candidate.parts
                    or not any(candidate.is_relative_to(p) for p in self.TRUSTED_BROWSER_DIRS)):
                return None
            resolved = candidate.resolve(strict=True)
            if (not any(resolved.is_relative_to(p) for p in self.TRUSTED_BROWSER_DIRS)
                    or any(resolved.name in names for key, names in self.EXTERNAL_BROWSERS.items() if key != browser)):
                return None
            info = resolved.stat()
            if stat.S_ISREG(info.st_mode) and not (info.st_mode & 0o022) and os.access(resolved, os.X_OK):
                return exe
        except (OSError, ValueError, RuntimeError):
            return None
        return None

    def window_command(self):
        """Devuelve (comando, env_extra) priorizando el shell autónomo sin exigir navegador."""
        shell = self.shell_binary()
        if shell is not None:
            ext_browser = self._selected_external_browser()
            extra = {"ALGORA_DESKTOP_URL": self.url}
            if ext_browser:
                extra["ALGORA_EXTERNAL_BROWSER"] = ext_browser
            return [str(shell)], extra
        return self.browser(), {}

    def browser(self, *, toolbar=False):
        names = ("brave-browser", "google-chrome", "chromium", "chromium-browser")
        pref = self.options.get("browser")
        require(not pref or pref in names, "Navegador no admitido.")
        exe = next((shutil.which(n) for n in ([pref] if pref else names) if shutil.which(n)), None)
        require(exe, "Instala Brave, Google Chrome o Chromium.")
        return [exe, f"--user-data-dir={self.profile}", "--profile-directory=Algora",
                "--no-first-run", "--no-default-browser-check", "--disable-background-networking",
                # SOCKS5 resuelve en el proxy. El puerto 0 no admite un servidor
                # TCP local; sin proxy alternativo ni fallback DIRECT.
                "--proxy-server=socks5://127.0.0.1:0",
                "--proxy-bypass-list=<-loopback>;" + self.url + ";https://aceptaelreto.com:443;https://code.jquery.com:443",
                "--disable-quic", "--force-webrtc-ip-handling-policy=disable_non_proxied_udp",
                "--disable-background-mode", "--class=algora", "--name=algora",
                "--ozone-platform=wayland" if os.getenv("WAYLAND_DISPLAY") else "--ozone-platform=x11",
                *(["--new-window", self.url + "/#/ajustes"] if toolbar else ["--app=" + self.url])]

    def launch(self):
        for name in ("java", "docker", "bwrap", "systemd-run", "gcc", "g++"):
            require(shutil.which(name, path=self.env["PATH"]), "Falta la dependencia: " + name)
        self.periodic()
        self.select_release(self.selected())
        command, extra_env = self.window_command()

        def window():
            with self.log.open("ab") as log:
                proc_env = self._safe_child_env(extra_env)
                browser = sp.Popen(command, env=proc_env,
                                   stdout=sp.DEVNULL, stderr=log)
                write(self.state / "window.pid", str(browser.pid).encode())
                try:
                    require(browser.wait() == 0, "La ventana de Algora se cerró con un error. Consulta los registros.")
                except InterruptedError:
                    self.drain()
                    browser.terminate()
                    try:
                        browser.wait(timeout=30)
                    except sp.TimeoutExpired:
                        write(self.state / "close-pending", b"1")
                        raise Deferred("La ventana de Algora sigue activa. Ciérrala y vuelve a abrirla.")
                    raise
                finally:
                    (self.state / "window.pid").unlink(missing_ok=True)
        bridge = self.bridge_args()
        with self.database(), self.server(reopen=window, bridge=bridge):
            if bridge:
                status = self.api("services")["judge"]
                auto = "--retolab.judge.bridge-auto-submit-enabled=true" in bridge
                observe = "--retolab.judge.bridge-verdict-observe-enabled=true" in bridge
                require(status["assist"] is True and status["lookup"] is False and status["receipt"] is False
                        and status["autoSubmit"] is auto and status["backgroundTab"] is auto
                        and status["verdictObserve"] is observe, "Capacidades del puente distintas a las aprobadas.")
            window()
        return ""

    def action(self, cmd, args=()):
        if cmd == "bridge":
            require(self.shell_binary() is None,
                    "En modo autónomo la extensión se gestiona directamente desde tu navegador externo.")
            # El popup MV3 requiere una barra real. No abrir popup.html en
            # una pestaña: el protocolo rechaza deliberadamente ese remitente.
            def session_running():
                if (self.runtime_name != "algora-desktop" or self.draining.exists()
                        or (self.state / "close-pending").exists()
                        or not (self.state / "backend.pid").is_file()):
                    return False
                singleton = self.profile / "SingletonLock"
                if not singleton.is_symlink():
                    return False
                host, _, spid = os.readlink(singleton).rpartition("-")
                if host != socket.gethostname() or not re.fullmatch("[1-9][0-9]*", spid) or not (Path("/proc") / spid).exists():
                    return False
                try:
                    with self.lock("session"):
                        return False
                except BlockingIOError:
                    return True

            with self.lock("toolbar"):
                require(session_running(), "Abre Algora antes de acceder a la extensión.")
                self.select_release(self.selected())
                pid = int(private(self.state / "backend.pid").read_text())
                require(listening(pid, self.env["RETOLAB_API_PORT"]) and self.healthy(),
                        "Espera a que Algora esté disponible.")
                require(session_running(), "Algora se está cerrando. Vuelve a abrirla primero.")
                sp.run(self.browser(toolbar=True), env=dict(os.environ, TMPDIR=str(self.tmp)),
                       check=True, timeout=15, stdout=sp.DEVNULL, stderr=sp.DEVNULL)
            return ""
        if cmd == "install":
            return self.install(args)
        if cmd == "logs":
            sp.run(["xdg-open", self.state], check=True, timeout=30)
            return ""
        if cmd == "uninstall":
            with self.lock():
                require(not self.lease.exists() and not self.db_intent.exists(), "Primero recupera la sesión pendiente desde Algora.")
                self.register(remove=True)
                return "Accesos y lanzador retirados. Se conservan las versiones, los datos y las copias."
        if cmd == "status":
            old = self.selected()
            self.select_release(old)
            try:
                pid = int((self.state / "backend.pid").read_text())
                ok = listening(pid, self.env["RETOLAB_API_PORT"]) and self.healthy()
            except OSError:
                ok = False
            if ok and self.draining.exists():
                return "Cierre pendiente. Vuelve a abrir Algora para revisar la operación."
            if ok and (self.state / "close-pending").exists():
                return "Cierra las ventanas del perfil Algora para terminar."
            if self.lease.exists():
                try:
                    with self.lock():
                        return "Cierre aplazado. Abre Algora para completar la recuperación."
                except BlockingIOError:
                    pass
            return f"Algora {old['version']}\n" + ("API y tres perfiles disponibles." if ok else
                                                    "Servicios detenidos o no disponibles.")
        if cmd == "check":
            return self.check()
        with contextlib.ExitStack() as stack:
            try:
                stack.enter_context(self.lock())
            except BlockingIOError:
                if cmd == "open" and self.draining.exists():
                    write(self.reopen, b"1")
                    return "Se ha solicitado reabrir la sesión pendiente."
                if (cmd == "open" and not (self.state / "close-pending").exists()
                        and self._window_running() and (shell := self.shell_binary()) is not None):
                    try:
                        if self.healthy():
                            focused = sp.run(
                                [str(shell)],
                                env=self._safe_child_env({"ALGORA_DESKTOP_URL": self.url}),
                                stdout=sp.DEVNULL,
                                stderr=sp.DEVNULL,
                                timeout=5,
                            )
                            if focused.returncode == 0:
                                return ""
                    except (OSError, sp.SubprocessError):
                        pass
                raise
            self.draining.unlink(missing_ok=True)
            self.reopen.unlink(missing_ok=True)
            old = self.selected()
            singleton = self.profile / "SingletonLock"
            if singleton.is_symlink():
                host, _, pid = os.readlink(singleton).rpartition("-")
                if host == socket.gethostname() and re.fullmatch("[1-9][0-9]*", pid) and not (Path("/proc") / pid).exists():
                    singleton.rename(self.profile / ("stale-" + secrets.token_hex(8)))
            require(not singleton.is_symlink() and not singleton.exists(),
                    "Perfil ocupado. Cierra las ventanas de Algora.")
            self.recover_services()
            (self.state / "close-pending").unlink(missing_ok=True)
            if cmd == "repair":
                return self.repair(old)
            self.select_release(old)
            if not self.current.exists() or self.current.read_bytes() != json.dumps(old, sort_keys=True).encode():
                self.commit_release(old)
            if cmd == "open":
                return self.launch()
            if cmd == "auto":
                flag = self.config / "automatic"
                if old.pop("paused_after_rollback", False):
                    flag.unlink(missing_ok=True)
                    self.commit_release(old)
                if flag.exists():
                    flag.unlink()
                    return "Actualizaciones automáticas desactivadas."
                write(flag, b"1")
                return "Actualizaciones automáticas activadas al abrir, como máximo una vez al día."
            if cmd == "update":
                return self.check(True)
            if cmd == "rollback":
                require("previous" in old, "Todavía no hay una versión anterior.")
                self.activate(old, old["previous"], rollback=True)
                (self.config / "automatic").unlink(missing_ok=True)
                return "Versión anterior recuperada con los datos actuales."
            if cmd == "backup":
                with self.database(), self.server():
                    return "Copias JSON y PostgreSQL en " + str(self.backup().parent)
            raise RuntimeError("Acción desconocida.")


def explain(error):
    if isinstance(error, BlockingIOError):
        return "Algora está abierta o en mantenimiento. Vuelve a su ventana o espera al cierre."
    if isinstance(error, (json.JSONDecodeError, KeyError, TypeError, UnicodeError)):
        return "Configuración o respuesta no válida. Comprueba los archivos y consulta los registros."
    if isinstance(error, sp.CalledProcessError):
        if error.cmd[0] == "openssl":
            return "Firma no válida. Comprueba la clave de certificación."
        if error.cmd[0] == "sha256sum":
            return "Archivos modificados. Selecciona Reparar instalación."
        return f"Falló {error.cmd[0]}. Comprueba las dependencias y consulta los registros."
    if isinstance(error, sp.TimeoutExpired):
        return "Se agotó el tiempo de espera. Consulta el estado antes de reintentar."
    if isinstance(error, FileNotFoundError):
        return f"Falta {Path(error.filename or 'un archivo').name}. Revisa la instalación y las dependencias."
    return str(error) or "No se completó la operación. Consulta los registros."


MENU = (("Versión y estado", "status"), ("Buscar actualizaciones", "check"),
        ("Actualizar ahora", "update"), ("Cambiar actualización automática", "auto"),
        ("Crear copias de seguridad", "backup"), ("Volver a la versión anterior", "rollback"),
        ("Reparar instalación", "repair"), ("Ver registros y copias", "logs"),
        ("Retirar accesos y lanzador", "uninstall"))


def dialog(text, actions=()):
    import gi
    gi.require_version("Gtk", "4.0")
    from gi.repository import Gdk, GLib, Gtk, Pango
    loop = GLib.MainLoop()
    win = Gtk.Window(title="Algora · Mantenimiento" if actions else "Algora")
    win.set_icon_name("algora")
    win.set_default_size(440, 640 if actions else 240)
    win.add_css_class("algora")
    css = Gtk.CssProvider()
    css.load_from_data(b"""
        .algora, .algora viewport { background: #ffffff; color: #17243b; }
        .algora label { color: #17243b; text-shadow: none; }
        .algora button.action { background: #eff5fc; border: 2px solid #456080;
            border-radius: 6px; min-height: 34px; padding: 5px 10px; }
        .algora button.action:hover { background: #d7e7fa; }
        .algora button.action:focus, .algora .message:focus {
            outline: 3px solid #003d9e; outline-offset: 2px; }
    """)
    Gtk.StyleContext.add_provider_for_display(win.get_display(), css, Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)
    scroll = Gtk.ScrolledWindow(hscrollbar_policy=Gtk.PolicyType.NEVER)
    win.set_child(scroll)
    box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=14, margin_top=16,
                  margin_bottom=16, margin_start=16, margin_end=16)
    scroll.set_child(box)
    scroll.get_child().set_scroll_to_focus(True)

    def wrapped(value):
        return Gtk.Label(label=value, wrap=True, wrap_mode=Pango.WrapMode.WORD_CHAR,
                         xalign=0, max_width_chars=36)

    message = wrapped(text)
    message.add_css_class("message")
    message.set_selectable(True)
    message.set_focusable(True)
    box.append(message)
    pending = None
    confirmation = None
    cancel = threading.Event()

    def show(value, focus=False):
        message.set_text(value)
        if focus:
            message.grab_focus()
            scroll.get_vadjustment().set_value(0)
        if hasattr(message, "announce"):
            message.announce(value, Gtk.AccessibleAnnouncementPriority.MEDIUM)

    def finished(value):
        nonlocal pending
        pending = None
        show(value, True)
        return False

    def worker(command):
        try:
            value = Desktop(cancel).action(command) or "Operación completada."
        except InterruptedError as error:
            value = explain(error)
        except Exception as error:
            value = "Error. " + explain(error)
        GLib.idle_add(finished, value)

    def request(_, command, title):
        nonlocal confirmation, pending
        if pending:
            show("En curso: " + pending + ". Espera a que termine.", True)
            return
        if command in ("uninstall", "rollback", "update", "repair") and confirmation != command:
            confirmation = command
            show(f"Para confirmar «{title}», vuelve a activar el mismo botón. Escape cancela.", True)
            return
        confirmation = None
        pending = title
        cancel.clear()
        show("En curso: " + title + ". Escape solicita la cancelación en el siguiente punto seguro.", True)
        threading.Thread(target=worker, args=(command,)).start()

    def add_button(label):
        button = Gtk.Button(child=wrapped(label))
        button.add_css_class("action")
        button.update_property([Gtk.AccessibleProperty.LABEL], [label])
        box.append(button)
        return button

    for label, command in actions:
        add_button(label).connect("clicked", request, command, label)
    close = add_button("Cerrar")
    close.connect("clicked", lambda _: win.close())

    def on_close(_):
        if pending:
            cancel.set()
            show("Cancelación solicitada. Se completará la fase en curso: " + pending + ".", True)
            return True
        loop.quit()
        return False

    def key(_, code, *args):
        nonlocal confirmation
        if code == Gdk.KEY_Escape:
            if confirmation:
                confirmation = None
                show("Acción cancelada.", True)
            else:
                win.close()
            return True
        if code == Gdk.KEY_F6:
            message.grab_focus()
            return True
        return False

    keys = Gtk.EventControllerKey()
    keys.set_propagation_phase(Gtk.PropagationPhase.CAPTURE)
    keys.connect("key-pressed", key)
    win.add_controller(keys)
    win.connect("close-request", on_close)
    win.present()
    message.grab_focus()
    loop.run()


def main():
    os.umask(0o077)
    def interrupted(signum, frame):
        for sig in (signal.SIGTERM, signal.SIGHUP, signal.SIGINT):
            signal.signal(sig, signal.SIG_IGN)
        raise InterruptedError("Operación interrumpida.")
    for sig in (signal.SIGTERM, signal.SIGHUP, signal.SIGINT):
        signal.signal(sig, interrupted)
    cmd = sys.argv[1] if len(sys.argv) > 1 else "open"
    try:
        if cmd == "trust":
            Desktop().trust(*sys.argv[2:])
            return
        if cmd == "manage":
            return dialog("Cierra la ventana de práctica antes de hacer cambios. F6 vuelve al mensaje de estado.", MENU)
        msg = Desktop().action(cmd, sys.argv[2:])
        if msg:
            dialog(msg)
    except Exception as exc:
        msg = explain(exc)
        print(msg, file=sys.stderr)
        dialog(msg)
        return 1


if __name__ == "__main__":
    sys.exit(main())
