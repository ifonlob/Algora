# ADR — Comunicación desacoplada escritorio–extensión mediante Native Messaging

**Estado:** ACEPTADO para implementación offline y piloto privado (autorización expresa de la usuaria el `2026-12-31` sobre el permiso `nativeMessaging`). **Pendiente de comunicación previa al operador (§4 de la autorización permanente `2026-12-31`) antes de distribución pública.**  
**Fecha:** 2026-12-31  
**Contexto base:** `origin/develop` (`f791a5ae3ee61c97aa860207ee3cdce290b09e07`, PR `#217`).

## 1. Problema

Al ejecutar Algora como aplicación de escritorio autónoma fuera de Brave/Chrome, el script `extension/src/content_algora.js` deja de inyectarse en la UI de Algora. El `service_worker.js` MV3 puede dormirse tras ~30 s de inactividad y no existe un canal push bidireccional desde la aplicación de escritorio hacia la extensión sin abrir pestañas artificiales en el navegador personal.

Necesitamos un mecanismo oficial, seguro, multiplataforma y fail-closed que permita:

1. Reconexión automática en cualquier orden de arranque (Algora antes que navegador o navegador antes que Algora).
2. Cero pestañas artificiales de Algora dentro del navegador personal.
3. Preservación estricta de la identidad de la extensión, del emparejamiento fail-closed, de las sesiones temporales y de la revocación manual persistente (garantías de PR `#217`).
4. Cero acceso a cookies, contraseñas, tokens de sesión o historial de navegación.

## 2. Alternativas evaluadas

| Mecanismo | Permisos MV3 | Orden Algora después de navegador | Identidad de origen | Push bidireccional | Pestañas extra | Veredicto |
|---|---|---|---|---|---|---|
| **Native Messaging (`es.algora.judge_bridge`)** | `["storage", "nativeMessaging"]` | Instantáneo (<5 ms) al despertar/conectar desde `onStartup` o evento de usuario | Impuesta por el SO/navegador (`allowed_origins` / `allowed_extensions`) | Sí (stdin/stdout full-duplex) | Ninguna | **Seleccionado** |
| WebSocket loopback (`ws://127.0.0.1:18741`) | `["storage"]` (o `+ "alarms"`) | Requiere `alarms` (retardo 30–60 s) o despertar manual con pestaña | `Origin` + token (más superficie HTTP/WS) | Sí mientras SW esté vivo | Ninguna si vivo; 1 si dormido | Descartado como canal primario |
| Polling HTTP desde SW | `["storage", "alarms"]` | Retardo de alarma MV3; mayor consumo | `Origin` + token | No | Ninguna | Descartado |
| Esquemas URI personalizados (`algora://`) | Sin permiso extra | Abre popups del SO; unidireccional y frágil | Débil (cualquier origen local puede invocarlo) | No | No aplica | Descartado |

### Justificación del permiso `"nativeMessaging"`

Actualmente `extension/tests/manifest-security.test.mjs` prohíbe `nativeMessaging` para el puente acoplado al mismo navegador (`content_algora.js`). Al desacoplar Algora del navegador, `"nativeMessaging"` es el **único mecanismo oficial de WebExtensions** que garantiza identidad verificada por el propio navegador, ausencia de puertos públicos adicionales y reconexión inmediata bidireccional en ambos órdenes de arranque sin abrir pestañas falsas.

El alcance del permiso es mínimo: únicamente permite iniciar el binario propio `algora-bridge-host` registrado explícitamente en el manifiesto del usuario con `allowed_origins` restringido al ID oficial de la extensión. No concede acceso a pestañas, historial, cookies ni otros sitios web.

## 3. Diseño del protocolo Native Messaging v1 (arquitectura híbrida)

Se adopta una **arquitectura híbrida de doble plano**:

