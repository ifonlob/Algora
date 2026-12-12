package es.retolab;

import java.util.Arrays;

/**
 * Núcleo puro FSRS-7 (R-604, prototipo en modo sombra; el prototipo completo
 * con paridad binaria es R-605). Transcripción en {@code double} de las
 * funciones escalares de {@code fsrs-rs} v7.0.0
 * ({@code src/model_v7.rs}, {@code src/inference_v7.rs},
 * {@code src/parameter_clipper_v7.rs}), etiqueta fijada
 * [v7.0.0](https://github.com/open-spaced-repetition/fsrs-rs/releases/tag/v7.0.0),
 * [BSD-3-Clause](https://github.com/open-spaced-repetition/fsrs-rs/blob/v7.0.0/LICENSE).
 * Sin BD, sin reloj y sin aleatoriedad: una función determinista del estado,
 * el intervalo en días y la calificación explícita (1=Again…4=Easy).
 *
 * <p>Desviaciones deliberadas respecto al original Rust, acotadas y
 * documentadas: (1) aritmética {@code double} en lugar de {@code f32} — los
 * vectores de referencia se comparan con tolerancia y la paridad binaria
 * {@code f32} queda para R-605—; (2) la calificación fuera de 1..4 se
 * rechaza en la frontera pública en lugar de recortarse (los recortes
 * internos de {@code rating} en las fórmulas ascendentes se conservan);
 * (3) no se incluyen entrenamiento de parámetros, conversión SM-2 ni
 * planificación de columna: solo recuperación, actualización e intervalo.
 */
final class Fsrs7 {
    static final int PARAM_LEN = 34;
    private static final double S_MIN = 0.0001;
    private static final double S_MAX = 36500.0;
    private static final double D_MIN = 1.0;
    private static final double D_MAX = 10.0;
    private static final double DR_MIN = 0.0001;
    private static final double DR_MAX = 0.9999;
    private static final double INIT_S_MAX = 100.0;
    private static final int INTERVAL_NEWTON_ITERS = 7;
    private static final int BISECTION_ITERS = 50;
    private static final double MIN_T = 1.0 / 86400.0;

    /** Parámetros por defecto ascendentes (34, `inference_v7.rs`). */
    static final double[] DEFAULT_PARAMETERS = {
            0.1104, 2.2395, 3.9221, 11.7841, 6.1686, 0.6457, 3.6807, 1.9795, 0.0, 1.3826, 0.7024, 0.5999,
            0.8146, 0.6398, 1.0, 1.3207, 0.6707, 3.8668, 0.4416, 0.0934, 1.8631, 0.6162, 1.0869, 0.1567,
            0.0801, 0.2421, 0.9464, 0.1433, 0.7145, 0.0, 0.5667, 0.3734, 0.5333, 0.3048,
    };

    private static final Fsrs7 DEFAULTS = new Fsrs7(DEFAULT_PARAMETERS);

    static Fsrs7 defaults() {
        return DEFAULTS;
    }

    /** Estado de memoria: estabilidad lenta, dificultad y estabilidad rápida. */
    record State(double stability, double difficulty, double stabilityFast) {}

    private final double[] w;

    Fsrs7(double[] parameters) {
        if (parameters == null || parameters.length != PARAM_LEN) {
            throw new IllegalArgumentException(
                    "FSRS-7 exige exactamente " + PARAM_LEN + " parámetros.");
        }
        for (double value : parameters) {
            if (!Double.isFinite(value)) {
                throw new IllegalArgumentException("Los parámetros FSRS-7 deben ser finitos.");
            }
        }
        this.w = clip(parameters.clone());
    }

    double[] parameters() {
        return w.clone();
    }

    /** Estado tras la primera exposición con la calificación dada (1..4). */
    State initState(int rating) {
        checkRating(rating);
        double stability = clamp(w[rating - 1], S_MIN, S_MAX);
        return new State(stability, clamp(initDifficulty(rating), D_MIN, D_MAX),
                clamp(stability * 0.8, S_MIN, S_MAX));
    }

    /** Recuperabilidad (retención) a los {@code elapsedDays} de la exposición. */
    double retrievability(State state, double elapsedDays) {
        checkState(state);
        checkFinite("elapsedDays", elapsedDays);
        return forgettingCurve(state, Math.max(elapsedDays, 0.0));
    }

