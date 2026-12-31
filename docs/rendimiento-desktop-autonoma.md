# Informe de rendimiento — Algora Desktop autónoma

**Fecha de medición:** 31 de diciembre de 2026.  
**Entorno real:** Pop!_OS `26.04 LTS` (`Linux 7.3.9-76070309-generic x86_64`), sesión `COSMIC` / `wayland-1`, CPU `13th Gen Intel(R) Core(TM) i5-13420H` (12 hilos), `15 GiB` RAM, `libwebkit2gtk-4.1-0 2.52.6-0ubuntu0.26.04.2`, `libgtk-3-0t64 3.24.52-0ubuntu1`, `rustc 1.101.0`.  
**Binarios de producción medidos:**
- `desktop/tauri/target/release/algora`: **`6 824 760` bytes (`6,6 MB`)**.
- `desktop/tauri/target/release/algora-bridge-host`: **`474 792` bytes (`464 KB`)**.

> Las mediciones corresponden únicamente a Linux (Pop!_OS COSMIC/Wayland). Windows y macOS **no disponen todavía** de mediciones en sistema operativo real.

## 1. Comparativa AS-IS vs Electron PoC vs TO-BE (Tauri 2 producción)

Los datos de Brave AS-IS y Electron PoC proceden de la fase F1 ([`adr-motor-escritorio.md`](adr-motor-escritorio.md)); los datos de Tauri 2 producción se midieron directamente sobre los binarios release actuales con `frontend/dist` servido en `127.0.0.1` y `WAYLAND_DEBUG=client`.

| Métrica | Brave `--app` (AS-IS) | Electron PoC (F1) | Tauri 2 `algora` (producción) |
|---|---:|---:|---:|
| Tamaño binario/runtime | `491 MB` (ext. navegador) | `273 MB` | **`6,6 MB`** (`+464 KB` host NM) |
| Arranque en frío (`cold` → `/api/v1/services`) | `0,696 s` (perfil precargado/OS) | n/d (probe no emitió evento) | **`1,634 s`** |
| Arranque en caliente (`warm1` / `warm2`) | `5,650 s` / `5,618 s` | `0,793 s` / `0,876 s` | **`1,012 s` / `1,067 s`** |
| Memoria RSS (inicio en reposo) | `1 025,9 – 1 037,9 MB` | `815,4 – 823,5 MB` | **`385,1 – 386,5 MB`** |
| Memoria PSS (inicio en reposo) | `224,2 – 236,4 MB` | `284,1 – 292,1 MB` | **`177,7 – 178,8 MB`** |
| CPU en reposo (`warm1` / `warm2`) | `0,4 %` / `0,2 %` | `0,0 %` / `0,0 %` | **`0,0 %` / `0,0 %`** |
| Árbol de procesos | `12` | `8` | **`3`** |
| Supervivientes tras `SIGTERM` | **`3`** | `0` | **`0`** |
| `app_id` Wayland | `brave-127.0.0.1__-Algora` | `algora-electron-poc` | **`algora`** |
| Errores gráficos / críticos (`SIGSEGV`/`Gdk-CRITICAL`/`WebKit ERROR`) | — | — | **`0`** |

## 2. CPU y memoria sostenidos con CodeMirror 6 montado

En la PoC inicial (F1) se observó un pico transitorio de CPU inmediatamente tras montar el editor. Para verificar el comportamiento sostenido en el binario de producción (`algora`), se ejecutó la ruta `#/reto/116` con servidor local sintético y sonda `/bench-route.js` que confirmó:

- **Montaje real verificado:** `hasCm: true`, `cmContentLen: 59`, `CodeEditor-3eAOSNz-.js` y `PracticeScreen-B0t0oDXT.js` descargados y montados (`errors: []`, `title: "Espacio de práctica · Algora"`).
- **Tiempo hasta `/api/v1/services`:** `1,388 s`.
- **Cierre limpio:** `0` supervivientes tras `SIGTERM`; `app_id: ["algora"]`; `0` errores gráficos/críticos.

| Ventana temporal tras montaje CM6 | CPU media (%) | RSS total (MB) | PSS total (MB) | Procesos |
|---|---:|---:|---:|---:|
| `0 – 10 s` | `0,90 %` | `409,0` | `199,7` | `3` |
| `10 – 30 s` | `0,15 %` | `408,9` | `199,5` | `3` |
| `30 – 60 s` | **`0,07 %`** | **`408,9`** | **`199,5`** | **`3`** |

**Conclusión:** el consumo elevado puntual observado en F1 era estrictamente transitorio durante el render inicial. En reposo sostenido con CodeMirror 6 montado, el consumo cae a **`0,07 %` de CPU** y la memoria permanece estable (`408,9 MB` RSS / `199,5 MB` PSS sin crecimiento).

## 3. Latencia IPC y huella de `algora-bridge-host` (Native Messaging)

Medido directamente sobre `desktop/tauri/target/release/algora-bridge-host` conectado a un socket de dominio Unix privado (`0700`/`0600`) autenticado con token aleatorio (`0600`), con protocolo v1 (`HELLO` → `HELLO_ACK` → `BRIDGE_READY`) y **`100` muestras** por operación:

| Métrica | `PING → PONG` (ida y vuelta) | `WAKE_PENDING` (socket → stdout NM) |
|---|---:|---:|
| Mínimo | `0,025 ms` | `0,016 ms` |
| `p50` | **`0,039 ms`** | **`0,043 ms`** |
| `p95` | **`0,105 ms`** | **`0,112 ms`** |
| `p99` | **`0,617 ms`** | **`0,207 ms`** |
| Máximo | `0,887 ms` | `2,389 ms` |
| Media | `0,059 ms` | `0,072 ms` |

- **Huella de memoria de `algora-bridge-host` conectado:** **`2,46 MB` RSS / `0,58 MB` PSS**.
- **Objetivo del contrato:** latencia de despertar `< 5 ms` — cumplido con margen amplio (`p99 = 0,207 ms`).

## 4. Reducciones clave respecto al modo AS-IS (Brave `--app`)

- **RSS:** de `1 028 MB` a `385 MB` en inicio (**−62,5 %**) y `409 MB` con CodeMirror 6 montado (**−60,2 %**).
- **PSS:** de `226 MB` a `178 MB` en inicio (**−21,2 %**) y `200 MB` con CodeMirror 6 (**−11,5 %**).
- **Procesos:** de `12` a `3` (**−75 %**).
- **Supervivientes tras cerrar:** de `3` a `0`.
- **Arranque en caliente (`warm`):** de `5,6 s` a `1,0 s` (**−82 %**).
