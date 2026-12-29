#!/usr/bin/python3
"""Adaptador personal del tarball Linux de Algora."""
import contextlib
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import signal
import socket
import subprocess as sp
import sys
import tarfile
import tempfile
import time
import urllib.request as web

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE / "portable" if (HERE / "portable").exists()
                       else HERE.parent / "scripts/portable"))
from activate import Installer, require, schema, sync, write

REPO = "ifonlob/Algora"
API = f"https://api.github.com/repos/{REPO}"
SIZES = (16, 24, 32, 48, 64, 128, 256, 512)
APP_IDS = ("algora", "chrome-127.0.0.1__-Algora", "brave-127.0.0.1__-Algora",
           "chromium-127.0.0.1__-Algora")


def version(v):
    require(re.fullmatch(r"(?:0|[1-9]\d*)(?:\.(?:0|[1-9]\d*)){2}", v, re.ASCII),
            "Se necesita una versión estable.")
    return tuple(map(int, v.split(".")))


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


def fetch(url, limit=2**20):
    with web.urlopen(url, timeout=15) as response:
        require(response.url.startswith("https://"), "Redirección insegura.")
        data = response.read(limit + 1)
        require(len(data) <= limit, "Descarga demasiado grande.")
        return data


def directory(name, default):
    base = Path(os.environ.get("XDG_" + name, ""))
    return base if base.is_absolute() else Path.home() / default


