# Dossier técnico G2-B — Integración oficial de consulta automática de veredictos (`JudgeOwnership`)

> **Estado (28-12-2026):** **Implementación offline completa y desactivada por defecto (`lookup=false`, `receipt=false`).**
> Este dossier está preparado para remitirse al **Equipo de ¡Acepta el reto!** (`https://aceptaelreto.com/doc/contact.php`) como propuesta técnica concreta tras completar satisfactoriamente el piloto real G2-A (`Chromium × Java`, problema `#116`, sin perfil numérico y con `0` consultas WS).

---

## 1. Qué falta exactamente para pasar de offline a integración real

Hoy Algora ya dispone de todo el lado cliente/servidor probado de forma offline y simulada:
- Verificador offline **Ed25519** (`JudgeReceiptVerifier`, Java 21 con Ed25519 nativo y sin red, reutilizando Jackson del backend).
- Almacén en memoria con anti-replay `jti`, caducidad `<= 5 min` y revocación reactiva de `kid` (`JudgeReceiptOwnershipStore`).
- Cliente HTTP aislado de solo lectura (`JudgeWsClient`: sin cookies, sin redirecciones, tope `64 KiB`, verificación DNS pública, `Retry-After` estricto).
- Cuota persistente compartida (`JudgeRequestQuota`, Flyway V23: `1` en vuelo, `>= 10 s` entre peticiones desde el cierre anterior, `<= 8` consultas/envío, ventana `<= 5 min`, parada global ante `403`/`429`).
- Interfaz reactiva (`JudgeActions.tsx`) que muestra progreso `IQ` y veredictos `WS_CONTRASTED` sin recargar la página, manteniendo separadas evidencia remota, integridad del código, confirmación humana y valoración FSRS.

**Lo único que falta son acuerdos externos con el operador:**
1. Confirmar el mecanismo elegido (recibos Ed25519 **Opción A** o API autenticada por cuenta **Opción B**).
2. Especificar cómo se entrega el recibo o token al usuario tras su envío manual (sin compartir cookies ni contraseñas).
3. Publicar la(s) clave(s) pública(s) iniciales (`kid`) y la política de rotación/revocación.
4. Autorizar por escrito el inicio de la fase experimental de lectura `GET /ws/submission/{id}`.

---

## 2. Opción A (recomendada) — Contrato de recibos efímeros Ed25519

Especificación completa en [`contrato-recibos-g2b-judge-ownership.md`](contrato-recibos-g2b-judge-ownership.md). Resumen para revisión del operador:

- **Formato:** JWS compacto (`header.payload.signature`), máximo `4096` bytes, **solo** `alg: "EdDSA"` (Ed25519), `kid` obligatorio, `typ: "algora-judge-receipt+jwt"` opcional; se rechazan `crit` y cualquier cabecera extra (`jwk`, `jku`, `x5u`, `b64`, etc.).
- **Claims obligatorios:**
  - `iss`: identificador oficial del emisor (p. ej. `https://aceptaelreto.com`).
  - `aud`: `"algora-judge-ownership"`.
  - `sub`: ID numérico canónico de la cuenta propietaria del envío.
  - `submission_id`: ID numérico canónico del envío recién aceptado.
  - `problem_id`: entero positivo del problema.
  - `language`: `"JAVA"`, `"C"` o `"CPP"`.
  - `jti`: identificador único anti-replay (`8..128` caracteres seguros).
  - `iat` / `exp`: enteros epoch en segundos, con `exp - iat <= 300` (máx. `5` min) y `iat <= now + 30 s`.
- **Acreditación previa al GET:** Algora comprueba offline la firma Ed25519 y la coincidencia exacta de los **8 campos** (`intentId`, `generation`, `judge`, `profileEpoch`, `accountId == sub`, `remoteId == submission_id`, `problemId`, `language`). Si cualquiera diverge, **no realiza ninguna petición HTTP**.

### Mecanismo oficial de entrega del recibo (sin cookies ni credenciales)
Cualquiera de estas vías acordadas resulta compatible:
1. Campo oficial visible/copiable por el usuario en la confirmación de envío (p. ej. botón «Copiar recibo de titularidad») para pegarlo manualmente en Algora.
2. Cabecera/elemento oficial dedicado en la página de redirección de envío propio (`submission.php?id=...`) autorizado expresamente para lectura pasiva por la extensión MV3 (nunca cookies, nunca HTML privado ni errores de compilación).

### Rotación y revocación de claves (`kid`)
- Conjunto de claves públicas JSON (`<= 64 KiB`) con `issuer`, `audience` y `keys: [{ kid, publicKeyBase64Url, status: "ACTIVE" | "REVOKED" }]`.
- Algora lee el archivo sin seguir enlaces simbólicos (`NOFOLLOW_LINKS`) y detecta cualquier cambio por SHA-256 del contenido:
  - **Rotación sin corte:** añadir el nuevo `kid` como `ACTIVE` antes de retirar el anterior.
  - **Revocación inmediata:** marcar `status: "REVOKED"` (invalida al instante cualquier prueba asociada en RAM antes del siguiente GET). Si ninguna clave queda `ACTIVE`, la verificación se apaga automáticamente (*fail-closed*).

