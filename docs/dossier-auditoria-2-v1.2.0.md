# Dossier para la segunda auditoría independiente (Astra) — Algora v1.2.0

> **Veredicto operativo: `NO-GO` para acceso al juez real, fusión y publicación de `v1.2.0`.**
> - **G0:** ratificada por el propietario (26-12-2026), **sin ampliar**.
> - **G1:** **PENDIENTE** hasta acreditar permiso auténtico del operador (procedencia, alcances, cuotas, vigencia y revocación).
> - **Titularidad (`JudgeOwnership`):** **sin proveedor de producción** (`hasOwnershipSource() == false`).
> - **Flags por defecto:** `lookup=false` y `assist=false` fuera de ensayos locales simulados en loopback expresamente delimitados (`extension/tests/real-bridge-contract.spec.mjs`).
> - **Aislamiento:** cero contacto con `aceptaelreto.com`, cero fusiones, cero etiquetas/publicación y cero cambios en instalaciones personales, laboratorio V22 ni laboratorio V23 de `#155`.

---

## 1. Referencias y pila de PR draft (sin fusionar)

| Referencia | Rama | Base | Commit SHA | Rol |
|---|---|---|---|---|
| [PR #153](https://github.com/ifonlob/Algora/pull/153) | `fix/history-and-session-regressions` | `fix/judge-ws-ownership` | `23dc7fd3027b626b41e803b19959740accad7d86` | Candidato base auditado (intacto) |
| [PR #154](https://github.com/ifonlob/Algora/pull/154) | `audit/153-independent` | `fix/history-and-session-regressions` | `4d2fdd7d10276e4ae93be469ce926d02878f14c2` | Auditoría independiente de Astra (intacta) |
| [PR #155](https://github.com/ifonlob/Algora/pull/155) | `cert/v1.2.0-final-prep` | `fix/history-and-session-regressions` | `35a2e1ae45088ff9ed48a47fe16d65110d6b3a66` | Preparación de certificación (intacta) |
| [PR #156](https://github.com/ifonlob/Algora/pull/156) | `fix/v120-sw-pairing-lock` | `fix/history-and-session-regressions` | `4a160e2` | **PR-1 · P1 (#150):** bloqueo `PAIRING_KEY` en SW |
| [PR #157](https://github.com/ifonlob/Algora/pull/157) | `fix/v120-judge-ownership-races` | `fix/v120-sw-pairing-lock` | `2324ccf` | **PR-2 · P1 (#152):** admisión en 2 fases `FOR SHARE` + `admitBeforeTransport` |
| [PR #158](https://github.com/ifonlob/Algora/pull/158) | `fix/v120-judge-retry-after` | `fix/v120-judge-ownership-races` | `cf21920` | **PR-3 · P1 (#149):** parser estricto RFC 9110 `Retry-After` |
| [PR #159](https://github.com/ifonlob/Algora/pull/159) | `fix/v120-catalog-ws-stop` | `fix/v120-judge-retry-after` | `a4d3ab1` | **PR-4 · P2 (#149):** parada `403`/`429` unificada catálogo + WS |
| [PR #160](https://github.com/ifonlob/Algora/pull/160) | `fix/v120-sw-unlink-429` | `fix/v120-catalog-ws-stop` | `bfd546a` | **PR-5 · P2 (#150):** `UNLINK_UNCONFIRMED` ante `429`/error |
| [PR #161](https://github.com/ifonlob/Algora/pull/161) | `fix/v120-release-mv3-and-history` | `fix/v120-sw-unlink-429` | `9ff9bfc` | **PR-6 · P2 (Distribución):** ZIPs MV3, guía, `v1.1.1`/V19, `candidate.py`, `portable_rollback.py` |
| [PR #162](https://github.com/ifonlob/Algora/pull/162) | `chore/v120-docs-cert-and-dossier` | `fix/v120-release-mv3-and-history` | `1941f1dc7a8f43106989166f1fcdd32cde0123b7` | **PR-7 · Estabilización inicial:** endurecimiento concurrente/RFC 9110 (`e9214e7`), regresiones `#154`, mutantes, scripts `#155`, `shellcheck` y docs P3 |
| [PR #163](https://github.com/ifonlob/Algora/pull/163) | `audit/162-independent` | `chore/v120-docs-cert-and-dossier` | `1c6a09669901b43e7c17c0751d318fa7c538e005` | **2.ª auditoría independiente** (intacta; detectó `A2-01`–`A2-04`) |
| [PR #164](https://github.com/ifonlob/Algora/pull/164) | `fix/v120-importer-source-limit` | `chore/v120-docs-cert-and-dossier` | `a28f09c` | **PR-8 · A2-01 (P2):** propagar `SourceLimit` en `Importer.fetch` + transporte HTTP simulado (`ImporterSourceLimitTest`) |
| [PR #165](https://github.com/ifonlob/Algora/pull/165) | `fix/v120-sw-fetch-pending-race` | `fix/v120-importer-source-limit` | `9d77679` | **PR-9 · A2-02 (P3):** impedir contaminación de `PENDING_KEY` por `200` tardío en `handleFetchPending` + regresiones SW `#163` |
| [PR #166](https://github.com/ifonlob/Algora/pull/166) | `test/v120-m7-defenses-and-audit163-regressions` | `fix/v120-sw-fetch-pending-race` | `2883f25` | **PR-10 · A2-03 (P3):** aislamiento individual `M7a`–`M7e`/`M7g`, prueba formal de `M7f`, regresiones backend `#163` y mutantes `M9`–`M10` |
| [PR #167](https://github.com/ifonlob/Algora/pull/167) | `docs/v120-audit2-closure-and-dossier` | `develop` (consolidada) | `6f6f2e88ec79b252a737bbe34ee7ebb2b0e8c1d3` (`develop`: `3da1b0e9`) | **PR-11 · A2-04 (P3):** retirada de `release/v1.1.0` en `release.yml`, actualización documental y consolidación atómica de `#139`–`#167` en `develop` |
| [PR #168](https://github.com/ifonlob/Algora/pull/168) | `audit/167-independent` | `develop` (draft preservada) | `0941da616fd8cd0a085e6428c475e2221d50f108` | **Auditoría diferencial final #167** (GO técnico para integración interna y G2-A; detectó residuales P3 `A3-01` y `A3-02`) |

*Nota sobre el SHA acumulado exacto:* el commit SHA, tree SHA y las ejecuciones de `Algora CI` y `Preparar distribución` (`version=1.2.0-rc.2`, `frozen=true`) **sobre el mismo `HEAD` final de esta rama** se publican en el comentario final de la PR de cierre diferencial (PR-11), garantizando equivalencia exacta sin trasladar pruebas entre árboles distintos.

---

## 2. Matriz de cierre P0–P3

> **Nota explícita:** CI verde **no** equivale al cierre de hallazgos. Cada fila cita la causa corregida, su prueba de regresión permanente y la cobertura por mutante cuando aplica.

| Sev. | ID / Origen | Hallazgo | PR / Commit | Prueba permanente / Mutante | Estado |
|---|---|---|---|---|---|
| **P0** | `#154` | Ningún P0 confirmado en el alcance ejercitado (no implica ausencia general de defectos). | — | — | **N/A** |
| **P1** | `#150` / `#154` | Auto-deadlock de `PAIRING_KEY` en `PAIR` y `UNLINK` (`11/23` operaciones colgadas). | PR `#156` (`4a160e2`) | `extension/tests/pairing-lock.test.mjs` (`23/23` matriz + `401` tardío), `bridge-mv3.spec.mjs` (Chromium + Brave), sonda `#154 pair.mjs` `0/23` pendientes. | **CERRADO (técnico)** |
| **P1** | `#152` / `#154` | Carrera de titularidad / cambio de cuenta / revocación entre lectura y transporte HTTP. | PR `#157` (`2324ccf`) + PR `#162` (`e9214e7`) | `JudgeAuditRegressionTest` (`accountReplacementDuringProofReadNeverAuthorizes`, `scopeStopOrRevocationDuringProofReadBlocksTransportAndClosesCleanly`, `validOwnershipProofDispatchesSingleGetOutsideSqlTransaction`, `concurrentAccountChangeVsPollDispatchNeverDeadlocksOrSendsStale`) + **`M7`**. | **CERRADO (técnico; sin proveedor prod)** |
| **P1** | `#149` / `#154` | `Retry-After` inválido (`+60`), múltiple (`60, 3600`) o ambiguo producía esperas acotadas. | PR `#158` (`cf21920`) + PR `#162` (`e9214e7`) | `JudgeWsClientTest#retryAfterStrictlyFollowsRfc9110AndFailsConservative` (incl. día `01`–`09` y `\u00A060`), `JudgeAuditRegressionTest#retryAfterRequiresUnambiguousDeltaSeconds` + **`M5`**. | **CERRADO (técnico)** |
| **P2** | `#149` / `#154` | Falta de coordinación de paradas `403`/`429` entre catálogo (`Importer`) y WS (`JudgePoller`). | PR `#159` (`a4d3ab1`) + PR `#162` (`e9214e7`) | `JudgeAuditRegressionTest#scopeStopBlocksCatalogAndPrecedenceIsShared` (incl. `15s → 90s → NULL` y `quota.activeScopeStop`) + **`M4`**, **`M6`**. | **CERRADO (técnico)** |
| **P2** | `#150` / `#154` | Falsa confirmación de desvinculación (`ok: true`) ante `429`/error en `handleUnlink`. | PR `#160` (`bfd546a`) | `pairing-lock.test.mjs`, `popup-ux.test.mjs`, `popup-ui.spec.mjs`, sonda `#154 pair.mjs` `unlink OK on 429: 0` + **`M8`**. | **CERRADO (técnico)** |
| **P2** | `#154` / `#155` | `release.yml`, `prepare-release.sh`, `upgrade.py`, `portable_rollback.py` y `candidate.py`: faltaban ZIPs MV3, guía, `v1.1.1`/V19 y había versiones Flyway fijas (`18`/`19`). | PR `#161` (`9ff9bfc`) | `release.yml` run `52278593308` (`frozen=true`, **6/6 `success`** incl. `rollback 1.0.0/1.1.0/1.1.1` e `Invitado real`), `verify-upgrades-and-rollbacks.py` (3 versiones + Backup v6). | **CERRADO (técnico)** |
| **P2** | Revisión especialista PR-7 (latente hasta G1) | Inversión de orden de bloqueos (`40P01`) en `reserveDispatch` vs `recordScopeStop`/`updateProfile`/`deleteProfile`. | PR `#162` (`e9214e7`) | `lockAdmissionParents()` antes de `judge_intent` + `admitBeforeTransport(task, now)` + `concurrentReserveDispatchVsRecordScopeStopNeverDeadlocks`. | **CERRADO (técnico)** |
| **P2** | Revisión especialista PR-7 (latente hasta G1) | Deadlock de escalado `S → X` en `judge_poll_scope` dentro de `reconcile` y `recordObserved`. | PR `#162` (`e9214e7`) | `scopeStateReadOnly` + `lockAdmissionParents()` + `concurrentReconcileNeverUpgradeDeadlocksOnScope`. | **CERRADO (técnico)** |
| **P2** | Revisión especialista PR-7 + **A2-01 (`#163`)** | Ventana de carrera en `Importer.fetch` y captura indebida de `SourceLimit extends IOException` por `catch (IOException e) { continue; }` introducida en `e9214e7`. | PR `#162` (`e9214e7`) + **PR `#164` (`a28f09c`)** | `catch (SourceLimit e) { throw e; }` antes de `catch (IOException e)`; `ImporterSourceLimitTest` (6/6 sobre transporte HTTP simulado real en loopback: 403/429 en `attempt 0`/`1`, `Retry-After: 1` sin reintento, `addOptionalMetadata`, persistencia antes de liberar `judge_request_gate`) + **`M9-importer-source-limit`**. | **CERRADO (técnico)** |
| **P3** | **A2-02 (`#163`)** | Respuesta `200` tardía de `handleFetchPending` contaminaba `PENDING_KEY` en una sesión posterior tras re-emparejar o desvincular. | **PR `#165` (`9d77679`)** | Validación de `bearerToken`, `pairEpoch` y `bridgeOrigin` bajo `withKeyLock(PAIRING_KEY, ...)` antes de `withKeyLock(PENDING_KEY, ...)` (orden global `tabStorageKey -> PAIRING_KEY -> PENDING_KEY`); `pairing-lock.test.mjs` (**27/27** en `node --test`, incl. matriz `UNLINK_UNCONFIRMED` y concurrencia `PAIR+UNLINK+PENDING`) + **`M10-sw-late-fetch-pending`**. | **CERRADO** |
| **P3** | **A2-03 (`#163`)** | `M7` oficial solo probaba eliminar toda la fase 2; 5/7 sub-mutantes individuales (`M7b`–`M7f`) sobrevivían. | **PR `#166` (`2883f25`)** | Pruebas individuales añadidas en `JudgeAuditRegressionTest` que detectan **6/7** sub-mutantes sin alterar (`M7a`, `M7b`, `M7c`, `M7d`, `M7e`, `M7g`); **`M7f`** demostrado formalmente redundante con fase 1 (ver §2.1, sin manipular mutantes). | **CERRADO** |
| **P3** | **A2-04 (`#163`)** | Dossier no recogía `A2-01` y `.github/workflows/release.yml:73` conservaba respaldo residual `release/v1.1.0`. | **PR `#167` (`6f6f2e8`)** | Retirado `release/v1.1.0` de `release.yml:73`, actualizado `run-candidate-ci.sh` y actualizados `dossier-auditoria-2-v1.2.0.md`, `certificacion-v1.2.0.md` y `verificacion.md`. | **CERRADO** |
| **P3** | **A3-01 (`#168`)** | En `handleDeliverIntent`, una respuesta tardía de `/claim` o `sendMessage` tras `PAIR`/`UNLINK` escribía `CLAIM_LOST` y borraba `PENDING_KEY` sin revalidar `PAIRING_KEY`. | **Issue `#169` (`fix/v120-a3-residuals`)** | Revalidación de `PAIRING_KEY` bajo orden estricto `tabStorageKey -> PAIRING_KEY -> PENDING_KEY` (`withActivePairingLock` + `removePendingIfMatching`), regresiones deterministas en `pairing-lock.test.mjs` + **`M11-sw-late-deliver-intent`**. | **CERRADO** |
| **P3** | **A3-02 (`#168`)** | `verify-mutants.py` mantenía menciones a «8 mutantes» y §3 del dossier no consolidaba las ejecuciones exactas de `6f6f2e88`/`3da1b0e9` ni el índice reproducible de auditorías. | **Issue `#169` (`fix/v120-a3-residuals`)** | Actualizado `scripts/cert/verify-mutants.py` (`M1`–`M11`), consolidado §3.2 y añadido §6 con estrategia documental reproducible para `#154`, `#163` y `#168`. | **CERRADO** |
| **P2** | `#154` (`#151`) | Cobertura permanente de S8 nativo (`chrome.tabs.duplicate`, `REMOVED`/`INVALID`, replay `90210`) y cierre concurrente SQL. | PR `#162` (`7a64560`) | `bridge-mv3.spec.mjs` (`checkNativeDuplicateAndReplay` + `assert.equal(replayEntryId, sendEntryId)`) en Chromium+Brave; `OfficialCloseConcurrencyTest` en PG17. | **CERRADO (técnico)** |
| **P3** | `#154` / Revisión docs | `docs/distribucion.md` encabezaba `1.1.0`, faltaba distinguir MV3 `0.1.0`, trazabilidad `#154`/`#155`, excepciones y guías de `UNLINK_UNCONFIRMED`/Chrome 151+. | PR `#162` (`7a64560` + este dossier) | Actualizados `distribucion.md`, `juez-oficial-autorizacion-y-operacion.md`, `guia-extension-juez-bridge.md`, `verificacion.md`, `README.md`, `certificacion-v1.2.0.md`, `procedimientos-actualizacion-v1.2.0.md`; `publication.py` exit 0. | **CERRADO** |
| **P3** | Revisión especialista PR-7 | `IMF-fixdate` días `01`–`09` rechazados conservadoramente y `strip()` más amplio que HTTP OWS; 2 avisos `shellcheck` (`SC2174`, `SC2034`). | PR `#162` (`e9214e7`, `a9d3c5d`) | `DateTimeFormatter("EEE, dd MMM uuuu HH:mm:ss 'GMT'")` + `trimOws`; `shellcheck` sobre `scripts/cert/*.sh` en `ci.yml`. | **CERRADO** |
| **BLOQ.** | **G1 / Titularidad / G2 / G3** | Permiso auténtico del operador (`G1`), fuente legítima `JudgeOwnership`, validación real `G2` y auditoría independiente `G3`. | — | `g2-interactive.py --self-test` verifica detención limpia con `G1 PENDIENTE`. | **PENDIENTE (`NO-GO`)** |

### 2.1 Análisis individual de sub-mutantes `M7a`–`M7g` (cierre de A2-03 sin manipular mutantes)

Se mantuvieron intactos los 7 sub-mutantes exactos definidos en `#163` (`scripts/audit162/mutants_audit.py`) y se ejecutaron frente a `JudgeAuditRegressionTest` sobre `2883f25` (**6/7 detectados, 1/7 formalmente redundante**):

| Sub-mutante | Defensa evaluada | Resultado sobre `2883f25` | Prueba aislante o demostración formal |
|---|---|---|---|
| `M7a` | Segunda llamada `expected.equals(second)` bajo `FOR SHARE` | **DETECTADO** | `phase2IsolatesExternalProofRevocationWithoutDbChange` (revocación externa sin cambios en BD). |
| `M7b` | Comprobación `lockedGen` (`workspace FOR SHARE`) | **DETECTADO** | `phase2IsolatesWorkspaceGenerationFlipDuringProofRead` (cambio de `workspace.generation` entre fase 1 y fase 2; además `workspace FOR SHARE` serializa frente a `db.replace`). |
| `M7c` | Comprobación `lockedProfile` (`judge_profile FOR SHARE`) | **DETECTADO** | `phase2IsolatesProfileLookupDisableDuringProofRead` (cambia `judge_profile.lookup_enabled=false` entre fases; en API normal `updateProfile`/`deleteProfile` también cancelan intentos en la misma transacción como defensa acoplada). |
| `M7d` | Comprobación `lockedScope` (`judge_poll_scope FOR SHARE`) | **DETECTADO** | `phase2IsolatesScopeStopWithoutIntentMutationDuringProofRead` (parada de ámbito sin mutar `judge_intent`; en `recordScopeStop` también pasan intentos `POLLING` a `RECONCILE` como defensa acoplada). |
| `M7e` | Comprobación `lockedIntent` (`judge_intent FOR SHARE`) | **DETECTADO** | `phase2IsolatesIntentCancellationViaPublicApiDuringProofRead` (API pública `cancel()` entre fases, sin tocar perfil, generación, ámbito ni `second`). |
| `M7f` | Comprobación `pollExpiresAt` en fase 2 | **SOBREVIVE (redundancia demostrada)** | **Demostración formal:** (1) `checkExpiryAt` es un parámetro `Instant` inmutable pasado a `verifyOwnershipLocked` y ya verificado con el mismo predicado `!checkExpiryAt.isBefore(intent.pollExpiresAt().toInstant())` en fase 1 (`JudgeSubmissions.java:450-453`); (2) todas las escrituras a `poll_expires_at` en `JudgeSubmissions.java` (líneas 321 y 971) usan `COALESCE(poll_expires_at, statement_timestamp() + interval '5 minutes')` al entrar en `POLLING`, por lo que `poll_expires_at` es *write-once* y nunca se acorta en una fila `POLLING` válida; (3) en `owns()` (`reconcile`/`recordObserved`), `checkExpiryAt` es `null`. Por tanto, para toda fila `POLLING` alcanzable por la aplicación, la guarda de fase 2 es equivalente a la de fase 1 (solo permanece como paridad defensiva ante filas heredadas manuales que transitaran de `NULL` a vencida entre fases). **No se manipula el mutante para obtener 7/7 artificial.** |
| `M7g` | Llamada `store.admitBeforeTransport(task, clock.instant())` en `JudgePoller.pollOnce` antes de `client.fetch` | **DETECTADO** | `pollerAdmitBeforeTransportBlocksHttpWhenProofRevokedAfterReservation` (revocación tras `reserveDispatch` impide el GET). |

---

## 3. Evidencias reproducibles ejecutadas

### 3.1 Verificación local (en `7a64560` / `a9d3c5d` + `M7`)

- **Backend Maven (`mvnw -B -ntp -DfailIfNoTests=true verify`):** **646 pruebas, 0 fallos, 0 errores, 1 omitida**.
- **Benchmark (`HybridShadowTest#readOnlyModelBenchmark`):** **3/3 PASS**.
  - `observations=5`: `elo 19.92 ms`, `bkt 14.62 ms`, `fsrs 10.95 ms`, `dashboard 48.83 ms` (medianas)
  - `observations=1000`: `elo 25.87 ms`, `bkt 16.48 ms`, `fsrs 11.20 ms`, `dashboard 75.79 ms`
  - `observations=2000`: `elo 32.70 ms`, `bkt 27.33 ms`, `fsrs 15.09 ms`, `dashboard 96.15 ms`
- **Cierre concurrente (`OfficialCloseConcurrencyTest`):** **1/1 PASS** (trigger SQL `fail_observation` → rollback `0|0|0|0`; 12 hilos → `1 CLOSED + 11 REPLAY` sobre revisión A; conflicto `409` en revisión B; BKT/Elo intactos; FSRS `ratingCount == 0`).
- **Frontend:** `tsc --noEmit && vite build` **PASS** (293 ms); `npm audit --package-lock-only --omit=dev --audit-level=high`: **0 vulnerabilidades**.
- **Runner y aislamiento R-101:** `python3 -m unittest discover -s runner`: **38/38 OK**; `verify_runner_isolation.py` (OpenJDK 17, Bubblewrap + cgroups v2): **todas superadas** (red y FS host bloqueados, timeout, límite 65 536 B, límite de memoria, cancelación, 0 unidades huérfanas, fallo cerrado).
- **Extensión MV3:**
  - `node --test extension/tests/{manifest-security,protocol,popup-ux,pairing-lock}.test.mjs`: **24/24 PASS**.
  - `node extension/tests/popup-ui.spec.mjs`: **PASS** (Chromium y Brave).
  - `ALGORA_REQUIRE_BRAVE=1 ALGORA_BRAVE_PATH=/usr/bin/brave-browser node extension/tests/bridge-mv3.spec.mjs`: **PASS** en Chromium y Brave (`5/5` + `S1`–`S9` + `S8` cancel/clone/loss/invalid + `chrome.tabs.duplicate` + replay real `90210` con `assert.equal(replayEntryId, sendEntryId)`).
  - `ALGORA_REQUIRE_BRAVE=1 ALGORA_BRAVE_PATH=/usr/bin/brave-browser node extension/tests/real-bridge-contract.spec.mjs`: **PASS** en Chromium y Brave (`JAVA`/`C`/`CPP`, CE no raspado, `CHANGED`, `P2-3`, `P2-4`, `BORRAR`, Backup v6, `UNLINK 204→401` y parada `403` persistente tras reinicio JVM). *(Excepción explícita: esta suite levanta una JVM efímera en loopback con `assist=true` y `lookup=false` contra un juez simulado.)*
- **Mutantes (`scripts/cert/verify-mutants.py` sobre copia limpia `git archive HEAD`):** **10/10 DETECTADOS** (`M1`–`M8` originales intactos + `M9-importer-source-limit` + `M10-sw-late-fetch-pending`). Sub-mutantes finos `#163` (`M7a`–`M7g`, sin alterar): **6/7 detectados** (`M7a`–`M7e`, `M7g`) + **`M7f` demostrado formalmente redundante**.
- **Actualización, restauración, rollback y Backup v6 (`scripts/cert/verify-upgrades-and-rollbacks.py` sobre `algora-1.2.0-rc.1.tar.gz`):**
  - `v1.0.0` (V18 → V23): directa **PASS**, JSON **PASS**, rollback nativo V18 **PASS**, portátil (9 fallos + `0600` + upgrade limpio) **PASS**.
  - `v1.1.0` (V18 → V23): directa **PASS**, JSON **PASS**, rollback nativo V18 **PASS**, portátil (9 fallos + `0600` + upgrade limpio) **PASS**.
  - `v1.1.1` (V19 → V23, `close_fingerprint_v1` preservado): directa **PASS**, JSON **PASS**, rollback nativo V19 **PASS**, portátil (9 fallos + `0600` + upgrade limpio) **PASS**.
  - Backup v6 roundtrip (`judge_link=1`, tablas operativas excluidas): **PASS**.
- **Protocolo G2 interactivo (`scripts/cert/g2-interactive.py --self-test`):** **PASS** (bloqueo `G1 PENDIENTE`, invariantes `JAVA`/`C`/`CPP` pre/post atestación, Backup v6 limpio).

### 3.2 GitHub Actions

- **Candidato base intacto `#153` (`23dc7fd`):**
  - `Algora CI`: [run 52151025364](https://github.com/ifonlob/Algora/actions/runs/52151025364) — **7/7 `success`**.
  - `Preparar distribución` (`1.2.0-rc.0`, `frozen=false`): [run 52151041747](https://github.com/ifonlob/Algora/actions/runs/52151041747) — `Invitado real` falló en `candidate.py:76` (`[[ $version == 19 ]]` fijo; resuelto en PR `#161`).
- **Estabilizado PR `#162` (`7a64560`):**
  - `Preparar distribución` (`1.2.0-rc.1`, `frozen=true`): [run 52278593308](https://github.com/ifonlob/Algora/actions/runs/52278593308) — **6/6 `success`**:
    - `paquete`: `success` (tarball con guía MV3 + ZIP portátil `linux-x86_64` + 2 ZIPs MV3 + `SHA256SUMS`)
    - `Lanzador y web (ubuntu-24.04)`: `success`
    - `PostgreSQL · rollback desde 1.0.0`: `success`
    - `PostgreSQL · rollback desde 1.1.0`: `success`
    - `PostgreSQL · rollback desde 1.1.1`: `success`
    - `Invitado real (ubuntu-24.04)`: `success` (`OK TODAS LAS PRUEBAS R-103 SUPERADAS`, 3 importaciones heredadas `1.0.0`/`1.1.0`/`1.1.1`, rollback `v1.1.1` V19 verificado, `confirm-ac` 2/2, `corpus-refactor: 78/78 identical to #105; normalized only: 0`, `corpus-judge: 64/64 identical to #105; normalized only: 0`, artefactos `algora-distribucion` y `corpus-ubuntu-24.04` ID `18041924982`).
  - `Algora CI` en `7a64560`: [run 52278585611](https://github.com/ifonlob/Algora/actions/runs/52278585611) — 5/6 jobs `success`; `Documentación y seguridad` falló únicamente por 2 avisos de `shellcheck` (`SC2174`, `SC2034`), corregidos en `a9d3c5d`. La ejecución final de `Algora CI` sobre el `HEAD` definitivo con este dossier se adjunta en **PR #162**.

- **Consolidado PR `#167` (`6f6f2e88ec79b252a737bbe34ee7ebb2b0e8c1d3`, árbol `986fc08b68abfd422cfdfaa6ad4e83c83416cd85`) e integración en `develop` (`3da1b0e91dbbeab396287e02e7f6fdfd07d1729e`):**
  - `Algora CI` (`workflow_dispatch` sobre `6f6f2e88`): [run 52287924578](https://github.com/ifonlob/Algora/actions/runs/52287924578) — **7/7 `success`** (`Backend CI`: `661 tests, 0 failures, 0 errors, 1 skipped`).
  - `Preparar distribución` (`workflow_dispatch`, `1.2.0-rc.2`, `frozen=true`, sobre `6f6f2e88`): [run 52287934109](https://github.com/ifonlob/Algora/actions/runs/52287934109) — **6/6 `success`**. Artefactos verificados: `algora-distribucion` (`18046472060`, `4/4` SHA-256 externos OK, `42/42` internos OK, MV3 bit a bit idénticos: `native` `3d2574b0efbb6d8de68ff6551b42b31533fa1f2625acd6f8c839452524363cbb`, `portable` `523688ac216e28408155d5b64c822f8c164d46f908eeb32d409c6bd72213dd4a`) y `corpus-ubuntu-24.04` (`18048487193`, `sha256:03963c39984c6bdb1e3cbbe5165b67371ce0b3c293da017a428e4b6b98516e2a`, **`Identical: 2074; normalized only: 4; rank gains: 0; compared: 2078`**).
  - `Algora CI` (`pull_request` de `#167` sobre `develop`): [run 52297643098](https://github.com/ifonlob/Algora/actions/runs/52297643098) — **7/7 `success`**.
  - `Preparar distribución` (`pull_request` de `#167` sobre `develop`): [run 52297643208](https://github.com/ifonlob/Algora/actions/runs/52297643208) — **5/5 ejecutados `success`** (MV3 SHA-256 bit a bit idénticos a `52287934109`).
  - `Algora CI` post-merge (`push` en `develop` `3da1b0e9`): [run 52298872689](https://github.com/ifonlob/Algora/actions/runs/52298872689) — **7/7 `success`**, árbol `986fc08b68abfd422cfdfaa6ad4e83c83416cd85` idéntico al certificado.

---

## 4. Plataformas certificadas vs no certificadas

- **Efectivamente probadas (alcance técnico simulado/local):**
  - **Ubuntu 24.04 LTS x86-64 (KVM / Lima Debian 13):** ZIP portátil `algora-1.2.0-rc.1-linux-x86_64.zip` (`release.yml` run `52278593308`, `frozen=true`, corpus congelado).
  - **Linux x86-64 nativo:** pruebas locales de desarrollo (Pop!_OS) y CI Ubuntu 24.04 LTS (tarball nativo, backend, frontend, runner R-101, upgrades/rollbacks).
  - **Navegadores automatizados MV3:** **Playwright Chromium** (`160.0.8195.19`) y **Brave Browser** (`159.1.101.66`).
  - **Google Chrome Stable (`151.0.7922.137`):** solo preparado para carga descomprimida manual vía `chrome://extensions` durante `G2` autorizado (Chrome 137+ desactiva `--load-extension`).
- **NO certificadas:**
  - Windows (x64/ARM64), macOS (x86-64/ARM64), Linux ARM64, Fedora, Arch, Debian como anfitrión y Pop!_OS como anfitrión de entrega formal.

---

## 5. Preservación de invariantes y estado de puertas

- **S8, `D+`, envío humano y aislamiento:** preservados en código y en pruebas automatizadas (`bridge-mv3.spec.mjs`, `verify_runner_isolation.py`, `Invitado real`).
- **BKT / Elo / FSRS:** preservados (confirmado por `OfficialCloseConcurrencyTest`, `verify-upgrades-and-rollbacks.py`, `g2-interactive.py --self-test` y `corpus-ubuntu-24.04`).
- **Puertas:** `G0` ratificada (sin ampliar) · **`G1` PENDIENTE** · `G2` real pendiente · `G3` independiente pendiente.
- **Acción recomendada tras la integración interna en `develop` (`3da1b0e9`):** mantener `NO-GO` operativo para juez real, `main` y publicación hasta acreditar `G1`, acordar/implementar proveedor real de `JudgeOwnership` (para G2-B) y completar G2 y G3.

---

## 6. Preservación reproducible de auditorías independientes (`#154`, `#163`, `#168`)

Para preservar íntegros los informes, sondas experimentales, scripts, resultados, SHA y checksums **sin introducir código de pruebas experimentales (`scripts/audit*`) en el árbol de producción de `develop`**, las tres auditorías independientes se conservan en ramas remotas dedicadas e inmutables (con sus PR draft accesibles en GitHub):

| Auditoría | PR | Rama remota preservada | Commit SHA exacto | Árbol Git | Candidato auditado | Artefactos clave |
|---|---|---|---|---|---|---|
| **1.ª auditoría** (`#153`) | [PR #154](https://github.com/ifonlob/Algora/pull/154) | `origin/audit/153-independent` | `4d2fdd7d10276e4ae93be469ce926d02878f14c2` | `4da9bbd87e49cdae4fd13469b156b96f42f0a7d8` | `#153` (`23dc7fd3027b626b41e803b19959740accad7d86`) | `docs/auditoria-153.md`, `scripts/audit153/*` (13 archivos, `evidence.txt`) |
| **2.ª auditoría** (`#162`) | [PR #163](https://github.com/ifonlob/Algora/pull/163) | `origin/audit/162-independent` | `1c6a09669901b43e7c17c0751d318fa7c538e005` | `455b82aef6df162b92b63eb6b779a6e6824e48f7` | `#162` (`1941f1dc7a8f43106989166f1fcdd32cde0123b7`) | `docs/auditoria-162.md`, `scripts/audit162/*` (8 archivos, `evidence.txt`) |
| **Auditoría diferencial final** (`#167`) | [PR #168](https://github.com/ifonlob/Algora/pull/168) | `origin/audit/167-independent` | `0941da616fd8cd0a085e6428c475e2221d50f108` | `319a3677e9ecfc1bbdeaf187d0de46ae6c41dae9` | `#167` (`6f6f2e88ec79b252a737bbe34ee7ebb2b0e8c1d3`) | `docs/auditoria-167.md`, `scripts/audit167/*` (7 archivos, `evidence.txt`) |

### Reproducción local en worktree aislado (sin modificar `develop`)

```bash
# Ejemplo para la auditoría diferencial final #168 (sustituir rama/SHA para #154 o #163):
git fetch origin audit/167-independent
test "$(git rev-parse FETCH_HEAD)" = "0941da616fd8cd0a085e6428c475e2221d50f108" || exit 1
git worktree add --detach ../Algora-repro-audit-168 0941da616fd8cd0a085e6428c475e2221d50f108
```

---

## 7. Trazabilidad posterior: residuales A3-01/A3-02 (`#170`) y archivo de auditorías

> Anexo añadido tras la integración de `#170`. Las secciones 1–6 se conservan sin cambios retrospectivos; donde el §6 menciona «PR draft accesibles», a partir de este anexo esas PR están **cerradas (archivadas)**, siguen accesibles en GitHub y sus ramas remotas **no se eliminan**.

### 7.1 Candidato técnico integrado

| Elemento | Valor |
|---|---|
| PR | [#170](https://github.com/ifonlob/Algora/pull/170) (`fix/v120-a3-residuals`), cierra [#169](https://github.com/ifonlob/Algora/issues/169) |
| Head auditado | `feca9e3872bcc0379a7cbaff482196f8a8e3abcc` |
| Base previa de `develop` | `3da1b0e91dbbeab396287e02e7f6fdfd07d1729e` (árbol `986fc08b68abfd422cfdfaa6ad4e83c83416cd85`) |
| Merge commit en `develop` | `8d926b6a8b476972b07ed693947ae02ff412d567` (padres `3da1b0e9` + `feca9e38`) |
| Árbol integrado | `73d0cc87e2f4528f63635a1ef1bb69f2be7180b8` = árbol de `feca9e38` = árbol de merge simulado antes de integrar |
| Alcance del diff `3da1b0e9..feca9e38` | 4 archivos: `extension/src/service_worker.js`, `extension/tests/pairing-lock.test.mjs`, `scripts/cert/verify-mutants.py`, este dossier. **0 bytes** en `backend/`, `frontend/`, `runner/` y migraciones (subárbol `backend` `0282ffc1b7eeff5a6084d1798bab4c3dbf195df2` sin cambios) |

### 7.2 Evidencias

- `Algora CI` (`pull_request`, `feca9e38`): [run 52300533814](https://github.com/ifonlob/Algora/actions/runs/52300533814) — **7/7 `success`**.
- `Preparar distribución` (`pull_request`, `feca9e38`): [run 52300533825](https://github.com/ifonlob/Algora/actions/runs/52300533825) — **5/5 ejecutados `success`** (`Invitado real` omitido por condición `workflow_dispatch`). `SHA256SUMS` externos 4/4 OK.
- `Algora CI` post-merge (`push`, `8d926b6a`): [run 52302781428](https://github.com/ifonlob/Algora/actions/runs/52302781428) — **7/7 `success`**.
- **Mutantes** (`python3 scripts/cert/verify-mutants.py --ref feca9e38…`): **11/11 detectados** (`M1`–`M7`, `M9` por `JudgeAuditRegressionTest`/`ImporterSourceLimitTest`; `M8`, `M10`, `M11` por `pairing-lock.test.mjs`), con línea base en verde.
- **A3-01:** `node --test` de `manifest-security`, `protocol`, `popup-ux` y `pairing-lock` **30/30**; sonda adversarial de `#168` (`scripts/audit167/sw_adversarial.mjs`) sobre `feca9e38`: respuestas tardías de `/claim` tras `PAIR`/`UNLINK`/cambio de cuenta sin modificar `PENDING_KEY` ni el almacenamiento de la sesión posterior, expiración, `UNLINK 429` sin falso OK, estrés **70/70 sin deadlocks**.
- **MV3 del nuevo candidato** (nuevos valores esperados; **no** son los de `#167` porque cambia el service worker). Reconstrucción local con `scripts/package-extension.sh --ref feca9e38…`, idéntica bit a bit al artefacto de `52300533825`:
  - `algora-judge-bridge-native-0.1.0.zip`: `81744683b945418434b3325fee26a34bb0cfc386da19091fc351c0076f6fdfb7`
  - `algora-judge-bridge-portable-0.1.0.zip`: `920e6d7d9d2cf864672147b0bf0f7225d24d778c9beaf70dde4a0f6785fffb8c`
- **Valores seguros:** `retolab.judge.lookup-enabled` y `retolab.judge.bridge-enabled` siguen en `false` por defecto.

### 7.3 Reutilización justificada de auditorías anteriores

Como el diff no toca `backend/`, `frontend/`, `runner/` ni migraciones, las evidencias de `#168` sobre BKT/Elo/FSRS, Backup v6 y su privacidad, envío humano, `D+`, aislamiento del runner y corpus congelado siguen siendo aplicables por equivalencia exacta de subárboles. Solo se revalidaron el service worker (S8, A3-01), los mutantes y el empaquetado MV3.

### 7.4 Archivo de auditorías independientes

Las PR [#154](https://github.com/ifonlob/Algora/pull/154), [#163](https://github.com/ifonlob/Algora/pull/163) y [#168](https://github.com/ifonlob/Algora/pull/168) se archivan cerrándolas con comentario de trazabilidad. Las ramas `audit/153-independent` (`4d2fdd7d…`, 13 archivos), `audit/162-independent` (`1c6a0966…`, 8 archivos) y `audit/167-independent` (`0941da61…`, 7 archivos) se conservan en `origin` con los SHA y árboles del §6, verificados antes del cierre. El procedimiento de reproducción del §6 sigue siendo válido.

### 7.5 Estado de puertas

Sin cambios: `G0` ratificada (sin ampliar) · **`G1` PENDIENTE** · `G2` real pendiente · `G3` pendiente. `main` sigue en `61b445c95564445b14bd0e29249772493bee60fa`; no hay publicación, no hay acceso al juez real y asistencia/lookup siguen desactivados. Siguen abiertas [#136](https://github.com/ifonlob/Algora/issues/136) (adaptador WS, pendiente de G1 y `JudgeOwnership`) y [#171](https://github.com/ifonlob/Algora/issues/171) (Spring Boot 4, v1.3+).

---

## 8. Acreditación G1 experimental para G2-A (28-12-2026) y mantenimiento del bloqueo G2-B

> Anexo añadido el 28-12-2026 sobre la línea base `cd346608bdc46bb769db2825a61318357f9c8291`. Las secciones 1–7 permanecen intactas sin modificaciones retrospectivas.

- **Evidencia recibida:** respuesta oficial del Equipo de ¡Acepta el reto! recibida el `28-12-2026` por `https://aceptaelreto.com/doc/contact.php` (evidencia original conservada de forma privada por contener dato personal del propietario; registro anonimizado en [juez-oficial-autorizacion-y-operacion.md](juez-oficial-autorizacion-y-operacion.md)).
- **G1 para G2-A (`lookup=false`):** **SUPERADA (fase experimental, 90 días, cota conservadora `2027-03-28`)** para autorrelleno tras acción expresa (envío exclusivamente manual), captura pasiva de ID, almacenamiento local privado y CE solo por consulta directa, con cuentas propias en Chrome, Chromium y Brave para Java, C y C++.
- **G1 para G2-B / WS (`lookup=true`):** **BLOQUEADA OPERATIVAMENTE** por exigencia expresa del operador de acordar previamente un mecanismo de acreditación de titularidad (`JudgeOwnership`) antes de habilitar `/ws/submission/{id}`. Las 5 cuotas experimentales quedan confirmadas (1 en vuelo, ≥10 s, ≤8/envío, 5 min, parada inmediata 403/429) y coinciden con `JudgeRequestQuota` (V23).
- **Uso permanente y publicación (`v1.2.0`):** siguen en **`NO-GO`** hasta remitir informe anonimizado post-pruebas, resolver G2-B (o enmienda formal de G0) y completar G2 y G3.
- **Trazabilidad:** issues [#173](https://github.com/ifonlob/Algora/issues/173) (gobernanza G1 y evaluación `JudgeOwnership`), [#174](https://github.com/ifonlob/Algora/issues/174) (modalidad segura `--assist` en `scripts/g2.py`) y [#136](https://github.com/ifonlob/Algora/issues/136) (mantenida abierta).
