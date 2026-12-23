# Motor de aprendizaje adaptativo

Diseño de experimentos locales para F-013–015. Los incrementos, estados y
dependencias están en el [roadmap](../ROADMAP.md#motor-adaptativo-estado-y-decisiones-pendientes).

## Evidencias y reconstrucción

`Learning` combina sesiones con ejecuciones `DONE` sobre el mismo código y
lenguaje. El acierto actual exige al menos un `MATCH` público o validado; el
resultado oficial declarado, el tutor y las observaciones de formato siguen
siendo señales separadas. Las clasificaciones vigentes se obtienen de `Catalog`
y pueden cambiar. El progreso actual usa 60 días; las observaciones, 30.
`/dashboard`, `/sessions` y `/workspace/preferences` alimentan Inicio, Progreso
y Plan. Las fechas vigentes de repaso se guardan en `study.review_at` en lugar
de inferirse del calendario. La copia v3 conserva además las observaciones
capturadas por R-601 (véase abajo); las sesiones cerradas antes de la migración
V8 no tienen observación y no se rellenan a posteriori.

R-107 es la puerta de integridad del plan y R-503 la de cronología. En una
base sintética PostgreSQL 17 con Flyway V1–V6, dos retos revisados con práctica
autónoma elegible hace 5 y 4 días y un repaso elegible del primero hace 10 días
produjeron `Consolidación observada` en `GET /api/v1/dashboard`. F-014 exige
`Aplicación autónoma` en esa secuencia. El resultado reproduce el defecto
descrito en el [contrato actual](arquitectura.md#seguimiento-y-datos).

Para R-601, la sesión cerrada es la unidad de captura. Conservar su UUID,
inicio y cierre, revisión exacta y lenguaje, referencias de ejecuciones/casos,
clasificación revisada congelada con fuente, versión y concepto evaluado,
reflexión y autonomía declarada por referencia a la sesión. Registrar ayuda
conocida sin inferir autonomía por ausencia de consultas. Separar hechos de
decisiones de inclusión; versionar la política y usar orden de cierre UTC con
desempate por UUID. Para consolidación, un repaso requiere inicio posterior al
cierre de una práctica elegible del mismo reto; un empate no prueba
posterioridad.

R-505 expone las pruebas que sustentan el cálculo vigente con
`GET /api/v1/dashboard/evidence/{problemId}` y la versión `pedagogia-v1`.
La proyección vincula una sesión a una ejecución y caso que cumplen
la política actual, y muestra la clasificación revisada **vigente** con
una huella de su contenido. `evaluatedAt` fecha el cálculo. Una asociación
reproducida en lectura no es una captura histórica y no alimenta los
experimentos. La futura captura de R-601 guardará lo que se conocía al
cerrar una sesión, sin rellenar a posteriori esa información.

### Captura R-601: oportunidades-v1

La política posterior `oportunidades-v2` se describe al final de esta guía.

Al cerrar una sesión, en la misma transacción que el cierre, `Learning`
inserta un hecho en `learning_observation` (migración aditiva `V8`; V7 está
reservado en otra línea y Flyway acepta el salto V6→V8). La unicidad por
`session_id` y `ON CONFLICT DO NOTHING` garantizan una sola fila ante un
doble cierre secuencial o concurrente; repetir el cierre de una sesión ya
cerrada antes de V8 devuelve la sesión sin fabricar fila (sin backfill).
Los hechos congelados son la sesión y su revisión exacta (si existe), el
lenguaje, `started_at`/`finished_at` copiados de la sesión, `is_review`, la
autonomía declarada y la longitud de la reflexión — nunca su texto ni el
código. El testigo reutiliza la semántica `SESSION_WITNESS` de R-505
(ejecución `DONE`, mismo problema, código y lenguaje de la revisión,
`source_version` vigente, dentro de la ventana de la sesión, `MATCH` en
prueba pública/validada y ningún resultado no `MATCH`/`OBSERVED` en esa
ejecución); `evidence` guarda solo `executionId`, `attemptId`, `testId` y
`outcome` de ese testigo, o `[]` si no hubo.

La clasificación se congela con el snapshot de `Catalog` vigente al cerrar:
estado `REVIEWED`/`PROVISIONAL`/`STALE`/`NONE` (`STALE`: la foto de
clasificación no es aplicable por obsolescencia según las tres condiciones
de `needsReview` de `Catalog` —pedagogía revisada contra la huella
vigente, clasificación personal contra su versión de fuente y estimación
de enunciado contra su huella—, solo cuando no aplica ninguna
clasificación `REVIEWED` vigente; nunca produce `INCLUDED`), versión de
fuente vigente, huella SHA-256 del
JSON clasificado, procedencia y `reviewed_source` del reto. El concepto
evaluado (`concept`) solo se rellena en observaciones `INCLUDED` y es el
primero de la clasificación revisada; provisional, obsoleta o ausente nunca
producen concepto evaluado. Cambiar la clasificación después no altera lo
capturado.

Reglas `oportunidades-v1` (`policy_version`): `INCLUDED` exige revisión no
nula, testigo elegible y clasificación revisada vigente con concepto
primario. Categoría: repaso → `REVIEW`; autónoma declarada →
`AUTONOMOUS_SOLVED`; asistida → `ASSISTED_SOLVED`. Toda exclusión queda
como fila `EXCLUDED`/`INSUFFICIENT_EVIDENCE` con razones estables de
inclusión/exclusión (`sin_revision`, `sin_testigo_elegible`,
`clasificacion_no_revisada`, `clasificacion_provisional`,
`clasificacion_obsoleta`, `sin_concepto_primario`, más `sesion_repaso` en
repasos y `ok` como primera razón de las incluidas): compilación fallida,
infraestructura, pruebas sin oráculo, veredicto oficial manual aislado y
clasificación provisional nunca crean un positivo ni un negativo binario.
La autonomía es exclusivamente la declarada al cerrar; no se infiere por
ausencia de consultas al tutor ni se usa una tutoría `DONE` de nivel 5
(`REVEALED`): vincularla a la revisión de cierre sería frágil y la
declaración del cierre ya recoge la ayuda conocida. Esta política no exige
la ventana de 60 días ni la reflexión mínima de `pedagogia-v1`.

`GET /api/v1/learning-observations[?problemId=…]` reconstruye las filas en
orden determinista `finished_at ASC, session_id ASC`, sin código,
reflexiones ni notas. La captura es modo sombra: no alimenta el dashboard
ni los indicadores vigentes. La copia pasa a v3 —exporta
`learning_observation` tras `practice_session` en orden
`(finished_at, session_id)` y la restaura validando relaciones por FK
con el espacio vacío/`PERSONAL` existentes—; las copias v1 y v2 siguen
legibles y restauran con cero observaciones, sin inventar historial.

No usar intentos antiguos como observaciones si falta esa atribución. No
convertir compilación, ejecución fallida, infraestructura, pruebas sin oráculo,
veredicto manual aislado ni una clasificación provisional en observaciones
binarias. Diferenciar resolución autónoma, asistida, solución revelada,
repaso y evidencia insuficiente. No acreditar etiquetas secundarias ni
atribuir automáticamente una discrepancia a un algoritmo. Exigir un concepto
primario revisado y evidencia suficiente de aplicación antes de aceptar un
positivo; un negativo requiere evidencia explícita del planteamiento
incorrecto para ese concepto. La ausencia de señales atribuibles puede dejar
el modelo sin observaciones. No duplicar compilaciones ni reintentos de una
misma oportunidad.

Conservar los hechos capturados en PostgreSQL bajo el bloqueo de generación
vigente, preferiblemente junto con el cierre; las proyecciones son
reconstruibles y se versionan por política y modelo. Si se añaden hechos que
no se recuperan desde las tablas existentes, hacer una migración aditiva y
evolucionar conjuntamente el formato de copia, validación, restauración,
borrado y comprobación de destino vacío; v1/v2 siguen siendo legibles.
La adquisición de evidencia nueva no modifica fechas ni estados anteriores.
No se necesita un servicio adicional ni se transmite código a un proveedor.

### Taxonomía pedagógica `taxonomia-v1` (R-501)

La fuente canónica para clasificaciones nuevas es
[`taxonomia-v1.json`](../backend/src/main/resources/taxonomia-v1.json), cargada al arrancar
por `Taxonomy` en `backend/`. Si el recurso falta, la versión no es «taxonomia-v1» o el
grafo no es válido (ids o nombres duplicados tras normalizar, prerrequisitos inexistentes
o autorreferidos, ciclo), la carga falla de forma cerrada con
`IllegalStateException`: no se arranca con una taxonomía a medias ni se sustituye en
silencio. Son 20 conceptos canónicos, cada uno con `id` slug único (p. ej.
`tipos-y-desbordamientos`), `name` único, `tramo`, `definition`, `examples` y
`nonExamples`: los 14 `coreSkill` que ya usaba `Learning.SKILLS` (Entrada y salida,
Enteros, Condicionales, Bucles, Aritmética, Arrays, Cadenas, Colecciones, Map y Set,
Tipos y desbordamientos, Recursión, Búsqueda, Ordenación, Complejidad) y 6 promovidos por
aparecer como concepto —no solo como texto libre— en las estimaciones por enunciado y en
la ruta orientativa §8.1: Sumas prefijas y Dos punteros (Eficiencia inicial), Divisibilidad
(Profundización, teoría de números), Algoritmos voraces, Grafos y Programación dinámica
(Estrategias). `Learning.SKILLS` se deriva ahora de los nombres `coreSkill` en orden
declarado, con salida idéntica a la lista literal anterior.

En `prerequisites` de cada concepto van **ids**: un id A en B es la arista A→B («A prepara
para B»). La carga ejecuta la ordenación topológica de Kahn (desempate por orden de
declaración) y rechaza cualquier ciclo; lo desconocido no bloquea la libre elección de
retos: el grafo ordena y valida relaciones, no impone recorridos.

Escalas, según los datos reales (`catalogo-inicial.json`, 10 revisadas;
`catalogo-estimaciones-enunciado.json`, 12 provisionales):

- `level`: entero **1–5**. En los datos se observan 1–2 en las revisadas y 2–5 en las
  estimaciones; el 0 de `CatalogTopics` es un centinela interno de «sin nivel suficiente»,
  no un nivel clasificable. Semántica por valor (idea básica → estrategia compuesta →
  exigente) en el propio JSON.
- `confidence`: enum exacto **`BAJA`/`MEDIA`/`ALTA`**, el mismo de `Practice.Confidence`:
  `ALTA` = revisada leyendo enunciado y muestras; `MEDIA` = enunciado leído con una
  alternativa plausible (valor de las estimaciones por enunciado); `BAJA` = inferencia sin
  leer el enunciado completo (categorías oficiales), nunca sustenta por sí sola dominio.

El vocabulario que solo aparece en estimaciones provisionales (17 textos: p. ej.
«Intervalos», «Recorridos», «Geometría» como conceptos y «Bucles simples»,
«Enteros de 64 bits» o «Conteo de frecuencias» como prerrequisitos libres) vive en el
`provisionalVocabulary` del mismo artefacto, como anexo separado con procedencia por
ficha. No es canónico: `Taxonomy.validateClassification` lo rechaza como desconocido en
clasificaciones nuevas revisadas, y su promoción es trabajo de revisión de fichas (R-502),
no una decisión silenciosa de R-501. La validación acepta nombres canónicos o ids, exige
`concepts` no vacío, `level` en escala y `confidence` en el enum, e ignora campos extra;
devuelve códigos estables (`nivel_fuera_de_escala`, `sin_conceptos`,
`concepto_desconocido:…`, `prerrequisito_desconocido:…`, `confianza_fuera_de_enum:…`).

Compatibilidad: la taxonomía gobierna clasificaciones **nuevas**. No reescribe
clasificaciones guardadas en BD ni las estimaciones provisionales existentes, y no altera
las observaciones congeladas de R-601: estas conservan el nombre del concepto primario
(`concepts[0]` de la clasificación revisada al cerrar) y su huella tal como se capturaron;
un renombrado futuro en `taxonomia-v2` no los reescribe. Tampoco toca `needsReview`
(`Catalog`): la obsolescencia sigue dependiendo de las huellas de fuente, no de la
taxonomía. Por la misma razón, `validateClassification` **no se cablea todavía** en
`Practice.updateStudy`: la UI captura conceptos y prerrequisitos como texto libre
separado por comas y las escalas ya se exigen por Bean Validation (`level` 1–5 y enum
`Confidence`) con los mismos valores declarados; cablearla ahora rechazaría etiquetas
libres y del anexo sin una UI de vocabulario. R-502 sí la aplica, pero solo al
promover clasificaciones revisadas con procedencia (véase la sección siguiente);
R-506 validará relaciones sin bloquear la libre elección.

### Revisión de clasificaciones (R-502)

Promover una estimación provisional a revisada es un acto editorial del usuario
(justificación obligatoria, procedencia y taxonomía validadas), **no una
evidencia de aprendizaje**: no crea observaciones, méritos ni dominio. Solo
habilita las capturas futuras —una sesión cerrada después de promover congela
la nueva clasificación revisada (`concepts[0]` promovido como concepto
primario)—, mientras que las observaciones ya capturadas quedan congeladas tal
como estaban, incluidas las `EXCLUDED` por provisional: promover nunca las
convierte en `INCLUDED`. Si después cambia la huella de la fuente, la
clasificación promovida vuelve a `needsReview` (obsoleta, como cualquier
pedagogía revisada) y las observaciones históricas tampoco se reescriben. El
contrato completo (candidatas, orígenes, rechazo del anexo, idempotencia,
lote) está en [arquitectura](arquitectura.md#revisión-de-clasificaciones-con-procedencia-r-502).

## Referencias y decisiones por experimento

- **BKT clásico:** [Corbett y Anderson](https://doi.org/10.1007/BF01099821)
  rastrean reglas específicas de un tutor de programación; no validan
  inferencia a partir de entregas de juez. [pyBKT, artículo v2](https://arxiv.org/abs/2105.00385v2)
  y [licencia MIT](https://github.com/CAHLR/pyBKT/blob/master/LICENSE) son referencias,
  sin dependencia de Python. Con `p` previo, `a=P(resultado|sabe)` y
  `b=P(resultado|no sabe)`, actualizar con `q=pa/(pa+(1−p)b)`, seguido de
  `q+(1−q)T`. Para acierto, `(a,b)=(1−S,G)`; para fallo, `(S,1−G)`.
  La predicción previa al siguiente intento es `p(1−S)+(1−p)G`.
  Usar parámetros finitos y rechazar un resultado de probabilidad cero;
  no actualizar ante una observación no evaluable. Vector sintético
  `(L0,T,G,S)=(0,30;0,15;0,20;0,10)`: predicción `0,41`, siguiente estado
  `0,709756` con acierto y `0,193220` con fallo. Son valores de prueba,
  no parámetros calibrados.
- **Elo personal:** [Klinkenberg y cols.](https://doi.org/10.1016/j.compedu.2011.02.003)
  y [Pelánek](https://doi.org/10.1016/j.compedu.2016.03.017) describen
  adaptaciones educativas. Empezar con `E=1/(1+10^((D−R)/400))` y
  `R'=R+K(S−E)`, usando dificultades `D` fijas y calibrables por categorías
  revisadas. Actualizar solo la primera oportunidad elegible por reto; el
  repaso sirve para memoria. Sin observaciones cruzadas no se identifica
  dificultad poblacional. El volumen no es un ancla. La banda de éxito
  `0,60–0,80` es una hipótesis; mostrar soporte y declarar estimación
  insuficiente para retos sin clasificar.
- **FSRS:** candidato fijado para el ensayo: [FSRS-7 de `fsrs-rs` v7.0.0](https://github.com/open-spaced-repetition/fsrs-rs/releases/tag/v7.0.0),
  [BSD-3-Clause](https://github.com/open-spaced-repetition/fsrs-rs/blob/v7.0.0/LICENSE).
  Utiliza dos estabilidades (rápida y lenta), dificultad de memoria y
  [34 parámetros versionados](https://github.com/open-spaced-repetition/fsrs-rs/blob/v7.0.0/src/inference_v7.rs).
  Una implementación Java deberá contrastar recuperación, actualización e
  intervalo con resultados de esa etiqueta y conservar los avisos si adapta
  código. Cada elemento recuerda el planteamiento de un reto; la transferencia
  se observa en otro reto. Guardar calificación explícita Again/Hard/Good/Easy,
  fecha y zona aplicable; no derivarla de tiempo ni de muestras. Comparar carga
  y retención con el plan fijo, con `0,90` como objetivo provisional y sin
  deducir repasos pasados. Véase el [trabajo de origen](https://doi.org/10.1145/3534678.3539081).
- **Grafo:** [Kahn](https://doi.org/10.1145/368996.369025) para ordenación
  topológica en `O(V+E)` sin contar el orden de desempate. El marco de
  [Doignon y Falmagne](https://doi.org/10.1016/S0020-7373(85)80031-6)
  distingue relaciones de conocimiento de la estimación de un estudiante.
  `A → B` expresa que A prepara para B. Versionar aristas revisadas, distinguir
  requisito técnico y sugerencia pedagógica, probar ciclos y nodos aislados;
  lo desconocido no bloquea la elección.
- **Ranking híbrido:** priorizar repasos vencidos por categoría. Dentro de
  cada categoría calcular una media ponderada de factores conocidos,
  renormalizando por los pesos disponibles. Si no hay ninguno, usar la ruta
  base y declarar falta de personalización; distinguir factor ausente de
  cero observado. Justificar cada factor con datos, evitar doble cómputo y
  diversificar por concepto con desempate estable por ID. El
  [replay de Li y cols.](https://arxiv.org/abs/1003.0146v2) depende de
  decisiones registradas con selección aleatoria; el historial libre de
  Algora no permite ese contrafactual.

## Prototipo BKT en modo sombra (R-602)

Núcleo puro `es.retolab.Bkt` (sin BD ni aleatoriedad) con la formulación
exacta anterior: predicción `p(1-S)+(1-p)G`; acierto
`q=p(1-S)/(p(1-S)+(1-p)G)` y fallo `q=pS/(pS+(1-p)(1-G))`; posterior
`p'=q+(1-q)T`. Parámetros finitos en [0,1] (se rechazan al construir);
un resultado de probabilidad cero (denominador 0 o `q` no finito) se
rechaza al actualizar, sin tocar el estado. `replay` devuelve la serie
de estados posteriores en orden, sin efectos laterales. La política es
`bkt-v1` y sus parámetros por defecto son el vector sintético de
referencia (0.30, 0.15, 0.20, 0.10): predicción 0.41, tras acierto
0.709756, tras fallo 0.193220 (tolerancia ≤1e-6 en pruebas). Son
valores de prueba, etiquetados «sin calibrar» en código y en la API;
la calibración con datos es R-603.

**Elegibilidad (una observación almacenada no es elegible para todos los
modelos).** La serie por concepto se construye solo desde
`learning_observation` con `decision='INCLUDED'`,
`classification_status='REVIEWED'`, concepto no nulo (defensa ante una
copia artesanal; la captura V8 ya lo garantiza) y categoría
`AUTONOMOUS_SOLVED` o `ASSISTED_SOLVED` (outcome correcto), orden
`finished_at ASC, session_id ASC`, agrupada por el concepto congelado.
`REVIEW` se excluye —mide retención, dominio de R-604/FSRS, no
aplicación nueva— y todo `EXCLUDED` se excluye: en la política v1 no
existen negativos fiables (un fallo de compilación o sin testigo nunca
es un «fallo» BKT). Consecuencia: con los datos actuales solo habrá
actualizaciones por acierto; el `replay` puro sí acepta acierto/fallo
explícitos para futuros negativos evaluables.

**Persistencia y sombra.** La migración V10 añade `bkt_shadow_snapshot`
—mastery, nº de observaciones aplicadas y de aciertos, última
observación (`finished_at`/`session_id` del último aplicado), `params`
jsonb y `computed_at`, por (concepto, `policy_version`)—. Es una
proyección reconstruible —mera caché—: la materialización interna
explícita `recompute(concept)` replaya
desde las observaciones y hace upsert solo si hay observaciones
elegibles; con n=0 no persiste nada (devuelve el estado inicial en
memoria) y borra un snapshot previo, bajo el bloqueo de generación.
La caché no entra en la copia v3 y se
descarta al borrar/restaurar: restaurando una copia v3, el estado se
reconstruye idéntico replayando las observaciones restauradas (probado
en PostgreSQL 17). `GET /api/v1/learning/bkt/shadow?concept=…` usa
una foto de solo lectura y no consulta ni modifica la caché. Sin
concepto enumera solo los que tienen observaciones elegibles, hasta
200. Devuelve mastery, predicción del siguiente intento, conteos,
política y parámetros, con marca explícita `mode: shadow` y
`calibrated: false`. No modifica dashboard, `pedagogia-v1`, progreso
ni fechas de repaso, y no hay frontend en este incremento. Un conteo
pequeño es evidencia insuficiente para interpretar el número: el
estado expone predicción y conteos y no se inventan intervalos de
confianza en esta PR.

## Señales estáticas léxicas (R-606, `señales-v1`)

Núcleo puro `es.retolab.StaticSignals` (sin BD, sin red, sin ejecutar ni
compilar el código analizado y sin dependencias nuevas de parsing): un
analizador léxico propio y acotado que primero descarta comentarios,
literales de cadena/carácter (y bloques de texto Java y literales crudos
C++), y en C/C++ las directivas del preprocesador, y después cuenta
patrones sobre tokens. Sin `main` o con llaves desbalanceadas no lanza:
devuelve las señales parciales obtenibles con `braceBalanced=false`. El
patrón léxico exacto de cada señal está en el javadoc de la clase; en
resumen:

| Señal | Patrón (tokens ya limpios) | Propuesta de concepto |
|---|---|---|
| `LOOPS` | palabra ∈ {for, while, do} (un `do…while` aporta 2) | `bucles` |
| `CONDITIONALS` | palabra `if` (sin ternario) | `condicionales` |
| `CONSOLE_INPUT` | Java: `Scanner`; C: `scanf/fscanf/sscanf/gets/fgets(`; C++: `cin` | `entrada-y-salida` |
| `CONSOLE_OUTPUT` | Java: `System.out`; C: `printf/fprintf/sprintf/snprintf/puts/putchar/fputs/fputc(`; C++: `cout` | `entrada-y-salida` |
| `RECURSION` | llamada `f(` dentro del cuerpo de la definición detectada de `f`, con `f ≠ main` | `recursion` |
| `MAIN_RECURSION` | el mismo patrón restringido a `main(` (separada, nunca sumada a `RECURSION`) | `recursion` |
| `MAP` / `SET` | Java: tipos `Map/HashMap/…`, `Set/HashSet/…`; C++: `map/unordered_map/…`, `set/unordered_set/…` seguidos de `<` | `map-y-set` |
| `LIST` | Java: `List/ArrayList/…`; C++: `vector/list/deque/queue/stack/priority_queue` seguidos de `<` | `colecciones` |
| `ARRAY` | Java: `[]` declarador o `new tipo[n]`; C/C++: declarador precedido por token de tipo (la indexación `a[i]` tras `=`, `(`, `return` o `.` no cuenta) | `arrays` |
| `SORT` | llamada `sort(` o `qsort(` (cubre `Arrays.sort`, `Collections.sort`, `std::sort`) | `ordenacion` |

**Separación radical de la evidencia.** Una señal afirma únicamente que
un patrón léxico aparece; la propuesta lleva siempre
`status: "propuesta"`, va fusionada por concepto (p. ej. `MAP`+`SET` →
una propuesta `map-y-set`) y el tipo `Proposal` no expone nivel,
confianza ni justificación de clasificación revisada. Nada escribe en
`pedagogy`/`study.classification` ni alimenta dashboard, evidencia,
observaciones (R-601) ni indicadores; `sort` se reconoce y nunca se
penaliza. El único acceso es de solo lectura sobre una revisión ya
almacenada: `GET /api/v1/problems/{id}/revisions/{revisionId}/signals`
(sin recibir código por HTTP, sin devolverlo en la respuesta y con 404
si la revisión no es de ese reto). Sin persistencia ni migración nuevas,
sin frontend en este incremento. La incorporación, el rechazo o la
continuidad de estas señales se decide en R-607, midiendo falsos
positivos/negativos contra clasificaciones revisadas y decidir si
aportan algo sobre las reglas vigentes.

**Falsos positivos y negativos conocidos del enfoque léxico** (no hay
resolución de nombres, tipos ni expansión de macros):

- **Macros (C/C++):** las directivas `#define` se descartan enteras, así
  que un bucle, llamada o declaración generados por una macro no se
  detectan (falso negativo); un macro que abre/cierra llaves puede
  desbalancear el conteo y degradar el resultado a parcial.
- **Sobrecarga y llamadas cualificadas:** una llamada a otra sobrecarga
  con el mismo nombre dentro de la definición cuenta como recursión
  (falso positivo), igual que `this.f()` u `objeto.f()` en Java; la
  recursión indirecta o mutua (f→g→f) no se detecta (falso negativo,
  fijado en prueba). En C++, funciones definidas fuera de su clase
  (`void Cls::metodo()`) se reconocen por el patrón nombre+paréntesis+
  bloque, pero un constructor/destructor o una plantilla explícita
  pueden escapar o coincidir por nombre.
- **Lambdas:** la «recursión» a través de una lambda asignada a una
  variable (`std::function` en C++, campos funcionales en Java) no se
  atribuye a ninguna definición con nombre (falso negativo); un cuerpo
  de lambda anidado dentro de una definición sí se escanea como parte
  de ella.
- **Clases anidadas (Java):** los rangos de definición se solapan; una
  autollamada de un método de una clase local/anidada puede atribuirse
  también al método envolvente con el mismo nombre.
- **Colecciones y consola por nombre:** basta el token de tipo (Java)
  o el tipo seguido de `<` (C++) — una variable llamada `vector`,
  `cin` sombreado con otra cosa, o un `sort` propio del estudiante
  cuentan como la señal (falso positivo por homonimia). A la inversa,
  alias (`using`, importaciones estáticas, `var`, `auto` sin `<…>`),
  `BufferedReader` y la entrada por `System.in` a pelo no cuentan
  (falso negativo).
- **Arrays en C/C++:** listas de declaradores (`int x, a[3];`), typedefs
  de array y punteros a array escapan a la regla; un declarador tras un
  tipo en una declaración puede contar aunque el `[` final sea de otra
  cosa en código no compilable (el analizador no exige que el código
  compile: analiza también borradores rotos, y lo declara con
  `braceBalanced`).
### Evaluación comparada (R-603)

Núcleo puro `BktEvaluator` + lectura derivada `BktEvaluation`
(`GET /api/v1/learning/bkt/evaluation[?concept=…]`, solo lectura, sin
persistencia nueva): reutiliza la única definición SQL de elegibilidad de
`BktShadow.ELIGIBLE` y el mismo orden `(finished_at, session_id)`; no
reproyecta el snapshot de sombra ni toca dashboard, progreso ni repasos.

- **Anti-fuga (predicciones previas).** `score` recorre cada secuencia en
  orden y registra la predicción BKT del estado **antes** de aplicar esa
  observación (primer intento: predicción desde L0, 0.41 con el vector de
  referencia). La línea base `tasa-historica-previa-suavizada-v1` es la
  tasa acumulada **solo con observaciones anteriores del mismo concepto**,
  suavizada Laplace (1,1): `(aciertosPrevios+1)/(totalPrevios+2)` (primer
  intento: 0.5). Ninguna métrica usa el resultado del intento para
  predecirlo; probado con el oráculo con fuga explícito y en bucle con
  semilla (200 secuencias: primera predicción invariable sea cual sea el
  primer resultado).
- **Métricas.** Brier medio `Σ(p−y)²/n` con los valores emitidos y log loss
  medio con recorte a `[1e-15, 1−1e-15]` aplicado a la probabilidad del
  resultado observado solo dentro del logaritmo (extremo equivocado:
  `−ln(1e-15)`; finitos y acotados incluso con predicciones 0/1). El recorte
  no resucita actualizaciones de probabilidad cero: `Bkt.update` las sigue
  rechazando (coherente con R-602). El veredicto compara solo Brier
  (`MODEL_LOWER_BRIER` / `MODEL_NOT_LOWER_BRIER`).
- **Soporte y «no concluyente».** Ningún agregado se afirma sin
  `MIN_SUPPORT=30` observaciones **y ambas clases** en ese alcance: sin
  soporte, `metrics`/`globalMetrics` son `null` y el veredicto es
  `INSUFFICIENT_SUPPORT`. Se publican siempre los conteos (`n`, aciertos) y,
  como descriptivos sin afirmación, la media y la desviación típica
  poblacional de las predicciones previas emitidas. Las bandas de
  calibración son los 10 deciles de la predicción del modelo: publican
  siempre su `n` y su `correct`, y suprimen media/tasa observada cuando
  `n<30` en la banda (una predicción 1.0 cae en la última banda).
- **Incertidumbre sin inventar.** No hay intervalo de confianza en v1
  (un único estudiante y parámetros sin calibrar): la respuesta lleva
  `uncertaintyNote`, el `n` de cada cifra, `predictionStdDev` descriptiva
  (no es un intervalo) y la marca de soporte. `calibrated: false`,
  `mode: shadow`, política `bkt-v1` con el vector sintético de R-602.
- **Sintéticos separados.** `BktSynthetic` (semilla fija `60320261211`,
  4 perfiles con salto brusco 0.20–0.30 → 0.80–0.90 y 1 plano 0.35) es un
  generador puro solo para pruebas: no se cablea a ningún endpoint, no
  escribe en tablas de aprendizaje y sus resultados (global
  `MODEL_LOWER_BRIER` con n=560, perfil plano con victoria de la línea
  base) no son calibración real. Con los datos almacenados —solo aciertos
  elegibles en v1, sin clase de fallo— la evaluación real es siempre
  `INSUFFICIENT_SUPPORT`: resultado «no concluyente» honesto, no un fallo.
  La incorporación o rechazo de BKT sigue siendo decisión de R-607.
## Grafo de prerrequisitos ejecutado (R-506)

`PrerequisiteGraph` expone en modo informativo el grafo canónico de la
taxonomía inyectada (`Taxonomy.INSTANCE` en producción; cualquier taxonomía
vía `Taxonomy.fromJson` en pruebas). No persiste nada ni migra esquema:
todo se deriva del artefacto `taxonomia-v1` y de `learning_observation`.

- **Relaciones (única fuente de aristas).** Los nodos son los 20 conceptos
  canónicos (id, nombre, tramo), incluidos explícitamente los aislados
  (nivel 0, sin prerrequisitos ni dependientes). Las únicas aristas en este
  incremento son las de `prerequisites` de la taxonomía, con tipo
  `SUGERENCIA_PEDAGOGICA` («A prepara para B»). Las clasificaciones
  persistidas —revisadas o provisionales— no se convierten en aristas: no
  hay tipo `REQUISITO_DECLARADO` y ningún conteo mezcla orígenes; cuando
  R-502/lotes reales aporten aristas revisadas se añadirán con tipo propio.
  El payload lo declara explícitamente (`source: "taxonomia"`,
  `includesReviewedClassifications: false`) para que frente a R-502 nadie lea
  este grafo como si ya incluyera aristas revisadas. La versión del grafo es
  la versión de la taxonomía (`taxonomia-v1`).
- **Recorridos deterministas.** Ordenación topológica de Kahn (O(V+E) sin
  contar el desempate) con desempate documentado: FIFO por orden de
  declaración en la taxonomía —la cola inicial de grado cero va en ese
  orden y quien se libera entra al final recorriendo dependientes también
  en orden de declaración—. Kahn por sí solo no fija el orden entre nodos
  sin relación. Se exponen además el cierre transitivo de prerrequisitos,
  los dependientes directos y el nivel por camino más largo desde una
  fuente (0 si no hay prerrequisitos), para lectura por tramos.
  `validateProposedEdges` es puro (no persiste ni muta el grafo): acepta
  aristas candidatas id→id y devuelve códigos estables
  (`concepto_desconocido:<texto>` —incluye el anexo provisional, no
  canónico—, `auto_arista:<id>`, `arista_duplicada:<desde>-><hacia>`,
  `ciclo:<ids en orden de declaración>`), evaluando ciclos sobre la unión
  con las aristas vigentes. Como «adición» sobre esa unión, proponer una
  arista ya vigente es idempotente (se funde, sin código de error);
  `arista_duplicada` solo marca repeticiones dentro de la propia colección
  candidata.
- **Preparación ≠ relación.** Siguiendo a Doignon-Falmagne, que una
  arista exista (conocimiento) no estima al estudiante (evidencia). Para
  cada prerrequisito directo e indirecto, `readiness` clasifica su estado
  de evidencia con la misma elegibilidad de aplicación que BKT
  (`BktShadow.ELIGIBLE`, constante SQL única compartida): `CON_EVIDENCIA`
  si hay ≥1 observación INCLUDED revisada con ese concepto primario
  congelado en categoría `AUTONOMOUS_SOLVED`/`ASSISTED_SOLVED`;
  `SIN_EVIDENCIA` si hay observaciones atribuibles por ese concepto
  congelado (cualquier decisión/categoría) pero ninguna elegible —un
  `REVIEW` mide retención y no cuenta como aplicación—; `SIN_DATOS` si no
  hay ninguna observación atribuible. Lo desconocido es `SIN_DATOS`, nunca
  falso. Un concepto pedido desconocido o del anexo es vocabulario inválido
  (400 `concepto_no_canonico`), no «sin datos».
- **Nada bloquea.** `blocksFreeChoice` es siempre `false`: ningún endpoint
  deniega retos ni marca problemas como prohibidos, y ningún flujo
  existente (catálogo, plan, selección) consulta este servicio. El grafo
  ordena, valida y describe; usarlo para recomendar es R-507/R-609.
## Prototipo Elo adaptativo en modo sombra (R-608)

Núcleo puro `es.retolab.Elo` (sin BD ni aleatoriedad) con la formulación
fijada arriba: `E=1/(1+10^((D−R)/400))` y `R'=R+K(S−E)`, calculada con la
logística equivalente para no desbordar la exponencial. `expected` admite
solo entradas finitas: con diferencia extrema la esperanza matemática en
(0,1) no es representable y el resultado satura a 0 o 1 en double (nunca
fuera de [0,1]); eso está documentado y probado, no oculto. `update` solo
admite `S∈{0,1}` —un fallo de compilación nunca es un S=0 encubierto— y
`replay` devuelve la serie de ratings posteriores en orden, sin efectos
laterales.

**Parámetros `elo-v1` (hipótesis sin calibrar).** K=32, rating inicial
1200 y anclas por nivel revisado 1–5 de 800/1000/1200/1400/1600: el
espaciado uniforme de 200 puntos es la hipótesis inicial declarada y el
nivel 3 queda anclado en el rating inicial (primer acierto de nivel 3:
E=0.5, suma K/2=16). No hay datos poblacionales en un uso monousuario con
que calibrar K, anclas ni dificultades por reto; cambiarlos exige una
política nueva y versionada. El nivel sale de la clasificación
**revisada**; el volumen nunca ancla.

**Elegibilidad (distinta de BKT).** Solo la primera oportunidad
candidata por problema actualiza: `decision='INCLUDED'` con categoría
`AUTONOMOUS_SOLVED`/`ASSISTED_SOLVED` (S=1), en orden
`finished_at, session_id`. Esa primera candidata consume la oportunidad
del reto aunque no sea anclable: si no tiene ancla se cuenta como «sin
ancla» y las siguientes del mismo reto son «posteriores ignoradas» (no
una segunda ocasión sobre el mismo problema). `REVIEW` nunca actualiza —
mide retención (R-604/FSRS)— y todo `EXCLUDED` nunca actualiza (sin
negativos fiables en v1). Con los datos actuales solo habrá
actualizaciones con S=1; el núcleo sí acepta S=0 explícito.

**Anclas congeladas y caché retirada.** `elo_anchor` (V11) conserva una
asignación histórica de nivel y D por (problema, clave de huella,
política). Se fija mediante inserción inmutable en la transacción del
cierre elegible de práctica o al restaurar, bajo el bloqueo de
generación; nunca durante un GET. La tabla `elo_shadow_snapshot` de V11
queda por compatibilidad de esquema: era una caché derivada y ya no se
lee ni se publica; el borrado y la restauración la descartan. La clave
de huella se toma de la observación anclada
prefiriendo su `classification_version` congelada (hash del JSON
completo, nivel incluido: liga el nivel y no mezcla clasificaciones
personales distintas bajo una misma fuente); solo sin ella se usa su
`reviewed_source` y, en última instancia, su
`classification_source_version`. Sin fila
de ancla, el cierre usa la clasificación exacta que acaba de capturar,
si corresponde a la primera candidata. Para evidencias anteriores o
restauradas, el nivel se deriva de la clasificación revisada vigente
(`Catalog.reviewedLevel`, la semántica exacta de `Catalog`: personal
ligada a la huella actual o pedagogía semilla con `reviewed_source`
igual a la huella actual) solo si lo congelado liga ese nivel: si la
observación trae `classification_version` —en capturas reales REVIEWED
siempre la trae— se exige igualdad con la versión vigente, porque
`reviewed_source` y `classification_source_version` solo ligan la
huella del enunciado, no el nivel; el OR por huella de fuente queda
solo como fallback cuando la versión congelada falta. Sin esa
coincidencia la oportunidad es «sin ancla» y no se inventa ninguna
dificultad.

La distinción temporal es la que manda. Si el nivel revisado cambia
**después** de fijar el ancla —nueva revisión con otra huella, u otro
nivel bajo la misma fuente—, el replay histórico sigue usando el ancla
fijada para la huella congelada de cada observación: el historial no
se reescribe. Si cambia **antes** de materializar un ancla aún ausente
—por ejemplo, en una observación antigua—, la versión congelada
ya no coincide con la vigente: la oportunidad pasa a «sin ancla» en vez
de derivar el nivel nuevo equivocado (fallo cerrado, probado).

Los formatos de copia hasta v4 no incluyen esas tablas. Tras restaurar,
si la clasificación revisada no cambió desde que
se capturó la observación, las huellas permiten recuperar sus anclas
(comprobado en PostgreSQL 17: rating, conteos, anclas y entradas aplicadas
idénticos). Si cambió el nivel y la copia no conserva el ancla histórica,
la oportunidad queda «sin ancla»; la huella no permite deducir el nivel
anterior y se prescinde de esa aplicación. La portabilidad del ancla
histórica se sigue en [#59](https://github.com/ifonlob/Algora/issues/59).

**Lectura sombra.** `GET /api/v1/learning/elo/shadow` recalcula sobre una
foto PostgreSQL `REPEATABLE READ READ ONLY`, sin fijar anclas ni escribir
caché. Devuelve
`{mode:"shadow", calibrated:false, policyVersion:"elo-v1", params,
rating, counts, bandSupport, problems[], totalProblems, truncated,
computedAt}`. `counts` desglosa aplicadas, posteriores ignoradas,
repases ignoradas, sin ancla y excluidas sobre todo el historial. Los
problemas sin ancla quedan declarados como estimación insuficiente con
su conteo (`counts.withoutAnchor`), nunca con una dificultad inventada.
Por problema aplicado se exponen D anclada, nivel, E esperado en su
momento, S, si E caía en la banda hipótesis 0.60–0.80 (inclusive) y su
referencia de sesión/observación; `bandSupport` cuenta cuántas aplicadas
—de todo el historial, no solo de las listadas— caen en esa banda: es el
soporte de una hipótesis, no evidencia de corrección ni de dominio. El
listado se acota a 200 con `totalProblems`/`truncated` (el rating y los
conteos siempre cubren todo). No toca dashboard, progreso ni plan, y no
hay frontend en este incremento. Un rating con pocas aplicadas es un
número sin interpretar: sin datos de uso el experimento es no
concluyente y R-608 no queda HECHA (validar utilidad/activación es
R-610/R-611).

## Prototipo FSRS en sombra (R-605)

Sobre las valoraciones explícitas que R-604 ya almacena, `es.retolab.FsrsShadow`
prototipa FSRS-7 (política `fsrs-v1`, sin calibrar) en modo sombra, con el
patrón de los snapshots de BKT (R-602) y Elo (R-608). La «librería evaluada»
es la transcripción fijada en R-604 (`fsrs-rs` v7.0.0, BSD-3-Clause): no se
añaden bindings nativos ni otra implementación.

**Semántica exacta de replay.** Por problema se reconstruye el estado desde
las sesiones de repaso cerradas **con valoración explícita** (`review=true`,
`finished_at` y `review_rating` no nulos), en orden determinista
`finished_at ASC, id ASC` (desempate por UUID de sesión con el orden de
PostgreSQL: bytes sin signo —equivalente al textual hex—, no el orden con
signo de `UUID.compareTo`; es el mismo orden que aplica el `ORDER BY` de
`readState` en la base de datos, así que el replay puro y el leído coinciden
también a igual instante). El corte temporal es **estricto**: solo entra una
valoración con `finishedAt < computedAt`; una valoración exactamente en
`computedAt` queda fuera de estado, propuesta y conteos (la fila se conserva:
el corte no borra nada), con la misma semántica que `TemporalEvaluation`
(una evidencia solo se revela cuando `availableAt` es estrictamente anterior
a `predictAt`). En la evaluación temporal FSRS (`TemporalEvaluation.fsrs`)
el instante de evento de una valoración es también su cierre (`availableAt`,
como el `finishedAt` de esta sección), no su inicio (`predictAt`): el
intervalo entre valoraciones se mide entre los `availableAt` de cada
valoración y de la última revelada, y la predicción emitida en `predictAt`
usa la recuperabilidad con los días entre ese último `availableAt` y
`predictAt`. Esto corrige el reloj anterior por inicios, que anclaba el
estado en `predictAt` y acortaba o alargaba los intervalos cuando el
cierre se retrasaba respecto al inicio. Mapeo de grados: el
de la propia librería —`AGAIN=1, HARD=2, GOOD=3, EASY=4`—, fijado en
`Learning.ReviewRating.fsrsRating`. Primera valoración → `initState`;
siguientes → `nextState` con los días transcurridos entre cierres valorados:
diferencia en **días calendario UTC** entre fechas de cierre, entera con
mínimo 0. Dos repasos valorados el mismo día UTC transcurren 0 días (el
segundo se aplica con retención a t=0); esta es la granularidad de
`study.review_at` (una fecha) y la de `ReviewSimulation`. No se deriva ningún
grado de tiempo, muestras ni resultados, y una sesión cerrada sin valoración
no cuenta ni altera el intervalo entre cierres valorados. La propuesta es la
fecha UTC del último cierre valorado más `max(1, round(intervalo a retención
objetivo))` días —el redondeo ya usado por el simulador—, con retención
objetivo **0.90 provisional** versionada en la política. El reloj es
controlado: `computedAt` entra siempre por parámetro (en el replay puro y en
el servicio; ningún `now()` escondido en el núcleo) y el endpoint declara el
corte como la fecha actual del servidor en su respuesta. La propuesta se
ancla en el último cierre valorado, nunca en `computedAt`.

**Fallback honesto y comparación.** Sin ninguna valoración el estado es
`SIN_VALORACIONES`: no hay propuesta, intervalo ni fecha inventada (visible
al consultar un problema existente sin valoraciones; el listado sin
parámetro solo incluye problemas calculables). El universo del listado se
filtra por el corte estricto (`finished_at < computedAt`) **antes** de contar
y limitar a 200: un reto valorado solo tras el corte —o exactamente en él—
no aparece, no cuenta en `totalProblems` y no consume plaza, aunque su
consulta individual siga siendo `SIN_VALORACIONES`. El listado lee todas las
valoraciones disponibles en una sola consulta (agrupadas en memoria, con el
replay por problema y su orden `finished_at`/UUID sin signo) y los
`review_at` vigentes en otra única consulta. Con valoraciones disponibles, la lectura
devuelve siempre la propuesta junto al `study.review_at` vigente y el
`deltaDays` entre ambas (nulo si falta alguna de las dos), sin escribir
ninguna: es solo lectura sombra y jamás toca la programación vigente.

**Pool REVIEW del híbrido.** La foto híbrida (`Learning.hybridSnapshot`)
incorpora además al pool `REVIEW` del ranking —no a la sugerencia
convencional `recomendaciones-v2`, que sigue siendo la primera fecha vigente
vencida para comparar— los elegibles **sin** `study.review_at` cuya propuesta
FSRS (replay con el `computedAt` de la foto) esté vencida o sea hoy, ordenados
mezclados con los convencionales por fecha efectiva y problema (`baseOrder`
refleja ese orden fusionado). Sin duplicar un reto ya convencional; una fecha
vigente futura nunca se sustituye por FSRS (manda la vigente y el reto ni se
evalúa por FSRS); sin valoración no hay entrada. Esto no escribe
`study.review_at`: el `HybridSource` conserva la fecha vigente (nula en los
incorporados por FSRS) y el factor `repaso` sigue derivando su fecha efectiva
de la misma propuesta en `HybridShadow`. La foto calcula una sola vez el
mapa problema→`ProblemShadow` de los elegibles sin fecha vigente y lo expone
en `HybridSnapshot`; tanto el pool `REVIEW` como `HybridShadow` lo consumen
sin releer FSRS por candidato (mismo ranking resultante).

**Guarda anti-NaN.** Señalada en la revisión de R-604: la curva de olvido de
`Fsrs7` solo acota la estabilidad por abajo, y con una estabilidad finita
enorme `weight2` puede desbordar a Infinity y producir NaN. En el uso desde
servicio, antes de serializar o proponer se exige un estado usable —
componentes finitos, estabilidades en [0.0001, 36500] y dificultad en
[1, 10], las cotas internas del núcleo— y un intervalo finito en
[0, 36500]; si no se cumple, el problema queda `ESTADO_NO_FINITO`, sin
propuesta ni snapshot. Es una desviación deliberada respecto al ascendente:
se rechaza en vez de recortar en silencio, porque recortar fabricaría una
propuesta desde un estado inventado. La tabla V13 refuerza la guarda con
`CHECK` de rango y finitud en PostgreSQL.

**Persistencia derivada.** La migración aditiva V13 crea
`fsrs_shadow_snapshot` por (problema, política): estabilidades y dificultad
serializadas, conteo de valoraciones, última valoración (instante, sesión y
grado), retención objetivo, parámetros usados (los 34 efectivos) y
`computedAt` —sin default de pared—. Es una proyección reconstruible fuera
de la copia v3 (como los snapshots BKT/Elo): `Backup` la descarta al borrar
y al restaurar. El GET calcula exclusivamente desde `practice_session`
y la fecha de repaso vigente, en una foto de solo lectura y sin consultar
ni alterar la caché. Solo la materialización interna explícita puede
actualizarla o borrar una fila previa sin valoraciones.

**Qué se prototipa y qué sigue diferido.** Prototipo en sombra completo:
replay con oráculo independiente paso a paso (segunda transcripción de las
fórmulas en el test, validada contra los vectores de `Fsrs7Test`, sin llamar
al SUT para el esperado), reloj fijo inyectado, fallback, guarda de finitud,
snapshot V13 reconstruible tras exportar/restaurar v3 y endpoint de solo
lectura `GET /api/v1/learning/fsrs/shadow` (`mode:"shadow"`,
`calibrated:false`, lista acotada a 200). Diferido y declarado: la **paridad
binaria f32 contra el binario ascendente sigue pendiente** —en este entorno
no hay `cargo` ni `rustc` para ejecutar `fsrs-rs` v7.0.0, igual que en
R-604—; tampoco hay activación en el plan ni en `study.review_at`, ni
endpoint de escritura, ni UI (la valoración ya se captura por API desde
R-604). La decisión de incorporación, rechazo o continuidad es R-607; con los
datos monousuario actuales el experimento es no concluyente.

## Unidad y valoración del repaso (R-604)

**Unidad de repaso: el problema, no el concepto.** Lo que se vuelve a
presentar y se valora es el planteamiento de un reto concreto —su idea
central, estructura e invariante—, porque es eso lo que el repaso de R-508
vuelve a pedir con el código oculto al inicio. La transferencia a un
concepto no se declara en el repaso: se observa en otro reto distinto
(aplicación autónoma y consolidación de `pedagogia-v1`, F-014/F-015, siguen
siendo las únicas fuentes de esos indicadores). Un concepto con varios
retos repasados tiene, por tanto, varias unidades de repaso independientes;
ningún grado agregado por concepto se deriva de ellas en este incremento.

**Valoración explícita al cerrar el repaso.** Al cerrar una sesión de
repaso el usuario puede declarar, mirando atrás a cómo recuperó el
planteamiento al abordarlo (antes de consultar la solución anterior, si la
consultó para reconstruirlo), una de cuatro calificaciones. Cada grado
afirma algo sobre el recuerdo y la aplicación de ESTE planteamiento, y
nada sobre tiempo empleado, muestras superadas, compilaciones ni veredicto
oficial:

| Grado | Qué afirma (recuerdo/aplicación de este problema) | Qué NO afirma |
|---|---|---|
| `AGAIN` | No recuperé el planteamiento por mí mismo: la idea central hubo que reconstruirla de cero o consultando la solución anterior. | No afirma que el código final no funcione ni compile, ni que «no sepa el concepto». |
| `HARD` | Recuperé la idea central, pero con huecos o un esfuerzo alto: dudé o tropecé en pasos clave; la recuperación es frágil. | No afirma dominio parcial certificado: es recuerdo esforzado de este reto. |
| `GOOD` | Recuperé el planteamiento completo y lo apliqué con esfuerzo ordinario, con tropiezos menores que no cambian la idea. Es el repaso «normal conseguido». | No afirma rapidez ni resultado de muestras: puede haber costado tiempo y aun así ser `GOOD`. |
| `EASY` | Recuperación inmediata y fluida, con confianza para explicar/aplicar ya el planteamiento sin tropiezo relevante. | No afirma transferencia a variantes ni dominio del concepto. |

Reglas de captura, cerradas en esta decisión:

- La valoración es **opcional**: `null` cierra el repaso igual (la UI puede
  no pedirla y el cierre nunca se bloquea por no darla). Jamás se deriva de
  duración, muestras, resultados ni consultas al tutor (§7.4/§13.1: el
  tiempo y las muestras no son la calificación).
- Solo existe en sesiones de repaso cerradas con código y lenguaje (el
  código en blanco sigue siendo 400 de R-508, sin valoración guardada). En
  una sesión no-repaso, una valoración presente se **rechaza con 400** y la
  sesión queda abierta —semántica elegida frente a ignorarla en silencio:
  declarar un grado de repaso fuera de un repaso es un error del contrato,
  no un dato descartable—.
- Una valoración mal formada se rechaza siempre con 400 antes de cualquier
  efecto. Un cierre duplicado con valoración bien formada es el no-op
  idempotente de R-508: devuelve la sesión guardada y no cambia el grado.
- Es un **hecho de la sesión**, no evidencia de dominio: la observación
  R-601 del mismo cierre sigue siendo `REVIEW`/`INSUFFICIENT_EVIDENCE` sin
  rating, y ni `pedagogia-v1` ni BKT/Elo la consumen. Quien la lea en el
  futuro (R-605) debe tratarla como autodeclaración de memoria por reto, con
  su fecha de cierre UTC en la sesión.
- Persistencia aditiva: migración `V12` añade `practice_session.review_rating`
  nullable con `CHECK IN ('AGAIN','HARD','GOOD','EASY')`; las filas previas
  quedan `null` sin backfill. La copia v3 ya transportaba `practice_session`
  con `to_jsonb(row)`, así que el campo viaja solo; las copias v1/v2 siguen
  restaurando con `null` (probado en PostgreSQL 17).

**Evaluación frente a intervalos configurables (modo sombra puro).**
`ReviewSimulation` (política `revision-simulacion-v1`, sin BD, sin reloj de
pared, sin endpoint) compara, para perfiles sintéticos con semilla fija,
la política vigente —intervalos de preferencias del usuario, p. ej.
[2, 7, 21] con el último repetido e ignorando la calificación— frente al
núcleo FSRS-7 puro (`Fsrs7`, transcripción en `double` de `fsrs-rs` v7.0.0
`model_v7.rs`/`inference_v7.rs`/`parameter_clipper_v7.rs`, BSD-3-Clause, 34
parámetros versionados por defecto, objetivo de retención provisional
0.90). El modelo de memoria sintético es `memoria-sintetica-v1`, hipótesis
versionada y sin calibrar, declarada en el código: estabilidad inicial
uniforme en [7, 21) días por ítem (flujo propio `semilla + índice`),
retención verdadera `exp(−t/estabilidad)`, sorteo del recuerdo con esa
probabilidad (sin recuerdo `AGAIN`; con recuerdo y retención < 0.55
`HARD`; si no, `EASY` con p=0.25 y `GOOD` en caso contrario) y factores de
actualización ×0.5 (suelo 2) / ×1.8 / ×3.0 / ×4.5 (techo 365). Bajo esa
hipótesis —y solo bajo ella— para 40 ítems, horizonte 180 días, intervalos
[2, 7, 21] y semilla 42: fijos 400 repasos (2.22/día), retención media en el
repaso 0.746 y al horizonte 0.799, `AGAIN` 27.0 %; FSRS-7 305 repasos
(1.69/día), retención en el repaso 0.878 y al horizonte 0.839, `AGAIN`
12.1 %. Con 200 ítems (semilla 42): fijos 2000 repasos (11.11/día, 0.802 /
0.864, 19.7 % `AGAIN`); FSRS-7 1507 (8.37/día, 0.872 / 0.852, 12.5 %). En
las semillas 1 y 7 la retención al horizonte de FSRS-7 fue ligeramente
menor que la de fijos pese a menor carga: el resultado es condicional al
modelo inventado, no evidencia sobre estudiantes, y no autoriza a tocar
`study.review_at` ni el plan. La paridad binaria `f32` con la referencia
Rust (vectores ascendentes `test_fsrs7_retrievability_does_not_depend_on_w20`
y `test_s90_fsrs7_hits_90_retrievability`, citados en `Fsrs7Test`; sin
`cargo`/`rustc` en este entorno para ejecutar el binario ascendente) y
cualquier activación quedan para R-605. La UI aún no pide la valoración:
capturarla en pantalla es un incremento visual posterior (R-611), fuera de
esta decisión.

## Recomendador híbrido en sombra (R-609)

Comparativa en sombra (`hibrido-v1`) de la fórmula ponderada experimental
de ROADMAP §8.2 contra las reglas vigentes `recomendaciones-v2` (R-507),
con cada candidato explicado por sus factores. No sustituye a v2: no
cambia el dashboard, no persiste rankings (sin migración) y no escribe
`study`. El contrato HTTP está en
[arquitectura](arquitectura.md#recomendador-híbrido-en-sombra-hibrido-v1-r-609);
aquí quedan la semántica de los factores y las decisiones de ranking.

**Núcleo puro y renormalización.** `Hybrid` (sin BD) recibe candidatos ya
elegibles —el mismo universo y los mismos pools por familia de v2— con
factores ya calculados, y ordena dentro de cada categoría. Pesos de §8.2
como hipótesis versionada sin calibrar: necesidad 0.35, adecuación 0.25,
repaso 0.20, novedad 0.10, objetivo 0.10 (suman 1). El score renormaliza
solo sobre los presentes: `score = Σ(w·f)/Σ(w)`; el payload expone el
denominador (`availableWeight`). Factor ausente (`value: null`,
`present: false`) no entra ni en numerador ni en denominador; un cero
observado sí entra con su peso. Sin ningún factor presente no se inventa
score: ruta base con `score: null`, `availableWeight: 0` y
`personalizacion: "AUSENTE"`, ordenada por el orden de v2 dentro de la
familia (`baseOrder`, que es el desempate estable declarado) y por id.
REVIEW se lista antes que REINFORCE/NEXT, como en v2; las categorías nunca
se mezclan (`rankFamily` las separa y rechaza mezclas). Dentro de la
familia manda el score descendente (los sin score, al final en orden base)
y después se difieren los retos cuyo concepto primario ya apareció:
no hay dos retos del mismo concepto seguidos si existe alternativa. Las
posiciones empatadas se resuelven por `baseOrder` e id, de forma
determinista e independiente del orden de entrada. No hay replay
contrafactual posible: el historial libre no registra selección aleatoria
(véase la referencia a Li y cols. arriba), así que la comparación es
mecánica sobre la misma foto, no una estimación de impacto.

| Factor | Semántica exacta (valor presente) | AUSENTE cuando | Única fuente que lo alimenta |
|---|---|---|---|
| `necesidad` | `1 − maestría BKT` (`bkt-v1`) del concepto primario | El concepto no tiene observaciones elegibles BKT (conteo 0; nunca la maestría inicial maquillada) | `BktShadow` (concepto primario `concepts[0]`) |
| `adecuacion` | Cercanía de la esperanza Elo (`elo-v1`, rating global) a la banda hipótesis 0.60–0.80: 1 dentro (inclusive), 0 en 0 y 1, lineal entre medias | Sin ancla: no hay nivel revisado vigente 1–5 del que derivar la D (una provisional nunca ancla) | `EloShadow` (rating) + `Catalog.reviewedLevel` (D por nivel) |
| `repaso` | Urgencia de una sola fecha: 1 si vencida o de hoy; `1 − días/90` en el futuro, suelo 0 a 90 días | Sin fecha vigente `study.review_at` y sin propuesta FSRS con propuesta | `study.review_at`; solo en su ausencia, `FsrsShadow` |
| `novedad` | Sin trabajo reciente: 1 sin ejecuciones en la ventana de 60 días de R-507; 0 si la última es de hoy; `díasDesdeLaÚltima/60` entre medias | En el servicio no se da (la actividad de 60 días siempre es observable por reto); en el núcleo, si el llamante no lo aporta | Actividad de 60 días de `Learning` (`Activity.runs`) |
| `objetivo` | 1 si el primario está entre los conceptos objetivo de preferencias; 0 si no | En el servicio no se da (las preferencias existen, posiblemente vacías: 0 es cero observado); en el núcleo, si no se aporta | Preferencias del workspace |

**Sin doble cómputo.** Cada factor usa una sola fuente por candidato y
ningún dato crudo alimenta dos factores: la maestría BKT solo entra en
`necesidad` (no como novedad ni como necesidad negativa en otro factor),
la actividad solo en `novedad`, las preferencias solo en `objetivo`, y el
`repaso` usa una única fecha (la vigente manda; la propuesta FSRS solo
rellena su ausencia, sin sumar dos señales de la misma urgencia). La
matización honesta: BKT y Elo derivan del mismo historial de resueltos,
pero miden constructos distintos (maestría por concepto frente a
esperanza global contra la D de este reto); si una futura evaluación
(R-610) encuentra que eso duplica evidencia en la práctica, la corrección
es de pesos o de diseño, no de este contrato.

**Factor de grafo diferido.** La preparación de prerrequisitos
(`grafo_prerrequisitos`, R-506) queda fuera de `hibrido-v1` en este
incremento por decisión de alcance, aunque el grafo ya está en esta base
(merge #31 vía `develop`): no se le asigna peso ni se renormaliza contra
un factor fantasma; el hueco se declara en el payload (`deferredFactors`).
Incorporar el factor exige una política nueva versionada, no un peso
colado en `hibrido-v1`.

**Estado honesto.** Con los datos actuales (monousuario, pocos retos
clasificados y escasas observaciones elegibles) la mayoría de candidatos
carece de necesidad/repaso y la comparación es mecánica y no
concluyente: el endpoint existe para que R-610 evalúe perfiles sintéticos
y R-607 decida, no para afirmar que el híbrido mejora a v2.

## Evaluación y activación

Ejecutar inicialmente en modo sombra, sin escribir en los indicadores de
aplicación autónoma, consolidación observada ni en las fechas actuales.
Guardar versión, parámetros y momento de corte; reconstruir por orden
cronológico desde datos sintéticos o evidencias elegibles. Las pruebas
generadas deben comprobar rangos, repetición, extremos y estabilidad, con
semilla fija; el simulador utiliza una base separada del cuaderno.

Medir Brier y log loss de predicciones emitidas antes de observar su
resultado; comparar contra tasas históricas estimadas solo en el tramo
anterior. Agrupar calibración solo si hay soporte y publicar recuentos.
Medir retención y carga de repaso frente al plan existente; para ranking,
diversidad, cobertura y aceptación. La mejora pedagógica requiere observar
recuperación o transferencia posterior; si no hay datos, el experimento es
no concluyente. La presentación sigue el [contrato visual](../DESIGN.md#17-progreso-y-aprendizaje):
estimaciones separadas del progreso observado, opción de desactivación,
alternativa textual para el grafo y respeto del modo sin pistas.

## Captura persistente para evaluación (R-610, `decisiones-adaptativas-v1`)

Consultar `GET /learning/hybrid/shadow` no registra ninguna impresión. Solo la acción explícita «Guardar comparativa» (PUT con el identificador elegido por el cliente) persiste el informe sombra completo —candidatos conservados por familia (hasta 200/familia), factores, puntuaciones, abstenciones por factor ausente y la elección v2— junto a las versiones de híbrido, baseline, BKT, Elo, FSRS, taxonomía y captura (`adaptive_decision`, V14). La foto se calcula en una única transacción REPEATABLE READ y `decided_at` es el instante de esa foto.

Elegir practicar desde la comparativa guardada crea la sesión normal y la vincula (`adaptive_choice`, una por decisión); los reintentos devuelven la misma sesión abierta o un conflicto si ya se cerró con otra elección. Un trigger valida en BD que la sesión corresponde a una opción ofrecida (familia, reto, no-repaso/repaso y hora) también en restauración. Ambas tablas son inmutables por trigger y viajan en la copia v4; v1–v3 siguen aceptándose y una copia sin capturas se exporta como v3. Borrar/restaurar respeta las referencias o las elimina junto a las sesiones.

El seguimiento distingue: sin elección o sesión abierta = `PENDING`; sesión cerrada sin testigo elegible ni valoración = `UNKNOWN` (nunca negativo); observación elegible resuelta = `POSITIVE` con su `observationId`; valoración `AGAIN` = `NEGATIVE` exclusivamente como recuerdo declarado (`DECLARED_RECALL`), sin crear observación de resolución. La evaluación (`GET /learning/experiment/evaluation`) solo empareja decisiones cuyo seguimiento es anterior al corte y declara `INSUFFICIENT` sin al menos 30 pares informativos (exactamente un top coincide con lo practicado); elegir un candidato que no es top de ninguna política no discrimina. En arranque en frío los candidatos NEXT son una cohorte separada (`hibrido-v2:cold-start`) sin baseline v2 emparejada. Todo sigue en sombra: `recomendaciones-v2` no cambia.

## Activación experimental como recomendador principal (R-611)

Con autorización expresa del propietario (2026-12-12), `hibrido-v2` es el recomendador principal **por defecto** (`Preferences.recommender`, defecto `hibrido-v2` también para preferencias antiguas sin el campo) y `recomendaciones-v2` queda como referencia comparativa y fallback. No es una validación científica: los parámetros siguen sin calibrar y la eficacia no está demostrada (deciden R-607/R-610 con datos reales).

`GET /learning/experiment/dashboard/main` es la foto del dashboard (Inicio, Plan y Progreso) con las sugerencias ya compuestas por el motor activo: por familia toma el primer candidato del ranking híbrido (con sus factores presentes convertidos en códigos y una frase derivada solo de ellos), y si una familia no tiene candidato híbrido conserva la sugerencia v2 marcándola en `fallbackFamilies`; si el híbrido falla por completo devuelve v2 con `fallbackFamilies=["ALL"]` (el motivo queda en el log del servidor; el JSON público no expone el nombre de la excepción). En arranque en frío el híbrido no inventa dominio/Elo/recuerdo: sus factores están ausentes y las sugerencias NEXT son la cohorte de exploración separada, con la frase honesta correspondiente. Las explicaciones siguen dos reglas de honestidad: «toca repasar este ejercicio» solo sale con factor `repaso == 1.0` (fecha vencida o de hoy; una fecha futura, con urgencia <1, no se anuncia como vencida), y «Exploración inicial…» solo en arranque en frío real de la familia (`coldStart`); fuera de él y sin ninguna frase sobre umbral se usa un texto neutro —ordena por la clasificación del catálogo y las señales disponibles, sin destacar ninguna— que no afirma ausencia de evidencia ni falta de personalización, tampoco con factores presentes pero bajos. FSRS influye en el factor de repaso híbrido: cuando no hay fecha vigente usa su propuesta como fecha efectiva (la vigente siempre manda), **sin modificar** `study.review_at`; el calendario convencional sigue siendo la fuente de `due` y se conserva como respaldo. La cola convencional de vencidos (`due`) ya no lleva `LIMIT 40` previo al filtro de elegibilidad (muestra, nivel, no aparcado): 40 retos aparcados vencidos no pueden expulsar al siguiente activo vencido de la lista ni de la sugerencia `REVIEW`.

Si las familias convencionales todavía no aportan candidatos tras las primeras ejecuciones, NEXT mantiene la exploración con retos elegibles de nivel 1 sin actividad reciente. Fuera del arranque en frío usa los factores que realmente estén disponibles. El informe híbrido que consumen la comparación y el dashboard se calcula en una transacción `REPEATABLE READ`. Si una proyección concurrente invalida esa transacción (`SQLSTATE 40001`), se repite con una foto nueva, hasta un total de tres intentos. El reintento solo abarca el informe; la captura de la decisión es posterior.

**Oferta mostrada frente a comparativa bruta (fase 2).** Hay dos rutas de captura
distintas y no deben mezclarse. (a) El dashboard principal (`dashboard/main`)
persiste la **oferta mostrada**: `AdaptiveDecisionApi.compose` deduplica entre
familias —un reto ya mostrado como top híbrido de REVIEW no puede ser el top
mostrado de REINFORCE— y guarda, vía `captureReport`, un informe cuyas familias
llevan el ranking híbrido ya filtrado empezando por el mostrado; `v2Suggestion`,
`coldStart`, `totalCandidates` y `truncated` quedan intactos. El `decisionId`
se deriva de ESE informe mostrado. (b) La comparativa explícita
`PUT /decisions/{id}` sigue guardando el ranking híbrido bruto, sin filtrar,
porque su objeto es comparar políticas, no reflejar lo enseñado. El origen
queda persistido en `model_versions.capture`: la ruta del dashboard guarda
`decisiones-adaptativas-v1:shown` y la explícita `PUT` guarda
`decisiones-adaptativas-v1:explicit` (las filas legadas sin sufijo u otro valor
se tratan como explícitas). La evaluación lee lo guardado y deriva la cohorte
de cada decisión como `policyVersion + (coldStart ? ":cold-start" : "") +
(shown ? ":shown" : "") + ":obs=" + (model_versions.observations || "sin-registrar")`:
la oferta mostrada y la comparativa explícita nunca
se agrupan, ni siquiera en la misma ventana y familia, porque sus tops no son
comparables, y dos decisiones idénticas salvo la versión de observaciones
guardada tampoco se agrupan (sin valor persistido se declara `sin-registrar`,
nunca la versión vigente). Usa además la baseline real de `model_versions.baseline` y agrupa
por (política de cohorte, baseline, familia) con `Result.baselinePolicy` salido
del grupo; cada `Result` lleva el campo constante `measure` =
«coincidencia con la elección registrada», que declara que la evaluación
mide coincidencia con la elección observada, no eficacia pedagógica. La captura sintética de
`RankingEvaluation.capture()` conserva su separación cold-start y su baseline
por defecto `recomendaciones-v2` vía el constructor secundario compatible.

Cada foto principal capturable registra una decisión inmutable idempotente. Su identificador incorpora política, tops, puntuaciones, concepto primario, factores presentes, resumen de evidencias y contadores de sesiones cerradas y elecciones (`adaptive_choice`) en la misma foto. Recargar sin cambios devuelve el mismo identificador. Elegir consume la oferta aunque la sesión siga abierta; reintentar la elección original conserva el vínculo. Reanudar no atribuye la sesión a una oferta posterior. Inicio/Plan usan `HYBRID` o `BASELINE` según la política mostrada. Cambiar de motor no borra capturas.

Para deduplicar solapamientos, BKT (incluida evaluación), Elo, grafo y extracción temporal restan las pausas `[pausa,reanudación)` del intervalo original. El inicio de predicción y la disponibilidad al cierre no se desplazan. Un testigo repetido sigue contando una sola vez.

## Proyecciones canónicas, deduplicación y evaluación temporal (fase 4, #58)

**Conceptos canónicos en proyección.** `Taxonomy.resolveReference` resuelve
una referencia por id, por nombre exacto o por nombre normalizado (trim,
minúsculas, sin diacríticos) y `canonicalName` devuelve el nombre canónico o,
si no resuelve, el texto original. Lo usan `BktShadow` (agrupa «bucles» con
«Bucles»; «Bucles simples» no mapea y conserva su propia serie exacta),
`PrerequisiteGraph.resolve`/`deduplicatedCounts` (la readiness de un reto cuyo
prerrequisito es Bucles cuenta la observación «bucles», con conteos elegible y
atribuible deduplicados como la sombra) y `HybridShadow`
(preparación vía grafo y necesidad vía BKT sobre el concepto canónico). Las
observaciones conservan su texto congelado: solo cambia la agrupación de la
proyección; ningún hecho histórico se reescribe. Desde la corrección H
(fase 4 G/H) también lo usan `BktEvaluation` (enumera y agrupa por nombre
canónico, deduplica sobre TODAS las filas —mismo universo que `BktShadow` y
la extracción temporal— y solo después filtra las elegibles por concepto
canónico, devuelve el nombre canónico y canonicaliza la petición explícita;
un testigo/sesión consumido por una primera fila no elegible no cuenta la
siguiente elegible en ninguna de las tres proyecciones) y el matching de objetivo/diversidad
del híbrido vía `Taxonomy.conceptIdentity` (canónico si resuelve; si no, el
texto normalizado como identidad propia), compartida por `HybridShadow`
(objetivo), `Hybrid.rankFamily` y `RankingEvaluation` (diversidad).

**Deduplicación de evidencias en proyección** (`BktShadow.deduplicatedKeep`,
compartida por BKT, Elo y la extracción temporal). En el orden
`(finished_at, session_id)`: (a) un mismo testigo (`attemptId` del JSON de
evidencia) cuenta una sola vez; (b) las sesiones del mismo reto con
intervalos solapados o que se tocan forman un grupo representado solo por su
primera observación; si el representante no es elegible, el grupo no aporta
en absoluto (un UNKNOWN nunca se convierte en acierto ni en fallo). En Elo la
primera candidata por problema se decide tras deduplicar, y las filas
eliminadas solo por dedup conservan su cubeta en `counts` (candidatas →
`posteriorIgnored`; repaso → `reviewIgnored`; excluidas → `excluded`).

**Procedencia en captura.** `Learning.captureObservation` leía la
clasificación y el `reviewed_source`/`stale` en dos sentencias; ahora una
única consulta devuelve la fila cruda (pedagogía, fuentes, estimación y
clasificación personal) y la foto —clasificación evidenciable, `stale` y
`reviewed_source` del mismo corte— se deriva en Java replicando la semántica
de `Catalog` y de las tres condiciones de `needsReview`, sin cambiar la
semántica de captura ni tocar `Catalog`.

**Evaluación temporal real.** `TemporalTrials` extrae desde
`learning_observation` (observaciones canónicas ya deduplicadas) y desde
`practice_session` (repasos valorados) hacia `TemporalEvaluation` sin fuga:
`predictAt = started_at`, `availableAt = finished_at`, y solo entra lo
disponible estrictamente antes de predecir. Cada extracción BKT/Elo se hace
en una única foto repetible de solo lectura (`Db.readSnapshot`):
observaciones y anclas del mismo corte. Elo usa dificultad solo si existe
ancla `elo_anchor` por (problema, `start_classification_version`); sin
ella, `difficulty=null` (abstención, sin nivel vigente inventado). FSRS toma
solo sesiones de repaso valoradas y la etiqueta es recuerdo declarado
(`rating != AGAIN`). Con datos insuficientes o monoclasse el informe es
`INSUFFICIENT` con métricas nulas, vía el soporte existente de
`BktEvaluator`. Endpoint de solo lectura:
`GET /api/v1/learning/temporal/{bkt|elo|fsrs}?from=&until=` con la validación
de ventana de `/evaluation` (`from < until`, `until` no futuro, 400 estable).
No recalibra parámetros ni escribe snapshots.

**Foto inicial de sesión (corrección G, migración V16).** Al abrir una sesión,
`Learning.startSession` congela en `practice_session.start_level`,
`start_concept` y `start_classification_version` la clasificación REVISADA
vigente en ese instante (nivel, concepto primario y la misma huella que usa
`Catalog.reviewedLevel`); sin revisión utilizable va todo a NULL, nunca una
estimación provisional, y un primario revisado ausente o degenerado (vacío o
>150) anula la tripleta completa, nunca una foto parcial. La foto se lee con
una única sentencia dentro de la transacción de escritura (READ COMMITTED:
coherente en su instante, sin bloquear la fila de clasificación; una
reclasificación concurrente que commitee entre el SELECT y el INSERT la verá
la sesión siguiente, nunca esta a posteriori). `captureObservation` copia esa foto a
`learning_observation.start_*` sin tocar la clasificación de cierre
(`oportunidades-v2` y `pedagogia-v1` intactos). La evaluación temporal
atribuye el ensayo a `start_concept` y busca el ancla Elo por
`start_classification_version`: una reclasificación durante la sesión no
reescribe predicciones históricas (añadir ensayos posteriores tampoco altera
las de una ventana anterior). Una fila legada con `start_*` NULL se abstiene
(BKT: se excluye del ensayo; Elo: `difficulty=null`) aunque exista ancla por
la versión del cierre. Las sombras en vivo (`BktShadow`/`EloShadow` a
«ahora») conservan su semántica. La copia v5 lleva las filas completas con
`start_*`; la validación de restauración comprueba rango/longitudes si están
presentes **y** que los tres `start_*` de cada observación coincidan con los
de su sesión en la copia (ausente = NULL; copias pre-V16: NULL=NULL, sin
rechazo). Coma del grafo (P3b): su deduplicación es la misma proyección
ciega al concepto que la sombra (por reto y testigo), así que un testigo
compartido entre dos conceptos del mismo reto lo consume la primera fila y
el segundo puede perder su único elegible/atribuible y bajar de estado; en
el resto de casos solo corrige duplicados del mismo concepto. Semántica
fijada por test cruzado grafo/sombra.

## Actividad por reto, familias no vacías y AC en captura (fase 6, #60, 2026-12-15)

**Actividad reciente por reto.** La actividad de 60 días
(`Learning.activityEvidence`) ya no usa un `LIMIT 300` global: toma las
3 últimas ejecuciones **de cada problema** (`ROW_NUMBER() OVER (PARTITION BY
problem_id ORDER BY finished_at DESC, id DESC) <= 3`). Un reto practicado
hace 10 días conserva su actividad aunque en otros retos haya habido más de
300 ejecuciones posteriores: no aparece como «sin trabajo reciente» (NEXT) ni
con novedad 1 por un recorte global ajeno.

**Familias híbridas no vacías sin heredar exclusiones de v2.** En
`hybridSnapshot`, fuera del arranque en frío, si el pool `NEXT` de v2 queda
vacío se rellena como exploración con elegibles sin actividad reciente
(orden nivel, id); si el pool `REINFORCE` queda vacío se rellena con
elegibles sin aplicación autónoma vigente y con actividad reciente (orden:
actividad más reciente, nivel, id). `REVIEW` vacío se respeta: no se
inventan vencimientos. Los rellenos excluyen retos ya presentes en otra
familia (la composición mostrada deduplica entre familias) y no alteran la
referencia `recomendaciones-v2`, que se sigue publicando tal cual.

**Política AC `oportunidades-v2` en captura (desde 2026-12-15).** Las
capturas nuevas usan `policy_version='oportunidades-v2'`; las filas ya
capturadas conservan su `oportunidades-v1`. El testigo elegible es (a) la
ejecución local `MATCH` de la política anterior **o** (b) un resultado
oficial declarado `AC` (`official_result verdict='AC'`) sobre la revisión
**exacta** de la sesión (`revision_id`), con `submitted_on` hasta la fecha
de cierre. Si hay ambos, hay **una sola** oportunidad: la evidencia registra
el testigo local (`executionId`, `attemptId`, `testId`, `outcome`) más
`officialId`. Si solo hay AC, la evidencia lleva `officialId` y
`outcome='AC'`, sin `attemptId` inventado; la deduplicación de fase 4
(`BktShadow.attemptIdOf`, compartida por BKT/Elo/temporal) lo trata como
testigo propio estable `official:{id}`. Otros veredictos oficiales (WA, CE,
…) no crean testigo ni cuentan como fallo conceptual: no existen negativos
inventados. La autonomía sigue siendo exclusivamente la **declarada** al
cerrar: un AC nunca convierte una sesión asistida en autónoma. La cascada
`SESSION_W` de `pedagogia-v1` (`evidenceSessions`) **no cambia** en esta
fase: el AC solo afecta a las oportunidades capturadas y, a través de
ellas, a las proyecciones BKT/Elo. La evidencia con `officialId` viaja en
el JSON existente `learning_observation.evidence` de la copia v5 sin
cambiar el formato (verificado por roundtrip en `RestorationTest` y en la
captura). Sin recalibración de parámetros.

## Corrección A/B de captura en el cierre normal (fase 1, 2026-12-15)

La vía anterior (a) era inalcanzable en el cierre normal: cerrar crea una
revisión nueva, así que un AC declarado antes sobre la revisión enviada
nunca coincidía por UUID con la revisión de la sesión. El contrato
`oportunidades-v2` vigente (sin cambiar el nombre de la política ni
`pedagogia-v1`) es:

- **Identidad explícita del envío.** `Practice.Declare` admite los campos
  opcionales `clientOperationId`, `sessionId` y `correctsId` (aditivos;
  el JSON antiguo y el constructor de cuatro argumentos siguen válidos).
  V15 añade a `official_result`: `declared_at` (instante de registro fijado
  por el servidor al insertar; en filas anteriores queda `NULL` =
  desconocido, no se reconstruye desde `submitted_on`), `client_operation_id`,
  `session_id` (FK a `practice_session`) y `corrects_id` (FK a
  `official_result`, trazabilidad de correcciones), índice único parcial en
  `(problem_id, client_operation_id)` e índices parciales de apoyo a la
  captura por revisión y por sesión para veredicto `AC`.
- **Idempotencia de la declaración (V19).** Con `clientOperationId`, el mismo
  `(problem_id, client_operation_id)` se arbitra de forma atómica con
  `INSERT ... ON CONFLICT (problem_id, client_operation_id) WHERE client_operation_id IS NOT NULL DO NOTHING RETURNING`
  y relectura separada bajo `READ COMMITTED`. La igualdad completa incluye
  los seis campos base (`revisionId`, veredicto, fecha, referencia, `sessionId`,
  `correctsId`) y la huella canónica durable `close_fingerprint_v1` (SHA-256
  vinculado a `algora-official-close-v1`, `problem_id`, `client_operation_id`
  y los valores canónicos de `reflection`, `autonomous` y `scheduleReview`,
  donde `null` equivale a `""`/`false`/`false`). La huella se persiste en
  `official_result.close_fingerprint_v1` (nullable, con `CHECK` de 64 hex y
  `client_operation_id IS NOT NULL`), sin exponerla en el DTO `Official`, sin
  persistir la reflexión en la fila oficial y manteniendo `official_result.id`
  aleatorio y opaco. Un reintento igual devuelve la fila existente (`201` /
  `fresh = false`); un payload divergente o una fila legada sin huella
  (`close_fingerprint_v1 IS NULL` con `client_operation_id` no nulo) devuelve
  `409 conflicto` (las filas legadas siguen siendo legibles en `GET /official`).
  Sin `clientOperationId` se mantiene la inserción libre anterior. Se valida
  la pertenencia al reto de la revisión enviada y, si vienen, de la sesión y
  de la corrección. El DTO `Official` expone los campos V15 de forma aditiva
  y oculta `close_fingerprint_v1`.
- **Testigo AC en captura (`Learning.captureObservation`).** Es testigo un
  `AC` declarado **antes del cierre** cuando (a) recae sobre la revisión
  exacta de la sesión, o (b) trae `session_id` igual a la sesión cerrada y
  la revisión enviada tiene igual código y lenguaje que la revisión de
  cierre, con prioridad determinista para (a). «Antes del cierre» es
  `declared_at <= finishedAt` si el instante se conoce; para el legado con
  `declared_at` nulo, `submitted_on <=` fecha UTC de cierre. Sin
  `session_id` no se deduce identidad por igualdad de texto. Un AC tardío
  no reescribe la observación ya capturada (queda en `official_result`).
  `MATCH`+AC sigue siendo una sola oportunidad (`attemptId` local +
  `officialId`); solo-AC lleva `official:{id}`; WA/CE no crean testigo ni
  negativo; la autonomía sigue siendo exclusivamente la declarada.
- **Semántica de cierre (B).** En `endSession`, código omitido (`null`)
  recupera el borrador guardado como antes; código explícitamente vacío o
  solo espacios cierra **sin revisión** (observación `EXCLUDED`
  `sin_revision`) y nunca recupera un borrador descartado por el usuario.
  Los repasos siguen exigiendo código no blanco.
- **Confirmación que cierra (#108).** La API ya no deja la sesión abierta
  tras registrar el AC: un AC **nuevo** con `session_id` de una sesión abierta
  y no pausada la cierra en la misma transacción que el alta
  (`Learning.declareOfficial`), con la revisión de cierre llevando el código
  exacto enviado al juez. La captura (y por tanto BKT/Elo) ocurre una sola
  vez en ese cierre; un reintento idempotente no duplica oficial, observación
  ni actualizaciones. Reflexión, autonomía declarada (`autonomous`) y
  programación del repaso (`scheduleReview`) viajan en la propia declaración
  desde el diálogo de confirmación: sin esos campos valen `""`/`false`/`false`
  (un AC nunca convierte por sí solo la sesión en autónoma, y FSRS no se
  alimenta sin valoración de repaso declarada, R-604). Un AC declarado en
  pausa, tras el cierre o sin vínculo se conserva sin cerrar ni reescribir
  nada. `Practice.declare` directo conserva el comportamiento histórico de
  solo registrar. Recuperación de estados anteriores: `POST
  /learning/recover-confirmed-ac` cierra una sola vez las sesiones aún
  abiertas con AC vinculado ya registrado (sin autonomía ni repaso) y es
  idempotente; las observaciones ya cerradas no se reescriben.
- **Copias.** `official_result` viaja como fila completa en la copia v5
  (incluye las columnas V15 y `close_fingerprint_v1` cuando no es `NULL`; si
  es `NULL`, la exportación omite la clave para preservar compatibilidad exacta
  con v1.0.0/v1.1.0). Las copias v1–v5 anteriores a V15/V19 restauran con esas
  columnas a `NULL`. Una huella `close_fingerprint_v1` mal formada o sin
  `client_operation_id` se rechaza antes de escribir ninguna fila. La
  validación de restauración solo añade lo imprescindible para lo presente:
  unicidad parcial de
  `(problem_id, client_operation_id)` sin nulos y existencia/pertenencia
  de `session_id`/`corrects_id` cuando vienen. Las FK diferidas de V15
  permiten el orden de inserción de la copia (oficiales antes que
  sesiones y correcciones en cualquier orden). Sin cambio de formato de
  copia (se mantiene v5 como último) ni de `pedagogia-v1`.
