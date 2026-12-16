package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.offset;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Evaluación comparada de BKT (R-603): horizonte de predicción previo al
 * intento (anti-fuga), métricas contra valores calculados a mano, bandas de
 * calibración con supresión por falta de soporte y cordura del generador
 * sintético determinista. Ningún número de aquí acredita validez real.
 */
class BktEvaluatorTest {

    private static final Bkt.Params PARAMS = Bkt.SYNTHETIC_V1;

    @Test
    void predictionIsRecordedBeforeObservingTheOutcome() {
        var scored = BktEvaluator.score(PARAMS, List.of(true, false, true));

        // Primera predicción: la del estado inicial, antes de ver el primer acierto.
        assertThat(scored.get(0).modelPrediction()).isCloseTo(0.41, offset(1e-12));
        // El oráculo con fuga predeciría el primer intento desde el estado posterior a él.
        double leakedFirst = Bkt.predict(PARAMS, Bkt.update(PARAMS, PARAMS.initialMastery(), true));
        assertThat(scored.get(0).modelPrediction()).isNotCloseTo(leakedFirst, offset(1e-9));
        // La predicción del segundo intento sí usa el primer resultado (ya quedó atrás).
        assertThat(scored.get(1).modelPrediction()).isCloseTo(leakedFirst, offset(1e-12));

        // Línea base: tasa histórica solo con observaciones anteriores (Laplace (1,1)):
        // antes del 1.º no hay historial ⇒ 1/2; tras un acierto ⇒ 2/3; tras acierto+fallo ⇒ 2/4.
        assertThat(scored.get(0).baselinePrediction()).isCloseTo(0.5, offset(1e-12));
        assertThat(scored.get(1).baselinePrediction()).isCloseTo(2.0 / 3.0, offset(1e-12));
        assertThat(scored.get(2).baselinePrediction()).isCloseTo(0.5, offset(1e-12));
    }

    @Test
    void metricsMatchHandCalculatedValues() {
        var scored = List.of(
                new BktEvaluator.Scored(0.2, 0.5, true),
                new BktEvaluator.Scored(0.4, 0.5, false),
                new BktEvaluator.Scored(0.6, 0.5, true),
                new BktEvaluator.Scored(0.9, 0.5, false));

        var metrics = BktEvaluator.metrics(scored);

        assertThat(metrics.n()).isEqualTo(4);
        assertThat(metrics.correct()).isEqualTo(2);
        // Brier modelo: ((0.2-1)^2 + 0.4^2 + (0.6-1)^2 + 0.9^2) / 4 = (0.64+0.16+0.16+0.81)/4.
        assertThat(metrics.brierModel()).isCloseTo(0.4425, offset(1e-12));
        // Log loss modelo: -(ln 0.2 + ln 0.6 + ln 0.6 + ln 0.1) / 4.
        double expectedLogLoss = -(Math.log(0.2) + Math.log(0.6) + Math.log(0.6) + Math.log(0.1)) / 4.0;
        assertThat(metrics.logLossModel()).isCloseTo(expectedLogLoss, offset(1e-12));
        // Línea base constante 0.5: Brier 0.25 y log loss ln 2 en cada observación.
        assertThat(metrics.brierBaseline()).isCloseTo(0.25, offset(1e-12));
        assertThat(metrics.logLossBaseline()).isCloseTo(Math.log(2.0), offset(1e-12));
    }