- **Plano de control bidireccional (Native Messaging):** `algora-bridge-host` ↔ socket Unix `0600` (`SO_PEERCRED`) / Named Pipe con DACL de usuario. Se encarga del despertar instantáneo (`<5 ms`), detección real de disponibilidad del navegador/extensión, emparejamiento automático autorizado y propagación inmediata de revocación o expiración.
- **Plano de datos (HTTP loopback autenticado existente):** mantiene `JudgeBridgeFilter` y los contratos ya certificados (`M1–M110`) para la obtención de intentos pendientes, `claim`, comprobaciones previas al envío, progreso y observación de veredicto, evitando reescribir innecesariamente las invariantes probadas del backend.

### 3.1. Registro del host por plataforma y navegador

- **Identificador del host:** `es.algora.judge_bridge` (formato compatible con Chromium y Firefox).
- **Manifiesto Chromium (Linux, por usuario sin `sudo`):**
  - Chrome: `~/.config/google-chrome/NativeMessagingHosts/es.algora.judge_bridge.json`
  - Brave: `~/.config/BraveSoftware/Brave-Browser/NativeMessagingHosts/es.algora.judge_bridge.json`
  - Edge: `~/.config/microsoft-edge/NativeMessagingHosts/es.algora.judge_bridge.json`
  - Chromium: `~/.config/chromium/NativeMessagingHosts/es.algora.judge_bridge.json`
  - Vivaldi: `~/.config/vivaldi/NativeMessagingHosts/es.algora.judge_bridge.json`
  - Opera: `~/.config/opera/NativeMessagingHosts/es.algora.judge_bridge.json`
- **Manifiesto Firefox (solo cuando exista adaptación certificada):** `~/.mozilla/native-messaging-hosts/es.algora.judge_bridge.json` usando `allowed_extensions`.
- **Windows:** registro bajo `HKCU\Software\<Proveedor>\NativeMessagingHosts\es.algora.judge_bridge` apuntando al JSON local (sin requerir privilegios de administrador).
- **macOS:** `~/Library/Application Support/<Navegador>/NativeMessagingHosts/es.algora.judge_bridge.json`.
- **Contenido estricto del manifiesto (Chromium):**
  ```json
  {
    "name": "es.algora.judge_bridge",
    "description": "Host local oficial de Algora Desktop para Algora Judge Bridge.",
    "path": "/ruta/absoluta/algora-bridge-host",
    "type": "stdio",
    "allowed_origins": ["chrome-extension://<EXTENSION_ID_AUTORIZADO>/"]
  }
  ```
  Nunca se admiten comodines ni IDs fuera del navegador/extensión expresamente autorizados.

### 3.2. Framing, límites y esquema de mensajes

- **Framing estándar Native Messaging:** prefijo de 4 bytes sin signo *little-endian* seguido de JSON UTF-8 estricto.
- **Límites de tamaño:** máximo `64 KiB` para mensajes de control y eventos; máximo `512 KiB` para la respuesta `CLAIM_RESULT` (coherente con `JudgeBridgeApi.MAX_CLAIM_RESPONSE_BYTES`). Mensajes fuera de límite provocan cierre fail-closed de la conexión.
- **Campos comunes obligatorios:**
  - `protocolVersion`: entero exacto `1`
  - `type`: identificador de vocabulario cerrado
  - `requestId`: UUID v4 único por petición (correlación y deduplicación)
  - `nonce`: cadena aleatoria en operaciones autenticadas (un solo uso)
  - `timestamp`: ISO-8601 UTC (ventana de frescura validada)
- **Catálogo cerrado de mensajes (sin ejecución de comandos arbitrarios ni lectura de archivos):**
  - Extensión → Host: `HELLO`, `AUTO_PAIR`, `PAIR_COMPLETE`, `GET_PENDING`, `CLAIM_INTENT`, `PRE_SUBMIT_CHECK`, `AUTHORIZE_SUBMIT`, `REPORT_PROGRESS`, `REPORT_OBSERVED`, `UNLINK`, `PING`.
  - Host → Extensión: `HELLO_ACK`, `BRIDGE_READY`, `WAKE_PENDING`, `SESSION_REVOKED`, `SESSION_EXPIRED`, `ERROR`, `PONG`.
