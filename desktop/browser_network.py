"""Comprobar el filtrado del navegador en una red privada sin salida."""
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess as sp
import sys
import tempfile

import algora


def main():
    if len(sys.argv) == 1:
        os.execvp("unshare", ["unshare", "--user", "--map-current-user", "--net", "--keep-caps",
                               sys.executable, __file__, os.readlink("/proc/self/ns/net")])
    if (os.readlink("/proc/self/ns/net") == sys.argv[1] or socket.if_nameindex() != [(1, "lo")]
            or os.getuid() == 0):
        sys.exit("Se necesita un namespace aislado con solo loopback.")
    sp.run(["ip", "link", "set", "lo", "up"], check=True)
    playwright = algora.HERE.parent / "frontend/node_modules/playwright"
    chromium = sp.check_output(["node", "-p", f"require({json.dumps(str(playwright))}).chromium.executablePath()"],
                               text=True).strip()
    with tempfile.TemporaryDirectory() as home:
        env = dict(PATH=os.environ["PATH"], HOME=home, TMPDIR=home, XDG_RUNTIME_DIR=home,
                   LANG="C.UTF-8", PW=str(playwright))
        os.environ.clear()
        os.environ.update(env)
        d = algora.Desktop()
        assert d.bridge_args() == []
        d.url = "http://127.0.0.1:18741"
        flags = [arg for arg in d.browser() if arg.startswith(("--proxy-", "--disable-quic",
                 "--force-webrtc-", "--disable-background-networking", "--host-resolver-rules"))]
        for exe in (chromium, "google-chrome", "brave-browser"):
            path = shutil.which(exe)
            if not path:
                sys.exit("Falta " + Path(exe).name)
            sp.run(["node", "-e", PROBE, path, json.dumps(flags)], env=env, check=True, timeout=40)


PROBE = r"""
const {chromium} = require(process.env.PW);
const assert = require('node:assert/strict');
const http = require('node:http');
const args = JSON.parse(process.argv[2]);
assert(!args.some(a => a.startsWith('--host-resolver-rules')));
const hits = [];
const server = () => http.createServer((req, res) => {
  hits.push([req.headers.host, req.url]); res.end('local');
});
const app = server(), other = server();
(async () => {
  for (const [s,p] of [[app,18741],[other,18742]])
    await new Promise(resolve => s.listen(p,'0.0.0.0',resolve));
  const browser = await chromium.launch({executablePath:process.argv[1], chromiumSandbox:true, args});
  try {
    const page = await browser.newPage();
    assert.equal((await page.goto('http://127.0.0.1:18741/')).status(), 200);
    for (const url of ['http://127.0.0.1:18742/','http://127.0.0.2:18741/','http://localhost:18741/',
                       'http://192.0.2.1/','http://[::1]:18741/','http://deny.invalid/',
                       'http://aceptaelreto.com/','https://www.aceptaelreto.com/','https://aceptaelreto.com:8443/',
                       'https://127.0.0.1:18741/','http://code.jquery.com/','https://code.jquery.com:8443/',
                       'https://sub.code.jquery.com/','https://jquery.com/','https://fonts.googleapis.com/'])
      await assert.rejects(page.goto(url,{timeout:3000}), /ERR_(PROXY|SOCKS)_CONNECTION_FAILED/);
    assert.deepEqual(hits.filter(([,url])=>url!=='/favicon.ico'),[['127.0.0.1:18741','/']]);
    assert(hits.every(([host])=>host==='127.0.0.1:18741'));
    console.log(process.argv[1].split('/').pop(),browser.version(),'origen permitido y 15 rechazos');
  } finally { await browser.close(); }
})().catch(err => {console.error(err);process.exitCode=1}).finally(()=>{app.close();other.close()});
"""

if __name__ == "__main__":
    main()
