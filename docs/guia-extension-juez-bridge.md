# Guía de instalación y uso de Algora Judge Bridge (Chrome y Brave)

> **G0 ratificada el 26-12-2026. G1 experimental acreditada (G2-A / G2-A+ / G2-A++). `NO-GO` para producción hasta completar G2 y G3; G2-B (`lookup` / `receipt`) sigue bloqueada.**
> Por defecto, Algora arranca con `retolab.judge.bridge-enabled=false`, `bridge-verdict-observe-enabled=false`, `bridge-background-tab-enabled=false`, `bridge-auto-submit-enabled=false`, `lookup-enabled=false` y `receipt.enabled=false`. El flujo manual **`D+`** funciona siempre sin extensión, sin cuenta vinculada y sin conexión externa. Antes de activar un piloto, acredita la procedencia de la autorización vigente; el manifiesto local y la coincidencia del hash no acreditan por sí solos la autenticidad.

---

## 1. Qué hace (y qué no hace) Algora Judge Bridge

- **Qué hace:**
  - En modo **G2-A / G2-A+**: tras un clic explícito del usuario en el popup de la extensión, solicita un único reclamo (`claim`) al servidor local de Algora, comprueba el `SHA-256` del código y **rellena** el `textarea` (incluido CodeMirror 3.18.1) y el `select` de lenguaje en `https://aceptaelreto.com/problem/send.php?id=<n>`. Tras el envío **manual** del usuario, observa el parámetro numérico `id` en `/problem/submission.php?id=<n>` y, si G2-A+ está autorizado (`passive_submission_verdict`), observa pasivamente el veredicto visible mediante `MutationObserver`.
  - En modo **G2-A++** (desactivado por defecto; requiere flags explícitos y los 7 alcances G1 incluyendo `user_initiated_auto_submit` y `background_submission_tab`): tras un único clic explícito del usuario en **«Enviar al juez»** desde Algora, recibe una señal pura sin payload (`algora:judge-bridge-wake`), abre una pestaña secundaria (`active: false`), verifica sesión existente, formulario, lenguaje e integridad exacta `SHA-256`, solicita una autorización atómica de **un solo uso** (`/authorize-submit`), ejecuta **como máximo un** `form.requestSubmit(submitControl)` protegido por una compuerta `submit` post-CodeMirror (`event.preventDefault()` ante cualquier discrepancia), observa pasivamente `IQ → veredicto terminal`, actualiza Algora sin recargar y cierra automáticamente la pestaña secundaria.
- **Qué no hace:** jamás realiza envíos autónomos, masivos, periódicos ni reintentos automáticos tras autorizar un envío; no inicia sesión, no lee ni almacena contraseñas ni cookies, no elude CAPTCHA/anti-bot, no realiza consultas WS (`/ws/submission/{id}`) ni recargas automáticas y no extrae errores privados de compilación (`CE`).
- **Honestidad epistémica:** el juez oficial no certifica qué código recibió. Un veredicto observado en página (`OBSERVED_ID`) o consultado mediante WS (`WS_CONTRASTED`, G2-B desactivada) requiere siempre confirmación humana explícita (`attested: true`, `binding=DECLARADO`).

---

## 2. Elegir el perfil adecuado (nativo vs portátil)

| Perfil | Archivo ZIP generado | Origen permitido | Cuándo usarlo |
|---|---|---|---|
| **Nativo** | `algora-judge-bridge-native-<versión>.zip` | `http://127.0.0.1:8741` | Desarrollo o instalación estándar (`./scripts/dev`) |
| **Portátil** | `algora-judge-bridge-portable-<versión>.zip` | `http://127.0.0.1:18741` | Paquete portátil de Algora |

Para generar ambos paquetes ZIP deterministas (sin `tests/`) y sus sumas SHA-256:

```bash
./scripts/package-extension.sh
# Opcional: indicar referencia Git y carpeta de salida
./scripts/package-extension.sh --ref HEAD --out dist/extension
```

Verifica la integridad antes de descomprimir:

```bash
cd dist/extension
sha256sum -c SHA256SUMS
```

---

## 3. Instalación en Chrome y Brave

1. Descomprime el ZIP del perfil correspondiente en una carpeta **permanente** (por ejemplo, `~/Algora/judge-bridge`). Si borras o mueves esa carpeta, el navegador desactivará la extensión.
2. Abre la página de extensiones:
   - **Chrome:** `chrome://extensions`
   - **Brave:** `brave://extensions`
