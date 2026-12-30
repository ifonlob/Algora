#!/bin/bash
# Solo un runner efímero. Ningún montaje ni reenvío del agente SSH.
set -euo pipefail
[[ ${RUNNER_ENVIRONMENT:-} == github-hosted && -c /dev/kvm ]]
(cd entrega && sha256sum --strict -c SHA256SUMS)
sources=(-o Dir::Etc::sourcelist=/etc/apt/sources.list.d/ubuntu.sources -o Dir::Etc::sourceparts=-)
sudo apt-get "${sources[@]}" update -qq
sudo apt-get "${sources[@]}" install -y --no-install-recommends qemu-system-x86 ovmf qemu-utils acl
sudo setfacl -m "u:$(id -un):rw" /dev/kvm
tmp=$(mktemp -d)
export LIMA_HOME="$tmp/machines"
unset SSH_AUTH_SOCK
curl -fLsS --retry 3 -o "$tmp/lima.tgz" https://github.com/lima-vm/lima/releases/download/v2.3.1/lima-2.3.1-Linux-x86_64.tar.gz
echo "7689effbf7725295236084c620d8f6c53e3a5a8d262f14c92fd2e19459e51f13  $tmp/lima.tgz" | sha256sum -c -
tar -xzf "$tmp/lima.tgz" -C "$tmp"
lima="$tmp/bin/limactl"
trap '"$lima" delete --force desktop' EXIT
sed '/^- guestPort: 18741$/,+2d' scripts/portable/debian.yaml > "$tmp/desktop.yaml"
"$lima" start --tty=false --mount-none --name=desktop "$tmp/desktop.yaml"
guest() { "$lima" shell --workdir / desktop sudo -n "$@"; }
guest bash -euc '
test "$(systemd-detect-virt --vm)" = kvm
grep -q "VERSION_ID=\"13\"" /etc/os-release
export DEBIAN_FRONTEND=noninteractive
apt-get update -qq
apt-get install -y --no-install-recommends docker.io docker-cli docker-compose dbus-user-session \
 python3-gi gir1.2-gtk-4.0 xvfb xauth chromium chromium-sandbox bubblewrap gdb \
 openjdk-21-jre-headless build-essential desktop-file-utils
systemctl start docker
docker compose version
useradd -m -G docker trial
loginctl enable-linger trial
systemctl start "user@$(id -u trial).service"
mkdir /lab
'
curl -fLsS --retry 3 -o "$tmp/jdk.tgz" 'https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17.0.21.1%2B2/OpenJDK17U-jdk_x64_linux_hotspot_17.0.21.1_2.tar.gz'
echo "0b0ac5eab6db6abaec68c9913bcddb31321e5da411c45073d520d9c125e6f7b4  $tmp/jdk.tgz" | sha256sum -c -
curl -fLsS --retry 3 -o "$tmp/old.tar.gz" https://github.com/ifonlob/Algora/releases/download/v1.1.1/algora-1.1.1.tar.gz
tar -cf - desktop/{vm.py,integration.py,migration.py} scripts/ci/upgrade.py entrega -C "$tmp" jdk.tgz old.tar.gz | guest tar xf - -C /lab
guest bash -euc '
cd /lab
(cd entrega && sha256sum --strict -c SHA256SUMS)
tar xf entrega/desktop-kit.tgz
mkdir jdk
tar xf jdk.tgz --strip-components=1 -C jdk
chmod -R a+rX /lab
uid=$(id -u trial)
runuser -u trial -- env XDG_RUNTIME_DIR=/run/user/$uid DBUS_SESSION_BUS_ADDRESS=unix:path=/run/user/$uid/bus \
 xvfb-run -a /usr/bin/python3 -BI desktop/vm.py
test -z "$(docker ps -aq)"
test -z "$(docker volume ls -q)"
test -z "$(docker network ls -q --filter type=custom)"
if pgrep -u trial -f "algora.jar|runner/server.py|chromium.*--app="; then exit 1; fi
'
