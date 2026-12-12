-- R-605: prototipo FSRS-7 en modo sombra por (problema, política).
-- fsrs_shadow_snapshot es una proyección reconstruible replayando las
-- sesiones de repaso cerradas con valoración explícita (review_rating);
-- no entra en la copia v3 (como un índice) y se descarta al borrar/restaurar.
-- Sin filas con rating_count = 0: sin valoraciones no hay snapshot fantasma.
-- Los rangos acotan las estabilidades a las cotas que el núcleo Fsrs7 usa
-- internamente (S_MIN/S_MAX) y la dificultad a [1, 10]; `computed_at` lo
-- fija el llamante (reloj controlado), sin default de pared.
CREATE TABLE fsrs_shadow_snapshot (
    problem_id integer NOT NULL REFERENCES problem(id) ON DELETE CASCADE,
    policy_version text NOT NULL CHECK (length(policy_version) BETWEEN 1 AND 100),
    stability double precision NOT NULL
        CHECK (stability >= 0.0001 AND stability <= 36500
            AND stability > '-Infinity'::double precision
            AND stability < 'Infinity'::double precision),
    difficulty double precision NOT NULL
        CHECK (difficulty >= 1 AND difficulty <= 10
            AND difficulty > '-Infinity'::double precision
            AND difficulty < 'Infinity'::double precision),
    stability_fast double precision NOT NULL
        CHECK (stability_fast >= 0.0001 AND stability_fast <= 36500
            AND stability_fast > '-Infinity'::double precision
            AND stability_fast < 'Infinity'::double precision),
    rating_count integer NOT NULL CHECK (rating_count > 0),
    last_rated_at timestamptz NOT NULL,
    last_session_id uuid NOT NULL,
    last_rating text NOT NULL CHECK (last_rating IN ('AGAIN', 'HARD', 'GOOD', 'EASY')),
    desired_retention double precision NOT NULL
        CHECK (desired_retention > 0 AND desired_retention < 1),
    params jsonb NOT NULL CHECK (jsonb_typeof(params) = 'object'),
    computed_at timestamptz NOT NULL,
    PRIMARY KEY (problem_id, policy_version)
);