- **Validación estricta:** rechazo de claves desconocidas, constantes JSON no estándar (`NaN`/`Infinity`), Unicode inválido, `protocolVersion != 1` y repetición de `nonce`.

### 3.3. Transporte local `algora-bridge-host` ↔ Algora Desktop / Backend

- **Linux y macOS:** socket de dominio Unix en `$XDG_RUNTIME_DIR/algora-desktop/bridge.sock` (directorio `0700`, socket `0600`). El servidor verifica la identidad del proceso cliente mediante `SO_PEERCRED` (`uid == geteuid()` en Linux) o `getpeereid` (macOS).
- **Windows:** *Named Pipe* `\\.\pipe\algora-desktop-bridge-<user-sid>` con DACL restringida exclusivamente al SID del usuario actual.
- **Fallo seguro:** si Algora Desktop o el backend no están abiertos, `algora-bridge-host` responde `ERROR { code: "app_offline" }` de forma limpia y no arranca servicios no autorizados ni escribe datos personales.

### 3.4. Modelo de tres capas (vinculación, sesión operativa y sesión del juez)

| Capa | Dónde reside | Duración | Revocación |
|---|---|---|---|
| **Autorización persistente** (`installationId`, `extensionId`, `browserId`, `state`) | Backend / archivo privado `0600` (Algora) y `chrome.storage.local` (`TRUSTED_CONTEXTS`, extensión) | Persistente hasta revocación o cambio de navegador/perfil/extensión | Manual e irreversible para auto-reconexión hasta nueva autorización expresa |
| **Sesión operativa temporal** (`token`, `pairEpoch`, `expiresAt`, `idleExpiresAt`, `nonces`) | Memoria del backend (`JudgeBridgeSecurity`) y `chrome.storage.session` (`TRUSTED_CONTEXTS`) | `10 min` inactividad / `30 min` absoluta (sin convertirse en token permanente) | Automática al caducar, cambiar workspace/G1 o desvincular; rotada automáticamente si la autorización persistente sigue `ACTIVE` |
| **Sesión del juez** (cookies de ¡Acepta el reto!) | Exclusivamente el navegador personal del usuario | Controlada por ¡Acepta el reto! | Algora no la lee ni la modifica |

### 3.5. Preservación de garantías de PR `#217`

- `autoPairBlockedByManualRevoke` pasa a **persistir de forma atómica** (archivo `0600` / BD) para que un reinicio de JVM o de la app **no** reactive una vinculación revocada manualmente por el usuario.
- Cambio de navegador o perfil invalida automáticamente la autorización anterior y exige nueva vinculación explícita.
- Se mantienen `lookup=false`, `receipt=false`, `G2-B` desactivada, una única acción humana por envío y cero reintentos automáticos.
- La instalación y retirada del host Native Messaging se ejecuta únicamente en rutas de usuario y jamás modifica cookies, contraseñas, historial ni otros ajustes del navegador.

### 3.6. Vinculación persistente por perfil con prueba de posesión (2027-01-02)

El `extensionId` solo identifica la instalación de la extensión, no el perfil del navegador: todos los perfiles comparten ID. La autorización persistente se concreta por perfil:

