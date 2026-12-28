# Procedimientos de actualización, backup, restauración y rollback hacia Algora v1.2.0

> **Estado:** Preparación de certificación sobre el candidato `23dc7fd` (`NO-GO` hasta acreditar G1, titularidad, G2 y G3). No sustituye las notas de publicación finales.

---

## 1. Matriz de versiones publicadas y esquemas Flyway

| Versión publicada | Artefactos publicados | SHA-256 oficial | Esquema Flyway | Formato copia JSON | Vías hacia v1.2.0 (V23) |
|---|---|---|---|---|---|
| **`v1.0.0`** | `algora-1.0.0.tar.gz` (solo tarball) | `51e23c5ce3db90a148184a649792a92dc996b98179acc1ad71661968a9d21dc9` | **V18** | v5 | Tarball → Tarball (in-place V18→V23 o JSON); Tarball → ZIP portátil (mediante exportación/restauración JSON). |
| **`v1.1.0`** | `algora-1.1.0.tar.gz` + `algora-1.1.0-linux-x86_64.zip` | Tarball: `f55f8ec5f2048611900b5273f59593d6ae8fbfc1246a21a9103829f3db0cb0b2`<br>ZIP: `519d1cc472a38cd9a949f3b151b8daf45b674b8afe4d2b80da435d4f15de7332` | **V18** | v5 | Tarball → Tarball (in-place V18→V23 o JSON); ZIP → ZIP mediante `bash Algora.command update`. |
| **`v1.1.1`** | `algora-1.1.1.tar.gz` + `algora-1.1.1-linux-x86_64.zip` | Tarball: `8c8a3b1e3e14b6715d426dd3853689249ef05c184babfc959be50097bc5fd83c`<br>ZIP: `9e3cc2a16553b029d28da5a90a822978fc752622f801576c2d1497e76673bf10` | **V19** (`close_fingerprint_v1`) | v5 | Tarball → Tarball (in-place V19→V23 conservando `close_fingerprint_v1`); ZIP → ZIP mediante `bash Algora.command update`. |
| **`v1.2.0` (candidato `23dc7fd`)** | Tarball + ZIP portátil + ZIP extensión MV3 (nativo/portátil) | Ver [certificacion-v1.2.0.md](certificacion-v1.2.0.md) | **V23** (`V20`–`V23`) | v5 / **v6** (cuando existe `judge_link`) | — |

---

## 2. Backup obligatorio previo a cualquier actualización (todas las versiones)

Antes de actualizar desde `v1.0.0`, `v1.1.0` o `v1.1.1`, realiza **ambos** respaldos y guárdalos fuera del directorio de instalación y fuera del repositorio Git:

1. **Exportación lógica JSON desde Ajustes (o `GET /api/v1/backup`):**
   - Guarda `algora-copia-<versión>-<fecha>.json` con permisos `0600` y su suma `sha256sum`.
   - **Nota crítica de compatibilidad entre versiones:**
     - `v1.0.0`, `v1.1.0` y `v1.1.1` solo leen copias JSON hasta **versión 5**.
     - `v1.2.0` lee copias v1–v6 y exporta **versión 6** en cuanto existen filas en `judge_link` (excluyendo `imported_history`, `judge_profile`, `judge_intent`, `judge_poll_scope`, `judge_request_gate`, `judge_submission_budget`, tokens y credenciales).
     - Por tanto, **conserva siempre la copia JSON tomada ANTES de migrar** si prevés un posible rollback a `v1.0.0`/`v1.1.0`/`v1.1.1`.
     - En **`v1.1.1`**, conserva igualmente la copia original: reexportarla con `v1.0.0` o `v1.1.0` eliminaría `close_fingerprint_v1`.
2. **Volcado binario de PostgreSQL (`pg_dump -Fc`):**
   ```bash
   # Detener primero el backend/servicio de Algora para evitar escrituras en vuelo
   pg_dump -h 127.0.0.1 -p <puerto_pg> -U <usuario> -Fc <base> > algora-pre-v1.2.0.dump
   chmod 600 algora-pre-v1.2.0.dump
   sha256sum algora-pre-v1.2.0.dump > algora-pre-v1.2.0.dump.sha256
   ```
