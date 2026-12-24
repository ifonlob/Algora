# Arquitectura y fuentes

> Referencia de componentes, fuentes y contratos del producto. Los recuentos con fecha son históricos.

## Relación con la documentación maestra

Este documento registra la arquitectura **concreta**, fuentes, contratos y parámetros locales documentados. [ARCHITECTURE.md](../ARCHITECTURE.md) establece la arquitectura de referencia y sus invariantes; [SPEC.md](../SPEC.md) define requisitos; [ROADMAP.md](../ROADMAP.md) prioriza cambios; [DESIGN.md](../DESIGN.md) gobierna la interfaz; la [guía de desarrollo](development-workflow.md) define el proceso. [verificacion.md](verificacion.md) conserva evidencia y procedimientos de prueba. Ante discrepancias, inspeccionar código, migraciones y configuración; no cambiar el comportamiento solo para reconciliar textos. Actualizar conjuntamente los documentos afectados. Las versiones y cifras sin otra fecha o alcance explícitos son históricas.

## Componentes

La construcción y distribución mantienen separados el JDK 21 del backend y el JDK 17 del runner. El [paquete local](distribucion.md) sirve el frontend compilado desde Spring en loopback y conserva PostgreSQL y el servicio de ejecución separados. CI usa credenciales y red desechables; no necesita una base personal ni proveedor de IA. La prueba estática y la [sonda del sandbox real](development-workflow.md) tienen criterios de aceptación distintos.

- `frontend/`: React 19, TypeScript y Vite 8. CodeMirror 6 carga el resaltado
  al abrir un editor de Java, C o C++. El navegador usa la API local del mismo origen por proxy
  de Vite. El editor tiene historial de deshacer propio y búsqueda textual.

- `backend/`: Spring Boot 3.5 con Java 21+, JDBC preparado, Jackson y Flyway.
  Los módulos de importación, práctica, ejecución, tutor y aprendizaje se
  distinguen por servicios y cambios de estado acotados. Un proceso backend por
  espacio. No se exponen entidades Java de persistencia.

- PostgreSQL 17: las migraciones fijan dominio e integridad mediante claves y
  restricciones. Las fuentes, pruebas y revisiones se conservan cuando existe
  evidencia histórica que las referencia.

- `runner/`: servicio privado con un contrato `CodeRunner`. El backend
  almacena la cola y consulta este proceso por loopback, con token efímero. El
  servicio llama a Bubblewrap y a systemd; la app HTTP no recibe permiso
  para iniciar procesos del estudiante ni usa la API de Docker.

### Fuentes, usos y permisos del catálogo (R-201)

**Consulta del 6 de diciembre de 2026; base de código `323c6b6`.** Se hicieron
lecturas HTTPS de páginas oficiales, scripts de los listados y una muestra
acotada de JSON (10 s y 128 KiB por GET de la consulta dirigida, sin seguir
redirecciones). Se inspeccionó una sola ficha, `#595`, y se comprobó el enlace
de su ZIP con `HEAD`, sin descargarlo. No se recorrió el catálogo ni se ejecutó
el importador. Un `200` indica acceso en esa fecha, no una licencia, un permiso
de automatización ni una garantía de estabilidad.

