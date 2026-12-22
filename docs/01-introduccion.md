# 1. Introducción, objetivos y alcance

## Estado de esta documentación

Esta memoria documenta la versión publicada **v1.0.0** de Algora y, cuando se indica expresamente, el desarrollo vigente en la rama `develop`. Cada afirmación se contrasta con el código, las migraciones, los contratos técnicos y las evidencias de prueba del repositorio. No se presentan como implementadas funcionalidades pendientes, ni se inventan pruebas, métricas ni experiencias personales.

## Origen de la idea y motivación

Algora nace como un cuaderno local y privado para practicar programación competitiva a partir de problemas reales de **[¡Acepta el reto!](https://aceptaelreto.com)** en Java, C y C++. La motivación es reducir la fricción entre querer practicar un problema y comenzar a resolverlo, sin reducir el aprendizaje a obtener respuestas ni a acumular ejercicios.

En el flujo habitual de práctica, el estudiante debe localizar un reto por identificador o tema, disponer de muestras de entrada y salida, escribir código, ejecutarlo de forma aislada, comparar resultados, conservar revisiones alternativas, organizar repasos y decidir qué practicar después. Algora integra el catálogo, los enunciados disponibles, las plantillas, el editor, la ejecución real de muestras, el historial, las notas, el tutor opcional y el seguimiento del aprendizaje en un único espacio local.

El producto se desarrolló como un proyecto individual de software. No es un juez de código propio, ni un panel de actividad compartido, ni una plataforma multiusuario. Toda la ejecución esencial funciona sin depender de servicios externos.

## Problemática

La práctica de programación competitiva presenta varias fricciones que Algora aborda:

- **Dispersión del contexto:** el enunciado, las muestras, el código, las revisiones y las notas están separados en distintas herramientas y pestañas.
- **Ejecución insegura o inexistente:** compilar y ejecutar código no confiable en la máquina del estudiante expone al equipo a riesgos; ejecutar directamente sin aislamiento no es aceptable.
- **Falta de trazabilidad:** una ejecución local no es un envío al juez ni un veredicto oficial, y superar las muestras disponibles no acredita corrección general ni dominio.
- **Progreso opaco:** actividad, resolución asistida, resolución autónoma y consolidación son dimensiones distintas que no deben colapsar en una sola etiqueta de «resuelto».
- **Pérdida de trabajo:** los cambios de reto, lenguaje o pestaña, los fallos de red y los fallos del ejecutor no deben hacer perder el borrador ni el contexto.
- **Tutor como autoridad:** una integración de IA opcional nunca debe sustituir al estudiante ni alterar el código ni el dominio automáticamente.

## Justificación

Algora se justifica como un entorno de aprendizaje local, privado y monousuario que ofrece:

1. **Aislamiento de ejecución:** el código no confiable se compila y ejecuta en un servicio separado (runner Python) con Bubblewrap y cgroups v2, sin red, con límites de CPU, memoria, procesos y salida. Nunca hay ejecución directa insegura desde el backend web.
2. **Evidencia reproducible:** cada resultado queda ligado a la revisión exacta de código, el lenguaje, las pruebas y el perfil que lo produjeron. Las revisiones son instantáneas inmutables.
3. **Tutor opcional y consentido:** el envío de código o contexto a un proveedor de IA requiere consentimiento por consulta; las notas y el enunciado privado nunca salen del cuaderno.
4. **Copia y recuperación privadas:** exportación e importación de JSON del cuaderno, con validación de relaciones y protección frente a pestañas antiguas.
5. **Degradación controlada:** si el ejecutor no está disponible, el editor y el catálogo siguen funcionando.

## Objetivos

Los objetivos del proyecto, verificables frente a la implementación, son:

| Objetivo | Cómo se verifica en la implementación |
|---|---|
| OF-01 | Practicar problemas de ¡Acepta el reto! en Java, C y C++ con ejecución aislada de muestras | Endpoints `/problems/{id}/runs`, runner con Bubblewrap y cgroups v2, perfiles JDK 7/OpenJDK 17/GCC C17/G++ C++11 |
| OF-02 | Conservar borradores, revisiones y notas por reto y lenguaje | Tablas `draft`, `revision`; borradores independientes por lenguaje |
| OF-03 | Organizar sesiones y repasos, con cierre y reflexión | Tablas `practice_session`, `study`; `PUT /sessions/{id}`, `reviewRating` |
| OF-04 | Seguir el aprendizaje basado en evidencias (60/30 días, aplicación autónoma, consolidación) | `Learning`, `learning_observation`, `GET /dashboard`, `GET /dashboard/evidence/{problemId}` |
| OF-05 | Recomendar el siguiente reto de forma explicable | `recomendaciones-v2` (R-507) e híbrido en sombra `hibrido-v1` (R-609) |
| OF-06 | Tutor opcional con consentimiento por consulta | `AIProvider`, `PUT /tutor/provider`, confirmación por consulta |
| OF-07 | Exportar y restaurar copias privadas del cuaderno | `/backup`, migraciones versionadas Flyway V1–V16 |
| OF-08 | Degradación controlada si el ejecutor falla | Editor y catálogo funcionan sin runner; diagnóstico en `.retolab/` |

## Público objetivo

- Estudiantes de programación y personas que entrenan algoritmia, desde fundamentos hasta técnicas avanzadas.
- Uso individual, local y privado: una persona en su propio equipo.
- No hay roles de profesor, administrador ni multiusuario en el estado actual. El despliegue remoto exigiría autenticación, autorización y aislamiento adicionales (hito M8 del roadmap).

## Alcance

**Dentro del alcance (v1.0.0):**
- Catálogo y descubrimiento de problemas (ID, título, volumen, dificultad, categorías, estado personal).
- Editor CodeMirror 6 con resaltado para Java, C y C++, plantillas por esquema de entrada y borradores independientes por lenguaje.
- Ejecución aislada de muestras públicas y entrada personalizada, con comparación exacta (normaliza CRLF a LF).
- Historial de revisiones, restauración como revisión nueva, descarga de código.
- Notas personales, enunciado privado autorizado, favoritos y valoración propia.
- Sesiones únicas activas con pausa, suspensión y reanudación transaccional.
- Seguimiento basado en evidencias: ventanas de 60/30 días, aplicación autónoma, consolidación observada, niveles por habilidad.
- Motor adaptativo en sombra: BKT, Elo, FSRS-7, grafo de prerrequisitos e híbrido, todos sin calibrar empíricamente.
- Tutor opcional con consentimiento por consulta y clave temporal en memoria del backend.
- Copias privadas JSON (exportar/restaurar/borrar) y registros de ejecución.

**Fuera del alcance actual:**
- Cuentas, equipos, despliegue público, autenticación remota, juez propio equivalente al oficial, acceso a casos privados del juez, envío automático al juez, clasificación competitiva global, monetización.
- Portal familiar, fichaje, checklist de tareas, notificaciones push, chat, mapas/rutas, ranking ponderado de compatibilidad, detección de patrones, informes, facturación, videollamadas e integración con historiales clínicos.
- Calibración empírica del motor adaptativo (tarea R-607 del roadmap): los algoritmos se muestran como hipótesis explicables, nunca como dominio certificado.

## Metodología

La documentación se elabora a partir de la inspección del repositorio vigente (código fuente, migraciones Flyway, contratos técnicos en `docs/arquitectura.md`, pruebas de integración en `scripts/ci/`, especificaciones en `SPEC.md`, `ARCHITECTURE.md`, `DESIGN.md` y `ROADMAP.md`). Se distingue:

- **Base existente:** comportamiento documentado como implementado en el repositorio.
- **Norma:** garantía exigible para preservar o mejorar.
- **Evolución / propuesta:** funcionalidad futura no implementada.

No se añaden campos, requisitos ni pruebas antes de que una funcionalidad los necesite. Se utilizan exclusivamente datos ficticios o sintéticos generados localmente; no se almacenan patologías, medicación, diagnósticos, direcciones reales, coordenadas reales ni datos personales o sanitarios reales.

La estructura de esta memoria sigue la referencia académica de proyectos de Desarrollo de Aplicaciones Web (10 documentos principales más anexos), con índice general, navegación anterior/índice/siguiente y enlaces relativos entre todos los documentos.

## Relación con otros documentos del repositorio

| Documento | Contenido |
|---|---|
| `README.md` | Presentación del producto, funcionalidades, motor adaptativo, instalación, seguridad, testing, limitaciones |
| `SPEC.md` | Especificación funcional y de producto (requisitos F-xxx / NF-xxx y aceptación) |
| `ARCHITECTURE.md` | Arquitectura técnica, decisiones de ingeniería e invariantes |
| `DESIGN.md` | Contrato de diseño y experiencia de usuario (tokens, temas, accesibilidad) |
| `ROADMAP.md` | Prioridades, hito del motor adaptativo y decisiones pendientes |
| `PRODUCT.md` | Descripción de alcance del producto existente |
| `CHANGELOG.md` | Registro de cambios por versión |
| `docs/arquitectura.md` | Contratos técnicos detallados y decisiones existentes |
| `docs/verificacion.md` | Estrategia, ejecuciones y evidencias de prueba |
| `docs/distribucion.md` | Preparación, instalación y recuperación de la distribución |
| `docs/learning-engine.md` | Diseño del motor de aprendizaje adaptativo |
| `docs/development-workflow.md` | Flujo de contribución, ramas, PR y CI |
| `docs/anexos/` | Arquitectura, modelo entidad-relación, API REST, sandbox, copias, CI/CD, bibliografía y motor adaptativo |

## Navegación

[Anterior: —] | [Índice: docs/README.md](README.md) | [Siguiente: 02-descripcion.md](02-descripcion.md)
