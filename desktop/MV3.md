# Juez en Desktop · protocolo de validación

**Estado inicial: D+ local, publicación bloqueada.** Sin autorización específica
no habilitar el puente, instalar extensiones, importar sesiones ni contactar
con el juez. Excluir en todo caso la UAT y las sesiones V23. El plazo
experimental G1 documentado hasta `2027-03-27T23:00:00Z` no acredita por
sí solo esta instalación. La versión V23 de la base tampoco otorga permisos.

| Distribución | Perfil / origen | ZIP | Resultado |
|---|---|---|---|
| Desarrollo nativo | perfil propio, `127.0.0.1:8741` | `native` | incompatible con Desktop |
| Portátil | navegador del anfitrión, `127.0.0.1:18741` | `portable` | comparte puerto, no identidad |
| Desktop | directorio de datos privado `profile`, perfil `Algora`, `127.0.0.1:18741` | `portable` | coincide el origen; sin autorización y sin configuración del puente |
| UAT `.207` | `AlgoraUAT206`, `127.0.0.1:29641` | ninguno | extensiones desactivadas |

No ejecutar portátil y Desktop simultáneamente en 18741. No cambiar el
manifiesto para añadir otro puerto. Ambos ZIP usan `storage`, un solo permiso
de host HTTP de loopback y scripts aislados para el origen local (el nativo
también contempla el frontend de desarrollo en `127.0.0.1:5173`) y las páginas
HTTPS `send.php` y `submission.php`. No hay `key` fijada. Tratar un cambio de
ruta de carga, navegador, perfil, distribución o ID como una nueva revisión.

| Navegador nativo / perfil Algora | JAVA | C | CPP | ID verificado (piloto experimental) |
|---|---|---|---|---|
| Chrome `159.0.8154.112` | piloto A++ superado (1) | piloto A++ superado (1) | piloto A++ superado (1) | `paobaajeaobahbniajibipjekdghmhic` |
| Chromium `160.0.8195.19` | piloto A / A+ / A++ superado (1) | piloto A++ superado (CE + AC) (1) | piloto A++ superado (1) | `paobaajeaobahbniajibipjekdghmhic` |
| Brave `159.1.101.68` (Shields activo) | piloto A++ superado (1) | piloto A++ superado (1) | piloto A++ superado (1) | `paobaajeaobahbniajibipjekdghmhic` |

*(1) Resultados reales anonimizados ejecutados el 31-12-2026 con problema `#116`
sobre el piloto aislado `4388b37` (artefacto `18269775302`, run `52817658435`)
con el ajuste experimental `;https://code.jquery.com:443` bajo la autorización
experimental del 30-12-2026 (vigencia hasta `2027-03-27T23:00:00Z`, ID
`paobaajeaobahbniajibipjekdghmhic`, `lookup=false`, `receipt=false`, G2-B
desactivada). Estas evidencias **no** pertenecen al nuevo candidato consolidado
ni sustituyen la autorización de uso personal permanente o distribución pública.*

`scripts/g2.py` valida subconjuntos de navegadores e idiomas. No demuestra qué
perfil o binario hizo la petición. El ID `[a-p]{32}` forma parte de la lista
permitida del backend; por sí solo tampoco prueba la titularidad. Antes de
cambiar una celda exigir procedencia autenticada, plazo vigente, titular,
distribución privada, hash del ZIP, navegador y versión, perfil, ID observado,
puerto, idioma y capacidades expresamente cubiertos. Si hay dudas, mantener
el bloqueo. `public_distribution` está excluido de G1.

| Capacidad | Condición adicional | Hoy |
|---|---|---|
| G2-A | `form_autofill`, `passive_submission_id`, `local_private_storage`, `direct_ce_only` | `assist=false` |
| G2-A+ | anterior y `passive_submission_verdict` | `verdictObserve=false` |
| G2-A++ | anterior y ambos `user_initiated_auto_submit`, `background_submission_tab` | `autoSubmit=false`, `backgroundTab=false` |
| G2-B y comprobantes | fuera del alcance | `lookup=false`, `receipt=false` |

Ensayo offline: `node --test extension/tests/*.test.mjs` y validación de los
dos ZIP en `release.yml`. En la base sintética, `migration.py` envía un ID
ficticio **solo al backend local desactivado** y exige `403 puente_desactivado`,
sin reto ni sesión. No es una prueba de vinculación positiva.

