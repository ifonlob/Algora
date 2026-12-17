# 2. Descripción funcional

## Visión general del sistema

Algora es una aplicación web local, privada y monousuario para practicar programación competitiva a partir de problemas reales de ¡Acepta el reto! en Java, C y C++. El estudiante abre un reto con una muestra cuando está disponible, escribe en un borrador por lenguaje, ejecuta con perfiles locales de compatibilidad y cierra la sesión con una reflexión. Cada resultado queda ligado a la revisión exacta de código que lo produjo. El motor adaptativo combina señales de práctica y repaso para sugerir el siguiente paso, siempre como hipótesis explicable y sin calibrar empíricamente.

Técnicamente, el flujo principal se construye con:

- **Frontend:** React 19, TypeScript, Vite 8 y CodeMirror 6. El navegador consume la API local del mismo origen mediante proxy de Vite en desarrollo; en la release, Spring Boot sirve la web compilada.
- **Backend:** Spring Boot 3.5, Java 21, JDBC (sin JPA), Jackson y Flyway. API local en `/api/v1` con cabeceras `X-RetoLab: 1` y `X-RetoLab-Workspace`.
- **Datos:** PostgreSQL 17 mediante Docker Compose, con migraciones Flyway versionadas (V1–V16).
- **Ejecución:** runner Python 3 separado, Bubblewrap y cgroups v2 mediante systemd de usuario en Linux; JDK 7 real opcional, OpenJDK 17 (`--release 7`), GCC C17 y G++ C++11.

Los módulos lógicos del backend son: catálogo y fuentes, cuaderno, pruebas y corrección, ejecución, tutor, aprendizaje, datos personales y configuración/operación (detalle en `ARCHITECTURE.md` §3.1).

## Usuarios objetivo

Un único rol funcional en el MVP: **coordinador de su propio aprendizaje** (estudiante individual). No existe autenticación remota ni roles múltiples (profesor/administrador). El alumno usa su propio equipo, desde fundamentos hasta técnicas avanzadas, y necesita iniciar sesiones cortas sin preparar manualmente un proyecto ni copiar entradas, así como mantener sesiones prolongadas de lectura y concentración.

## Funcionalidades principales implementadas

Cada funcionalidad se describe con su alcance real. Ninguna se presenta como implementada si solo consta como propuesta en el roadmap o en `DESIGN.md`.

### F-001 — Inicio, navegación y preferencias

Navegación principal: Inicio, Catálogo, Cuaderno/Progreso, Plan de práctica y Ajustes. Cada reto tiene su propio espacio; el historial y el tutor se integran en su contexto.

El Inicio permite continuar o empezar un reto, muestra sugerencias justificadas, repasos pendientes y actividad de siete días. La barra superior indica disponibilidad del ejecutor y permite comprobarla de nuevo.

La navegación conserva el contexto de regreso (filtros, reto y lenguaje cuando procede). Ofrece estados cargando, vacío, error recuperable y servicio no disponible. Tema claro/oscuro, idioma español, fuente de editor y ocultación de conceptos/dificultad son accesibles desde los ajustes. El modo sin pistas oculta etiquetas reveladoras, incluidos textos accesibles y resúmenes derivados, sin impedir las rutas temáticas elegidas conscientemente.

Criterios de aceptación asociados:
- Abrir Inicio sin IA y continuar un reto con su borrador correcto.
- Mostrar una explicación útil cuando no haya datos para recomendar.
- Cambiar tema y tamaño de fuente, recargar y conservar las preferencias.
- Simular un ejecutor indisponible sin bloquear el catálogo, el editor ni el guardado.
- Volver desde una ficha y recuperar los filtros aplicados.

### F-002 — Catálogo y descubrimiento de problemas

El catálogo permite buscar por ID o título, navegar por volúmenes y filtrar por concepto y dificultad. Las fichas descubiertas no necesariamente tienen una muestra disponible. Los filtros se conservan al volver del editor.

Cada ficha muestra ID, título, procedencia, enlace oficial cuando corresponde, entrada, salida, restricciones y ejemplos. Las muestras conservan formato monoespaciado, espacios relevantes y posibilidad de copia. No se altera el contenido importado para adaptarlo visualmente.

Se distinguen: identidad descubierta, ficha con procedencia, muestras comprobadas y clasificación revisada. Se registran por fuente, URL, fecha, huella o versión, atribución, alcance permitido e incidencia.

