#!/usr/bin/env bash
set -euo pipefail
export LC_ALL=C
umask 077

die() { echo "$*" >&2; exit 1; }
usage="Uso: $0 [v]MAYOR.MENOR.PARCHE[-pre][+meta] DIRECTORIO_NUEVO"
if [[ $# == 1 && $1 == --help ]]; then
    echo "$usage"
    exit 0
fi
[[ $# == 2 ]] || die "$usage"
version=${1#v}
num='(0|[1-9][0-9]*)'
pre="($num|[0-9]*[A-Za-z-][A-Za-z0-9-]*)"
meta='[A-Za-z0-9-]+'
[[ $version =~ ^$num\.$num\.$num(-$pre(\.$pre)*)?(\+$meta(\.$meta)*)?$ ]] || die "Versión SemVer inválida."
out=$(realpath -m -- "$2")
[[ ! -e $out && ! -L $2 ]] || die "El destino debe ser nuevo."
root=$(cd "$(dirname "$0")/.." && pwd)
cd "$root"
commit=$(git rev-parse --verify HEAD)
epoch=$(git show -s --format=%ct "$commit")
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT

# Sólo entradas de compilación versionadas. Ni dist/, target/, .env, ni
# archivos adicionales de public/ o resources/ deben entrar en los binarios.
git archive "$commit" -- backend/{pom.xml,mvnw,.mvn/wrapper/maven-wrapper.properties} \
    'backend/src/main/java/es/retolab/*.java' \
    backend/src/main/resources/{application.yml,catalogo-estimaciones-enunciado.json,catalogo-inicial.json,taxonomia-v1.json} \
    'backend/src/main/resources/db/migration/V*__*.sql' \
    frontend/{package.json,package-lock.json,index.html,tsconfig.json,vite.config.ts,public/algora.svg} \
    'frontend/src/*.ts' 'frontend/src/*.tsx' 'frontend/src/*.css' \
    runner/{server.py,sandbox.sh,editor_analysis.py,JavaAnalysis.java,debug_session.py,debug_guard.py,debug_gdb.py,debug.sh,Debug.java} scripts/start-release.sh \
    docs/{distribucion.md,editor-semantico.md,consolidacion-editor.md,depurador.md,THIRD-PARTY-NOTICES.md,guia-extension-juez-bridge.md} \
    .env.example compose.yaml LICENSE CHANGELOG.md | tar -xf - -C "$tmp"
[[ -z $(find "$tmp" -type l -print -quit) ]] || die "Entrada de compilación enlazada."
(cd "$tmp/backend" && ./mvnw -B -Dmaven.test.skip=true -Dproject.build.outputTimestamp="$epoch" package)
(cd "$tmp/frontend" && npm ci --no-fund --no-audit && npm run build)

name="algora-$version"
pkg="$tmp/$name"
mkdir -p "$pkg"/{backend,frontend,runner,scripts,docs}
install -m 644 "$tmp/backend/target/"*.jar "$pkg/backend/algora.jar"
install -m 644 "$tmp"/{.env.example,compose.yaml,LICENSE} "$pkg/"
install -m 644 "$tmp/runner/"{server.py,sandbox.sh,editor_analysis.py,JavaAnalysis.java,debug_session.py,debug_guard.py,debug_gdb.py,debug.sh,Debug.java} "$pkg/runner/"
install -m 644 "$tmp/frontend/dist/"{index.html,algora.svg} "$pkg/frontend/"
mkdir "$pkg/frontend/assets"
shopt -s nullglob
assets=("$tmp/frontend/dist/assets/"*.{js,css,woff2,woff})
[[ ${#assets[@]} -gt 0 ]] || die "El frontend no generó recursos."
install -m 644 "${assets[@]}" "$pkg/frontend/assets/"
for file in docs/{distribucion.md,editor-semantico.md,consolidacion-editor.md,depurador.md,THIRD-PARTY-NOTICES.md,guia-extension-juez-bridge.md} scripts/start-release.sh; do
    install -m 644 "$tmp/$file" "$pkg/$file"
done
# Licencias de las fuentes OFL redistribuidas en assets (exigidas por la OFL 1.1).
mkdir -p "$pkg/frontend/licenses"
install -m 644 "$tmp/frontend/node_modules/@fontsource-variable/manrope/LICENSE" \
    "$pkg/frontend/licenses/manrope-OFL.txt"
install -m 644 "$tmp/frontend/node_modules/@fontsource-variable/jetbrains-mono/LICENSE" \
    "$pkg/frontend/licenses/jetbrains-mono-OFL.txt"
# El JAR empaquetado debe contener los recursos imprescindibles de arranque.
jar tf "$pkg/backend/algora.jar" | grep -qx 'BOOT-INF/classes/taxonomia-v1.json' \
    || die 'El JAR no contiene taxonomia-v1.json.'
jar tf "$pkg/backend/algora.jar" | grep -qx 'BOOT-INF/classes/application.yml' \
    || die 'El JAR no contiene application.yml.'
chmod 755 "$pkg/scripts/start-release.sh"
{
    printf '# Algora %s\n\nRevisión: %s.\n\n' "$version" "$commit"
    cat "$tmp/CHANGELOG.md"
} > "$pkg/CHANGELOG.md"
(cd "$pkg" && find . -type f -print0 | sort -z | xargs -0 sha256sum) > "$tmp/internal-sums"
mv "$tmp/internal-sums" "$pkg/SHA256SUMS"
tar --sort=name --mtime="@$epoch" --owner=0 --group=0 --numeric-owner -C "$tmp" -czf "$tmp/$name.tar.gz" "$name"
(cd "$tmp" && sha256sum "$name.tar.gz" > SHA256SUMS)
mkdir -- "$out"
cp -- "$tmp/$name.tar.gz" "$tmp/SHA256SUMS" "$out/"