3. Activa el interruptor **Modo de desarrollador** (esquina superior derecha).
4. Pulsa **Cargar descomprimida** y selecciona la carpeta descomprimida (la que contiene directamente `manifest.json`).
5. Comprueba que aparece **Algora Judge Bridge** con un único permiso declarado (`storage`) y sin errores de carga.
6. Copia el **ID de 32 letras minúsculas (`a`–`p`)** que asigna el navegador debajo del nombre de la extensión.

> **Sugerencia:** fija el icono de *Algora Judge Bridge* en la barra de herramientas para abrir el popup rápidamente desde `send.php`.
>
> **Nota Google Chrome 137+ / 151+:** las compilaciones comerciales de Google Chrome desactivan la bandera de línea de comandos `--load-extension`. Para pruebas autorizadas (`G2`), realiza siempre la carga descomprimida manualmente desde `chrome://extensions`. Las suites automatizadas MV3 verifican **Playwright Chromium** y **Brave Browser**.

### Notas específicas de Brave y Brave Shields

- Brave usa Chromium MV3, pero **Brave Shields** añade protecciones de fingerprinting y bloqueos de red/almacenamiento de terceros.
- *Algora Judge Bridge* solo se comunica con `http://127.0.0.1:8741` (o `:18741`) desde el *service worker* de la extensión (`host_permissions`), nunca desde un script de página; no añade excepciones ni desactiva Shields en `aceptaelreto.com`.
- Si durante una prueba autorizada (`G2`) Brave Shields bloqueara el envío o la redirección del propio sitio, compruébalo en la barra de Shields y regístralo como incidencia; **nunca** modifiques la política de seguridad del puente para sortear un bloqueo del navegador.
- El **ID de 32 letras** puede ser distinto en Chrome y en Brave (y si cambias la ruta de la carpeta). Configura todos los IDs autorizados separados por comas en `RETOLAB_JUDGE_BRIDGE_EXTENSION_IDS`.

---

## 4. Configurar Algora (ensayo G2 aislado tras acreditar G1)

Arranca Algora indicando explícitamente el ID o los IDs de 32 letras de tu extensión:

```bash
export RETOLAB_JUDGE_BRIDGE_EXTENSION_IDS="abcdefghijklmnopabcdefghijklmnop"
# O mediante argumentos de arranque Spring Boot:
# --retolab.judge.bridge-enabled=true
# --retolab.judge.bridge-extension-ids=abcdefghijklmnopabcdefghijklmnop
```

> Mientras G1 siga en contraste, **no** actives `lookup-enabled` ni `bridge-enabled` contra el juez real. Tras acreditar G1, limitar el ensayo a los alcances autorizados.
> Para WS también falta una fuente de titularidad admitida por el operador. El candidato conserva el ID para conciliación manual; activar el flag por sí solo no permite consultar.

---

## 5. Emparejamiento inicial (código de un solo uso, 90 s)

1. Abre Algora en `http://127.0.0.1:5173` y ve a **Ajustes → Juez oficial (¡Acepta el reto!)**.
2. En la sección **Extensión Algora Judge Bridge**, verifica o pega el ID de 32 letras de la extensión y pulsa **Generar código de emparejamiento**. **No necesitas introducir ningún ID numérico de usuario** para operar en modo asistencia **G2-A** (`lookup=false`).
3. Antes de que caduque (**90 segundos**, un solo uso), haz clic en el icono de **Algora Judge Bridge** en la barra del navegador.
4. Pega el código en el popup y pulsa **Vincular**. Cuando aparezca **Vinculada**, vuelve a Ajustes.
   Sin recargar, comprueba **Emparejada**, la desaparición del código y el botón **Desvincular extensión**.
5. La sesión se guarda **exclusivamente en memoria de sesión (`chrome.storage.session`)** con `TRUSTED_CONTEXTS`: caduca tras **10 min** de inactividad o **30 min** absolutos, y se borra al cerrar el navegador.
6. *Opcional (solo G2-B / `lookup=true`):* el bloque **Cuenta autodeclarada** queda plegado porque la consulta automática WS permanece deshabilitada hasta acordar `JudgeOwnership` con el operador. No introduzcas identificadores ficticios ni de terceros.

