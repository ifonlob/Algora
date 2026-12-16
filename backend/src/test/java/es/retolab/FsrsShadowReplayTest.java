package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.offset;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Núcleo puro del replay FSRS en sombra (R-605): orden determinista, días
 * calendario UTC entre cierres valorados y guarda de finitud. Sin BD ni
 * reloj de pared: toda fecha entra por parámetro.
 *
 * <p>Oráculo independiente: los literales de estado e intervalo se calcularon
 * con una segunda transcripción en Python de las fórmulas de fsrs-rs v7.0.0
 * (validada contra los vectores ya fijados de {@code Fsrs7Test}: estados
 * iniciales, {@code nextState} a 10 días e intervalo 12.7508019449 para el
 * estado (10, 5, 8)), resolviendo el intervalo por bisección propia. El test
 * no llama a {@code Fsrs7} para construir el esperado completo.
 */
class FsrsShadowReplayTest {

    private static final OffsetDateTime BASE = OffsetDateTime.parse("2026-01-01T10:00:00Z");
    private static final OffsetDateTime COMPUTED_AT = OffsetDateTime.parse("2026-02-15T12:00:00Z");
    private static final UUID ID1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ID2 = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID ID3 = UUID.fromString("00000000-0000-0000-0000-000000000003");

    private static FsrsShadow.RatedReview rated(UUID id, OffsetDateTime at, Learning.ReviewRating rating) {
        return new FsrsShadow.RatedReview(id, at, rating);
    }

    private static void assertState(FsrsShadow.ProblemShadow shadow,
                                    double stability, double difficulty, double stabilityFast) {
        assertThat(shadow.stability()).isCloseTo(stability, offset(Math.max(1e-9, stability * 1e-9)));
        assertThat(shadow.difficulty()).isCloseTo(difficulty, offset(1e-9));
        assertThat(shadow.stabilityFast()).isCloseTo(stabilityFast, offset(Math.max(1e-9, stabilityFast * 1e-9)));
    }

    @Test
    void noRatingsHasHonestFallbackWithoutProposal() {
        var shadow = FsrsShadow.replay(605101, List.of(), LocalDate.of(2026, 2, 10), COMPUTED_AT);
        assertThat(shadow.status()).isEqualTo(FsrsShadow.STATUS_SIN_VALORACIONES);
        assertThat(shadow.ratingCount()).isZero();
        assertThat(shadow.stability()).isNull();
        assertThat(shadow.difficulty()).isNull();
        assertThat(shadow.stabilityFast()).isNull();
        assertThat(shadow.proposedReviewAt()).isNull();
        assertThat(shadow.proposedIntervalDays()).isNull();
        assertThat(shadow.deltaDays()).isNull();
        assertThat(shadow.lastRatedAt()).isNull();
        assertThat(shadow.lastRatedSessionId()).isNull();
        assertThat(shadow.lastRating()).isNull();
        // La fecha vigente se devuelve para comparar, sin tocarla.
        assertThat(shadow.reviewAt()).isEqualTo(LocalDate.of(2026, 2, 10));
        assertThat(shadow.computedAt()).isEqualTo(COMPUTED_AT);
    }

