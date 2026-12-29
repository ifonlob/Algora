"""Repetir exclusivamente la transición sintética UAT 206 → 207."""
import hashlib
import io
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile
import tempfile
import zipfile

import uat

KIT = "f5f87aaa6e97d095025bb33a95d66f50c3f02f32f6bdee8d355efb56bc72d823"
RELEASE = "388e5cb2a13680766260426694cad18ce187cb278890bfd1941302426fc655bb"
VERSION = "1.2.0-desktop.207"


def check(ok, message):
    if not ok:
        raise RuntimeError(message)


def recover(d, folder, package):
    """Reconciliar el registro confirmado sin seleccionar una base previa."""
    import algora
    active = d.selected()
    check(active["digest"] in (uat.DIGEST, RELEASE), "Selector ajeno")
    if active["digest"] == RELEASE:
        check(active["version"] == VERSION, "Versión inesperada")
        try:
            d.select_release(active)
        except (RuntimeError, OSError, subprocess.CalledProcessError):
            d.unpack(package, VERSION, RELEASE, repair=True)
    d.select_release(active)
    d.commit_release(active)
    d.register()
    for path, text in uat.entries():
        if not os.path.lexists(path):
            with path.open("x") as stream:
                stream.write(text)
        check(not path.is_symlink() and path.read_text() == text, "Acceso modificado")
    for name in ("algora.py", "portable/activate.py", "algora.desktop", "algora.svg",
                 *(f"{size}.png" for size in algora.SIZES)):
        check((d.bin/name).read_bytes() == (folder/name).read_bytes(), name)


def upgrade(folder, package, repair=False):
    sys.path.insert(0, str(folder))
    import algora
    check(algora.HERE == folder, "Kit inesperado")
    algora.Desktop.runtime_name = "algora-uat-206"
    d = algora.Desktop()
    d.env.update(RETOLAB_API_PORT="29641", RETOLAB_WEB_PORT="29641",
                 RETOLAB_DB_PORT="59641", RETOLAB_RUNNER_PORT="29642",
                 RETOLAB_SANDBOX_JDK=str(uat.ROOT/"jdk"),
                 RETOLAB_CLANGD_HOME=str(uat.ROOT/"clangd_20.1.8"))
    with d.lock():
        old = d.selected()
        check(not d.lease.exists() and not d.db_intent.exists() and
              not os.path.lexists(d.profile/"SingletonLock"), "Cierra UAT primero")
        check(not (d.config/"automatic").exists(), "Canal inesperado")
        check((uat.ROOT/"uat.py").read_bytes() == Path(uat.__file__).read_bytes(), "Adaptador inesperado")
        if repair:
            recover(d, folder, package)
            print("Accesos recuperados sobre el selector confirmado")
            return
        check(old["digest"] == uat.DIGEST and old["db"] == "retolab", "Origen UAT inesperado")
        target = dict(version=VERSION, digest=RELEASE, db=old["db"])
        d.unpack(package, VERSION, RELEASE)
        d.select_release(old)
        backup = uat.ROOT/"pre-207"
        backup.mkdir(mode=0o700)
        shutil.copytree(d.config, backup/"config", symlinks=True)
        shutil.copytree(d.bin, backup/"launcher", symlinks=True)
        shutil.copy2(d.current, backup/"current.json")
        with d.database():
            before = d.contents(old["db"])
        try:
            d.register()
            d.activate(old, target)
            d.select_release(d.selected())
            with d.database():
                check(before == d.contents(old["db"]) == d.contents(d.db), "Cambio de tablas en UAT")
            for name in ("algora.py", "portable/activate.py", "algora.desktop", "algora.svg",
                         *(f"{size}.png" for size in algora.SIZES)):
                check((d.bin/name).read_bytes() == (folder/name).read_bytes(), name)
            d.validate(d.root)
        except BaseException:
            d.commit_release(old)
            # El kit es compatible con los dos núcleos. Si falla el registro,
            # --recover lo completa sin sustituir el volumen ni el perfil.
            raise
        print("UAT 207: tablas idénticas, lanzador del kit y manifiesto interno verificados")


if __name__ == "__main__":
    repair = sys.argv[1:2] == ["--recover"]
    bundle, package = [Path(p).resolve() for p in sys.argv[2 if repair else 1:]]
    check(hashlib.sha256(package.read_bytes()).hexdigest() == RELEASE, "Núcleo no acreditado")
    check((uat.ROOT/"config/algora-desktop/installation").is_file(), "Falta instalación previa")
    uat.isolate()
    with zipfile.ZipFile(bundle) as archive:
        kit = archive.read("desktop-kit.tgz")
    check(hashlib.sha256(kit).hexdigest() == KIT, "Kit no acreditado")
    with tempfile.TemporaryDirectory(dir=uat.ROOT) as tmp, tarfile.open(fileobj=io.BytesIO(kit)) as tar:
        tar.extractall(tmp, filter="data")
        upgrade(Path(tmp)/"algora-desktop", package, repair)