---

## 6. Flujo diario de uso

### Modo G2-A++ (1 clic desde Algora, cuando los 7 alcances G1 están activos)

1. En el editor de Algora, elige tu lenguaje (**Java**, **C** o **C++**) y pulsa una sola vez **«Enviar al juez»** (el botón **«Envío manual (D+)»** sigue siempre disponible como respaldo). *Si acabas de instalar o reinstalar la extensión con la ventana de Algora ya abierta, recarga Algora una vez (`Ctrl+R`) antes del primer envío para que el navegador inyecte el script de aviso `content_algora.js`.*
2. Algora prepara el intento con su `SHA-256`, muestra el progreso en vivo sin salir de Algora (*Preparando envío* → *Conectando con el juez en segundo plano* → *Formulario reconocido* → *Verificando solución e integridad SHA-256* → *Enviando solución autorizada* → *En cola (IQ)* → *Veredicto observado*) y despierta la extensión mediante una señal pura sin payload.
3. Si falta sesión en el navegador, aparece un CAPTCHA o el formulario no se reconoce, la extensión **no envía nada** (0 POST), cierra la pestaña secundaria y muestra **Intervención requerida** con enlace directo a ¡Acepta el reto!.
4. Si ocurre cualquier fallo o cierre de pestaña **después** de autorizar el envío, Algora pasa a **Resultado incierto (`AUTO_SUBMIT_UNCERTAIN` / `RECONCILE`)** y **nunca reintenta automáticamente** para evitar duplicados.
5. Cuando aparece el veredicto observado en página (`OBSERVED_ID`, chip neutral diferenciado de WS), pulsa **«Confirmar resultado»**, revisa y marca la atestación humana (`attested`) para guardar el resultado oficial (`binding=DECLARADO`) y actualizar el aprendizaje adaptativo.

### Modo G2-A / G2-A+ (asistencia manual con popup)

1. En el editor de Algora, elige tu lenguaje (**Java**, **C** o **C++**) y pulsa **Preparar con extensión** (el botón **Enviar al juez** conserva siempre el canal manual `D+`).
2. Algora congela una revisión exacta con su `SHA-256` y abre `https://aceptaelreto.com/problem/send.php?id=<n>` en una pestaña nueva.
3. En esa pestaña, abre el popup de **Algora Judge Bridge**:
   - Pulsa **Buscar intento pendiente** (`FETCH_PENDING`).
   - Lee el aviso de privacidad, marca la casilla de confirmación y pulsa **Preparar formulario en esta pestaña**.
   - El código fuente **nunca** se muestra dentro del popup.
4. Verifica visualmente el código y el lenguaje en `send.php`, y **pulsa «Enviar» manualmente**.
5. Al redirigir a `submission.php?id=<num>`, la extensión reporta únicamente el `id` numérico y el informe local de cambio (`UNCHANGED` / `CHANGED` / `UNKNOWN`). Si el navegador **no** pasó por un `submit` real, la extensión **no** llama a `/observed`.
6. De vuelta en Algora, el diálogo **Confirmar AC** se actualiza automáticamente cuando hay un resultado `WS_CONTRASTED` (veredicto y métricas cuando aplican; `OL`/`OLE`, `IR`/`IE`, `TL`/`TLE`, `ML`/`MLE` sin métricas de tiempo/memoria/ranking).
7. Revisa el veredicto en Acepta el Reto, ajusta el desplegable si procede, marca la casilla de confirmación manual (`attested`) y pulsa **Confirmar** para guardar el resultado oficial y actualizar el seguimiento.

### Contrato explícito de canonicalización de saltos de línea (`CRLF` / `CR` / `LF`)

Para garantizar fidelidad estricta sin falsos bloqueos por diferencias estándar de representación en navegadores y editores HTML, Algora distingue seis elementos:

