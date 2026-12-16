package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.offset;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Propiedades del núcleo Elo puro (R-608, política elo-v1). Los parámetros
 * por defecto (K=32, rating inicial 1200, anclas 800/1000/1200/1400/1600)
 * son hipótesis iniciales SIN CALIBRAR: no hay datos poblacionales en un
 * uso monousuario.
 */
class EloTest {

    private static final Map<Integer, Double> ANCHORS =
            Map.of(1, 800.0, 2, 1000.0, 3, 1200.0, 4, 1400.0, 5, 1600.0);

    @Test
    void defaultParamsAreTheDocumentedUncalibratedHypothesis() {
        assertThat(Elo.VERSION).isEqualTo("elo-v1");
        assertThat(Elo.INITIAL_V1.initialRating()).isEqualTo(1200.0);
        assertThat(Elo.INITIAL_V1.k()).isEqualTo(32.0);
        assertThat(Elo.INITIAL_V1.difficultyByLevel()).isEqualTo(ANCHORS);
        for (int level = 1; level <= 5; level++) {
            assertThat(Elo.INITIAL_V1.difficultyForLevel(level)).isEqualTo(ANCHORS.get(level));
        }
        // El nivel 3 está anclado en el rating inicial: primer acierto ⇒ +K/2.
        assertThatIllegalArgumentException().isThrownBy(() -> Elo.INITIAL_V1.difficultyForLevel(0));
        assertThatIllegalArgumentException().isThrownBy(() -> Elo.INITIAL_V1.difficultyForLevel(6));
    }

    @Test
    void paramsRejectInvalidValues() {
        assertThatIllegalArgumentException().isThrownBy(() -> new Elo.Params(Double.NaN, 32.0, ANCHORS));
        assertThatIllegalArgumentException().isThrownBy(() -> new Elo.Params(Double.POSITIVE_INFINITY, 32.0, ANCHORS));
        for (double k : new double[] {0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY}) {
            assertThatIllegalArgumentException().isThrownBy(() -> new Elo.Params(1200.0, k, ANCHORS));
        }
        assertThatIllegalArgumentException().isThrownBy(() -> new Elo.Params(1200.0, 32.0, null));
        // Falta el nivel 5 y sobra un nivel 6: el mapa debe cubrir exactamente 1..5.
        assertThatIllegalArgumentException().isThrownBy(() -> new Elo.Params(1200.0, 32.0,
                Map.of(1, 800.0, 2, 1000.0, 3, 1200.0, 4, 1400.0)));
        assertThatIllegalArgumentException().isThrownBy(() -> new Elo.Params(1200.0, 32.0,
                Map.of(1, 800.0, 2, 1000.0, 3, 1200.0, 4, 1400.0, 5, 1600.0, 6, 1800.0)));
        assertThatIllegalArgumentException().isThrownBy(() -> new Elo.Params(1200.0, 32.0,
                Map.of(1, 800.0, 2, 1000.0, 3, 1200.0, 4, 1400.0, 5, Double.NaN)));
        assertThatIllegalArgumentException().isThrownBy(() -> new Elo.Params(1200.0, 32.0,
                Map.of(1, 800.0, 2, 1000.0, 3, 1200.0, 4, 1400.0, 5, Double.POSITIVE_INFINITY)));
    }

    @Test
    void referenceVectorEqualRatingAndDifficulty() {
        assertThat(Elo.expected(1200.0, 1200.0)).isEqualTo(0.5);
        assertThat(Elo.expected(-350.0, -350.0)).isEqualTo(0.5);
        // Victoria con R=D suma K/2; derrota con R=D resta K/2.
        assertThat(Elo.update(Elo.INITIAL_V1, 1200.0, 1200.0, 1)).isEqualTo(1216.0);
        assertThat(Elo.update(Elo.INITIAL_V1, 1200.0, 1200.0, 0)).isEqualTo(1184.0);
        var custom = new Elo.Params(1000.0, 20.0, ANCHORS);
        assertThat(Elo.update(custom, 1000.0, 1000.0, 1)).isEqualTo(1010.0);
    }

