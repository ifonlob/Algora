#!/usr/bin/env bash
set -euo pipefail

# Solo valida la respuesta JSON del banco; no se conecta a ningún servicio.
dashboard=$(cat)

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
check_skill 'otro reto' 'Aplicación autónoma' '[990111,990112]' '[]'
