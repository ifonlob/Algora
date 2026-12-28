package es.retolab;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Parser y mapeador puro de respuestas JSON de {@code /ws/submission/{id}}.
 * Descarta cualquier PII ({@code user.name}, avatar, perfil) y nunca lee ni sigue {@code nextLink}.
 */
final class JudgeVerdictMapper {
    static final Pattern CANONICAL_ID = Pattern.compile("^[1-9][0-9]{0,15}$");
    private static final Set<String> LANGUAGES = Set.of("C", "CPP", "JAVA");
    private static final Set<String> METRIC_VERDICTS = Set.of("AC", "PE", "WA");
    private static final Map<String, String> VERDICT_MAP = Map.ofEntries(
            Map.entry("AC", "AC"),
            Map.entry("PE", "PE"),
            Map.entry("WA", "WA"),
            Map.entry("CE", "CE"),
            Map.entry("RTE", "RTE"),
            Map.entry("TL", "TLE"),
            Map.entry("ML", "MLE"),
            Map.entry("OL", "OTRO"),
            Map.entry("IR", "OTRO"),
            Map.entry("RF", "RF"));
    private static final BigInteger MAX_INT = BigInteger.valueOf(Integer.MAX_VALUE);
    private static final BigInteger MIN_EPOCH_SEC = BigInteger.valueOf(1_000_000_000L);
    private static final BigInteger MAX_EPOCH_SEC = BigInteger.valueOf(4_102_444_800L);
    private static final BigInteger MIN_EPOCH_MS = BigInteger.valueOf(1_000_000_000_000L);
    private static final BigInteger MAX_EPOCH_MS = BigInteger.valueOf(4_102_444_800_000L);

    record ParsedSubmission(
            String remoteId,
            String accountId,
            int problemId,
            Language language,
            String verdictRaw,
            String verdict,
            boolean terminal,
            Integer executionMs,
            Integer memoryKib,
            Integer ranking,
            OffsetDateTime submittedAt) {}

    static final class SchemaException extends RuntimeException {
        private final String code;

        SchemaException(String code, String message) {
            super(message);
            this.code = code;
        }

        String code() {
            return code;
        }
    }

    private JudgeVerdictMapper() {}

    static String mapTerminalVerdict(String verdictRaw) {
        return verdictRaw == null ? null : VERDICT_MAP.get(verdictRaw);
    }

    static ParsedSubmission parse(byte[] body, ObjectMapper json) {
        if (body == null || body.length == 0) {
            throw new SchemaException("empty_body", "La respuesta del juez está vacía.");
        }
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
        } catch (CharacterCodingException e) {
            throw new SchemaException("invalid_utf8", "La respuesta del juez no es UTF-8 válido.");
        }

        JsonNode root;
        try {
            root = json.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .readTree(text);
        } catch (IOException e) {
            throw new SchemaException("invalid_json", "La respuesta del juez no es JSON válido.");
        }

        if (root == null || !root.isObject()) {
            throw new SchemaException("invalid_schema", "La respuesta del juez no tiene estructura de objeto.");
        }

        String remoteId = parseCanonicalId(root.get("num"), "num");
        JsonNode user = root.get("user");
        if (user == null || !user.isObject()) {
            throw new SchemaException("invalid_schema", "Falta el objeto user en la respuesta del juez.");
        }
        String accountId = parseCanonicalId(user.get("id"), "user.id");

        JsonNode problem = root.get("problem");
        if (problem == null || !problem.isObject()) {
            throw new SchemaException("invalid_schema", "Falta el objeto problem en la respuesta del juez.");
        }
        BigInteger problemNum = parseCanonicalBigInt(problem.get("num"), "problem.num");
        if (problemNum.compareTo(MAX_INT) > 0) {
            throw new SchemaException("invalid_schema", "El identificador problem.num está fuera de rango.");
        }
        int problemId = problemNum.intValueExact();

        Language language = parseLanguage(root.get("language"));
        String verdictRaw = parseVerdictRaw(root.get("result"));

        if ("IQ".equals(verdictRaw)) {
            return new ParsedSubmission(
                    remoteId, accountId, problemId, language,
                    "IQ", null, false,
                    null, null, null,
                    parseSubmissionDate(root.get("submissionDate")));
        }

