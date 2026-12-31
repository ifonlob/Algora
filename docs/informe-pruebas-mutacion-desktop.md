# Informe de pruebas, seguridad adversarial y mutación — Algora Desktop autónoma

**Rama:** `feat/desktop-certification-mutants-reports`.  
**Base de integración:** `origin/develop` (`337331eafcfc51e372883243c86dabdba73fb70e`).  
**SHA certificado por la batería de mutación (`M1–M126`):** `f5aea0598ba8510c9e20729547eb0178b654f0c3` (`126/126` detectados; el commit posterior únicamente actualiza este registro documental en `docs/` sin modificar código ni pruebas).

## 1. Resumen de suites de regresión ejecutadas

| Capa / Suite | Comando / Alcance | Resultado |
|---|---|---|
| Backend (Maven + Testcontainers PG17) | `./mvnw --batch-mode --no-transfer-progress -DfailIfNoTests=true verify` (+ re-ejecución `JudgeBridgeSecurityTest`) | **719/719 OK** (`1` omitida preexistente) — incluye `DesktopBrowserIntegrationTest` (`1/1`) y `JudgeBridgeSecurityTest` (`19/19`) |
| Frontend (build + unitarias) | `npm run build && node --test tests/desktop-runtime.test.mjs tests/judge-status-model.test.mjs` | Build Vite OK (`349 ms`) · **5/5 OK** |
| Playwright WCAG / Asistente / Ajustes | `desktop-wizard-a11y`, `confirm-dialog-a11y`, `judge-bridge-settings`, `remediation-d-wcag` (`--forbid-only --retries=0`) | **24/24 OK** |
| Extensión MV3 (unitarias + estáticas) | `manifest-security`, `protocol`, `popup-ux`, `pairing-lock`, `native-messaging-lifecycle` | **55/55 OK** + E2E real `algora-bridge-host` **4/4 OK** (`204 ms` con `ALGORA_BRIDGE_HOST_BIN`; se omite dentro de `git archive` sin binario compilado) |
| Extensión MV3 (E2E navegadores reales) | `popup-ui.spec.mjs`, `codemirror3-contract.spec.mjs` (CM1–CM12), `bridge-mv3.spec.mjs` (S1–S9, S8, CM 3.18.1) | **OK en Playwright Chromium y Brave Browser** |
| Escritorio Python | `python3 -m unittest discover -s desktop -v` | **68/68 OK** (`2` omitidas) |
| Runner aislado (estáticas/unitarias) | `python3 -m unittest discover -s runner -v` | **OK** |
| Rust (`algora-policy` + `algora-bridge-host`) | `cargo test --manifest-path desktop/tauri/Cargo.toml -p algora-policy -p algora-bridge-host --offline --locked` | **8/8 + 4/4 OK** |
| Repositorio y registro de mutantes | `publication.py`, `test_verify_mutants.py`, `test_g2.py`, `verify-mutants.py --preflight-only` | `publication.py` **0 errores** · **48/48 OK** · preflight **126/126** |

## 2. Verificación adversarial sobre fronteras B1–B6

