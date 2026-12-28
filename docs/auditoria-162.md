# Segunda auditoría independiente y adversarial de Algora v1.2.0 · 28 de diciembre de 2026

**Objeto auditado:** [PR #162](https://github.com/ifonlob/Algora/pull/162) (pila acumulada `#156`–`#162` sobre `#153`), recuperado desde GitHub mediante `refs/pull/162/head`:
- **Commit SHA exacto:** `1941f1dc7a8f43106989166f1fcdd32cde0123b7`
- **Árbol Git exacto:** `d48f97814f2f39a96706111ec34cbc392dd12563`
- **Referencias consultadas:** `AGENTS.md` (antecedente `0691dc0ccdd2506fcf786ec7b6712185e1a243fc`), contratos G0 (`SPEC.md` `F-011`, `ARCHITECTURE.md` `INV-04`/`INV-15`, `ROADMAP.md`, `docs/juez-oficial-autorizacion-y-operacion.md`, `docs/contraste-tecnico-juez-bridge-sync.md`), auditoría `#154` (`4d2fdd7d10276e4ae93be469ce926d02878f14c2`), certificación `#155` (`35a2e1ae45088ff9ed48a47fe16d65110d6b3a66`) y [dossier-auditoria-2-v1.2.0.md](dossier-auditoria-2-v1.2.0.md).
- **Aislamiento:** no se modificó ningún archivo del producto; las sondas y este informe viven en la rama independiente `audit/162-independent`. Cero acceso a `aceptaelreto.com`, cero fusiones, cero publicación y cero cambios en instalaciones personales ni laboratorios V22/V23. Extractos anonimizados en [`scripts/audit162/evidence.txt`](../scripts/audit162/evidence.txt).

---

## 1. Cuatro veredictos independientes

Se distingue explícitamente **aptitud técnica** de **autorización efectiva**: **`G1` sigue PENDIENTE** y **no existe proveedor de producción de `JudgeOwnership`** (`hasOwnershipSource() == false`).

| # | Decisión | Aptitud técnica | Autorización efectiva | Veredicto final | Motivo determinante |
|---|---|---|---|---|---|
| 1 | **Integración interna** (`#156`–`#162`) | **NO-GO condicional** | N/A | **NO-GO** | Todos los P1 de `#154` están cerrados, pero el commit `e9214e7` (PR `#162`) introdujo una **regresión P2 activa en `Importer.fetch`** (`SourceLimit extends IOException` queda capturada por `catch (IOException e) { continue; }`). Corregir 1 línea (`catch (SourceLimit e) { throw e; }`) + prueba directa levanta este veredicto a **GO**. |
| 2 | **G2-A** (asistencia real: autorrelleno, envío humano, ID pasivo y confirmación manual, con `lookup=false`) | **GO técnico** *(en laboratorio V23 aislado con `lookup=false` y `RETOLAB_LOAD_SAMPLES=false`, sin usar `Importer`)* | **NO-GO (`G1` PENDIENTE)** | **GO técnico / NO-GO operativo** | Ningún bloqueante P0/P1/P2 en el plano G2-A (`service_worker.js`, `popup.js`, `content_send.js`, `content_submission.js`, S8 nativo, `UNLINK_UNCONFIRMED`, `D+`, cierre atómico, BKT/Elo/FSRS, Backup v6). Bloqueado únicamente por la falta de acreditación de `G1` para G2-A. |
| 3 | **G2-B** (integración WS completa y titularidad autorizada) | **NO-GO técnico** | **NO-GO (`G1` PENDIENTE)** | **NO-GO** | (1) Falta proveedor real de `JudgeOwnership` (`hasOwnershipSource() == false`). (2) Regresión P2 en `Importer.fetch` afecta la parada compartida catálogo/WS. (3) 5/7 sub-defensas individuales de la fase 2 (`M7b`–`M7f`) carecen de prueba aislada. |
| 4 | **Publicación funcional de `v1.2.0`** | **NO-GO** | **NO-GO** | **NO-GO** | Faltan: corrección P2 de `Importer.fetch`, acreditación auténtica `G1`, proveedor `JudgeOwnership`, ejecución real `G2-A` y `G2-B`, auditoría independiente `G3` y decisión del propietario. |

---

## 2. Equivalencia verificada entre `7a64560` y `1941f1dc7a8f43106989166f1fcdd32cde0123b7`

`Preparar distribución` ([run 52278593308](https://github.com/ifonlob/Algora/actions/runs/52278593308), `version=1.2.0-rc.1`, `frozen=true`, **6/6 `success`**) se ejecutó sobre `7a64560072ac7bdc9df79f888bcc2dcb5964088f`, mientras que `Algora CI` ([run 52281355185](https://github.com/ifonlob/Algora/actions/runs/52281355185), **7/7 `success`**) se ejecutó sobre el candidato final `1941f1dc7a8f43106989166f1fcdd32cde0123b7`.

Comprobación mecánica ejecutada sobre el repositorio:
1. **`git diff --name-status 7a64560..1941f1d`** afecta **únicamente a 8 archivos**, ninguno de ellos incluido por `scripts/prepare-release.sh`, `scripts/package-extension.sh`, `scripts/portable/package.py` ni `.github/workflows/release.yml`:
   - `backend/src/test/java/es/retolab/JudgeAuditRegressionTest.java` (+2 líneas de prueba)
   - `docs/{README,certificacion-v1.2.0,dossier-auditoria-2-v1.2.0,verificacion}.md`
   - `scripts/cert/{launch-g2-browser.sh,run-candidate-ci.sh,verify-mutants.py}`
2. **Diferencia en las 35 rutas de entrada de compilación y empaquetado** (`backend/src/main`, `frontend/`, `runner/`, `extension/src/`, `extension/manifest*.json`, `extension/popup.*`, `scripts/prepare-release.sh`, `scripts/package-extension.sh`, `scripts/portable/`, `scripts/ci/`, `scripts/tests/portable_rollback.py`, `.github/workflows/release.yml`, `docs` empaquetados, `.env.example`, `compose.yaml`, `LICENSE`, `CHANGELOG.md`): **`''` (cero bytes de diferencia)**.
3. **Contraste de artefactos reales descargados de `52278593308`:**
   - `algora-distribucion/SHA256SUMS` validado con `sha256sum --strict -c`: 4/4 `OK`.
   - `algora-1.2.0-rc.1.tar.gz` (`a704035e…`): 51 entradas, contiene `docs/guia-extension-juez-bridge.md` y `docs/distribucion.md`; `CHANGELOG.md` registra `Revisión: 7a64560072ac7bdc9df79f888bcc2dcb5964088f.`.
   - **Empaquetado MV3 ejecutado sobre `1941f1d` (`./scripts/package-extension.sh --ref 1941f1dc7a8f43106989166f1fcdd32cde0123b7`) produce sumas SHA-256 bit a bit idénticas a `52278593308`:**
     - `algora-judge-bridge-native-0.1.0.zip`: `e508cf92b7717a8c27e799306ca9dd252351e636fa43f37450c4dcd7aa60776f` (`11` archivos, sin `tests/`, `permissions=["storage"]`, `http://127.0.0.1:8741/*`).
     - `algora-judge-bridge-portable-0.1.0.zip`: `c8d2217f8bc543c826ca714c915188220629f3c66273a96d2cb9135c0c2fce6a` (`11` archivos, sin `tests/`, `permissions=["storage"]`, `http://127.0.0.1:18741/*`).
   - `corpus-ubuntu-24.04` (artefacto `18041924982`, 65 879 bytes): contiene las 10 suites completas (`corpus-refactor: 78/78`, `corpus-judge: 64/64`, `normalized only: 0`).
   - **Límite exacto de equivalencia:** el tarball/ZIP generado desde `1941f1d` (`algora-1.2.0-audit.162.tar.gz`, `a5f14d51…`) solo difiere del de `7a64560` en el SHA impreso en `CHANGELOG.md` y las marcas temporales (`epoch` del commit) del JAR/tar; el código ejecutable, recursos, migraciones y manifiestos son equivalentes.

---

## 3. Hallazgos de la segunda auditoría (matriz P0–P3)

### 3.1 Nuevos hallazgos detectados en `1941f1dc7a8f43106989166f1fcdd32cde0123b7`

| Sev. | ID | Ubicación exacta | Descripción y prueba reproducible | Impacto y criterio de corrección |
|---|---|---|---|---|
| **P2** | **A2-01** | `backend/src/main/java/es/retolab/Importer.java:73, 595-607` (introducido en `e9214e7`, PR `#162`) | **`Importer.fetch` captura y silencia su propia `SourceLimit` (`extends IOException`).** Al mover `if (code == 429 \|\| code == 403) { quota.recordScopeStop(...); throw new SourceLimit(code); }` dentro del bloque `try { ... } catch (IOException e) { continue; }`, el bytecode compilado de `1941f1d` confirma `athrow` en offset `504` cubierto por la tabla `364..505 -> 525 Class java/io/IOException` sin `catch (SourceLimit)` (`scripts/audit162/run_backend_audit.py`: `sourceLimitExtendsIOException=True swallowedByCatchIOException=True`). | **(a)** En `attempt == 0`: si el origen devuelve `429` con `Retry-After: 1`, el bucle duerme `900 ms` y en `attempt == 1` puede haber vencido el plazo y emitir una **segunda petición HTTP**; ante `403`/largo añade `900 ms` innecesarios. **(b)** En `attempt == 1` (p. ej. tras `5xx`/timeout en `attempt == 0`): el bucle termina lanzando `IOException` genérica en lugar de `SourceLimit`, de modo que `addOptionalMetadata` (`catch (IOException ignored)`) la silencia y `importProblems`/`importBatch` no abortan inmediatamente con `SourceLimit`. **Corrección (no aplicada aquí):** añadir `catch (SourceLimit e) { throw e; }` antes de `catch (IOException e) { continue; }` y cubrir `Importer.fetch` con test directo. **No bloquea G2-A aislado con `RETOLAB_LOAD_SAMPLES=false`; sí bloquea integración interna y G2-B.** |
| **P3** | **A2-02** | `extension/src/service_worker.js:636-643` | **Respuesta `200` tardía en `handleFetchPending` tras cambio de sesión.** Si la sesión A (`pairEpoch=1`) lanza `FETCH_PENDING` y durante el vuelo el usuario re-empareja a sesión B (`pairEpoch=2`), la llegada tardía del `200` de A escribe `PENDING_KEY` sin recomprobar `PAIRING_KEY.bearerToken`. Reproducido por `node scripts/audit162/pair_and_sw.mjs`: `AUDIT_LATE_200_FETCH_PENDING leakedToSessionB=true pairEpoch=2 pendingId=11111111-...`. | Defecto de higiene de UI/estado local. Mitigado en el servidor (`pairEpoch` verificado en `/claim`) y por validación `problemId` en `DELIVER_INTENT`. **Corrección recomendada:** comprobar bajo bloqueo que `PAIRING_KEY.bearerToken === pairing.bearerToken` antes de escribir `PENDING_KEY`. |
| **P3** | **A2-03** | `scripts/cert/verify-mutants.py:61-67` y `backend/src/test/java/es/retolab/JudgeAuditRegressionTest.java` | **Asimetría de cobertura en el mutante `M7` (fase 2 completa vs defensas individuales).** `scripts/audit162/mutants_audit.py` confirma `8/8` en `verify-mutants.py`, pero al descomponer la fase 2 en 7 sub-mutantes finos (`M7a`–`M7g`) contra `JudgeAuditRegressionTest, JudgePollerTest, JudgeSubmissionsTest`, **sobreviven 5 de 7 (`M7b`–`M7f`)** (detalle en §4). | No demuestra un defecto funcional (las tablas mutan acopladamente en `updateProfile`/`recordScopeStop`, ofreciendo defensa en profundidad), pero impide afirmar que cada guarda SQL de la fase 2 esté verificada de forma independiente. |
| **P3** | **A2-04** | `docs/dossier-auditoria-2-v1.2.0.md` (§2) y `.github/workflows/release.yml:73` | El dossier declara cerrado el arreglo de `Importer.fetch` en `e9214e7` sin advertir **A2-01**; `release.yml:73` conserva un respaldo residual `github.head_ref == 'release/v1.1.0'` en `VERSION`. | Actualizar el dossier tras corregir **A2-01** y retirar la rama histórica de `release.yml:73`. |

### 3.2 Verificación independiente del cierre de hallazgos de `#154` y `#155`

| Sev. | Hallazgo `#154` / `#155` | Verificación independiente sobre `1941f1dc7a8f43106989166f1fcdd32cde0123b7` | Estado |
|---|---|---|---|
| **P0** | Ninguno confirmado en `#154`. | Ningún P0 detectado en las nuevas sondas (no implica ausencia general). | **N/A** |
| **P1** | `#150` auto-deadlock `PAIRING_KEY` en `PAIR`/`UNLINK`. | `pair_and_sw.mjs`: `AUDIT_154_MATRIX unresolved=0/23`, `AUDIT_CONCURRENT_SW_OPS ok=true`. Cero bloqueos. | **CERRADO** |
| **P1** | `#152` carreras de titularidad/cuenta/revocación y bloqueos SQL hasta transporte. | `Independent162Test`: `staleAuthorization=false`, `externalRevocationBetweenFinds=BLOCKED calls=2`, `staleHttp200DuringAccountChange=DISCARDED state=CANCELED verdict=null`, `fourThreadDeadlockStress=PASS iterations=16 deadlocks=0` (tabla `judge_poll_scope` vacía y poblada). `hasOwnershipSource() == false` en producción. | **CERRADO (técnico; sin proveedor prod)** |
| **P1** | `#149` `Retry-After` inválido, múltiple o ambiguo. | `Independent162Test#adversarial_retryAfterRfc9110EdgeCases`: **35/35** casos PASS (días `01`–`09`, 29 feb bisiesto vs no bisiesto, día de semana incorrecto, `24:00:00`, RFC 850, asctime, `\u00A0`/`\u2000`, `6\t0`, múltiples cabeceras, listas con coma y `401`/`403` ignorando `Retry-After`). | **CERRADO** |
| **P2** | `#149` coordinación de paradas `403`/`429` catálogo + WS. | `JudgeRequestQuota.reserve(..., true)` ahora bloquea catálogo (`scope=403 catalogReservation=false`), pero `Importer.fetch` sufre la regresión **A2-01**. | **PARCIAL (abierto A2-01)** |
| **P2** | `#150` falsa confirmación de `UNLINK` ante `429`. | `pair_and_sw.mjs`: `unlinkOkOn429=0`, `AUDIT_UNLINK_UNCONFIRMED_MATRIX passed=6/6` (`429`, `409 reclamo_rechazado`, `500`, `503`, timeout, red; 1 petición, 0 reintentos, sesión borrada, `storage.local` vacío). | **CERRADO** |
| **P2** | Distribución MV3, `v1.1.1`/V19, `candidate.py`, `portable_rollback.py`, `release.yml`. | Artefactos de `52278593308` verificados (`SHA256SUMS` 4/4 OK, guía en tar, MV3 `native`/`portable` bit a bit idénticos a `1941f1d`, rollback `1.0.0`/`1.1.0`/`1.1.1` + `Invitado real` + corpus congelado `78/78` y `64/64`). | **CERRADO** |
| **P2** | Regresiones permanentes S8 nativo y cierre concurrente SQL. | `close_probe.py`: rollback `0\|0\|0\|0`, `1 CLOSED + 11 REPLAY`, `409` revisión B, BKT/Elo intactos, FSRS `ratingCount == 0`. `browser_no_assist.py`: `lookup=false, assist=false`, Playwright `66 + 22`, cronología `12/12`, R-104/R-110 OK. `bridge-mv3.spec.mjs` con `chrome.tabs.duplicate` y `assert.equal(replayEntryId, sendEntryId)` en Chromium y Brave. | **CERRADO** |
| **P3** | Documentación (`distribucion.md`, trazabilidad, plataformas) y `shellcheck`. | `Algora CI` `52281355185` 7/7 `success` (incl. `publication.py` y `shellcheck` sobre `scripts/cert/*.sh`). Quedan detalles menores **A2-04**. | **CERRADO (salvo A2-04)** |

---

## 4. Análisis crítico de mutantes (`M1`–`M8` vs sub-mutantes finos `M7a`–`M7g`)

Ejecución independiente con `python3 -Bu scripts/audit162/mutants_audit.py` sobre `git archive 1941f1dc7a8f43106989166f1fcdd32cde0123b7`:

1. **Suite oficial `verify-mutants.py` (`M1`–`M8`):** **8/8 DETECTADOS**.
2. **Descomposición fina de `M7` (`JudgeSubmissions.verifyOwnershipLocked` + `JudgePoller.pollOnce`) frente a `JudgeAuditRegressionTest, JudgePollerTest, JudgeSubmissionsTest`:** **2/7 detectados, 5/7 sobrevivieron**.

| Sub-mutante | Qué desactiva exactamente | Resultado | Interpretación técnica |
|---|---|---|---|
| `M7` (oficial) | Elimina **toda** la fase 2 (`if (true) return Optional.of(...)`). | **DETECTADO** (`JudgeAuditRegressionTest`) | Prueba que la fase 2 en bloque interviene, **no** la necesidad de cada guarda individual. |
| `M7a` | Elimina solo la segunda llamada `expected.equals(second)`. | **DETECTADO** (`JudgePollerTest`, **no** `JudgeAuditRegressionTest`) | `JudgeAuditRegressionTest` muta BD (`updateProfile`), por lo que `lockedProfile`/`lockedIntent` enmascaran `M7a`; solo `JudgePollerTest` revocó la fuente externa sin tocar BD. |
| `M7b` | Elimina solo `lockedGen` (`workspace FOR SHARE`). | **SOBREVIVIÓ** | Ninguna prueba cambia `workspace.generation` aisladamente entre fase 1 y fase 2 manteniendo perfil/intento válidos. |
| `M7c` | Elimina solo la comprobación sobre `lockedProfile`. | **SOBREVIVIÓ** | `updateProfile`/`deleteProfile` cancelan también `judge_intent` en la misma transacción, por lo que `lockedIntent` absorbe el fallo. |
| `M7d` | Elimina solo la comprobación sobre `lockedScope`. | **SOBREVIVIÓ** | `recordScopeStop` mueve también los intentos `POLLING` a `RECONCILE`, por lo que `lockedIntent` absorbe el fallo. |
| `M7e` | Elimina solo la comprobación sobre `lockedIntent`. | **SOBREVIVIÓ** | Ante cambio de perfil o parada de ámbito, `lockedProfile`/`lockedScope` absorben el fallo. |
| `M7f` | Elimina solo `pollExpiresAt` en fase 2. | **SOBREVIVIÓ** | Ninguna prueba vence `pollExpiresAt` exactamente entre fase 1 y fase 2 con lease vigente. |
| `M7g` | Sustituye `store.admitBeforeTransport(task, clock.instant())` en `JudgePoller.pollOnce()` por `Language.JAVA`. | **DETECTADO** (`JudgePollerTest`) | Detectado por discrepancia de lenguaje/cuenta nula; no por revocación específica entre `reserveDispatch` y `client.fetch`. |

---

## 5. Riesgos residuales

1. **Regresión P2 `Importer.fetch` (A2-01):** activa mientras `e9214e7` no añada `catch (SourceLimit e) { throw e; }` antes de `catch (IOException e)`.
2. **Ventana TOCTOU residual post-commit en WS (`JudgePoller.pollOnce`):** al ejecutarse HTTP fuera de toda transacción SQL (requisito de arquitectura), existe una micro-ventana entre el `COMMIT` de `admitBeforeTransport` y el envío TCP. Si la cuenta cambia en esa ventana, el GET en vuelo podría salir, aunque `recordPollResult` descarta su respuesta (`state=CANCELED`, `verdict=null`, `0` escrituras académicas, verificado en `Independent162Test`).
3. **Dependencia de `JudgeOwnership` en producción:** sin proveedor acordado con el operador (`hasOwnershipSource() == false`), G2-B es inviable sin violar G0.
4. **Visibilidad de la referencia S8 en `sessionStorage`:** el origen de la página puede leer o borrar `algora:s8:<entryId>`; la extensión degrada de forma segura sin falsas correlaciones (`REMOVED`/`INVALID` → `1` POST intacto y `<= 1` `/observed`), requiriendo conciliación manual si se pierden ambos canales.
5. **Limitación F2 (estado operativo fuera de backups JSON):** restaurar un `pg_dump` anterior a una parada `403`/`429` o restaurar JSON en una base nueva reinicia `judge_poll_scope`/`judge_submission_budget`; nunca debe usarse para eludir una parada activa.
6. **Plataformas y navegadores no certificados:** únicamente acreditados **Ubuntu 24.04 LTS x86-64 (KVM/Lima Debian 13)**, **Linux x86-64** nativo de pruebas y **Chromium/Brave** en pruebas automatizadas MV3. **Google Chrome 137+/151+** desactiva `--load-extension` y solo admite carga descomprimida manual. **No certificados:** Windows, macOS, ARM64, Fedora, Arch, Debian anfitrión ni Pop!_OS como anfitrión formal.

---

## 6. Procedimiento exacto para iniciar G2-A cuando se acredite su autorización

> **Precondición obligatoria:** no ejecutar este procedimiento hasta contar con **autorización G1 auténtica y fechada** que cubra expresamente el alcance **G2-A** (autorrelleno tras clic humano, envío manual y lectura pasiva del parámetro `id` en `/problem/submission.php?id=<n>`, **con `lookup=false` y cero llamadas a `/ws/submission/{id}`**). Mantener **intactas** la instalación personal (`127.0.0.1:55432`) y el laboratorio V22.
> *Recomendación adicional antes de G2-A:* corregir **A2-01** en una PR mínima, aunque G2-A desactiva el importador (`RETOLAB_LOAD_SAMPLES=false`).

### Paso 1 · Actualizar el laboratorio aislado V23 al candidato exacto (en worktree dedicado)

```bash
# Desde un clon limpio o creando un worktree dedicado (nunca sobre develop ni instalación personal):
git fetch origin refs/pull/162/head
test "$(git rev-parse FETCH_HEAD)" = "1941f1dc7a8f43106989166f1fcdd32cde0123b7" || exit 1
git worktree add --detach ../Algora-G2-V23-final 1941f1dc7a8f43106989166f1fcdd32cde0123b7
cd ../Algora-G2-V23-final
test "$(git rev-parse HEAD^{tree})" = "d48f97814f2f39a96706111ec34cbc392dd12563" || exit 1
```

### Paso 2 · Empaquetar y verificar la extensión MV3 perfil `native` (`:8741`)

```bash
./scripts/package-extension.sh --ref HEAD --out .retolab/g2/ext-dist
(cd .retolab/g2/ext-dist && sha256sum --strict -c SHA256SUMS)
# Esperado: e508cf92b7717a8c27e799306ca9dd252351e636fa43f37450c4dcd7aa60776f  algora-judge-bridge-native-0.1.0.zip
rm -rf .retolab/g2/ext-unpacked
unzip -q .retolab/g2/ext-dist/algora-judge-bridge-native-0.1.0.zip -d .retolab/g2/ext-unpacked
```

### Paso 3 · Preparar navegadores aislados (Chrome 151+ y Brave con Shields activo) y obtener IDs MV3

```bash
python3 scripts/cert/prepare-browsers.py
# Abrir Chrome aislado (sin perfiles personales; carga descomprimida manual en chrome://extensions):
bash scripts/cert/launch-g2-browser.sh chrome
# Abrir Brave aislado (Shields activo; carga descomprimida manual en brave://extensions):
bash scripts/cert/launch-g2-browser.sh brave
```

En cada navegador: activar **Modo de desarrollador**, pulsar **Cargar descomprimida** seleccionando `.retolab/g2/ext-unpacked` (comprobar único permiso `storage` y origen `http://127.0.0.1:8741/*`) y copiar el **ID de 32 letras (`a`–`p`)** asignado por cada navegador.

### Paso 4 · Arrancar el laboratorio V23 con `assist=true`, `lookup=false` y `RETOLAB_LOAD_SAMPLES=false`

```bash
python3 scripts/g2.py prepare
export RETOLAB_LOAD_SAMPLES=false
export RETOLAB_JUDGE_LOOKUP_ENABLED=false
export RETOLAB_JUDGE_BRIDGE_ENABLED=true
export RETOLAB_JUDGE_BRIDGE_EXTENSION_IDS="<id_32_chrome>,<id_32_brave>"
python3 scripts/g2.py start
python3 scripts/g2.py status
```

Verificación previa obligatoria **antes de tocar el juez real**:

```bash
curl -fsS http://127.0.0.1:8741/api/v1/services | jq '{judge, runner: .runner.profiles}'
# Exigir exactamente:
#   judge.manual == true
#   judge.assist == true
#   judge.lookup == false   <-- OBLIGATORIO en G2-A (0 peticiones WS)
#   runner.profiles == ["C", "CPP", "JAVA"]
```

### Paso 5 · Ejecutar el protocolo interactivo G2-A (`JAVA`, `C` y `CPP`)

```bash
python3 scripts/cert/g2-interactive.py --out .retolab/g2/informe-g2a-anonimizado.md
```

Secuencia por lenguaje (`JAVA`, `C`, `CPP`) en Chrome y en Brave (con Shields activo, sin relajarlo):
1. En `http://127.0.0.1:5173` → **Ajustes → Juez oficial**: guardar cuenta propia numérica, generar código de emparejamiento (90 s) y vincular en el popup MV3.
2. En el editor, pulsar **Preparar con extensión** → abrir `send.php?id=<problema_permitido>` con sesión humana ya iniciada.
3. En el popup: **Buscar intento pendiente** → comprobar que **no** muestra código fuente → aceptar aviso → pulsar **Preparar formulario en esta pestaña** → comprobar código, lenguaje y `0` autoenvíos.
4. Pulsar **Enviar** manualmente en la plataforma oficial → comprobar redirección pasiva a `/problem/submission.php?id=<num>` y registro `OBSERVED_ID` (sin consultar WS y sin extraer CE privado).
5. Confirmar que `official_result`, `judge_link` y `learning_observation` tienen **0** escrituras nuevas antes de marcar `attested: true`.
6. Revisar veredicto en Acepta el Reto, confirmar manualmente en Algora (`attested: true`, `binding='DECLARADO'`) y comprobar incremento `+1` en `official_result`, `judge_link`, `learning_observation` y actualización coherente de BKT/Elo y FSRS (solo valoración manual).
7. Probar **Desvincular extensión** y verificar que `D+` sigue funcionando sin extensión.
8. Exportar copia Backup v6, verificar ausencia de tokens/secretos/tablas operativas y detener el laboratorio (`python3 scripts/g2.py stop`).

---

## 7. Cómo reproducir esta auditoría

```bash
git fetch origin refs/pull/162/head
test "$(git rev-parse FETCH_HEAD)" = "1941f1dc7a8f43106989166f1fcdd32cde0123b7" || exit 1
test "$(git rev-parse FETCH_HEAD^{tree})" = "d48f97814f2f39a96706111ec34cbc392dd12563" || exit 1
node scripts/audit162/pair_and_sw.mjs
python3 -Bu scripts/audit162/run_backend_audit.py
python3 -Bu scripts/audit162/mutants_audit.py
bash scripts/prepare-release.sh 1.2.0-audit.162 /tmp/algora-audit-162
tar -xzf /tmp/algora-audit-162/algora-1.2.0-audit.162.tar.gz -C /tmp/algora-audit-162
python3 -Bu scripts/audit162/close_probe.py /tmp/algora-audit-162/algora-1.2.0-audit.162/backend/algora.jar
python3 -Bu scripts/audit162/browser_no_assist.py /tmp/algora-audit-162/algora-1.2.0-audit.162/backend/algora.jar
```
