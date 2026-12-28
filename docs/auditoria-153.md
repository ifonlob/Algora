# Auditoría independiente de Algora 1.2.0 · 26 de diciembre de 2026

**Objeto:** [PR #153](https://github.com/ifonlob/Algora/pull/153), commit
`23dc7fd3027b626b41e803b19959740accad7d86`, árbol `077e295afbf985ef6fc167d0f4cdedf548d72696`.
Recuperado por `refs/pull/153/head` de GitHub. Las sondas y este informe están en una
rama aparte. No se modificó el producto. Auditoría local, sin checks remotos de integración.
[Extractos de salida sin datos personales](../scripts/audit153/evidence.txt).

| Decisión | Veredicto | Qué falta |
|---|---|---|
| Integración interna del conjunto | **NO-GO** | Resolver el bloqueo del trabajador, la autorización obsoleta y el tratamiento de esperas ambiguas. Mantener el candidato en borrador. |
| Pruebas reales controladas | **NO-GO** | Además, acreditar G1, alcance del catálogo y prueba de titularidad anterior al GET. G2 pendiente. |
| Publicación funcional | **NO-GO** | Además, G2, G3, distribución verificable y decisión del propietario. El paquete apagado no cumple la meta. |

G0 ratificada: [F-011](../SPEC.md), [INV-04 e INV-15](../ARCHITECTURE.md),
[R-201 y puertas](../ROADMAP.md), [operación, cuotas y revocación](juez-oficial-autorizacion-y-operacion.md),
[contrato técnico](contraste-tecnico-juez-bridge-sync.md) y [API](anexos/api-rest.md).
`AGENTS.md` no está en este árbol; se consultó su antecedente `0691dc0ccdd2506fcf786ec7b6712185e1a243fc`
según [recuperación](recuperacion-g2.md). Se aplican las enmiendas vigentes sobre la guía histórica.
G1 carece de procedencia fechada verificable, vigencia y confirmación de las cuotas propuestas.

**Ampliación:** se añadió la duplicación nativa real de pestañas y el replay de una
referencia válida en S8, se ejecutaron los JAR publicados de v1.0.0, v1.1.0 y v1.1.1 en la
matriz de migración/rollback y se completó el ciclo de instalación en un invitado systemd
real desechable. Los veredictos NO-GO no cambian; persisten los tres P1 y los bloqueos de
autorización. El detalle está en las secciones de #151 y de actualización/distribución.

## Hallazgos y criterios de corrección

**P0:** ninguno confirmado en el alcance ejercitado. No se infiere ausencia general de defectos.

### P1 · #150: `PAIR` y `UNLINK` esperan su propia limpieza

`extension/src/service_worker.js:47–64,181–215,352–386,476–536`. Ambos manejadores adquieren
`PAIRING_KEY`. Una respuesta que invalida sesión llama a `clearSessionState`, que se encola
tras la operación que la está esperando. También ocurre al desvincular una sesión caducada
desde `readPairing`. El timeout HTTP ya no interviene: la respuesta llegó.

`node scripts/audit153/pair.mjs` carga una instancia por caso con `fetch` y almacenamiento
en memoria. Tras drenar las promesas, **11 de 23** operaciones no terminaron. En la matriz
las combinaciones son estímulos del clasificador; no todas las rutas producen todos los códigos.

| Respuesta simulada | `PAIR` | `UNLINK` | `FETCH_PENDING` (control) |
|---|---|---|---|
| 401 `no_autorizado`, 403 `puente_desactivado` | pendiente | pendiente | `SESSION_CLEARED` |
| 409 `perfil_cambiado`, `espacio_cambiado`, `nonce_repetido` | pendiente | pendiente | `SESSION_CLEARED` |
| 409 `reclamo_rechazado` | conserva código de error | OK local | conserva código de error |
| 429 `demasiadas_solicitudes` | conserva código de error | OK local | conserva código de error |
| Caducidad local / 204 | — | pendiente / OK | — |

Confirmación en los dos navegadores con sesión anterior, canje válido y después 429 y 401:
`429 => demasiadas_solicitudes local=true`; `401 => PENDING local=true` a los 12 s.
Dos ejecuciones exploratorias sin plazo se interrumpieron; la sonda final acota la espera.
En backend se comprobó que la sesión anterior sigue activa al sustituir o caducar el reto
nuevo, que la referencia cambia, que a 89 999 ms existe y a 90 000 ms no, que el rechazo
es 401 `no_autorizado` y que revocar retira ambos estados. No diagnosticar «código caducado»
solo con ese 401. El retorno a Ajustes pasó. #146 también llama P2-2 al canal BRIDGE y
QA-P2-2 a CHANGED; no se atribuye al ticket histórico una identidad no comprobada.

**Corrección:** un solo propietario del bloqueo por transición. Separar clasificación de la
respuesta y mutación del almacenamiento, condicionar la limpieza a la sesión aún vigente y
distinguir código rechazado de token revocado. Probar un nuevo canje inmediatamente después
de cada fallo sin reiniciar el trabajador. Exigir cero pendientes y conservar `reclamo_rechazado`.

### P1 · #152: cambio de cuenta durante la última lectura de titularidad

`JudgeSubmissions.java:438–464` lee intento, perfil y generación antes de `ownership.find`.
`JudgePoller.java:130–140` consume esa decisión antes del transporte. En
`accountReplacementDuringProofRead`, un proveedor sintético toma una instantánea y, durante
la consulta final, se confirma el cambio de cuenta con `updateProfile`. Resultado:

```text
AUDIT staleAuthorization=true freshAuthorization=false transport=absent
```

La decisión devuelta sigue siendo positiva después del cambio; la lectura siguiente la rechaza.
El experimento termina en la decisión: **no se hizo un GET ni se demuestra una lectura ajena
en producción**. No existe proveedor real; el servidor rechaza la activación sin él (403).
Los casos previos cubren ausencia, ID distinto y revocación entre reserva y comprobación.

**Corrección:** acordar el punto exacto de autorización del despacho frente a revocación y
cambio de perfil. Volver a validar versión, generación, cuenta, época, lease y ámbito tras
leer la prueba y serializar la admisión con las revocaciones, sin mantener transacciones SQL
durante HTTP. Otra lectura aislada reduce la carrera pero deja una separación antes del envío.
Probar con barreras antes, durante y después de admitir, y con transporte contador simulado.
Si el operador no ofrece evidencia local verificable y revocable de cuenta, envío y vigencia,
el WS no es viable bajo G0. URL, referencia S8, formulario, cuenta declarada y datos de un
GET exploratorio no pueden ser esa fuente. No se presupone que exista un comprobante oficial.

### P1 · #149: `Retry-After` ambiguo o inválido obtiene un plazo finito

`JudgeWsClient.java:368–383` usa `firstValue` y `Long.parseLong`.
`retryAfterRequiresUnambiguousDeltaSeconds` entrega `HttpHeaders` en memoria al parser real:

```text
AUDIT Retry-After unexpected bounded delays=[[+60] => PT1M, [60, 3600] => PT1M]
```

El signo no pertenece a `delay-seconds = 1*DIGIT` (RFC 9110 §10.2.3); con dos valores
discordantes se eligió el primero. El poller admite ese minuto como reapertura de 429.
Según el contrato local, ante plazo inválido corresponde parar hasta revisión. Exigir
una única cabecera válida, validar dígitos ASCII o fecha HTTP y conservar la parada si
hay ambigüedad. No dividir una fecha HTTP por la coma. Los controles `60` y `86401`
produjeron un minuto y espera indefinida respectivamente.

### P2 · #149: alcance del catálogo; P2 · #150: revocación sin confirmar

- `scope=403 catalogReservation=true`: con 403 persistente el acceso **WS** sigue detenido,
  pero `JudgeRequestQuota.reserve(..., true)` admite al catálogo. `Importer.java:580–595`
  libera el turno y trata su propio 403/429 como `SourceLimit`; no propaga allí `Retry-After`
  a `judge_poll_scope`. Solo se ensayó la reserva, sin descargar contenido. La separación
  de ámbitos existe; falta confirmar con el operador si es admisible. Antes de G2 aislar
  el catálogo y su cola, incluso en reinicios. `load-samples` es verdadero por defecto y
  `scripts/portable/install.sh` lo configura así. No usar la instalación corriente para G2.
- `handleUnlink` ignora el resultado de `callBridge` cuando se resuelve. Con 429 devuelve
  OK y elimina el estado local; `extension/popup.js` anuncia desvinculación. Distinguir
  «sesión local eliminada» de revocación confirmada por 204. Indicar cómo verificar y
  revocar en Ajustes; no reintentar automáticamente.

### P2 · distribución y P3 · trazabilidad

El tar nativo y los seis ZIP portátiles comparten el payload de aplicación, sin la
extensión. La extensión se empaqueta aparte. `.github/workflows/release.yml` no incorpora
los dos ZIP MV3 y su matriz histórica solo contempla 1.0.0 y 1.1.0. `portable_rollback.py`
presupone V18 y no admite el origen 1.1.1/V19. Incorporar las tres procedencias, sumas,
perfiles y guía de enlace a la entrega antes de G3. P3: `docs/distribucion.md` todavía
encabeza la entrega como 1.1.0; distinguir versión del producto y versión MV3 0.1.0.

## Evidencia positiva y límites

- **#149.** Con 16 consumidores concurrentes sobre la misma clave se adjudicaron
  exactamente 1–8. Segunda clave: válida a 299 999 ms y denegada a 300 000 ms. Fallo
  dentro de la transacción: cero débitos y turno libre. Reserva confirmada sin cierre:
  otra instancia sigue bloqueada a +24 h; un ticket diferente no la libera. Al cerrar,
  catálogo denegado a 9 999 ms y admitido a 10 000 ms en régimen compartido. Paradas
  429 acotadas conservan el máximo; 403 prevalece. `JudgePollerTest` 23/23, incluidos
  proceso hijo, cuotas compartidas, migración V22, restauración y leases. No retirar
  manualmente una reserva incierta. Un dump anterior al bloqueo o una base distinta
  no garantizan continuidad de estado operativo (F2).
- **#151.** `s8.py` amplía el laboratorio de `bridge-mv3.spec.mjs`. Chromium y Brave,
  303 a 0/250 ms × CHANGED/UNCHANGED, trabajador detenido: **8/8** con cero POST al
  cancelar, otro contexto con almacenamiento copiado sin correlación, un POST por clic
  aceptado, un reclamo y un `/observed`; sin repetición al navegar, volver y recargar.
  Al borrar o sustituir la referencia desde la página en `formdata`, cuatro casos:
  **un POST intacto** y como máximo un `/observed` coincidente por el canal directo
  (en las ejecuciones se observó 0 o 1 según la carrera entre ambos canales).
  La falta de referencia requiere
  conciliación manual si también se pierde ese canal. La referencia es visible al origen.
  Una edición de `formdata` puede coexistir con `UNCHANGED` del textarea. No demuestra
  los bytes recibidos ni propiedad. Además se ejercitó la duplicación nativa real con
  `chrome.tabs.duplicate`: duplicar el envío entregado antes de enviar y duplicar la
  página de resultado después ambos dieron cero POST y cero `/observed` atribuibles a la
  copia; el original produjo un POST y un `/observed`. Para el replay se capturó la
  referencia válida `UNCHANGED` desde el almacenamiento del trabajador, se volvió al
  envío, se restauró esa misma referencia y se navegó al resultado simulado 90210: el
  candidato quedó sin correlación y se mantuvieron un POST y un `/observed` del envío
  original. No se certifica toda manipulación posible ni variantes de duplicación con
  restauración de sesión cerrada del navegador.
- **#153.** `close.py` fuerza error SQL al escribir `learning_observation`. HTTP 500,
  sesión aún activa, resultado/cierre/observación/valoración `0|0|0|0`. Tras retirar
  el fallo, doce POST simultáneos de la misma operación: **1 CLOSED + 11 REPLAY**,
  misma revisión A aunque B es posterior, código de cierre A. Cambiar a B con la misma
  clave: 409, `1|1|1|0`, BKT/Elo invariables tras el rechazo y sin rating FSRS inferido.
  #144 y #145 con `g2-regressions.py`: 1 + 12 + 5 superadas, sin reintentos, `/choice`
  para 116 y `/resume` para 217. No sumar esta cobertura solapada a CI.
- **Mutantes temporales:** 4/4 detectados en el método esperado (límite 7, ventana 6 min,
  caducidad de emisión prolongada 1 s, reapertura de 429 adelantada 1 s). Solo muta una
  copia de `git archive`. El fallo base de titularidad y el del parser permanecen visibles.
- **Backend:** OpenJDK 21, Maven `verify`: 633, 0 fallos, 0 errores, 1 omitida; benchmark
  opcional ejecutado aparte 3/3. `LearningObservationCaptureTest` 59, `JudgeBackupV6Test` 9
  (incluye rechazo de procedencia alterada y compatibilidad v1–v5), BKT 39, Elo 28,
  FSRS 31 en sus suites específicas. Sin afirmación de eficacia pedagógica.
- **Frontend y runner:** Node 24, TypeScript/Vite y audit de producción sin vulnerabilidades
  notificadas. `browser.sh` 66 + 22 superadas; persistencia, cronología, R-104 y R-110 OK.
  Runner 38/38; R-101 Bubblewrap y cgroups v2: JAVA/C/CPP, red y FS host bloqueados,
  plazos, memoria, salida 65 536 bytes, cancelación, cero unidades huérfanas y rechazo
  sin aislamiento. Node MV3 20/20 y popup en ambos navegadores. Chromium no acredita Chrome.
- **Desviación del ensayo:** al ejecutar `browser.sh` completo se inició una JVM efímera
  de contrato con `bridge-enabled=true` y `assist=true` (`real-bridge-contract.spec.mjs`
  líneas 357 y 462), pese a la instrucción de mantener assist apagado. `lookup=false`,
  namespace solo loopback, juez simulado. Pasó JAVA/C/CPP, CE sin extracción, CHANGED,
  backup v6, unlink y 403 tras reinicio. Esa JVM terminó. No repetir ese tramo bajo
  estas restricciones. `browser.py` lo excluye explícitamente y comprueba ambos flags.
  En la repetición con `manual=true, lookup=false, assist=false` pasaron 66 + 22.
  El primer cierre del arnés falló al retirar el directorio vacío del socket, propiedad
  de PostgreSQL en `/tmp`. Se corrigió ubicándolo dentro del directorio privado del ensayo.
  Repetición final: 66 + 22, salida 0 incluida la limpieza.
  Los dobles de unidad modelan estados activos sin habilitar el servicio. Laboratorio
  anterior verificado con `manual=true, lookup=false, assist=false`. Sin acceso al juez real.

### Actualización y distribución

| Origen (JAR de la release pública) | Directa / JSON vacío | `pg_restore` y arranque anterior | Activación portátil con fallo posterior y reintento |
|---|---|---|---|
| 1.0.0 `d2ecbec` V18 | V23 / V23 | V18 | V18 → V23 |
| 1.1.0 `e37c753` V18 | V23 / V23 | V18 | V18 → V23 |
| 1.1.1 `61b445c` V19 | V23 / V23 | V19 | V19 → V23 |

Tablas exportadas, preferencias y estados BKT/Elo comparados. Generación conservada en
actualización y rollback, renovada en importación. Los tres orígenes se ejecutaron desde
los JAR de las releases públicas de GitHub, con SHA-256 comprobados contra `SHA256SUMS`
de cada release y el digest de la API (esquemas V18/V18/V19; el ZIP Linux y el tar comparten
payload y JAR). Además del arnés con gestor simulado, `scripts/audit153/guest.py` instaló
el ZIP publicado 1.1.1 en un contenedor systemd Debian 13 desechable (privilegiado, cgroup
del host), sembró un cuaderno sintético, indujo un fallo tras migrar a V23 con recuperación
al binario/OID/V19 anteriores, actualizó a V23, desinstaló y reinstaló conservando
generación, tablas y BKT/Elo, con `lookup=false` y `assist=false` comprobados por API.
El dominio del juez se redirigió a loopback dentro del invitado y se desactivó la carga de
muestras tras la primera activación; la API se ejercitó por curl dentro del propio invitado.
Ese contenedor no es una VM Lima/QEMU: no certifica Windows/macOS/ARM, el corpus congelado
ni todos los fallos posibles del instalador. `scripts/tests/portable.py` 2/2. Seis ZIP con
sumas correctas y payload idéntico. Sin instalación en máquinas personales.

```text
SHA-256 tar 1.2.0-audit.153  0db3441918f5622f807a022133f38e7bc3e20de7971ee79d444b799553e596a6
MV3 native   8741  16ec1ded12930b3a182c5f9a69cecad662adb3f104ad98151371dbfa9c129795
MV3 portable 18741 ea62b585f2abd0dbfe79c3cfb6486abe8b6af52e6026f1b94f453e4ce92d8eb8
```

Ambos manifiestos: `storage`, permiso de host limitado al loopback del perfil, sin tests.
La revisión de permisos y los ensayos descritos no constituyen una certificación universal.

## Reproducir

Desde un clon completo con esta rama de auditoría disponible. Usar Linux desechable,
Docker local, Java 21, Node 24, Python 3, Chromium Playwright, Brave, `socat`, `psql`,
`jq`, namespaces de usuario, Bubblewrap, GCC/G++, systemd de usuario y cgroups v2.
Sin `.env`, variables de Docker remoto ni datos personales. No usar `python -O`.
Las dependencias, paquetes y etiquetas pueden necesitar red de distribución.

```bash
git fetch origin --tags
git fetch origin refs/pull/153/head
sha=23dc7fd3027b626b41e803b19959740accad7d86
test "$(git rev-parse FETCH_HEAD)" = "$sha" || exit 1
audit=$(git rev-parse origin/audit/153-independent)
temp=$(mktemp -d)
git worktree add --detach "$temp/src" "$sha"
cd "$temp/src"
git archive "$audit" scripts/audit153 | tar -xf -
python3 scripts/g2.py prepare
(cd backend && ./mvnw -B -ntp -DfailIfNoTests=true verify)
(cd backend && ./mvnw -B -ntp -Dalgora.benchmark=true '-Dtest=HybridShadowTest#readOnlyModelBenchmark' test)
(cd frontend && npm audit --omit=dev --package-lock-only --audit-level=high)
python3 -m unittest discover -s runner
# Solo con 18743 libre y un runtime de usuario de pruebas.
RETOLAB_SANDBOX_JDK="$(python3 -c 'import sys; sys.path.insert(0,"scripts"); import g2; print(g2.jdk())')" python3 scripts/ci/verify_runner_isolation.py
python3 scripts/g2-regressions.py
node --test extension/tests/*.test.mjs
node extension/tests/popup-ui.spec.mjs
python3 scripts/audit153/s8.py
bash scripts/prepare-release.sh 1.2.0-audit.153 "$temp/native"
tar -xf "$temp/native/algora-1.2.0-audit.153.tar.gz" -C "$temp"
jar="$temp/algora-1.2.0-audit.153/backend/algora.jar"
python3 scripts/audit153/browser.py "$jar"
python3 scripts/audit153/close.py "$jar"
python3 scripts/audit153/published.py "$temp/assets" --download
python3 scripts/portable/package.py "$temp/native/algora-1.2.0-audit.153.tar.gz" "$temp/zips"
python3 scripts/audit153/history.py "$jar" "$temp/assets"
python3 scripts/audit153/portable.py "$jar" "$temp/assets"
python3 scripts/audit153/guest.py "$temp/assets/v1.1.1/algora-1.1.1-linux-x86_64.zip" \
  "$temp/zips/algora-1.2.0-audit.153-linux-x86_64.zip" "$temp/native/algora-1.2.0-audit.153.tar.gz"
python3 scripts/audit153/dist.py "$temp/native/algora-1.2.0-audit.153.tar.gz"
python3 scripts/tests/portable.py
```

Ejecutar **por separado** las dos sondas rojas: `node scripts/audit153/pair.mjs`
(11 pendientes y desvinculación 429 anunciada como OK) y `python3 scripts/audit153/probes.py`
(6 pruebas base, 2 fallos; después los 4 mutantes). Ambas salen con estado 1 en este SHA.
`s8.py` registra la espera de canje como observación; su salida 0 solo comprueba sus aserciones
de entrega y el fin del laboratorio. No subir dumps, perfiles de navegador ni trazas crudas.
Los contenedores se retiran en `finally`. Retirar el worktree temporal tras guardar únicamente
el resumen; los scripts extraídos no están versionados en el SHA de producto.
