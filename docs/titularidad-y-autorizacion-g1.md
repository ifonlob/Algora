# Fuentes legítimas de titularidad (`JudgeOwnership`) y autorización adicional requerida (G1)

> **Estado actual (29-12-2026):** **G0 ratificada** (26-12-2026) y **enmendada para G2-A++** (29-12-2026, envío único iniciado desde Algora) · **G1 acreditada experimentalmente para G2-A (28-12-2026), G2-A+ (`passive_submission_verdict`, 29-12-2026) y G2-A++ (`user_initiated_auto_submit` + `background_submission_tab`, 29-12-2026, vigencia hasta `2027-03-27T23:00:00Z`, `lookup=false`, `receipt=false`)** · **G1 para WS / G2-B: DISEÑO Ed25519 ACEPTADO EN PRINCIPIO (28-12-2026), OPERACIÓN BLOQUEADA (`lookup=false`, `receipt=false`, sin claves públicas oficiales ni autorización expresa de fase experimental)** · **Fuente de titularidad en producción (`JudgeOwnership`): AUSENTE (`hasOwnershipSource() == false`)** · **Issue `#136` abierta** · **`NO-GO` para WS real ni publicación de `v1.2.0`.**
> **Nota de custodia e integridad (`R6`) y semántica (`F6`):** la conservación privada (`0600`, fuera de Git) y el hash SHA-256 de una respuesta del operador garantizan *custodia e integridad interna*, no autenticidad criptográfica externa (para la cual se requiere `.eml` original/DKIM o referencia verificable de ticket). En el manifiesto G1, `manualSubmitOnly: true` se mantiene obligatorio como invariante *fail-closed* contra envíos autónomos o masivos; `user_initiated_auto_submit` + `background_submission_tab` + `passive_submission_verdict` habilitan exclusivamente el despacho de un único envío tras acción humana explícita en Algora.
> Este documento evalúa las alternativas legítimas compatibles con las respuestas oficiales del operador del 28–29/12/2026 (`https://aceptaelreto.com/doc/contact.php`), diferenciando expresamente la aceptación técnica del diseño de la autorización efectiva para operar.

---

## 1. Contrato técnico vigente en el candidato (`23dc7fd`, PR #152)

En `backend/src/main/java/es/retolab/JudgeOwnership.java` el candidato auditado exige una prueba local independiente **antes** de reservar cuota y **antes** de emitir el primer `GET /ws/submission/{id}` (y en cada reintento):

```java
interface JudgeOwnership {
    record Proof(UUID intentId, UUID generation, String judge, long profileEpoch,
                 String accountId, String remoteId, int problemId, Language language) {}
    Proof find(UUID intentId);
}
```

Invariantes impuestos por el candidato:
1. `find(intentId)` **no puede realizar peticiones de red** ni consultas exploratorias al juez.
2. Si la prueba falta, caducó, se revocó o diverge en cualquiera de los 8 campos (`intentId`, `generation`, `judge`, `profileEpoch`, `accountId`, `remoteId`, `problemId`, `language`), el intento pasa a `RECONCILE` con `0` peticiones HTTP.
3. Sin un proveedor de producción de `JudgeOwnership`, `GET /api/v1/services` devuelve `judge.lookup = false` incluso aunque se active accidentalmente `retolab.judge.lookup-enabled=true`, y la API rechaza activar la preferencia de consulta.

### Por qué las señales disponibles hoy NO bastan como prueba independiente

| Señal local existente | Por qué NO acredita titularidad previa al primer `GET` |
|---|---|
| Perfil autodeclarado (`judge_profile.account_id`) | Lo introduce manualmente el usuario; puede ser erróneo o corresponder a otro número de cuenta. |
| URL `/problem/submission.php?id=<num>` | Cualquier pestaña puede navegar a un ID ajeno o manipulado; la URL no lleva firma del autor. |
| Correlación `S8` en `sessionStorage` (`algora:s8:<entry>`) | Acredita continuidad local pestaña→redirección en el navegador, pero es visible/modificable por la página y no demuestra que el ID numérico devuelto pertenezca al titular en el servidor del juez. |
| Emparejamiento MV3 / popup confiable | Acredita el origen local de la extensión en `127.0.0.1`, no la identidad autenticada ante el juez. |
| Declaración manual o copias JSON previas | Son autodeclaraciones locales sin vínculo verificable con el envío remoto concreto. |
| Consulta exploratoria previa `GET /ws/submission/{id}` | Es precisamente la consulta de datos potencialmente ajenos que #152 prohíbe realizar antes de acreditar titularidad. |

