package es.retolab;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/** Evaluación offline monousuario. No lee el catálogo actual ni escribe snapshots. */
final class TemporalEvaluation {
    private TemporalEvaluation() {}

    enum Origin { SYNTHETIC, REAL }
    enum Support { INSUFFICIENT, DESCRIPTIVE }

    record Window(Origin origin, Instant from, Instant until) {
        Window {
            Objects.requireNonNull(origin);
            if (!from.isBefore(until)) throw new IllegalArgumentException("Ventana temporal vacía o invertida");
        }

        boolean includes(Instant at) { return !at.isBefore(from) && at.isBefore(until); }
    }

    // El origen viene del lote. Un lote real solo admite evidencias elegibles y datos congelados.
    // availableAt es cuándo se conoció el resultado, no necesariamente cuándo ocurrió.
    record Attempt(String id, Instant predictAt, Instant availableAt, boolean correct) {
        Attempt {
            if (id.isBlank() || availableAt.isBefore(predictAt)) {
                throw new IllegalArgumentException("Identidad o cronología de evidencia inválida");
            }
        }
    }

    record ConceptTrial(Attempt attempt, String concept) {}

    /**
     * Dificultad del ancla conocida al inicio (por la versión de la foto inicial
     * de la sesión, no por la clasificación congelada al cierre); null representa
     * primera oportunidad sin ancla de inicio o fila legada sin foto inicial.
     */
    record EloTrial(Attempt attempt, int problemId, Double difficulty) {}

    record ReviewTrial(String id, Instant predictAt, Instant availableAt, int problemId, Learning.ReviewRating rating) {
        Attempt attempt() {
            return new Attempt(id, predictAt, availableAt, Objects.requireNonNull(rating) != Learning.ReviewRating.AGAIN);
        }
    }

    record Prediction(String id, double model, double baseline, boolean correct) {}
    record Report(Window window, String modelVersion, String baselineVersion, Support support,
                  List<Prediction> predictions, int abstentions, int pending, BktEvaluator.Metrics metrics,
                  int excludedPosterior) {
        Origin origin() { return window.origin(); }
    }

    private record Probabilities(double model, double baseline) {}
    private record Row<T>(T trial, Attempt attempt) {}

    private record Counts(int correct, int total) {
        double prior() { return BktEvaluator.baselinePrediction(correct, total); }
        Counts add(boolean success) { return new Counts(correct + (success ? 1 : 0), total + 1); }
    }

    private static final Counts EMPTY = new Counts(0, 0);

    static Report bkt(Window window, List<ConceptTrial> trials) {
        var mastery = new HashMap<String, Double>();
        var counts = new HashMap<String, Counts>();
        var params = Bkt.SYNTHETIC_V1; // Política fija existente, también en sombra; no se ajusta al lote.
        return evaluate(window, Bkt.VERSION, BktEvaluator.BASELINE, trials, ConceptTrial::attempt, t -> {
            double priorMastery = mastery.getOrDefault(t.concept(), params.initialMastery());
            return new Probabilities(Bkt.predict(params, priorMastery), counts.getOrDefault(t.concept(), EMPTY).prior());
        }, t -> {
            boolean correct = t.attempt().correct();
            mastery.compute(t.concept(), (key, previous) -> Bkt.update(params,
                    previous == null ? params.initialMastery() : previous, correct));
            counts.compute(t.concept(), (key, previous) -> (previous == null ? EMPTY : previous).add(correct));
        }, 0);
    }

    static Report elo(Window window, List<EloTrial> trials) {
        // Cohorte evaluada: primera oportunidad cerrada por problema, como en EloShadow.
        // La pertenencia se confirma al cierre; ni el cierre ni su resultado entran en la predicción.
        var firstByProblem = new HashSet<Integer>();
        var first = ordered(trials, EloTrial::attempt).stream().sorted(revealOrder()).map(Row::trial)
                .filter(t -> firstByProblem.add(t.problemId())).toList();
        var params = Elo.INITIAL_V1;
        class Rating {
            double value = params.initialRating();
        }
        var rating = new Rating();
        return evaluate(window, Elo.VERSION, "elo-ancla-fija-v1", first, EloTrial::attempt,
                t -> t.difficulty() == null ? null : new Probabilities(Elo.expected(rating.value, t.difficulty()),
                        Elo.expected(params.initialRating(), t.difficulty())), t -> {
                    if (t.difficulty() != null) {
                        rating.value = Elo.update(params, rating.value, t.difficulty(), t.attempt().correct() ? 1 : 0);
                    }
                }, trials.size() - first.size());
    }

