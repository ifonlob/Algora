#!/usr/bin/env bash
# One partition per fresh PostgreSQL database; the web proxy must point to it.
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${PGDATABASE:?Indica la base desechable}" "${COMPOSE_PROJECT_NAME:?Proyecto desechable algora-editor-*}"
: "${RETOLAB_E2E_URL:?Indica la URL local del frontend de prueba}"
[[ $COMPOSE_PROJECT_NAME =~ ^algora-editor-[a-z0-9-]+$ && $RETOLAB_E2E_URL =~ ^http://127\.0\.0\.1:2[0-9]{4}$ ]]
case "$PGDATABASE" in
    editor_browser) fixture=catalog-fixture.sql
        tests=(--grep-invert '(flujo-real|cambio-real|practica)\.spec\.ts') ;;
    editor_resume) fixture=editor-samples.sql
        tests=(tests/flujo-real.spec.ts --grep 'sesión abandonada') ;;
    editor_flow) fixture=editor-samples.sql
        tests=(tests/flujo-real.spec.ts --grep-invert 'sesión abandonada') ;;
    editor_switch) fixture=editor-samples.sql
        tests=(tests/cambio-real.spec.ts tests/practica.spec.ts) ;;
    *) exit 2 ;;
esac
sql=(docker compose -p "$COMPOSE_PROJECT_NAME" exec -T db psql -X -U retolab -d "$PGDATABASE" -v ON_ERROR_STOP=1)
generation=$("${sql[@]}" -Atc 'SELECT generation FROM workspace')
[[ -n $generation && $(curl --noproxy '*' -fsS "$RETOLAB_E2E_URL/api/v1/workspace" | jq -er .generation) == "$generation" ]]
unset ALGORA_EDITOR_E2E_GENERATION ALGORA_SWITCH_GENERATION ALGORA_E2E_GENERATION
case "$PGDATABASE" in
    editor_browser) export ALGORA_EDITOR_E2E_GENERATION=$generation ;;
    editor_switch) export ALGORA_SWITCH_GENERATION=$generation ;;
    *) export ALGORA_E2E_GENERATION=$generation ;;
esac
"${sql[@]}" < "scripts/ci/$fixture"
npm --prefix frontend run test:e2e -- --forbid-only --retries=0 "${tests[@]}" --output="test-results/$PGDATABASE"
