package es.retolab;

import java.util.ArrayList;
import java.util.List;

/**
 * Evaluación comparada y reproducible del prototipo BKT en sombra (R-603),
 * núcleo puro sin base de datos ni aleatoriedad.
 *
 * <p><b>Horizonte de predicción (anti-fuga).</b> {@link #score} recorre la
 * secuencia en orden cronológico y registra, para cada observación, la
 * predicción del estado ANTES de aplicar esa observación —la predicción
 * previa al intento de la formulación de Corbett y Anderson—. Nunca se
 * evalúa una predicción computada con el propio resultado: el oráculo con
 * fuga predeciría el primer intento desde el estado posterior a él.
 *
 * <p><b>Línea base elegida.</b> {@code tasa-historica-previa-suavizada-v1}:
 * la tasa histórica acumulada SOLO con observaciones anteriores del mismo
 * concepto, suavizada con Laplace (1,1), {@code (aciertosPrevios+1)/(totalPrevios+2)}.
 * Es la comparación «tasas históricas estimadas solo en el tramo anterior»
 * fijada en docs/learning-engine.md. Su sesgo de arranque está declarado:
 * sin historial predice 0.5 y cada observación nueva pesa menos al crecer
 * el denominador; no usa los parámetros BKT ni ninguna observación futura.
 * Se descartó la constante de la política como única línea base porque no
 * aprendería nada del historial y sería un comparador demasiado débil para
 * responder si BKT aporta algo.
 *
 * <p><b>Soporte.</b> Ningún agregado (métricas por concepto o globales,
 * veredicto o calibración por bandas) se afirma sin soporte: se exige
 * {@link #MIN_SUPPORT} observaciones y ambas clases presentes —definido en
 * {@link #supported}—. Los conteos (n, aciertos) y los descriptivos
 * aritméticos de lo ya emitido (media y dispersión de predicciones previas,
 * mastery actual) sí se publican siempre junto a su n, porque no afirman
 * calibración ni superioridad. Las bandas publican siempre su n y suprimen
 * media/tasa cuando {@code n < MIN_SUPPORT} o cuando la cohorte completa
 * puntuada es monocalse (sin ambas clases no hay calibración afirmable en
 * ninguna banda, aunque una sola tenga n sobrado). {@link #metrics} es la
 * aritmética puntual reutilizable (útil en pruebas con valores a mano);
 * el ensamblado de informes ({@link #evaluateConcept}, {@link #evaluate})
 * aplica la puerta de soporte y deja las métricas en {@code null} sin él.
 *
 * <p><b>Incertidumbre representada sin inventar.</b> En v1 no hay intervalo
 * de confianza: con un único estudiante y parámetros sin calibrar, un
 * intervalo bayesiano sería un modelo inventado sin datos detrás. Se
 * publica la dispersión descriptiva (desviación típica poblacional) de las
 * predicciones previas emitidas —no es un intervalo—, el n que la respalda
 * y la etiqueta de soporte. Log loss recorta las predicciones a
 * [1e-15, 1−1e-15] solo para el logaritmo; Brier usa los valores emitidos.
 */
final class BktEvaluator {

    /** Umbral de soporte declarado para afirmar cualquier agregado. */
    static final int MIN_SUPPORT = 30;

    /** Identificador versionado de la línea base comparadora. */
    static final String BASELINE = "tasa-historica-previa-suavizada-v1";

    /** Recorte exclusivo del log loss, para predicciones emitidas 0 o 1. */
    static final double EPSILON = 1e-15;

    private BktEvaluator() {
    }

    /** Una observación ya puntuada: ambas predicciones son previas a ella. */
    record Scored(double modelPrediction, double baselinePrediction, boolean correct) {
        Scored {
            checkPrediction("modelPrediction", modelPrediction);
            checkPrediction("baselinePrediction", baselinePrediction);
        }
    }

    /** Secuencia cronológica de un concepto lista para evaluar. */
    record ConceptSequence(String concept, List<Boolean> outcomes) {
        ConceptSequence {
            if (concept == null || concept.isBlank()) {
                throw new IllegalArgumentException("El concepto de la secuencia no es válido.");
            }
            outcomes = List.copyOf(outcomes);
        }
    }

    /** Aritmética puntual de Brier/log loss de una lista ya puntuada. */
    record Metrics(int n, int correct, double brierModel, double logLossModel,
                   double brierBaseline, double logLossBaseline) {
    }

