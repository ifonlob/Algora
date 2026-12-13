package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.Test;

// R-604/R-605: núcleo FSRS-7 puro transcrito de fsrs-rs v7.0.0 (BSD-3-Clause),
// src/model_v7.rs + src/inference_v7.rs (DEFAULT_PARAMETERS) +
// src/parameter_clipper_v7.rs, fijado en la etiqueta v7.0.0.
// Vectores de referencia:
/// - Propiedades de los tests ascendentes en inference_v7.rs:
///   test_fsrs7_retrievability_does_not_depend_on_w20 y
///   test_s90_fsrs7_hits_90_retrievability (estado (10, 5, 8)).
/// - Valores numéricos derivados de una transcripción independiente en
///   doble precisión de las mismas fórmulas (el entorno carece de cargo/
///   rustc para ejecutar el binario f32 ascendente; la paridad binaria f32
///   queda para R-605). Tolerancias holgadas para doble vs f32.
class Fsrs7Test {

    private static final Fsrs7 DEFAULT = Fsrs7.defaults();
    private static final Fsrs7.State STATE = new Fsrs7.State(10.0, 5.0, 8.0);

    @Test
    void defaultParametersAreTheVersioned34() {
        assertThat(DEFAULT.parameters()).hasSize(34);
        assertThat(DEFAULT.parameters()[0]).isCloseTo(0.1104, within(1e-12));
        assertThat(DEFAULT.parameters()[3]).isCloseTo(11.7841, within(1e-12));
        assertThat(DEFAULT.parameters()[33]).isCloseTo(0.3048, within(1e-12));
    }

    @Test
    void initStatesMatchReferenceDerivation() {
        assertState(DEFAULT.initState(1), 0.1104, 6.1686, 0.08832);
        assertState(DEFAULT.initState(2), 2.2395, 5.261278312731786, 1.7916);
        assertState(DEFAULT.initState(3), 3.9221, 3.5307239812763354, 3.13768);
        assertState(DEFAULT.initState(4), 11.7841, 1.0, 9.42728);
    }

    @Test
    void forgettingCurveMatchesReferenceDerivation() {
        assertThat(DEFAULT.retrievability(STATE, 0.0)).isCloseTo(0.99999, within(1e-9));
        assertThat(DEFAULT.retrievability(STATE, 1.0)).isCloseTo(0.9586187160, within(1e-6));
        assertThat(DEFAULT.retrievability(STATE, 5.0)).isCloseTo(0.9318139758, within(1e-6));
        assertThat(DEFAULT.retrievability(STATE, 10.0)).isCloseTo(0.9096256493, within(1e-6));
        assertThat(DEFAULT.retrievability(STATE, 30.0)).isCloseTo(0.8594100906, within(1e-6));
    }

    @Test
    void retrievabilityDoesNotDependOnW20() {
        // Vector ascendente: test_fsrs7_retrievability_does_not_depend_on_w20.
        var state = new Fsrs7.State(12.0, 5.0, 9.6);
        var paramsA = DEFAULT.parameters().clone();
        var paramsB = DEFAULT.parameters().clone();
        paramsA[20] = 0.001;
        paramsB[20] = 5.0;
        assertThat(new Fsrs7(paramsA).retrievability(state, 10.0))
                .isCloseTo(new Fsrs7(paramsB).retrievability(state, 10.0), within(1e-9));
    }

    @Test
    void s90Hits90PercentRetrievability() {
        // Vector ascendente: test_s90_fsrs7_hits_90_retrievability.
        double interval = DEFAULT.intervalAtRetention(STATE, 0.90);
        assertThat(interval).isCloseTo(12.7508019449, within(0.01));
        assertThat(DEFAULT.retrievability(STATE, interval)).isCloseTo(0.90, within(1e-3));
        assertThat(DEFAULT.intervalAtRetention(STATE, 0.95))
                .isLessThan(DEFAULT.intervalAtRetention(STATE, 0.90));
        assertThat(DEFAULT.intervalAtRetention(STATE, 0.90))
                .isLessThan(DEFAULT.intervalAtRetention(STATE, 0.80));
    }

    @Test
    void nextStatesMatchReferenceDerivation() {
        assertState(DEFAULT.nextState(STATE, 10.0, 1), 2.4302508903846403, 9.040042041927302, 0.41938694089516637);
        assertState(DEFAULT.nextState(STATE, 10.0, 2), 18.252714309256813, 6.976685001738954, 120.51947198035326);
        assertState(DEFAULT.nextState(STATE, 10.0, 3), 22.898897013530494, 4.952300001738954, 190.6021940609433);
        assertState(DEFAULT.nextState(STATE, 10.0, 4), 22.898897013530494, 2.927915001738954, 206.4703247248393);
    }

    @Test
    void againReducesSlowStabilityAgainstGood() {
        assertThat(DEFAULT.nextState(STATE, 10.0, 1).stability())
                .isLessThan(DEFAULT.nextState(STATE, 10.0, 3).stability());
    }

    @Test
    void invalidInputsAreRejected() {
        assertThatThrownBy(() -> DEFAULT.initState(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DEFAULT.initState(5)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DEFAULT.nextState(STATE, 1.0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DEFAULT.retrievability(STATE, Double.NaN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Fsrs7(new double[33])).isInstanceOf(IllegalArgumentException.class);
        var bad = DEFAULT.parameters().clone();
        bad[0] = Double.NaN;
        assertThatThrownBy(() -> new Fsrs7(bad)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DEFAULT.intervalAtRetention(STATE, Double.POSITIVE_INFINITY))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static void assertState(Fsrs7.State state, double stability, double difficulty, double fast) {
        assertThat(state.stability()).isCloseTo(stability, within(Math.max(1e-6, stability * 1e-6)));
        assertThat(state.difficulty()).isCloseTo(difficulty, within(1e-6));
        assertThat(state.stabilityFast()).isCloseTo(fast, within(Math.max(1e-6, fast * 1e-6)));
    }
}
