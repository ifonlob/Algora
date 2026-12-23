package es.retolab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;

class ChatProviderTest {
    private static final UUID WORKSPACE = UUID.randomUUID();
    private final ObjectMapper json = new ObjectMapper();
    private HttpServer server;
    private ChatProvider provider;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var sql = new JdbcTemplate() {
            @Override public <T> T queryForObject(String query, Class<T> type) {
                return type == UUID.class ? type.cast(WORKSPACE) : null;
            }
            @Override public int update(String query, Object... args) { return 0; }
        };
        var ds = new DriverManagerDataSource("jdbc:h2:mem:");
        var db = new Db(sql, json, new TransactionTemplate(new DataSourceTransactionManager(ds)));
        var settings = new RetolabApplication.Settings("", "", "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                "", "base", false);
        provider = new ChatProvider(settings, db);
        server.start();
    }

    @AfterEach
    void stop() { server.stop(0); }

    @Test
    void sendsKeyAsBearerAndRequestsStructuredAnswerWithoutExposingKeyInContext() throws Exception {
        var auth = new AtomicReference<String>();
        var body = new AtomicReference<JsonNode>();
        String key = "credencial-sintetica";
        var info = provider.configure(WORKSPACE,
                new ChatProvider.Change(provider.info().version(), ChatProvider.Source.SERVER, "fixture", key));
        server.createContext("/v1/models", exchange -> reply(exchange, "{\"data\":[{\"id\":\"fixture\"}]}"));
        server.createContext("/v1/chat/completions", exchange -> {
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            body.set(json.readTree(exchange.getRequestBody()));
            String answer = "{\"observation\":\"Hecho\",\"hypothesis\":\"\",\"nextStep\":\"Prueba\",\"proposedCode\":null}";
            var message = json.createObjectNode().put("content", answer);
            var choices = json.createArrayNode().add(json.createObjectNode().put("finish_reason", "stop").set("message", message));
            reply(exchange, json.writeValueAsString(json.createObjectNode().set("choices", choices)));
        });

        var answer = provider.explain(info.version(), "Ayuda breve", json.createObjectNode().put("reto", 149), false, () -> false);
        assertEquals("Prueba", answer.nextStep());
        assertNull(answer.proposedCode());
        assertEquals("Bearer " + key, auth.get());
        assertEquals("json_schema", body.get().at("/response_format/type").asText());
        assertFalse(body.get().toString().contains(key));
    }

    @Test
    void changingConfigurationDuringModelLookupPreventsSendingCode() {
        UUID version = provider.info().version();
        var sent = new AtomicInteger();
        server.createContext("/v1/models", exchange -> {
            provider.configure(WORKSPACE, new ChatProvider.Change(version, ChatProvider.Source.SERVER, "nuevo", "otra-clave"));
            reply(exchange, "{\"data\":[{\"id\":\"base\"}]}");
        });
        server.createContext("/v1/chat/completions", exchange -> {
            sent.incrementAndGet();
            reply(exchange, "{}");
        });

        assertThrows(CancellationException.class,
                () -> provider.explain(version, "Pista", json.createObjectNode().put("código", "class solution {}"), false, () -> false));
        assertEquals(0, sent.get());
        assertEquals("nuevo", provider.info().model());
    }

    @Test
    void rejectsStructuredAnswersThatEchoTheCredential() throws Exception {
        String key = "credencial-sintetica";
        var info = provider.configure(WORKSPACE,
                new ChatProvider.Change(provider.info().version(), ChatProvider.Source.SERVER, "fixture", key));
        server.createContext("/v1/models", exchange -> reply(exchange, "{\"data\":[{\"id\":\"fixture\"}]}"));
        server.createContext("/v1/chat/completions", exchange -> {
            String answer = json.writeValueAsString(json.createObjectNode().put("observation", "Bearer " + key)
                    .put("hypothesis", "").put("nextStep", "Prueba").putNull("proposedCode"));
            var message = json.createObjectNode().put("content", answer);
            var choices = json.createArrayNode().add(json.createObjectNode().put("finish_reason", "stop").set("message", message));
            reply(exchange, json.writeValueAsString(json.createObjectNode().set("choices", choices)));
        });

        assertThrows(IOException.class, () -> provider.explain(info.version(), "Pista", json.createObjectNode(), false, () -> false));
    }

    private static void reply(HttpExchange exchange, String json) throws IOException {
        try (exchange) {
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
        }
    }
}