        String verdict = VERDICT_MAP.get(verdictRaw);
        boolean allowMetrics = METRIC_VERDICTS.contains(verdict);
        Integer executionMs = allowMetrics ? parseOptionalNonNegativeInt(root.get("executionTime"), 0, "executionTime") : null;
        Integer memoryKib = allowMetrics ? parseOptionalNonNegativeInt(root.get("memoryUsed"), 0, "memoryUsed") : null;
        Integer ranking = "AC".equals(verdict) ? parseOptionalNonNegativeInt(root.get("ranking"), 1, "ranking") : null;
        OffsetDateTime submittedAt = parseSubmissionDate(root.get("submissionDate"));

        return new ParsedSubmission(
                remoteId, accountId, problemId, language,
                verdictRaw, verdict, true,
                executionMs, memoryKib, ranking,
                submittedAt);
    }

    private static String parseCanonicalId(JsonNode node, String field) {
        return parseCanonicalBigInt(node, field).toString();
    }

    private static BigInteger parseCanonicalBigInt(JsonNode node, String field) {
        if (node == null || !node.isIntegralNumber()) {
            throw new SchemaException("invalid_id", "El campo " + field + " debe ser un entero exacto.");
        }
        BigInteger value = node.bigIntegerValue();
        String canonical = value.toString();
        if (!CANONICAL_ID.matcher(canonical).matches()) {
            throw new SchemaException("invalid_id", "El campo " + field + " no es un identificador canónico válido.");
        }
        return value;
    }

    private static Language parseLanguage(JsonNode node) {
        if (node == null || !node.isTextual()) {
            throw new SchemaException("invalid_language", "El lenguaje del envío no es válido.");
        }
        String raw = node.textValue();
        if (!LANGUAGES.contains(raw)) {
            throw new SchemaException("invalid_language", "El lenguaje del envío no está soportado.");
        }
        return Language.valueOf(raw);
    }

    private static String parseVerdictRaw(JsonNode node) {
        if (node == null || !node.isTextual()) {
            throw new SchemaException("invalid_verdict", "El veredicto del envío no es válido.");
        }
        String raw = node.textValue();
        if ("IQ".equals(raw) || VERDICT_MAP.containsKey(raw)) {
            return raw;
        }
        throw new SchemaException("invalid_verdict", "El veredicto devuelto por el juez no es reconocido.");
    }

    private static Integer parseOptionalNonNegativeInt(JsonNode node, int min, String field) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isIntegralNumber()) {
            throw new SchemaException("invalid_metric", "El campo " + field + " debe ser un entero finito.");
        }
        BigInteger value = node.bigIntegerValue();
        if (value.compareTo(BigInteger.valueOf(min)) < 0 || value.compareTo(MAX_INT) > 0) {
            throw new SchemaException("invalid_metric", "El campo " + field + " está fuera de rango.");
        }
        return value.intValueExact();
    }

    private static OffsetDateTime parseSubmissionDate(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isIntegralNumber()) {
            BigInteger value = node.bigIntegerValue();
            if (value.compareTo(MIN_EPOCH_MS) >= 0 && value.compareTo(MAX_EPOCH_MS) <= 0) {
                return Instant.ofEpochMilli(value.longValueExact()).atOffset(ZoneOffset.UTC);
            }
            if (value.compareTo(MIN_EPOCH_SEC) >= 0 && value.compareTo(MAX_EPOCH_SEC) <= 0) {
                return Instant.ofEpochSecond(value.longValueExact()).atOffset(ZoneOffset.UTC);
            }
            return null;
        }
        if (node.isTextual()) {
            String text = node.textValue().strip();
            if (text.isEmpty() || text.length() > 64) {
                return null;
            }
            try {
                OffsetDateTime parsed = OffsetDateTime.parse(text).withOffsetSameInstant(ZoneOffset.UTC);
                int year = parsed.getYear();
                return (year >= 2000 && year <= 2100) ? parsed : null;
            } catch (DateTimeParseException ignored) {
                return null;
            }
        }
        return null;
    }
}