    @Test
    void expectedMatchesClassicFormulaAndSymmetry() {
        // D−R=400 ⇒ E=1/(1+10)=1/11; D−R=−400 ⇒ E=10/11.
        assertThat(Elo.expected(1200.0, 1600.0)).isCloseTo(1.0 / 11.0, offset(1e-12));
        assertThat(Elo.expected(1600.0, 1200.0)).isCloseTo(10.0 / 11.0, offset(1e-12));
        // D−R=200 ⇒ E=1/(1+√10).
        assertThat(Elo.expected(1200.0, 1400.0)).isCloseTo(1.0 / (1.0 + Math.sqrt(10.0)), offset(1e-12));

        var random = new Random(60820261211L);
        for (int trial = 0; trial < 2000; trial++) {
            double rating = 1200.0 + (random.nextDouble() - 0.5) * 4000.0;
            double difficulty = 1200.0 + (random.nextDouble() - 0.5) * 4000.0;
            double expected = Elo.expected(rating, difficulty);
            assertThat(expected).isBetween(0.0, 1.0);
            // Simetría: E(R,D)+E(D,R)=1 (con inputs no saturados).
            assertThat(expected + Elo.expected(difficulty, rating)).isCloseTo(1.0, offset(1e-12));
        }
    }

    @Test
    void expectedIsMonotoneInRatingAndDifficulty() {
        var random = new Random(60811L);
        int checked = 0;
        for (int trial = 0; trial < 2000; trial++) {
            double rating = 1200.0 + (random.nextDouble() - 0.5) * 2000.0;
            double low = 1200.0 + (random.nextDouble() - 0.5) * 2000.0;
            double gap = 1.0 + random.nextDouble() * 500.0;
            double high = low + gap;
            // Subir la dificultad baja la esperanza; subir el rating la sube.
            assertThat(Elo.expected(rating, high)).isLessThan(Elo.expected(rating, low));
            assertThat(Elo.expected(rating + gap, low)).isGreaterThan(Elo.expected(rating, low));
            checked++;
        }
        assertThat(checked).isEqualTo(2000);
    }

    @Test
    void extremeFiniteDifferencesSaturateInsideUnitInterval() {
        // Comportamiento documentado: con diferencia finita extrema el
        // resultado satura a 0 o 1 en double (la esperanza matemática
        // estaría en (0,1), pero no es representable), nunca fuera de [0,1].
        assertThat(Elo.expected(1200.0, 1200.0 + 1_000_000.0)).isZero();
        assertThat(Elo.expected(1200.0, 1200.0 - 1_000_000.0)).isOne();
        assertThat(Elo.expected(Double.MAX_VALUE, -Double.MAX_VALUE)).isOne();
        assertThat(Elo.expected(-Double.MAX_VALUE, Double.MAX_VALUE)).isZero();
        assertThat(Elo.expected(0.0, Double.MAX_VALUE)).isBetween(0.0, 1.0);
        assertThat(Elo.expected(0.0, -Double.MAX_VALUE)).isBetween(0.0, 1.0);
    }

