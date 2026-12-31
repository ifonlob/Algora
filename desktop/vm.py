"""Aceptación de los bytes de entrega en el invitado desechable de Actions."""
import hashlib
import os
from pathlib import Path
import subprocess as sp
import sys
import tempfile
import time
from unittest.mock import patch


def main():
    if not __debug__ or Path.cwd() != Path("/lab") or Path.home() != Path("/home/trial"):
        sys.exit("Se necesita el invitado de certificación")
    os.umask(0o077)
    kit = Path("/lab/algora-desktop")
    sys.path[:0] = [str(kit), "/lab/desktop"]
    import algora
    import integration
    import gi
    gi.require_version("Gtk", "4.0")
    from gi.repository import Gtk
    assert Gtk.init_check()
    package, = Path("/lab/entrega").glob("algora-*.tar.gz")
    digest = hashlib.sha256(package.read_bytes()).hexdigest()
    version = package.name[7:-7]
    print("Desktop KVM", version, digest, hashlib.sha256(Path("entrega/desktop-kit.tgz").read_bytes()).hexdigest(),
          flush=True)
    with tempfile.TemporaryDirectory() as home, patch.dict(os.environ, {
            "HOME": home, "XDG_DATA_HOME": home+"/data", "XDG_CONFIG_HOME": home+"/config",
            "XDG_STATE_HOME": home+"/state", "XDG_CACHE_HOME": home+"/cache"}):
        d = algora.Desktop()
        assert not d.current.exists() and algora.HERE == kit
        algora.write(d.config/"settings.json", b'{"browser":"chromium","jdk":"/lab/jdk"}')
        d = algora.Desktop()
        # Entrada de laboratorio local. No se suplantan ni la firma ni la CI del tag.
        d.unpack(package, version, digest)
        d.commit_release(dict(version=version, db="retolab", digest=digest))
        d.install([])
        d.select_release(d.selected())
        assert (kit/"algora.py").read_bytes() == (d.bin/"algora.py").read_bytes()
        for path in (d.config, d.state, d.profile, d.base, d.config/"installation"):
            assert path.stat().st_uid == os.getuid() and not path.stat().st_mode & 0o077
        with patch("algora.shutil.which", return_value=None):
            try:
                d.launch()
            except RuntimeError as err:
                assert "dependencia" in str(err)
            else:
                raise AssertionError("No detectó dependencia ausente")
        try:
            real = sp.Popen
            opened = []

            def window(cmd, **kwargs):
                proc = real(cmd, **kwargs)
                if "--app="+d.url in cmd:
                    opened.append(proc.pid)
                    try:
                        time.sleep(5)
                        assert proc.poll() is None and d.healthy()
                        status = d.api("services")["judge"]
                        assert not any(status[k] for k in ("lookup", "receipt", "assist", "autoSubmit",
                                                          "verdictObserve", "backgroundTab"))
                    finally:
                        proc.terminate()
                        proc.wait(timeout=20)
                return proc

            with patch("algora.sp.Popen", side_effect=window):
                d.action("open")
            assert len(opened) == 1 and not d.lease.exists() and not d.db_intent.exists()
            for port in (18741, 28742, 58435):
                algora.free(port)
            # La matriz V19 necesita un volumen vacío, sin el esquema del arranque limpio.
            d.compose("down", "-v")
            try:
                with d.database():
                    raise AssertionError("El clúster sustituido se aceptó")
            except RuntimeError as err:
                assert "Clúster PostgreSQL distinto" in str(err)
            # Solo el invitado desechable ha destruido su volumen y lo reinicializa.
            algora.write(d.cluster, b"new")
            integration.verify(d, package, Path("/lab/old.tar.gz"), installed=True)
            d.action("uninstall")
            assert not list((d.data/"applications").glob("*.desktop"))
            assert not (d.bin/"algora.py").exists() and d.committed.exists()
            print("Desktop KVM: cierre, recuperación, persistencia y retirada correctos", flush=True)
        except BaseException:
            if d.log.exists():
                print(d.log.read_text(errors="replace")[-1400:])
            raise


if __name__ == "__main__":
    main()
