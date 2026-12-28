"""Laboratorio local desechable. Sin acceso al juez ni activación de G1."""
import json
import os
from pathlib import Path
import secrets
import shutil
import socket
import subprocess as sp
import sys
import tempfile
import time
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
os.chdir(ROOT)
os.umask(0o077)
LAB = ROOT / ".retolab/g2"
LAB.mkdir(parents=True, exist_ok=True)
STATE = LAB / "state.json"
HISTORY = "0691dc0ccdd2506fcf786ec7b6712185e1a243fc"
HOST = "127.0.0.1"
ENV = {k: os.environ[k] for k in ("PATH", "HOME", "XDG_RUNTIME_DIR", "DBUS_SESSION_BUS_ADDRESS")
       if k in os.environ}
ENV["LANG"] = "C.UTF-8"


def output(*args):
    return sp.check_output(args, text=True, env=ENV).strip()


def run(*args, cwd=ROOT, env=ENV):
    sp.run(args, cwd=cwd, env=env, check=True)


def jdk():
    for base in (LAB / "java/usr/lib/jvm", Path("/usr/lib/jvm")):
        for p in base.glob("java-17-openjdk-*"):
            if (p / "bin/javac").is_file():
                return p
    with tempfile.TemporaryDirectory(dir=LAB) as tmp:
        tmp = Path(tmp)
        run("apt-get", "download", "openjdk-17-jdk-headless", "openjdk-17-jre-headless", cwd=tmp)
        for deb in tmp.glob("*.deb"):
            run("dpkg-deb", "-x", deb, tmp / "java")
        # Los enlaces absolutos de Debian no existen dentro de Bubblewrap.
        for link in (tmp / "java/usr/lib/jvm").rglob("*"):
            if link.is_symlink() and str(link.readlink()).startswith("/etc/java-17-openjdk/"):
                source = tmp / "java" / link.readlink().relative_to("/")
                if source.is_file():
                    link.unlink()
                    shutil.copyfile(source, link)
        (tmp / "java").rename(LAB / "java")
    return next((LAB / "java/usr/lib/jvm").glob("java-17-openjdk-*"))


def package():
    run("scripts/package-extension.sh", "--out", LAB / "extension")
    run("sha256sum", "-c", "SHA256SUMS", cwd=LAB / "extension")


def prepare():
    if STATE.exists():
        sys.exit("Detén primero el laboratorio.")
    if (ROOT / ".env").exists() or list((ROOT / "frontend").glob(".env*")):
        sys.exit("Usa un worktree limpio sin .env.")
    for tool in "java javac gcc g++ docker systemctl systemd-run bwrap node npm git tar".split():
        if not shutil.which(tool):
            sys.exit(f"Falta {tool}")
    print("JDK de soluciones:", jdk())
    run("./mvnw", "-B", "-ntp", "-DskipTests", "clean", "package", cwd=ROOT / "backend")
    run("npm", "ci", "--no-audit", "--no-fund", cwd=ROOT / "frontend")
    run("npm", "run", "build", cwd=ROOT / "frontend")
    run("frontend/node_modules/.bin/playwright", "install", "chromium")
    archive = LAB / "historico"
    archive.mkdir(exist_ok=True)
    if not (archive / "AGENTS.md").exists():
        run("git", "archive", "-o", LAB / "local.tar", HISTORY, "AGENTS.md", ".agents",
            ".opencode", "docs/agentes.md", "docs/skills.md", "skills-lock.json")
        run("tar", "-xf", LAB / "local.tar", "-C", archive)
        (LAB / "local.tar").unlink()
    package()


def port(*options):
    for n in options:
        with socket.socket() as sock:
            try:
                sock.bind((HOST, n))
                return sock.getsockname()[1]
            except OSError:
                print("Ocupado:", n)
    sys.exit("Ambos puertos MV3 ocupados; no se modificó ningún servicio.")


def fetch(url):
    with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(url, timeout=3) as r:
        return r.read()


def inspect(state):
    for role in ("web", "api", "runner"):
        if sp.call(["systemctl", "--user", "is-active", "--quiet", f"{state['name']}-{role}"]):
            raise RuntimeError(f"No está activo: {role}")
    api = f"http://{HOST}:{state['api']}/api/v1"
    web = f"http://{HOST}:{state['web']}"
    services = json.loads(fetch(api + "/services"))
    judge = services["judge"]
    profiles = sorted(services["runner"]["profiles"])
    if not judge["manual"] or judge["lookup"] or judge["assist"] or profiles != ["C", "CPP", "JAVA"]:
        raise RuntimeError("Capacidades inesperadas")
    fetch(web + "/api/v1/problems/116")
    print(web, api + "/services", profiles, judge)
    print("MV3:", {8741: "native", 18741: "portable"}.get(state["api"], "sin extensión (pruebas locales)"))


def local_docker():
    if os.environ.get("DOCKER_HOST") or os.environ.get("DOCKER_CONTEXT") or not output(
            "docker", "context", "inspect", "--format", "{{.Endpoints.docker.Host}}").startswith("unix://"):
        sys.exit("Se requiere Docker local.")


