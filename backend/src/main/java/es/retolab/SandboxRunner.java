package es.retolab;

import com.fasterxml.jackson.core.type.TypeReference;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;

@Component
class SandboxRunner implements CodeRunner {
    private record Job(String state, Result result) {}
    private final RetolabApplication.Settings settings;
    private final Db db;

    SandboxRunner(RetolabApplication.Settings settings, Db db) {
        this.settings = settings;
        this.db = db;
    }

    @Override
    public Map<Language, Profile> profiles() throws IOException, InterruptedException {
        Map<Language, Profile> profiles = db.json.readValue(request("GET", "/profiles", null, 2), new TypeReference<>() {});
        for (var entry : profiles.entrySet()) {
            if (entry.getValue() == null || !entry.getKey().file.equals(entry.getValue().file())
                    || entry.getValue().compiler() == null || entry.getValue().compiler().isBlank()) {
                throw new IOException("Perfil de compilación no reconocido");
            }
        }
        return profiles;
    }

    @Override
    public Result execute(UUID attempt, Language language, String code, String stdin, Consumer<String> phase, BooleanSupplier canceled)
            throws IOException, InterruptedException {
        String path = "/jobs/" + attempt;
        Instant deadline = Instant.now().plusSeconds(17);
        boolean completed = false;
        try {
            request("POST", path, db.encode(Map.of("language", language.name(), "code", code, "stdin", stdin)), 3);
            while (Instant.now().isBefore(deadline)) {
                if (canceled.getAsBoolean()) request("DELETE", path, null, 2);
                Job progress = db.json.readValue(request("GET", path, null, 2), Job.class);
                if (progress.result() != null) {
                    completed = true;
                    return progress.result();
                }
                phase.accept(progress.state());
                Thread.sleep(150);
            }
            throw new IOException("El ejecutor no respondió dentro del plazo");
        } finally {
            if (!completed) {
                // También cubre un POST cuya respuesta se perdió después de aceptar el trabajo.
                boolean interrupted = Thread.interrupted();
                try {
                    request("DELETE", path, null, 2);
                } catch (IOException ignored) {
                    // El proceso tiene su propio límite y terminará aunque el worker no responda.
                } catch (InterruptedException e) {
                    interrupted = true;
                } finally {
                    if (interrupted) Thread.currentThread().interrupt();
                }
            }
        }
    }

    byte[] debug(String body) throws IOException, InterruptedException {
        var response = send("POST", "/debug", body, 8);
        return switch (response.statusCode()) {
            case 200 -> response.body();
            case 400 -> throw Api.invalid("Revisa la línea o condición del punto de pausa.");
            case 404 -> throw Api.missing("La sesión de depuración ya no está disponible.");
            case 409 -> throw Api.conflict("La sesión ha avanzado. Consulta el estado actual.");
            case 429 -> throw Api.busy("Hay otra depuración en curso. Inténtalo al terminar.");
            default -> throw new IOException("Depurador no disponible");
        };
    }

    byte[] analyzeEditor(String body) throws IOException, InterruptedException {
        var response = send("POST", "/editor/analyze", body, 9);
        if (response.statusCode() == 429) throw Api.busy("El análisis del editor está ocupado. Vuelve a intentarlo.");
        if (response.statusCode() != 200) throw new IOException("Análisis del editor no disponible");
        return response.body();
    }

    private byte[] request(String method, String path, String body, int seconds) throws IOException, InterruptedException {
        var response = send(method, path, body, seconds);
        if (response.statusCode() / 100 != 2) throw new IOException("Ejecutor no disponible");
        return response.body();
    }

    private HttpResponse<byte[]> send(String method, String path, String body, int seconds)
            throws IOException, InterruptedException {
        if (settings.runnerToken().length() < 32) throw new IOException("No hay ejecutor configurado");
        URI uri = URI.create(settings.runnerUrl() + path);
        if (!"http".equals(uri.getScheme()) || !"127.0.0.1".equals(uri.getHost()) || uri.getUserInfo() != null
                || uri.getQuery() != null || !path.equals(uri.getPath())) throw new IOException("Ejecutor fuera de loopback");
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(seconds))
                .header("Authorization", "Bearer " + settings.runnerToken());
        if (body != null) request.header("Content-Type", "application/json");
        request.method(method, body != null ? HttpRequest.BodyPublishers.ofString(body) : HttpRequest.BodyPublishers.noBody());
        return Http.send(request.build(), 512 * 1024, seconds);
    }
}
