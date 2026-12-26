# Judge Bridge — Autorización (G0/G1), operación de bloqueos 403/429 y protocolo G2

> **Estado actual: `NO-GO` para activación externa y publicación de `v1.2.0`.**
> Los flags `retolab.judge.bridge-enabled` y `retolab.judge.lookup-enabled` permanecen en **`false`** por defecto.
> El flujo manual **`D+`** funciona siempre sin cuenta vinculada, sin extensión y sin red.
> Para instalar, emparejar y operar la extensión en Chrome o Brave, consulta la [Guía de instalación y uso de Algora Judge Bridge](guia-extension-juez-bridge.md).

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
| `remoteId`, `change` (`UNCHANGED`/`CHANGED`/`UNKNOWN`) | Extensión MV3 (`submission.php?id=...`) | `POST /api/v1/judge-bridge/intents/{id}/observed` | En `judge_intent` (operativa, no exportada en copia JSON) |
| ID numérico de cuenta de ¡Acepta el reto! | Declarado por el usuario en Ajustes | `judge_profile` | Excluido de backups JSON v6; cambiarlo/borrarlo invalida intentos y sesión MV3 |
| Token bearer y código de emparejamiento | Servidor local (RAM) | `chrome.storage.session` (`TRUSTED_CONTEXTS`) | Solo memoria de sesión (10 min inactivo / 30 min absoluto); nunca en disco ni backups |
| Consulta WS `GET /ws/submission/{id}` | Backend aislado sin cookies | `judge_intent` (`remote_*`) | Solo si `G1` y perfil activos; `0` peticiones por defecto; sin CE privado ni avatar/nick |
| Vínculo histórico confirmado | Acción humana `attested: true` | `judge_link` (`binding='DECLARADO'`) | Exportado en Backup v6; al restaurar se marca `imported_history=true` |

### Plan de retirada / apagado seguro (Rollback a `D+`)

1. Detener la activación cambiando `retolab.judge.bridge-enabled=false` y `retolab.judge.lookup-enabled=false` (valores por defecto).
2. Desvincular la extensión desde **Ajustes → Juez oficial → Desvincular extensión** (o desinstalarla en `chrome://extensions` / `brave://extensions`).
3. Eliminar opcionalmente el perfil numérico autodeclarado.
4. Todo el historial confirmado (`official_result`, `judge_link`, `learning_observation`) permanece intacto y el flujo manual `D+` sigue operando sin interrupciones.

---

## 2. Dossier G1 — Autorizaciones necesarias y borrador para el operador

**G1 en contraste.** El 26-12-2026 el propietario aportó un texto de autorización. Esta fecha
corresponde a su recepción en la sesión, no a la emisión por el operador. Se registra un resumen
sin datos personales. Faltan procedencia fechada, vigencia y confirmación de las cuotas que el
texto denomina «propuestas». Mantener el acceso real desactivado. El borrador inferior es una
referencia histórica; no se ha enviado ninguna consulta desde la recuperación.

### Matriz de 7 alcances que requieren respuesta explícita

| # | Alcance | Estado actual |
|---|---|---|
| 1 | Autorrelleno de código y lenguaje tras acción expresa | Incluido; envío exclusivamente manual |
| 2 | ID pasivo por URL de resultados | Incluido |
| 3 | `GET /ws/submission/{id}` | Incluido para envíos propios, solo lectura, sin cookies |
| 4 | Una petición simultánea, intervalo global ≥10 s, máximo ocho por envío y ventana de cinco minutos | Propuesta; confirmar obligatoriedad y coordinación con catálogo. Respetar 403/429 y `Retry-After` |
| 5 | ID, veredicto, tiempo, memoria, ranking y fecha | Solo almacenamiento local privado |
| 6 | CE privado | Solo consulta directa del usuario en la plataforma oficial |
| 7 | Vigencia, contacto y revocación | No especificados |

El texto incluye validación funcional con cuentas propias en Chrome y Brave para Java, C y C++,
y distribución pública de Algora y su extensión como proyecto independiente y no oficial.
La distribución sigue condicionada al cierre de G1, G2 y G3.

**Comprobación técnica previa a habilitar lookup.** En `e7e4f99`, V20 y `JudgeSubmissions`
contabilizan `poll_count` y la ventana por `judge_intent`; la unicidad de V21 corresponde
al vínculo ya confirmado. `JudgePoller.nextGlobalAllowed` reside en la JVM. Esto no acredita
el límite por envío remoto ni el intervalo global tras reinicio. Antes del ensayo real probar
con WS simulado dos intentos con el mismo ID, reinicio entre lecturas y concurrencia con
catálogo: una petición en vuelo, ≥10 s entre inicios, ≤8 por envío en una única ventana de
cinco minutos, o condiciones más estrictas del operador. Verificar además la procedencia propia
antes de consultar; comprobar el usuario solo después del GET no autoriza la petición inicial.

