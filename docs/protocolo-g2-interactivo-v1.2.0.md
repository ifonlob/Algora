# Protocolo interactivo G2 — Java, C y C++ con envío humano y verificación de aprendizaje adaptativo

> **Estado actual (28-12-2026):** **G0 ratificada** · **G1 acreditada experimentalmente para G2-A (`lookup=false`, 90 días, cota conservadora `2027-03-28`)** · **G2-B bloqueada (`JudgeOwnership` pendiente de acuerdo con el operador; `lookup=false` obligatorio)** · **NO EJECUTAR contra `aceptaelreto.com` sin autorización expresa del propietario para iniciar la Fase 7.**
> Este protocolo opera exclusivamente sobre un laboratorio **V23 aislado** (independiente del laboratorio V22 y de la instalación personal) y perfiles temporales de navegador.

---

## 1. Prerrequisitos obligatorios (puertas de parada)

| Puerta | Requisito verificable | Acción si falla |
|---|---|---|
| **G0** | Ratificación expresa del propietario (26-12-2026): `D+` independiente, cero autoenvío, `binding=DECLARADO`, sin auto-FSRS. | Detener (`NO-GO`). |
| **G1 (G2-A experimental)** | Respuesta oficial del operador recibida el `28-12-2026` (`https://aceptaelreto.com/doc/contact.php`): autorrelleno tras acción expresa, envío manual, captura pasiva de ID, almacenamiento local privado, CE solo directo; cuentas propias en Chrome, Chromium y Brave para Java, C y C++; vigencia inicial 90 días (`<= 2027-03-28`) y revocable. | **Detener (`G1 NO VIGENTE / REVOCADA`).** Mantener `bridge-enabled=false` y `lookup-enabled=false`. |
| **Titularidad (solo G2-B)** | **Bloqueada por el operador hasta acuerdo conjunto de `JudgeOwnership`.** Para **G2-A** se opera estrictamente en modo sin WS (**`lookup=false`**). | Mantener `lookup=false` (prohibido activar WS). |
| **Laboratorio V23** | Worktree independiente (`flyway_schema_history` = **`23|t`**), PG17 desechable en `tmpfs`, `RETOLAB_LOAD_SAMPLES=false`, `profiles=["C","CPP","JAVA"]`, puerto distinto de `55432` y separado del laboratorio V22 y de la instalación personal. | No ejecutar sobre instancias personales ni V22. |
| **Navegadores aislados** | **Google Chrome Stable** (aislado en `.retolab/g2/chrome`), **Brave Browser** (con **Shields activo**) y **Playwright Chromium**, cada uno con `--user-data-dir` temporal propio. | Ejecutar `python3 scripts/cert/prepare-browsers.py`. |

---

## 2. Arranque del laboratorio y navegadores aislados

1. Comprobar los tres navegadores y las sumas SHA-256 de la extensión MV3 (`native` para puerto `8741`, `portable` para puerto `18741`):
   ```bash
   python3 scripts/cert/prepare-browsers.py --status
   (cd .retolab/g2/extension && sha256sum -c SHA256SUMS)
   ```
2. Abrir cada navegador **exclusivamente** con perfil temporal aislado (nunca abre `aceptaelreto.com` automáticamente), cargar la extensión descomprimida y anotar su ID de 32 letras (`[a-p]{32}`):
   ```bash
   bash scripts/cert/launch-g2-browser.sh chrome --reset-profile
   bash scripts/cert/launch-g2-browser.sh brave --reset-profile
   bash scripts/cert/launch-g2-browser.sh chromium --reset-profile
   ```
   - **Nota sobre Google Chrome Stable (151+):** Chrome con marca comercial ignora la bandera CLI `--load-extension`, por lo que la extensión se carga manualmente en `chrome://extensions` → activar **Modo de desarrollador** → **Cargar descomprimida** sobre la carpeta descomprimida del ZIP correspondiente al puerto del laboratorio. Anotar el ID de 32 letras asignado en cada navegador.
   - **Nota sobre Brave:** mantener **Brave Shields activo** sin desactivarlo ni añadir excepciones para el juez.
