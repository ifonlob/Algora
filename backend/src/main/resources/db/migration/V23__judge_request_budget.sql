-- Estado operativo independiente de generación, perfil y copias personales.
-- Una reserva sin cierre (caída durante HTTP) permanece bloqueada hasta revisión.
CREATE TABLE judge_request_gate (
    judge text PRIMARY KEY CHECK (judge = 'ACEPTA_EL_RETO'),
    ticket uuid,
    reserved_at timestamptz,
    next_ws_at timestamptz NOT NULL DEFAULT '-infinity',
    next_catalog_at timestamptz NOT NULL DEFAULT '-infinity',
    salt uuid NOT NULL DEFAULT gen_random_uuid(),
    CHECK ((ticket IS NULL) = (reserved_at IS NULL))
);

INSERT INTO judge_request_gate(judge, next_ws_at, next_catalog_at)
SELECT 'ACEPTA_EL_RETO', deadline, deadline
FROM (SELECT CASE WHEN EXISTS (SELECT 1 FROM judge_intent WHERE poll_count > 0)
                  THEN statement_timestamp() + interval '30 seconds'
                  ELSE '-infinity'::timestamptz END AS deadline) previous;

-- Huella local para no conservar en claro el identificador tras BORRAR.
CREATE TABLE judge_submission_budget (
    submission_key bytea PRIMARY KEY CHECK (octet_length(submission_key) = 32),
    used integer NOT NULL CHECK (used BETWEEN 1 AND 8),
    expires_at timestamptz NOT NULL
);

-- Consolidar las lecturas conocidas de V22 sin prolongar ventanas existentes.
INSERT INTO judge_submission_budget(submission_key, used, expires_at)
SELECT sha256(convert_to(g.salt::text || ':' || i.observed_remote_id, 'UTF8')),
       least(8, sum(i.poll_count))::integer,
       min(least(i.poll_expires_at, i.poll_started_at + interval '5 minutes',
                 coalesce(i.poll_expires_at, statement_timestamp())))
FROM judge_intent i JOIN judge_request_gate g ON g.judge = i.judge
WHERE i.observed_remote_id IS NOT NULL AND i.poll_count > 0
GROUP BY g.salt, i.observed_remote_id;
