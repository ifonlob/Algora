#!/usr/bin/env bash
set -euo pipefail
exec bash scripts/ci/orca_editor.sh refactoring "$@"
