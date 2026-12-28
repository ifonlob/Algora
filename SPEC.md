# Algora — Especificación funcional y de producto

> Contrato de producto para mantener y evolucionar el cuaderno personal de programación competitiva. Este documento describe qué debe hacer Algora, qué garantías ofrece, qué no promete y cómo se acepta cada funcionalidad.

| Campo | Valor |
|---|---|
| Documento | `SPEC.md` |
| Revisión documental | 1.0 |
| Base | Descripción funcional facilitada el 5 de diciembre de 2026 |
| Alcance actual | Aplicación local, privada, monousuario, en español |
| Estado | Especificación de referencia propuesta; contrastar con el repositorio |
| Documentos relacionados | `DESIGN.md`, `ARCHITECTURE.md`, `ROADMAP.md`, `PRODUCT.md`, `README.md`, `docs/arquitectura.md`, `docs/verificacion.md` |

## 0. Cómo utilizar esta especificación

- **BASE**: comportamiento descrito como existente en el resumen funcional facilitado. No implica una nueva inspección de código ni una nueva prueba de funcionamiento.
- **NORMA**: garantía o criterio exigible para preservar o mejorar el producto. Si la implementación no lo cumple, registrar la discrepancia; no afirmar que ya está resuelta.
- **EVOLUCIÓN**: propuesta futura. Solo se implementa cuando una tarea del roadmap o una petición explícita la autoriza.
- **PENDIENTE DE VERIFICAR**: dato que necesita comprobarse en código, configuración o pruebas. No inventar nombres de endpoints, versiones efectivas, esquemas, métricas o coberturas.

Los identificadores `F-xxx` y `NF-xxx` son estables dentro de esta documentación. Cada grupo incluye comportamiento y criterios de aceptación; no son nombres de clases o rutas de API. Si se divide una tarea, conservar el identificador de requisito y añadir subidentificadores.

`PRODUCT.md` conserva la descripción del alcance del producto existente; `SPEC.md` formaliza requisitos, límites y aceptación. `ARCHITECTURE.md` establece fronteras y decisiones de implementación; `DESIGN.md` determina el comportamiento visual. `ROADMAP.md` ordena las ampliaciones; `docs/verificacion.md` acredita resultados reales. Ante contradicciones, consultar el código y la evidencia, distinguir defecto de decisión deliberada y resolver explícitamente la documentación. No aplicar una reescritura automática para satisfacer una propuesta.

## 1. Visión de producto

Algora es un cuaderno web personal de aprendizaje de programación competitiva basado en problemas reales de ¡Acepta el reto! y fichas privadas autorizadas. Reúne catálogo, enunciados disponibles, plantillas, editor, ejecución real de muestras, historial, notas, tutor y seguimiento del aprendizaje en un único espacio.

La misión es reducir la fricción entre querer practicar y comenzar a resolver un problema, sin reducir el aprendizaje a obtener respuestas o acumular ejercicios. El estudiante puede razonar, experimentar, depurar, conservar soluciones alternativas, reflexionar y volver a practicar.

### 1.1 Usuario y necesidades

Usuario principal: una persona que estudia programación y utiliza su propio equipo, desde fundamentos hasta técnicas avanzadas. Necesita iniciar sesiones cortas sin preparar manualmente un proyecto o copiar entradas, así como mantener sesiones prolongadas de lectura y concentración. Java es el lenguaje inicial; C y C++ son alternativas con borradores independientes.

Necesidades: localizar un reto por ID o tema; disponer de muestras; comprender errores; trabajar sin depender de un LLM; organizar el progreso; recordar qué aprendió; controlar qué datos salen del equipo; recuperar trabajo ante fallos.

### 1.2 Principios no negociables

1. La práctica funciona sin proveedor de IA.
2. El código y las evidencias del usuario no se pierden por navegación, cambio de lenguaje, fallos de red o del ejecutor, dentro de las garantías explícitas de recuperación.
3. Una ejecución local no es un envío ni un veredicto oficial.
4. Superar muestras no acredita corrección general ni dominio por sí solo.
5. Pedir ayuda, tardar o experimentar no son fracasos.
6. Toda evidencia indica qué código, lenguaje, prueba y entorno la originaron.
7. Los datos personales son privados por defecto y el tutor remoto requiere consentimiento por consulta.
8. Ninguna mejora visual o de gamificación puede ocultar un estado real o introducir fricción innecesaria.
9. No se presupone permiso para copiar o redistribuir contenido ajeno.
10. La seguridad y la recuperación prevalecen sobre añadir nuevas funciones.

### 1.3 Alcance y límites

**BASE:** uso local individual; catálogo de ¡Acepta el reto!, fichas privadas, Java/C/C++, pruebas locales, exportación de código para envío manual, registro de veredictos declarados, tutor opcional, aprendizaje y copias privadas.

**Fuera del alcance actual:** cuentas, equipos, despliegue público, autenticación remota, juez propio equivalente al oficial, acceso a casos privados, envío automático, clasificación competitiva global, monetización y garantías de disponibilidad de terceros. No migrar el editor, la base de datos o el ejecutor solo por una preferencia de un agente.

**EVOLUCIÓN:** ampliar catálogo y clasificación, comprobadores específicos, itinerarios con prerrequisitos, calibración de recomendaciones y aprendizaje, visualización de algoritmos y, tras decisiones explícitas, integraciones autorizadas o despliegue remoto seguro.

## 2. Modelo conceptual del producto