---

## 2. Evaluación exhaustiva de alternativas compatibles con la respuesta del 28-12-2026

En su respuesta del **28-12-2026**, el operador de ¡Acepta el reto!:
1. **Confirma** que `/ws/submission/{id}` solo puede consultarse para envíos cuya titularidad haya sido **acreditada previamente**.
2. **Prohíbe** la enumeración de IDs, la consulta de envíos ajenos y la extracción de credenciales o cookies de sesión.
3. **Bloquea explícitamente** la activación de la consulta automática hasta acordar dicho mecanismo (*«Hasta que dicho mecanismo quede acordado, únicamente podrá activarse el modo de asistencia al envío, manteniendo deshabilitada la consulta automática de resultados»*).
4. **Ofrece** estudiar conjuntamente una solución que verifique la asociación `(usuario, submissionId)` sin comprometer las credenciales de acceso.

> **Conclusión vinculante:** hoy **no existe ningún mecanismo desplegado ni especificado por el operador** que permita implementar un proveedor de producción de `JudgeOwnership`. Tampoco está autorizada la consulta exploratoria previa (Vía A histórica), pues contradice el mandato expreso del operador. Por tanto, **no se implementa ningún proveedor de producción de `JudgeOwnership` ni se activa `lookup`**, y **G2-A continúa de forma independiente con `lookup=false`**.

### Matriz comparativa de alternativas legítimas (11 criterios)

| Criterio | 1. Recibo firmado por el operador (JWS / Ed25519) | 2. API autenticada acotada por cuenta (OAuth2 / PAT solo lectura) | 3. Mecanismo oficial de correlación por reto/nonce firmado por el operador | 4. Capacidad verificable efímera (capability token por envío emitido por el operador) | 5. Enmienda formal de G0 + nuevo acuerdo escrito (Vía A histórica) |
|---|---|---|---|---|---|
| **Viabilidad real hoy** | **Media-alta si hay cooperación del operador** (requiere desarrollo en servidor de ¡Acepta el reto!; no existe aún). | **Media** (depende de que el operador implante emisión/gestión de tokens personales u OAuth2). | **Media** (exige aceptar un campo de correlación en `send.php` y devolver aserción firmada). | **Media-alta** (más ligera que OAuth2 completo: el servidor emite un token efímero de lectura solo para ese envío). | **Nula bajo la respuesta del 28-12-2026** (el operador exige acreditación previa antes de activar WS). |
| **Garantías de titularidad** | **Fuerte (criptográfica):** vincula `(submissionId, userId, problemId, language, exp, jti)` con firma del operador verificable offline. | **Fuerte (en servidor):** el propio servidor impide leer envíos de otro usuario (`403`/`404`). | **Fuerte** si la respuesta está firmada por el operador con `(userId, submissionId, nonce)`. | **Fuerte** para ese envío concreto si liga `submissionId`, `userId` y caducidad corta. | **Débil previa al GET:** verifica solo tras emitir 1 GET (inadmisible sin nuevo permiso explícito). |
| **Resistencia a suplantación** | **Alta:** imposible falsificar sin la clave privada del operador. | **Alta:** un usuario no puede consultar IDs ajenos aunque los conozca. | **Alta** si firma el servidor; **nula** si el nonce solo vive en el cliente/DOM. | **Alta:** opaca e intransferible si se vincula a la cuenta o a clave efímera local. | **Baja en el primer GET:** un `accountId` erróneo provoca 1 consulta de un ID ajeno. |
| **Revocación** | Lista de claves (`kid`) revocables / TTL muy corto (≤ 5 min) + `judge_poll_scope` local. | **Nativa e inmediata** en el servidor del operador + borrado local del token. | TTL corto (≤ 5 min) + revocación de clave pública del operador. | Revocación por clave pública / lista corta o expiración en ≤ 5 min en servidor. | Solo revocación global de G1 (`403`/`judge_poll_scope`). |
| **Expiración** | Explícita en `exp` (≤ 5 min, alineada con la ventana de seguimiento). | Configurable (p. ej. 90 días experimentales, renovable o revocable). | Obligatoria y corta (`exp` ≤ 5 min). | Obligatoria y muy corta (`exp` ≤ 5 min). | Ventana local de 5 min sin expiración criptográfica. |
| **Protección frente a replay** | `jti` único consumido por `(intentId, generation)` + `judge_submission_budget` V23. | `judge_submission_budget` V23 (máx. 8 consultas/envío) + enlace único por intento. | `nonce` de un solo uso generado por Algora en `claim` y firmado por el operador. | Un solo uso / ligado al `intentId` + presupuesto V23 por huella de envío. | Solo presupuesto V23 (no evita replay de terceros fuera de Algora). |
| **Cambio de cuenta** | **Aislado:** `proof.accountId` y `profileEpoch` verificados en dos fases (`M7a`–`M7g`). | **Aislado:** al cambiar/borrar `judge_profile` se borra/revoca el token y sube `epoch`. | **Aislado:** `userId` firmado contrastado contra `judge_profile` y `profileEpoch`. | **Aislado:** `userId` en capacidad contrastado y sesión ligada a `profileEpoch`. | **Aislado en Algora**, pero un error humano en el ID declarado aún dispara 1 GET. |
| **Condiciones de carrera** | Compatible 100 % con `JudgeOwnership` sin red y admisión en dos fases `FOR SHARE`. | Requiere validar estado de token y `profileEpoch` antes del transporte (sin solapar cuentas). | Compatible con `JudgeOwnership` en dos fases si la verificación es local. | Compatible con `JudgeOwnership` en dos fases; evitar fugas de token en logs/copias. | Susceptible a carrera si cambia el perfil entre `send` y el primer GET (mitigable en fase 2). |
| **Privacidad** | **Excelente:** sin cookies, sin contraseñas, sin almacenar secretos en Backup v6. | **Buena si el token no entra en backups** (almacenamiento cifrado/RAM y alcance solo lectura). | **Excelente:** el nonce es opaco y efímero; no expone credenciales ni datos personales. | **Muy buena:** token efímero en memoria/tabla operativa excluida de Backup v6. | **Aceptable** si descarta sin persistir en mismatch, pero consulta un ID ajeno en red. |
| **Dependencias externas** | Endpoint/cabecera/campo firmado por ¡Acepta el reto! + distribución de clave pública (`JWKS`). | Infraestructura de tokens/OAuth2 + endpoint autenticado en ¡Acepta el reto!. | Aceptación de nonce en `send.php` + respuesta firmada por el operador. | Emisión de capacidad efímera por el operador + verificación en WS o firma local. | Nueva autorización escrita expresa del operador + enmienda formal de G0. |
| **Complejidad de implementación** | **Baja en Algora** (verificador Ed25519 offline en `JudgeOwnership`); **media** en el juez. | **Media en Algora** (gestión segura de token + `JudgeWsClient`); **alta** en el juez. | **Media en Algora** (MV3 + `JudgeOwnership`); **media** en el juez. | **Baja-media en Algora**; **media** en el juez. | **Baja** técnicamente, pero **bloqueada normativamente**. |

