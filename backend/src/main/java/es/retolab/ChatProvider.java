package es.retolab;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.springframework.stereotype.Component;

@Component
class ChatProvider implements AIProvider {
    private final RetolabApplication.Settings settings;
    private final Db db;
    private final URI endpoint;
    private final Info info;

    ChatProvider(RetolabApplication.Settings settings, Db db) {
        this.settings = settings;
        this.db = db;
        endpoint = URI.create(settings.aiUrl().strip().replaceFirst("/+$", ""));
        boolean local = "127.0.0.1".equals(endpoint.getHost()) || "localhost".equals(endpoint.getHost());
        boolean allowed = endpoint.getHost() != null && endpoint.getUserInfo() == null && endpoint.getQuery() == null
                && endpoint.getFragment() == null && (("https".equals(endpoint.getScheme()) && !local)
                    || ("http".equals(endpoint.getScheme()) && local)) && "/v1".equals(endpoint.getPath());
        info = new Info(allowed && !settings.aiModel().isBlank() && (local || !settings.aiKey().isBlank()),
                local ? "Proveedor local compatible" : "Proveedor Chat Completions",
                settings.aiModel(), endpoint.getHost(), local);
    }

    @Override public Info info() { return info; }

    @Override
    public Answer explain(String instructions, JsonNode context, boolean allowCode, BooleanSupplier canceled)
            throws IOException, InterruptedException {
        if (!info.configured()) throw new IOException("Proveedor no configurado");
        var models = exchange("/models", null, 7, canceled).path("data");
        boolean available = false;
        for (JsonNode model : models) if (info.model().equals(model.path("id").asText())) available = true;
        if (!available) throw new IOException("Modelo no encontrado");

        var properties = Map.of("observation", Map.of("type", "string"), "hypothesis", Map.of("type", "string"),
                "nextStep", Map.of("type", "string"), "proposedCode", Map.of("type", List.of("string", "null")));
        var schema = Map.of("type", "object", "additionalProperties", false,
                "properties", properties, "required", List.of("observation", "hypothesis", "nextStep", "proposedCode"));
        var request = Map.of(
                "model", info.model(), "store", false, "max_completion_tokens", allowCode ? 1800 : 650,
                "messages", List.of(Map.of("role", "system", "content", instructions),
                        Map.of("role", "user", "content", db.encode(context))),
                "response_format", Map.of("type", "json_schema", "json_schema",
                        Map.of("name", "orientacion", "strict", true, "schema", schema)));
        JsonNode choice = exchange("/chat/completions", db.encode(request), 45, canceled).path("choices").path(0);
        String content = choice.path("message").path("content").asText("");
        if (content.isBlank() || !"stop".equals(choice.path("finish_reason").asText())) {
            throw new IOException("La respuesta llegó incompleta");
        }
        Answer answer = db.json.readValue(content, Answer.class);
        if (answer.observation() == null || answer.hypothesis() == null || answer.nextStep() == null) {
            throw new IOException("Respuesta fuera de formato");
        }
        String code = allowCode ? Db.checkedText(answer.proposedCode(), 65536, "La propuesta") : null;
        return new Answer(clean(answer.observation(), 1800), clean(answer.hypothesis(), 1800),
                clean(answer.nextStep(), 2400), code);
    }

    private JsonNode exchange(String path, String body, int seconds, BooleanSupplier canceled)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(endpoint + path)).timeout(Duration.ofSeconds(seconds));
        if (!settings.aiKey().isBlank()) request.header("Authorization", "Bearer " + settings.aiKey());
        if (body != null) request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        var response = Http.send(request.build(), 1024 * 1024, seconds, canceled);
        if (response.statusCode() / 100 != 2) throw new IOException("No se pudo consultar al proveedor");
        return db.json.readTree(response.body());
    }

    private static String clean(String text, int limit) {
        return text.substring(0, text.offsetByCodePoints(0, Math.min(text.codePointCount(0, text.length()), limit)))
                .replace("\0", "");
    }
}
