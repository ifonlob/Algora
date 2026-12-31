#!/usr/bin/env bash
set -euo pipefail

# Antes de cualquier petición, comprueba el namespace creado para esta prueba.
if [[ $(ip -o link show | awk -F': ' '{print $2}') != lo ]]; then
  echo 'Se requiere una red aislada con solo loopback.' >&2
  exit 1
fi
export PGHOST=127.0.0.1 PGPORT=5432 PGDATABASE=algora_ci PGUSER=algora_ci PGPASSWORD=ci-only
for ((i=0; i<60; i++)); do
  if pg_isready -q; then break; fi
  sleep 1
done
[[ $(psql -XAtc "SELECT current_setting('server_version_num')::int / 10000") == 17 ]]
[[ $(psql -XAtc "SELECT count(*) FROM information_schema.tables WHERE table_schema='public'") == 0 ]]

export RETOLAB_JDBC_URL="jdbc:postgresql://$PGHOST:$PGPORT/$PGDATABASE"
export RETOLAB_DB_USER=$PGUSER RETOLAB_DB_PASSWORD=$PGPASSWORD RETOLAB_LOAD_SAMPLES=false
export RETOLAB_API_PORT=8741 RETOLAB_WEB_PORT=5173 RETOLAB_E2E_URL=http://127.0.0.1:5173
export RETOLAB_AI_URL=http://127.0.0.1:1 RETOLAB_AI_KEY='' RETOLAB_AI_MODEL=''
export RETOLAB_RUNNER_PORT=18742 RETOLAB_RUNNER_TOKEN=fixture-para-runner-controlado-ci
java -jar backend/target/retolab-*.jar &
backend=$!
cd frontend
./node_modules/.bin/vite preview --host 127.0.0.1 --port "$RETOLAB_WEB_PORT" --strictPort &
web=$!
trap 'kill "$web" "$backend" 2>/dev/null || true; wait || true' EXIT

# La ficha local solo existe una vez aplicadas las migraciones y la semilla.
for ((i=0; i<60; i++)); do
  kill -0 "$web" "$backend"
  if curl -fsS "http://127.0.0.1:$RETOLAB_API_PORT/api/v1/problems/116" >/dev/null 2>&1; then break; fi
  sleep 1
done
curl -fsS "$RETOLAB_E2E_URL/api/v1/problems/116" | jq -e '.problem.id == 116'
generation=$(psql -XAt -v ON_ERROR_STOP=1 -c 'SELECT generation FROM workspace')
ALGORA_CI_FRESH_GENERATION="$generation" python3 ../scripts/ci/persistence.py
psql -X -v ON_ERROR_STOP=1 -f ../scripts/ci/catalog-fixture.sql
./node_modules/.bin/playwright test tests/confirm-dialog-a11y.spec.ts tests/desktop-wizard-a11y.spec.ts --forbid-only --retries=0
./node_modules/.bin/playwright test tests/confirm-ac.spec.ts tests/astra-regressions.spec.ts tests/judge-d-plus.spec.ts tests/judge-bridge-settings.spec.ts tests/judge-bridge-ui.spec.ts tests/adaptive-decision.spec.ts tests/practice-flow.spec.ts tests/audit-regressions.spec.ts tests/catalogo.spec.ts tests/ci-tutor.spec.ts tests/templates-schemes.spec.ts \
  --forbid-only --retries=0
./node_modules/.bin/playwright test tests/practica.spec.ts tests/editor-intelligence.spec.ts tests/editor-queue.spec.ts --grep @sin-runner \
  --forbid-only --retries=0
psql -X -v ON_ERROR_STOP=1 -f ../scripts/ci/learning-chronology.sql
curl -q --noproxy '*' -fsS "http://127.0.0.1:$RETOLAB_API_PORT/api/v1/dashboard" \
  | bash ../scripts/ci/learning-chronology.sh
ALGORA_CI_FRESH_GENERATION=$(psql -XAt -v ON_ERROR_STOP=1 -c 'SELECT generation FROM workspace') \
  python3 ../scripts/ci/run_snapshot.py

# Contrato real Spring Boot + PG17 + extensión MV3 sin modificar (base dedicada)
psql -X -v ON_ERROR_STOP=1 -c 'CREATE DATABASE algora_bridge_ci'
bridge_jar=""
for candidate in ../backend/target/retolab-*.jar; do
  [[ "$candidate" == *.original ]] && continue
  bridge_jar="$candidate"
  break
done
[[ -n "$bridge_jar" && -f "$bridge_jar" ]]
ALGORA_CI_JAR="$bridge_jar" \
  ALGORA_CI_JDBC_URL="jdbc:postgresql://$PGHOST:$PGPORT/algora_bridge_ci" \
  ALGORA_CI_PGDATABASE=algora_bridge_ci \
  ALGORA_CI_DB_USER="$PGUSER" \
  ALGORA_CI_DB_PASSWORD="$PGPASSWORD" \
  node ../extension/tests/real-bridge-contract.spec.mjs
