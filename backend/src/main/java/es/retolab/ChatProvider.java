package es.retolab;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
class ChatProvider implements AIProvider {
    private static final URI NVIDIA = URI.create("https://integrate.api.nvidia.com/v1");
    enum Source { NVIDIA, SERVER }
    record Change(@NotNull UUID version, @NotNull Source source, @NotBlank @Size(max = 200) String model,
                  @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) @NotBlank @Size(max = 2048) String apiKey) {
        @Override public String toString() { return "Cambio de proveedor del tutor"; }
    }
    private record Connection(URI endpoint, String key, Info info, UUID workspaceGeneration, Connection fallbackServer) {
        @Override public String toString() { return info.toString(); }
    }

    private static final class PendingTransition {
        final Connection next;
        boolean revoked;
        PendingTransition(Connection next) { this.next = next; }
    }

    private final Db db;
    private final URI serverEndpoint;
    private final RetolabApplication.Settings settings;
    private final Object stateLock = new Object();
    private volatile Connection active;
    private PendingTransition pending;

    ChatProvider(RetolabApplication.Settings settings, Db db) {
        this.settings = settings;
        this.db = db;
        serverEndpoint = approvedEndpoint(settings.aiUrl());
        active = serverConnection();
    }

    private static URI approvedEndpoint(String url) {
        final URI endpoint;
        try {
            endpoint = URI.create(url.strip().replaceFirst("/+$", ""));
        } catch (IllegalArgumentException error) {
            return null;
        }
        boolean local = local(endpoint);
        boolean allowed = endpoint.getHost() != null && endpoint.getUserInfo() == null && endpoint.getQuery() == null
                && endpoint.getFragment() == null && "/v1".equals(endpoint.getPath())
                && (local ? "http".equals(endpoint.getScheme()) : "https".equals(endpoint.getScheme()));
        return allowed ? endpoint : null;
    }

    private static boolean local(URI endpoint) {
        return endpoint != null && ("127.0.0.1".equals(endpoint.getHost()) || "localhost".equals(endpoint.getHost()));
    }

    private Connection serverConnection() {
        return connection(serverEndpoint, settings.aiModel(), settings.aiKey(), false, null, null);
    }

    private Connection temporaryConnection(URI endpoint, String model, String key, UUID workspaceGeneration) {
        return connection(endpoint, model, key, true, workspaceGeneration, serverConnection());
    }

    private Connection connection(URI endpoint, String model, String key, boolean temporary,
                                  UUID workspaceGeneration, Connection fallbackServer) {
        boolean local = local(endpoint);
        boolean configured = endpoint != null && !model.isBlank() && (local || !key.isBlank());
        String provider = NVIDIA.equals(endpoint) ? "NVIDIA API Catalog" :
                local ? "Proveedor local compatible" : "Proveedor Chat Completions";
        return new Connection(endpoint, key, new Info(configured, provider, model,
                endpoint == null ? null : endpoint.toString(), local, UUID.randomUUID(), temporary,
                serverEndpoint == null ? null : serverEndpoint.toString()), workspaceGeneration, fallbackServer);
    }

    private UUID currentWorkspaceGeneration() {
        return db.sql.queryForObject("SELECT generation FROM workspace", UUID.class);
    }

    private static Connection view(Connection current, UUID liveGeneration) {
        if (current.info().temporary() && liveGeneration != null
                && current.workspaceGeneration() != null
                && !liveGeneration.equals(current.workspaceGeneration())) {
            return current.fallbackServer();
        }
        return current;
    }

    private Connection readCommitted() {
        for (int attempt = 0; attempt < 3; attempt++) {
            Connection snapshot = active;
            if (!snapshot.info().temporary()) return snapshot;
            UUID liveGeneration = currentWorkspaceGeneration();
            if (active != snapshot) continue;
            return view(snapshot, liveGeneration);
        }
        Connection snapshot = active;
        if (!snapshot.info().temporary()) return snapshot;
        return view(snapshot, currentWorkspaceGeneration());
    }

    private boolean isGenerationReplaced(Connection connection) {
        if (!connection.info().temporary() || connection.workspaceGeneration() == null) return false;
        UUID live = currentWorkspaceGeneration();
        return live != null && !live.equals(connection.workspaceGeneration());
    }

    @Override public Info info() { return readCommitted().info(); }

    Info info(UUID workspaceGeneration) { return view(active, workspaceGeneration).info(); }

    boolean transitionPending() {
        synchronized (stateLock) {
            return pending != null;
        }
    }

    Info configure(UUID workspace, Change input) {
        URI endpoint = input.source() == Source.NVIDIA ? NVIDIA : serverEndpoint;
        if (endpoint == null) throw Api.invalid("Configura una URL válida para el proveedor del servidor.");
        String model = input.model().strip();
        String key = input.apiKey().strip();
        if (!model.matches("[A-Za-z0-9._:/-]+") || !key.matches("[\\x21-\\x7e]+")) {
            throw Api.invalid("Revisa el identificador del modelo y la clave API.");
        }
        return replaceInWorkspace(workspace, input.version(), temporaryConnection(endpoint, model, key, workspace));
    }

    Info remove(UUID workspace, UUID version) {
        return replaceInWorkspace(workspace, version, serverConnection());
    }

    private Info replaceInWorkspace(UUID workspace, UUID version, Connection next) {
        var holder = new PendingTransition[1];
        Info result = db.write(workspace, () -> {
            holder[0] = replace(workspace, version, next);
            return next.info();
        });
        if (holder[0] != null) {
            boolean wasRevoked;
            synchronized (stateLock) {
                wasRevoked = holder[0].revoked;
            }
            if (wasRevoked) {
                throw new Api(409, "espacio_cambiado", "Los datos se han restaurado o borrado. Recarga antes de guardar.");
            }
        }
        return result;
    }

    void revokeTemporary(UUID replacedGeneration) {
        synchronized (stateLock) {
            if (pending != null && pending.next.info().temporary()
                    && matchesGeneration(pending.next.workspaceGeneration(), replacedGeneration)) {
                pending.revoked = true;
            }
            Connection current = active;
            if (current.info().temporary() && matchesGeneration(current.workspaceGeneration(), replacedGeneration)) {
                active = current.fallbackServer();
            }
        }
    }

    private static boolean matchesGeneration(UUID connectionGeneration, UUID replacedGeneration) {
        return replacedGeneration == null || connectionGeneration == null
                || replacedGeneration.equals(connectionGeneration);
    }

    private PendingTransition replace(UUID workspace, UUID version, Connection next) {
        Tutor.lockQueue(db);
        boolean syncActive = TransactionSynchronizationManager.isSynchronizationActive();
        PendingTransition token = syncActive ? new PendingTransition(next) : null;
        synchronized (stateLock) {
            Connection current = view(active, workspace);
            if (pending != null || !current.info().version().equals(version)) {
                throw new Api(409, "proveedor_cambiado", "La configuración del tutor cambió. Comprueba el proveedor y vuelve a intentarlo.");
            }
            if (syncActive) pending = token;
        }
        try {
            db.sql.update("""
                    UPDATE tutoring SET state='CANCELED'
                    WHERE provider_version=? AND state IN ('QUEUED','RUNNING')
                    """, version);
        } catch (RuntimeException error) {
            if (syncActive) {
                synchronized (stateLock) {
                    if (pending == token) pending = null;
                }
            }
            throw error;
        }
        if (syncActive) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public int getOrder() {
                    return Ordered.HIGHEST_PRECEDENCE;
                }

                @Override
                public void afterCompletion(int status) {
                    synchronized (stateLock) {
                        if (pending != token) return;
                        if (status == STATUS_COMMITTED) {
                            active = token.revoked
                                    ? (next.fallbackServer() != null ? next.fallbackServer() : serverConnection())
                                    : next;
                        }
                        pending = null;
                    }
                }
            });
        } else {
            synchronized (stateLock) {
                active = next;
            }
        }
        return token;
    }

    @Override
    public Answer explain(UUID version, String instructions, JsonNode context, boolean allowCode, BooleanSupplier canceled)
            throws IOException, InterruptedException {
        Connection connection = readCommitted();
        Info info = connection.info();
        if (!info.version().equals(version)) throw new CancellationException();
        if (!info.configured()) throw new IOException("Proveedor no configurado");
        BooleanSupplier obsolete = () -> active != connection || isGenerationReplaced(connection) || canceled.getAsBoolean();
        var models = exchange(connection, "/models", null, 7, obsolete).path("data");
        boolean available = false;
        for (JsonNode model : models) if (info.model().equals(model.path("id").asText())) available = true;
        if (!available) throw new Failure("El proveedor no lista el modelo configurado. Comprueba su identificador.");

        var properties = Map.of("observation", Map.of("type", "string"), "hypothesis", Map.of("type", "string"),
                "nextStep", Map.of("type", "string"), "proposedCode", Map.of("type", List.of("string", "null")));
        var schema = Map.of("type", "object", "additionalProperties", false,
                "properties", properties, "required", List.of("observation", "hypothesis", "nextStep", "proposedCode"));
        var request = new LinkedHashMap<String, Object>(Map.of(
                "model", info.model(),
                "messages", List.of(Map.of("role", "system", "content", instructions),
                        Map.of("role", "user", "content", db.encode(context))),
                "response_format", Map.of("type", "json_schema", "json_schema",
                        Map.of("name", "orientacion", "strict", true, "schema", schema))));
        boolean nvidia = NVIDIA.equals(connection.endpoint());
        request.put(nvidia ? "max_tokens" : "max_completion_tokens", allowCode ? 1800 : 650);
        if (!nvidia) request.put("store", false);
        JsonNode choice = exchange(connection, "/chat/completions", db.encode(request), 45, obsolete).path("choices").path(0);
        if (obsolete.getAsBoolean()) throw new CancellationException();
        String content = choice.path("message").path("content").asText("");
        if (content.isBlank() || !"stop".equals(choice.path("finish_reason").asText())) {
            throw new IOException("La respuesta llegó incompleta");
        }
        Answer answer = db.json.readValue(content, Answer.class);
        if (answer.observation() == null || answer.hypothesis() == null || answer.nextStep() == null) {
            throw new IOException("Respuesta fuera de formato");
        }
        if (!connection.key().isBlank() &&
                Stream.of(answer.observation(), answer.hypothesis(), answer.nextStep(), answer.proposedCode())
                        .filter(Objects::nonNull).anyMatch(text -> text.contains(connection.key()))) {
            throw new Failure("El proveedor incluyó la credencial en su respuesta. Algora descartó la respuesta.");
        }
        String code = allowCode ? Db.checkedText(answer.proposedCode(), 65536, "La propuesta") : null;
        return new Answer(clean(answer.observation(), 1800), clean(answer.hypothesis(), 1800),
                clean(answer.nextStep(), 2400), code);
    }

    private JsonNode exchange(Connection connection, String path, String body, int seconds, BooleanSupplier canceled)
            throws IOException, InterruptedException {
        if (canceled.getAsBoolean()) throw new CancellationException();
        var request = HttpRequest.newBuilder(URI.create(connection.endpoint() + path)).timeout(Duration.ofSeconds(seconds));
        if (!connection.key().isBlank()) request.header("Authorization", "Bearer " + connection.key());
        if (body != null) request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        var response = Http.send(request.build(), 1024 * 1024, seconds, canceled);
        switch (response.statusCode()) {
            case 401, 403 -> throw new Failure("El proveedor rechazó el acceso. Comprueba la clave y los permisos del modelo.");
            case 429 -> throw new Failure("El proveedor limitó la consulta. Comprueba tu cuota antes de reintentar.");
            default -> {
                if (response.statusCode() / 100 != 2) throw new IOException("No se pudo consultar al proveedor");
            }
        }
        return db.json.readTree(response.body());
    }

    private static String clean(String text, int limit) {
        return text.substring(0, text.offsetByCodePoints(0, Math.min(text.codePointCount(0, text.length()), limit)))
                .replace("\0", "");
    }
}
