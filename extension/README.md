# Algora Judge Bridge (Extensión MV3)

> **G0 ratificada el 26-12-2026. G1 experimental acreditada (G2-A / G2-A+ / G2-A++). `NO-GO` para producción hasta completar G2 y G3; G2-B (`lookup` / `receipt`) permanece desactivada.**
> Esta implementación es *clean-room* y todos los modos avanzados permanecen apagados por defecto (`false`) salvo activación explícita con autorización G1 vigente.

## Alcance y principios

- **Clean-room:** sin código, selectores, recursos ni texto copiado de terceros.
- **Modos progresivos bajo autorización G1 (todos `false` por defecto):**
  - **G2-A:** autorrelleno manual del código (incluido CodeMirror 3.18.1) y lenguaje tras acción expresa en el popup + captura pasiva del `id` tras envío manual.
  - **G2-A+ (`passive_submission_verdict`):** observación pasiva de la etiqueta visible del veredicto en `submission.php?id=<n>` mediante `MutationObserver`, sin consultas WS ni recargas.
  - **G2-A++ (`user_initiated_auto_submit` + `background_submission_tab`):** tras un único clic expreso en «Enviar al juez» desde Algora, recibe una señal pura sin payload (`algora:judge-bridge-wake`), gestiona una pestaña secundaria (`active: false`), verifica formulario/lenguaje/`SHA-256`, solicita autorización atómica de un solo uso (`/authorize-submit`), ejecuta como máximo un `form.requestSubmit(control)` con compuerta post-CodeMirror (`event.preventDefault()`), observa `IQ → veredicto terminal` y cierra la pestaña secundaria. Jamás reintenta automáticamente tras autorizar.
- **Flujo manual `D+` intacto:** ante inicio de sesión, retos anti-bot, formularios no reconocidos o incertidumbre, la extensión no envía nada (o bloquea reintentos) y remite al flujo manual `D+` en Algora.
- **Honestidad epistémica:** el informe local `UNCHANGED`/`CHANGED`/`UNKNOWN` y la observación en página (`OBSERVED_ID`) nunca prueban criptográficamente qué código recibió el juez ni activan `WS_CONTRASTED`; la extensión nunca lee errores privados de compilación (`CE`), cookies ni credenciales, y jamás afirma `PROBADO` ni `JUEZ_OFICIAL`.

## Permisos y superficie mínima

- **`manifest.json` (nativo):** `http://127.0.0.1:8741/*`, único permiso `storage`.
- **`manifest.portable.json` (portátil / Algora Desktop):** `http://127.0.0.1:18741/*`, permisos mínimos `storage` y `nativeMessaging` (para el plano de control bidireccional `es.algora.judge_bridge` con el shell autónomo; pendiente de comunicación previa al operador según §4 antes de distribución pública).
- **Sin superficies ampliadas:** no declara `cookies`, `tabs`, `webRequest`, `debugger`, `clipboardRead`, `scripting`, `externally_connectable`, `web_accessible_resources` ni permisos sobre `aceptaelreto.com` o `localhost`.
- **CSP estricta:** `default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; connect-src http://127.0.0.1:<puerto>; base-uri 'none'; form-action 'none'; frame-ancestors 'none'; object-src 'none'`.
- **Content scripts aislados:** `world: "ISOLATED"`, `run_at: "document_idle"`, `all_frames: false`, limitados a `/problem/send.php*`, `/problem/submission.php*` y `src/content_algora.js` (señal pura sin payload en loopback estricto `127.0.0.1`).

## Límites de seguridad

1. **`TRUSTED_CONTEXTS` fail-closed:** el *service worker* configura `chrome.storage.session` y `chrome.storage.local` con `TRUSTED_CONTEXTS` en arranque, instalación e inicio. Si falla, bloquea toda operación.
2. **Secretos solo en memoria de sesión:** el token bearer, `pairEpoch`, `bridgeOrigin`, caducidad y correlación por pestaña se guardan exclusivamente en `chrome.storage.session`. En `chrome.storage.local` solo se permite la identidad de perfil (`profile:v1`, UUID aleatorio) y el bloqueo por desvinculación (`profile:locked:v1`), ambos en contextos de confianza; las claves Ed25519 no exportables de la vinculación por perfil viven en IndexedDB de la extensión (ver ADR §3.6). Sin `storage.sync`.
3. **Mutaciones serializadas por clave:** evita sobrescrituras cruzadas entre pestañas y sobrevive a reinicios del *service worker* rehidratando desde `chrome.storage.session`.
   Para una redirección inmediata, el script aislado deja una referencia aleatoria de un solo uso en `sessionStorage` de la página al observar un envío. La clave incluye la entrada del historial. El origen puede verla o eliminarla. El candidato la retira; sin candidato puede persistir durante la sesión de pestaña. Solo el trabajador conoce la correspondencia con el diagnóstico tras navegar. Si fallan ambos canales, concilia el ID manualmente en Algora.
4. **Validación estricta de emisor y URL:** no registra `onMessageExternal`. Acciones privilegiadas solo desde `popup.html` sin `sender.tab`. Mensajes de *content scripts* solo desde `frameId === 0` con `documentId` presente y URL canónica (HTTPS `aceptaelreto.com` sin puerto extraño ni credenciales, único parámetro `id` decimal canónico de hasta 16 dígitos).
5. **Reclamo único:** `DELIVER_INTENT` llama una sola vez a `POST /api/v1/judge-bridge/intents/{id}/claim`, comprueba el SHA-256 del código, persiste la correlación antes de enviar al `{ frameId: 0, documentId }` exacto y nunca reintenta un reclamo perdido.
6. **Peticiones al puente:** siempre `POST`, cabecera `X-RetoLab-Bridge: 1`, `Content-Type: application/json`, `credentials: 'omit'`, `redirect: 'error'`, cuerpo `<= 4096` bytes. Cualquier respuesta `401`, `403` o `409` limpia `chrome.storage.session`.
7. **Aviso previo visible:** el popup nunca muestra el código fuente y exige confirmación explícita del aviso antes de habilitar «Preparar formulario en esta pestaña».

## Pruebas locales

```bash
node --test extension/tests/manifest-security.test.mjs extension/tests/protocol.test.mjs
node extension/tests/bridge-mv3.spec.mjs
```

Las pruebas E2E crean copias temporales con puertos efímeros en `127.0.0.1` y perfiles aislados de navegador; nunca hacen peticiones a `aceptaelreto.com`.

## Empaquetado y guía de uso

- Empaquetar perfiles nativo (`:8741`) y portátil (`:18741`) con sumas SHA-256: `./scripts/package-extension.sh`
- Guía completa para Chrome y Brave (instalación, Shields, emparejamiento, errores y vuelta a `D+`): [`../docs/guia-extension-juez-bridge.md`](../docs/guia-extension-juez-bridge.md)
- Contraste técnico *clean-room* con *AceptaElReto Sync v2.0* y matriz de compatibilidad G2: [`../docs/contraste-tecnico-juez-bridge-sync.md`](../docs/contraste-tecnico-juez-bridge-sync.md)
