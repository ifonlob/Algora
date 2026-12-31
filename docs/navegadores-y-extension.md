# Navegadores externos y extensión Algora Judge Bridge

Algora Desktop separa completamente el motor gráfico de la aplicación (`algora`, Tauri 2) del navegador personal donde inicias sesión en ¡Acepta el reto!.

## 1. Garantías de privacidad

Algora Desktop y la extensión **nunca**:
- Leen cookies, contraseñas, tokens de sesión, historial ni bases de datos SQLite de ningún navegador.
- Modifican tu perfil personal ni abren páginas arbitrarias dentro de la ventana autónoma.
- Ejecutan envíos masivos, desatendidos ni reintentos automáticos.
- Activan consultas `/ws/submission/{id}` ni recibos criptográficos G2-B (`lookup=false`, `receipt=false`, issue `#136` abierta).

Los enlaces externos se delegan al navegador seleccionado únicamente bajo allowlist `https://` en puerto `443` (`aceptaelreto.com`, `www.aceptaelreto.com`, `github.com`, `chromewebstore.google.com`, `addons.mozilla.org`).

## 2. Clasificación honesta de navegadores

| Navegador | Nivel | Notas |
|---|---|---|
| Brave | `CERTIFICADO` | Verificado en Linux con MV3 real y Native Messaging |
| Google Chrome | `CERTIFICADO` | Verificado en matriz previa y contrato MV3 |
| Chromium | `CERTIFICADO` | Verificado en suites E2E automatizadas |
| Microsoft Edge | `COMPATIBLE` | Ruta `NativeMessagingHosts` implementada; pendiente de prueba directa en este host |
| Vivaldi / Opera | `EXPERIMENTAL` | Rutas definidas; sin verificación directa en este host |
| Mozilla Firefox | `EXPERIMENTAL` | Sin paquete WebExtensions Gecko ni Native Messaging certificados |

Si el navegador elegido en `desktop-browser.json` desaparece o deja de ser válido, Algora informa `selectedMissing=true` y **no** realiza un fallback silencioso hacia otro navegador.

## 3. Extensión MV3 y Native Messaging (`es.algora.judge_bridge`)

- El perfil portátil/escritorio (`extension/manifest.portable.json`, versión `0.1.0`) declara únicamente los permisos `["storage", "nativeMessaging"]` y acceso al puerto local `http://127.0.0.1:18741/*`.
- El perfil nativo (`extension/manifest.json`) conserva `["storage"]`.
- `desktop/native_messaging.py` registra y elimina el manifiesto `es.algora.judge_bridge.json` únicamente para el identificador de extensión exacto (`^[a-p]{32}$`), verificando que el binario `algora-bridge-host` sea regular, sin enlaces duros/simbólicos y de propiedad del usuario actual.
- El plano de control entre backend Java y `algora-bridge-host` utiliza un socket de dominio Unix privado (`0700`/`0600`) con token aleatorio (`0600`), comparación en tiempo constante y `SO_PEERCRED`.

## 4. Los 12 estados honestos en Ajustes

La tarjeta de integración en Ajustes (`JudgeIntegrationState` en `frontend/src/judgeStatusModel.ts`) refleja el estado real sin afirmar sesiones activas ni autenticación en el juez cuando no puede comprobarse:
1. `SERVICE_ERROR` — Error de servicio al consultar el estado del puente o del catálogo de navegadores.
2. `DISABLED_G1` — Puente desactivado (sin autorización G1 vigente).
3. `NO_BROWSER` — Sin navegador compatible detectado (Algora funciona 100 % offline y con flujo manual D+).
4. `BROWSER_MISSING` — Navegador seleccionado no disponible (`selectedMissing`; no cambia a otro automáticamente).
5. `BROWSER_NOT_SELECTED` — Navegador pendiente de elegir entre los compatibles instalados.
6. `MANUALLY_REVOKED` — Desvinculada manualmente (revocación persistida en `bridge-state.json` `0600` entre reinicios de JVM y navegador).
7. `PAIRING_PENDING` — Emparejamiento en curso (código de un solo uso activo, 90 s).
8. `SESSION_EXPIRED` — Sesión o código caducado (idle 10 min / absoluta 30 min).
9. `NOT_PAIRED` — No emparejada (lista para instalar/vincular la extensión o usar D+).
10. `PAIRED_G2A` — Emparejada en modo G2-A (autorrelleno y captura pasiva de ID; `AUTH_UNKNOWN` respecto al juez).
11. `PAIRED_G2A_PLUS` — Emparejada en modo G2-A+ (observación pasiva del veredicto visible, sin consultas WS).
12. `PAIRED_G2A_PLUS_PLUS` — Emparejada en modo G2-A++ (envío único iniciado expresamente por la usuaria).

El estado de sesión en ¡Acepta el reto! se muestra aparte como `AUTH_UNKNOWN` o `LOGIN_REQUIRED`. Cambiar de navegador en Ajustes revoca inmediatamente la sesión previa del puente, aísla los intentos `BRIDGE` no terminales (`PREPARED → CANCELED`) y notifica `SESSION_REVOKED(manual_revoke)` antes de persistir el nuevo navegador.
