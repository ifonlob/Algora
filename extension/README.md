# Algora Judge Bridge (Extensión MV3 — Incremento J-07)

> **G0 ratificada el 26-12-2026. Ensayo aislado G2 tras acreditar G1. `NO-GO` para producción hasta acreditar G1, G2 y G3.**
> Esta implementación es *clean-room* y se verifica exclusivamente contra un juez simulado y un puente simulado en `127.0.0.1`.

## Alcance y principios

- **Clean-room:** sin código, selectores, recursos ni texto copiado de terceros.
- **Asistencia manual, nunca autoenvío:** la extensión únicamente prepara el `textarea` de código y el `select` de lenguaje tras una acción humana explícita en el popup. Nunca invoca envíos automáticos ni pulsa botones de la página.
- **Flujo manual `D+` intacto:** ante páginas de inicio de sesión, retos anti-bot o formularios no reconocidos, la extensión informa y remite siempre al flujo manual `D+` en Algora.
- **Honestidad epistémica:** el informe local `UNCHANGED`/`CHANGED`/`UNKNOWN` es solo diagnóstico y nunca prueba autoría ni veredicto. La extensión no lee ni envía veredictos ni errores de compilación privados desde el DOM, y jamás afirma `PROBADO` ni `JUEZ_OFICIAL`.

## Permisos y superficie mínima

- **`manifest.json` (nativo):** `http://127.0.0.1:8741/*`.
- **`manifest.portable.json` (portátil):** `http://127.0.0.1:18741/*`.
- **Único permiso declarado:** `storage`.
- **Sin superficies ampliadas:** no declara `cookies`, `tabs`, `webRequest`, `debugger`, `nativeMessaging`, `clipboardRead`, `scripting`, `externally_connectable`, `web_accessible_resources` ni permisos sobre `aceptaelreto.com` o `localhost`.
- **CSP estricta:** `default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; connect-src http://127.0.0.1:<puerto>; base-uri 'none'; form-action 'none'; frame-ancestors 'none'; object-src 'none'`.
- **Content scripts aislados:** `world: "ISOLATED"`, `run_at: "document_idle"`, `all_frames: false`, limitados a `/problem/send.php*` y `/problem/submission.php*`.

## Límites de seguridad

1. **`TRUSTED_CONTEXTS` fail-closed:** el *service worker* configura `chrome.storage.session` y `chrome.storage.local` con `TRUSTED_CONTEXTS` en arranque, instalación e inicio. Si falla, bloquea toda operación.
2. **Secretos solo en memoria de sesión:** el token bearer, `pairEpoch`, `bridgeOrigin`, caducidad y correlación por pestaña se guardan exclusivamente en `chrome.storage.session` (nunca en `chrome.storage.local`).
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