    /**
     * Banda de calibración por deciles de la predicción del modelo.
     * Media y tasa son {@code null} sin soporte (n&lt;30 o cohorte completa
     * monocalse): no se afirma nada de la banda aunque se publique su recuento.
     */
    record Band(int index, double lower, double upper, int n, int correct,
                Double meanModelPrediction, Double observedRate, boolean supported) {
    }

    enum Verdict {
        INSUFFICIENT_SUPPORT,
        MODEL_LOWER_BRIER,
        MODEL_NOT_LOWER_BRIER
    }

    /**
     * Resultado por concepto. {@code metrics} es {@code null} sin soporte;
     * media/dispersión son descriptivos de las predicciones emitidas (null
     * si n=0 / n&lt;2) y no un intervalo de confianza.
     */
    record ConceptResult(String concept, int n, int correct, Double meanModelPrediction,
                         Double predictionStdDev, double currentMastery, double nextPrediction,
                         Metrics metrics, boolean supported, Verdict verdict) {
    }

    /** Evaluación completa: por concepto, global agregado y bandas globales. */
    record Evaluation(List<ConceptResult> concepts, Metrics globalMetrics, boolean globalSupported,
                      Verdict globalVerdict, List<Band> calibrationBands, int totalObservations) {
        Evaluation {
            concepts = List.copyOf(concepts);
            calibrationBands = List.copyOf(calibrationBands);
        }
    }

    /** Predicción de la línea base antes de ver la observación: Laplace (1,1) solo con el pasado. */
    static double baselinePrediction(int priorCorrect, int priorTotal) {
        if (priorTotal < 0 || priorCorrect < 0 || priorCorrect > priorTotal) {
            throw new IllegalArgumentException("Historial de la línea base no válido.");
        }
        return (priorCorrect + 1.0) / (priorTotal + 2.0);
    }

    /**
     * Puntúa la secuencia en orden: cada registro lleva la predicción BKT y
     * la de la línea base computadas ANTES de esa observación. Un resultado
     * de probabilidad cero al actualizar propaga el rechazo de {@link Bkt}.
     */
    static List<Scored> score(Bkt.Params params, List<Boolean> outcomes) {
        var scored = new ArrayList<Scored>(outcomes.size());
        double mastery = params.initialMastery();
        int priorCorrect = 0;
        for (int i = 0; i < outcomes.size(); i++) {
            boolean correct = outcomes.get(i);
            scored.add(new Scored(Bkt.predict(params, mastery),
                    baselinePrediction(priorCorrect, i), correct));
            mastery = Bkt.update(params, mastery, correct);
            if (correct) {
                priorCorrect++;
            }
        }
        return List.copyOf(scored);
    }

    /** Brier y log loss medios de una lista puntuada; exige n≥1. */
    static Metrics metrics(List<Scored> scored) {
        if (scored.isEmpty()) {
            throw new IllegalArgumentException("Sin observaciones puntuadas no hay métricas.");
        }
        double brierModel = 0.0;
        double logLossModel = 0.0;
        double brierBaseline = 0.0;
        double logLossBaseline = 0.0;
        int correct = 0;
        for (Scored row : scored) {
            double y = row.correct() ? 1.0 : 0.0;
            if (row.correct()) {
                correct++;
            }
            brierModel += (row.modelPrediction() - y) * (row.modelPrediction() - y);
            brierBaseline += (row.baselinePrediction() - y) * (row.baselinePrediction() - y);
            logLossModel += logLoss(row.modelPrediction(), y);
            logLossBaseline += logLoss(row.baselinePrediction(), y);
        }
        int n = scored.size();
        return new Metrics(n, correct, brierModel / n, logLossModel / n,
                brierBaseline / n, logLossBaseline / n);
    }

