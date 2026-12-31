# Arquitectura de Algora Desktop autónoma (AS-IS y TO-BE)

**Estado:** Fase 0 — línea base verificada sobre `origin/develop` (`f791a5ae3ee61c97aa860207ee3cdce290b09e07`) tras la integración de la PR `#217`.  
**Documentos relacionados:** [ADR del motor de escritorio](adr-motor-escritorio.md), [ADR de comunicación con la extensión (Native Messaging)](adr-comunicacion-extension-native-messaging.md), [Modelo de amenazas](modelo-amenazas-desktop-autonoma.md), [Matriz de trazabilidad](matriz-trazabilidad-desktop-autonoma.md), [Guía de la extensión Judge Bridge](guia-extension-juez-bridge.md) y [Autorización y operación del juez oficial](juez-oficial-autorizacion-y-operacion.md).

## 1. Propósito y principio rector

Esta especificación define la transición de Algora Desktop desde una ventana Chromium en modo aplicación (`--app`) gestionada por el lanzador Python actual hacia una **aplicación de escritorio autónoma, independiente del navegador personal del usuario**, manteniendo intactas las garantías de seguridad, aislamiento, integridad y cumplimiento del operador de ¡Acepta el reto!.

El principio rector es:

> **Aplicación autónoma, navegador externo elegible, credenciales aisladas, vinculación autorizada, sesiones temporales, reconexión transparente y revocación efectiva.**

## 2. Arquitectura AS-IS (verificada en `f791a5a`)

En la arquitectura vigente, Algora Desktop reutiliza el binario del navegador del usuario (`brave-browser`, `google-chrome`, `chromium` o `chromium-browser`) para representar la interfaz web servida por Spring Boot en `http://127.0.0.1:18741`.

```mermaid
flowchart LR
  subgraph Host["Equipo del usuario (Pop!_OS / Linux)"]
    Launcher["desktop/algora.py (GTK4 mantenimiento)"]
    Browser["Navegador personal en modo --app (perfil Algora aislado)"]
    Ext["Extensión MV3 Algora Judge Bridge"]
    Backend["Spring Boot API + static UI (:18741)"]
    Runner["Runner aislado bwrap/systemd-run (:28742)"]
    PG["PostgreSQL 17 Docker (:58435)"]
  end
  Judge["aceptaelreto.com (HTTPS 443)"]

  Launcher -->|"Arranca y vigila"| PG
  Launcher -->|"Arranca con flags G1"| Backend
  Backend -->|"Ejecución sandbox"| Runner
  Backend -->|"JDBC"| PG
  Launcher -->|"--app=http://127.0.0.1:18741"| Browser
  Browser -->|"HTTP localhost + X-RetoLab: 1"| Backend
  Ext -->|"content_algora.js (wake / auto-pair)"| Browser
  Ext -->|"fetch loopback + Origin chrome-extension://"| Backend
  Browser -->|"Sesión humana del juez"| Judge
```

### 2.1. Acoplamientos observados en AS-IS

1. **Acoplamiento de renderizado e identidad (`desktop/algora.py`):**
   - `APP_IDS` incluye `algora`, `chrome-127.0.0.1__-Algora`, `brave-127.0.0.1__-Algora` y `chromium-127.0.0.1__-Algora`.
   - En Wayland/COSMIC el compositor recibe el `app_id` que emite el navegador (por ejemplo `brave-127.0.0.1__-Algora`), obligando a mantener entradas `.desktop` específicas por navegador y a depender del motor del navegador para el dock y el icono.
   - El perfil `profile/Algora` se lanza con `--proxy-server=socks5://127.0.0.1:0` y `--proxy-bypass-list=<-loopback>;http://127.0.0.1:18741;https://aceptaelreto.com:443;https://code.jquery.com:443`, acoplando el filtrado de red del UI local con el tráfico hacia el juez.
2. **Acoplamiento de despertar y emparejamiento automático (`extension/src/content_algora.js`):**
   - `content_algora.js` solo se inyecta en `http://127.0.0.1:18741/*` (perfil portátil) o `http://127.0.0.1:5173/*` y `http://127.0.0.1:8741/*` (perfil nativo).
   - Cuando Algora deja de ejecutarse dentro del navegador personal, `content_algora.js` nunca recibe los eventos `algora:judge-bridge-wake` ni `algora:judge-bridge-auto-pair` despachados por `frontend/src/JudgeActions.tsx`.
   - El `service_worker.js` de MV3 se suspende tras ~30 s de inactividad; sin `content_algora.js`, tampoco recibe señales directas desde la UI de escritorio.
