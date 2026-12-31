"""Reproduce el filtro local de scripts/dev en una copia desechable del commit."""
import json
import os
from pathlib import Path
import secrets
import shutil
import signal
import subprocess as sp
import sys
import tarfile
import tempfile
import time
import urllib.error
import urllib.request

from algora import free


def probe(tmp, jdk):
    root = Path(__file__).resolve().parents[1]
    with sp.Popen(["git", "archive", "HEAD", "scripts/dev", "compose.yaml", "backend", "frontend", "runner"],
                  cwd=root, stdout=sp.PIPE) as archive:
        with tarfile.open(fileobj=archive.stdout, mode="r|") as files:
            files.extractall(tmp, filter="data")
        assert archive.wait() == 0
    shutil.copytree(root / "frontend/node_modules", tmp / "frontend/node_modules", symlinks=True)
    for folder in ("repository", "wrapper"):
        shutil.copytree(Path.home() / ".m2" / folder, tmp / ".m2" / folder)
    for port in (29871, 29872, 29873, 59871):
        free(port)
    env = dict(HOME=str(tmp), PATH=os.environ["PATH"], LANG="C.UTF-8", TMPDIR=str(tmp),
               XDG_RUNTIME_DIR=str(tmp), DBUS_SESSION_BUS_ADDRESS=os.environ["DBUS_SESSION_BUS_ADDRESS"],
               COMPOSE_PROJECT_NAME="algoraprobe" + secrets.token_hex(8),
               RETOLAB_WEB_PORT="29871", RETOLAB_API_PORT="29872", RETOLAB_RUNNER_PORT="29873",
               RETOLAB_DB_PORT="59871", RETOLAB_DB_PASSWORD=secrets.token_hex(32),
               RETOLAB_LOAD_SAMPLES="false", RETOLAB_SANDBOX_JDK=str(jdk),
               JAVA_TOOL_OPTIONS=f"-Duser.home={tmp} -Djava.io.tmpdir={tmp}",
               MAVEN_ARGS="-o", NODE_OPTIONS=f"--require={tmp}/observe.cjs")
    (tmp / "observe.cjs").write_text("""
require('node:diagnostics_channel').channel('http.client.request.start').subscribe(({request:r})=>{
  if (r.path.startsWith('/api/')) console.log('Vite → Spring',
    ...['host','origin','sec-fetch-site'].map(k=>r.getHeader(k) || '-'));
});
""")
    client = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    web, api = (f"http://127.0.0.1:{port}" for port in (29871, 29872))
    with (tmp / "dev.log").open("w") as log:
        dev = sp.Popen(["bash", "scripts/dev"], env=env, cwd=tmp, start_new_session=True,
                       stdout=log, stderr=sp.STDOUT)
        try:
            for _ in range(150):
                if dev.poll() is not None:
                    raise RuntimeError((tmp / "dev.log").read_text()[-900:])
                try:
                    client.open(web, timeout=2).close()
                    break
                except OSError:
                    time.sleep(1)
            else:
                raise TimeoutError("Vite")
            for base, headers, expected in (
                (api, {}, 200), (web, {"Sec-Fetch-Site": "same-origin"}, 200),
                (web, {"Origin": web, "Sec-Fetch-Site": "same-origin"}, 200),
                (api, {"Origin": web, "Sec-Fetch-Site": "same-site"}, 403),
                (web, {"Origin": web, "Sec-Fetch-Site": "same-site"}, 403),
                (web, {"Origin": "http://127.0.0.1:29999"}, 403),
                (api, {"Host": "127.0.0.1:29871"}, 403)):
                request = urllib.request.Request(base + "/api/v1/problems/595", headers=headers)
                try:
                    result = client.open(request, timeout=5)
                except urllib.error.HTTPError as error:
                    result = error
                with result:
                    body = result.read()
                    print(base, headers, result.status, "solo_local" if b"solo_local" in body else "")
                    assert result.status == expected and (expected == 200 or b"solo_local" in body)
        finally:
            if dev.poll() is None:
                os.killpg(dev.pid, signal.SIGTERM)
                dev.wait(timeout=45)
            sp.run(["docker", "compose", "down", "-v"], env=env, cwd=tmp, check=True)
            for line in (tmp / "dev.log").read_text().splitlines():
                if line.startswith("Vite →"):
                    print(line)


if __name__ == "__main__":
    os.umask(0o077)
    with tempfile.TemporaryDirectory() as home:
        probe(Path(home), Path(sys.argv[1]).resolve())
