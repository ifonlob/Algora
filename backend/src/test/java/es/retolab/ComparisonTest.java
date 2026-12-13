package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.Random;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import java.util.stream.Stream;

class ComparisonTest {

    private static final long COMPARISON_SEED = 0x1102026L;
    private static final String[] OUTPUT_TOKENS = {
        "a", "ñ", "漢", "e\u0301", "🟢", "𝄞", " ", "\t", "\u00a0", "\n", "\r\n", "\r", "\r\r\n"
    };
    private static final Pattern CR_BEFORE_LF = Pattern.compile("\r(?=\n)");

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

    // --- R-110: Comparador exacto, truncamientos, errores y estados de veredicto ---

    @ParameterizedTest
    @MethodSource("crLfNormalizationCases")
    void normalizesCrLfToLfOnly(String expected, String actual, boolean shouldMatch) {
        var diff = Comparison.firstDifference(expected, actual);
        if (shouldMatch) {
            assertThat(diff).as("Expected match for: expected=%s, actual=%s", escape(expected), escape(actual)).isNull();
        } else {
            assertThat(diff).as("Expected difference for: expected=%s, actual=%s", escape(expected), escape(actual)).isNotNull();
        }
    }

    static Stream<Arguments> crLfNormalizationCases() {
        return Stream.of(
                // CRLF -> LF normalization (should match)
                Arguments.of("hello\r\nworld\r\n", "hello\nworld\n", true),
                Arguments.of("\r\n\r\n", "\n\n", true),
                Arguments.of("a\r\nb\r\nc\r\n", "a\nb\nc\n", true),
                // Mixed CRLF and LF (should match after normalization)
                Arguments.of("a\r\nb\nc\r\n", "a\nb\nc\n", true),
                // No normalization of standalone CR
                Arguments.of("a\rb", "a\nb", false),
                Arguments.of("a\r", "a\n", false),
                Arguments.of("\r\n", "\n", true),
                Arguments.of("\r", "\n", false)
        );
    }

    @ParameterizedTest
    @MethodSource("significantSpacesCases")
    void preservesSignificantSpaces(String expected, String actual, boolean shouldMatch, String description) {
        var diff = Comparison.firstDifference(expected, actual);
        if (shouldMatch) {
            assertThat(diff).as(description).isNull();
        } else {
            assertThat(diff).as(description).isNotNull();
        }
    }

    static Stream<Arguments> significantSpacesCases() {
        return Stream.of(
                // Trailing spaces are significant
                Arguments.of("hello ", "hello", false, "Trailing space should differ"),
                Arguments.of("hello  ", "hello ", false, "Two trailing spaces vs one"),
                Arguments.of("hello \n", "hello\n", false, "Trailing space before newline"),
                // Leading spaces are significant
                Arguments.of(" hello", "hello", false, "Leading space should differ"),
                // Multiple spaces are significant
                Arguments.of("a  b", "a b", false, "Double space vs single space"),
                Arguments.of("a\tb", "a b", false, "Tab vs space"),
                // Empty lines with spaces
                Arguments.of(" \n", "\n", false, "Line with space vs empty line"),
                Arguments.of("  \n  \n", "\n\n", false, "Lines with spaces vs empty lines")
        );
    }

    @ParameterizedTest
    @MethodSource("emptyLinesAndFinalNewlineCases")
    void handlesEmptyLinesAndFinalNewline(String expected, String actual, boolean shouldMatch, String description) {
        var diff = Comparison.firstDifference(expected, actual);
        if (shouldMatch) {
            assertThat(diff).as(description).isNull();
        } else {
            assertThat(diff).as(description).isNotNull();
        }
    }

    static Stream<Arguments> emptyLinesAndFinalNewlineCases() {
        return Stream.of(
                // Final newline is significant
                Arguments.of("hello\n", "hello", false, "Final newline should differ"),
                Arguments.of("hello\n\n", "hello\n", false, "Extra empty line at end"),
                // Empty lines in middle
                Arguments.of("a\n\nb", "a\nb", false, "Empty line in middle"),
                Arguments.of("\n", "", false, "Single empty line vs empty"),
                Arguments.of("\n\n", "\n", false, "Two empty lines vs one"),
                // No final newline
                Arguments.of("hello", "hello\n", false, "Missing final newline"),
                // Exact match with final newline
                Arguments.of("hello\nworld\n", "hello\nworld\n", true, "Exact match with final newline")
        );
    }