## Resultados del piloto experimental real (31-12-2026, sobre `4388b37` + ajuste `code.jquery.com:443`)

Evidencia anonimizada obtenida con la autorización experimental del 30-12-2026
(conservada en privado `0600` fuera de Git, SHA-256
`fdb7723ed49be71f69f1deb27028b35550e94f3560a310402c0c1ea9a8c0046c`, vigente
hasta `2027-03-27T23:00:00Z`, extensión portable `0.1.0` SHA-256
`4df14b2755fdd1108d4c4001b42d07bf8d7a7be9e045e47a1e230f8064b9c6fc`, ID
`paobaajeaobahbniajibipjekdghmhic`):

- **Matriz 3×3 superada (9/9):** `Chromium 160.0.8195.19` (`G2-A`, `G2-A+`,
  `G2-A++` en Java; `CE` no-AC + `AC` C89 en C; `AC` en C++), `Brave 159.1.101.68`
  con Shields activo (`G2-A++` en Java/C/C++) y `Google Chrome 159.0.8154.112`
  (`G2-A++` en Java/C/C++, confirmando el mismo ID `paobaajeaobahbniajibipjekdghmhic`).
- **Integridad y aprendizaje:** `12/12` envíos confirmados (`11 AC` + `1 CE`),
  `12/12` IDs remotos distintos (`0` duplicados), `12/12 UNCHANGED`,
  `12/12 DECLARADO` / `OBSERVED_ID` / `account_id=NULL`, `3/3` sesiones
  cerradas con `3` `learning_observation` y `elo_anchor=1`, Backup v6,
  desvinculación verificada (`paired=false`), persistencia tras 4 reinicios y
  `0` consultas WS (`judge_profile=0`, `judge_submission_budget=0`, `0` HTTP 403/429).
- **Controles negativos reales:** parada `LOGIN_REQUIRED` tras expirar la sesión
  (`0` POST, sin reintentos) y `CE` real observado sin raspar texto privado
  (`direct_ce_only`).
- **Hallazgos incorporados tras el piloto:**
  1. Dependencia de `https://code.jquery.com:443` (`jquery-1.11.0.min.js`) para el
     login y formularios de `aceptaelreto.com` (añadido al bypass de Desktop y
     excluido en `desktop/uat.py`).
  2. Tras cargar o reinstalar la extensión MV3 con Algora ya abierta, recargar
     la ventana una vez (`Ctrl+R`) para que el navegador inyecte `content_algora.js`
     (sin esto el primer intento queda en `PREPARED` con `0` POST).

## Secuencia de aceptación

