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
class DebugApi {
    private final SandboxRunner runner;
    private final ObjectMapper json;

    DebugApi(SandboxRunner runner, ObjectMapper json) {
        this.runner = runner;
        this.json = json;
    }

    @PostMapping("/api/v1/debug")
    JsonNode debug(@RequestBody JsonNode request) {
        if (!valid(request)) throw Api.invalid("Revisa el código, la entrada y los puntos de pausa.");
        try {
            var reply = json.readTree(runner.debug(json.writeValueAsString(request)));
            if (reply != null && reply.isObject()) return reply;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException ignored) {
            // Do not log the capability, source or input.
        }
        throw new Api(503, "depuracion", "El depurador aislado no está disponible.");
    }

    private static boolean valid(JsonNode q) {
        if (!q.isObject() || !q.path("action").isTextual()) return false;
        String verb = q.get("action").textValue();
        if (verb.equals("start")) {
            return q.size() == 5 && Set.of("JAVA", "C", "CPP").contains(q.path("language").asText())
                    && source(q.path("code")) && !q.get("code").asText().isBlank()
                    && source(q.path("stdin")) && points(q.path("breakpoints"));
        }
        if (!q.path("token").asText().matches("[a-f0-9]{64}")) return false;
        if (verb.equals("stop") || verb.equals("poll")) return q.size() == 2;
        if (!q.path("seq").isInt() || q.get("seq").intValue() <= 0) return false;
        return switch (verb) {
            case "pause" -> q.size() == 3;
            case "over", "into", "out", "continue" ->
                    q.size() == 3 || q.size() == 4 && points(q.path("breakpoints"));
            case "watch" -> q.size() == 5 && q.path("frame").isInt()
                    && q.get("frame").intValue() >= 0 && q.get("frame").intValue() < 24
                    && expressions(q.path("expressions"));
            default -> false;
        };
    }

    private static boolean expressions(JsonNode items) {
        if (!items.isArray() || items.size() > 12) return false;
        for (var item : items) {
            if (!item.isTextual() || item.textValue().length() > 120) return false;
        }
        return true;
    }

    private static boolean source(JsonNode text) {
        return text.isTextual() && !text.textValue().contains("\0")
                && text.textValue().getBytes(StandardCharsets.UTF_8).length <= 65536;
    }

    private static boolean points(JsonNode points) {
        if (!points.isObject() || points.size() > 32) return false;
        var fields = points.fields();
        while (fields.hasNext()) {
            var field = fields.next();
            if (!field.getKey().matches("[1-9][0-9]{0,4}") || !field.getValue().isTextual()
                    || field.getValue().textValue().length() > 120) return false;
        }
        return true;
    }
}
