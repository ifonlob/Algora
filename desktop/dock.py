"""Reinicio de un dock COSMIC anidado. Nunca usa el DISPLAY del usuario."""
import os
from pathlib import Path
import subprocess as sp
import sys
import tempfile
import time


def dock(home):
    import algora
    from PIL import ImageGrab
    assert Path(os.environ["HOME"]) == home and Path(os.environ["XAUTHORITY"]).is_relative_to(home)
    d = algora.Desktop()
    d.register()
    conf = home / ".config/cosmic"
    for component, field, content in (
            ("CosmicPanel", "entries", '["Dock"]'),
            ("CosmicPanel.Dock", "plugins_center", 'Some(["com.system76.CosmicAppList"])'),
            ("CosmicAppList", "favorites", '["algora"]')):
        out = conf / ("com.system76." + component) / "v1" / field
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(content)
    # Testigo en lugar de la aplicación para no iniciar bases ni usar puertos diarios.
    algora.write(d.bin / "algora.py", b'#!/bin/sh\necho "$1" >> "$HOME/activated"\n', 0o700)
    comp = sp.Popen(["cosmic-comp", "--no-xwayland"])
    try:
        for _ in range(60):
            sockets = [p for p in home.glob("wayland-*") if p.is_socket()]
            if sockets or comp.poll() is not None:
                break
            time.sleep(.2)
        assert sockets, "Sin compositor anidado"
        for cycle in range(2):
            panel = sp.Popen(["cosmic-panel"], env=dict(os.environ, WAYLAND_DISPLAY=sockets[0].name))
            try:
                time.sleep(5)
                assert panel.poll() is None
                image = ImageGrab.grab(xdisplay=os.environ["DISPLAY"])
                pixels = [(x, y) for y in range(image.height//2, image.height)
                          for x in range(image.width) if image.getpixel((x, y))[:3] == (97, 240, 193)]
                assert len(pixels) > 5, ("Falta el icono del favorito", image.size)
                x, y = (sum(p[i] for p in pixels)//len(pixels) for i in (0, 1))
                sp.run(["xdotool", "mousemove", str(x), str(y)], check=True)
                time.sleep(.5)
                sp.run(["xdotool", "click", "1"], check=True)
                time.sleep(1)
                assert (home / "activated").read_text().splitlines() == ["open"] * (cycle+1)
                print("Favorito activo, ciclo", cycle + 1)
            finally:
                panel.terminate()
                panel.wait(timeout=10)
    finally:
        comp.terminate()
        comp.wait(timeout=10)


if __name__ == "__main__":
    if len(sys.argv) == 1:
        with tempfile.TemporaryDirectory() as temp:
            env = dict(HOME=temp, XDG_RUNTIME_DIR=temp, TMPDIR=temp, PATH=os.environ["PATH"],
                       LD_LIBRARY_PATH=os.getenv("LD_LIBRARY_PATH", ""), LANG="C.UTF-8",
                       COSMIC_BACKEND="winit", LIBGL_ALWAYS_SOFTWARE="1", XDG_CURRENT_DESKTOP="COSMIC")
            sp.run(["dbus-run-session", "--", "xvfb-run", "-a", sys.executable, __file__, temp],
                   env=env, check=True, timeout=60)
    else:
        dock(Path(sys.argv[1]))
