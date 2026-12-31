# ADR — Selección del motor de escritorio autónomo para Algora

**Estado:** ACEPTADO — **Tauri 2** (`tauri 2.13.1`, Rust) seleccionado con base en las PoCs reales ejecutadas sobre Pop!_OS 26.04 COSMIC/Wayland (`Intel Raptor Lake-P`).
**Fecha:** 2026-12-31
**Contexto base:** `origin/develop` (`f791a5ae3ee61c97aa860207ee3cdce290b09e07`).

## 1. Problema

Algora Desktop actualmente lanza un navegador Chromium personal (`brave-browser`, `google-chrome`, `chromium`) con `--app=http://127.0.0.1:18741`. Esto acopla la identidad de ventana/dock al navegador, depende de la presencia y políticas de ese navegador, obliga a convivir con conceptos propios de navegador y ata la extensión MV3 a `content_algora.js` dentro de la misma ventana.

Necesitamos seleccionar un motor de escritorio autónomo, seguro, multiplataforma (Linux, Windows, macOS), accesible (WCAG 2.2 AA), mantenible y sin cromado de navegador web convencional.

## 2. Alternativas evaluadas

| Criterio | Tauri 2 (PoC medida) | Electron (PoC medida) | WebView nativo directo (GTK4 + WebKitGTK 6) | Chromium `--app` actual (AS-IS) |
|---|---|---|---|---|
| **Runtime gráfico** | WebKitGTK 4.1 (Linux), WebView2 (Win), WKWebView (macOS) | Chromium empaquetado idéntico en los 3 SO | WebKitGTK 6 (solo Linux; habría que mantener 3 backends UI distintos) | Navegador personal del usuario |
| **Lenguaje del shell** | Rust (seguridad de memoria, binario mínimo) | Node.js / JS | Python/C/Rust por plataforma | Python (`desktop/algora.py`) |
| **Tamaño del runtime / shell** | **`5,3 MB`** (binario release `strip`) | `273 MB` (`electron/dist`) | Reducido (usa librería del SO) | `491 MB` (`/opt/brave.com/brave`, externo) |
| **Consumo de RAM (PSS / RSS)** | **`196–202 MB` / `410–416 MB`** (`238 / 456 MB` con CodeMirror 6) | `284–295 MB` / `815–825 MB` (`332 / 835 MB` con CodeMirror 6) | Bajo | `224–236 MB` / `1026–1038 MB` |
| **Procesos del motor** | **`3`** | `8` | Bajo | `12` |
| **Consistencia entre SO** | Media (diferencias reales entre WebKitGTK, WebView2 y WKWebView) | Alta (mismo Blink/V8 en Linux/Win/macOS) | Baja (3 implementaciones separadas) | Alta solo entre Chromium |
| **Restricción de navegación** | `on_navigation` + `on_new_window` + CSP + `capabilities` mínimas | `will-navigate` + `setWindowOpenHandler` + `webRequest.onBeforeRequest` + `sandbox: true` | Requiere código propio por SO | `--proxy-server` + `--proxy-bypass-list` |
| **Independencia del navegador personal** | Total | Total | Total | **Nula** |
| **Gestión de procesos auxiliares** | Rust (`std::process`, `Command`, sidecars) + plugin single-instance | Node.js (`child_process`) + `requestSingleInstanceLock` | Propia por SO | Python (`pidfd`/proc) |
| **Reproducibilidad y dependencias host** | Requiere `rustc`/`cargo` + `webkit2gtk-4.1` en Linux | Solo `npm` en build; descarga Chromium fijado | Requiere `libwebkitgtk-6.0` + PyGObject por SO | Requiere navegador preinstalado |
| **Licencias** | Apache-2.0 / MIT | MIT (Chromium BSD) | LGPL / varias | Depende del navegador |

## 3. Análisis específico de motores WebView en Tauri 2

El frontend React 19 + CodeMirror 6 (sin WASM, sin Web Workers, sin WebGL) se ejecutará sobre tres motores distintos:

1. **Linux — WebKitGTK 4.1 (`libwebkit2gtk-4.1 2.52.6`):**
   - Verificado en real sobre Pop!_OS 26.04 LTS (`COSMIC`, `wayland-1`, `Intel Raptor Lake-P`): `stderr` limpio vacío (**0 errores EGL/GBM/DMA-BUF/GTK/WebKit**), sin necesidad de `WEBKIT_DISABLE_DMABUF_RENDERER=1`.
   - `xdg_toplevel.set_app_id` propio emitido correctamente.
   - CodeMirror 6 (`.cm-editor`), `<dialog>`, `localStorage` y `navigator.clipboard` operativos.
   - **Nota sobre `window.open`:** WebKitGTK bloquea `window.open()` sin gesto humano antes de invocar `on_new_window`; en Fase 2 debe verificarse el clic humano sobre enlaces `target="_blank"` y su delegación al navegador externo elegido.
2. **Windows — WebView2 (Edge Chromium):**
   - Motor Chromium evergreen; muy alta compatibilidad con CodeMirror 6, ARIA y portapapeles. Requiere comprobar presencia/instalación del runtime WebView2 en el instalador. No probado todavía en Windows real.
