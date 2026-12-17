# Anexo E — Copias privadas del cuaderno

## Formato y versiones

La copia JSON del cuaderno (`retolab-workspace`, `version: 3`) contiene `settings`, `exportedAt` y `tables`: `problem`, `problem_source`, `test_case`, `draft`, `revision`, `study`, `classification_change`, `execution`, `execution_case`, `official_result`, `tutoring`, `practice_session` y `learning_observation` (esta última tras `practice_session`, en orden `(finished_at, session_id)`). Las filas usan los nombres de columna de las migraciones, incluido el lenguaje; se conservan UUID, fechas y referencias.

Las copias v1 y v2 siguen legibles (formato version-aware: restauran con cero observaciones); al restaurar una copia de versión 1, se añade Java a sus borradores y revisiones. El formato es una instantánea privada, no un API de intercambio ni de mezcla de dos espacios.

Excluye la caché, los trabajos de importación y la configuración secreta. La restauración valida el formato y las relaciones en una transacción; `learning_observation` forma parte del espacio `PERSONAL` (espacio vacío y borrado).

## Validación de restauración

La validación previa a escribir es profunda por versión: coherencia de sesión/revisión/lenguaje y tiempos en observaciones; decisión/categoría/clasificación según la captura vigente; testigo válido en `execution_case` u `official_result` (AC de la copia) para toda observación `INCLUDED`; `D` y `anchor_key` de `elo_anchor` según `elo-v1`/`EloShadow.anchorKey`; enlaces de `practice_session`, `execution_case` y `official_result` al mismo reto o a su ejecución/revisión. Los campos ausentes en copias viejas se omiten.

`Backup.restore` considera ocupadas también las preferencias distintas de las predeterminadas —con una excepción: un destino cuya única personalidad sean impresiones automáticas mostradas (`adaptive_decision` con captura `shown` de `dashboardMain`, sin ninguna elección) no bloquea la restauración y esas filas se sustituyen dentro de la misma transacción; una elección o una captura explícita sí mantienen el rechazo—. Las lee bajo el mismo bloqueo exclusivo de `workspace` que usa el guardado de preferencias. Si el guardado se confirma primero, se rechaza la restauración; si la restauración gana, el guardado con la generación anterior se rechaza.

## Flujo de exportación y restauración

1. Exportar el JSON desde Ajustes y guardarlo fuera del volumen (excluye secretos, pero contiene el trabajo).
2. Antes de actualizar, probar la restauración en una instalación desechable vacía.
3. La restauración requiere un destino sin datos personales, valida las relaciones, desactiva el permiso remoto del tutor y protege frente a pestañas antiguas.

## Navegación

[Anterior: Anexo D — Seguridad del sandbox](seguridad-sandbox.md) | [Índice: docs/README.md](../README.md) | [Siguiente: Anexo F — CI/CD](cicd.md)