    @Test
    void identifiesFirstDifferencePositionAccurately() {
        // First difference at line 1, column 1
        var diff = Comparison.firstDifference("hello", "world");
        assertThat(diff).isNotNull();
        assertThat(diff.line()).isEqualTo(1);
        assertThat(diff.column()).isEqualTo(1);
        assertThat(diff.expectedChar()).isEqualTo("h");
        assertThat(diff.actualChar()).isEqualTo("w");

        // First difference at line 2, column 2 (0-indexed column 1 in "bc")
        diff = Comparison.firstDifference("a\nbc", "a\nbd");
        assertThat(diff).isNotNull();
        assertThat(diff.line()).isEqualTo(2);
        assertThat(diff.column()).isEqualTo(2);
        assertThat(diff.expectedLine()).isEqualTo("bc");
        assertThat(diff.actualLine()).isEqualTo("bd");
        assertThat(diff.expectedChar()).isEqualTo("c");
        assertThat(diff.actualChar()).isEqualTo("d");
    }

    @Test
    void handlesUnicodeSupplementaryCharacters() {
        // Emoji (supplementary plane)
        var diff = Comparison.firstDifference("🎉\n🎊", "🎉\n🎈");
        assertThat(diff).isNotNull();
        assertThat(diff.line()).isEqualTo(2);
        assertThat(diff.expectedChar()).isEqualTo("🎊");
        assertThat(diff.actualChar()).isEqualTo("🎈");

        // Mixed ASCII and supplementary
        diff = Comparison.firstDifference("a🎉b", "a🎊b");
        assertThat(diff).isNotNull();
        assertThat(diff.column()).isEqualTo(2); // emoji is one code point but 2 chars in UTF-16
    }

    @Test
    void isolatedCrIsNotNormalized() {
        // Standalone CR should not be normalized to LF
        var diff = Comparison.firstDifference("a\rb", "a\nb");
        assertThat(diff).isNotNull();
        assertThat(diff.expectedChar()).isEqualTo("\r");
        assertThat(diff.actualChar()).isEqualTo("\n");

        // CR at end
        diff = Comparison.firstDifference("hello\r", "hello\n");
        assertThat(diff).isNotNull();
    }

    @Test
    void normalizesCrLfInOnePass() {
        assertThat(Comparison.firstDifference("a\r\r\n", "a\r\n")).isEqualTo(
                new Comparison.Difference(1, 2, "a\r", "a", "\r", "\n"));
    }

    @Test
    void exactComparisonAgreesWithCodePointOracle() {
        var random = new Random(COMPARISON_SEED);
        for (int example = 0; example < 300; example++) {
            String prefix = generatedOutput(random) + "📌";
            String suffix = generatedOutput(random);
            String expected = prefix + "\r\n" + suffix;
            assertComparison(expected, prefix + "\n" + suffix, example);
            assertComparison(expected, prefix + "\n" + generatedOutput(random), example);
            assertComparison(expected, prefix, example);
        }
    }

    private static String generatedOutput(Random random) {
        StringBuilder output = new StringBuilder();
        int length = random.nextInt(32);
        for (int i = 0; i < length; i++) {
            output.append(OUTPUT_TOKENS[random.nextInt(OUTPUT_TOKENS.length)]);
        }
        return output.toString();
    }

    private static void assertComparison(String expected, String actual, int example) {
        assertThat(Comparison.firstDifference(expected, actual))
                .as("semilla=%d, caso=%d, esperado=%s, obtenido=%s",
                        COMPARISON_SEED, example, escape(expected), escape(actual))
                .isEqualTo(referenceDifference(expected, actual));
    }

    private static Comparison.Difference referenceDifference(String expected, String actual) {
        String left = CR_BEFORE_LF.matcher(expected).replaceAll("");
        String right = CR_BEFORE_LF.matcher(actual).replaceAll("");
        int[] leftPoints = left.codePoints().toArray();
        int[] rightPoints = right.codePoints().toArray();
        int mismatch = Arrays.mismatch(leftPoints, rightPoints);
        if (mismatch < 0) return null;

        String[] commonLines = new String(leftPoints, 0, mismatch).split("\n", -1);
        int lineIndex = commonLines.length - 1;
        String linePrefix = commonLines[lineIndex];
        int column = linePrefix.codePointCount(0, linePrefix.length()) + 1;
        return new Comparison.Difference(lineIndex + 1, column,
                left.split("\n", -1)[lineIndex], right.split("\n", -1)[lineIndex],
                mismatch == leftPoints.length ? null : Character.toString(leftPoints[mismatch]),
                mismatch == rightPoints.length ? null : Character.toString(rightPoints[mismatch]));
    }

    @Test
    void longOutputHandledCorrectly() {
        // Large outputs should be compared correctly
        String expected = "a".repeat(10000) + "\n";
        String actual = "a".repeat(10000) + "\n";
        assertThat(Comparison.firstDifference(expected, actual)).isNull();

        actual = "a".repeat(9999) + "b\n";
        var diff = Comparison.firstDifference(expected, actual);
        assertThat(diff).isNotNull();
        assertThat(diff.column()).isEqualTo(10000);
    }

