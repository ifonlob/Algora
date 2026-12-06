#!/usr/bin/env bash
set -euo pipefail

# Ejecutado por el banco aislado, tras comprobar que inició una base nueva.
api="http://127.0.0.1:${RETOLAB_API_PORT:?}/api/v1"
generation=${ALGORA_CI_FRESH_GENERATION:?Se requiere autorización del banco desechable}
if [[ $(psql -XAt -v ON_ERROR_STOP=1 -c 'SELECT generation FROM workspace') != "$generation" ]] ||
   [[ $(curl -fsS "$api/workspace" | jq -er .generation) != "$generation" ]]; then
    echo 'La API y PostgreSQL deben usar la generación del banco desechable.' >&2
    exit 1
fi
fixture=$(dirname -- "${BASH_SOURCE[0]}")/learning-chronology.sql
psql -X -v ON_ERROR_STOP=1 -f "$fixture"
dashboard=$(curl -fsS "$api/dashboard")

check_skill() {
    local scenario=$1 level=$2 autonomous=$3 reviewed=$4
    jq -e --arg name "R503: $scenario" --arg level "$level" \
        --argjson autonomous "$autonomous" --argjson reviewed "$reviewed" '
        [.skills[] | select(.name == $name) | {level, autonomous, reviewed}]
        | if . == [{level: $level, autonomous: $autonomous, reviewed: $reviewed}]
          then true else error("\($name): esperado \($level), autónomos \($autonomous), repasados \($reviewed); observado \(.)") end
    ' <<<"$dashboard" >/dev/null
    echo "Cronología: $scenario: OK"
}

check_skill anterior 'Aplicación autónoma' '[990001,990002]' '[]'
check_skill posterior 'Consolidación observada' '[990011,990012]' '[990011]'
check_skill empate 'Aplicación autónoma' '[990021,990022]' '[]'
check_skill solapado 'Aplicación autónoma' '[990031,990032]' '[]'
check_skill múltiples 'Consolidación observada' '[990041,990042]' '[990041]'
check_skill caducado 'Aplicación autónoma' '[990051,990052]' '[]'
check_skill provisional 'En práctica' '[990061]' '[]'
check_skill infraestructura 'Aplicación autónoma' '[990071,990072]' '[]'
check_skill permutado 'Consolidación observada' '[990081,990082]' '[990081]'
check_skill 'un solo reto' 'En práctica' '[990091]' '[]'
check_skill 'práctica caducada' 'En práctica' '[990102]' '[]'
