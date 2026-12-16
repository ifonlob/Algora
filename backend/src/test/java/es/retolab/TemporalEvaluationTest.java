package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.offset;
import static es.retolab.TemporalEvaluation.*;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class TemporalEvaluationTest {
    private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

    private static Instant day(int days) { return START.plus(days, ChronoUnit.DAYS); }

    @Test
    void delayedAndSimultaneousOutcomesDoNotEnterPredictionOrBaseline() {
        var known = new Attempt("known", day(0), day(1), true);
        var late = new Attempt("late", day(0), day(3), false);
        var target = new Attempt("target", day(3), day(4), true);
        var unobserved = new Attempt("unobserved", day(4), day(10), true);
        var report = bkt(new Window(Origin.SYNTHETIC, day(3), day(6)), List.of(
                new ConceptTrial(unobserved, "Arrays"), new ConceptTrial(target, "Arrays"),
                new ConceptTrial(late, "Arrays"), new ConceptTrial(known, "Arrays")));
        var prediction = report.predictions().getFirst();
        assertThat(report.origin()).isEqualTo(Origin.SYNTHETIC);
        assertThat(report.predictions()).hasSize(1);
        // Posterior 0.27/0.41, transición 0.15, luego probabilidad de acierto 0.20 + 0.70 * dominio.
        assertThat(prediction.model()).isCloseTo(0.696829268292683, offset(1e-12));
        assertThat(prediction.baseline()).isEqualTo(2.0 / 3.0);
        assertThat(report.metrics()).isNull();
        assertThat(report.support()).isEqualTo(Support.INSUFFICIENT);
        assertThat(report.pending()).isEqualTo(1);
    }

    @Test
    void rankingComparesFrozenTopChoicesOnlyWithFollowUpBeforeTheCutoff() {
        var top = Hybrid.score(new Hybrid.Candidate(2, "Sintético", "NEXT", "Arrays", 1,
                null, null, null, 1.0, null));
        var other = Hybrid.score(new Hybrid.Candidate(1, "Sintético", "NEXT", "Bucles", 0,
                null, null, null, 0.0, null));
        var report = new HybridShadow.ShadowReport("shadow", false, "hibrido-v2", HybridShadow.WEIGHTS,
                List.of(), List.of(new HybridShadow.FamilyComparison("NEXT", List.of(top, other), null, 2, false, false)),
                day(1).atOffset(java.time.ZoneOffset.UTC));
        var capture = RankingEvaluation.capture("s1", report).getFirst();
        // La referencia y el híbrido proponen problemas distintos, ambos conocidos en el corte.
        var snapshot = new RankingEvaluation.Decision(capture.id(), capture.at(), capture.policy(), capture.family(),
                1, capture.ranking());
        var pending = new RankingEvaluation.Decision("pending", day(2), snapshot.policy(), snapshot.family(),
                1, snapshot.ranking());
        var window = new Window(Origin.SYNTHETIC, day(0), day(5));
        var results = RankingEvaluation.evaluate(window, List.of(pending, snapshot), List.of(
                new RankingEvaluation.FollowUp("pending", day(5), 1),
                new RankingEvaluation.FollowUp(snapshot.id(), day(3), 2)));
        var result = results.getFirst();
        assertThat(result.paired()).isEqualTo(1);
        assertThat(result.pending()).isEqualTo(1);
        assertThat(result.hybridMatches()).isEqualTo(1);
        assertThat(result.baselineMatches()).isZero();
        assertThat(result.meanDistinctConceptsAt3()).isEqualTo(2.0);
        assertThat(result.support()).isEqualTo(Support.INSUFFICIENT);
    }

    @Test
    void rankingDiversityTreatsCanonicalAliasesAsOneConcept() {
        // Astra H: «Bucles»/«bucles» son un único concepto a efectos de
        // diversidad en el top-3; los desconocidos conservan identidad normalizada.
        var decision = new RankingEvaluation.Decision("alias", day(1), "hibrido-v2", "NEXT", 1, List.of(
                new RankingEvaluation.Candidate(1, "Bucles"),
                new RankingEvaluation.Candidate(2, "bucles"),
                new RankingEvaluation.Candidate(3, "Arrays"),
                new RankingEvaluation.Candidate(4, "Grafos"),
                new RankingEvaluation.Candidate(5, "gráfos")));
        var window = new Window(Origin.SYNTHETIC, day(0), day(5));
        var result = RankingEvaluation.evaluate(window, List.of(decision), List.of()).getFirst();
        assertThat(result.meanDistinctConceptsAt3()).isEqualTo(2.0);
    }

    @Test
    void eloUsesFrozenDifficultyAndDoesNotCountLaterAttemptsOnSameProblem() {
        var report = elo(new Window(Origin.SYNTHETIC, day(1), day(9)), List.of(
                new EloTrial(new Attempt("later", day(4), day(5), true), 1, 1200.0),
                new EloTrial(new Attempt("new", day(6), day(7), false), 2, 1200.0),
                new EloTrial(new Attempt("anchor", day(1), day(2), true), 1, 1200.0)));
        assertThat(report.predictions()).extracting(Prediction::id).containsExactly("anchor", "new");
        assertThat(report.predictions().get(1).model()).isCloseTo(0.5230095873, offset(1e-8));
        assertThat(report.predictions().get(1).baseline()).isEqualTo(0.5);
    }

    @Test
    void eloFirstClosedOpportunityConsumesTheProblemEvenWithoutAnAnchor() {
        var result = elo(new Window(Origin.SYNTHETIC, day(0), day(10)), List.of(
                new EloTrial(new Attempt("slow", day(0), day(5), true), 1, 1200.0),
                new EloTrial(new Attempt("unanchored", day(1), day(2), true), 1, null),
                new EloTrial(new Attempt("other", day(6), day(7), false), 2, 1200.0)));
        assertThat(result.abstentions()).isEqualTo(1);
        assertThat(result.predictions()).containsExactly(new Prediction("other", 0.5, 0.5, false));
    }

    @Test
    void fsrsAbstainsWithoutPriorRatingAndPredictsBeforeApplyingTheNextRating() {
        var window = new Window(Origin.SYNTHETIC, day(0), day(10));
        var first = new ReviewTrial("first", day(0), day(1), 1, Learning.ReviewRating.GOOD);
        var next = new ReviewTrial("next", day(5), day(6), 1, Learning.ReviewRating.AGAIN);
        var result = fsrs(window, List.of(next, first));
        assertThat(result.predictions()).extracting(Prediction::id).containsExactly("next");
        var prediction = result.predictions().getFirst();
        // Reloj de estado unificado con FsrsShadow: el instante de evento es el
        // cierre (availableAt, día 1), no el inicio (predictAt, día 0); la
        // predicción en predictAt (día 5) usa 5-1=4 días calendario UTC.
        // Literal recalculado con una transcripción independiente en Python de
        // las fórmulas FSRS-7, validada contra los vectores ascendentes de
        // Fsrs7Test para el estado (10,5,8); no es espejo del SUT Java.
        assertThat(prediction.model()).isCloseTo(0.9059985629059727, offset(1e-9));
        assertThat(prediction.correct()).isFalse();
        assertThat(result.abstentions()).isEqualTo(1);
    }

    @Test
    void fsrsStateClockUsesAvailableAtBetweenRatingsAndPredictAtForRetrieval() {
        // r1: predictAt día 0, availableAt día 2, GOOD.
        // r2: predictAt día 5, availableAt día 6, GOOD.
        // r3: predictAt día 10, availableAt día 11, AGAIN.
        // Predicción de r2: retrievability(initState(GOOD), días(availableAt(r1)=2 → predictAt(r2)=5)=3).
        // Estado tras r2: nextState(initState(GOOD), días(availableAt(r1)=2 → availableAt(r2)=6)=4, GOOD).
        // Predicción de r3: retrievability(ese estado, días(availableAt(r2)=6 → predictAt(r3)=10)=4).
        // Literales de la misma transcripción independiente validada contra (10,5,8);
        // el reloj viejo por inicios daría elapsed 5 y 5, no 4 y 3/4.
        var window = new Window(Origin.SYNTHETIC, day(0), day(20));
        var r1 = new ReviewTrial("r1", day(0), day(2), 1, Learning.ReviewRating.GOOD);
        var r2 = new ReviewTrial("r2", day(5), day(6), 1, Learning.ReviewRating.GOOD);
        var r3 = new ReviewTrial("r3", day(10), day(11), 1, Learning.ReviewRating.AGAIN);
        var result = fsrs(window, List.of(r3, r1, r2));
        assertThat(result.predictions()).extracting(Prediction::id).containsExactly("r2", "r3");
        assertThat(result.predictions().get(0).model()).isCloseTo(0.9146521986277237, offset(1e-9));
        assertThat(result.predictions().get(1).model()).isCloseTo(0.9586760086767074, offset(1e-9));
        assertThat(result.predictions().get(1).correct()).isFalse();
        assertThat(result.abstentions()).isEqualTo(1);
    }

    @Test
    void fixedSyntheticProfilesAreDeterministicAndSingleClassIsInconclusive() {
        var window = new Window(Origin.SYNTHETIC, day(5), day(45));
        var mixed = new ArrayList<ConceptTrial>();
        var positive = new ArrayList<ConceptTrial>();
        for (int i = 0; i < 40; i++) {
            mixed.add(new ConceptTrial(new Attempt("m" + i, day(i), day(i), i % 4 != 0), "Arrays"));
            positive.add(new ConceptTrial(new Attempt("p" + i, day(i), day(i), true), "Arrays"));
        }
        var original = bkt(window, mixed);
        Collections.reverse(mixed);
        assertThat(bkt(window, mixed)).isEqualTo(original);
        assertThat(original.support()).isEqualTo(Support.DESCRIPTIVE);
        assertThat(original.metrics()).isNotNull();
        assertThat(bkt(window, positive).support()).isEqualTo(Support.INSUFFICIENT);
        assertThat(bkt(window, List.of()).metrics()).isNull();
        assertThatThrownBy(() -> bkt(window, List.of(mixed.getFirst(), mixed.getFirst())))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rankingSupportRequiresInformativePairsNotJustDifferentTops() {
        var window = new Window(Origin.SYNTHETIC, day(0), day(30));
        var decisions = new ArrayList<RankingEvaluation.Decision>();
        var followUps = new ArrayList<RankingEvaluation.FollowUp>();
        for (int i = 0; i < 30; i++) {
            var id = "d" + i;
            decisions.add(new RankingEvaluation.Decision(id, day(1), "hibrido-v2", "NEXT", 1,
                    List.of(new RankingEvaluation.Candidate(2, "Arrays"))));
            followUps.add(new RankingEvaluation.FollowUp(id, day(2), 3));
        }
        var result = RankingEvaluation.evaluate(window, decisions, followUps).getFirst();
        assertThat(result.paired()).isEqualTo(30);
        assertThat(result.baselinePolicy()).isEqualTo(Learning.SUGGESTION_POLICY);
        assertThat(result.hybridMatches()).isZero();
        assertThat(result.baselineMatches()).isZero();
        assertThat(result.support()).isEqualTo(Support.INSUFFICIENT);
    }

    @Test
    void rankingGroupsBySavedBaselinePolicyAndSecondaryConstructorDefaults() {
        var window = new Window(Origin.SYNTHETIC, day(0), day(30));
        var ranking = List.of(new RankingEvaluation.Candidate(2, "Arrays"));
        var legacy = new RankingEvaluation.Decision("legacy", day(1), "hibrido-v2", "NEXT", 1, ranking);
        assertThat(legacy.baselinePolicy()).isEqualTo(Learning.SUGGESTION_POLICY);
        var custom = new RankingEvaluation.Decision("custom", day(1), "hibrido-v2", "baseline-sintetica-v9",
                "NEXT", 1, ranking);
        var results = RankingEvaluation.evaluate(window, List.of(legacy, custom), List.of(
                new RankingEvaluation.FollowUp("legacy", day(2), 2),
                new RankingEvaluation.FollowUp("custom", day(2), 2)));
        assertThat(results).extracting(RankingEvaluation.Result::baselinePolicy)
                .containsExactlyInAnyOrder(Learning.SUGGESTION_POLICY, "baseline-sintetica-v9");
        assertThat(results).allSatisfy(r -> {
            assertThat(r.decisions()).isEqualTo(1);
            assertThat(r.hybridMatches()).isEqualTo(1);
            assertThat(r.baselineMatches()).isZero();
        });
    }
}