    @Test
    void gradeMappingIsTheLibraryOne() {
        // AGAIN=1, HARD=2, GOOD=3, EASY=4 (el de la propia librería, ya fijado
        // en Learning.ReviewRating.fsrsRating); estados iniciales literales de
        // la referencia de Fsrs7Test.
        assertState(FsrsShadow.replay(605102, List.of(rated(ID1, BASE, Learning.ReviewRating.AGAIN)), null, COMPUTED_AT),
                0.1104, 6.1686, 0.08832);
        assertState(FsrsShadow.replay(605102, List.of(rated(ID1, BASE, Learning.ReviewRating.HARD)), null, COMPUTED_AT),
                2.2395, 5.261278312731786, 1.7916);
        assertState(FsrsShadow.replay(605102, List.of(rated(ID1, BASE, Learning.ReviewRating.GOOD)), null, COMPUTED_AT),
                3.9221, 3.5307239812763354, 3.13768);
        assertState(FsrsShadow.replay(605102, List.of(rated(ID1, BASE, Learning.ReviewRating.EASY)), null, COMPUTED_AT),
                11.7841, 1.0, 9.42728);
        assertThat(Learning.ReviewRating.AGAIN.fsrsRating).isEqualTo(1);
        assertThat(Learning.ReviewRating.HARD.fsrsRating).isEqualTo(2);
        assertThat(Learning.ReviewRating.GOOD.fsrsRating).isEqualTo(3);
        assertThat(Learning.ReviewRating.EASY.fsrsRating).isEqualTo(4);
    }

    @Test
    void knownChainMatchesIndependentOracle() {
        // GOOD el 2026-01-01, GOOD +10 días, GOOD +20 días más.
        // Literales del oráculo Python: estado final e intervalo por bisección
        // a retención 0.90 ≈ 95.61007500637677 días -> 96 días (round, mín 1).
        var shadow = FsrsShadow.replay(605103, List.of(
                rated(ID1, BASE, Learning.ReviewRating.GOOD),
                rated(ID2, BASE.plusDays(10), Learning.ReviewRating.GOOD),
                rated(ID3, BASE.plusDays(30), Learning.ReviewRating.GOOD)),
                LocalDate.of(2026, 2, 10), COMPUTED_AT);
        assertThat(shadow.status()).isEqualTo(FsrsShadow.STATUS_CON_PROPUESTA);
        assertThat(shadow.ratingCount()).isEqualTo(3);
        assertState(shadow, 31.52660748712204, 3.4650395775094553, 598.6594126369916);
        assertThat(shadow.proposedIntervalDays()).isEqualTo(96L);
        // 2026-01-31 + 96 días = 2026-05-07; delta frente a 2026-02-10 = 86.
        assertThat(shadow.proposedReviewAt()).isEqualTo(LocalDate.of(2026, 5, 7));
        assertThat(shadow.deltaDays()).isEqualTo(86L);
        assertThat(shadow.lastRatedAt()).isEqualTo(BASE.plusDays(30));
        assertThat(shadow.lastRatedSessionId()).isEqualTo(ID3);
        assertThat(shadow.lastRating()).isEqualTo("GOOD");
    }

    @Test
    void elapsedDaysAreUtcCalendarDaysWithMinimumZero() {
        var morning = OffsetDateTime.parse("2026-01-01T01:00:00Z");
        var evening = OffsetDateTime.parse("2026-01-01T23:00:00Z");
        // Dos repasos el mismo día UTC: 0 días transcurridos (semántica fijada).
        assertThat(FsrsShadow.elapsedDays(morning, evening)).isZero();
        // Una hora después pero ya en el día UTC siguiente: 1 día calendario.
        assertThat(FsrsShadow.elapsedDays(evening, evening.plusHours(2))).isEqualTo(1);
        assertThat(FsrsShadow.elapsedDays(BASE, BASE.plusDays(10))).isEqualTo(10);
        // Defensa: un par desordenado nunca da negativo.
        assertThat(FsrsShadow.elapsedDays(BASE.plusDays(3), BASE)).isZero();
    }

    @Test
    void sameInstantTieBreaksByIdAndUsesZeroElapsed() {
        // Mismo finished_at: manda el id (ID2 > ID1). Primera valoración GOOD
        // (init), segunda AGAIN con 0 días. Literales del oráculo Python.
        var shadow = FsrsShadow.replay(605104, List.of(
                rated(ID2, BASE, Learning.ReviewRating.AGAIN),
                rated(ID1, BASE, Learning.ReviewRating.GOOD)),
                null, COMPUTED_AT);
        assertThat(shadow.ratingCount()).isEqualTo(2);
        assertThat(shadow.lastRatedSessionId()).isEqualTo(ID2);
        assertThat(shadow.lastRating()).isEqualTo("AGAIN");
        assertState(shadow, 1.124891043008348, 9.260038704573313, 0.06263636019430652);
        // Intervalo ≈ 0.00019 días -> mínimo 1 en la propuesta.
        assertThat(shadow.proposedIntervalDays()).isEqualTo(1L);
        assertThat(shadow.proposedReviewAt()).isEqualTo(LocalDate.of(2026, 1, 2));
    }

