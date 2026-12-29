"""Comprobar el app_id real de cada navegador, siempre con perfiles temporales."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
from http.server import BaseHTTPRequestHandler, HTTPServer

from algora import APP_IDS


class Blank(BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(200)
        self.send_header("Content-Type", "text/html")
        self.end_headers()
        self.wfile.write(b"<title>Algora</title>")

    def log_message(self, *args):
        pass


def check(exe, url):
    with tempfile.TemporaryDirectory() as home:
        env = dict(os.environ, HOME=home, TMPDIR=home, XDG_CONFIG_HOME=home, XDG_CACHE_HOME=home,
                   XDG_DATA_HOME=home, XDG_STATE_HOME=home, WAYLAND_DEBUG="client")
        command = [exe, "--user-data-dir=" + home + "/profile", "--no-first-run",
                   "--disable-background-networking", "--no-default-browser-check",
                   "--ozone-platform=wayland", "--class=algora", "--name=algora",
                   "--profile-directory=Algora", "--app=" + url]
        with tempfile.TemporaryFile(dir=home) as log:
            proc = subprocess.Popen(command, env=env, stderr=log, stdout=subprocess.DEVNULL)
            try:
                proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                proc.terminate()
                proc.wait(timeout=15)
            log.seek(0)
            output = log.read()
        ids = [name for name in APP_IDS if f'set_app_id("{name}")'.encode() in output]
        assert ids, Path(exe).name
        print(Path(exe).name, ids)


if __name__ == "__main__":
    with HTTPServer(("127.0.0.1", 0), Blank) as server:
        threading.Thread(target=server.serve_forever, daemon=True).start()
        for browser in sys.argv[1:] or ["google-chrome", "brave-browser", "chromium"]:
            check(browser, f"http://127.0.0.1:{server.server_port}")
        server.shutdown()