    private record Memory(Fsrs7.State state, Instant last, Counts outcomes) {}

    static Report fsrs(Window window, List<ReviewTrial> trials) {
        var engine = Fsrs7.defaults();
        var memories = new HashMap<Integer, Memory>();
        // AGAIN frente a HARD/GOOD/EASY es recuerdo declarado, no una prueba objetiva de retención.
        // Reloj de estado unificado con FsrsShadow: el instante de evento de una
        // valoración es su cierre (availableAt, como finishedAt allí), no su
        // inicio (predictAt). El elapsed entre valoraciones se mide entre
        // availableAt de cada valoración y el último availableAt revelado; la
        // predicción en predictAt usa la recuperabilidad con los días entre el
        // último availableAt y predictAt.
        return evaluate(window, FsrsShadow.VERSION, BktEvaluator.BASELINE, trials, ReviewTrial::attempt, t -> {
            var memory = memories.get(t.problemId());
            return memory == null ? null : new Probabilities(
                    engine.retrievability(memory.state(), days(memory.last(), t.predictAt())), memory.outcomes().prior());
        }, t -> memories.compute(t.problemId(), (key, previous) -> {
            int rating = t.rating().fsrsRating;
            var state = previous == null ? engine.initState(rating)
                    : engine.nextState(previous.state(), days(previous.last(), t.availableAt()), rating);
            if (!FsrsShadow.isUsableState(state)) return null;
            var counts = (previous == null ? EMPTY : previous.outcomes()).add(t.attempt().correct());
            return new Memory(state, t.availableAt(), counts);
        }), 0);
    }

    private static long days(Instant previous, Instant current) {
        return FsrsShadow.elapsedDays(previous.atOffset(ZoneOffset.UTC), current.atOffset(ZoneOffset.UTC));
    }

    private static <T> List<Row<T>> ordered(List<T> trials, Function<T, Attempt> attempt) {
        var ids = new HashSet<String>();
        var rows = new ArrayList<Row<T>>();
        for (T trial : trials) {
            var a = attempt.apply(trial);
            if (!ids.add(a.id())) throw new IllegalArgumentException("Identidad de evidencia duplicada: " + a.id());
            rows.add(new Row<>(trial, a));
        }
        rows.sort(Comparator.comparing((Row<T> r) -> r.attempt().predictAt()).thenComparing(r -> r.attempt().id()));
        return rows;
    }

    private static <T> Report evaluate(Window window, String model, String baseline, List<T> trials,
                                       Function<T, Attempt> attempt, Function<T, Probabilities> predict,
                                       Consumer<T> update, int excludedPosterior) {
        var rows = ordered(trials, attempt);
        var revealed = rows.stream().sorted(revealOrder()).toList();
        var predictions = new ArrayList<Prediction>();
        int next = 0;
        int abstentions = 0;
        int pending = 0;
        for (var row : rows) {
            var a = row.attempt();
            if (!window.includes(a.predictAt())) continue;
            while (next < revealed.size() && revealed.get(next).attempt().availableAt().isBefore(a.predictAt())) {
                update.accept(revealed.get(next++).trial());
            }
            if (!a.availableAt().isBefore(window.until())) {
                pending++;
                continue;
            }
            var probabilities = predict.apply(row.trial());
            if (probabilities == null) abstentions++;
            else predictions.add(new Prediction(a.id(), probabilities.model(), probabilities.baseline(), a.correct()));
        }
        var scored = predictions.stream().map(p -> new BktEvaluator.Scored(p.model(), p.baseline(), p.correct())).toList();
        var computed = scored.isEmpty() ? null : BktEvaluator.metrics(scored);
        var support = computed != null && BktEvaluator.supported(computed.n(), computed.correct())
                ? Support.DESCRIPTIVE : Support.INSUFFICIENT;
        return new Report(window, model, baseline, support, List.copyOf(predictions), abstentions, pending,
                support == Support.DESCRIPTIVE ? computed : null, excludedPosterior);
    }

    private static <T> Comparator<Row<T>> revealOrder() {
        return Comparator.comparing((Row<T> r) -> r.attempt().availableAt()).thenComparing(r -> r.attempt().id());
    }
}
