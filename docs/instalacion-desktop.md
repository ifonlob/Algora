# Guía de instalación — Algora Desktop autónoma

Esta guía cubre la instalación, verificación de integridad y desinstalación limpia de **Algora Desktop** (shell autónomo Tauri 2 + host Native Messaging `es.algora.judge_bridge`).

> **Estado de certificación por plataforma:**
> - **Linux x86_64 (Pop!_OS 26.04 COSMIC/Wayland):** empaquetado determinista **verificado offline** (`.deb`, `AppDir`, SBOM CycloneDX 1.5 y `SHA256SUMS`); instalación global con `sudo dpkg -i` sobre el sistema anfitrión no ejecutada en esta fase.
> - **Windows 10/11 (WebView2):** **`SIN_CERTIFICAR_EN_SO_REAL`** (workflow preparatorio sin firma Authenticode ni instalador MSI/NSIS certificado).
> - **macOS 13+ (WKWebView):** **`SIN_CERTIFICAR_EN_SO_REAL`** (workflow preparatorio sin firma Developer ID, sin notarización ni `.dmg` certificado).
> - **No se publica ninguna release pública** ni se distribuyen binarios en tiendas en esta fase.

## 1. Requisitos del sistema (Linux)

| Requisito | Propósito |
|---|---|
| `libwebkit2gtk-4.1-0` | Motor de ventana autónoma WebKitGTK |
| `libgtk-3-0t64` (o `libgtk-3-0`) | Integración de ventana e iconos en el escritorio |
| `python3 (>= 3.10)` | Lanzador y gestión segura de configuración/servicios |
| `bubblewrap`, `gdb`, `gcc`, `g++` (recomendados) | Ejecución aislada y depuración educativa local |
| `python3-gi`, `gir1.2-gtk-4.0` (recomendados) | Diálogo gráfico `algora manage` |
| Navegador externo (opcional) | **Solo** para la integración autorizada con ¡Acepta el reto!; el uso local funciona **100 % offline con 0 navegadores** |

## 2. Verificación previa de integridad y SBOM

Antes de instalar cualquier artefacto candidato:

```sh
sha256sum --strict -c SHA256SUMS
```

El conjunto de artefactos Linux incluye:
- `algora-desktop_<version>_amd64.deb`: paquete Debian FHS.
- `algora-desktop-<version>-linux-x86_64.appdir.tar.gz`: árbol `Algora.AppDir` determinista (en entornos con `appimagetool` disponible puede generarse `.AppImage` mediante `--build-appimage`; en el equipo local `appimagetool`/`mksquashfs` no está instalado y el empaquetador falla de forma explícita si se solicita).
- `algora-desktop-<version>.cdx.json`: SBOM CycloneDX 1.5 JSON (componentes Cargo y npm de producción con transitivas y hashes, aplicaciones propias, y dependencias **directas** de `backend/pom.xml`; las gestionadas por el BOM de Spring Boot se marcan como `managed-by-spring-boot-bom` sin atribuirles la versión del `<parent>`).
- `SHA256SUMS`: sumas de verificación reproducibles.

## 3. Construcción reproducible desde código fuente (Linux)

```sh
cargo build --manifest-path desktop/tauri/Cargo.toml --release --locked --workspace
SOURCE_DATE_EPOCH=1700000000 python3 desktop/dist_pkg/linux_packages.py \
  --version 1.2.0-rc.1 \
  --algora-bin desktop/tauri/target/release/algora \
  --bridge-host-bin desktop/tauri/target/release/algora-bridge-host \
  --require-desktop-validate \
  --out ./dist-linux
```

## 4. Instalación y desinstalación en Linux

### 4.1. Paquete `.deb`

- Instalación: `sudo dpkg -i algora-desktop_<version>_amd64.deb` (si faltan dependencias: `sudo apt-get -f install`).
- Contenido FHS instalado:
  - `/usr/lib/algora-desktop/algora` y `/usr/lib/algora-desktop/algora-bridge-host`
  - `/usr/lib/algora-desktop/{algora.py, native_messaging.py, install, algora.desktop, algora.svg, 16..512.png, LICENSE, portable/activate.py}`
  - `/usr/bin/algora` (wrapper `/usr/bin/python3 -I`)
  - `/usr/share/applications/algora.desktop` (`StartupWMClass=algora`, `Icon=algora`)
  - `/usr/share/icons/hicolor/{16x16..512x512}/apps/algora.png` y `scalable/apps/algora.svg`
- Desinstalación limpia (conserva datos personales en `$XDG_CONFIG_HOME/algora-desktop` y `$XDG_DATA_HOME/algora-desktop`): `sudo dpkg -r algora-desktop`.

### 4.2. Uso mediante `Algora.AppDir`

```sh
tar -xzf algora-desktop-<version>-linux-x86_64.appdir.tar.gz
./Algora.AppDir/AppRun open
```

### 4.3. Kit de escritorio XDG (`desktop-kit.tgz`)

El kit `desktop-kit.tgz` generado por `desktop/package.py` sigue disponible para instalaciones XDG sin privilegios de administrador (`~/.local/share/algora-desktop`).

## 5. Procedimientos preparatorios (Windows y macOS)

El workflow manual `.github/workflows/desktop-packages.yml` compila y prueba `algora-policy` y `algora-bridge-host` en `windows-latest` y `macos-15`. **No** genera ni certifica instaladores finales MSI/NSIS ni `.app`/`.dmg` firmados/notarizados. No deben distribuirse a usuarios finales hasta completar pruebas reales en cada SO y firma oficial.
