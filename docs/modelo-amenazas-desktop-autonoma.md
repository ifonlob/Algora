# Modelo de amenazas — Algora Desktop autónoma y Native Messaging

**Estado:** Fase 0/5 — base de diseño para la implementación y auditoría independiente de Fase 14.  
**Fecha:** 2026-12-31  
**Alcance:** ventana autónoma de escritorio, supervisor de servicios locales, host Native Messaging (`es.algora.judge_bridge`), extensión MV3 y backend Spring Boot en `127.0.0.1:18741`.  
**Fuera de alcance:** pruebas intrusivas contra servicios externos (`aceptaelreto.com`) y funcionalidades desactivadas (`lookup`, `receipt`, G2-B).

## 1. Activos y fronteras de confianza

| Activo | Sensibilidad | Ubicación |
|---|---|---|
| Soluciones, borradores, historial y estadísticas (BKT/Elo/FSRS-7) | Alta (privacidad y pérdida de datos) | PostgreSQL 17 (`stage_*`) y `localStorage` |
| Autorización G1 y registro de vinculación/revocación | Crítica (cumplimiento y control de acceso) | `$XDG_CONFIG_HOME/algora-desktop/` (`0700`/`0600`) |
| Credencial de base de datos (`installation`) | Crítica | `$XDG_CONFIG_HOME/algora-desktop/installation` (`0600`) |
| Sesión operativa temporal del puente (`token`, `pairEpoch`) | Alta | Memoria JVM + `chrome.storage.session` (`TRUSTED_CONTEXTS`) |
| Código fuente en tránsito hacia el formulario del juez | Alta (integridad SHA-256) | Backend → Host NM → Extensión → `send.php` |
| Credenciales/cookies de ¡Acepta el reto! | Crítica (prohibido acceder) | Exclusivamente dentro del navegador personal |

**Fronteras de confianza:**
1. **B1:** UI web embebida ↔ capa de escritorio (sin `nodeIntegration`, sin IPC genérico, navegación restringida).
2. **B2:** Ventana Algora ↔ servicios loopback (`127.0.0.1:18741`, `28742`, `58435`).
3. **B3:** Extensión MV3 ↔ host Native Messaging (`es.algora.judge_bridge`).
4. **B4:** Host Native Messaging ↔ Algora Desktop / backend (`bridge.sock` `0600` con verificación de UID).
5. **B5:** Extensión MV3 ↔ DOM no confiable de `aceptaelreto.com` (content scripts aislados).
6. **B6:** Artefactos de distribución / actualización ↔ entorno local del usuario.

## 2. Análisis STRIDE por vector de amenaza

