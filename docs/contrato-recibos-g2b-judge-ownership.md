# Contrato técnico propuesto G2-B — Recibos criptográficos de titularidad (`JudgeOwnership`) y recepción automática de veredictos

> **Estado actual (28-12-2026):** **PROPUESTA TÉCNICA OFFLINE — DESACTIVADA EN PRODUCCIÓN (`retolab.judge.lookup-enabled=false`, `retolab.judge.receipt.enabled=false`).**
> Este documento define el contrato verificable offline implementado en Algora para estudiar conjuntamente con el Equipo de ¡Acepta el reto! antes de activar cualquier consulta real a `GET /ws/submission/{id}` (issue `#136`).

---

## 1. Principio de seguridad y precondición G1

Conforme a la respuesta oficial del operador del 28-12-2026:
- La consulta automática a `GET /ws/submission/{id}` solo está permitida para envíos cuya **titularidad haya sido acreditada previamente**.
- Un `accountId` autodeclarado, una URL `/problem/submission.php?id=<num>`, el emparejamiento MV3 o la correlación `S8` **no prueban titularidad**.
- Mientras no exista un acuerdo firmado y el operador no emita los recibos o credenciales acordados, Algora mantiene `lookup=false` y `receipt=false` (*fail-closed*).
- Los errores de compilación (`CE`) no se raspan: la interfaz muestra únicamente un enlace directo a `https://aceptaelreto.com/problem/submission.php?id=<num>`.

---

## 2. Especificación del recibo efímero JWS (Ed25519)

Formato: **JWS compacto** (`<base64url(header)>.<base64url(payload)>.<base64url(signature)>`), tamaño máximo `4096` bytes.

### Cabecera (`header`)
```json
{
  "alg": "EdDSA",
  "typ": "algora-judge-receipt+jwt",
  "kid": "aer-2027-q1"
}
```
- `alg`: **obligatoriamente** `"EdDSA"` (se rechazan `none`, `HS256`, `RS256` u otros).
- `typ`: opcional; si está presente debe ser exactamente `"algora-judge-receipt+jwt"`.
- `kid`: obligatorio, patrón `^[A-Za-z0-9._-]{1,64}$`.

### Carga (`payload`)
```json
{
  "iss": "https://aceptaelreto.com",
  "aud": "algora-judge-ownership",
  "sub": "123456",
  "submission_id": "987654321",
  "problem_id": 116,
  "language": "JAVA",
  "jti": "rcpt-0194abcd-1234-7000-8000-000000000001",
  "iat": 1798468800,
  "exp": 1798469100
}
```
| Campo | Regla de validación |
|---|---|
| `iss` | Coincidencia exacta con `issuer` del conjunto de claves públicas configurado |
| `aud` | Exactamente `"algora-judge-ownership"` |
| `sub` | Cadena numérica canónica (`^[1-9][0-9]{0,15}$`) igual a `judge_profile.account_id` (y `expected_account` si existe) |
| `submission_id` | Cadena numérica canónica igual a `judge_intent.observed_remote_id` |
| `problem_id` | Entero positivo igual a `judge_intent.problem_id` |
| `language` | `"JAVA"`, `"C"` o `"CPP"`, igual a `judge_intent.language` |
| `jti` | Identificador único anti-replay (`^[A-Za-z0-9._:-]{8,128}$`), de un solo uso por `(issuer, jti)` |
| `iat` | Entero epoch en segundos; no puede adelantarse más de 30 s respecto al reloj UTC |
| `exp` | Entero epoch en segundos; `now < exp`, `exp > iat` y `exp - iat <= 300` (máximo 5 minutos) |

### Conjunto de claves públicas del operador (`retolab.judge.receipt.keyset-file`)
Archivo local JSON (`<= 64 KiB`), recargado reactivamente por `(size, mtime)` sin red:
```json
{
  "issuer": "https://aceptaelreto.com",
  "audience": "algora-judge-ownership",
  "keys": [
    {
      "kid": "aer-2027-q1",
      "publicKeyBase64Url": "<32 bytes crudos o 44 bytes SPKI Ed25519>",
      "status": "ACTIVE"
    }
  ]
}
```
- Cambiar `status` a `"REVOKED"`, eliminar el archivo o corromperlo invalida inmediatamente cualquier prueba asociada en `JudgeOwnership.find(intentId)` (*fail-closed*).