| Fuente | Evidencia y uso en Algora | Permiso constatado y límite |
|---|---|---|
| [Volúmenes](https://aceptaelreto.com/problems/volumes.php), [índice JSON](https://aceptaelreto.com/ws/volume/), [listado del volumen 5](https://aceptaelreto.com/ws/volume/120/problems/) | `200`. Agrupaciones de hasta 100 IDs, no niveles. El índice separa el número visible (`name`) del identificador interno (`id`): para el volumen 5 devolvió `120`. El listado consultado tenía 100 filas de ese volumen con `num` y título, sin `nextLink`. Sirve para descubrir y navegar por ID, título y volumen (F-001–002), no para acreditar cobertura de fichas o muestras. | Lectura pública constatada. No se constató autorización general para replicar listados, redistribuir un volcado o recolectarlos masivamente. |
| [Categorías](https://aceptaelreto.com/problems/categories.php), [raíz JSON](https://aceptaelreto.com/ws/cat/), [rama Programación](https://aceptaelreto.com/ws/cat/2/?md=1), [categorías de #595](https://aceptaelreto.com/ws/problem/595/cat) y [FAQ: estadísticas](https://aceptaelreto.com/doc/faq.php#estadisticasListados) | `200`. La raíz identificó **Programación** (`id=2`), con subcategorías y contadores directos y totales (`numOfProblems` y `numOfAllProblems`); `#595` pertenece a varias categorías. `AC/Envíos` cuenta envíos aceptados sobre envíos; `AC/Usuarios`, usuarios que lo resolvieron sobre quienes lo intentaron. Se usan metadatos temáticos y estadísticas agregadas para el catálogo, separados de las etiquetas y la dificultad didácticas (F-002). | Lectura pública; sin permiso general constatado para copiar o publicar el índice temático ni contrato estable de los JSON. No se recorrieron los listados de cada categoría. |
| [Enunciado de #595](https://aceptaelreto.com/problem/statement.php?id=595) | `200`, con enlaces a créditos y al ejemplo. El importador analiza el HTML en memoria, guarda URL, título, límites y huella, no el HTML ni el texto íntegro. El usuario abre el original desde la ficha (F-001/F-003). | Lectura y enlace al original; no se constató permiso para reproducir enunciados, imágenes ni otros adjuntos. Si no puede reproducirse, usar el enlace, metadatos permitidos y, cuando proceda, texto propio. |
| [FAQ: descargar ejemplos](https://aceptaelreto.com/doc/faq.php#descargarSamples), [Primer problema](https://aceptaelreto.com/doc/firstproblem.php) y [ZIP enlazado desde #595](https://aceptaelreto.com/pub/problems/v005/95/sam/sample595.zip) | Páginas `200`; el `HEAD` del ZIP devolvió `200`, tipo `application/zip`, tamaño anunciado de 328 bytes y sin cuerpo. Uso previsto: ejecutar la entrada y comparar con la salida esperada localmente (F-003); no son los casos privados del juez. | La FAQ recomienda copiar o descargar entrada y salida de ejemplo para probar en el propio ordenador. Eso no autoriza recolección masiva, redistribución, inclusión de ZIP o de sus contenidos en el repositorio o paquete, ni envío a terceros. El `HEAD` no verificó contenido, parseo ni correspondencia entrada/salida. |
| [Créditos generales](https://aceptaelreto.com/doc/credits.php) y [créditos de #595](https://aceptaelreto.com/problem/credits.php?id=595) | `200`; la ficha distingue autoría, revisión y fuente. Para atribuir una ficha, preferir sus créditos oficiales y conservar la referencia; la selección inicial documentó también autoría a partir del comentario del ZIP. Si falta evidencia, dejar «autoría desconocida»; no inferirla de créditos generales ni confundir autor con revisor o fuente (F-003). | La atribución no acredita titularidad ni concede permiso de reproducción. La consulta no transcribe nombres ni aporta datos del cuaderno. |
| [FAQ: compiladores](https://aceptaelreto.com/doc/faq.php#compiladores), [Plantillas](https://aceptaelreto.com/doc/templates.php) y [Pistas](https://aceptaelreto.com/doc/hints.php) | `200`. Referencias para compatibilidad (`main` en C/C++, clase `solution` en Java; la FAQ describe GCC, `-std=c++11`, OpenJDK 1.7 y GNU/Linux Intel de 32 bits) y para distinguir las pistas del juez, ligadas a ciertos envíos erróneos, del tutor de Algora. No se ejecutó ni se verificó el entorno del juez. | Usar convenciones y enlazar la documentación; no se constató una licencia para incorporar el texto de las plantillas ni las pistas oficiales. |
| [Selección inicial](../backend/src/main/resources/catalogo-inicial.json), [estimaciones por enunciado](../backend/src/main/resources/catalogo-estimaciones-enunciado.json) y fichas personales | Distinguir atribución y metadatos del juez de los resúmenes propios, etiquetas y justificaciones de Algora. Las fichas personales o los textos añadidos a una ficha oficial tienen procedencia separada; no sustituyen el original (F-002–003). | Usar texto o pruebas personales solo si están autorizados, con origen, autoría y permiso declarados cuando corresponda. Mantener el material en el cuaderno y sus copias privadas, sin compartirlo automáticamente. Revisar cualquier derivado antes de publicar para no reproducir material ajeno sin permiso. |

**Propuesta G0 para `R-201` (pendiente de ratificación del propietario; desactivada hasta G1/G2).** El alcance autorizado para el importador de catálogo no se extiende automáticamente al puente de envíos (*Algora Judge Bridge*) ni a `GET /ws/submission/{id}` para envíos propios. Cada alcance requiere autorización documentada independiente (G1), presupuesto acotado separado y parada persistente ante `403`/`429` (`judge_poll_scope`, [procedimiento operativo](juez-oficial-autorizacion-y-operacion.md)).

**Límites y decisión operativa.** En las páginas inspeccionadas no se constató
una licencia general de redistribución ni condiciones que autoricen una captura
automatizada amplia. El `404` de [`robots.txt`](https://aceptaelreto.com/robots.txt)
no aclara esos permisos. No ampliar lotes reales, publicar un catálogo replicado,
empaquetar contenido ajeno ni habilitar una integración oficial hasta constatar
el alcance autorizado para cada uso. Si falta permiso, mantener el enlace al
original sin contar el material afectado como disponible o comprobado. En el
catálogo se distinguen identidad descubierta, ficha con procedencia, muestras
comprobadas y clasificación revisada. Registrar por fuente URL, fecha, huella
o versión cuando proceda, atribución, alcance permitido e incidencia; no
confundir «sin muestra», «fallo de acceso o parseo» y «permiso no constatado».
Un cambio de fuente exige volver a revisar el material derivado.

**Contrato observado por inspección estática.** No se identificó una API de
catálogo pública documentada con compromiso de estabilidad. Los listados de la
web usan [`wsurl.js`](https://aceptaelreto.com/js/wsurl.js),
[`problemsinfo.js`](https://aceptaelreto.com/js/problems/problemsinfo.js),
[`updatetable.js`](https://aceptaelreto.com/js/updatetable.js) y
[`url.js`](https://aceptaelreto.com/js/url.js) (todos `200`).
[`Importer`](../backend/src/main/java/es/retolab/Importer.java) usa IDs internos
descubiertos, sigue `nextLink` cuando aparece y contrasta los listados con sus
totales. Construye el enlace al original a partir del `num` descubierto. Al
actualizar el catálogo completo, recorre la rama Programación: solo sustituye
el índice temático si la captura cuadra con su total y sus IDs están presentes
en los volúmenes. R-201 no verificó paginación en vivo ni la importación
repetible o parcial (E2E-05, R-202); tampoco acredita el flujo E2E-01.

En R-202, un título escrito al crear una ficha personal se conserva en
`study.personal_title`. El catálogo muestra ese título y permite buscar tanto
por él como por el oficial. Adoptar la ficha oficial actualiza el título
público y su procedencia sin sustituir el local. Las copias antiguas recuperan
el título personal si aún lo conservan en una ficha `personal_only`; borrar
el cuaderno elimina el título local y deja el oficial cuando está disponible.

En la comprobación histórica del 3 de diciembre de 2026 se indexaron
**749 títulos en 8 volúmenes**. La selección de arranque registró **22 fichas
con ZIP comprobado** en los volúmenes 1–6 y **10 clasificaciones revisadas**.
La consulta de R-201 no actualiza ese recuento.

La importación temática es independiente de los enunciados y las muestras:
un reto descubierto ya puede aparecer en los filtros. Se conservan las
categorías oficiales y se unifican etiquetas relacionadas para búsquedas de
estudio, por ejemplo, «Bucles» reúne bucles simples y anidados. Las reglas
[`categorias-programacion-v1`](../backend/src/main/java/es/retolab/CatalogTopics.java)
proponen un nivel de confianza baja a partir de la técnica más exigente
indicada. Para los 12 retos sin una categoría suficientemente específica se
leyeron los enunciados y los límites. Sus
[estimaciones provisionales](../backend/src/main/resources/catalogo-estimaciones-enunciado.json)
guardan la justificación, la fecha y la huella del enunciado. Si al importar la
ficha se detecta una huella distinta, dejan de aplicarse sus etiquetas y nivel.

Las revisiones iniciales y personales tienen prioridad para el nivel; sus
etiquetas se suman a las del catálogo. Ninguna estimación provisional se usa
como evidencia de aprendizaje. No se infiere el nivel a partir del volumen,
el título o las tasas de aceptación.

La caché local puede conservar el ZIP; el importador lo lee en memoria sin
extraer rutas al disco y registra el par `sample.in`/`sample.out` con la versión
de fuente. Las muestras deben ser UTF-8 válido, sin bytes nulos, y se conservan
sin recortar ni transformar CR, LF o espacios. La consulta de la FAQ confirma
saltos en formato Unix en los ejemplos descargables; «Primer problema» recuerda
incluir el salto de línea en la salida de su ejemplo.

Hay un único trabajo de importación, con separación mínima entre peticiones,
caché condicional de metadatos dinámicos y ZIP (6 h), dos intentos para errores
transitorios, y parada si la fuente limita o deniega el acceso. Solo se
consultan rutas HTTPS permitidas en el origen oficial, sin redirecciones ni
destinos privados, con tope de 1 MiB y plazo por respuesta. Una página vacía,
una ficha parcial o un ZIP fallido conservan lo que ya había. Una nueva
versión de fuente no reasigna resultados históricos ni valida automáticamente
pruebas y clasificaciones anteriores. Tras reiniciar, una importación activa
se reencola y omite las fichas comprobadas recientemente.

### Inventario de cobertura por ficha y volumen (R-203)

`GET /api/v1/catalog/coverage/inventory?page=0&size=30` devuelve un inventario aditivo (el `GET /api/v1/catalog/coverage` y su `Coverage` actuales no cambian). `page` vale 0–40000 y `size` 1–100; fuera de rango, `400 entrada_invalida`. El orden es determinista por `volume, id`. Sin red y sin importación implícita al consultar: una sola lectura ordenada de la BD local alimenta agregados y página, de modo que comparten la misma foto.

`countedAt` es el instante de la consulta. Es una foto sobre la BD local, **no** una medición en vivo del catálogo oficial: no descarga, no redescubre títulos ni contrasta disponibilidad actual en origen. Cada entrada (`entries[]`) incluye `id`, `volume`, `discoveredAt` (`problem.discovered_at`), `checkedAt` (`problem.checked_at`, nullable), `hasCurrentSource`, `hasPublicSample`, `classificationState` (`REVIEWED`/`PROVISIONAL`/`STALE`/`UNCLASSIFIED`), `sourceVersion` (huella de la fuente actual, nullable), `reviewedSource` y `classificationSourceVersion` (nullable) e `incidences`. Los recuentos totales y por volumen (`totals`, `volumes[]`) son `discovered`, `withCurrentSource`, `withPublicSample`, `classified`, `reviewed`, el conteo por incidencia y los ratios `sampleCoverage`/`didacticCoverage` (nullable, `null` si el denominador es cero).

Definiciones, reutilizando la semántica vigente de `Catalog` — no se redefine otra SQL divergente:

| Concepto | Definición operativa |
|---|---|
| Descubiertos | Filas de `problem`. |
| Fichas disponibles (`withCurrentSource`) | Existe `problem_source.current` para la ficha — el mismo criterio que `coverage.imported` (`count(fingerprint)`). |
| Muestras comprobadas (`withPublicSample`) | Existe `test_case` con `source_version` igual a la huella actual. Es el `EXISTS` exacto de `Catalog` (`sample`/`hasSample`) y de `coverage()`: el esquema exige `source_version` no nulo, salida esperada y validación para `PUBLIC` y lo prohíbe para el resto de orígenes, así que el resultado coincide con «prueba `PUBLIC` de la versión vigente con salida y validación»; no se añade un filtro `origin` redundante. |
| Clasificadas (`classified`) | `CLASSIFICATION` vigente con nivel — el mismo criterio que `coverage.classified`. |
| Revisadas (`reviewed`) | `REVIEWED_CLASSIFICATION` vigente no nula — el mismo criterio que `coverage.reviewed`. |

`classificationState` se deriva con esta precedencia, sobre los flags vigentes (`reviewed`, `seedStale`, `stale_personal`, `stale_statement_estimate`, nivel en `CLASSIFICATION`): `REVIEWED` si la clasificación revisada está vigente (personal ligada a la huella actual, o pedagogía semilla con `reviewed_source` igual a la huella actual y nivel); si no, `STALE` si se cumple cualquiera de las tres condiciones de `needsReview` de `Catalog.problemRow` — pedagogía semilla cuya huella (`reviewed_source`) no coincide con la actual (`seedStale`, que exige huella actual y pedagogía presentes), clasificación personal ligada a otra versión (`stale_personal`), o estimación de enunciado obsoleta porque la huella guardada en `catalog_topics.statementEstimate.hash` no coincide con el `statementHash` del metadato de la fuente vigente (`stale_statement_estimate`, la misma expresión `STALE_STATEMENT_ESTIMATE` que selecciona el `SELECT` de `Catalog`); si no, `PROVISIONAL` si `CLASSIFICATION` tiene nivel (estimación vigente); en otro caso, `UNCLASSIFIED`. Así, fuera del estado revisado, `STALE` coincide exactamente con `needsReview`.

Incidencias — códigos estables derivados solo de datos en BD, sin red en tiempo de consulta:

| Código | Condición precisa |
|---|---|
| `SIN_FUENTE_ACTUAL` | No existe fuente actual (`fingerprint` nulo). |
| `SIN_MUESTRAS_PUBLICAS` | Hay fuente actual pero ninguna muestra pública de esa versión. No se emite sin fuente actual: `SIN_FUENTE_ACTUAL` ya explica la ausencia. |
| `SIN_COMPROBAR` | `problem.checked_at` es nulo (nunca comprobada). |
| `CLASIFICACION_PROVISIONAL` | `classificationState = PROVISIONAL`. |
| `CLASIFICACION_OBSOLETA` | `classificationState = STALE`. |
| `SIN_CLASIFICAR` | `classificationState = UNCLASSIFIED`. |

Como máximo una incidencia de clasificación por ficha; las de fuente, muestra y comprobación son dimensiones ortogonales y pueden coexistir con la de clasificación. No se inventan incidencias que el esquema no sostenga (fallos de descarga o de permiso en vivo quedan fuera: exigirían consulta a la fuente, no una foto local).

## Perfiles y frontera de ejecución

[Judge0 CE](https://ce.judge0.com/) es una alternativa histórica, no una fuente
del catálogo. Su API y lenguajes dependen de la instancia. La versión CE
[1.13.1](https://github.com/judge0/judge0/releases), documentada con Linux y
cgroups v1, queda fuera del arranque local comprobado en cgroups v2. No se
volvió a verificar en R-201.

En Linux x86-64 se verificaron **OpenJDK 17.0.19** (`javac --release 7`) y,
cuando `RETOLAB_SANDBOX_JDK7` apunta a un JDK 7 completo, **Azul Zulu OpenJDK
1.7.0_352 real** (`javac -source 7 -target 7`, misma JVM 7 en ejecución;
bytecode mayor 51), además de **GCC 15.2** (`-std=c17 -O2 -lm`) y **G++ 15.2**
(`-std=c++11 -O2`). El juez oficial publica OpenJDK 1.7, GCC sin versión ni
estándar C publicados, `-std=c++11` para C++ y plataforma Intel de 32 bits:
la cadena del perfil refleja esa distinción (verificada solo con el JDK 7
real; aproximada en el resto).

El arranque compila y ejecuta un programa de prueba por perfil. La API solo
anuncia perfiles comprobados. Los archivos `solution.java`, `solution.c`
y `solution.cpp` se compilan tal como están, sin reescribir el código.

La arquitectura, los límites y las funciones permitidas difieren del juez.

El worker ejecuta una prueba por caja. Monta en solo lectura el JDK (17 o 7, según
`RETOLAB_SANDBOX_JDK7`) o los componentes de GCC que requiere el perfil, las bibliotecas de la distribución,
el código y la entrada. El espacio de trabajo
y el temporal son tmpfs acotados. El espacio de nombres de red no comparte las
interfaces del anfitrión; no se montan el directorio personal, el proyecto, los
sockets de administración ni la configuración de la aplicación. La
compilación Java usa `-proc:none`. El servicio de usuario aplica un cgroup por
trabajo y mata el grupo al cancelar o agotar el plazo:

| Límite local por prueba | Valor |
|---|---:|
| Cuota CPU durante el trabajo | 1 CPU |
| Compilación / ejecución, pared | 8 s / 2,5 s |
| Plazo independiente de la caja | 13 s |
| Memoria total del cgroup, sin swap | 384 MiB |
| Heap de la JVM de ejecución | 128 MiB |
| Tareas (`TasksMax`, incluye hilos) | 48 |
| Captura stdout + stderr | 64 KiB |

Se guarda memoria pico del cgroup cuando está disponible, incluye la caja
local y puede incluir compilación. Se distingue un fallo de la JVM o del
proceso de un límite de memoria con indicios del cgroup. El tiempo es de pared;
sirve para entender el intento en este entorno. Si la salida normal tiene
bytes no decodificables o nulos, se marca como texto no válido.

Puntos de inspección: [`SandboxRunner`](../backend/src/main/java/es/retolab/SandboxRunner.java)
adapta `CodeRunner` al servicio local; [`runner/server.py`](../runner/server.py)
inicia unidades con `systemd-run --user`, monta la caja con Bubblewrap y usa
un directorio temporal propio por invocación, además de los tmpfs acotados de
la caja. Las comprobaciones de cancelación,
cgroups, descendientes y reinicio se diseñan contra esos límites y el host
autorizado según [la estrategia de pruebas](verificacion.md#estrategia-de-pruebas).

Use un host de confianza y actualizado. El aislamiento de esta versión
privada comparte el kernel Linux; no sustituye una VM dedicada para usar
código anónimo, multiusuario o expuesto en red. No se cambia GRUB ni se
requieren contenedores privilegiados para el motor local. Con Judge0 remoto
habría que verificar en su instancia el valor de `/languages`, aislamiento,
límites, autenticación y conservación antes de transmitir código.

## Reinicio de trabajos y registros operativos

`POST /api/v1/debug` es un contrato efímero independiente de los trabajos
persistentes. El backend valida y reenvía a `POST /debug` del runner privado.
La [decisión de depuración](depurador.md) detalla protocolo, plazos específicos
(unidad de hasta 305 s), cancelación y recuperación. En depuración, systemd
crea y retira el directorio privado de cada unidad. Su proceso principal vigila
el cierre del canal del runner: incluso ante `SIGKILL` del runner, la retirada
del grupo y de las entradas no requiere reinicio. No existe reanudación de
estas sesiones desde la base del cuaderno.

Se admite un backend por base del cuaderno. Después de Flyway y antes de que
arranquen los consumidores de cola:

| Trabajo | Estado al reiniciar el backend |
|---|---|
| Ejecución en compilación o ejecución | `FAILED` con diagnóstico de reinicio. Conserva revisión, perfil, pruebas y resultados parciales confirmados. |
| Ejecución en cancelación | `CANCELED`. |
| Ejecución en cola | Puede procesarse con su revisión y pruebas originales; caduca a los 30 minutos. Si el ejecutor todavía no responde, acaba como fallo técnico. |
| Consulta del tutor remota en cola o activa | `FAILED`. Para volver a enviarla se necesita una consulta nueva y su consentimiento. |
| Importación activa | Vuelve a `QUEUED` con el mismo identificador; se conserva el catálogo ya confirmado. |

El runner no reanuda trabajos de su memoria perdida. Los temporales privados
y las unidades de systemd se identifican por puerto e intento; el proceso adquiere
un bloqueo por puerto que también retiene el lanzador de la unidad hasta salir.
Tras una terminación abrupta, verifica o detiene las unidades asociadas antes de
eliminar esos temporales; si no puede hacerlo de forma segura, no ofrece
ejecución. No elimina carpetas de otros puertos ni temporales legados sin
atribución. Si solo reinicia el backend, una caja ya aceptada conserva su plazo
independiente de 13 segundos para ejecución ordinaria.

Los eventos de trabajo registran identificadores, estados y metadatos de
operación (por ejemplo duración y lenguaje del intento), sin código, entradas,
salidas, instrucciones del tutor ni credenciales. Los diagnósticos de las
pruebas siguen accesibles en su resultado, con sus límites existentes.
`scripts/dev` y `scripts/start-release.sh` guardan registros locales rotativos
en `.retolab/`: runner a 1 MiB con dos archivos anteriores; backend con
rotación de 1 MB por archivo o por día, hasta tres días y 4 MB de históricos.
Los archivos `-rotativo.log` empiezan un historial nuevo al actualizar;
los registros de versiones anteriores se conservan aparte.

## Contrato de la aplicación

La API local está en `/api/v1`. Los cambios requieren
`X-RetoLab: 1` y `X-RetoLab-Workspace` (UUID de `GET /workspace`).
Los `POST` y `PUT` requieren JSON salvo las dos transiciones sin cuerpo de sesión.

Los GET de listas grandes aceptan `page` a partir de cero. Los errores
incluyen `code`, `detail` y `diagnosticId`; `409` indica desactualización,
`429` capacidad agotada y `503` una integración no utilizable.

| Recurso | Operación |
|---|---|
| `/catalog`, `/catalog/coverage`, `/catalog/coverage/inventory`, `/problems/{id}` | Combinan filtros y permiten buscar por título o por ID con `#`. `review=true` incluye repasos programados y retos marcados como pendientes; `due=true` se limita a repasos vencidos. La cobertura indica los conceptos y niveles que existen en el catálogo. El inventario de cobertura (R-203) detalla por ficha y por volumen, con `countedAt`, las dimensiones e incidencias de la sección de inventario; no sustituye a `/catalog/coverage`. |
| `/catalog/classification-candidates`, `/problems/{id}/classification-review`, `/catalog/classification-review-batches` | Candidatas con estimación provisional aplicable y promoción explícita a revisada con justificación/procedencia (R-502); escrituras con la generación del workspace. |
| `/imports`, `/imports/latest`, `/personal-problems` | Crear trabajo de importación, ver estado o agregar ficha de texto personal. |
| `/problems/{id}/draft`, `/study` del problema | El borrador acepta `language` en la consulta GET y en el cuerpo PUT. Guardar con el UUID de versión del mismo lenguaje; enviar `null` si aún no existe. |
| `/problems/{id}/revisions`, `/restorations`, `/tests`, `/official` del problema | Los hitos aceptan `language`; restaurar actualiza el borrador del lenguaje de la revisión. Las pruebas se comparten y los envíos se vinculan a una revisión. |
| `/problems/{id}/runs`, `/runs/{uuid}` | Encolar, consultar y cancelar. El POST incluye `id` UUID idempotente, `code`, `language` y `tests` (lista vacía: batería pública actual). |
| `/problems/{id}/tutor`, `/tutor/{uuid}`, `/services` | Solicitar y leer consulta, cancelar, conocer configuración de servicios. El modelo se verifica al usarlo. |
| `PUT /tutor/provider`, `DELETE /tutor/provider?version=…` | Sustituir o retirar la configuración temporal del tutor. Devuelven solo metadatos de `services.ai`. |
| `/dashboard`, `/sessions`, `/workspace/preferences` | Evidencias, sesiones y preferencias. |
| `/dashboard/evidence/{problemId}?page=0` | Procedencia de los indicadores del reto; 30 sesiones cerradas por página. Reto ausente: `404`; página inválida: `400`. |
| `/learning-observations[?problemId=…]` | Observaciones adaptativas capturadas al cerrar sesiones (R-601, `oportunidades-v1`); orden `finished_at ASC, session_id ASC`. Sin código, reflexiones ni notas. Modo sombra: no alimenta el dashboard. |
| `/learning/bkt/shadow[?concept=…]` | Prototipo BKT en sombra (R-602, `bkt-v1` sin calibrar): mastery y predicción por concepto con conteos, política y parámetros; recalcula replayando observaciones elegibles. No alimenta dashboard ni progreso. |
| `/problems/{id}/revisions/{revisionId}/signals` | Señales estáticas léxicas de una revisión almacenada (R-606, `señales-v1`): solo lectura, sin código en la solicitud ni en la respuesta; propuestas siempre `propuesta`. No ejecuta nada ni escribe clasificaciones ni indicadores. |
| `/learning/bkt/evaluation[?concept=…]` | Evaluación comparada derivada de solo lectura (R-603): Brier/log loss de predicciones previas al intento contra la tasa histórica previa suavizada, por concepto y global, con bandas de calibración por deciles; sin soporte (n≥30 y ambas clases) devuelve `metrics: null` y veredicto `INSUFFICIENT_SUPPORT`. No persiste nada ni toca dashboard/progreso. |
| `/learning/graph` | Grafo de prerrequisitos (R-506, solo lectura): nodos de la taxonomía versionada con tramo y nivel, aristas tipadas `SUGERENCIA_PEDAGOGICA`, orden topológico determinista, `source="taxonomia"`, `includesReviewedClassifications=false` y `blocksFreeChoice=false`. Sin persistencia. |
| `/learning/graph/readiness?concept=<id\|nombre>` | Estado de evidencia por prerrequisito directo e indirecto (R-506): `CON_EVIDENCIA`/`SIN_EVIDENCIA`/`SIN_DATOS` derivados de `learning_observation`; concepto no canónico → `400 concepto_no_canonico`. Nunca bloquea la elección de retos. |
| `/learning/elo/shadow` | Prototipo Elo personal en sombra (R-608, `elo-v1` sin calibrar): rating, conteos por motivo (aplicadas/posteriores/repases/sin ancla/excluidas), soporte de la banda hipótesis 0.60–0.80 y problemas aplicados con D anclada, nivel y E en su momento (≤200, con `totalProblems`/`truncated`); recalcula replayando la primera oportunidad elegible por problema. No alimenta dashboard, progreso ni plan. |
| `/learning/fsrs/shadow[?problemId=…]` | Prototipo FSRS-7 en sombra (R-605, `fsrs-v1` sin calibrar, retención objetivo 0.90 provisional): por problema, conteo de valoraciones, estado resumido, propuesta de fecha e intervalo, `reviewAt` vigente y delta en días (lista ≤200 con `totalProblems`/`truncated`); recalcula replayando repasos valorados con `computedAt` como corte declarado. Problema ausente: `404`; parámetro mal formado: `400`. Jamás escribe `study.review_at` ni el plan. |
| `/backup`, `/personal-data/deletion` | Exportar, restaurar una copia íntegra y borrar datos con confirmación. |

Desde `algora-es-3`, una consulta avanzada puede incluir un extracto de la entrada y salida esperada de una muestra pública de la versión vigente (hasta 500 unidades UTF-16 por campo, con indicador de recorte). Una propuesta vacía o con el texto `null` se devuelve como `null`, también al consultar el historial.

El `GET /workspace` devuelve `preferencesVersion`. Cada `PUT /workspace/preferences`
envía ese valor en `X-RetoLab-Preferences-Version`, además de la generación del
cuaderno. La versión cambia al guardar; si falta se recibe `428` y, si ya no está
vigente, `409 preferencias_en_conflicto`. Así, una pestaña abierta no puede
deshacer un cambio guardado en otra, incluida una revocación del permiso de IA.

**Pausa y reanudación (R-611, V18).** `Session.pausedAt` es un instante
o `null`. Solo la sesión con `finishedAt` y `pausedAt` nulos es activa en
el dashboard. `GET /sessions/paused` devuelve todas las pausadas, sin
paginación, de la pausa más reciente a la más antigua (desempate por UUID).
`PUT /sessions/{id}/pause` y `PUT /sessions/{id}/resume` requieren la
generación y cuerpo de longitud cero, sin necesidad de `Content-Type`.
Devuelven `200` y la misma `Session` actualizada; repetir la transición
no cambia el instante ni duplica efectos. No escriben borradores,
revisiones, observaciones ni fechas de repaso. Una elección adaptativa
sigue pendiente, vinculada a la misma sesión, con su foto inicial intacta.

La escritura bloquea la fila y comprueba la generación (`409 espacio_cambiado`).
Dos índices parciales garantizan una activa global y una sin terminar
por `(problem_id, review)`. Sesión desconocida: `404 no_encontrado`.
`POST /sessions`, `PUT /sessions/{id}/resume` y `PUT /learning/experiment/decisions/{id}/choice`
aceptan `?previous=<UUID>` tras confirmar el cambio. El bloqueo exclusivo de
workspace comprueba la activa esperada y agrupa pausa, apertura o reanudación
y eventual vínculo en una transacción. Un fallo revierte la pausa. El inicio
usa el instante de la sentencia, posterior a la pausa. Un PUT repetido con
el destino ya activo valida su identidad sin volver a pausar. Sin parámetro
se conserva el contrato anterior. Desplegar servidor y cliente juntos.

Pausar o reanudar una cerrada, cerrar una pausada, reanudar con otra activa
o iniciar una sesión duplicada devuelve `409 conflicto`. Tampoco el
reintento de una elección adaptativa reanuda implícitamente: hay que
reanudar por el UUID original.

`practice_session.paused_at` marca la pausa en curso. Al reanudar se
acumula `[pausa, reanudación)` en `paused_periods` (`tstzmultirange`):
las ejecuciones solicitadas (`created_at`) o finalizadas (`finished_at`)
en esos intervalos no sirven de testigo local para esa sesión ni en la
captura al cierre ni en las consultas de progreso. Un AC declarado durante
la pausa (`declared_at`) tampoco cuenta en el cierre, aunque se reintente
después: se conserva el resultado oficial y su operación original. Sin
`declared_at` se mantiene la regla de fecha de las declaraciones antiguas.
No se altera `started_at` ni se pierde un testigo anterior.
Las copias conservan ambos campos en la fila de sesión sin cambiar de
formato; los ausentes en copias anteriores a V18 se restauran a `NULL`.
En sesiones sin terminar, la restauración compara `paused_at` y el extremo
superior del último intervalo con el reloj de PostgreSQL. Una fecha futura
rechaza la copia con `400 entrada_invalida` y revierte toda la restauración.
Tras insertar las filas y antes de confirmar, PostgreSQL contrasta cada
testigo de `learning_observation.evidence` con las pausas de su propia
sesión. Resuelve `attemptId` mediante `execution_case` aunque se omita
`executionId`, y `officialId` mediante `official_result`. Si la solicitud
o finalización de la ejecución, o la declaración del AC, cae en una pausa,
se rechaza toda la copia con `400 entrada_invalida`, incluso si otro testigo
es válido. Un `declared_at` histórico nulo se conserva sin inferir un instante.

Al cerrar una sesión de repaso mediante `PUT /sessions/{id}`, hay que enviar el
código y el lenguaje del editor de repaso. En una sesión ordinaria sigue siendo
posible cerrar usando el borrador guardado. R-604 añade a ese cierre el campo
opcional `reviewRating` (`AGAIN`/`HARD`/`GOOD`/`EASY`, solo en repasos):
contrato completo en la sección de unidad y valoración del repaso.

Precisión del cierre (R-508, corrección B): un código vacío o solo con espacios
en el repaso devuelve `400 entrada_invalida` y la sesión permanece abierta,
sin crear revisión ni observación. En sesión ordinaria solo el código omitido
o nulo recupera el borrador; el vacío explícito cierra sin revisión.
El cierre repetido de una sesión ya cerrada sigue devolviendo esa sesión sin
efectos (sin revisión, sin reprogramación y sin segunda observación R-601), y
la respuesta al iniciar un repaso no incluye la revisión anterior (`revisionId`
nulo y ningún campo de código en `Session`). La reflexión sigue siendo opcional
al cerrar (F-013); `pedagogia-v1` exige ≥25 caracteres tras `btrim` solo para
acreditar aplicación autónoma, y ese motivo se expone en la evidencia del reto
(`REFLECTION_TOO_SHORT`), no como rechazo del cierre. Campo aditivo del
dashboard: `Challenge.reviewAt` expone `study.review_at` ya almacenada en
`resume` y en `reviews` (vencidos, ordenados por esa fecha); no cambia los
intervalos ni el criterio de vencimiento (`review_at <= CURRENT_DATE`).
El detalle de la ficha (`GET /problems/{id}`) sigue incluyendo los borradores
en la respuesta aunque la vista de repaso no los muestre: ocultarlos en el
transporte exigiría un contrato nuevo y queda fuera de este incremento.

La API acepta `JAVA`, `C` y `CPP`, con `JAVA` por defecto al guardar código
sin indicar lenguaje. La ficha incluye `drafts` por lenguaje y conserva `draft`
para los clientes de Java. Los borradores anteriores se migran a Java.

PostgreSQL captura una revisión inmutable con su lenguaje y una lista de pruebas inmutables en
la misma transacción de encolado. Hasta ocho ejecuciones en vuelo; una caja a
la vez. Al consultar se distinguen cola, compilación, ejecución, finalización,
fallo y cancelación parcial. Los trabajos sin iniciar expiran a los 30 min.

Tras una interrupción se registran como fallidos los trabajos en curso; los de
cola pueden seguir. Ningún fallo modifica el veredicto oficial declarado.

## Seguimiento y datos

Las habilidades se derivan de intentos sobre retos con clasificación revisada. La ventana es
de 60 días. Dos retos distintos con prueba pública o adicional validada
superada durante una sesión, reflexión de al menos 25 caracteres y autonomía
declarada dan **aplicación autónoma**. Una sesión posterior de repaso con la
misma evidencia para uno de esos retos da **consolidación observada**. Una
muestra aislada aporta actividad, no dominio. Las observaciones de formato,
compilación, ejecución y límites se muestran a partir de dos revisiones en
30 días, con referencias y confianza baja. Para un mismo reto y lenguaje,
reejecutar el mismo contenido cuenta una sola vez por categoría aunque cree
revisiones nuevas; se muestra la referencia más reciente. Fallos de infraestructura y
consultas al tutor no penalizan.

En `Learning.evidenceSessions` se comparan fechas antes de reducir las sesiones
a identificadores. Dentro de la ventana vigente, basta con que el último inicio
de repaso elegible del reto sea estrictamente posterior al primer cierre de una
práctica elegible del mismo reto. Esta consulta devuelve como máximo una fila
por reto y no depende del orden de inserción (F-014, R-503).

Las correcciones semanales cuentan retos donde una revisión reciente supera
una prueba que falló en una revisión de contenido distinto. Ambas ejecuciones
deben haber terminado en `DONE` y conservar la misma prueba, lenguaje, versión
de fuente, comparador y perfil registrado. Una ausencia de fuente en ambas
ejecuciones es válida (por ejemplo, en un reto personal); un perfil sin
registrar no permite verificar la compatibilidad. El plan combina
repasos vencidos, observaciones, tiempo disponible, temas
elegidos y prerrequisitos practicados. Si faltan retos apropiados, el
recomendador omite la familia sin candidato auditable (ver abajo). El plan
incluye fundamentos y rutas temáticas que enlazan al índice de conceptos del
catálogo.

### Recomendador explicable (`recomendaciones-v2`, R-507)

`GET /dashboard` expone `suggestionPolicy` (`recomendaciones-v2`) junto a
`ruleVersion` (`pedagogia-v1`, sin cambios) y cada `Suggestion` añade, tras
los cinco componentes heredados (`kind`, `problemId`, `title`, `reason`,
`evidence`), los campos aditivos `family`, `policyVersion`, `reasonCodes`,
`concept` (concepto primario `concepts[0]` de la clasificación revisada) y
`factors` (valores calculados, `clave=valor`). Es aditivo para Jackson y para
el frontend actual: `frontend/src/types.ts`/`CatalogScreen.tsx` consumen solo
los campos heredados e ignoran los nuevos y `suggestionPolicy` (limitación
documentada: mostrar códigos/factores es R-509; con cero sugerencias el panel
renderiza una lista vacía sin texto explícito de «datos insuficientes»). El
texto `reason` se deriva de los códigos/factores de la elección elegida, no
es independiente, y `evidence` enlaza solo ejecuciones ya existentes (máx. 3),
nunca código ni notas.

Base elegible común: reto de `Catalog.classifiedForLearning()` (clasificación
revisada vigente), con muestra pública, no aparcado (`work != PARKED`), nivel
1–2 (solo nivel 1 si `minutes < 15`) y concepto primario presente. Como
máximo una sugerencia por familia y tres en total, en este orden, sin repetir
un reto ya elegido; si una familia no tiene candidato auditable se omite en
vez de rellenar con un marcador (lista vacía = datos insuficientes en la API).
No consume BKT, Elo, FSRS ni el grafo de prerrequisitos R-506; la taxonomía
`taxonomia-v1` solo aporta los prerrequisitos directos ya declarados del
concepto primario (o los de la clasificación revisada si el primario no es
canónico), sin bloquear ninguna elección libre.

- `REVIEW` («Consolidación»): `study.review_at` vencido o de hoy, en orden
  `review_at ASC, id ASC` (el más vencido primero). Código `repaso_vencido`;
  factores `repaso_vencido=true`, `review_at=…`, `dias_vencido=…`.
- `REINFORCE` («Refuerzo»): algún concepto objetivo (`concepto_objetivo`) o
  reto presente en una observación vigente (`dificultad_observada`), y sin
  aplicación autónoma vigente `pedagogia-v1` en ese reto. Orden: frecuencia
  máxima de observación descendente, observación sí/no, primario objetivo,
  cualquier concepto objetivo, nivel e id. Factores `concepto_objetivo=…`,
  `observacion=<categoría>:frecuencia=…`, `sin_aplicacion_autonoma=true`.
- `NEXT` («Siguiente desafío»): sin ejecuciones en la actividad de 60 días y
  con señal suficiente: primario objetivo (`concepto_objetivo`) o algún
  prerrequisito directo practicado (`prerrequisitos_practicados`, practicado
  = presente en `Skill.practiced`). Orden: primario objetivo, nº de
  prerrequisitos practicados, nivel e id. Factores `concepto_objetivo=…`,
  `prerrequisito_practicado=…`, `sin_trabajo_reciente=true`; `evidence` vacía.

Sin aleatoriedad: mismas entradas (ventanas de 60/30 días, vencimientos y
preferencias ya vigentes) producen la misma lista y el mismo desempate
(nivel, id). La fórmula ponderada experimental de ROADMAP §8.2
(`0.35*necesidad + …`) **no** se adopta: sigue siendo propuesta sin calibrar,
a comparar en R-609; `recomendaciones-v2` es la política versionada explícita
que sustituye la heurística anterior (marcadores forzados por familia y la
semilla fija «Enteros» como practicado, ambas retiradas).

### Recomendador híbrido en sombra (`hibrido-v1`, R-609)

Comparativa de solo lectura, sin persistencia nueva (sin migración) y sin
cambiar el dashboard: `GET /api/v1/learning/hybrid/shadow` devuelve
`{mode:"shadow", calibrated:false, policyVersion:"hibrido-v1", weights,
deferredFactors, families[REVIEW, REINFORCE, NEXT], computedAt}`. Cada
familia trae el ranking híbrido (acotado a 200, con `totalCandidates` y
`truncated`) y, al lado, la `v2Suggestion` que `recomendaciones-v2` elige hoy
para esa misma categoría sobre la misma foto de datos (null si v2 omite la
familia), con sus `reasonCodes`. Las tres familias se devuelven siempre, sin
mezclar categorías: el híbrido solo reordena dentro de cada categoría y no
cambia qué se sugiere. La foto (pools ordenados por v2, sugerencias v2 y
preferencias) sale de una única lectura repetible de `Learning`
compartida con el dashboard; el pool de cada familia es el de v2 tras la
exclusión secuencial de los retos ya elegidos en familias anteriores, y su
primer elemento es por construcción la sugerencia v2.

El núcleo puro `Hybrid` puntúa con la media ponderada de la propuesta de
ROADMAP §8.2 (necesidad 0.35, adecuación 0.25, repaso 0.20, novedad 0.10,
objetivo 0.10) **como hipótesis `hibrido-v1` sin calibrar**, renormalizando
solo sobre los factores presentes (`score = Σ(w·f)/Σ(w)`; el payload expone
`availableWeight`, el denominador). Cada factor llega como `value` en [0,1]
o `null` si ausente, con `weight` y `present`: ausente ≠ cero observado. Sin
ningún factor presente no hay score: `score: null`,
`availableWeight: 0`, `personalizacion: "AUSENTE"` (ruta base en orden v2);
con algún factor presente, `personalizacion: "PRESENTE"`. Desempate:
score descendente, orden base de v2 (`baseOrder`) e id; después se difieren
los conceptos primarios repetidos tras las alternativas (diversidad por
concepto). La semántica exacta de cada factor, su condición de ausencia y
la fuente única que lo alimenta (sin doble cómputo) están en
[learning-engine](learning-engine.md#recomendador-híbrido-en-sombra-r-609).
El factor de grafo (`grafo_prerrequisitos`, R-506) queda diferido por decisión
de alcance y declarado en `deferredFactors`, sin peso, aunque su código ya
está en esta base (merge #31 vía `develop`). La comparativa reutiliza el
replay de BKT/Elo/FSRS en una sola foto `REPEATABLE READ READ ONLY`; no
escribe anclas, snapshots, `study` ni un ranking propio. El dashboard principal
lee también sus preferencias y referencia convencional en esa foto; captura
la decisión fuera de ella solo si sigue vigente su generación. Sin datos reales
suficientes la comparación es mecánica/no concluyente (R-610/R-607 deciden).

El dashboard y el detalle se calculan cada uno en una lectura repetible
con la misma versión de reglas (`pedagogia-v1`). El detalle identifica la
clasificación revisada utilizada (fuente, huella SHA-256 del JSON de
PostgreSQL, conceptos, nivel y procedencia); una provisional o ausente no
aporta dominio. Las sesiones incluyen el UUID de cierre, revisión,
lenguaje, fechas, tipo y motivo de inclusión o exclusión. Un caso que
justifica el resultado lleva ID de ejecución, revisión ejecutada, versión
de fuente, comparador, huella del perfil, fecha, prueba, intento, origen y
resultado. El repaso referencia la primera práctica elegible del reto, incluso
si aparece en otra página. Los resultados fuera del vocabulario se exponen
como `UNKNOWN`; las fuentes y comparadores históricos fuera del formato
vigente se restituyen como huellas opacas. Un perfil JSON `null` no
demuestra compatibilidad. La huella identifica la representación guardada;
la compatibilidad se decide en PostgreSQL por igualdad `jsonb`, no por
igualdad de huellas.
Las correcciones muestran una pareja compatible por reto; las observaciones
del detalle muestran todos los intentos de ese reto que cuentan para
la frecuencia de la categoría, manteniendo el límite de candidatos vigente.
No se devuelven código, entradas, salidas ni reflexiones en este contrato.
La copia v2 conserva los registros base: el detalle se vuelve a calcular
con las reglas y clasificación vigentes, y puede variar si cambian la
clasificación o el corte temporal. Cada página es una evaluación nueva;
`evaluatedAt` permite distinguir lecturas en momentos diferentes.

R-601 añade la tabla `learning_observation` (migración aditiva `V8`, con
V7 reservado en otra línea): un hecho por sesión (`session_id` único),
congelado por `Learning.endSession` en la misma transacción del cierre
sin backfill —revisión y lenguaje exactos o nulos, fechas copiadas de la
sesión, autonomía declarada, longitud de reflexión sin su texto, snapshot
de clasificación (`REVIEWED`/`PROVISIONAL`/`STALE`/`NONE`, huellas y
`reviewed_source`; `STALE` espeja las tres condiciones de
`Catalog.needsReview`, solo sin `REVIEWED` vigente, y nunca produce
`INCLUDED`), `policy_version` `oportunidades-v1`, decisión
(`INCLUDED`/`EXCLUDED`) y categoría separadas, códigos de razón estables y
referencias acotadas del testigo de R-505 (solo ids y `outcome`). Índices
de reconstrucción por `(problem_id, finished_at, session_id)` y
`(finished_at, session_id)`. No se infiere autonomía desde el tutor: la
categoría usa la declaración del cierre y no tutorías `DONE` nivel 5.
El contrato completo está en [learning-engine](learning-engine.md#captura-r-601-oportunidades-v1).

La copia JSON `retolab-workspace`, `version: 3`, contiene `settings`,
`exportedAt` y `tables`: `problem`, `problem_source`, `test_case`, `draft`,
`revision`, `study`, `classification_change`, `execution`, `execution_case`,
`official_result`, `tutoring`, `practice_session` y `learning_observation`
(esta última tras `practice_session`, en orden `(finished_at, session_id)`).
Las filas usan los nombres de columna de las migraciones, incluido el
lenguaje; se conservan UUID, fechas y referencias. Las copias v1 y v2
siguen legibles (version-aware: restauran con cero observaciones); al
restaurar una copia de versión 1, se añade Java a sus borradores y
revisiones. El formato es una instantánea privada, no un API de intercambio ni de mezcla de
dos espacios. Excluye la caché, los trabajos de importación y la configuración
secreta. La restauración valida el formato y las relaciones en una transacción;
`learning_observation` forma parte de `PERSONAL` (espacio vacío y borrado).
La validación previa a escribir es profunda por versión: coherencia de
sesión/revisión/lenguaje y tiempos en observaciones, decisión/categoría/
clasificación según la captura vigente, testigo válido en `execution_case` u
`official_result` AC de la copia para toda observación `INCLUDED`, `D` y
`anchor_key` de `elo_anchor` según `elo-v1`/`EloShadow.anchorKey`, y enlaces
de `practice_session`, `execution_case` y `official_result` al mismo reto u
a su ejecución/revisión; los campos ausentes en copias viejas se omiten.
`Backup.restore` considera ocupadas también las preferencias distintas de las
predeterminadas —con una excepción: un destino cuya única personalidad sean
impresiones automáticas mostradas (`adaptive_decision` con captura
`shown` de `dashboardMain`, sin ninguna elección) no bloquea la restauración
y esas filas se sustituyen dentro de la misma transacción; una elección o una
captura explícita sí mantienen el rechazo—. Las lee bajo el mismo bloqueo exclusivo de `workspace` que
usa el guardado de preferencias. Si el guardado se confirma primero, se
rechaza la restauración; si la restauración gana, el guardado con la
generación anterior se rechaza. Los valores predeterminados explícitos se
tratan igual que el estado de preferencias sin inicializar.

### Taxonomía pedagógica versionada `taxonomia-v1` (R-501)

Contrato técnico de la taxonomía (el pedagógico, en [learning-engine](learning-engine.md#taxonomía-pedagógica-taxonomia-v1-r-501)):

- **Artefacto**: `backend/src/main/resources/taxonomia-v1.json`, recurso classpath en
  tiempo de ejecución (sin red ni BD). Raíz con `version` = `taxonomia-v1`, `scales`
  (`level{min,max}` y `confidence.values[]` con criterio), `concepts[]` e
  `provisionalVocabulary[]` (anexo separado, no canónico).
- **Clase**: `es.retolab.Taxonomy` (`backend/.../Taxonomy.java`). `INSTANCE` carga el
  recurso una vez en el arranque; `fromJson(String)` es la factoría de validación que
  comparten carga y pruebas. Concepto: `id` slug único, `name` único también tras
  normalizar (trim, minúsculas, sin diacríticos), `tramo`, `definition`, `examples`,
  `nonExamples`, `coreSkill` y `prerequisites` como lista de **ids** de conceptos
  declarados (sin autorreferencias). El grafo prerrequisito→concepto se valida con la
  ordenación de Kahn en la carga: un ciclo impide arrancar. Cualquier recurso ausente,
  versión distinta o grafo inválido lanza `IllegalStateException` (fallo cerrado).
- **Escalas declaradas**: `level` entero 1–5 y `confidence` ∈ {`BAJA`, `MEDIA`, `ALTA`},
  las mismas que ya imponían `Practice.Classification` (`@Min(1)@Max(5)`) y
  `Practice.Confidence`.
- **Validación**: `Taxonomy.validateClassification(JsonNode)` devuelve códigos estables
  vacíos si la clasificación tiene la forma real de los datos (`level` en escala,
  `concepts` no vacío de nombres canónicos o ids, `prerequisites` opcional de nombres
  canónicos o ids, `confidence` en el enum; campos extra ignorados) y, si no,
  `clasificacion_no_objeto`, `nivel_fuera_de_escala`, `sin_conceptos`,
  `prerrequisitos_no_lista`, `concepto_desconocido:<texto>`,
  `prerrequisito_desconocido:<texto>` o `confianza_fuera_de_enum:<texto>`. El anexo
  provisional no pasa esta validación como canónico.
- **Consumo actual y límites**: `Learning.SKILLS` deriva de `coreSkillNames()` (14
  nombres, mismo orden y salida que la lista literal anterior). `validateClassification`
  no se cablea en `Practice.updateStudy` en R-501: la UI edita conceptos como texto
  libre y las escalas ya se exigen por Bean Validation; cablearla exigiría UI de
  vocabulario y tratamiento del anexo, en R-502/R-506 (R-502 ya la aplica al
  promover clasificaciones revisadas; el contrato está en la sección de revisión
  de clasificaciones). La taxonomía no modifica
  clasificaciones persistidas, `Catalog.needsReview` ni las observaciones R-601
  (congelan nombre y huella de su momento); sin migración: no hay cambios de esquema
  ni del formato de copia.

### Prototipo BKT en sombra (R-602)

- **Núcleo**: `es.retolab.Bkt` (puro, sin BD): `Params(initialMastery,
  transition, guess, slip)` finitos en [0,1]; `predict`, `update` por
  acierto/fallo y `replay` secuencial determinista que devuelve la serie
  de estados posteriores. Fórmulas y rechazo de probabilidad cero según
  [learning-engine](learning-engine.md#prototipo-bkt-en-modo-sombra-r-602).
  Política `bkt-v1` con el vector sintético (0.30, 0.15, 0.20, 0.10) sin
  calibrar como defecto.
- **Elegibilidad**: solo `learning_observation` `INCLUDED` con
  `classification_status='REVIEWED'` y concepto no nulo +
  `AUTONOMOUS_SOLVED`/`ASSISTED_SOLVED`, orden `(finished_at, session_id)`,
  por concepto congelado. `REVIEW` y todo `EXCLUDED` fuera: en v1 no hay
  negativos fiables, así que con los datos actuales solo hay aciertos.
- **Persistencia**: migración aditiva `V10` crea `bkt_shadow_snapshot`
  (PK `(concept, policy_version)`; mastery, observaciones aplicadas,
  aciertos, última observación `finished_at`/`session_id`, `params`
  jsonb, `computed_at`). `BktShadow.recompute(concept)` replaya y hace
  upsert en una transacción; la lectura nunca depende de que exista
  snapshot. La tabla no entra en la copia v3 y `Backup` la descarta al
  borrar y al restaurar: tras restaurar v3 se reconstruye idéntica
  replayando las observaciones restauradas.
- **Lectura**: `GET /api/v1/learning/bkt/shadow[?concept=…]` devuelve
  `{mode: "shadow", calibrated: false, policyVersion, params, states[],
  totalConcepts, truncated}` (concepto válido ≤150 caracteres; sin
  concepto, solo conceptos con observaciones elegibles, en lista
  ordenada y acotada a 200, filtrando conceptos degenerados —blancos o
  >150— para no abortar el listado; `truncated` si el total supera lo
  devuelto). Cada estado lleva mastery, `nextPrediction`, conteos y
  última observación aplicada. El GET recalcula en una foto de solo
  lectura, sin consultar ni modificar la caché. `computedAt` identifica
  el cálculo de la respuesta cuando hay observaciones (si no, `null`).
  Solo la materialización interna explícita puede modificar la caché.

### Señales estáticas léxicas (R-606)

- **Núcleo**: `es.retolab.StaticSignals` (puro, sin BD/red/ejecución ni
  dependencias de parsing): limpia comentarios y literales —y en C/C++
  las directivas del preprocesador— y cuenta patrones léxicos sobre
  tokens (bucles, condicionales, consola por lenguaje, recursión directa
  con `main` aparte, Map/Set/List, arrays y `sort` neutro), con el
  patrón exacto de cada señal en su javadoc y la tabla de mapeo a
  conceptos de `taxonomia-v1` como propuestas `status: "propuesta"`
  (sin nivel ni confianza) en
  [learning-engine](learning-engine.md#señales-estáticas-léxicas-r-606-señales-v1),
  incluidos sus falsos positivos/negativos conocidos.
- **Lectura**: `GET /api/v1/problems/{id}/revisions/{revisionId}/signals`
  reutiliza `Practice.revision(id, revisionId)` (404 si la revisión no
  es de ese reto) y devuelve `{revisionId, problemId, language,
  analysis{policyVersion, language, braceBalanced, signals[],
  proposals[]}}` sin el código fuente. No se acepta código arbitrario
  por HTTP —analizar por revisión almacenada no abre superficie nueva—,
  no hay persistencia ni migración, y el resultado no alimenta
  clasificaciones, dashboard ni observaciones. Sin frontend; la
  decisión de incorporación es R-607.
### Evaluación comparada BKT en sombra (R-603)

- **Clases**: `es.retolab.BktEvaluator` (núcleo puro, sin BD) y
  `es.retolab.BktEvaluation` (servicio de lectura). La evaluación es
  derivada y de solo lectura: sin migración, sin tablas nuevas y sin
  escribir el snapshot de R-602 (probado: la tabla queda vacía tras
  evaluar). Reutiliza la única definición SQL de elegibilidad
  `BktShadow.ELIGIBLE` (visible para el paquete) y el orden
  `(finished_at, session_id)`; sin concepto enumera los conceptos
  elegibles válidos (≤150 caracteres, no blancos) ordenados y acotados a
  200, con `totalConcepts`/`truncated` como en sombra; la petición
  explícita se valida igual (`400` si el concepto no es válido).
- **Anti-fuga y línea base**: cada observación se puntúa con la predicción
  BKT del estado anterior a ella y con
  `tasa-historica-previa-suavizada-v1` —`(aciertosPrevios+1)/(totalPrevios+2)`
  solo del mismo concepto—; el resultado del intento nunca entra en su
  propia predicción. Una actualización de probabilidad cero en la
  secuencia propaga el rechazo de `Bkt.update` (fallo cerrado).
- **Métricas y soporte**: Brier medio con valores emitidos; log loss medio
  con recorte `[1e-15, 1−1e-15]` sobre la probabilidad del resultado
  observado solo dentro del logaritmo. `MIN_SUPPORT=30` y ambas clases:
  sin soporte, `metrics`/`globalMetrics` son `null` y el veredicto es
  `INSUFFICIENT_SUPPORT` (el veredicto con soporte compara solo Brier).
  Las 10 bandas por deciles publican siempre `n`/`correct` y suprimen
  media y tasa con `n<30` en la banda.
- **Lectura**: `GET /api/v1/learning/bkt/evaluation[?concept=…]` devuelve
  `{mode: "shadow", calibrated: false, policyVersion: "bkt-v1", params,
  baseline, minSupport, uncertaintyNote, concepts[{concept, n, correct,
  meanModelPrediction, predictionStdDev, currentMastery, nextPrediction,
  metrics|null, supported, verdict}], globalMetrics|null, globalSupported,
  globalVerdict, calibrationBands[10], totalObservations, totalConcepts,
  truncated}`. `predictionStdDev` es la dispersión descriptiva poblacional
  de las predicciones previas emitidas, no un intervalo de confianza
  (no hay ninguno en v1). No entra en la copia ni alimenta dashboard,
  `pedagogia-v1`, progreso o repasos. Contrato pedagógico completo en
  [learning-engine](learning-engine.md#evaluación-comparada-r-603).
- **Sintéticos**: `es.retolab.BktSynthetic` (semilla fija `60320261211`)
  genera perfiles con fallos solo para el arnés de pruebas; no se cablea a
  endpoints ni escribe en tablas de aprendizaje, y ningún resultado
  sintético se presenta como calibración real.
### Grafo de prerrequisitos consultable (R-506)

Contrato técnico (el pedagógico, en
[learning-engine](learning-engine.md#grafo-de-prerrequisitos-ejecutado-r-506)):

- **Clase**: `es.retolab.PrerequisiteGraph` (`@Service`), construida desde la
  `Taxonomy` inyectada (`INSTANCE` en producción vía el constructor con `Db`;
  factoría de pruebas con cualquier `Taxonomy.fromJson`). Sin migración ni
  persistencia: nodos, aristas, niveles y recorridos se derivan en memoria
  del artefacto; la preparación lee `learning_observation`.
- **Aristas**: solo `SUGERENCIA_PEDAGOGICA` desde los `prerequisites` de la
  taxonomía (A→B «A prepara para B»). En este incremento no se derivan
  aristas de clasificaciones persistidas (ni revisadas ni provisionales):
  no existe tipo `REQUISITO_DECLARADO` y ningún conteo mezcla orígenes. La
  versión del grafo es `taxonomia-v1` (la de la taxonomía). Nodos aislados
  incluidos (nivel 0). Acotado por construcción: 20 nodos.
- **Recorridos**: orden topológico de Kahn con desempate FIFO por orden de
  declaración (documentado en la respuesta como `tieBreak`; Kahn no fija el
  orden entre nodos sin relación), cierre transitivo de prerrequisitos,
  dependientes directos y nivel por camino más largo desde una fuente.
  `validateProposedEdges` (puro, sin endpoint de escritura) devuelve códigos
  estables (`concepto_desconocido:`, `auto_arista:`, `arista_duplicada:`,
  `ciclo:`) y evalúa ciclos sobre la unión con las aristas vigentes.
- **Lecturas**: `GET /api/v1/learning/graph` devuelve `{version,
  source: "taxonomia", includesReviewedClassifications: false,
  blocksFreeChoice: false, tieBreak, nodes[], edges[], topologicalOrder}`
  (el payload declara su origen y alcance frente a R-502: solo taxonomía,
  sin clasificaciones revisadas incorporadas);
  `GET /api/v1/learning/graph/readiness?concept=<id|nombre>` devuelve el
  concepto (id, nombre, tramo, nivel) y, por prerrequisito en orden
  topológico, `{conceptId, conceptName, direct, distance, evidenceState,
  eligibleObservations, attributableObservations}`. `evidenceState` es
  estimación derivada de evidencia (separada de la relación): elegible =
  constante SQL única `BktShadow.ELIGIBLE` compartida (INCLUDED revisada,
  concepto congelado, `AUTONOMOUS_SOLVED`/`ASSISTED_SOLVED`; `REVIEW` no
  cuenta). Concepto desconocido, del anexo provisional o en blanco → `400`
  con código `concepto_no_canonico` (vocabulario inválido, no «sin datos»).
- **No-bloqueo**: `blocksFreeChoice` es siempre `false` y ningún endpoint
  deniega retos; solo `WorkspaceApi` consume el servicio (grep sobre
  `backend/src/main/java`: sin referencias desde catálogo, plan ni selección
  de problemas). Sin frontend en este incremento.
### Prototipo Elo adaptativo en sombra (R-608)

- **Núcleo**: `es.retolab.Elo` (puro, sin BD): `Params(initialRating, k,
  difficultyByLevel)` con K finito y >0 y mapa exacto de niveles 1–5 con
  dificultades finitas; `expected(R,D)`, `update(params,R,D,S)` con
  `S∈{0,1}` y `replay` secuencial determinista. `E` satura a 0/1 en
  double ante diferencias finitas extremas (documentado en
  [learning-engine](learning-engine.md#prototipo-elo-adaptativo-en-modo-sombra-r-608)).
  Política `elo-v1` sin calibrar: K=32, rating inicial 1200, anclas por
  nivel revisado 800/1000/1200/1400/1600 (el volumen nunca ancla).
- **Elegibilidad (distinta de BKT)**: solo la primera candidata por
  problema —`INCLUDED` + `AUTONOMOUS_SOLVED`/`ASSISTED_SOLVED` (S=1), en
  orden `(finished_at, session_id)`— actualiza; esa primera candidata
  consume la oportunidad aunque sea «sin ancla» (las siguientes son
  posteriores ignoradas). `REVIEW` y todo `EXCLUDED` fuera: sin negativos
  fiables en v1 (un fallo de compilación no es S=0).
- **Persistencia**: `elo_anchor` (V11, PK
  `(problem_id, anchor_key, policy_version)`) conserva nivel y D
  históricos. Se fija por inserción inmutable en el cierre elegible o
  la restauración, bajo el bloqueo de generación, nunca al consultar.
  La huella congelada de la observación es la clave
  preferente `classification_version` (liga el nivel), y solo sin ella
  `reviewed_source`/`classification_source_version`. La tabla
  `elo_shadow_snapshot` (V11) era una caché derivada; se conserva el
  esquema, pero no se lee ni se publica el rating global. Sin fila de
  ancla, para la observación del cierre se usa su clasificación
  capturada; para las demás se consulta `Catalog.reviewedLevel` (semántica
  `REVIEWED_CLASSIFICATION` de `Catalog`, sin SQL divergente) solo si
  lo congelado liga ese nivel: con `classification_version` presente se
  exige igualdad con la versión vigente (las huellas de fuente solas no
  ligan el nivel y quedan solo como fallback sin versión congelada);
  sin coincidencia no se inventa dificultad. Si el nivel revisado
  cambia **tras** fijar el ancla, el replay usa el ancla fijada para la
  huella congelada: el historial no se reescribe. Si cambia con el ancla
  todavía ausente (también solo el nivel, bajo la misma huella de
  fuente), la oportunidad pasa a «sin ancla» en vez de derivar el nivel
  equivocado.
- **Copia y lectura**: ninguna de las dos tablas entra en las copias
  hasta v4 y `Backup` las descarta al borrar/restaurar. La restauración
  solo vuelve a fijar anclas verificables desde la pedagogía y huellas congeladas
  en las observaciones **si la clasificación revisada no cambió desde
  la captura** (rating, conteos y anclas idénticos, probado en
  PostgreSQL 17). Si cambió solo el nivel, la oportunidad histórica
  queda «sin ancla» tras restaurar (fallo cerrado, nunca la D nueva;
  la portabilidad del ancla histórica queda para la fase 5).
  `GET /api/v1/learning/elo/shadow` calcula en una foto
  `REPEATABLE READ READ ONLY`, sin escribir anclas ni caché, y devuelve
  `{mode:"shadow", calibrated:false, policyVersion, params, rating,
  counts{applied,posteriorIgnored,reviewIgnored,withoutAnchor,excluded},
  bandSupport, problems[], totalProblems, truncated, computedAt}`;
  problemas sin ancla = estimación insuficiente declarada por su conteo,
  nunca con dificultad inventada; listado acotado a 200 (rating y
  conteos cubren todo el historial). El híbrido usa el mismo replay en
  su foto de lectura, sin depender de un rating persistido.

### Prototipo FSRS en sombra (R-605)

Decisión y semántica completa en [learning-engine](learning-engine.md#prototipo-fsrs-en-sombra-r-605).

- **Servicio**: `es.retolab.FsrsShadow` (patrón BKT/Elo). Por problema replaya
  SOLO sesiones de repaso cerradas con valoración explícita (`review=true`,
  `finished_at` y `review_rating` no nulos de `practice_session`), en orden
  `finished_at ASC, id ASC` con desempate UUID por bytes sin signo (el orden
  de PostgreSQL, no `UUID.compareTo` con signo): primera valoración
  `Fsrs7.initState` y siguientes `nextState` con los días calendario UTC entre
  cierres valorados (entero, mínimo 0; dos el mismo día UTC = 0). Mapeo
  `AGAIN=1, HARD=2, GOOD=3, EASY=4` (el de la propia librería,
  `Learning.ReviewRating.fsrsRating`). Las sesiones sin valoración no cuentan
  ni se convierten en grado. El corte es estricto: solo cuentan las
  valoraciones con `finishedAt < computedAt` (la igualdad queda excluida, como
  el `availableAt < predictAt` de `TemporalEvaluation`; las filas se conservan).
- **Reloj controlado**: ningún `now()` en el servicio ni en el replay puro
  (verificado por inspección: todo `computedAt` entra por parámetro; en tests,
  un instante fijo). El
  endpoint `GET /learning/fsrs/shadow` declara como corte la fecha actual del
  servidor y la devuelve en la respuesta. La propuesta se ancla en la fecha
  UTC del último cierre valorado más `max(1, round(intervalo a retención
  objetivo))` días —la redondez ya fijada en `ReviewSimulation`—.
- **Fallback y comparación**: sin valoraciones, estado `SIN_VALORACIONES`,
  sin propuesta ni fecha inventada (visible al pedir un problema existente; el
  listado solo incluye problemas con valoraciones). Con
  valoraciones, la respuesta devuelve siempre la propuesta junto al
  `study.review_at` vigente y su `deltaDays` (propuesta − vigente, nulo si
  falta alguno), sin escribir ninguno.
- **Guarda anti-NaN**: antes de serializar o proponer se exige estado usable
  (componentes finitos, estabilidades en [0.0001, 36500], dificultad en
  [1, 10], las cotas internas de `Fsrs7`) e intervalo finito en [0, 36500];
  en caso contrario el problema queda `ESTADO_NO_FINITO` sin propuesta ni
  snapshot. Desviación deliberada frente al ascendente: la curva de olvido
  Java solo acota la estabilidad por abajo y su `weight2` puede desbordar con
  una estabilidad enorme; recortar en silencio fabricaría una propuesta desde
  un estado inventado, así que el servicio rechaza (segunda línea: los
  `CHECK` de rango de V13 en PostgreSQL).
- **Persistencia**: migración aditiva `V13` crea `fsrs_shadow_snapshot`
  (PK `(problem_id, policy_version)`; estabilidad lenta/rápida y dificultad,
  `rating_count > 0`, última valoración `finished_at`/`session_id`/grado,
  `desired_retention`, `params` jsonb con los 34 parámetros efectivos y
  `computed_at` sin default de pared). Es una proyección reconstruible fuera
  de la copia v3: `Backup` la descarta al borrar y al restaurar (como BKT/Elo)
  y tras restaurar se reconstruye replayando `practice_session` (probado en
  PostgreSQL 17). El GET recalcula en una foto de solo lectura y no usa
  ni modifica la caché. La materialización interna explícita conserva el
  bloqueo de generación y elimina una fila previa sin valoraciones.
- **Lectura**: `GET /api/v1/learning/fsrs/shadow[?problemId=…]` devuelve
  `{mode:"shadow", calibrated:false, policyVersion:"fsrs-v1",
  params{desiredRetention:0.90, parameters[34]}, problems[], totalProblems,
  truncated, computedAt}`. Por problema: `status`
  (`CON_PROPUESTA`/`SIN_VALORACIONES`/`ESTADO_NO_FINITO`), `ratingCount`,
  `stability`/`difficulty`/`stabilityFast`, `proposedReviewAt`,
  `proposedIntervalDays`, `reviewAt`, `deltaDays`, `lastRatedAt`,
  `lastRatedSessionId`, `lastRating`, `computedAt`. Sin problema, listado
  acotado a 200 por `problem_id`; problema ausente `404`, parámetro mal
  formado `400` (patrón del proyecto). Sin frontend; no toca progreso, plan ni
  `study.review_at`. La única vía al dashboard es indirecta y en sombra
  híbrida: `Learning.hybridSnapshot` añade al pool `REVIEW` híbrido (no a la
  sugerencia v2, que sigue siendo la vigente vencida) los elegibles sin
  `review_at` con propuesta FSRS vencida o de hoy según el `computedAt` de la
  foto, ordenados por fecha efectiva y problema; una fecha vigente futura
  nunca se sustituye por FSRS. La paridad binaria `f32` contra el
  binario ascendente sigue pendiente (sin `cargo`/`rustc` en el entorno) y la
  incorporación se decide en R-607.

### Unidad y valoración del repaso (R-604)

Decisión pedagógica en [learning-engine](learning-engine.md#unidad-y-valoración-del-repaso-r-604):
la unidad es el problema (su planteamiento) y la valoración es una
autodeclaración de recuperación (`AGAIN`/`HARD`/`GOOD`/`EASY`), nunca
derivada de duración, muestras o resultados, y no evidencia de dominio.

- **Persistencia**: migración aditiva `V12` añade
  `practice_session.review_rating text` nullable con
  `CHECK (review_rating IN ('AGAIN','HARD','GOOD','EASY'))`; sin backfill
  (las filas previas quedan `null`). La captura R-601 no cambia: la columna
  no existe en `learning_observation`. La copia v3 transporta
  `practice_session` con `to_jsonb(row)`, así que el campo viaja sin tocar
  `Backup.TABLES`; las copias v1/v2 restauran con `null` (roundtrip probado
  en PostgreSQL 17).
- **Contrato de cierre**: `PUT /sessions/{id}` acepta el campo aditivo
  opcional `reviewRating` en `EndSession` (el cliente actual no lo envía →
  `null`; el constructor de cinco argumentos se conserva). `Session` expone
  `reviewRating` como campo aditivo (enum o `null`). Semántica cerrada, en
  este orden: (1) valoración mal formada (fuera del conjunto exacto en
  mayúsculas) → `400 entrada_invalida` antes de cualquier efecto, también
  en un cierre duplicado; (2) sesión ya cerrada con valoración bien formada
  → devuelve la guardada sin cambiarla (no-op idempotente de R-508);
  (3) sesión abierta no-repaso con valoración → `400`, sesión abierta, sin
  revisión ni observación; (4) repaso con código en blanco → `400` de
  R-508 sin guardar valoración; (5) repaso con valoración `null` →
  permitido y persiste `null`; con valoración válida → persiste en la
  misma actualización del cierre. La respuesta al iniciar un repaso sigue
  con `reviewRating` `null` y sin revisión anterior.
- **Núcleo y simulación puros, sin superficie nueva**: `es.retolab.Fsrs7`
  (transcripción en `double` de `fsrs-rs` v7.0.0, 34 parámetros por defecto
  recortados como `parameter_clipper_v7.rs`; `initState`, `retrievability`,
  `nextState`, `intervalAtRetention`) y `es.retolab.ReviewSimulation`
  (`memoria-sintetica-v1` frente a intervalos [2, 7, 21]: carga y retención
  simuladas con semilla fija). Ninguna de las dos clases toca BD, reloj ni
  `study.review_at`, no hay endpoint en este incremento y no sustituyen el
  calendario vigente: son modo sombra para la evaluación de R-605, que debe
  cerrar la paridad `f32` con el binario ascendente. Sin frontend: la UI no
  pide todavía la valoración y el campo nuevo no rompe al cliente actual.

## Flujos y fronteras de confianza

```mermaid
flowchart LR
    UI[React / CodeMirror] -->|API mismo origen| API[Spring Boot]
    API -->|JDBC| DB[(PostgreSQL 17)]
    API -->|Loopback y token| R[Runner Python]
    R --> S[Bubblewrap / systemd / cgroups v2]
    S --> C[Compiladores y programas]
    API --> I[Importador HTTPS restringido]
    I --> A[Acepta el Reto]
    API --> T[AIProvider opcional]
    T --> P[Proveedor local o remoto consentido]
```

El diagrama es una vista lógica, no un inventario de clases o procesos verificado de nuevo. El despliegue actual es privado, monousuario y ligado a loopback. Las cabeceras RetoLab y la generación del cuaderno no sustituyen autenticación remota. Mantener los nombres internos por compatibilidad hasta una migración deliberada.

### Borradores y ejecuciones

```mermaid
sequenceDiagram
    participant U as Editor
    participant B as Backend
    participant D as PostgreSQL
    participant R as Runner
    U->>B: Guardado con lenguaje y versión
    B->>D: Actualización condicionada a versión
    B-->>U: Nueva versión o conflicto
    U->>B: Solicitud de ejecución con UUID y código
    B->>D: Instantánea y trabajo en transacción
    B-->>U: Identificador de ejecución
    B->>R: Ejecutar pruebas de la instantánea
    R-->>B: Resultados y diagnósticos
    B->>D: Persistir resultados vinculados
    U->>B: Consultar ejecución
    B-->>U: Resultado de la revisión original
```

La restauración crea otra revisión y no sustituye borradores de otros lenguajes. El veredicto oficial es declarado manualmente, se vincula a la revisión enviada y no deriva del resultado local. El comparador documentado normaliza CRLF a LF y conserva el resto; no aplicar `trim()` universal ni tolerancias numéricas implícitas. Las entradas sin salida esperada permiten observar comportamiento, no acreditar corrección. Los casos adicionales necesitan validación independiente.

### Tutor y privacidad

`GET /services` informa del destino completo, el modelo, la versión opaca (`ai.version`), si hay un proveedor temporal (`ai.temporary`) y el destino del servidor permitido (`ai.serverDestination`). En una consulta avanzada enviar `send: true` y `providerVersion` igual a la versión que se mostró al usuario. Una versión obsoleta devuelve `409 proveedor_cambiado`; si la configuración cambia tras la aceptación, el trabajo no se redirige. Las pistas locales siguen sin depender de la versión.

`PUT /tutor/provider` recibe `{version, source, model, apiKey}`. `source` solo acepta `NVIDIA` o `SERVER`; no acepta URLs del navegador. `DELETE /tutor/provider?version=…` restablece los valores de arranque con una versión nueva. Ambas operaciones requieren las cabeceras locales y de generación vigentes; las versiones antiguas se rechazan con `409` y los datos inválidos con `400`. Guardar no contacta con el proveedor. La clave solo existe en el proceso del backend y viaja al endpoint autorizado como encabezado `Authorization`, nunca en el contexto. Las respuestas HTTP y copias no contienen la clave; la columna nullable `tutoring.provider_version` es interna y se omite de las copias.

Según la descripción funcional del producto, `AIProvider` admite proveedores compatibles con `/v1/models` y `/v1/chat/completions` y salida estructurada. Las primeras pistas y recomendaciones funcionan sin IA. La ayuda avanzada requiere proveedor disponible; la solución completa requiere confirmación adicional. Cada consulta remota exige consentimiento explícito y destino visible, incluso si el proveedor está configurado. No enviar notas automáticamente. Acotar el código, extracto del enunciado, preferencias y diagnósticos; si se adjunta una ejecución, limitar a dos entradas y extractos. Registrar modelo y revisión analizada, permitir cancelar y aplicar diffs solo con coincidencia del código y lenguaje y acción explícita. Los detalles de implementación, timeouts y formato de salida deben contrastarse con el adaptador real antes de cambiarlos.

#### T05 · Confirmación y revocación del proveedor (#125)

`G` es la generación de `workspace` en PostgreSQL. En el backend del cuaderno hay una conexión publicada inmutable: fija `F(v)` o temporal `T(G₀,v,F')` con un fijo de retorno ya creado. Cada versión identifica una conexión concreta. La vista efectiva es `T` solo si `G = G₀`; en otra generación es **ese mismo** `F'`. El fijo no depende de la generación. Una reserva `P[G]` identifica una transición en curso, no un proveedor utilizable. Las credenciales y las reservas pertenecen al proceso; no se replican entre instancias.

| Operación | Orden y efecto observable |
|---|---|
| `configure` / `remove` | Con `workspace FOR SHARE` y el bloqueo de cola `854003`, comparar la versión efectiva y reservar una única transición para G. Preparar un temporal de G o un fijo con versión nueva. Cancelar los trabajos pendientes de la versión saliente en esa transacción. Otras escrituras y admisiones avanzadas de G reciben `409 proveedor_cambiado` mientras exista la reserva. |
| Commit del cambio | El primer commit confirma la cancelación, **no** publica. Spring ya liberó los bloqueos SQL. En `afterCommit`, `REQUIRES_NEW` obtiene `FOR SHARE` y comprueba G de nuevo. Bajo ese bloqueo, retirar la reserva exacta y asignar `active` bajo el monitor es el punto de confirmación. Si ganó la sustitución del espacio, `409 espacio_cambiado` sin tocar la conexión vigente. Un éxito HTTP requiere publicación efectiva; un cambio posterior puede sustituirla antes de que llegue la respuesta. |
| Rollback | Una excepción, un fallo diferido de commit o `rollbackOnly` no publican ni confirman la cancelación. `afterCompletion` retira solo la reserva de esa operación. El valor interno en una transacción envolvente es provisional hasta el commit exterior. |
| `restore` / `delete` | `FOR UPDATE` excluye la publicación. El commit que cambia G invalida el temporal anterior y deja libre la nueva generación, incluso si queda una reserva antigua. El rollback conserva G y su conexión. La limpieza de `Backup` por generación suelta referencias; no decide la validez ni crea una versión. |
| `info` / `ask` / `explain` | Las lecturas no escriben. Si cambia la referencia mientras se consulta G, se repite la lectura. `ask` usa la misma vista con G bloqueada, verifica consentimiento y versión y vincula el trabajo a esa versión. `explain` comprueba la identidad efectiva antes de cada intercambio, durante la espera y al recibir la respuesta; nunca redirige un trabajo al fijo. La limpieza que materializa el mismo fijo no cancela su consulta. |

El monitor nunca se mantiene al esperar SQL o HTTP. La transacción corta de confirmación requiere otra conexión del pool y solo adquiere el bloqueo de lectura de la fila. Si no puede validar la generación, no se confirma el cambio; una cancelación ya comprometida no se deshace por un fallo posterior de infraestructura. Se evita tanto almacenar la clave en PostgreSQL como mantener bloqueos durante la comunicación con el proveedor. Véase la [matriz de comprobación](verificacion.md#t05--intercalaciones-del-proveedor).

#### Contexto y contrato de respuesta

[`Tutor`](../backend/src/main/java/es/retolab/Tutor.java) guarda `prompt_version` y construye el contexto desde la revisión. Desde `algora-es-4`, incluye las preferencias escritas para la consulta. Las notas, el enunciado privado y el objetivo del plan quedan en el cuaderno. La ficha, los límites y la muestra públicos se incluyen cuando la fuente vigente coincide con la de la consulta, que es la de la ejecución si se adjuntó una. El cliente exige una nueva confirmación cuando cambia el código, el lenguaje, la ejecución seleccionada o las preferencias de la consulta; no sustituye una ejecución pendiente de cargar por el código del editor. [`ChatProvider`](../backend/src/main/java/es/retolab/ChatProvider.java) separa las instrucciones del JSON de contexto, solicita `json_schema`, comprueba que la respuesta llegó completa, la deserializa a `Answer`, rechaza campos de texto nulos y descarta propuestas de código cuando no proceden. La comprobación de este contrato no acredita el soporte de todos los proveedores ni la [calidad pedagógica](verificacion.md#evaluación-del-tutor).

## Trazabilidad y control de cambios

| Área | SPEC | Invariantes de ARCHITECTURE.md | ROADMAP |
|---|---|---|---|
| Borradores e historial | F-004–007 | INV-01, 02, 08, 09 | R-104–107, R-306 |
| Pruebas y ejecución | F-008–010 | INV-03, 05, 12 | R-101–104, R-110–111 |
| Veredicto oficial | F-011 | INV-04, 15 | R-110 |
| Catálogo y fuentes | F-001–003 | INV-06, 07 | R-201–211 |
| Tutor | F-012 | INV-10, 11 | R-109, R-401–405 |
| Aprendizaje | F-013–015 | INV-06, 13 | M5, M6 |
| Copias y preferencias | F-016–017 | INV-09, 14 | R-107–108 |

Estas referencias orientan la revisión; no declaran tareas cerradas. Para cambios de contratos, perfiles, migraciones o políticas de comparación, registrar motivo, compatibilidad, pruebas, plan de recuperación y actualización de documentación. No modificar migraciones ya aplicadas sin analizar el mecanismo de Flyway y la estrategia de evolución.

### Lotes revisables de muestras (R-204)

Modo `BATCH` del importador (`Importer.Mode.BATCH`, migración V9): el contrato de `POST /imports` gana un campo aditivo opcional `ids` que solo usa este modo; los modos existentes lo ignoran y el constructor de tres argumentos se conserva. La lista es explícita y auditable (sin planificación automática ni descarga masiva): 1..50 ids distintos en el rango de problema 100..999999, validados en servidor antes de crear el trabajo (cualquier incumplimiento devuelve 400 sin crear job). La lista se persiste en `import_job.batch_ids` (jsonb) con `target` nulo; un reintento con el mismo lote mientras hay un trabajo activo devuelve ese trabajo, y con otro lote devuelve ocupado, como el resto de modos. `import_job` no forma parte de la copia v3.

Procesamiento en el orden de la petición, con progreso persistido tras cada ficha. Una ficha está *preparada* si tiene fuente actual y una muestra pública de esa huella (la misma semántica que el inventario R-203; el esquema exige salida y validación para PUBLIC): las preparadas se omiten sin petición de red (reanudable e idempotente, sin duplicar `test_case` por el índice único vigente) y el resto se importa por la ruta habitual (`importProblem(id, false)`) con las garantías de conservación de R-202 intactas. `processed` cuenta preparadas y omitidas. Las incidencias quedan en `errors` como strings compatibles con la UI actual (`#<id> <CODIGO>: <detalle>`): `SIN_MUESTRA_PUBLICA` si la ficha se importó sin muestra utilizable para la huella vigente (no cuenta como preparada), `FALLO_IMPORTACION` si la descarga o el parseo fallaron (se conserva el mensaje seguro existente). No se distingue «no disponible/no autorizado» de otros fallos HTTP porque la infraestructura actual no lo sostiene de forma fiable; inventarlo daría falsas precisiones. El estado final reutiliza la regla existente (DONE sin incidencias, PARTIAL con preparadas e incidencias, FAILED sin preparadas).

### Revisión de clasificaciones con procedencia (R-502)

`ClassificationReview` (`backend/.../ClassificationReview.java`) implementa la promoción **explícita** de una clasificación provisional (o manual) a revisada. Es el primer paso que cablea `Taxonomy.validateClassification` en runtime; `Practice.updateStudy` sigue sin usarla (la clasificación personal es texto libre, sin UI de vocabulario). Sin migración: la procedencia vive dentro del JSONB `problem.pedagogy` y el historial en la tabla existente `classification_change`; el formato de copia v3 no cambia (`pedagogy` y `classification_change` ya viajaban en él).

| Operación | Contrato |
|---|---|
| `GET /api/v1/catalog/classification-candidates?page=0&size=30` | `CandidatePage{items,page,size,more}` en orden determinista por `id` (`page` 0–40000, `size` 1–100; fuera de rango, `400 entrada_invalida`). Cada candidata: `problemId`, `level`, `concepts`, `prerequisites`, `confidence`, `estimateSource` (`STATEMENT_ESTIMATE`|`TOPICS_ESTIMATE`) y `estimateHash` (solo cuando existe; nulo en por-categorías). Es la estimación provisional **aplicable** que `Catalog` mostraría hoy: fuente actual presente, sin revisión vigente, sin estimación de enunciado obsoleta y sin ninguna de las tres condiciones de `needsReview`. Quedan excluidas las ya revisadas vigentes y las obsoletas (esas se tratan por `needsReview`, no se promueven tal cual). |
| `POST /api/v1/problems/{id}/classification-review` | `{justification, origin, classification?}` con cabecera de generación (`db.write`). Devuelve `Outcome{problemId,status,codes,classification,provenance}`. |
| `POST /api/v1/catalog/classification-review-batches` | `{items:[{problemId,justification,origin,classification?}]}`; informe `BatchReport{items:[{problemId,status,codes}]}` solo en la respuesta. |

- **Origen `PROVISIONAL`**: promueve la estimación aplicable vigente (enunciado no obsoleto o, en su defecto, por categorías). **`MANUAL`**: exige `classification` completa en forma `Practice.Classification` (level 1–5, concepts/prerequisites, confidence enum, reason), validada con Bean Validation (bordes HTTP) y, en el servicio, con las mismas reglas convertidas a códigos + `Taxonomy.validateClassification` (el lote no cascada Bean Validation sobre los elementos para que el rechazo sea por ficha, no global). Los ids de la taxonomía aportados se normalizan a nombres canónicos al guardar. Cualquier vocabulario fuera de la taxonomía —incluido todo el anexo provisional (p. ej. «Intervalos»)— se rechaza como no canónico con los códigos del validador; la salida es corregirlo en `MANUAL` o dejarlo provisional. Nunca hay promoción automática ni por antigüedad.
- **Justificación**: obligatoria, no vacía tras `trim`, máximo 1000 caracteres (aplicado en servidor en ambos modos). Se guarda recortada en la procedencia.
- **Escritura atómica por ficha** (`db.write` con la generación del workspace; guarda condicional sobre la foto leída para que dos promociones concurrentes no dupliquen historial): `problem.pedagogy` := clasificación normalizada (level/concepts/prerequisites/reason/confidence; se conservan campos extra previos como `scheme`/`summary`) + `provenance` `{source: STATEMENT_ESTIMATE|TOPICS_ESTIMATE|MANUAL, estimateHash? (solo cuando aplica), taxonomyVersion: «taxonomia-v1», justification, reviewedAt}`; `problem.reviewed_source` := huella de la fuente actual; fila en `classification_change` (`previous` = pedagogía anterior completa o `null`, `replacement` = nueva pedagogía completa). No se toca `study.classification` ni su precedencia.
- **Idempotencia**: si ya hay clasificación revisada vigente para la huella actual (personal vigente o pedagogía con `reviewed_source` igual a la huella y nivel), la promoción devuelve `ALREADY_REVIEWED` con el estado actual, sin reescribir ni añadir historial (en individual, `200` sin error).
- **Lote**: 1..50 ids distintos en rango 100..999999 (mismo patrón que R-204); vacío, exceso, duplicados o ids inválidos → `400` sin escrituras. Cada ficha se evalúa en su propia transacción: estados `PROMOTED|ALREADY_REVIEWED|REJECTED` por ficha, y una rechazada no aborta el lote. El informe del lote no se persiste; lo durable es `classification_change`.
- **Rechazos** (individual: `400` con código estable `clasificacion_rechazada` y los códigos en el mensaje; ficha inexistente: `404 no_encontrado`; sin escritura parcial): `justificacion_obligatoria`, `justificacion_excedida`, `justificacion_invalida`, `origen_obligatorio`, `sin_fuente_actual`, `estimacion_obsoleta` (hash de la estimación de enunciado no coincidente con el `statementHash` vigente), `clasificacion_obsoleta` (semilla o personal obsoletas en modo `PROVISIONAL`; en `MANUAL` sí cabe corregirlas contra la huella actual), `sin_estimacion_aplicable`, `clasificacion_manual_obligatoria`, `edicion_en_conflicto`, más los códigos de `validateClassification` (`nivel_fuera_de_escala`, `sin_conceptos`, `concepto_desconocido:<texto>`, `prerrequisito_desconocido:<texto>`, `confianza_fuera_de_enum:<texto>`, `prerrequisitos_no_lista`) y las reglas de Bean Validation que el validador no re-chequea (`razon_obligatoria`, `razon_excedida`, `conceptos_excedidos`, `prerrequisitos_excedidos`, `concepto_vacio/excedido`, `prerrequisito_vacio/excedido`, `concepto_duplicado:<texto>`, `prerrequisito_duplicado:<texto>`, `prerrequisitos_obligatorios`). Errores estructurales del JSON (p. ej. un `confidence` fuera del enum al deserializar) son `400 entrada_invalida` de toda la petición, como el resto de la API.
- **Compatibilidad**: `needsReview`, la precedencia personal&gt;revisada&gt;provisional y la captura R-601 no cambian. La semántica de candidatas replica sobre la foto cruda la misma precedencia y las tres condiciones de obsolescencia de `Catalog` (sin redefinirlas en SQL divergente). Promover no convierte observaciones `EXCLUDED` pasadas en `INCLUDED` (véase [learning-engine](learning-engine.md#revisión-de-clasificaciones-r-502)). No hizo falta índice nuevo (la lista se filtra en memoria sobre filas ordenadas por clave primaria, como el inventario R-203) ni migración V10.

### Proyecciones canónicas, deduplicación y evaluación temporal (fase 4, #58)

Las proyecciones (nunca los hechos) resuelven conceptos con
`Taxonomy.resolveReference` (id, nombre exacto o normalizado trim/minúsculas/
sin diacríticos) y deduplican evidencias con `BktShadow.deduplicatedKeep`:
mismo `attemptId` cuenta una vez y un grupo de sesiones solapadas/tocándose
del mismo reto lo representa solo su primera observación
`(finished_at, session_id)`; si el representante no es elegible el grupo no
aporta. Se aplica en `BktShadow.readState`, en el replay de `EloShadow`
(las eliminadas por dedup conservan su cubeta en `counts`) y en la extracción
temporal. `PrerequisiteGraph`/`HybridShadow` consumen la resolución canónica
(readiness, preparación y necesidad vía BKT). La captura en
`Learning.captureObservation` lee clasificación, versión, `reviewed_source`
y `stale` en una sola consulta/foto, sin cambiar su semántica.

`TemporalTrials` alimenta `TemporalEvaluation` desde la persistencia con
`predictAt=started_at` y `availableAt=finished_at` (sin fuga por
disponibilidad). Elo solo ancla con fila `elo_anchor` por la
`classification_version` congelada; sin ella hay abstención
(`difficulty=null`). FSRS solo con repasos valorados y etiqueta
`rating != AGAIN`. Contrato HTTP aditivo de solo lectura:
`GET /api/v1/learning/temporal/{bkt|elo|fsrs}?from=&until=` (ventana como
`/evaluation`: `from < until` y `until` no futuro; modelo desconocido, 400).
Sin migración ni persistencia nueva; el soporte insuficiente/monoclase sale
como `INSUFFICIENT` con métricas nulas.

## Evolución y decisiones pendientes

- Ampliar muestras y clasificación revisada por lotes, preservando versiones históricas.
- Introducir comprobadores especiales solo para necesidades demostradas y con pruebas reproducibles.
- Evaluar BKT, FSRS, grafo de conocimientos y Visual Lab según M6 y M7; no forman parte del motor vigente documentado.
- Una integración oficial automática requiere comprobar permisos y contratos; no se presupone disponible.
- El acceso remoto o multiusuario requiere un diseño separado de autenticación, autorización, aislamiento reforzado, límites y privacidad; no exponer el entorno actual directamente.
- Revisar periódicamente versiones, fuentes y permisos con documentación oficial. Las consultas históricas y la comprobación acotada de R-201 no certifican disponibilidad futura.