| Frontera | Propiedad adversarial verificada | Evidencia |
|---|---|---|
| **B1 — UI web embebida ↔ capa de escritorio** | `parse_allowed_origin` rechaza rutas/hashes/IPs ajenas (`rc=2` verificado al pasar `#/reto/116`); allowlist externa `https://` puerto 443; Snap `/snap/bin` exacto | `algora-policy` (`8/8`), `test_autonomous_shell.py`, `M121–M124` |
| **B2 — Ventana Algora ↔ servicios loopback / Backend** | `Origin: http://evil.example` → `403`; `PUT` sin `X-RetoLab` → `403`; `browserId` inválido → `400`; `X-Workspace-Generation` obsoleto → `409` sin revocar ni escribir disco | `DesktopBrowserIntegrationTest` (PG17 real), `DesktopBrowserApiTest` |
| **B3 — Extensión MV3 ↔ host Native Messaging** | `HELLO` sin restricción de extensión falla cerrado; `BRIDGE_READY` con puerto distinto (`19999` vs `18741`) rechazado sin auto-pair; `manual_revoke` serializado con `PAIRING_KEY` y persistente; `native_messaging.py` rechaza IDs inválidos y binarios inseguros/symlinks | `native-messaging-lifecycle.test.mjs`, `test_native_messaging.py`, `M117–M120`, `M125` |
| **B4 — Host Native Messaging ↔ Backend (`bridge.sock` `0600`)** | Límite atómico `activeConnections <= 16` pre-auth + post-auth; token en tiempo constante (`MessageDigest.isEqual`); permisos `0700`/`0600` y `SO_PEERCRED`; `protocolVersion` entero estricto; `activePairId` caducidad/epoch notifica `EXPIRED` / `REVOKED:judge_epoch_changed`; `SESSION_REVOKED` protegido frente a ráfagas `WAKE_PENDING` | `BridgeControlSocketServerTest`, `JudgeBridgeSecurityTest`, `algora-bridge-host` (`4/4`), `M114–M115`, `M126` |
| **B5 — Extensión MV3 ↔ DOM no confiable de `aceptaelreto.com`** | Integridad SHA-256 estricta sobre CodeMirror 3.18.1, envío exclusivamente bajo acción expresa, cero consultas WS (`lookup=false`), cero recibos (`receipt=false`), G2-B desactivada | `codemirror3-contract.spec.mjs`, `bridge-mv3.spec.mjs`, `M1–M110` |
| **B6 — Artefactos de distribución / estado privado local ↔ entorno del usuario** | Primera selección no activa `manuallyRevoked`; cambio de navegador revoca sesión, aísla `PREPARED -> CANCELED` en PG17 y emite `SESSION_REVOKED`; archivos `0600` y fail-closed ante symlink/hardlink/permisos inseguros/JSON corrupto o fallo al persistir revocación | `DesktopBrowserIntegrationTest`, `DesktopBrowserServiceTest`, `JudgeBridgeSecurityTest`, `M111–M113`, `M116` |

## 3. Registro y ampliación de mutation testing (`M1–M126`)

Se preservan íntegramente los **`110` mutantes históricos (`M1–M110`)** con patrones únicos 1:1 y se añaden **`16` mutantes dirigidos (`M111–M126`)** cubriendo la nueva capa de escritorio autónomo y Native Messaging:

- `extract_archive()` incluye ahora `desktop/` y `LICENSE` además de `backend/`, `extension/` y `scripts/`.
- `_resolve_command_test_file()` admite manifiestos `.toml` y comandos `unittest discover -s <dir> -p <archivo>`.
- `classify_non_maven_result()` clasifica ejecuciones `cargo` de forma fail-closed: `returncode == 0` → `SURVIVED`; errores de compilación (`error[E...]`, `error: could not compile`, `error: aborting due to`) → `INFRA_ERROR`; únicamente `returncode == 101` con `test result: FAILED.` y `assertion .*failed` / `assert_eq` / `assert_ne` cuenta como `DETECTED`.

### 3.1. Nuevos mutantes `M111–M126`