3. **macOS — WKWebView:**
   - Motor WebKit moderno; comportamiento de `localStorage`, foco de teclado y atajos `Cmd` vs `Ctrl` pendiente de probar en macOS real.

## 4. Resultados de las PoCs reales (Pop!_OS 26.04, COSMIC, Wayland, Intel Raptor Lake-P)

| Motor / escenario | Arranque hasta `/api/v1/services` | RAM RSS (árbol) | RAM PSS (árbol) | CPU reposo (5 s) | Procesos | Supervivientes tras `SIGTERM` + 0,5 s | `xdg_toplevel.set_app_id` | Tamaño runtime en disco |
|---|---|---|---|---|---|---|---|---|
| **Brave `--app` (AS-IS) · cold** | `0,696 s` | `1037,9 MB` | `236,4 MB` | `0,80 %` | `12` | `3` | `brave-127.0.0.1__-Algora` | `491 MB` (`/opt/brave.com/brave`, externo) |
| **Brave `--app` (AS-IS) · warm1** | `5,650 s` | `1025,9 MB` | `224,2 MB` | `0,40 %` | `12` | `3` | `brave-127.0.0.1__-Algora` | `491 MB` |
| **Brave `--app` (AS-IS) · warm2** | `5,618 s` | `1028,4 MB` | `226,0 MB` | `0,20 %` | `12` | `3` | `brave-127.0.0.1__-Algora` | `491 MB` |
| **Electron PoC · cold** *(limpio)* | `0,768 s` | `824,6 MB` | `295,3 MB` | `0,20 %` | `8` | `0` | `algora-electron-poc` | `273 MB` (`electron/dist`) |
| **Electron PoC · warm1** | `0,793 s` | `823,5 MB` | `292,1 MB` | `0,00 %` | `8` | `0` | `algora-electron-poc` | `273 MB` |
| **Electron PoC · warm2** | `0,876 s` | `815,4 MB` | `284,1 MB` | `0,00 %` | `8` | `0` | `algora-electron-poc` | `273 MB` |
| **Electron PoC · `#/reto/116` (CodeMirror 6)** | `1,168 s` | `834,5 MB` | `331,8 MB` | `0,20 %` | `8` | `0` | `algora-electron-poc` | `273 MB` (`electron/dist`) |
| **Tauri 2 PoC · cold** | `1,756 s` | `415,8 MB` | `201,7 MB` | `0,00 %` | `3` | `0` | `algora-tauri2-poc` | `5,3 MB` (binario release `strip`) |
| **Tauri 2 PoC · warm1** | `1,346 s` | `410,3 MB` | `195,9 MB` | `0,00 %` | `3` | `0` | `algora-tauri2-poc` | `5,3 MB` |
| **Tauri 2 PoC · warm2** | `1,014 s` | `412,0 MB` | `196,7 MB` | `0,00 %` | `3` | `0` | `algora-tauri2-poc` | `5,3 MB` |
| **Tauri 2 PoC · `#/reto/116` (CodeMirror 6)** | `1,431 s` | `456,1 MB` | `238,3 MB` | `8,96 %`* | `3` | `0` | `algora-tauri2-poc` | `5,3 MB` |

*Notas metodológicas:*
- La primera ejecución `cold` de Electron del lote inicial sufrió una carrera de cierre de un subproceso auxiliar al vencer el primer `timeout` de `api_services` (`null`, delta CPU negativo por conjuntos distintos de PIDs); se corrigió la métrica por PID y se repitió en frío limpio con perfil XDG temporal.
- Las 3 repeticiones de Brave `--app` dejaron 3 subprocesos vivos a los `0,5 s` de `SIGTERM` (que finalizaron posteriormente; comprobación posterior confirmó 0 procesos residuales).
- En Tauri 2 sobre Pop!_OS 26.04 (`webkit2gtk-4.1 2.52.6`, `gtk+-3.0 3.24.52`, `Intel Raptor Lake-P`, COSMIC/Wayland), `stderr` sin `WAYLAND_DEBUG` estuvo **completamente vacío** (0 errores EGL/GBM/DMA-BUF/GTK/WebKit). No fue necesario activar `WEBKIT_DISABLE_DMABUF_RENDERER=1`.
- El `8,96 %` de CPU observado en la sonda `cm_editor_real` de Tauri 2 se midió inmediatamente tras montar CodeMirror 6 (ventana de 5 s); debe revalidarse en reposo prolongado y durante edición real en Fase 13.
- Tanto Tauri 2 como Electron emitieron `xdg_toplevel.set_app_id` propio (nombre de paquete en las PoC); en la app final se fijará explícitamente `es.algora.desktop` / `algora`.

### Comprobaciones funcionales y de seguridad de la PoC Tauri 2

Verificadas en ejecución real sobre COSMIC/Wayland (`tauri 2.13.1`, `tauri-plugin-single-instance 2.5.5`, `webkit2gtk-4.1 2.52.6`, sin `core` expuesto al renderer, sirviendo `frontend/dist` real):