3. **Conservar binarios anteriores y configuración local:** guarda aparte el `.env` (contiene secretos locales que **no** se exportan en el JSON) y el tarball/ZIP exacto de la versión de origen.
4. **Probar el respaldo antes de tocar producción:** valida la restauración del JSON en una base PostgreSQL 17 desechable vacía antes de migrar la instancia real.

---

## 3. Procedimiento de actualización

### 3.1 Instalación nativa (`tar.gz`) desde `v1.0.0`, `v1.1.0` o `v1.1.1`

1. Cierra todas las pestañas de Algora y detén el proceso antiguo (backend, frontend y runner). **Nunca** arranques dos versiones a la vez sobre la misma base ni con el proceso anterior activo (requisito explícito de V23).
2. Verifica la integridad del nuevo tarball antes de descomprimir en una carpeta **nueva**:
   ```bash
   sha256sum -c SHA256SUMS
   tar -xzf algora-<versión>.tar.gz -C <carpeta_nueva>
   cd <carpeta_nueva>/algora-<versión>
   sha256sum -c SHA256SUMS
   ```
3. **Opción A — Actualización directa in-place (conserva `generation`):**
   - Mantén el volumen/base PostgreSQL 17 existente (ya respaldado con `pg_dump -Fc` y JSON).
   - Arranca el nuevo binario apuntando a esa base, con `retolab.judge.bridge-enabled=false` y `retolab.judge.lookup-enabled=false` (valores por defecto).
   - Flyway aplicará `V19`–`V23` (desde `v1.0.0`/`v1.1.0`) o `V20`–`V23` (desde `v1.1.1`).
4. **Opción B — Instalación limpia + restauración JSON (renueva `generation`):**
   - Crea un proyecto Compose/base PostgreSQL 17 nueva con puertos libres.
   - Arranca `v1.2.0` sobre la base vacía e importa la copia JSON previa desde Ajustes (`POST /api/v1/backup`).
5. **Verificación posterior obligatoria:**
   - `SELECT max(version::int), bool_and(success) FROM flyway_schema_history;` → **`23|t`**.
   - `GET /api/v1/services` → `judge.manual=true`, `judge.lookup=false`, `judge.assist=false`, `runner.profiles=["C","CPP","JAVA"]`.
   - Comprobar borradores (Java/C/C++), revisiones, resultados oficiales, sesiones (incluidas pausadas), observaciones de aprendizaje, preferencias y recomendaciones.
   - Si se migró desde `v1.1.1`, comprobar que `close_fingerprint_v1` sigue presente en `official_result`.

### 3.2 Instalación portátil (`ZIP` en VM Linux x86-64) desde `v1.1.0` o `v1.1.1`

> `v1.0.0` se distribuyó solo como tarball: para migrar de `v1.0.0` al ZIP portátil, instala `v1.2.0` en una VM nueva y restaura la copia JSON exportada desde `v1.0.0`.

1. Exporta una copia JSON previa desde Ajustes y guárdala en el anfitrión fuera de `~/.algora`.
2. Cierra las pestañas y asegúrate de tener espacio libre suficiente en la VM para otra copia completa de la base, el volcado y WAL de PostgreSQL.
3. Descomprime el nuevo ZIP en una carpeta nueva, verifica su suma SHA-256 y ejecuta:
   ```bash
   grep '  algora-<versión>-linux-x86_64.zip$' SHA256SUMS | sha256sum -c -
   unzip algora-<versión>-linux-x86_64.zip -d algora-v1.2.0-vm
   cd algora-v1.2.0-vm
   bash Algora.command update
   ```
4. Qué hace internamente `scripts/portable/activate.py`:
   - Detiene `algora.service`, crea `/opt/algora/backup-<id>.dump` (permisos `0600`) y su `.sha256`.
   - Restaura el volcado en una base provisional (`algora_stage_<id>`), contrasta versión de esquema, generación y contenido completo de tablas.
   - Intercambia los nombres de base en una única transacción (dejando la original intacta como `algora_saved_<id>`).
   - Ejecuta Flyway (`→ V23`) sobre la copia, arranca el nuevo servicio y verifica salud, perfiles y generación antes de confirmar.

---

## 4. Procedimiento de restauración y rollback

> **Regla de oro:** **NUNCA** arranques un binario de `v1.0.0`, `v1.1.0` o `v1.1.1` contra una base ya migrada a V23.

