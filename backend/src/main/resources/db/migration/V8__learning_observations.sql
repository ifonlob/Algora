-- R-601: hechos de observación adaptativa congelados al cerrar una sesión.
-- V7 está reservado en otra línea; esta migración es aditiva sobre V6.
CREATE TABLE learning_observation (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    session_id uuid NOT NULL UNIQUE REFERENCES practice_session(id) ON DELETE CASCADE,
    problem_id integer NOT NULL REFERENCES problem(id),
    revision_id uuid,
    language text CHECK (language IN ('JAVA', 'C', 'CPP')),
    started_at timestamptz NOT NULL,
    finished_at timestamptz NOT NULL,
    is_review boolean NOT NULL,
    autonomous boolean,
    reflection_length integer NOT NULL CHECK (reflection_length >= 0),
    concept text,
    classification_status text NOT NULL CHECK (classification_status IN ('REVIEWED', 'PROVISIONAL', 'STALE', 'NONE')),
    classification_source_version text,
    classification_version text,
    classification_provenance text,
    reviewed_source text,
    policy_version text NOT NULL CHECK (length(policy_version) BETWEEN 1 AND 100),
    decision text NOT NULL CHECK (decision IN ('INCLUDED', 'EXCLUDED')),
    category text CHECK (category IN ('AUTONOMOUS_SOLVED', 'ASSISTED_SOLVED', 'REVIEW', 'INSUFFICIENT_EVIDENCE')),
    reasons jsonb NOT NULL CHECK (jsonb_typeof(reasons) = 'array' AND jsonb_array_length(reasons) > 0),
    evidence jsonb NOT NULL CHECK (jsonb_typeof(evidence) = 'array'),
    created_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (problem_id, revision_id) REFERENCES revision(problem_id, id),
    CHECK (decision <> 'INCLUDED' OR category IN ('AUTONOMOUS_SOLVED', 'ASSISTED_SOLVED', 'REVIEW')),
    CHECK (decision <> 'INCLUDED' OR concept IS NOT NULL)
);
CREATE INDEX learning_observation_reconstruction
    ON learning_observation (problem_id, finished_at, session_id);
CREATE INDEX learning_observation_chronological
    ON learning_observation (finished_at, session_id);
