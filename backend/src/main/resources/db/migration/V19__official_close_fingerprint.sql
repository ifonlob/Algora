-- Idempotencia durable de los campos de cierre al declarar resultados oficiales (#123).
-- Nullable para conservar compatibilidad directa con filas existentes y copias v1–v5.
-- close_fingerprint_v1 almacena únicamente el SHA-256 canónico vinculado a
-- (problem_id, client_operation_id) y a (reflection, autonomous, scheduleReview),
-- sin persistir el texto de la reflexión ni cambiar official_result.id.
ALTER TABLE official_result
    ADD COLUMN close_fingerprint_v1 text,
    ADD CONSTRAINT valid_official_close_fingerprint CHECK (
        close_fingerprint_v1 IS NULL
        OR (client_operation_id IS NOT NULL AND close_fingerprint_v1 ~ '^[0-9a-f]{64}$')
    );
