#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
if [[ -f .env ]]; then
    set -a
    # shellcheck source=/dev/null
    source ./.env
    set +a
fi
docker compose up -d --wait db
export RETOLAB_RUNNER_TOKEN
RETOLAB_RUNNER_TOKEN=$(python3 -c 'import secrets; print(secrets.token_hex(32))')
mkdir -p .retolab
env -i PATH="$PATH" XDG_RUNTIME_DIR="${XDG_RUNTIME_DIR:-/run/user/$(id -u)}" \
    DBUS_SESSION_BUS_ADDRESS="${DBUS_SESSION_BUS_ADDRESS:-unix:path=/run/user/$(id -u)/bus}" \
    RETOLAB_RUNNER_TOKEN="$RETOLAB_RUNNER_TOKEN" RETOLAB_RUNNER_PORT="${RETOLAB_RUNNER_PORT:-8742}" \
    RETOLAB_SANDBOX_JDK="${RETOLAB_SANDBOX_JDK:-}" \
    RETOLAB_SANDBOX_JDK7="${RETOLAB_SANDBOX_JDK7:-}" \
    RETOLAB_CLANGD_HOME="${RETOLAB_CLANGD_HOME:-}" \
    RETOLAB_RUNNER_LOG=.retolab/runner-rotativo.log python3 runner/server.py &
runner_pid=$!
RETOLAB_WEB_PORT="${RETOLAB_WEB_PORT:-${RETOLAB_API_PORT:-8741}}" \
    LOGGING_FILE_NAME=.retolab/backend-rotativo.log java -jar backend/algora.jar \
    --spring.web.resources.static-locations=file:./frontend/ &
backend_pid=$!
cleanup() {
    kill "$runner_pid" "$backend_pid" 2>/dev/null || true
    wait || true
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
printf 'Cuando Spring termine de arrancar: http://127.0.0.1:%s\n' "${RETOLAB_API_PORT:-8741}"
wait "$backend_pid"