3. Arrancar el laboratorio V23 en modo offline por defecto (`assist=false`, `lookup=false`) o, **únicamente cuando el propietario autorice las pruebas interactivas G2-A**, con la modalidad explícita `--assist` (que exige manifiesto G1 vigente y no revocado e IDs de extensión de 32 letras, manteniendo **`lookup=false`**):
   ```bash
   # Modo seguro por defecto (offline, assist=false, lookup=false):
   python3 scripts/g2.py start
   python3 scripts/g2.py status

   # Modo G2-A experimental (solo tras integrar la PR de scripts/g2.py y con autorización del propietario):
   python3 scripts/g2.py start --assist --g1-auth .retolab/g2/g1-auth.json --extension-id <id32_chrome> --extension-id <id32_brave>
   python3 scripts/g2.py status

   # Revocación y parada inmediata ante incidente o finalización:
   python3 scripts/g2.py revoke --g1-auth .retolab/g2/g1-auth.json --reason "<motivo_anonimizado>"
   ```

---

## 3. Ejecución del asistente interactivo (`scripts/cert/g2-interactive.py`)

```bash
# Modo interactivo (solo tras acreditar G1; se detiene limpiamente si G1 sigue pendiente):
python3 scripts/cert/g2-interactive.py --out evidencia-g2-anonimizada.md

# Autocomprobación local offline (sin juez real, verifica bloqueo G1 e invariantes JAVA/C/CPP en PG17 efímero):
python3 scripts/cert/g2-interactive.py --self-test
```

---

## 4. Matriz operativa por navegador y lenguaje (`JAVA`, `C`, `CPP`)

Para cada navegador (**Google Chrome**, **Brave con Shields activo**, **Chromium**) repetir los pasos siguientes con un **problema propio permitido** para **`JAVA`**, **`C`** y **`CPP`**:

| Fase | Acción humana / comprobación | Evidencia / aserción obligatoria |
|---|---|---|
| **0. Emparejamiento** | Ajustes → Juez oficial → generar código (90 s) → popup MV3 → `Vinculada` → volver a Ajustes sin recargar. | Ajustes pasa a `Emparejada`, código retirado, botón desvincular visible, sin errores de Shields en `127.0.0.1`. |
| **1. Ejecución local** | Abrir sesión práctica activa sobre el problema permitido en Algora y ejecutar la solución en el runner Bubblewrap para `JAVA`, `C` o `CPP`. | Compilación y ejecución local OK (`C`/`CPP`/`JAVA`) y revisión creada. |
| **2. Preparación `BRIDGE` y selectores `send.php`** | Preparar intento `BRIDGE` ligado a la sesión activa; abrir manualmente `/problem/send.php?id=<n>` autenticado por el propio usuario. | Inspeccionar estructura anonimizada: número de `<textarea>` (código/comentario), `<input type="file">`, valores/textos exactos de `<select>` para Java, C y C++ (comprobando si existen variantes múltiples como `C++11`/`C++17`), campos ocultos `problem`/`id`, dominio (`aceptaelreto.com` vs `www.`). |
| **3. Precarga sin autoenvío** | Pulsar «Preparar formulario en esta pestaña» en el popup MV3. | `submitCount = 0`, código y lenguaje exactos, SHA-256 coincidente, archivo adjunto y comentario intactos (`FILE_INPUT_OCCUPIED` / `CHANGED` si se modifican). |
| **4. Envío humano único** | El usuario revisa su código y pulsa **Enviar** manualmente **una sola vez**. | Redirección exacta a `/problem/submission.php?id=<num>` (sin fragmentos ni parámetros espurios; sin activación en `/statistics/submissions.php`). |
| **5. Invariante pre-atestación (`INV-04`/`INV-15`)** | Antes de confirmar en Algora, `g2-interactive.py` consulta en solo lectura PostgreSQL V23. | **Δ `official_result = 0`**, **Δ `judge_link = 0`**, **Δ `learning_observation = 0`**. Si WS está autorizado y activo, contrastar `num`, `user.id`, `problem.num`, `language`, `result`, unidades reales de `executionTime`/`memoryUsed`, `ranking`, `submissionDate` y cero recargas en `CE`/`RTE`. |
| **6. Atestación humana y valoración FSRS** | En Algora, marcar explícitamente la atestación humana (`attested: true`), confirmar el veredicto (`AC` o no-`AC` / `CE` vía enlace directo sin raspar HTML) y elegir manualmente la valoración de repaso FSRS. | Ninguna valoración FSRS se genera automáticamente; `binding = 'DECLARADO'`. |
| **7. Verificación de aprendizaje adaptativo** | `g2-interactive.py` ejecuta las consultas de la §5 contra la API y PostgreSQL V23 locales. | **Δ `official_result = +1`**, **Δ `judge_link = +1`** (`channel='BRIDGE'`, `binding='DECLARADO'`, lenguaje exacto `JAVA`/`C`/`CPP`), **Δ `learning_observation = +1`** (sin duplicados), sesión práctica coherente, `/progress` y `/recommendations` actualizados, y `GET /api/v1/backup` v6 válido sin secretos ni tablas operativas. |
| **8. Estados negativos y fallback `D+`** | Probar `LOGIN_REQUIRED`, `UNKNOWN_FORM`, edición posterior (`CHANGED`), desvinculación (`204 → 401`) y confirmación manual completa en `D+`. | Fallback limpio a `D+` sin acceso residual del puente. |