### F-003 — Enunciado, plantillas y borradores

El estudiante accede al enunciado del reto, con enlace al original en ¡Acepta el reto! cuando procede. El importador analiza el HTML en memoria, guarda URL, título, límites y huella (no el HTML ni el texto íntegro).

El editor CodeMirror 6 ofrece resaltado para Java, C y C++, plantilla automática por esquema de entrada (contador, centinela, EOF, caso único…) y plantillas manuales con previsualización. Cada lenguaje conserva su propio borrador. Cambiar de lenguaje cambia el borrador y el resaltado; no se sobrescribe el código al cambiar de reto, lenguaje o pestaña.

Se conservan tema y tamaño de fuente del editor en el navegador. El tema de CodeMirror es coherente con la aplicación. No se reinicializa el editor en cada render; se mantiene la posición del cursor y la selección cuando es viable.

### F-004 — Ejecución aislada de pruebas

Compilación y ejecución corren en el servicio separado (runner) con Bubblewrap y cgroups v2: sin red, con límites de CPU, memoria, procesos y salida. Cada muestra se ejecuta por separado y la comparación es exacta (normaliza CRLF a LF y conserva el resto, incluidos invisibles).

Límites locales por prueba:

| Límite | Valor |
|---|---:|
| Cuota CPU durante el trabajo | 1 CPU |
| Compilación / ejecución, tiempo de pared | 8 s / 2,5 s |
| Plazo independiente de la caja | 13 s |
| Memoria total del cgroup, sin swap | 384 MiB |
| Heap de la JVM de ejecución | 128 MiB |
| Tareas (`TasksMax`, incluye hilos) | 48 |
| Captura de salida (stdout + stderr) | 64 KiB |

Perfiles de lenguaje:

| Lenguaje | Perfil local | Fidelidad frente al juez |
|---|---|---|
| Java | JDK 7 real si `RETOLAB_SANDBOX_JDK7`; si no, OpenJDK 17 con `--release 7` | Real verificada con JDK 7 completo; aproximada sin él |
| C | GCC `-std=c17` | Aproximada: el juez no publica estándar ni versión |
| C++ | G++ `-std=c++11` | Mismo estándar publicado; entorno y compilador no necesariamente idénticos |

El distintivo «Ejemplos superados» nunca se presenta como aceptación oficial: el AC se declara manualmente sobre la revisión exacta enviada al juez.

### F-005 — Historial de revisiones

Cada revisión es una instantánea inmutable de código y lenguaje, conservada para reproducir resultados. El estudiante puede nombrar alternativas, comparar revisiones, restaurar como revisión nueva y descargar el código exacto. Las pruebas se comparten y los envíos se vinculan a una revisión.

### F-006 — Sesiones, pausa y reanudación

Una sola sesión activa. Al cambiar de reto, el estudiante elige entre continuar, cancelar o suspender y cambiar. El cambio es transaccional: la pausa anterior y la apertura nueva se confirman juntas; si algo falla, no quedan sesiones huérfanas ni se pierde la anterior.

Suspender conserva borrador y contexto sin generar evidencia de aprendizaje. Se puede reanudar desde Inicio, Plan, Progreso o Catálogo, incluso tras recargar. Los repasos ocultan el código anterior hasta que el estudiante identifica la sesión: primero recuerda, después mira.

### F-007 — Seguimiento basado en evidencias

El progreso es determinista y auditable, sin IA de por medio: ventanas de 60/30 días, observaciones recurrentes que exigen dos revisiones distintas, y niveles por habilidad que distinguen practicado, autónomo y repasado. Pedir pistas, tardar más o fallar un intento no penaliza; un fallo aislado no crea un diagnóstico permanente.

Las habilidades se derivan de intentos sobre retos con clasificación revisada. Una muestra aislada aporta actividad, no dominio.

### F-008 — Motor adaptativo (hipótesis sin calibrar)

Cinco componentes que trabajan sobre evidencia real, todos experimentales y sin calibrar empíricamente (tarea R-607 del roadmap). Algora los muestra como hipótesis explicables, nunca como dominio certificado.

