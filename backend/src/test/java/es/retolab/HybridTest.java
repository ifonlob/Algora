package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.offset;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Núcleo puro del ranking híbrido en sombra (R-609, {@code hibrido-v2}):
 * renormalización sobre factores presentes, ausente ≠ cero, ruta base sin
 * factores, diversidad por concepto, categorías separadas y determinismo.
 * Sin BD: los factores llegan ya calculados por el servicio sombra.
 */
class HybridTest {

    private static Hybrid.Candidate candidate(int id, String family, String concept, int baseOrder,
                                              Double necesidad, Double adecuacion, Double repaso,
                                              Double novedad, Double objetivo) {
        return new Hybrid.Candidate(id, "Reto " + id, family, concept, baseOrder,
                necesidad, adecuacion, repaso, novedad, objetivo);
    }

    @Test
    void declaredWeightsSumToOneAndGraphFactorIsDeferredWithoutWeight() {
        assertThat(Hybrid.WEIGHT_NECESIDAD + Hybrid.WEIGHT_ADECUACION + Hybrid.WEIGHT_REPASO
                + Hybrid.WEIGHT_NOVEDAD + Hybrid.WEIGHT_OBJETIVO).isCloseTo(1.0, offset(1e-12));
        assertThat(Hybrid.VERSION).isEqualTo("hibrido-v2");
        // R-506 (grafo) no está en esta base apilada: factor diferido, sin peso fantasma.
        assertThat(Hybrid.GRAPH_FACTOR).isEqualTo("grafo_prerrequisitos");
        var scored = Hybrid.score(candidate(1, "NEXT", "Bucles", 0, 0.5, null, null, null, null));
        assertThat(scored.factors()).extracting(Hybrid.FactorContribution::name)
                .containsExactly("necesidad", "adecuacion", "repaso", "novedad", "objetivo");
    }

    @Test
    void renormalizesOverPresentFactorsOnly() {
        var onlyNecesidad = Hybrid.score(candidate(1, "NEXT", "Bucles", 0, 0.8, null, null, null, null));
        assertThat(onlyNecesidad.score()).isCloseTo(0.8, offset(1e-12));
        assertThat(onlyNecesidad.availableWeight()).isEqualTo(Hybrid.WEIGHT_NECESIDAD);
        assertThat(onlyNecesidad.personalizacion()).isEqualTo(Hybrid.PERSONALIZACION_PRESENTE);

        // (0.35*0.8 + 0.10*0) / (0.35+0.10): el cero observado sí entra y sí cuenta su peso.
        var necesidadAndZeroObjetivo = Hybrid.score(candidate(2, "NEXT", "Bucles", 0, 0.8, null, null, null, 0.0));
        assertThat(necesidadAndZeroObjetivo.score())
                .isCloseTo((0.35 * 0.8) / 0.45, offset(1e-12));
        assertThat(necesidadAndZeroObjetivo.availableWeight()).isCloseTo(0.45, offset(1e-12));
    }

    @Test
    void absentIsNotObservedZeroInPayloadOrScore() {
        var absent = Hybrid.score(candidate(1, "NEXT", "Bucles", 0, null, null, null, null, null));
        var observedZero = Hybrid.score(candidate(2, "NEXT", "Bucles", 0, 0.0, null, null, null, null));

        assertThat(absent.factors().get(0).present()).isFalse();
        assertThat(absent.factors().get(0).value()).isNull();
        assertThat(absent.score()).isNull();
        assertThat(absent.availableWeight()).isZero();
        assertThat(absent.personalizacion()).isEqualTo(Hybrid.PERSONALIZACION_AUSENTE);

        assertThat(observedZero.factors().get(0).present()).isTrue();
        assertThat(observedZero.factors().get(0).value()).isEqualTo(0.0);
        assertThat(observedZero.score()).isEqualTo(0.0);
        assertThat(observedZero.availableWeight()).isEqualTo(Hybrid.WEIGHT_NECESIDAD);
        assertThat(observedZero.personalizacion()).isEqualTo(Hybrid.PERSONALIZACION_PRESENTE);
    }

    @Test
    void noFactorsFallToBaseRouteOrderedByBaseOrderThenId() {
        var laterBase = candidate(30, "NEXT", "Bucles", 2, null, null, null, null, null);
        var earlierBase = candidate(10, "NEXT", "Arrays", 0, null, null, null, null, null);
        var withScore = candidate(20, "NEXT", "Enteros", 1, 0.1, null, null, null, null);

        var ranked = Hybrid.rankFamily(List.of(laterBase, earlierBase, withScore));

        // Con score primero (aunque 0.1 sea bajo); la ruta base conserva el orden de v2 (baseOrder).
        assertThat(ranked).extracting(Hybrid.ScoredCandidate::problemId).containsExactly(20, 10, 30);
        assertThat(ranked.get(1).personalizacion()).isEqualTo(Hybrid.PERSONALIZACION_AUSENTE);
        assertThat(ranked.get(1).score()).isNull();
    }

