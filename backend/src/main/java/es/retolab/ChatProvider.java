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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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
    private record Connection(URI endpoint, String key, Info info, UUID workspaceGeneration) {
        @Override public String toString() { return info.toString(); }
    }

    private static final class PendingTransition {}

    private final Db db;
    private final URI serverEndpoint;
    private final RetolabApplication.Settings settings;
    private final Object stateLock = new Object();
    private volatile Connection active;
    private PendingTransition pending;
    private final Set<UUID> revokedGenerations = Collections.newSetFromMap(
            new LinkedHashMap<>(16, 0.75f, false) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<UUID, Boolean> eldest) {
                    return size() > 64;
                }
            });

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
        return connection(serverEndpoint, settings.aiModel(), settings.aiKey(), false, null);
    }

    private Connection connection(URI endpoint, String model, String key, boolean temporary, UUID workspaceGeneration) {
        boolean local = local(endpoint);
        boolean configured = endpoint != null && !model.isBlank() && (local || !key.isBlank());
        String provider = NVIDIA.equals(endpoint) ? "NVIDIA API Catalog" :
                local ? "Proveedor local compatible" : "Proveedor Chat Completions";
        return new Connection(endpoint, key, new Info(configured, provider, model,
                endpoint == null ? null : endpoint.toString(), local, UUID.randomUUID(), temporary,
                serverEndpoint == null ? null : serverEndpoint.toString()), workspaceGeneration);
    }

    private UUID currentWorkspaceGeneration() {
        return db.sql.queryForObject("SELECT generation FROM workspace", UUID.class);
    }

    private Connection effectiveConnection(UUID liveGeneration) {
        Connection current = active;
        if (current.info().temporary() && liveGeneration != null
                && current.workspaceGeneration() != null
                && !liveGeneration.equals(current.workspaceGeneration())) {
            synchronized (stateLock) {
                if (active == current) {
                    revokedGenerations.add(current.workspaceGeneration());
                    active = serverConnection();
                }
                return active;
            }
        }
        return current;
    }

    private boolean isStaleGeneration(Connection connection) {
        if (!connection.info().temporary() || connection.workspaceGeneration() == null) return false;
        synchronized (stateLock) {
            if (revokedGenerations.contains(connection.workspaceGeneration())) return true;
        }
        UUID live = currentWorkspaceGeneration();
        return live != null && !live.equals(connection.workspaceGeneration());
    }

    @Override public Info info() { return effectiveConnection(currentWorkspaceGeneration()).info(); }

    Info info(UUID workspaceGeneration) { return effectiveConnection(workspaceGeneration).info(); }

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
        return db.write(workspace, () -> replace(workspace, input.version(), connection(endpoint, model, key, true, workspace)));
    }

    Info remove(UUID workspace, UUID version) {
        return db.write(workspace, () -> replace(workspace, version, serverConnection()));
    }

    void revokeTemporary(UUID replacedGeneration) {
        synchronized (stateLock) {
            if (replacedGeneration != null) revokedGenerations.add(replacedGeneration);
            Connection current = active;
            if (!current.info().temporary()) return;
            if (replacedGeneration != null && current.workspaceGeneration() != null
                    && !replacedGeneration.equals(current.workspaceGeneration())) {
                return;
            }
            active = serverConnection();
        }
    }

    private Info replace(UUID workspace, UUID version, Connection next) {
        Tutor.lockQueue(db);
        Connection current = effectiveConnection(workspace);
        boolean syncActive = TransactionSynchronizationManager.isSynchronizationActive();
        PendingTransition token = new PendingTransition();
        synchronized (stateLock) {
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
                            if (next.info().temporary() && next.workspaceGeneration() != null
                                    && revokedGenerations.contains(next.workspaceGeneration())) {
                                active = serverConnection();
                            } else {
                                active = next;
                            }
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
        return next.info();
    }

    @Override
    public Answer explain(UUID version, String instructions, JsonNode context, boolean allowCode, BooleanSupplier canceled)
            throws IOException, InterruptedException {
        Connection connection = effectiveConnection(currentWorkspaceGeneration());
        Info info = connection.info();
        if (!info.version().equals(version)) throw new CancellationException();
        if (!info.configured()) throw new IOException("Proveedor no configurado");
        BooleanSupplier obsolete = () -> active != connection || isStaleGeneration(connection) || canceled.getAsBoolean();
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