- **Identidad:** UUIDv4 aleatorio por instancia/perfil, guardado en `chrome.storage.local` (`TRUSTED_CONTEXTS`) bajo la única clave `profile:v1`. El bloqueo tras desvinculación manual se guarda bajo `profile:locked:v1`. Ninguna otra clave está permitida en `storage.local`; no se usa `storage.sync`.
- **Claves:** par Ed25519 no exportable generado con WebCrypto y conservado en IndexedDB de la extensión. Solo sale la clave pública (32 bytes, base64url sin padding). Nunca se almacenan tokens de sesión (solo `chrome.storage.session`), cookies ni credenciales del operador.
- **Alta:** únicamente con el código manual de emparejamiento. La extensión firma `algora-profile-v1\nenroll\n<extensionId>\n<port>\n<profileId>\n<code>\n<publicKey>` y el backend verifica la firma antes de persistir la vinculación en `bridge-profile.json` (`0600`, generación de workspace y época del juez incluidos). Si el autoemparejamiento está desactivado, la sesión manual nace con `profileBound=false` y no se persiste vinculación.
- **Renovación:** `POST /pair/challenge` emite un reto aleatorio de un solo uso (2 min); la extensión rota el par, persiste la clave nueva como pendiente y firma `…\nrenew\n…\n<challenge>\n<newPublicKey>` con la clave anterior. El backend verifica, persiste la rotación y solo entonces emite la sesión temporal (`profileBound=true`). Un token sin `profileBound=true` nunca se acepta como renovable.
- **Vigencia sin rotar:** con canal nativo vivo, `POST /session/check` (con bearer temporal) confirma la sesión vigente tras reiniciar la JVM o el navegador; solo una invalidación clara (401) autoriza renovar.
- **Revocación:** desvincular (popup o Ajustes) bloquea primero en local (`profile:locked:v1` + retirada de identidad y claves) y después avisa al servidor, que borra su vinculación y persiste el bloqueo manual. Sin servidor también queda bloqueado. Solo un alta manual expresa levanta el bloqueo.
- **Fallos cerrados:** identidad ausente, corrupta, duplicada/clonada (la firma no verifica con la clave registrada), clave pendiente sin confirmación del servidor, cambio de workspace/época del juez/G1 o cualquier error de persistencia ⇒ sin sesión y sin restauración automática.

**Límite declarado:** quien copie íntegramente el perfil del navegador (identidad, claves IndexedDB y estado local) copia también la capacidad de firmar; el mecanismo prueba posesión de la clave del perfil, no distingue una clonación perfecta del perfil completo. Frente a clonación solo de la identidad, suplantación, repetición y perfiles distintos sí hay rechazo verificado.

**Permisos MV3 sin cambios:** `["storage"]` y, en perfil Desktop, `["storage", "nativeMessaging"]`.

## 4. Borrador de comunicación previa al operador (§4 de la autorización `2026-12-31`)

> **Estado:** Borrador preparado para revisión y envío por la titular del proyecto. **No enviado.** Debe tramitarse antes de publicar la extensión con el permiso `"nativeMessaging"` en canales públicos.

**Asunto:** Notificación de cambio técnico en Algora Judge Bridge (permiso `nativeMessaging` para Algora Desktop autónoma)

Hola, equipo de ¡Acepta el reto!:

Conforme al punto 4 de vuestra autorización permanente del 31 de diciembre de 2026, os comunicamos un cambio técnico en la arquitectura de Algora Desktop y en su extensión complementaria Algora Judge Bridge (`0.1.0`):

1. **Motivo:** Algora Desktop pasa a ejecutarse como una aplicación de escritorio autónoma independiente del navegador personal del usuario. Al dejar de cargar la interfaz de Algora dentro del navegador, la extensión necesita un canal oficial del sistema operativo para comunicarse localmente con la aplicación instalada por el propio usuario.
2. **Único permiso añadido en Manifest V3:** `"nativeMessaging"` (junto al ya existente `"storage"`). El host nativo (`es.algora.judge_bridge`) se instala exclusivamente en el entorno del usuario con `allowed_origins` restringido al identificador autorizado de la extensión y solo acepta conexiones locales del mismo usuario del sistema.
3. **Qué NO cambia:**
   - No se añaden permisos de `cookies`, `history`, `tabs`, `webRequest`, `scripting` ni acceso a otros sitios web.
   - No se realizan consultas a `/ws/submission/{id}` (`lookup=false`), ni recibos (`receipt=false`), ni se activa G2-B.
   - Se mantienen intactas la acción humana expresa por envío, la ausencia de envíos masivos o desatendidos, cero reintentos automáticos, la observación pasiva sin peticiones adicionales al juez y el almacenamiento estrictamente local.

Quedamos a vuestra disposición para cualquier aclaración o prueba adicional que consideréis oportuna antes de publicar esta actualización en canales públicos.

Un saludo,  
Irene
