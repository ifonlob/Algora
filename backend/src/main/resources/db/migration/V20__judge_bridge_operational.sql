-- Algora Judge Bridge v1.2.0 (J-03): tablas operativas y constraints compuestas.
-- No se añaden columnas a tablas existentes para preservar to_jsonb(row) y upgrade.py.
ALTER TABLE revision
    ADD CONSTRAINT revision_problem_id_language_unique UNIQUE (problem_id, id, language);
ALTER TABLE practice_session
    ADD CONSTRAINT practice_session_problem_id_unique UNIQUE (problem_id, id);
ALTER TABLE official_result
    ADD CONSTRAINT official_result_problem_id_unique UNIQUE (problem_id, id);

-- 0 o 1 fila; sin fila semilla para no interferir con Backup.restore() ni BD vacía.
CREATE TABLE judge_profile (
    id smallint PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    judge text NOT NULL DEFAULT 'ACEPTA_EL_RETO' CHECK (judge IN ('ACEPTA_EL_RETO')),
    account_id text NOT NULL CHECK (account_id ~ '^[1-9][0-9]{0,15}$'),
    epoch bigint NOT NULL DEFAULT 1 CHECK (epoch >= 1),
    lookup_enabled boolean NOT NULL DEFAULT false,
    updated_at timestamptz NOT NULL DEFAULT now()
);

-- Estado operativo efímero de preparación, observación, polling y confirmación.
CREATE TABLE judge_intent (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    generation uuid NOT NULL,
    judge text NOT NULL DEFAULT 'ACEPTA_EL_RETO' CHECK (judge IN ('ACEPTA_EL_RETO')),
    problem_id integer NOT NULL REFERENCES problem(id),
    revision_id uuid NOT NULL,
    language text NOT NULL CHECK (language IN ('JAVA', 'C', 'CPP')),
    code_sha256 text NOT NULL CHECK (code_sha256 ~ '^[0-9a-f]{64}$'),
    code_bytes integer NOT NULL CHECK (code_bytes BETWEEN 0 AND 65536),
    session_id uuid,
    client_operation_id uuid NOT NULL,
    channel text NOT NULL CHECK (channel IN ('D_PLUS', 'BRIDGE')),
    expected_account text CHECK (expected_account IS NULL OR expected_account ~ '^[1-9][0-9]{0,15}$'),
    state text NOT NULL CHECK (state IN (
        'PREPARED', 'CLAIMED', 'CANDIDATE', 'POLLING', 'RECONCILE',
        'OBSERVED', 'DECLARED', 'CANCELED', 'EXPIRED', 'FAILED'
    )),
    version bigint NOT NULL DEFAULT 1 CHECK (version >= 1),
    prepared_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    expires_at timestamptz NOT NULL,
    claimed_at timestamptz,
    observed_remote_id text CHECK (observed_remote_id IS NULL OR observed_remote_id ~ '^[1-9][0-9]{0,15}$'),
    observed_change text NOT NULL DEFAULT 'UNKNOWN' CHECK (observed_change IN ('UNKNOWN', 'CHANGED', 'UNCHANGED')),
    observed_phase text CHECK (observed_phase IS NULL OR length(observed_phase) BETWEEN 1 AND 40),
    poll_count integer NOT NULL DEFAULT 0 CHECK (poll_count BETWEEN 0 AND 8),
    next_poll_at timestamptz,
    poll_started_at timestamptz,
    poll_expires_at timestamptz,
    lease_owner text CHECK (lease_owner IS NULL OR length(lease_owner) BETWEEN 1 AND 80),
    lease_until timestamptz,
    remote_evidence text NOT NULL DEFAULT 'NONE' CHECK (remote_evidence IN ('NONE', 'OBSERVED_ID', 'WS_CONTRASTED')),
    remote_verdict_raw text CHECK (remote_verdict_raw IS NULL OR remote_verdict_raw IN (
        'IQ', 'AC', 'PE', 'WA', 'CE', 'RTE', 'TL', 'ML', 'OL', 'RF', 'IR'
    )),
    remote_verdict text CHECK (remote_verdict IS NULL OR remote_verdict IN (
        'AC', 'WA', 'PE', 'CE', 'RTE', 'TLE', 'MLE', 'RF', 'OTRO'
    )),
    remote_execution_ms integer CHECK (remote_execution_ms IS NULL OR remote_execution_ms >= 0),
    remote_memory_kib integer CHECK (remote_memory_kib IS NULL OR remote_memory_kib >= 0),
    remote_ranking integer CHECK (remote_ranking IS NULL OR remote_ranking >= 1),
    remote_submitted_at timestamptz,
    remote_error_code text CHECK (remote_error_code IS NULL OR length(remote_error_code) <= 60),
    remote_error_message text CHECK (remote_error_message IS NULL OR length(remote_error_message) <= 300),
    confirm_operation_id uuid,
    confirm_base_version bigint CHECK (confirm_base_version IS NULL OR confirm_base_version >= 1),
    confirm_fingerprint text CHECK (confirm_fingerprint IS NULL OR confirm_fingerprint ~ '^[0-9a-f]{64}$'),
    official_result_id uuid,
    closed_session_id uuid,
    close_reason text CHECK (close_reason IS NULL OR length(close_reason) <= 80),
    updated_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    UNIQUE (generation, client_operation_id),
    FOREIGN KEY (problem_id, revision_id, language) REFERENCES revision(problem_id, id, language),
    FOREIGN KEY (problem_id, session_id) REFERENCES practice_session(problem_id, id),
    FOREIGN KEY (problem_id, official_result_id) REFERENCES official_result(problem_id, id),
    FOREIGN KEY (problem_id, closed_session_id) REFERENCES practice_session(problem_id, id),
    CHECK (expires_at > prepared_at),
    CHECK (state <> 'DECLARED' OR (official_result_id IS NOT NULL AND confirm_operation_id IS NOT NULL)),
    CHECK (remote_ranking IS NULL OR remote_verdict = 'AC'),
    CHECK ((remote_execution_ms IS NULL AND remote_memory_kib IS NULL) OR remote_verdict IN ('AC', 'PE', 'WA'))
);

CREATE INDEX judge_intent_problem_recent ON judge_intent (problem_id, prepared_at DESC);
CREATE INDEX judge_intent_poll_work ON judge_intent (next_poll_at)
    WHERE state = 'POLLING' AND next_poll_at IS NOT NULL;

CREATE TABLE judge_intent_event (
    intent_id uuid NOT NULL REFERENCES judge_intent(id) ON DELETE CASCADE,
    event_id text NOT NULL CHECK (length(event_id) BETWEEN 1 AND 80),
    received_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    PRIMARY KEY (intent_id, event_id)
);