### Mecanismos descartados por incumplir G0 y la respuesta del operador

- **Mera posesión de `submissionId` (URL o S8):** descartada expresamente por el contrato `JudgeOwnership` y por la respuesta del 28-12-2026.
- **Scraping del DOM autenticado de `submission.php`:** prohibido (el operador solo autoriza captura pasiva del identificador y prohíbe leer información privada / CE automatizado).
- **Uso de cookies de sesión o credenciales del usuario:** prohibido expresamente en el punto 5 de la respuesta del operador.
- **Consulta exploratoria previa (`/ws/user/...` o primer `GET /ws/submission/{id}` sin prueba):** prohibida por el punto 3 de la respuesta del operador.

### Acuerdo técnico de principio sobre Opción A — Recibos Ed25519 (28-12-2026)

El **28-12-2026** se recibió una respuesta auténtica del **Equipo de ¡Acepta el reto!** vía `https://aceptaelreto.com/doc/contact.php` (evidencia original íntegra conservada en privado fuera del repositorio Git por contener saludo personal). En ella **aceptan en principio** el diseño de **Opción A** —acreditación de titularidad mediante recibos criptográficos **JWS compactos firmados con Ed25519**— bajo estas propiedades:

- **Obtención y privacidad:** tras un envío manual, solo el usuario autenticado propietario del envío puede obtener el recibo desde la página de su envío, sin facilitar credenciales ni cookies de sesión a Algora.
- **Formato y claims:** JWS compacto firmado con Ed25519, validez máxima de **5 minutos** y los 9 campos (`iss`, `aud`: `algora-judge-ownership`, `sub`, `submission_id`, `problem_id`, `language`, `jti`, `iat`, `exp`).
- **Verificación:** claves públicas oficiales identificadas mediante `kid`, con procedimiento documentado de rotación y revocación; rechazo obligatorio de recibos caducados, manipulados, reutilizados, firmados con clave desconocida o discordantes en envío, problema, lenguaje o contexto autorizado.
- **Consulta y límites:** disposición condicional a autorizar experimentalmente `GET /ws/submission/{id}` para estado, veredicto y métricas disponibles, respetando límites acordados, `HTTP 429`/`Retry-After` y parada ante `HTTP 403`.
- **Envío manual y honestidad epistémica:** el envío continúa siendo exclusivamente manual; acreditar titularidad del envío **no** certifica que el código almacenado en Algora sea idéntico al recibido por el juez.

