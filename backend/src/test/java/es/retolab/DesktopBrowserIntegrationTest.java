package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.BufferedWriter;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Integración real PG17 + BridgeControlSocketServer + JudgeBridgeSecurity + DesktopBrowserApi. */
@Testcontainers
class DesktopBrowserIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static final String EXT_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final int API_PORT = 18741;
    private static final String ORIGIN = "http://127.0.0.1:" + API_PORT;
    private static final String HOST = "127.0.0.1:" + API_PORT;

    private static JdbcTemplate jdbc;
    private static ObjectMapper json;
    private static Db db;
    private static Practice practice;
    private static Catalog catalog;
    private static Learning learning;

    @TempDir
    Path tempDir;

    private JudgeBridgeSecurityTest.MutableClock clock;
    private Path configDir;
    private Path g1FixtureFile;

    @BeforeAll
    static void setupDatabase() {
        postgres.start();
        var ds = new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        jdbc = new JdbcTemplate(ds);
        json = new ObjectMapper().findAndRegisterModules()
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        org.flywaydb.core.Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration").load().migrate();
        db = new Db(jdbc, json, tx);
        practice = new Practice(db);
        catalog = new Catalog(db, practice);
        learning = new Learning(db, catalog, practice);
    }

    @AfterAll
    static void teardown() {
        if (postgres != null) postgres.stop();
    }

    @BeforeEach
    void setup() throws Exception {
        clock = new JudgeBridgeSecurityTest.MutableClock(Instant.parse("2026-12-31T12:00:00Z"), ZoneOffset.UTC);
        configDir = tempDir.resolve("cfg");
        Files.createDirectories(configDir);
        Files.setPosixFilePermissions(configDir, PosixFilePermissions.fromString("rwx------"));
        g1FixtureFile = JudgeBridgeSecurityTest.writeSyntheticG1Fixture(tempDir, clock, Set.of(EXT_A));

        jdbc.update("DELETE FROM judge_intent_event");
        jdbc.update("DELETE FROM judge_intent");
        jdbc.update("DELETE FROM judge_profile");
        jdbc.update("DELETE FROM judge_link");
        jdbc.update("DELETE FROM judge_submission_budget");
        jdbc.update("DELETE FROM judge_poll_scope");
        jdbc.update("DELETE FROM learning_observation");
        jdbc.update("DELETE FROM official_result");
        jdbc.update("DELETE FROM execution_case");
        jdbc.update("DELETE FROM execution");
        jdbc.update("DELETE FROM practice_session");
        jdbc.update("DELETE FROM revision");
        jdbc.update("DELETE FROM draft");
        jdbc.update("DELETE FROM study");
        jdbc.update("DELETE FROM test_case");
        jdbc.update("DELETE FROM problem_source");
        jdbc.update("DELETE FROM problem");

        String fp = "a".repeat(64);
        jdbc.update("""
                INSERT INTO problem(id,title,personal_only,reviewed_source,pedagogy)
                VALUES (116, 'Hola mundo', false, ?, '{"level":1,"concepts":["Entrada y salida"]}'::jsonb)
                """, fp);
        jdbc.update("""
                INSERT INTO problem_source(problem_id,fingerprint,current,metadata)
                VALUES (116,?,true,'{}'::jsonb)
                """, fp);
    }

    private UUID generation() {
        return jdbc.queryForObject("SELECT generation FROM workspace", UUID.class);
    }

    private MockMvc buildMvc(DesktopBrowserService service) {
        return MockMvcBuilders.standaloneSetup(new DesktopBrowserApi(service))
                .setControllerAdvice(new ApiErrors())
                .addFilters(new LocalApiFilter(json, API_PORT, API_PORT))
                .build();
    }

    private org.springframework.test.web.servlet.request.RequestPostProcessor onPort() {
        return req -> {
            req.setLocalPort(API_PORT);
            req.setServerPort(API_PORT);
            return req;
        };
    }

    private String readLineWithTimeout(SocketChannel channel, long timeoutMs) throws Exception {
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        java.nio.ByteBuffer one = java.nio.ByteBuffer.allocate(1);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        while (System.nanoTime() < deadline) {
            one.clear();
            int n = channel.read(one);
            if (n < 0) {
                throw new AssertionError("Socket de control cerrado antes de recibir línea esperada");
            }
            if (n == 0) {
                Thread.sleep(10);
                continue;
            }
            byte b = one.get(0);
            if (b == '\n') {
                return out.toString(StandardCharsets.UTF_8);
            }
            out.write(b);
        }
        throw new AssertionError("Timeout esperando respuesta en socket de control (" + timeoutMs + " ms)");
    }

    @Test
    void firstSelectionStaleGenerationActiveRevokeAndAdversarialRequestsAgainstRealPg17() throws Exception {
        Path sock = tempDir.resolve("run/bridge.sock");
        var bridge = new AtomicReference<JudgeBridgeSecurity>();
        try (BridgeControlSocketServer control = new BridgeControlSocketServer(sock.toString(), API_PORT, bridge::get)) {
            var security = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, API_PORT, g1FixtureFile,
                    false, false, false, "", true, configDir, control);
            bridge.set(security);
            var judge = new JudgeSubmissions(db, practice, learning, List.of(security), false, null, security);
            judge.setControlNotifier(control);
            var browserService = new DesktopBrowserService(
                    db,
                    security,
                    configDir,
                    spec -> switch (spec.id()) {
                        case "brave" -> Optional.of("/usr/bin/brave-browser");
                        case "chrome" -> Optional.of("/usr/bin/google-chrome");
                        default -> Optional.empty();
                    },
                    () -> Optional.of("brave"),
                    clock);
            MockMvc mvc = buildMvc(browserService);
            UUID gen = generation();

            // 1. Peticiones adversariales -> 403/400 sin mutar BD ni disco
            mvc.perform(put("/api/v1/desktop/browser")
                            .with(onPort())
                            .header("Host", HOST)
                            .header("Origin", "http://evil.example")
                            .header("X-RetoLab", "1")
                            .header(Api.WORKSPACE, gen.toString())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"browserId\":\"brave\"}"))
                    .andExpect(status().isForbidden());
            mvc.perform(put("/api/v1/desktop/browser")
                            .with(onPort())
                            .header("Host", HOST)
                            .header("Origin", ORIGIN)
                            .header(Api.WORKSPACE, gen.toString())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"browserId\":\"brave\"}"))
                    .andExpect(status().isForbidden());
            mvc.perform(put("/api/v1/desktop/browser")
                            .with(onPort())
                            .header("Host", HOST)
                            .header("Origin", ORIGIN)
                            .header("X-RetoLab", "1")
                            .header(Api.WORKSPACE, gen.toString())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"browserId\":\"invalid-browser\"}"))
                    .andExpect(status().isBadRequest());
            assertThat(configDir.resolve(DesktopBrowserService.CONFIG_FILE_NAME)).doesNotExist();

            // 2. Primera selección sin sesión activa: persiste 0600 y NO activa manuallyRevoked
            mvc.perform(put("/api/v1/desktop/browser")
                            .with(onPort())
                            .header("Host", HOST)
                            .header("Origin", ORIGIN)
                            .header("X-RetoLab", "1")
                            .header(Api.WORKSPACE, gen.toString())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"browserId\":\"brave\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.revokedPreviousSession").value(false))
                    .andExpect(jsonPath("$.catalog.selectedBrowserId").value("brave"));
            Path cfgFile = configDir.resolve(DesktopBrowserService.CONFIG_FILE_NAME);
            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(cfgFile))).isEqualTo("rw-------");
            assertThat(security.status().manuallyRevoked()).isFalse();

            // 3. Emparejar sesión, crear intento BRIDGE PREPARED y conectar cliente al socket de control
            ProfileProofTestSupport.enroll(security, gen, EXT_A, API_PORT);
            var prepared = judge.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                    UUID.randomUUID(), null, "class Main {}", Language.JAVA, null, "BRIDGE")).intent();
            assertThat(prepared.state()).isEqualTo("PREPARED");

            String token = Files.readString(control.tokenPath(), StandardCharsets.US_ASCII);
            try (SocketChannel client = SocketChannel.open(StandardProtocolFamily.UNIX)) {
                client.connect(UnixDomainSocketAddress.of(sock));
                var writer = new BufferedWriter(Channels.newWriter(client, StandardCharsets.UTF_8));
                writer.write("{\"type\":\"AUTH\",\"protocolVersion\":1,\"token\":\"" + token
                        + "\",\"extensionId\":\"" + EXT_A + "\"}\n");
                writer.flush();
                client.configureBlocking(false);
                assertThat(json.readTree(readLineWithTimeout(client, 5_000L)).path("type").asText()).isEqualTo("BRIDGE_READY");

                // 4. Generación obsoleta -> 409 sin revocar sesión ni alterar disco ni intento
                UUID stale = UUID.randomUUID();
                mvc.perform(put("/api/v1/desktop/browser")
                                .with(onPort())
                                .header("Host", HOST)
                                .header("Origin", ORIGIN)
                                .header("X-RetoLab", "1")
                                .header(Api.WORKSPACE, stale.toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"browserId\":\"chrome\"}"))
                        .andExpect(status().isConflict());
                assertThat(security.status().paired()).isTrue();
                assertThat(Files.readString(cfgFile)).contains("\"brave\"");
                String stateBefore = jdbc.queryForObject(
                        "SELECT state FROM judge_intent WHERE id = ?", String.class, prepared.id());
                assertThat(stateBefore).isEqualTo("PREPARED");

                // 5. Cambio legítimo de navegador revoca sesión, aísla PREPARED->CANCELED y emite SESSION_REVOKED
                mvc.perform(put("/api/v1/desktop/browser")
                                .with(onPort())
                                .header("Host", HOST)
                                .header("Origin", ORIGIN)
                                .header("X-RetoLab", "1")
                                .header(Api.WORKSPACE, gen.toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"browserId\":\"chrome\"}"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.revokedPreviousSession").value(true))
                        .andExpect(jsonPath("$.catalog.selectedBrowserId").value("chrome"));

                assertThat(security.status().paired()).isFalse();
                assertThat(security.status().manuallyRevoked()).isTrue();
                String stateAfter = jdbc.queryForObject(
                        "SELECT state FROM judge_intent WHERE id = ?", String.class, prepared.id());
                assertThat(stateAfter).isEqualTo("CANCELED");
                assertThat(Files.readString(cfgFile)).contains("\"chrome\"");

                JsonNode event = json.readTree(readLineWithTimeout(client, 5_000L));
                assertThat(event.path("type").asText()).isEqualTo("SESSION_REVOKED");
                assertThat(event.path("reason").asText()).isEqualTo("manual_revoke");
            }
        }
    }
}