    @ParameterizedTest
    @MethodSource("evaluationOutcomeCases")
    void evaluatesOutcomesCorrectly(int originOrdinal, String expected, String stdout, String expectedOutcome) {
        var origin = Practice.Origin.values()[originOrdinal];
        var engine = new CodeRunner.Result("OK", "RUNNING", stdout, "", 0, 20L, null);
        var sample = new Practice.Case(UUID.randomUUID(), origin, "Prueba", "", expected,
                null, null, null, OffsetDateTime.now());
        var result = Runs.evaluate(sample, engine);
        assertThat(result.outcome()).as("origin=%s, expected=%s, stdout=%s", origin, escape(expected), escape(stdout))
                .isEqualTo(expectedOutcome);
    }

    static Stream<Arguments> evaluationOutcomeCases() {
        return Stream.of(
                // MATCH cases
                Arguments.of(Practice.Origin.PUBLIC.ordinal(), "hello\n", "hello\n", "MATCH"),
                Arguments.of(Practice.Origin.VALIDATED.ordinal(), "hello\n", "hello\n", "MATCH"),
                Arguments.of(Practice.Origin.PUBLIC.ordinal(), "hello\r\nworld\r\n", "hello\nworld\n", "MATCH"), // CRLF normalized
                Arguments.of(Practice.Origin.PERSONAL.ordinal(), "hello\n", "hello\n", "MATCH"), // PERSONAL with expected matches

                // DIFFERENT cases
                Arguments.of(Practice.Origin.PUBLIC.ordinal(), "hello\n", "world\n", "DIFFERENT"),
                Arguments.of(Practice.Origin.VALIDATED.ordinal(), "hello\n", "hello", "DIFFERENT"), // missing final newline
                Arguments.of(Practice.Origin.PUBLIC.ordinal(), "hello \n", "hello\n", "DIFFERENT"), // trailing space
                Arguments.of(Practice.Origin.PERSONAL.ordinal(), "hello\n", "world\n", "DIFFERENT"), // PERSONAL with expected differs

                // OBSERVED cases (no expected output or PROPOSED)
                Arguments.of(Practice.Origin.PERSONAL.ordinal(), null, "hello\n", "OBSERVED"),
                Arguments.of(Practice.Origin.PROPOSED.ordinal(), "hello\n", "hello\n", "OBSERVED"),
                Arguments.of(Practice.Origin.PROPOSED.ordinal(), null, "hello\n", "OBSERVED")
        );
    }

    @Test
    void engineErrorOutcomesPropagate() {
        var sample = new Practice.Case(UUID.randomUUID(), Practice.Origin.PUBLIC, "Prueba", "", "hello\n",
                null, null, null, OffsetDateTime.now());

        var compileError = new CodeRunner.Result("COMPILE_ERROR", "COMPILING", "", "error: class not found", 1, 0L, null);
        assertThat(Runs.evaluate(sample, compileError).outcome()).isEqualTo("COMPILE_ERROR");

        var runtimeError = new CodeRunner.Result("RUNTIME_ERROR", "RUNNING", "", "Exception in thread main", 1, 10L, null);
        assertThat(Runs.evaluate(sample, runtimeError).outcome()).isEqualTo("RUNTIME_ERROR");

        var timeLimit = new CodeRunner.Result("TIME_LIMIT", "RUNNING", "partial", "", 124, 1000L, null);
        assertThat(Runs.evaluate(sample, timeLimit).outcome()).isEqualTo("TIME_LIMIT");

        var memoryLimit = new CodeRunner.Result("MEMORY_LIMIT", "RUNNING", "", "", 137, 0L, null);
        assertThat(Runs.evaluate(sample, memoryLimit).outcome()).isEqualTo("MEMORY_LIMIT");

        var outputLimit = new CodeRunner.Result("OUTPUT_LIMIT", "RUNNING", "truncated", "", 0, 0L, null);
        assertThat(Runs.evaluate(sample, outputLimit).outcome()).isEqualTo("OUTPUT_LIMIT");

        var canceled = new CodeRunner.Result("CANCELED", "RUNNING", "partial", "", 0, 0L, null);
        assertThat(Runs.evaluate(sample, canceled).outcome()).isEqualTo("CANCELED");

        var serviceError = new CodeRunner.Result("SERVICE_ERROR", "RUNNING", "", "runner unavailable", 0, 0L, null);
        assertThat(Runs.evaluate(sample, serviceError).outcome()).isEqualTo("SERVICE_ERROR");
    }

    private static String escape(String s) {
        if (s == null) return "null";
        return s.replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }
}