| ID | Archivo objetivo | Propiedad evaluada | Suite / Prueba objetivo |
|---|---|---|---|
| `M111-desktop-browser-revoke-before-switch` | `backend/src/main/java/es/retolab/DesktopBrowserService.java` | Revoca la sesión activa antes de persistir el cambio de navegador | `DesktopBrowserServiceTest#selectPersistsPrivatelyRevokesPreviousSessionAndDetectsSelectedMissingWithoutFallback` |
| `M112-desktop-browser-private-perms-check` | `backend/src/main/java/es/retolab/DesktopBrowserService.java` | Ignora `desktop-browser.json` con permisos o enlaces inseguros | `DesktopBrowserServiceTest#wizardStatePersistsAndCorruptOrSymlinkConfigFailsClosed` |
| `M113-desktop-browser-selected-missing-no-fallback` | `backend/src/main/java/es/retolab/DesktopBrowserService.java` | Expone `selectedMissing=true` sin fallback silencioso | `DesktopBrowserServiceTest#selectPersistsPrivatelyRevokesPreviousSessionAndDetectsSelectedMissingWithoutFallback` |
| `M114-bridge-ctl-max-clients-preauth` | `backend/src/main/java/es/retolab/BridgeControlSocketServer.java` | Aplica el límite atómico `MAX_CLIENTS` antes de crear hilo (conservando `incrementAndGet()`) | `BridgeControlSocketServerTest#enforcesMaxClientsPreAuthAndStrictProtocolVersionAndPing` |
| `M115-bridge-ctl-token-auth-check` | `backend/src/main/java/es/retolab/BridgeControlSocketServer.java` | Rechaza tokens inválidos en la autenticación del socket Unix | `BridgeControlSocketServerTest#bindsPrivateSocketAuthenticatesTokenAndBroadcastsEvents` |
| `M116-bridge-persistent-revoke-fail-closed-load` | `backend/src/main/java/es/retolab/JudgeBridgeSecurity.java` | Falla cerrado (`manuallyRevoked=true`) si `configDir` es inseguro o symlink | `JudgeBridgeSecurityTest#manualRevocationPersistsAcrossRestartAndTamperedStateFailsClosed` |
| `M117-nm-sw-bridge-port-mismatch-gate` | `extension/src/service_worker.js` | Rechaza `BRIDGE_READY` si `bridgePort` no coincide | `extension/tests/native-messaging-lifecycle.test.mjs` |
| `M118-nm-sw-manual-revoke-blocks-autopair` | `extension/src/service_worker.js` | `SESSION_REVOKED(manual_revoke|extension_unlink)` bloquea `auto-pair` | `extension/tests/native-messaging-lifecycle.test.mjs` |
| `M119-nm-manifest-reject-invalid-ext-id` | `desktop/native_messaging.py` | Rechaza IDs de extensión fuera de `^[a-p]{32}$` | `unittest discover -s desktop -p test_native_messaging.py` |
| `M120-nm-manifest-reject-unsafe-host-binary` | `desktop/native_messaging.py` | Rechaza binario de host no regular (FIFO/directorio `0700`) o symlink | `unittest discover -s desktop -p test_native_messaging.py` |
| `M121-tauri-policy-external-https-only` | `desktop/tauri/crates/algora-policy/src/lib.rs` | Permite únicamente `https://` al delegar enlaces externos | `cargo test -p algora-policy --offline --locked` |
| `M122-tauri-policy-external-host-allowlist` | `desktop/tauri/crates/algora-policy/src/lib.rs` | Exige host incluido en `ALLOWED_EXTERNAL_HOSTS` | `cargo test -p algora-policy --offline --locked` |
| `M123-tauri-policy-snap-wrapper-parent-check` | `desktop/tauri/crates/algora-policy/src/lib.rs` | Exige directorio padre `/snap/bin` en wrapper Snap | `cargo test -p algora-policy --offline --locked` |
| `M124-tauri-policy-internal-origin-port-check` | `desktop/tauri/crates/algora-policy/src/lib.rs` | Exige puerto exacto en la navegación interna | `cargo test -p algora-policy --offline --locked` |
| `M125-nm-host-hello-fail-closed-constraint` | `desktop/tauri/crates/algora-bridge-host/src/lib.rs` | Falla cerrado en `HELLO` sin restricción de extensión | `cargo test -p algora-bridge-host --offline --locked` |
| `M126-nm-host-socket-private-perms-check` | `desktop/tauri/crates/algora-bridge-host/src/ipc.rs` | Rechaza socket Unix con permisos distintos de `0600` | `cargo test -p algora-bridge-host --offline --locked` |

### 3.2. Resultado global

- **Preflight actual:** `126 active, 0 equivalent, sequence 1..126, 126/126 unique patterns`.
- **Ejecución completa `verify-mutants.py` sobre `f5aea0598ba8510c9e20729547eb0178b654f0c3` (duración `27m 59s`, `git archive HEAD` limpio):**
  `SUMMARY: 126/126 mutantes activos detectados (0 equivalentes documentados) sobre f5aea0598ba8510c9e20729547eb0178b654f0c3`
  - `BASELINE PASS`: 12 suites Maven + `pairing-lock` + `protocol` + `native-messaging-lifecycle` + `g2a-plus-verdict(--dom-only)` + `test_g2` + `codemirror3-contract` + `test_native_messaging` + `test_autonomous_shell` + `cargo(policy,bridge-host)`.
  - `0` supervivientes, `0` errores de infraestructura, `0` errores de compilación contados como detección.
  - Los `16` nuevos mutantes (`M111–M126`, incluidos los `6` mutantes Rust `cargo test --offline --locked`) fueron detectados mediante fallo de aserción verificable.

## 4. Limitaciones explícitas

- `lookup=false`, `receipt=false` y G2-B permanecen desactivados (`#136` abierta).
- La prueba manual interactiva con el lector de pantalla Orca (`50.3`) y la certificación en sistemas operativos Windows/macOS reales siguen pendientes.