    @Test
    void bandsSuppressClaimsWithoutSupportButAlwaysPublishCounts() {
        var scored = new ArrayList<BktEvaluator.Scored>();
        for (int i = 0; i < 29; i++) {
            scored.add(new BktEvaluator.Scored(0.05, 0.5, i % 2 == 0));
        }
        for (int i = 0; i < 30; i++) {
            scored.add(new BktEvaluator.Scored(0.95, 0.5, i < 27));
        }

        var bands = BktEvaluator.bands(scored);

        assertThat(bands).hasSize(10);
        // Banda 0: n=29 < 30 ⇒ recuento visible, pero sin media ni tasa afirmadas.
        var low = bands.get(0);
        assertThat(low.n()).isEqualTo(29);
        assertThat(low.supported()).isFalse();
        assertThat(low.meanModelPrediction()).isNull();
        assertThat(low.observedRate()).isNull();
        // Banda vacía: n=0 publicado y también sin afirmación.
        var empty = bands.get(5);
        assertThat(empty.n()).isZero();
        assertThat(empty.supported()).isFalse();
        assertThat(empty.meanModelPrediction()).isNull();
        assertThat(empty.observedRate()).isNull();
        // Banda 9: n=30 ⇒ con soporte: media 0.95 y tasa observada 27/30.
        var high = bands.get(9);
        assertThat(high.n()).isEqualTo(30);
        assertThat(high.supported()).isTrue();
        assertThat(high.meanModelPrediction()).isCloseTo(0.95, offset(1e-12));
        assertThat(high.observedRate()).isCloseTo(27.0 / 30.0, offset(1e-12));
        // Borde superior: una predicción de 1.0 cae en la última banda, no en una undécima.
        var edge = BktEvaluator.bands(List.of(new BktEvaluator.Scored(1.0, 0.5, true),
                new BktEvaluator.Scored(0.0, 0.5, false)));
        assertThat(edge.get(9).n()).isEqualTo(1);
        assertThat(edge.get(0).n()).isEqualTo(1);
    }

    @Test
    void bandsOfSingleClassCohortAreNeverSupportedButKeepCounts() {
        // 80 aciertos: cohorte completa monocalse ⇒ ninguna banda supported,
        // sin media ni tasa publicadas, aunque la banda 9 tenga n=57.
        var allCorrect = new ArrayList<BktEvaluator.Scored>();
        for (int i = 0; i < 57; i++) allCorrect.add(new BktEvaluator.Scored(0.95, 0.5, true));
        for (int i = 0; i < 23; i++) allCorrect.add(new BktEvaluator.Scored(0.85, 0.5, true));
        var bands = BktEvaluator.bands(allCorrect);
        var high = bands.get(9);
        assertThat(high.n()).isEqualTo(57);
        assertThat(high.correct()).isEqualTo(57);
        assertThat(high.supported()).isFalse();
        assertThat(high.meanModelPrediction()).isNull();
        assertThat(high.observedRate()).isNull();
        assertThat(bands).allSatisfy(b -> {
            assertThat(b.supported()).isFalse();
            assertThat(b.meanModelPrediction()).isNull();
            assertThat(b.observedRate()).isNull();
        });
        assertThat(bands.stream().mapToInt(BktEvaluator.Band::n).sum()).isEqualTo(80);

        // Espejo: 80 fallos, cohorte monocalse ⇒ tampoco hay soporte en ninguna banda.
        var allIncorrect = new ArrayList<BktEvaluator.Scored>();
        for (int i = 0; i < 57; i++) allIncorrect.add(new BktEvaluator.Scored(0.05, 0.5, false));
        for (int i = 0; i < 23; i++) allIncorrect.add(new BktEvaluator.Scored(0.15, 0.5, false));
        var lowBands = BktEvaluator.bands(allIncorrect);
        assertThat(lowBands.get(0).n()).isEqualTo(57);
        assertThat(lowBands.get(0).correct()).isZero();
        assertThat(lowBands).allSatisfy(b -> {
            assertThat(b.supported()).isFalse();
            assertThat(b.meanModelPrediction()).isNull();
            assertThat(b.observedRate()).isNull();
        });
    }

    @Test
    void bandsOfMixedCohortCanSupportMonochromeBandWithEnoughN() {
        // Ambas clases en la cohorte (30 aciertos + 1 fallo): la banda 9 es
        // monocalse ella sola, pero con n>=30 sí puede estar supported.
        var scored = new ArrayList<BktEvaluator.Scored>();
        for (int i = 0; i < 30; i++) scored.add(new BktEvaluator.Scored(0.95, 0.5, true));
        scored.add(new BktEvaluator.Scored(0.05, 0.5, false));

        var bands = BktEvaluator.bands(scored);
        var high = bands.get(9);
        assertThat(high.n()).isEqualTo(30);
        assertThat(high.correct()).isEqualTo(30);
        assertThat(high.supported()).isTrue();
        assertThat(high.meanModelPrediction()).isCloseTo(0.95, offset(1e-12));
        assertThat(high.observedRate()).isEqualTo(1.0);
        // La banda con n<30 sigue sin soporte aunque la cohorte sea mixta.
        assertThat(bands.get(0).supported()).isFalse();
        assertThat(bands.get(0).observedRate()).isNull();
    }

