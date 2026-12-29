"""Arranque real en Wayland. Cierra únicamente la ventana del perfil temporal."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
from unittest.mock import patch

import algora


def smoke(package, jdk):
    d = algora.Desktop()
    d.install([package, hashlib.sha256(package.read_bytes()).hexdigest()])
    d.env.update(RETOLAB_API_PORT="29761", RETOLAB_WEB_PORT="29761",
                 RETOLAB_RUNNER_PORT="29762", RETOLAB_DB_PORT="59461", RETOLAB_SANDBOX_JDK=str(jdk))
    d.select_release(json.loads(d.current.read_text()))
    d.options["browser"] = "google-chrome"
    original = subprocess.Popen

    def observe(command, **kwargs):
        if not any(str(arg).startswith("--app=") for arg in command):
            return original(command, **kwargs)
        assert "--app=" + d.url in command and "--user-data-dir=" + str(d.profile) in command
        kwargs["env"]["WAYLAND_DEBUG"] = "client"
        proc = original(command, **kwargs)
        try:
            for _ in range(80):
                if b'set_app_id("chrome-127.0.0.1__-Algora")' in d.log.read_bytes():
                    break
                time.sleep(.25)
            else:
                print([line[-200:] for line in d.log.read_text(errors="replace").splitlines()
                       if "set_app_id" in line or "ERROR:" in line][:10])
                raise AssertionError("Falta app_id")
            try:
                with d.lock():
                    raise AssertionError("Sesión duplicada")
            except BlockingIOError:
                pass
            assert d.healthy()
            assert d.sql(d.db, "select count(*) from import_job") == "0"
            assert not (d.state / "last-check").exists()
            time.sleep(3)
            print("Ventana Algora, bloqueo y runner verificados")
        finally:
            proc.terminate()
        return proc

    try:
        with patch("subprocess.Popen", side_effect=observe):
            d.action("open")
    finally:
        d.compose("down", "-v")


if __name__ == "__main__":
    os.umask(0o077)
    with tempfile.TemporaryDirectory() as home:
        env = dict(HOME=home, XDG_DATA_HOME=home + "/data", XDG_CONFIG_HOME=home + "/config",
                   XDG_CACHE_HOME=home + "/cache", XDG_STATE_HOME=home + "/state",
                   XDG_RUNTIME_DIR=home + "/runtime", PATH="/usr/bin:/bin",
                   DBUS_SESSION_BUS_ADDRESS=os.environ["DBUS_SESSION_BUS_ADDRESS"],
                   WAYLAND_DISPLAY=str(Path(os.environ["XDG_RUNTIME_DIR"]) / os.environ["WAYLAND_DISPLAY"]))
        with patch.dict(os.environ, env, clear=True):
            smoke(Path(sys.argv[1]), Path(sys.argv[2]).resolve())