3. **Acoplamiento de la gestión de extensión (`desktop/algora.py`):**
   - La acción `bridge` abre `--new-window http://127.0.0.1:18741/#/ajustes` porque el popup MV3 exige una ventana con barra de extensiones.
4. **Capacidades backend e invariantes vigentes (`JudgeBridgeSecurity`, `JudgeBridgeFilter`, `LocalApiFilter`):**
   - `LocalApiFilter` exige `Host` único `127.0.0.1:<puerto>`, `Origin` local (o ausente), `Sec-Fetch-Site` (`same-origin`/`none`), ausencia de `X-RetoLab-Bridge` y cabecera `X-RetoLab: 1` en mutaciones.
   - `JudgeBridgeFilter` exige `Host: 127.0.0.1:18741`, `Origin: chrome-extension://<id>`, `Sec-Fetch-Site: none`, `Sec-Fetch-Mode: cors`, `Sec-Fetch-Dest: empty`, ausencia de `Cookie`/`Transfer-Encoding`/`Content-Encoding`, y cuerpo acotado.
   - `JudgeBridgeSecurity` (PR `#217`) mantiene `PAIRING_TTL = 90 s`, `SESSION_IDLE_TTL = 10 min`, `SESSION_ABSOLUTE_TTL = 30 min`, `autoPairBlockedByManualRevoke` en memoria y doble compuerta fail-closed con el manifiesto `g1.json` y su SHA-256 fijado.
   - **`lookup=false`**, **`receipt=false`** y **G2-B desactivada** (`#136` abierta).

### 2.2. Inventario técnico del frontend (verificado en `frontend/package.json` y `frontend/src/`)

- **Stack:** React `19.3.1`, TypeScript `7.0.2`, Vite `8.4.2`, CodeMirror `6` (`@codemirror/view 6.44.2`, `autocomplete`, `commands`, `lang-cpp`, `lang-java`, `language`, `lint`), `@uiw/react-codemirror 4.25.14`, `diff 8.0.4`, `lucide-react 1.91.0`, fuentes locales `@fontsource-variable/jetbrains-mono` y `manrope`.
- **APIs web utilizadas:** `fetch` (REST JSON local con `cache: 'no-store'`), `AbortController`, `localStorage`, `sessionStorage`, `<dialog>` HTML nativo, `navigator.clipboard.writeText`, `Blob` + `URL.createObjectURL` para descargas, `window.open('about:blank', '_blank')` (solo reserva D+) y eventos DOM `algora:judge-bridge-wake` / `algora:judge-bridge-auto-pair` / `algora:judge-bridge-paired`.
- **APIs complejas ausentes:** **0 usos de WebAssembly, Web Workers, Service Workers, WebGL, WebRTC, WebSockets ni `showOpenFilePicker`/`showSaveFilePicker`**.
- **Consecuencia:** tanto WebKitGTK/WebView2/WKWebView (Tauri 2) como Chromium (Electron) cubren en principio el inventario API del frontend; la verificación real con CodeMirror 6, `<dialog>`, foco/teclado WCAG y portapapeles se evalúa en el [ADR del motor de escritorio](adr-motor-escritorio.md).

## 3. Arquitectura TO-BE (objetivo de la misión)

Algora se separa en **cuatro fronteras independientes**:

