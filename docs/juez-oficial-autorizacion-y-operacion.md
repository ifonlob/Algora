# Judge Bridge — Autorización (G0/G1), operación de bloqueos 403/429 y protocolo G2

> **Estado actual (29-12-2026):**
> - **G0:** ratificada por el propietario (26-12-2026) y **enmendada expresamente el 29-12-2026 para G2-A++** (envío único iniciado explícitamente desde Algora mediante pestaña secundaria gestionada por la extensión, manteniendo `D+` permanente, prohibiendo envíos autónomos/masivos/reintentados y manteniendo excluida `G4` autónoma).
> - **G1 (fase experimental G2-A, G2-A+ y ampliación G2-A++, `lookup=false`, `receipt=false`):** **ACREDITADA Y CONFIRMADA** mediante respuestas oficiales del operador recibidas el 28-12-2026 (G2-A) y el **29-12-2026 (G2-A+ y G2-A++, 7 alcances exactos)** vía `https://aceptaelreto.com/doc/contact.php`. Vigencia experimental confirmada de 90 días: `28-12-2026` hasta **`2027-03-27T23:00:00Z`** (sin ampliar `G1_MAX_EXPERIMENTAL_DAYS = 90`). Autoriza pruebas con cuentas propias en Chrome, Chromium y Brave para Java, C y C++, extensión `liokkefmgjlcllmdpdggpofhofifmbho`, con envío único iniciado por el usuario desde Algora, pestaña secundaria, captura pasiva de ID y observación pasiva del veredicto visible mediante `MutationObserver`, **0** consultas WS y **0** peticiones extra al juez.
> - **G1 (consulta automatizada WS / G2-B, `lookup=true`, `receipt=true`):** **DISEÑO ACEPTADO EN PRINCIPIO (28-12-2026), PERO SIN AUTORIZACIÓN OPERATIVA EFECTIVA** (exclusión reiterada el 29-12-2026). Permanecen obligatoriamente **`lookup=false`**, **`receipt=false`**, `hasOwnershipSource() == false` y **`#136` abierta**.
> - **Uso permanente y publicación pública de `v1.2.0`:** **`NO-GO`** (sujetos a informe anonimizado post-pruebas, validación G2 real y auditoría G3).
> - Los flags `retolab.judge.bridge-enabled`, `retolab.judge.bridge-verdict-observe-enabled`, `retolab.judge.bridge-background-tab-enabled`, `retolab.judge.bridge-auto-submit-enabled`, `retolab.judge.lookup-enabled` y `retolab.judge.receipt.enabled` permanecen en **`false`** por defecto. El flujo manual **`D+`** funciona siempre sin cuenta vinculada, sin extensión y sin red.
> - Para instalar, emparejar y operar la extensión en Chrome o Brave, consulta la [Guía de instalación y uso de Algora Judge Bridge](guia-extension-juez-bridge.md).

---

## 1. Enmiendas normativas G0 ratificadas

