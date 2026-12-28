#!/usr/bin/env bash
set -euo pipefail

# Empaqueta la extensión Algora Judge Bridge (MV3) en dos perfiles listos para cargar
# como extensión descomprimida en Chrome o Brave (nativo :8741 y portátil :18741).
# Solo incluye archivos versionados por Git, excluye tests/ y genera SHA256SUMS.

usage() {
  cat <<'EOF'
Uso: scripts/package-extension.sh [--ref <ref>] [--out <dir>]

Opciones:
  --ref <ref>   Referencia Git a empaquetar (por defecto: HEAD).
  --out <dir>   Directorio de salida (por defecto: dist/extension).
  -h, --help    Muestra esta ayuda.
EOF
}

repo_root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
ref="HEAD"
out_dir=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    --ref)
      [[ $# -ge 2 ]] || { echo "Falta el valor de --ref." >&2; exit 2; }
      ref="$2"
      shift 2
      ;;
    --out)
      [[ $# -ge 2 ]] || { echo "Falta el valor de --out." >&2; exit 2; }
      out_dir="$2"
      shift 2
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Opción no reconocida: $1" >&2
      usage >&2
      exit 2
      ;;
  esac
done

if [[ -z "$out_dir" ]]; then
  out_dir="$repo_root/dist/extension"
fi

for tool in git python3 sha256sum; do
  command -v "$tool" >/dev/null 2>&1 || { echo "Falta la herramienta requerida: $tool" >&2; exit 1; }
done

cd "$repo_root"
git rev-parse --verify "${ref}^{commit}" >/dev/null 2>&1 || {
  echo "La referencia Git no existe: $ref" >&2
  exit 1
}

work_dir=$(mktemp -d)
trap 'rm -rf "$work_dir"' EXIT

git archive --format=tar "$ref" -- extension | tar -xf - -C "$work_dir"
src_dir="$work_dir/extension"

if [[ ! -f "$src_dir/manifest.json" || ! -f "$src_dir/manifest.portable.json" ]]; then
  echo "Faltan manifest.json o manifest.portable.json en extension/." >&2
  exit 1
fi

version=$(python3 - "$src_dir/manifest.json" <<'PY'
import json, re, sys
with open(sys.argv[1], encoding="utf-8") as fh:
    data = json.load(fh)
version = str(data.get("version", ""))
if not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.]+)?", version):
    raise SystemExit(f"Versión no válida en manifest.json: {version!r}")
print(version)
PY
)

mkdir -p "$out_dir"
out_dir=$(cd "$out_dir" && pwd)

build_profile() {
  local profile="$1"
  local manifest_src="$2"
  local port="$3"
  local stage="$work_dir/stage-$profile"
  local zip_name="algora-judge-bridge-${profile}-${version}.zip"
  local zip_path="$out_dir/$zip_name"

  mkdir -p "$stage/src"
  cp "$src_dir/$manifest_src" "$stage/manifest.json"
  cp "$src_dir/popup.html" "$src_dir/popup.js" "$src_dir/popup.css" "$stage/"
  cp "$src_dir/README.md" "$stage/"
  cp "$src_dir/src/"*.js "$stage/src/"

  cat > "$stage/LEEME.txt" <<EOF
Algora Judge Bridge v${version} — Perfil ${profile} (127.0.0.1:${port})

Estado: G0 ratificada. Ensayo aislado G2 tras acreditar G1. NO-GO para producción hasta acreditar G1, G2 y G3.

Instalación rápida en Chrome o Brave:
1. Descomprime este archivo ZIP en una carpeta permanente.
2. Abre chrome://extensions (Chrome) o brave://extensions (Brave).
3. Activa el «Modo de desarrollador».
4. Pulsa «Cargar descomprimida» y selecciona la carpeta descomprimida (donde está manifest.json).
5. Copia el ID de 32 letras (a-p) y configúralo en Algora:
   RETOLAB_JUDGE_BRIDGE_EXTENSION_IDS=<id>
   (solo cuando el entorno esté autorizado para activar el puente).
6. En Algora → Ajustes → Juez oficial, genera un código de un solo uso (90 s) y pégalo en el popup.

Guía completa: docs/guia-extension-juez-bridge.md
EOF

  rm -f "$zip_path"
  python3 - "$stage" "$zip_path" <<'PY'
import os, sys, zipfile

stage_dir, zip_path = sys.argv[1], sys.argv[2]
fixed_dt = (2026, 1, 1, 0, 0, 0)

files = []
for root, _, names in os.walk(stage_dir):
    for name in names:
        full = os.path.join(root, name)
        rel = os.path.relpath(full, stage_dir).replace(os.sep, "/")
        if rel.startswith("tests/") or "/tests/" in rel:
            raise SystemExit(f"Archivo de pruebas inesperado en el paquete: {rel}")
        files.append((rel, full))
files.sort(key=lambda item: item[0])

with zipfile.ZipFile(zip_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
    for rel, full in files:
        info = zipfile.ZipInfo(rel, date_time=fixed_dt)
        info.compress_type = zipfile.ZIP_DEFLATED
        info.external_attr = 0o644 << 16
        with open(full, "rb") as fh:
            zf.writestr(info, fh.read())
PY

  echo "Generado: $zip_path"
}

build_profile "native" "manifest.json" "8741"
build_profile "portable" "manifest.portable.json" "18741"

(
  cd "$out_dir"
  sha256sum \
    "algora-judge-bridge-native-${version}.zip" \
    "algora-judge-bridge-portable-${version}.zip" > SHA256SUMS
)

cat > "$out_dir/LEEME.txt" <<EOF
Paquetes de distribución — Algora Judge Bridge v${version}

- algora-judge-bridge-native-${version}.zip   → Algora nativo / desarrollo (http://127.0.0.1:8741)
- algora-judge-bridge-portable-${version}.zip → Algora portátil (http://127.0.0.1:18741)
- SHA256SUMS                                  → Sumas de verificación SHA-256

Comprobación de integridad:
  sha256sum -c SHA256SUMS

Nota: estos paquetes no incluyen extension/tests/. El puente permanece apagado por
defecto en Algora. Ensayo aislado G2 tras acreditar G1; producción tras G1, G2 y G3.
EOF

echo "Sumas SHA-256 escritas en: $out_dir/SHA256SUMS"
