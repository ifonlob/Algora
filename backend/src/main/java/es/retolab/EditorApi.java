package es.retolab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class EditorApi {
    private static final Set<String> OPERATIONS = Set.of(
            "completion", "diagnostics", "hover", "signature", "codeaction",
            "definition", "declaration", "typeDefinition", "references", "documentHighlight", "documentSymbol");
    private static final int SOURCE_LIMIT = 65536;
    private final SandboxRunner runner;
    private final ObjectMapper json;

    EditorApi(SandboxRunner runner, ObjectMapper json) {
        this.runner = runner;
        this.json = json;
    }

    @PostMapping("/api/v1/editor/analyze")
    JsonNode analyze(@RequestBody Query query) {
        String code = query.code();
        Integer offset = query.offset();
        if (query.language() == null || query.operation() == null || !OPERATIONS.contains(query.operation())
                || code == null || offset == null || offset < 0 || offset > code.length()
                || code.length() > SOURCE_LIMIT || code.getBytes(StandardCharsets.UTF_8).length > SOURCE_LIMIT
                || code.indexOf('\0') >= 0 || loneCarriageReturn(code)
                || (offset > 0 && offset < code.length() && code.charAt(offset - 1) == '\r')
                || (offset < code.length() && Character.isLowSurrogate(code.charAt(offset)))) {
            throw Api.invalid("La consulta del editor no tiene el formato permitido.");
        }
        try {
            JsonNode result = json.readTree(runner.analyzeEditor(json.writeValueAsString(query)));
            if (result != null) {
                if (query.operation().equals("signature")) {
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

    /** CRLF is part of the analysed text (offsets include both units); a lone CR is not a line break. */
    private static boolean loneCarriageReturn(String code) {
        for (int i = 0; i < code.length(); i++) {
            if (code.charAt(i) == '\r' && (i + 1 >= code.length() || code.charAt(i + 1) != '\n')) return true;
        }
        return false;
    }

    record Query(Language language, String operation, String code, Integer offset) {}
}
