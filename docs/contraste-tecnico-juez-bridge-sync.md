# Contraste técnico diferencial: *AceptaElReto Sync v2.0* vs *Algora Judge Bridge J-08*

> **Estado: `NO-GO` para activación en producción y publicación de `v1.2.0`.**
> La existencia pública de *AceptaElReto Sync v2.0* **no** constituye autorización del operador (**G1**) ni validación autenticada en navegador real (**G2**).
> Este análisis es estrictamente *clean-room*: no se instaló ni ejecutó la extensión de terceros y no se copió código, selectores, texto ni recursos.

---

## 1. Evidencia previa recuperada (sin duplicar trabajo)

Fuentes ya auditadas en el repositorio y recuperadas de los commits históricos:

| Fuente | Identificador verificable | Alcance |
|---|---|---|
| Auditoría forense E1 | `git show 5b7aa884:docs/auditoria-juez-evidencias.md` | 8 ejes estáticos sobre CRX3 (`30 854` bytes, SHA-256 `d0aa3c20889787dc9e41fdf1cd3050c79d3a801e6525133e81c04e44e2d6acb7`, ID `llgjjcjmighopnnfmkokkhnlaibdapag`, 3 firmas CRX3 verificadas) |
| Tabla §1.5 previa | `git show edbded7:docs/integracion-juez-oficial.md` | Referencias exactas por archivo/línea de `content.js`, `background.js`, `popup.js` y `manifest.json` |
| Repositorio MIT fijado | [`nachojimenez1/aceptaelretoSync` @ `f03a0085`](https://github.com/nachojimenez1/aceptaelretoSync/tree/f03a00857dba03b23a1a82c88714905e0d2d3f5d) | Bytes idénticos a los JS/HTML/CSS del CRX3; `manifest.json` difiere solo en `update_url`; `LICENSE` MIT ausente del CRX |
| Contratos públicos del juez | `wsurl.js`, `verdict.js`, `language.js`, `GET /ws/submission/1156303` | Verificados en E6 (`5b7aa884`): `C`/`CPP`/`JAVA`, 11 veredictos (`IQ` ≠ `IR`, `OL`, `CE`, `RTE`), respuesta JSON sin código fuente ni recibo de bytes |

**Etiquetas epistémicas usadas en este documento:**
- **`[Estático]`**: comportamiento o hipótesis derivada exclusivamente de lectura estática (no ejecutada en el juez real).
- **`[Acreditado local]`**: comprobado experimentalmente en nuestro laboratorio local aislado (Spring Boot + PostgreSQL 17 + MV3 en Playwright Chromium y Brave Browser, con juez simulado en `127.0.0.1`).
- **`[Pendiente G2]`**: exige comprobación en sesión autenticada y autorizada (G0 + G1 cerradas) en Chrome y Brave con Shields activo.

---

## 2. Contraste técnico diferencial por eje

### 2.1 Estructura del formulario y captura de código
- **Sync v2.0 `[Estático]`:** `manifest.json:29-37` se inyecta en todo `https://*.aceptaelreto.com/*`. `content.js:4-84` escucha `change` en cualquier `input[type="file"]` (`FileReader` sin límite de tamaño), `input` en cualquier `<textarea>` (un comentario puede pisar `lastDraft.code`) y `submit` con lectura asíncrona en carrera contra la navegación.
- **Judge Bridge J-08 `[Acreditado local]`:** limitado a `/problem/send.php*` (`ISOLATED`, `document_idle`, `all_frames: false`). Nunca lee `input[type="file"]` ni intercepta borradores de la página; rellena exclusivamente el `<textarea>` de código verificado por SHA-256 tras clic humano en el popup.
- **Hueco detectado y endurecido en J-08 (S1–S4):**
  - Si `send.php` muestra **dos `<textarea>` visibles** (código + comentario), `locateCandidateForm()` anterior rechazaba la página como `UNKNOWN_FORM`. Ahora desambigua únicamente cuando existe **un único `<textarea>` de código** (`code`/`codigo`/`source`/`fuente`/`solution`/`solucion`/`program`/`programa`) y todos los demás coinciden con comentario/nota/búsqueda (`S1`), manteniendo `UNKNOWN_FORM` ante ambigüedad (`S2`).
  - Si existe `<input type="file">` con archivo ya adjunto antes de rellenar, **falla cerrado** con `FILE_INPUT_OCCUPIED` sin tocar el DOM (`S4`). Si se adjunta un archivo **después** de rellenar y antes de enviar, fuerza `change = 'CHANGED'` (`S3`).
- **`[Pendiente G2]`:** confirmar si el formulario autenticado real usa `<textarea>` único, dual (código + comentario) o solo `<input type="file">`.

### 2.2 Identificación de Java, C y C++
- **Sync v2.0 `[Estático]`:** `content.js:86-103` cae al primer `<select>` de la página, clasifica como `c` cualquier opción que contenga la letra `'c'` (p. ej. *«Select...»*, *«Choose...»* o *«Pascal»*), y usa `'cpp'` como valor por defecto (`L102`). `background.js:75-81` repite la heurística `l.includes('c')`.
- **Judge Bridge J-08 `[Acreditado local]`:** selecciona únicamente `<select>` que contenga al menos una opción reconocible (`JAVA`/`C`/`CPP`), nunca asume un lenguaje por defecto y usa `ws` `language` estricto (`C`, `CPP`, `JAVA`) en backend (`JudgeVerdictMapper.java:26,156-165`).
- **Hueco detectado y endurecido en J-08 (S1, S6):**
  - Etiquetas realistas de compilador como `"C (gcc 11)"`, `"C++ (g++ -std=c++11)"`, `"Java (OpenJDK 1.7)"` y estándares `C89`/`C90`/`C99`/`C11`/`C17`/`C23`/`ANSI C`/`GNU C`/`ISO C` ahora se clasifican de forma precisa sin falsos positivos (`S1`).
  - Si un `<select>` ofrece **múltiples** opciones coincidentes con el mismo lenguaje (p. ej. `C++11` y `C++17`), `findLanguageOption()` falla cerrado con `AMBIGUOUS_LANGUAGE_OPTION` en lugar de elegir la primera (`S6`).
- **`[Pendiente G2]`:** registrar los `value` y `textContent` literales del `<select>` real (incluyendo si hay valores numéricos o variantes de estándar C/C++).

### 2.3 Correlación entre envío y página de resultados
- **Sync v2.0 `[Estático]`:** `content.js:20-82,123-170` emplea una única clave global `lastDraft` en `chrome.storage.local` sin `tabId`, `documentId`, `intentId`, `codeSha256` ni expiración efectiva (`timestamp` se guarda pero jamás se lee). Ante `submission`, prioriza `draft.problemId` y `draft.code` sobre la página real (`L143-147`) y, si no encuentra `<pre>`, inventa `'// Solución aceptada en Acepta el Reto'` (`L224`). `obtenerProblemId()` recurre a `\b(\d{3,4})\b` sobre el nombre de archivo (`L114`).
- **Judge Bridge J-08 `[Acreditado local]`:** correlación por `{ tabId, documentId, navigationEpoch, pairEpoch, intentId, intentVersion, problemId }`, exclusivamente en `chrome.storage.session` con `TRUSTED_CONTEXTS`, reclamo único `/claim`, verificación SHA-256 en SW y `content_send.js`, y gating `submitObservedAt` + `changeReport !== null` antes de llamar `/observed`. **Nunca** inventa código ni atribuye automáticamente `PROBADO`/`JUEZ_OFICIAL` (`binding` siempre `DECLARADO` tras `attested: true`).
- **Endurecimiento añadido en J-08 (S7, S8):**
  - `locateCandidateForm(expectedProblemId)` rechaza el formulario como `UNKNOWN_FORM` si algún campo oculto `id`/`problem`/`problemid`/`problema` declara un ID numérico distinto al de la URL (`S7`).
  - S8 detiene el *service worker* MV3 vía CDP entre `DELIVER_INTENT` y el clic en Enviar. Se prueban 303 inmediato y con 250 ms, con y sin edición. Si se pierde `SEND_CHANGE_REPORT`, puede recuperarse el diagnóstico mediante la referencia de un solo uso descrita abajo.
- **`[Pendiente G2]`:** verificar en el juez real si existe algún campo oculto con ID distinto o redirección intermedia antes de `submission.php?id=<num>`.

### 2.4 Extracción de identificadores, veredictos, tiempo y memoria
- **Sync v2.0 `[Estático]`:** `content.js:121` usa `pathname.includes('submission')`, activándose en listados públicos como `/statistics/submissions.php` (donde `submissionId` queda `'N/A'`, `L234`). `verificarEstadoEnvio()` (`L198-215`) acepta falsos positivos con `fullTextLower.includes('(ac)')` y marca `inProgress=true` si aparece `'compil'`, `'run'` o `'eval'` — lo que incluye los veredictos finales **`CE`** (*Compilation error*) y **`RTE`** (*Run-time error*), armando `setTimeout(() => window.location.reload(), 2000)` (`L137`) **sin tope ni backoff**. `extraerMetricasDesdeDOM()` (`L227-266`) raspa texto libre en segundos/KiB sin tipar, omite `ranking`/`submissionDate` e ignora todo veredicto ≠ `AC` y el detalle `CE`.
- **Judge Bridge J-08 `[Acreditado local]`:**
  - `content_submission.js` exige ruta exacta `/problem/submission.php` y query canónica `^\?id=[1-9][0-9]{0,15}$` sin fragmento `#` ni parámetros extra (`S9` acredita `0` candidatos y `0` `/observed` en `/statistics/submissions.php?id=116`).
  - **Cero raspado DOM** de veredictos, métricas ni texto privado `CE`; **cero** `location.reload()` (ahora bloqueado por guardia estática permanente en `manifest-security.test.mjs`).
  - El backend exige G1 y [titularidad verificada antes de consultar](juez-oficial-autorizacion-y-operacion.md). Falta una fuente admitida en producción. En simulación, `GET /ws/submission/{id}` sin cookies con parser estricto (`JudgeVerdictMapper.java`): solo `IQ` continúa en sondeo entre los veredictos (máx. 8 lecturas, ≥10 s, 5 min, parada persistente `403`/`429`), métricas solo en `AC`/`PE`/`WA`, ranking solo en `AC`, `OL→OTRO (OLE)`, `IR→OTRO (IE)`.
- **`[Pendiente G2]`:** contrastar **unidades reales** de `executionTime` y `memoryUsed` en `/ws/submission/{id}` frente a la presentación HTML (el regex de Sync `segs?\.?|s` sugiere segundos en HTML mientras nuestro contrato WS modela `executionMs` y `memoryKib`). Verificar con un `AC` real y ajustar con TDD si difiere.

### 2.5 Particularidades del DOM, navegación y seguridad MV3
- **Sync v2.0 `[Estático]`:** solicita `https://*.aceptaelreto.com/*` y `https://api.github.com/*`, carece de `setAccessLevel`, no valida `sender` en `background.js:1-14`, pide un PAT clásico `repo` en `chrome.storage.local` y crea repositorios públicos por defecto (`background.js:40`). También incluye un mensaje de log con versión incoherente (`v3.4` en `content.js:2`).
- **Judge Bridge J-08 `[Acreditado local]`:** permiso único `storage`, `host_permissions` solo loopback (`:8741` o `:18741`), CSP estricta, `TRUSTED_CONTEXTS` fail-closed, `validateSender` estricto (`frameId === 0`, `documentId`, `popup.html` sin `sender.tab`), token bearer solo en RAM (`chrome.storage.session`), `X-RetoLab-Bridge: 1`, `nonce` de un solo uso y `AbortSignal.timeout(10000)`.
- **Hueco detectado y endurecido en J-08 (S5):** la observación pública previa (`edbded7:docs/integracion-juez-oficial.md:51`) documentó que `GET /problem/send.php?id=116` sin sesión devuelve `HTTP 200` con el texto *«Antes de enviar un problema debes hacer login.»*, posiblemente sin `<input type="password">` ni `<form action="...login...">`. `classifyPage()` ahora aplica un fallback textual conservador únicamente cuando no hay reto anti-bot ni formulario válido (`S5` → `LOGIN_REQUIRED`).
- **`[Pendiente G2]`:** confirmar si el sitio usa el dominio apex `https://aceptaelreto.com` (sin `www.`), si `send.php` redirige vía `303` o `window.location` a `/problem/submission.php?id=<num>` sin parámetros extra ni `#`, si hay CSP/Shields que interfiera con `127.0.0.1`, y cómo se comportan `LF → CRLF` en `<textarea>`.

---

## 3. Matriz de compatibilidad (*Sync v2.0* vs *Judge Bridge J-08*)

| Dimensión | *AceptaElReto Sync v2.0* (`[Estático]`) | *Algora Judge Bridge J-08* (`[Acreditado local]`) | Estado para G2 |
|---|---|---|---|
| **Manifest / Host permissions** | `*.aceptaelreto.com/*`, `api.github.com/*`, `storage` | Solo `127.0.0.1:8741/*` (o `:18741/*`), solo `storage` | Confirmar apex `aceptaelreto.com` (no `www.`) |
| **Inyección de content scripts** | Todo `*.aceptaelreto.com/*` (`content.js`) | Solo `/problem/send.php*` y `/problem/submission.php*` (`ISOLATED`, `all_frames: false`) | Confirmar rutas reales y ausencia de iframes de envío |
| **Autoenvío / recarga** | No autoenvía, pero hace `location.reload()` infinito cada 2 s en `CE`/`RTE` | Cero autoenvío y cero `location.reload()` (guardia estática en CI) | Cerrado |
| **Formulario con 2 `<textarea>`** | Escucha ambos; un comentario pisa `lastDraft.code` | Desambigua `code` vs `comment` (S1) o falla cerrado `UNKNOWN_FORM` (S2) | Verificar `name`/`id` reales en G2 |
| **`<input type="file">`** | Lee asíncrono sin cota de bytes ni aborto | Rechaza precarga si ya hay archivo (`FILE_INPUT_OCCUPIED`, S4); marca `CHANGED` si se adjunta después (S3) | Verificar si envío real admite `<textarea>` o solo archivo |
| **Detección de login sin sesión** | No gestiona login en `send.php` | `<input type="password">`, `form[action*="login"]` y fallback textual (S5) | Contrastar HTML real sin sesión |
| **Identificación Java/C/C++** | Falso positivo `c`, fallback `'cpp'` | Regex precisa para GCC/G++/OpenJDK/estándares (S1); falla cerrado ante ambigüedad (S6) | Registrar `<option>` literales en G2 |
| **Problem ID en formulario** | `URL`, `input[name=problem/id/problema]`, regex de nombre de archivo | Query canónica estricta + rechazo de hidden `problem*` contradictorio (S7) | Contrastar hidden inputs reales |
| **Página de resultados** | `pathname.includes('submission')` (dispara en listados) | Ruta exacta `/problem/submission.php?id=<1..16 dígitos>` (S9 ignora `/statistics/submissions.php`) | Confirmar URL exacta post-submit |
| **Correlación código ↔ veredicto** | Singleton `lastDraft` en `storage.local` (pisa entre pestañas) | Correlación por pestaña/documento/época/SHA-256 en `storage.session` (`TRUSTED_CONTEXTS`) + `attested: true` | Cerrado; veredicto siempre `DECLARADO` |
| **Veredictos, métricas y `CE`** | Solo `AC`; raspa HTML libre; sin `ranking`/`fecha`/`CE` | Cero raspado HTML; WS de solo lectura (`IQ`→final, `OL`/`IR`/`TL`/`ML`) tras G1; `CE` vía enlace directo | Verificar unidades `executionTime`/`memoryUsed` en G2 |
| **Ciclo de vida SW MV3** | 7 `fetch` secuenciales sin cola ni timeout | Rehidratación desde `storage.session` tras parada SW (S8) + `AbortSignal.timeout(10000)` | Cerrado localmente |
| **Credenciales / privacidad** | PAT `repo` en `storage.local`, crea repo público | Cero contraseñas/cookies del juez, bearer solo RAM, copia v6 sin secretos | Cerrado |

---

## 4. Trazabilidad de casos TDD independientes (S1–S10)

| Caso | Riesgo derivado del contraste | Prueba automatizada | Resultado esperado |
|---|---|---|---|
| **S1** | Dual `<textarea>` (código + comentario) y etiquetas `C (gcc 11)` | `extension/tests/bridge-mv3.spec.mjs` (`id=501`) | `FORM_READY`, rellena solo `#code`, preserva `#comment`, elige `C`, `change === 'UNCHANGED'` |
| **S2** | Dos `<textarea>` ambiguos | `extension/tests/bridge-mv3.spec.mjs` (`id=502`) | `UNKNOWN_FORM` (fail-closed) |
| **S3** | Archivo adjuntado *tras* autorrelleno | `extension/tests/bridge-mv3.spec.mjs` (`id=503`) | `change === 'CHANGED'` |
| **S4** | Archivo ya adjunto *antes* de autorrelleno | `extension/tests/bridge-mv3.spec.mjs` (`id=504`) | `ok: false`, `FILE_INPUT_OCCUPIED`, textarea vacío |
| **S5** | Login basado solo en texto (*«debes hacer login»*) | `extension/tests/bridge-mv3.spec.mjs` (`id=505`) | `LOGIN_REQUIRED` |
| **S6** | Dos opciones C++ en el mismo `<select>` (`C++11` / `C++17`) | `extension/tests/bridge-mv3.spec.mjs` (`id=506`) | `ok: false`, `AMBIGUOUS_LANGUAGE_OPTION`, textarea vacío |
| **S7** | Hidden `input[name="problem"]` distinto de query `id` | `extension/tests/bridge-mv3.spec.mjs` (`id=507`) | `UNKNOWN_FORM` |
| **S8** | Suspensión del SW MV3 entre `DELIVER_INTENT` y `submit` | `extension/tests/bridge-mv3.spec.mjs` (`id=508`) | SW despierta, rehidrata y reporta `UNCHANGED` |
| **S9** | Listado público con `"submission"` en ruta | `extension/tests/bridge-mv3.spec.mjs` (`/statistics/submissions.php?id=116`) | `0` candidatos y `0` `/observed` |
| **S10** | Bucle infinito `location.reload()` en `CE`/`RTE` | `extension/tests/manifest-security.test.mjs` (`FORBIDDEN_PATTERNS`) | Rechazo estático permanente en CI |

---

## 5. Límites de nuestras hipótesis y fixtures simulados

1. Nuestros fixtures HTML de `send.php` y `submission.php` son **sintéticos**; reproducen los modos de fallo deducidos estáticamente pero no sustituyen el DOM autenticado real del juez (**G2**).
2. La equivalencia exacta entre `LF` (`\n`) y `CRLF` (`\r\n`) al enviar `<textarea>` con `application/x-www-form-urlencoded` en Chromium y Brave está **acreditada localmente**; queda por confirmar en G2 cómo la trata el juez real.
3. Las unidades de `executionTime` y `memoryUsed` en `/ws/submission/{id}` (frente al texto HTML de la página) siguen marcadas para verificación con un envío `AC` autorizado en **G2**.
4. Ninguna prueba simulada acredita **Brave Shields activo sobre HTTPS real**, ni políticas corporativas PNA/LNA.
5. **Arranque en frío del SW MV3 y `P2-3`:** en cada entrega el script aislado genera tres UUID independientes. Solo la tabla de `chrome.storage.session` permite interpretarlos al arrancar. Tras un `submit` de confianza con activación de usuario, al construir el navegador el formulario sin cancelación, el script transmite únicamente el UUID del diagnóstico por `sessionStorage` del origen, indexado por la entrada de navegación. La página puede verlo, copiarlo o eliminarlo. El candidato lo retira y el SW exige coincidencia con la entrega de esa pestaña, la entrada anterior del navegador y la sesión vigente. La transición a candidato descarta la tabla. Sin informe directo ni referencia válida se requiere conciliación manual. Esta señal no acredita la propiedad del ID, el contenido de la petición ni el destino final de una redirección controlada por la página.
