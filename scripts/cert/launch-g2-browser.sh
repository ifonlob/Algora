#!/usr/bin/env bash
set -euo pipefail

# Lanza Chrome, Brave o Playwright Chromium con perfil temporal aislado
# bajo .retolab/g2/profiles/<navegador>. Nunca usa perfiles personales ni
# abre automáticamente aceptaelreto.com.

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
LAB="$ROOT/.retolab/g2"
PROFILES="$LAB/profiles"

BROWSER="${1:-}"
shift || true

URL="chrome://extensions"
RESET_PROFILE=0

while [[ $# -gt 0 ]]; do
  case "$1" in
    --url)
      URL="$2"
      shift 2
      ;;
    --reset-profile)
      RESET_PROFILE=1
      shift
      ;;
    -h|--help)
      echo "Uso: $0 <chrome|brave|chromium> [--url <url-local-o-chrome>] [--reset-profile]"
      exit 0
      ;;
    *)
      echo "Opción desconocida: $1" >&2
      exit 2
      ;;
  esac
done

case "$URL" in
  *aceptaelreto.com*)
    echo "Bloqueado: este lanzador nunca abre aceptaelreto.com automáticamente (G1 pendiente)." >&2
    exit 1
    ;;
esac

case "$BROWSER" in
  chrome)
    BIN="$LAB/chrome/opt/google/chrome/google-chrome"
    ;;
  brave)
    BIN=$(command -v brave-browser || command -v brave || true)
    [[ "$URL" == "chrome://extensions" ]] && URL="brave://extensions"
    ;;
  chromium)
    BIN=$(find "${HOME}/.cache/ms-playwright" -maxdepth 3 -path '*/chromium-*/chrome-linux*/chrome' 2>/dev/null | sort -r | head -n 1 || true)
    ;;
  *)
    echo "Uso: $0 <chrome|brave|chromium> [--url <url-local-o-chrome>] [--reset-profile]" >&2
    exit 2
    ;;
esac

if [[ -z "$BIN" || ! -x "$BIN" ]]; then
  echo "Navegador no disponible para '$BROWSER'. Ejecuta primero: python3 scripts/cert/prepare-browsers.py" >&2
  exit 1
fi

PROFILE_DIR="$PROFILES/$BROWSER"
if [[ "$RESET_PROFILE" -eq 1 && -d "$PROFILE_DIR" ]]; then
  rm -rf -- "$PROFILE_DIR"
fi
mkdir -p "$PROFILE_DIR"
chmod 0700 "$PROFILE_DIR"

echo "Iniciando $BROWSER ($BIN) con perfil aislado en $PROFILE_DIR → $URL"
exec "$BIN" \
  "--user-data-dir=$PROFILE_DIR" \
  --no-first-run \
  --no-default-browser-check \
  "$URL"
