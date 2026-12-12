package es.retolab;

import java.util.List;
import java.util.Random;

/**
 * Simulador puro y determinista de carga y retención simulada para comparar,
 * en modo sombra, la política vigente de intervalos configurables frente al
 * núcleo FSRS-7 (R-604). Sin BD, sin reloj de pared y sin efectos: el tiempo
 * son días enteros desde 0 y jamás toca {@code study.review_at} ni el plan.
 *
 * <p><b>Modelo de memoria sintético {@code memoria-sintetica-v1}</b>
 * (hipótesis versionada, sin calibrar; no es una afirmación sobre la memoria
 * real del estudiante):
 * <ul>
 *   <li>Cada ítem parte, tras la exposición inicial del día 0, con una
 *       estabilidad verdadera {@code 7 + 14·u} días (uniforme en [7, 21)),
 *       {@code u} del flujo propio del ítem: hipótesis de orden de magnitud
 *       —retención inicial ≈0.61 a 7 días y ≈0.22 a 21 días— sin calibrar.</li>
 *   <li>La retención verdadera a los {@code t} días es
 *       {@code exp(−t / estabilidadVerdadera)}.</li>
 *   <li>En cada repaso vencido se sortea el recuerdo con esa probabilidad:
 *       sin recuerdo → {@code AGAIN}; con recuerdo y retención &lt; 0.55 →
 *       {@code HARD}; en otro caso {@code EASY} con probabilidad 0.25 y
 *       {@code GOOD} en caso contrario.</li>
 *   <li>Tras el repaso, la estabilidad verdadera se multiplica por
 *       0.5 (con suelo 2) si {@code AGAIN}, 1.8 si {@code HARD}, 3.0 si
 *       {@code GOOD} y 4.5 si {@code EASY}, con techo 365 días.</li>
 * </ul>
 * Cada ítem usa su propio {@link Random} derivado de
 * {@code semilla + índiceDeÍtem}, así la comparación entre políticas no
 * depende del entrelazamiento global de sorteos. Misma semilla ⇒ misma serie.
 *
 * <p><b>Políticas.</b> {@code FIJOS}: la lista configurable del usuario
 * (p. ej. [2, 7, 21], con el último intervalo repetido), ignorando la
 * calificación —la semántica de {@code Learning.endSession} al programar—.
 * {@code FSRS7}: estado inicial {@code GOOD} y siguiente vencimiento
 * {@code max(1, round(intervalo a retención deseada))} días, actualizado con
 * la calificación sintética de cada repaso.
 */
final class ReviewSimulation {
    static final String VERSION = "revision-simulacion-v1";
    static final String MEMORY_MODEL = "memoria-sintetica-v1";

    // Parámetros de memoria-sintetica-v1 (hipótesis sin calibrar).
    private static final double INITIAL_STABILITY_BASE = 7.0;
    private static final double INITIAL_STABILITY_SPAN = 14.0;
    private static final double HARD_RETENTION_BELOW = 0.55;
    private static final double EASY_PROBABILITY = 0.25;
    private static final double FACTOR_AGAIN = 0.5;
    private static final double FACTOR_HARD = 1.8;
    private static final double FACTOR_GOOD = 3.0;
    private static final double FACTOR_EASY = 4.5;
    private static final double STABILITY_FLOOR = 2.0;
    private static final double STABILITY_CEILING = 365.0;

    enum Policy {
        FIXED_INTERVALS, FSRS7
    }

    record Profile(long seed, int items, int horizonDays,
                   List<Integer> fixedIntervals, double fsrsDesiredRetention) {
        Profile {
            if (items <= 0) throw new IllegalArgumentException("El perfil necesita al menos un ítem.");
            if (horizonDays <= 0) throw new IllegalArgumentException("El perfil necesita un horizonte positivo.");
            if (fixedIntervals == null || fixedIntervals.isEmpty()) {
                throw new IllegalArgumentException("El perfil necesita intervalos fijos.");
            }
            for (Integer interval : fixedIntervals) {
                if (interval == null || interval < 1 || interval > 365) {
                    throw new IllegalArgumentException("Cada intervalo fijo debe estar entre 1 y 365 días.");
                }
            }
            if (!Double.isFinite(fsrsDesiredRetention) || fsrsDesiredRetention <= 0.0
                    || fsrsDesiredRetention >= 1.0) {
                throw new IllegalArgumentException("La retención deseada FSRS debe estar en (0, 1).");
            }
            fixedIntervals = List.copyOf(fixedIntervals);
        }
    }