1. **Código original de la revisión:** bytes UTF-8 exactos guardados en la base de datos local de Algora (sin modificar `\r\n`, `\r`, `\n`, BOM, Unicode, tabulaciones, espacios finales, líneas vacías ni `$`).
2. **Hash del código original (`originalSha256` / `codeSha256`):** `SHA-256` calculado sobre los bytes UTF-8 exactos del código original; la extensión verifica siempre este hash al recibir `FILL_INTENT` y rechaza cualquier discrepancia (incluido enviar el hash del texto ya normalizado junto con un original CRLF) con `DIGEST_MISMATCH`.
3. **Código canónico del formulario (`canonicalCode`):** transformación mínima y única `code.replace(/\r\n?/g, '\n')`, equivalente al comportamiento estándar de `<textarea>.value` y CodeMirror 3.18.1 en DOM. No se alteran BOM, Unicode, emoji, tabulaciones, espacios finales, líneas vacías ni caracteres `$`.
4. **Hash del contenido autorizado (`canonicalSha256`):** `SHA-256` calculado sobre `canonicalCode`, comprobado de nuevo en `EXECUTE_AUTO_SUBMIT` junto con `originalSha256` y la igualdad carácter a carácter `textarea.value === canonicalCode` en la compuerta `integrityGate`. Cualquier diferencia sustantiva (por ejemplo, un espacio final, una tabulación, un BOM omitido o un `$` alterado) aborta con `CODE_DESYNC_ON_SUBMIT` (`0` POST) o se reporta como `CHANGED` en modo manual.
5. **Transformación estándar del transporte HTTP:** al serializar `<textarea>` como `application/x-www-form-urlencoded`, Chromium, Chrome y Brave convierten los saltos `\n` (LF) en `\r\n` (CRLF) en el cuerpo HTTP enviado al servidor. Es una transformación estándar del protocolo del navegador.
6. **Código descargado posteriormente:** el botón **Descargar** y la API de revisiones devuelven siempre los bytes originales de la revisión guardada en Algora, sin aplicar la canonicalización del formulario ni alterar su `SHA-256`.

---

## 7. Errores habituales y cómo resolverlos

| Situación / Código | Qué significa | Acción recomendada |
|---|---|---|
| **`401` (no autorizado)** | En rutas de sesión: sesión MV3 caducada, desvinculada o reinicio del backend. En `/pair/complete`: el código no fue aceptado (inválido, ya consumido o caducado; el backend devuelve `401` genérico y no diagnostica «caducado» por sí solo). La extensión **conserva** la sesión previa si existía. | Vuelve a generar un código de emparejamiento en **Ajustes → Juez oficial**. |
| **`403` (prohibido)** | En el puente: `Origin` o `X-RetoLab-Bridge` inválido, puente apagado o ID no permitido. En WS (`judge_poll_scope`): parada **permanente** por HTTP `403` del operador | Verifica el ID de 32 letras y flags. Si es un `403` de WS, **no** lo levantes sin autorización; usa **D+**. |
| **`409 espacio_cambiado` / `perfil_cambiado` / `nonce_repetido`** | Cambió el espacio de trabajo o el perfil numérico, o se repitió un nonce | La extensión borra la sesión automáticamente. Empareja de nuevo desde Ajustes. |
| **`409 reclamo_rechazado` / `integridad_codigo`** | El intento ya fue reclamado, pertenece a otra sesión del puente o falló la comprobación del código | El emparejamiento **se conserva**. Prepara un intento nuevo o usa **D+**. |
| **`409 puente_no_emparejado`** | Intentaste preparar un envío `BRIDGE` sin una sesión activa de la extensión | Empareja la extensión en **Ajustes → Juez oficial** (sin necesidad de ID numérico en G2-A) o usa **D+**. |
| **`429` / `UNLINK_UNCONFIRMED`** | Demasiadas peticiones locales o `Retry-After` remoto activo; en **desvinculación**, si el servidor responde `429`, `409 reclamo_rechazado`, `5xx`, timeout o error de red, la extensión **borra igualmente la sesión local** en memoria, **no** reintenta automáticamente y muestra `UNLINK_UNCONFIRMED`. | Verifica y revoca manualmente la sesión en **Ajustes → Juez oficial**. Si es un `429` de WS con plazo, espera a `blockedUntil`; si es indefinido, revisa [`juez-oficial-autorizacion-y-operacion.md`](juez-oficial-autorizacion-y-operacion.md). |
| **Aviso `CHANGED`** | El contenido del formulario cambió entre el autorrelleno y el evento `submit` | Comprueba manualmente qué código recibió Acepta el Reto antes de confirmar la revisión en Algora. |
| **Error de compilación (`CE`)** | La extensión **no** raspa el mensaje privado de compilación | Pulsa el enlace **Ver envío oficial** (`submission.php?id=<n>`) para consultarlo directamente en Acepta el Reto. |
| **Login, CAPTCHA o formulario desconocido** | La extensión no toca la página | Completa el envío manualmente usando **D+** (`Descargar` / `Copiar código`). |
| **`CLAIM_LOST` o tiempo de espera agotado (`BRIDGE_TIMEOUT`)** | Un `claim` no recibió respuesta clara en 10 s | Nunca se reintenta un `claim` perdido. Comprueba el estado en Algora y, si procede, cancela o usa **D+**. |