### 4.1 Rollback nativo (`tar.gz` → `v1.0.0`, `v1.1.0` o `v1.1.1`)

1. Detén por completo `v1.2.0` (backend, frontend y runner).
2. Verifica la integridad del volcado previo:
   ```bash
   sha256sum -c algora-pre-v1.2.0.dump.sha256
   ```
3. Crea una base PostgreSQL 17 limpia (conservando aparte la base V23 fallida para diagnóstico):
   ```bash
   createdb -h 127.0.0.1 -p <puerto_pg> -U <usuario> algora_rollback
   pg_restore -h 127.0.0.1 -p <puerto_pg> -U <usuario> --exit-on-error -d algora_rollback algora-pre-v1.2.0.dump
   ```
4. Arranca el tarball de la versión anterior (`v1.0.0`, `v1.1.0` o `v1.1.1`) apuntando a `algora_rollback` (o renombrándola tras apartar la V23).
5. **Alternativa mediante copia JSON previa:** si solo conservas el JSON previo (v5), arranca la versión anterior sobre una base vacía e impórtalo vía Ajustes (`POST /api/v1/backup`).
6. Verifica `SELECT max(version::int), bool_and(success) FROM flyway_schema_history;` → **`18|t`** (`v1.0.0`/`v1.1.0`) o **`19|t`** (`v1.1.1`), misma `generation` (si se usó `pg_restore`), borradores, resultados y estado adaptativo.

### 4.2 Rollback portátil (`ZIP` con `activate.py`)

- **Fallo automático recuperado:** si falla el volcado, la restauración previa, la migración Flyway o la comprobación de salud/generación, `activate.py` devuelve automáticamente `algora_saved_<id>` al nombre `algora`, aparta la fallida como `algora_failed_<id>`, restaura el enlace `current` al binario anterior y verifica identidad, versión (`18` o `19`), servicio y generación antes de anunciar «Se recuperó la instalación anterior». El comando `update` sigue devolviendo código de error no nulo para alertar al operador.
- **Estado «Recuperación pendiente» (corte brusco / fallo de restauración o arranque):**
  1. **NO** ejecutes `start` ni `uninstall` ni borres `/opt/algora/pending`, los directorios de versiones ni los volcados `backup-*.dump`.
  2. Inspecciona espacio en disco, estado de PostgreSQL y `journalctl -u algora` dentro del invitado.
  3. Ejecuta de nuevo `bash Algora.command update` desde la misma carpeta del ZIP: al detectar `/opt/algora/pending`, esa ejecución **solo** completa la recuperación a la versión anterior.
  4. Verifica tus datos antes de intentar una nueva actualización.

---

## 5. Verificación automatizada reproducible y hallazgos previos a release

El script [`scripts/cert/verify-upgrades-and-rollbacks.py`](../scripts/cert/verify-upgrades-and-rollbacks.py) reproduce de forma desatendida y verificada con SHA-256 oficial toda la matriz (`v1.0.0` V18, `v1.1.0` V18 y `v1.1.1` V19 → `V23`, más roundtrip de Backup v6):

```bash
python3 -Bu scripts/cert/verify-upgrades-and-rollbacks.py \
  --candidate .retolab/g2/pkg-verify/entrega/algora-1.2.0-rc.0.tar.gz
```

### Hallazgos previos a la PR de release (detectados sin modificar `23dc7fd`)
1. **`scripts/tests/portable_rollback.py` y `.github/workflows/release.yml` (en `23dc7fd`):** la matriz `rollback` solo contempla `['1.0.0', '1.1.0']` y `portable_rollback.py` compara contra la versión Flyway fija `18`. Para cubrir `v1.1.1` (V19) en la futura PR de release habrá que añadir `1.1.1` y parametrizar la versión esperada de origen (`18` para `1.0.0`/`1.1.0`, `19` para `1.1.1`).
2. **`scripts/ci/candidate.py` (en `23dc7fd`, línea 76):** `failed_upgrade()` comprueba `[[ $version == 19 ]]` fijo de `v1.1.1` en lugar de derivar `V23`, lo que provocó el fallo del aserto del arnés en el job `Invitado real` del run `52151041747` pese a que el rollback real de `activate.py` funcionó y recuperó la instalación anterior. Debe actualizarse a derivación dinámica de la versión candidata en la PR de release.