| ID | Categoría | Amenaza concreta | Mitigación de diseño | Verificación prevista |
|---|---|---|---|---|
| T-01 | Tampering / Spoofing | Navegación arbitraria o redirección dentro de la ventana autónoma hacia sitios externos con acceso a APIs/IPC | Allowlist estricta de origen (`127.0.0.1:18741`) en `on_navigation`/`will-navigate`; bloqueo de nuevas ventanas embebidas; DevTools desactivado en release; CSP restrictiva | Pruebas E2E de navegación/popup + mutantes |
| T-02 | Elevation | Enlace externo malicioso (`javascript:`, `file:`, `data:`) abierto en el SO | Permitir solo `https://` de dominios esperados (validación estricta de esquema/host/puerto) hacia el navegador externo configurado, sin shell interpolation | Tests unitarios + adversariales |
| T-03 | Spoofing | Extensión falsa o perfil no autorizado intentando conectarse al host Native Messaging | `allowed_origins` exacto en el manifiesto del host (nunca `*`), `extensionId` necesario pero no suficiente: la renovación exige identidad de perfil (UUID aleatorio) y firma Ed25519 con reto de un solo uso y rotación de clave (ADR §3.6); registro de manifiestos solo con aprobación G1 completa y navegador seleccionado vigentes | Tests negativos + `M108`, `M127–M138` + Brave real aislado (perfil ajeno rechazado) |
| T-03b | Spoofing / clonación | Copia de la identidad de perfil, repetición de retos/firmas o clonación del perfil | La identidad sola no autentica: sin la clave privada no exportable la firma no verifica; reto consumido en el primer intento; corrupción o duplicación ⇒ fail-closed sin restaurar autorización. **Residual declarado:** la clonación completa del perfil (identidad + IndexedDB) copia también la capacidad de firmar; no es distinguible sin hardware dedicado | `profileProofRejectsTamperReplayCloneAndWrongKey`, M128–M130/M135, pruebas MV3 de corrupción |
| T-04 | Elevation | Proceso local de otro usuario del sistema conectándose al socket `bridge.sock` | Directorio `0700`, socket `0600`, verificación `SO_PEERCRED` (`uid == geteuid()`) / Named Pipe con DACL de usuario actual | Prueba negativa de conexión/permisos + `M138` |
| T-05 | Spoofing / Tampering | Replay de mensajes o secuestro de sesión operativa tras caducidad | `protocolVersion: 1`, `nonce` único, TTL corto (`10 min` idle / `30 min` abs), invalidación de intentos previos al rotar `pairEpoch` | Tests de replay + `M1–M110` |
| T-06 | Repudiation / Integrity | Resurrección automática de una vinculación revocada manualmente al reiniciar Algora o la JVM | Persistir estado `REVOKED_MANUAL` en almacenamiento atómico `0600` / BD antes de responder `204` en `/unlink`; `pair/auto` falla cerrado con `403 desvinculada_manualmente` | Pruebas de reinicio real + `M109`/`M110` + nuevos mutantes |
| T-07 | Tampering | Inyección de comandos o payloads enormes vía Native Messaging | Vocabulario JSON cerrado (sin `exec`, sin rutas arbitrarias), rechazo de claves extra y constantes no estándar, límites `64 KiB` control / `512 KiB` claim | Fuzz/pruebas de límites + parser estricto |
| T-08 | Information Disclosure | Fuga de tokens, recibos o código del usuario en logs, `toString()` o excepciones | Redacción en `SessionIssued`/`BridgeSession`/`ClaimResponse`, ausencia de secretos en `desktop.log`, permisos `0600` | Auditoría estática + tests |
| T-09 | Privacy | Algora inspecciona cookies, contraseñas o historial al detectar navegadores | Detección basada únicamente en ejecutables/rutas de instalación y metadatos públicos del paquete; cero lectura de bases SQLite de perfiles | Pruebas de detector + auditoría independiente |
| T-10 | Tampering | Envíos duplicados, auto-reintento o ejecución sin gesto humano | Una acción expresa por intento, `auto_submit` bloqueado ante cambios de código/problema/lenguaje/SHA-256, cero reintentos automáticos | Matriz E2E + `M72` + `M105` |
| T-11 | Denial of Service | Procesos huérfanos (backend, runner, host NM) reteniendo puertos o corrupción al cerrar | Supervisión de árbol de procesos (`pidfd`/grupos de señal), drenado seguro, cierre ordenado del socket y `close-pending` | Pruebas de fallo y reinicio abrupto |
| T-12 | Tampering (Supply Chain) | Alteración de artefactos `.deb`/AppImage/extensión o manifiesto de actualización | Checksums SHA-256, empaquetado determinista, SBOM, verificación de firma Ed25519 cuando exista clave oficial; sin firmas ficticias | `verify_kit`, `SHA256SUMS`, CI |
| T-13 | Race Condition | Carreras entre `unlink`, `changeBrowser`, `autoPair` y `claim` en sesiones concurrentes | Bloqueos serializados por clave/transacción, revalidación de `pairEpoch`, `workspaceGeneration` y `REVOKED_MANUAL` tras cada espera asíncrona | Tests deterministas de concurrencia |
| T-14 | Compliance | Violación de las condiciones del operador (G2-B, WS, permisos) | `lookup=false`, `receipt=false`, doble compuerta G1, notificación previa del permiso `nativeMessaging` (§4) antes de distribución pública | Preflight y auditoría |

## 3. Riesgos residuales conocidos (no eliminables solo por software)

1. **Un proceso malicioso ya ejecutándose con el mismo UID del usuario** podría leer archivos `0600`, conectarse a `bridge.sock` o interactuar con el navegador del mismo usuario. La defensa de escritorio reduce la superficie frente a otros usuarios, páginas web y extensiones ajenas, no sustituye la integridad del sistema operativo del usuario.
2. **Autenticidad criptográfica externa de la comunicación del operador:** los archivos privados de correo/respuesta conservan integridad local SHA-256 y procedencia declarada, pero no cuentan con firma S/MIME/PGP externa del operador (riesgo histórico documentado).
3. **Diferencias de plataforma no ejecutadas localmente:** cualquier verificación en Windows, macOS, Edge, Vivaldi, Opera o Firefox queda marcada como *no certificada* hasta probarse en su entorno real.
