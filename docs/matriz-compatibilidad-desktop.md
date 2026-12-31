# Matriz de compatibilidad — Algora Desktop autónoma

**Fecha de verificación:** 31 de diciembre de 2026.  
**Base verificada:** `origin/develop` (`337331eafcfc51e372883243c86dabdba73fb70e`) + pruebas locales de esta PR.

## 1. Leyenda de estados

- **`CERTIFICADO`:** compilado y verificado directamente en el sistema operativo o navegador real con pruebas automatizadas y/o interactivas registradas.
- **`COMPATIBLE`:** arquitectura soportada por contrato (familia Chromium MV3 / rutas de manifiesto Native Messaging), pendiente de verificación directa en binario real en este entorno.
- **`EXPERIMENTAL`:** soporte parcial o dependiente de APIs/empaquetado en evolución (p. ej. Gecko/Firefox o navegadores Chromium secundarios sin prueba directa).
- **`SIN_CERTIFICAR_EN_SO_REAL`:** procedimientos/configuración preparados o planificados, pero **no ejecutados ni certificados** en un sistema operativo real.

## 2. Entorno real verificado (Linux)

| Componente | Versión exacta observada |
|---|---|
| Sistema operativo | Pop!_OS `26.04 LTS` (`Linux 7.3.9-76070309-generic x86_64`) |
| Escritorio y sesión | `COSMIC` sobre `wayland` (`WAYLAND_DISPLAY=wayland-1`) |
| CPU / Memoria | 13th Gen Intel Core `i5-13420H` (12 hilos) · `15 GiB` RAM |
| WebKitGTK / GTK | `libwebkit2gtk-4.1-0 2.52.6-0ubuntu0.26.04.2` · `libgtk-3-0t64 3.24.52-0ubuntu1` · `libsoup-3.0-0 3.6.6-1ubuntu0.3` |
| Aislamiento y depuración | `bubblewrap 0.11.1-1ubuntu0.3` · `gdb 17.1-2ubuntu1` |
| Lector de pantalla | `orca 50.3-0ubuntu0.1` (instalado; prueba manual pendiente) |
| Compiladores / Run-times | `openjdk 21.0.13.1` · `mvn 3.9.12` · `node v24.24.0` · `python3 3.14.4` · `rustc 1.101.0` · `cargo 1.101.0` · `gcc/g++ 15.2.0` |

## 3. Matriz por sistema operativo

| Sistema operativo | Uso local 100 % offline (0 navegadores) | Shell autónomo Tauri 2 + `algora-bridge-host` | Estado |
|---|---|---|---|
| **Linux x86_64 — Pop!_OS 26.04 COSMIC/Wayland** | Verificado (`window_command` sin navegadores; `algora` arranca con `app_id="algora"`) | Binarios release compilados (`6,6 MB` y `464 KB`), IPC Unix `0600` y E2E real verificados | **`CERTIFICADO`** |
| **Linux x86_64 — Ubuntu 24.04 (GitHub Actions CI)** | Verificado en CI (backend, frontend, MV3, runner, desktop Python, Rust `algora-policy` + `algora-bridge-host`) | Pruebas unitarias y empaquetado determinista en CI (sin compositor Wayland real) | **`COMPATIBLE`** |
| **Windows 10 / 11 (WebView2)** | No ejecutado en Windows real | Pendiente de build y pruebas en runner Windows real (named pipes / Registro `NativeMessagingHosts`) | **`SIN_CERTIFICAR_EN_SO_REAL`** |
| **macOS 13+ (WKWebView)** | No ejecutado en macOS real | Pendiente de build y pruebas en runner macOS real (`.app`/`.dmg` y firma/notarización) | **`SIN_CERTIFICAR_EN_SO_REAL`** |

## 4. Matriz por navegador externo (integración con ¡Acepta el reto!)

Algora Desktop **no utiliza** el navegador personal del usuario para renderizar su interfaz ni lee cookies, historiales ni perfiles privados. El navegador externo se usa únicamente para la sesión legítima en ¡Acepta el reto! y la extensión `Algora Judge Bridge` (MV3).

| Navegador | Familia | Versión real en entorno | Extensión MV3 / Native Messaging | Estado |
|---|---|---|---|---|
| **Brave** | Chromium | `159.1.101.68` | `popup-ui.spec.mjs`, `bridge-mv3.spec.mjs` y piloto previo G2-A/A+/A++ | **`CERTIFICADO`** |
| **Google Chrome** | Chromium | `159.0.8154.112` | Matriz real previa y contrato MV3 (`nativeMessaging` en manifiesto portátil) | **`CERTIFICADO`** |
| **Chromium / Chrome for Testing** | Chromium | `160.0.8195.19` | `popup-ui`, `codemirror3-contract`, `bridge-mv3`, `desktop-wizard-a11y`, `real-bridge-contract` | **`CERTIFICADO`** |
| **Microsoft Edge** | Chromium | Ausente en este equipo | Ruta `NativeMessagingHosts` definida en `desktop/native_messaging.py` | **`COMPATIBLE`** |
| **Vivaldi** | Chromium | Ausente en este equipo | Ruta `NativeMessagingHosts` definida; pendiente de verificación real | **`EXPERIMENTAL`** |
| **Opera** | Chromium | Ausente en este equipo | Ruta `NativeMessagingHosts` definida; pendiente de verificación real | **`EXPERIMENTAL`** |
| **Mozilla Firefox** | Gecko | `162.0.2` | Instalado en el sistema; empaquetado WebExtensions Gecko y `nativeMessaging` no certificados | **`EXPERIMENTAL`** |

## 5. Limitaciones conocidas

- Las integraciones `lookup` (`/ws/submission/{id}`) y `receipt` (G2-B, recibos Ed25519) permanecen **desactivadas** (`lookup=false`, `receipt=false`, issue `#136` abierta).
- Ningún navegador ausente en este equipo (Edge, Vivaldi, Opera) ni los sistemas Windows/macOS se declaran certificados hasta disponer de ejecución real verificada.
- En Linux, `clangd` no estaba instalado globalmente en el `PATH` del host durante esta verificación; el entorno de escritorio personal empaqueta su propio `JDK 17` y `clangd 20` en su ruta de destino (sin alterarse en esta PR).