    @Test
    void equalScoresBreakTiesByBaseOrderThenProblemIdDeterministically() {
        var highIdSameBase = candidate(9, "REINFORCE", "Bucles", 0, 0.5, null, null, null, null);
        var lowIdSameBase = candidate(3, "REINFORCE", "Arrays", 0, 0.5, null, null, null, null);
        var laterBase = candidate(1, "REINFORCE", "Enteros", 1, 0.5, null, null, null, null);

        var forward = Hybrid.rankFamily(List.of(highIdSameBase, lowIdSameBase, laterBase));
        var reversed = Hybrid.rankFamily(List.of(laterBase, lowIdSameBase, highIdSameBase));

        assertThat(forward).extracting(Hybrid.ScoredCandidate::problemId).containsExactly(3, 9, 1);
        assertThat(reversed).isEqualTo(forward);
    }

    @Test
    void diversityDefersSecondChallengeOfSamePrimaryConceptWhenAlternativeExists() {
        var firstBucles = candidate(1, "NEXT", "Bucles", 0, 0.9, null, null, null, null);
        var secondBucles = candidate(2, "NEXT", "Bucles", 1, 0.8, null, null, null, null);
        var arrays = candidate(3, "NEXT", "Arrays", 2, 0.7, null, null, null, null);

        var ranked = Hybrid.rankFamily(List.of(firstBucles, secondBucles, arrays));

        // Sin diversidad sería 1,2,3 por score; el segundo de Bucles se difiere tras Arrays.
        assertThat(ranked).extracting(Hybrid.ScoredCandidate::problemId).containsExactly(1, 3, 2);
    }

    @Test
    void diversityTreatsCanonicalAliasesAndNormalizedUnknownsAsSameConcept() {
        // Astra H: «Bucles» y «bucles» ocupan una sola plaza de diversidad;
        // un concepto desconocido conserva su texto normalizado como identidad.
        var bucles = candidate(1, "NEXT", "Bucles", 0, 0.9, null, null, null, null);
        var alias = candidate(2, "NEXT", "bucles", 1, 0.8, null, null, null, null);
        var arrays = candidate(3, "NEXT", "Arrays", 2, 0.7, null, null, null, null);
        assertThat(Hybrid.rankFamily(List.of(bucles, alias, arrays)))
                .extracting(Hybrid.ScoredCandidate::problemId).containsExactly(1, 3, 2);

        var unknown = candidate(11, "NEXT", "Grafos", 0, 0.9, null, null, null, null);
        var unknownAlias = candidate(12, "NEXT", "gráfos", 1, 0.8, null, null, null, null);
        var other = candidate(13, "NEXT", "Arrays", 2, 0.7, null, null, null, null);
        assertThat(Hybrid.rankFamily(List.of(unknown, unknownAlias, other)))
                .extracting(Hybrid.ScoredCandidate::problemId).containsExactly(11, 13, 12);
    }

    @Test
    void categoriesAreNeverMixedAndRankAllKeepsFamilyOrder() {
        var review = candidate(5, "REVIEW", "Bucles", 0, 0.2, null, null, null, null);
        var reinforce = candidate(6, "REINFORCE", "Bucles", 0, 1.0, null, null, null, null);
        var next = candidate(7, "NEXT", "Bucles", 0, 0.9, null, null, null, null);

        assertThatThrownBy(() -> Hybrid.rankFamily(List.of(review, reinforce)))
                .isInstanceOf(IllegalArgumentException.class);

        var ranked = Hybrid.rankAll(List.of(next, reinforce, review));
        assertThat(ranked).extracting(Hybrid.ScoredCandidate::family)
                .containsExactly("REVIEW", "REINFORCE", "NEXT");
    }

