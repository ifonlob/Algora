-- Corrección A/B (AUDITORIA-ASTRA, fase 1): trazabilidad e idempotencia de
-- los resultados oficiales declarados. Aditiva sobre V14.
-- declared_at es el instante (del servidor) en que se registró la
-- declaración; en filas antiguas queda NULL = desconocido (no se inventa a
-- partir de submitted_on, que es la fecha declarada del envío).
-- client_operation_id distingue dos envíos reales iguales de un reintento
-- de la misma operación (clave del cliente, UUID generado al declarar).
-- session_id enlaza explícitamente la declaración con la sesión de práctica
-- en la que se practicó el código enviado, sin deducir identidad por texto.
-- corrects_id deja trazabilidad de qué declaración corrige a cuál.
-- Las FK diferidas permiten restaurar copias (official_result se inserta
-- antes que practice_session y las correcciones pueden venir en cualquier
-- orden de la copia); la validación de pertenencia al reto se hace en
-- Practice.declare y en Backup.validateCopiedTables.
ALTER TABLE official_result
    ADD COLUMN declared_at timestamptz,
    ADD COLUMN client_operation_id uuid,
    ADD COLUMN session_id uuid REFERENCES practice_session(id) DEFERRABLE INITIALLY DEFERRED,
    ADD COLUMN corrects_id uuid REFERENCES official_result(id) DEFERRABLE INITIALLY DEFERRED;

-- Un reintento (también concurrente) de la misma operación por reto no crea
-- una segunda fila; sin client_operation_id se mantiene la inserción libre.
CREATE UNIQUE INDEX official_client_operation_once
    ON official_result(problem_id, client_operation_id)
    WHERE client_operation_id IS NOT NULL;

-- Apoyo a la captura de observaciones (Learning.captureObservation):
-- AC por revisión exacta de la sesión y AC vinculado a la sesión.
CREATE INDEX official_ac_by_revision
    ON official_result(problem_id, revision_id, submitted_on, id)
    WHERE verdict = 'AC';
CREATE INDEX official_ac_by_session
    ON official_result(session_id, submitted_on, id)
    WHERE verdict = 'AC' AND session_id IS NOT NULL;
