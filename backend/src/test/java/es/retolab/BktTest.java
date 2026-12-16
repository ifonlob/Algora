package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.offset;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Propiedades del núcleo BKT puro (R-602). El vector sintético
 * (L0,T,G,S)=(0.30,0.15,0.20,0.10) es el de docs/learning-engine.md:
 * valores de prueba, NO parámetros calibrados.
 */
class BktTest {

    private static final Bkt.Params SYNTHETIC = new Bkt.Params(0.30, 0.15, 0.20, 0.10);

    @Test
    void referenceVectorIsExact() {
        assertThat(Bkt.predict(SYNTHETIC, 0.30)).isCloseTo(0.41, offset(1e-12));
        assertThat(Bkt.update(SYNTHETIC, 0.30, true)).isCloseTo(0.7097560975609756, offset(1e-9));
        assertThat(Bkt.update(SYNTHETIC, 0.30, true)).isCloseTo(0.709756, offset(1e-6));
        assertThat(Bkt.update(SYNTHETIC, 0.30, false)).isCloseTo(0.19322033898305085, offset(1e-9));
        assertThat(Bkt.update(SYNTHETIC, 0.30, false)).isCloseTo(0.193220, offset(1e-6));
        // La política versionada por defecto es ese mismo vector sintético sin calibrar.
        assertThat(Bkt.SYNTHETIC_V1).isEqualTo(SYNTHETIC);
        assertThat(Bkt.VERSION).isEqualTo("bkt-v1");
    }

    @Test
    void paramsRejectNonFiniteOrOutOfRange() {
        double[] invalid = {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -0.01, 1.01};
        for (double value : invalid) {
            assertThatIllegalArgumentException().isThrownBy(() -> new Bkt.Params(value, 0.15, 0.20, 0.10));
            assertThatIllegalArgumentException().isThrownBy(() -> new Bkt.Params(0.30, value, 0.20, 0.10));
            assertThatIllegalArgumentException().isThrownBy(() -> new Bkt.Params(0.30, 0.15, value, 0.10));
            assertThatIllegalArgumentException().isThrownBy(() -> new Bkt.Params(0.30, 0.15, 0.20, value));
        }
        // Los extremos 0 y 1 sí son construibles; la probabilidad cero se rechaza al actualizar.
        assertThat(new Bkt.Params(0.0, 0.0, 0.0, 0.0).guess()).isZero();
        assertThat(new Bkt.Params(1.0, 1.0, 1.0, 1.0).slip()).isOne();
    }

    @Test
    void updateRejectsZeroProbabilityAndInvalidMastery() {
        // p=0 con acierto y G=0: denominador p(1-S)+(1-p)G = 0.
        assertThatIllegalArgumentException().isThrownBy(
                () -> Bkt.update(new Bkt.Params(0.0, 0.15, 0.0, 0.10), 0.0, true));
        // p=1 con fallo y S=0: denominador pS+(1-p)(1-G) = 0.
        assertThatIllegalArgumentException().isThrownBy(
                () -> Bkt.update(new Bkt.Params(1.0, 0.15, 0.20, 0.0), 1.0, false));
        for (double p : new double[] {Double.NaN, Double.POSITIVE_INFINITY, -0.01, 1.01}) {
            assertThatIllegalArgumentException().isThrownBy(() -> Bkt.update(SYNTHETIC, p, true));
            assertThatIllegalArgumentException().isThrownBy(() -> Bkt.predict(SYNTHETIC, p));
        }
    }

    @Test
    void boundaryMasteriesWithExtremeParamsAreDefinedOrRejected() {
        // p=0 con acierto y G>0: q=0/(0+G)=0 ⇒ posterior = T.
        assertThat(Bkt.update(new Bkt.Params(0.30, 0.15, 0.20, 0.10), 0.0, true)).isCloseTo(0.15, offset(1e-12));
        assertThat(Bkt.update(new Bkt.Params(0.30, 0.0, 0.20, 0.10), 0.0, true)).isZero();
        // p=0 con fallo y G<1: q=0 ⇒ posterior = T (S no interviene en el numerador).
        assertThat(Bkt.update(new Bkt.Params(0.30, 0.15, 0.20, 0.10), 0.0, false)).isCloseTo(0.15, offset(1e-12));
        // p=0 con fallo y G=1: denominador (1-p)(1-G)=0 ⇒ probabilidad cero, rechazado.
        assertThatIllegalArgumentException().isThrownBy(
                () -> Bkt.update(new Bkt.Params(0.30, 0.15, 1.0, 0.10), 0.0, false));
        // p=1 con fallo y S>0: q=S/S=1 ⇒ posterior 1, con cualquier T.
        assertThat(Bkt.update(new Bkt.Params(0.30, 0.15, 0.20, 0.10), 1.0, false)).isOne();
        assertThat(Bkt.update(new Bkt.Params(0.30, 0.0, 0.20, 0.01), 1.0, false)).isOne();
        // p=1 con acierto y S<1: q=(1-S)/(1-S)=1 ⇒ posterior 1.
        assertThat(Bkt.update(new Bkt.Params(0.30, 0.15, 0.20, 0.10), 1.0, true)).isOne();
        // p=1 con acierto y S=1: denominador p(1-S)=0 ⇒ rechazado.
        assertThatIllegalArgumentException().isThrownBy(
                () -> Bkt.update(new Bkt.Params(0.30, 0.15, 0.20, 1.0), 1.0, true));
        // Predicción en los bordes: p=0 ⇒ G; p=1 ⇒ 1-S.
        assertThat(Bkt.predict(SYNTHETIC, 0.0)).isCloseTo(0.20, offset(1e-12));
        assertThat(Bkt.predict(SYNTHETIC, 1.0)).isCloseTo(0.90, offset(1e-12));
    }