| Componente | Qué estima | Cómo lo consume Algora |
|---|---|---|
| BKT | Probabilidad de dominio de un concepto | Señal de necesidad: qué conceptos conviene reforzar |
| Elo | Nivel frente a la dificultad de cada reto | Señal de adecuación: retos en la zona de desarrollo |
| FSRS-7 | Cuándo convendría repasar un reto, según valoraciones explícitas | Puede sugerir un repaso vencido sin cambiar el calendario guardado |
| Grafo de prerrequisitos | Qué conceptos sostienen a otros | Evidencia transferida de prerrequisitos ya trabajados |
| Híbrido v2 (por defecto) | Ordena candidatos combinando necesidad, adecuación, urgencia, novedad, objetivo y grafo | Recomendador principal en Inicio y Plan, con el motor v2 como referencia y fallback visible por familia |

Cuando queda registrada una recomendación híbrida, la elección puede vincular la sesión a una decisión inmutable. La comparación en sombra y la evaluación temporal permiten auditar señales y resultados sin confundir los datos disponibles al recomendar con los obtenidos después.

### F-009 — Tutor opcional, con consentimiento

El tutor gradúa la ayuda (pregunta → caso pequeño → concepto → pseudocódigo → solución, esta última con confirmación extra) y propone cambios revisables: nunca sustituye el código en silencio. Los niveles básicos y las recomendaciones funcionan sin IA. Toda consulta remota muestra destino y exige confirmación por consulta; las notas y el enunciado privado nunca salen del cuaderno, y la clave —si se introduce en pantalla— vive solo en la memoria del backend. Se puede desactivar el proveedor cuando se quiera.

### F-010 — Copias privadas y recuperación

Exportar el JSON del cuaderno desde Ajustes y guardarlo fuera del volumen. Excluye secretos, pero contiene el trabajo del usuario. La restauración requiere un destino sin datos personales, valida las relaciones, desactiva el permiso remoto del tutor y protege frente a pestañas antiguas. Se debe probar la restauración en una instalación desechable antes de actualizar.

## Requisitos no funcionales

| ID | Requisito | Alcance real |
|---|---|---|
| NF-01 | Ejecución aislada | Runner con Bubblewrap y cgroups v2; sin red; sin ejecución directa insegura |
| NF-02 | Privacidad local | Datos personales privados por defecto; tutor remoto con consentimiento por consulta; claves solo en servidor o memoria temporal |
| NF-03 | Monousuario local | Sin autenticación ni separación multiusuario; todo ligado a `127.0.0.1` |
| NF-04 | Degradación controlada | Editor y catálogo funcionan sin runner |
| NF-05 | Trazabilidad | Cada resultado ligado a revisión, lenguaje, pruebas y perfil exactos |
| NF-06 | Copias portables | Exportación/restauración JSON con validación de relaciones |
| NF-07 | Accesibilidad | Objetivo WCAG 2.2 AA, sujeto a verificación real (no declarada sin auditoría) |
| NF-08 | Rendimiento percibido | LCP ≤ 2,5 s, INP ≤ 200 ms, CLS ≤ 0,1 como objetivos orientativos |

## Historias de usuario

Cada historia se refiere a funcionalidades implementadas y verificables.

| ID | Historia | Criterios de aceptación clave |
|---|---|---|
| HU-01 | Como estudiante, quiero abrir Inicio y continuar un reto con su borrador correcto | El borrador del lenguaje guardado se recupera al iniciar la sesión |
| HU-02 | Como estudiante, quiero buscar un reto por ID o título y filtrar por concepto/dificultad | El catálogo devuelve resultados filtrados y paginados; se conservan los filtros al volver |
| HU-03 | Como estudiante, quiero escribir código en el editor por lenguaje y ejecutar muestras | CodeMirror 6 con resaltado; ejecución en runner aislado; comparación exacta con salida esperada |
| HU-04 | Como estudiante, quiero conservar revisiones alternativas y restaurar una como nueva | Instantáneas inmutables por revisión; restauración genera nueva revisión |
| HU-05 | Como estudiante, quiero pausar y reanudar una sesión sin perder el borrador | Cambio transaccional; reanudación desde Inicio/Plan/Progreso/Catálogo |
| HU-06 | Como estudiante, quiero ver seguimiento de aprendizaje (aplicación autónoma, consolidación) | `GET /dashboard` expone evidencias por reto con `evaluatedAt` |
| HU-07 | Como estudiante, quiero recibir una recomendación explicable del siguiente reto | `suggestionPolicy: recomendaciones-v2` con `reason`, `evidence` y `family` |
| HU-08 | Como estudiante, quiero configurar el tutor solo con mi consentimiento por consulta | `PUT /tutor/provider` requiere confirmación; clave en memoria del backend |
| HU-09 | Como estudiante, quiero exportar una copia privada y restaurarla en un destino vacío | `/backup` exporta JSON v3/v4/v5; restauración valida relaciones y rechaza destino ocupado |

