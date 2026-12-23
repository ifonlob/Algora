#!/bin/bash
set -euo pipefail
umask 077
case ${1:-} in
    generation)
        curl -fsS --max-time 5 http://127.0.0.1:18741/api/v1/workspace |
            python3 -c 'import json,sys,uuid; print(uuid.UUID(json.load(sys.stdin)["generation"]))'
        exit 0 ;;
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
        exec 9>/run/algora-install.lock
        flock -n 9
        [[ ! -d /opt/algora/pending ]] || { echo 'Recuperación pendiente. Repite update.' >&2; exit 1; }
        [[ -f /opt/algora/managed ]]
        systemctl stop algora.service
        rm -f /etc/systemd/system/algora.service
        systemctl daemon-reload
        for dir in /opt/algora/*; do
            if [[ ${dir##*/} =~ ^[a-f0-9]{64}$ && -d $dir && ! -L $dir ]]; then
                rm -rf -- "$dir"
            fi
        done
        rm -f /opt/algora/{current,previous,jdk,control}
        echo 'Retirado. La base, las copias y la configuración se conservan en la máquina virtual.'
        exit 0 ;;
    serve) [[ $EUID != 0 && $(id -un) == algora ]] ;;
    *) exit 2 ;;
esac
export LANG=C.UTF-8 RETOLAB_API_PORT=18741 RETOLAB_WEB_PORT=18741 RETOLAB_RUNNER_PORT=18742 RETOLAB_DB_USER=algora
export RETOLAB_JDBC_URL=jdbc:postgresql://127.0.0.1:5432/algora
export RETOLAB_RUNNER_TOKEN
RETOLAB_RUNNER_TOKEN=$(python3 -c 'import secrets; print(secrets.token_hex(32))')
[[ -x $RETOLAB_CLANGD_HOME/bin/clangd ]]
env -i PATH=/usr/bin:/bin XDG_RUNTIME_DIR="$XDG_RUNTIME_DIR" DBUS_SESSION_BUS_ADDRESS="$DBUS_SESSION_BUS_ADDRESS" \
    RETOLAB_RUNNER_PORT="$RETOLAB_RUNNER_PORT" RETOLAB_RUNNER_TOKEN="$RETOLAB_RUNNER_TOKEN" \
    RETOLAB_SANDBOX_JDK=/opt/algora/jdk RETOLAB_CLANGD_HOME="$RETOLAB_CLANGD_HOME" \
    RETOLAB_RUNNER_LOG=/var/lib/algora/runner.log python3 runner/server.py &
runner=$!
LOGGING_FILE_NAME=/var/lib/algora/backend.log java -jar backend/algora.jar \
    --spring.web.resources.static-locations=file:./frontend/ &
backend=$!
trap 'kill "$runner" "$backend" 2>/dev/null || true; wait || true' EXIT
trap 'exit 143' TERM
wait -n
exit 1