    @Test
    void subnormalPositiveMassesUseExactBinaryOracles() {
        double min = Double.MIN_VALUE;
        // p=MIN, T=0, G=1, S=0.5, fallo: a=S=1/2, b=1-G=0; num=p/2>0 exacto, q=1 ⇒ 1.0.
        // En double, MIN*0.5 redondea a 0 y el denominador parecería cero.
        assertThat(Bkt.update(new Bkt.Params(0.30, 0.0, 1.0, 0.5), min, false)).isEqualTo(1.0);
        // p=0 exacto en el mismo caso: probabilidad cero exacta, se rechaza.
        assertThatIllegalArgumentException().isThrownBy(
                () -> Bkt.update(new Bkt.Params(0.30, 0.0, 1.0, 0.5), 0.0, false));
        // p=3/4, T=1/4, G=MIN, S=1, acierto: a=1-S=0, b=MIN; q=0/(MIN/4)=0 ⇒ p'=T=1/4.
        // En double, (1-p)*G = MIN/4 redondea a 0. Con G=0 exacto sí se rechaza.
        assertThat(Bkt.update(new Bkt.Params(0.30, 0.25, min, 1.0), 0.75, true)).isEqualTo(0.25);
        assertThatIllegalArgumentException().isThrownBy(
                () -> Bkt.update(new Bkt.Params(0.30, 0.25, 0.0, 1.0), 0.75, true));
        // p=j*MIN, T=0, G=S=1/2: a=b=1/2 en acierto y en fallo ⇒ q=p y p'=p exactamente.
        for (int j : new int[] {1, 2, 3, 5, 7}) {
            double p = j * min;
            var params = new Bkt.Params(0.30, 0.0, 0.5, 0.5);
            assertThat(Bkt.update(params, p, true)).isEqualTo(p);
            assertThat(Bkt.update(params, p, false)).isEqualTo(p);
        }
    }

    @Test
    void subnormalSweepJ1To64KeepsExactIdentity() {
        var params = new Bkt.Params(0.30, 0.0, 0.5, 0.5);
        for (int j = 1; j <= 64; j++) {
            double p = j * Double.MIN_VALUE;
            assertThat(Bkt.update(params, p, true)).isEqualTo(p);
            assertThat(Bkt.update(params, p, false)).isEqualTo(p);
        }
    }

    @Test
    void replayShortPrefixesMatchExactOraclesAndEmptyIsEmpty() {
        assertThat(Bkt.replay(SYNTHETIC, List.of())).isEmpty();
        var collapsing = new Bkt.Params(Double.MIN_VALUE, 0.0, 1.0, 0.5);
        assertThat(Bkt.replay(collapsing, List.of(false))).containsExactly(1.0);
        assertThat(Bkt.replay(collapsing, List.of(false, true))).containsExactly(1.0, 1.0);
        var identity = new Bkt.Params(Double.MIN_VALUE, 0.0, 0.5, 0.5);
        assertThat(Bkt.replay(identity, List.of(true, false, true)))
                .containsExactly(Double.MIN_VALUE, Double.MIN_VALUE, Double.MIN_VALUE);
        var toTransition = new Bkt.Params(0.75, 0.25, Double.MIN_VALUE, 1.0);
        assertThat(Bkt.replay(toTransition, List.of(true))).containsExactly(0.25);
        assertThat(Bkt.replay(toTransition, List.of(true, true))).containsExactly(0.25, 0.25);
    }

    @Test
    void replayIsDeterministicAndDoesNotMutateInput() {
        var outcomes = new ArrayList<>(List.of(true, false, true, true, false, true));
        var first = Bkt.replay(SYNTHETIC, outcomes);
        var second = Bkt.replay(SYNTHETIC, List.copyOf(outcomes));
        assertThat(first).isEqualTo(second);
        assertThat(first).hasSize(outcomes.size());
        assertThat(outcomes).containsExactly(true, false, true, true, false, true);
        assertThat(Bkt.replay(SYNTHETIC, List.of())).isEmpty();
    }