```mermaid
flowchart LR
  subgraph OS["Equipo del usuario"]
    subgraph App["Algora Desktop (app autónoma, es.algora.desktop)"]
      Shell["Ventana nativa sin barra web + Lock instancia única"]
      UI["UI React 19 + CodeMirror 6 (solo origen 127.0.0.1:18741)"]
      Supervisor["Supervisor de servicios locales"]
      NMHost["algora-bridge-host (Native Messaging)"]
    end
    subgraph LocalSvc["Servicios locales aislados"]
      Backend["Spring Boot API (:18741)"]
      Runner["Runner bwrap/systemd-run (:28742)"]
      PG["PostgreSQL 17 (:58435)"]
    end
    subgraph ExtBrowser["Navegador personal elegido (Brave / Chrome / Edge / ...)"]
      Ext["Extensión MV3 Algora Judge Bridge"]
      Tab["Pestaña oficial de aceptaelreto.com"]
    end
  end
  Judge["aceptaelreto.com (HTTPS 443)"]

  Shell --> UI
  UI -->|"HTTP loopback + X-RetoLab: 1"| Backend
  Supervisor -->|"Arranca / drena / detiene"| PG
  Supervisor -->|"Arranca / drena / detiene"| Backend
  Backend --> Runner
  Backend --> PG
  NMHost <-->|"Socket Unix 0600 (SO_PEERCRED) / Named Pipe"| Backend
  Ext <-->|"Native Messaging stdin/stdout (4B LE JSON)"| NMHost
  Ext -->|"Content scripts aislados"| Tab
  Tab <-->|"Sesión humana del juez"| Judge
```

### 3.1. Servicios locales, puertos y fronteras de confianza

| Componente | Dirección / canal | Identidad y control de acceso | Notas |
|---|---|---|---|
| Ventana Algora Desktop | `http://127.0.0.1:18741` (embebido o loopback) | Origen único permitido; `will-navigate`/`on_navigation` bloquean todo origen externo; sin barra URL ni DevTools en release | Enlaces externos legítimos se abren en el navegador elegido por el usuario |
| Backend Spring Boot | `127.0.0.1:18741` | `LocalApiFilter` (`Host`, `Origin`, `Sec-Fetch-Site`, `X-RetoLab: 1`) y `JudgeBridgeFilter` | Sirve API y assets compilados; mantiene `lookup=false` y `receipt=false` |
| Runner aislado | `127.0.0.1:28742` | `bwrap` + `systemd-run` + cgroups v2, sin red, límites CPU/RAM/PIDs | Solo accesible desde el backend |
| PostgreSQL 17 | `127.0.0.1:58435` | Secreto aleatorio en `config/installation`, comprobación de identidad del clúster | Sin exposición externa |
| Host Native Messaging | `$XDG_RUNTIME_DIR/algora-desktop/bridge.sock` (`0600`) | `SO_PEERCRED` (UID == usuario actual) en Linux/macOS; Named Pipe con DACL en Windows; `allowed_origins` estricto por navegador | Detalle completo en [ADR de comunicación](adr-comunicacion-extension-native-messaging.md) |
| Navegador personal | Externo al runtime de Algora | El usuario elige qué navegador compatible instala la extensión y mantiene la sesión en ¡Acepta el reto! | Algora no lee cookies, contraseñas ni historial |

### 3.2. Separación entre niveles de estado y autorización

1. **Autorización persistente de vinculación** (`installationId`, `extensionId`, `browserId`, estado `ACTIVE` | `REVOKED_MANUAL`): reside en configuración privada `0600` y sobrevive a reinicios del equipo y de la aplicación. Una revocación manual impide el auto-emparejamiento hasta una nueva autorización expresa del usuario.
2. **Sesión operativa temporal** (`SESSION_IDLE_TTL = 10 min`, `SESSION_ABSOLUTE_TTL = 30 min`, `pairEpoch`, `nonce` de un solo uso): emitida únicamente cuando la autorización persistente y G1 están activas. Puede rotarse automáticamente sin volver a pedir código de emparejamiento si no existe revocación manual ni cambio de navegador/perfil/espacio de trabajo.
3. **Sesión de ¡Acepta el reto!**: gestionada íntegramente por el navegador personal del usuario. Algora nunca recibe ni almacena cookies, tokens ni contraseñas del juez.

## 4. Invariantes no negociables que deben preservarse