class Desktop(Installer):
    def __init__(self):
        self.data = directory("DATA_HOME", ".local/share")
        self.base = self.data / "algora-desktop"
        self.config = directory("CONFIG_HOME", ".config") / "algora-desktop"
        self.state = directory("STATE_HOME", ".local/state") / "algora-desktop"
        runtime = directory("RUNTIME_DIR", ".cache")
        self.tmp = runtime / "algora-desktop"
        self.current = self.base / "current.json"
        self.bin = self.base / "launcher"
        self.profile = self.base / "profile"
        self.log = self.state / "desktop.log"
        for folder in (self.base, self.config, self.state, self.tmp, self.profile):
            folder.mkdir(mode=0o700, parents=True, exist_ok=True)
            require(not folder.is_symlink() and folder.owner() == Path.home().owner()
                    and not folder.stat().st_mode & 0o077, f"Directorio no privado: {folder}")
        secret = self.config / "installation"
        with self.lock("init"):
            if not secret.exists():
                require(not self.current.exists(), "Falta la configuración original. Recupera installation.")
                write(secret, secrets.token_hex(32).encode())
        password = secret.read_text()
        require(re.fullmatch("[0-9a-f]{64}", password), "Configuración incompleta.")
        prefs = self.config / "settings.json"
        self.options = json.loads(prefs.read_text()) if prefs.exists() else {}
        self.env = dict(PATH="/usr/local/bin:/usr/bin:/bin", HOME=str(Path.home()),
                        LANG="C.UTF-8", TMPDIR=str(self.tmp), XDG_RUNTIME_DIR=str(self.tmp),
                        DBUS_SESSION_BUS_ADDRESS=os.getenv("DBUS_SESSION_BUS_ADDRESS", f"unix:path={runtime}/bus"),
                        RETOLAB_SANDBOX_JDK=self.options.get("jdk", ""),
                        RETOLAB_CLANGD_HOME=self.options.get("clangd", ""),
                        RETOLAB_DB_PASSWORD=password, RETOLAB_DB_PORT="58435", RETOLAB_LOAD_SAMPLES="false",
                        RETOLAB_API_PORT="18741", RETOLAB_WEB_PORT="18741", RETOLAB_RUNNER_PORT="28742",
                        COMPOSE_PROJECT_NAME="algoradesktop" + hashlib.sha256(password.encode()).hexdigest()[:16],
                        COMPOSE_DISABLE_ENV_FILE="1", JAVA_TOOL_OPTIONS=f'-Djava.io.tmpdir="{self.tmp}"')

    @contextlib.contextmanager
    def lock(self, name="session"):
        with (self.state / (name + ".lock")).open("a") as stream:
            fcntl.flock(stream, fcntl.LOCK_EX | fcntl.LOCK_NB)
            yield

    def unpack(self, file, v, digest):
        with file.open("rb") as stream:
            require(hashlib.file_digest(stream, "sha256").hexdigest() == digest, "SHA-256 incorrecto.")
        dest = self.base / digest
        with tempfile.TemporaryDirectory(dir=self.base) as tmp, tarfile.open(file, "r:gz") as archive:
            size = 0
            for entry in archive:
                parts = Path(entry.name).parts
                size += entry.size
                require(parts and parts[0] == "algora-" + v and ".." not in parts
                        and (entry.isfile() or entry.isdir()) and size < 512*1024**2,
                        "Ruta o tipo no permitido en el paquete.")
                archive.extract(entry, tmp, filter="data")
            root = Path(tmp) / ("algora-" + v)
            require(not (root / ".env").exists(), "Paquete con configuración externa.")
            sp.run(["sha256sum", "--quiet", "-c", "SHA256SUMS"], cwd=root, check=True)
            schema(root / "backend/algora.jar")
            if dest.exists():
                require((root / "SHA256SUMS").read_bytes() == (dest / "SHA256SUMS").read_bytes(),
                        "Instalación alterada.")
                self.validate(dest)
                return dest
            write(self.config / digest, hashlib.sha256((root / "SHA256SUMS").read_bytes()).digest())
            root.rename(dest)
            sync(self.base)
        return dest

    def validate(self, root):
        require(not root.is_symlink() and not (root / ".env").exists(), "Instalación alterada.")
        require(hashlib.sha256((root / "SHA256SUMS").read_bytes()).digest() ==
                (self.config / root.name).read_bytes(), "Manifiesto modificado.")
        expected = {line.split("  ", 1)[1].removeprefix("./")
                    for line in (root / "SHA256SUMS").read_text().splitlines()}
        for path in root.rglob("*"):
            name = path.relative_to(root).as_posix()
            require(not path.is_symlink() and (path.is_dir() or name in expected or
                    name == "SHA256SUMS"), "Archivo inesperado: " + name)
        sp.run(["sha256sum", "--quiet", "-c", "SHA256SUMS"], cwd=root, check=True)

    def register(self, remove=False):
        path = str(self.bin / "algora.py")
        require(not re.search(r'[\n\r%`"\\$]', path), "Ruta XDG no compatible.")
        apps = self.data / "applications"
        template = (HERE / "algora.desktop").read_text().replace("@COMMAND@", f'"{path}"')
        files = {apps / "algora.desktop": template.encode(),
                 apps / "algora-maintenance.desktop": (
                     "[Desktop Entry]\nType=Application\nName=Algora · Mantenimiento\nIcon=algora\n"
                     f'Exec="{path}" manage\nTerminal=false\nCategories=Utility;\n').encode()}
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
        if not remove:
            self.bin.mkdir(exist_ok=True)
            (self.bin / "portable").mkdir(exist_ok=True)
            for f in ("algora.py", "algora.desktop", "algora.svg", *(f"{n}.png" for n in SIZES)):
                write(self.bin / f, (HERE / f).read_bytes(), 0o700 if f.endswith(".py") else 0o600)
            write(self.bin / "portable/activate.py", Path(sys.modules["activate"].__file__).read_bytes())
        for f, data in files.items():
            if remove:
                f.unlink(missing_ok=True)
            else:
                f.parent.mkdir(parents=True, exist_ok=True)
                write(f, data)
        if remove:
            for name in ("algora.py", "algora.desktop", "algora.svg", "portable/activate.py",
                         *(f"{n}.png" for n in SIZES)):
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
        with web.build_opener(web.ProxyHandler({})).open(request, timeout=8) as response:
            return json.load(response)

    def healthy(self):
        runner = self.api("services")["runner"]
        return runner["available"] and set(runner["profiles"]) == {"JAVA", "C", "CPP"}

    def busy(self):
        return self.sql(self.db, """
            select exists(select from execution where state in ('QUEUED','COMPILING','RUNNING','CANCELING')
            union all select from import_job where state in ('QUEUED','RUNNING')
            union all select from pg_stat_activity where datname=current_database()
                and pid<>pg_backend_pid() and xact_start is not null)""") != "f" or (
            self.sql(self.db, "select to_regclass('judge_intent') is not null") == "t" and
            self.sql(self.db, """select exists(select from judge_intent where
                state in ('CLAIMED','CANDIDATE','POLLING') or
                (channel='BRIDGE' and state='PREPARED'))""") != "f")

    @contextlib.contextmanager
    def database(self):
        for name in ("API", "RUNNER"):
            free(int(self.env[f"RETOLAB_{name}_PORT"]))
        running = self.compose("ps", "-q", "db", stdout=sp.PIPE).stdout.strip()
        if running:
            require(self.sql("postgres", """select count(*) from pg_stat_activity where
                    backend_type='client backend' and pid<>pg_backend_pid()""") == "0",
                    "PostgreSQL tiene conexiones activas. No se reiniciará.")
            yield
            return
        free(int(self.env["RETOLAB_DB_PORT"]))
        try:
            self.compose("up", "-d", "--wait", "db")
            yield
        finally:
            self.compose("stop", "db")

    @contextlib.contextmanager
    def server(self):
        for name in ("API", "RUNNER"):
            free(int(self.env[f"RETOLAB_{name}_PORT"]))
        if self.log.exists() and self.log.stat().st_size > 2**20:
            self.log.replace(self.state / "desktop.previous.log")
        # Mismo contrato que start-release.sh, con propiedad individual y parada ordenada.
        with self.log.open("ab") as log, contextlib.ExitStack() as stack:
            token = secrets.token_hex(32)
            def start(command, env):
                proc = sp.Popen(command, cwd=self.root, env=dict(env, RETOLAB_RUNNER_TOKEN=token),
                                stdout=log, stderr=sp.STDOUT, start_new_session=True)
                def stop():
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
            runner_env["RETOLAB_RUNNER_LOG"] = str(self.state / "runner.log")
            runner = start(["python3", "-B", "runner/server.py"], runner_env)
            backend = start(["java", "-jar", "backend/algora.jar",
                             "--spring.web.resources.static-locations=file:./frontend/"],
                            dict(self.env, LOGGING_FILE_NAME=str(self.state / "backend.log")))
            for _ in range(120):
                require(runner.poll() is None and backend.poll() is None, "Falló el arranque. Consulta el registro.")
                try:
                    if (listening(backend.pid, self.env["RETOLAB_API_PORT"]) and
                            listening(runner.pid, self.env["RETOLAB_RUNNER_PORT"]) and self.healthy()):
                        break
                except OSError:
                    pass
                time.sleep(1)
            else:
                raise RuntimeError("Sin respuesta de Spring o faltan perfiles Java, C y C++. Consulta el registro.")
            marker = self.state / "backend.pid"
            write(marker, str(backend.pid).encode())
            stack.callback(marker.unlink, missing_ok=True)
            try:
                yield
            finally:
                start_wait = time.monotonic()
                informed = False
                while self.busy():
                    if not informed and time.monotonic() - start_wait > 60:
                        informed = True
                        dialog("Algora sigue esperando una operación pendiente. Los servicios se mantienen activos.")
                    time.sleep(3)

    def backup(self):
        prefix = self.state / ("backup-" + time.strftime("%Y%m%d-%H%M%S-") + secrets.token_hex(4))
        write(prefix.with_suffix(".json"), json.dumps(self.api("backup")).encode())
        partial = prefix.with_suffix(".part")
        with partial.open("xb") as stream:
            self.postgres("pg_dump", "-Fc", self.db, stdout=stream)
            os.fsync(stream.fileno())
        dump = prefix.with_suffix(".dump")
        partial.rename(dump)
        sync(self.state)
        return dump

    def activate(self, old, target, rollback=False):
        self.select_release(old)
        jar = self.base / target["digest"] / "backend/algora.jar"
        with self.database():
            if self.sql(self.db, "select to_regclass('workspace') is not null") == "t":
                require(not self.busy(), "Actualización aplazada: hay operaciones pendientes.")
            with self.server():
                require(not self.busy(), "Hay operaciones pendientes.")
                original = self.identity(self.db)
                require(not rollback or schema(jar) == original["version"],
                        "Esquema incompatible. Se conserva la versión actual y todo el progreso.")
                dump = self.backup()
            require(not self.busy(), "Hay operaciones pendientes.")
            stage = "stage_" + secrets.token_hex(8)
            self.sql("postgres", f"CREATE DATABASE {stage} TEMPLATE template0")
            with dump.open("rb") as stream:
                self.postgres("pg_restore", "-1", "--no-owner", "-d", stage, stdin=stream)
            require(self.contents(stage) == self.contents(self.db), "La restauración difiere del original.")
            target = dict(target, db=stage)
            self.select_release(target)
            with self.server():
                actual = self.identity(stage)
                require(actual["generation"] == original["generation"] == self.api("workspace")["generation"]
                        and actual["version"] == schema(jar), "Migración no verificada.")
        target["previous"] = {k: old[k] for k in ("digest", "version", "db")}
        write(self.current, json.dumps(target).encode())

    def latest(self):
        release = json.loads(fetch(API + "/releases/latest"))
        tag = release["tag_name"]
        require(not release["draft"] and not release["prerelease"] and tag.startswith("v"),
                "Entrega no estable.")
        version(tag[1:])
        return tag[1:], release

    def verified(self, v, release):
        # La clave se distribuye fuera del repositorio de artefactos.
        key = self.config / "release.pub"
        require(key.is_file(), "Canal sin clave de certificación. No se instalará nada.")
        version(v)
        url = f"https://github.com/{REPO}/releases/download/v{v}/"
        manifest = fetch(url + "desktop.json", 16384)
        signature = fetch(url + "desktop.sig", 512)
        with tempfile.TemporaryDirectory(dir=self.tmp) as tmp:
            doc, sig = Path(tmp)/"m", Path(tmp)/"s"
            doc.write_bytes(manifest)
            sig.write_bytes(signature)
            sp.run(["openssl", "pkeyutl", "-verify", "-pubin", "-inkey", key, "-rawin",
                    "-in", doc, "-sigfile", sig], check=True, capture_output=True)
        m = json.loads(manifest)
        name = f"algora-{v}.tar.gz"
        require(m["repository"] == REPO and m["version"] == v and m["certified"] is True
                and re.fullmatch("[0-9a-f]{40}", m["commit"])
                and re.fullmatch("[0-9a-f]{64}", m["sha256"])
                and type(m["run"]) is int and m["run"] > 0
                and any(a["name"] == name and a["digest"] == "sha256:" + m["sha256"]
                        for a in release["assets"]), "Certificación incompatible.")
        run = json.loads(fetch(API + f"/actions/runs/{m['run']}"))
        require(run["path"] == ".github/workflows/release.yml" and run["event"] == "push"
                and run["head_branch"] == "v" + v and run["head_sha"] == m["commit"]
                and run["status"] == "completed" and run["conclusion"] == "success"
                and run["repository"]["full_name"] == REPO, "CI de distribución no acreditada.")
        with tempfile.TemporaryDirectory(dir=self.tmp) as tmp:
            file = Path(tmp) / name
            file.write_bytes(fetch(url + name, 180*1024**2))
            root = self.unpack(file, v, m["sha256"])
            require((root / "CHANGELOG.md").read_text().startswith(
                f"# Algora {v}\n\nRevisión: {m['commit']}."), "El paquete no corresponde a la CI.")
        return {"version": v, "digest": m["sha256"], "db": "retolab"}

    def install(self, args):
        with self.lock():
            if not self.current.exists():
                if args:
                    require(len(args) == 2, "Indica tarball candidato y SHA-256.")
                    file, digest = Path(args[0]), args[1]
                    match = re.fullmatch(r"algora-(\d+\.\d+\.\d+-desktop\.\d+)\.tar\.gz", file.name)
                    require(match, "Solo se permite instalación local de laboratorio -desktop.N.")
                    self.unpack(file, match[1], digest)
                    release = dict(version=match[1], digest=digest, db="retolab")
                else:
                    release = self.verified(*self.latest())
                write(self.current, json.dumps(release).encode())
            self.register()
        return "Instalación registrada. Abre Algora desde Aplicaciones."

    def check(self, install=False):
        old = json.loads(self.current.read_text())
        v, release = self.latest()
        installed = version(old["version"].split("-")[0])
        if version(v) < installed or (version(v) == installed and "-" not in old["version"]):
            return "No hay una versión estable posterior."
        if not install:
            return f"Disponible: {v}\n{release['body'][:1500]}"
        self.activate(old, self.verified(v, release))
        return f"Actualización verificada: {v}."

    def periodic(self):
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
        except Exception as error:
            write(stamp, str(error).encode())
            if (self.config / "automatic").exists():
                dialog("Actualización aplazada: " + str(error))

    def browser(self):
        names = ("brave-browser", "google-chrome", "chromium", "chromium-browser")
        pref = self.options.get("browser")
        require(not pref or pref in names, "Navegador no admitido.")
        exe = next((shutil.which(n) for n in ([pref] if pref else names) if shutil.which(n)), None)
        require(exe, "Instala Brave, Google Chrome o Chromium.")
        return [exe, f"--user-data-dir={self.profile}", "--profile-directory=Algora",
                "--no-first-run", "--no-default-browser-check",
                "--disable-background-mode", "--class=algora", "--name=algora",
                "--ozone-platform=wayland" if os.getenv("WAYLAND_DISPLAY") else "--ozone-platform=x11",
                "--app=" + self.url]

    def launch(self):
        for name in ("java", "docker", "bwrap", "systemd-run", "gcc", "g++"):
            require(shutil.which(name, path=self.env["PATH"]), "Falta la dependencia: " + name)
        self.periodic()
        self.select_release(json.loads(self.current.read_text()))
        command = self.browser()
        with self.database(), self.server():
            with self.log.open("ab") as log:
                browser = sp.Popen(command, env=dict(os.environ, TMPDIR=str(self.tmp)),
                                   stdout=sp.DEVNULL, stderr=log)
                try:
                    require(browser.wait() == 0, "El navegador se cerró con un error. Consulta los registros.")
                except InterruptedError:
                    while self.busy():
                        time.sleep(2)
                    browser.terminate()
                    try:
                        browser.wait(timeout=30)
                    except sp.TimeoutExpired:
                        dialog("Cierra la ventana de Algora para terminar la sesión de forma segura.")
                        browser.wait()
                    raise
        return ""

    def action(self, cmd, args=()):
        if cmd == "install":
            return self.install(args)
        if cmd == "logs":
            sp.run(["xdg-open", self.state], check=True)
            return ""
        if cmd == "uninstall":
            with self.lock():
                self.register(remove=True)
                return "Accesos y lanzador retirados. Se conservan las versiones, los datos y las copias."
        old = json.loads(self.current.read_text())
        self.select_release(old)
        if cmd == "status":
            try:
                pid = int((self.state / "backend.pid").read_text())
                ok = listening(pid, self.env["RETOLAB_API_PORT"]) and self.healthy()
            except OSError:
                ok = False
            return f"Algora {old['version']}\n" + ("API y tres perfiles disponibles." if ok else
                                                    "Servicios detenidos o no disponibles.")
        if cmd == "check":
            return self.check()
        with self.lock():
            require(not (self.profile / "SingletonLock").exists() and
                    not (self.profile / "SingletonLock").is_symlink(),
                    "Perfil ocupado o bloqueo residual del navegador. Revisa el perfil.")
            if cmd == "open":
                return self.launch()
            if cmd == "auto":
                flag = self.config / "automatic"
                if flag.exists():
                    flag.unlink()
                    return "Actualizaciones automáticas desactivadas."
                write(flag, b"1")
                return "Actualizaciones automáticas activadas al abrir, como máximo una vez al día."
            if cmd == "update":
                return self.check(True)
            if cmd == "rollback":
                require("previous" in old, "Todavía no hay una versión anterior.")
                (self.config / "automatic").unlink(missing_ok=True)
                self.activate(old, old["previous"], rollback=True)
                return "Versión anterior recuperada con los datos actuales."
            if cmd == "backup":
                with self.database(), self.server():
                    return "Copias JSON y PostgreSQL en " + str(self.backup().parent)
            raise RuntimeError("Acción desconocida.")


