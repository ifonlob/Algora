#!/bin/bash
# Only inside the dedicated Debian guest. Never source the host's .env.
set -euo pipefail
umask 077
sha=@SHA@
echo "$sha  algora.tar.gz" | sha256sum --check --strict -
[[ $EUID == 0 && -d /run/systemd/system && -e /sys/fs/cgroup/cgroup.controllers ]]
grep -qx 'ID=debian' /etc/os-release
grep -qx 'VERSION_ID="13"' /etc/os-release
case $(uname -m) in
    x86_64) arch=x64; jdk=0b0ac5eab6db6abaec68c9913bcddb31321e5da411c45073d520d9c125e6f7b4 ;;
    aarch64) arch=aarch64; jdk=1d808f4b558e9de63d8ba3ead21ffc8b9de204894eff3c19d52c1480aa17cc58 ;;
    *) exit 2 ;;
esac
exec 9>/run/algora-install.lock
flock -n 9
base=/opt/algora
if [[ ! -f $base/managed ]]; then
    [[ ! -e $base && ! -e /var/lib/algora && ! -e /etc/algora.env ]]
    if id algora >/dev/null 2>&1; then exit 2; fi
    install -d -m 755 "$base"
    touch "$base/managed"
fi
export DEBIAN_FRONTEND=noninteractive
umask 022
apt-get update
if [[ $arch == x64 ]]; then
    clangd_packages=(unzip)
else
    clangd_packages=(clangd-19 libclang-common-19-dev)
fi
apt-get install -y --no-install-recommends ca-certificates curl python3 bubblewrap dbus-user-session \
    openjdk-21-jre-headless build-essential gdb postgresql-17 "${clangd_packages[@]}"
if ! id algora >/dev/null 2>&1; then
    useradd --create-home --home-dir /var/lib/algora --shell /bin/bash algora
fi
uid=$(id -u algora)
[[ $uid != 0 && $(getent passwd algora | cut -d: -f6) == /var/lib/algora ]]
loginctl enable-linger algora
systemctl start "user@$uid.service" postgresql@17-main.service
if [[ ! -f /etc/algora.env ]]; then
    password=$(python3 -c 'import secrets; print(secrets.token_hex(32))')
    (umask 077; printf 'RETOLAB_DB_PASSWORD=%s\nRETOLAB_LOAD_SAMPLES=true\n' "$password" > /etc/algora.env.new)
    mv /etc/algora.env.new /etc/algora.env
fi
if [[ ! -f $base/db-ready ]]; then
    password=$(sed -n 's/^RETOLAB_DB_PASSWORD=//p' /etc/algora.env)
    [[ $password =~ ^[0-9a-f]{64}$ ]]
    (cd / && runuser -u postgres -- psql -X -v ON_ERROR_STOP=1 <<SQL
SELECT 'CREATE ROLE algora LOGIN PASSWORD ''$password''' WHERE NOT EXISTS
  (SELECT FROM pg_roles WHERE rolname='algora') \gexec
SELECT 'CREATE DATABASE algora OWNER algora' WHERE NOT EXISTS
  (SELECT FROM pg_database WHERE datname='algora') \gexec
SQL
    )
    [[ $(PGPASSWORD="$password" psql -X -h 127.0.0.1 -U algora -d algora -Atc \
        "select pg_get_userbyid(datdba) from pg_database where datname=current_database()") == algora ]]
    touch "$base/db-ready"
fi
if [[ ! -d $base/$jdk ]]; then
    curl --proto '=https' --proto-redir '=https' -fLsS -o jdk.tar.gz \
        "https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17.0.21.1%2B2/OpenJDK17U-jdk_${arch}_linux_hotspot_17.0.21.1_2.tar.gz"
    echo "$jdk  jdk.tar.gz" | sha256sum --check --strict -
    mkdir jdk
    tar -xzf jdk.tar.gz --no-same-owner --strip-components=1 -C jdk
    mv jdk "$base/$jdk"
fi
clangd=98493005e2c7532e69827987d909c46295e2ee997a48228606e7777547994490
clangd_home=/usr/lib/llvm-19
if [[ $arch == x64 ]]; then
    clangd_home="$base/$clangd"
    if [[ ! -d $clangd_home ]]; then
        curl --proto '=https' --proto-redir '=https' -fLsS -o clangd.zip \
            https://github.com/clangd/clangd/releases/download/20.1.8/clangd-linux-20.1.8.zip
        echo "$clangd  clangd.zip" | sha256sum --check --strict -
        unzip -q clangd.zip
        test -x clangd_20.1.8/bin/clangd
        mv clangd_20.1.8 "$clangd_home"
    fi
fi
mkdir app
tar -xzf algora.tar.gz --no-same-owner --strip-components=1 -C app
(cd app && sha256sum -c --strict SHA256SUMS >/dev/null)
chmod -R a+rX app
if [[ ! -d $base/$sha ]]; then mv app "$base/$sha"; fi
unit=/etc/systemd/system/algora.service
rollback() {
    local status=$?
    trap - EXIT
    systemctl stop algora.service || true
    ln -sfn "$prior" "$base/current"
    ln -sfn "$prior_jdk" "$base/jdk"
    install -m 755 old-control "$base/control"
    install -m 644 old-unit "$unit"
    systemctl daemon-reload
    "$base/control" start
    echo "No se pudo actualizar; se recuperó la instalación anterior." >&2
    exit "$status"
}
if [[ -L $base/current ]]; then
    prior=$(readlink "$base/current")
    prior_jdk=$(readlink "$base/jdk")
    [[ $prior =~ ^[a-f0-9]{64}$ && $prior_jdk =~ ^[a-f0-9]{64}$ ]]
    cp "$base/control" old-control
    cp "$unit" old-unit
    trap rollback EXIT
    systemctl stop algora.service
    if [[ $prior != "$sha" ]]; then
        backup="$base/backup-$(date +%s%N).dump"
        (umask 077; cd / && runuser -u postgres -- pg_dump -Fc algora > "$backup.part")
        pg_restore --list "$backup.part" >/dev/null
        mv "$backup.part" "$backup"
        ln -sfn "$prior" "$base/previous"
    fi
fi
ln -sfn "$sha" "$base/current"
ln -sfn "$jdk" "$base/jdk"
install -m 755 run.sh "$base/control"
cat >"$unit" <<EOF
[Unit]
After=postgresql@17-main.service user@$uid.service
Requires=postgresql@17-main.service user@$uid.service
[Service]
User=algora
WorkingDirectory=/opt/algora/current
Environment=XDG_RUNTIME_DIR=/run/user/$uid DBUS_SESSION_BUS_ADDRESS=unix:path=/run/user/$uid/bus
Environment=RETOLAB_CLANGD_HOME=$clangd_home
EnvironmentFile=/etc/algora.env
ExecStart=/opt/algora/control serve
KillMode=control-group
TimeoutStopSec=30
UMask=0077
NoNewPrivileges=true
EOF
systemctl daemon-reload
"$base/control" start
trap - EXIT
