-- Algora Judge Bridge v1.2.0 (J-03): enlace duradero separado de official_result.
ALTER TABLE official_result
    ADD CONSTRAINT official_result_id_problem_revision_unique UNIQUE (id, problem_id, revision_id);

CREATE TABLE judge_link (
    official_result_id uuid PRIMARY KEY,
    judge text NOT NULL DEFAULT 'ACEPTA_EL_RETO' CHECK (judge IN ('ACEPTA_EL_RETO')),
    remote_id text NOT NULL CHECK (remote_id ~ '^[1-9][0-9]{0,15}$'),
    account_id text CHECK (account_id IS NULL OR account_id ~ '^[1-9][0-9]{0,15}$'),
    problem_id integer NOT NULL REFERENCES problem(id),
    revision_id uuid NOT NULL,
    language text NOT NULL CHECK (language IN ('JAVA', 'C', 'CPP')),
    channel text NOT NULL CHECK (channel IN ('D_PLUS', 'BRIDGE')),
    remote_evidence text NOT NULL CHECK (remote_evidence IN ('OBSERVED_ID', 'WS_CONTRASTED')),
    binding text NOT NULL DEFAULT 'DECLARADO' CHECK (binding = 'DECLARADO'),
    verdict_raw text CHECK (verdict_raw IS NULL OR verdict_raw IN (
        'AC', 'PE', 'WA', 'CE', 'RTE', 'TL', 'ML', 'OL', 'RF', 'IR'
    )),
    verdict text CHECK (verdict IS NULL OR verdict IN (
        'AC', 'WA', 'PE', 'CE', 'RTE', 'TLE', 'MLE', 'RF', 'OTRO'
    )),
    execution_ms integer CHECK (execution_ms IS NULL OR execution_ms >= 0),
    memory_kib integer CHECK (memory_kib IS NULL OR memory_kib >= 0),
    ranking integer CHECK (ranking IS NULL OR ranking >= 1),
    remote_submitted_at timestamptz,
    observed_at timestamptz NOT NULL,
    imported_history boolean NOT NULL DEFAULT false,
    UNIQUE (judge, remote_id),
    FOREIGN KEY (official_result_id, problem_id, revision_id) REFERENCES official_result(id, problem_id, revision_id),
    FOREIGN KEY (problem_id, revision_id, language) REFERENCES revision(problem_id, id, language),
    CHECK (ranking IS NULL OR verdict = 'AC'),
    CHECK ((execution_ms IS NULL AND memory_kib IS NULL) OR verdict IN ('AC', 'PE', 'WA')),
    CHECK (remote_evidence <> 'WS_CONTRASTED' OR (verdict_raw IS NOT NULL AND verdict IS NOT NULL))
);

CREATE INDEX judge_link_problem ON judge_link (problem_id, observed_at DESC);