    @Test
    void expectedAndUpdateRejectNonFiniteInputsAndInvalidScores() {
        for (double bad : new double[] {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            assertThatIllegalArgumentException().isThrownBy(() -> Elo.expected(bad, 1200.0));
            assertThatIllegalArgumentException().isThrownBy(() -> Elo.expected(1200.0, bad));
            assertThatIllegalArgumentException().isThrownBy(() -> Elo.update(Elo.INITIAL_V1, bad, 1200.0, 1));
            assertThatIllegalArgumentException().isThrownBy(() -> Elo.update(Elo.INITIAL_V1, 1200.0, bad, 1));
        }
        // S solo admite {0,1}: un fallo de compilación nunca es un S=0 encubierto
        // ni un valor intermedio es un resultado Elo.
        for (int score : new int[] {-1, 2, 100, Integer.MIN_VALUE}) {
            assertThatIllegalArgumentException().isThrownBy(() -> Elo.update(Elo.INITIAL_V1, 1200.0, 1200.0, score));
            assertThatIllegalArgumentException().isThrownBy(
                    () -> Elo.replay(Elo.INITIAL_V1, List.of(new Elo.Event(1200.0, score))));
        }
    }

    @Test
    void updateRejectsNonFiniteResultAtOverflowBoundary() {
        double max = Double.MAX_VALUE;
        double pow971 = Math.scalb(1.0, 971); // 2^971 exacto; ulp(MAX)=2^971
        // Oráculo: con R=D, E=1/2. S=1 suma K/2; S=0 resta K/2.
        assertThat(Elo.expected(max, max)).isEqualTo(0.5);
        assertThat(Elo.expected(-max, -max)).isEqualTo(0.5);
        // K=2^971 ⇒ MAX + 2^970 es el punto medio exacto y desborda a Infinity: rechaza.
        var kMax = new Elo.Params(max, pow971, ANCHORS);
        assertThatIllegalArgumentException().isThrownBy(() -> Elo.update(kMax, max, max, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> Elo.replay(kMax, List.of(new Elo.Event(max, 1))));
        // K=nextDown(2^971) ⇒ la suma queda por debajo del punto medio: exactamente MAX.
        var kJustBelow = new Elo.Params(max, Math.nextDown(pow971), ANCHORS);
        assertThat(Elo.update(kJustBelow, max, max, 1)).isEqualTo(max);
        assertThat(Elo.replay(kJustBelow, List.of(new Elo.Event(max, 1)))).containsExactly(max);
        // Espejos negativos.
        var kMaxNeg = new Elo.Params(-max, pow971, ANCHORS);
        assertThatIllegalArgumentException().isThrownBy(() -> Elo.update(kMaxNeg, -max, -max, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> Elo.replay(kMaxNeg, List.of(new Elo.Event(-max, 0))));
        var kJustBelowNeg = new Elo.Params(-max, Math.nextDown(pow971), ANCHORS);
        assertThat(Elo.update(kJustBelowNeg, -max, -max, 0)).isEqualTo(-max);
        assertThat(Elo.replay(kJustBelowNeg, List.of(new Elo.Event(-max, 0)))).containsExactly(-max);
    }

    @Test
    void updateOverflowBoundaryNeighboursOfPow971() {
        double max = Double.MAX_VALUE;
        double pow971 = Math.scalb(1.0, 971);
        // Vecinos de 2^971: rechaza si y solo si K>=2^971 (el delta llega al punto medio o lo supera).
        double[] candidates = {
                Math.nextDown(Math.nextDown(pow971)),
                Math.nextDown(pow971),
                pow971,
                Math.nextUp(pow971),
                Math.nextUp(Math.nextUp(pow971)),
        };
        boolean[] rejects = {false, false, true, true, true};
        for (int i = 0; i < candidates.length; i++) {
            var pos = new Elo.Params(max, candidates[i], ANCHORS);
            var neg = new Elo.Params(-max, candidates[i], ANCHORS);
            if (rejects[i]) {
                assertThatIllegalArgumentException().isThrownBy(() -> Elo.update(pos, max, max, 1));
                assertThatIllegalArgumentException().isThrownBy(() -> Elo.update(neg, -max, -max, 0));
            } else {
                assertThat(Elo.update(pos, max, max, 1)).isEqualTo(max);
                assertThat(Elo.update(neg, -max, -max, 0)).isEqualTo(-max);
            }
        }
    }

    @Test
    void updateStepsAreStrictlyBoundedByKForNonSaturatedInputs() {
        var random = new Random(60822L);
        for (int trial = 0; trial < 3000; trial++) {
            double k = 1.0 + random.nextDouble() * 64.0;
            var params = new Elo.Params(1200.0, k, ANCHORS);
            double rating = 1200.0 + (random.nextDouble() - 0.5) * 2000.0;
            double difficulty = 1200.0 + (random.nextDouble() - 0.5) * 2000.0;
            double won = Elo.update(params, rating, difficulty, 1);
            assertThat(won).isGreaterThan(rating);
            assertThat(won - rating).isLessThan(k);
            double lost = Elo.update(params, rating, difficulty, 0);
            assertThat(lost).isLessThan(rating);
            assertThat(rating - lost).isLessThan(k);
            // Ganar y perder ante el mismo D se reparten en torno al rating:
            // (R+K(1−E)) + (R−KE) = 2R+K(1−2E); con E simétrico, la suma de
            // deltas es K(1−2E), verificada abajo contra el oráculo clásico.
            double classicE = 1.0 / (1.0 + Math.pow(10.0, (difficulty - rating) / 400.0));
            assertThat(won).isCloseTo(rating + k * (1.0 - classicE), offset(1e-9));
            assertThat(lost).isCloseTo(rating - k * classicE, offset(1e-9));
        }
    }

    @Test
    void replayIsDeterministicAndDoesNotMutateInput() {
        var events = new ArrayList<>(List.of(
                new Elo.Event(800.0, 1), new Elo.Event(1600.0, 0), new Elo.Event(1200.0, 1)));
        var first = Elo.replay(Elo.INITIAL_V1, events);
        var second = Elo.replay(Elo.INITIAL_V1, List.copyOf(events));
        assertThat(first).isEqualTo(second);
        assertThat(first).hasSize(events.size());
        assertThat(events).containsExactly(new Elo.Event(800.0, 1), new Elo.Event(1600.0, 0),
                new Elo.Event(1200.0, 1));
        assertThat(Elo.replay(Elo.INITIAL_V1, List.of())).isEmpty();
        // Oráculo independiente: aritmética clásica paso a paso.
        double rating = 1200.0;
        var expectedSeries = new ArrayList<Double>();
        for (var event : events) {
            double e = 1.0 / (1.0 + Math.pow(10.0, (event.difficulty() - rating) / 400.0));
            rating = rating + 32.0 * (event.score() - e);
            expectedSeries.add(rating);
        }
        assertThat(first).isEqualTo(expectedSeries);
    }

    @Test
    void replayOrderMattersWhenDifficultiesDiffer() {
        var winEasyFirst = Elo.replay(Elo.INITIAL_V1,
                List.of(new Elo.Event(800.0, 1), new Elo.Event(1600.0, 0))).getLast();
        var loseHardFirst = Elo.replay(Elo.INITIAL_V1,
                List.of(new Elo.Event(1600.0, 0), new Elo.Event(800.0, 1))).getLast();
        assertThat(winEasyFirst).isNotCloseTo(loseHardFirst, offset(1e-6));
    }

    @Test
    void randomReplayStaysFiniteWithBoundedSteps() {
        var random = new Random(60833L);
        for (int trial = 0; trial < 500; trial++) {
            var events = new ArrayList<Elo.Event>();
            int length = random.nextInt(30);
            for (int i = 0; i < length; i++) {
                events.add(new Elo.Event(600.0 + random.nextDouble() * 1200.0, random.nextInt(2)));
            }
            var states = Elo.replay(Elo.INITIAL_V1, events);
            assertThat(states).hasSize(length);
            double previous = Elo.INITIAL_V1.initialRating();
            for (double state : states) {
                assertThat(state).isFinite();
                assertThat(Math.abs(state - previous)).isLessThanOrEqualTo(Elo.INITIAL_V1.k() + 1e-12);
                previous = state;
            }
        }
    }

    @Test
    void hypothesisBandIsInclusiveAndRejectsInvalidExpected() {
        assertThat(Elo.inHypothesisBand(0.60)).isTrue();
        assertThat(Elo.inHypothesisBand(0.70)).isTrue();
        assertThat(Elo.inHypothesisBand(0.80)).isTrue();
        assertThat(Elo.inHypothesisBand(0.599999)).isFalse();
        assertThat(Elo.inHypothesisBand(0.800001)).isFalse();
        assertThat(Elo.inHypothesisBand(0.0)).isFalse();
        assertThat(Elo.inHypothesisBand(1.0)).isFalse();
        assertThatIllegalArgumentException().isThrownBy(() -> Elo.inHypothesisBand(Double.NaN));
        assertThatIllegalArgumentException().isThrownBy(() -> Elo.inHypothesisBand(-0.01));
        assertThatIllegalArgumentException().isThrownBy(() -> Elo.inHypothesisBand(1.01));
        assertThat(Elo.BAND_MIN).isEqualTo(0.60);
        assertThat(Elo.BAND_MAX).isEqualTo(0.80);
    }
}
