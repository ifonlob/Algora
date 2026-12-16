-- Corrección G (AUDITORIA-ASTRA, fase 4): foto inicial de la sesión.
-- Los atributos de decisión (nivel revisado, concepto primario revisado y
-- versión de esa clasificación revisada) se congelan al ABRIR la sesión, no
-- al cerrarla: una reclasificación durante la sesión no puede reescribir la
-- predicción histórica ni el ancla Elo aplicable al inicio. Todo NULL =
-- sin revisión utilizable en ese instante (o fila anterior a V16, sin foto
-- inicial conocida: nunca se rellena a posteriori desde el cierre).
-- Aditiva sobre V15; las copias v1-v5 sin estas columnas restauran a NULL.
ALTER TABLE practice_session
    ADD COLUMN start_level integer CHECK (start_level BETWEEN 1 AND 5),
    ADD COLUMN start_concept text CHECK (length(start_concept) BETWEEN 1 AND 150),
    ADD COLUMN start_classification_version text
        CHECK (length(start_classification_version) BETWEEN 1 AND 255);

ALTER TABLE learning_observation
    ADD COLUMN start_level integer CHECK (start_level BETWEEN 1 AND 5),
    ADD COLUMN start_concept text CHECK (length(start_concept) BETWEEN 1 AND 150),
    ADD COLUMN start_classification_version text
        CHECK (length(start_classification_version) BETWEEN 1 AND 255);
