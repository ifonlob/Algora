CREATE TABLE adaptive_decision (
    id uuid PRIMARY KEY,
    decided_at timestamptz NOT NULL,
    origin text NOT NULL DEFAULT 'REAL' CHECK (origin = 'REAL'),
    model_versions jsonb NOT NULL CHECK (jsonb_typeof(model_versions) = 'object'),
    report jsonb NOT NULL CHECK (jsonb_typeof(report) = 'object'
        AND report->>'mode' IS NOT DISTINCT FROM 'shadow'
        AND report->'calibrated' IS NOT DISTINCT FROM 'false'::jsonb
        AND jsonb_typeof(report->'families') IS NOT DISTINCT FROM 'array')
);

CREATE TABLE adaptive_choice (
    decision_id uuid PRIMARY KEY REFERENCES adaptive_decision(id),
    session_id uuid NOT NULL UNIQUE REFERENCES practice_session(id),
    chosen_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    family text NOT NULL CHECK (family IN ('REVIEW','REINFORCE','NEXT')),
    source text NOT NULL CHECK (source IN ('BASELINE','HYBRID'))
);

-- Valida también inserciones de restauración, que no pasan por el servicio HTTP.
CREATE FUNCTION validate_adaptive_choice() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM adaptive_decision d JOIN practice_session s ON s.id=NEW.session_id
        CROSS JOIN LATERAL jsonb_array_elements(d.report->'families') f
        WHERE d.id=NEW.decision_id AND s.started_at>d.decided_at AND NEW.chosen_at>=s.started_at
          AND (s.finished_at IS NULL OR s.finished_at>=NEW.chosen_at) AND f->>'family'=NEW.family
          AND s.review=(NEW.family='REVIEW') AND (
              (NEW.source='BASELINE' AND f->'v2Suggestion'->'problemId'=to_jsonb(s.problem_id)) OR
              (NEW.source='HYBRID' AND (f->'hybrid') @> jsonb_build_array(jsonb_build_object('problemId',s.problem_id)))
          )
    ) THEN
        RAISE EXCEPTION 'La sesión no corresponde a la decisión adaptativa' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER adaptive_choice_validate BEFORE INSERT ON adaptive_choice
    FOR EACH ROW EXECUTE FUNCTION validate_adaptive_choice();

CREATE FUNCTION reject_adaptive_update() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Las decisiones y elecciones adaptativas son inmutables' USING ERRCODE = '23514';
END;
$$;
CREATE TRIGGER adaptive_decision_immutable BEFORE UPDATE ON adaptive_decision
    FOR EACH ROW EXECUTE FUNCTION reject_adaptive_update();
CREATE TRIGGER adaptive_choice_immutable BEFORE UPDATE ON adaptive_choice
    FOR EACH ROW EXECUTE FUNCTION reject_adaptive_update();