---

## 8. Desvincular la extensión y volver al flujo manual `D+`

1. En **Ajustes → Juez oficial**, pulsa **Desvincular extensión** (o usa el botón de desvinculación en el popup). Al desvincular, revocar o sustituir un emparejamiento, Algora aísla inmediatamente los intentos `BRIDGE` no terminales de la sesión anterior (`PREPARED` → `CANCELED`, `CLAIMED` → `RECONCILE`) sin tocar registros históricos (`CANDIDATE`, `OBSERVED`, `DECLARED`, `judge_link`, `official_result`) ni intentos `D+`. Solo una respuesta **`204 No Content`** confirma la revocación en el servidor (`serverRevoked: true`); si se obtiene `429`, error de red o fallo de servidor, el popup borra la sesión local (`localCleared: true`) pero muestra **`UNLINK_UNCONFIRMED`** para que verifiques y revoques en **Ajustes → Juez oficial** sin reintentos automáticos.
2. Opcionalmente, desactiva o elimina la extensión en `chrome://extensions` o `brave://extensions`.
3. Opcionalmente, pulsa **Eliminar perfil** en Ajustes.
4. Todo tu historial confirmado (`official_result`, `judge_link`, sesiones y aprendizaje) permanece intacto y **D+** sigue disponible siempre.

---

## 9. Referencias

- Para el contraste técnico *clean-room* frente a *AceptaElReto Sync v2.0*, la matriz de compatibilidad y los casos S1–S10, consulta [`contraste-tecnico-juez-bridge-sync.md`](contraste-tecnico-juez-bridge-sync.md).
- Antes del ensayo acredita G1 y sigue el [protocolo G2](juez-oficial-autorizacion-y-operacion.md). La activación general requiere además G2 y G3 acreditadas.
- La propuesta técnica offline de recibos criptográficos Ed25519 para habilitar la lectura automática G2-B (`lookup=false` y `receipt=false` por defecto) está documentada en [contrato-recibos-g2b-judge-ownership.md](contrato-recibos-g2b-judge-ownership.md).
- La ampliación opcional **G2-A+** (observación pasiva de la etiqueta visible del veredicto en la página correlacionada del envío, sin WS ni Ed25519, **desactivada por defecto** con `retolab.judge.bridge-verdict-observe-enabled=false` hasta ampliación expresa de G1 con `passive_submission_verdict`) registra siempre `remoteEvidence="OBSERVED_ID"`, nunca `WS_CONTRASTED`, y mantiene `binding=DECLARADO` y confirmación humana (`attested=true`). Los 11 códigos oficiales (`IQ`, `AC`, `PE`, `WA`, `CE`, `RTE`, `TL`, `ML`, `OL`, `RF`, `IR`) están verificados localmente en fixtures Bootstrap 3 con contenedores excluidos contaminados; **solo `Accepted (AC)` ha sido contrastado contra el DOM auténtico de `aceptaelreto.com`** (los 10 restantes siguen pendientes de contraste en vivo bajo futura autorización). Véase [`juez-oficial-autorizacion-y-operacion.md`](juez-oficial-autorizacion-y-operacion.md).
- La ampliación experimental **G2-A++** (envío en 1 clic desde Algora con pestaña secundaria gestionada, **desactivada por defecto** con `retolab.judge.bridge-background-tab-enabled=false` y `retolab.judge.bridge-auto-submit-enabled=false`) exige los 7 alcances G1 vigentes (incluyendo `user_initiated_auto_submit` y `background_submission_tab`), mantiene `permissions: ["storage"]`, `lookup=false`, `receipt=false`, at-most-once vía `/authorize-submit` y confirmación humana final. Véase [`juez-oficial-autorizacion-y-operacion.md`](juez-oficial-autorizacion-y-operacion.md).
