# Fuentes legítimas de titularidad (`JudgeOwnership`) y autorización adicional requerida (G1)

> **Estado actual:** **G0 ratificada** (26-12-2026) · **G1 PENDIENTE** · **Fuente de titularidad en producción: AUSENTE** · **NO-GO para WS real ni publicación de `v1.2.0`.**
> Este documento no concede autorización ni solicita todavía permiso externo; prepara la decisión técnica y normativa antes de contactar con el operador de ¡Acepta el reto!.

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

## 2. Evaluación de posibles fuentes legítimas de titularidad

| Opción | Mecanismo | Cumple sin cookies / sin scraping / sin red previa | Requisitos del operador | Viabilidad práctica |
|---|---|---|---|---|
| **1. Recibo o aserción firmada por el operador** *(ideal)* | Al aceptar un envío en `send.php`, el juez entrega un recibo firmado de vida corta (p. ej. token JWS/Ed25519 en respuesta/cabecera/endpoint autorizado) ligado a `(submissionId, userId, problemId, language, exp)` verificable localmente con la clave pública del operador. | **Sí** (verificación criptográfica offline, sin cookies ni scraping ni red previa). | Cambios en servidor por parte de ¡Acepta el reto! y publicación de clave pública + política de rotación/revocación. | Baja salvo interés explícito del operador. |
| **2. API autenticada acotada al propio usuario (OAuth2 / token de solo lectura)** | En lugar del WS anónimo `/ws/submission/{id}`, el operador ofrece un token personal de solo lectura o flujo OAuth2 cuya API solo devuelve envíos del titular autenticado (`403`/`404` para IDs ajenos). | **Sí** para el aislamiento de terceros (sin cookies de sesión web y con revocación nativa del token). Requeriría almacenar el token fuera de copias JSON con cifrado/alcance mínimo y adaptar `JudgeWsClient`. | Soporte de tokens/API autenticada por ¡Acepta el reto! y autorización expresa en G1. | Baja salvo existencia de API autenticada oficial. |
| **3. Contraste de identidad en el DOM autenticado de `submission.php`** | La extensión MV3 leería en `submission.php` tanto el usuario autenticado mostrado en la interfaz como el autor del envío y los compararía antes de informar a Algora. | **No.** Vulnera la regla actual de G0/G1 («leer únicamente el parámetro `id` de la URL, sin leer HTML de `submission.php`»), depende de selectores DOM modificables por la página y no constituye evidencia independiente del origen web. | Prohibido bajo G0/G1 vigentes. Exigiría permiso expreso del operador para leer ese fragmento del DOM **y** enmienda formal de G0. | Desaconsejada (frágil y amplía superficie de lectura HTML). |
| **4. Consulta previa al listado público del usuario (`/ws/user/{id}/...`)** | Consultar un listado público por `accountId` para comprobar si `remoteId` figura bajo esa cuenta antes de consultar `/ws/submission/{id}`. | **No.** Utiliza red previa (viola el contrato sin-red de `JudgeOwnership`), consume cuota adicional y el `accountId` sigue siendo autodeclarado, por lo que no prueba que el usuario local sea dueño de esa cuenta. | Exigiría permiso explícito G1 adicional para ese endpoint y su cuota, y aun así no cerraría la autodeclaración. | No satisface el requisito de titularidad independiente. |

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

## 4. Adenda borrador para la consulta G1 (NO enviada)

> **Estado:** Borrador listo para anexar a la consulta de `docs/juez-oficial-autorizacion-y-operacion.md` en `https://aceptaelreto.com/doc/contact.php`. **No se ha enviado ninguna comunicación ni realizado ninguna petición al juez.**

```text
Punto adicional sobre verificación de titularidad antes de consultar /ws/submission/{num}:

Para evitar consultar por error envíos de terceros, Algora bloquea actualmente cualquier
petición a /ws/submission/{num} si no existe una prueba previa de que el envío pertenece
al propio usuario.

¿Nos podríais indicar cuál de estas opciones consideráis aceptable?
a) Si existe algún mecanismo oficial (token personal de solo lectura, API autenticada por
   cuenta o comprobante verificable) para acreditar la titularidad del envío antes de consultar.
b) En caso de no existir, si autorizáis expresamente realizar como máximo una única consulta
   GET /ws/submission/{num} sin cookies exclusivamente tras un envío manual preparado desde
   la extensión en la misma pestaña (nunca para IDs tecleados a mano), descartando de inmediato
   la respuesta sin guardarla ni reintentarla si user.id, problem.num o language no coinciden,
   y manteniendo en todo caso vuestras cuotas, vigencia y capacidad de revocación.
c) Si preferís que no se realicen consultas al WS y limitar el alcance exclusivamente a la
   asistencia local en send.php (o únicamente al flujo manual sin extensión).
```