    @Test
    void ratingExactlyAtComputedAtIsExcludedByStrictCut() {
        // Corte estricto, como TemporalEvaluation (availableAt < predictAt):
        // finishedAt == computedAt todavía no está disponible en la foto.
        var atCut = FsrsShadow.replay(605108, List.of(
                rated(ID1, BASE, Learning.ReviewRating.GOOD),
                rated(ID2, COMPUTED_AT, Learning.ReviewRating.EASY)),
                null, COMPUTED_AT);
        var baseline = FsrsShadow.replay(605108, List.of(
                rated(ID1, BASE, Learning.ReviewRating.GOOD)), null, COMPUTED_AT);
        assertThat(atCut).isEqualTo(baseline);
        assertThat(atCut.ratingCount()).isEqualTo(1);
        assertThat(atCut.lastRatedSessionId()).isEqualTo(ID1);
        assertThat(atCut.lastRating()).isEqualTo("GOOD");
        // Si la única valoración cae en el corte, no hay estado que proponer.
        var onlyAtCut = FsrsShadow.replay(605109, List.of(
                rated(ID1, COMPUTED_AT, Learning.ReviewRating.GOOD)), null, COMPUTED_AT);
        assertThat(onlyAtCut.status()).isEqualTo(FsrsShadow.STATUS_SIN_VALORACIONES);
        assertThat(onlyAtCut.ratingCount()).isZero();
        assertThat(onlyAtCut.proposedReviewAt()).isNull();
    }

    @Test
    void ratingOneNanosecondBeforeComputedAtIsIncluded() {
        var shadow = FsrsShadow.replay(605110, List.of(
                rated(ID1, BASE, Learning.ReviewRating.GOOD),
                rated(ID2, COMPUTED_AT.minusNanos(1), Learning.ReviewRating.EASY)),
                null, COMPUTED_AT);
        assertThat(shadow.status()).isEqualTo(FsrsShadow.STATUS_CON_PROPUESTA);
        assertThat(shadow.ratingCount()).isEqualTo(2);
        assertThat(shadow.lastRatedSessionId()).isEqualTo(ID2);
        assertThat(shadow.lastRating()).isEqualTo("EASY");
        assertThat(shadow.lastRatedAt()).isEqualTo(COMPUTED_AT.minusNanos(1));
    }

    @Test
    void ratingAfterCutDoesNotAlterProposalRatingCountOrLastRated() {
        var before = FsrsShadow.replay(605111, List.of(
                rated(ID1, BASE, Learning.ReviewRating.GOOD),
                rated(ID2, BASE.plusDays(10), Learning.ReviewRating.HARD)),
                LocalDate.of(2026, 2, 10), COMPUTED_AT);
        // Valoraciones en el corte y después no existen para esta foto:
        // ni estado, ni propuesta, ni conteos cambian (las filas se conservan;
        // solo quedan fuera de replay por el corte declarado).
        var withLater = FsrsShadow.replay(605111, List.of(
                rated(ID1, BASE, Learning.ReviewRating.GOOD),
                rated(ID3, COMPUTED_AT.plusDays(30), Learning.ReviewRating.AGAIN),
                rated(ID2, BASE.plusDays(10), Learning.ReviewRating.HARD),
                rated(ID3, COMPUTED_AT, Learning.ReviewRating.EASY)),
                LocalDate.of(2026, 2, 10), COMPUTED_AT);
        assertThat(withLater).isEqualTo(before);
    }