> **Diferencia entre aceptación del diseño y autorización efectiva para operar:** la respuesta emplea lenguaje condicional (*«Proporcionaríamos las claves públicas…»*, *«contemplaríamos autorizar experimentalmente…»*, *«acordaríamos una fase experimental controlada…»*). Por tanto, **NO autoriza todavía activar ni operar G2-B**: permanecen obligatoriamente **`lookup=false`**, **`receipt=false`**, `hasOwnershipSource() == false` y la issue **`#136` abierta**.

### Qué falta exactamente para desbloquear `JudgeOwnership` y G2-B

Habiéndose aceptado en principio la **Opción A (recibos JWS compactos Ed25519)**, ya no se necesita elegir el modelo conceptual (aunque la Opción B permanece documentada como alternativa de respaldo si el operador la prefiere en el futuro). Para pasar del acuerdo de diseño a una fase experimental controlada faltan **tres requisitos externos verificables**:

1. **Claves públicas oficiales y ciclo de vida:** entrega del conjunto inicial de claves públicas Ed25519 (`kid`, material en JWK/SPKI/raw Base64URL) y procedimiento documentado de rotación y revocación.
2. **Detalles definitivos de interoperabilidad:** valor literal de `iss`, formato y visibilidad de `sub` para el usuario (actualmente el perfil web no muestra un ID numérico), tipos exactos de claims y uso opcional de `typ` en la cabecera JWS, y mecanismo oficial de entrega del recibo en `submission.php` (copia manual por el usuario o elemento documentado).
3. **Autorización expresa de la fase experimental controlada:** confirmación escrita de los límites aplicables, fecha de inicio, vigencia y cuentas autorizadas para habilitar `GET /ws/submission/{id}`.

Mientras estos tres puntos no estén cerrados, **G2-A progresa de forma independiente con `lookup=false`**, `#136` permanece abierta y `hasOwnershipSource()` permanece en `false`.

> **Especificación offline lista para la interoperabilidad:** Algora incluye el verificador offline de recibos Ed25519 y el almacén en memoria (desactivados por defecto: `retolab.judge.receipt.enabled=false`, `retolab.judge.lookup-enabled=false`) documentados en [`docs/contrato-recibos-g2b-judge-ownership.md`](contrato-recibos-g2b-judge-ownership.md) y el dossier actualizado (con solicitud de concreción de los puntos pendientes) en [`docs/dossier-operador-g2b.md`](dossier-operador-g2b.md).

---

## 3. Qué autorización adicional es necesaria si ninguna fuente independiente está disponible

Si ¡Acepta el reto! no ofrece ninguna fuente criptográfica (Opción 1) ni API autenticada por cuenta (Opción 2), **no se puede improvisar un atajo técnico**. Existen únicamente **dos vías legítimas y excluyentes**:

### Vía A — Autorización G1 ampliada por escrito del operador + enmienda formal de G0

Para habilitar consultas `GET /ws/submission/{id}` sin fuente de titularidad independiente previa, hacen falta **simultáneamente** dos aprobaciones documentadas:

