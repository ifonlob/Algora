-- R-602: proyección BKT en modo sombra por (concepto, política).
-- Es un snapshot reconstruible replayando learning_observation elegibles;
-- no entra en la copia v3 (como un índice) y se descarta al borrar/restaurar.
CREATE TABLE bkt_shadow_snapshot (
    concept text NOT NULL CHECK (length(concept) BETWEEN 1 AND 150),
    policy_version text NOT NULL CHECK (length(policy_version) BETWEEN 1 AND 100),
    mastery double precision NOT NULL CHECK (mastery >= 0 AND mastery <= 1),
    observations integer NOT NULL CHECK (observations >= 0),
    correct integer NOT NULL CHECK (correct >= 0 AND correct <= observations),
    last_finished_at timestamptz,
    last_session_id uuid,
    params jsonb NOT NULL CHECK (jsonb_typeof(params) = 'object'),
    computed_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (concept, policy_version),
    CHECK ((observations = 0) = (last_session_id IS NULL)),
    CHECK ((observations = 0) = (last_finished_at IS NULL))
);