    @Test
    void orderMattersExceptTrivialTransitionFreeCase() {
        var correctFirst = Bkt.replay(SYNTHETIC, List.of(true, false)).getLast();
        var failureFirst = Bkt.replay(SYNTHETIC, List.of(false, true)).getLast();
        assertThat(correctFirst).isNotCloseTo(failureFirst, offset(1e-9));

        // Con T=0 no hay transición y las actualizaciones son multiplicativas en odds:
        // permutar acierto/fallo produce el mismo estado (caso trivial demostrado).
        var noTransition = new Bkt.Params(0.30, 0.0, 0.20, 0.10);
        var a = Bkt.replay(noTransition, List.of(true, false, true)).getLast();
        var b = Bkt.replay(noTransition, List.of(true, true, false)).getLast();
        assertThat(a).isCloseTo(b, offset(1e-12));
        var c = Bkt.replay(noTransition, List.of(false, true, true)).getLast();
        assertThat(a).isCloseTo(c, offset(1e-12));
    }

    @Test
    void anySequenceStaysInRangeAndPredictionInRange() {
        var random = new Random(60220261211L);
        int executed = 0;
        for (int trial = 0; trial < 3000; trial++) {
            var params = new Bkt.Params(random.nextDouble(), random.nextDouble(),
                    random.nextDouble(), random.nextDouble());
            int length = random.nextInt(25);
            var outcomes = new ArrayList<Boolean>();
            for (int i = 0; i < length; i++) outcomes.add(random.nextBoolean());
            List<Double> states;
            try {
                states = Bkt.replay(params, outcomes);
            } catch (IllegalArgumentException rejected) {
                continue; // probabilidad cero en algún paso: resultado rechazado, no un estado
            }
            executed++;
            double mastery = params.initialMastery();
            assertThat(Bkt.predict(params, mastery)).isBetween(0.0, 1.0);
            for (double state : states) {
                assertThat(state).isBetween(0.0, 1.0);
                assertThat(Bkt.predict(params, state)).isBetween(0.0, 1.0);
            }
        }
        assertThat(executed).isGreaterThan(1000);
    }

    @Test
    void correctOnlySequenceIsNonDecreasingWhenGuessPlusSlipAtMostOne() {
        // Con G+S<=1 un acierto es evidencia a favor de saber (1-S>=G ⇒ q>=p) y la
        // transición solo suma: el mastery nunca decrece paso a paso.
        int executed = 0;
        for (double l0 : new double[] {0.0, 0.1, 0.3, 0.5, 0.9, 1.0}) {
            for (double t : new double[] {0.0, 0.05, 0.15, 0.3}) {
                for (double g : new double[] {0.0, 0.1, 0.2, 0.4}) {
                    for (double s : new double[] {0.0, 0.1, 0.2, 0.3}) {
                        if (g + s > 1.0) continue;
                        var params = new Bkt.Params(l0, t, g, s);
                        List<Double> states;
                        try {
                            states = Bkt.replay(params, List.of(true, true, true, true, true, true,
                                    true, true, true, true, true, true));
                        } catch (IllegalArgumentException rejected) {
                            continue;
                        }
                        executed++;
                        double previous = l0;
                        for (double state : states) {
                            assertThat(state).isGreaterThanOrEqualTo(previous - 1e-12);
                            previous = state;
                        }
                    }
                }
            }
        }
        assertThat(executed).isGreaterThan(50);
    }

    @Test
    void failureOnlySequenceIsNonIncreasingOnceFirstStepDecreases() {
        // La actualización tras fallo, f(p)=q+(1-q)T, es monótona no decreciente en p;
        // si el primer paso no sube (f(L0)<=L0), la iteración es no creciente. Con T grande
        // y L0 pequeño el aprendizaje por transición puede subir el primer paso: ese
        // subconjunto se excluye aquí de forma explícita y se cuenta lo ejecutado.
        int executed = 0;
        for (double l0 : new double[] {0.1, 0.3, 0.5, 0.7, 0.9}) {
            for (double t : new double[] {0.0, 0.05, 0.15, 0.3}) {
                for (double g : new double[] {0.0, 0.1, 0.2, 0.4}) {
                    for (double s : new double[] {0.0, 0.1, 0.2, 0.3}) {
                        var params = new Bkt.Params(l0, t, g, s);
                        double first;
                        try {
                            first = Bkt.update(params, l0, false);
                        } catch (IllegalArgumentException rejected) {
                            continue;
                        }
                        if (first > l0) continue;
                        List<Double> states;
                        try {
                            states = Bkt.replay(params, List.of(false, false, false, false, false, false,
                                    false, false, false, false, false, false));
                        } catch (IllegalArgumentException rejected) {
                            continue;
                        }
                        executed++;
                        double previous = l0;
                        for (double state : states) {
                            assertThat(state).isLessThanOrEqualTo(previous + 1e-12);
                            previous = state;
                        }
                    }
                }
            }
        }
        assertThat(executed).isGreaterThan(20);

        // Y con los parámetros sintéticos v1 el descenso se cumple desde el primer paso.
        var states = Bkt.replay(SYNTHETIC, List.of(false, false, false, false, false));
        double previous = SYNTHETIC.initialMastery();
        for (double state : states) {
            assertThat(state).isLessThan(previous);
            previous = state;
        }
    }
}