| Concepto | Significado y frontera |
|---|---|
| Reto | Identidad, origen, metadatos y ficha disponible; no equivale a contenido completo. |
| Clasificación | Conceptos, dificultad, confianza, motivos y estado de revisión. |
| Estado de trabajo | Nuevo, en práctica, aparcado o para repasar; independiente de la corrección. |
| Borrador | Código mutable vigente de un reto y lenguaje. |
| Revisión | Instantánea identificable de código y lenguaje, conservada para reproducir resultados. |
| Prueba | Entrada, salida esperada opcional, procedencia, versión y validación. |
| Ejecución | Trabajo local sobre una revisión y unas pruebas concretas. |
| Veredicto oficial declarado | Registro manual de un envío externo asociado a una revisión. |
| Consulta de tutor | Ayuda local o remota sobre una revisión y contexto controlado. |
| Sesión / repaso | Oportunidad de aprendizaje con contexto y posible reflexión. |
| Evidencia / observación | Hecho o indicio trazable que alimenta la evaluación; no equivale a diagnóstico. |
| Recomendación | Sugerencia explicable para elegir la siguiente práctica. |

Mantener siempre tres dimensiones independientes: **estado de trabajo**, **resultado local** y **veredicto oficial declarado**. Un reto puede estar pendiente de repaso, tener una ejecución reciente fallida y conservar un AC declarado de una revisión anterior. No colapsar las tres dimensiones en una única etiqueta «resuelto».

## 3. F-001 — Inicio, navegación y preferencias

**BASE.** Navegación principal: Inicio, Catálogo, Progreso, Plan de práctica, Ajustes. Cada reto tiene un espacio propio; el historial y tutor se integran en su contexto. El Inicio permite continuar o empezar, muestra sugerencias justificadas, repasos pendientes y actividad de siete días. La barra superior indica disponibilidad del ejecutor y permite comprobarla de nuevo.

**NORMA.** La navegación conserva el contexto de regreso (filtros, reto y lenguaje cuando proceda). Ofrecer estados cargando, vacío, error recuperable y servicio no disponible; la ausencia de datos no se representa como cero si no se ha podido consultar. Tema claro/oscuro, idioma español, fuente de editor y ocultación de conceptos/dificultad son accesibles desde los ajustes. El modo sin pistas oculta etiquetas reveladoras, incluidos textos accesibles y resúmenes derivados, sin impedir las rutas temáticas elegidas conscientemente.

**Aceptación:**
- [ ] Abrir Inicio sin IA y continuar un reto con su borrador correcto.
- [ ] Mostrar una explicación útil cuando no haya datos para recomendar.
- [ ] Cambiar tema y tamaño de fuente, recargar y conservar las preferencias.
- [ ] Simular un ejecutor indisponible sin bloquear el catálogo, editor o guardado.
- [ ] Volver desde una ficha y recuperar los filtros aplicados.

## 4. F-002 — Catálogo y descubrimiento de problemas

**BASE.** Buscar por título o identificador (por ejemplo `595` o `#595`), paginar y combinar filtros de volumen, concepto, dificultad, estado, favoritos y repasos. Se importan categorías de programación y se pueden agrupar etiquetas relacionadas, como bucles simples y anidados.

Los volúmenes representan agrupación oficial, no niveles de dificultad. No confundir el orden de incorporación con una ruta didáctica.

### 4.1 Cobertura por ficha

Distinguir, como dimensiones verificables:
- Título/identidad descubiertos.
- Ficha disponible con metadatos y origen.
- Muestras públicas obtenidas y comprobadas.
- Clasificación didáctica revisada.

No asumir que todos estos estados son consecutivos ni que una clasificación implica muestras completas. La interfaz permite localizar retos aún incompletos y explica qué se puede preparar. Los contadores se calculan de forma reproducible a partir de registros actuales, con fecha de consulta.

**Referencia histórica:** el resumen documenta 749 títulos descubiertos en ocho volúmenes, 22 fichas con muestras comprobadas y 10 clasificaciones revisadas. `#595` es la primera ficha que se intenta completar al arrancar. No son un recuento en tiempo real ni metas artificiales. No se ha comprobado individualmente cada enunciado.

### 4.2 Clasificación didáctica

**BASE.** Distinguir revisada, provisional y sin clasificar. Las fichas pueden explicar dificultad, prerrequisitos y confianza. Las estimaciones provisionales sirven para explorar, no para acreditar dominio.

**NORMA.** Registrar fuente, criterio, fecha y versión de una clasificación. Permitir correcciones sin perder procedencia. No inferir dificultad solo de ID, volumen, tasa de aceptación o longitud del enunciado. Evitar etiquetas que revelen soluciones en el modo sin pistas. El concepto revisado debe reflejar qué habilidad realmente se evalúa; una etiqueta temática general no basta para deducir que se usó un algoritmo concreto.

**Aceptación:** búsqueda de ID con y sin `#`; filtros combinables; estado vacío comprensible; reto descubierto sin muestras visible; ficha revisada distinguible; estimación provisional excluida del cálculo de dominio; regreso a página y filtros sin pérdida.

## 5. F-003 — Importación, fuentes y fichas personales

**BASE.** Desde Ajustes: actualización de volúmenes e índice temático, ficha concreta o volumen con muestras públicas; estados e incidencias de importación. La ficha muestra origen, URL, autoría disponible, límites, resumen cuando exista y ejemplos. Puede crearse una ficha personal a partir de URL y texto autorizado o añadirse enunciado privado a una existente.

**NORMA.** Usar fuentes permitidas, acceso público ordinario, límites de concurrencia y reintentos controlados. Registrar procedencia y fecha, conservar datos válidos al recibir respuestas incompletas, evitar duplicados, detectar cambios y no sobrescribir notas, borradores o correcciones del usuario. Mantener campos desconocidos como desconocidos. No copiar enunciados completos sin permiso; el enlace original sigue disponible. El texto y el HTML externos son datos no confiables.