### Borrador listo para enviar en `https://aceptaelreto.com/doc/contact.php`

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
>
> Si cualquiera de estos alcances no está permitido o preferís que no se utilice, mantendremos únicamente el flujo manual (enlace al problema y registro declarado por el usuario).
>
> Agradezco de antemano vuestro tiempo y respuesta. Indicad también por favor si existen condiciones de vigencia o un canal preferente para avisos/revocación.

### Registro de procedencia y condiciones

| Campo | Valor |
|---|---|
| Fecha de envío | *Pendiente* |
| Fecha de respuesta | *Pendiente* |
| Canal / referencia | *Pendiente* |
| Alcances descritos | Ver matriz anterior; atribución pendiente de contraste |
| Fuera de alcance | Envío automático, credenciales, cookies, evasión y extracción de CE privado |
| Cuota acordada | Pendiente de confirmar; verificar presupuesto por envío aunque se repita su ID en varios intentos |
| Vigencia y revisión | *Pendiente* |
| Contacto de revocación | *Pendiente* |

---

## 3. Gestión de bloqueos persistentes `403`/`429` (`judge_poll_scope`) y levantamiento autorizado

### Semántica implementada (`V22__judge_poll_scope.sql`)

- Tabla operativa `judge_poll_scope` independiente del espacio de trabajo:
  - **No se exporta** en copias JSON v6.
  - **No se borra** con `POST /api/v1/personal-data/deletion` (`BORRAR`) ni al restaurar una copia JSON.
  - **No existe endpoint HTTP/UI** para saltarse o limpiar el bloqueo (`clearScopeStop()` carece de llamantes en producción).
- **Reglas de dominancia concurrente (`FOR UPDATE`):**
  - `403` domina sobre `429` y fija `blocked_until = NULL` (parada **permanente**).
  - `429` sin `Retry-After` (indefinido) domina sobre `429` acotado.
  - Entre dos `429` acotados prevalece `max(blocked_until)`.
  - Solo un `429` con `blocked_until` vencido se reabre de forma perezosa.
  - Al registrar una parada, todos los intentos en `POLLING` pasan a `RECONCILE` y `claimNextDue`/`recordObserved`/`reconcile` bloquean nuevos sondeos.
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
| 6. Seguimiento WS | Si G1 autorizó `/ws/submission/{id}`, verificar JSON real: `num`, `user.id`, `problem.num`, `language`, `result`, **unidades reales de `executionTime` y `memoryUsed`** (frente a la presentación HTML en segundos), `ranking`, `submissionDate` y ausencia de recargas automáticas en `CE`/`RTE` | Igual | JSON anonimizado (sin nick/avatar/nombre) |
| 7. Confirmación y aprendizaje | En Algora, comprobar estado `OBSERVED`/`WS_CONTRASTED`, marcar atestación humana, confirmar `AC` / no-`AC` (incl. `CE` con enlace directo), verificar sesión y observación única | Igual | Conteos SQL `official_result=1`, `learning_observation=1`, `binding='DECLARADO'` |
| 8. Estados negativos | Comprobar detección de `LOGIN_REQUIRED` (incluyendo página solo con texto *«debes hacer login»*), `CHALLENGE_DETECTED` (si aparece) y `UNKNOWN_FORM` (fallback a `D+`) | Igual | Estado reportado en popup |
| 9. `D+` sin extensión | Desvincular extensión y completar flujo manual completo | Igual | Estado `D+` operativo |

### Plantilla de discrepancias de selectores / WS (si se detectan en G2)

Los hallazgos del contraste diferencial *clean-room* con *AceptaElReto Sync v2.0* y su matriz de compatibilidad se detallan en [contraste-tecnico-juez-bridge-sync.md](contraste-tecnico-juez-bridge-sync.md).

- ¿El formulario real usa solo `<input type="file">`, `<textarea>` dual (código + comentario) con otros atributos, `<select>` con múltiples variantes (`C++11`/`C++17`) o radio buttons? → Adaptar `locateCandidateForm()` y `findLanguageOption()` en `extension/src/content_send.js` con TDD y fixture anonimizada antes de re-ejecutar G2.
- ¿La redirección tras enviar cae en `/problem/submission.php?id=...` o en `/problem/sent.php` / `/user/submissions.php` / con `#` o parámetros extra? → Ajustar `content_submission.js` / `manifest.json` solo con evidencia real.
- ¿El dominio autenticado usa `www.aceptaelreto.com` en vez del apex `aceptaelreto.com`? → Verificar antes de ampliar ningún `matches`.
- ¿Las unidades reales de `executionTime` (¿segundos o ms?) y `memoryUsed` (¿KiB o bytes?) coinciden con `JudgeVerdictMapper.java`? → Verificar con un `AC` real y añadir test de regresión.
