package es.retolab;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/**
 * Comparación offline de decisiones congeladas. La elección observada no
 * mide aprendizaje: cada {@link Result} declara en {@code measure} que mide
 * coincidencia con la elección registrada, no eficacia pedagógica.
 */
final class RankingEvaluation {
    /** Qué mide cada resultado de la evaluación de rankings (constante). */
    static final String MEASURE = "coincidencia con la elección registrada";

    private RankingEvaluation() {}

    record Candidate(int problemId, String concept) {}

    record Decision(String id, Instant at, String policy, String baselinePolicy, String family,
                    Integer baselineChoice, List<Candidate> ranking) {
        /** Compatibilidad sintética: sin baseline explícita, la vigente {@code recomendaciones-v2}. */
        Decision(String id, Instant at, String policy, String family, Integer baselineChoice,
                 List<Candidate> ranking) {
            this(id, at, policy, Learning.SUGGESTION_POLICY, family, baselineChoice, ranking);
        }

        Decision {
            Objects.requireNonNull(at);
            if (id.isBlank() || policy.isBlank() || baselinePolicy.isBlank()
                    || !Hybrid.FAMILY_ORDER.contains(family)) {
                throw new IllegalArgumentException("Identidad de comparativa inválida");
            }
            ranking = List.copyOf(ranking);
            var ids = new HashSet<Integer>();
            for (var candidate : ranking) {
                if (!ids.add(candidate.problemId()) || candidate.concept().isBlank()) {
                    throw new IllegalArgumentException("Candidato repetido o sin concepto");
                }
            }
        }
    }

    /** null significa seguimiento cerrado sin elección, no ausencia de seguimiento. */
    record FollowUp(String decisionId, Instant observedAt, Integer chosenProblem) {}

    record Result(TemporalEvaluation.Origin origin, String policy, String baselinePolicy, String family,
                  TemporalEvaluation.Support support, int decisions, int pending, int hybridAvailable,
                  int baselineAvailable, int paired, int hybridMatches, int baselineMatches, int agreement,
                  Double meanDistinctConceptsAt3, String measure) {
        Result {
            if (measure == null || measure.isBlank()) {
                throw new IllegalArgumentException("La medida de la evaluación debe declararse");
            }
        }
    }

    private static String policyFor(HybridShadow.ShadowReport report, HybridShadow.FamilyComparison family) {
        return family.coldStart() ? report.policyVersion() + ":cold-start" : report.policyVersion();
    }

    static List<Decision> capture(String captureId, HybridShadow.ShadowReport report) {
        return report.families().stream().map(family -> new Decision(captureId + ":" + family.family(),
                report.computedAt().toInstant(), policyFor(report, family), family.family(),
                family.v2Suggestion() == null ? null : family.v2Suggestion().problemId(),
                family.hybrid().stream().map(c -> new Candidate(c.problemId(), c.primaryConcept())).toList())).toList();
    }

    static List<Result> evaluate(TemporalEvaluation.Window window, List<Decision> decisions, List<FollowUp> followUps) {
        var index = new HashMap<String, Decision>();
        for (var decision : decisions) {
            if (index.putIfAbsent(decision.id(), decision) != null) {
                throw new IllegalArgumentException("Comparativa duplicada");
            }
        }
        var outcomes = new HashMap<String, FollowUp>();
        for (var outcome : followUps) {
            var decision = index.get(outcome.decisionId());
            if (decision == null || !outcome.observedAt().isAfter(decision.at())
                    || outcomes.putIfAbsent(outcome.decisionId(), outcome) != null) {
                throw new IllegalArgumentException("Seguimiento duplicado, huérfano o no posterior a la decisión");
            }
        }
        record Group(String policy, String baselinePolicy, String family) {}
        var groups = new java.util.LinkedHashMap<Group, List<Decision>>();
        decisions.stream().filter(d -> window.includes(d.at()))
                .sorted(Comparator.comparing(Decision::policy).thenComparing(Decision::baselinePolicy)
                        .thenComparing(Decision::family)
                        .thenComparing(Decision::at).thenComparing(Decision::id))
                .forEach(d -> groups.computeIfAbsent(new Group(d.policy(), d.baselinePolicy(), d.family()), k -> new ArrayList<>()).add(d));
        var results = new ArrayList<Result>();
        groups.forEach((key, rows) -> {
            int pending = 0, hybridAvailable = 0, baselineAvailable = 0, paired = 0, informative = 0;
            int hybridMatches = 0, baselineMatches = 0, agreement = 0, diversity = 0;
            for (var row : rows) {
                Integer hybridChoice = row.ranking().isEmpty() ? null : row.ranking().getFirst().problemId();
                if (hybridChoice != null) {
                    hybridAvailable++;
                    // Identidad canónica (corrección H): los alias no cuentan como conceptos distintos.
                    diversity += (int) row.ranking().stream().limit(3).map(Candidate::concept)
                            .map(Taxonomy.INSTANCE::conceptIdentity).distinct().count();
                }
                if (row.baselineChoice() != null) baselineAvailable++;
                var followUp = outcomes.get(row.id());
                if (followUp == null || !followUp.observedAt().isBefore(window.until())) {
                    pending++;
                    continue;
                }
                if (hybridChoice == null || row.baselineChoice() == null) continue;
                paired++;
                if (hybridChoice.equals(row.baselineChoice())) agreement++;
                boolean hybridHit = hybridChoice.equals(followUp.chosenProblem());
                boolean baselineHit = row.baselineChoice().equals(followUp.chosenProblem());
                if (hybridHit != baselineHit) informative++;
                if (hybridChoice.equals(followUp.chosenProblem())) hybridMatches++;
                if (row.baselineChoice().equals(followUp.chosenProblem())) baselineMatches++;
            }
            var support = informative >= BktEvaluator.MIN_SUPPORT ? TemporalEvaluation.Support.DESCRIPTIVE
                    : TemporalEvaluation.Support.INSUFFICIENT;
            results.add(new Result(window.origin(), key.policy(), key.baselinePolicy(), key.family(), support,
                    rows.size(), pending, hybridAvailable, baselineAvailable, paired, hybridMatches, baselineMatches,
                    agreement, hybridAvailable == 0 ? null : (double) diversity / hybridAvailable, MEASURE));
        });
        return List.copyOf(results);
    }
}
