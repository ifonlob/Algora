-- R-608: prototipo Elo personal en modo sombra (política elo-v1).
-- elo_anchor fija nivel y dificultad D por (problema, huella congelada de
-- la observación, política) en el primer uso; elo_shadow_snapshot es el
-- rating reconstruible replayando learning_observation elegibles.
-- Ninguna de las dos entra en la copia v3 (como un índice): se descartan
-- al borrar/restaurar y se reconstruyen desde la pedagogía restaurada y
-- las huellas congeladas en las observaciones.
CREATE TABLE elo_anchor (
    problem_id integer NOT NULL REFERENCES problem(id) ON DELETE CASCADE,
    anchor_key text NOT NULL CHECK (length(anchor_key) BETWEEN 1 AND 255),
    policy_version text NOT NULL CHECK (length(policy_version) BETWEEN 1 AND 100),
    reviewed_source text,
    classification_source_version text,
    classification_version text,
    level integer NOT NULL CHECK (level BETWEEN 1 AND 5),
    difficulty double precision NOT NULL
        CHECK (difficulty > '-Infinity'::double precision AND difficulty < 'Infinity'::double precision),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (problem_id, anchor_key, policy_version)
);
CREATE TABLE elo_shadow_snapshot (
    policy_version text PRIMARY KEY CHECK (length(policy_version) BETWEEN 1 AND 100),
    rating double precision NOT NULL
        CHECK (rating > '-Infinity'::double precision AND rating < 'Infinity'::double precision),
    applied integer NOT NULL CHECK (applied >= 0),
    last_finished_at timestamptz,
    last_session_id uuid,
    params jsonb NOT NULL CHECK (jsonb_typeof(params) = 'object'),
    computed_at timestamptz NOT NULL DEFAULT now(),
    CHECK ((applied = 0) = (last_session_id IS NULL)),
    CHECK ((applied = 0) = (last_finished_at IS NULL))
);
