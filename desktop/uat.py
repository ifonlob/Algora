"""Adaptador UAT 206. Ejecutar setup solo con consentimiento del usuario."""
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys

ROOT = Path.home() / ".local/share/algora-uat-206"
APPS = ROOT.parent / "applications"
ID = "chrome-127.0.0.1__-AlgoraUAT206"
DIGEST = "81b4772848895435cd951e050cb6460d5323e8c0f6a4ce3094dbb2a7b4846ac4"


def isolate():
    os.umask(0o077)
    if ROOT.is_symlink() or ROOT.stat().st_uid != os.getuid() or ROOT.stat().st_mode & 0o077:
        raise RuntimeError("Se necesita un directorio UAT propio 0700.")
    os.environ.update(HOME=str(ROOT), XDG_CONFIG_HOME=str(ROOT/"config"),
                      XDG_DATA_HOME=str(ROOT/"data"), XDG_CACHE_HOME=str(ROOT/"cache"),
                      XDG_STATE_HOME=str(ROOT/"state"), PATH="/usr/bin:/bin")


def entries():
    for name, title, action in [(ID, "Algora UAT", "open"),
                                ("algora-uat-maintenance", "Mantenimiento de Algora UAT", "manage")]:
        cmd = f'/usr/bin/python3 -I "{ROOT}/uat.py"'
        text = (f"[Desktop Entry]\nType=Application\nName={title}\nIcon={ROOT}/algora.svg\n"
                f"Exec={cmd} {action}\nTerminal=false\nCategories=Education;\n")
        if action == "open":
            text += (f"StartupWMClass={ID}\nActions=Manage;\n\n[Desktop Action Manage]\n"
                     f"Name=Mantenimiento de Algora UAT\nExec={cmd} manage\n")
        yield APPS / (name + ".desktop"), text


def main():
    setup = sys.argv[1] == "setup"
    isolate()
    sys.path.insert(0, str(Path(__file__).parent if setup else ROOT/"data/algora-desktop/launcher"))
    import algora

    class Trial(algora.Desktop):
        runtime_name = "algora-uat-206"

        def __init__(self, cancel=None):
            super().__init__(cancel)
            self.env.update(RETOLAB_API_PORT="29641", RETOLAB_WEB_PORT="29641",
                            RETOLAB_RUNNER_PORT="29642", RETOLAB_DB_PORT="59641",
                            RETOLAB_SANDBOX_JDK=str(ROOT/"jdk"), TMPDIR=str(self.tmp),
                            JAVA_TOOL_OPTIONS=f"-Djava.io.tmpdir={self.tmp}",
                            XDG_RUNTIME_DIR=os.environ["XDG_RUNTIME_DIR"],
                            RETOLAB_CLANGD_HOME=str(ROOT/"clangd_20.1.8"))
            self.options["browser"] = "google-chrome"

        def browser(self):
            return [arg.replace("=Algora", "=AlgoraUAT206")
                    .replace(";https://aceptaelreto.com:443;https://code.jquery.com:443", "")
                    for arg in super().browser()] + ["--disable-extensions"]

        def periodic(self):
            pass

        def action(self, cmd, args=()):
            algora.require(cmd in {"status", "logs", "open", "backup", "repair"}, "Canal UAT cerrado.")
            return super().action(cmd, args)

    algora.Desktop = Trial
    algora.MENU = tuple(item for item in algora.MENU if item[1] in {"status", "logs", "backup", "repair"})
    if setup:
        d = Trial()
        package = Path(sys.argv[2]).resolve()
        algora.require(hashlib.sha256(package.read_bytes()).hexdigest() == DIGEST, "Paquete UAT incorrecto")
        d.install([package, DIGEST])
        shutil.copyfile(__file__, ROOT/"uat.py")
        shutil.copyfile(algora.HERE/"algora.svg", ROOT/"algora.svg")
        APPS.mkdir(parents=True, exist_ok=True)
        for path, text in entries():
            if not os.path.lexists(path):
                with path.open("x") as stream:
                    stream.write(text)
            algora.require(not path.is_symlink() and path.read_text() == text, "Acceso ajeno")
            subprocess.run(["desktop-file-validate", path], check=True)
        return
    if sys.argv[1] == "retire":
        d = Trial()
        with d.lock():
            algora.require(not d.lease.exists() and not d.db_intent.exists(), "Cierre pendiente")
            for path, text in entries():
                if path.exists():
                    algora.require(not path.is_symlink() and path.read_text() == text, "Acceso modificado")
                    path.unlink()
        return
    if sys.argv[1] == "inspect":
        d = Trial()
        print(d.action("status"))
        if d.lease.exists():
            print(d.api("services")["judge"])
        return
    sys.exit(algora.main())


if __name__ == "__main__":
    main()
