# Dossier técnico G2-B — Integración oficial de consulta automática de veredictos (`JudgeOwnership`)

> **Estado (28-12-2026):** **Diseño Ed25519 (Opción A) aceptado en principio por el operador — SIN autorización operativa (`lookup=false`, `receipt=false`, `#136` abierta).**
> Tras completar satisfactoriamente el piloto real G2-A (`Chromium × Java`, problema `#116`, sin perfil numérico y con `0` consultas WS), el **Equipo de ¡Acepta el reto!** respondió el **28-12-2026** vía `https://aceptaelreto.com/doc/contact.php` (evidencia original íntegra archivada en privado fuera del repositorio Git por contener saludo personal) considerando adecuado el mecanismo de recibos JWS compactos firmados con Ed25519. **Aceptar el diseño no autoriza operar `GET /ws/submission/{id}`:** el operador dejó claves públicas, consulta WS y fase experimental en condicional.

---

## 1. Qué falta exactamente para pasar de offline a integración real

Hoy Algora ya dispone de todo el lado cliente/servidor probado de forma offline y simulada:
- Verificador offline **Ed25519** (`JudgeReceiptVerifier`, Java 21 con Ed25519 nativo y sin red, reutilizando Jackson del backend).
- Almacén en memoria con anti-replay `jti`, caducidad `<= 5 min` y revocación reactiva de `kid` (`JudgeReceiptOwnershipStore`).
- Cliente HTTP aislado de solo lectura (`JudgeWsClient`: sin cookies, sin redirecciones, tope `64 KiB`, verificación DNS pública, `Retry-After` estricto).
- Cuota persistente compartida (`JudgeRequestQuota`, Flyway V23: `1` en vuelo, `>= 10 s` entre peticiones desde el cierre anterior, `<= 8` consultas/envío, ventana `<= 5 min`, parada global ante `403`/`429`).
- Interfaz reactiva (`JudgeActions.tsx`) que muestra progreso `IQ` y veredictos `WS_CONTRASTED` sin recargar la página, manteniendo separadas evidencia remota, integridad del código, confirmación humana y valoración FSRS.

**Lo único que falta son acuerdos externos concretos con el operador (la Opción A —recibos Ed25519— ya fue aceptada en principio el 28-12-2026):**
1. **Claves públicas oficiales y ciclo de vida:** publicar la(s) clave(s) pública(s) iniciales (`kid`, material Ed25519) y documentar el procedimiento de rotación y revocación.
2. **Detalles definitivos de interoperabilidad:** confirmar el valor literal de `iss`, el formato y visibilidad de `sub` para el usuario (el perfil web actual no muestra un ID numérico), los tipos exactos de claims/`typ` en cabecera JWS y el mecanismo oficial de entrega del recibo en `submission.php` (sin cookies ni contraseñas).
3. **Autorización expresa de la fase experimental controlada:** confirmar por escrito los límites aplicables, la fecha de inicio y la vigencia para habilitar `GET /ws/submission/{id}`.

> **Nota sobre la separación entre diseño y operación:** mientras estos tres puntos no queden resueltos y confirmados por escrito, Algora mantiene obligatoriamente **`lookup=false`**, **`receipt=false`**, `hasOwnershipSource() == false` y la issue **`#136` abierta**.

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

## 5. Seguimiento profesional listo para enviar (`https://aceptaelreto.com/doc/contact.php`)

> *No enviado automáticamente. Revisa los datos y remítelo manualmente para concretar los cinco puntos pendientes tras la aceptación de principio del 28-12-2026.*

```text
Asunto: Concreción técnica para iniciar la fase experimental de recibos Ed25519 (Algora)

Hola, equipo de ¡Acepta el reto!:

Muchas gracias por revisar la propuesta y confirmar que el mecanismo de recibos criptográficos
Ed25519 (JWS compacto) resulta adecuado. Confirmamos también que el envío seguirá siendo
exclusivamente manual y que Algora mantendrá separada la acreditación de titularidad del envío
respecto a la integridad del código.

Para alinear exactamente la interoperabilidad antes de preparar la fase experimental controlada,
¿podríais confirmarnos estos cinco puntos?

1. Formato exacto de los claims y cabecera JWS:
   - Valor literal de `iss` (por ejemplo, `https://aceptaelreto.com`).
   - Cabecera JWS: `alg: "EdDSA"`, `kid` y si incluiréis `typ` (opcionalmente
     `algora-judge-receipt+jwt`, sin `crit` ni cabeceras adicionales).
   - `sub`: formato exacto del identificador de cuenta (numérico u otro) y dónde puede
     consultarlo el usuario en su perfil para vincularlo en Algora.
   - `submission_id` (cadena numérica), `problem_id` (entero positivo), `language`
     (`"JAVA"`, `"C"` o `"CPP"`), `jti` (identificador único anti-replay) e `iat`/`exp`
     (enteros Unix epoch en segundos, con `exp - iat <= 300`).

2. Entrega del recibo en la página del envío:
   - ¿El usuario lo copiará manualmente desde un campo/botón en `submission.php` para pegarlo
     en Algora, o preferís además un elemento/atributo oficial documentado que la extensión
     pueda leer de forma pasiva (sin cookies ni credenciales)?

3. Claves públicas iniciales y rotación/revocación:
   - Clave pública Ed25519 inicial con su `kid` (en formato JWK, SPKI o 32 bytes Base64URL)
     y el procedimiento/canal que utilizaremos para rotación y revocación de claves.

4. Límites de la fase experimental controlada:
   - Confirmación de los límites ya establecidos: 1 petición simultánea, >= 10 s entre
     consultas, máximo 8 consultas por envío, ventana <= 5 min, parada inmediata ante
     HTTP 403/429 respetando Retry-After y consulta directa de errores de compilación (CE)
     en vuestra web.

5. Activación de la fase experimental controlada:
   - Fecha de inicio, vigencia y criterios que deseéis para esa fase controlada con cuentas
     propias (mantendremos `GET /ws/submission/{id}` deshabilitado hasta vuestra confirmación
     expresa).

Mientras tanto seguimos completando las pruebas de la matriz G2-A con consulta automática
desactivada para enviaros el informe anonimizado completo.

Un saludo,
```
