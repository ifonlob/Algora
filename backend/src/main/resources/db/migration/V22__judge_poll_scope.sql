-- F2: persistencia del estado de parada del ámbito de sondeo WS (HTTP 403/429)
-- entre reinicios del backend, independiente del espacio personal del usuario
-- (no se exporta en copias ni se borra al restaurar o ejecutar BORRAR).
-- V1-V21 permanecen intactas.
CREATE TABLE judge_poll_scope (
    judge text PRIMARY KEY CHECK (judge IN ('ACEPTA_EL_RETO')),
    stopped boolean NOT NULL DEFAULT false,
    http_status integer CHECK (http_status IS NULL OR http_status IN (403, 429)),
    blocked_until timestamptz,
    reason text CHECK (reason IS NULL OR length(reason) <= 300),
    updated_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    CHECK (NOT stopped OR http_status IS NOT NULL),
    CHECK (blocked_until IS NULL OR stopped),
    CHECK (http_status IS NULL OR http_status <> 403 OR blocked_until IS NULL)
);