    @Test
    void sameInstantTieBreakUsesPostgresUnsignedUuidOrder() {
        // Oráculo PostgreSQL: uuid se ordena por bytes como unsigned, así que
        // 0000…0001 < 8000…0001. UUID.compareTo (con signo) ordenaría al revés:
        // el bit alto de 8000… vuelve negativo su mostSignificantBits.
        var low = UUID.fromString("00000000-0000-0000-0000-000000000001");
        var high = UUID.fromString("80000000-0000-0000-0000-000000000001");
        // En orden PG: primero AGAIN (low, init), después EASY (high, 0 días).
        var againThenEasy = FsrsShadow.replay(605112, List.of(
                rated(high, BASE, Learning.ReviewRating.EASY),
                rated(low, BASE, Learning.ReviewRating.AGAIN)),
                null, COMPUTED_AT);
        assertThat(againThenEasy.lastRatedSessionId()).isEqualTo(high);
        assertThat(againThenEasy.lastRating()).isEqualTo("EASY");
        // Inverso de grados, mismo desempate: primero EASY (low), luego AGAIN (high).
        var easyThenAgain = FsrsShadow.replay(605112, List.of(
                rated(low, BASE, Learning.ReviewRating.EASY),
                rated(high, BASE, Learning.ReviewRating.AGAIN)),
                null, COMPUTED_AT);
        assertThat(easyThenAgain.lastRatedSessionId()).isEqualTo(high);
        assertThat(easyThenAgain.lastRating()).isEqualTo("AGAIN");
        // Estabilidad: el orden de entrada no cambia el resultado.
        assertThat(FsrsShadow.replay(605112, List.of(
                rated(low, BASE, Learning.ReviewRating.AGAIN),
                rated(high, BASE, Learning.ReviewRating.EASY)),
                null, COMPUTED_AT)).isEqualTo(againThenEasy);
    }

    @Test
    void replayIsDeterministicAndOrderIndependentOfInput() {
        var ordered = List.of(
                rated(ID1, BASE, Learning.ReviewRating.GOOD),
                rated(ID2, BASE.plusDays(10), Learning.ReviewRating.HARD),
                rated(ID3, BASE.plusDays(25), Learning.ReviewRating.EASY));
        var shuffled = List.of(ordered.get(2), ordered.get(0), ordered.get(1));
        var a = FsrsShadow.replay(605105, ordered, null, COMPUTED_AT);
        var b = FsrsShadow.replay(605105, shuffled, null, COMPUTED_AT);
        assertThat(b).isEqualTo(a);
        assertThat(FsrsShadow.replay(605105, ordered, null, COMPUTED_AT)).isEqualTo(a);
    }

    @Test
    void finitenessGuardRejectsNonFiniteOrOutOfRangeStates() {
        assertThat(FsrsShadow.isUsableState(new Fsrs7.State(10.0, 5.0, 8.0))).isTrue();
        assertThat(FsrsShadow.isUsableState(new Fsrs7.State(FsrsShadow.STABILITY_MIN, 1.0, FsrsShadow.STABILITY_MAX))).isTrue();
        assertThat(FsrsShadow.isUsableState(null)).isFalse();
        assertThat(FsrsShadow.isUsableState(new Fsrs7.State(Double.NaN, 5.0, 8.0))).isFalse();
        assertThat(FsrsShadow.isUsableState(new Fsrs7.State(10.0, Double.POSITIVE_INFINITY, 8.0))).isFalse();
        assertThat(FsrsShadow.isUsableState(new Fsrs7.State(Double.POSITIVE_INFINITY, 5.0, 8.0))).isFalse();
        // Finito pero fuera del rango que Fsrs7 acota en su interior: sin
        // propuesta fabricada (ESTADO_NO_FINITO en el servicio).
        assertThat(FsrsShadow.isUsableState(new Fsrs7.State(1e308, 5.0, 8.0))).isFalse();
        assertThat(FsrsShadow.isUsableState(new Fsrs7.State(0.0, 5.0, 8.0))).isFalse();
        assertThat(FsrsShadow.isUsableState(new Fsrs7.State(10.0, 5.0, -1.0))).isFalse();
        assertThat(FsrsShadow.isUsableState(new Fsrs7.State(10.0, 11.0, 8.0))).isFalse();
    }

