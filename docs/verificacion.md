# Verificación de Algora

> Este registro conserva resultados históricos y nuevas campañas con su alcance explícito. No atribuir resultados anteriores a otra revisión sin repetir las comprobaciones pertinentes.

## Evidencia del flujo CI/CD (5 de diciembre de 2026)

Base `e4974b0`, rama `ci/github-actions-workflow`, Linux x86-64. `scripts/task check`: Maven verify (7 pruebas JUnit), instalación desde el lockfile, TypeScript, Vite y sintaxis del runner. `bash scripts/tests/task.sh`: Git real en un repositorio temporal con espacios, remoto bare y API gh simulada; creación, reutilización, preservación de cambios, rechazo de destinos no autorizados y límite de intentos. Los siete comandos aparecen en el registro local `/api/command` de OpenCode 2.4.5 consultado con la ubicación del worktree.

La integración se prueba con PostgreSQL 17 vacío y red de solo loopback. `python3 scripts/verify-sandbox.py` compiló y ejecutó las tres muestras reales y comprobó diagnósticos, tiempo, volumen de salida, namespace de red distinto, montaje de entradas de solo lectura, entorno sintético sin herencia, cancelación y retirada de la unidad. Esto no exhausta las garantías de memoria, procesos o reinicio; una prueba estática no acredita ninguna de ellas.

El estado remoto se consulta para el HEAD concreto del PR (`scripts/task ci`): la validación local, `actionlint`, ShellCheck y el registro de los comandos no sustituyen ese resultado. Para repetir las comprobaciones y diagnosticar omisiones o cancelaciones del **CI Gate**, consulta [la guía de desarrollo](development-workflow.md).

**Primera ejecución publicada, PR #2, `38447fb`:** [Algora CI](https://github.com/ifonlob/Algora/actions/runs/47545896754) pasó sus seis jobs, con 7 pruebas JUnit y 9 de navegador sin reintentos. La VM tenía bus systemd de usuario y controladores `memory` y `pids`; no tenía `bwrap` instalado y el usuario no pudo crear los namespaces de la sonda. No acredita ejecución de soluciones. La [preparación de distribución](https://github.com/ifonlob/Algora/actions/runs/47545896822) produjo un artefacto descargable: se verificaron el SHA del tar y sus 27 sumas internas. Dos compilaciones locales independientes de esa revisión y versión produjeron archivos idénticos.

**Sonda local ampliada:** se leyó `memory.max=402653184` y `pids.max=48` en dos cgroups propios. Tanto la cancelación HTTP como `SIGTERM` retiraron los dos procesos de prueba, la unidad, el cgroup y el temporal. Un servicio nuevo rechazó el identificador anterior y completó una muestra nueva. No se provocó agotamiento de recursos ni cierre abrupto.

## 1. Propósito y relación documental

Este registro conserva procedimientos reproducibles, resultados y límites de la evidencia. [SPEC.md](../SPEC.md) define requisitos; [ARCHITECTURE.md](../ARCHITECTURE.md) e [arquitectura.md](arquitectura.md) definen invariantes y contratos; [DESIGN.md](../DESIGN.md) define el comportamiento visual; [ROADMAP.md](../ROADMAP.md) organiza las tareas; la [guía de desarrollo](development-workflow.md) documenta el proceso. Los resultados históricos ayudan a priorizar M0 y M1, pero no cierran automáticamente sus tareas.

Distinguir tres ejes al registrar una evidencia:

- **Vigencia:** histórica documentada o verificación actual sobre la revisión y el estado del árbol indicados.
- **Método:** inspección estática, comprobación manual, prueba con dobles o integración real; si una prueba combina servicios reales y respuestas interceptadas, identificar cada uno.
- **Resultado:** superada, fallida, pendiente o bloqueada. Pendiente significa que no se ha ejecutado; bloqueada identifica qué lo impidió. Un build correcto acredita su propio alcance, no la integración.

## 2. Reproducir

Compilación y pruebas de importación y comparación (desde la raíz):

```bash
(cd backend && ./mvnw test)
(cd frontend && npm ci && npm run build)
python3 runner/server.py --check
```

La comprobación integral usa una **base desechable y sin trabajo personal**. El script comprueba las tablas y las preferencias personales: usa siempre una base nueva. Primero detén otras instancias del frontend de este proyecto o sirve un build separado. Comprueba los puertos, credenciales y destino de la base antes de ejecutar; no uses la base personal ni borres volúmenes de Compose para preparar pruebas.

```bash
docker compose up -d --wait db
docker compose exec -T db createdb -U retolab retolab_pruebas_nueva
RETOLAB_ENV_FILE=/dev/null \
RETOLAB_JDBC_URL=jdbc:postgresql://127.0.0.1:55432/retolab_pruebas_nueva \
RETOLAB_WEB_PORT=5174 RETOLAB_API_PORT=8744 RETOLAB_RUNNER_PORT=8745 \
./scripts/dev
```

En otra terminal, ajusta los puertos y las credenciales si no usas los valores locales del ejemplo:

```bash
python3 scripts/verificar.py --url http://127.0.0.1:8744 --base-desechable
```

Para navegador, levanta la aplicación sobre otra base de pruebas sin veredictos declarados. En **Ajustes → Importación desde ¡Acepta el reto!**, ejecuta **Actualizar todos los volúmenes y conceptos** y espera a que termine antes de probar el catálogo. Playwright debe disponer de Chromium (`npx playwright install chromium` desde `frontend/` si aún no está instalado).

```bash
cd frontend
RETOLAB_E2E_URL=http://127.0.0.1:5174 npm run test:e2e
```

Para verificar la caída del ejecutor, arranca el JAR `backend/target/retolab-1.0.0.jar` con la base desechable y el puerto de API configurados, sin proceso de ejecución ni `RETOLAB_RUNNER_TOKEN`. Usa `scripts/verificar.py` con `--solo-fallo-ejecutor`. Confirma la existencia y versión del JAR antes de usarlo; los comandos y nombres proceden del registro original.

### Proveedor IA usado en la prueba