    record Result(Policy policy, int items, int horizonDays, int totalReviews,
                  double reviewsPerDay, double meanRetentionAtReview,
                  double meanRetentionAtHorizon, int againCount, double againRate) {}

    private ReviewSimulation() {
    }

    static List<Result> compare(Profile profile) {
        return List.of(simulate(profile, Policy.FIXED_INTERVALS), simulate(profile, Policy.FSRS7));
    }

    static Result simulate(Profile profile, Policy policy) {
        Fsrs7 fsrs = Fsrs7.defaults();
        int totalReviews = 0;
        int againCount = 0;
        double retentionAtReviewSum = 0.0;
        double retentionAtHorizonSum = 0.0;
        for (int item = 0; item < profile.items(); item++) {
            Random random = new Random(profile.seed() + item);
            double trueStability = INITIAL_STABILITY_BASE
                    + INITIAL_STABILITY_SPAN * random.nextDouble();
            Fsrs7.State state = fsrs.initState(Learning.ReviewRating.GOOD.fsrsRating);
            int day = 0;
            int fixedIndex = 0;
            while (true) {
                int interval;
                if (policy == Policy.FIXED_INTERVALS) {
                    interval = profile.fixedIntervals().get(
                            Math.min(fixedIndex, profile.fixedIntervals().size() - 1));
                    fixedIndex++;
                } else {
                    double next = fsrs.intervalAtRetention(state, profile.fsrsDesiredRetention());
                    interval = (int) Math.max(1L, Math.round(next));
                }
                int dueDay = day + interval;
                if (dueDay > profile.horizonDays()) break;
                int elapsed = dueDay - day;
                double retention = Math.exp(-(double) elapsed / trueStability);
                Learning.ReviewRating rating = syntheticRating(random, retention);
                totalReviews++;
                retentionAtReviewSum += retention;
                if (rating == Learning.ReviewRating.AGAIN) againCount++;
                trueStability = updatedStability(trueStability, rating);
                if (policy == Policy.FSRS7) {
                    state = fsrs.nextState(state, elapsed, rating.fsrsRating);
                }
                day = dueDay;
            }
            retentionAtHorizonSum += Math.exp(
                    -((double) (profile.horizonDays() - day)) / trueStability);
        }
        int reviews = totalReviews;
        return new Result(policy, profile.items(), profile.horizonDays(), reviews,
                (double) reviews / profile.horizonDays(),
                reviews == 0 ? 0.0 : retentionAtReviewSum / reviews,
                retentionAtHorizonSum / profile.items(),
                againCount,
                reviews == 0 ? 0.0 : (double) againCount / reviews);
    }

    private static Learning.ReviewRating syntheticRating(Random random, double retention) {
        if (random.nextDouble() >= retention) return Learning.ReviewRating.AGAIN;
        if (retention < HARD_RETENTION_BELOW) return Learning.ReviewRating.HARD;
        return random.nextDouble() < EASY_PROBABILITY
                ? Learning.ReviewRating.EASY : Learning.ReviewRating.GOOD;
    }

    private static double updatedStability(double stability, Learning.ReviewRating rating) {
        double updated = switch (rating) {
            case AGAIN -> Math.max(STABILITY_FLOOR, stability * FACTOR_AGAIN);
            case HARD -> stability * FACTOR_HARD;
            case GOOD -> stability * FACTOR_GOOD;
            case EASY -> stability * FACTOR_EASY;
        };
        return Math.min(updated, STABILITY_CEILING);
    }
}
