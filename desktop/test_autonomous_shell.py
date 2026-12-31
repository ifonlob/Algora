"""Pruebas del shell autónomo Tauri 2 (independencia del navegador, ACL, CSP, navegación, descargas, Wayland y single-instance)."""
import http.server
import json
import os
from pathlib import Path
import re
import signal
import subprocess
import tempfile
import threading
import time
import unittest
from unittest.mock import patch

import algora as app

REPO_ROOT = Path(__file__).resolve().parent.parent
PROD_BIN = REPO_ROOT / "desktop/tauri/target/release/algora"
E2E_BIN = REPO_ROOT / "desktop/tauri/target-e2e/release/algora"


class AutonomousShellTest(unittest.TestCase):
    def setUp(self):
        self._orig_runtime_dir = os.environ.get("XDG_RUNTIME_DIR")
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.home = Path(self.temp.name)
        env = {
            "HOME": str(self.home),
            "XDG_DATA_HOME": str(self.home / "data"),
            "XDG_CONFIG_HOME": str(self.home / "config"),
            "XDG_STATE_HOME": str(self.home / "state"),
            "XDG_RUNTIME_DIR": str(self.home / "run"),
        }
        patcher = patch.dict(os.environ, env, clear=False)
        patcher.start()
        self.addCleanup(patcher.stop)
        (self.home / "run").mkdir(mode=0o700, exist_ok=True)
        self.d = app.Desktop()

    def test_window_command_works_with_zero_browsers_installed(self):
        fake_shell = self.home / "fake-algora"
        fake_shell.write_text("#!/bin/sh\nexit 0\n")
        fake_shell.chmod(0o700)
        self.d.url = "http://127.0.0.1:18741"
        with patch.object(self.d, "shell_binary", return_value=fake_shell), \
             patch("algora.shutil.which", return_value=None):
            cmd, extra = self.d.window_command()
            self.assertEqual(cmd, [str(fake_shell)])
            self.assertEqual(extra["ALGORA_DESKTOP_URL"], "http://127.0.0.1:18741")
            self.assertNotIn("ALGORA_EXTERNAL_BROWSER", extra)

    def test_safe_child_env_strips_sensitive_overrides(self):
        dirty = {
            "ALGORA_EXTERNAL_LOG": "/tmp/evil.log",
            "ALGORA_EXTERNAL_BROWSER": "/tmp/evil/brave-browser",
            "ALGORA_DESKTOP_URL": "https://example.invalid",
            "ALGORA_DOWNLOAD_DIR": "/tmp/evil-dl",
        }
        with patch.dict(os.environ, dirty, clear=False):
            clean = self.d._safe_child_env({"ALGORA_DESKTOP_URL": "http://127.0.0.1:18741"})
        self.assertEqual(clean["ALGORA_DESKTOP_URL"], "http://127.0.0.1:18741")
        self.assertNotIn("ALGORA_EXTERNAL_LOG", clean)
        self.assertNotIn("ALGORA_EXTERNAL_BROWSER", clean)
        self.assertNotIn("ALGORA_DOWNLOAD_DIR", clean)

    def test_shell_binary_fails_closed_on_symlink_hardlink_and_world_writable(self):
        real = self.home / "real-algora"
        real.write_text("#!/bin/sh\nexit 0\n")
        real.chmod(0o700)
        installed = self.d.bin / "algora"
        self.d.bin.mkdir(parents=True, exist_ok=True)
        with patch.object(app, "HERE", self.home / "empty-here"):
            installed.symlink_to(real)
            with self.assertRaisesRegex(RuntimeError, "inseguro"):
                self.d.shell_binary()
            installed.unlink()

            os.link(real, installed)
            with self.assertRaisesRegex(RuntimeError, "inseguro"):
                self.d.shell_binary()
            installed.unlink()

            app.write(installed, b"#!/bin/sh\nexit 0\n", 0o700)
            os.chmod(installed, 0o777)
            with self.assertRaisesRegex(RuntimeError, "inseguro"):
                self.d.shell_binary()

    def test_register_upgrade_rollback_and_uninstall_lifecycle(self):
        apps = self.d.data / "applications"
        fake_shell = self.home / "source-algora"
        fake_shell.write_bytes(b"#!/bin/sh\nexit 0\n")
        fake_shell.chmod(0o700)

        # 1. Instalación inicial en modo navegador
        with patch.object(self.d, "shell_binary", return_value=None):
            self.d.register()
        self.assertIn("brave-127.0.0.1__-Algora.desktop", [p.name for p in apps.glob("*.desktop")])
        self.assertFalse((self.d.bin / "algora").exists())

        # 2. Actualización a modo autónomo: copia binario y limpia .desktop antiguos
        with patch.object(self.d, "shell_binary", return_value=fake_shell):
            self.d.register()
        self.assertEqual(sorted(p.name for p in apps.glob("*.desktop")),
                         ["algora-maintenance.desktop", "algora.desktop"])
        self.assertTrue((self.d.bin / "algora").is_file())

        # 3. Rollback a modo navegador
        with patch.object(self.d, "shell_binary", return_value=None):
            self.d.register()
        self.assertIn("brave-127.0.0.1__-Algora.desktop", [p.name for p in apps.glob("*.desktop")])

        # 4. Archivo ajeno con mismo nombre impide sobrescribir/borrar (fail-closed)
        foreign = apps / "foreign.desktop"
        foreign.write_text("ajeno")

        # 5. Desinstalación limpia binario y entradas propias sin tocar archivos ajenos
        with patch.object(self.d, "shell_binary", return_value=self.d.bin / "algora"):
            self.d.register(remove=True)
        self.assertFalse((self.d.bin / "algora").exists())
        self.assertFalse((apps / "algora.desktop").exists())
        self.assertFalse((apps / "brave-127.0.0.1__-Algora.desktop").exists())
        self.assertEqual(foreign.read_text(), "ajeno")

    def test_production_binary_strips_probe_env_and_fails_closed(self):
        if not PROD_BIN.is_file():
            self.skipTest("Requiere binario release de producción Tauri 2")
        strings_out = subprocess.check_output(["strings", str(PROD_BIN)], text=True, errors="replace")
        self.assertNotIn("ALGORA_EXTERNAL_LOG", strings_out)
        self.assertNotIn("ALGORA_DOWNLOAD_DIR", strings_out)
        res = subprocess.run(
            [str(PROD_BIN)],
            env=dict(os.environ, ALGORA_DESKTOP_URL="https://example.invalid"),
            stdout=subprocess.DEVNULL,
            stderr=subprocess.PIPE,
            timeout=10,
        )
        self.assertNotEqual(res.returncode, 0)

    def test_selected_external_browser_respects_config_and_fails_closed(self):
        cfg = self.d.config / "desktop-browser.json"
        # 1. Ruta confiable válida y archivo 0600 -> se devuelve tal cual.
        app.write(cfg, json.dumps({"browserId": "brave", "executable": "/usr/bin/brave-browser"}).encode(), 0o600)
        fake_stat = os.stat_result((0o100755, 0, 0, 1, 0, 0, 10, 0, 0, 0))
        with patch.object(Path, "resolve", return_value=Path("/usr/bin/brave-browser")), \
             patch.object(Path, "stat", return_value=fake_stat), \
             patch("algora.os.access", return_value=True):
            self.assertEqual(self.d._selected_external_browser(), "/usr/bin/brave-browser")

        # 2. browserId establecido pero executable ausente -> None (no sustituye silenciosamente).
        app.write(cfg, json.dumps({"browserId": "firefox", "executable": None}).encode(), 0o600)
        with patch("algora.shutil.which", return_value="/usr/bin/brave-browser"):
            self.assertIsNone(self.d._selected_external_browser())

        # 3. Prefijo no confiable o traversal -> None sin sustituir silenciosamente.
        app.write(cfg, json.dumps({"browserId": "brave", "executable": "/tmp/evil/brave-browser"}).encode(), 0o600)
        with patch("algora.shutil.which", return_value="/usr/bin/google-chrome"):
            self.assertIsNone(self.d._selected_external_browser())

        # 4. Symlink (vivo o roto) -> fail-closed a None incluso si shutil.which encuentra otro navegador.
        outside = self.home / "outside.json"
        outside.write_text(json.dumps({"browserId": "brave", "executable": "/usr/bin/brave-browser"}))
        cfg.unlink()
        cfg.symlink_to(outside)
        with patch("algora.shutil.which", return_value="/usr/bin/brave-browser"):
            self.assertIsNone(self.d._selected_external_browser())
        outside.unlink()
        with patch("algora.shutil.which", return_value="/usr/bin/brave-browser"):
            self.assertIsNone(self.d._selected_external_browser())

        # 5. JSON corrupto -> fail-closed a None incluso si shutil.which encuentra otro navegador.
        cfg.unlink()
        app.write(cfg, b"{bad-json", 0o600)
        with patch("algora.shutil.which", return_value="/usr/bin/brave-browser"):
            self.assertIsNone(self.d._selected_external_browser())

    def test_bridge_action_honest_in_autonomous_mode(self):
        fake_shell = self.home / "fake-algora"
        fake_shell.write_text("#!/bin/sh\nexit 0\n")
        fake_shell.chmod(0o700)
        with patch.object(self.d, "shell_binary", return_value=fake_shell):
            with self.assertRaisesRegex(RuntimeError, "navegador externo"):
                self.d.action("bridge")

    def test_second_open_focuses_active_window_and_ignores_maintenance_without_window(self):
        fake_shell = self.home / "fake-algora"
        fake_shell.write_text("#!/bin/sh\nexit 0\n")
        fake_shell.chmod(0o700)
        # 1. Bloqueo activo sin window.pid (p. ej. backup/mantenimiento): propaga BlockingIOError sin AttributeError.
        with patch.object(self.d, "lock", side_effect=BlockingIOError("busy")), \
             patch.object(self.d, "shell_binary", return_value=fake_shell), \
             patch("algora.sp.run") as run:
            with self.assertRaises(BlockingIOError):
                self.d.action("open")
            run.assert_not_called()

        # 2. Bloqueo activo con window.pid vivo y backend sano: delega foco y devuelve "".
        app.write(self.d.state / "window.pid", str(os.getpid()).encode())
        with patch.object(self.d, "lock", side_effect=BlockingIOError("busy")), \
             patch.object(self.d, "shell_binary", return_value=fake_shell), \
             patch.object(self.d, "healthy", return_value=True), \
             patch("algora.sp.run") as run:
            run.return_value.returncode = 0
            self.assertEqual(self.d.action("open"), "")
            run.assert_called_once()
            self.assertEqual(run.call_args.args[0], [str(fake_shell)])
            self.assertEqual(run.call_args.kwargs["env"]["ALGORA_DESKTOP_URL"], "http://127.0.0.1:18741")

        # 3. Bloqueo activo con window.pid vivo pero healthy() falla con OSError: propaga BlockingIOError.
        with patch.object(self.d, "lock", side_effect=BlockingIOError("busy")), \
             patch.object(self.d, "shell_binary", return_value=fake_shell), \
             patch.object(self.d, "healthy", side_effect=OSError("down")), \
             patch("algora.sp.run") as run:
            with self.assertRaises(BlockingIOError):
                self.d.action("open")
            run.assert_not_called()

    def test_register_updates_installed_shell_binary_v1_to_v2(self):
        fake_here = self.home / "kit"
        fake_here.mkdir()
        for name in ("algora.desktop", "algora.svg", *(f"{n}.png" for n in app.SIZES)):
            (fake_here / name).write_bytes((app.HERE / name).read_bytes())
        (fake_here / "algora.py").write_bytes((app.HERE / "algora.py").read_bytes())
        src_bin = fake_here / "algora"
        src_bin.write_bytes(b"v1")
        src_bin.chmod(0o700)
        with patch.object(app, "HERE", fake_here):
            self.d.register()
            self.assertEqual((self.d.bin / "algora").read_bytes(), b"v1")
            src_bin.write_bytes(b"v2")
            src_bin.chmod(0o700)
            self.d.register()
            installed = self.d.bin / "algora"
            self.assertEqual(installed.read_bytes(), b"v2")
            self.assertEqual(installed.stat().st_mode & 0o777, 0o700)

    @unittest.skipUnless(E2E_BIN.is_file() and os.getenv("WAYLAND_DISPLAY"),
                         "Requiere binario release e2e-probe Tauri 2 y sesión Wayland real")
    def test_real_tauri2_wayland_security_acl_download_and_single_instance(self):
        probe_html = b"""<!doctype html>
<html><head><title>Algora Test</title></head><body>
<h1>Algora</h1>
<iframe src="/redirect-frame" style="width:1px;height:1px;border:0"></iframe>
<script>
window.addEventListener('load', () => {
  setTimeout(async () => {
    const bridge = window.__ALGORA_DESKTOP__;
    const runtime = bridge ? await bridge.getRuntime() : null;
    let pathAclBlocked = false;
    let resourcesAclBlocked = false;
    try { await window.__TAURI_INTERNALS__.invoke('plugin:path|resolve_directory', { directory: 1 }); } catch { pathAclBlocked = true; }
    try { await window.__TAURI_INTERNALS__.invoke('plugin:resources|close', { rid: 1 }); } catch { resourcesAclBlocked = true; }
    let validDelegated = false;
    try { await bridge.openExternal('https://aceptaelreto.com/problem/statement.php?id=116'); validDelegated = true; } catch {}
    for (const bad of [
      'javascript:alert(1)',
      'file:///etc/passwd',
      'https://localhost./admin',
      'https://example.invalid/'
    ]) {
      try { await bridge.openExternal(bad); } catch {}
    }
    const a = document.createElement('a');
    a.href = 'https://example.invalid/blocked';
    document.body.appendChild(a);
    a.click();
    a.remove();

    const r = document.createElement('a');
    r.href = '/redirect-judge';
    document.body.appendChild(r);
    r.click();
    r.remove();

    const blob = new Blob(['class Main {}'], { type: 'text/plain' });
    const dl = document.createElement('a');
    dl.href = URL.createObjectURL(blob);
    dl.download = '../../Main.java';
    document.body.appendChild(dl);
    dl.click();
    dl.remove();

    setTimeout(() => {
      fetch('/__done', {
        method: 'POST',
        body: JSON.stringify({ hasBridge: !!bridge, runtime, pathAclBlocked, resourcesAclBlocked, validDelegated })
      }).catch(() => {});
    }, 600);
  }, 400);
});
</script></body></html>"""

        done_payload = []

        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_GET(self):
                if self.path == "/redirect-judge":
                    self.send_response(302)
                    self.send_header("Location", "https://aceptaelreto.com/redirect")
                    self.end_headers()
                    return
                if self.path == "/redirect-frame":
                    self.send_response(302)
                    self.send_header("Location", "https://aceptaelreto.com/frame")
                    self.end_headers()
                    return
                self.send_response(200)
                self.send_header("Content-Type", "text/html; charset=utf-8")
                self.send_header(
                    "Content-Security-Policy",
                    "default-src 'self'; script-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; "
                    "connect-src 'self'; frame-src 'self'; object-src 'none'; base-uri 'self'",
                )
                self.send_header("Content-Length", str(len(probe_html)))
                self.end_headers()
                self.wfile.write(probe_html)

            def do_POST(self):
                n = int(self.headers.get("Content-Length", "0"))
                done_payload.append(self.rfile.read(n).decode("utf-8", errors="replace"))
                self.send_response(200)
                self.end_headers()

        srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        port = srv.server_address[1]
        thread = threading.Thread(target=srv.serve_forever, daemon=True)
        thread.start()
        ext_log = self.home / "external.jsonl"
        dl_dir = self.home / "downloads"
        wl_log = self.home / "wayland.log"
        env = dict(
            os.environ,
            HOME=str(self.home),
            XDG_CONFIG_HOME=str(self.home / "config"),
            XDG_DATA_HOME=str(self.home / "data"),
            XDG_CACHE_HOME=str(self.home / "cache"),
            ALGORA_DESKTOP_URL=f"http://127.0.0.1:{port}",
            ALGORA_EXTERNAL_LOG=str(ext_log),
            ALGORA_DOWNLOAD_DIR=str(dl_dir),
            WAYLAND_DEBUG="client",
        )
        if self._orig_runtime_dir:
            env["XDG_RUNTIME_DIR"] = self._orig_runtime_dir
        else:
            env.pop("XDG_RUNTIME_DIR", None)

        proc = None
        try:
            with wl_log.open("wb") as wf:
                proc = subprocess.Popen(
                    [str(E2E_BIN)],
                    env=env,
                    stdout=subprocess.DEVNULL,
                    stderr=wf,
                    start_new_session=True,
                )
                deadline = time.monotonic() + 15.0
                while not done_payload and time.monotonic() < deadline:
                    time.sleep(0.1)
                time.sleep(0.8)

                second = subprocess.run(
                    [str(E2E_BIN)],
                    env=dict(env, WAYLAND_DEBUG=""),
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                    timeout=10,
                )
                self.assertEqual(second.returncode, 0)
                time.sleep(0.4)

                os.killpg(proc.pid, signal.SIGTERM)
                proc.wait(timeout=10)
                time.sleep(0.5)
                self.assertIsNotNone(proc.poll())
        finally:
            if proc and proc.poll() is None:
                os.killpg(proc.pid, signal.SIGKILL)
                proc.wait(timeout=5)
            srv.shutdown()
            srv.server_close()

        self.assertTrue(done_payload, "La página de sonda no completó la ejecución")
        info = json.loads(done_payload[0])
        self.assertTrue(info["hasBridge"])
        self.assertEqual(info["runtime"]["appId"], "algora")
        self.assertEqual(info["runtime"]["engine"], "tauri2")
        self.assertEqual(info["runtime"]["version"], "1.2.0")
        self.assertTrue(info["pathAclBlocked"], "plugin:path no fue bloqueado por ACL")
        self.assertTrue(info["resourcesAclBlocked"], "plugin:resources no fue bloqueado por ACL")
        self.assertTrue(info["validDelegated"])

        wl_text = wl_log.read_text(encoding="utf-8", errors="replace")
        app_ids = sorted(set(re.findall(r'set_app_id\("([^"]+)"\)', wl_text)))
        self.assertIn("algora", app_ids, f"app_id Wayland inesperado: {app_ids}")

        events = [json.loads(line) for line in ext_log.read_text(encoding="utf-8").splitlines() if line.strip()]
        delegated = [e["detail"] for e in events if e["event"] == "external_open_delegated"]
        rejected = [e["detail"] for e in events if e["event"] == "external_rejected"]
        blocked = [e["detail"] for e in events if e["event"] == "nav_blocked"]
        single = [e for e in events if e["event"] == "single_instance_focused"]

        self.assertEqual(delegated, ["https://aceptaelreto.com/problem/statement.php?id=116"])
        self.assertIn("https://example.invalid/blocked", blocked)
        self.assertNotIn("https://example.invalid/blocked", delegated)
        self.assertNotIn("https://aceptaelreto.com/redirect", delegated)
        self.assertNotIn("https://aceptaelreto.com/frame", delegated)
        self.assertIn("javascript:alert(1)", rejected)
        self.assertIn("file:///etc/passwd", rejected)
        self.assertIn("https://localhost./admin", rejected)
        self.assertIn("https://example.invalid/", rejected)
        self.assertTrue(single, "La segunda instancia no notificó a la instancia activa")

        # Descarga blob: saneada y sin path traversal
        dl_files = sorted(p.name for p in dl_dir.glob("*")) if dl_dir.exists() else []
        self.assertTrue(any(name == "Main.java" for name in dl_files), f"Descarga blob no encontrada: {dl_files}")
        self.assertEqual((dl_dir / "Main.java").read_text(encoding="utf-8"), "class Main {}")


if __name__ == "__main__":
    unittest.main()
