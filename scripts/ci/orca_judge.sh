#!/usr/bin/env bash
set -euo pipefail
if [[ ${ORCA_DEBUG_PANEL:-} == 1 ]]; then exec bash scripts/ci/orca_editor.sh debug "$@"; fi
exec bash scripts/ci/orca_editor.sh judge "$@"