def stop(state_file=STATE):
    local_docker()
    state = json.loads(state_file.read_text())
    name = state["name"]
    if not name.startswith("algora-g2-") or len(name) != 34 or not name[10:].isalnum():
        sys.exit("Estado no reconocido")
    for role in ("web", "api", "runner"):
        unit = f"{name}-{role}.service"
        if output("systemctl", "--user", "show", "-p", "LoadState", "--value", unit) == "loaded":
            run("systemctl", "--user", "stop", unit)
    ids = output("docker", "ps", "-aq", "--no-trunc", "--filter", f"label=algora.g2={name}")
    if ids:
        run("docker", "rm", "-f", ids)
    state_file.unlink()


def start(database="g2", state_file=STATE):
    local_docker()
    if database not in ("g2", "editor_flow", "editor_resume"):
        raise ValueError("Base de ensayo desconocida")
    if (ROOT / ".env").exists() or list((ROOT / "frontend").glob(".env*")):
        sys.exit("Se requiere worktree sin .env.")
    jar, = (ROOT / "backend/target").glob("retolab-*.jar")
    java = jdk()
    name = "algora-g2-" + secrets.token_hex(12)
    # La vista de pruebas tiene su propia raíz, salida y puertos, separados del laboratorio activo.
    preview = [] if database == "g2" else [str(state_file.parent), "--config", str(ROOT / "frontend/vite.config.ts")]
    state = dict(name=name, api=port(8741, 18741) if not preview else port(0),
                 web=port(5173, 0) if not preview else port(0), runner=port(0))
    with state_file.open("x") as f:
        json.dump(state, f)
    try:
        password = secrets.token_hex(24)
        run("docker", "run", "-d", "--rm", "--label", f"algora.g2={name}", "--name", name,
            "--tmpfs", "/var/lib/postgresql/data", "-p", "127.0.0.1::5432",
            "-e", "POSTGRES_USER=g2", "-e", f"POSTGRES_DB={database}", "-e", "POSTGRES_PASSWORD", "postgres:17-alpine",
            env=ENV | {"POSTGRES_PASSWORD": password})
        db = output("docker", "port", name, "5432/tcp")
        if not db.startswith(HOST + ":") or not db.split(":")[1].isdigit():
            raise RuntimeError("Puerto de base no local")
        for _ in range(60):
            if sp.call(["docker", "exec", name, "pg_isready", "-h", HOST, "-U", "g2", "-d", database],
                       env=ENV, stdout=sp.DEVNULL) == 0:
                break
            time.sleep(.5)
        else:
            raise RuntimeError("PG17 no disponible")

        def launch(role, extra, *cmd):
            # Los secretos no se pasan por argv; el lanzador filtra el entorno.
            env = ENV | extra
            file = state_file.parent / (role + ".env")
            file.write_text("".join(f"{k}={v}\n" for k, v in extra.items()))
            run("systemd-run", "--user", "--collect", "--quiet", f"--unit={name}-{role}",
                "--setenv=PATH", f"--working-directory={ROOT / 'frontend' if role == 'web' else ROOT}",
                "-p", f"EnvironmentFile={file}",
                "python3", "-c", "import os,sys; os.execvpe(sys.argv[2],sys.argv[2:],"
                "{k:os.environ[k] for k in sys.argv[1].split(',')})", ",".join(env), *cmd)

        shared = dict(RETOLAB_RUNNER_TOKEN=secrets.token_hex(32), RETOLAB_RUNNER_PORT=str(state["runner"]))
        ports = dict(RETOLAB_API_PORT=str(state["api"]), RETOLAB_WEB_PORT=str(state["web"]))
        launch("runner", shared | dict(RETOLAB_SANDBOX_JDK=str(java)), "python3", "runner/server.py")
        launch("api", shared | ports | dict(RETOLAB_JDBC_URL=f"jdbc:postgresql://{db}/{database}",
               RETOLAB_DB_USER="g2", RETOLAB_DB_PASSWORD=password, RETOLAB_LOAD_SAMPLES="false",
               RETOLAB_AI_URL="http://127.0.0.1:1"), "java", "-jar", str(jar),
               "--retolab.judge.lookup-enabled=false", "--retolab.judge.bridge-enabled=false")
        launch("web", ports, str(Path(shutil.which("node")).resolve()), "node_modules/vite/bin/vite.js",
               "preview", *preview, "--host", HOST, "--port", ports["RETOLAB_WEB_PORT"], "--strictPort")
        for _ in range(60):
            time.sleep(1)
            try:
                inspect(state)
                return state
            except (OSError, RuntimeError):
                pass
        raise RuntimeError("Laboratorio incompleto; revisa journalctl --user -u " + name + "-*")
    except BaseException:
        stop(state_file)
        raise
    finally:
        for role in ("web", "api", "runner"):
            (state_file.parent / (role + ".env")).unlink(missing_ok=True)


if __name__ == "__main__":
    import fcntl
    lock = (LAB / "lock").open("a")
    fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    actions = {"prepare": prepare, "start": start, "stop": stop, "package": package,
               "status": lambda: inspect(json.loads(STATE.read_text()))}
    if len(sys.argv) != 2 or sys.argv[1] not in actions:
        sys.exit("python3 scripts/g2.py prepare|start|status|stop|package")
    actions[sys.argv[1]]()