    /** Intervalo en días hasta la retención deseada; 0 si la deseada ≥ 0.9999. */
    double intervalAtRetention(State state, double desiredRetention) {
        checkState(state);
        checkFinite("desiredRetention", desiredRetention);
        double desired = clamp(desiredRetention, DR_MIN, DR_MAX);
        if (desired >= DR_MAX) return 0.0;
        State clamped = new State(clamp(state.stability(), S_MIN, S_MAX),
                clamp(state.difficulty(), D_MIN, D_MAX),
                clamp(state.stabilityFast(), S_MIN, S_MAX));
        double minLogT = Math.log(MIN_T);
        double maxLogT = Math.log(S_MAX);
        double logT = Math.log(Math.max(Math.max(clamped.stability(), clamped.stabilityFast()), MIN_T));
        for (int i = 0; i < INTERVAL_NEWTON_ITERS; i++) {
            logT = clamp(logT, minLogT, maxLogT);
            double t = clamp(Math.exp(logT), MIN_T, S_MAX);
            double[] curve = forgettingCurveAndDerivative(clamped, t);
            double dfDu = Math.min(curve[1] * t, -1e-12);
            double step = clamp((curve[0] - desired) / dfDu, -4.0, 4.0);
            logT -= step;
            if (!Double.isFinite(logT)) return intervalByBisection(clamped, desired);
        }
        double interval = clamp(Math.exp(logT), 0.0, S_MAX);
        double retention = forgettingCurve(clamped, interval);
        if (Double.isFinite(retention) && Math.abs(retention - desired) <= 1e-3) return interval;
        return intervalByBisection(clamped, desired);
    }

    /** Siguiente estado tras un repaso a los {@code deltaDays} con este grado. */
    State nextState(State state, double deltaDays, int rating) {
        checkState(state);
        checkRating(rating);
        checkFinite("deltaDays", deltaDays);
        double deltaT = Math.max(deltaDays, 0.0);
        State last = new State(clamp(state.stability(), S_MIN, S_MAX),
                clamp(state.difficulty(), D_MIN, D_MAX),
                clamp(state.stabilityFast(), S_MIN, S_MAX));
        double retrievability = forgettingCurve(last, deltaT);
        double newSlow = stabilityForSet(last.stability(), last.difficulty(), retrievability, rating, 7);
        double fastRecall = fastComponentRecall(last.stabilityFast(), deltaT);
        double newFast = stabilityForSet(last.stabilityFast(), last.difficulty(), fastRecall, rating, 15);
        if (rating == 1) newFast = Math.min(newFast, newSlow * 0.8);
        double newDifficulty = nextDifficulty(last.difficulty(), rating, retrievability);
        return new State(newSlow, newDifficulty, clamp(newFast, S_MIN, S_MAX));
    }

    // --- Transcripción de model_v7.rs ---

    private double initDifficulty(int rating) {
        return w[4] - Math.exp(w[5] * (rating - 1)) + 1.0;
    }

    private double nextDifficulty(double difficulty, int rating, double retention) {
        int clampedRating = (int) clamp(rating, 1, 4);
        double deltaD = -w[6] * (clampedRating - 3.0);
        if (clampedRating == 1) deltaD *= retention + 0.1;
        double newD = difficulty + (10.0 - difficulty) * deltaD / 9.0;
        return clamp(initDifficulty(4) * 0.01 + newD * 0.99, D_MIN, D_MAX);
    }

    private double stabilityForSet(double lastS, double lastD, double retrievability, int rating, int start) {
        int clampedRating = (int) clamp(rating, 1, 4);
        double hardPenalty = clampedRating == 2 ? w[start + 6] : 1.0;
        double easyBonus = clampedRating == 4 ? w[start + 7] : 1.0;
        double newSFail = w[start + 3] * (Math.pow(lastS + 1.0, w[start + 4]) - 1.0)
                * Math.exp((1.0 - retrievability) * w[start + 5]);
        double pls = Math.min(lastS, newSFail);
        double sinc = Math.exp(w[start] - 1.5) * (11.0 - lastD) * Math.pow(lastS, -w[start + 1])
                * (Math.exp((1.0 - retrievability) * w[start + 2]) - 1.0)
                * hardPenalty * easyBonus + 1.0;
        double newSSuccess = Math.max(pls, lastS * sinc);
        return clamp(clampedRating > 1 ? newSSuccess : pls, S_MIN, S_MAX);
    }

