#!/bin/bash
set -euo pipefail
umask 077
cd "$(dirname "$0")"
die() { echo "$*" >&2; exit 1; }
system=$(uname -s)
arch=$(uname -m)
if [[ $system == Darwin && $(sysctl -n hw.optional.arm64 2>/dev/null || true) == 1 ]]; then arch=arm64; fi
[[ $system == '@SYSTEM@' && $arch == '@ARCH@' ]] || die "Descarga el paquete para $system $arch."
action=${1:-install}
case "$action" in install|start|stop|uninstall|update|doctor) ;; *) die "Acción desconocida";; esac
verify() {
    local sum
    if command -v sha256sum >/dev/null; then sum=$(sha256sum "$1"); else sum=$(shasum -a 256 "$1"); fi
    [[ ${sum%% *} == "$2" ]] || die "SHA-256 incorrecto: $1"
}
verify algora.tar.gz '@SHA@'
echo "Algora: $system $arch, paquete íntegro. Se necesita virtualización y 6 GiB para Debian."
if [[ $system == Linux ]]; then
    [[ -r /dev/kvm && -w /dev/kvm ]] || die "Se necesita acceso a KVM (/dev/kvm). Consulta LEEME.txt."
    command -v "qemu-system-$arch" >/dev/null || die "Instala QEMU y su firmware UEFI. Consulta LEEME.txt."
fi
for tool in curl tar ssh; do command -v "$tool" >/dev/null || die "Falta $tool."; done
[[ $action != doctor ]] || exit 0
export LIMA_HOME="$HOME/.algora/lima"
unset LIMA_INSTANCE SSH SSH_AUTH_SOCK
base=$HOME/.algora/tools/2.3.1
lima=$base/bin/limactl
if [[ ! -x $lima ]]; then
    mkdir -p "$base"
    tmp=$(mktemp -d)
    trap 'rm -rf -- "$tmp"' EXIT
    curl --proto '=https' --proto-redir '=https' -fLsS -o "$tmp/lima.tgz" \
        "https://github.com/lima-vm/lima/releases/download/v2.3.1/lima-2.3.1-$system-$arch.tar.gz"
    verify "$tmp/lima.tgz" '@LIMA@'
    tar -xzf "$tmp/lima.tgz" -C "$base"
fi
if [[ $action == stop ]]; then exec "$lima" stop --yes algora; fi
if [[ ! -e $LIMA_HOME/algora/lima.yaml ]]; then
    [[ $action == install ]] || die "Primero instala Algora."
    "$lima" start --tty=false --mount-none --name=algora ./debian.yaml
else
    "$lima" start --tty=false algora
fi
guest() { "$lima" shell --workdir / algora sudo -n "$@"; }
if [[ $action == install || $action == update ]]; then
    COPYFILE_DISABLE=1 tar -cf - install.sh activate.py run.sh algora.tar.gz |
        guest bash -ec 'd=$(mktemp -d); trap "rm -rf -- $d" EXIT; cd "$d"; tar -xf -; bash install.sh'
elif [[ $action == uninstall ]]; then
    guest /opt/algora/control uninstall
    exec "$lima" stop --yes algora
fi
if [[ $action == start ]]; then
    guest bash -ec 'exec 9>/run/algora-install.lock
        if ! flock -n 9 || [[ -d /opt/algora/pending ]]; then
            echo "Actualización en curso o pendiente. Espera a que termine o repite update." >&2
            exit 1
        fi
        /opt/algora/control start'
fi
generation=$(guest /opt/algora/control generation)
[[ $generation =~ ^[0-9a-f-]{36}$ ]] || die 'Generación no válida.'
workspace=$(curl --noproxy '*' -fsS --max-time 10 --retry 5 --retry-connrefused http://127.0.0.1:18741/api/v1/workspace)
[[ $workspace == *"\"generation\":\"$generation\""* ]] || die 'El puerto 18741 pertenece a otra instancia.'
echo 'Abre http://127.0.0.1:18741'
if [[ $system == Darwin ]]; then open http://127.0.0.1:18741
elif [[ -n ${DISPLAY:-}${WAYLAND_DISPLAY:-} ]]; then xdg-open http://127.0.0.1:18741; fi