---

## 5. Consultas locales de verificación adaptativa (solo lectura)

```sql
-- 1. Integridad Flyway V23
SELECT max(version::int), bool_and(success) FROM flyway_schema_history;

-- 2. Conteos antes y después de cada lenguaje (JAVA / C / CPP)
SELECT
  (SELECT count(*) FROM official_result)      AS official_result,
  (SELECT count(*) FROM judge_link)           AS judge_link,
  (SELECT count(*) FROM practice_session)     AS practice_session,
  (SELECT count(*) FROM learning_observation) AS learning_observation,
  (SELECT count(*) FROM bkt_shadow_snapshot)  AS bkt_shadow,
  (SELECT count(*) FROM elo_shadow_snapshot)           AS elo_shadow_snapshot,
  (SELECT count(*) FROM fsrs_shadow_snapshot) AS fsrs_shadow,
  (SELECT count(*) FROM elo_anchor)           AS elo_anchor;

-- 3. Último enlace confirmado (sin datos personales)
SELECT problem_id, language, channel, remote_evidence, binding, verdict
FROM judge_link
ORDER BY observed_at DESC NULLS LAST, official_result_id DESC
LIMIT 5;

-- 4. Estado de cuota y bloqueo global sin identificadores
SELECT stopped, http_status, blocked_until, reason FROM judge_poll_scope;
SELECT ticket IS NOT NULL AS ocupado, reserved_at, next_ws_at, next_catalog_at FROM judge_request_gate;
```

---

## 6. Reglas estrictas de parada inmediata

Detener el ensayo inmediatamente, **preservar la base de datos y los registros** (sin reintentar, sin reiniciar el contenedor para eludir cuotas y sin relajar Shields) si ocurre cualquiera de estos eventos:
- Respuesta HTTP `403` o `429` del juez (`judge_poll_scope.stopped = true`).
- Aparición de reto anti-bot / CAPTCHA (`CHALLENGE_DETECTED`).
- Discrepancia de titularidad (`user.id`, `problem.num` o `language`).
- Formulario ambiguo o no reconocido (`UNKNOWN_FORM` / `AMBIGUOUS_LANGUAGE_OPTION`).
- Cualquier escritura en `official_result` o `learning_observation` antes de `attested: true`.

---

## 7. Plantilla de evidencia anonimizada (sin PII ni secretos)

> No incluir nunca cookies, tokens bearer, códigos de emparejamiento, credenciales, rutas locales de usuario, nombres/nicks, avatares ni IDs reales de envío sin sustituir por `<ID_ANON>`.

```markdown
| Navegador | Lenguaje | Envío humano | Pre-atestación (0 escrituras) | Δ `official_result` | Δ `judge_link` | Δ `learning_observation` | Backup v6 limpio | Resultado |
|---|---|---|---|---|---|---|---|---|
| Google Chrome (aislado) | `JAVA` | Confirmado (1 envío manual) | OK | +1 | +1 | +1 | v6 | PASS |
| Google Chrome (aislado) | `C` | Confirmado (1 envío manual) | OK | +1 | +1 | +1 | v6 | PASS |
| Google Chrome (aislado) | `CPP` | Confirmado (1 envío manual) | OK | +1 | +1 | +1 | v6 | PASS |
| Brave Browser (Shields activo) | `JAVA` | Confirmado (1 envío manual) | OK | +1 | +1 | +1 | v6 | PASS |
| Brave Browser (Shields activo) | `C` | Confirmado (1 envío manual) | OK | +1 | +1 | +1 | v6 | PASS |
| Brave Browser (Shields activo) | `CPP` | Confirmado (1 envío manual) | OK | +1 | +1 | +1 | v6 | PASS |
| Playwright Chromium | `JAVA` | Confirmado (1 envío manual) | OK | +1 | +1 | +1 | v6 | PASS |
| Playwright Chromium | `C` | Confirmado (1 envío manual) | OK | +1 | +1 | +1 | v6 | PASS |
| Playwright Chromium | `CPP` | Confirmado (1 envío manual) | OK | +1 | +1 | +1 | v6 | PASS |
```
