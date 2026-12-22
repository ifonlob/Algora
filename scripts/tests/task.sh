#!/usr/bin/env bash
# Simula únicamente la identidad remota y la API gh; Git y los worktrees son reales.
set -euo pipefail
cli="$(cd "$(dirname "$0")/.." && pwd)/task"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
export SIM="$tmp"
project="$tmp/Algora con espacios"
git init -q --bare "$tmp/origin"
git init -q -b develop "$project"
cd "$project"
git config user.name test
git config user.email test@example.invalid
echo inicial > documento
git add documento
git commit -qm inicial
git remote add origin "$tmp/origin"
git push -qu origin develop
reject() {
    if "$@" >/dev/null 2>&1; then echo "Se esperaba rechazo: $*" >&2; exit 1; fi
}
reject "$cli" start fix/prueba
mkdir "$tmp/bin"
cat > "$tmp/bin/git" <<'STUB'
#!/usr/bin/env bash
if [[ $1 == remote && $2 == get-url ]]; then
    echo https://github.com/ifonlob/Algora
else
    exec /usr/bin/git "$@"
fi
STUB
cat > "$tmp/bin/gh" <<'STUB'
#!/usr/bin/env bash
set -eu
case "$1 $2" in
    'auth status') ;;
    'repo view') echo ifonlob/Algora;;
    'pr list') if [[ -f $SIM/pr && $* != *'!="develop"'* ]]; then echo 42; fi;;
    'pr create') [[ $* == *'--draft --head fix/prueba --base develop'* ]]; test ! -f "$SIM/pr"; touch "$SIM/pr";;
    'api --method') [[ $* == *'PATCH repos/ifonlob/Algora/pulls/42'* ]]; touch "$SIM/edited";;
    'pr view') cat "$SIM/meta";;
    'pr ready') touch "$SIM/ready";;
    *) exit 2;;
esac
STUB
chmod +x "$tmp/bin/git" "$tmp/bin/gh"
export PATH="$tmp/bin:$PATH"
reject "$cli" start main
reject "$cli" start release/v1.1
reject "$cli" start release/v1.1.0.extra
reject "$cli" start fix/v1.1.0
"$cli" start release/v1.1.0
# shellcheck disable=SC2016 # El argumento literal comprueba que no se evalúa shell.
reject "$cli" start 'fix/$(exit 1)'
echo personal >> documento
"$cli" start fix/prueba
"$cli" start fix/prueba
grep -q personal documento
location=$(git for-each-ref --format='%(worktreepath)' refs/heads/fix/prueba)
cd "$location"
test "$(git rev-parse HEAD)" = "$(git rev-parse origin/develop)"
test -z "$(git status --porcelain)"
echo tarea >> documento
reject "$cli" pr título "$project/documento"
git add documento
git commit -qm 'fix: prueba'
"$cli" pr título "$project/documento"
"$cli" pr título "$project/documento"
test -f "$tmp/edited"
test "$(git rev-parse HEAD)" = "$(git rev-parse origin/fix/prueba)"
gate='{"name":"CI Gate","workflowName":"Algora CI","conclusion":"SUCCESS"}'
# shellcheck disable=SC2016 # El literal debe coincidir exactamente con el nombre del job en GitHub.
guest_skip='{"name":"Invitado real (${{ matrix.os }})","workflowName":"Preparar distribución","status":"COMPLETED","conclusion":"SKIPPED"}'
# shellcheck disable=SC2016 # El literal debe coincidir exactamente con el nombre del job en GitHub.
guest_fail='{"name":"Invitado real (${{ matrix.os }})","workflowName":"Preparar distribución","status":"COMPLETED","conclusion":"FAILURE"}'
# shellcheck disable=SC2016 # El literal debe coincidir exactamente con el nombre del job en GitHub.
guest_cancel='{"name":"Invitado real (${{ matrix.os }})","workflowName":"Preparar distribución","status":"COMPLETED","conclusion":"CANCELLED"}'
# shellcheck disable=SC2016 # El literal debe coincidir exactamente con el nombre del job en GitHub.
guest_pending='{"name":"Invitado real (${{ matrix.os }})","workflowName":"Preparar distribución","status":"IN_PROGRESS","conclusion":""}'
guest_expanded_skip='{"name":"Invitado real (ubuntu-24.04)","workflowName":"Preparar distribución","status":"COMPLETED","conclusion":"SKIPPED"}'
backend_skip='{"name":"Backend CI","workflowName":"Algora CI","status":"COMPLETED","conclusion":"SKIPPED"}'
meta() {
    jq -n --arg head "$1" --argjson checks "$2" \
        '{headRefOid:$head,statusCheckRollup:$checks,isDraft:true,mergeStateStatus:"DRAFT"}' > "$tmp/meta"
}
head=$(git rev-parse HEAD)
meta obsolete "[$gate]"
reject "$cli" ready
for results in '[]' "[$gate,$gate]" "[${gate/SUCCESS/FAILURE}]" "[${gate/SUCCESS/CANCELLED}]" \
    "[${gate/SUCCESS/SKIPPED}]" "[$gate,$backend_skip]" "[$gate,$guest_expanded_skip]" \
    "[$gate,$guest_fail]" "[$gate,$guest_cancel]" "[$gate,$guest_pending]"; do
    meta "$head" "$results"
    reject "$cli" ready
done
meta "$head" "[$gate,$guest_skip]"
test ! -e "$tmp/ready"
"$cli" ready
test -e "$tmp/ready"
printf 'sintético\n' > .env
git add -- .env
git commit -qm 'test: configuración privada sintética'
git rm -q .env
git commit -qm 'test: retirar configuración'
reject "$cli" pr título "$project/documento"
test "$(git rev-parse origin/fix/prueba)" = "$head"
ALGORA_CI_MAX_ATTEMPTS=1 "$cli" attempt
reject env ALGORA_CI_MAX_ATTEMPTS=1 "$cli" attempt
echo 'Git real desechable y API gh simulada: OK'