**Decisión del propietario, 26-12-2026.** Ratificación expresa durante la recuperación de
v1.2.0 sobre `e7e4f99`, registrada en [#148](https://github.com/ifonlob/Algora/pull/148).
Las condiciones obligatorias son:

- `D+` permanece disponible de forma independiente. La extensión solo prepara código y
  lenguaje tras acción expresa. El usuario envía exclusivamente en la plataforma oficial.
  Toda solución S8 que altere la semántica del envío humano requiere aprobación adicional.
- Identificar pasivamente el envío por su URL. Solo consultar el WS de lectura para envíos
  propios dentro de G1. Respetar cuotas, `Retry-After` y paradas HTTP 403/429. Prohibido
  capturar cookies o credenciales, automatizar envíos, eludir restricciones o extraer CE privado.
- La evidencia remota es informativa. Nunca atribuir automáticamente un veredicto al código
  local. La confirmación humana exige `attested: true` y `binding=DECLARADO`. Preservar
  los invariantes de BKT, Elo y FSRS; nunca generar valoraciones FSRS automáticamente.
- Solo tras acreditar G1 caben pruebas controladas G2 en un entorno aislado. La activación
  general y publicación de v1.2.0 requieren G1, G2 y G3 acreditadas independientemente y
  Judge Bridge plenamente operativo y validado en el juez real. D+ por sí solo no satisface esta meta.

Estas enmiendas formalizan el cambio de alcance respecto a v1.1.1 sin degradar la honestidad epistémica ni las invariantes de aprendizaje:

| Documento | Sección | Norma ratificada |
|---|---|---|
| `SPEC.md` | §13 `F-011` | Distinguir `channel` (`D_PLUS` / `BRIDGE`), `remoteEvidence` (`NONE` / `OBSERVED_ID` / `WS_CONTRASTED`) y `binding` (`DECLARADO`). Aplicar las condiciones anteriores en cada flujo. |
| `ARCHITECTURE.md` | `INV-04`, `INV-15` | Mantener separadas estado de trabajo, ejecución local, resultado consultado (sin confirmar código) y veredicto oficial declarado. Solo la confirmación humana explícita (`attested: true`) registra `official_result` y alimenta el aprendizaje (`#109`/`#110`). |
| `PRODUCT.md` | Alcance / Juez | Exigir Judge Bridge funcional y G1–G3 para `v1.2.0`; mantener `D+` permanente. |
| `ROADMAP.md` | `M8` / `v1.2.0` | Registrar puertas `G0`–`G3` y exclusión de `G4` (envío directo automático). |
| `docs/arquitectura.md` | `R-201` | Separar las condiciones del importador de catálogo respecto al puente de envío y la lectura WS por ID propio (`/ws/submission/{id}`). |
| `DESIGN.md` | Panel Juez y Ajustes | Documentar la nueva sección **Juez oficial** en Ajustes (perfil autodeclarado, aviso `403`/`429`, guía de instalación y emparejamiento MV3) y el selector dual `D+` / `Bridge` en el editor. |
| `docs/anexos/api-rest.md` | Endpoints `/judge*` | Documentar `judge.pollScope` en `/services`, `lookupEnabled` en `PUT /judge/profile` (fail-closed con `403` si el flag de servidor está apagado) y `POST /api/v1/judge-bridge/unlink` (`204 No Content`). |

### Inventario de flujos de datos y privacidad (G0)

| Dato | Origen | Destino | Persistencia / retención |
|---|---|---|---|
| Código fuente de la revisión | Servidor local Algora | `textarea` de `send.php` tras clic humano en popup MV3 (`claim` único) | No se guarda en `chrome.storage.local` ni en logs; el servidor local no duplica el código en `judge_intent` |
| Referencia S8 (UUID aleatorio) | Script aislado al observar el envío | `sessionStorage` del origen, clave `algora:s8:` + ID de entrada de navegación | Visible y modificable por la página. Se retira al detectar el candidato; si este no llega puede permanecer durante la sesión de pestaña. Sin código, token, ID de intento, ID remoto ni diagnóstico legible. La tabla que la interpreta se limita a la entrega en `chrome.storage.session`. |
| `remoteId`, `change` (`UNCHANGED`/`CHANGED`/`UNKNOWN`) | Extensión MV3 (`submission.php?id=...`) | `POST /api/v1/judge-bridge/intents/{id}/observed` | En `judge_intent` (operativa, no exportada en copia JSON) |
| ID numérico de cuenta de ¡Acepta el reto! | Declarado opcionalmente en Ajustes (**solo G2-B / `lookup=true`**) | `judge_profile` | Opcional en G2-A (`0` filas, `epoch=0`, `account_id=NULL`, sin titularidad atribuida); excluido de backups JSON v6; cambiarlo/borrarlo invalida intentos y sesión MV3 |
| Token bearer y código de emparejamiento | Servidor local (RAM) | `chrome.storage.session` (`TRUSTED_CONTEXTS`) | Solo memoria de sesión (10 min inactivo / 30 min absoluto); nunca en disco ni backups |
| Consulta WS `GET /ws/submission/{id}` | Backend aislado sin cookies | `judge_intent` (`remote_*`) | Solo si `G1` y perfil activos; `0` peticiones por defecto; sin CE privado ni avatar/nick |
| Vínculo histórico confirmado | Acción humana `attested: true` | `judge_link` (`binding='DECLARADO'`) | Exportado en Backup v6; al restaurar se marca `imported_history=true` |

### Separación entre G2-A, G2-A+, G2-B, identidad autodeclarada y titularidad acreditada

- **G2-A (`assist=true`, `lookup=false`, `verdictObserve=false`):** funciona sin `judge_profile` (`epoch=0`, `expected_account=NULL`, `judge_link.account_id=NULL`). No acredita la identidad de la cuenta del juez y no realiza consultas WS. El aislamiento entre sesiones se garantiza mediante `JudgeBridgeSessionGuard`: `POST /problems/{id}/judge-submissions` (`channel=BRIDGE`) exige sesión activa (`409 puente_no_emparejado`), vincula cada intento al `pairId` exacto que lo preparó y `/pending`, `/claim` y `/observed` rechazan intentos de cualquier otra sesión. Al ejecutar `unlink`, `DELETE /judge/bridge/pair` o sustituir sesión en `completePairing`, se adquiere `workspace FOR UPDATE` y se aíslan los intentos `BRIDGE` de la sesión saliente (`PREPARED` → `CANCELED`, `CLAIMED` → `RECONCILE`, `bridge_session_ended`), preservando `D+` y todo el histórico (`CANDIDATE`, `OBSERVED`, `DECLARED`, `judge_link`, `official_result`).
- **G2-A+ (observación pasiva de veredicto visible, desactivada por defecto en producto; acreditada para pruebas experimentales en V23 el 29-12-2026):** controlada por doble compuerta (`retolab.judge.bridge-verdict-observe-enabled=false` por defecto **y** alcance G1 `passive_submission_verdict`, activable únicamente en V23 mediante `python3 scripts/g2.py start --assist --verdict-observe --g1-auth <manifiesto> --extension-id <id>`). No utiliza claves Ed25519, recibos criptográficos ni consultas WS: observa únicamente la etiqueta visible del veredicto en la página correlacionada `/problem/submission.php?id=<n>` mediante `MutationObserver` pasivo (sin recargas, sin peticiones HTTP adicionales al juez, sin cookies, sin credenciales y sin leer bloques de errores de compilación `CE`), registra `remote_evidence='OBSERVED_ID'` (jamás `WS_CONTRASTED`, sin métricas), mantiene `binding=DECLARADO` y exige siempre confirmación humana (`attested=true`).
- **G2-A++ (envío único iniciado desde Algora + pestaña secundaria, desactivada por defecto en producto; enmienda G0 y acreditación G1 del 29-12-2026):** controlada por doble compuerta estricta (`retolab.judge.bridge-background-tab-enabled=false` y `retolab.judge.bridge-auto-submit-enabled=false` por defecto **y** los 7 alcances G1 incluyendo `background_submission_tab` y `user_initiated_auto_submit`, activable únicamente en V23 mediante `python3 scripts/g2.py start --assist --verdict-observe --background-tab --auto-submit --g1-auth <manifiesto> --extension-id <id>`). Garantiza un máximo de **1 envío por acción humana explícita** en Algora mediante compuerta atómica de un solo uso en servidor, sin reintentos automáticos (ante incertidumbre bloquea repetición y exige reconciliación humana), sin extracción de cookies ni credenciales, sin automatización de login, sin evasión de CAPTCHA, sin consultas WS ni recargas automáticas, manteniendo `remote_evidence='OBSERVED_ID'`, `binding=DECLARADO` y confirmación humana posterior.
- **Identidad autodeclarada (`judge_profile`):** dato opcional introducido manualmente por el usuario; por sí solo **no** prueba titularidad en el servidor del juez.
- **G2-B (`lookup=true`, `receipt=true`) y titularidad acreditada (`JudgeOwnership`):** conservados sin eliminar y bloqueados (*fail-closed*) hasta acordar e implementar un mecanismo criptográfico u oficial con el operador del juez. Un `accountId` autodeclarado jamás habilita `GET /ws/submission/{id}`.

### Plan de retirada / apagado seguro (Rollback a `D+`)

1. Detener la activación cambiando `retolab.judge.bridge-enabled=false`, `retolab.judge.bridge-verdict-observe-enabled=false`, `retolab.judge.bridge-background-tab-enabled=false`, `retolab.judge.bridge-auto-submit-enabled=false` y `retolab.judge.lookup-enabled=false` (valores por defecto).
2. Desvincular la extensión desde **Ajustes → Juez oficial → Desvincular extensión** (o desinstalarla en `chrome://extensions` / `brave://extensions`).
3. Eliminar opcionalmente el perfil numérico autodeclarado.
4. Todo el historial confirmado (`official_result`, `judge_link`, `learning_observation`) permanece intacto y el flujo manual `D+` sigue operando sin interrupciones.

---

## 2. Dossier G1 — Acreditación de la respuesta oficial del operador (28-12-2026)

**Acreditación G1 (28-12-2026).** El 28-12-2026 se recibió respuesta oficial del **Equipo de ¡Acepta el reto!** a través de `https://aceptaelreto.com/doc/contact.php` autorizando una **fase experimental de integración** sujeta a condiciones explícitas.
La evidencia íntegra original contiene un saludo con nombre personal del propietario y se conserva de forma privada fuera del repositorio Git; este documento recoge el análisis normativo anonimizado sin datos personales.

### Matriz de clasificación de los 7 alcances

| # | Alcance | Clasificación | Condiciones exactas, restricciones y evidencia |
|---|---|---|---|
| 1 | Autorrelleno del formulario (`send.php`) | **AUTORIZADO CON CONDICIONES** | Extensión de navegador para rellenar lenguaje y código fuente **siempre tras acción expresa del usuario**. El envío definitivo debe realizarlo **manualmente** el usuario desde la plataforma oficial. Fase experimental (90 días), cuentas propias, Java/C/C++, Chrome/Chromium/Brave. |
| 2 | Captura pasiva del identificador del envío (`submission.php?id=...`) | **AUTORIZADO CON CONDICIONES** | Captura pasiva únicamente del identificador resultante de un envío realizado por el propio usuario (sin scraping HTML ni captura de cookies/credenciales). Fase experimental (90 días), cuentas propias. |
| 3 | Consulta automatizada de resultados (`GET /ws/submission/{id}`) | **AUTORIZADO CON CONDICIONES** *(bloqueado operativamente)* | Autorizado **de manera condicionada** exclusivamente para envíos cuya titularidad haya sido acreditada previamente. Prohibida la enumeración de IDs y la consulta de envíos ajenos. **Cláusula de bloqueo expreso del operador:** *«Será necesario acordar un mecanismo de acreditación de titularidad antes de activar esta funcionalidad»* y *«hasta que dicho mecanismo quede acordado, únicamente podrá activarse el modo de asistencia al envío, manteniendo deshabilitada la consulta automática de resultados»*. |
| 4 | Cuotas y límites de utilización | **AUTORIZADO CON CONDICIONES** | Límites obligatorios confirmados para la fase experimental: **1** petición simultánea, intervalo mínimo de **10 s** entre consultas, máximo **8** consultas por envío, ventana máxima de **5 min**, e interrupción inmediata ante HTTP **403** o **429** respetando las indicaciones del servidor (`Retry-After`). El operador se reserva modificarlos según el impacto observado. Coinciden con `JudgeRequestQuota` (V23). |
| 5 | Almacenamiento y privacidad | **AUTORIZADO CON CONDICIONES** | Solo almacenamiento local y privado de los resultados de envíos propios del usuario. Prohibida expresamente la extracción de credenciales, cookies de sesión, información privada de terceros o recopilación masiva de datos. |
| 6 | Información de errores de compilación (`CE`) | **AUTORIZADO CON CONDICIONES** | Solo mediante consulta directa del usuario en la plataforma oficial. Cualquier mecanismo adicional de recuperación automatizada queda **NO AUTORIZADO** sin permiso específico. |
| 7 | Vigencia, contacto y revocación | **AUTORIZADO CON CONDICIONES** *(con aclaración pendiente sobre fecha exacta de inicio)* | Vigencia inicial de **90 días** desde su confirmación definitiva (cota conservadora fail-closed: **`2027-03-28`** contando 90 días naturales desde la recepción el `28-12-2026`). El operador se reserva suspender o revocar unilateralmente la autorización ante uso contrario o impacto negativo. Condición posterior: remitir un **informe anonimizado** de resultados e incidencias antes de valorar uso permanente. Canal registrado: `https://aceptaelreto.com/doc/contact.php` (pendiente confirmar si prefieren un contacto dedicado para revocación/incidencias y si el cómputo de 90 días empieza el `28-12-2026` o tras confirmación adicional). |

### Determinación de autorización efectiva por ámbito

| Ámbito | Autorización del operador (G1) | Aptitud técnica / frontera operativa |
|---|---|---|
| **G2-A** (asistencia al envío + captura pasiva de ID, `lookup=false`) | **SUPERADA (experimental, 90 días)** | Requiere integrar la modalidad segura `--assist` de `scripts/g2.py` y autorización expresa del propietario para ejecutar pruebas interactivas reales. |
| **Pruebas interactivas con cuentas propias** (Chrome, Chromium, Brave; Java, C, C++; `lookup=false`) | **AUTORIZADAS (experimental, 90 días)** | Pendiente de integración de PR y autorización expresa del propietario (Fase 7). |
| **G2-B** (seguimiento WS `/ws/submission/{id}`, `lookup=true`, `receipt=true`) | **DISEÑO ACEPTADO EN PRINCIPIO (28-12-2026) · SIN AUTORIZACIÓN OPERATIVA** | Acuerdo conceptual sobre recibos JWS Ed25519; siguen pendientes claves públicas oficiales (`kid`/rotación/revocación), detalles definitivos de interoperabilidad (incluido `sub` y entrega en `submission.php`), autorización expresa de la fase experimental y la issue `#136` abierta (`hasOwnershipSource() == false`). |
| **Consulta automatizada de resultados (`lookup=true`)** | **NO AUTORIZADA** hasta fase experimental expresa de G2-B | `retolab.judge.lookup-enabled=false` y `retolab.judge.receipt.enabled=false` obligatorios y *fail-closed*. |
| **Uso personal permanente** | **NO AUTORIZADO TODAVÍA** | Requiere completar pruebas experimentales y remitir informe anonimizado al operador para valorar autorización permanente. |
| **Distribución pública (`v1.2.0`)** | **NO AUTORIZADA** | Requiere autorización permanente del operador, G2 real, G3 independiente y resolución de G2-B (o enmienda formal de G0). |

### Actualizaciones verificadas del operador (28–29/12/2026)

1. **Confirmación definitiva de G2-A (`lookup=false`):** el 28-12-2026 se recibió confirmación definitiva por el mismo canal (`https://aceptaelreto.com/doc/contact.php`) que fija la vigencia de 90 días desde el `28-12-2026` hasta el `28-03-2027 00:00 CET` (`2027-03-27T23:00:00Z`) sin trámites adicionales, autorizando la matriz de 9 combinaciones (Chrome, Chromium y Brave × Java, C y C++) con envío exclusivamente manual.
2. **Autorización expresa de ampliación experimental G2-A+ (`passive_submission_verdict`, 29-12-2026):** el **29-12-2026** se recibió respuesta auténtica del **Equipo de ¡Acepta el reto!** vía `https://aceptaelreto.com/doc/contact.php` (evidencia original íntegra archivada en privado fuera del repositorio Git con permisos `0600`, SHA-256 `e77aa90a7c34377237bac9b9f72b26a5f4d88e084132db0973ab3fa8fa638479`) autorizando expresamente la modalidad experimental **G2-A+**:
   - **5 alcances exactos confirmados:** `form_autofill`, `passive_submission_id`, `passive_submission_verdict`, `local_private_storage` y `direct_ce_only`.
   - **Ámbito autorizado:** Google Chrome, Chromium y Brave; lenguajes C, C++ y Java; extensión `liokkefmgjlcllmdpdggpofhofifmbho`.
   - **Condiciones técnicas:** observación pasiva mediante `MutationObserver` únicamente sobre la información ordinaria visible en la página del envío correlacionado (incluidas transiciones estado pendiente → veredicto terminal y actualización automática en Algora); envío exclusivamente manual; **0** peticiones HTTP adicionales al juez; **0** recargas automáticas; **0** endpoints WS; sin acceso a cookies, credenciales, tokens de sesión ni datos de terceros; sin recopilación masiva; parada obligatoria ante ambigüedad, discrepancia de ID o pérdida de autorización; etiquetado explícito como resultado observado en página (sin atribuir verificación criptográfica ni WS).
   - **Discrepancia documental de fecha de vigencia (criterio fail-closed):** el punto 5 de la respuesta del 29-12-2026 indica *«mantendrá la fecha de expiración de la autorización original, el 31 de diciembre de 2027 a las 23:00 UTC»*, lo que diverge de la fecha fijada en la autorización original del 28-12-2026 (**90 días**, hasta `2027-03-27T23:00:00Z`). Aplicando el principio *fail-closed*, Algora **NO amplía el límite experimental de 90 días (`G1_MAX_EXPERIMENTAL_DAYS = 90`)** y mantiene en su manifiesto operativo la cota más restrictiva **`2027-03-27T23:00:00Z`**, pendiente de aclaración escrita del operador.
   - **Exclusión expresa de G2-B:** la respuesta confirma expresamente que esta autorización **no** activa G2-B, `/ws/submission/{id}` ni recibos criptográficos (`lookup=false`, `receipt=false`, `#136` abierta).
3. **Autorización expresa de ampliación experimental G2-A++ (`user_initiated_auto_submit` + `background_submission_tab`, 29-12-2026):** el **29-12-2026** se recibió respuesta auténtica del **Equipo de ¡Acepta el reto!** vía `https://aceptaelreto.com/doc/contact.php` (evidencia original íntegra archivada en privado fuera del repositorio Git con permisos `0600`, SHA-256 `973f9a94a48959e1cb61df8a9e27eae7a75294e9fb6bf808fc47d3f53ec198c4`) autorizando expresamente la modalidad experimental **G2-A++** con vigencia hasta **`2027-03-27T23:00:00Z`** (dentro del límite experimental de 90 días):
   - **7 alcances exactos confirmados:** `form_autofill`, `passive_submission_id`, `passive_submission_verdict`, `local_private_storage`, `direct_ce_only`, `user_initiated_auto_submit` y `background_submission_tab`.
   - **Ámbito autorizado:** Google Chrome, Chromium y Brave; lenguajes C, C++ y Java; extensión `liokkefmgjlcllmdpdggpofhofifmbho`.
   - **Condiciones vinculantes:** máximo 1 envío por acción humana explícita desde Algora; prohibidos envíos autónomos, masivos, periódicos, programados o reintentos automáticos (incluso ante incertidumbre); verificación obligatoria de problema, lenguaje, código/SHA-256 y formulario antes del envío; parada con intervención humana ante login requerido, CAPTCHA, restricción o ambigüedad; uso ordinario de la sesión del navegador sin leer ni extraer cookies, credenciales ni tokens; **0** peticiones extra de consulta, **0** recargas automáticas y **0** consultas `/ws/submission/{id}`; exclusión expresa de G2-B (`lookup=false`, `receipt=false`, `#136` abierta).
   - **Semántica de `manualSubmitOnly: true` junto a `user_initiated_auto_submit` (F6):** en el esquema `schemaVersion: 1`, `manualSubmitOnly: true` continúa exigiéndose de forma *fail-closed* tanto en `scripts/g2.py` como en `JudgeBridgeSecurity.java` porque expresa la invariante base de no autonomía (sin envíos desatendidos, programados, masivos ni reintentos automáticos). El alcance `user_initiated_auto_submit` (siempre acompañado de `background_submission_tab` y `passive_submission_verdict`, completando los 7 alcances exactos) autoriza **únicamente** el despacho de un solo envío iniciado por una acción expresa del usuario en Algora.
   - **Custodia interna frente a autenticidad externa (R6):** el almacenamiento local de la evidencia del operador con permisos `0600` fuera de Git y la comprobación de su SHA-256 acreditan **custodia e integridad interna** frente a alteraciones accidentales, pero **no sustituyen** la verificación criptográfica externa de procedencia (cabeceras originales `.eml`, firma DKIM/DMARC o identificador verificable de ticket emitido por el operador). Cuando se incorporen evidencias externas adicionales deben conservarse igualmente fuera del repositorio y sin exponer datos personales.
4. **Acuerdo técnico de principio sobre G2-B — Recibos Ed25519 (sin autorización operativa):** el 28-12-2026 se recibió respuesta auténtica del **Equipo de ¡Acepta el reto!** (procedencia: `https://aceptaelreto.com/doc/contact.php`; evidencia original íntegra archivada en privado fuera del repositorio Git por contener saludo personal) en la que consideran adecuado el mecanismo de acreditación de titularidad mediante recibos criptográficos **JWS compactos firmados con Ed25519**:
   - Obtenidos únicamente por el usuario autenticado propietario del envío desde la página de su envío tras un envío manual, sin compartir credenciales ni cookies.
   - Validez máxima de **5 minutos** y los 9 campos: `iss`, `aud` (`algora-judge-ownership`), `sub`, `submission_id`, `problem_id`, `language`, `jti`, `iat` y `exp`.
   - Verificación con claves públicas oficiales identificadas por `kid` (con procedimiento documentado de rotación y revocación) y rechazo de recibos caducados, manipulados, reutilizados, de clave desconocida o de contexto no coincidente.
   - Envío exclusivamente manual y separación expresa entre titularidad del envío e identidad del código almacenado en Algora.
   - Disposición condicional a autorizar experimentalmente `GET /ws/submission/{id}` respetando límites acordados, `HTTP 429`/`Retry-After` y parada ante `HTTP 403`.
   - **Límite normativo estricto:** los términos sobre entrega de claves, lectura WS y fase experimental están formulados en condicional (*«Proporcionaríamos»*, *«contemplaríamos autorizar experimentalmente»*, *«acordaríamos una fase experimental controlada»*). Por tanto, **aceptar el diseño NO habilita la operación real**: `lookup=false`, `receipt=false`, `hasOwnershipSource() == false` y la issue **`#136` abierta** se mantienen hasta recibir:
     1. Claves públicas oficiales (`kid`, material Ed25519) y procedimiento documentado de rotación y revocación.
     2. Detalles definitivos de interoperabilidad: valor literal de `iss`, formato y visibilidad de `sub` para el usuario (el perfil web actual no muestra un ID numérico), tipos exactos de claims/`typ` en cabecera JWS y mecanismo oficial de entrega en `submission.php`.
     3. Confirmación escrita de límites y autorización expresa de inicio y vigencia de la fase experimental controlada de G2-B.

### Presupuesto WS por envío (V23, verificación local)

`e7e4f99` limitaba cada `judge_intent` por separado y mantenía el intervalo en la JVM.
V23 añade dos tablas operativas en la misma base PostgreSQL. Quedan fuera de las copias
personales, `BORRAR` y restauración para que cambiar de espacio o de cuenta no reinicie la cuota.

- `judge_submission_budget`: una huella SHA-256 del ID numérico canónico con sal propia de
  la instalación, contador y vencimiento. No guarda el ID en claro, cuenta, código ni resultado.
  La huella es seudónima, no anónima. Se conserva incluso tras vencer para impedir la reapertura.
  Máximo ocho reservas por envío, incluida cualquier consulta fallida, y una sola ventana de
  hasta cinco minutos. Prevalece el vencimiento anterior si el intento tiene menos tiempo.
  Un rechazo por cuota deja el intento en `RECONCILE` sin GET ni escritura académica.
- `judge_request_gate`: una reserva exclusiva antes de HTTP. La reserva, la selección del
  intento y el débito WS se confirman juntos. HTTP se ejecuta fuera de la transacción.
  El siguiente WS espera al menos diez segundos **desde el cierre** de la petición anterior.
  El importador adquiere el mismo turno, espera tras un WS y, si el servidor permite lookup,
  aplica el intervalo también entre sus propias peticiones. Con lookup desactivado se conserva
  la cadencia propia del catálogo. No hay coordinación entre instalaciones con bases distintas:
  no ejecutar varios laboratorios ni otras consultas en paralelo durante G2.
- Tras un reinicio normal, permanecen el intervalo y los débitos. Si se interrumpe el proceso
  con una reserva en curso, la recuperación del lease del intento **no** libera la reserva global.
  El cierre incierto bloquea también el catálogo. Inspección local sin identificadores:
  `SELECT ticket IS NOT NULL AS ocupado, reserved_at, next_ws_at, next_catalog_at FROM judge_request_gate;`.
  Si el turno persiste sin proceso activo, detener las consultas, conservar la base y revisar
  el incidente con el operador. No borrar la reserva ni recrear la base para reintentar.
- Actualizar con los procesos antiguos detenidos. V23 consolida por ID las lecturas conocidas
  en V22 y conserva la ventana más restrictiva y las paradas. No puede reconstruir el consumo
  de IDs borrados o sustituidos antes de la migración. Usar solo envíos nuevos y autorizados en G2.

**Control previo de titularidad.** El perfil es autodeclarado. Una URL, la correlación S8,
el vínculo con la extensión, una declaración manual y el historial de copias carecen por sí
solos de autoridad para consultar. El backend exige una prueba local independiente vinculada a
intento, generación, juez, época del perfil, cuenta, ID remoto, problema y lenguaje. Para iniciar
automáticamente desde el puente exige además `CLAIMED`, `UNCHANGED` y `SUBMISSION_PAGE`.
Se comprueba al programar, antes de consumir cuota y antes de cada GET, incluidos los reintentos.
Una revocación después de reservar conserva el débito por precaución. También se contrasta
la respuesta tras el GET. Un fallo de titularidad nunca genera una consulta exploratoria.

**Bloqueo de producción (WS / G2-B):** aunque G1 quedó acreditada experimentalmente el 28-12-2026 para el modo de asistencia al envío (`G2-A`, `lookup=false`), la activación de WS/G2-B permanece bloqueada hasta acordar con el operador qué evidencia
independiente puede obtenerse sin consultar el ID ni acceder a credenciales. `JudgeOwnership`
solo tiene implementaciones en pruebas. La distribución indica `lookup=false` incluso si
se enciende accidentalmente el flag; la API rechaza activar la preferencia. Antes de G2-B con WS
hay que implementar y auditar la fuente autorizada, su caducidad y revocación.
El límite de ocho y las demás cuotas deberán ajustarse si el operador exige más restricciones.

### Borrador histórico de la consulta inicial (`https://aceptaelreto.com/doc/contact.php`)

> *Referencia histórica anterior a la respuesta recibida el 28-12-2026. Para el seguimiento sobre `JudgeOwnership` y aclaración de fecha de vigencia, ver [`docs/titularidad-y-autorizacion-g1.md`](titularidad-y-autorizacion-g1.md) §4.*

> **Asunto:** Consulta de autorización para asistente local de estudio (sin autoenvío ni redistribución)
>
> Hola equipo de ¡Acepta el reto!,
>
> Soy desarrollador de **Algora**, una aplicación personal, local y monousuario para practicar problemas de programación (Java, C y C++). La herramienta nunca automatiza el inicio de sesión, no envía soluciones automáticamente, no almacena contraseñas ni cookies, no elude CAPTCHA/restricciones y no redistribuye enunciados ni datos.
>
> Antes de activar una integración opcional (**Judge Bridge**), quiero pedir autorización expresa y conocer vuestras condiciones para los siguientes alcances separados:
>
> 1. Una extensión de navegador (Chrome/Brave, Manifest V3) que, **solo tras clic explícito del usuario**, rellena el código y el lenguaje en `/problem/send.php?id={num}`. El usuario siempre revisa y pulsa «Enviar» manualmente.
> 2. La lectura únicamente del parámetro `id` de la URL `/problem/submission.php?id={num}` tras el envío humano (sin leer ni guardar HTML privado ni errores de compilación).
> 3. Consultas puntuales `GET https://aceptaelreto.com/ws/submission/{num}` (sin cookies, 1 en vuelo, mínimo 10 s entre peticiones, máximo 8 lecturas por envío y 5 min de ventana, parada persistente inmediata ante HTTP 403/429 respetando `Retry-After`) para mostrar el veredicto y métricas al usuario en su cuaderno local antes de su confirmación manual.
> 4. La conservación exclusivamente local y privada de `num`, veredicto, tiempo, memoria, ranking y fecha en la base personal del usuario (sin publicación ni compartición).
> 5. Indicación de si existe un límite de frecuencia recomendado o un entorno/problema de pruebas para validar la integración de forma respetuosa.
> 6. ¿Qué evidencia admitís para acreditar, **antes del primer GET**, que un envío pertenece a la cuenta del usuario? ¿Disponéis de un comprobante verificable localmente que vincule cuenta e ID sin compartir credenciales ni consultar envíos de titularidad incierta? Agradeceríamos detalles sobre su vigencia y revocación.
>
> Si cualquiera de estos alcances no está permitido o preferís que no se utilice, mantendremos únicamente el flujo manual (enlace al problema y registro declarado por el usuario).
>
> Agradezco de antemano vuestro tiempo y respuesta. Indicad también por favor si existen condiciones de vigencia o un canal preferente para avisos/revocación.

### Registro de procedencia y condiciones

| Campo | Valor |
|---|---|
| Fecha de recepción | `2026-12-28` |
| Canal / procedencia | `https://aceptaelreto.com/doc/contact.php` (Equipo de ¡Acepta el reto!) |
| Evidencia original | Conservada de forma privada por el propietario (contiene saludo con nombre personal; excluida del repositorio público) |
| Alcance acreditado hoy | **G2-A experimental (`lookup=false`)**: autorrelleno tras acción expresa (envío exclusivamente manual), captura pasiva de ID, almacenamiento local privado, CE solo por consulta directa; pruebas con cuentas propias en Chrome, Chromium y Brave para Java, C y C++ |
| Mecanismo de acreditación de cuenta e ID previo al GET (`JudgeOwnership`) | **Pendiente de estudio y acuerdo conjunto con el operador** (el operador ha ofrecido estudiarlo conjuntamente y exige mantener desactivada la consulta automática WS hasta entonces) |
| Fuera de alcance / prohibido | Envío automático, enumeración de IDs, consulta de envíos ajenos, credenciales, cookies de sesión, scraping de CE privado, recopilación masiva, uso permanente y distribución pública sin valoración posterior |
| Cuota confirmada (fase experimental) | 1 petición simultánea, intervalo mínimo ≥10 s, máximo 8 consultas por envío, ventana máxima de 5 min, interrupción inmediata ante HTTP 403/429 respetando indicaciones del servidor (sujeta a ajuste por impacto) |
| Vigencia y revisión | 90 días iniciales desde confirmación definitiva (cota conservadora fail-closed: `2027-03-28`); requiere informe anonimizado de pruebas e incidencias antes de valorar uso permanente |
| Contacto y revocación | Revocación o suspensión unilateral del operador ante incumplimiento o impacto negativo; canal conocido `https://aceptaelreto.com/doc/contact.php` (aclarar si existe buzón específico y fecha exacta de inicio del cómputo) |

---

## 3. Gestión de bloqueos persistentes `403`/`429` (`judge_poll_scope`) y levantamiento autorizado

### Semántica implementada (`V22__judge_poll_scope.sql`)

- Tabla operativa `judge_poll_scope` independiente del espacio de trabajo:
  - **No se exporta** en copias JSON v6.
  - **No se borra** con `POST /api/v1/personal-data/deletion` (`BORRAR`) ni al restaurar una copia JSON.
  - **No existe endpoint HTTP/UI** para saltarse o limpiar el bloqueo (`clearScopeStop()` carece de llamantes en producción).
- **Reglas de dominancia concurrente (`FOR UPDATE`) y coordinación catálogo + WS (`JudgeRequestQuota`):**
  - `403` domina sobre `429` y fija `blocked_until = NULL` (parada **permanente**).
  - `Retry-After` se valida de forma estricta según RFC 9110 §10.2.3 (`JudgeWsClient.parseRetryAfter`): exige **una única cabecera**, dígitos ASCII `^[0-9]+$` en `1..86400` (sin signo `+`) o `IMF-fixdate` exacta sin división por coma en `(0, 24h]`. Ante cabecera ausente, múltiple, inválida o espera superior a 24 h, se detiene indefinidamente para revisión. Nunca se reduce una espera larga a 24 h. La parada indefinida domina sobre `429` acotado.
  - Entre dos `429` acotados prevalece `max(blocked_until)`.
  - Solo un `429` con `blocked_until` vencido se reabre de forma perezosa.
  - `JudgeRequestQuota.reserve(...)` consulta `judge_poll_scope` también para tráfico de **catálogo** (`Importer`), y `Importer` propaga cualquier `403`/`429` remoto (con `parseRetryAfter`) al mismo ámbito unificado (`activeScopeStop` / `recordScopeStop`).
  - Al registrar una parada, todos los intentos en `POLLING` pasan a `RECONCILE` y `claimNextDue`/`recordObserved`/`reconcile`/`admitBeforeTransport` bloquean nuevos sondeos.
- **Admisión de titularidad en dos fases (`verifyOwnershipLocked` + `admitBeforeTransport`):** lectura inicial sin bloqueo seguida de una transacción corta `FOR SHARE` sobre `workspace`, `judge_profile`, `judge_poll_scope` y `judge_intent` que reconfirma generación, época, cuenta, `lookupEnabled`, versión, estado `POLLING`, lease, ventana, parada de ámbito y segunda llamada a `ownership.find` antes de emitir HTTP fuera de toda transacción SQL. En producción `hasOwnershipSource()` sigue devolviendo `false` (sin proveedor real acreditado).
- **Flags por defecto:** `lookup=false` y `assist=false` fuera de ensayos locales simulados en loopback expresamente autorizados (como la suite aislada `extension/tests/real-bridge-contract.spec.mjs`).
- **Limitación residual F2 documentada (aceptada por Astra):** restaurar un `pg_dump` anterior a la parada o migrar el cuaderno a una base nueva mediante copia JSON reinicia `judge_poll_scope` porque es estado operativo de instalación, no histórico pedagógico. En el modelo monousuario local equivale a reinstalar la aplicación; nunca usar una restauración para evadir un `403`/`429` activo del operador.

### Procedimiento de levantamiento autorizado (solo para `403` permanente o `429` indefinido)

Antes de levantar manualmente una parada persistente:
1. Verificar la **causa raíz** (cuota excedida, configuración de red, revocación de permiso, mantenimiento) en logs del backend (`judge_poller evento=ambito_detenido`).
2. Confirmar que **no** existe una revocación vigente del operador (G1). Si fue un `403` por prohibición o bloqueo deliberado, **no levantar la parada** y mantener solo `D+`.
3. Solo tras corregir la causa y contar con autorización vigente del operador, ejecutar en PostgreSQL de forma auditada:

```sql
-- 1. Inspeccionar estado actual (solo lectura)
SELECT judge, stopped, http_status, blocked_until, reason, updated_at
FROM judge_poll_scope;

-- 2. Levantamiento autorizado (solo tras confirmar causa resuelta y permiso G1 vigente)
UPDATE judge_poll_scope
SET stopped = false, http_status = NULL, blocked_until = NULL,
    reason = 'Levantado por operador tras corregir causa (AAAA-MM-DD)',
    updated_at = statement_timestamp()
WHERE judge = 'ACEPTA_EL_RETO';
```

4. Comprobar en **Ajustes → Juez oficial** (o `GET /api/v1/services`) que `judge.pollScope.stopped` pasa a `false`. Los intentos que pasaron a `RECONCILE` **no** se reactivan automáticamente; requieren conciliación manual explícita si procede.

---

## 4. Protocolo G2 — Validación autenticada real en Chrome y Brave con Shields activo

> Ejecutar **únicamente después de**: (a) ratificación de **G0**, (b) autorización expresa **G1** y (c) sesión autenticada aportada manualmente por el propietario. Usar siempre un problema de prueba propio/permitido y un entorno aislado (no la instancia personal).

### Lista de verificación obligatoria

| Paso | Comprobación en Chrome | Comprobación en Brave (Shields **activo**) | Evidencia anonimizada |
|---|---|---|---|
| 1. Instalación MV3 | Cargar `extension/` en `chrome://extensions`; anotar ID de 32 letras | Cargar `extension/` en `brave://extensions`; anotar ID de 32 letras | Captura sin cookies ni rutas personales |
| 2. Emparejamiento | Ajustes → generar código (90 s) → popup → `Paired` | Igual, verificando si Shields bloquea loopback `127.0.0.1` | Resultado y avisos exactos sin relajar Shields |
| 3. Selector `send.php` | Verificar `form`, si hay uno o dos `<textarea>` (código + comentario), presencia/precedencia de `<input type="file">`, `value`/`textContent` exactos del `<select>` (Java/C/C++ y si hay variantes múltiples como `C++11`/`C++17`), campos ocultos de ID (`problem`/`id`), dominio apex (`aceptaelreto.com` vs `www.`), codificación UTF-8/CRLF y `action` real | Igual | Estructura anonimizada (sin valores de CSRF/sesión) |
| 4. Precarga sin autoenvío | Abrir `/problem/send.php?id=<prueba>`, preparar `BRIDGE`, pulsar «Preparar formulario en esta pestaña» en popup; comprobar `submitCount=0`, código/lenguaje exactos y que un posible comentario o `<input type="file">` no se altera (`FILE_INPUT_OCCUPIED` / `CHANGED`) | Igual | Confirmación visual + SHA-256 coincidente |
| 5. Envío humano | Revisar y pulsar **Enviar** manualmente; comprobar URL exacta tras redirección (`/problem/submission.php?id=<num>`, sin parámetros extra ni `#`, y sin activación en `/statistics/submissions.php`) | Igual | ID anonimizado (`<ID>`) |
| 6. Seguimiento WS | Solo con G1 y prueba de titularidad verificada antes del GET. Si falta, detener y conservar D+. Contrastar `num`, `user.id`, `problem.num`, `language`, `result`, **unidades reales de `executionTime` y `memoryUsed`** (frente a la presentación HTML en segundos), `ranking`, `submissionDate` y ausencia de recargas automáticas en `CE`/`RTE` | Igual | Método de verificación y JSON anonimizados (sin comprobante, nick, avatar ni nombre) |
| 7. Confirmación y aprendizaje | En Algora, comprobar estado `OBSERVED`/`WS_CONTRASTED`, marcar atestación humana, confirmar `AC` / no-`AC` (incl. `CE` con enlace directo), verificar sesión y observación única | Igual | Conteos SQL `official_result=1`, `learning_observation=1`, `binding='DECLARADO'` |
| 8. Estados negativos | Comprobar detección de `LOGIN_REQUIRED` (incluyendo página solo con texto *«debes hacer login»*), `CHALLENGE_DETECTED` (si aparece) y `UNKNOWN_FORM` (fallback a `D+`) | Igual | Estado reportado en popup |
| 9. `D+` sin extensión | Desvincular extensión y completar flujo manual completo | Igual | Estado `D+` operativo |

### Plantilla de discrepancias de selectores / WS (si se detectan en G2)

Los hallazgos del contraste diferencial *clean-room* con *AceptaElReto Sync v2.0* y su matriz de compatibilidad se detallan en [contraste-tecnico-juez-bridge-sync.md](contraste-tecnico-juez-bridge-sync.md).

- ¿El formulario real usa solo `<input type="file">`, `<textarea>` dual (código + comentario) con otros atributos, `<select>` con múltiples variantes (`C++11`/`C++17`) o radio buttons? → Adaptar `locateCandidateForm()` y `findLanguageOption()` en `extension/src/content_send.js` con TDD y fixture anonimizada antes de re-ejecutar G2.
- ¿La redirección tras enviar cae en `/problem/submission.php?id=...` o en `/problem/sent.php` / `/user/submissions.php` / con `#` o parámetros extra? → Ajustar `content_submission.js` / `manifest.json` solo con evidencia real.
- ¿El dominio autenticado usa `www.aceptaelreto.com` en vez del apex `aceptaelreto.com`? → Verificar antes de ampliar ningún `matches`.
- ¿Las unidades reales de `executionTime` (¿segundos o ms?) y `memoryUsed` (¿KiB o bytes?) coinciden con `JudgeVerdictMapper.java`? → Verificar con un `AC` real y añadir test de regresión.