Las muestras deben conservar entrada y salida de origen. Cuando una descarga falla, no fabricar casos ni marcar cobertura comprobada. Si el material oficial cambia, revisar las pruebas, el comparador aplicable y las clasificaciones derivadas sin alterar resultados históricos. No descubrir identificadores internos mediante suposiciones ni depender de endpoints no autorizados sin evaluación previa.

Las fichas personales quedan diferenciadas de las oficiales, con origen, autoría y permiso declarados cuando corresponda. Nunca convertir su contenido en un enunciado oficial ni compartirlo automáticamente con terceros.

**Aceptación:**
- [ ] Repetir la importación sin crear duplicados ni perder datos personales.
- [ ] Conservar ficha válida ante respuesta vacía, parcial o fallo de red.
- [ ] Importar un reto específico y mostrar sus muestras reales o una incidencia honesta.
- [ ] Mostrar la cobertura diferenciada por fase y registrar qué se comprobó.
- [ ] Crear o editar una ficha personal sin alterar el origen de la ficha oficial.

## 6. F-004 — Cuaderno de resolución

**BASE.** CodeMirror 6 con resaltado Java, C y C++, búsqueda, deshacer y tamaño configurable. Java se selecciona inicialmente en retos nuevos. Escritorio: enunciado y columna de editor, resultados y tutor plegable; separadores con arrastre y teclado. Pantallas pequeñas: pestañas y acciones principales accesibles. `DESIGN.md` dirige la interacción y la estética.

**NORMA.** La asistencia semántica es opcional, local y dependiente del
perfil de lenguaje. Su diagnóstico orienta la edición; el resultado de
muestras sigue procediendo del compilador del ejecutor. Consultar ayuda no
guarda revisiones ni genera actividad de aprendizaje.

**NORMA.** El flujo mínimo es: elegir reto → recuperar/crear borrador → escribir → ejecutar → entender resultado → guardar → reabrir. No exigir configuración de IA, creación de proyecto ni pegado manual de muestras disponibles. Mantener nombre del archivo, lenguaje y estado de guardado visibles. Evitar reinicializar CodeMirror o borrar deshacer/selección en cambios de estado ajenos al código. El cambio entre paneles no pierde trabajo. No prometer autocompletado semántico de compilador si no existe.

Atajos: `Ctrl+Enter`/`⌘+Enter` ejecutan muestras; comprobar su interacción con el editor, accesibilidad y foco. No interceptar teclas comunes si ello impide usar el editor o la navegación.

**Aceptación:** abrir y resolver una ficha real con sus muestras; editar mientras la ejecución está activa; comprobar que el resultado lleva el lenguaje y revisión originales; usar paneles con teclado; cerrar y volver sin perder cambios confirmados.

## 7. F-005 — Lenguajes, plantillas y exportación de código

| Lenguaje | Archivo | Convención del programa | Perfil local documentado |
|---|---|---|---|
| Java | `solution.java` | Clase `solution`, sin paquete | JDK 7 real configurable; OpenJDK 17 con `javac --release 7` como aproximación |
| C | `solution.c` | Punto de entrada `main` | GCC, C17 |
| C++ | `solution.cpp` | Punto de entrada `main` | G++, C++11 |

**BASE.** Un borrador por reto y lenguaje. Plantillas para caso único, contador, centinela simple o múltiple, EOF y entrada desconocida. El selector del editor y el lector rápido aplican la elección directamente. Con trabajo previo, incluido un vacío intencional, exigen confirmación y revisión recuperable antes de sustituirlo. En repaso se conserva la copia local de esa sesión. La ficha personal permite guardar una preferencia sin sustituir el código. Descarga del código exacto, con extensión correspondiente.

**NORMA.** No sobrescribir código existente al elegir una plantilla o cambiar de lenguaje. Selección de lenguaje recupera el borrador pertinente y cambia el resaltado. Plantillas no incluyen el algoritmo del problema; no imponer un tipo de entrada cuando no se conozca. Los perfiles se muestran como disponibles únicamente tras una comprobación real del ejecutor; distinguen compilador y compatibilidad declarada. Las convenciones locales no garantizan compatibilidad absoluta con el juez oficial.

**Aceptación:** escribir códigos distintos en los tres lenguajes y recuperarlos al alternar; comprobar extensión y contenido de descarga; abrir un lenguaje sin trabajo y obtener su plantilla; probar los cuatro esquemas de entrada de forma independiente.

## 8. F-006 — Guardado automático, recuperación y conflictos

**BASE.** PostgreSQL almacena el borrador principal; el navegador mantiene respaldo de cambios pendientes. Control de versión impide sobreescritura silenciosa entre pestañas. Si la API está disponible, un fallo del ejecutor no impide guardar.

**NORMA.** Diferenciar «guardando», «guardado», «pendiente local», «conflicto» y «error». No mostrar guardado confirmado antes del acuse de la API. Asociar operaciones a reto, lenguaje y versión; una respuesta retrasada no cambia el contexto de otro borrador. Ante conflicto, conservar ambas versiones recuperables y dar opción de comparar o descargar, sin resolver mediante sobrescritura silenciosa. El respaldo local no sustituye una copia de seguridad; advertir sus límites si almacenamiento del navegador falla o se borra.

Cambiar de lenguaje o cerrar la pestaña no autoriza a descartar cambios pendientes. Detectar espacios reiniciados/restaurados y evitar escrituras de pestañas antiguas. No asumir que una solicitud de guardado enviada se confirmó; comprobar el resultado al recuperar conectividad.

**Aceptación:** pruebas de dos pestañas con versiones distintas, respuestas fuera de orden, caída de API durante edición, recarga con cambios pendientes, cambio rápido de reto/lenguaje y recuperación tras restablecer conexión. Ninguna debe asociar código a un reto o lenguaje ajeno.