    /**
     * Diez bandas por deciles de la predicción del modelo, con su n siempre visible.
     * El soporte exige además que la cohorte completa tenga ambas clases: con
     * una sola clase en toda la lista ninguna banda publica media ni tasa. Si
     * la cohorte es mixta, una banda monocalse con n&gt;={@link #MIN_SUPPORT} sí
     * puede estar supported (su tasa 0 o 1 es afirmable en ese contexto).
     */
    static List<Band> bands(List<Scored> scored) {
        var counts = new int[10];
        var corrects = new int[10];
        var sums = new double[10];
        int totalCorrect = 0;
        for (Scored row : scored) {
            int band = Math.min(9, (int) (row.modelPrediction() * 10.0));
            counts[band]++;
            sums[band] += row.modelPrediction();
            if (row.correct()) {
                corrects[band]++;
                totalCorrect++;
            }
        }
        boolean cohortHasBothClasses = totalCorrect > 0 && totalCorrect < scored.size();
        var result = new ArrayList<Band>(10);
        for (int i = 0; i < 10; i++) {
            boolean supported = cohortHasBothClasses && counts[i] >= MIN_SUPPORT;
            result.add(new Band(i, i / 10.0, (i + 1) / 10.0, counts[i], corrects[i],
                    supported ? sums[i] / counts[i] : null,
                    supported ? corrects[i] / (double) counts[i] : null,
                    supported));
        }
        return List.copyOf(result);
    }

    /** Soporte declarado: tamaño mínimo y ambas clases presentes (sin negativos v1 no hay soporte). */
    static boolean supported(int n, int correct) {
        return n >= MIN_SUPPORT && correct > 0 && correct < n;
    }

    /**
     * Evalúa un concepto: mastery actual tras replayar, descriptivos de las
     * predicciones previas y métricas/veredicto solo con soporte.
     */
    static ConceptResult evaluateConcept(String concept, Bkt.Params params, List<Boolean> outcomes) {
        var scored = score(params, outcomes);
        int n = scored.size();
        int correct = (int) scored.stream().filter(Scored::correct).count();
        Double mean = null;
        Double stdDev = null;
        if (n > 0) {
            double sum = scored.stream().mapToDouble(Scored::modelPrediction).sum();
            double meanValue = sum / n;
            mean = meanValue;
            if (n > 1) {
                double variance = scored.stream()
                        .mapToDouble(s -> (s.modelPrediction() - meanValue) * (s.modelPrediction() - meanValue))
                        .sum() / n;
                stdDev = Math.sqrt(variance);
            }
        }
        double currentMastery = n == 0 ? params.initialMastery()
                : Bkt.replay(params, outcomes).getLast();
        boolean supported = supported(n, correct);
        Metrics metrics = supported ? metrics(scored) : null;
        Verdict verdict = supported
                ? (metrics.brierModel() < metrics.brierBaseline()
                        ? Verdict.MODEL_LOWER_BRIER : Verdict.MODEL_NOT_LOWER_BRIER)
                : Verdict.INSUFFICIENT_SUPPORT;
        return new ConceptResult(concept, n, correct, mean, stdDev, currentMastery,
                Bkt.predict(params, currentMastery), metrics, supported, verdict);
    }

    /**
     * Evalúa todas las secuencias: cada una se puntúa con su propio estado
     * previo; el agregado global apila las puntuaciones ya emitidas y las
     * bandas son globales sobre la predicción del modelo.
     */
    static Evaluation evaluate(Bkt.Params params, List<ConceptSequence> sequences) {
        var concepts = new ArrayList<ConceptResult>(sequences.size());
        var pooled = new ArrayList<Scored>();
        for (ConceptSequence sequence : sequences) {
            concepts.add(evaluateConcept(sequence.concept(), params, sequence.outcomes()));
            pooled.addAll(score(params, sequence.outcomes()));
        }
        int correct = (int) pooled.stream().filter(Scored::correct).count();
        boolean supported = supported(pooled.size(), correct);
        Metrics global = supported ? metrics(pooled) : null;
        Verdict verdict = supported
                ? (global.brierModel() < global.brierBaseline()
                        ? Verdict.MODEL_LOWER_BRIER : Verdict.MODEL_NOT_LOWER_BRIER)
                : Verdict.INSUFFICIENT_SUPPORT;
        return new Evaluation(concepts, global, supported, verdict, bands(pooled), pooled.size());
    }

    private static double logLoss(double prediction, double y) {
        // Recorte sobre la probabilidad del resultado observado (sin pasar
        // por 1−(1−ε), que la aritmética binaria redondea): un extremo
        // equivocado cuesta exactamente −ln(ε) y uno acertado ≈0.
        double observed = y == 1.0 ? prediction : 1.0 - prediction;
        double p = Math.min(Math.max(observed, EPSILON), 1.0 - EPSILON);
        return -Math.log(p);
    }

    private static void checkPrediction(String name, double value) {
        if (!Double.isFinite(value) || value < 0.0 || value > 1.0) {
            throw new IllegalArgumentException(
                    "Predicción («" + name + "») no válida: debe ser finita y estar en [0,1].");
        }
    }
}
