"""GTK + Orca: teclas sintéticas exclusivamente dentro de Xvfb privado."""
import os
from pathlib import Path
import subprocess as sp
import sys
import tempfile
import time


def audit(home):
    import gi
    gi.require_version("Gtk", "4.0")
    from gi.repository import GLib, Gtk
    import algora
    assert Path(os.environ["HOME"]) == home and os.environ["DISPLAY"].startswith(":")
    assert Path(os.environ["XAUTHORITY"]).is_relative_to(home)
    registry = sp.Popen(["/usr/libexec/at-spi2-registryd"], stdout=sp.DEVNULL)
    time.sleep(.6)
    log = home / "orca.log"
    reader = sp.Popen(["orca", "--debug-file", log], stdout=sp.DEVNULL, stderr=sp.DEVNULL)
    errors = []
    seen = []

    def steps(win):
        scroll = win.get_child()
        box = scroll.get_child().get_child()
        children = list(box)
        assert len(children) == len(algora.MENU) + 2
        win.set_default_size(320, 256)
        Gtk.Settings.get_default().set_property("gtk-xft-dpi", 192 * 1024)
        yield
        wid = sp.check_output(["xdotool", "search", "--onlyvisible", "--name", "Algora"], text=True).splitlines()[-1]
        sp.run(["xdotool", "windowfocus", wid], check=True)
        yield
        assert win.get_width() <= 320 and win.get_height() <= 256, (win.get_width(), win.get_height())

        def key(name):
            sp.run(["xdotool", "key", "--clearmodifiers", name], check=True)

        for index, button in enumerate(children[1:], 1):
            key("Tab")
            yield
            assert win.get_focus() == button, (index, win.get_focus())
            label = button.get_child()
            seen.append(label.get_text())
            assert button.get_width() >= 24 and button.get_height() >= 24
            assert not label.get_layout().is_ellipsized()
            assert label.get_layout().get_pixel_size()[0] <= label.get_width()+1
            ok, rect = button.compute_bounds(scroll)
            assert ok and rect.get_x() >= 0 and rect.get_x() + rect.get_width() <= scroll.get_width()
            assert rect.get_y() >= -1 and rect.get_y() + rect.get_height() <= scroll.get_height() + 1, rect.get_y()
        key("shift+Tab")
        yield
        assert win.get_focus() == children[-2]
        key("space")
        yield
        assert "confirmar" in children[0].get_text()
        key("Escape")
        yield
        assert "cancelada" in children[0].get_text()
        key("Tab")
        yield
        key("Return")
        yield
        yield
        assert "Error." in children[0].get_text()
        key("F6")
        yield
        assert win.get_focus() == children[0]
        key("Escape")

    sequence = None

    def tick():
        nonlocal sequence
        win = Gtk.Window.list_toplevels()[0]
        try:
            if sequence is None:
                sequence = steps(win)
            next(sequence)
            return True
        except StopIteration:
            return False
        except Exception as exc:
            errors.append(exc)
            win.close()
            return False

    try:
        time.sleep(2)
        assert reader.poll() is None, "Orca no disponible o ya en uso"
        GLib.timeout_add(450, tick)
        algora.dialog("Mantenimiento. F6 vuelve al mensaje de estado.", algora.MENU)
    finally:
        reader.terminate()
        try:
            reader.wait(timeout=10)
        except sp.TimeoutExpired:
            reader.kill()
            reader.wait()
        registry.terminate()
        registry.wait(timeout=10)
    speech = [s for s in log.read_text(errors="replace").splitlines() if "SPEECH OUTPUT:" in s]
    print("Foco:", seen)
    print("Orca:", [s.split("SPEECH OUTPUT:")[-1].split("'")[1][:60] for s in speech if "'" in s][-35:])
    if errors:
        raise errors[0]
    for label in seen + ["cancelada", "Error."]:
        assert any(label in s for s in speech), label


if __name__ == "__main__":
    if len(sys.argv) == 1:
        with tempfile.TemporaryDirectory() as temp:
            env = dict(HOME=temp, XDG_RUNTIME_DIR=temp, TMPDIR=temp, PATH=os.environ["PATH"],
                       LD_LIBRARY_PATH=os.getenv("LD_LIBRARY_PATH", ""), GTK_A11Y="atspi",
                       GDK_BACKEND="x11", GSK_RENDERER="cairo", GSETTINGS_BACKEND="memory",
                       LANG="C.UTF-8", XDG_SESSION_TYPE="x11", SPEECHD_ADDRESS="unix_socket:" + temp + "/silent")
            sp.run(["dbus-run-session", "--", "xvfb-run", "-a", sys.executable, __file__, temp],
                   env=env, check=True, timeout=50)
    else:
        audit(Path(sys.argv[1]))
