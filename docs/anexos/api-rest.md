# Anexo C — API REST de Algora

## Contrato general

La API local está en `/api/v1`. Los cambios requieren las cabeceras `X-RetoLab: 1` y `X-RetoLab-Workspace` (UUID de `GET /workspace`). Los `POST` y `PUT` requieren JSON salvo las dos transiciones sin cuerpo de sesión. Los GET de listas grandes aceptan `page` a partir de cero.

Los errores incluyen `code`, `detail` y `diagnosticId`. `409` indica desactualización, `429` capacidad agotada y `503` una integración no utilizable.

## Endpoints por recurso

| Recurso | Operación | Descripción |
|---|---|---|
| `/catalog`, `/catalog/coverage`, `/catalog/coverage/inventory`, `/problems/{id}` | GET | Filtros, búsqueda por título o ID con `#`, repasos programados (`review=true`), vencidos (`due=true`) |
| `/catalog/classification-candidates` | GET | Candidatas con estimación provisional aplicable (R-502) |
| `/problems/{id}/classification-review` | PUT | Promoción a revisada con justificación/procedencia |
| `/catalog/classification-review-batches` | GET | Lotes de revisión de clasificaciones |
| `/imports`, `/imports/latest` | POST / GET | Crear trabajo de importación, ver estado |
| `/personal-problems` | POST | Agregar ficha de texto personal |
| `/problems/{id}/draft` | GET / PUT | Borrador por lenguaje (`language` en consulta y cuerpo) |
| `/study` del problema | GET | Estado de seguimiento del reto |
| `/problems/{id}/revisions` | GET | Lista de revisiones del reto |
| `/restorations` | POST | Restaurar como revisión nueva |
| `/tests` del problema | GET | Pruebas compartidas |
| `/official` del problema | POST | Veredicto oficial declarado (vinculado a revisión); un AC nuevo con sesión abierta la cierra en la misma transacción (#108) |
| `/official?includeClose=true` del problema | POST | Misma operación y cuerpo. Devuelve `201` con `{ official, fresh, closedSessionId, closeReason }`. Solo `CLOSED` confirma el cierre de la sesión indicada; `REPLAY` devuelve la declaración existente sin repetir efectos. Sin el parámetro se mantiene la respuesta `Official` original. |
| `/learning/recover-confirmed-ac` | POST | Recuperación idempotente de sesiones abiertas con AC ya registrado (#108) |
| `/problems/{id}/runs`, `/runs/{uuid}` | POST / GET / PUT | Encolar, consultar y cancelar ejecuciones |
| `/problems/{id}/tutor`, `/tutor/{uuid}`, `/services` | POST / GET / PUT | Solicitar y leer consulta de tutor, cancelar, configuración de servicios |
| `PUT /tutor/provider`, `DELETE /tutor/provider?version=…` | PUT / DELETE | Sustituir o retirar configuración temporal del tutor |
| `/dashboard` | GET | Evidencias, sugerencias (`suggestionPolicy`), actividad |
| `/sessions`, `/sessions/{id}` | POST / GET / PUT | Sesiones, pausa (`/pause`), reanudación (`/resume`) |
| `/workspace/preferences` | GET / PUT | Preferencias con `X-RetoLab-Preferences-Version` |
| `/dashboard/evidence/{problemId}?page=0` | GET | Procedencia de indicadores del reto (30 sesiones cerradas por página) |
| `/learning-observations[?problemId=…]` | GET | Observaciones adaptativas capturadas (R-601, sombra) |
| `/learning/bkt/shadow[?concept=…]` | GET | Prototipo BKT en sombra (R-602, `calibrated: false`) |
| `/learning/bkt/evaluation[?concept=…]` | GET | Evaluación comparada BKT (R-603, solo lectura) |
| `/learning/graph` | GET | Grafo de prerrequisitos (R-506, solo lectura) |
| `/learning/graph/readiness?concept=…` | GET | Estado de evidencia por prerrequisito |
| `/learning/elo/shadow` | GET | Prototipo Elo en sombra (R-608, `calibrated: false`) |
| `/learning/fsrs/shadow[?problemId=…]` | GET | Prototipo FSRS-7 en sombra (R-605, `calibrado: false`) |
| `/learning/hybrid/shadow` | GET | Híbrido en sombra (R-609, `calibrated: false`) |
| `/learning/experiment/…` | GET / PUT | Captura y evaluación de decisiones adaptativas (R-610/611) |
| `/judge/profile` | GET / PUT / DELETE | Perfil numérico autodeclarado **opcional** de ¡Acepta el reto! (no requerido para G2-A con `lookup=false`; GET siempre `200` JSON; activar `lookupEnabled` exige flag de servidor y fuente de titularidad) |
| `/judge/bridge/pair` | GET / POST / DELETE | Estado, emisión de código efímero (90 s) y revocación del puente MV3 (superficie UI) |
| `/judge-bridge/pair/complete`, `/pending`, `/unlink`, `/intents/{id}/claim`, `/intents/{id}/observed`, `/intents/{id}/authorize-submit`, `/intents/{id}/progress` | POST | Frontera separada del puente MV3 (`Origin: chrome-extension://<id>`, `Host: 127.0.0.1:<puerto>`, `X-RetoLab-Bridge: 1`, `Sec-Fetch-*`, bearer en RAM y `nonce` único; rechaza `Cookie`, `Transfer-Encoding` y `Content-Encoding`; `/unlink` devuelve `204`; `/authorize-submit` es atómico de un solo uso para G2-A++) |
| `/problems/{id}/judge-submissions` | GET / POST | Historial y preparación idempotente de intentos (`D+` / `BRIDGE`) |
| `/judge-submissions/{id}`, `/reconcile`, `/confirm` | GET / POST / DELETE | Consulta, conciliación manual de `remoteId`, confirmación atómica (`attested: true`) y cancelación |
| `/problems/{id}/official-links` | GET | Enlaces históricos `judge_link` (`binding: 'DECLARADO'`, metadatos separados de `official_result`) |
| `/backup`, `/personal-data/deletion` | POST / DELETE | Exportar, restaurar y borrar datos personales |

## Detalle de contratos clave

### Perfil y envíos de ¡Acepta el reto! (Judge Bridge v1.2.0)

`GET /api/v1/judge/profile` devuelve siempre **`200 OK`** con cuerpo JSON (nunca cuerpo vacío):

- Sin perfil configurado (0 filas en `judge_profile`): `{ "configured": false, "judge": "ACEPTA_EL_RETO", "accountId": null, "epoch": 0, "lookupEnabled": false, "updatedAt": null }`. Este es el estado habitual y plenamente soportado en **G2-A (`lookup=false`)**: no se exige ni se inventa un ID numérico, `judge_intent.expected_account` y `judge_link.account_id` quedan en `NULL` y no se atribuye titularidad verificada.
- Con perfil configurado (exclusivo de **G2-B / `lookup=true`**): `{ "configured": true, "judge": "ACEPTA_EL_RETO", "accountId": "<decimal>", "epoch": <n>, "lookupEnabled": <boolean>, "updatedAt": "<iso-8601>" }`.

`PUT /api/v1/judge/profile` actualiza la cuenta numérica canónica (`^[1-9][0-9]{0,15}$`), incrementa `epoch`, cancela intentos no terminales y devuelve el mismo DTO con `configured: true`. `lookupEnabled=true` requiere tanto `retolab.judge.lookup-enabled=true` como una fuente local independiente de titularidad. En su ausencia responde `403 consulta_desactivada` y `/services` indica `judge.lookup=false`, aunque se conserve una preferencia anterior en el perfil. `DELETE /api/v1/judge/profile` responde `204 No Content`.

`POST /api/v1/judge-submissions/{id}/ownership-receipt` permite entregar un recibo criptográfico efímero JWS **Ed25519** (`{version, receipt}`) para acreditar titularidad previa antes de `GET /ws/submission/{id}`, conforme al [contrato técnico propuesto G2-B](../contrato-recibos-g2b-judge-ownership.md). **Permanece desactivado por defecto** (`retolab.judge.receipt.enabled=false` → `403 recibos_desactivados`, `judge.receipt=false`, `judge.lookup=false`).

No hay proveedor de titularidad activo en producción hasta acordar el contrato con el operador. El ID de conciliación o del puente se conserva como candidato para revisión manual. Una fila `POLLING` previa sin prueba válida pasa a `RECONCILE` al intentar despacharla (`ownership_unverified` si hay cuenta esperada). El diagnóstico `CHANGED` sigue en `OBSERVED` sin consulta.

`POST /api/v1/judge/bridge/pair` devuelve `challengeId` (UUID aleatorio independiente del código).
`GET` en la misma ruta devuelve `pendingChallengeId` mientras la emisión esté pendiente y vigente,
o `null` en su ausencia. La referencia identifica una emisión, no permite canjearla. El GET nunca
devuelve el código ni el token. `paired` describe la sesión activa, que puede coexistir con una
nueva emisión. Al recuperar el foco, Ajustes compara las referencias para retirar códigos consumidos,
revocados o sustituidos. Sin estas referencias en servidores anteriores, solo infiere un primer
vínculo al pasar de no emparejada a emparejada con la extensión solicitada.

Antes del disparo, `POST /api/v1/judge-bridge/intents/{id}/pre-submit-check` revalida el `nonce`, la sesión, la pertenencia, la época, G1, la parada global, la caducidad y la versión exacta en fase `AUTO_SUBMIT_AUTHORIZED`. Es una petición local a Algora. La respuesta válida incluye `deadlineMs` (milisegundos desde época Unix), el menor de los vencimientos aplicables, con un máximo adicional de cinco segundos. Se verifica antes de disparar y en la compuerta del formulario. Si se pierde la respuesta, caduca o la autorización no se confirma, la extensión no dispara el formulario. La revalidación en Algora y el envío al juez son dos operaciones separadas: no constituyen una transacción distribuida.

G2-A++ rechaza con `409 envio_auto_en_curso` una nueva preparación en paralelo para el mismo problema o mientras quede un autoenvío incierto por conciliar; repetir la misma clave de operación conserva la idempotencia existente. Para conciliar, `POST /api/v1/judge-submissions/{id}/reconcile` admite `version` y `remoteId`, o `version` y `noSubmission: true` si el usuario ha comprobado que no consta un envío en el historial del juez. Esta última opción solo está disponible para un autoenvío incierto sin ID observado o para un intento autorizado que sigue en `CLAIMED` tras caducar. La conciliación no reactiva el envío.

`GET /api/v1/problems/{id}/judge-submissions?blockingAutoSubmit=true` devuelve únicamente el intento que impide una nueva preparación G2-A++ (lista vacía si ya se resolvió), independientemente de cuál sea el último envío abierto en la interfaz. Después de caducar el permiso de envío, una observación correlacionada de un intento ya autorizado se puede registrar durante cinco minutos. Terminado ese plazo se conserva la conciliación humana, sin conceder una nueva autorización.

La conciliación de un intento anterior sigue disponible con el autoenvío desactivado o el puente desvinculado. Guardar o eliminar el perfil invalida la sesión anterior; los autoenvíos sin resolver que ya cruzaron la autorización quedan en `RECONCILE/AUTO_SUBMIT_UNCERTAIN`, para comprobar el historial de la cuenta anterior.

`POST /api/v1/problems/{id}/judge-submissions` con `channel="BRIDGE"` requiere una sesión del puente activa (`pairId`) y asocia el intento recién creado a dicha sesión (si no hay sesión activa responde `409 puente_no_emparejado` sin crear fila ni revisión huérfana). El canal manual `D_PLUS` funciona siempre sin sesión ni perfil. `POST /api/v1/judge-bridge/pending`, `/claim`, `/observed`, `/authorize-submit` y `/progress` están estrictamente acotados a los intentos creados bajo el `pairId` de la sesión autenticada (`null` o `409 reclamo_rechazado` para intentos de sesiones previas).

`GET /api/v1/services` expone `judge.pollScope` (solo lectura: `stopped`, `httpStatus`, `blockedUntil`, `reason`) reflejando `judge_poll_scope` sin añadir ninguna ruta HTTP para limpiar una parada `403`, y los indicadores fail-closed `judge.verdictObserve`, `judge.backgroundTab` y `judge.autoSubmit` (todos `false` por defecto). `POST /api/v1/problems/{id}/judge-submissions` admite opcionalmente `autoSubmit: true` solo con `channel="BRIDGE"` cuando concurren las banderas de servidor y los 7 alcances G1 de **G2-A++** (`user_initiated_auto_submit` + `background_submission_tab`). `POST /api/v1/judge-bridge/intents/{id}/authorize-submit` concede una autorización atómica de **un solo uso** (verifica sesión, pertenencia, época, parada 403/429, expiración, versión, problema, lenguaje, `SHA-256` y G1 vigente) y bloquea la cancelación silenciosa posterior (`409 envio_ya_autorizado`); `POST /api/v1/judge-bridge/intents/{id}/progress` registra fases monótonas (`BG_TAB_OPENING`, `FORM_RECOGNIZED`, `INTEGRITY_VERIFIED`, `AUTO_SUBMIT_DISPATCHED`, `INTERVENTION_REQUIRED` → `RECONCILE`, `AUTO_SUBMIT_UNCERTAIN` → `RECONCILE`). `POST /api/v1/judge-bridge/intents/{id}/observed` admite opcionalmente `verdictRaw` junto con `phase="PAGE_VERDICT_PENDING"` (`IQ`) o `phase="PAGE_VERDICT_OBSERVED"` (veredicto terminal) para la ampliación **G2-A+**: permanece cerrado (*fail-closed* con `403 observacion_veredicto_desactivada`) salvo que concurran simultáneamente `retolab.judge.bridge-verdict-observe-enabled=true` y el alcance G1 `passive_submission_verdict` en el manifiesto del operador. Registra siempre `remoteEvidence="OBSERVED_ID"` (jamás `WS_CONTRASTED`, sin métricas `ms`/`KiB`/`ranking`, preservando `observedChange` y `binding="DECLARADO"`). `POST /api/v1/judge-bridge/unlink` (con `nonce` de un uso), `DELETE /api/v1/judge/bridge/pair` y la sustitución de sesión mediante `POST /api/v1/judge-bridge/pair/complete` revocan la sesión previa y, bajo bloqueo exclusivo `workspace FOR UPDATE`, aíslan en la misma transacción sus intentos `BRIDGE` no terminales (`PREPARED` → `CANCELED`, `CLAIMED` → `RECONCILE` con motivo `bridge_session_ended`), preservando intactos los intentos `D_PLUS` y los registros históricos (`CANDIDATE`, `OBSERVED`, `DECLARED`, `judge_link`, `official_result`). `/unlink` responde `204 No Content`.

G0 ratificada el 26-12-2026. Por defecto `retolab.judge.lookup-enabled=false` y `retolab.judge.bridge-enabled=false`. Ensayo aislado G2 tras acreditar G1, producción tras G1–G3. `D+` manual permanece siempre disponible en `/api/v1/services` (`judge.manual=true`). La tabla operativa `judge_poll_scope` conserva las paradas `403`/`429` entre reinicios y no se exporta en copias ni se borra con `BORRAR`/restauración.

Desde V23, `pollCount` describe el intento local. Otro intento con el mismo ID no renueva
las ocho consultas ni la ventana de cinco minutos. El rechazo `quota_exhausted` conduce a
`RECONCILE` sin consultar el WS. La reserva global y los presupuestos por envío son internos;
no se exponen ni se restablecen mediante la API. Véase [operación del juez](../juez-oficial-autorizacion-y-operacion.md).

### Ejecuciones (`/problems/{id}/runs`)

El POST incluye `id` UUID idempotente, `code`, `language` y `tests` (lista vacía: batería pública actual). Hasta ocho ejecuciones en vuelo; una caja a la vez. Los trabajos sin iniciar expiran a los 30 minutos. Al consultar se distinguen cola, compilación, ejecución, finalización, fallo y cancelación parcial.

### Sesiones (pausa y reanudación)

`PUT /sessions/{id}/pause` y `PUT /sessions/{id}/resume` requieren la generación y cuerpo de longitud cero, sin necesidad de `Content-Type`. Devuelven `200` y la misma sesión actualizada; repetir la transición no cambia el instante ni duplica efectos. La escritura bloquea la fila y comprueba la generación (`409 espacio_cambiado`). Dos índices parciales garantizan una activa global y una sin terminar por `(problem_id, review)`.

### Preferencias

El `GET /workspace` devuelve `preferencesVersion`. Cada `PUT /workspace/preferences` envía ese valor en `X-RetoLab-Preferences-Version`, además de la generación del cuaderno. Si falta se recibe `428`; si ya no está vigente, `409 preferencias_en_conflicto`.

### Observaciones adaptativas

`GET /api/v1/learning-observations[?problemId=…]` reconstruye las filas en orden determinista `finished_at ASC, session_id ASC`, sin código, reflexiones ni notas. Modo sombra: no alimenta el dashboard ni los indicadores vigentes.

## Autenticación y autorización

No existe autenticación remota ni roles múltiples en el estado actual. La autorización se valida en el backend (pertenencia del recurso al workspace). El acceso es local y monousuario.

## Navegación

[Anterior: Anexo B — Modelo entidad-relación](modelo-entidad-relacion.md) | [Índice: docs/README.md](../README.md) | [Siguiente: Anexo D — Seguridad del sandbox](seguridad-sandbox.md)