    private double fastComponentRecall(double stabilityFast, double t) {
        double fast = clamp(Math.max(stabilityFast, 0.0), S_MIN, S_MAX);
        double[] decay = fastDecay(fast);
        double factor1 = fastFactor(decay[0]);
        return Math.pow(1.0 + factor1 * (Math.max(t, 0.0) / fast), decay[0]);
    }

    private double[] fastDecay(double stabilityFast) {
        double mag = clamp(w[23] * Math.pow(stabilityFast, w[33] - 0.3), 0.01, 0.95);
        return new double[] {-mag};
    }

    private double fastFactor(double decay1) {
        return Math.exp(Math.min(Math.log(w[25]) / decay1, 60.0)) - 1.0;
    }

    private double forgettingCurve(State state, double t) {
        double elapsed = Math.max(t, 0.0);
        double s = Math.max(state.stability(), S_MIN);
        double sFast = Math.max(state.stabilityFast(), S_MIN);
        double d = clamp(state.difficulty(), D_MIN, D_MAX);
        double decay1 = fastDecay(sFast)[0];
        double factor1 = fastFactor(decay1);
        double r1 = Math.pow(1.0 + factor1 * (elapsed / sFast), decay1);
        double decay2 = -clamp(w[24], 0.01, 0.95);
        double factor2 = Math.pow(w[26], 1.0 / decay2) - 1.0;
        double dTimescale = Math.exp((d - 5.0) * (w[32] - 0.3));
        double r2 = Math.pow(1.0 + factor2 * dTimescale * (elapsed / s), decay2);
        double weight1 = w[27] * Math.pow(sFast, -w[29]);
        double weight2 = w[28] * Math.pow(s, w[30]) * Math.exp((d - 5.0) * (w[31] - 0.5));
        double retention = (weight1 * r1 + weight2 * r2) / (weight1 + weight2);
        return retention * (1.0 - 2e-5) + 1e-5;
    }

    private double[] forgettingCurveAndDerivative(State state, double t) {
        double elapsed = Math.max(t, 0.0);
        double s = Math.max(state.stability(), S_MIN);
        double sFast = Math.max(state.stabilityFast(), S_MIN);
        double d = clamp(state.difficulty(), D_MIN, D_MAX);
        double decay1 = fastDecay(sFast)[0];
        double factor1 = fastFactor(decay1);
        double b1 = 1.0 + factor1 * (elapsed / sFast);
        double r1 = Math.pow(b1, decay1);
        double dr1 = decay1 * Math.pow(b1, decay1 - 1.0) * factor1 / sFast;
        double decay2 = -clamp(w[24], 0.01, 0.95);
        double factor2 = Math.pow(w[26], 1.0 / decay2) - 1.0;
        double dTimescale = Math.exp((d - 5.0) * (w[32] - 0.3));
        double b2 = 1.0 + factor2 * dTimescale * (elapsed / s);
        double r2 = Math.pow(b2, decay2);
        double dr2 = decay2 * Math.pow(b2, decay2 - 1.0) * factor2 * dTimescale / s;
        double weight1 = w[27] * Math.pow(sFast, -w[29]);
        double weight2 = w[28] * Math.pow(s, w[30]) * Math.exp((d - 5.0) * (w[31] - 0.5));
        double weightSum = Math.max(weight1 + weight2, 1e-9);
        double retention = (weight1 * r1 + weight2 * r2) / weightSum;
        double derivative = (weight1 * dr1 + weight2 * dr2) / weightSum;
        return new double[] {retention * (1.0 - 2e-5) + 1e-5, derivative * (1.0 - 2e-5)};
    }

