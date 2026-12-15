-- NULL también representa sesiones y copias anteriores a V18.
ALTER TABLE practice_session
    ADD COLUMN paused_at timestamptz,
    ADD COLUMN paused_periods tstzmultirange,
    ADD CONSTRAINT valid_pause CHECK (paused_at IS NULL OR
        (finished_at IS NULL AND isfinite(paused_at) AND paused_at >= started_at)),
    ADD CONSTRAINT valid_paused_periods CHECK (paused_periods IS NULL OR
        (NOT isempty(paused_periods) AND isfinite(lower(paused_periods))
         AND isfinite(upper(paused_periods)) AND NOT lower_inf(paused_periods)
         AND NOT upper_inf(paused_periods) AND lower(paused_periods) >= started_at
         AND upper(paused_periods) <= coalesce(paused_at, finished_at, 'infinity')));

DROP INDEX one_open_session;
CREATE UNIQUE INDEX one_active_session ON practice_session ((true))
    WHERE finished_at IS NULL AND paused_at IS NULL;
CREATE UNIQUE INDEX one_unfinished_session_per_mode ON practice_session (problem_id, review)
    WHERE finished_at IS NULL;