- `lookup=false` y `receipt=false`; G2-B permanece desactivada (`#136` abierta).
- Una acción expresa del usuario por cada envío al juez; cero envíos masivos o desatendidos.
- Cero reintentos automáticos de envío al juez.
- Cero acceso a cookies, credenciales, contraseñas o historial del navegador personal.
- Emparejamiento fail-closed, no resurrección tras revocación manual (invariantes de la PR `#217`, mutantes `M107–M110`).
- Conservación integral de `M1–M110` y adición de mutantes nuevos (`M111+`) para navegación restringida, ciclo de vida, Native Messaging y revocación persistente.
- Arranque y funcionamiento 100 % local aunque no exista ningún navegador compatible instalado, sin extensión o sin conexión a Internet.
- Preservación de editor semántico (Java/C/C++), depurador educativo (GDB/MI y JDI/JDWP), catálogo, motor adaptativo (BKT/Elo/FSRS-7/Híbrido), copias privadas y accesibilidad WCAG 2.2 AA.

## 5. Riesgos de migración y plan incremental

| Riesgo | Impacto | Mitigación |
|---|---|---|
| Diferencias WebKitGTK 4.1 vs Chromium (renderizado Intel Wayland, foco `<dialog>`, IME, CodeMirror 6) | Alto | Comparar PoCs reales en COSMIC/Wayland antes de fijar motor ([ADR motor](adr-motor-escritorio.md)) |
| Ampliación del permiso `nativeMessaging` en MV3 | Alto | Autorización expresa de la usuaria obtenida; borrador de comunicación previa al operador (§4 de la autorización `2026-12-31`) incluido en el ADR antes de distribución pública |
| Persistencia incompleta de `autoPairBlockedByManualRevoke` tras reinicio de JVM | Alto | Persistir estado `REVOKED_MANUAL` en BD/archivo `0600` atómico en Fase 5 |
| Procesos huérfanos (Java/runner/DB/host NM) al cerrar abruptamente | Medio | Supervisión con `pidfd`/signal groups + drenado seguro + `close-pending` |
| Pérdida de datos personales al migrar desde instalación actual (`stage_3afdbbe079d62208`) | Crítico | Copia cifrada previa verificada, restauración ensayada y rollback inmediato a `f791a5a` |

### Plan de entrega por PRs focalizadas sobre `develop`

1. **PR Fase 0+1+5 (este worktree):** arquitectura AS-IS/TO-BE, ADR de motor con PoCs reales, ADR de Native Messaging, modelo de amenazas y matriz de trazabilidad.
2. **PR Fase 2:** shell autónomo de escritorio (identidad `es.algora.desktop`, icono, single-instance, bloqueo estricto de navegación, supervisión de servicios locales, arranque offline sin navegadores).
3. **PR Fase 3+4+7:** selector de navegador externo (niveles `certificado` / `compatible` / `experimental` / `no compatible`), asistente inicial accesible y UX integrada en Ajustes.
4. **PR Fase 5+6:** host `algora-bridge-host`, protocolo Native Messaging v1, persistencia de vinculación/revocación, migración controlada de `extension/src/`, matriz de 19 escenarios de reconexión.
5. **PR Fase 8+10+11+12+13:** regresión integral, endurecimiento adversarial, nuevos mutantes `M111+`, benchmarks AS-IS vs TO-BE, accesibilidad WCAG 2.2 AA y matriz de compatibilidad.
6. **PR Fase 9:** empaquetado Linux (`.deb` + AppImage), procedimientos/workflows reproducibles Windows y macOS, SBOM, SHA-256 y guías operativas (sin publicación pública ni firmas inventadas).
7. **Fase 14+15:** auditoría independiente final sobre el SHA definitivo, copia verificada de `stage_3afdbbe079d62208`, actualización de la instalación personal con rollback probado y cierre de entregables.

## 6. Estrategia de rollback

1. La instalación actual `f791a5a` (`committed.json` → `stage_3afdbbe079d62208`, custodia en `~/.local/share/algora-desktop-custody/f791a5a/`) se conserva intacta hasta certificar la nueva versión.
2. Los datos de PostgreSQL (`stage_3afdbbe079d62208`) y las dos copias cifradas existentes no se eliminan ni se reescriben destructivamente.
3. Antes de conmutar la instalación personal en Fase 15 se genera una nueva copia verificada y se comprueba la restauración.
4. Si la versión autónoma falla tras la conmutación, el rollback consiste en: (a) detener servicios de la nueva app, (b) desregistrar únicamente el manifiesto Native Messaging de Algora (sin tocar perfiles ajenos), (c) restaurar `committed.json` y el `.desktop` de `f791a5a`, y (d) arrancar y verificar `/api/v1/services` e integridad de datos.