- Vista principal (`Inicio · Algora`, `rootLen: 5117`) y vista de práctica (`#/reto/116`, `Espacio de práctica · Algora`, `rootLen: 25531`) montadas correctamente.
- **Editor CodeMirror 6 (`.cm-editor`) montado:** `hasCm: true`.
- APIs web disponibles: `localStorage` (`ok`), `HTMLDialogElement` (`true`), `navigator.clipboard` (`true`).
- Aislamiento de capacidades: `tauriGlobalLeak: false`.
- Restricción de navegación y ventanas:
  - Navegación `<a>` hacia `https://example.invalid/blocked` → bloqueada por `on_navigation` (`nav_blocked`).
  - `window.open('https://aceptaelreto.com/problem/statement.php?id=116', '_blank')` y `window.open('https://example.invalid/', '_blank')` → devueltos `null` (`extPopupNull: true`, `blockedPopupNull: true`). Sin gesto humano, WebKitGTK bloquea `window.open()` antes de invocar `on_new_window`.
- Limpieza de procesos: `0` supervivientes a `0,5 s` de `SIGTERM` en todas las ejecuciones.

### Comprobaciones funcionales y de seguridad de la PoC Electron

Verificadas en ejecución real sobre COSMIC/Wayland (`contextIsolation: true`, `sandbox: true`, `nodeIntegration: false`, `webSecurity: true`, `devTools: false`, sirviendo `frontend/dist` real):

- Vista principal (`Algora · Práctica de programación`, `rootLen: 4269`) y vista de práctica (`#/reto/116`, `Espacio de práctica · Algora`, `rootLen: 25551`) montadas correctamente.
- **Editor CodeMirror 6 (`.cm-editor`) montado:** `hasCm: true`.
- APIs web disponibles: `localStorage` (`ok`), `HTMLDialogElement` (`true`), `navigator.clipboard` (`true`).
- Aislamiento Node: `typeof require === 'undefined'` (`nodeLeak: false`).
- Restricción de navegación y ventanas:
  - `window.open('https://aceptaelreto.com/problem/statement.php?id=116', '_blank')` → devuelto `null` y registrado evento `external_open_delegated`.
  - `window.open('https://example.invalid/', '_blank')` → devuelto `null` y registrado evento `popup_blocked`.
  - Navegación `<a>` hacia `https://example.invalid/blocked` → bloqueada por `will-navigate` (`nav_blocked`).
- Limpieza de procesos: `0` supervivientes a `0,5 s` de `SIGTERM` en todas las ejecuciones.

## 5. Compatibilidad con requisitos de Algora

- **Compatibilidad del frontend:** el inventario estático de `frontend/src/` confirma ausencia de WebAssembly, Web Workers, Service Workers, WebGL y APIs de archivos experimentales. Las APIs usadas son `fetch` JSON, `AbortController`, `localStorage`/`sessionStorage`, `<dialog>`, `navigator.clipboard.writeText`, `Blob` y CodeMirror 6.
- **Depurador educativo y runner:** permanecen en el backend Java/Python (`127.0.0.1:18741` / `127.0.0.1:28742`). El motor gráfico solo renderiza la UI y envía peticiones locales autenticadas.
- **Aislamiento de red:** el motor de escritorio **no** necesita acceso a `aceptaelreto.com` ni a `code.jquery.com`; esos orígenes se consumen exclusivamente en el navegador personal elegido por el usuario.

## 6. Decisión adoptada (`ACEPTADO — Tauri 2`)

- **Se adopta Tauri 2** (`tauri 2.13.1`, Rust) como motor de escritorio autónomo de Algora por superar claramente a Electron y a Brave `--app` en huella de distribución (**`5,3 MB`** frente a `273 MB` / `491 MB`, **~51× menor** que Electron), consumo de memoria (**`196–238 MB` PSS / `410–456 MB` RSS** frente a `284–332 MB` / `815–835 MB` en Electron y `1026–1038 MB` RSS en Brave) y número de procesos (**`3`** frente a `8` / `12`), con arranque estable (`1,0–1,8 s`), cero errores Wayland/DMA-BUF en Pop!_OS 26.04 COSMIC/Intel, CodeMirror 6 montado (`hasCm: true`), bloqueo de navegación verificado y `0` procesos supervivientes al cerrar.
- **Puntos de vigilancia obligatorios en Fases 2 y 13:**
  1. Verificar la CPU en reposo prolongado de CodeMirror 6 (`8,96 %` observado en los primeros 5 s tras montar `.cm-editor` en Tauri 2 frente a `0,20 %` en Electron).
  2. Verificar clics humanos reales en enlaces `target="_blank"`, foco/teclado WCAG 2.2 AA en `<dialog>` y lector de pantalla Orca sobre WebKitGTK 4.1.
  3. Validar compilación y ejecución en Windows (WebView2) y macOS (WKWebView) cuando haya runners o hardware real; hasta entonces constarán como no certificados.
- **Electron** queda documentado como respaldo viable si apareciera una regresión grave de accesibilidad o CPU en WebKitGTK 4.1.
- **WebView nativo directo (GTK4/WebKitGTK 6)** y **Chromium `--app` (AS-IS)** se descartan como arquitectura objetivo.