---

## 3. Almacenamiento, anti-replay y ciclo de vida en Algora

- **Endpoint local:** `POST /api/v1/judge-submissions/{id}/ownership-receipt` (protegido por `LocalApiFilter` y `X-RetoLab-Workspace`). Con `retolab.judge.receipt.enabled=false` devuelve `403 recibos_desactivados`.
- **Solo en RAM (`JudgeReceiptOwnershipStore`):** nunca se persiste el recibo ni la firma en PostgreSQL ni en Backup v6.
- **Correspondencia de 8 campos (`JudgeOwnership.Proof`):** `intentId`, `generation`, `judge`, `profileEpoch`, `accountId`, `remoteId`, `problemId`, `language`.
- **Revocación automática:** al cancelar el intento (`DELETE /judge-submissions/{id}`), cambiar o borrar `judge_profile`, sustituir/restaurar el espacio de trabajo, expirar el recibo o revocar el `kid` en disco.
- **Límites operativos confirmados (V23):** `1` petición simultánea, `>= 10 s` entre peticiones desde el cierre anterior, máximo `8` consultas por envío, ventana `<= 5 min` (acotada por `exp` del recibo) y parada global persistente ante HTTP `403`/`429` respetando `Retry-After`.

---

## 4. Flujo de estados y visualización en la interfaz

```mermaid
flowchart LR
    PREPARED --> CLAIMED
    CLAIMED --> CANDIDATE["CANDIDATE (ID pasivo)"]
    CANDIDATE -->|"Recibo Ed25519 válido + lookup activo"| POLLING["POLLING (IQ / máx. 8)"]
    POLLING -->|"IQ (pendiente)"| POLLING
    POLLING -->|"Veredicto terminal"| OBSERVED["OBSERVED (WS_CONTRASTED)"]
    POLLING -->|"403 / 429 / mismatch / cuota / red"| RECONCILE
    CANDIDATE -->|"Confirmación humana"| DECLARED
    OBSERVED -->|"Confirmación humana + atestación"| DECLARED
    RECONCILE -->|"Confirmación humana"| DECLARED
```

Separación estricta en la interfaz (`JudgeActions.tsx`):
- **Evidencia del juez (`WS_CONTRASTED`):** muestra veredicto, tiempo (`ms`) y memoria (`KiB`) solo en `AC`/`PE`/`WA`, y puesto solo en `AC`. En `CE` ofrece enlace directo al juez sin raspar el detalle.
- **Integridad del código (`UNCHANGED`/`CHANGED`):** independiente del veredicto; avisa en rojo si el formulario se alteró antes del envío.
- **Confirmación humana (`attested`) y FSRS (`reviewRating`):** el trabajador de sondeo nunca escribe en `official_result` ni `learning_observation`; el usuario conserva la decisión final y la valoración FSRS opcional nunca se deduce ni preselecciona.

---

## 5. Requisitos pendientes con el operador para activar G2-B

1. Acuerdo escrito del mecanismo elegido (recibos Ed25519 aquí especificados o API autenticada por cuenta).
2. Especificación oficial de entrega del recibo tras el envío humano (sin cookies ni credenciales).
3. Publicación de clave(s) pública(s) iniciales y procedimiento de rotación/revocación de `kid`.
4. Confirmación explícita de los límites vigentes y habilitación de la fase experimental de lectura WS (`#136`).

## 6. Riesgos residuales

- Al almacenarse en memoria, un reinicio de la JVM borra las pruebas de recibos activas (comportamiento deliberado *fail-closed*; los intentos en `POLLING` pasan a `RECONCILE` al no acreditarse titularidad antes del siguiente GET).
- Si se acuerda una API autenticada por cuenta (Opción B) en lugar de recibos JWS, se añadirá el proveedor correspondiente detrás de la misma interfaz `JudgeOwnership` / `JudgeWsClient`.