## 9. F-007 — Revisiones, historial, notas y organización

**BASE.** Guardar revisiones con nombre, compararlas con borrador del mismo lenguaje, restaurarlas y consultar ejecuciones anteriores. Notas, favoritos, estado de trabajo y valoración personal editables.

**NORMA.** Una revisión conserva el código, lenguaje y metadatos necesarios para identificarla. Restaurar crea una revisión nueva y preserva el historial; afecta solo al lenguaje seleccionado. Resultados y consultas históricas nunca se reasignan al nuevo código. Las notas no se envían automáticamente al tutor. La valoración personal no reemplaza la dificultad revisada ni un veredicto.

**Aceptación:** crear dos versiones, comparar, restaurar una y comprobar contenido exacto; conservar borradores de otros lenguajes; consultar ejecución y veredicto originales; editar notas y favoritos tras recarga.

## 10. F-008 — Pruebas y procedencia

**BASE.** Ejecutar muestras públicas o selección de pruebas. Cada archivo se ejecuta con su entrada independiente. Se admiten entradas con o sin salida esperada y cuatro clases de procedencia.

| Procedencia | Uso y garantía |
|---|---|
| Muestra pública | Ejemplo obtenido de fuente pública permitida; no es batería privada del juez. |
| Personal | Creada por el usuario; salida esperada opcional; procedencia visible. |
| Adicional validada | Salida o criterio comprobados mediante un método explícito y fiable. |
| Propuesta pendiente | Caso sugerido, incluso por IA, sin verificación suficiente. |

**NORMA.** No concatenar casos que tienen contador, centinela o EOF propios. Guardar revisión de prueba y de comparador. Sin salida esperada ni comprobador, ejecutar y mostrar salida, pero no juzgar corrección. Las pruebas propuestas no acreditan dominio. No usar la propia solución evaluada como única referencia para validar sus resultados. Casos generados deben respetar restricciones y registrar método de verificación, por ejemplo fuerza bruta para entradas pequeñas o solución de referencia contrastada.

**Aceptación:** seleccionar dos entradas incompatibles si se concatenan y verificar ejecución separada; ejecutar una prueba sin resultado esperado; distinguir claramente origen y validación; conservar evidencias de versiones anteriores tras editar una prueba.

## 11. F-009 — Comparación de salida y resultados

**BASE.** El comparador normaliza CRLF a LF y conserva el resto. Espacios, líneas vacías y salto final son significativos. La interfaz muestra primera discrepancia, salida esperada y obtenida, y permite visualizar caracteres invisibles. No existe tolerancia numérica general ni comprobadores especiales.

**NORMA.** No usar `trim()` global, ignorar espacios ni cambiar equivalencia sin decisión explícita. Distinguir salida correcta respecto a la prueba, discrepancia, solo ejecución, no ejecutada, cancelada o fallo de infraestructura. Indicar truncamiento y no juzgar como correcta una salida incompleta. Si una prueba requiere formato especial no soportado, explicarlo; no aplicar un comparador genérico y prometer equivalencia oficial.

**EVOLUCIÓN.** Catálogo de comparadores específicos por problema, versionados, con justificación del enunciado y casos positivos/negativos. Validadores de múltiples soluciones o tolerancia numérica solo si están documentados y probados. La ejecución de comprobadores también debe tener límites y frontera de confianza. Ver `ROADMAP.md`.

**Aceptación:** probar CRLF/LF, espacios finales, salto final, líneas vacías, salida truncada, ausencia de esperado y resultados parciales. La primera discrepancia debe ser identificable y reproducible.

## 12. F-010 — Ejecución local y perfiles

