# Preparación de certificación final — Algora v1.2.0

> **Veredicto actual: `NO-GO` para activación externa, fusión y publicación de `v1.2.0`.**
> - **G0:** ratificada expresamente por el propietario (26-12-2026).
> - **G1:** **PENDIENTE** hasta acreditar permiso auténtico del operador (procedencia, alcances, cuotas, vigencia y revocación).
> - **Fuente legítima de titularidad (`JudgeOwnership`):** **PENDIENTE** (ver [titularidad-y-autorizacion-g1.md](titularidad-y-autorizacion-g1.md)).
> - **G2 real y G3 independiente:** **PENDIENTES**.
> - **Candidato acumulado evaluado (intacto, sin modificar):** rama `fix/history-and-session-regressions` (PR #153), SHA `23dc7fd3027b626b41e803b19959740accad7d86`.
> - **Aislamiento:** cero contacto con `aceptaelreto.com`, cero fusiones de PR, cero publicación y cero interferencia con la auditoría independiente de Astra sobre #153 ni con el laboratorio V22 ni con la instalación personal.

---

## 1. Ejecución reproducible de CI completa sobre el candidato acumulado (sin fusionar PRs)

El script [`scripts/cert/run-candidate-ci.sh`](../scripts/cert/run-candidate-ci.sh) valida la rama remota (y opcionalmente el SHA exacto con `--expected-sha`) y dispara mediante `workflow_dispatch` los flujos oficiales de GitHub Actions **sin fusionar ni alterar ninguna PR**. Por defecto apunta a `docs/v120-audit2-closure-and-dossier`; para reproducir las ejecuciones históricas sobre `#153` (`23dc7fd3027b626b41e803b19959740accad7d86`, base de `#154` y `#155`), indica explícitamente `--ref` y `--expected-sha`:

```bash
bash scripts/cert/run-candidate-ci.sh \
  --ref fix/history-and-session-regressions \
  --expected-sha 23dc7fd3027b626b41e803b19959740accad7d86 \
  --with-release 1.2.0-rc.0
# Inspección determinista de cualquier ejecución existente:
bash scripts/cert/run-candidate-ci.sh --inspect 52151025364
bash scripts/cert/run-candidate-ci.sh --inspect 52151041747
```

### Evidencia en GitHub Actions sobre `23dc7fd3027b626b41e803b19959740accad7d86`

#### 1.1 Algora CI (`ci.yml`) — Run `52151025364` (**7/7 `success`**)
- **URL:** https://github.com/ifonlob/Algora/actions/runs/52151025364
- **Evento:** `workflow_dispatch` sobre `fix/history-and-session-regressions` (`23dc7fd3027b626b41e803b19959740accad7d86`)

| Job | Estado | Conclusión |
|---|---|---|
| Backend CI | `completed` | `success` |
| Frontend CI | `completed` | `success` |
| Extensión MV3 | `completed` | `success` |
| Runner Static CI | `completed` | `success` |
| Documentación y seguridad | `completed` | `success` |
| PostgreSQL 17 y Playwright | `completed` | `success` |
| **CI Gate** | `completed` | **`success`** |

#### 1.2 Preparar distribución (`release.yml`, `version=1.2.0-rc.0`, `frozen=false`) — Run `52151041747`
- **URL:** https://github.com/ifonlob/Algora/actions/runs/52151041747
- **Evento:** `workflow_dispatch` sobre `fix/history-and-session-regressions` (`23dc7fd3027b626b41e803b19959740accad7d86`)

| Job | Estado | Conclusión | Observación |
|---|---|---|---|
| `paquete` | `completed` | `success` | Tarball nativo + ZIP portátil + sumas SHA-256 verificadas |
| `Lanzador y web (ubuntu-24.04)` | `completed` | `success` | Lanzador y suite web sobre ZIP Linux x86-64 |
| `PostgreSQL · rollback desde 1.0.0` | `completed` | `success` | Inyección de fallos y recuperación V18↔V23 |
| `PostgreSQL · rollback desde 1.1.0` | `completed` | `success` | Inyección de fallos y recuperación V18↔V23 |
| `Invitado real (ubuntu-24.04)` | `completed` | `failure` | **Defecto histórico del arnés en `23dc7fd` (resuelto en PR #161):** `scripts/ci/candidate.py:76` comprobaba `[[ $version == 19 ]]` (hardcoded de `v1.1.1`) cuando el candidato migró correctamente a **V23**. El rollback de `activate.py` **sí funcionó** («`Se recuperó la instalación anterior: esquema, generación y servicio comprobados`»). |

---

## 2. Laboratorio G2 actualizado a V23 e independiente

- **Worktree dedicado:** independiente del repositorio principal, del laboratorio V22 previo y de la instalación personal (`55432`).
- **Arranque:** `python3 scripts/g2.py prepare && python3 scripts/g2.py start && python3 scripts/g2.py status`.
- **Estado verificado:**
  - Contenedor PostgreSQL 17 Alpine efímero en `tmpfs` con secreto y puerto loopback propios.
  - Esquema Flyway: **`23|t|23`** (`V20` `judge bridge operational`, `V21` `judge bridge links`, `V22` `judge poll scope`, `V23` `judge request budget`).
  - Perfiles Bubblewrap verificados: `['C', 'CPP', 'JAVA']` (OpenJDK 17 headless aislado en `.retolab/g2/java`).
  - Capacidades seguras por defecto: `manual=true`, `lookup=false`, `assist=false`, `RETOLAB_LOAD_SAMPLES=false`, sin importación remota ni IA externa.
  - Base personal (`retolab-db-1`, `127.0.0.1:55432`) y laboratorio V22 intactos.

---

## 3. Navegadores preparados: Google Chrome, Brave y Chromium

Scripts: [`scripts/cert/prepare-browsers.py`](../scripts/cert/prepare-browsers.py) y [`scripts/cert/launch-g2-browser.sh`](../scripts/cert/launch-g2-browser.sh) (perfiles desechables en `.retolab/g2/profiles/<navegador>`, sin `sudo`, sin perfiles personales y con bloqueo explícito contra apertura automática de `aceptaelreto.com`).

| Navegador | Versión verificada | Origen / aislamiento | Arranque aislado | Suites MV3 + contrato real (juez simulado) |
|---|---|---|---|---|
| **Google Chrome Stable** | `Google Chrome 151.0.7922.137` | Paquete APT `151.0.7922.137-1` (SHA-256 `.deb` `e6dabf044cf9cd0279cfe86efa431682c18bfc06d06339ce055aaa87ae871727`), extraído sin `sudo` en `.retolab/g2/chrome`, `ldd` sin librerías faltantes. | `OK` | Las compilaciones comerciales de Google Chrome (137+) desactivan la bandera CLI `--load-extension` (confirmado: `Timeout` esperando `serviceworker` en `bridge-mv3.spec.mjs`). Listo para carga descomprimida manual en `chrome://extensions` (Modo desarrollador) durante G2 autorizado. |
| **Brave Browser** | `Brave Browser 159.1.101.66` | Binario del sistema con perfil temporal aislado (`--user-data-dir`), Shields activo. | `OK` | **`bridge-mv3.spec.mjs` 5/5 + S1–S9 + S8 303 inmediato: PASS** · **`real-bridge-contract.spec.mjs` (Spring Boot + PG17 + MV3, JAVA/C/CPP, CE sin raspado, CHANGED, P2-3, P2-4, BORRAR, Backup v6, UNLINK 204→401, 403 persistente): PASS**. |
| **Playwright Chromium** | `Google Chrome for Testing 160.0.8195.19` | Caché de Playwright con perfil temporal aislado. | `OK` | **`bridge-mv3.spec.mjs` 5/5 + S1–S9 + S8 303 inmediato: PASS** · **`real-bridge-contract.spec.mjs`: PASS**. |

---

## 4. Verificación de empaquetado nativo y portátil

| Artefacto | Comprobación ejecutada | SHA-256 verificado | Resultado |
|---|---|---|---|
| **Tarball nativo (`1.2.0-rc.0`)** | `scripts/prepare-release.sh 1.2.0-rc.0`, `sha256sum -c` externo e interno (41 archivos), `jar tf` (`V20`–`V23`, `taxonomia-v1.json`, `application.yml`). | `bd5705293bcb5e073bafa7701cbb8b12ef87a931802aa0fdbc368641c3c1037f` | **PASS** |
| **ZIP portátiles (6 arquitecturas)** | `python3 scripts/tests/portable.py` (2/2), `scripts/portable/package.py` y `sha256sum -c SHA256SUMS`. | `linux-x86_64`: `9a63d159a5c094a218297e31102e95806e5d2afe6b88d316fc2380711d13797b`<br>`linux-aarch64`: `e8fdc86c81eec4abc9b38ee117fa96ea9a88b762d65605874170a473b113ef90`<br>`macos-x86_64`: `30fd5ecb49dde644fc0dbfd6c3ca00b4d19c1ad7639bd695f2c1ad75dc4657a5`<br>`macos-arm64`: `ccdb9101d83b7a93941ae472c81864dc3995e7fb5091583405482e5c3e86ad0c`<br>`windows-x64`: `23f80fce10bf8c143f7c9cbb064b4a095ba336aa945fd5750509c8242376109a`<br>`windows-arm64`: `d4460a39dcbd05e8e7f0ab4fe65c6e13075aaef234c6a21cc35633110c624899` | **PASS** |
| **Lanzador y web ZIP Linux x86-64** | `python3 scripts/ci/candidate.py host` sobre `algora-1.2.0-rc.0-linux-x86_64.zip`. | `24 passed (47.8s)` | **PASS** |
| **Extensión MV3 determinista (nativo y portátil)** | `./scripts/package-extension.sh` ejecutado dos veces en directorios separados (`diff -u` vacío), sin `tests/`, permisos estrictos `["storage"]` y `host_permissions` `127.0.0.1:8741` / `127.0.0.1:18741`. | Nativo: `16ec1ded12930b3a182c5f9a69cecad662adb3f104ad98151371dbfa9c129795`<br>Portátil: `ea62b585f2abd0dbfe79c3cfb6486abe8b6af52e6026f1b94f453e4ce92d8eb8` | **PASS** |

*Nota de trazabilidad:* en `23dc7fd`, `scripts/prepare-release.sh` y `.github/workflows/release.yml` empaquetaban la aplicación por separado respecto a `scripts/package-extension.sh`. En la rama estabilizada (**PR #161**), `release.yml` incorpora los dos ZIP MV3 deterministas (`native` `:8741` y `portable` `:18741`) y `docs/guia-extension-juez-bridge.md` en el tarball nativo.

---

## 5. Actualización, backup, restauración y rollback desde todas las versiones publicadas

Documentación operativa completa: [procedimientos-actualizacion-v1.2.0.md](procedimientos-actualizacion-v1.2.0.md).
Script reproducible: [`scripts/cert/verify-upgrades-and-rollbacks.py`](../scripts/cert/verify-upgrades-and-rollbacks.py).

| Versión de origen | Esquema origen → destino | Actualización in-place | Restauración JSON en V23 vacía | Rollback nativo (`pg_restore` + JAR antiguo) | Inyección de fallos portátil (`activate.py`, 9 fallos + actualización limpia, volcados `0600`) |
|---|---|---|---|---|---|
| **`v1.0.0`** | V18 → V23 | **PASS** | **PASS** | **PASS** (vuelve a V18) | **PASS** (vuelve a V18; 9/9 volcados `0600` + SHA-256) |
| **`v1.1.0`** | V18 → V23 | **PASS** | **PASS** | **PASS** (vuelve a V18) | **PASS** (vuelve a V18; 9/9 volcados `0600` + SHA-256) |
| **`v1.1.1`** | V19 → V23 | **PASS** (`close_fingerprint_v1` conservado) | **PASS** | **PASS** (vuelve a V19) | **PASS** (vuelve a V19; 9/9 volcados `0600` + SHA-256) |
| **Backup v6 (`v1.2.0`)** | V23 → V23 vacía | — | **PASS** (`version: 6`, `judge_link=1`, sin `imported_history` ni tablas operativas/secretos, modelo adaptativo BKT/Elo idéntico) | — | — |

---

## 6. Titularidad legítima y autorización adicional (G1)

Análisis completo y borrador de adenda (sin enviar): [titularidad-y-autorizacion-g1.md](titularidad-y-autorizacion-g1.md).
- Resume el contrato de `JudgeOwnership` en `23dc7fd`, descarta señales no independientes, evalúa fuentes legítimas con cooperación del operador (recibo firmado / API autenticada acotada por cuenta) frente a opciones inadmisibles (lectura DOM de `submission.php`, consulta previa sin red-cero), y detalla las dos únicas vías si no existe fuente independiente: **Vía A** (G1 ampliada por escrito + enmienda formal de G0) o **Vía B** (`lookup=false` permanente y aplazamiento o enmienda de G0 para `v1.2.0`).

---

## 7. Protocolo interactivo G2 (Java, C y C++ + aprendizaje adaptativo)

Especificación completa: [protocolo-g2-interactivo-v1.2.0.md](protocolo-g2-interactivo-v1.2.0.md).
Script interactivo: [`scripts/cert/g2-interactive.py`](../scripts/cert/g2-interactive.py).
- **Autocomprobación local (`python3 scripts/cert/g2-interactive.py --self-test`):** **PASS**.
  - Verifica detención limpia por **`G1 PENDIENTE`** sin contacto con el juez real.
  - Verifica sobre PostgreSQL 17 desechable con el JAR `23dc7fd` el ciclo completo para **`JAVA`**, **`C`** y **`CPP`**: `0` escrituras en `official_result`/`judge_link`/`learning_observation` antes de `attested: true`, incremento exacto `+1` tras atestación humana y valoración manual FSRS, `binding='DECLARADO'`, Backup v6 limpio y generación de informe anonimizado sin rutas personales ni IDs reales.

---

## 8. Hallazgos bloqueantes antes de fusionar o publicar `v1.2.0`

1. **G1 pendiente:** falta permiso auténtico del operador de ¡Acepta el reto! (procedencia, alcances, cuotas, vigencia y revocación).
2. **Fuente de titularidad pendiente:** `JudgeOwnership` no tiene proveedor de producción en `23dc7fd`; requiere acuerdo con el operador o decisión formal Vía A / Vía B.
3. **G2 real y G3 independiente pendientes:** solo ejecutables tras cerrar los puntos 1 y 2.
4. **Actualización del arnés de distribución (resuelta en PR `#161`, trazada desde `#154` y `#155`, y verificada en `release.yml` [run 52278593308](https://github.com/ifonlob/Algora/actions/runs/52278593308) con `frozen=true`, **6/6 `success`**):**
   - `scripts/ci/candidate.py`: deriva dinámicamente la versión Flyway candidata (`V23`) y parametriza `failed_upgrade`.
   - `scripts/tests/portable_rollback.py` y `.github/workflows/release.yml`: incorporan `1.0.0` (V18), `1.1.0` (V18) y `1.1.1` (V19) en la matriz `rollback` con versiones parametrizadas.
   - `.github/workflows/release.yml` y `scripts/prepare-release.sh`: incorporan los dos ZIP deterministas de la extensión MV3 (`native` `:8741` y `portable` `:18741`) y `docs/guia-extension-juez-bridge.md`.