    @Test
    void factorValuesOutsideUnitIntervalAreRejected() {
        assertThatThrownBy(() -> candidate(1, "NEXT", "Bucles", 0, 1.1, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> candidate(1, "NEXT", "Bucles", 0, -0.1, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> candidate(1, "NEXT", "Bucles", 0, Double.NaN, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void bandClosenessIsOneInsideHypothesisBandAndZeroAtExtremes() {
        assertThat(Hybrid.bandCloseness(0.60)).isEqualTo(1.0);
        assertThat(Hybrid.bandCloseness(0.70)).isEqualTo(1.0);
        assertThat(Hybrid.bandCloseness(0.80)).isEqualTo(1.0);
        assertThat(Hybrid.bandCloseness(0.0)).isEqualTo(0.0);
        assertThat(Hybrid.bandCloseness(1.0)).isEqualTo(0.0);
        assertThat(Hybrid.bandCloseness(0.30)).isCloseTo(0.5, offset(1e-12));
        assertThat(Hybrid.bandCloseness(0.90)).isCloseTo(0.5, offset(1e-12));
        assertThatThrownBy(() -> Hybrid.bandCloseness(Double.NaN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Hybrid.bandCloseness(1.1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void reviewUrgencyAndNoveltyMappingsAreExactAndBounded() {
        LocalDate today = LocalDate.of(2026, 12, 11);
        assertThat(Hybrid.reviewUrgency(today, today.minusDays(3))).isEqualTo(1.0);
        assertThat(Hybrid.reviewUrgency(today, today)).isEqualTo(1.0);
        assertThat(Hybrid.reviewUrgency(today, today.plusDays(45))).isCloseTo(0.5, offset(1e-12));
        assertThat(Hybrid.reviewUrgency(today, today.plusDays(90))).isEqualTo(0.0);
        assertThat(Hybrid.reviewUrgency(today, today.plusDays(180))).isEqualTo(0.0);

        assertThat(Hybrid.novelty(null, today)).isEqualTo(1.0);
        assertThat(Hybrid.novelty(OffsetDateTime.parse("2026-12-11T10:00:00Z"), today)).isEqualTo(0.0);
        assertThat(Hybrid.novelty(OffsetDateTime.parse("2026-11-11T10:00:00Z"), today))
                .isCloseTo(0.5, offset(1e-12));
        assertThat(Hybrid.novelty(OffsetDateTime.parse("2026-10-01T10:00:00Z"), today)).isEqualTo(1.0);
    }

    @Test
    void everyFactorSubsetRenormalizesWithManualOracleAndStaysBounded() {
        // Propiedad sin dependencia PBT nueva (skill property-based-testing: sin librería
        // en el pom no se añade): los 32 subconjuntos contra un oráculo manual, más un
        // barrido con semilla fija de valores en [0,1] para la invariante de rango.
        double[] weights = {Hybrid.WEIGHT_NECESIDAD, Hybrid.WEIGHT_ADECUACION, Hybrid.WEIGHT_REPASO,
                Hybrid.WEIGHT_NOVEDAD, Hybrid.WEIGHT_OBJETIVO};
        double[] values = {0.2, 0.4, 0.6, 0.8, 1.0};
        for (int mask = 0; mask < 32; mask++) {
            Double[] factors = new Double[5];
            double numerator = 0.0;
            double denominator = 0.0;
            for (int i = 0; i < 5; i++) {
                if ((mask & (1 << i)) != 0) {
                    factors[i] = values[i];
                    numerator += weights[i] * values[i];
                    denominator += weights[i];
                }
            }
            var scored = Hybrid.score(new Hybrid.Candidate(1, "Reto", "NEXT", "Bucles", 0,
                    factors[0], factors[1], factors[2], factors[3], factors[4]));
            if (denominator == 0.0) {
                assertThat(scored.score()).isNull();
                assertThat(scored.availableWeight()).isZero();
            } else {
                assertThat(scored.score()).isCloseTo(numerator / denominator, offset(1e-12));
                assertThat(scored.score()).isBetween(0.0, 1.0);
            }
            assertThat(scored.availableWeight()).isCloseTo(denominator, offset(1e-12));
            for (int i = 0; i < 5; i++) {
                assertThat(scored.factors().get(i).present()).isEqualTo(factors[i] != null);
                assertThat(scored.factors().get(i).value()).isEqualTo(factors[i]);
                assertThat(scored.factors().get(i).weight()).isEqualTo(weights[i]);
            }
        }
        var random = new Random(42L);
        for (int trial = 0; trial < 200; trial++) {
            Double[] factors = new Double[5];
            for (int i = 0; i < 5; i++) {
                factors[i] = random.nextBoolean() ? random.nextDouble() : null;
            }
            var scored = Hybrid.score(new Hybrid.Candidate(1, "Reto", "NEXT", "Bucles", 0,
                    factors[0], factors[1], factors[2], factors[3], factors[4]));
            if (scored.score() != null) {
                assertThat(scored.score()).isBetween(0.0, 1.0);
            }
            assertThat(scored.factors()).hasSize(5);
        }
    }

    @Test
    void rankingIsDeterministicUnderInputPermutation() {
        var candidates = new ArrayList<>(List.of(
                candidate(1, "NEXT", "Bucles", 0, 0.9, 0.5, null, 1.0, 1.0),
                candidate(2, "NEXT", "Bucles", 1, 0.9, 0.5, null, 1.0, 1.0),
                candidate(3, "NEXT", "Arrays", 2, 0.1, null, null, 0.0, 0.0),
                candidate(4, "NEXT", "Enteros", 3, null, null, null, null, null)));
        var first = Hybrid.rankFamily(candidates);
        var permutation = List.of(candidates.get(3), candidates.get(2), candidates.get(1), candidates.get(0));
        assertThat(Hybrid.rankFamily(permutation)).isEqualTo(first);
        assertThat(Hybrid.rankFamily(candidates)).isEqualTo(first);
    }
}