    @Test
    void propertySweepNeverProposesNonFiniteOrUnbounded() {
        // Propiedad sin librería PBT en el proyecto (sin dependencia nueva):
        // barrido determinista con semilla fija sobre secuencias arbitrarias.
        var random = new Random(60542L);
        var ratings = Learning.ReviewRating.values();
        for (int trial = 0; trial < 200; trial++) {
            int length = random.nextInt(13);
            var events = new ArrayList<FsrsShadow.RatedReview>();
            var at = BASE;
            for (int i = 0; i < length; i++) {
                at = at.plusDays(random.nextInt(31));
                events.add(rated(UUID.randomUUID(), at,
                        ratings[random.nextInt(ratings.length)]));
            }
            // Corte muy posterior: el barrido cubre la cadena completa (el corte
            // estricto en sí se prueba en los tests dedicados de arriba).
            var shadow = FsrsShadow.replay(605106, events, LocalDate.of(2026, 3, 1),
                    BASE.plusDays(3650));
            if (length == 0) {
                assertThat(shadow.status()).isEqualTo(FsrsShadow.STATUS_SIN_VALORACIONES);
                assertThat(shadow.proposedReviewAt()).isNull();
                continue;
            }
            assertThat(shadow.status()).isEqualTo(FsrsShadow.STATUS_CON_PROPUESTA);
            assertThat(shadow.ratingCount()).isEqualTo(length);
            assertThat(shadow.stability()).isFinite().isBetween(FsrsShadow.STABILITY_MIN, FsrsShadow.STABILITY_MAX);
            assertThat(shadow.difficulty()).isFinite().isBetween(1.0, 10.0);
            assertThat(shadow.stabilityFast()).isFinite().isBetween(FsrsShadow.STABILITY_MIN, FsrsShadow.STABILITY_MAX);
            assertThat(shadow.proposedIntervalDays()).isGreaterThanOrEqualTo(1L);
            var lastRatedDate = events.stream().map(e -> e.finishedAt().withOffsetSameInstant(ZoneOffset.UTC).toLocalDate())
                    .max(java.util.Comparator.naturalOrder()).orElseThrow();
            assertThat(shadow.proposedReviewAt())
                    .isEqualTo(lastRatedDate.plusDays(shadow.proposedIntervalDays()));
            assertThat(shadow.deltaDays())
                    .isEqualTo(java.time.temporal.ChronoUnit.DAYS.between(
                            shadow.reviewAt(), shadow.proposedReviewAt()));
        }
    }

    @Test
    void extremeEasyChainStaysBounded() {
        var events = new ArrayList<FsrsShadow.RatedReview>();
        for (int i = 0; i < 120; i++) {
            events.add(rated(UUID.randomUUID(), BASE.plusDays(365L * i), Learning.ReviewRating.EASY));
        }
        var shadow = FsrsShadow.replay(605107, events, null, BASE.plusDays(365L * 121));
        assertThat(shadow.status()).isEqualTo(FsrsShadow.STATUS_CON_PROPUESTA);
        assertThat(shadow.stability()).isFinite().isLessThanOrEqualTo(FsrsShadow.STABILITY_MAX);
        assertThat(shadow.stabilityFast()).isFinite().isLessThanOrEqualTo(FsrsShadow.STABILITY_MAX);
        assertThat(shadow.proposedIntervalDays()).isGreaterThanOrEqualTo(1L);
    }
}
