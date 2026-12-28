# Auditoría diferencial final de Algora v1.2.0-rc.2 (#167) · 28 de diciembre de 2026

**Objeto auditado:** [PR #167](https://github.com/ifonlob/Algora/pull/167) (pila diferencial `#164`–`#167` sobre `#162`), recuperado desde GitHub en un worktree aislado:
- **Commit SHA exacto:** `6f6f2e88ec79b252a737bbe34ee7ebb2b0e8c1d3`
- **Árbol Git exacto (`HEAD^{tree}`):** `986fc08b68abfd422cfdfaa6ad4e83c83416cd85`
- **Subárboles de código:** `backend` = `0282ffc1b7eeff5a6084d1798bab4c3dbf195df2` · `extension` = `92482354a83d177cec4416c05a1241dda5c38a44` (idénticos a PR `#166`, `2883f255bb1a2b3ca32fdf791445739e0081aafc`).
- **Auditoría anterior:** [PR #163](https://github.com/ifonlob/Algora/pull/163) (`1c6a09669901b43e7c17c0751d318fa7c538e005`), base común `#162` (`1941f1dc7a8f43106989166f1fcdd32cde0123b7`). Diff `#162..#167`: 11 archivos (`+878/-22`).
- **Referencias consultadas:** `AGENTS.md` (antecedente `0691dc0ccdd2506fcf786ec7b6712185e1a243fc`), contratos G0 (`SPEC.md` `F-011`, `ARCHITECTURE.md` `INV-04`/`INV-15`, `docs/juez-oficial-autorizacion-y-operacion.md`, `docs/titularidad-y-autorizacion-g1.md`), [dossier-auditoria-2-v1.2.0.md](dossier-auditoria-2-v1.2.0.md), [certificacion-v1.2.0.md](certificacion-v1.2.0.md), [verificacion.md](verificacion.md), [protocolo-g2-interactivo-v1.2.0.md](protocolo-g2-interactivo-v1.2.0.md) y evidencias de `#164`–`#167`.
- **Aislamiento:** cero modificaciones al producto; este informe y sus sondas viven en la rama independiente `audit/167-independent`. Cero contacto con `aceptaelreto.com`, cero fusiones, cero publicación y cero modificaciones en instalaciones personales (`55432`) ni en los laboratorios V22/V23. Extractos anonimizados en [`scripts/audit167/evidence.txt`](../scripts/audit167/evidence.txt).

---

## 1. Cuatro veredictos independientes (aptitud técnica vs autorización efectiva)

Se separa de forma estricta **aptitud técnica** de **autorización efectiva**: **`G1` sigue PENDIENTE**, **no existe proveedor de producción de `JudgeOwnership` (`hasOwnershipSource() == false`)**, y **G0 no se ha ampliado**.

| # | Decisión | Aptitud técnica | Autorización efectiva | Veredicto final | Motivo determinante |
|---|---|---|---|---|---|
| 1 | **Integración interna** (`#156`–`#167`) | **GO** | N/A *(consolidación interna de ramas; sin fusión ejecutada por esta auditoría)* | **GO técnico (integración interna)** | Todos los hallazgos P0/P1/P2 de `#154`, `#155` y `#163` —incluida la regresión P2 `A2-01`— están verificados como cerrados sobre `6f6f2e88`. CI (`52287924578`, 7/7), distribución (`52287934109`, 6/6 + corpus congelado) y 10/10 mutantes pasan sobre el **mismo SHA exacto**, sin regresiones. Solo subsisten dos P3 menores no bloqueantes (`A3-01` y `A3-02`). |
| 2 | **G2-A** (asistencia real en laboratorio V23 aislado: autorrelleno tras clic humano, envío manual, ID pasivo por URL y confirmación `attested: true`, con **`lookup=false`** y `RETOLAB_LOAD_SAMPLES=false`) | **GO técnico** | **NO-GO (`G1` PENDIENTE)** | **GO técnico / NO-GO operativo** | Ningún bloqueante P0/P1/P2 en el plano G2-A (`service_worker.js`, `popup.js`, `content_send.js`, `content_submission.js`, S8 nativo, `UNLINK_UNCONFIRMED`, `D+`, cierre atómico, BKT/Elo/FSRS, aislamiento R-101, Backup v6). Bloqueado exclusivamente por la falta de acreditación auténtica de `G1` para G2-A. |
| 3 | **G2-B** (integración WS completa `/ws/submission/{id}` y titularidad autorizada) | **NO-GO técnico** | **NO-GO (`G1` PENDIENTE)** | **NO-GO técnico y operativo** | Aunque `A2-01` (parada compartida catálogo/WS) y `A2-03` (`M7a`–`M7g`/`M7f`) están cerrados, **sigue sin existir proveedor de producción de `JudgeOwnership` (`hasOwnershipSource() == false`)**. Sin fuente legítima acordada con el operador (o enmienda formal de G0 + G1 ampliada e implementación auditada), el plano WS es técnicamente inviable. |
| 4 | **Publicación funcional de `v1.2.0`** | **NO-GO técnico** | **NO-GO (`G1`/`G2`/`G3` pendientes)** | **NO-GO** | Faltan: acreditación auténtica `G1`, resolución e implementación auditada de `JudgeOwnership` (o decisión normativa Vía A/B), ejecución real `G2-A` y `G2-B`, auditoría independiente `G3` y decisión explícita del propietario. |

---

## 2. Auditoría diferencial adversarial de `A2-01` – `A2-04`

### 2.1 `A2-01` (P2 · PR `#164`, `a28f09c`) — **CERRADO**

Verificado mediante análisis forense de bytecode (`javap -c -p Importer.class`), la suite permanente `ImporterSourceLimitTest` (6/6 PASS) y 4 pruebas adversariales independientes con transporte HTTP simulado en `scripts/audit167/Independent167Test.java` (ejecutadas sobre `git archive 6f6f2e88`):

- **Bytecode confirmado:** en `Importer.fetch`, la tabla de excepciones captura `Class es/retolab/Importer$SourceLimit` (`420..561 -> 581`) estrictamente antes de `Class java/io/IOException` (`420..561 -> 586`), con `finally` (`any -> 608`) ejecutando `quota.finish(...)`.
- **Propagación y ausencia de reintentos indebidos:**
  - `attempt 0` con `403` (ignorando `Retry-After`) o `429` (`Retry-After: 1` o inválido `+60`): `1` sola petición HTTP, `< 900 ms`, `SourceLimit` propagada y parada persistida en `judge_poll_scope`.
  - `attempt 1` con `403` o `429` tras `500` **y** tras cierre abrupto TCP real (`ServerSocket` + `SO_LINGER=0` provocando `IOException` en `attempt 0`): propaga `SourceLimit`, persiste parada `429`/`403`, libera `judge_request_gate` (`ticket IS NULL`) y emite exactamente `2` intentos (`AUDIT167_A201_IOEX_THEN_429 PASS`).
  - Parada concurrente `403` registrada durante la pausa de `900 ms` entre `attempt 0` (`500`) y `attempt 1`: `attempt 1` aborta con `SourceLimit` sin emitir un segundo GET (`hits=1`, `AUDIT167_A201_MID_SLEEP_STOP PASS`).
  - Persistencia atómica previa a liberación de turno: `recordScopeStop` confirma en PostgreSQL antes de `quota.finish(...)` en `finally` (ningún competidor concurrente obtiene ticket antes de ver el `403`).
- **`addOptionalMetadata`:** un `403`/`429` en `credits.php` (intento 0 o 1) propaga `SourceLimit` y **cortocircuita** (`0` llamadas a `/ws/problem/{id}/cat`); un `404` no limitante en `credits.php` se ignora de forma segura y permite consultar `/ws/problem/{id}/cat`, donde un `429` con múltiples cabeceras `Retry-After` propaga `SourceLimit` con parada indefinida (`blocked_until = NULL`, `AUDIT167_A201_OPTIONAL_METADATA PASS`).
- **Barrera de producción:** el constructor `@Autowired` mantiene `allowLoopbackForTests=false` y rechaza loopback/orígenes externos mediante `verifyDestination`; el constructor de pruebas exige `http://127.0.0.1` y puerto exacto (`AUDIT167_A201_LOOPBACK_GUARD PASS`).
- **Mutante `M9-importer-source-limit`:** **DETECTADO**.

### 2.2 `A2-02` (P3 · PR `#165`, `9d77679`) — **CERRADO** *(nuevo hallazgo residual P3 `A3-01` en `handleDeliverIntent`)*

Verificado mediante `node --test` (27/27 PASS) y la sonda adversarial independiente `node scripts/audit167/sw_adversarial.mjs`:

- **Sondas originales reproducidas:** matriz `#154` `unresolved=0/23`, `unlinkOkOn429=0`; matriz `UNLINK_UNCONFIRMED` `6/6`; sonda `#163` `200` tardío en `FETCH_PENDING` tras `PAIR`: **`leaked=false`**, `error=PAIR_EPOCH_MISMATCH`, `pairEpoch=2`, `pendingId=null`.
- **Nuevas intercalaciones adversariales en `handleFetchPending`:** todas superadas con aislamiento estricto:
  - Re-emparejamiento con **mismo `pairEpoch=1`** y distinto `bearerToken` → `PAIR_EPOCH_MISMATCH` (`AUDIT167_SAME_EPOCH_NEW_TOKEN_BLOCKED PASS`).
  - `UNLINK` fallando con `429` (`UNLINK_UNCONFIRMED`, sesión local borrada) mientras `FETCH_PENDING` vuela → `200` tardío rechazado (`SESSION_CLEARED`, `store.size=0`, `AUDIT167_UNLINK_429_LATE_200_ISOLATED PASS`).
  - Cambio de cuenta (`409 perfil_cambiado`, `409 espacio_cambiado`, `401`, `403`) tardío de sesión A tras emparejar sesión B → **4/4 aislados** (sesión B y su `PENDING_KEY` intactos).
  - Expiración local de `PAIRING_KEY` durante `FETCH_PENDING` en vuelo → `SESSION_CLEARED`, `store.size=0`.
  - `PAIR` fallido `401` (`INVALID_PAIRING_CODE`) preserva sesión A; `PAIR` fallido `403` (`SESSION_CLEARED`) invalida sesión A y descarta `200` tardío.
- **Ausencia de deadlocks:** el grafo de bloqueos en `service_worker.js` mantiene un DAG estricto `tabStorageKey -> PAIRING_KEY -> PENDING_KEY` sin ciclos; estrés concurrente de 70 operaciones simultáneas (`SEND_PAGE_READY`, `FETCH_PENDING`, `DELIVER_INTENT`, `PAIR`, `STATUS`, `SUBMISSION_CANDIDATE`, `UNLINK` en 3 pestañas) resolvió **`70/70`**, `timedOut=0`, `storage.local=0`.
- **Mutante `M10-sw-late-fetch-pending`:** **DETECTADO**.
- **Nuevo hallazgo residual P3 (`A3-01`, no bloqueante):** al extender la intercalación adversarial al manejador hermano `handleDeliverIntent` (`extension/src/service_worker.js:735-835`), si `/claim` de sesión A está en vuelo mientras el usuario re-empareja a sesión B (`PAIR` + `FETCH_PENDING`) o desvincula (`UNLINK`), y `/claim` devuelve `500`/timeout o un `200` tardío (`DOCUMENT_CHANGED_AFTER_CLAIM`):
  - `handleDeliverIntent` no revalida `PAIRING_KEY` antes de escribir `CLAIM_LOST` en `session:tab:<tabId>` ni antes de borrar `PENDING_KEY`.
  - Reproducido: `AUDIT167_DELIVER_RACE mode=500/200 wipedSessionBPending=true leakedStaleTab=true tabState=CLAIM_LOST tabPairEpoch=1` y `AUDIT167_DELIVER_UNLINK_RESIDUAL storeSize=1 keys=["session:tab:10"]`.
  - **Por qué es P3 y no bloquea integración interna ni G2-A:** nunca entrega código fuente (`chrome.tabs.sendMessage` no se invoca porque `latestTabState` ya fue limpiado), nunca guarda código en `session:tab:*`, nunca produce correlación S8 ni atribución errónea (el servidor rechaza tokens/épocas antiguas), no produce deadlocks y `storage.local` permanece en `0`. Su único efecto es de higiene de UI local en una carrera sub-segundo (requeriría volver a pulsar «Buscar intento pendiente» en la sesión B o dejaría una entrada inofensiva `CLAIM_LOST` hasta recargar/cerrar pestaña).

### 2.3 `A2-03` (P3 · PR `#166`, `2883f25`) — **CERRADO** *(auditoría independiente de `M7f` confirmada)*

Ejecutado con `python3 -Bu scripts/audit167/mutants_audit.py` sobre copia limpia `git archive 6f6f2e88ec79b252a737bbe34ee7ebb2b0e8c1d3`:

1. **Suite oficial (`scripts/cert/verify-mutants.py`):** **10/10 DETECTADOS** (`M1`–`M10`).
2. **7 sub-mutantes originales exactos de `#163` (`M7a`–`M7g`, sin alterar) frente a `JudgeAuditRegressionTest,JudgePollerTest,JudgeSubmissionsTest`:** **6/7 DETECTADOS, 1/7 SOBREVIVIÓ (`M7f-phase2-pollExpiresAt-only`)**.

| Sub-mutante | Resultado sobre `6f6f2e88` | Pruebas que lo detectan |
|---|---|---|
| `M7a-second-ownership-find-only` | **DETECTADO** | `JudgeAuditRegressionTest#phase2IsolatesExternalProofRevocationWithoutDbChange`, `JudgePollerTest#queuedOwnershipIsRecheckedBeforeBudgetAndAfterReservation` |
| `M7b-phase2-lockedGen-only` | **DETECTADO** | `JudgeAuditRegressionTest#phase2IsolatesWorkspaceGenerationFlipDuringProofRead` |
| `M7c-phase2-lockedProfile-only` | **DETECTADO** | `JudgeAuditRegressionTest#phase2IsolatesProfileLookupDisableDuringProofRead` |
| `M7d-phase2-lockedScope-only` | **DETECTADO** | `JudgeAuditRegressionTest#phase2IsolatesScopeStopWithoutIntentMutationDuringProofRead` |
| `M7e-phase2-lockedIntent-only` | **DETECTADO** | `JudgeAuditRegressionTest#phase2IsolatesIntentCancellationViaPublicApiDuringProofRead` |
| `M7f-phase2-pollExpiresAt-only` | **SOBREVIVE (redundancia confirmada)** | Ver auditoría independiente a continuación |
| `M7g-poller-pre-transport-admitBeforeTransport` | **DETECTADO** | `JudgeAuditRegressionTest#pollerAdmitBeforeTransportBlocksHttpWhenProofRevokedAfterReservation` (+ 2 en `JudgePollerTest`) |

3. **Auditoría independiente de la demostración de redundancia de `M7f`:**
   - **Caminos normales de aplicación:** `poll_expires_at` solo se escribe con `COALESCE(poll_expires_at, statement_timestamp() + interval '5 minutes')` en `JudgeSubmissions.java:321,971` (write-once, nunca se acorta). En `verifyOwnershipLocked`, fase 1 (`línea 450`) y fase 2 (`línea 515`) evalúan exactamente el mismo predicado `!checkExpiryAt.isBefore(pollExpiresAt.toInstant())` con el mismo parámetro inmutable `checkExpiryAt`. En `owns()`, `checkExpiryAt == null`.
   - **Filas legacy (`poll_expires_at IS NULL` en estado `POLLING`):** verificado en PostgreSQL 17 (`AUDIT167_M7F_LEGACY_NULL_API_IMMUTABLE PASS`). Ninguna API pública muta `poll_expires_at` de una fila en `POLLING` sin cambiar `state`/`version` (`reconcile` devuelve `409`; `recordObserved` devuelve `applied=false`; `cancel`/`recordScopeStop` cambian `state` y `version`, lo que ya captura `M7e`). La migración `V23__judge_request_budget.sql` solo lee `judge_intent` hacia `judge_submission_budget` sin modificar `judge_intent`. Solo un `UPDATE` SQL manual fuera de banda que sobrescribiera `poll_expires_at` sin incrementar `version` podría diferenciar fase 2 de fase 1.
   - **Importaciones (`Backup.restore` e `Importer`):** verificado en PostgreSQL 17 (`AUDIT167_BACKUP_V6_PRIVACY_AND_NO_INTENT_IMPORT PASS`). `Backup.TABLES` excluye `judge_intent`, `Backup.restore()` ejecuta explícitamente `DELETE FROM judge_intent` y nunca importa filas operativas, e `Importer` nunca accede a `judge_intent`.
   - **Expiración temporal (matiz independiente verificado en vivo, `AUDIT167_M7F_TEMPORAL_EXPIRATION PASS`):** dado que fase 2 usa el `Instant` congelado `checkExpiryAt` (y no `statement_timestamp()` ni un `clock.instant()` fresco), si el reloj de pared vence `poll_expires_at` **durante** la ejecución de `ownership.find()`, `verifyOwnershipLocked` **no** lo rechaza ni siquiera con `M7f` presente (`frozenParamPassedPhase2=true`). Sin embargo, esa ventana temporal queda **efectivamente cerrada inmediatamente después** en `JudgePoller.pollOnce()` (`JudgePoller.java:132`, comprobando `!clock.instant().isBefore(task.pollExpiresAt().toInstant())` con reloj fresco antes de `client.fetch`), emitiendo **`0` peticiones HTTP** y pasando el intento a `RECONCILE` (`quota_exhausted`). En consecuencia, la demostración de redundancia de `M7f` es técnicamente sólida y conservar la guarda sin manipular el mutante es correcto.

### 2.4 `A2-04` (P3 · PR `#167`, `6f6f2e8`) — **CERRADO** *(detalles cosméticos `A3-02`)*

- `.github/workflows/release.yml:73` retiró `github.head_ref == 'release/v1.1.0'` (comprobado por `grep`: la única mención restante en el repo es el caso de prueba sintético de `scripts/tests/task.sh`).
- `scripts/cert/run-candidate-ci.sh` apunta a `docs/v120-audit2-closure-and-dossier`; validado `--expected-sha 6f6f2e88ec79b252a737bbe34ee7ebb2b0e8c1d3 --with-release 1.2.0-rc.2 --frozen --dry-run`.
- `scripts/ci/publication.py`: exit `0`; `scripts/tests/task.sh`: `OK`; `Documentación y seguridad` en CI `52287924578` (incluido `shellcheck`): `success`.
- **Observaciones cosméticas menores (`A3-02`, P3 no bloqueante):** (a) `scripts/cert/verify-mutants.py:2,154` mantiene el texto `"8 mutantes"` aunque ejecuta `10/10` mutantes; (b) `docs/dossier-auditoria-2-v1.2.0.md` §3.1/§3.2 conserva el bloque histórico de `7a64560` y remite al comentario de PR `#167` para las ejecuciones finales sobre `6f6f2e88` (trazable y honesto según §1, aunque convendría consolidarlo si se actualiza el dossier antes de G3).

---

## 3. Verificación de no-regresión (P1 originales, S8, D+, envío humano, aislamiento, BKT/Elo/FSRS y privacidad de backups)

| Área | Comprobación independiente ejecutada sobre `6f6f2e88ec79b252a737bbe34ee7ebb2b0e8c1d3` | Resultado |
|---|---|---|
| **3 P1 originales** (`#150` lock SW, `#152` titularidad/carreras, `#149` `Retry-After`) | `sw_adversarial.mjs` (`0/23`, `70/70`), `JudgeAuditRegressionTest` + `M3`/`M5`/`M7`/`M7a`–`M7e`/`M7g` + `Independent167Test#nonRegression_productionHasOwnershipSourceFalseAndRejectsLookupEnable` | **PASS** |
| **S8 y extensión MV3** | `node --test` (`27/27`), `popup-ui.spec.mjs` (Chromium + Brave), `bridge-mv3.spec.mjs` (Chromium + Brave: `S1`–`S9`, `S8` 0ms/250ms `UNCHANGED`/`CHANGED`, `REMOVED`/`INVALID`, `chrome.tabs.duplicate`, `replayEntry=true`, `replay90210=0`) | **PASS** |
| **`D+` y envío humano** | `real-bridge-contract.spec.mjs` sobre `algora.jar` exacto de `52287934109` en Chromium y Brave (`JAVA`/`C`/`CPP`, CE no raspado, `CHANGED`, `P2-3`, `P2-4`, `BORRAR`, Backup v6, `UNLINK 204→401`, parada `403` persistente tras reinicio JVM); `g2-interactive.py --self-test` PASS (`G1 PENDIENTE` bloqueado) | **PASS** |
| **Aislamiento del runner** | `python3 -m unittest discover -s runner`: `38/38 OK`; `scripts/verify-sandbox.py` (OpenJDK 17, GCC, G++, Bubblewrap, cgroups v2 `memory.max=402653184`, `pids.max=48`, cancelación, limpieza tras `SIGTERM`/`SIGKILL`): **OK**; `Invitado real` `52287934109`: `OK TODAS LAS PRUEBAS R-103 SUPERADAS` | **PASS** |
| **BKT / Elo / FSRS y cierre atómico** | `OfficialCloseConcurrencyTest` (`1/1`), `HybridShadowTest` (`54/54`), `close_probe.py` sobre el JAR exacto de `52287934109` (`lookup=false, assist=false, manual=true`; rollback inyectado `0\|0\|0\|0`; `1 CLOSED + 11 REPLAY`; conflicto `409`; BKT/Elo intactos; FSRS `ratingCount == 0`) | **PASS** |
| **Privacidad de backups v6** | `RestorationTest` (`57/57`) + `Independent167Test#a203_m7f_backupV6PrivacyAndRestoreDeletesJudgeIntent`: Backup v6 excluye `judge_profile`, `judge_intent`, `judge_intent_event`, `judge_poll_scope`, `judge_request_gate`, `judge_submission_budget`; restauración marca `judge_link.imported_history=true`; `BORRAR` conserva `judge_poll_scope` | **PASS** |
| **Frontend** | `tsc --noEmit && vite build` sobre copia limpia `git archive 6f6f2e88`: **PASS** (1.03 s) | **PASS** |

---

## 4. Contraste de CI `52287924578`, distribución `52287934109`, artefactos, checksums y corpus congelado

A diferencia de `#162`/`#163` (donde distribución y CI diferían en 8 archivos), aquí **CI, distribución y candidato comparten exactamente el mismo commit `6f6f2e88ec79b252a737bbe34ee7ebb2b0e8c1d3` (`HEAD^{tree}` `986fc08b68abfd422cfdfaa6ad4e83c83416cd85`)**:

1. **`Algora CI` — Run [`52287924578`](https://github.com/ifonlob/Algora/actions/runs/52287924578):** `workflow_dispatch`, `headSha = 6f6f2e88ec79b252a737bbe34ee7ebb2b0e8c1d3`, **7/7 `success`** (`Backend CI`: `661 tests, 0 failures, 0 errors, 1 skipped`; `PostgreSQL 17 y Playwright`: cronología, `R-104`, `R-110`, contrato real; `Extensión MV3`, `Frontend CI`, `Runner Static CI`, `Documentación y seguridad`, `CI Gate`).
2. **`Preparar distribución` — Run [`52287934109`](https://github.com/ifonlob/Algora/actions/runs/52287934109):** `workflow_dispatch` (`version=1.2.0-rc.2`, `frozen=true`), `headSha = 6f6f2e88ec79b252a737bbe34ee7ebb2b0e8c1d3`, **6/6 `success`** (`paquete`, `Lanzador y web`, `PostgreSQL · rollback desde 1.0.0/1.1.0/1.1.1`, `Invitado real`).
3. **Artefacto `algora-distribucion` (ID `18046472060`, 49 740 359 B, digest `sha256:b9b7ece341ba6fc5a4cf61d07b6d2a266aab854ae5b2c705bcd83b6de0b5deb0`):**
   - `sha256sum --strict -c SHA256SUMS`: **4/4 `OK`**:
     - `algora-1.2.0-rc.2.tar.gz`: `93551cc3096eb1fbc2d2a406a708ebf8d5546f43cd3eb45580195a90cf488eb1`
     - `algora-1.2.0-rc.2-linux-x86_64.zip`: `f3015cb0be510e40f7f367b9841458f5afabe38964d69a83dae2c77cb69301a2`
     - `algora-judge-bridge-native-0.1.0.zip`: `3d2574b0efbb6d8de68ff6551b42b31533fa1f2625acd6f8c839452524363cbb`
     - `algora-judge-bridge-portable-0.1.0.zip`: `523688ac216e28408155d5b64c822f8c164d46f908eeb32d409c6bd72213dd4a`
   - Manifiesto interno del tarball: **42/42 `OK`**, `CHANGELOG.md` registra `Revisión: 6f6f2e88ec79b252a737bbe34ee7ebb2b0e8c1d3.`, incluye `docs/guia-extension-juez-bridge.md` y `docs/distribucion.md`.
   - **Reconstrucción MV3 determinista local (`./scripts/package-extension.sh --ref 6f6f2e88ec79b252a737bbe34ee7ebb2b0e8c1d3`):** **sumas SHA-256 bit a bit idénticas** a `52287934109` para ambos perfiles (`native` `:8741` y `portable` `:18741`, 11 archivos, `0` archivos `tests/`, `permissions=["storage"]`).
4. **Artefacto `corpus-ubuntu-24.04` (ID `18048487193`, 66 022 B, digest `sha256:03963c39984c6bdb1e3cbbe5165b67371ce0b3c293da017a428e4b6b98516e2a`) y log `Invitado real`:**
   - 10 suites completas descargadas y contrastadas: `pr89-principal` `212/212`, `pr89-holdout` `30/30`, `pr90-firmas` `456/456`, `pr91-hover` `464/464`, `pr92-diagnosticos` `504/504`, `pr94-correcciones` `120/124` (`normalized only: 4`), `pr95-auditoria` `44/44`, `navigation` `102/102`, `corpus-refactor` `78/78`, `corpus-judge` `64/64` (`TP=195, FP=0, FN=0`).
   - Total VM: **`Identical: 2074; normalized only: 4; rank gains: 0; compared: 2078`**.
   - Verificado también en el invitado real: fallo inducido tras V23 → rollback V19 (`OID` original, tablas, BKT y Elo) + reintento V23; `R-103 OK`; actualización/importación/rollback de `v1.0.0` (V18), `v1.1.0` (V18) y `v1.1.1` (V19); `confirm-ac.spec.ts` `2/2`.

---

## 5. Matriz consolidada de hallazgos residuales (nueva auditoría `#167`)

| Sev. | ID | Ubicación | Descripción | ¿Bloquea integración interna o G2-A? |
|---|---|---|---|---|
| **P3** | **A3-01** | `extension/src/service_worker.js:735-835` (`handleDeliverIntent`) | Un `/claim` tardío (`500`/timeout o `200` → `DOCUMENT_CHANGED_AFTER_CLAIM`) tras `PAIR` o `UNLINK` escribe `CLAIM_LOST` (`pairEpoch` previo) y borra `PENDING_KEY` sin revalidar `PAIRING_KEY`. Reproducido por `sw_adversarial.mjs`. | **No** (sin fuga de código, sin `sendMessage`, sin atribución errónea, sin deadlock; corrección opcional mínima en una futura PR). |
| **P3** | **A3-02** | `scripts/cert/verify-mutants.py:2,154` y `docs/dossier-auditoria-2-v1.2.0.md` (§3) | Docstring/ayuda de `verify-mutants.py` sigue diciendo «8 mutantes» pese a ejecutar `10/10`; §3 del dossier conserva el detalle histórico de `7a64560` remitiendo al comentario de `#167` para `6f6f2e88`. | **No** (cosmético). |
| **BLOQ.** | **G1 / Titularidad / G2 / G3** | Gobernanza y producción | `G1` sigue **PENDIENTE**; `JudgeOwnership` carece de proveedor de producción (`hasOwnershipSource() == false`); G2 real y G3 pendientes. | **Sí** para G2-A operativo (G1), G2-B (G1 + `JudgeOwnership`) y publicación `v1.2.0` (G1 + G2 + G3). |

---

## 6. Instrucciones exactas para actualizar el laboratorio V23 al candidato `6f6f2e88` y ejecutar G2-A (solo tras acreditar G1)

> **PRECONDICIÓN BLOQUEANTE:** **NO ejecutar los pasos 5–6 contra `aceptaelreto.com` hasta contar con autorización G1 auténtica, fechada y verificable** que cubra expresamente el alcance **G2-A** (autorrelleno tras clic humano, envío manual y lectura pasiva del parámetro `id` en `/problem/submission.php?id=<n>`, con **`lookup=false`** y cero llamadas a `/ws/submission/{id}`). Mantener intactos la instalación personal (`127.0.0.1:55432`) y el laboratorio V22.
> **Nota técnica importante sobre `scripts/g2.py`:** `scripts/g2.py start` filtra el entorno y fija explícitamente `--retolab.judge.bridge-enabled=false --retolab.judge.lookup-enabled=false` (y `g2.py status` rechaza `assist=true`) precisamente como salvaguarda mientras G1 está pendiente. Los pasos siguientes separan la **actualización offline del laboratorio V23** (pasos 1–3, segura hoy sin red externa) de la **activación de G2-A (`assist=true, lookup=false`) únicamente cuando G1 esté acreditada** (pasos 4–6).

### Paso 1 · Actualizar el worktree aislado V23 al SHA exacto `6f6f2e88ec79b252a737bbe34ee7ebb2b0e8c1d3`

```bash
cd <RUTA_WORKTREE_V23>   # p. ej. ../Algora-G2-V23 (nunca develop ni la instalación personal)
# Si el laboratorio anterior estuviera en marcha, detenerlo limpiamente primero:
test ! -f .retolab/g2/state.json || python3 scripts/g2.py stop

# Recuperar el SHA exacto desde GitHub (sin tocar develop ni la instalación personal):
git fetch origin 6f6f2e88ec79b252a737bbe34ee7ebb2b0e8c1d3
git checkout --detach 6f6f2e88ec79b252a737bbe34ee7ebb2b0e8c1d3
test "$(git rev-parse HEAD)" = "6f6f2e88ec79b252a737bbe34ee7ebb2b0e8c1d3" || exit 1
test "$(git rev-parse HEAD^{tree})" = "986fc08b68abfd422cfdfaa6ad4e83c83416cd85" || exit 1
```

### Paso 2 · Recompilar artefactos locales, empaquetar MV3 determinista y verificar sumas SHA-256

```bash
# Compila backend/target/retolab-*.jar, frontend/dist y empaqueta MV3 en .retolab/g2/extension/
# (conservando .retolab/g2/java y .retolab/g2/chrome ya preparados):
python3 scripts/g2.py prepare
(cd .retolab/g2/extension && sha256sum --strict -c SHA256SUMS)
# Exigir coincidencia exacta bit a bit con release 52287934109:
grep -qx "3d2574b0efbb6d8de68ff6551b42b31533fa1f2625acd6f8c839452524363cbb  algora-judge-bridge-native-0.1.0.zip" .retolab/g2/extension/SHA256SUMS || exit 1
grep -qx "523688ac216e28408155d5b64c822f8c164d46f908eeb32d409c6bd72213dd4a  algora-judge-bridge-portable-0.1.0.zip" .retolab/g2/extension/SHA256SUMS || exit 1

# Descomprimir el perfil nativo (:8741) en carpeta limpia para carga manual en Chrome/Brave:
rm -rf .retolab/g2/ext-unpacked
unzip -q .retolab/g2/extension/algora-judge-bridge-native-0.1.0.zip -d .retolab/g2/ext-unpacked
```

### Paso 3 · Verificación offline de referencia (seguro antes de G1; `assist=false`, `lookup=false`)

```bash
python3 scripts/g2.py start
python3 scripts/g2.py status
# Comprueba V23, profiles=['C','CPP','JAVA'], manual=true, assist=false, lookup=false.
python3 scripts/g2.py stop
```

### Paso 4 · Preparar navegadores aislados (Chrome 151+ y Brave con Shields activo) y anotar IDs MV3

```bash
python3 scripts/cert/prepare-browsers.py --status
bash scripts/cert/launch-g2-browser.sh chrome --reset-profile &
bash scripts/cert/launch-g2-browser.sh brave --reset-profile &
```

En cada navegador (`chrome://extensions` y `brave://extensions`):
1. Activar **Modo de desarrollador** y pulsar **Cargar descomprimida** seleccionando `<RUTA_WORKTREE_V23>/.retolab/g2/ext-unpacked`.
2. Verificar permiso único `storage` y origen local `http://127.0.0.1:8741/*` (en Brave mantener **Shields activo** sin excepciones).
3. Copiar los dos IDs de 32 letras (`a`–`p`): `<ID_CHROME>` y `<ID_BRAVE>`.

### Paso 5 · Arrancar el laboratorio V23 en modo G2-A (`assist=true`, `lookup=false`, `RETOLAB_LOAD_SAMPLES=false`) — **SOLO CON G1 ACREDITADA**

```bash
# Arranca primero la base PG17 efímera, el runner Bubblewrap y Vite preview con scripts/g2.py:
python3 scripts/g2.py start

# Sustituye únicamente la unidad API del laboratorio para activar assist=true manteniendo lookup=false:
export G2A_EXT_IDS="<ID_CHROME>,<ID_BRAVE>"
python3 - <<'PY'
import json, os, pathlib, secrets, subprocess as sp, time, urllib.request
root = pathlib.Path.cwd()
state = json.loads((root / ".retolab/g2/state.json").read_text())
name = state["name"]
ext_ids = os.environ["G2A_EXT_IDS"].strip()
assert ext_ids and all(len(x) == 32 and set(x) <= set("abcdefghijklmnop") for x in ext_ids.split(",")), ext_ids
# Extraer credenciales efímeras del contenedor PG17 y runner activos del laboratorio (sin tocar nada personal):
pg_port = sp.check_output(["docker", "port", name, "5432/tcp"], text=True).strip()
pg_pass = sp.check_output(["docker", "inspect", "--format",
    "{{range .Config.Env}}{{println .}}{{end}}", name], text=True)
pg_pass = dict(line.split("=", 1) for line in pg_pass.splitlines() if "=" in line)["POSTGRES_PASSWORD"]
runner_token = secrets.token_hex(32)
# Reiniciar runner y api con token renovado y bridge-enabled=true + lookup-enabled=false:
for role in ("api", "runner"):
    sp.run(["systemctl", "--user", "stop", f"{name}-{role}.service"], check=True)
java = next((root / ".retolab/g2/java/usr/lib/jvm").glob("java-17-openjdk-*"))
jar, = (root / "backend/target").glob("retolab-*.jar")
base_env = {k: os.environ[k] for k in ("PATH", "HOME", "XDG_RUNTIME_DIR", "DBUS_SESSION_BUS_ADDRESS") if k in os.environ}
base_env["LANG"] = "C.UTF-8"
def start_unit(role, extra, *cmd):
    ef = root / ".retolab/g2" / f"{role}.g2a.env"
    ef.write_text("".join(f"{k}={v}\n" for k, v in extra.items()))
    os.chmod(ef, 0o600)
    env_keys = ",".join((base_env | extra).keys())
    try:
        sp.run(["systemd-run", "--user", "--collect", "--quiet", f"--unit={name}-{role}",
                "--setenv=PATH", f"--working-directory={root}", f"-p", f"EnvironmentFile={ef}",
                "python3", "-c",
                "import os,sys; os.execvpe(sys.argv[2],sys.argv[2:],{k:os.environ[k] for k in sys.argv[1].split(',')})",
                env_keys, *cmd], check=True)
    finally:
        ef.unlink(missing_ok=True)
shared = {"RETOLAB_RUNNER_TOKEN": runner_token, "RETOLAB_RUNNER_PORT": str(state["runner"])}
start_unit("runner", shared | {"RETOLAB_SANDBOX_JDK": str(java)}, "python3", "runner/server.py")
start_unit("api", shared | {
    "RETOLAB_API_PORT": str(state["api"]),
    "RETOLAB_WEB_PORT": str(state["web"]),
    "RETOLAB_JDBC_URL": f"jdbc:postgresql://{pg_port}/g2",
    "RETOLAB_DB_USER": "g2",
    "RETOLAB_DB_PASSWORD": pg_pass,
    "RETOLAB_LOAD_SAMPLES": "false",
    "RETOLAB_AI_URL": "http://127.0.0.1:1",
}, "java", "-jar", str(jar),
   "--retolab.judge.lookup-enabled=false",
   "--retolab.judge.bridge-enabled=true",
   f"--retolab.judge.bridge-extension-ids={ext_ids}")
for _ in range(45):
    time.sleep(1)
    try:
        with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(
                f"http://127.0.0.1:{state['api']}/api/v1/services", timeout=2) as r:
            svc = json.loads(r.read())
            if svc["judge"]["assist"] is True and svc["judge"]["lookup"] is False:
                print("G2-A LISTO:", svc["judge"], sorted(svc["runner"]["profiles"]))
                break
    except Exception:
        pass
else:
    raise SystemExit("API G2-A no respondió con assist=true, lookup=false")
PY
```

Comprobación obligatoria **antes de tocar `aceptaelreto.com`**:

```bash
curl -fsS http://127.0.0.1:8741/api/v1/services | jq '{judge, runner: .runner.profiles}'
# Exigir exactamente:
#   judge.manual == true
#   judge.assist == true
#   judge.lookup == false   <-- OBLIGATORIO EN G2-A (0 peticiones WS)
#   runner.profiles == ["C", "CPP", "JAVA"]
```

### Paso 6 · Ejecutar el protocolo interactivo G2-A (`JAVA`, `C` y `CPP` en Chrome y Brave) y cerrar limpiamente

```bash
CONTAINER=$(jq -r .name .retolab/g2/state.json)
python3 scripts/cert/g2-interactive.py \
  --api http://127.0.0.1:8741 \
  --container "$CONTAINER" --db g2 --db-user g2 \
  --browsers chrome brave \
  --out .retolab/g2/informe-g2a-anonimizado.md
```

Secuencia por lenguaje (`JAVA`, `C`, `CPP`) en Chrome y Brave (Shields activo):
1. En `http://127.0.0.1:5173` → **Ajustes → Juez oficial**: guardar cuenta propia numérica, generar código de emparejamiento (90 s) y emparejar en el popup MV3.
2. En el editor, preparar intento `BRIDGE` ligado a una sesión práctica activa y abrir manualmente `/problem/send.php?id=<problema_permitido>` con sesión humana ya iniciada.
3. En el popup MV3: **Buscar intento pendiente** (verificar ausencia de código fuente en el resumen) → **Preparar formulario en esta pestaña** → comprobar código, lenguaje y `0` autoenvíos.
4. Revisar y pulsar **Enviar** manualmente una sola vez → verificar redirección pasiva a `/problem/submission.php?id=<num>` (`OBSERVED_ID`, `0` llamadas WS, sin raspar `CE` privado).
5. Confirmar pre-atestación en PostgreSQL V23: **Δ `official_result = 0`**, **Δ `judge_link = 0`**, **Δ `learning_observation = 0`**.
6. Contrastar el veredicto en la web oficial, confirmar en Algora marcando `attested: true` (`binding='DECLARADO'`) y elegir valoración FSRS manualmente → comprobar **Δ = +1** en `official_result`, `judge_link`, `learning_observation`, actualización coherente de BKT/Elo y ausencia de auto-FSRS.
7. Probar estados negativos (`LOGIN_REQUIRED`, edición `CHANGED`, **Desvincular extensión** `204→401`) y verificar continuidad de `D+` sin extensión.
8. Exportar copia Backup v6, verificar ausencia de secretos/tablas operativas y detener limpiamente el laboratorio:

```bash
python3 scripts/g2.py stop
```

---

## 7. Cómo reproducir esta auditoría diferencial

```bash
git fetch origin 6f6f2e88ec79b252a737bbe34ee7ebb2b0e8c1d3
test "$(git rev-parse FETCH_HEAD)" = "6f6f2e88ec79b252a737bbe34ee7ebb2b0e8c1d3" || exit 1
test "$(git rev-parse FETCH_HEAD^{tree})" = "986fc08b68abfd422cfdfaa6ad4e83c83416cd85" || exit 1
node scripts/audit167/sw_adversarial.mjs
python3 -Bu scripts/audit167/run_backend_audit.py
python3 -Bu scripts/audit167/mutants_audit.py
python3 -Bu scripts/audit167/close_probe.py /ruta/a/algora-1.2.0-rc.2/backend/algora.jar
```
