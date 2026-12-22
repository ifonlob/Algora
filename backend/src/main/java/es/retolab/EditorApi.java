package es.retolab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class EditorApi {
    private static final Set<String> OPERATIONS = Set.of(
            "completion", "diagnostics", "hover", "signature", "codeaction",
            "definition", "declaration", "typeDefinition", "references", "documentHighlight", "documentSymbol",
            "prepareRename", "rename", "judge");
    private static final Set<String> RENAME_KINDS = Set.of("variable", "parameter", "field", "method", "function",
            "class", "typeParameter", "enumConstant", "constructor", "macro", "namespace", "unknown");
    private static final int SOURCE_LIMIT = 65536;
    private final SandboxRunner runner;
    private final ObjectMapper json;
    // Mirror the runner's single semantic slot before opening a loopback connection.
    private final Semaphore analysis = new Semaphore(1);

    EditorApi(SandboxRunner runner, ObjectMapper json) {
        this.runner = runner;
        this.json = json;
    }

    @PostMapping("/api/v1/editor/analyze")
    JsonNode analyze(@RequestBody Query query) {
        String code = query.code();
        Integer offset = query.offset();
        if (query.language() == null || query.operation() == null || !OPERATIONS.contains(query.operation())
                || query.operation().equals("rename") && !validRenameName(query.name())
                || !query.operation().equals("rename") && query.name() != null
                || code == null || offset == null || offset < 0 || offset > code.length()
                || code.length() > SOURCE_LIMIT || code.getBytes(StandardCharsets.UTF_8).length > SOURCE_LIMIT
                || code.indexOf('\0') >= 0 || loneCarriageReturn(code)
                || (offset > 0 && offset < code.length() && code.charAt(offset - 1) == '\r')
                || (offset < code.length() && Character.isLowSurrogate(code.charAt(offset)))) {
            throw Api.invalid("La consulta del editor no tiene el formato permitido.");
        }
        try {
            if (!analysis.tryAcquire()) {
                throw Api.busy("El análisis del editor está ocupado. Vuelve a intentarlo.");
            }
            byte[] response;
            try {
                response = runner.analyzeEditor(json.writeValueAsString(query));
            } finally {
                analysis.release();
            }
            JsonNode result = json.readTree(response);
            if (result != null) {
                if (query.operation().equals("prepareRename") && validPrepare(result, code)) {
                    return result;
                } else if (query.operation().equals("rename") && validRename(result, code, query.name())) {
                    return result;
                } else if (query.operation().equals("signature")) {
                    JsonNode signatures = result.path("signatures");
                    if (result.isObject() && signatures.isArray() && signatures.size() <= 12) return result;
                } else if (result.isArray() && result.size() <= (query.operation().equals("hover") ? 1 : 80)) {
                    return result;
                }
            }
        } catch (IOException ignored) {
            // Un análisis indisponible no interrumpe el editor ni registra una ejecución.
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        throw new Api(503, "editor_no_disponible", "El análisis semántico local no está disponible.");
    }

    private static boolean validRenameName(String name) {
        return name != null && !name.isEmpty() && name.codePoints().count() <= 64
                && name.codePoints().allMatch(cp -> Character.isJavaIdentifierStart(cp)
                        || Character.isJavaIdentifierPart(cp))
                && Character.isJavaIdentifierStart(name.codePointAt(0)) && name.codePointAt(0) != '_';
    }

    private static boolean offsetInside(int offset, String code) {
        return offset >= 0 && offset <= code.length()
                && !(offset > 0 && offset < code.length() && code.charAt(offset - 1) == '\r')
                && !(offset < code.length() && Character.isLowSurrogate(code.charAt(offset)))
                && !(offset > 0 && Character.isHighSurrogate(code.charAt(offset - 1)));
    }

    private static boolean validPrepare(JsonNode result, String code) {
        if (!result.isObject() || !result.fieldNames().hasNext()) return false;
        for (Iterator<String> fields = result.fieldNames(); fields.hasNext();) {
            if (!Set.of("name", "from", "to", "kind", "editable", "reason").contains(fields.next())) return false;
        }
        if (!result.path("editable").isBoolean()) return false;
        if (result.hasNonNull("kind") && !RENAME_KINDS.contains(result.path("kind").asText())) return false;
        if (result.hasNonNull("reason") && (!result.path("reason").isTextual()
                || result.path("reason").asText().isEmpty() || result.path("reason").asText().length() > 240)) return false;
        boolean ranged = result.hasNonNull("from") || result.hasNonNull("to") || result.hasNonNull("name");
        if (!ranged) return !result.path("editable").asBoolean();
        if (!result.path("name").isTextual() || !result.path("from").isIntegralNumber()
                || !result.path("to").isIntegralNumber()) return false;
        int from = result.path("from").intValue(), to = result.path("to").intValue();
        return from < to && offsetInside(from, code) && offsetInside(to, code)
                && code.substring(from, to).equals(result.path("name").asText());
    }

    private static boolean validRename(JsonNode result, String code, String name) {
        if (!result.isObject()) return false;
        for (Iterator<String> fields = result.fieldNames(); fields.hasNext();) {
            if (!Set.of("name", "edits", "reason").contains(fields.next())) return false;
        }
        if (!name.equals(result.path("name").asText(null)) || !result.path("edits").isArray()
                || result.path("edits").size() > 80) return false;
        if (result.hasNonNull("reason") && (!result.path("reason").isTextual()
                || result.path("reason").asText().isEmpty() || result.path("reason").asText().length() > 240)) return false;
        int previousTo = -1;
        for (JsonNode edit : result.path("edits")) {
            if (!edit.isObject() || edit.size() != 3 || !edit.path("from").isIntegralNumber()
                    || !edit.path("to").isIntegralNumber() || !name.equals(edit.path("insert").asText(null))) return false;
            int from = edit.path("from").intValue(), to = edit.path("to").intValue();
            if (from >= to || from <= previousTo || !offsetInside(from, code) || !offsetInside(to, code)
                    || code.substring(from, to).equals(name)) return false;
            previousTo = to;
        }
        return result.path("edits").isEmpty() ? result.hasNonNull("reason") : !result.hasNonNull("reason");
    }

    /** CRLF is part of the analysed text (offsets include both units); a lone CR is not a line break. */
    private static boolean loneCarriageReturn(String code) {
        for (int i = 0; i < code.length(); i++) {
            if (code.charAt(i) == '\r' && (i + 1 >= code.length() || code.charAt(i + 1) != '\n')) return true;
        }
        return false;
    }

    record Query(Language language, String operation, String code, Integer offset, String name) {}
}
