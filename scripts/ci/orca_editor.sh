#!/usr/bin/env bash
set -euo pipefail

case "${1:-}" in
  assistance|navigation|refactoring|judge|debug) export ORCA_SUITE=$1; shift ;;
  *) exit 2 ;;
esac
export RETOLAB_E2E_URL=${RETOLAB_E2E_URL:-http://127.0.0.1:25391}
: "${ALGORA_EDITOR_E2E_GENERATION:?Indica la generación del cuaderno desechable}"
export ORCA_XVFB=${ORCA_XVFB:-Xvfb}
export ORCA_EVIDENCE=${1:?Indica el directorio de evidencias}
mkdir -p "$ORCA_EVIDENCE"
export ORCA_TMP
ORCA_TMP=$(mktemp -d "${TMPDIR:-/tmp}/algora-orca-$ORCA_SUITE.XXXXXX")
export ORCA_RAW_LOG="$ORCA_TMP/orca-raw.log"

dbus-run-session -- bash -ec '
  unset WAYLAND_DISPLAY XDG_CURRENT_DESKTOP
  export GDK_BACKEND=x11 GTK_MODULES=gail:atk-bridge NO_AT_BRIDGE=0 GTK_USE_PORTAL=0
  "$ORCA_XVFB" -displayfd 3 -screen 0 1440x960x24 -nolisten tcp \
    > "$ORCA_TMP/xvfb.log" 2>&1 3>"$ORCA_TMP/display" &
  xserver=$!
  cleanup() {
    if [[ -n ${reader:-} ]]; then
      kill "$reader" 2>/dev/null || true
      wait "$reader" || true
    fi
    kill "$xserver" 2>/dev/null || true
    wait "$xserver" || true
  }
  trap cleanup EXIT
  for _ in {1..30}; do if [[ -s $ORCA_TMP/display ]]; then break; fi; sleep .1; done
  export DISPLAY=":$(cat "$ORCA_TMP/display")"
  xdpyinfo >/dev/null
  export XDG_CONFIG_HOME="$ORCA_TMP/config" PYTHONUNBUFFERED=1
  orca --enable speech -u "$ORCA_TMP/preferences" --debug-file "$ORCA_RAW_LOG" > "$ORCA_TMP/orca-start.log" 2>&1 &
  reader=$!
  sleep 2
  kill -0 "$reader"
  node "scripts/ci/orca_$ORCA_SUITE.cjs"
' > "$ORCA_TMP/session.log" 2>&1 || {
  grep -v 'qt.accessibility.atspi:' "$ORCA_TMP/session.log" | tail -25 >&2 || true
  printf 'Registro temporal: %s\n' "$ORCA_TMP" >&2
  exit 1
}
grep '^Orca anunció' "$ORCA_TMP/session.log"
