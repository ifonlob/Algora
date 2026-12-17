# 10. Conclusiones

## Objetivos del proyecto y estado de alcance

Esta sección evalúa los objetivos declarados en la §1 frente a la implementación vigente (versión publicada v1.0.0 y rama `develop`), sin presentar como alcanzados los objetivos que siguen pendientes en el roadmap.

| Objetivo | Estado | Evidencia en la implementación |
|---|---|---|
| OF-01 Practicar problemas en Java, C y C++ con ejecución aislada | Alcanzado | Endpoints `/problems/{id}/runs`, runner con Bubblewrap/cgroups v2, perfiles verificados |
| OF-02 Conservar borradores, revisiones y notas por reto y lenguaje | Alcanzado | Tablas `draft`, `revision`; borradores independientes por lenguaje |
| OF-03 Organizar sesiones y repasos con cierre y reflexión | Alcanzado | Tablas `practice_session`, `study`; `PUT /sessions/{id}`, `reviewRating` |
| OF-04 Seguimiento basado en evidencias (60/30 días) | Alcanzado | `Learning`, `learning_observation`, `GET /dashboard` |
| OF-05 Recomendar el siguiente reto de forma explicable | Alcanzado (sin calibrar) | `recomendaciones-v2` (R-507); híbrido en sombra `hibrido-v1` (R-609) |
| OF-06 Tutor opcional con consentimiento por consulta | Alcanzado | `AIProvider`, `PUT /tutor/provider`, confirmación por consulta |
| OF-07 Exportar y restaurar copias privadas del cuaderno | Alcanzado | `/backup`, copias JSON v3/v4/v5, validación de relaciones |
| OF-08 Degradación controlada si el ejecutor falla | Alcanzado | Editor y catálogo funcionan sin runner; diagnóstico en `.retolab/` |

## Resultados obtenidos

- **Aplicación local, privada y monousuario** para practicar programación competitiva en Java, C y C++, con ejecución aislada de muestras y comparación exacta (normaliza CRLF a LF, conserva invisibles).
- **Catálogo y descubrimiento** de problemas de ¡Acepta el reto! con búsqueda por ID/título, filtros por concepto y dificultad, y conservación de procedencia.
- **Editor CodeMirror 6** con resaltado, plantillas por esquema de entrada, borradores independientes por lenguaje e historial de revisiones inmutables.
- **Sesiones transaccionales** con pausa, suspensión y reanudación sin pérdida de borrador ni contexto.
- **Seguimiento de aprendizaje** basado en evidencias: ventanas de 60/30 días, aplicación autónoma, consolidación observada, niveles por habilidad.
- **Motor adaptativo en sombra** con cinco componentes (BKT, Elo, FSRS-7, grafo de prerrequisitos e híbrido), todos expuestos como hipótesis explicables con `calibrated: false`.
- **Tutor opcional** con consentimiento por consulta, clave temporal en memoria del backend y cambios revisables.
- **Copias privadas JSON** versionadas (v1–v5) con exportación, restauración y borrado, y validación de relaciones en transacción.
- **CI automatizada** con cinco jobs (backend, frontend, documentación/seguridad, runner estático, integración PostgreSQL+Playwright) y CI Gate que exige el éxito de todos.
- **Distribución versionada** con SemVer, checksums SHA-256 y artefacto conservado siete días, sin auto-publicación.

## Limitaciones honestas

- Pasar las muestras locales **no** es una aceptación del juez; el AC es manual y declarado sobre la revisión exacta.
- Sin JDK 7 real, el perfil Java es aproximado; C/C++ son aproximaciones documentadas, y el juez (32 bits) no es la máquina local (x86-64).
- El híbrido está activo por defecto como experimento reversible. Sus señales no están calibradas empíricamente: orientan, no certifican (decisión R-607 del roadmap).
- El catálogo se amplía por importación acotada desde el sitio oficial; ningún contenido se presenta como descargado si no lo está.
- Alcance local, privado y monousuario. Un despliegue remoto exigiría autenticación, autorización y aislamiento adicionales (hito M8 del roadmap).
- La paridad binaria FSRS-7 con el binario ascendente (`fsrs-rs` v7.0.0) sigue pendiente: no hay `cargo`/`rustc` en el entorno para ejecutar el binario de referencia.
- El objetivo de accesibilidad WCAG 2.2 AA es un objetivo de diseño sujeto a verificación real; no se declara conformidad sin auditoría.
- Ninguna de las pruebas automatizadas acredita eficacia pedagógica ni calibración del motor adaptativo.

## Mejoras futuras (pendientes, no implementadas)

Estas mejoras figuran en el roadmap o como decisiones abiertas. No se presentan como parte de la versión actual.

- **R-607:** Decisión de incorporación, rechazo o continuidad del motor adaptativo (BKT, Elo, FSRS-7, híbrido) tras evaluación con datos reales.
- **R-610:** Validación de utilidad y activación del híbrido como recomendador principal con datos reales.
- **R-611:** UI para capturar la valoración de repaso en pantalla (actualmente solo por API desde R-604).
- **M8 del roadmap:** Autenticación, autorización y aislamiento adicionales para despliegue remoto seguro.
- Calibración empírica de parámetros BKT, Elo y FSRS-7 con datos de uso reales.
- Paridad binaria FSRS-7 contra el binario ascendente de `fsrs-rs` v7.0.0.
- OpenAPI dedicado y cobertura porcentual formal de pruebas.

## Navegación

[Anterior: 09-manual-usuario.md](09-manual-usuario.md) | [Índice: docs/README.md](README.md) | [Siguiente: —]