**Depuración opcional (#102, F-004/F-008).** Sobre una copia de la fuente y
la entrada seleccionada o personalizada, ofrecer pausa, pasos, continuación,
reinicio, parada, puntos condicionales, pila, datos, cambios y salidas.
La línea indica dónde se detiene el motor. Las vigilancias solo leen la
instantánea. No persiste intentos ni evidencia de aprendizaje. Exigir el mismo
aislamiento, caducidad, descarte de respuestas obsoletas, retirada comprobada
y degradación independiente por lenguaje. [Contrato y oráculos](docs/depurador.md).

**BASE.** Ejecutor Python separado con Bubblewrap y cgroups v2. Compilación y ejecución aisladas, límites de tiempo, memoria, procesos y salida, sin acceso de los programas a la red del anfitrión. Perfiles de Java, C y C++ anunciados tras pruebas reales. Estados de cola, compilación, ejecución, finalización, cancelación y fallo. Diagnóstico original disponible.

**NORMA.** Cada ejecución identifica código exacto, lenguaje, pruebas y versiones, comparador, perfil y resultados. El usuario puede seguir editando o cambiar de reto sin modificar la asociación. Distinguir fallo de compilación, fallo de ejecución, discrepancia, límite confirmado, resultado indeterminado e infraestructura. No clasificar automáticamente cualquier señal de terminación como MLE/TLE. Cancelación y fallo deben terminar el trabajo y limpiar recursos. Evitar duplicados por reintentos cuando sea viable; limitar concurrencia y tamaño de trabajos. Si el aislamiento no está disponible, no ejecutar fuera de él.

Los tiempos y memoria son locales; no miden complejidad asintótica ni garantizan el comportamiento en otro juez. Los límites de la JVM y del sistema anfitrión requieren medición y compatibilidad; no inventar valores equivalentes a los oficiales.

**Aceptación:** ejecutar programas representativos en los tres lenguajes; probar error de compilación, excepción, salida incorrecta, bucle infinito, salida excesiva, cancelación y servicio caído en entorno aislado de pruebas; verificar que no se anuncia un perfil con probe fallido; mantener código, prueba y lenguaje originales durante edición concurrente.

## 13. F-011 — Veredictos de ¡Acepta el reto!

«Enviar al juez» conserva una revisión y abre el formulario externo sin transmitir el código. «Confirmar aceptación del juez» muestra el código de la revisión preparada, su fecha y si coincide con el editor. Solo la confirmación expresa registra AC. El reintento conserva la operación y la sesión original; una edición posterior no cambia lo enviado. El cierre sin programar repaso es válido.

**BASE.** Enlace al formulario oficial y descarga de código. El usuario envía el archivo fuera de Algora y registra manualmente AC, WA, PE, CE, RTE, TLE o MLE junto con fecha y referencia del envío. El veredicto se vincula a la revisión enviada y queda identificado como declarado manualmente. No hay sincronización ni verificación automática.

**NORMA.** No presentar coincidencia local como «AC oficial», ni cambiar un veredicto histórico si falla una revisión posterior. Permitir correcciones del registro manual con trazabilidad razonable. La ausencia de registro es desconocido/no declarado, no rechazo. No automatizar inicio de sesión ni envío por vías no autorizadas.

**Aceptación:** registrar AC para revisión A; ejecutar revisión B con fallo; comprobar que A conserva el veredicto declarado y B no lo hereda; distinguir en catálogo e historial las tres dimensiones de estado.

**NORMA · G0 ratificada el 26-12-2026.** Judge Bridge separa canal (`D_PLUS` o `BRIDGE`), evidencia (`NONE`, `OBSERVED_ID`, `WS_CONTRASTED`) y vínculo (`DECLARADO`). `D+` permanece disponible independientemente del puente. Tras acreditar G1 se admiten ensayos controlados G2: autorrelleno de código y lenguaje en `send.php` tras acción expresa, envío exclusivamente humano, identificación pasiva por la URL de `submission.php` y `GET /ws/submission/{id}` solo sobre envíos propios autorizados. Respetar cuotas, `Retry-After` y paradas persistentes 403/429. Prohibido capturar cookies o credenciales, automatizar envíos, eludir restricciones o extraer CE privado. Todo cambio de S8 que altere la semántica del envío humano requiere aprobación adicional.

Mostrar «Resultado consultado · código sin confirmar». Solo la confirmación humana (`attested: true`, `binding=DECLARADO`) permite vincular el resultado. Preservar BKT, Elo y FSRS sin valoraciones automáticas. Publicar v1.2.0 exige integración funcional y G1, G2 y G3 acreditadas independientemente. Véase [dossier operativo](docs/juez-oficial-autorizacion-y-operacion.md).

## 14. F-012 — Tutor contextual y aprendizaje autónomo

**BASE.** Panel plegable con acciones: pista, explicación de error, revisión de enfoque, caso límite, comparación de alternativas, recomendación y solución completa. Las primeras pistas y recomendaciones funcionan sin IA. La ayuda avanzada utiliza proveedor compatible con `/v1/models` y `/v1/chat/completions`, con salida estructurada. Una integración local está documentada; no garantiza la calidad de todas las respuestas.

### 14.1 Escalera de ayuda

| Nivel | Contenido permitido |
|---|---|
| 1 — Orientación | Pregunta breve o pista no reveladora. |
| 2 — Experimentación | Ejemplo pequeño o caso que permita observar un patrón. |
| 3 — Comprensión | Concepto, razonamiento o enfoque sin implementación completa. |
| 4 — Aplicación | Pseudocódigo o modificación localizada, según solicitud. |
| 5 — Solución completa | Solo por petición explícita y confirmación adicional. |

**NORMA.** No saltar niveles sin voluntad del usuario; no esconder una solución en una primera pista. Respetar preferencias como «sin sort», «mantén mi bucle», lenguaje y conocimientos. Si son incompatibles con resolver el problema, explicar por qué. La revisión debe distinguir observación sustentada, hipótesis cuando proceda y siguiente paso. Complejidad temporal y espacial deben justificar variables, supuestos y análisis, no deducirse de una única medición. Comparar alternativas por corrección, claridad, coste y condiciones, sin reemplazar el planteamiento por defecto.

### 14.2 Contexto, consentimiento y aplicación de cambios

**BASE.** Cada consulta remota requiere consentimiento y muestra destino; activar proveedor no autoriza envíos automáticos. Contexto acotado: código de revisión, extracto de la ficha pública, preferencias escritas para la consulta y, si el usuario adjunta una ejecución, hasta dos entradas y extractos de sus diagnósticos. Cambiar la revisión o la ejecución seleccionada exige volver a confirmar. Las notas, el enunciado privado y el objetivo del plan se conservan en el cuaderno. Consultas cancelables e historial con revisión, modelo y versión de instrucciones. Diff de cambios sugeridos; aplicación explícita condicionada a coincidencia de código y lenguaje.

**NORMA.** En el ámbito local y monousuario, Ajustes permite configurar temporalmente el modelo y la clave para NVIDIA API Catalog o el proveedor de arranque. El destino se muestra antes de guardar y se controla desde el servidor. La clave temporal se puede retirar o sustituir, se pierde al reiniciar, no se puede volver a leer desde el cliente y queda fuera de las copias. Cada consulta queda ligada a la configuración confirmada y no puede usar otra si cambia mientras espera.

**NORMA.** Ofrecer vista comprensible de lo enviado y no reenviar a otro proveedor sin nuevo consentimiento. No exponer claves, variables de entorno ni datos ajenos a la consulta. Validar estructura de respuesta; texto, diagnósticos y enunciados no pueden convertirse en instrucciones privilegiadas. Una respuesta malformada o una cuota agotada es un fallo del tutor, no una evaluación negativa. La IA no puede ejecutar comandos ni modificar datos de dominio directamente. Cancelar impide aplicar automáticamente respuestas tardías; preservar estado e historial según la política documentada. No aplicar diffs obsoletos, de otro lenguaje o de otro reto.

**Aceptación:** usar pista local sin proveedor; rechazar una consulta remota y comprobar que no sale la solicitud de inferencia; cancelar una consulta; probar respuesta inválida, cuota y timeout; verificar que una sugerencia sobre A no modifica B; confirmar nivel 5; comprobar que las notas no se incluyen automáticamente.

## 15. F-013 — Plan personal, sesiones y repasos

Solo puede haber una sesión activa. Al cambiar de reto o modalidad se puede volver al editor para continuar o terminar, cancelar el cambio o suspender y cambiar. Reanudar conserva el identificador, la decisión original y el borrador. Una pausa no equivale a cierre, reflexión, valoración ni práctica acreditada.

**BASE.** Objetivo, minutos disponibles, conceptos deseados e intervalos de repaso en días. Rutas temáticas enlazan catálogo filtrado, sin bloquear libre elección. Sesiones iniciables y reanudables, con reflexión opcional y declaración de autonomía al cerrar, e historial de sesiones cerradas. Repaso oculta inicialmente solución previa y registra código y lenguaje del intento; distingue pendiente y vencido.

**NORMA.** Informar de que una ruta temática orienta el algoritmo. El tiempo es contexto de planificación, no métrica de capacidad. No contar repetidamente el mismo cierre ni reintentos técnicos como sesiones adicionales. El repaso debe permitir recuperar código anterior conscientemente sin alterar el historial. No modificar una revisión original al cerrar un intento de repaso. Mostrar fecha de repaso coherente con la zona horaria del usuario y explicar el criterio de vencimiento.

**EVOLUCIÓN.** Estudiar FSRS u otro planificador adaptativo. Conservar intervalos configurables como base hasta validar su utilidad para resolver algoritmos y no solo memorizar datos. No convertir retrospectivamente una reflexión en una calificación de FSRS sin consentimiento y reglas explícitas.

**Aceptación:** crear plan, iniciar/retomar sesión, cerrar con o sin reflexión, programar repaso, verificar código oculto inicialmente y recuperación explícita, comprobar vencimiento en fechas límite y conservar los intentos previos.

## 16. F-014 — Progreso y evidencia de habilidades

**BASE.** El progreso muestra ejecuciones solicitadas, consultas respondidas, reflexiones, repasos cerrados y retos donde una revisión nueva supera una prueba antes fallida. La actividad no equivale a competencia.

### 16.1 Regla vigente documentada

| Elemento | Regla |
|---|---|
| Ventana de habilidad | Últimos 60 días. |
| Clasificación elegible | Retos con clasificación didáctica revisada. |
| Evidencia de ejecución | Muestra pública o adicional validada superada durante la sesión. |
| Aplicación autónoma | Dos retos distintos elegibles, con reflexión y autonomía declarada, además de evidencia de ejecución. |
| Consolidación observada | Requiere lo anterior y evidencia adicional de un repaso que empezó estrictamente después del cierre de una práctica elegible del mismo reto. Un empate o solapamiento no acredita posterioridad. |

Estas etiquetas son evidencias observadas bajo criterios del producto, no certificaciones ni medidas psicométricas. Antes de alterar las reglas, comprobar la implementación y cómo asocia clasificación, sesión y lenguaje. No confundir la declaración de autonomía con verificación independiente. No inferir dominio avanzado de un concepto solo por ver una colección o un bucle en código.

**NORMA.** Mostrar procedencia, ventana y explicación. Distinguir «evidencia insuficiente» de «no sabe». No actualizar dominio por cada compilación. No contabilizar dos veces una evidencia al repetir peticiones. Excluir clasificación provisional, pruebas sin validación y fallos de infraestructura. Registrar incertidumbre y permitir corregir datos erróneos conservando trazabilidad. No penalizar pistas o duración por sí mismas.

### 16.2 Evolución probabilística (no implementada según la base)

Evaluar BKT por habilidad como opción, sin retirar las reglas explicables hasta contar con evidencia de utilidad. BKT binario requiere observaciones independientes razonables, clasificación revisada y parámetros calibrados; resoluciones asistidas y errores sintácticos no se convierten automáticamente en aciertos/fallos del conocimiento algorítmico. Mantener historial versionado y comparación en modo sombra, sin mostrar porcentajes como hechos. Un usuario y pocas observaciones no bastan para afirmar una calibración poblacional. IRT/Elo solo tras decidir qué representan dificultad y habilidad y disponer de datos pertinentes.

**Aceptación:** dos ejercicios distintos válidos con reflexión y autonomía permiten el estado previsto; repetir un ejercicio o sus compilaciones no sustituye el segundo; clasificación provisional no aporta dominio; repaso anterior al primer aprendizaje no consolida; caducidad de ventana se aplica; revisar cada indicador desde sus evidencias.

## 17. F-015 — Observaciones y recomendaciones

**BASE.** Indicios de formato, compilación, ejecución o límites cuando se repiten en al menos dos revisiones distintas en 30 días. Abrir la ejecución que sustenta una observación o descartarla. Plan combina repasos, objetivo, tiempo y evidencias; puede indicar «datos insuficientes».

**NORMA.** Una observación no es un diagnóstico ni etiqueta permanente. Mostrar categoría, revisiones de soporte, periodo y explicación; descartar sin borrar evidencia original. Separar errores del lenguaje, de formato, de algoritmo, de límites e infraestructura. No atribuir una causa algorítmica sin información suficiente. Al contar mejoría, comparar la misma prueba y reglas compatibles, no dos pruebas distintas que casualmente tengan resultados diferentes.

**EVOLUCIÓN.** Grafo de prerrequisitos acíclico y revisado, recomendaciones por refuerzo, consolidación y desafío alcanzable; puntuación ponderada explicable, con parámetros configurables, manejo de datos ausentes y desempates deterministas. Evitar ciclos y bloqueo por prerequisitos. Permitir revisar razones, dar feedback y variar retos. Un LLM puede redactar explicaciones o proponer etiquetas, no modificar los indicadores directamente.

**Aceptación:** generar observación con dos revisiones elegibles, no con reintento de la misma; abrir evidencia y descartar; comprobar ventana de 30 días; no convertir caída del servidor en dificultad; recomendar con motivo o admitir que faltan datos.

## 18. F-016 — Ajustes y disponibilidad de servicios

**BASE.** Preferencias visuales, perfiles y límites de compiladores, importación, consentimiento de tutor y gestión de datos. Estado del ejecutor consultable.

**NORMA.** Distinguir opciones locales del navegador de configuración persistida del cuaderno. Validar parámetros con límites del servidor; no permitir que el cliente eluda cuotas o aislamiento. Identificar perfiles no disponibles con causa y recuperación sugerida. Las credenciales y URLs de proveedores se gestionan del lado de confianza correspondiente; no exponer secretos a JavaScript, exports o diagnósticos. Una configuración de IA no equivale a consentimiento por consulta. No activar fallback remoto o de pago de forma silenciosa. No prometer proveedor gratuito ilimitado.

**Aceptación:** cambiar preferencias, comprobar estado de perfiles, rechazar límites inválidos, desactivar tutor y seguir practicando; comprobar que secretos no aparecen en respuesta, logs ni copia exportada.

## 19. F-017 — Copias, restauración y borrado personal

**BASE.** Exportación JSON privada con catálogo, muestras almacenadas, borradores, revisiones, pruebas, ejecuciones, veredictos, consultas, sesiones y relaciones. Excluye credenciales, caché y trabajos de importación. Restauración exige espacio sin datos personales; no fusiona dos cuadernos. Lee los formatos 1–5; el código del formato 1 se recupera como Java. Valida relaciones y deshabilita permiso de envío al tutor. Borrado personal con confirmación; pestañas antiguas detectadas.

**NORMA.** La copia informa qué contiene y su carácter privado. Validar tamaño, estructura, versiones, referencias y restricciones antes de confirmar restauración; no realizar restauraciones parciales silenciosas. La política de atomicidad y recuperación ante fallo se verifica con pruebas. Conservar compatibilidad documentada y no renombrar identificadores heredados sin migración. Tras restaurar/reiniciar, invalidar contextos antiguos, volver a requerir consentimiento remoto y reconciliar almacenamiento local. No exportar ni restaurar secretos como parte del cuaderno. Ofrecer exportación antes del borrado sin convertirla en acción automática hacia terceros.

**Aceptación:** exportar y restaurar el formato vigente en un espacio limpio; comprobar relaciones, código y lenguajes; leer los formatos admitidos y recuperar como Java el código del formato 1; rechazar referencias rotas y espacios no vacíos; probar rollback ante error; impedir guardado desde pestaña de generación antigua; verificar que permisos remotos quedan deshabilitados.

## 20. F-018 — Evolución: Visual Lab y recursos didácticos

**EVOLUCIÓN.** Sección opcional para experimentar con algoritmos sin ejecutar código arbitrario adicional: pasos deterministas, datos editables, avance/retroceso/pausa, código de referencia revisado, invariantes, complejidad y retos relacionados. Empezar por búsqueda lineal/binaria, ordenaciones básicas, conteo de frecuencias, dos punteros y sumas prefijas; añadir recursividad y técnicas avanzadas progresivamente.

Permitir controlar velocidad, navegar por teclado y consultar una alternativa textual a las animaciones. Mostrar por separado contadores de operaciones y complejidad teórica; no dar tiempos ficticios ni confundir ejemplo con prueba general. La visualización debe representar un algoritmo conocido, no simular el código libre del usuario como si se hubiese instrumentado realmente. Enlazar a problemas mediante clasificación revisada. No reproducir recursos de terceros sin licencia y atribución.

**Aceptación futura:** mismos datos generan la misma secuencia de pasos; avanzar y retroceder reconstruye estado; validar casos vacíos, duplicados y restricciones; navegación por teclado; reducción de movimiento; explicación coincide con la implementación de referencia. La interfaz identifica funcionalidades ausentes sin fingir simuladores.

## 21. Requisitos no funcionales

| ID | Requisito | Criterio de aceptación |
|---|---|---|
| NF-001 | Privacidad local | Servicios de aplicación ligados a interfaces locales según configuración actual; no publicar puertos a red externa por defecto. Identificar cualquier salida de red (importación o tutor). |
| NF-002 | Seguridad del ejecutor | Compilación y ejecución con aislamiento real, límites, cancelación y limpieza; si faltan capacidades, fallo cerrado. No compartir secretos/archivos privados. |
| NF-003 | Integridad | Revisiones, pruebas, perfiles y resultados coherentes; control de versión; restauración verificable. |
| NF-004 | Disponibilidad degradada | Sin IA: práctica y recomendaciones básicas. Sin ejecutor: editor y guardado si API disponible. Sin API: recuperación local cuando esté disponible. |
| NF-005 | Accesibilidad | Objetivo WCAG 2.2 AA, sujeto a verificación; teclado, foco, contraste, zoom, nombres accesibles, estados textuales y reducción de movimiento. |
| NF-006 | Rendimiento | Medir apertura, búsqueda, editor, guardado y cola con entorno documentado; evitar bloquear edición; presupuestos iniciales tras obtener línea base. No inventar cifras. |
| NF-007 | Reproducibilidad | Registrar perfiles, versiones, comparadores y fuentes; pruebas con datos y comandos reproducibles; no afirmar resultados exactos del juez. |
| NF-008 | Portabilidad | Documentar dependencias Linux del ejecutor, compiladores, Docker Compose/PostgreSQL y arranque real. No prometer otros sistemas sin pruebas. |
| NF-009 | Mantenibilidad | Módulos y contratos claros, migraciones versionadas, configuración sin secretos, pruebas para invariantes, compatibilidad con datos existentes. |
| NF-010 | Coste | Funciones esenciales sin servicios de pago; proveedor configurable, consentimiento y límites. No garantizar cuotas de terceros. |
| NF-011 | Trazabilidad | Distinguir evidencia real, declarada, provisional y propuesta; mostrar fecha y origen cuando sean relevantes. |
| NF-012 | Observabilidad | Errores accionables, registros sin código o secretos innecesarios, IDs correlacionables, estado de dependencias y diagnósticos útiles. |

### 21.1 Presupuestos y métricas

Antes de fijar umbrales de latencia, memoria, concurrencia o bundle, medir una línea base representativa en el equipo de desarrollo. Informar hardware, versiones, carga, tamaño del catálogo y si es arranque frío o caliente. Los objetivos propuestos se registran en el roadmap con método, umbral y justificación. No sacrificar durabilidad, exactitud o aislamiento para ganar velocidad.

Métricas de producto propuestas: pasos y tiempo hasta iniciar una práctica; número de guardados recuperados ante fallo; disponibilidad de perfiles; porcentaje de fichas con muestras comprobadas respecto al catálogo descubierto; cobertura de clasificación revisada; resolución de observaciones; utilidad declarada de recomendaciones; repasos completados. Son señales de mejora, no objetivos para presionar al estudiante.

## 22. Matriz de aceptación de extremo a extremo

| Caso | Requisitos | Resultado exigido |
|---|---|---|
| E2E-01 Primera práctica | F-001–005, F-008–010 | Buscar reto real, abrir, recuperar plantilla, ejecutar muestras sin copiar entradas y entender resultado. |
| E2E-02 Tres lenguajes | F-004–007, F-010 | Borradores y archivos independientes; ejecución real de Java, C y C++; restauración afecta solo a uno. |
| E2E-03 Persistencia bajo fallo | F-006–007, F-017 | Recarga, desconexión, conflicto entre pestañas, restauración y detección de generación antigua sin pérdida silenciosa. |
| E2E-04 Resultado histórico | F-007–011 | Editar o cambiar de lenguaje durante ejecución; resultado y veredicto permanecen asociados a la revisión original. |
| E2E-05 Importación repetible | F-002–003, F-008 | Actualizar, repetir, provocar fallo parcial y conservar datos y procedencia. |
| E2E-06 Diagnóstico | F-009–010 | Compilación, ejecución, diferencia, límites y cancelación distinguibles; sin acceso al host o red en pruebas autorizadas. |
| E2E-07 Tutor opcional | F-012, F-016 | Sin IA se practica; consentimiento por consulta; errores de proveedor; diff condicionado a versión. |
| E2E-08 Aprendizaje | F-013–015 | Evidencias elegibles, ventanas, repaso, observaciones y recomendaciones explicables sin duplicados. |
| E2E-09 Copia privada | F-017 | Exportar, restaurar ambos formatos, rechazar inválida y comprobar relaciones/consentimiento. |
| E2E-10 Interfaz | F-001, F-004, NF-005 | Claro/oscuro, teclado, paneles, pestañas móviles, foco, estados y contraste. |

Los casos son criterios exigibles, no una afirmación de que todos hayan sido ejecutados. Documentar fecha, entorno, comandos, datos, resultados, limitaciones y evidencia en `docs/verificacion.md` o el sistema de informes existente. No confundir prueba simulada con ejecución real.

## 23. Gestión de alcance y Definition of Done

Una funcionalidad está terminada solo cuando: se han acordado su alcance y requisitos; preserva invariantes; implementa estados reales de interfaz; usa los tokens y patrones de `DESIGN.md`; incluye pruebas proporcionadas a riesgo; se ha verificado con dependencias reales cuando la integración lo requiere; no introduce regresiones conocidas; respeta privacidad, seguridad y accesibilidad; actualiza documentación y registra limitaciones.

Si hay un bloqueo externo, implementar partes independientes, mostrar estado no disponible y documentar exactamente lo que no se ha podido probar. No ocultar errores con mocks, respuestas falsas o etiquetas de éxito. Mantener toda propuesta futura fuera de las afirmaciones de producto actual.

## 24. Decisiones abiertas

- Cobertura actual real y permisos exactos por fuente/importación; revisar antes de ampliar.
- Contratos efectivos de APIs, nombres internos de tablas y rutas; obtenerlos del repositorio.
- Capacidad de aislamiento según kernel, distribución, compiladores y configuración del host.
- Necesidad de comprobadores específicos y forma de validar referencias adicionales.
- Calidad pedagógica y coste/condiciones de los proveedores reales del tutor.
- Viabilidad de BKT, grafo de conocimientos y FSRS tras observación de datos.
- Viabilidad y autorización de integraciones oficiales, sin alterar el alcance manual vigente.
- Despliegue remoto: decisión separada, con modelo de amenaza y requisitos de autenticación antes de cualquier exposición.

**Regla de cierre:** Algora debe permitir aprender más y mejor conservando la autonomía, el trabajo y la honestidad de sus evidencias. No existe una puntuación, un LLM o una métrica que sustituya esas garantías.
