#!/bin/bash
set -euo pipefail
umask 077
case ${1:-} in
    start)
        systemctl start algora.service
        for _ in {1..120}; do
            systemctl is-active --quiet algora.service || exit 1
            if curl -fsS --max-time 2 http://127.0.0.1:18741/api/v1/services 2>/dev/null |
                python3 -c 'import json,sys; r=json.load(sys.stdin)["runner"]; sys.exit(not (r["available"] and set(r["profiles"]) == {"JAVA","C","CPP"}))' 2>/dev/null
            then exit 0; fi
            sleep 1
        done
        echo 'No se verificaron los tres perfiles. Consulta journalctl -u algora.' >&2
        exit 1 ;;
    uninstall)
        systemctl stop algora.service
        rm -f /etc/systemd/system/algora.service
        systemctl daemon-reload
        for link in current previous jdk; do
            target=$(readlink "/opt/algora/$link" || true)
            if [[ $target =~ ^[a-f0-9]{64}$ ]]; then rm -rf -- "/opt/algora/$target"; fi
            rm -f "/opt/algora/$link"
        done
        rm -f /opt/algora/control
        echo 'Retirado. La base, las copias y la configuración se conservan en la máquina virtual.'
        exit 0 ;;
    serve) [[ $EUID != 0 && $(id -un) == algora ]] ;;
    *) exit 2 ;;
esac
export RETOLAB_API_PORT=18741 RETOLAB_RUNNER_PORT=18742 RETOLAB_DB_USER=algora
export RETOLAB_JDBC_URL=jdbc:postgresql://127.0.0.1:5432/algora
export RETOLAB_RUNNER_TOKEN
RETOLAB_RUNNER_TOKEN=$(python3 -c 'import secrets; print(secrets.token_hex(32))')
env -i PATH=/usr/bin:/bin XDG_RUNTIME_DIR="$XDG_RUNTIME_DIR" DBUS_SESSION_BUS_ADDRESS="$DBUS_SESSION_BUS_ADDRESS" \
    RETOLAB_RUNNER_PORT="$RETOLAB_RUNNER_PORT" RETOLAB_RUNNER_TOKEN="$RETOLAB_RUNNER_TOKEN" \
    RETOLAB_SANDBOX_JDK=/opt/algora/jdk RETOLAB_CLANGD_HOME=/usr/lib/llvm-19 \
    RETOLAB_RUNNER_LOG=/var/lib/algora/runner.log python3 runner/server.py &
runner=$!
LOGGING_FILE_NAME=/var/lib/algora/backend.log java -jar backend/algora.jar \
    --spring.web.resources.static-locations=file:./frontend/ &
backend=$!
trap 'kill "$runner" "$backend" 2>/dev/null || true; wait || true' EXIT
trap 'exit 143' TERM
wait -n
exit 1
