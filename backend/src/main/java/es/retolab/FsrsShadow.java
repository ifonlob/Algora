package es.retolab;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Prototipo FSRS-7 en modo sombra (R-605, política {@code fsrs-v1}).
 *
 * <p><b>Replay.</b> Por problema, el estado se reconstruye SOLO desde las
 * sesiones de repaso cerradas con valoración explícita ({@code review=true},
 * {@code finished_at} no nulo y {@code review_rating} no nulo en
 * {@code practice_session}), en orden determinista {@code finished_at ASC,
 * id ASC} —el desempate por UUID compara los 128 bits sin signo, como ordena
 * PostgreSQL (el {@code ORDER BY finished_at ASC, id ASC} de {@link #readState}),
 * no el orden con signo de {@code UUID.compareTo}—. Solo cuentan las
 * valoraciones estrictamente anteriores al corte declarado: una valoración es
 * disponible en la foto si y solo si {@code finishedAt < computedAt}; la
 * igualdad exacta queda excluida, con la misma semántica estricta que
 * {@code TemporalEvaluation} (una evidencia solo se revela cuando
 * {@code availableAt} es estrictamente anterior a {@code predictAt}). Las
 * sesiones cerradas sin valoración —y las futuras o en el corte— no cuentan
 * ni se convierten: el corte no borra filas, solo las deja fuera de la foto.
 * nunca se deriva un grado de tiempo, muestras ni resultados (R-604).
 * Mapeo de grados a FSRS: el de la propia librería, fijado en
 * {@link Learning.ReviewRating#fsrsRating} —AGAIN=1, HARD=2, GOOD=3,
 * EASY=4—. La primera valoración es {@code initState}; las siguientes son
 * {@code nextState} con los días transcurridos entre cierres valorados.
 *
 * <p><b>Días transcurridos (semántica fijada aquí).</b> Diferencia en días
 * calendario UTC entre las fechas de cierre de dos valoraciones consecutivas,
 * entero con mínimo 0: dos repasos valorados el mismo día UTC tienen 0 días
 * transcurridos (el segundo se aplica con retención a t=0 del modelo). Es la
 * granularidad de {@code study.review_at} (una {@code LocalDate}) y la que ya
 * usa {@code ReviewSimulation} (días enteros). La propuesta redondea el
 * intervalo continuo del núcleo igual que el simulador: {@code max(1,
 * round(intervalo))} días desde la fecha UTC del último cierre valorado.
 *
 * <p><b>Reloj controlado.</b> Toda fecha de cálculo entra por parámetro
 * ({@code computedAt} en cada método público y en {@link #replay}): esta
 * clase no contiene ningún {@code now()} de pared. El endpoint declara el
 * corte usando la fecha actual del servidor y la respuesta lo expone como
 * {@code computedAt}. La propuesta se ancla en el último cierre valorado,
 * nunca en {@code computedAt}.
 *
 * <p><b>Fallback honesto.</b> Sin ninguna valoración el estado es
 * {@code SIN_VALORACIONES} y no hay propuesta ni fecha inventada. Con
 * valoraciones, la propuesta es el último cierre valorado más el intervalo
 * FSRS-7 a la retención objetivo versionada (0.90 provisional, política
 * {@code fsrs-v1}); siempre se devuelve junto a {@code study.review_at}
 * vigente para comparar, sin escribir ninguno de los dos.
 *
 * <p><b>Guarda anti-NaN (desviación deliberada respecto al ascendente).</b>
 * El núcleo {@link Fsrs7} acota sus salidas, pero su curva de olvido solo
 * acota la estabilidad por abajo ({@code weight2} puede desbordar a
 * Infinity con una estabilidad finita enorme y producir NaN). Antes de
 * serializar o proponer, este servicio exige un estado usable —componentes
 * finitos, estabilidades en [0.0001, 36500] y dificultad en [1, 10], las
 * cotas internas del núcleo— y un intervalo finito en [0, 36500]; si no, el
 * problema queda {@code ESTADO_NO_FINITO} sin propuesta ni snapshot. Se
 * rechaza en vez de recortar en silencio: recortar fabricaría una propuesta
 * desde un estado inventado.
 *
 * <p><b>Persistencia y sombra.</b> {@code fsrs_shadow_snapshot} (V13) es una
 * proyección reconstruible por (problema, política): estado serializado,
 * conteo y última valoración, parámetros usados y {@code computedAt}. No
 * entra en la copia v3: {@code Backup} la descarta al borrar/restaurar y se
 * reconstruye replayando {@code practice_session}. Cada lectura recalcula
 * antes de responder (el snapshot nunca es la verdad) y con 0 valoraciones
 * no persiste filas fantasma. Este servicio no modifica
 * {@code study.review_at} ni la programación vigente.
 */
@Service
class FsrsShadow {
    static final String MODE = "shadow";
    static final String VERSION = "fsrs-v1";
    static final double DESIRED_RETENTION = 0.90;
    static final int MAX_PROBLEMS = 200;
    static final String STATUS_SIN_VALORACIONES = "SIN_VALORACIONES";
    static final String STATUS_CON_PROPUESTA = "CON_PROPUESTA";
    static final String STATUS_ESTADO_NO_FINITO = "ESTADO_NO_FINITO";
    // Cotas internas de Fsrs7 (S_MIN/S_MAX): la guarda del servicio las reutiliza.
    static final double STABILITY_MIN = 0.0001;
    static final double STABILITY_MAX = 36500.0;
    private static final double DIFFICULTY_MIN = 1.0;
    private static final double DIFFICULTY_MAX = 10.0;

    /**
     * Orden de PostgreSQL para {@code uuid}: comparación byte a byte sin signo
     * (equivale a comparar la representación textual hex). Difiere de
     * {@code UUID.compareTo}, que compara los bits con signo: p. ej.
     * {@code 8000…} es posterior a {@code 0000…} en PostgreSQL y anterior con
     * signo. Es el orden que ya aplica el {@code ORDER BY finished_at, id} de
     * {@link #readState} en la base de datos.
     */
    static final Comparator<UUID> PG_UUID_ORDER = (left, right) -> {
        int byMajor = Long.compareUnsigned(left.getMostSignificantBits(), right.getMostSignificantBits());
        return byMajor != 0 ? byMajor
                : Long.compareUnsigned(left.getLeastSignificantBits(), right.getLeastSignificantBits());
    };

    /** Parámetros versionados de la política: retención objetivo y los 34 W por defecto (efectivos tras el recorte del núcleo). */
    record PolicyParams(double desiredRetention, List<Double> parameters) {
        PolicyParams {
            if (!Double.isFinite(desiredRetention) || desiredRetention <= 0.0 || desiredRetention >= 1.0) {
                throw new IllegalArgumentException("La retención objetivo FSRS debe ser finita y estar en (0, 1).");
            }
            if (parameters == null || parameters.size() != Fsrs7.PARAM_LEN) {
                throw new IllegalArgumentException("La política FSRS exige exactamente " + Fsrs7.PARAM_LEN + " parámetros.");
            }
            for (Double parameter : parameters) {
                if (parameter == null || !Double.isFinite(parameter)) {
                    throw new IllegalArgumentException("Los parámetros FSRS deben ser finitos.");
                }
            }
            parameters = List.copyOf(parameters);
        }
    }

    static final PolicyParams POLICY = new PolicyParams(DESIRED_RETENTION,
            java.util.Arrays.stream(Fsrs7.defaults().parameters()).boxed().toList());

    /** Una valoración explícita ya leída de una sesión de repaso cerrada. */
    record RatedReview(UUID sessionId, OffsetDateTime finishedAt, Learning.ReviewRating rating) {}

    /**
     * Estado en sombra de un problema. Componentes del estado FSRS y propuesta
     * nulos en {@code SIN_VALORACIONES} y en {@code ESTADO_NO_FINITO};
     * {@code reviewAt} es siempre la fecha vigente de {@code study} (o nula si
     * no hay fila) y {@code deltaDays} es propuesta menos vigente cuando ambas
     * existen.
     */
    record ProblemShadow(int problemId, String status, int ratingCount,
                         Double stability, Double difficulty, Double stabilityFast,
                         LocalDate proposedReviewAt, Long proposedIntervalDays,
                         LocalDate reviewAt, Long deltaDays,
                         OffsetDateTime lastRatedAt, UUID lastRatedSessionId, String lastRating,
                         OffsetDateTime computedAt) {}

    record ShadowReport(String mode, boolean calibrated, String policyVersion, PolicyParams params,
                        List<ProblemShadow> problems, int totalProblems, boolean truncated,
                        OffsetDateTime computedAt) {
        ShadowReport {
            problems = List.copyOf(problems);
        }
    }

    private record StoredRow(UUID sessionId, OffsetDateTime finishedAt, String rating) {}

    private final Db db;

    FsrsShadow(Db db) {
        this.db = db;
    }

    /**
     * Replay puro y determinista: ordena por instante de cierre y desempata
     * por id de sesión con el orden sin signo de PostgreSQL ({@link #PG_UUID_ORDER}),
     * aplica {@code initState}/{@code nextState} con la guarda anti-NaN y deriva
     * la propuesta. Sin BD y sin reloj: {@code computedAt} es el corte declarado
     * por el llamante y es <b>estricto</b> —una valoración solo entra en la foto
     * si {@code finishedAt} es estrictamente anterior a {@code computedAt}; una
     * valoración exactamente en {@code computedAt} (o posterior) se excluye de
     * estado, propuesta y conteos, sin borrar la sesión original—.
     */
    static ProblemShadow replay(int problemId, List<RatedReview> rated, LocalDate reviewAt,
                                OffsetDateTime computedAt) {
        if (computedAt == null) {
            throw new IllegalArgumentException("El cálculo FSRS en sombra exige un computedAt explícito.");
        }
        var sorted = new ArrayList<RatedReview>();
        if (rated != null) {
            for (RatedReview review : rated) {
                // Corte estricto: disponible solo si finishedAt < computedAt.
                if (review != null && review.sessionId() != null && review.finishedAt() != null
                        && review.rating() != null
                        && review.finishedAt().toInstant().isBefore(computedAt.toInstant())) {
                    sorted.add(review);
                }
            }
        }
        sorted.sort(Comparator.comparing((RatedReview review) -> review.finishedAt().toInstant())
                .thenComparing(RatedReview::sessionId, PG_UUID_ORDER));
        if (sorted.isEmpty()) {
            return new ProblemShadow(problemId, STATUS_SIN_VALORACIONES, 0, null, null, null,
                    null, null, reviewAt, null, null, null, null, computedAt);
        }
        RatedReview last = sorted.getLast();
        try {
            Fsrs7 fsrs = Fsrs7.defaults();
            Fsrs7.State state = fsrs.initState(sorted.getFirst().rating().fsrsRating);
            if (!isUsableState(state)) {
                return nonFinite(problemId, sorted, reviewAt, computedAt);
            }
            for (int i = 1; i < sorted.size(); i++) {
                long elapsed = elapsedDays(sorted.get(i - 1).finishedAt(), sorted.get(i).finishedAt());
                state = fsrs.nextState(state, (double) elapsed, sorted.get(i).rating().fsrsRating);
                if (!isUsableState(state)) {
                    return nonFinite(problemId, sorted, reviewAt, computedAt);
                }
            }
            double interval = fsrs.intervalAtRetention(state, DESIRED_RETENTION);
            if (!Double.isFinite(interval) || interval < 0.0 || interval > STABILITY_MAX) {
                return nonFinite(problemId, sorted, reviewAt, computedAt);
            }
            long intervalDays = Math.max(1L, Math.round(interval));
            LocalDate lastRatedDate = utcDate(last.finishedAt());
            LocalDate proposed = lastRatedDate.plusDays(intervalDays);
            Long delta = reviewAt == null ? null : ChronoUnit.DAYS.between(reviewAt, proposed);
            return new ProblemShadow(problemId, STATUS_CON_PROPUESTA, sorted.size(),
                    state.stability(), state.difficulty(), state.stabilityFast(),
                    proposed, intervalDays, reviewAt, delta,
                    last.finishedAt(), last.sessionId(), last.rating().name(), computedAt);
        } catch (IllegalArgumentException rejected) {
            return nonFinite(problemId, sorted, reviewAt, computedAt);
        }
    }

    /**
     * Guarda anti-NaN del servicio: solo un estado con componentes finitos y
     * dentro de las cotas del núcleo puede serializarse o producir propuesta.
     */
    static boolean isUsableState(Fsrs7.State state) {
        return state != null
                && Double.isFinite(state.stability())
                && Double.isFinite(state.difficulty())
                && Double.isFinite(state.stabilityFast())
                && state.stability() >= STABILITY_MIN && state.stability() <= STABILITY_MAX
                && state.stabilityFast() >= STABILITY_MIN && state.stabilityFast() <= STABILITY_MAX
                && state.difficulty() >= DIFFICULTY_MIN && state.difficulty() <= DIFFICULTY_MAX;
    }

    /** Días calendario UTC entre dos cierres, con mínimo 0 (mismo día = 0). */
    static long elapsedDays(OffsetDateTime previous, OffsetDateTime current) {
        return Math.max(0L, ChronoUnit.DAYS.between(utcDate(previous), utcDate(current)));
    }

    private static LocalDate utcDate(OffsetDateTime at) {
        return at.withOffsetSameInstant(ZoneOffset.UTC).toLocalDate();
    }

    private static ProblemShadow nonFinite(int problemId, List<RatedReview> sorted, LocalDate reviewAt,
                                           OffsetDateTime computedAt) {
        RatedReview last = sorted.getLast();
        return new ProblemShadow(problemId, STATUS_ESTADO_NO_FINITO, sorted.size(), null, null, null,
                null, null, reviewAt, null, last.finishedAt(), last.sessionId(), last.rating().name(), computedAt);
    }

    /**
     * Recalcula el problema desde las sesiones valoradas y reproyecta el
     * snapshot derivado explícitamente (no desde GET), bajo el bloqueo de
     * generación. Con propuesta usable persiste
     * el upsert por (problema, política) con el {@code computedAt} declarado;
     * sin valoraciones (o con estado no finito) borra un snapshot previo y no
     * persiste nada. Problema ausente del catálogo: 404, como el resto de la API.
     */
    ProblemShadow recompute(int problemId, OffsetDateTime computedAt) {
        return db.write(null, () -> {
            ProblemShadow replayed = readState(problemId, computedAt);
            if (STATUS_CON_PROPUESTA.equals(replayed.status())) {
                db.sql.update("""
                        INSERT INTO fsrs_shadow_snapshot(problem_id,policy_version,stability,difficulty,
                            stability_fast,rating_count,last_rated_at,last_session_id,last_rating,
                            desired_retention,params,computed_at)
                        VALUES (?,?,?,?,?,?,?,?,?,?,?::jsonb,?)
                        ON CONFLICT(problem_id,policy_version) DO UPDATE SET
                            stability=excluded.stability,difficulty=excluded.difficulty,
                            stability_fast=excluded.stability_fast,rating_count=excluded.rating_count,
                            last_rated_at=excluded.last_rated_at,last_session_id=excluded.last_session_id,
                            last_rating=excluded.last_rating,desired_retention=excluded.desired_retention,
                            params=excluded.params,computed_at=excluded.computed_at
                        """, problemId, VERSION, replayed.stability(), replayed.difficulty(),
                        replayed.stabilityFast(), replayed.ratingCount(), replayed.lastRatedAt(),
                        replayed.lastRatedSessionId(), replayed.lastRating(), DESIRED_RETENTION,
                        db.encode(POLICY), computedAt);
            } else {
                db.sql.update("DELETE FROM fsrs_shadow_snapshot WHERE problem_id=? AND policy_version=?",
                        problemId, VERSION);
            }
            return replayed;
        });
    }

    /** Replay sin persistencia para los consumidores que ya tienen una foto del espacio. */
    ProblemShadow readState(int problemId, OffsetDateTime computedAt) {
        if (computedAt == null) {
            throw new IllegalArgumentException("El cálculo FSRS en sombra exige un computedAt explícito.");
        }
        Boolean exists = db.sql.queryForObject("SELECT EXISTS(SELECT 1 FROM problem WHERE id=?)",
                Boolean.class, problemId);
        if (!Boolean.TRUE.equals(exists)) {
            throw Api.missing("El reto no está en el catálogo. Puedes importarlo por su enlace oficial.");
        }
        var stored = db.sql.query("""
                SELECT id,finished_at,review_rating FROM practice_session
                WHERE problem_id=? AND review AND finished_at IS NOT NULL AND review_rating IS NOT NULL
                ORDER BY finished_at ASC, id ASC
                """, (row, n) -> new StoredRow(row.getObject("id", UUID.class),
                row.getObject("finished_at", OffsetDateTime.class), row.getString("review_rating")),
                problemId);
        var rated = new ArrayList<RatedReview>(stored.size());
        for (StoredRow row : stored) {
            Learning.ReviewRating rating;
            try {
                rating = Learning.ReviewRating.parse(row.rating());
            } catch (IllegalArgumentException unknown) {
                // Defensa ante una copia artesanal: el CHECK de V12 solo admite
                // los cuatro grados; uno desconocido no se convierte en dato.
                continue;
            }
            if (rating != null) {
                rated.add(new RatedReview(row.sessionId(), row.finishedAt(), rating));
            }
        }
        LocalDate reviewAt = db.one("SELECT review_at FROM study WHERE problem_id=?",
                (row, n) -> row.getObject("review_at", LocalDate.class), problemId);
        return replay(problemId, rated, reviewAt, computedAt);
    }

    /**
     * Lectura en sombra. Con problema: su estado recalculado (404 si no existe
     * en el catálogo; {@code SIN_VALORACIONES} si existe pero nadie lo valoró).
     * Sin problema: todos los problemas con valoraciones disponibles en el
     * corte estricto, en orden de id y acotados a {@link #MAX_PROBLEMS} con
     * {@code totalProblems}/{@code truncated} (conteo y límite tras el corte).
     * Se recalcula sobre una foto de solo lectura sin consultar la caché.
     */
    ShadowReport shadow(Integer problemId, OffsetDateTime computedAt) {
        if (computedAt == null) {
            throw new IllegalArgumentException("El cálculo FSRS en sombra exige un computedAt explícito.");
        }
        return db.readSnapshot(() -> report(problemId, computedAt));
    }

    private ShadowReport report(Integer problemId, OffsetDateTime computedAt) {
        if (problemId != null) {
            ProblemShadow single = readState(problemId, computedAt);
            return new ShadowReport(MODE, false, VERSION, POLICY, List.of(single), 1, false, computedAt);
        }
        // I2+K2: el universo se acota por el corte estricto ANTES de contar y
        // limitar, y todas las valoraciones disponibles se leen en una sola
        // consulta (agrupadas en memoria; replay() reaplica corte y orden
        // PG_UUID_ORDER). Un reto valorado solo tras el corte no consume plaza.
        Map<Integer, List<RatedReview>> ratedByProblem = new TreeMap<>();
        db.sql.query("""
                SELECT problem_id,id,finished_at,review_rating FROM practice_session
                WHERE review AND finished_at IS NOT NULL AND review_rating IS NOT NULL
                    AND finished_at<?
                ORDER BY finished_at ASC, id ASC
                """, (row, n) -> {
            int id = row.getInt("problem_id");
            Learning.ReviewRating rating;
            try {
                rating = Learning.ReviewRating.parse(row.getString("review_rating"));
            } catch (IllegalArgumentException unknown) {
                // Misma defensa que readState ante una copia artesanal: un rating
                // desconocido no crea problema en el universo ni consume plaza.
                rating = null;
            }
            if (rating != null) {
                ratedByProblem.computeIfAbsent(id, ignored -> new ArrayList<>())
                        .add(new RatedReview(row.getObject("id", UUID.class),
                                row.getObject("finished_at", OffsetDateTime.class), rating));
            }
            return null;
        }, computedAt);
        Map<Integer, LocalDate> reviewAtByProblem = new HashMap<>();
        db.sql.query("SELECT problem_id,review_at FROM study",
                (row, n) -> {
                    reviewAtByProblem.put(row.getInt("problem_id"),
                            row.getObject("review_at", LocalDate.class));
                    return null;
                });
        int total = ratedByProblem.size();
        var problems = new ArrayList<ProblemShadow>(Math.min(MAX_PROBLEMS, total));
        for (var entry : ratedByProblem.entrySet()) {
            if (problems.size() >= MAX_PROBLEMS) break;
            int id = entry.getKey();
            problems.add(replay(id, entry.getValue(), reviewAtByProblem.get(id), computedAt));
        }
        return new ShadowReport(MODE, false, VERSION, POLICY, problems, total, total > problems.size(), computedAt);
    }
}
