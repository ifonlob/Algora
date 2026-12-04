CREATE TABLE workspace (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    generation uuid NOT NULL DEFAULT gen_random_uuid(),
    settings jsonb NOT NULL DEFAULT '{}' CHECK (jsonb_typeof(settings) = 'object')
);
INSERT INTO workspace DEFAULT VALUES;

CREATE TABLE problem (
    id integer PRIMARY KEY CHECK (id BETWEEN 100 AND 999999),
    title text NOT NULL CHECK (length(title) BETWEEN 1 AND 300),
    volume integer GENERATED ALWAYS AS (id / 100) STORED,
    discovered_at timestamptz NOT NULL DEFAULT now(),
    stats jsonb,
    pedagogy jsonb,
    reviewed_source text,
    starter boolean NOT NULL DEFAULT false,
    checked_at timestamptz
);

CREATE TABLE problem_source (
    problem_id integer NOT NULL REFERENCES problem,
    fingerprint text NOT NULL CHECK (fingerprint ~ '^[0-9a-f]{64}$'),
    observed_at timestamptz NOT NULL DEFAULT now(),
    current boolean NOT NULL DEFAULT true,
    metadata jsonb NOT NULL CHECK (jsonb_typeof(metadata) = 'object'),
    PRIMARY KEY (problem_id, fingerprint)
);
CREATE UNIQUE INDEX one_current_problem_source ON problem_source(problem_id) WHERE current;

CREATE TABLE test_case (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    problem_id integer NOT NULL REFERENCES problem,
    origin text NOT NULL CHECK (origin IN ('PUBLIC', 'PERSONAL', 'VALIDATED', 'PROPOSED')),
    name text NOT NULL CHECK (length(name) BETWEEN 1 AND 100),
    stdin text NOT NULL CHECK (octet_length(stdin) <= 65536),
    expected text CHECK (octet_length(expected) <= 65536),
    source_version text,
    validation text CHECK (length(validation) <= 2000),
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (problem_id, id),
    FOREIGN KEY (problem_id, source_version) REFERENCES problem_source,
    CHECK ((origin = 'PUBLIC') = (source_version IS NOT NULL)),
    CHECK (origin NOT IN ('PUBLIC', 'VALIDATED') OR (expected IS NOT NULL AND validation IS NOT NULL))
);
CREATE UNIQUE INDEX one_public_archive_sample ON test_case(problem_id, source_version) WHERE origin = 'PUBLIC';