    private double intervalByBisection(State state, double desiredRetention) {
        double desired = clamp(desiredRetention, DR_MIN, DR_MAX);
        if (desired >= DR_MAX) return 0.0;
        double low = 0.0;
        double high = Math.max(Math.max(state.stability(), state.stabilityFast()), 1.0);
        while (forgettingCurve(state, high) > desired && high < S_MAX) {
            high = Math.min(high * 2.0, S_MAX);
        }
        for (int i = 0; i < BISECTION_ITERS; i++) {
            double mid = (low + high) * 0.5;
            if (forgettingCurve(state, mid) > desired) low = mid;
            else high = mid;
        }
        return clamp((low + high) * 0.5, 0.0, S_MAX);
    }

    // --- Recorte de parámetros de parameter_clipper_v7.rs ---

    private static double[] clip(double[] params) {
        double[] p = params.clone();
        p[0] = clampSafe(p[0], S_MIN, INIT_S_MAX / 2.0);
        p[1] = clampSafe(p[1], p[0], INIT_S_MAX);
        p[2] = clampSafe(p[2], p[1], INIT_S_MAX);
        p[3] = clampSafe(p[3], p[2], INIT_S_MAX);
        p[4] = clampSafe(p[4], 1.0, 10.0);
        p[5] = clampSafe(p[5], 0.001, 4.0);
        p[6] = clampSafe(p[6], 0.1, 4.0);
        p[7] = clampSafe(p[7], 0.0, 4.0);
        p[8] = clampSafe(p[8], 0.0, 1.2);
        p[9] = clampSafe(p[9], 0.3, 3.0);
        p[10] = clampSafe(p[10], 0.01, 1.5);
        p[11] = clampSafe(p[11], 0.1, 1.0);
        p[12] = clampSafe(p[12], 0.0, 3.5);
        p[13] = clampSafe(p[13], 0.0, 1.0);
        p[14] = clampSafe(p[14], 1.0, 7.0);
        p[15] = clampSafe(p[15], 0.0, 4.0);
        p[16] = clampSafe(p[16], 0.0, 2.0);
        p[17] = clampSafe(p[17], 0.5, 6.0);
        p[18] = clampSafe(p[18], 0.001, 1.5);
        p[19] = clampSafe(p[19], 0.001, 1.0);
        p[20] = clampSafe(p[20], 0.0, 5.0);
        p[21] = clampSafe(p[21], 0.0, 1.0);
        p[22] = clampSafe(p[22], 1.0, 7.0);
        p[23] = clampSafe(p[23], 0.01, 0.25);
        p[24] = clampSafe(p[24], 0.01, 0.95);
        p[25] = clampSafe(p[25], 0.2, 0.85);
        p[26] = clampSafe(p[26], Math.max(p[25], 0.5), 0.99);
        p[27] = clampSafe(p[27], 0.01, 1.0);
        p[28] = clampSafe(p[28], 0.1, 1.0);
        p[29] = clampSafe(p[29], 0.0, 0.9);
        p[30] = clampSafe(p[30], 0.1, 1.1);
        p[31] = clampSafe(p[31], 0.0, 1.0);
        p[32] = clampSafe(p[32], 0.0, 0.6);
        p[33] = clampSafe(p[33], 0.0, 0.6);
        return p;
    }

    private static double clampSafe(double value, double low, double high) {
        double lo = Double.isFinite(low) ? low : 0.0;
        double hi = Double.isFinite(high) ? high : lo;
        if (lo > hi) {
            double swap = lo;
            lo = hi;
            hi = swap;
        }
        double v = Double.isFinite(value) ? value : lo;
        return clamp(v, lo, hi);
    }

    private static double clamp(double value, double low, double high) {
        return Math.max(low, Math.min(value, high));
    }

    private static void checkRating(int rating) {
        if (rating < 1 || rating > 4) {
            throw new IllegalArgumentException("La calificación FSRS-7 debe estar entre 1 y 4.");
        }
    }

    private static void checkState(State state) {
        if (state == null || !Double.isFinite(state.stability())
                || !Double.isFinite(state.difficulty()) || !Double.isFinite(state.stabilityFast())) {
            throw new IllegalArgumentException("El estado FSRS-7 debe tener componentes finitos.");
        }
    }

    private static void checkFinite(String name, double value) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("El valor FSRS-7 «" + name + "» debe ser finito.");
        }
    }

    @Override
    public String toString() {
        return "Fsrs7" + Arrays.toString(w);
    }
}