## Reglas de negocio

| ID | Regla | Fundamento en la implementación |
|---|---|---|
| RG-01 | Una ejecución local no es un envío ni un veredicto oficial | `official_result` se declara manualmente; las pruebas locales son `PUBLIC` |
| RG-02 | Superar muestras no acredita dominio por sí solo | `learning_observation` requiere revisión revisada vigente y testigo elegible |
| RG-03 | Una sola sesión activa por workspace | Índices parciales sobre `(problem_id, review)`; bloqueo de fila y generación |
| RG-04 | Pausar/reanudar una sesión cerrada o duplicada devuelve 409 | Contrato de transición de sesión en `arquitectura.md` |
| RG-05 | Código vacío o solo espacios en un repaso cierra sin revisión (400) | `R-508` corrección B en `arquitectura.md` |
| RG-06 | El tutor nunca altera el código ni el dominio automáticamente | Contrato `AIProvider`; cambios revisables, aplicación explícita |
| RG-07 | Las claves de IA no viajan en copias ni en el navegador | Memoria temporal del backend; excluidas de copias JSON |
| RG-08 | Un perfil JSON `null` no demuestra compatibilidad | Compatibilidad decidida en PostgreSQL por igualdad `jsonb` |
| RG-09 | El motor adaptativo no está calibrado empíricamente | `calibrated: false` en todos los prototipos sombra (R-602/605/608/609) |
| RG-10 | Ningún algoritmo de aprendizaje modifica indicadores sin evidencias | LLM no modifica `pedagogia-v1`, progreso ni fechas de repaso |

## Casos de uso principales

| Caso de uso | Actor | Flujo resumido |
|---|---|---|
| CU-01 Practicar un reto | Estudiante | Selecciona reto → escribe borrador → ejecuta muestras → compara → opcionalmente declara AC |
| CU-02 Gestionar revisiones | Estudiante | Crea revisión → compara alternativas → restaura como nueva → descarga código |
| CU-03 Gestionar sesión | Estudiante | Inicia sesión → pausa → reanuda desde cualquier punto de entrada → cierra con reflexión |
| CU-04 Seguir el aprendizaje | Estudiante | Consulta dashboard → revisa evidencias por reto → identifica habilidades sin evidencia suficiente |
| CU-05 Recibir recomendación | Estudiante | Inicio/Plan muestran sugerencia con motivo, familia y evidencia vinculada |
| CU-06 Configurar tutor | Estudiante | Ajustes → Tutor y privacidad → elige proveedor → confirma destino por consulta |
| CU-07 Exportar/restaurar copia | Estudiante | Exporta JSON → guarda fuera del volumen → restaura en destino vacío tras validar relaciones |

## Matriz de trazabilidad requisito → caso de uso

| Requisito | Casos de uso | Implementación |
|---|---|---|
| F-001 | CU-03 | Inicio, preferencias, navegación con contexto |
| F-002 | CU-01 | Catálogo, filtros, paginación, `/catalog` |
| F-003 | CU-01 | Editor CodeMirror 6, plantillas, borradores por lenguaje |
| F-004 | CU-01 | Runner, `/problems/{id}/runs`, límites de sandbox |
| F-005 | CU-02 | Revisiones inmutables, restauración, descarga |
| F-006 | CU-03 | Sesiones, pausa/reanudación transaccional |
| F-007 | CU-04 | `Learning`, `learning_observation`, dashboard |
| F-008 | CU-05 | `recomendaciones-v2`, híbrido sombra, `/dashboard` |
| F-009 | CU-06 | `AIProvider`, consentimiento, clave temporal |
| F-010 | CU-07 | `/backup`, copias JSON v3/v4/v5, restauración |

## Navegación

[Anterior: 01-introduccion.md](01-introduccion.md) | [Índice: docs/README.md](README.md) | [Siguiente: 03-instalacion.md](03-instalacion.md)