    @Test
    void predictionsOutsideUnitIntervalAreRejected() {
        assertThatIllegalArgumentException().isThrownBy(
                () -> BktEvaluator.metrics(List.of(new BktEvaluator.Scored(1.01, 0.5, true))));
        assertThatIllegalArgumentException().isThrownBy(
                () -> BktEvaluator.bands(List.of(new BktEvaluator.Scored(0.5, -0.1, true))));
        assertThatIllegalArgumentException().isThrownBy(
                () -> BktEvaluator.metrics(List.of(new BktEvaluator.Scored(Double.NaN, 0.5, true))));
        assertThatIllegalArgumentException().isThrownBy(() -> BktEvaluator.baselinePrediction(2, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> BktEvaluator.baselinePrediction(-1, 1));
    }

    @Test
    void extremalPredictionsProduceFiniteBoundedMetricsWithDocumentedClamp() {
        // p=0/1 emitidas: Brier usa el valor tal cual (∈[0,1]); el log loss
        // recorta a [1e-15, 1−1e-15] solo dentro del logaritmo, así que un
        // extremo equivocado cuesta −ln(1e-15) por fila y uno acertado ≈0:
        // nunca infinito ni NaN. (El recorte no resucita actualizaciones de
        // probabilidad cero: Bkt.update las sigue rechazando, ver BktTest.)
        var scored = List.of(
                new BktEvaluator.Scored(1.0, 1.0, false),
                new BktEvaluator.Scored(0.0, 0.0, true),
                new BktEvaluator.Scored(1.0, 1.0, true),
                new BktEvaluator.Scored(0.0, 0.0, false));

        var metrics = BktEvaluator.metrics(scored);

        double maxRowLoss = -Math.log(BktEvaluator.EPSILON);
        assertThat(metrics.brierModel()).isCloseTo(0.5, offset(1e-12));
        assertThat(metrics.logLossModel()).isCloseTo(maxRowLoss / 2.0, offset(1e-9));
        assertThat(metrics.brierBaseline()).isCloseTo(0.5, offset(1e-12));
        assertThat(metrics.logLossBaseline()).isCloseTo(maxRowLoss / 2.0, offset(1e-9));
        for (double value : List.of(metrics.brierModel(), metrics.logLossModel(),
                metrics.brierBaseline(), metrics.logLossBaseline())) {
            assertThat(value).isFinite();
        }
        assertThat(metrics.brierModel()).isBetween(0.0, 1.0);
        assertThat(metrics.logLossModel()).isBetween(0.0, maxRowLoss);
    }

    @Test
    void seededSequencesKeepAntiLeakAndBoundedInvariants() {
        // Propiedades ejercitadas con semilla fija (el pom.xml no declara
        // librería PBT; mismo patrón que BktTest en R-602, sin dependencias).
        var random = new Random(60320261211L);
        for (int trial = 0; trial < 200; trial++) {
            int length = random.nextInt(81);
            var outcomes = new ArrayList<Boolean>(length);
            for (int i = 0; i < length; i++) {
                outcomes.add(random.nextBoolean());
            }
            var scored = BktEvaluator.score(PARAMS, outcomes);

            assertThat(scored).hasSize(length);
            if (length > 0) {
                // Anti-fuga para cualquier primer resultado: la primera
                // predicción sale del estado inicial / del prior suavizado.
                assertThat(scored.getFirst().modelPrediction()).isCloseTo(0.41, offset(1e-12));
                assertThat(scored.getFirst().baselinePrediction()).isCloseTo(0.5, offset(1e-12));
                for (var row : scored) {
                    assertThat(row.modelPrediction()).isBetween(0.0, 1.0);
                    assertThat(row.baselinePrediction()).isBetween(0.0, 1.0);
                }
                var metrics = BktEvaluator.metrics(scored);
                double maxRowLoss = -Math.log(BktEvaluator.EPSILON);
                assertThat(metrics.brierModel()).isBetween(0.0, 1.0);
                assertThat(metrics.brierBaseline()).isBetween(0.0, 1.0);
                assertThat(metrics.logLossModel()).isBetween(0.0, maxRowLoss);
                assertThat(metrics.logLossBaseline()).isBetween(0.0, maxRowLoss);
                int correct = (int) outcomes.stream().filter(Boolean::booleanValue).count();
                var result = BktEvaluator.evaluateConcept("Bucles", PARAMS, outcomes);
                if (!BktEvaluator.supported(length, correct)) {
                    assertThat(result.supported()).isFalse();
                    assertThat(result.metrics()).isNull();
                    assertThat(result.verdict()).isEqualTo(BktEvaluator.Verdict.INSUFFICIENT_SUPPORT);
                }
                assertThat(BktEvaluator.bands(scored).stream().mapToInt(BktEvaluator.Band::n).sum())
                        .isEqualTo(length);
            }
        }
    }

    @Test
    void singleClassConceptIsNeverSupportedEvenWithManyObservations() {
        // Es el caso real v1 (solo aciertos elegibles): n grande no crea la clase ausente.
        var result = BktEvaluator.evaluateConcept("Bucles", PARAMS,
                new ArrayList<>(java.util.Collections.nCopies(40, true)));

        assertThat(result.n()).isEqualTo(40);
        assertThat(result.correct()).isEqualTo(40);
        assertThat(result.supported()).isFalse();
        assertThat(result.metrics()).isNull();
        assertThat(result.verdict()).isEqualTo(BktEvaluator.Verdict.INSUFFICIENT_SUPPORT);
        // Los descriptivos con su n sí se publican: media de predicciones y mastery actual.
        assertThat(result.meanModelPrediction()).isNotNull();
        assertThat(result.predictionStdDev()).isNotNull();
        assertThat(result.currentMastery()).isBetween(0.0, 1.0);
        assertThat(result.nextPrediction()).isCloseTo(
                Bkt.predict(PARAMS, result.currentMastery()), offset(1e-12));
    }

    @Test
    void syntheticGeneratorIsDeterministicAndSeedSensitive() {
        var first = BktSynthetic.generate(BktSynthetic.SEED);
        var second = BktSynthetic.generate(BktSynthetic.SEED);
        assertThat(first).isEqualTo(second);
        assertThat(BktSynthetic.generate()).isEqualTo(first);
        assertThat(BktSynthetic.generate(BktSynthetic.SEED + 1)).isNotEqualTo(first);
        // Hay fallos generados por el simulador (signo de que no es el flujo real v1).
        long failures = first.stream().flatMap(s -> s.outcomes().stream()).filter(o -> !o).count();
        assertThat(failures).isPositive();
    }

    @Test
    void syntheticModelBeatsBaselineGloballyButLosesOnFlatProfile() {
        var sequences = BktSynthetic.generate().stream()
                .map(s -> new BktEvaluator.ConceptSequence(s.concept(), s.outcomes())).toList();
        var evaluation = BktEvaluator.evaluate(PARAMS, sequences);

        assertThat(evaluation.globalSupported()).isTrue();
        assertThat(evaluation.globalVerdict()).isEqualTo(BktEvaluator.Verdict.MODEL_LOWER_BRIER);
        var global = evaluation.globalMetrics();
        assertThat(global).isNotNull();
        assertThat(global.n()).isEqualTo(560);
        // Cordura declarada: con este generador bien separado el modelo mejora la
        // línea base en el conjunto en al menos 0.02 de Brier (margen fijado aquí).
        assertThat(global.brierModel()).isLessThanOrEqualTo(global.brierBaseline() - 0.02);

        // El perfil plano (sin aprendizaje simulado) es el contrapunto honesto:
        // la línea base histórica gana y el veredicto por concepto lo refleja.
        var flat = evaluation.concepts().stream()
                .filter(c -> c.concept().startsWith("Recursión")).findFirst().orElseThrow();
        assertThat(flat.supported()).isTrue();
        assertThat(flat.metrics().brierModel()).isGreaterThan(flat.metrics().brierBaseline());
        assertThat(flat.verdict()).isEqualTo(BktEvaluator.Verdict.MODEL_NOT_LOWER_BRIER);
    }
}
