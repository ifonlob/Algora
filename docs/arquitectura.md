# Arquitectura y fuentes

> Revisión documental: 5 de diciembre de 2026. Base: descripción y evidencia histórica facilitadas por el usuario. No supone una nueva ejecución ni una inspección del repositorio.

## Relación con la documentación maestra

Este documento registra la arquitectura **concreta**, fuentes, contratos y parámetros locales documentados. [ARCHITECTURE.md](../ARCHITECTURE.md) establece la arquitectura de referencia y sus invariantes; [SPEC.md](../SPEC.md) define requisitos; [ROADMAP.md](../ROADMAP.md) prioriza cambios; [DESIGN.md](../DESIGN.md) gobierna la interfaz; [AGENTS.md](../AGENTS.md) define el proceso. [verificacion.md](verificacion.md) conserva evidencia y procedimientos de prueba. Ante discrepancias, inspeccionar código, migraciones y configuración; no cambiar el comportamiento solo para reconciliar textos. Actualizar conjuntamente los documentos afectados. Las versiones y cifras siguientes son históricas, no descubrimientos nuevos.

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

### Fuentes y catálogo, consulta de 3 de diciembre de 2026

| Origen | Qué se comprobó |
|---|---|
| [Volúmenes](https://aceptaelreto.com/problems/volumes.php) | Agrupaciones de cien IDs por incorporación. No son niveles. |
| [Categorías](https://aceptaelreto.com/problems/categories.php) y [FAQ](https://aceptaelreto.com/doc/faq.php#estadisticasListados) | Varias categorías por reto; `AC/Envíos` mide envíos y `AC/Usuarios` mide usuarios que lo intentaron. |
| [FAQ: compiladores](https://aceptaelreto.com/doc/faq.php#compiladores), [Plantillas](https://aceptaelreto.com/doc/templates.php) | El juez documenta GCC para C/C++, `-std=c++11`, OpenJDK 1.7 y GNU/Linux Intel de 32 bits. Las plantillas oficiales usan `main` en C/C++ y clase `solution` en Java. |
| [FAQ: muestras](https://aceptaelreto.com/doc/faq.php#descargarSamples), [Primer problema](https://aceptaelreto.com/doc/firstproblem.php) | Se anima a descargar los ZIP oficiales para comprobar la entrada y salida localmente. Su formato de salida incluye el salto final salvo excepción expresa. |
| [Pistas](https://aceptaelreto.com/doc/hints.php), [Créditos](https://aceptaelreto.com/doc/credits.php) | Pistas oficiales ligadas a ciertos envíos erróneos; créditos de autores y revisores por ficha. El tutor de Algora es independiente. |
| [Judge0 CE](https://ce.judge0.com/), [releases](https://github.com/judge0/judge0/releases) | API de trabajos y lenguajes dependiente de la instancia. La versión CE publicada 1.13.1 documenta Linux y cgroups v1; queda fuera del arranque local comprobado en cgroups v2. |

No apareció una API pública **documentada y con compromiso de estabilidad** de
¡Acepta el reto! Los listados web cargan JSON mediante
[`wsurl.js`](https://aceptaelreto.com/js/wsurl.js),
[`problemsinfo.js`](https://aceptaelreto.com/js/problems/problemsinfo.js),
[`updatetable.js`](https://aceptaelreto.com/js/updatetable.js) y
[`url.js`](https://aceptaelreto.com/js/url.js). El adaptador reproduce las
lecturas públicas de esos listados: parte de `/ws/volume/`, usa sus identificadores
internos, sigue `nextLink` cuando aparece y comprueba el total de cada volumen.

Los enlaces a ficha se forman con la función pública que usa la página y el
`num` descubierto. La autoría viene de créditos, o del comentario del ZIP en
la selección inicial. Al actualizar todos los volúmenes se recorre también
la rama oficial **Programación** desde `/ws/cat/` y se importan sus listados
paginados. Se verifica el total de cada categoría y el conjunto final de
identificadores frente a los volúmenes. Solo una captura completa sustituye
el índice temático.

En la comprobación se indexaron **749 títulos en 8 volúmenes**. La selección de
arranque aporta **22 fichas con ZIP comprobado** en los volúmenes 1–6 y **10
clasificaciones revisadas**. Los registros y huellas iniciales viven en
[`catalogo-inicial.json`](../backend/src/main/resources/catalogo-inicial.json).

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

No se encontró una licencia general de redistribución de enunciados. Algora
conserva enlaces y metadatos públicos, algunas descripciones originales
breves, huellas y los ZIP descargados localmente para practicar. El HTML se
analiza en memoria para extraer texto y enlaces permitidos; no se guarda ni se
inyecta en la interfaz. Existe importación personal de texto y pruebas como
alternativa. Las muestras deben ser UTF-8 válido, sin bytes nulos, y se
conservan sin recortar ni transformar CR, LF o espacios. El ZIP se lee en
memoria sin extraer rutas al disco.

Hay un único trabajo de importación, con separación mínima entre peticiones,
caché condicional de metadatos dinámicos y ZIP (6 h), dos intentos para errores
transitorios, y parada si la fuente limita o deniega el acceso. Solo se
consultan rutas HTTPS permitidas en el origen oficial, sin redirecciones ni
destinos privados, con tope de 1 MiB y plazo por respuesta. Una página vacía,
una ficha parcial o un ZIP fallido conservan lo que ya había. Una nueva
versión de fuente no reasigna resultados históricos ni valida automáticamente
pruebas y clasificaciones anteriores. Tras reiniciar, una importación activa
se reencola y omite las fichas comprobadas recientemente.

## Perfiles y frontera de ejecución

En Linux x86-64 se verificaron **OpenJDK 17.0.19** (`javac --release 7`),
**GCC 15.2** (`-std=c17 -O2 -lm`) y **G++ 15.2** (`-std=c++11 -O2`).

El arranque compila y ejecuta un programa de prueba por perfil. La API solo
anuncia perfiles comprobados. Los archivos `solution.java`, `solution.c`
y `solution.cpp` se compilan tal como están, sin reescribir el código.

La arquitectura, los límites y las funciones permitidas difieren del juez.

El worker ejecuta una prueba por caja. Monta en solo lectura el JDK o los
componentes de GCC que requiere el perfil, las bibliotecas de la distribución,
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

## Contrato de la aplicación

La API local está en `/api/v1`. Los cambios requieren
`X-RetoLab: 1`, JSON y `X-RetoLab-Workspace` (UUID de `GET /workspace`).

Los GET de listas grandes aceptan `page` a partir de cero. Los errores
incluyen `code`, `detail` y `diagnosticId`; `409` indica desactualización,
`429` capacidad agotada y `503` una integración no utilizable.

| Recurso | Operación |
|---|---|
| `/catalog`, `/catalog/coverage`, `/problems/{id}` | Combinan filtros y permiten buscar por título o por ID con `#`. `review=true` incluye repasos programados y retos marcados como pendientes; `due=true` se limita a repasos vencidos. La cobertura indica los conceptos y niveles que existen en el catálogo. |
| `/imports`, `/imports/latest`, `/personal-problems` | Crear trabajo de importación, ver estado o agregar ficha de texto personal. |
| `/problems/{id}/draft`, `/study` del problema | El borrador acepta `language` en la consulta GET y en el cuerpo PUT. Guardar con el UUID de versión del mismo lenguaje; enviar `null` si aún no existe. |
| `/problems/{id}/revisions`, `/restorations`, `/tests`, `/official` del problema | Los hitos aceptan `language`; restaurar actualiza el borrador del lenguaje de la revisión. Las pruebas se comparten y los envíos se vinculan a una revisión. |
| `/problems/{id}/runs`, `/runs/{uuid}` | Encolar, consultar y cancelar. El POST incluye `id` UUID idempotente, `code`, `language` y `tests` (lista vacía: batería pública actual). |
| `/problems/{id}/tutor`, `/tutor/{uuid}`, `/services` | Solicitar y leer consulta, cancelar, conocer configuración de servicios. El modelo se verifica al usarlo. |
| `PUT /tutor/provider`, `DELETE /tutor/provider?version=…` | Sustituir o retirar la configuración temporal del tutor. Devuelven solo metadatos de `services.ai`. |
| `/dashboard`, `/sessions`, `/workspace/preferences` | Evidencias, sesiones y preferencias. |
| `/backup`, `/personal-data/deletion` | Exportar, restaurar una copia íntegra y borrar datos con confirmación. |

Desde `algora-es-3`, una consulta avanzada puede incluir un extracto de la entrada y salida esperada de una muestra pública de la versión vigente (hasta 500 unidades UTF-16 por campo, con indicador de recorte). Una propuesta vacía o con el texto `null` se devuelve como `null`, también al consultar el historial.

El `GET /workspace` devuelve `preferencesVersion`. Cada `PUT /workspace/preferences`
envía ese valor en `X-RetoLab-Preferences-Version`, además de la generación del
cuaderno. La versión cambia al guardar; si falta se recibe `428` y, si ya no está
vigente, `409 preferencias_en_conflicto`. Así, una pestaña abierta no puede
deshacer un cambio guardado en otra, incluida una revocación del permiso de IA.

Al cerrar una sesión de repaso mediante `PUT /sessions/{id}`, hay que enviar el
código y el lenguaje del editor de repaso. En una sesión ordinaria sigue siendo
posible cerrar usando el borrador guardado.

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
30 días, con referencias y confianza baja. Fallos de infraestructura y
consultas al tutor no penalizan.

En `Learning.evidenceSessions` se comparan fechas antes de reducir las sesiones
a identificadores. Dentro de la ventana vigente, basta con que el último inicio
de repaso elegible del reto sea estrictamente posterior al primer cierre de una
práctica elegible del mismo reto. Esta consulta devuelve como máximo una fila
por reto y no depende del orden de inserción (F-014, R-503).

Las correcciones semanales cuentan retos donde una revisión reciente supera
una prueba que falló en una revisión de contenido distinto. El plan combina
repasos vencidos, observaciones, tiempo disponible, temas
elegidos y prerrequisitos practicados. Si faltan retos apropiados ofrece
«datos insuficientes». El plan incluye fundamentos y rutas temáticas que
enlazan al índice de conceptos del catálogo.

La copia JSON `retolab-workspace`, `version: 2`, contiene `settings`,
`exportedAt` y `tables`: `problem`, `problem_source`, `test_case`, `draft`,
`revision`, `study`, `classification_change`, `execution`, `execution_case`,
`official_result`, `tutoring` y `practice_session`. Las filas usan los nombres
de columna de las migraciones, incluido el lenguaje; se conservan UUID, fechas
y referencias. Al restaurar una copia de versión 1, se añade Java a sus
borradores y revisiones. El formato es una instantánea privada, no un API de intercambio ni de mezcla de
dos espacios. Excluye la caché, los trabajos de importación y la configuración
secreta. La restauración valida el formato y las relaciones en una transacción.
`Backup.restore` considera ocupadas también las preferencias distintas de las
predeterminadas. Las lee bajo el mismo bloqueo exclusivo de `workspace` que
usa el guardado de preferencias. Si el guardado se confirma primero, se
rechaza la restauración; si la restauración gana, el guardado con la
generación anterior se rechaza. Los valores predeterminados explícitos se
tratan igual que el estado de preferencias sin inicializar.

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

Por inspección, [`Tutor`](../backend/src/main/java/es/retolab/Tutor.java) guarda `prompt_version` y construye el contexto desde la revisión: incluye las preferencias de la consulta, el objetivo del plan y, si está guardado para el reto, un extracto del enunciado personal en lugar de la ficha. Eso hace pertinente comprobar el contexto efectivo y el consentimiento al editar el tutor. [`ChatProvider`](../backend/src/main/java/es/retolab/ChatProvider.java) separa las instrucciones del JSON de contexto, solicita `json_schema`, comprueba que la respuesta llegó completa, la deserializa a `Answer`, rechaza campos de texto nulos y descarta propuestas de código cuando no proceden. Esta inspección no acredita el soporte de todos los proveedores ni la [calidad pedagógica](verificacion.md#evaluación-del-tutor).

## Trazabilidad y control de cambios

| Área | SPEC | Invariantes de ARCHITECTURE.md | ROADMAP |
|---|---|---|---|
| Borradores e historial | F-004–007 | INV-01, 02, 08, 09 | R-104–107, R-306 |
| Pruebas y ejecución | F-008–010 | INV-03, 05, 12 | R-101–104, R-110–111 |
| Veredicto oficial | F-011 | INV-04, 15 | R-110 |
| Catálogo y fuentes | F-002–003 | INV-06, 07 | R-201–211 |
| Tutor | F-012 | INV-10, 11 | R-109, R-401–405 |
| Aprendizaje | F-013–015 | INV-06, 13 | M5, M6 |
| Copias y preferencias | F-016–017 | INV-09, 14 | R-107–108 |

Estas referencias orientan la revisión; no declaran tareas cerradas. Para cambios de contratos, perfiles, migraciones o políticas de comparación, registrar motivo, compatibilidad, pruebas, plan de recuperación y actualización de documentación. No modificar migraciones ya aplicadas sin analizar el mecanismo de Flyway y la estrategia de evolución.

## Evolución y decisiones pendientes

- Ampliar muestras y clasificación revisada por lotes, preservando versiones históricas.
- Introducir comprobadores especiales solo para necesidades demostradas y con pruebas reproducibles.
- Evaluar BKT, FSRS, grafo de conocimientos y Visual Lab según M6 y M7; no forman parte del motor vigente documentado.
- Una integración oficial automática requiere comprobar permisos y contratos; no se presupone disponible.
- El acceso remoto o multiusuario requiere un diseño separado de autenticación, autorización, aislamiento reforzado, límites y privacidad; no exponer el entorno actual directamente.
- Revisar periódicamente versiones y fuentes con documentación oficial. La consulta del 3 de diciembre de 2026 no certifica disponibilidad futura.
