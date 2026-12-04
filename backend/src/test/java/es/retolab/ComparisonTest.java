package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ComparisonTest {
    @Test
    void normalizesOnlyCrLf() {
        assertThat(Comparison.firstDifference("a\r\nb \r\n", "a\nb \n")).isNull();
        assertThat(Comparison.firstDifference("a\n", "a")).isEqualTo(
                new Comparison.Difference(1, 2, "a", "a", "\n", null));
        assertThat(Comparison.firstDifference("a\n", "a \n")).isEqualTo(
                new Comparison.Difference(1, 2, "a", "a ", "\n", " "));
        assertThat(Comparison.firstDifference("a\n", "a\r")).isNotNull();
    }

    @Test
    void pointsToTheFirstDifferentUnicodeCharacter() {
        assertThat(Comparison.firstDifference("a\n🟢x\n", "a\n🟢y\n")).isEqualTo(
                new Comparison.Difference(2, 2, "🟢x", "🟢y", "x", "y"));
    }

    @Test
    void unvalidatedProposalsAndInputsWithoutAnOracleDoNotProduceAMatch() {
        var engine = new CodeRunner.Result("OK", "RUNNING", "a\n", "", 0, 20L, null);
        for (var origin : new Practice.Origin[]{Practice.Origin.PERSONAL, Practice.Origin.PROPOSED}) {
            var sample = new Practice.Case(UUID.randomUUID(), origin, "Prueba", "", origin == Practice.Origin.PROPOSED ? "a\n" : null,
                    null, null, null, OffsetDateTime.now());
            assertThat(Runs.evaluate(sample, engine).outcome()).isEqualTo("OBSERVED");
        }
    }
}
