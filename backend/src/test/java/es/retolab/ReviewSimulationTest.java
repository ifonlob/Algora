package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

// R-604: simulador puro y determinista (sin BD ni reloj de pared) de carga y
// retención simulada bajo el modelo sintético memoria-sintetica-v1. Las
// propiedades se ejercitan sobre un barrido de semillas (estilo propiedad:
// determinismo, cotas y ninguna altera estado externo porque no hay acceso
// a BD); no se añade una librería PBT nueva sin decisión del usuario.
class ReviewSimulationTest {

    private static ReviewSimulation.Profile profile(long seed) {
        return new ReviewSimulation.Profile(seed, 40, 180, List.of(2, 7, 21), 0.90);
    }

    @Test
    void sameSeedProducesIdenticalResults() {
        var first = ReviewSimulation.compare(profile(42L));
        var second = ReviewSimulation.compare(profile(42L));
        assertThat(second).isEqualTo(first);
    }

    @Test
    void compareReturnsFixedBaselineFirstThenFsrs7() {
        var results = ReviewSimulation.compare(profile(42L));
        assertThat(results).hasSize(2);
        assertThat(results.get(0).policy()).isEqualTo(ReviewSimulation.Policy.FIXED_INTERVALS);
        assertThat(results.get(1).policy()).isEqualTo(ReviewSimulation.Policy.FSRS7);
        for (var result : results) {
            assertThat(result.totalReviews()).isPositive();
            assertThat(result.reviewsPerDay()).isPositive();
            assertThat(result.meanRetentionAtReview()).isBetween(0.0, 1.0);
            assertThat(result.meanRetentionAtHorizon()).isBetween(0.0, 1.0);
            assertThat(result.againRate()).isBetween(0.0, 1.0);
            assertThat(result.totalReviews()).isLessThanOrEqualTo(result.items() * result.horizonDays());
            assertThat(result.reviewsPerDay())
                    .isEqualTo((double) result.totalReviews() / result.horizonDays());
        }
    }

    @Test
    void fixedPolicyScheduleIsIndependentOfMemoryModel() {
        // Oráculo independiente: vencimientos 2, 9, 30, 51, ... (21 repetido).
        int perItem = 0;
        int day = 0;
        var intervals = List.of(2, 7, 21);
        for (int index = 0; ; index++) {
            day += intervals.get(Math.min(index, intervals.size() - 1));
            if (day > 180) break;
            perItem++;
        }
        var fixed = ReviewSimulation.simulate(profile(7L), ReviewSimulation.Policy.FIXED_INTERVALS);
        assertThat(fixed.totalReviews()).isEqualTo(perItem * 40);
    }

    @Test
    void invariantsHoldAcrossSeeds() {
        for (long seed = 1; seed <= 10; seed++) {
            for (var result : ReviewSimulation.compare(profile(seed))) {
                assertThat(result.meanRetentionAtReview())
                        .as("retention at review seed=%d policy=%s", seed, result.policy())
                        .isBetween(0.0, 1.0);
                assertThat(result.meanRetentionAtHorizon()).isBetween(0.0, 1.0);
                assertThat(result.againCount())
                        .isBetween(0, result.totalReviews());
                assertThat(result.againRate()).isEqualTo(
                        result.totalReviews() == 0 ? 0.0
                                : (double) result.againCount() / result.totalReviews());
            }
            assertThat(ReviewSimulation.compare(profile(seed)))
                    .isEqualTo(ReviewSimulation.compare(profile(seed)));
        }
    }

    @Test
    void invalidProfilesAreRejected() {
        assertThatThrownBy(() -> new ReviewSimulation.Profile(1L, 0, 180, List.of(2), 0.9))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ReviewSimulation.Profile(1L, 1, 0, List.of(2), 0.9))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ReviewSimulation.Profile(1L, 1, 10, List.of(), 0.9))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ReviewSimulation.Profile(1L, 1, 10, List.of(0), 0.9))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ReviewSimulation.Profile(1L, 1, 10, List.of(2), 1.0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ReviewSimulation.Profile(1L, 1, 10, List.of(2), Double.NaN))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