Se usó `llama.cpp` **b12949** en CPU, con el modelo [Qwen2.5-0.5B-Instruct-GGUF](https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF) de la revisión `9217f5db79a29953eb74d5343926648285ec7e67`, cuantización `Q4_K_M` (491 MB). El SHA-256 del archivo fue `74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db`. La API publicada por este motor documenta [`/v1/models` y `/v1/chat/completions`](https://github.com/ggml-org/llama.cpp/blob/master/tools/server/README.md).

Tras descargar y comprobar el archivo `qwen2.5-0.5b-instruct-q4_k_m.gguf`, se puede usar así en x86-64:

```bash
sha256sum qwen2.5-0.5b-instruct-q4_k_m.gguf
# Comparar manualmente con el SHA-256 anterior antes de continuar.
docker create --rm --name retolab-ia-local \
  -p 127.0.0.1:8746:8080 --cpus=4 --memory=3g \
  ghcr.io/ggml-org/llama.cpp@sha256:f3bf4308f17e330921de2d9e7777c07617ed645dfbe59e7f5cca79523e0cd214 \
  --model /model.gguf --alias retolab-verificacion --host 0.0.0.0 \
  --ctx-size 4096 --threads 4 --parallel 1
docker cp qwen2.5-0.5b-instruct-q4_k_m.gguf retolab-ia-local:/model.gguf
docker start retolab-ia-local
curl -fsS http://127.0.0.1:8746/v1/models
```

Reinicia la instancia de prueba con `RETOLAB_AI_URL=http://127.0.0.1:8746/v1` y `RETOLAB_AI_MODEL=retolab-verificacion`. Para incluir el proveedor en la prueba integral, añade `--con-ia-local` y usa una base desechable limpia. Esta prueba comprueba el intercambio, el modelo y la revisión registrados, y la ausencia de propuesta de código en nivel 3. El modelo pequeño sirve para verificar la conexión; su calidad didáctica no se da por certificada. No se conectó a OpenAI ni a otro proveedor de pago. `docker stop retolab-ia-local` termina la instancia de prueba. No sustituir silenciosamente el modelo, imagen o proveedor si no están disponibles.

## 3. Evidencia histórica obtenida

| ID | Escenario | Comprobación documentada |
|---|---|---|
| E-01 | Abrir ID real, ver muestras, ejecutar | API, navegador y Java real. #595 (contador), #116 (único), #149 (EOF), #217 (centinela). |
| E-02 | Reabrir sin perder trabajo | PostgreSQL real tras detener y arrancar Spring; borrador, sesión, repaso y veredicto conservados. |
| E-03 | Restaurar revisión | Contenido exacto y UUID nuevo; se conserva `restored_from`. |
| E-04 | Editar mientras se ejecuta | Bucle real en estado `RUNNING`; cambio de borrador, resultado asociado al código anterior; conflicto de guardado comprobado. |
| E-05 | Diagnósticos | `javac`, excepción en ejecución, diferencia de salida y fallo real con ejecutor ausente. |
| E-06 | Tiempo, salida y aislamiento | Bucle detenido por tiempo y cancelación explícita, salida limitada, sin interfaces de red externas ni secretos del ejecutor en el proceso. Sin unidades ni directorios temporales sobrantes al terminar estas pruebas. |
| E-07 | Formato de salida | Espacio extra, salto final ausente, CRLF y Unicode. Cada entrada se procesó independientemente. |
| E-08 | Importación idempotente | Dos importaciones de #595 con mismo ID de prueba y borrador conservado; descubrimiento real de 8 volúmenes y 749 títulos. |
| E-09 | Filtrado de catálogo | Los 749 retos devueltos por la API se encontraron combinando ID, volumen, uno de sus conceptos y su nivel. Diez tienen nivel revisado y 739 provisional. |
| E-10 | Aceptación oficial | Las pruebas superadas no crearon un registro oficial. La declaración de prueba siguió asociada a la revisión original. |
| E-11 | Primera pista | Pista local de nivel 1 sin propuesta de código; IA avanzada sin consentimiento desactivada. |
| E-12 | Recomendación y progreso | Tres motivos visibles; evidencia derivada de una ejecución real sobre un reto revisado. |
| E-13 | Copias | Exportación, rechazo de restauración sobre trabajo existente, borrado explícito y restauración relacional JSON. `pg_dump` y `pg_restore` en otra base conservaron 16 revisiones, un veredicto declarado y una sesión de prueba. |
| E-14 | Tutor local | Intercambio real con llama.cpp, registro de modelo y revisión, sin propuesta de código en nivel 3. |

Las pruebas unitarias usan ZIP sintéticos para entradas incompletas y comparación. La prueba de caída de autosave del navegador intercepta solo el PUT del borrador; la recuperación y el guardado posterior usan PostgreSQL real. Los demás resultados integrales originales se obtuvieron sin dobles del ejecutor ni del catálogo.

### 3.1 Catálogo y responsive

Resultado tras la corrección del catálogo: **7 pruebas JUnit y 7 pruebas Playwright superadas**. En el navegador se comprobó la búsqueda por ID con `#` y por título, la combinación y limpieza de filtros, la recuperación al regresar del editor y dos retos fuera de la selección inicial (#212 y #776). A 390 px se comprobó la paginación y la búsqueda combinada sin desbordamiento.

### 3.2 Incorporación de C y C++

La comprobación del ejecutor compiló y ejecutó programas en Java, C17 y C++11. Las **8 pruebas de Playwright** pasaron sobre PostgreSQL real. El recorrido nuevo resolvió la muestra pública de #595 en C y C++, comprobó un diagnóstico de G++, la descarga de `solution.cpp` y la recuperación de los tres borradores al cambiar de lenguaje y recargar. Las diez plantillas nativas se compilaron y ejecutaron dentro de la caja. En una base desechable se comprobó la restauración de copias v1 y v2, y que restaurar una revisión de C conserva los borradores de Java y C++.

### 3.3 Repasos y clasificación

Con PostgreSQL se comprobó que «Para repasar» encuentra tanto fechas futuras como retos pendientes sin fecha. Al importar #776, su huella coincidió y se conservó la estimación. Con una huella distinta simulada en la base desechable, el reto volvió a «Sin clasificar» y dejó de aparecer en los filtros de su estimación anterior.

Los recuentos anteriores corresponden a momentos distintos: no sumarlos ni inferir una cifra actual de JUnit. No se dispone aquí de hashes de commit, salidas completas de los comandos ni duración de esas ejecuciones.

## 4. Matriz de trazabilidad y regresión

| Evidencia | Requisito | Invariante | Tarea relacionada | Pendiente de revalidar |
|---|---|---|---|---|
| E-01, E-05, E-06 | F-010 | INV-12 | R-101–103 | Perfiles, aislamiento, límites y limpieza en host actual. |
| E-02, E-03, E-04 | F-006–007 | INV-01–03, 08–09 | R-104–106 | Guardados fuera de orden, pestañas, cambios de idioma y reinicios. |
| E-07 | F-008–009 | INV-03, 05 | R-110 | Comparación exacta, ausencia de salida esperada y truncamiento. |
| E-08, E-09 | F-002–003 | INV-06–07 | R-202–206 | Importación parcial, cambio de huella, filtros y cobertura. |
| E-10 | F-011 | INV-04, 15 | R-110 | Independencia del resultado oficial y local. |
| E-11, E-14 | F-012 | INV-10–11 | R-109, R-401–405 | Consentimiento, revocación, cancelación, respuesta inválida, diff obsoleto. |
| E-12 | F-013–015 | INV-06, 13 | M5 | Umbrales de 60/30 días, deduplicación, autonomía y repaso. |
| E-13 | F-017 | INV-09, 14 | R-107 | Versiones 1/2, rollback, pestañas antiguas y ausencia de secretos. |

## 5. Plan de verificación pendiente

Los casos siguientes son objetivos propuestos para M0/M1, no resultados nuevos. Inspeccionar primero los tests existentes y reutilizarlos si cubren los criterios. Priorizar pérdida de datos, exposición de secretos y ejecución insegura.

| ID | Caso | Criterio de aceptación | Nivel recomendado |
|---|---|---|---|
| V-01 | Runner no disponible o aislamiento incompleto | No existe fallback de ejecución sin aislamiento; el editor conserva trabajo. | Integración real |
| V-02 | Cancelación, plazo, descendientes y reinicio | No quedan trabajos activos ni archivos temporales atribuibles al trabajo cancelado; diagnóstico fiel. | Runner real aislado |
| V-03 | Límites y perfiles | Probes reales de Java, C y C++; perfiles no válidos no se anuncian; distinguir memoria de error JVM. | Runner real |
| V-04 | Edición y cambio de lenguaje durante ejecución | Resultado asociado a instantánea y lenguaje originales. | API + E2E |
| V-05 | Guardado concurrente y respuestas tardías | Conflicto visible, sin pérdida ni sobrescritura silenciosa. | PostgreSQL + E2E |
| V-06 | Recuperación offline y recarga | Respaldo recuperable y guardado posterior con versión correcta. | E2E con fallo de red controlado |
| V-07 | Restauración fallida o incompatible | Transacción sin datos parciales; rechazar relaciones inválidas. | PostgreSQL desechable |
| V-08 | Cuaderno restaurado y pestaña antigua | Rechazo de mutaciones con generación anterior; consentimiento desactivado. | API + E2E |
| V-09 | Revocación de consentimiento | Una pestaña con preferencias antiguas no revierte la revocación; no hay envío remoto sin autorización. | API + proveedor controlado |
| V-10 | Tutor inválido, timeout, 429 y cancelación | Mensaje recuperable, práctica disponible y sin cambio de proveedor no consentido. | Contratos + integración |
| V-11 | Aplicación de diff obsoleto | Rechazar si código o lenguaje cambió; no sobrescribir. | E2E |
| V-12 | Fuente parcial, ZIP inválido y cambio de huella | Conserva datos válidos y revisiones; invalida clasificación derivada cuando corresponde. | Unitaria + integración |
| V-13 | Comparador y prueba sin salida esperada | No declara corrección sin referencia; espacios y saltos se preservan según política. | Unitaria |
| V-14 | Evidencias de aprendizaje | Dos retos distintos revisados, reflexión y autonomía; repaso posterior para consolidación; fallos de infraestructura excluidos. | Unitaria + PostgreSQL |
| V-15 | Ventanas temporales y observaciones | Casos en límites de 60 y 30 días; observaciones con revisiones distintas y referencias. | Unitaria + integración |
| V-16 | UI y accesibilidad | Ambos temas, teclado, foco, paneles ajustables, lectura, estados, viewport móvil sin pérdida de acciones. | Playwright + revisión visual |
| V-17 | Frontera local y configuración | Verificar enlaces loopback, acceso al runner, protección de secretos y validación de entradas. | Auditoría + integración local |

Para el tutor, preparar además un corpus pedagógico autorizado de Java, C y C++ con respuestas esperadas por nivel de ayuda, errores frecuentes, casos límite y complejidad. Evaluar exactitud, graduación y respeto del enfoque del estudiante antes de elegir otro modelo. La conexión con llama.cpp no acredita estos criterios. BKT, FSRS, Visual Lab y despliegue remoto requieren pruebas propias solo cuando se autorice su implementación.

## Estrategia de pruebas

Selecciona el nivel más pequeño que observe el requisito y añade integración cuando la garantía dependa de la frontera. Ejecuta las suites pertinentes en el árbol final y distingue fallos de la línea base de regresiones. No atenúes aserciones, cambies el contrato para aprobar una prueba ni atribuyas un resultado simulado a servicios reales.

| Nivel | Herramientas, alcance y evidencia esperada |
|---|---|
| Documentación e inspección | Enlaces, IDs, estados, diff, comandos y contratos frente a manifiestos/código. No acredita ejecución. |
| Unitaria y regresión | Maven Wrapper con JUnit/Spring Test para Java; usa el caso de comportamiento más pequeño. El frontend tiene `build` (TypeScript y Vite) y Playwright, sin runner unitario TS declarado; ejecuta el build para tipos y prueba el recorrido con la infraestructura existente cuando sea la menor frontera observable. Sin suite Python dedicada en el árbol: considera la biblioteca estándar para funciones puras de Python 3.10+ y usa los probes/scripts existentes para integrar. |
| Contrato | API local, `CodeRunner`, `AIProvider`: validar DTO, estados, errores y recuperación. Dobles controlados permiten respuestas tardías o inválidas, cancelación, timeout y cuota; acreditan solo el comportamiento bajo ese estímulo. |
| PostgreSQL real | Instancia desechable de PostgreSQL 17 con Flyway y API real: claves, bloqueos, rollback, v1/v2, generación, preferencias y reinicios. Hacer carreras reproducibles con dos conexiones o pestañas y barreras/condiciones de estado; comprobar ambas respuestas y el estado persistido. No usar la base personal ni sustituir PostgreSQL por un motor con semántica distinta. |
| Runner real y seguridad | `python3 runner/server.py --check` acredita los perfiles que compila y ejecuta en el host, no el aislamiento completo. Para cambios de `CodeRunner`, Python, Bubblewrap, systemd o cgroups usa programas sintéticos y observa estados, límites, terminación de descendientes, limpieza de temporales/unidades, reinicio y fallo cerrado. Documenta capacidades del host, perfiles, síntomas y huecos; añade revisión defensiva del diff si cambia la frontera. |
| E2E y visual | Playwright con Chromium y `RETOLAB_E2E_URL` de la instancia desechable. Mantén un worker mientras comparta espacio; dos pestañas dentro de un escenario no requieren paralelizar la suite. Controla el orden por eventos y respuestas, guarda trazas acotadas y distingue flujos interceptados. Para cambios visuales usa la [lista de aceptación de diseño](../DESIGN.md#26-verificación-visual-y-definition-of-done), capturas comparables y revisión manual. |
| Tutor | Pruebas deterministas del contexto y contrato, evaluación pedagógica de prompts y, si está dentro del alcance, integración con el proveedor autorizado. El resultado de un nivel no acredita los otros. |

Si el árbol incluye un workflow de CI, comprobar sus trabajos y comandos antes de decidir qué evidencia aporta. Maven `verify`, compilación del frontend y sintaxis Python en CI no sustituyen PostgreSQL, Chromium ni sandbox reales; tampoco se da por ejecutado un workflow por el hecho de encontrar su YAML.

Para TDD usa la [secuencia de depuración sistemática y TDD, §7.4](https://github.com/ifonlob/Algora/blob/5e191aa827f1fd0cbde3e4626f7e516d3d110158/AGENTS.md#74-depuración-sistemática-y-tdd). Registra el fallo esperado y observado antes de editar, el mismo caso después y las regresiones pertinentes. Para R-107 la unidad de confianza es la transacción con PostgreSQL real; para R-105/R-106, la coordinación de cliente y servidor; para R-503, fechas y filas de evidencia controladas. Da preferencia a fixtures explícitas o un reloj controlado en reglas temporales. Si un RED previo no es viable, registra el motivo y el escenario que queda por demostrar.

### Pruebas basadas en propiedades

Parte del contrato y de una entrada legal generable. Elige un oráculo independiente, una relación entre ejecuciones o un invariante observable; evita copiar la implementación, generadores que solo produzcan casos triviales o filtros que descarten casi todas las entradas. Incluye límites deliberados y al menos un ejemplo de regresión explícito. Conserva semilla, versión, contraejemplo mínimo, condiciones y pasos de reproducción; si un caso contradice la hipótesis, revisa el dominio y la propiedad antes de tocar el producto.

| Área | Propiedades candidatas y frontera |
|---|---|
| Comparación, F-009 y R-110 | Oráculo de equivalencia CRLF/LF según `lf-exacto-v1`; generar espacios significativos, líneas vacías, saltos finales, CR aislado y Unicode válido incluidos puntos de código suplementarios. Verificar posición y carácter de la primera diferencia. La idempotencia no es universal: la sustitución en una pasada lleva `\r\r\n` a `\r\n`, y otra pasada a `\n`. Exígela solo en un dominio sin CR aislado (o que no pueda producir CRLF nuevo), conservando el caso explícito fuera de ese dominio. |
| Persistencia, INV-01/02/08/09 | Secuencias acotadas de guardar, cambiar lenguaje, revisar y restaurar preservan relaciones y revisiones anteriores; restaurar crea una revisión nueva del lenguaje correcto; escrituras con versión o generación obsoletas no mutan datos confirmados. Probar concurrencia y transacciones en PostgreSQL. |
| Copias, F-017 e INV-14 | Exportar/restaurar v2 conserva relaciones y código/lenguaje; v1 recupera Java. Comparar proyecciones semánticas dejando fuera metadatos variables y la desactivación deliberada del permiso remoto. Referencias rotas o destino no vacío rechazan sin sustituir preferencias, filas ni generación; verifica rollback, ausencia de secretos y el caso de plan exclusivo de R-107 con una fixture explícita. |
| Catálogo, F-002/F-003 e INV-06/07 | Mismo lote válido repetido conserva identidades, datos personales y procedencia aplicable; una captura parcial no borra información válida. Un cambio de huella invalida la estimación provisional ligada a la anterior sin sustituir una clasificación revisada. Generar entradas sintéticas y comprobar en PostgreSQL las escrituras relevantes; la fuente real se comprueba por separado cuando proceda. |
| Aprendizaje, F-013–015 e INV-06/13 | Generar eventos en orden y permutados, casos alrededor de 60/30 días y revisiones duplicadas. Actividad no acredita dominio; excluir fallos de infraestructura y evidencia no elegible; un repaso anterior nunca consolida. Un repaso posterior solo cuenta con las demás condiciones cumplidas. Las recomendaciones referencian retos existentes al calcularlas. Usar un orden temporal definido y comparar reglas contra un oráculo o ejemplos independientes. |
| Evolución M5/M6 | Si se autoriza: BKT dentro de `[0, 1]` con parámetros válidos y tratamiento explícito de denominadores; grafo sin ciclos; intervalos de repaso válidos con reloj controlado; recomendaciones estables para la misma entrada, reglas y desempate. Son propuestas de pruebas para experimentos, no aceptación de capacidades actuales. |

No hay jqwik, fast-check ni Hypothesis declarados en la infraestructura inspeccionada. Empezar por JUnit parametrizado, fixtures de PostgreSQL, casos Playwright o generadores pequeños y reproducibles según el módulo. **jqwik** sería el candidato para Java sobre JUnit Platform (comparador y reglas puras); **fast-check** para funciones y transiciones TypeScript si se justifica dónde ejecutar esas pruebas; **Hypothesis** para funciones puras del runner si se aprueba un entorno Python de pruebas. Valorar antes compatibilidad, licencia, mantenimiento, reducción de casos, reproducción y coste de ejecución. No instalar una librería por un único caso ni usar generación masiva para reemplazar los escenarios reales de PostgreSQL o del sandbox.

### Evaluación del tutor

Para R-402–407 y F-012, versiona corpus, instrucciones, esquema y rúbrica. Usa materiales sintéticos o autorizados en Java, C y C++; cubre pista sin spoiler, niveles 3–5, restricciones como «sin sort», conservación del planteamiento, error de entrada/compilación/ejecución, complejidad y casos límite. Añade entradas con texto no confiable tratado como datos, falta de evidencia, salida inválida o truncada, timeout, cuota, cancelación, revocación y sugerencia obsoleta. Comprueba con un adaptador controlado qué sale del sistema y que el consentimiento no se confunde con activar el proveedor. No uses notas, secretos o soluciones privadas como fixtures por defecto.

1. **Transporte y recuperación:** disponibilidad del modelo y manejo de errores/cancelación; registrar servicio real o doble, tiempos y coste/consumo observado cuando exista.
2. **Contrato y privacidad:** validar estructura, campos, límites, aplicación solo por acción explícita y contexto autorizado. Una respuesta mal formada o tardía no modifica la revisión, inventa un resultado de ejecución ni crea evidencia de habilidad.
3. **Calidad pedagógica:** puntuar por caso corrección técnica, claridad, relevancia, nivel de ayuda, respeto de restricciones, continuidad del enfoque, ausencia de solución prematura, complejidad justificada, referencias a hechos y reconocimiento de incertidumbre. Revisar con una persona o referencia contrastada; no usar la autoevaluación del mismo modelo como única evidencia.

Para una comparación autorizada, mantener corpus y rúbrica fijos, identificar versión de modelo, prompt, parámetros y contexto, y cambiar una variable cada vez. Registrar fallos por criterio y ejemplos anonimizados; repetir los casos sensibles a variabilidad y no declarar determinismo ni un umbral general por defecto. Un intercambio HTTP correcto o una salida JSON válida no certifica el tutor ni autoriza otro destino de inferencia.

## 6. Registro de nuevas verificaciones

Añadir una entrada por campaña relevante sin sobrescribir la evidencia histórica. Plantilla:

```markdown
### Campaña YYYY-MM-DD — objetivo
- Commit y rama:
- Estado del árbol y cambios locales:
- Entorno (SO, CPU, versiones, perfiles, navegador):
- Base desechable / datos sintéticos:
- Requisitos, invariantes y tareas:
- Skill o skills utilizadas:
- Comandos exactos:
- Resultado y código de salida:
- Tests superados / fallidos / omitidos:
- Vigencia, método y resultado (real / dobles / estático / manual; pendiente o bloqueado si aplica):
- Regresiones detectadas y comparación con línea base:
- Evidencia reproducible (rutas, logs sin secretos, capturas):
- Limitaciones y pruebas pendientes:
- Decisión sobre cierre del roadmap:
```

No introducir credenciales ni código personal en registros. Si hay pruebas bloqueadas, describir la causa y el alcance que sí se verificó. Si un hallazgo contradice la documentación, registrarlo y corregir los documentos afectados junto con el cambio autorizado. No reducir aserciones o excluir tests para obtener un resultado verde.

### Corte efectivo de M1

10 de diciembre de 2026: `develop` `e88e71b`, con [CI Gate verde](https://github.com/ifonlob/Algora/actions/runs/48617383346). El [corte del roadmap](../ROADMAP.md#criterios-de-cierre-m1) reutiliza la evidencia de runner real para Java, C y C++, límites, cancelación, limpieza y fallo cerrado (R-101–103/R-111); Chromium y PostgreSQL 17 para guardado y restauración (R-105/R-106); copias v1/v2 y mitigación del P0 del plan (R-107); y las verificaciones integradas de perímetro local, atribución y funcionamiento sin IA o con el runner indisponible (R-104/R-108–110). El Gate acredita la revisión integrada; las pruebas con runner real corresponden a sus campañas en host. La campaña con proveedor externo (R-405) queda en M4.

### Importación incremental y conservación de datos (R-202)

- 10 de diciembre de 2026, `fix/r-202-importacion-incremental` sobre
  `e88e71b`, diff local. F-002/F-003/F-008, NF-003, INV-03/06/07 y E2E-05.
  [Fuentes y límites de R-201](arquitectura.md#fuentes-usos-y-permisos-del-catálogo-r-201).
- [Prueba reproducible](../backend/src/test/java/es/retolab/ImporterPersistenceTest.java):
  cola, parser y escrituras reales del importador en PostgreSQL 17.12
  desechable y Flyway V1–V7; DNS/HTTP doblados, páginas y ZIP sintéticos.
  Sin peticiones al juez ni datos personales. La importación de un volumen
  paginado completa la primera ficha, registra el fallo de la segunda y
  completa esta al reintentar sin volver a descargar la ya comprobada. Un índice temático
  parcial, un listado vacío, un enunciado vacío o una muestra ausente o
  inválida conservan los datos comprobados.
- **RED → GREEN:** una captura sin dos contadores sustituía estadísticas
  completas; se conserva la observación válida con su fecha hasta que los
  campos previos vuelvan a estar presentes. Un fallo de créditos restauraba la
  atribución inicial y una respuesta malformada recortaba las categorías; se
  mantiene lo verificado para esa huella y se admiten correcciones válidas.
  La repetición conserva la fuente y el ID de la muestra; un cambio válido
  crea otra versión con su muestra y conserva las anteriores. Se comprobaron
  borradores Java/C, nota y enunciado propio, clasificación ligada a la fuente,
  pruebas personales y validadas, y URL de ficha y ZIP.
- `cd backend && ./mvnw -o -B --no-transfer-progress -Dtest=ImporterPersistenceTest test`
  (JDK 21): dos fallos de aserción en la base; cuatro pruebas verdes tras el
  arreglo inicial. La revisión independiente detectó otras dos pérdidas:
  descubrimiento que reemplazaba un título personal e importación que tomaba
  al revisor por autor. Las regresiones verifican búsqueda por ambos títulos,
  restauración de copia v2 con y sin el campo nuevo (incluida una ficha
  personal antigua sin fila de estudio), y borrado del título local
  conservando el público. Solo se toma una atribución rotulada como
  autoría. `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 bash scripts/task check`:
  124 pruebas Maven sin fallos, errores ni omisiones, compilación web y sintaxis.
- Alcance: las respuestas estructuralmente válidas pero incompletas sin
  contador de referencia no siempre se pueden detectar. Una respuesta `200`
  inválida puede quedar en caché hasta 6 h para los lotes; esto puede retrasar
  el reintento sin sustituir el catálogo validado. No se midió cobertura en
  vivo. La migración no puede reconstruir un título perdido por versiones
  anteriores. Pendiente de integración.

### Inventario de cobertura por ficha y volumen (R-203)

- 11 de diciembre de 2026, rama local `feature/r-203-inventario-cobertura`
  sobre `e8794e4` (R-202, PR #24 aún no integrada). F-002/F-003, NF-003,
  INV-03/06/07. Sin cambios de migración, de importación ni de frontend;
  `GET /api/v1/catalog/coverage` y el record `Coverage` quedan intactos.
  Contrato en [arquitectura](arquitectura.md#inventario-de-cobertura-por-ficha-y-volumen-r-203).
- [Prueba reproducible](../backend/src/test/java/es/retolab/CatalogCoverageInventoryTest.java)
  con PostgreSQL 17.12 desechable (Testcontainers) y Flyway V1–V7, solo datos
  sintéticos. Fixtures multi-volumen: ficha completa (fuente actual, muestra
  pública vigente, clasificación revisada vigente y comprobación → sin
  incidencias y en los cuatro recuentos), sin muestra, provisional, obsoleta
  (`reviewed_source` distinto de la huella actual), sin clasificar, sin fuente
  actual y sin comprobar (`checked_at` nulo). Se comprueban agregados por
  volumen y globales, exclusividad de la incidencia de clasificación por
  ficha, BD vacía con `countedAt` y ratios nulos, paginación determinista sin
  duplicados ni huecos, `countedAt` no anterior a la consulta y rechazo de
  paginación inválida. Un test adicional contrasta los totales del inventario
  con `Catalog.coverage()` sobre la misma foto (descubiertos, importados/con
  fuente, con muestras, clasificadas y revisadas).
- Revisión independiente (11 de diciembre de 2026): sin bloqueantes; el
  hallazgo R203-1 alineó el estado `STALE` del inventario con `needsReview`
  de `Catalog.problemRow`, que incluye además `stale_statement_estimate`
  (estimación de enunciado sobre otra huella), reutilizando la expresión
  `STALE_STATEMENT_ESTIMATE` del `SELECT` vigente. Caso nuevo en la batería:
  ficha con estimación de enunciado obsoleta → `STALE`/`CLASIFICACION_OBSOLETA`
  y conteo por volumen (**RED** antes del cambio: `UNCLASSIFIED`; **GREEN**
  después).
- Comandos reales ejecutados en `backend/`:
  `./mvnw -B test -Dtest=CatalogCoverageInventoryTest` → **6 pruebas, 0 fallos**
  (tras la alineación R203-1). Regresiones dirigidas
  `./mvnw -B test -Dtest=ImporterPersistenceTest,CatalogTopicsTest`
  → **7 pruebas (5 + 2), 0 fallos**; comando combinado
  `CatalogCoverageInventoryTest,ImporterPersistenceTest,CatalogTopicsTest`
  → **13 pruebas, 0 fallos**. Batería completa `./mvnw -B test` →
  **130 pruebas, 0 fallos ni errores**. Sin recorrido de navegador (sin consumo
  visual: R-206) y sin medición en vivo del catálogo oficial. El endpoint se
  ejercita a nivel de servicio `Catalog` (patrón de la batería existente), no
  vía MockMvc. Pendiente de integración tras #24.

### Taxonomía pedagógica versionada (R-501)

- 11 de diciembre de 2026, rama local `feature/r-501-taxonomia` sobre `2cf3184`.
  F-002/F-003 en su parte de clasificación, NF-003; no toca `needsReview` ni la
  captura R-601. Tras un reinicio del servidor se recuperó el trabajo sin commitear
  (`Taxonomy.java`, `taxonomia-v1.json`, `TaxonomyTest.java`, derivación de
  `Learning.SKILLS`), se revisó contra el encargo y se completó la documentación; un
  test que comparaba `Learning.SKILLS` solo consigo misma se reforzó con la lista
  literal exacta de 14 nombres anterior a R-501.
- [Taxonomía](../backend/src/main/resources/taxonomia-v1.json): 20 conceptos canónicos
  (14 `coreSkill` + Sumas prefijas, Dos punteros, Divisibilidad, Algoritmos voraces,
  Grafos y Programación dinámica promovidos por aparecer como concepto en las
  estimaciones y en la ruta §8.1), ids y nombres únicos, prerrequisitos como ids.
  Anexo `provisionalVocabulary` separado con 17 textos que solo aparecen en datos
  provisionales. Escalas según los datos reales: `level` 1–5 (revisadas 1–2,
  estimaciones 2–5; el 0 de `CatalogTopics` queda fuera como centinela) y
  `confidence` `BAJA`/`MEDIA`/`ALTA`.
- [Prueba reproducible](../backend/src/test/java/es/retolab/TaxonomyTest.java) (sin
  BD ni red): carga y versión, unicidad de ids/nombres normalizados, campos
  obligatorios, prerrequisitos existentes y sin autorreferencia, Kahn acíclico que
  cubre los 20 conceptos, rechazo de ciclo y de autoarista mutando el grafo en
  memoria, conceptos revisados canónicos, provisionales canónicos o en el anexo,
  escalas observadas dentro de las declaradas, identidad exacta de
  `Learning.SKILLS` (derivada, mismos 14 nombres en orden) y
  `validateClassification` (acepta la forma revisada real; rechaza concepto o
  prerrequisito desconocido, nivel fuera de escala, confianza fuera del enum y
  lista de conceptos vacía). Decisión registrada: `validateClassification` no se
  cablea en `Practice.updateStudy` en R-501 (UI de texto libre; escalas ya exigidas
  por Bean Validation), a resolver con la revisión de lotes de R-502 y el grafo de
  R-506.
- Comandos reales ejecutados en `backend/`: `./mvnw -B -Dtest=TaxonomyTest test` →
  **12 pruebas, 0 fallos**; `./mvnw -B test` → **158 pruebas, 0 fallos ni errores**
  (PostgreSQL 17 desechable vía Testcontainers en la batería de persistencia; sin
  red real ni datos personales). Sin cambios de migración ni de frontend; sin
  recorrido de navegador (no hay consumo visual nuevo). Skills: no consta en esta
  rama qué cargó la sesión interrumpida por el reinicio; la reanudación fue revisión
  y verificación directas, sin skills adicionales, limitación que queda registrada.
  Pendiente de integración; no se declara HECHA porque la cobertura M5 exige además
  clasificaciones revisadas reales (R-502).

### Comparador exacto, truncamientos y estados de veredicto (R-110)

Evidencia de la [PR #12 integrada](https://github.com/ifonlob/Algora/pull/12).
El corte del 7 de diciembre de 2026 desde `462f05e` pasó 53 pruebas Maven
(F-009, INV-03/05, E2E-04/06). Los casos abarcan CRLF, CR aislado, espacios
significativos, líneas vacías, salto final, ubicación de la diferencia,
Unicode suplementario, salidas largas, resultados comparados y propagación
de estados del ejecutor.

El 10 de diciembre, desde `06ab81d`, `scripts/task check` pasó 54 pruebas Maven,
tipos, build y sintaxis. Se añadió una prueba de 900 pares con semilla fija
`0x1102026`: el oráculo obtiene el primer punto de código distinto y su ubicación
tras una sola pasada de CRLF a LF.

Con API Spring, Flyway V1–V6 y PostgreSQL 17.12 desechable se comprobó
`scripts/ci/run_snapshot.py` con doble HTTP y, por separado, con Java 17 en
Bubblewrap y cgroups v2. Un prefijo truncado idéntico al esperado mantuvo
`OUTPUT_LIMIT` (65 536 bytes con el runner real). Se verificaron `OBSERVED`
sin salida esperada, diagnósticos de compilación y ejecución, y cancelación
durante la segunda prueba sin alterar la primera. El doble confirma que la
segunda prueba empezó y que recibió la cancelación. También se comprobó
`[MATCH, SERVICE_ERROR, sin resultado]` ante un fallo durante una batería y,
con el ejecutor ausente, la conservación de la revisión sin juzgar la prueba.
El `AC` sintético declarado en la revisión A se mantuvo tras los fallos de B,
con su fecha, referencia y estado de trabajo separado; ninguna coincidencia
creó un veredicto oficial. La revisión independiente señaló los escenarios
de cancelación y fallo parcial que se ampliaron en el banco. CI cubre
persistencia y protocolo con el doble; la verificación del aislamiento usa
el ejecutor real. No se modificaron `Comparison.java`, `Runs.java` ni
el comparador `lf-exacto-v1`.

### Trazabilidad de los indicadores (R-505)

- Base `e88e71b`, R-503 y R-504 integradas. F-014/015, INV-03/06/13.
  `ObservationsTest` usa PostgreSQL 17 y Flyway V1–V6: compara IDs de
  sesión, revisiones, caso, ejecución, fuente y regla con los registros
  de origen. Un repaso simultáneo no consolida; invalidar la clasificación
  excluye la sesión y conserva la corrección local independiente.
- MockMvc sobre el servicio real y PostgreSQL desechable: la misma ruta
  devuelve relaciones y huellas idénticas tras exportar, vaciar y restaurar
  una copia v2, excluyendo el instante de evaluación. Un repaso sigue
  apuntando a su práctica elegible cuando esta queda en otra página.
- La revisión independiente detectó que un perfil o resultado libre en una
  copia antigua podía filtrar contenido. La regresión reproduce la exposición
  y verifica que el detalle conserva la huella y `UNKNOWN`, sin valores
  libres del perfil o resultado. También cubre un perfil JSON `null` como
  no comparable.
- API Spring real con PostgreSQL 17 y la fixture de cronología: muestra
  razones de inclusión/exclusión, devuelve `400`/`404` en los casos previstos
  y conserva los 12 escenarios de R-503. Esta proyección no acredita capturas
  históricas ni añade observaciones adaptativas.

### Captura de observaciones adaptativas (R-601)

- 11 de diciembre de 2026, rama `feature/r-601-evidencias-aprendizaje`
  sobre `026d05d` (R-505, PR #23 sin integrar). F-014/F-015, NF-003,
  INV-01/02/06/09/13. Datos sintéticos desechables; sin push ni PR en este
  incremento. Skill `postgres-pro` no disponible vía la herramienta skill
  (anotado); `property-based-testing` cargada y aplicada como propiedades
  de idempotencia, congelación y roundtrip de copia —sin añadir dependencia
  PBT al proyecto—.
- Flyway acepta el salto V6→V8 (V7 reservado por otra línea): en PostgreSQL
  17.12 se validaron y aplicaron 7 migraciones sobre la base vacía.
- Nueva `LearningObservationCaptureTest` (13 pruebas, PostgreSQL 17 real
  vía Testcontainers): cierre autónomo elegible → una fila
  `INCLUDED`/`AUTONOMOUS_SOLVED` con concepto, huellas de clasificación y
  testigo congelados y política `oportunidades-v1`; categorías asistida y
  de repaso (`REVIEW`); doble cierre secuencial y concurrente
  (`ExecutorService`+`CountDownLatch`) → una fila sin excepciones;
  exclusiones por `sin_revision`, `sin_testigo_elegible` (solo `DIFFERENT`),
  `clasificacion_provisional` y `clasificacion_obsoleta`, todas con
  `concept` nulo y categoría `INSUFFICIENT_EVIDENCE`; cambiar la
  clasificación tras el cierre no altera la observación; orden determinista
  `finished_at ASC, session_id ASC` con empate desempatado por UUID
  (timestamps ajustados vía JDBC); sesión histórica cerrada en BD sin
  observación fabricada; roundtrip de copia v3 (exportar → borrar →
  restaurar → reconstrucción idéntica) y copia v2 → cero observaciones con
  el dashboard operativo. Primera ejecución: 12/13 (el fixture provisional
  incumplía el CHECK de `catalog_topics` por omitir `categories`);
  corregido el fixture, 13/13.
- Regresiones dirigidas:
  `./mvnw -B test -Dtest=ObservationsTest,PracticeTest,RestorationTest`
  → 64/64 (ObservationsTest 35, RestorationTest 15 —su aserción de versión
  de copia pasa de 2 a 3—, PracticeTest 14). Sin cambios en `pedagogia-v1`
  ni en el dashboard; `scripts/ci/persistence.py` y `scripts/verificar.py`
  se adaptan a la copia v3 (versión afirmada y tablas v1 sin
  `learning_observation`). No se ejecutó frontend ni el runner real: la
  captura no depende de ellos y el testigo se siembra en PostgreSQL.
- Decisión registrada: no se usa tutoría `DONE` nivel 5 (`REVEALED`) —la
  categoría autónoma/asistida es la declarada al cerrar y no se infiere
  ayuda por ausencia de consultas—. Riesgo residual: sin backfill, los
  experimentos M6 solo tienen observaciones desde V8; la concurrencia real
  con dos procesos backend queda fuera del alcance local monoproceso.
- Revisión independiente (2026-12-11): sin bloqueantes; único hallazgo
  R601-1, precisión documental del estado `STALE` —espeja las tres
  condiciones de `Catalog.needsReview`, solo sin `REVIEWED` vigente y nunca
  `INCLUDED`—, corregida sin cambiar la SQL de captura ni las reglas.

### Sesiones, reflexión y repaso (R-508)

- 11 de diciembre de 2026, rama local `feature/r-508-sesiones-repaso` sobre
  `e17756a` (incluye R-502, R-601, R-602 y R-505). F-013/F-014/F-015, NF-003,
  INV-06/13 y E2E-08. Skill `test-driven-development` cargada vía la
  herramienta skill y aplicada (RED → GREEN por comportamiento). Sin push ni
  PR en este incremento; PostgreSQL 17 real vía Testcontainers, datos
  sintéticos, sin red.
- **Inventario verificado en código** (`Learning.startSession/endSession`,
  `Practice`, consumo en `frontend/src` solo lectura):
  - *Ciclo de vida:* una sola sesión abierta (`one_open_session`); iniciar
    otra devuelve `409` («Ya tienes una sesión abierta…»). Sin caducidad ni
    abandono de sesiones abiertas viejas: bloquean hasta cerrarse (la vista
    muestra «Sesión abierta» y enlaza de vuelta); no se añade TTL porque sería
    una política nueva fuera de alcance.
  - *Cierre:* `PUT /sessions/{id}` con bloqueo `FOR UPDATE`. Sesión inexistente
    → `404 no_encontrado`. Ya cerrada → devuelve la sesión sin efectos (sin
    revisión, sin reprogramar y sin segunda observación: la idempotencia que
    ya protegía R-601 se conserva; convertirla en `409` rompería el reintento
    tras un fallo de red posterior al cierre confirmado). Repaso sin código o
    sin lenguaje → `400 entrada_invalida` preciso. Sesión ordinaria sin código
    → borrador guardado; el lenguaje ausente se normaliza a JAVA (documentado).
  - *Reflexión y autonomía:* opcionales al cerrar (F-013: «cerrar con o sin
    reflexión»). Exigir ≥25 caracteres al cerrar contradiría F-013; la regla
    `pedagogia-v1` (ventana 60 días, `btrim(reflection)>=25`, autonomía
    declarada, testigo `PUBLIC`/`VALIDATED`) se aplica al calcular, y el
    motivo `REFLECTION_TOO_SHORT` ya se expone en la evidencia. La captura
    R-601 guarda la longitud sin excluir por ella. Sin cambio de semántica.
  - *Programación de repaso:* con `scheduleReview`, `review_at = hoy +
    intervalos[min(repasos cerrados, último)]` (el repaso que se cierra se
    cuenta a sí mismo tras el `UPDATE`, progresión monótona existente, no
    alterada). Sin programar y siendo repaso → `review_at=NULL`,
    `work=ACTIVE`. Sin programar y no siendo repaso → no se toca `study`.
  - *Código oculto inicial:* la respuesta de sesión no tiene campo de código
    y al abrir un repaso `revisionId` es nulo (fijado por regresión). La vista
    de repaso ignora el borrador inicial (`draft.ts`, namespace separado) y
    no ofrece restaurar ni historial del tutor. Limitación: el detalle
    `GET /problems/{id}` sigue transportando `drafts` en la respuesta aunque
    la UI no los muestre; excluirlos exigiría un contrato nuevo para la vista
    de repaso (alcance R-303), fuera de este incremento.
  - *Vencimiento:* `study.review_at <= CURRENT_DATE` ya ordenaba y filtraba
    (`due`, `reviewDue`), pero el dashboard no exponía la fecha almacenada.
- **Defectos corregidos (mínimos):**
  1. El cierre aceptaba código vacío o solo espacios: en repaso creaba una
     revisión vacía y cerraba; en sesión ordinaria sustituía al borrador por
     una revisión vacía. Ahora el blanco se trata como ausente (repaso:
     `400` con el mensaje existente y la sesión sigue abierta; ordinaria:
     borrador guardado si lo hay, ninguna revisión si no).
  2. `Challenge` (dashboard `resume`/`reviews`) no exponía `review_at`.
     Campo aditivo `reviewAt` con la fecha ya almacenada; sin cambios de
     intervalos, vencimiento ni frontend (el tipo TS ignora el campo extra).
- **RED → GREEN** (`SessionsReviewTest`, 7 pruebas, PostgreSQL 17 desechable):
  primera ejecución 6 pruebas con exactamente 2 fallos (cierre de repaso con
  código en blanco no rechazado; revisión vacía en vez del borrador); tras el
  arreglo, 6/6. Después se añadió `dashboardReviewsExposeStoredDueDate`
  (RED: `reviewAt()` inexistente) y con el campo aditivo, 7/7. La clase fija
  además, como caracterización: inicio de repaso sin revisión anterior
  expuesta, `404` preciso al cerrar sesión inexistente, reflexión corta que
  cierra y queda `REFLECTION_TOO_SHORT` en `pedagogia-v1` con observación
  R-601 de longitud 5, y doble cierre que mantiene exactamente una
  observación, su revisión y `review_at` sin cambios.
- Comandos reales en `backend/`: `./mvnw -B test -Dtest=SessionsReviewTest`
  → **7 pruebas, 0 fallos**; `./mvnw -B test` (batería completa) →
  **196 pruebas, 0 fallos ni errores**. Sin recorrido de navegador (sin
  cambios visuales ni de consumo frontend) y sin runner real (la semántica
  verificada es de persistencia/contrato).
- Limitaciones: sin TTL de sesiones abiertas; el detalle sigue transportando
  borradores en modo repaso (ver inventario); la fecha de vencimiento se
  expone en el contrato pero la vista actual no la pinta (R-303/R-509).
  Pendiente de integración; no se declara HECHA.

### Observaciones de 30 días y comparación compatible (R-504)

- **7 de diciembre de 2026**, rama `test/r-504-observaciones-30-dias`, base
  `462f05e` (F-013/F-015, INV-06/13): 29 pruebas Maven, 16 nuevas en
  `ObservationsTest` con PostgreSQL 17 y Flyway V1–V6. Se comprobó el mínimo de
  dos revisiones distintas en 30 días, agrupación entre pruebas del mismo reto
  y deduplicación, categorías descartadas, formato (espacios y salto final),
  tiempos/memoria/salida, referencias a revisión, problema y fecha, máximo de
  cinco intentos y confianza baja. Se excluyeron los fallos de infraestructura
  y las pruebas propuestas sin oráculo; un error de compilación en una prueba
  personal puede aportar un indicio sin necesitar salida esperada.
- **10 de diciembre de 2026**, desde `6f50bd5`: RED/GREEN por
  `GET /api/v1/dashboard` en Spring con PostgreSQL 17 desechable. Para una
  transición `DIFFERENT` → `MATCH`, `week.corrections` pasó de 1 a 0 con
  comparadores distintos y permaneció en 1 con condiciones compatibles.
  La regresión de `ObservationsTest` verifica también fuente, perfil, prueba,
  fechas de 7/30 días (límite estricto), contenido, reintentos, cancelación,
  fallo parcial, truncamiento, infraestructura y veredicto oficial separado.
  La revisión independiente detectó otro falso positivo: ejecutar dos veces
  código idéntico crea revisiones distintas y antes bastaba para mostrar un
  patrón. La regresión usa `Runs.start`, inyecta resultados del compilador en
  PostgreSQL y comprueba que la segunda ejecución solo aporta evidencia si
  cambia el código para ese reto y lenguaje.
  Las ejecuciones son sintéticas; la verificación del runner real consta en R-110.

### Auditoría M0 del 5 de diciembre de 2026

Árbol de trabajo `feat/auditoria-general`, base `e4974b0`, con cambios previos de documentación, marca, `App.tsx` y CSS. Linux x86-64 6.17.0-41, JDK de servicio 25.0.3, Spring Boot 3.5.16, PostgreSQL 17.12, Python 3.13.7, Bubblewrap 0.11.0, Node 24.21.0, npm 11.19.0. Maven Wrapper, npm con lockfile y Flyway V1–V5. Sin script de lint ni workflow de GitHub Actions en el árbol inspeccionado.

| Comando / criterio | Resultado observado |
|---|---|
| `(cd backend && ./mvnw test)` | 7/7 unitarias: comparación (3), importación con archivos sintéticos (2) y categorías (2). |
| `npm --prefix frontend run build` | Tipos y build correctos. Bundle principal 82,65 kB gzip; chunk del editor 129,27 kB gzip. No son mediciones de latencia. |
| `python3 runner/server.py --check` | Compilación y ejecución reales de Java 17.0.19 `--release 7`, GCC/G++ 15.2.0 (C17/C++11). |
| `curl -fsS http://127.0.0.1:8741/api/v1/catalog/coverage` | Instancia existente: 22 títulos, 22 fichas importadas, 22 con muestra actual, 10 revisadas, 0 con índice temático cargado. En volúmenes 1–6, fichas con muestra: 5, 6, 7, 1, 1, 2; revisadas de la selección inicial: 4, 2, 1, 0, 1, 2 (agregación de `problem`, fuente vigente y pruebas). Sin consulta al sitio remoto. |
| `RETOLAB_E2E_URL=http://127.0.0.1:5174 npm --prefix frontend run test:e2e -- --grep-invert 'fuera de la selección\|sin categoría oficial' --output=/tmp/opencode/algora-m0-pw-1653` | 10/10 seleccionadas de 12 (28,3 s), incluidas las cuatro de `audit-regressions.spec.ts`. Dos requieren #212 y #776, ausentes de la selección. Chromium, API, PostgreSQL y runner reales; el caso offline intercepta el PUT y recupera contra PostgreSQL. |
| Playwright, claro y oscuro, 360/768/1024/1440/1920 × 900 | Inicio, Catálogo, Plan, Progreso, Ajustes y reto #116: `scrollWidth` no supera el viewport. Capturas del reto en `/tmp/opencode/algora-m0-visual-1653/` (locales, temporales); inspección móvil oscura y escritorio claro. La suite también ejercitó flechas y foco a 390 px. Sin certificación de contraste, zoom ni lector de pantalla. |
| `python3 scripts/verificar.py --url http://127.0.0.1:8744 --base-desechable --solo-fallo-ejecutor` | Con el runner de prueba detenido, trabajo `FAILED`, sin resultado de muestra y con el código exacto de la revisión. |

Para navegador y copias se creó una base nueva con `docker compose exec -T db createdb -U retolab algora_m0_20261205_1653`. Se usaron `RETOLAB_LOAD_SAMPLES=false`, API 8744 y runner 8745. `scripts/dev` llegó al backend pero Vite rechazó un segundo servidor de desarrollo sobre el mismo proyecto. Desde `frontend/` se sirvió el build con `RETOLAB_API_PORT=8744 node node_modules/vite/bin/vite.js preview --host 127.0.0.1 --port 5174 --strictPort`. Solo se trasladaron fuentes públicas vigentes y muestras `PUBLIC` de la selección inicial. El plan, borradores y notas de prueba fueron sintéticos. Se retiraron los procesos y la base de esta campaña.

#### Matriz requisito–evidencia del corte

| Requisitos | Contrastado con el código y las pruebas actuales | Aceptación aún abierta |
|---|---|---|
| F-001/002 | `App`, `CatalogScreen`, `Catalog`: navegación, filtros combinados, regreso con filtros y cobertura local. | Catálogo ampliado; modo sin pistas y navegación degradada completos. |
| F-003 | `Importer`: conserva muestra anterior si desaparece el enlace al ZIP; unitarias de archivo incompleto. | E2E-05 con origen real, fallo parcial e idempotencia. |
| F-004/005 | `CodeEditor`, `languages`, `practica.spec.ts`: cambio de lenguaje, tres ejecuciones, recuperación y descarga C++. | Cuatro esquemas por lenguaje; teclado completo. |
| F-006/007 | `draft.ts`, `Practice`: recarga tras PUT fallido, persistencia por lenguaje y notas; V4 fija la clave `(problem_id, language)`. | Dos pestañas sobre el **mismo borrador**, acuse retrasado y restauración concurrente. El conflicto de plan probado no es prueba de conflicto de código. |
| F-008/009/010 | `Runs.start/work/evaluate`, `Comparison` y runner: pruebas identificadas, `lf-exacto-v1`, diferencias Unicode y de espacio, diagnóstico G++, éxito en tres perfiles y fallo de servicio. | Resultados parciales, cancelación, límites y limpieza con descendientes. El perfil se obtiene al desencolar, después de la transacción inicial. |
| F-011 | `official_result` referencia revisión y problema; superar #595 no creó un veredicto oficial. | Repetir AC manual de A seguido de fallo de B (E2E-04). |
| F-012/016 | `Tutor`, `AIProvider`, `PracticePanels`, `workspace.preferences_version`: pista sin IA; revocación y rechazo del cambio obsoleto. | Cancelación, cuota, respuesta inválida, consentimiento por destino y diff obsoleto de extremo a extremo. Sin proveedor de inferencia en esta campaña. |
| F-013/014/015 | `Learning`: cierre del repaso con el código y lenguaje de su editor comprobado. Reglas de 60/30 días y clasificación revisada en código. | **F-014 falla por inspección:** `evidenceSessions` descarta las fechas al seleccionar IDs distintos y `skill` cruza conjuntos. Un repaso anterior puede contar para consolidación. Falta fixture cronológica E2E-08. Ventanas, descartes y calidad de sugerencias pendientes. |
| F-017 | `Backup`, `Db.replace`: pruebas reales de formato 2, adaptación v1, rechazo con borradores, rollback por FK, permiso desactivado y generación antigua. | **Falla el rechazo si solo existe un plan personal**, como se detalla a continuación. |

#### R-107: pérdida de un plan en la restauración

Secuencia reproducida en PostgreSQL desechable, con las cabeceras de escritura de `docs/arquitectura.md`:

1. En un espacio recién inicializado, exportar `GET /backup` y leer generación y versión de preferencias con `GET /workspace`.
2. Guardar un objetivo no vacío mediante `PUT /workspace/preferences`. Volver a leerlo para verificar la confirmación. No crear sesiones, notas ni borradores.
3. Enviar la copia inicial a `POST /backup`. **Esperado:** `409`, mismo objetivo y generación. **Observado:** restauración aceptada, nueva generación y objetivo vacío. `Backup.restore` comprueba filas personales y pruebas no públicas; el objetivo solo reside en `workspace.settings`. `scripts/verificar.py:api_flow` tampoco detecta este destino.
4. Con la generación anterior, un PUT de borrador fue rechazado con `409 espacio_cambiado`. En destino vacío, una copia con borrador referenciando un problema inexistente produjo `409`; generación y filas originales del catálogo se conservaron.
5. Tras los recorridos de navegador se rechazó restaurar sobre borradores existentes. En destino vaciado explícitamente, v2 recuperó los códigos y lenguajes de 5 borradores y 6 revisiones. Un fixture v1 derivado, sin columnas de lenguaje y con un único borrador por reto, recuperó 2 borradores y 6 revisiones como Java. Ambos conservaron el objetivo de la copia y forzaron `allowAi=false`. El fixture v1 no es un archivo personal histórico.

**Aceptación del siguiente incremento:** comprobar las preferencias personales del destino dentro de la transacción exclusiva existente, antes de sustituirlo. Alinear la precondición del verificador, probar preferencias por defecto frente a plan personalizado y conservar el rechazo sin mutación. Repetir los cinco escenarios anteriores y una escritura concurrente de preferencias. No requiere migración ni cambio de formato.

**Invariantes:** INV-14 falla en la condición de destino vacío; INV-09 sí rechazó el cliente antiguo. INV-01/02/03/04/08/15 tienen evidencia de implementación e histórica, con cobertura actual parcial de separación de lenguajes y revisiones. INV-05/06/07/13 tienen controles localizados pero faltan pruebas actuales integrales de elegibilidad, importación y fallos. INV-10/11 requieren pruebas con proveedor y respuestas tardías; INV-12 tiene probes reales y fallo cerrado ante servicio ausente, no certificación del host.

**Herramientas y revisión:** skill `opencode` para contrastar el descubrimiento real. Sin `.opencode/skills/` ni comando Impeccable en el proyecto; ninguna de las nueve skills del protocolo fue ofrecida por la sesión. Se revisaron sus áreas con fuentes, pruebas y herramientas locales. `report` no corresponde a una incidencia de Algora. Roles anunciados: `explore` y `general`; `general` revisó los criterios de restauración de forma conceptual, sin archivos, código ni datos.

### Cierre de la línea base M0 (R-003 y R-007)

- 6 de diciembre de 2026. Base `63808c8`. El [corte M0](#auditoría-m0-del-5-de-diciembre-de-2026)
  conserva la matriz de requisitos y hallazgos, las diferencias documentales,
  el contraste de CodeMirror y la ejecución histórica en tres lenguajes. El P0
  de restauración quedó integrado en la [PR #7](https://github.com/ifonlob/Algora/pull/7).
- `scripts/task check`: 13 pruebas Maven, tipos, build y sintaxis. En Chromium,
  con Spring y PostgreSQL 17.10 nuevos, pasaron los cuatro casos de catálogo
  (incluidos los dos que faltaban en M0) y los dos de práctica sin runner:
  foco de teclado móvil y recuperación tras abortar el PUT de borrador.
  `scripts/ci/browser.sh` incorpora estos dos recorridos con `@sin-runner`,
  sin cambiar las aserciones. No se repitió la certificación de los perfiles.
- `/api/v1/catalog/coverage` devolvió **24** títulos, **0** fichas importadas,
  **0** con muestra y **10** clasificaciones revisadas: base desechable con
  carga de muestras desactivada, semilla y dos filas de `catalog-fixture.sql`.
  No es un recuento en vivo de Acepta el Reto ni sustituye los de la campaña anterior.
- R-003 y R-007 cierran la línea base de inventario y verificación, no todos
  los requisitos del producto. No se cierra M1 ni se declara verificado R-104.
  No hubo importaciones externas, runner real nuevo, ni datos del cuaderno.

### Integración documental de skills del 5 de diciembre de 2026

- **Revisión:** `feat/auditoria-general`, base `e4974b0`, árbol con modificaciones previas y archivos locales sin seguimiento. Entorno Linux x86-64 6.17.0-41, OpenCode 2.4.5. Alcance de proceso: R-Q06, reproducibilidad y mantenibilidad (NF-007/NF-009); los requisitos e invariantes del producto no cambiaron.
- **Comprobaciones:** `opencode --version`, `opencode debug paths`, `opencode debug config`, `opencode debug agents`, `find .opencode/skills .agents/skills -name SKILL.md` y consulta del [listado nativo por ubicación](skills.md#instalación-recuperación-y-comprobación). Se inspeccionaron los `SKILL.md` mediante la herramienta `skill`: las 23 del proyecto cargaron desde la ruta esperada; `opencode` y `report` también cargaron. `browser` quedó registrado sin permiso de carga. Para planificación y cierre se aplicaron `writing-plans` y `verification-before-completion`, adaptadas al alcance documental.
- **Verificación actual:** `python3 /tmp/opencode/algora-docs-before.DlN94n/check.py` y `git diff --check`. Se comprobaron destinos y anclas locales, IDs, coincidencia de la matriz con la API y los manifiestos, 14 huellas de las skills adicionales y SHA-256 de las guías web. Se compararon requisitos, invariantes, filas del roadmap, reglas de seguridad, resultados históricos y diff funcional/índice con la copia inicial. La comprobación y copia se guardaron en un directorio temporal local; los pasos de descubrimiento y reproducción quedan en [docs/skills.md](skills.md).
- **Inspección y límites:** código, manifiestos, configuración y CI se revisaron sin ejecutar Algora, restauraciones, pruebas del runner, navegador E2E, llamadas de inferencia ni instalación. No se verificaron los hashes de directorio del instalador original ni se ejecutó el comando de Impeccable. No se detectaron regresiones documentales en las comprobaciones realizadas; se conservan los hallazgos funcionales previos, en particular R-107 y R-503. No se cambia el estado de ninguna tarea funcional.

### Identificación de proveedor y claves del tutor

- **Corte:** 5 de diciembre de 2026, rama `feature/r-401-claves-tutor`, base `8e68c82`. R-401, F-012/F-016, E2E-07 e INV-10/11/14. Linux, navegador Chromium y PostgreSQL 17 desechable.
- **Comprobaciones locales:** `scripts/task check`: 10 unitarias, compilación TypeScript/Vite y comprobaciones estáticas del runner. `npm --prefix frontend run test:e2e -- tests/ci-tutor.spec.ts`: 2/2 con la API real, migraciones V1–V6 y base nueva. La prueba nueva comprobó agregar y retirar una clave sintética de NVIDIA, ausencia en metadatos/copias y rechazo de una escritura y un consentimiento obsoletos. En Chromium se comprobaron campo enmascarado y ausencia de desbordamiento en claro y oscuro a 360, 768 y 1440 px.
- **Proveedor HTTP simulado:** una consulta avanzada terminó con JSON válido; se comprobó el encabezado de autenticación y su ausencia en el contexto. Una segunda quedó esperando respuesta mientras se cambió la clave: la API marcó la consulta cancelada, no la redirigió y la copia no incluyó claves ni la versión efímera. Una prueba unitaria rechazó además una respuesta estructurada que repetía la credencial.
- **Revisión:** la revisión independiente de privacidad señaló la posible repetición de la clave en una respuesta y la carrera entre cambio de proveedor y cierre de consulta. Se corrigieron con rechazo explícito en el adaptador y cancelación de trabajos activos bajo el mismo bloqueo usado al aceptar consultas. Se mantuvo la validación de rutas previa y se refrescan los servicios cuando una pestaña conserva una configuración retirada.
- **Pendiente:** probar el endpoint alojado de NVIDIA con una clave autorizada y un modelo de salida estructurada; el doble HTTP no acredita esa compatibilidad, la cuota ni la calidad pedagógica. R-401 permanece **EN CURSO**.

### Atribución de una ejecución tardía (R-104)

- 6 de diciembre de 2026, base `323c6b6`. F-007–010, INV-02/03 y tramo de
  ejecución de E2E-04. Complementa el recorrido histórico E-04 con runner
  real; no modifica el backend, el ejecutor ni el esquema.
- PostgreSQL 17 desechable y API real: el doble HTTP del runner retiene la
  respuesta hasta que se observa `RUNNING`, se guarda un nuevo borrador
  Java, otro en C y una versión nueva de una prueba personal. El código
  enviado no coincide con ninguno de los borradores. La API solo permite añadir otra
  prueba con otro ID; no se mutan versiones históricas mediante SQL.
- El backend recibe y registra resultados para la revisión Java original,
  el contenido y orden originales de las dos pruebas, el comparador
  `lf-exacto-v1` (acepta CRLF, conserva espacios) y el perfil suministrado
  al desencolar, aunque el doble anuncie otro antes de terminar. La revisión
  independiente motivó estas aserciones. Se comprueba también
  el código que recibió el runner, la entrada de historial y que se conservan
  ambos borradores posteriores. `scripts/ci/run_snapshot.py` se ejecuta en el
  banco aislado de CI; no acredita compilación real ni aislamiento.
- Maven: 13 pruebas aprobadas. Comparación de resultados parciales y
  atribución de veredictos oficiales ante fallos locales quedan en R-110.

### Auditoría aislamiento runner (R-101)

- 7 de diciembre de 2026, rama `test/r-101-aislamiento-runner`, base `462f05e`. F-010, NF-002, INV-12.
- Script `scripts/ci/verify_runner_isolation.py` ejecutado contra runner real (`runner/server.py`) en host Linux con Bubblewrap 0.11, systemd user session, cgroups v2 (controladores: cpuset, cpu, io, memory, hugetlb, pids, rdma, misc, dmem).
- Pruebas superadas (10):
  1. Prerrequisitos: bwrap, systemd-run, systemctl, cgroups v2, usuario no-root, XDG_RUNTIME_DIR, JDK 17.
  2. Ejecución básica JAVA/C/CPP: probes reales superados, perfiles anunciados solo tras verificación.
  3. Ausencia de acceso a red: ConnectException desde sandbox Java.
  4. Ausencia de acceso a FS host: lectura /etc/passwd bloqueada (COMPILE_ERROR por classpath restringido).
  5. Timeout compilación: bucle infinito en inicialización estática → COMPILE_ERROR/TIME_LIMIT.
  6. Timeout ejecución: bucle infinito → TIME_LIMIT en fase RUNNING (wallMs ~2500).
  7. Límite de salida: 100K líneas → OUTPUT_LIMIT aplicado.
  8. Límite memoria: asignación ~500MB → RUNTIME_ERROR (OOM kill detectado via cgroups memory.events).
  9. Cancelación HTTP + SIGTERM: trabajo en RUNNING → CANCELED, unidad systemd detenida.
  10. Limpieza: sin unidades systemd huérfanas, sin directorios temporales persistentes.
- Fallo cerrado verificado: perfiles solo se anuncian si sandbox.verify() supera probes reales.
- Maven: 53 pruebas aprobadas (sin cambios en backend). Runner probado de forma independiente.
- Pendiente: integración en banco CI con PostgreSQL desechable y pruebas E2E de navegador con runner real.

### Verificar perfiles Java, C, C++, límites y probes (R-102)

- 7 de diciembre de 2026, rama `test/r-102-perfiles-limites`, base `462f05e`. F-010, NF-002, INV-12.
- Script `scripts/ci/verify_runner_profiles.py` ejecutado contra runner real en host Linux.
- Pruebas superadas (20):
  1. Estructura de perfiles: engine, compiler, file, memoryMib, compileSeconds, wallSeconds, outputBytes, tasks, cpu.
  2. Java: probe real (javac --release 7), ejecución básica, error compilación detectado.
  3. C: probe real (gcc -std=c17 -O2 -lm), ejecución básica, error compilación detectado.
  4. C++: probe real (g++ -std=c++11 -O2), ejecución básica, error compilación detectado.
  5. TIME_LIMIT: bucle infinito → TIME_LIMIT en fase RUNNING (wallMs ~2500).
  6. MEMORY_LIMIT: asignación ~500MB → RUNTIME_ERROR (OOM detectado via cgroups).
  7. OUTPUT_LIMIT: 100K líneas → OUTPUT_LIMIT aplicado.
  8. Diagnósticos: NullPointerException en Java, segfault en C → RUNTIME_ERROR con trazas.
  9. Fallo cerrado: perfiles solo anunciados si probes reales superados.
- Maven: 53 pruebas aprobadas (sin cambios en backend).
- Pendiente: integración en banco CI con PostgreSQL desechable y pruebas E2E de navegador.

### Cancelación, bucles, salida excesiva, descendientes y limpieza (R-103)

- 7 de diciembre de 2026, rama `test/r-103-cancelacion-limites`, base `462f05e`. F-010, NF-002, INV-12.
- Script `scripts/ci/verify_runner_cancellation.py` ejecutado contra runner real en host Linux.
- Pruebas superadas (8):
  1. Rechazo por runner ocupado (429) cuando WORKER_JOBS=1.
  2. Cancelación HTTP de trabajo en RUNNING → CANCELED.
  3. TIME_LIMIT para bucles infinitos (~2500ms).
  4. OUTPUT_LIMIT para salida excesiva.
  5. Límite memoria: asignación ~500MB → RUNTIME_ERROR (OOM).
  6. Diagnósticos: NullPointerException en Java, segfault en C → RUNTIME_ERROR.
  7. Limpieza tras cancelación múltiple: sin unidades systemd huérfanas.
  8. Recuperación tras reinicio: runner listo sin trabajos huérfanos.
- Nota: WORKER_JOBS=1 en runner; queue de trabajos gestionada por backend (BD).
- Maven: 53 pruebas aprobadas (sin cambios en backend).
- Pendiente: integración en banco CI con PostgreSQL desechable y pruebas E2E de navegador.

### Reinicio de trabajos y registros operativos (R-111)

- 10 de diciembre de 2026, `fix/r-111-recuperacion-trabajos` desde `b7e7683`
  (R-103 y R-104 integradas). F-009/010/012, NF-002/003/012,
  INV-02/03/10/12/13; escenarios de E2E-04/06/07.
- **RED:** antes de la reconciliación, en `ApplicationStartedEvent` una
  ejecución persistida seguía `COMPILING`, aunque los trabajadores ya podían
  arrancar. Con `SIGKILL` del runner, el temporal de un intento sobrevivía al
  siguiente arranque. La cancelación normal y `SIGTERM` ya retiraban recursos.
- **GREEN, PostgreSQL 17.12 y Flyway V1–V6:** `JobRecoveryTest` arranca dos
  contextos Spring sobre la misma base desechable. Verifica fallo o cancelación
  antes de procesar trabajo, ejecución terminal intacta, revisión/prueba/perfil/
  comparador y resultado parcial conservados, caducidad de cola,
  reencolado de importación con el mismo ID y fallo de ambas consultas remotas
  sin reenviarlas. El fixture de importación evita peticiones externas.
- **GREEN, runner real:** `python3 scripts/verify-sandbox.py`, Bubblewrap 0.11,
  systemd de usuario 257.9 y cgroups v2. Probes reales de Java, C y C++;
  cancelación, `SIGTERM` y `SIGKILL` con un programa C sintético. Se comprueba
  la retirada de los dos PID observados, cgroup, unidad y temporal antes de
  aceptar una ejecución nueva. La prueba usa un directorio de trabajo
  desechable y conserva un temporal del mismo intento bajo otro puerto.
  En una comprobación separada con dobles de `systemctl`, los fallos de
  `show`, `stop` y de adquisición del bloqueo impidieron anunciar perfiles
  y dejaron el temporal para un arranque posterior.
- **Integración local sin dobles:** API Spring sobre otra base PostgreSQL 17
  desechable y runner real en loopback. `SIGKILL` del backend con Java en
  `RUNNING` y otro trabajo en `QUEUED`; tras arrancar contra la misma base,
  el primero refleja fallo de reinicio con el código de su revisión intacto
  y el segundo alcanza `DONE`/`MATCH`. Archivos prellenados junto al umbral
  produjeron archivos rotados; los registros activos no contenían el código,
  la entrada ni las credenciales sintéticas.
- `scripts/task check`: 87 pruebas Maven, compilación web y sintaxis.
  La revisión independiente comprobó la atribución por puerto de las
  unidades, el directorio desechable y la separación de los registros
  legados. R-111 sigue EN CURSO hasta su integración.

### Cronología de repasos (R-503)

- 6 de diciembre de 2026, `fix/r-503-cronologia-repasos` desde `7a7bece`.
  F-014, E2E-08 (regla del dashboard), INV-06/13. API Spring real con
  Flyway V1–V6 y PostgreSQL 17.10 desechable. Sin datos personales ni runner.
- RED: `scripts/ci/learning-chronology.sh` observó `Consolidación observada`
  y un reto repasado al insertar un repaso de hace 10 días antes de las
  prácticas de hace 5 y 4 días. Se esperaba `Aplicación autónoma` y ningún
  reto repasado elegible.
- GREEN: 11 escenarios por `GET /api/v1/dashboard`, incluidos empate exacto,
  solapamiento, inserción permutada, deduplicación de repasos y prácticas,
  evidencia fuera de la ventana, clasificación no revisada para la fuente
  vigente y fallo de infraestructura. Se verifican nivel e IDs de soporte.
  `scripts/task check`: 13 pruebas Maven, tipos, build y sintaxis sin fallos.
- El escenario se añade al banco PostgreSQL de CI. No cambia el esquema ni
  el formato de copia; no acredita trazabilidad versionada (R-505/R-601).
- La revisión independiente no detectó cambios indebidos de elegibilidad.
  Para evitar escrituras accidentales, solo el banco que comprueba el esquema
  vacío en una red aislada carga el SQL en CI; el script de aserciones solo
  lee JSON de la entrada estándar. La repetición local, sobre otra base
  PostgreSQL 17.10 nueva, pasó 12 escenarios: se añadió el repaso posterior
  a la práctica de otro reto, pero anterior a la de su propio reto. El caso
  de clasificación cubre una revisión desactualizada y el de infraestructura
  la exclusión del repaso, no una auditoría de observaciones de 30 días (R-504).

### Restauración de revisión, respaldo local y recuperación (R-106)

- 7 de diciembre de 2026, rama `test/r-106-restauracion-respaldo`, base `462f05e`. F-006–007, INV-02, INV-08, INV-14.
- 15 pruebas de integración con PostgreSQL 17 real (Testcontainers) y Flyway V1–V6:
  1. Restaurar revisión crea nueva revisión tipo RESTORE y actualiza borrador.
  2. Restaurar preserva borradores de otros lenguajes.
  3. Conflicto detectado por version mismatch (409 `borrador_en_conflicto`).
  4. Restaurar revisión inexistente falla con 404.
  5. Exportación de backup incluye todos los datos (drafts, revisions, studies, tests).
  6. Exportación excluye secretos y credenciales.
  4. Restauración requiere workspace vacío (409 `conflicto`).
  8. Compatibilidad formato v1 (drafts sin language → se recuperan como Java).
  9. Condición de carrera concurrente restore + save.
  10. Recuperación tras caída de API preserva borradores.
  11. Recuperación de respaldo local tras fallo de red.
  12. Exportación incluye preferencias del workspace.
  13. Exportación incluye catálogo y fuentes.
  14. Exportación incluye historial de ejecuciones.
  15. Rollback en datos inválidos en backup.
- Maven: 28 pruebas totales (15 nuevas + 13 previas) aprobadas.
- Pendiente: pruebas E2E en navegador con dos pestañas, acuses fuera de orden, recuperación tras corte de red.
- Comprobación adicional del 10-12-2026 (R-105/R-106): Chromium, Spring
  y PostgreSQL 17 desechable. Se retrasó el acuse de un PUT Java confirmado
  mientras se editaba otra versión Java y se guardaba C. El acuse tardío
  no sobrescribió ninguno; la segunda pestaña obsoleta mostró conflicto
  y conservó su edición. Restaurar desde el historial creó una revisión
  nueva con `restoredFrom` y conservó el borrador C. El recorrido de
  respaldo y recarga tras corte de guardado está en `practica.spec.ts`.

### Protección del plan durante la restauración (R-107)

- 6 de diciembre de 2026, `fix/r-107-proteger-plan-personal` desde `5ebbe7a`.
  F-013/F-017, NF-003, INV-09/14 y escenarios de API de E2E-03/09.
- RED: contra la base del cambio, `POST /backup` devolvió `200` al tener
  únicamente un objetivo guardado; se esperaba `409`. GREEN: se probaron
  por separado objetivo, tiempo, conceptos, intervalos, descartes y permiso
  de tutor; tras el `409` se conservaron valores, versión y generación.
- Integración local: PostgreSQL 17.10 nuevo, Flyway V1–V6 y API de Spring,
  solo datos sintéticos. Se ejecutaron los escenarios de
  `scripts/ci/persistence.py` mediante un arnés local con puertos propios
  y generación contrastada con SQL. Con dos peticiones en espera bajo un
  bloqueo observado en `pg_stat_activity`, se comprobaron ambos órdenes
  (plan primero y restauración primero). Pasaron v1 sintética, v2, rollback
  por referencia inválida, recuperación del plan de la copia sin permiso
  remoto y rechazo de escrituras de generaciones anteriores.
- `scripts/task check`: 13 unitarias Maven, tipos, build y sintaxis.
  Chromium: 10/10 en `audit-regressions.spec.ts`, `catalogo.spec.ts` y
  `ci-tutor.spec.ts` sobre la API y PostgreSQL desechables; el proveedor
  de las pruebas de tutor es controlado. Sin ejecución de código del
  estudiante. La revisión independiente comprobó el bloqueo y la
  compatibilidad. Queda fuera de este caso una ficha `personal_only` sin
  fila `study`, combinación no creada por el alta normal de fichas.

### Contexto y consentimiento del tutor (R-109)

- 10 de diciembre de 2026, `fix/r-109-contexto-privado-tutor` desde `462f05e`.
  F-012/F-016, INV-10/11, E2E-07 (consentimiento, contexto y diff).
- RED: `TutorTest` capturó que la consulta enviaba el enunciado privado con
  fuente vigente o cambiada y que una ejecución histórica se ligaba a la
  fuente nueva. GREEN: conserva la fuente de la ejecución y solo adjunta
  ficha y muestra públicas si la fuente coincide con la capturada.
- API Spring, PostgreSQL 17 desechable y doble HTTP del proveedor en loopback:
  se comprobaron el rechazo sin confirmación y sin permiso de solución
  completa, el contenido exacto del contexto, la revisión de la respuesta y la
  revocación durante la consulta de modelos, sin petición de inferencia tardía.
- El caso histórico usó dos fuentes distintas: el adjunto conservó la fuente
  y entrada antiguas, y la consulta desde el editor usó la ficha y muestra
  nuevas. Se comprobó que ni las notas ni el enunciado privado ni el objetivo
  del plan entraron en la petición.
- Chromium: aplicación deshabilitada tras editar (390 px) o tras cambiar de
  Java a C (1440 px). `ci-tutor.spec.ts` (3 pruebas) reproduce y verifica que
  cambiar el adjunto exige confirmar de nuevo, también durante su carga;
  la prueba controla la respuesta HTTP sin ejecutar código. La revisión
  independiente motivó las regresiones de fuente y confirmación del adjunto
  y comprobó el diff corregido.
- `scripts/task check`: 16 pruebas Maven, tipos, build y sintaxis. No se
  usaron proveedores externos ni datos personales. La
  campaña de cuotas, latencia y respuestas del proveedor sigue en R-405.

### Lotes revisables de muestras (R-204)

- 11 de diciembre de 2026, `feature/r-204-lotes-muestras` desde `2cf3184`.
  F-002/F-003/F-008, NF-003, INV-03/06/07, E2E-05. Migración V9 aditiva
  (`BATCH` + `batch_ids` en `import_job`); sin cambios en la copia v3.
- `ImporterBatchTest` (5 pruebas) + regresión `ImporterPersistenceTest`
  (5) sobre PostgreSQL 17 real con los dobles DNS/HTTP existentes, sin red
  real: lote mixto (preparada, omitida sin petición, sin muestra, fallo 404
  con conservación intacta de la ficha previa), correspondencia de la
  muestra persistida con la huella vigente, reejecución sin red ni
  duplicados, validaciones sin crear jobs (vacío, 51 ids, duplicados,
  fuera de rango, nulo en la lista), solo omitidas → DONE y un único fallo
  → FAILED. El frontend renderiza `errors` como strings
  (`CatalogScreen`), formato conservado (`#<id> <CODIGO>: <detalle>`).
- Ejecutado por el agente principal el 2026-12-11:
  `./mvnw -B test -Dtest=ImporterBatchTest,ImporterPersistenceTest` →
  10/10, `BUILD SUCCESS` (con el método `importBatch` completado tras la
  interrupción de la sesión de implementación).
- Batería completa en la continuación de la misma rama (2026-12-11):
  `cd backend && ./mvnw -B test` → **151 pruebas, 0 fallos, 0 errores**,
  `BUILD SUCCESS` (incluye `ImporterBatchTest` 5/5 e
  `ImporterPersistenceTest` 5/5 sobre PostgreSQL 17.12 real vía
  Testcontainers, con Flyway V1–V9). `scripts/task check` no se ejecutó en
  este incremento.
- Límites: los ids del lote son explícitos (sin planificación automática);
  no se ejecutó ningún lote contra el catálogo oficial, así que el criterio
  de cierre M2 de lotes con cobertura real sigue abierto en el ROADMAP.
  Skills no disponibles por carga nativa: se continuó con el patrón JDBC y
  los dobles existentes, registrándolo aquí.

### Prototipo BKT en modo sombra (R-602)

- 11 de diciembre de 2026, rama `feature/r-602-bkt` desde `eab518d`
  (apilada sobre R-501/R-204; sin push ni PR: el agente principal conserva
  Git/PR). F-014/F-015, INV-06/13. Skills `property-based-testing` y
  `test-driven-development` cargadas por la herramienta nativa `skill`
  en esta sesión (sin la limitación registrada en R-204). El `pom.xml` no
  declara librería PBT (jqwik/quickcheck): las propiedades se ejercitan
  con bucles de rejilla y un `Random` con semilla fija, sin añadir
  dependencias.
- RED (TDD): `cd backend && ./mvnw -B test -Dtest=BktTest,BktShadowTest`
  falló en compilación por ausencia de `Bkt`/`BktShadow` (funcionalidad
  inexistente), antes de implementar.
- GREEN dirigido, misma orden: **14/14** (`BktTest` 8: vector sintético
  exacto (0.30,0.15,0.20,0.10) → predicción 0.41, acierto 0.709756,
  fallo 0.193220 con tolerancia ≤1e-6; rechazo de parámetros no finitos
  o fuera de [0,1] y de probabilidad cero; rango [0,1] y predicción en
  rango en 3000 secuencias aleatorias con semilla; solo aciertos no
  decreciente con G+S≤1; solo fallos no creciente cuando el primer paso
  desciende —condición explícita, contada—; determinismo del `replay` y
  orden relevante salvo T=0; `BktShadowTest` 6 en PostgreSQL 17.12 real
  vía Testcontainers con Flyway V1–V10: ignora REVIEW y EXCLUDED con
  conteo exacto, orden `(finished_at, session_id)`, snapshot con
  params/política, recompute idéntico tras borrar el snapshot y
  reconstrucción idéntica tras exportar/restaurar v3, endpoint HTTP).
- Regresión completa: `cd backend && ./mvnw -B test` →
  **177 pruebas, 0 fallos, 0 errores, BUILD SUCCESS**.
- Estado «no concluyente» (el exigido por la evaluación de
  learning-engine): no hay calibración con datos reales ni comparación
  contra las reglas vigentes; los parámetros `bkt-v1` son el vector
  sintético de referencia, etiquetados «sin calibrar». Con la
  elegibilidad v1 (solo resueltos INCLUDED) no existen negativos
  evaluables, así que solo se ejercitan actualizaciones por acierto
  contra datos almacenados. Nada de esto acredita mejora pedagógica;
  queda para R-603/R-610. `scripts/task check` no se ejecutó.
- Corrección tras revisión independiente (mismo día): la lectura ya no
  persiste snapshots con n=0 (ni contamina el listado), el snapshot es
  caché autocorregible al recalcular, la elegibilidad exige además
  `classification_status='REVIEWED'` y concepto no nulo, el listado
  filtra conceptos degenerados y snapshots con `observations=0`, y la
  respuesta sin concepto gana `totalConcepts`/`truncated`. Ancla
  independiente de 3 aciertos por aritmética literal en el test (sin
  `Bkt.replay` como oráculo) y matriz de bordes p∈{0,1}.
  `cd backend && ./mvnw -B test -Dtest=BktTest,BktShadowTest` →
  **17/17**; batería completa `./mvnw -B test` → **180 pruebas,
  0 fallos, BUILD SUCCESS**.

### Señales estáticas léxicas (R-606)

- 11 de diciembre de 2026, rama `feature/r-606-analisis-estatico` desde
  `origin/develop` @`e17756a` (sin push ni PR: el agente principal
  conserva Git/PR). F-013–F-015 en su separación señal/evidencia;
  invariantes de que una señal léxica nunca certifica corrección ni
  dominio y de que ninguna propuesta escribe clasificaciones. Skills
  `property-based-testing` y `test-driven-development` cargadas por la
  herramienta nativa `skill` en esta sesión (disponibles); el `pom.xml`
  no declara librería PBT (jqwik/quickcheck): las propiedades
  (determinismo y monotonicidad al añadir un `for` real) se ejercitan
  con un bucle de 400 snippets con `Random` de semilla fija, sin añadir
  dependencias. Sin parsers externos: análisis léxico propio.
- RED (TDD): `cd backend && ./mvnw -B test -Dtest=StaticSignalsTest`
  falló en compilación por ausencia de `StaticSignals`
  (funcionalidad inexistente), antes de implementar. Dos correcciones
  durante GREEN quedaron registradas en el diff: el conteo de
  `CONSOLE_INPUT` en Java cuenta tipo y constructor (`Scanner` ×2 en
  el snippet canónico), y el test de endpoint no confunde el campo
  `code` de una señal con el código fuente.
- Dirigido: `./mvnw -B test -Dtest=StaticSignalsTest,StaticSignalsEndpointTest`
  → **13/13, BUILD SUCCESS**: positivos por lenguaje (Java/C/C++:
  bucles, condicionales, consola propia, recursión directa con `main`
  aparte, Map/Set/List, arrays sin contar indexación, `sort`/`qsort`
  neutro); negativos con patrones en comentarios de línea/bloque y en
  literales de cadena/carácter (incluida `std::cin`/`std::cout` y
  `vector<` en comentarios); recursión indirecta no afirmada; sin
  `main`, llaves desbalanceadas, vacío y `null` sin excepción (señales
  parciales con `braceBalanced=false`); 400 iteraciones de
  determinismo/monotonicidad con semilla fija; toda propuesta con
  `status=propuesta`, concepto canónico de `taxonomia-v1` verificado
  contra `Taxonomy` y sin campos de nivel/confianza en el tipo. El
  endpoint se ejercita sobre PostgreSQL 17 real vía Testcontainers
  (Flyway completo): devuelve señales de la revisión almacenada sin
  código en solicitud ni respuesta y 404 para una revisión de otro reto.
- Regresión completa: `cd backend && ./mvnw -B test` →
  **202 pruebas, 0 fallos, 0 errores, BUILD SUCCESS** (1 min 48 s).
  `scripts/task check` no se ejecutó en este incremento.
- Límites y estado no concluyente: por diseño no se compila ni ejecuta
  el código analizado (ni siquiera se exige que compile), no hay
  resolución de nombres/tipos ni expansión de macros; los falsos
  positivos/negativos conocidos (macros, sobrecarga, lambdas, clases
  anidadas, homonimias, alias) están enumerados en
  [learning-engine](learning-engine.md#señales-estáticas-léxicas-r-606-señales-v1-implementado-en-rama).
  No se midió acuerdo con clasificaciones revisadas ni beneficio
  alguno: la tarea queda EN CURSO en rama y la decisión de
  incorporación es R-607. Sin frontend ni persistencia nueva.
- Corrección tras revisión independiente (mismo día, sin bloqueantes):
  las raw strings C++ con delimitador vacío (`R"(...)"`) o con prefijo
  de codificación (`u8R`, `uR`, `UR`, `LR`) escapaban al descarte y un
  patrón dentro del literal contaba (p. ej. `LOOPS=1` en
  `R"(say "for" while)"`), contradiciendo el javadoc. Ahora se aceptan
  ambos casos distinguiendo el prefijo válido de la cola de un
  identificador ordinario (`varR"(a" for )"` cuenta el `for` tras la
  cadena ordinaria). Tests nuevos: los cinco prefijos con/son sin
  delimitador sin `LOOPS`, cierre correcto con bucle real posterior
  (`LOOPS=1`), negativo `varR`, y casos directos `do…while` = 2
  aciertos, ternario sin `CONDITIONALS` y text block Java sin conteos.
  RED: el test nuevo de raw strings falló antes del arreglo (1 fallo);
  GREEN dirigido `./mvnw -B test -Dtest=StaticSignalsTest,StaticSignalsEndpointTest`
  → **17/17**; batería completa `./mvnw -B test` → **206 pruebas,
  0 fallos, BUILD SUCCESS**. El javadoc ahora enumera los prefijos y
  el delimitador vacío; `learning-engine.md` ya afirmaba el descarte
  genérico y pasa a ser cierto sin cambios.
### Recomendador con razones explícitas (R-507)

- 11 de diciembre de 2026, rama `feature/r-507-recomendador` desde
  `origin/develop` @`e17756a` (incluye R-501/#28, R-502/#30, R-602/#29);
  sin push ni PR: el agente principal conserva Git/PR. F-013–F-015,
  INV-06/13 (sin inventar progreso; sin IA). Skills
  `property-based-testing` y `test-driven-development` cargadas por la
  herramienta `skill` en esta sesión. La implementación llegó sin
  commitear tras un reinicio y se conservó tras auditarla contra ROADMAP
  §8.2: no hubo RED previo para los tests añadidos (fijan por regresión el
  comportamiento ya implementado y pasaron en su primera ejecución); el
  `pom.xml` no gana dependencia PBT.
- Auditoría del borrador: familias `REVIEW`/`REINFORCE`/`NEXT` presentes y
  distinguibles (`family` + `kind` heredado), máximo una por familia y sin
  repetir reto; `REVIEW` toma el vencimiento más antiguo; razones derivadas
  de códigos/factores (`repaso_vencido`, `concepto_objetivo`,
  `dificultad_observada`, `prerrequisitos_practicados`) sin la semilla fija
  «Enteros» anterior; sin candidato auditable la familia se omite (nada de
  marcadores forzados); desempates deterministas (nivel, id). La fórmula
  ponderada experimental de §8.2 no se adopta (queda para R-609).
- `RecommendationsTest` (13 pruebas, PostgreSQL 17.12 real vía
  Testcontainers, Flyway V1–V10, datos sintéticos 907xxx): REVIEW con
  código/evidencia/política, REINFORCE con objetivo + observación sin
  aplicación autónoma, NEXT por prerrequisito taxonómico practicado, NEXT
  ausente sin señal, no clasificado nunca sugerido aunque vencido, objetivo
  alineado REINFORCE→NEXT sin duplicar, orden determinista (dos lecturas
  iguales, máx. 3), autónomo no reforzado, JSON heredado + campos aditivos,
  sin datos → lista vacía, vencido+objetivo solo como REVIEW (sin duplicar
  entre familias), desempate NEXT por nivel e id, y `minutes < 15` excluye
  el nivel 2 de toda familia.
- Ejecutado en esta sesión:
  `cd backend && ./mvnw -B test -Dtest=RecommendationsTest` →
  **13/13, BUILD SUCCESS**; batería completa
  `cd backend && ./mvnw -B test` → **202 pruebas, 0 fallos, 0 errores,
  BUILD SUCCESS** (2 min 1 s). Sin fallos preexistentes observados.
  `scripts/task check` y build de frontend no se ejecutaron en este
  incremento.
- Compatibilidad: los campos nuevos de `Suggestion` y `suggestionPolicy`
  en `Dashboard` son aditivos en JSON; el frontend actual
  (`types.ts`/`CatalogScreen.tsx`) consume solo los campos heredados e
  ignora códigos/factores (el texto `reason` derivado sí se muestra).
  Limitación residual: con cero sugerencias el panel renderiza una lista
  vacía en vez de un texto explícito de «datos insuficientes»; la
  visualización de razones es R-509. Contrato en
  [arquitectura](arquitectura.md#recomendador-explicable-recomendaciones-v2-r-507).
### Evaluación comparada BKT en sombra (R-603)

- 11 de diciembre de 2026, rama `feature/r-603-comparacion-bkt` sobre
  `origin/develop` @`e17756a` (R-602 integrada vía PR #29; sin push ni PR:
  el agente principal conserva Git/PR). F-014/F-015, INV-06/13. Skills
  `property-based-testing` y `test-driven-development` cargadas por la
  herramienta nativa `skill` en esta sesión. El `pom.xml` no declara
  librería PBT (jqwik/quickcheck): las propiedades se ejercitan con un
  `Random` con semilla fija (200 secuencias) y valores extremos a mano,
  sin añadir dependencias (mismo patrón que R-602).
- Auditoría del borrador sin commitear (19/19 dirigidos ya verificados por
  el principal y repetidos aquí): conservados `BktEvaluator`,
  `BktEvaluation`, `BktSynthetic`, el endpoint
  `GET /api/v1/learning/bkt/evaluation`, la elegibilidad compartida
  `BktShadow.ELIGIBLE` (única definición SQL) y los ajustes de
  constructores en pruebas. Corregido tras una prueba nueva en rojo: el
  log loss recortaba la predicción y calculaba `1−(1−ε)`, que en binario
  se desvía 2·10⁻⁴ del `−ln(ε)` documentado con predicciones 0/1; ahora
  recorta la probabilidad del resultado observado. Sin negativos fiables
  en v1, la evaluación sobre datos almacenados es
  `INSUFFICIENT_SUPPORT` aunque n≥30: estado **no concluyente sin datos
  reales**, no una calibración.
- Dirigido: `cd backend && ./mvnw -B test
  -Dtest=BktEvaluatorTest,BktEvaluationTest,BktShadowTest` →
  **21/21** (`BktEvaluatorTest` 9: anti-fuga frente al oráculo con fuga y
  en bucle con semilla, métricas a mano, extremos 0/1 finitos y acotados
  con el recorte, bandas con supresión sin soporte pero recuentos siempre
  visibles, una sola clase nunca soportada, generador sintético
  determinista y sensible a la semilla, modelo mejor que la línea base en
  el conjunto sintético y peor en el perfil plano; `BktEvaluationTest` 4
  en PostgreSQL 17 real vía Testcontainers con Flyway V1–V10: elegibilidad
  exacta —REVIEW/EXCLUDED/provisional fuera de todo conteo—, solo aciertos
  no concluyente con 40 observaciones y sin escritura del snapshot,
  concepto desconocido en estado inicial, endpoint HTTP;
  `BktShadowTest` 8 sin regresión).
- Batería completa: `cd backend && ./mvnw -B test` → **202 pruebas,
  0 fallos, 0 errores, BUILD SUCCESS** (PostgreSQL 17 vía Testcontainers).
  `scripts/task check` no se ejecutó en este incremento.
- Límites: sin datos reales (sintéticos solo en pruebas, nunca
  presentados como calibración), sin intervalo de confianza inventado (la
  incertidumbre v1 son conteos, marca de soporte, dispersión descriptiva
  y `uncertaintyNote`), sin activar BKT en indicadores; la decisión de
  incorporación es R-607 y el simulador completo es R-610.
### Grafo de prerrequisitos consultable (R-506)

- 11 de diciembre de 2026, rama `feature/r-506-grafo-prerrequisitos` desde
  `d4f0b26` (apilada: develop + R-204/R-501/taxonomía/R-602 BKT; sin push ni
  PR: el agente principal conserva Git/PR). F-013–F-015, INV-06/13.
  Skills `property-based-testing` y `test-driven-development` cargadas por la
  herramienta nativa `skill` en esta sesión. El `pom.xml` no declara
  librería PBT (jqwik/quickcheck) y no se añadió ninguna: la propiedad se
  ejercita con un DAG fixture de oráculo literal, invariantes sobre la
  taxonomía real y 120 DAGs generados con `Random` de semilla fija cuyo
  cierre esperado se calcula por expansión hasta punto fijo (método distinto
  del recorrido del servicio), como en R-602.
- Contraste de base: en esta rama R-501 figura EN CURSO y R-502 PENDIENTE en
  el ROADMAP (no «hechas»); por eso este incremento no deriva aristas de
  clasificaciones persistidas. Las únicas aristas son las de la taxonomía,
  tipo `SUGERENCIA_PEDAGOGICA`, versión `taxonomia-v1`; no hay tipo
  `REQUISITO_DECLARADO` y una clasificación en BD (con `prerequisites`
  propios) no crea aristas —probado en PostgreSQL sembrando una ficha con
  `Grafos` como prerrequisito de `Arrays` y comprobando que el grafo
  expuesto es exactamente el de la taxonomía—. Desempate documentado: Kahn
  FIFO por orden de declaración. Sin migración ni persistencia nueva.
- RED (TDD): `cd backend && ./mvnw -B test
  -Dtest=PrerequisiteGraphTest,PrerequisiteGraphDbTest` falló en compilación
  por ausencia de `PrerequisiteGraph`/`WorkspaceApi` cableado (funcionalidad
  inexistente), antes de implementar.
- GREEN dirigido, misma orden: **13/13** (`PrerequisiteGraphTest` 9: orden
  topológico exacto del fixture con el desempate FIFO, validez y
  determinismo entre llamadas sobre la taxonomía real, nodo aislado con
  nivel 0, cierre transitivo literal (e→{a,b,c,d}), dependientes y niveles
  por oráculo manual, aristas exactas, `validateProposedEdges` rechaza ciclo/
  auto-arista/desconocidos del estilo del anexo/duplicadas sin mutar el
  grafo, carga con ciclo o auto-arista rechazada, invariantes en 120 DAGs
  con semilla; `PrerequisiteGraphDbTest` 4 en PostgreSQL 17.12 real vía
  Testcontainers con Flyway V1–V10: grafo = taxonomía (20 nodos, versión,
  sin arista desde la clasificación sembrada), readiness de Arrays con
  `CON_EVIDENCIA` (INCLUDED+AUTONOMOUS en Bucles), `SIN_EVIDENCIA` (solo
  REVIEW + EXCLUDED atribuible en Enteros, 0 elegibles de 2 atribuibles) y
  `SIN_DATOS` (nada en Condicionales, indirecta a distancia 2), resolución
  por id y por nombre, anexo/desconocido/blanco → `Api` 400
  `concepto_no_canonico`, endpoints HTTP de ambos GET con ese 400).
  La evidencia elegible reutiliza la única constante SQL `BktShadow.ELIGIBLE`
  (ahora package-private, sin cambio semántico para BKT).
- No-bloqueo por construcción: `grep PrerequisiteGraph` sobre
  `backend/src/main/java` solo lo encuentra en su clase, en el comentario de
  `BktShadow` y en los dos GET de `WorkspaceApi`; catálogo, plan y selección
  de problemas no lo consultan y esta PR no los toca. Ambas respuestas
  llevan `blocksFreeChoice=false` (probado por HTTP y en servicio).
### Prototipo Elo adaptativo en modo sombra (R-608)

- 11 de diciembre de 2026, rama local `feature/r-608-elo-adaptativo`
  desde `d4f0b26` (apilada sobre develop + R-204/R-501/R-502/BKT R-602;
  PRs #27–#30 abiertas y no tocadas; sin push ni PR: el agente principal
  conserva Git/PR según AGENTS.md §3.1). F-013–F-015, INV-06/13.
  Skills `property-based-testing` y `test-driven-development` cargadas
  por la herramienta nativa `skill` en esta sesión; el `pom.xml` no
  declara librería PBT, así que las propiedades del núcleo se ejercitan
  con bucles de rejilla y `Random` con semilla fija (patrón de
  `BktTest`), sin añadir dependencias.
- RED (TDD): `EloTest` falló en compilación por ausencia de `Elo`
  y `EloShadowTest` por ausencia de `EloShadow`, antes de implementar.
  Incidencia de camino: la primera versión de V11 usó `isfinite(double)`,
  inexistente en PostgreSQL 17 (error Flyway 42883 en el test); se
  sustituyó por comparación con los infinitos de double precision.
- GREEN dirigido: `cd backend && ./mvnw -B -Dtest=EloTest,EloShadowTest test`
  → **20/20** (`EloTest` 12: vector R=D ⇒ E=0.5, victoria +K/2 y derrota
  −K/2; simetría y monotonías en rejilla con semilla; saturación 0/1
  documentada ante diferencias finitas extremas; rechazo de S∉{0,1},
  params no finitos, K≤0 y mapas sin cubrir exactamente 1–5; replay
  determinista con oráculo clásico literal y sensible al orden;
  banda hipótesis inclusiva 0.60–0.80. `EloShadowTest` 8 en PostgreSQL
  17.12 real vía Testcontainers con Flyway V1–V11: solo la primera
  oportunidad por problema actualiza con conteos exactos (2 aplicadas,
  2 posteriores, 2 repases, 1 sin ancla, 1 excluida), ancla congelada
  intacta tras cambiar el nivel revisado a 5, problema sin nivel
  revisado contado «sin ancla» sin filas fantasma (ni ancla ni
  snapshot), snapshot rancio borrado al dejar de aplicar, reconstrucción
  idéntica de rating/conteos/anclas tras exportar/restaurar v3, listado
  truncado a 200 con 201 aplicadas y endpoint HTTP en sombra).
- Regresión completa: `cd backend && ./mvnw -B test` →
  **200 pruebas, 0 fallos, 0 errores, BUILD SUCCESS** (180 de la línea
  base con R-602 + 20 nuevas). Sin frontend ni runner (sin consumo
  visual ni ejecución de soluciones en este incremento).
- Estado «no concluyente sin datos»: K=32, rating inicial 1200 y anclas
  800/1000/1200/1400/1600 son hipótesis iniciales etiquetadas
  `calibrated:false`; monousuario no hay datos poblacionales para
  calibrar ni para validar utilidad/activación (R-610/R-611), así que
  R-608 queda EN CURSO, no HECHA. Riesgo residual documentado: si la
  clasificación revisada de un reto cambia de huella entre el primer
  uso y una restauración, el ancla antigua no es re-derivable desde la
  copia restaurada y esa oportunidad pasa a «sin ancla» en vez de
  aplicar una dificultad equivocada.
- Corrección tras revisión independiente (mismo día, bloqueante
  confirmado): la derivación del ancla aceptaba coincidencia por
  cualquiera de las tres huellas congeladas, pero solo
  `classification_version` (hash del JSON completo, nivel incluido)
  liga el nivel; las huellas de fuente solo ligan el enunciado, así que
  un cambio de nivel entre la captura y el primer uso (o entre copia y
  restore) anclaba perezosamente el nivel actual equivocado para
  siempre. Ahora, si la observación trae `classification_version` se
  exige igualdad con la vigente para derivar (el OR por fuente queda
  solo como fallback sin versión congelada), y la clave de ancla
  prefiere esa `classification_version` para no mezclar niveles bajo
  una misma fuente. Fixtures: las observaciones sembradas que deben
  anclar llevan ahora la versión real expuesto por
  `Catalog.reviewedLevel(...).version()` (antes un literal
  `hash-sintetico-…` que jamás coincidía y anclaba por la vía débil).
  RED: los dos tests nuevos fallaron contra el código anterior
  (anclaban el nivel 5 nuevo); tras la corrección,
  `./mvnw -B -Dtest=EloTest,EloShadowTest test` → **22/22** y batería
  completa `./mvnw -B test` → **202 pruebas, 0 fallos, BUILD SUCCESS**.
  Tests nuevos: cambio de nivel antes del primer uso (misma huella de
  fuente) → `withoutAnchor`, rating inicial, sin fila de ancla; restore
  con cambio solo de nivel → la oportunidad histórica queda
  «sin ancla» (fallo cerrado, nunca la D nueva). Se mantienen verdes el
  cambio tras el primer uso (ancla ya creada se conserva) y la
  reconstrucción idéntica tras restore **sin** cambios de clasificación:
  la afirmación de reconstrucción idéntica queda así cualificada —vale
  si la clasificación revisada no cambió desde la captura— en
  learning-engine y arquitectura.

### Revisión de clasificaciones por lotes (R-502)

- 11 de diciembre de 2026, `feature/r-502-revision-clasificaciones` desde
  `eab518d` (base con R-501 `taxonomia-v1` y R-204). F-002/F-013–F-015,
  INV-03/06/13. Sin migración V10: procedencia en el JSONB `pedagogy`,
  historial en `classification_change` existente; formato de copia v3 intacto.
- RED (TDD): `ClassificationReviewTest` no compilaba por no existir
  `ClassificationReview`. GREEN tras implementar el servicio y los tres
  endpoints (`GET /catalog/classification-candidates`,
  `POST /problems/{id}/classification-review`,
  `POST /catalog/classification-review-batches`).
- `ClassificationReviewTest` (8 pruebas) sobre PostgreSQL 17 real vía
  Testcontainers (Flyway V1–V9) y datos sintéticos desechables, sin red:
  candidatas aplicables (enunciado y por categorías) con revisada vigente,
  obsoleta por enunciado, sin fuente y semilla obsoleta excluidas, orden por
  id y paginación; promoción `PROVISIONAL` desde estimación por enunciado con
  procedencia completa (fuente, hash, `taxonomia-v1`, justificación recortada,
  `reviewedAt`), `reviewed_source`=huella, fila en `classification_change`
  (`previous` nulo correcto) y `Catalog` exponiéndola como revisada sin
  `needsReview`; rechazos sin escritura (justificación vacía/excedida,
  estimación obsoleta, «Intervalos» del anexo en `PROVISIONAL` y `MANUAL`,
  nivel fuera de escala, manual ausente, sin fuente); `MANUAL` válido sin
  estimación previa (ids normalizados a nombres, extras previos conservados,
  `previous` = pedagogía anterior); idempotencia (segunda promoción
  `ALREADY_REVIEWED`, una sola fila de historial); lote mixto
  `PROMOTED`/`ALREADY_REVIEWED`/`REJECTED` sin abortar y validación de lote
  (vacío, 51, duplicados → 400 sin escrituras); compatibilidad R-601 (sesión
  cerrada antes de promover queda `EXCLUDED`/provisional congelada, la
  posterior es `INCLUDED` con `concepts[0]` promovido, y al cambiar la huella
  la clasificación vuelve a `needsReview` sin tocar lo capturado); endpoints
  HTTP con `MockMvc` standalone (candidatas, promoción, `ALREADY_REVIEWED` y
  lote duplicado → 400).
- Comandos ejecutados en `backend/` el 2026-12-11:
  `./mvnw -B test -Dtest=ClassificationReviewTest` → **8/8, BUILD SUCCESS**;
  `./mvnw -B test` (batería completa, tras la guarda de concurrencia) →
  **171 pruebas, 0 fallos, 0 errores, BUILD SUCCESS**. `scripts/task check`
  no se ejecutó en este incremento (sin cambios de frontend).
- Skills: `test-driven-development` y `property-based-testing` cargadas por
  vía nativa (sin librería PBT en el proyecto: no se añadió dependencia; la
  idempotencia se ejercita como propiedad con ejemplo). `postgres-pro` no
  pudo cargarse por vía nativa ni existe en `.agents/skills/postgres-pro/`
  del worktree: se aplicó el patrón JDBC/PostgreSQL vigente (sin JPA) y se
  deja registrada la limitación.
- Límites: sin frontend (queda como incremento posterior); no se ejecutó
  ningún lote real de revisión sobre el catálogo, así que R-502 queda
  EN CURSO y el criterio de cobertura M5 sigue abierto en el ROADMAP. La
  concurrencia entre dos promociones simultáneas de la misma ficha se cubre
  con guarda condicional de actualización, sin prueba concurrente dedicada.

### Unidad y valoración del repaso (R-604)

- 11 de diciembre de 2026, `feature/r-604-unidad-repaso` (apilada: base
  `origin/feature/r-608-elo-adaptativo` con el merge local de R-508 ya en la
  historia; este incremento no lo incluye en su commit). F-013–F-015 en lo
  tocante a seguimiento —sin sustituir `pedagogia-v1`—; sin cambios en
  `study.review_at`, plan, dashboard ni captura R-601. Skills:
  `test-driven-development` y `property-based-testing` cargadas por vía
  nativa (sin librería PBT en el proyecto y sin dependencias nuevas: las
  propiedades de determinismo/cotas del simulador se ejercitan con un
  barrido de semillas); JDBC/PostgreSQL 17 vía Testcontainers, sin JPA.
- RED (TDD): `Fsrs7Test`/`ReviewSimulationTest`/`ReviewRatingTest` no
  compilaban por no existir `Fsrs7`/`ReviewSimulation` ni el campo
  `reviewRating`; tras implementar, verde en el orden siguiente.
- `Fsrs7Test` (8 pruebas, puro): vectores ascendentes de
  `test_fsrs7_retrievability_does_not_depend_on_w20` (misma recuperabilidad
  con w20=0.001 y w20=5.0) y `test_s90_fsrs7_hits_90_retrievability`
  (estado (10, 5, 8): intervalo ≈12.7508 y retención ≈0.90, tolerancia
  1e-3) de `inference_v7.rs` v7.0.0, más valores numéricos derivados de una
  transcripción independiente en doble precisión (estados iniciales por
  grado, curva en t=0/1/5/10/30 y `nextState` a 10 días por grado).
  Limitación registrada: en este entorno no hay `cargo`/`rustc`
  (`which cargo` sin resultado), así que el binario ascendente `f32` no se
  ejecutó; la paridad binaria queda explícitamente para R-605 y R-604 no
  se marca HECHA. La fuente sí fue verificable: clon de la etiqueta
  `v7.0.0` de `fsrs-rs` (BSD-3-Clause) con `model_v7.rs`,
  `inference_v7.rs`, `parameter_clipper_v7.rs` y constantes
  `S_MIN/S_MAX/D_MIN/D_MAX` de `simulation.rs`.
- `ReviewRatingTest` (9 pruebas) sobre PostgreSQL 17 real (Flyway V1–V12):
  rating válido (`GOOD`) persiste en repaso y la observación R-601 sigue
  siendo exactamente una; `null` cierra y persiste `null`; rating inválido
  (`PERFECT`, `good`) → 400 sin cerrar, sin revisión ni observación;
  rating en sesión no-repaso → 400 sin cerrar (semántica elegida:
  rechazar, documentada en learning-engine/arquitectura); cierre duplicado
  con otro rating válido no cambia el guardado; el JSON sin `reviewRating`
  (cliente actual) deserializa a `null` y con `EASY` llega `EASY`; copia
  v3 conserva `HARD` tras exportar/borrar/restaurar y la misma copia
  degradada a v2 (sin `learning_observation` ni `review_rating`) restaura
  la sesión con `null`; la simulación no altera un `study.review_at`
  sembrado (2026-12-20).
- Evaluación sintética (`memoria-sintetica-v1`, hipótesis declarada en
  `ReviewSimulation` y en learning-engine; 40 ítems × 180 días, intervalos
  [2, 7, 21], retención deseada 0.90): semilla 42 —fijos 400 repasos
  (2.222/día), retención en repaso 0.7462, al horizonte 0.7986, `AGAIN`
  27.00 %; FSRS-7 305 (1.694/día), 0.8779 / 0.8394, 12.13 %—. Semilla 1:
  fijos 0.8109 / 0.8759 frente a FSRS-7 0.8725 / 0.8683 con 313 repasos;
  semilla 7: 0.8322 / 0.8949 frente a 0.8711 / 0.8516 con 300. Con 200
  ítems (semilla 42): fijos 2000 (11.111/día, 0.8016 / 0.8644, 19.70 %)
  frente a FSRS-7 1507 (8.372/día, 0.8719 / 0.8515, 12.48 %). Lectura
  honesta: bajo este modelo inventado FSRS-7 reduce carga y sube la
  retención en el momento del repaso, con retención al horizonte según
  semilla; no es evidencia sobre aprendizaje real ni sobre la UI, que
  todavía no pide la valoración.
- Comandos ejecutados el 2026-12-11 en `backend/`:
  `./mvnw -B -Dtest=Fsrs7Test,ReviewSimulationTest test` → **13/13, BUILD
  SUCCESS**; `./mvnw -B -Dtest=ReviewRatingTest,SessionsReviewTest,LearningObservationCaptureTest test`
  → **29/29, BUILD SUCCESS** (PostgreSQL 17 real vía Testcontainers, sin
  red: solo el clon de lectura de la etiqueta FSRS en `/tmp`); batería
  completa `./mvnw -B test` → **240 pruebas, 0 fallos, 0 errores, BUILD
  SUCCESS** (02:15 min). Frontend no ejecutado (sin `node_modules` en el
  worktree; el cambio es aditivo y el cliente actual no envía el campo).
  `git diff --check` limpio antes del commit.
- Límites: sin endpoint de simulación (núcleo puro + tests, por diseño);
  sin prompt en UI; sin paridad `f32` ejecutada contra Rust (R-605); el
  modelo sintético no está calibrado. R-604 queda EN CURSO en rama.

### Prototipo FSRS en sombra (R-605)

- 11 de diciembre de 2026, `feature/r-605-fsrs` apilada sobre
  `origin/feature/r-604-unidad-repaso` (@05b9f33; migraciones V1–V12, esta
  entrega añade V13). F-013–F-015 en lo tocante a seguimiento —sin sustituir
  `pedagogia-v1` ni escribir `study.review_at`—; invariantes de revisión
  exacta, copia v3 y modo sombra de BKT/Elo. Skills
  `test-driven-development` y `property-based-testing` cargadas por vía
  nativa; sin librería PBT en el proyecto y sin dependencias nuevas (ni de
  runtime ni de test): las propiedades se ejercitan con un barrido
  determinista de semilla fija sobre el replay puro.
- RED (TDD): `FsrsShadowReplayTest`/`FsrsShadowTest` no compilaban por no
  existir `FsrsShadow` ni la migración V13; tras implementar, verde en el
  orden siguiente. Primer intento dirigido: 17/18 —el fallo era del harness
  MockMvc standalone, que serializaba `LocalDate` como array `[2026,5,7]` al
  no traer el JavaTimeModule de la app—; corregido registrando el mismo
  módulo/formato ISO en el test, sin tocar producción por ese motivo.
- Semántica fijada y probada: replay por problema desde sesiones de repaso
  cerradas con valoración explícita, orden `finished_at ASC, id ASC`; mapeo
  `AGAIN=1, HARD=2, GOOD=3, EASY=4` (el de la librería); primera valoración
  `initState`, siguientes `nextState` con días calendario UTC entre cierres
  valorados (mismo día UTC = 0, mínimo 0); propuesta = último cierre valorado
  + `max(1, round(intervalo))` a retención 0.90 provisional (`fsrs-v1`);
  `computedAt` siempre por parámetro (reloj fijo en tests; el endpoint lo
  declara con la fecha del servidor). Cadena conocida GOOD→GOOD→GOOD
  (2026-01-01, +10, +30 días) contra oráculo independiente: segunda
  transcripción en Python de las fórmulas de fsrs-rs v7.0.0 validada contra
  los vectores ya fijados de `Fsrs7Test` (intervalo 12.7508019449 para el
  estado (10, 5, 8)), con bisección propia para el intervalo —el test no
  llama al SUT para el esperado—: estado final (31.52660748712204,
  3.4650395775094553, 598.6594126369916), intervalo 96 días, propuesta
  2026-05-07 frente a `review_at` 2026-02-10 (delta 86), sin escribirlo.
- Guarda anti-NaN: `isUsableState` rechaza no finitos y fuera de
  [0.0001, 36500]×[1, 10] (p. ej. estabilidad 1e308) y el replay devuelve
  `ESTADO_NO_FINITO` sin propuesta ni snapshot; barrido de propiedad con
  200 secuencias de semilla fija (longitudes 0–12, saltos 0–30 días) y cadena
  extrema de 120 `EASY` anuales siempre finitos y acotados; segunda línea en
  los `CHECK` de rango/finitud de V13 (probado con un INSERT `Infinity`
  rechazado).
- `FsrsShadowTest` (9 pruebas) sobre PostgreSQL 17 real vía Testcontainers
  (Flyway hasta V13): cadena con oráculo y snapshot persistido
  (parámetros, retención, `computedAt` fijo); valoraciones parciales no
  cuentan sesiones sin rating ni cambian el intervalo entre cierres
  valorados; sin valoraciones → `SIN_VALORACIONES`, sin propuesta y sin fila
  fantasma (y borrado de un snapshot previo al quedar a cero); mismo instante
  con desempate por id y 0 días; reconstrucción idéntica tras
  exportar/borrar/restaurar la copia v3 (la tabla no entra en la copia y se
  descarta en delete/restore); listado acotado a 200 con
  `totalProblems`/`truncated` sobre 201 problemas; endpoint HTTP
  (200 con/sin `problemId`, fallback honesto, 404 problema ausente, 400
  parámetro mal formado) sin escribir nunca `study.review_at`.
- Comandos ejecutados el 2026-12-11 en `backend/`:
  `./mvnw -B -Dtest=FsrsShadowReplayTest,FsrsShadowTest test` →
  **18/18, BUILD SUCCESS**; `./mvnw -B test` (batería completa) →
  **258 pruebas, 0 fallos, 0 errores, BUILD SUCCESS** (2:12 min; 240 previas
  + 18 nuevas). Frontend no ejecutado (sin cambios de frontend en este
  incremento). `which cargo rustc` sin resultado en este entorno.
- Límites: la paridad binaria `f32` contra el binario ascendente de
  `fsrs-rs` v7.0.0 sigue pendiente por falta de `cargo`/`rustc` (declarado,
  igual que en R-604); sin activación en plan ni fechas, sin endpoint de
  escritura y sin UI. R-605 queda EN CURSO en rama: la decisión de
  incorporación es R-607.
### Recomendador con razones explícitas (R-507)

- 11 de diciembre de 2026, rama `feature/r-507-recomendador` desde
  `origin/develop` @`e17756a` (incluye R-501/#28, R-502/#30, R-602/#29);
  sin push ni PR: el agente principal conserva Git/PR. F-013–F-015,
  INV-06/13 (sin inventar progreso; sin IA). Skills
  `property-based-testing` y `test-driven-development` cargadas por la
  herramienta `skill` en esta sesión. La implementación llegó sin
  commitear tras un reinicio y se conservó tras auditarla contra ROADMAP
  §8.2: no hubo RED previo para los tests añadidos (fijan por regresión el
  comportamiento ya implementado y pasaron en su primera ejecución); el
  `pom.xml` no gana dependencia PBT.
- Auditoría del borrador: familias `REVIEW`/`REINFORCE`/`NEXT` presentes y
  distinguibles (`family` + `kind` heredado), máximo una por familia y sin
  repetir reto; `REVIEW` toma el vencimiento más antiguo; razones derivadas
  de códigos/factores (`repaso_vencido`, `concepto_objetivo`,
  `dificultad_observada`, `prerrequisitos_practicados`) sin la semilla fija
  «Enteros» anterior; sin candidato auditable la familia se omite (nada de
  marcadores forzados); desempates deterministas (nivel, id). La fórmula
  ponderada experimental de §8.2 no se adopta (queda para R-609).
- `RecommendationsTest` (13 pruebas, PostgreSQL 17.12 real vía
  Testcontainers, Flyway V1–V10, datos sintéticos 907xxx): REVIEW con
  código/evidencia/política, REINFORCE con objetivo + observación sin
  aplicación autónoma, NEXT por prerrequisito taxonómico practicado, NEXT
  ausente sin señal, no clasificado nunca sugerido aunque vencido, objetivo
  alineado REINFORCE→NEXT sin duplicar, orden determinista (dos lecturas
  iguales, máx. 3), autónomo no reforzado, JSON heredado + campos aditivos,
  sin datos → lista vacía, vencido+objetivo solo como REVIEW (sin duplicar
  entre familias), desempate NEXT por nivel e id, y `minutes < 15` excluye
  el nivel 2 de toda familia.
- Ejecutado en esta sesión:
  `cd backend && ./mvnw -B test -Dtest=RecommendationsTest` →
  **13/13, BUILD SUCCESS**; batería completa
  `cd backend && ./mvnw -B test` → **202 pruebas, 0 fallos, 0 errores,
  BUILD SUCCESS** (2 min 1 s). Sin fallos preexistentes observados.
  `scripts/task check` y build de frontend no se ejecutaron en este
  incremento.
- Compatibilidad: los campos nuevos de `Suggestion` y `suggestionPolicy`
  en `Dashboard` son aditivos en JSON; el frontend actual
  (`types.ts`/`CatalogScreen.tsx`) consume solo los campos heredados e
  ignora códigos/factores (el texto `reason` derivado sí se muestra).
  Limitación residual: con cero sugerencias el panel renderiza una lista
  vacía en vez de un texto explícito de «datos insuficientes»; la
  visualización de razones es R-509. Contrato en
  [arquitectura](arquitectura.md#recomendador-explicable-recomendaciones-v2-r-507).

### Recomendador híbrido en sombra (R-609)

- 11 de diciembre de 2026, rama `feature/r-609-recomendador-hibrido`
  apilada sobre R-605 (`3633fc9`), merge R-507 (`329b2c9`) y arreglo de
  aridad (`0a1f4b3`), sin push ni PR: el agente principal conserva Git/PR.
  Sin migración nueva y sin dependencias nuevas. Skills
  `property-based-testing` y `test-driven-development` cargadas por la
  herramienta `skill` en esta sesión; el `pom.xml` no gana dependencia
  PBT (las propiedades del núcleo se comprueban con los 32 subconjuntos
  de factores contra un oráculo manual y un barrido de semilla fija,
  sin añadir jqwik). Hubo RED previo: `HybridTest` se escribió antes que
  `Hybrid` y falló por símbolo ausente (compilación), y pasó tras la
  implementación mínima del núcleo (12/12).
- Qué se comprobó: núcleo puro `Hybrid` (`hibrido-v1`) — pesos que suman
  1 y factor de grafo diferido sin peso; renormalización sobre subconjuntos
  (denominador = pesos presentes); ausente (`null`, sin score, ruta base
  `personalizacion: AUSENTE`) ≠ cero observado (presente, con su peso);
  determinismo bajo permutación y desempate por orden base de v2 e id;
  diversidad por concepto primario; categorías REVIEW/REINFORCE/NEXT sin
  mezclarse y con orden de familia fijo; mapeos exactos de cercanía a la
  banda Elo 0.60–0.80, urgencia de repaso (horizonte 90 días) y novedad
  (ventana de 60 días de R-507); rechazo de factores fuera de [0,1].
  Integración sobre PostgreSQL 17 real vía Testcontainers (Flyway hasta
  V13, fixtures 609xxx): el endpoint compara el top híbrido con la
  sugerencia `recomendaciones-v2` de la misma familia sobre la misma foto
  (en el fixture, REINFORCE diverge: v2 elige por id y el híbrido reordena
  al candidato sin maestría BKT, renormizando sin el peso de necesidad);
  `repaso` usa primero `study.review_at` y solo sin fecha vigente la
  propuesta FSRS (vencida ⇒ 1.0; a 45 días ⇒ 0.5); sin factores de modelo
  la necesidad y el repaso son `null` y no cero, con la adecuación anclada
  por el nivel revisado vigente; BD vacía ⇒ las tres familias declaradas,
  vacías y sin error. Tras la comparativa, `study` y las sugerencias del
  dashboard quedan intactos (la lectura solo puede reproyectar los
  snapshots derivados de BKT/Elo/FSRS, como ya hacen esos servicios).
- Comandos ejecutados el 2026-12-11 en `backend/`:
  `./mvnw -B -Dtest=HybridTest test` → **12/12, BUILD SUCCESS** (tras el
  RED inicial por símbolo ausente);
  `./mvnw -B -Dtest=HybridTest,HybridShadowTest test` →
  **16/16, BUILD SUCCESS**;
  `./mvnw -B -Dtest=RecommendationsTest,BktShadowTest,EloShadowTest,FsrsShadowTest,ObservationsTest,ClassificationReviewTest test`
  → **84/84, BUILD SUCCESS** (el refactor que captura los pools de v2 no
  altera su comportamiento);
  `./mvnw -B test` (batería completa) → **287 pruebas, 0 fallos,
  0 errores, BUILD SUCCESS** (2 min 39 s; 16 nuevas: 12 puras + 4 de
  integración). Frontend no ejecutado (sin cambios de frontend).
- Límites honestos: pesos de §8.2 sin calibrar (hipótesis `hibrido-v1`);
  sin datos reales suficientes para necesidad/repaso en la mayoría de
  candidatos, la comparación es mecánica y **no concluyente** —deciden
  R-610 (perfiles sintéticos y evaluación temporal) y R-607
  (incorporación)—; el factor de grafo (R-506) sigue diferido por no estar
  en esta base apilada, con su hueco de peso declarado y sin renormalizar
  contra él; la adecuación usa el nivel revisado vigente para la D (no la
  fila histórica `elo_anchor`) y el rating Elo aunque no haya aplicadas
  (rating inicial de la política), documentado en el contrato. R-609 queda
  EN CURSO en rama: falta integración y la evaluación de R-610.
## Equipo permanente de agentes especialistas (2026-12-11)

- **Alcance**: configuración de OpenCode v2.5.0 (formato V2) en el worktree
  `feature/equipo-agentes-especialistas` desde `develop` @8bc93d5, sin tocar
  los worktrees de las PR #32–#39 (todas listas para revisión).
- **Artefactos**: seis agentes en `.opencode/agents/` (`mathematical-engineer`,
  `learning-scientist`, `software-architect`, `qa-engineer`, `ux-ui-engineer`,
  `security-reviewer`), todos `mode: subagent` y sin campo `model` (heredan
  el del padre, según la documentación V2). Excepción en `.gitignore` para
  versionarlos, ampliación de `AGENTS.md` §6.2 y manual en `docs/agentes.md`.
- **Permisos efectivos** (verificados con `opencode debug agents`, que lista
  los seis con `mode=subagent`): los perfiles de revisión llevan
  `edit: deny` y `shell: deny` con listas cerradas de lectura/tests; los
  implementadores pueden editar y usar shell, con denegación posterior de
  `git push|merge|commit|branch|switch|checkout|worktree`, `gh pr*` y las
  subórdenes de publicación de `scripts/task`. Todos deniegan `subagent`
  (sin delegación recursiva).
- **Skills**: instaladas en el proyecto (`.agents/skills/`): `property-based-testing`,
  `test-driven-development`, `systematic-debugging`, `python-pro`,
  `verification-before-completion`, `writing-plans`, `prompt-engineer`,
  `differential-review`, `dispatching-parallel-agents`, `executing-plans`,
  `receiving-code-review`, `requesting-code-review`,
  `subagent-driven-development`, `using-git-worktrees`. No instaladas:
  `spring-boot-engineer`, `api-designer`, `postgres-pro`, `secure-code-guardian`,
  `playwright-expert`, `impeccable`, `typescript-pro`,
  `vercel-react-best-practices`, `web-design-guidelines` (declarado en
  `docs/agentes.md`; el agente debe registrar la limitación si la necesita).
- **Prueba de delegación real** (`opencode run --agent security-reviewer` en
  el worktree): localizó `BktShadow.ELIGIBLE` (definición y reutilización en
  `PrerequisiteGraph`) con archivo y línea, y el intento de crear un fichero
  fue denegado sin crearlo (verificado por glob y `git status`); declaró
  `secure-code-guardian` no cargable. Sin reinicio del servicio: el registro
  fue inmediato para sesiones nuevas; si una sesión ya abierta no listara a
  los agentes, basta abrir una sesión nueva en el worktree.
- **No realizado**: auditoría integral del motor adaptativo (fuera de
  alcance de esta tarea) ni cambios en código productivo; `scripts/task check`
  se ejecuta sobre este diff documental/de configuración antes de publicar.

## Recuperación de skills y delegación real del equipo (2026-12-11)

- **Procedencia** (`docs/skills.md`): las nueve skills ausentes eran la
  colección original en `.opencode/skills/`, con manifiesto
  `.opencode/retolab-skills.lock.json` no localizado en disco. Se recuperaron
  desde los commits fijados en ese inventario —Jeffallan `111c923` (6),
  vercel-labs `5a37a63` (2; `react-best-practices` → `vercel-react-best-practices`)
  y pbakaus/impeccable `85d0df9` (1, con su árbol `.opencode/skills/impeccable`
  completo y un solo `SKILL.md`: las subskills son documentos de `reference/`)—
  extrayendo cada `plugin/skills/<id>` / `skills/<id>` del blob fijado.
- **Integridad**: comparación automatizada de los 177 ficheros contra sus
  blobs SHA del árbol fijado: 0 diferencias tras restaurar los bytes exactos
  de `scripts/impeccable.cmd` (la extracción tar había alterado sus finales de
  línea). Única desviación deliberada posterior, documentada: tres enlaces de
  `vercel-react-best-practices/AGENTS.md` apuntan a `./rules/<fichero>` en vez
  de `./<fichero>` (el ascendente enlaza mal y el escaneo de publicación exige
  destinos versionados), y `.gitattributes` exime el whitespace de las copias
  vendorizadas del `diff --check` del repo para no alterar sus bytes fijados. Licencia de Impeccable (Apache-2.0) añadida a `.agents/licenses/`;
  la de Jeffallan (MIT) ya estaba versionada; Vercel declara MIT en el
  frontmatter sin `LICENSE` en el árbol fijado.
- **Registro y carga nativos**: `opencode api get /api/skill` para este
  worktree enumera 25 IDs (23 del proyecto en `.agents/skills` +
  `.opencode/skills`, más `opencode` y `report` incorporadas; `browser` ya no
  aparece enumerada en v2.5.0). Delegando desde el orquestador, los siete
  especialistas cargaron su skill de prueba desde la ruta efectiva
  (`property-based-testing`, `writing-plans`, `typescript-pro` y
  `postgres-pro` ya funcionaban; `spring-boot-engineer`, `playwright-expert` y
  `secure-code-guardian` cargan ahora desde `.opencode/skills/`).
- **Delegación real orquestador → especialistas** (máx. 2 simultáneos,
  worktree de configuración): los 7 delegan y responden con el formato
  exigido. Los implementadores (`mathematical-engineer`, `learning-scientist`,
  `ux-ui-engineer`, `backend-engineer`) funcionaron a la primera; los tres
  revisores solo tras el ajuste siguiente.
- **Permisos efectivos (hallazgo probado)**: con `edit: deny` el runner de
  subagentes de esta sesión rechaza invocar al agente («cannot run as a
  subagent»); con `edit: ask` + `write/patch: deny` delega, el **shell sí se
  aplica** (push denegado incluso en `--dry-run` a un implementador; a los
  revisores solo responden los comandos exactos de la allowlist), pero la
  herramienta `write` creó igualmente el fichero de prueba —también fuera del
  worktree para un implementador—. El CLI nativo de OpenCode sí aplica el
  `deny` de edición (probado antes con `security-reviewer`). Conclusión:
  separación revisión/implementación garantizada en CLI nativo y, en esta
  sesión, por shell aplicado + mandato de prompt + **verificación posterior
  del orquestador con `git status`** tras cada delegación (control
  compensatorio documentado en `docs/agentes.md`). Las sondas creadas por las
  pruebas se retiraron; ningún fichero ajeno quedó modificado.
- **Revisores ejecutando tests**: `qa-engineer` y `security-reviewer` pueden
  ejecutar `./mvnw`, `npm test|run build|ci`, `npx playwright*` y
  `scripts/task check|ci|review` según su allowlist (salidas solo en
  directorios ignorados por Git), sin permiso de edición de fuentes.
- **Perfil nuevo**: `backend-engineer` (implementador acotado a su worktree,
  sin Git de publicación) para que las correcciones backend —como la unión de
  constructores de `WorkspaceApi` en la estabilización de #32–#39— no
  dependan de un perfil de solo lectura.
- **No realizado**: auditoría integral del motor adaptativo (siguiente paso,
  aún no iniciada) ni cambios en algoritmos; esta rama solo añade skills,
  el séptimo agente y documentación de configuración.

## Estabilización secuencial de PR #35–#39 y evaluación de WorkspaceApi (2026-12-12)

- **Secuencia**: #35 (258 tests), #36 (268), #37 (280), #38 (298) y #39 (314),
  cada una con fusión del `develop`/padre estabilizado, unión semántica de
  `WorkspaceApi` (inventario de rutas sin pérdidas verificado por diff),
  revisión de todas las instanciaciones (sin fragmentos duplicados),
  dirigidas + `scripts/task check` completo y CI Gate en verde sobre el HEAD
  publicado; las cinco quedan listas para revisión. La revisión independiente
  del merge de #35 (`software-architect`, vía CLI nativo) concluyó APTO.
- **Deuda**: concentración de `WorkspaceApi` (340 líneas, 50 endpoints, 16
  dependencias) registrada en `ROADMAP.md` §14; evaluación de separación por
  dominios de `software-architect` y `qa-engineer` (alternativa B en ocho
  controladores, condicionada a un contrato HTTP automatizado previo) en
  `docs/auditoria-integral.md`. Sin refactorización ejecutada.
- **Pendiente**: merges humanos de #35–#39 en el orden documentado en la
  auditoría integral; al integrar #36 habrá que fusionar `develop` en la rama
  de #39 (suma `BktEvaluation` + `signals`) antes de su merge.

## Consolidación del motor adaptativo en develop (2026-12-12)

- **Integración secuencial completada** con autorización del propietario:
  #35 (608→R-508, merge `24256be`), #36 (R-606, `a6a9ca2`), #37 (R-604,
  `c2deacd`), #38 (R-605, `4bfc56c`) y #39 (R-609, `6839edc`), verificando el
  CI Gate de `develop` tras cada merge (verde en los cinco). Antes de #39 se
  fusionó el `develop` vigente en su rama, incorporando el endpoint `signals`
  de R-606 sin perder ninguna operación: inventario final de **51 endpoints**
  (diff de rutas contra `develop` pre-#39: solo se añaden
  `/learning/fsrs/shadow` y `/learning/hybrid/shadow`).
- **Verificación sobre el `develop` definitivo** (`6839edc`, worktree fresco):
  `scripts/task check` completo en verde (**331 tests**). Migraciones:
  en fresco las aplica la suite (V1–V13 vía Testcontainers); sobre base
  existente se aplicaron V1–V11 en PostgreSQL 17 desechable, se insertaron
  filas (problema 100 y workspace) y V12/V13 se aplicaron después sin perder
  datos (columna `review_rating` y tablas snapshot presentes).
- **Componentes en `develop`**: BKT+evaluación (R-602/R-603), grafo (R-506),
  Elo (R-608), FSRS (R-604/R-605) y híbrido (R-609), todos en sombra y sin
  activación en dashboard; el recomendador visible sigue siendo
  `recomendaciones-v2` (R-507). Detalle y carencias en
  `docs/handoff-motor-adaptativo.md`.
- **Documentación**: filas R-507/R-508 y R-603–R-609 del ROADMAP actualizadas
  a «integrada en develop, pendiente de auditoría integral» (sin marcar
  HECHA); deuda de `WorkspaceApi` ya registrada. Sin cambios de código.

## Verificación del motor adaptativo (2026-12-12, `feature/r-609-senales`)

- Revisión independiente matemática y de persistencia: corregidos fuga de corte en la foto híbrida (transacción única REPEATABLE READ con `computedAt` de la foto), soporte de ranking por pares informativos, FSRS temporal por instante de evento (no de disponibilidad) con guarda de estado usable, métricas suprimidas sin soporte, cohorte cold-start separada, captura concurrente sin devolver vacío, reintento de elección cerrada como conflicto y versión única `hibrido-v2`.
- `scripts/task check` completo: **342 tests** en verde (PostgreSQL 17/Testcontainers, Flyway V1–V14) y build web correcto.
- Migración V14 sobre base existente desechable (V1–V13 + datos, luego V14): datos conservados y tablas creadas; en fresco la aplica la suite.
- Navegador real (Playwright/Chromium, instancia desechable): usuario sin historial ve candidatos cold-start sin señales inventadas; `GET /learning/hybrid/shadow` no creó decisiones (0 filas) y la captura explícita creó 1; practicar desde el híbrido abrió el reto con sesión vinculada `NEXT/HYBRID`; el modo sin pistas oculta la comparación. Captura en `/tmp/opencode/adaptive-cold.png` (fuera del repo).
- Copias: formato v4 con capturas y restauración íntegra (incluido rechazo de elecciones que no corresponden a la decisión) probados en `HybridShadowTest`; v1–v3 cubiertos por `RestorationTest`.
- Sin eficacia demostrada: los escenarios nuevos son sintéticos o mecánicos; `recomendaciones-v2` sigue siendo el recomendador productivo.

## Compatibilidad con el entorno oficial (R-112, 2026-12-12)

- Documentación oficial consultada (`https://aceptaelreto.com/doc/faq.php`): el juez usa GCC para C/C++ con `-std=c++11` en C++, OpenJDK 1.7 para Java y plataforma Intel 80x86 de 32 bits; no publica versión de GCC ni estándar C. Restricciones RF (ficheros/red/procesos, `fflush(stdin)`, `cin.sync()`, AWT/Swing, `Thread`) descritas en la misma página.
- JDK 7 real viable y verificado: Azul Zulu `zulu7.56.0.11-ca-jdk7.0.352-linux_x64.tar.gz`, SHA-256 `8a7387c1ed151474301b6553c6046f865dc6c1e1890bcf106acc2780c55727c8` (certificado TCK de Azul), extraído fuera del repo y montado en solo lectura en `/jdk7` dentro de la caja solo si `RETOLAB_SANDBOX_JDK7` lo configura. Sin esa variable, el perfil sigue siendo OpenJDK 17 `--release 7`, etiquetado «aproximada». El JDK de Spring Boot no cambia.
- Pruebas reales en el runner aislado (puerto efímero, JDK 7 configurado): probe `--check` de los tres perfiles OK; Java 7 compila/ejecuta y rechaza lambdas, `java.util.stream` y `var`; bytecode mayor 51 comprobado con `javap` del mismo JDK; bucle infinito = `TIME_LIMIT`; socket = `RUNTIME_ERROR` (sin red). C++11 compila y rechaza `std::make_unique`; los structured bindings (C++17) compilan como extensión de GCC en modo `-std=c++11`, igual que puede ocurrir en el juez, por lo que no se afirma su rechazo. C compila C17 y detecta errores. GCC/G++ efectivos: **15.2.0** en este host (`-dumpfullversion`); la versión oficial no está publicada.
- Diferencias que permanecen: plataforma local x86-64 frente a 32 bits del juez, versión de GCC y estándar C no publicados, límites y funciones restringidas distintos (la caja permite leer el sistema en solo lectura; el juez aplica RF), y `-O2` local no documentado por el juez. Las ejecuciones históricas conservan su perfil JSON original.

## Activación del motor adaptativo (R-611, 2026-12-12)

- Prueba dirigida de integración (`HybridShadowTest`): con el defecto híbrido, `dashboard/main` devuelve `recommenderPolicy=hibrido-v2`, sugerencias con esa política, captura una única decisión ante dos llamadas y respeta el cambio explícito a `recomendaciones-v2`.
- Navegador real sobre instancia desechable (PostgreSQL propio, sin tocar la habitual): Inicio muestra la sugerencia híbrida de exploración en frío; «Practicar» navega al reto y crea la sesión vinculada `NEXT/HYBRID` en la base desechable; cambiar el recomendador en el Plan a convencional y guardar revierte el Inicio a v2.
- Revisión independiente (matemática y pedagógica) antes de publicar: corregidas las frases de motivo para condicionarlas al valor del factor (nunca afirmar necesidad/encaje/recuerdo desde un valor bajo), retirada una sugerencia FSRS extra que quedaba fuera del informe capturado, deduplicación por reto entre familias, hash de captura con fecha y preferencias, reintento ante concurrencia, aviso visible de fallback en Inicio, modo sin pistas también en Inicio y advertencia de estimaciones sin calibrar en el selector.
- Captura/comparación R-610 sin cambios: la decisión principal reutiliza `adaptive_decision/adaptive_choice` (V14) y su seguimiento; el endpoint experimental de comparación sigue sin registrar impresiones por GET.
- Sin eficacia demostrada: parámetros sin calibrar; R-607 decide la continuidad con datos reales. `study.review_at` no se modifica desde FSRS.

### Regresión al cerrar la primera sesión (R-611)

- `HybridShadowTest` reproduce en PostgreSQL 17 el conflicto de serialización entre una proyección Elo concurrente y la foto híbrida: antes del arreglo, `dashboard/main` devolvía `ALL` con `CannotAcquireLockException` y `hybrid/shadow` respondía 500. Los casos cubren tanto el alta del ancla como la actualización de la proyección.
- Un fallo persistente `40001` agota los tres intentos; otro SQLSTATE no se reintenta. En ambos casos se conserva la recomendación convencional sin capturar una decisión ni dejar un ancla parcial.
- El cierre real del servicio se prueba desde cero sesiones con una resolución autónoma, una asistida y una ejecución sin testigo elegible. Sin objetivos ni repasos vencidos, NEXT sustituye el reto practicado por otro de nivel 1. Los factores ausentes no pesan, un cierre repetido conserva una sola observación y recargar reutiliza la decisión nueva.
- En Playwright, sobre una base desechable y con un ejecutor controlado, se comprobó el recorrido de Inicio a la primera práctica, el cierre, la recomendación actualizada en Inicio, la sesión en Plan y la comparativa híbrida en Progreso. Este ensayo comprueba la integración de las pantallas, no el aislamiento del ejecutor ni la eficacia del motor.

### Contención de proyecciones adaptativas ([#55](https://github.com/ifonlob/Algora/issues/55))

- **Reproducción HTTP, 2026-12-14:** JAR con los mismos fuentes que `origin/develop@d074edf`, PostgreSQL 17 nuevo en Docker y cinco retos sintéticos. Se solicitó `GET /api/v1/learning/experiment/dashboard/main` en ráfagas de 1, 8, 16 y 32 solicitudes. Con una barrera de arranque común para las peticiones y la escritura de una nueva observación, hubo 68 respuestas `ALL` de 114: 0/0, 5/5, 9/9 y 20/20, respectivamente (sin cambios/con escritor concurrente). En un ensayo aparte, confirmando la observación antes de cada ráfaga correspondiente, hubo 66 de 114. En todos estos fallbacks el motivo fue `CannotAcquireLockException`. La lectura final de Elo contó todas las oportunidades sintéticas. La base personal no se usó.
- **Segundo control de la base:** la versión de fila (`xmin`) de `elo_shadow_snapshot` cambió en las cuatro ráfagas sin nueva evidencia. Un sexto reto con clasificación personal vigente y `reviewed_source` nulo produjo HTTP 500 al consultar Elo. Para los retos anclados se contrastó también el rating con un cálculo logístico independiente.
- **Después, misma matriz HTTP:** tres ejecuciones completas de 114 peticiones cada una (342 en total) devolvieron 0 respuestas `ALL`, 0 conflictos `could not serialize access` en los logs de PostgreSQL y 0/12 ráfagas estables con reescritura de la fila de Elo. En las ráfagas con nueva evidencia, la lectura final contó todas las oportunidades aplicadas (1→2→3→4→5) y coincidió con el rating calculado independientemente; el reto con clasificación personal validó Elo con D=800. Una ejecución de control con el JAR anterior en la misma matriz registró 68/114 `ALL`, 4/4 reescrituras y 250 conflictos.
- **Pruebas dirigidas (PostgreSQL 17 real vía Testcontainers):** `EloShadowTest,HybridShadowTest,BktShadowTest,FsrsShadowTest,FsrsShadowReplayTest,RestorationTest` — 83 pruebas superadas, 0 fallos. Cubren clasificación personal sin `reviewed_source`, persistencia solo al cerrar/restaurar, anclas fijadas, concurrencia 1/8/16/32, restauración concurrente y arranque en frío→primera sesión.
- **Regresiones P1 de la revisión independiente:** dos cierres reales solapados con barreras conservan ambas evidencias y ambas anclas (identidad y procedencia) sin publicar un snapshot Elo obsoleto; las lecturas propias de BKT/FSRS ya no consultan ni modifican sus cachés y, pausadas durante una restauración G1→G2 con el mismo `problemId`, devuelven la foto antigua completa y no resucitan ni borran filas de G2. Dirigidas conjuntas: 135/135. La batería `verify` de backend: 375 registradas, 0 fallos, 0 errores, 1 omitida (benchmark optativo).
- **Benchmark sin snapshots (datos sintéticos, catálogo fijo de 40 retos):** en MockMvc/Testcontainers con 2000 observaciones y 500 repasos, las medianas fueron Elo 20,32 ms, BKT 9,20 ms, FSRS 21,95 ms y dashboard 62,85 ms. Por HTTP real sobre el JAR definitivo con 3005 observaciones y 500 repasos valorados: Elo 21,02 ms, BKT 3,28 ms, FSRS 8,38 ms y dashboard 55,31 ms (medianas, 25 muestras), sin escrituras en anclas ni snapshots. Al multiplicar el historial por ~600 frente al caso pequeño, el tiempo creció de forma aproximadamente lineal, sin crecimiento cuadrático evidente; no mide catálogos de miles de retos distintos.

## Fase 2 (frontend) — vinculación decisión→sesión y modo repaso (#56)

- **Alcance (2026-12-14):** solo `frontend/src` y `frontend/tests/adaptive-decision.spec.ts` (nuevo, 6 pruebas). Sin cambios de backend ni de contratos: se usan `GET /learning/experiment/dashboard/main`, `PUT /learning/experiment/decisions/{id}/choice` y `POST /sessions` vigentes en la base `726195d`. El backend paralelo captura la oferta mostrada deduplicada; el frontend no depende de esa deduplicación porque solo vincula la familia mostrada (`REVIEW` con `source` según `policyVersion`: `hibrido-v2` → `HYBRID`, resto → `BASELINE`).
- **Comportamiento fijado:** en Inicio, si hay `decisionId` y el `choice` falla, no se navega: `Notice` de error (`role="alert"`) con «Reintentar vinculación» y «Recargar inicio», y el usuario permanece en Inicio. Sin `decisionId`, una sugerencia `REVIEW` navega con `?repaso=1`. En el Plan, un repaso pendiente coincidente con la sugerencia `REVIEW` mostrada se inicia por `choice`; si no hay coincidencia ni decisión, se crea sesión genérica `review=true`; en ambos casos navega con `?repaso=1` y el fallo de vinculación se muestra en la sección de repasos sin navegar ni recurrir a la sesión genérica. En la comparativa sin capturar, el candidato `REVIEW` enlaza con `?repaso=1` (propiedad `review` de `ProblemLink`); con captura, el botón `choice` ya mostraba errores y conserva ese comportamiento, forzando además el modo repaso en familias `REVIEW`.
- **Pruebas permanentes:** `frontend/tests/adaptive-decision.spec.ts` intercepta solo `dashboard/main`, `choice` (y `POST /sessions` en el caso genérico) para provocar éxito/fallo de forma determinista, sobre la instancia desechable del harness (`RETOLAB_E2E_URL`); el borrador previo, el problema y la práctica son reales. Casos: Inicio vinculado entra en repaso sin mostrar el borrador anterior; fallo en Inicio no navega y el reintento completa la vinculación; Plan vinculado; Plan genérico sin llamar a `choice`; candidato REVIEW sin capturar con `?repaso=1`; fallo en Plan sin fallback genérico.
- **Ejecución real en navegador — pendiente de instancia desechable:** no se ejecutaron contra `RETOLAB_E2E_URL` en esta sesión (no hay instancia desechable levantada y la habitual en `127.0.0.1:5173` no debe usarse para pruebas que escriben; el backend se está editando en paralelo en este worktree). Sí se comprobó el código construido (`npm run build` y recolección Playwright con `--list`: 6 pruebas) con una pasada desechable solo-frontend fuera del repo (build servido en local con **todos** los `/api/v1` interceptados por dobles): 16/16 comprobaciones superadas (payloads `choice`/`sessions`, URL con `?repaso=1`, aviso de borrador oculto, editor sin el marcador del borrador anterior, alerta sin navegación en Inicio y Plan, reintento, y enlace de la comparativa). Esa pasada acredita el comportamiento de pantalla bajo dobles, **no** la persistencia real de la vinculación ni el recorrido sobre PostgreSQL; debe repetirse la suite permanente sobre la instancia desechable cuando el orquestador la levante.
- **Accesibilidad de lo tocado:** errores siempre como `Notice` con texto (nunca solo color), botones reales con nombre accesible y estado `disabled` durante la vinculación para evitar dobles envíos; navegación por teclado sin cambios (botones nativos). No se hizo revisión visual por tamaños ni captura: los cambios reutilizan estados y clases existentes (solo se añade la fila `.review-start` en `styles.css`); queda pendiente esa comprobación visual en la instancia desechable.
- **Navegación declarada sin vinculación (P3-3):** la tarjeta de repasos de Inicio abre el editor en modo repaso (`?repaso=1`, borrador anterior oculto) sin crear sesión: es una navegación declarada, no un inicio de práctica vinculado a decisión alguna. Igual que el inicio genérico del Plan cuando no hay sugerencia mostrada coincidente: crea una sesión de repaso genérica (`review=true`), pero sin vínculo con la comparativa, y así debe entenderse; solo el `choice` cuando el reto coincide con la sugerencia mostrada constituye inicio vinculado. En «Sesiones recientes» del Plan, el enlace de una sesión de repaso pasa `review={s.review}` a `ProblemLink` para abrir también en modo repaso.

### Fase 2 #56 — integridad de la decisión adaptativa mostrada (2026-12-14)

- Alcance: solo backend Java/PostgreSQL en el worktree
  `fix-adaptive-decision-integrity` (base `726195d`, incluye fase 1), sin
  frontend, sin base real y sin commits. Cambios: `AdaptiveDecisionApi.compose`
  persiste la oferta mostrada deduplicada entre familias vía `captureReport`
  (ranking híbrido filtrado que empieza en el mostrado; `v2Suggestion`,
  `coldStart`, `totalCandidates` y `truncated` intactos) y deriva `decisionId`
  de ese informe, incluyendo el concepto primario de cada candidato y el conteo
  de sesiones cerradas leído en la misma foto
  (`HybridShadow.DashboardSnapshot.closedSessions`); la captura explícita
  `PUT /decisions/{id}` sigue guardando el ranking bruto. `AdaptiveDecisions.evaluate`
  separa cold-start por el `coldStart` guardado, usa la baseline real de
  `model_versions.baseline` y agrupa por (política, baseline, familia);
  `RankingEvaluation.Decision` gana `baselinePolicy` con constructor secundario
  compatible (defecto `recomendaciones-v2`) y `capture()` sintético conserva su
  separación cold-start.
- RED (TDD, PostgreSQL 17/Testcontainers): las 4 regresiones nuevas de fase 2
  fallaron por la causa esperada —persistido `[A,C,B]` en vez de `[C,B]` en
  REINFORCE; un único grupo `hibrido-v2|recomendaciones-v2|3` en vez de tres
  grupos (cold-start/baseline separadas); mismo `decisionId` tras cerrar una
  sesión sin evidencia nueva y tras reclasificar el concepto primario el mismo
  día—: `Tests run: 4, Failures: 4`.
- GREEN dirigido:
  `./mvnw test -Dtest='HybridShadowTest#shownOfferDeduplicatesHybridAcrossFamiliesAndEvaluatesShownTop+evaluateSeparatesColdStartAndUsesSavedBaselinePolicy+closingSessionWithoutEvidenceChangeProducesNewDecisionIdAndAcceptsNewChoice+reclassifyingPrimaryConceptSameDayChangesDecisionId,TemporalEvaluationTest'`
  → **12/12** (4 de integración + 8 de `TemporalEvaluationTest`, incluida la
  agrupación sintética por baseline guardada). Escenario (a) real en BD: REVIEW
  híbrido `[A,D]` y REINFORCE híbrido `[A,C,B]` con v2=`B` (A no es el top v2 de
  REVIEW, por eso permanece en REINFORCE): el dashboard muestra `C` en
  REINFORCE, la decisión persistida empieza en `C`, y elegir `C` vía choice da
  `hybridMatches=1, baselineMatches=0` (antes 0/0 por el top bruto `A`).
- Regresión dirigida ampliada:
  `./mvnw test -Dtest='HybridShadowTest,ObservationsTest,TemporalEvaluationTest'`
  → **85 pruebas, 0 fallos, 0 errores, 1 omitida** (benchmark optativo por
  `-Dalgora.benchmark`). Ninguna expectativa previa cambió por el nuevo
  contrato: la captura explícita conserva el ranking bruto y el conteo de
  decisiones del dashboard se mantiene; no se debilitó ningún oráculo.
  Batería completa del backend (`./mvnw test`) tras el cambio: **380 pruebas,
  0 fallos, 0 errores, 1 omitida** (benchmark optativo), BUILD SUCCESS.
- Corrección de revisión independiente (P1, separación de rutas): el origen de
  captura se persiste en `model_versions.capture` (`:shown` vía
  `captureReport`, `:explicit` vía `capture()` PUT; lo legado sin sufijo cuenta
  como explícito) y `evaluate` deriva la cohorte
  `policy + (":cold-start" si coldStart) + (":shown" si mostrada)`, de modo que
  dashboard y comparativa explícita nunca se agrupan. RED: sin sufijo ambas
  decisiones REINFORCE de la regresión mixta colapsaban en un solo grupo
  `hibrido-v2|2|2|2|0`, y el marcador persistido era el v1 sin origen.
  GREEN: `hibrido-v2:shown|1|1|1|0` y `hibrido-v2|1|1|1|0` separados, con
  `hybridMatches` independientes (mostrado `C`, bruto `A`). Añadida además
  concurrencia de `choice` con barreras `CountDownLatch` (sin sleeps):
  elecciones idénticas en paralelo comparten una sesión y una fila
  `adaptive_choice`; elecciones distintas producen exactamente un éxito y un
  conflicto `Api`, sin duplicados. Dirigidas conjuntas
  (`HybridShadowTest,TemporalEvaluationTest`): **52 pruebas, 0 fallos, 1
  omitida**; batería completa `./mvnw test`: **382 pruebas, 0 fallos,
  0 errores, 1 omitida**, BUILD SUCCESS.

## Fase 3 #57 — Consistencia de revisión FSRS (corte, desempate y pool REVIEW)

- Alcance: `FsrsShadow.replay` (corte temporal estricto y desempate por UUID
  sin signo como PostgreSQL), `Learning.hybridSnapshot` (pool REVIEW híbrido
  extendido con propuestas FSRS vencidas/de hoy sin fecha vigente) y la
  documentación de `learning-engine.md`/`arquitectura.md`. Sin tocar
  fórmulas ni parámetros FSRS-7, sin escribir `study.review_at`, sin commits.
- RED (TDD, antes del cambio): `FsrsShadowReplayTest` → 13 pruebas, 3 fallos
  por las causas esperadas (valoración exactamente en `computedAt` incluida;
  valoraciones tras el corte alteraban propuesta y conteos; a igual instante,
  `80000000-…0001` ordenaba antes que `00000000-…0001` por el signo de
  `UUID.compareTo`). `HybridShadowTest#fsrsDueWithoutVigenteDateEntersHybridReviewShownButFutureVigenteAndUnratedDoNot`
  → 1 fallo: el pool REVIEW híbrido devolvía `[]` ante un `GOOD` valorado hace
  30 días con propuesta vencida y `review_at` nulo.
- GREEN dirigido (PostgreSQL 17 real vía Testcontainers, Flyway V1–V14):
  `./mvnw -B -Dtest=FsrsShadowReplayTest,FsrsShadowTest,HybridShadowTest,ReviewRatingTest,HybridTest,Fsrs7Test test`
  → **96 pruebas, 0 fallos, 0 errores, 1 omitida** (benchmark optativo
  `-Dalgora.benchmark`). Cubren: igualdad en el corte excluida, 1 ns antes
  incluida, posteriores al corte sin efecto en estado/propuesta/conteos,
  desempate PG en ambos sentidos de grado con `0000…0001`/`8000…0001`, y el
  reto FSRS-vencido sin fecha vigente como sugerencia REVIEW mostrada
  (`hibrido-v2`) con la v2 REVIEW nula intacta (sin vencidas vigentes), el de
  fecha vigente futura fuera del pool por FSRS y el sin valoración fuera.
- Batería completa del backend (`./mvnw test`, desde `backend/`):
  **387 pruebas, 0 fallos, 0 errores, 1 omitida**, BUILD SUCCESS (+5 pruebas
  nuevas sobre las 382 previas). Reloj: inspección de `FsrsShadow` sin ningún
  `now()` de pared (solo menciones en Javadoc); todo `computedAt` entra por
  parámetro, con `WorkspaceApi`/`HybridShadow` inyectándolo como antes.

## Fase 4 #58 — Proyecciones canónicas, deduplicación y evaluación temporal (2026-12-14)

- Alcance: solo proyecciones (`Taxonomy`, `BktShadow`, `EloShadow`,
  `PrerequisiteGraph`, `HybridShadow`), foto única de captura en
  `Learning.captureObservation`, servicio nuevo `TemporalTrials` con endpoint
  `GET /api/v1/learning/temporal/{bkt|elo|fsrs}`, tests y esta documentación.
  Sin migración, sin recalibrar, sin reescribir hechos ni `TemporalEvaluation`.
- RED (TDD): tests nuevos en `TaxonomyTest` (resolución canónica),
  `BktShadowTest` (variante «bucles» + testigo/solape compartidos; grupo con
  representante EXCLUDED sin aporte), `EloShadowTest` (solape + mismo
  `attemptId`: aplicadas=1, `posteriorIgnored`=2), `PrerequisiteGraphDbTest`
  («bucles» cuenta para Bucles en readiness; «Bucles simples» no) y
  `TemporalTrialsTest` (extracción sin fuga, abstención Elo sin ancla
  congelada, FSRS solo valorados, ventana y endpoint). La primera ejecución
  falló en compilación por los símbolos nuevos ausentes (RED esperado).
- GREEN dirigido (PostgreSQL 17 vía Testcontainers, Flyway V1–V14; sin base
  personal): `./mvnw test -Dtest=TaxonomyTest,BktShadowTest,EloShadowTest,PrerequisiteGraphDbTest,TemporalTrialsTest,LearningObservationCaptureTest,HybridShadowTest,ObservationsTest`
  → ver conteos en el informe de la fase. `HybridShadowTest` adaptó su seam de
  pausa (antes `Catalog.evidenceClassification`, ya no llamado en captura) a
  `EloShadow.afterObservation`, conservando la intención de concurrencia.
  El empate cronológico de `BktShadowTest` se sembró en dos retos porque dos
  sesiones del mismo reto a/igual ventana ahora se deduplican por diseño.
- UNKNOWN nunca cuenta como fallo: la elegibilidad v1 sigue siendo solo
  positivos revisados; lo no elegible o deduplicado no genera negativos.

## Copias restaurables y reconstrucción exacta (R-608/R-610/R-611, fase 5, 2026-12-15)

- Copia **v5** cuando existen anclas Elo: incluye la tabla `elo_anchor` portable (tupla completa); restore v5 la conserva y el rebuild respeta la fila fijada frente a reclasificaciones. v1–v4 siguen aceptándose (en v<5 las anclas se reconstruyen desde las observaciones, como antes).
- Exportación ⊆ restauración: se mide tras cerrar trabajos interrumpidos, se rechazan tablas >20000 filas o copias >32 MiB UTF-8 (sin entregar nada), y se ejecuta la misma validación profunda sobre lo exportado antes de devolverlo.
- Validación previa a cualquier escritura: conjunto exacto de tablas por versión (versión integral), PK/UNIQUE reales (incl. `learning_observation.id`/`session_id` por separado y `draft (problem_id,language)`), FK principales a problemas/sesiones, informe `adaptive_decision` completo (mode/calibrated, familias exactas, candidatos únicos con problema y concepto, `v2Suggestion` objeto o nula, `decided_at` = `computedAt`, `model_versions` coherente), elección (`chosen_at` dentro de la sesión, familia/repaso y opción ofrecida) y anclas (nivel 1–5, dificultad finita, longitudes). Todo rechazo es `Api.invalid` antes de abrir la transacción de restauración; el rollback transaccional queda como red.
- `elo_anchor` entra en el conjunto personal: un destino solo con anclas ya no supera el chequeo de espacio vacío.
- Pruebas: `RestorationTest` 19 (ancla portable v5 tras borrar/restaurar, informe manipulado rechazado sin tocar generación ni conteos, export rechazado con 20001 filas y con >32 MiB reales en UTF-8), más regresiones actualizadas en `EloShadowTest`, `LearningObservationCaptureTest` (reconstrucción desde v3/v2 sin anclas en la copia) e `HybridShadowTest` (91 dirigidas en verde).

## Fase 6 #60 — Actividad por reto, familias no vacías y AC en captura (2026-12-15)

- Alcance: solo backend (`Learning`, `BktShadow.attemptIdOf`), sus tests y
  esta documentación junto a `docs/learning-engine.md`. Sin migración, sin
  recalibración, sin tocar `evidenceSessions`/`SESSION_W` de `pedagogia-v1`
  ni el frontend. PostgreSQL 17 vía Testcontainers; sin base real/personal.
- Cambios: (1) `activityEvidence` pasa del `LIMIT 300` global a las 3 últimas
  ejecuciones por problema en 60 días (`ROW_NUMBER() PARTITION BY problem_id`);
  (2) `hybridSnapshot` rellena `NEXT` (sin actividad reciente, nivel/id) y
  `REINFORCE` (sin aplicación autónoma vigente y con actividad reciente,
  actividad/nivel/id) solo cuando el pool v2 está vacío y no hay arranque en
  frío, sin duplicar retos entre familias y sin tocar la referencia v2
  (`REVIEW` vacío se respeta); (3) capturas nuevas con política
  `oportunidades-v2`: testigo local `MATCH` o AC oficial sobre la revisión
  exacta de la sesión registrada antes del cierre (una sola oportunidad si
  hay ambos, con `officialId` en la evidencia; solo AC ⇒ `outcome='AC'` sin
  `attemptId`, deduplicado como `official:{id}`); WA/otros veredictos no
  crean testigo; la autonomía sigue siendo la declarada. Las filas viejas
  conservan `oportunidades-v1` y la evidencia oficial viaja en el JSON ya
  existente de la copia v5.
- RED (TDD): 7 fallos por la causa esperada — actividad del reto expulsada
  del top-300 (tamaño 0), `NEXT`/`REINFORCE` híbridos vacíos sin relleno,
  AC sin MATCH ⇒ `EXCLUDED`, MATCH+AC sin `officialId` y política aún
  `oportunidades-v1` —; WA y AC en otra revisión ya eran guardas verdes.
- GREEN dirigido: `./mvnw test -Dtest=HybridShadowTest,ObservationsTest,LearningObservationCaptureTest,RecommendationsTest,RestorationTest` →
  **134 pruebas, 0 fallos, 0 errores, 1 omitida** (benchmark gated).
  Incluye los casos de AC (sin MATCH ⇒ INCLUDED y BKT=1; MATCH+AC ⇒ una
  oportunidad; otra revisión no cuenta; WA sin testigo; asistida con AC
  sigue `ASSISTED`; recierre idempotente) y el roundtrip de copia con
  `officialId`. La expectativa heredada de
  `firstCompletedSessionKeepsExplorationWithoutGoalsOrDueReviews` se
  actualizó: sin aplicación autónoma vigente, el relleno REINFORCE muestra
  primero el reto practicado y NEXT conserva la exploración en segundo lugar.
- Batería completa del backend (`./mvnw test`): **418 pruebas, 0 fallos,
  0 errores, 1 omitida**, BUILD SUCCESS.

## Corrección A/B de la auditoría Astra — captura en el cierre normal (fase 1 backend, 2026-12-15)

- Alcance: solo backend (`Practice`, `Learning`, `Backup`), migración aditiva
  V15 sobre `official_result`, tests PG17 reales y `docs/learning-engine.md`.
  Sin frontend, sin cambios en `pedagogia-v1`, sin formato de copia nuevo
  (sigue v5). Base `e3a9a53`; sin commits en esta entrega.
- Cambios: (1) V15 añade `declared_at` (servidor al declarar; legado `NULL`),
  `client_operation_id`, `session_id` y `corrects_id` (FK diferidas), único
  parcial `(problem_id, client_operation_id)` e índices parciales de captura
  por revisión/sesión para `AC`; (2) `Practice.Declare` admite los tres
  campos opcionales (constructor y JSON antiguos compatibles) con
  idempotencia real por operación (secuencial y concurrente; mismo id con
  payload distinto, 409) y validación de pertenencia de sesión/corrección;
  (3) la captura `oportunidades-v2` acepta como testigo el AC anterior al
  cierre sobre la revisión exacta o vinculado por `session_id` a igual
  código/lenguaje que la revisión de cierre (`declared_at <= finishedAt`;
  legado `NULL` por `submitted_on` UTC), sin deducir por texto y sin
  reescribir observaciones con AC tardíos; (4) en el cierre, código omitido
  (`null`) recupera el borrador y código explícitamente vacío/solo espacios
  cierra sin revisión (`EXCLUDED sin_revision`); los repasos siguen
  exigiendo código no blanco. `Backup` solo valida lo presente en copias
  v1–v5 (unicidad sin nulos y enlaces del mismo reto).
- RED (TDD): `explicitBlankCodeAtCloseDoesNotRecoverSavedDraft` fallaba por
  la causa esperada (recuperaba el borrador; 2 pruebas, 1 fallo) y la nueva
  API `Declare` no compilaba (4 sitios) antes de implementar.
- GREEN: `./mvnw test -Dtest=LearningObservationCaptureTest,RestorationTest`
  → **50 pruebas, 0 fallos**; con `SessionsReviewTest` adaptado al nuevo
  contrato dirigido → **57 pruebas, 0 fallos**. Se elimina el doble
  `PredeterminedPractice` del flujo AC feliz (hito A → AC con sesión →
  cierre que crea revisión nueva con el código de A ⇒ `INCLUDED` con
  `officialId`, autónoma y asistida) y se cubren: AC sin vínculo con igual
  texto ⇒ `EXCLUDED`, legado `declared_at` nulo (cuenta/contraejemplo por
  fecha), reintento secuencial y concurrente = 1 fila, mismo id distinto
  payload = 409, AC tardío sin reescritura, `""` explícito tras `MATCH` con
  borrador ⇒ sin revisión recuperada, `null` omitido ⇒ recupera, cierre sin
  código ni borrador ⇒ `sin_revision`, WA/CE sin testigo ni negativo y
  roundtrip de copia v5 con las columnas V15. La expectativa heredada
  `nonReviewCloseWithBlankCodeFallsBackToDraftInsteadOfEmptyRevision` se
  adaptó a código omitido (`null`).
- Batería completa del backend (`./mvnw test`, JDK 21, PostgreSQL 17 vía
  Testcontainers, Maven offline): **430 pruebas, 0 fallos, 0 errores,
  1 omitida** (`HybridShadowTest.readOnlyModelBenchmark`, gated
  preexistente), BUILD SUCCESS.

## Cierre técnico Astra y plantillas — 2026-12-15

Base `develop` `0a0d0c3` (V17). Comprobación local de R-105, R-112 y
R-611; F-004–007, F-014/015, INV-01 y alcance parcial de E2E-02.

- **Instancia:** HTTP 200 tras reiniciar. Preferencia y política efectiva
  `hibrido-v2`, `fallbackFamilies` vacío. Consultar el panel registra una
  impresión. R-607 sigue pendiente de validación empírica.
- **Java:** no estaba Zulu 7u352 en la ruta prevista. Se comprobó el JDK
  local Zulu 7u285 con `java -version`, `javac -version` y la sonda aislada
  antes de configurar `RETOLAB_SANDBOX_JDK7` en el entorno privado.
  `/api/v1/services` confirma compilador y JVM 7 reales; no acredita
  equivalencia de hardware o límites con el juez. Corrección del recuento
  histórico: seis esquemas por cuatro variantes son **24**, no 36.
- **Astra en la base:** Chromium, API real, PostgreSQL 17 desechable y
  runner aislado. Reto 116, `public class solution`, muestra pública
  `MATCH`. Tras editar el borrador, AC declarado en Historial sobre la
  revisión anterior, con sesión y operación; reintento secuencial, una
  fila oficial. Restituido el borrador inicial, cierre desde la interfaz,
  una observación `INCLUDED` con ambos testigos y autonomía declarada.
  Dos repasos sucesivos sin revelar el código anterior. Apertura por URL,
  sesiones y ejecución vía API; no se consultó al juez.
- **Catálogo real en Chromium, base y rama correctiva:** 595 contador,
  149 EOF, 217 cero, 295 neutra. Tras recargar, 621 mantuvo texto y 635
  vacío intencional, ambos con su misma versión de servidor. En 155 la
  base proponía `valor == 0` solo por la etiqueta `SENTINEL`, aunque
  la entrada describe dos enteros y no especifica la parada. Regresión
  roja y verde en `templates-schemes.spec.ts`: la rama usa plantilla
  neutra cuando la entrada no confirma la condición del catálogo.
  La detección sigue siendo heurística; la elección manual prevalece.
- **Recuperación:** restauración transaccional del volcado preventivo
  permanente en PostgreSQL 17 sin red. Comparación local de multiconjuntos
  por tabla proyectando V17 a las columnas de la copia V14: todas las
  filas originales presentes, misma generación. No se restauró sobre
  la instancia personal. No cubre almacenamiento local del navegador.
- **Rama correctiva:** `scripts/task check` correcto (491 pruebas,
  una omitida, cero fallos o errores, build correcto). Playwright
  `templates-schemes.spec.ts` y `astra-j-frontend.spec.ts`: 26/26
  entre pruebas directas y dobles HTTP, aparte del recorrido real anterior.

## Corrección E/F de la auditoría Astra — restauración profunda y destino limpio (fase 3 backend, 2026-12-15)

- Alcance: solo backend (`Backup`, tests PG17 reales y esta nota). Sin
  frontend, sin migración nueva y sin cambio de formato (siguen v1–v5).
  Base `4143e30`; sin commits en esta entrega.
- E (validación profunda antes de escribir, rechazo `entrada_invalida` sin
  tocar el destino): `learning_observation` exige sesión del mismo problema,
  revisión del mismo problema e igual lenguaje si ambos están presentes,
  `started_at <= finished_at`, coherencia V8/captura (`INCLUDED` ⇒ categoría
  resuelta/repaso, concepto no nulo y `REVIEWED` en las resueltas; `EXCLUDED`
  ⇒ `INSUFFICIENT_EVIDENCE`) y al menos un testigo válido ligado a la
  observación (`attemptId` en `execution_case` de la copia del mismo
  problema con `result->>'outcome'='MATCH'` y, si el ítem los trae,
  `executionId`/`testId` coincidentes; u `officialId` AC del mismo problema
  ligado por `revision_id` de la observación o por `session_id` cuando la
  copia trae los campos V15; coherencia de `outcome`: con intento ⇒ `MATCH`,
  solo oficial ⇒ `AC`, ambos ⇒ `MATCH`; toda referencia afirmada inválida
  rechaza).
  `elo_anchor` con `elo-v1` exige la `D` exacta del mapeo por nivel y una
  `anchor_key` coherente con la preferencia de `EloShadow.anchorKey` sobre
  los campos presentes. `practice_session` valida revisión del mismo
  problema y orden temporal; `execution_case` exige su ejecución;
  `official_result` exige revisión del mismo problema. Los campos/tablas
  ausentes en copias viejas (v1–v4 sin observaciones, v5 pre-V15 sin columnas
  nuevas) se omiten sin rechazar por ausencia. `export()` aplica la misma
  validación: una copia que la restauración rechazaría no se entrega.
- F (destino limpio): un espacio cuya única personalidad sean filas
  `adaptive_decision` con captura mostrada (`decisiones-adaptativas-v1:shown`,
  la que crea `GET /learning/experiment/dashboard/main`) y sin ninguna
  `adaptive_choice` ya no se rechaza; esas impresiones se sustituyen dentro
  de la misma transacción de restauración por las de la copia. Decisión
  documentada en `Backup.restore`: cualquier elección, una captura explícita
  (`PUT /decisions`, también las legadas sin sufijo) o el resto de tablas
  `PERSONAL` mantienen el rechazo «espacio sin datos personales».
- RED (TDD): conjunto dirigido de 12 pruebas en `RestorationTest` con
  **6 fallos + 1 error** por la causa esperada (mutaciones aceptadas y
  restauración bloqueada tras `dashboardMain()`); 5 guardas verdes ya correctas
  (explícita, elección, roundtrip derivado, rollback por trigger y v1 genuino).
- GREEN: `RestorationTest` **36/36** (12 mutaciones de un campo con destino y
  generación intactos, roundtrip derivado v1–v5 desde una exportación real —
  tablas según `includes()`, `language` retirado en v1, `recommender` retirado
  en v1/v2 —, rollback con trigger que falla al insertar en aprendizaje y los
  tres escenarios F). `backupFormatV1Compatibility` restaura ahora un v1
  genuino derivado, no la exportación corriente.
- Batería completa del backend (`./mvnw test`, JDK 21, PostgreSQL 17.12 vía
  Testcontainers, Maven offline): **448 pruebas, 0 fallos, 0 errores,
  1 omitida** (`HybridShadowTest.readOnlyModelBenchmark`, gated preexistente),
  BUILD SUCCESS. Los helpers de `BktShadowTest`, `EloShadowTest` e
  `HybridShadowTest` recibieron un testigo oficial AC genuino en sus
  observaciones sintéticas para que las exportaciones de reconstrucción sean
  copias coherentes (antes insertaban INCLUDED con evidencia vacía).
- Revisión independiente (P1 ligadura del testigo + P2 cobertura): RED de
  15 pruebas nuevas con **6 fallos** exactos en las mutaciones P1
  (`result=DIFFERENT`, `attemptId` de otro reto, `executionId` inventado y
  distinto, `testId` distinto, testigo solo-oficial con `outcome=MATCH`);
  las 9 de cobertura P2 ya pasaban. GREEN: `RestorationTest` **51/51**
  (incluye `started>finished` en observación y sesión, `EXCLUDED` con
  categoría resuelta, INCLUDED sin concepto o sin `REVIEWED`, `officialId`
  inexistente, revisión oficial inexistente, `export()` rechazando una BD
  sembrada incoherente por SQL y captura legada sin sufijo `:shown`
  bloqueando la restauración) y dirigida de aprendizaje
  (`LearningObservationCaptureTest,EloShadowTest,BktShadowTest,HybridShadowTest,ObservationsTest,FsrsShadowTest`)
  **148 pruebas, 0 fallos, 0 errores, 1 omitida**. Los helpers de
  Bkt/Elo/Hybrid siembran ahora sesión y observación con la revisión testigo
  de su AC, como exige la ligadura.

## Corrección G/H de la auditoría Astra — foto inicial y canonicalización (fase 4, 2026-12-15)

- Alcance: solo backend (`Learning`, `TemporalTrials`/`TemporalEvaluation`,
  `BktEvaluation`, `PrerequisiteGraph`, `Hybrid`/`HybridShadow`/
  `RankingEvaluation`, `Taxonomy`, `Backup`), migración aditiva V16, tests
  PG17 reales y documentación del contrato. Sin frontend. Base `85b9b06`
  (A–F integradas; V15 incluida); sin commits en esta entrega.
- G: V16 añade `start_level` (1–5), `start_concept` (1–150) y
  `start_classification_version` (1–255) a `practice_session` y
  `learning_observation`. `startSession` congela en su transacción de
  escritura la clasificación revisada vigente (nivel, huella de
  `Catalog.reviewedLevel` y concepto primario; sin revisión utilizable,
  todo NULL, nunca provisional) y `captureObservation` copia la foto a la
  observación sin tocar `pedagogia-v1`/`oportunidades-v2`.
  `TemporalTrials` extrae BKT/Elo en una única foto repetible de solo
  lectura por ensayo y usa la foto inicial (concepto y versión de ancla);
  la fila legada con `start_*` NULL se abstiene. La copia v5 viaja completa;
  la validación de restauración solo exige rango/longitud si el campo viene
  presente (copias pre-V16 restauran a NULL).
- H: `BktEvaluation` agrupa por nombre canónico y deduplica las filas
  elegibles con la misma proyección que la sombra; `PrerequisiteGraph`
  deduplica el conteo elegible sobre el universo elegible y el atribuible
  sobre todas las filas con concepto (estado CON/SIN evidencia intacto);
  objetivo y diversidad del híbrido comparan por `Taxonomy.conceptIdentity`
  en ambos lados (desconocido = texto normalizado como identidad propia).
- RED (contraejemplos Astra): diversidad híbrida `[1,2,3]` frente a
  `[1,3,2]` y diversidad de ranking `3.0` frente a `2.0`; evaluación BKT
  `totalConcepts=2`/`n=2` y grafo `eligible=2` frente a `1` con alias y
  mismo testigo; extracción temporal imposible sin columnas V16. GREEN
  dirigidas (`TemporalTrialsTest,TemporalEvaluationTest,BktEvaluationTest,
  PrerequisiteGraphDbTest,HybridTest,HybridShadowTest,
  LearningObservationCaptureTest,RestorationTest`): **475** en la batería
  completa del backend (`./mvnw -o test`, JDK 21, PostgreSQL 17 vía
  Testcontainers, Maven offline): **0 fallos, 0 errores, 1 omitida**
  (`HybridShadowTest.readOnlyModelBenchmark`, gated preexistente), BUILD
  SUCCESS. Incluye la sonda G (inicio nivel 1 → MATCH → reclasificar a
  nivel 5 → cierre: predicción temporal con ancla de inicio `0,909` con
  R=1200/D800, prefijo estable al añadir ensayos posteriores y abstención
  legada), la copia v5 con `start_*` (roundtrip completo, copia sin campos
  restaurando a NULL y `start_level=9` rechazado) y los alias
  `Bucles`/`bucles` en evaluación, grafo, objetivo y diversidad.

## Revisión matemática G/H — cierres P2/P3 previos a integración (2026-12-15)

- P2-1 (copia): `Backup.validateCopiedTables` exige ahora que los tres
  `start_*` de cada `learning_observation` coincidan con los de su
  `practice_session` en la copia (ausente = NULL; pre-V16 NULL=NULL no
  rechaza). RED: 3 mutaciones por campo solo en la observación restauraban
  sin error; GREEN: rechazo `entrada_invalida` con destino y generación
  intactos (`mutatedObservationStart{Level,Concept,Version}Mismatch…`).
- P2-2 (universo de deduplicación): `BktEvaluation` deduplica sobre TODAS
  las filas y filtra elegibles después, como `BktShadow`/`TemporalTrials`.
  RED: primera fila EXCLUDED y segunda INCLUDED con el mismo testigo
  contaba `n=1`; GREEN: test cruzado evaluación/sombra = **0** en ambas.
  Comentarios de `BktEvaluation` y de esta sección de contrato
  (`docs/learning-engine.md`) corregidos sin la afinidad sin matizar previa.
- P3(a): primario revisado degenerado (vacío/>150/ausente) anula la tripleta
  `start_*` completa en `Learning.startSession` (RED: foto parcial nivel=1;
  GREEN: todo NULL, test dedicado). P3(c): ventana READ COMMITTED de la
  foto inicial documentada en el código y en `learning-engine.md` (SELECT
  único coherente en su instante, sin bloquear la clasificación; lo
  concurrente posterior lo ve la sesión siguiente).
- P3(b): el grafo conserva la deduplicación ciega al concepto de la sombra
  (opción mínima coherente; no se introduce dedup por (reto,testigo,
  concepto) solo en el grafo) con coma explícita en código y docs: un
  testigo/solape compartido entre dos conceptos del mismo reto lo consume
  la primera fila y el segundo puede perder su único elegible/atribuible y
  bajar de estado (caso límite; fuera de él, el estado no cambia). Fijado
  por test cruzado (`sharedWitnessAcrossConceptsIsConsumedByFirstRowLikeInShadow`:
  Bucles CON_EVIDENCIA/1, Enteros SIN_DATOS/0 y sombra Enteros=0/Bucles=1).
- GREEN: dirigidas afectadas (`RestorationTest,BktEvaluationTest,
  LearningObservationCaptureTest,PrerequisiteGraphDbTest,
  PrerequisiteGraphTest,BktShadowTest,TemporalTrialsTest`) **132/132**;
  batería completa del backend (`./mvnw -o test`, JDK 21, PostgreSQL 17 vía
  Testcontainers, Maven offline): **481 pruebas, 0 fallos, 0 errores,
  1 omitida** (`HybridShadowTest.readOnlyModelBenchmark`, gated
  preexistente), BUILD SUCCESS. Sin commits.

## Bloque final I + J-backend + K (auditoría Astra, 2026-12-15)

- Alcance: solo backend Java/PostgreSQL (`Learning`, `FsrsShadow`,
  `HybridShadow`, `AdaptiveDecisionApi`, `AdaptiveDecisions`,
  `RankingEvaluation`) y sus tests; sin frontend, sin migraciones y sin
  commits. Base `992fb84`.
- I1 (cola sin truncar): `Learning.activityData` ya no lleva `LIMIT 40` en
  la consulta de vencidos previa al filtro de elegibilidad de
  `computeSuggestions`. RED: 40 aparcados vencidos + 1 activo vencido ⇒ el
  activo no aparecía en `reviews` ni en la sugerencia `REVIEW`. GREEN:
  `RecommendationsTest#fortyParkedDueProblemsDoNotHideThe41stActiveDueProblem`.
- I2+K2 (listado FSRS por el corte y por lotes): `FsrsShadow.report` sin
  problema filtra por `finished_at < computedAt` (estricto) antes de contar
  y limitar a 200, lee todas las valoraciones disponibles en una sola
  consulta agrupada en memoria (replay con el orden `finished_at`/UUID sin
  signo de PostgreSQL) y los `review_at` en una sola consulta. RED: corte
  con valoraciones solo posterior y exactamente en el corte ⇒ total 3 en vez
  de 1. GREEN:
  `FsrsShadowTest#listingUniverseIsFilteredByCutBeforeCounting` (la igualdad
  exacta sigue fuera) y `listingIsBoundedAt200WithTotalAndTruncated` con el
  fixture sembrado antes del corte (201/200 tras el corte).
- J-backend (explicaciones honestas): «toca repasar este ejercicio» solo
  con factor `repaso == 1.0`; «Exploración inicial…» solo con `coldStart`
  real de la familia; fuera de frío y sin frase sobre umbral, texto neutro
  sobre clasificación del catálogo y señales disponibles, sin afirmar
  ausencia de evidencia. `fallbackReason` (nombre de la excepción) sale del
  JSON público de `dashboardMain`; el motivo sigue en el log. RED: fecha a
  30 días (urgencia ≈0,667) producía «toca repasar…» y el fallback exponía
  `fallbackReason`. GREEN: tres regresiones nuevas en `HybridShadowTest`
  (futura neutra, vencida a 1.0, frío) y `$.fallbackReason` ausente en
  `persistentReadFailureKeepsFallbackAndBoundsRetries`.
- K1 (lectura FSRS única por foto): `Learning.hybridSnapshot` calcula una
  vez el mapa problema→`ProblemShadow` de los elegibles sin fecha vigente,
  lo pasa a `addReviewPool` y lo expone en `HybridSnapshot`;
  `HybridShadow` lo consume sin releer. Mismo ranking: la batería de
  `HybridShadowTest` pasa sin cambiar expectativas, salvo el fixture de
  pausa de `restoreBetweenModelReadsKeepsOneCompleteGeneration`, que ahora
  inyecta el `FsrsShadow` pausado en `Learning` (donde ocurre la única
  lectura) conservando la aserción de generación completa.
- K3 (cohortes): `AdaptiveDecisions.evaluate` incluye
  `model_versions.observations` en la clave de cohorte
  (`…:obs=<valor|sin-registrar>`) y `RankingEvaluation.Result` lleva el
  campo constante `measure` = «coincidencia con la elección registrada».
  RED: `measure()` inexistente (error de compilación del test nuevo).
  GREEN: `evaluateSeparatesObservationsVersionAndDeclaresChoiceMatchMeasure`
  (dos decisiones idénticas salvo versión de observaciones en cohortes
  separadas) y expectativas de cohorte actualizadas en los tests de
  frío/origen mostrado.
- Ejecución (JDK 21, PostgreSQL 17 vía Testcontainers, Maven offline):
  dirigidas `RecommendationsTest,FsrsShadowTest,FsrsShadowReplayTest,
  HybridShadowTest,TemporalEvaluationTest,HybridTest` verdes tras el ajuste
  del fixture K1; batería completa `./mvnw -o test`: **487 pruebas
  (+6 sobre las 481 de la base), 0 fallos, 0 errores, 1 omitida**
  (`readOnlyModelBenchmark`, gated preexistente), BUILD SUCCESS.

## Plantillas por esquema de entrada (frontend, 2026-12-15)

- Causa raíz: el esquema salía solo de `pedigogy.scheme` (casi siempre
  `GENERIC`); la plantilla Java usaba `resolverCaso(in)` con un centinela
  que siempre devolvía `false` y un EOF sin aviso de consumo; y la
  plantilla inicial se decidía por `initial.code == null`, no por la
  existencia del borrador.
- Corrección: detección conservadora desde el enunciado (nunca desde las
  muestras; condición cero explícita para centinelas; guarda de negación;
  `GENERIC` ante la duda), plantillas Java con `static Scanner in` y
  `casoDePrueba()` para los seis esquemas (C/C++ con `SENTINEL_MULTI`),
  aplicación inicial solo sin borrador del servidor (`version == null`;
  un `""` guardado se respeta), selector con Automática/manual y
  restablecer con confirmación y revisión previa, persistencia de la
  elección manual en la ficha, y en repaso solo respaldo local por sesión.
- Evidencia: compilación de las 36 variantes generadas con
  `javac --release 7`, `gcc -std=c17` y `g++ -std=c++11` (sin JDK 7 real
  en este entorno: nivel de bytecode/API 7 sobre JDK moderno);
  `templates-schemes.spec.ts` **14/14** contra preview con dobles solo
  HTTP (detección, aplicación inicial, `""` respetado, confirmación,
  repaso sin historial ni ficha, cambio de lenguaje). Revisión
  independiente: APTO tras cerrar los falsos positivos del detector.

## Esquema SENTINEL_MULTI (plantillas por esquema, 2026-12-15)

- Alcance: solo backend. Base `6913fda`, rama
  `fix/templates-input-schemes`, sin commits en esta entrega. Migración
  aditiva V17: sustituye el CHECK de `study.input_scheme` (patrón DO-block
  de V9) para admitir `SENTINEL_MULTI` junto a los cinco valores de V1;
  `Practice.Scheme` gana el mismo valor exacto. Las copias v1–v5 anteriores
  restauran igual; una copia con `SENTINEL_MULTI` exige BD ≥ V17.
- Catálogo tolerante: `Catalog.resolveScheme` degrada a `GENERIC` cualquier
  `pedagogy.scheme` ausente o desconocido (RED previo:
  `IllegalArgumentException: No enum constant …ESQUEMA_FUTURO_DESCONOCIDO`
  al leer el catálogo) en vez de romper la lectura con un 500.
- Copia de seguridad: `Backup.validateCopiedTables` no valida
  `input_scheme` por lista blanca (sin cambios); la restauración lo admite
  por el CHECK V17 al poblar `study` vía `jsonb_populate_recordset`.
  Verificado por roundtrip completo exportar → borrar → restaurar.
- Ejecución (PostgreSQL 17 vía Testcontainers, `./mvnw test`): dirigidas
  nuevas (roundtrip en `Practice`, esquema desconocido y `SENTINEL_MULTI`
  en catálogo, restauración de copia) **4/4**; clases
  `PracticeTest,CatalogCoverageInventoryTest,RestorationTest` **80/80**;
  batería completa del backend: **491 pruebas, 0 fallos, 0 errores,
  1 omitida** (`HybridShadowTest.readOnlyModelBenchmark`, gated
  preexistente), BUILD SUCCESS.

## Flujo de práctica tras Astra

2026-12-15 · base `c951db5` → `fix/flujo-practica-astra`. R-105/R-611,
F-004–007 y F-010–014, F-017, NF-011, INV-01/04–06/14. En Chromium
contra la instalación local, la elección de otro reto devolvía 409 por
sesión activa, seleccionar EOF solo alteraba la previsualización y el AC
solo aparecía en Historial. Las pruebas previas abrían el editor por URL,
partían sin sesión conflictiva, pulsaban Aplicar y buscaban AC en Historial.

**Reproducción de la regresión integrada.** Usar exclusivamente PostgreSQL
17 desechable recién sembrado, con muestras de la selección inicial, API,
runner aislado y web de la misma revisión. Esperar a que termine la importación.
Desde `frontend`, indicar la URL y la generación comprobada de esa base:

```bash
RETOLAB_E2E_URL="$URL_DE_PRUEBA" ALGORA_E2E_GENERATION="$GENERACION_DE_PRUEBA" \
  ./node_modules/.bin/playwright test tests/flujo-real.spec.ts --workers=1
```

Chromium, Java 21 para el servidor, Zulu 7u285 para las soluciones,
Flyway V18, Bubblewrap y cgroups: **5/5**. Solo se sustituye el formulario
del juez externo; el AC es una declaración de prueba. Resultados:

- Inicio → recomendado 116 → escritura → Plan 217 → suspensión → retomar
  116 → plantilla con revisión recuperable → MATCH → preparar envío →
  editar y recargar → declarar AC anterior → reintentar → volver al
  código aceptado → cierre sin repaso. En PostgreSQL, sesión `101a2621`,
  revisión enviada `f467f8b8`, operación `eea61a1d`, una observación
  `71a897ba` con ambos testigos. BKT contó una observación correcta,
  Elo una aplicación y el híbrido reflejó la necesidad del concepto.
  No se exige que cambie el primer recomendado.
- AC sin ejecución en 635: un testigo oficial, `ASSISTED_SOLVED` sin
  autonomía declarada, actualización de BKT y Elo, sin valoración FSRS.
- Seis esquemas en Java, C y C++, lector rápido, recargas y revisión del
  borrador vacío. El cambio de plantilla no acredita por sí solo que un
  esqueleto sin completar resuelva el reto.
- Repaso directo protegido hasta conocer la sesión, recuperación de código
  local, otro repaso aislado, cancelación, cambio desde Inicio y Catálogo,
  reintento de la misma decisión, pestaña obsoleta y dos reanudaciones
  concurrentes (200/409). Una traza reveló que la lista de suspendidas
  podía llegar antes que la activa: se espera a conocer ambas para retomar.

Revisiones independientes de arquitectura y seguridad. Pruebas sobre
pausas, testigos incompatibles y rollback de copias; limpieza de metadatos
de envío verificada con borrado explícito en una base desechable aparte.
La suite anterior de 45 casos de frontend incluye dobles HTTP y se
contabiliza aparte. R-607 sigue pendiente: no se evaluó eficacia pedagógica.

### Cambio entre recomendaciones (2026-12-16)

Base `8882ccc`, R-105/R-609/R-611, F-014/015, INV-09. P1: Inicio 116 → Inicio
217 → Suspender y cambiar: elección 200, pausa 200, misma decisión 409;
repetir, reintentar y recargar reproducían el conflicto sin activa. El caso
anterior pasaba por Plan y no consumía dos recomendaciones. `fetch` ya usaba
no-store. Corrección: nueva oferta al elegir, cambio transaccional y validación
del destino del reintento. P1 adicional: práctica y repaso en una pausa se
deduplicaban indebidamente; la revisión independiente detectó además que
`now()` anticipaba el inicio unos 9 ms frente a la pausa. P2: 400 fallos
idénticos ocultaban otra revisión de los últimos 30 días. RED/GREEN en
HybridShadowTest, TemporalTrialsTest y ObservationsTest.

En PostgreSQL 17 desechable tras completar la importación de muestras, sin
sesiones, preparar únicamente el repaso de hoy:

```sql
INSERT INTO study(problem_id,version,work,favorite,notes,private_statement,review_at)
VALUES (217,gen_random_uuid(),'REVIEW',false,'','',current_date);
```

Desde frontend, con `RETOLAB_E2E_URL` y `ALGORA_SWITCH_GENERATION` de esa
instancia, ejecutar `node_modules/.bin/playwright test cambio-real`. Comprobar
ambos títulos antes de empezar: durante la importación puede faltar el segundo.
Chromium, Spring Java 21 y runner Zulu 7: 1/1 (doble clic, atrás, 116 → 217 →
621, recarga, alternancia, rollback de 409, desconexión y recuperación), más
5/5 de `flujo-real` con estado inicial independiente. Solo se simuló el juez
externo. Por separado 27 pruebas de interfaz con dobles. `scripts/task check`:
504 aprobadas, un benchmark optativo omitido y build web correcto.

El mismo caso continúa sin truncados externos: borrador de #116 conservado
al suspender y reanudar desde Plan, Catálogo y Progreso —estas dos últimas
no exponían las sesiones suspendidas (P2 corregido añadiendo el conmutador
de sesión a ambas, con una única instancia en Progreso)—; dos pestañas
confirman a la vez la reanudación del mismo repaso dejando una única sesión
activa, sin nuevas elecciones (`/choice` sigue en 2) y sin observaciones.
Los dos casos de `catalogo.spec.ts` sobre el reto 212 requieren la siembra
de CI y no corren contra esta base de muestras.