---

## 3. Consulta autorizada, cuotas, caducidad y errores

| Parámetro | Valor garantizado en Algora (V23) |
|---|---|
| Endpoint | `GET https://aceptaelreto.com/ws/submission/{id}` (sin cookies, sin redirecciones, sin scraping) |
| Concurrencia | Máximo `1` petición simultánea por instalación (`judge_request_gate`) |
| Intervalo mínimo | `>= 10 s` desde el **cierre** de la petición anterior |
| Máximo por envío | `8` consultas (`judge_submission_budget`, huella SHA-256 con sal) |
| Ventana máxima | `<= 5 min` (y nunca posterior a `exp` del recibo) |
| HTTP `403` | Parada **global y persistente** permanente hasta revisión humana autorizada |
| HTTP `429` | Parada **global y persistente** respetando cabecera `Retry-After` estricta (RFC 9110; si falta, es múltiple, inválida o `> 24 h`, parada indefinida) |
| `CE` (error compilación) | **Sin scraping:** solo enlace directo a `submission.php?id={id}` |
| Reinicio inesperado JVM | *Fail-closed:* los recibos viven solo en RAM; al reiniciar se pierden y el intento pasa a `RECONCILE` sin GET |
| Privacidad / backups | Los recibos, tokens y firmas **nunca** se persisten en PostgreSQL, backups JSON v6, `toString()` ni logs |

---

## 4. Opción B (alternativa) — API autenticada oficial por cuenta

Si ¡Acepta el reto! prefiere no emitir recibos JWS por envío, Algora puede adaptarse mediante una PR dedicada a una **API autenticada oficial de solo lectura**:
- Token personal de solo lectura (PAT revocable por el usuario) u OAuth2 con alcance mínimo `submissions:read:own`.
- El propio servidor del juez restringe la lectura a los envíos del titular y responde `403`/`404` para cualquier otro ID.
- Almacenamiento local operativo excluido de Backup v6, revocable inmediatamente desde Ajustes y vinculado a `profileEpoch`.
- Se mantienen exactamente las mismas cuotas (`1` en vuelo, `>= 10 s`, `<= 8`, `<= 5 min`) y paradas `403`/`429`.

---

## 5. Solicitud profesional lista para enviar (`https://aceptaelreto.com/doc/contact.php`)

> *No enviada automáticamente. Revisa los datos y remítela manualmente cuando decidas iniciar la coordinación de G2-B.*

```text
Asunto: Propuesta técnica para acreditación de titularidad en G2-B (Algora)

Hola, equipo de ¡Acepta el reto!:

Gracias de nuevo por la autorización experimental de asistencia al envío (G2-A). Confirmamos que
ya hemos completado la primera prueba piloto real en Chromium con Java de forma satisfactoria
(autorrelleno exacto tras clic expreso, envío manual, captura pasiva del identificador y cero
consultas a /ws/submission/{id}).

Siguiendo vuestra recomendación, hemos mantenido deshabilitada la consulta automática de resultados
y hemos desarrollado de forma exclusivamente offline la infraestructura propuesta para acreditar la
titularidad previa de cada envío sin compartir credenciales ni cookies de sesión.

Nos gustaría consultaros qué alternativa os resulta más sencilla y segura para vuestra plataforma:

1. Opción A (recibos firmados efímeros Ed25519 / JWS):
   - Un recibo compacto (<= 4 KiB, alg="EdDSA", TTL <= 5 min) asociado al envío aceptado con los
     campos (iss, aud, sub, submission_id, problem_id, language, jti, iat, exp).
   - Verificación 100 % offline en Algora mediante vuestra clave pública (con soporte de rotación y
     revocación por kid).
   - Entrega oficial tras el envío manual (por ejemplo, un valor copiable por el usuario o un campo
     específico autorizado para lectura pasiva).

2. Opción B (API autenticada por cuenta / token personal de solo lectura):
   - Un token revocable por el usuario que solo permita consultar sus propios envíos (403/404 ante
     envíos ajenos).

En cualquiera de los dos casos mantenemos intactos los límites acordados: 1 petición simultánea,
>= 10 s entre consultas, máximo 8 consultas por envío, ventana <= 5 min, parada inmediata ante
HTTP 403/429 respetando Retry-After, sin scraping de errores de compilación y almacenamiento local
y privado únicamente de envíos propios.

Quedamos a vuestra disposición para adaptar Algora al formato y procedimiento de entrega/rotación
que consideréis oportunos. Una vez completada la matriz restante de pruebas G2-A os enviaremos
también el informe anonimizado correspondiente.

Un saludo,
```