1. **Autorización expresa y verificable del operador de ¡Acepta el reto! (G1 ampliada)** que deje constancia por escrito (con procedencia comprobable, fecha de vigencia, mecanismo de revocación y cuotas concretas) de:
   - Permiso para **alcance 1** (precarga en `send.php` tras clic humano, sin autoenvío) y **alcance 2** (lectura pasiva del parámetro `id` en `/problem/submission.php?id=<num>`, sin leer HTML ni `CE` privado).
   - Permiso expreso para **alcance 3 con verificación posterior en el primer `GET`**, acotado estrictamente a:
     - Envíos originados por flujo `BRIDGE` humano con `CLAIMED` + `UNCHANGED` + `SUBMISSION_PAGE` + correlación `S8` válida (**nunca** para IDs introducidos manualmente).
     - Un máximo de **1 único `GET` inicial** sin cookies (`User-Agent` honesto, 1 petición en vuelo global, intervalo mínimo ≥ 10 s desde el cierre anterior, tope ≤ 8 lecturas totales y ventana ≤ 5 min — o límites más estrictos que indique el operador).
     - **Descarte inmediato sin persistencia ni reintentos** si `response.user.id` no coincide con la cuenta declarada o si `problem.num`/`language` no coinciden (el intento pasa a `RECONCILE`, conserva el débito en cuota y no muestra ni guarda el veredicto ajeno).
     - Parada global persistente inmediata ante HTTP `403`/`429` y respeto estricto de `Retry-After`.
   - Aceptación expresa por el operador del riesgo residual de que un `accountId` mal configurado o una redirección anómala produzca como máximo 1 `GET` descartado.

2. **Enmienda formal de G0 ratificada por el propietario del proyecto** que:
   - Documente explícitamente la sustitución de la exigencia de «prueba de titularidad previa al primer GET» únicamente para la vía `BRIDGE` cubierta por la G1 ampliada (manteniendo bloqueados los IDs manuales).
   - Exija una PR técnica separada, auditada e independiente (sin modificar el candidato congelado actual durante la auditoría en curso) para implementar y probar el proveedor o política autorizada antes de iniciar G2 con WS.

### Vía B — Mantener las consultas WS desactivadas permanentemente (`lookup=false`)

Si el operador no ofrece fuente independiente **ni** autoriza la verificación posterior del primer `GET`:
- `retolab.judge.lookup-enabled` debe permanecer en **`false`** de forma permanente (cero peticiones a `/ws/submission/{id}`).
- Si G1 autoriza únicamente los alcances 1 y 2 (asistencia de formulario + lectura pasiva del parámetro `id`), Judge Bridge solo puede operar en modo **asistencia + enlace directo** (`OBSERVED` → revisión humana → atestación `attested: true` → `DECLARADO`), sin sondeo WS.
- Si G1 no autoriza ningún alcance, solo permanece operativo el flujo manual **`D+`** sin extensión ni red.
- **Implicación sobre `v1.2.0`:** conforme a la G0 ratificada el 26-12-2026 (`docs/juez-oficial-autorizacion-y-operacion.md`, `PRODUCT.md`), publicar `v1.2.0` exige Judge Bridge plenamente operativo y validado en el juez real; por tanto, adoptar la Vía B obliga a **posponer la publicación de `v1.2.0`** o a **ratificar una enmienda formal de G0** que redefina su alcance.

---

## 4. Propuesta técnica de seguimiento para el operador (estudio conjunto de `JudgeOwnership`, NO enviada)

> **Estado:** Borrador preparado para continuar la conversación con el Equipo de ¡Acepta el reto! tras su respuesta del 28-12-2026. **No se ha enviado ninguna comunicación ni realizado ninguna petición al juez.**

```text
Seguimiento sobre el mecanismo de acreditación de titularidad y fecha de vigencia:

Muchas gracias por vuestra respuesta y por autorizar la fase experimental de asistencia al envío.
Confirmamos que mantendremos desactivada la consulta automática a /ws/submission/{id} hasta
acordar conjuntamente el mecanismo de titularidad y que os remitiremos el informe anonimizado
al completar las pruebas con cuentas propias en Chrome, Chromium y Brave (Java, C y C++).

1. Aclaración operativa menor sobre G1:
   - ¿Confirmáis si los 90 días iniciales cuentan desde el 28/12/2026 (hasta el 28/03/2027) o
     desde algún hito posterior, y si preferís este mismo canal de contacto para incidencias y
     avisos de revocación?

2. Opciones que proponemos estudiar conjuntamente para acreditar titularidad previa sin cookies
   ni credenciales:
   a) Recibo firmado efímero (JWS/Ed25519, TTL <= 5 min) asociado al envío aceptado que vincule
      (submissionId, userId, problemId, language, exp, jti) verificable offline con vuestra clave
      pública.
   b) Token personal de solo lectura (o endpoint autenticado por cuenta) que solo devuelva envíos
      del propio titular y devuelva 403/404 para cualquier otro envío, con revocación por el usuario.

Quedamos a vuestra disposición para adaptar Algora a la alternativa que consideréis más sencilla y
segura para vuestra infraestructura.
```