def dialog(text, actions=()):
    import gi
    gi.require_version("Gtk", "4.0")
    from gi.repository import GLib, Gtk
    loop = GLib.MainLoop()
    win = Gtk.Window(title="Algora")
    win.set_icon_name("algora")
    box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8, margin_top=20,
                  margin_bottom=20, margin_start=20, margin_end=20)
    win.set_child(box)
    box.append(Gtk.Label(label=text, wrap=True, selectable=True, max_width_chars=58))
    for label, command in actions:
        button = Gtk.Button(label=label)
        button.connect("clicked", lambda _, c=command: sp.Popen([sys.executable, __file__, c]))
        box.append(button)
    close = Gtk.Button(label="Cerrar")
    close.connect("clicked", lambda _: win.close())
    box.append(close)
    win.connect("close-request", lambda _: loop.quit())
    win.present()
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
        if cmd == "manage":
            return dialog("Algora · Mantenimiento\nCierra la ventana de práctica antes de hacer cambios.", [
                ("Versión y estado", "status"), ("Buscar actualizaciones", "check"),
                ("Actualizar ahora", "update"), ("Activar o desactivar actualización automática", "auto"),
                ("Crear copias de seguridad", "backup"), ("Volver a la versión anterior", "rollback"),
                ("Ver registros y copias", "logs"), ("Retirar accesos y lanzador", "uninstall")])
        msg = Desktop().action(cmd, sys.argv[2:])
        if msg:
            dialog(msg)
    except Exception as exc:
        msg = ("Algora está abierta o en mantenimiento. Vuelve a su ventana o espera al cierre."
               if isinstance(exc, BlockingIOError) else str(exc))
        print(msg, file=sys.stderr)
        dialog(msg)
        return 1


if __name__ == "__main__":
    sys.exit(main())
