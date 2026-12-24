# Hoja de ruta de Algora

Algora v1.0.0 es un cuaderno de práctica local y monousuario. La prioridad es
conservar el trabajo, hacer fiable la ejecución y mejorar la práctica diaria
sin convertir las recomendaciones en certificaciones de dominio. Los hitos
expresan objetivos y criterios de decisión, no fechas de entrega.

## Prioridades

| Hito | Dirección | Cómo se comprueba |
|---|---|---|
| **M0 · Línea base** | Mantener reproducibles los flujos esenciales y la distribución. | Compilación, CI, arranque y empaquetado desde fuentes limpias; [guía de verificación](docs/verificacion.md). |
| **M1 · Integridad y seguridad** | Proteger borradores, revisiones y copias; mantener el aislamiento cerrado ante fallos (R-101–R-112). | Regresiones con PostgreSQL, recuperación en destino desechable y pruebas del sandbox en un host compatible. |
| **M2 · Catálogo y muestras** | Ampliar la cobertura por lotes revisables (R-201–R-210) y distinguir títulos, fichas, muestras y clasificaciones. | Medir cobertura por fuente y fecha; reintentos idempotentes, preservación de fichas ante fallos y respeto de las condiciones de uso. |
| **M3 · Cuaderno y accesibilidad** | Mejorar la edición, las plantillas y la continuidad entre sesiones (R-301–R-311), conservando CodeMirror y los borradores por lenguaje. | Recorridos con teclado, pantallas pequeñas, ambos temas, conflictos de guardado y reanudación. |
| **M4 · Tutor opcional** | Evaluar la calidad de las pistas, la progresividad y los cambios revisables (R-401–R-408). | Evaluar por separado estructura, valor pedagógico y privacidad; consentimiento visible por consulta y práctica disponible sin proveedor. |
| **M5 · Aprendizaje explicable** | Ampliar clasificaciones revisadas y razones de recomendación (R-501–R-510). | Procedencia y confianza explícitas; ejercicios reproducibles para cronología, ventanas de evidencia y deduplicación. |
| **M6 · Motor adaptativo experimental** | Evaluar BKT, Elo, FSRS-7, grafo e híbrido antes de hacer promesas sobre eficacia (R-601–R-611). | Comparaciones temporales reproducibles, cobertura declarada y referencia convencional disponible. |
| **M7 · Visual Lab** | Explorar visualizaciones interactivas de algoritmos en incrementos independientes. | Una visualización accesible por teclado que ayude a anticipar un paso y explicar su efecto. No forma parte de v1.0.0. |
| **M8 · Integraciones y acceso remoto** | Alcance opcional; requiere una decisión de producto separada. | Permisos de integración, modelo de amenazas, autenticación, aislamiento, recuperación y pruebas previas. No forma parte de v1.0.0. |

### Estado v1.2.0 · Algora Judge Bridge (puertas G0–G4)

- **G0 (Propuesta redactada, pendiente de ratificación del propietario):** enmiendas propuestas en `SPEC.md` (`F-011`), `ARCHITECTURE.md` (`INV-04`/`INV-15`), `PRODUCT.md`, `DESIGN.md`, `docs/arquitectura.md` (`R-201`) y [dossier operativo](docs/juez-oficial-autorizacion-y-operacion.md).
- **G1 (Pendiente de respuesta del operador):** borrador de solicitud preparado en [docs/juez-oficial-autorizacion-y-operacion.md](docs/juez-oficial-autorizacion-y-operacion.md#2-dossier-g1--autorizaciones-necesarias-y-borrador-para-el-operador). Flags `lookup-enabled` y `bridge-enabled` permanecen en `false`.
- **G2 (Pendiente de sesión autenticada autorizada):** validación real pendiente en Chrome y Brave con Shields activo; pruebas simuladas locales y en CI no acreditan G2.
- **G3 (En curso):** alineamiento de contratos backend ↔ extensión MV3, experiencia de Ajustes/Editor y cobertura E2E sobre el árbol `43f6bbcc` en verificación.
- **G4 (Fuera de alcance):** envío directo automático al juez oficial excluido de `v1.2.0`.

## Editor

- **#102 · M3/M7:** [depuración interactiva local](docs/depurador.md) en Java, C y C++.
  Incremento posterior a 1.0.0. Verificar los motores, el aislamiento, los
  estados observados y la accesibilidad antes de aprobar la entrega.
- **R-311 — en curso:** análisis semántico local en Java, C y C++. Mantener
  F-004, NF-004 y NF-005; verificar E2E-02/E2E-10, compatibilidad de perfiles,
  privacidad, cancelación y degradación sin afectar el cuaderno. Véase
  [decisión y verificación](docs/editor-semantico.md).

## Motor adaptativo: estado y decisiones pendientes

`hibrido-v2` es el recomendador experimental predeterminado; la referencia
convencional sigue disponible como respaldo y opción reversible. El progreso
por habilidades no se convierte en una salida probabilística del híbrido.
FSRS-7 puede sugerir un repaso sin modificar el calendario guardado.

- **R-603:** comparar BKT con una referencia sencilla y no interpretar la
  calibración sin soporte suficiente. Separar desempeño predictivo de utilidad pedagógica.
- **R-605:** verificar temporalidad, valoración explícita y compatibilidad
  numérica de FSRS-7; no inferir valoraciones faltantes.
- **R-607 — pendiente:** decidir la continuidad de cada experimento con datos
  suficientes y evidencia de beneficio. Una prueba sintética acredita el
  comportamiento de la implementación, no su eficacia educativa.
- **R-608–R-611:** mantener la evaluación temporal, la captura reproducible
  de decisiones y un modo reversible; revisar el comportamiento con señales
  ausentes y con historial escaso.

Los contratos, supuestos, referencias primarias y límites están en
[el motor adaptativo](docs/learning-engine.md). Los requisitos y las pruebas
esperadas están en [la especificación](SPEC.md).

## Criterios de aceptación

- Priorizar pérdida de datos, exposición, aislamiento inseguro y flujos esenciales rotos.
- Mantener la compatibilidad del cuaderno y documentar recuperación si cambia su formato.
- Usar las comprobaciones pertinentes al riesgo e indicar qué se probó con servicios reales.
- No dar por resuelto un hito por la existencia de código, una métrica sintética o una prueba parcial.
- Registrar decisiones que cambien contratos, límites o alcance en la
  [arquitectura](ARCHITECTURE.md) y cambios publicados en el [changelog](CHANGELOG.md).