CREATE TABLE draft (
    problem_id integer PRIMARY KEY REFERENCES problem,
    version uuid NOT NULL,
    code text NOT NULL CHECK (octet_length(code) <= 65536),
    updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE revision (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    problem_id integer NOT NULL REFERENCES problem,
    code text NOT NULL CHECK (octet_length(code) <= 65536),
    name text NOT NULL CHECK (length(name) BETWEEN 1 AND 100),
    kind text NOT NULL CHECK (kind IN ('MANUAL', 'RUN', 'RESTORE', 'TUTOR')),
    restored_from uuid,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (problem_id, id),
    FOREIGN KEY (problem_id, restored_from) REFERENCES revision(problem_id, id) DEFERRABLE INITIALLY DEFERRED
);
CREATE INDEX revision_history ON revision(problem_id, created_at DESC);

CREATE TABLE study (
    problem_id integer PRIMARY KEY REFERENCES problem,
    version uuid NOT NULL,
    work text NOT NULL CHECK (work IN ('NEW', 'ACTIVE', 'PARKED', 'REVIEW')),
    favorite boolean NOT NULL,
    notes text NOT NULL CHECK (length(notes) <= 12000),
    personal_level integer CHECK (personal_level BETWEEN 1 AND 5),
    review_at date,
    input_scheme text CHECK (input_scheme IN ('GENERIC', 'COUNT', 'SENTINEL', 'EOF', 'SINGLE')),
    classification jsonb,
    private_statement text NOT NULL CHECK (length(private_statement) <= 24000),
    updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE classification_change (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    problem_id integer NOT NULL REFERENCES problem,
    previous jsonb,
    replacement jsonb,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE execution (
    id uuid PRIMARY KEY,
    problem_id integer NOT NULL REFERENCES problem,
    revision_id uuid NOT NULL,
    source_version text,
    request_hash text NOT NULL,
    state text NOT NULL CHECK (state IN ('QUEUED', 'COMPILING', 'RUNNING', 'DONE', 'FAILED', 'CANCELING', 'CANCELED')),
    comparator text NOT NULL,
    profile jsonb,
    failure text,
    created_at timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz,
    UNIQUE (problem_id, id),
    FOREIGN KEY (problem_id, revision_id) REFERENCES revision(problem_id, id),
    FOREIGN KEY (problem_id, source_version) REFERENCES problem_source
);
CREATE INDEX execution_history ON execution(problem_id, created_at DESC);
CREATE INDEX execution_queue ON execution(created_at) WHERE state = 'QUEUED';

CREATE TABLE execution_case (
    problem_id integer NOT NULL,
    execution_id uuid NOT NULL,
    test_id uuid NOT NULL,
    attempt_id uuid NOT NULL UNIQUE DEFAULT gen_random_uuid(),
    position integer NOT NULL CHECK (position >= 0),
    result jsonb,
    PRIMARY KEY (execution_id, position),
    UNIQUE (execution_id, test_id),
    FOREIGN KEY (problem_id, execution_id) REFERENCES execution(problem_id, id),
    FOREIGN KEY (problem_id, test_id) REFERENCES test_case(problem_id, id)
);

CREATE TABLE official_result (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    problem_id integer NOT NULL REFERENCES problem,
    revision_id uuid NOT NULL,
    verdict text NOT NULL CHECK (verdict IN ('AC', 'WA', 'PE', 'CE', 'RTE', 'TLE', 'MLE', 'RF', 'OTRO')),
    submitted_on date NOT NULL,
    reference text NOT NULL CHECK (length(reference) BETWEEN 1 AND 250),
    FOREIGN KEY (problem_id, revision_id) REFERENCES revision(problem_id, id)
);
CREATE INDEX official_history ON official_result(problem_id, submitted_on DESC);

CREATE TABLE tutoring (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    problem_id integer NOT NULL REFERENCES problem,
    revision_id uuid NOT NULL,
    source_version text,
    run_id uuid,
    action text NOT NULL,
    level integer NOT NULL CHECK (level BETWEEN 1 AND 5),
    instructions text NOT NULL CHECK (length(instructions) <= 1500),
    provider text NOT NULL,
    model text NOT NULL,
    prompt_version text NOT NULL,
    state text NOT NULL CHECK (state IN ('QUEUED', 'RUNNING', 'DONE', 'FAILED', 'CANCELED')),
    answer jsonb,
    failure text,
    created_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (problem_id, revision_id) REFERENCES revision(problem_id, id),
    FOREIGN KEY (problem_id, source_version) REFERENCES problem_source,
    FOREIGN KEY (problem_id, run_id) REFERENCES execution(problem_id, id)
);
CREATE INDEX tutoring_history ON tutoring(problem_id, created_at DESC);

CREATE TABLE practice_session (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    problem_id integer NOT NULL REFERENCES problem,
    revision_id uuid,
    goal text NOT NULL CHECK (length(goal) <= 250),
    minutes integer NOT NULL CHECK (minutes BETWEEN 5 AND 180),
    review boolean NOT NULL,
    reflection text CHECK (length(reflection) <= 4000),
    autonomous boolean,
    started_at timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz,
    FOREIGN KEY (problem_id, revision_id) REFERENCES revision(problem_id, id)
);
CREATE UNIQUE INDEX one_open_session ON practice_session((true)) WHERE finished_at IS NULL;

CREATE TABLE import_job (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    mode text NOT NULL CHECK (mode IN ('STARTER', 'CATALOG', 'PROBLEM', 'VOLUME')),
    target integer,
    state text NOT NULL CHECK (state IN ('QUEUED', 'RUNNING', 'DONE', 'PARTIAL', 'FAILED')),
    processed integer NOT NULL DEFAULT 0,
    errors jsonb NOT NULL DEFAULT '[]',
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX one_active_import ON import_job((true)) WHERE state IN ('QUEUED', 'RUNNING');

CREATE TABLE source_cache (
    uri text PRIMARY KEY,
    etag text,
    last_modified text,
    body bytea NOT NULL CHECK (octet_length(body) <= 1048576),
    fetched_at timestamptz NOT NULL DEFAULT now()
);
