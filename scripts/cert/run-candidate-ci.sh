#!/usr/bin/env bash
set -euo pipefail

# Dispara y observa la CI completa (ci.yml y opcionalmente release.yml)
# sobre un candidato acumulado sin fusionar PRs ni modificar la rama remota.

DEFAULT_REF="chore/v120-docs-cert-and-dossier"
DEFAULT_SHA=""

REF="$DEFAULT_REF"
EXPECTED_SHA="$DEFAULT_SHA"
RELEASE_VERSION=""
RELEASE_FROZEN="false"
DRY_RUN=0
INSPECT_RUN_ID=""
NO_WATCH=0

usage() {
  cat <<USAGE
Uso: $0 [opciones]

Opciones:
  --ref <rama>             Rama remota del candidato (por defecto: $DEFAULT_REF)
  --expected-sha <sha>     SHA-1 completo esperado (opcional; si se indica, exige coincidencia exacta)
  --with-release <semver>  Dispara además release.yml con la versión indicada
  --frozen                 Con --with-release, activa frozen=true
  --no-watch               No espera a que finalicen los workflows tras lanzarlos
  --inspect <run-id>       Muestra en Markdown el estado de una ejecución existente
  --dry-run                Solo valida el SHA remoto e imprime los comandos
  -h, --help               Muestra esta ayuda
USAGE
}

print_run_markdown() {
  local run_id="$1"
  local payload
  payload=$(gh run view "$run_id" --json databaseId,workflowName,headBranch,headSha,status,conclusion,url,jobs)
  python3 - "$payload" <<'EOF_PY'
import json
import sys

data = json.loads(sys.argv[1])
conclusion = data.get("conclusion") or "en curso"
print(f"### {data['workflowName']} — run {data['databaseId']}")
print(f"- **Rama:** `{data['headBranch']}` · **SHA:** `{data['headSha']}`")
print(f"- **Estado:** `{data['status']}` · **Conclusión:** `{conclusion}`")
print(f"- **URL:** {data['url']}")
print()
print("| Job | Estado | Conclusión |")
print("|---|---|---|")
for job in data.get("jobs", []):
    j_conclusion = job.get("conclusion") or "-"
    print(f"| {job['name']} | `{job['status']}` | `{j_conclusion}` |")
EOF_PY
}
find_new_run_id() {
  local workflow="$1"
  local ref="$2"
  local expected_sha="$3"
  local since="$4"
  local attempt
  for attempt in $(seq 1 30); do
    local found
    found=$(gh run list \
      --workflow "$workflow" \
      --branch "$ref" \
      --event workflow_dispatch \
      --limit 10 \
      --json databaseId,headSha,createdAt \
      --jq "map(select(.headSha == \"$expected_sha\" and .createdAt >= \"$since\")) | sort_by(.createdAt) | last | .databaseId // empty")
    if [[ -n "$found" ]]; then
      printf '%s\n' "$found"
      return 0
    fi
    sleep 2
  done
  echo "No se localizó una ejecución workflow_dispatch reciente de $workflow para $expected_sha (desde $since)." >&2
  return 1
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --ref)
      REF="$2"
      shift 2
      ;;
    --expected-sha)
      EXPECTED_SHA="$2"
      shift 2
      ;;
    --with-release)
      RELEASE_VERSION="$2"
      shift 2
      ;;
    --frozen)
      RELEASE_FROZEN="true"
      shift
      ;;
    --no-watch)
      NO_WATCH=1
      shift
      ;;
    --inspect)
      INSPECT_RUN_ID="$2"
      shift 2
      ;;
    --dry-run)
      DRY_RUN=1
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Opción desconocida: $1" >&2
      usage >&2
      exit 2
      ;;
  esac
done

if ! command -v gh >/dev/null 2>&1; then
  echo "Falta GitHub CLI (gh)." >&2
  exit 1
fi

if [[ -n "$INSPECT_RUN_ID" ]]; then
  print_run_markdown "$INSPECT_RUN_ID"
  exit 0
fi

remote_line=$(git ls-remote origin "refs/heads/$REF")
if [[ -z "$remote_line" ]]; then
  echo "No se encontró la rama remota origin/$REF." >&2
  exit 1
fi
remote_sha=${remote_line%%[[:space:]]*}
if [[ -n "$EXPECTED_SHA" && "$remote_sha" != "$EXPECTED_SHA" ]]; then
  echo "El SHA remoto ($remote_sha) no coincide con el esperado ($EXPECTED_SHA)." >&2
  exit 1
fi
EXPECTED_SHA="$remote_sha"

echo "Verificado origin/$REF == $remote_sha (sin fusiones ni cambios)."

if [[ "$DRY_RUN" -eq 1 ]]; then
  echo "[DRY-RUN] gh workflow run ci.yml --ref $REF"
  if [[ -n "$RELEASE_VERSION" ]]; then
    echo "[DRY-RUN] gh workflow run release.yml --ref $REF -f version=$RELEASE_VERSION -f frozen=$RELEASE_FROZEN"
  fi
  exit 0
fi

since=$(date -u +%Y-%m-%dT%H:%M:%SZ)
gh workflow run ci.yml --ref "$REF"
ci_run_id=$(find_new_run_id "ci.yml" "$REF" "$EXPECTED_SHA" "$since")
echo "Algora CI disparado: run $ci_run_id"

rel_run_id=""
if [[ -n "$RELEASE_VERSION" ]]; then
  gh workflow run release.yml --ref "$REF" -f "version=$RELEASE_VERSION" -f "frozen=$RELEASE_FROZEN"
  rel_run_id=$(find_new_run_id "release.yml" "$REF" "$EXPECTED_SHA" "$since")
  echo "Preparar distribución disparado: run $rel_run_id"
fi

if [[ "$NO_WATCH" -eq 1 ]]; then
  print_run_markdown "$ci_run_id"
  if [[ -n "$rel_run_id" ]]; then
    echo
    print_run_markdown "$rel_run_id"
  fi
  exit 0
fi

status=0
if ! gh run watch "$ci_run_id" --exit-status; then
  status=1
fi
print_run_markdown "$ci_run_id"

if [[ -n "$rel_run_id" ]]; then
  echo
  if ! gh run watch "$rel_run_id" --exit-status; then
    status=1
  fi
  print_run_markdown "$rel_run_id"
fi

exit "$status"
