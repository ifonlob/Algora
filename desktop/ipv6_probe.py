"""Comprobar el sondeo de Chrome sin una interfaz de salida al exterior."""
from http.server import HTTPServer
import os
from pathlib import Path
import socket
import struct
import subprocess as sp
import sys
import tempfile
import threading

from wayland import Blank


def main():
    if len(sys.argv) == 1:
        os.execvp("unshare", ["unshare", "--user", "--map-current-user", "--net", "--keep-caps",
                               sys.executable, __file__, os.readlink("/proc/self/ns/net")])
    if (os.readlink("/proc/self/ns/net") == sys.argv[1] or socket.if_nameindex() != [(1, "lo")]
            or os.getuid() == 0):
        sys.exit("Se necesita un namespace nuevo, aislado y sin interfaces externas")
    for args in ("link set lo up", "link add lab type veth peer name sink",
                 "link set sink address 02:00:00:00:00:02", "link set lab up", "link set sink up",
                 "-6 addr add 2001:db8::1/64 dev lab nodad",
                 "-6 neigh add 2001:db8::2 lladdr 02:00:00:00:00:02 nud permanent dev lab",
                 "-6 route add default via 2001:db8::2 dev lab"):
        sp.run(["ip", *args.split()], check=True)
    with socket.socket(socket.AF_PACKET, socket.SOCK_DGRAM, socket.htons(0x86dd)) as monitor:
        monitor.settimeout(.3)
        with socket.socket(socket.AF_INET6, socket.SOCK_DGRAM) as control:
            control.sendto(b"test", ("2001:db8:1::1", 443))
            observed = []
            try:
                while True:
                    observed.append(socket.inet_ntop(socket.AF_INET6, monitor.recv(256)[24:40]))
            except TimeoutError:
                pass
            if "2001:db8:1::1" not in observed:
                print(observed)
                raise RuntimeError("Falló el control positivo")
        with tempfile.TemporaryDirectory() as home, HTTPServer(("127.0.0.1", 0), Blank) as server:
            threading.Thread(target=server.serve_forever, daemon=True).start()
            trace = Path(home)/"connect"
            env = dict(os.environ, HOME=home, TMPDIR=home, XDG_CONFIG_HOME=home, XDG_CACHE_HOME=home,
                       XDG_DATA_HOME=home, XDG_STATE_HOME=home)
            cmd = ["strace", "-f", "-qq", "-e", "trace=connect", "-o", str(trace),
                   "timeout", "-k", "10", "8", "google-chrome", "--user-data-dir="+home+"/profile",
                   "--profile-directory=AlgoraUAT206", "--no-first-run", "--no-default-browser-check",
                   "--disable-background-networking", "--disable-background-mode", "--disable-extensions",
                   "--proxy-server=socks5://127.0.0.1:0", "--disable-quic",
                   "--force-webrtc-ip-handling-policy=disable_non_proxied_udp",
                   f"--proxy-bypass-list=<-loopback>;http://127.0.0.1:{server.server_port}",
                   "--ozone-platform=wayland", f"--app=http://127.0.0.1:{server.server_port}"]
            result = sp.run(cmd, env=env, capture_output=True, timeout=30)
            server.shutdown()
            if result.returncode != 124:
                raise RuntimeError(result.stderr[-500:])
            calls = trace.read_text().splitlines()
            for line in calls:
                if "::8888" in line:
                    print(line)
            if not any("::8888" in line for line in calls):
                raise RuntimeError("Sondeo ausente")
            packets = []
            try:
                while True:
                    packet = monitor.recv(256)
                    packets.append(socket.inet_ntop(socket.AF_INET6, packet[24:40]))
            except TimeoutError:
                pass
            print("Control positivo IPv6 correcto; destinos posteriores:", sorted(set(packets)))
            # Linux SOL_PACKET / PACKET_STATISTICS: paquetes y descartes.
            count, drops = struct.unpack("II", monitor.getsockopt(263, 6, 8))
            print("Captura:", count, "descartes:", drops)
            if drops or any(not p.startswith("ff02:") and p != "::1" for p in packets):
                raise RuntimeError("Captura incompleta o tráfico IPv6 inesperado")


if __name__ == "__main__":
    main()