El [dossier](../docs/dossier-operador-g2b.md) registra un piloto G2-A
Chromium/Java. La [PR 194](https://github.com/ifonlob/Algora/pull/194)
documenta fallos de lectura del veredicto en el primer piloto G2-A++.
La sección 7 del protocolo V23 es una plantilla. Ninguna de estas fuentes
acredita la matriz de Desktop ni una repetición satisfactoria de G2-A+.

1. **Identidad, sin red exterior y con permiso previo.** Preparar una base
   desechable y perfil exclusivo, comprobar el ZIP portable de Actions y
   cargarlo descomprimido desde una ruta fija. Usar la acción «Ajustes con
   barra de extensiones» con Algora abierta: `--app` carece de barra y
   `popup.html` en una pestaña es un remitente prohibido. Chrome comercial
   requiere carga manual. Mantener Shields activo. Registrar ID observado,
   versión, origen y huellas. No guardar secretos ni rutas personales.
2. **Cobertura.** Cotejar las respuestas originales del 28 y 29 de diciembre
   con su procedencia y revocación. Ningún ZIP incluye clave pública (`key`) en
   `manifest.json`, por lo que Chromium, Chrome y Brave derivan el ID a partir
   del SHA-256 de la ruta real de carga descomprimida (`crx_file::id_util`).
   `liokkefmgjlcllmdpdggpofhofifmbho` procede de la ruta nativa `:8741` del
   laboratorio V23 y no puede reproducirse ni conservarse legítimamente en
   Desktop sin falsificar rutas o contaminar V23. La ruta fija de usuario
   `$XDG_DATA_HOME/algora-desktop/bridge-portable` genera un ID determinista y
   estable entre Chromium, Brave y Chrome y entre actualizaciones dentro de la
   misma cuenta de usuario, pero cambia si varía `$HOME` o `$XDG_DATA_HOME`
   (una futura distribución pública multiusuario exigirá Web Store o una `key`
   oficial acordada por separado). Ante otro ID o duda de cobertura, parar y
   solicitar autorización escrita al operador con permiso del titular. No
   alterar el ZIP, no fabricar claves ni intentar reproducir el ID anterior.
   Aplicar siempre la fecha más temprana y un máximo de 90 días desde
   `receivedDate`.
3. **Activación y emparejamiento, con autorización separada.** En el directorio
   privado de configuración `algora-desktop`, `settings.json` debe fijar
   `browser`. `g1.json` contiene el manifiesto verificado para ese navegador,
   los tres lenguajes y un único ID, con `receivedDate` (`YYYY-MM-DD`) y
   `validUntil` UTC en segundos (`Z`, máximo 90 días).
   `bridge.json` contiene exclusivamente `mode` (`G2-A`, `G2-A+` o `G2-A++`),
   `browser` (mismo ejecutable), `extensionId`, `coreSha256` (tarball) y
   `g1Sha256` (bytes exactos). Archivos propios 0600, sin claves duplicadas ni
   constantes JSON no estándar (`NaN`/`Infinity`). Estas huellas no
   autentican al operador. Spring comprueba G1 en caliente; retirar `g1.json`
   ante revocación y retirar `bridge.json` antes del siguiente arranque
   para volver a D+. Una actualización exige nueva revisión.

Con el modo autorizado y antes de abrir el juez,
comprobar la instancia local y la lista de ID, iniciar en Ajustes del origen
18741, cotejar el ID del mismo perfil, pasar el código de un uso (90 s) al
popup, confirmar ambos estados, desvincular y comprobar invalidación. No
registrar código, token ni cookies. Vincular no concede permiso de envío.
Véase [guía del puente](../docs/guia-extension-juez-bridge.md).

4. **Pruebas reales.** Solicitar por separado permiso para abrir el sitio,
   autenticación manual del propietario y cada envío concreto. Para cada
   combinación de la tabla, documentar modalidad, versión y resultado;
   comenzar por Chromium/Java y revisar antes de ampliar. Sin lotes ni
   reintentos. Cambiar de modalidad con Algora cerrada y volver a emparejar.
   - A: preparar un problema permitido desde el editor, comprobar formulario,
     lenguaje y código exactos, sin modificar comentarios ni archivos.
     Cero POST hasta que el titular envíe en el sitio. Verificar redirección
     única e ID correlacionado.
   - A+: envío manual, observar solo el DOM visible hasta el veredicto
     terminal. Sin recargas, consultas adicionales ni WS.
   - A++: un clic del titular en «Enviar al juez», pestaña secundaria,
     integridad y autorización de un uso, máximo un POST, ID y veredicto
     observados en Algora y cierre. Parar ante login, CAPTCHA, restricción,
     discrepancia, revocación o incertidumbre. Reconciliar sin reenviar.
5. **Aprendizaje.** Antes de confirmar, exigir Δ0 en `official_result`,
   `judge_link` y `learning_observation`. Para AC que cierre una sesión de
   práctica, tras revisión humana y `attested: true`, exigir +1/+1/+1,
   `BRIDGE`, `DECLARADO`, persistencia tras reinicio y exportación v6.
   Revisar BKT/Elo según elegibilidad, sin valoración FSRS inferida. Probar
   también no-AC, enlace directo de CE sin extraer texto privado y D+ tras
   desvincular. Registrar únicamente evidencia anonimizada.
6. **Publicación bloqueada y uso permanente pendiente.** Pendiente de remisión
   del informe anonimizado al operador por el titular y de su respuesta expresa
   para uso personal permanente; siguen pendientes además el permiso de
   distribución pública, la resolución de G2-B (#136) y la auditoría G3
   independiente según el [contrato](../docs/juez-oficial-autorizacion-y-operacion.md).
   `lookup` y `receipt` siguen desactivados. Recertificar el nuevo candidato
   consolidado antes de integrar; las evidencias reales sobre `4388b37` (+ ajuste
   experimental `code.jquery.com:443`) y la conformidad de `c25f188` solo cubren
   aquellos candidatos.
