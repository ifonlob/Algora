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
| [PR #162](https://github.com/ifonlob/Algora/pull/162) | `chore/v120-docs-cert-and-dossier` | `fix/v120-release-mv3-and-history` | `HEAD` de esta rama (ver comentario final en PR #162) | **PR-7 · Cierre:** endurecimiento concurrente/RFC 9110 de revisión especialista (`e9214e7`), regresiones permanentes `#154`, 8 mutantes, scripts `#155`, `shellcheck`, docs P3 y este dossier |

*Nota sobre el SHA acumulado exacto:* como este archivo se incluye en el último commit de `chore/v120-docs-cert-and-dossier`, su commit SHA y tree SHA finales (junto con la ejecución de `Algora CI` sobre ese mismo `HEAD`) quedan registrados en la descripción/comentario de **PR #162** tras publicar el commit. El código de producto y los scripts de empaquetado de `release.yml` (`52278593308`) son idénticos byte a byte a los evaluados en `7a64560` (solo se añadieron aserciones de prueba, 2 arreglos de `shellcheck`, el ajuste del mutante `M7` y documentación).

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
| **P2** | Revisión especialista PR-7 | Ventana de carrera en `Importer.fetch`: liberaba `judge_request_gate` antes de persistir parada `403`/`429`. | PR `#162` (`e9214e7`) | `recordScopeStop(...)` movido dentro de `try` antes de `finally { quota.finish(...) }`. | **CERRADO (técnico)** |
| **P2** | `#154` (`#151`) | Cobertura permanente de S8 nativo (`chrome.tabs.duplicate`, `REMOVED`/`INVALID`, replay `90210`) y cierre concurrente SQL. | PR `#162` (`7a64560`) | `bridge-mv3.spec.mjs` (`checkNativeDuplicateAndReplay` + `assert.equal(replayEntryId, sendEntryId)`) en Chromium+Brave; `OfficialCloseConcurrencyTest` en PG17. | **CERRADO (técnico)** |
| **P3** | `#154` / Revisión docs | `docs/distribucion.md` encabezaba `1.1.0`, faltaba distinguir MV3 `0.1.0`, trazabilidad `#154`/`#155`, excepciones y guías de `UNLINK_UNCONFIRMED`/Chrome 151+. | PR `#162` (`7a64560` + este dossier) | Actualizados `distribucion.md`, `juez-oficial-autorizacion-y-operacion.md`, `guia-extension-juez-bridge.md`, `verificacion.md`, `README.md`, `certificacion-v1.2.0.md`, `procedimientos-actualizacion-v1.2.0.md`; `publication.py` exit 0. | **CERRADO** |
| **P3** | Revisión especialista PR-7 | `IMF-fixdate` días `01`–`09` rechazados conservadoramente y `strip()` más amplio que HTTP OWS; 2 avisos `shellcheck` (`SC2174`, `SC2034`). | PR `#162` (`e9214e7`, `a9d3c5d`) | `DateTimeFormatter("EEE, dd MMM uuuu HH:mm:ss 'GMT'")` + `trimOws`; `shellcheck` sobre `scripts/cert/*.sh` en `ci.yml`. | **CERRADO** |
| **BLOQ.** | **G1 / Titularidad / G2 / G3** | Permiso auténtico del operador (`G1`), fuente legítima `JudgeOwnership`, validación real `G2` y auditoría independiente `G3`. | — | `g2-interactive.py --self-test` verifica detención limpia con `G1 PENDIENTE`. | **PENDIENTE (`NO-GO`)** |

*Observación menor no bloqueante registrada por revisión especialista:* en `extension/src/service_worker.js:637-643`, un `200` tardío en `handleFetchPending` escribe `PENDING_KEY` sin recomprobar `bearerToken` (bajo impacto: `handleStatus` oculta `pendingIntent` sin sesión y `claim` valida `pairEpoch` en servidor). En `.github/workflows/release.yml:73` queda un respaldo residual `release/v1.1.0` en la expresión de `VERSION`.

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
- **Mutantes (`scripts/cert/verify-mutants.py` sobre copia limpia `git archive HEAD`):** **8/8 DETECTADOS** (`M1-budget-limit`, `M2-budget-window`, `M3-pairing-expiry`, `M4-scope-429-boundary`, `M5-retry-after-multiple`, `M6-catalog-scope-stop`, `M7-ownership-phase2`, `M8-unlink-429-false-ok`).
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
- **Acción recomendada para Astra (2.ª auditoría):** revisar la pila `#156`–`#162` (en particular los arreglos de concurrencia `e9214e7` y `verify-mutants.py`), confirmar cierre técnico de hallazgos P1–P3 y mantener `NO-GO` para juez real / publicación hasta resolver `G1` y `JudgeOwnership`.
