package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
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
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** T07, T10–T12, T14–T15: frontera HTTP completa con JudgeBridgeFilter -> LocalApiFilter y PG17 real. */
@Testcontainers
class JudgeBridgeApiTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static final String EXT_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String EXT_B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    private static final String EXT_UNAPPROVED = "cccccccccccccccccccccccccccccccc";
    private static final int API_PORT = 8741;
    private static final String WEB_PORT = "5173";
    private static final String HOST = "127.0.0.1:" + API_PORT;
    private static final String ORIGIN_A = "chrome-extension://" + EXT_A;
    private static final String ORIGIN_B = "chrome-extension://" + EXT_B;

    private static JdbcTemplate jdbc;
    private static ObjectMapper json;
    private static Db db;
    private static Practice practice;
    private static Catalog catalog;
    private static Learning learning;

    private JudgeBridgeSecurity security;
    private Path g1FixtureFile;
    @TempDir
    Path g1FixtureDir;
    private JudgeSubmissions judge;
    private Backup backup;
    private MockMvc mvc;
    private JudgeBridgeSecurityTest.MutableClock clock;

    @RestController
    @RequestMapping("/api/v1")
    static class LocalProbeController {
        @GetMapping("/workspace")
        String workspace() { return "ok"; }

        @GetMapping("/backup")
        String backup() { return "ok"; }
    }

    @BeforeAll
    static void setupDatabase() {
        postgres.start();
        var ds = new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        jdbc = new JdbcTemplate(ds);
        json = new ObjectMapper().findAndRegisterModules()
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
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
    void setup() {
        clock = new JudgeBridgeSecurityTest.MutableClock(Instant.parse("2026-12-23T12:00:00Z"), ZoneOffset.UTC);
        jdbc.update("DELETE FROM judge_intent_event");
        jdbc.update("DELETE FROM judge_intent");
        jdbc.update("DELETE FROM judge_profile");
        jdbc.update("DELETE FROM judge_link");
        jdbc.update("DELETE FROM bkt_shadow_snapshot");
        jdbc.update("DELETE FROM elo_shadow_snapshot");
        jdbc.update("DELETE FROM elo_anchor");
        jdbc.update("DELETE FROM fsrs_shadow_snapshot");
        jdbc.update("DELETE FROM learning_observation");
        jdbc.update("DELETE FROM official_result");
        jdbc.update("DELETE FROM tutoring");
        jdbc.update("DELETE FROM execution_case");
        jdbc.update("DELETE FROM execution");
        jdbc.update("DELETE FROM practice_session");
        jdbc.update("DELETE FROM revision");
        jdbc.update("DELETE FROM draft");
        jdbc.update("DELETE FROM study");
        jdbc.update("DELETE FROM classification_change");
        jdbc.update("DELETE FROM test_case");
        jdbc.update("DELETE FROM problem_source");
        jdbc.update("DELETE FROM problem");
        jdbc.update("UPDATE workspace SET settings='{}'::jsonb");

        g1FixtureFile = JudgeBridgeSecurityTest.writeSyntheticG1Fixture(
                g1FixtureDir, clock, Set.of(EXT_A, EXT_B));
        security = new JudgeBridgeSecurity(db, true, Set.of(EXT_A, EXT_B), clock, API_PORT, g1FixtureFile);
        judge = new JudgeSubmissions(db, practice, learning, List.of(security), false, null, security);
        backup = new Backup(db, learning, null, List.of(security));

        var bridgeFilter = new JudgeBridgeFilter(security, json);
        var localFilter = new LocalApiFilter(json, API_PORT, WEB_PORT);
        var api = new JudgeBridgeApi(security, judge, practice, json);
        mvc = MockMvcBuilders.standaloneSetup(api, new LocalProbeController())
                .setControllerAdvice(new ApiErrors())
                .addFilters(bridgeFilter, localFilter)
                .build();
    }

    private UUID generation() {
        return jdbc.queryForObject("SELECT generation FROM workspace", UUID.class);
    }

    private void fixture(int problemId) {
        String fingerprint = "a".repeat(64);
        jdbc.update("""
                INSERT INTO problem(id,title,personal_only,reviewed_source,pedagogy)
                VALUES (?, 'Reto sintético ' || ?, false, ?, '{"level":1,"concepts":["Bucles"]}'::jsonb)
                """, problemId, problemId, fingerprint);
        jdbc.update("""
                INSERT INTO problem_source(problem_id,fingerprint,current,metadata)
                VALUES (?,?,true,'{}'::jsonb)
                """, problemId, fingerprint);
    }

    private String pairAndGetToken(String extensionId, String origin) throws Exception {
        UUID gen = generation();
        MvcResult pairRes = mvc.perform(post("/api/v1/judge/bridge/pair")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST)
                        .header("Origin", "http://127.0.0.1:" + WEB_PORT)
                        .header("Sec-Fetch-Site", "same-origin")
                        .header("X-RetoLab", "1")
                        .header(Api.WORKSPACE, gen.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"extensionId\":\"" + extensionId + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String code = json.readTree(pairRes.getResponse().getContentAsString()).path("code").asText();
        String completeBody = "{\"code\":\"" + code + "\"}";
        MvcResult completeRes = mvc.perform(post("/api/v1/judge-bridge/pair/complete")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST)
                        .header("Origin", origin)
                        .header("Sec-Fetch-Site", "none")
                        .header("Sec-Fetch-Mode", "cors")
                        .header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1")
                        .header("Content-Length", String.valueOf(completeBody.getBytes(StandardCharsets.UTF_8).length))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(completeBody))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", origin))
                .andExpect(header().string("Vary", "Origin"))
                .andReturn();
        return json.readTree(completeRes.getResponse().getContentAsString()).path("token").asText();
    }

    @Test
    void blocksPathTraversalAndEncodingBypassAttempts() throws Exception {
        String[] badUris = {
                "/api/v1/judge-bridge/../backup",
                "/api/v1/judge-bridge/%2e%2e/backup",
                "/api/v1/judge-bridge;a=1",
                "/api/v1/judge-bridge//pending",
                "/api/v1/judge-bridge\\pending",
                "/api/v1/judge-bridge/unknown",
                "/api/v1/judge-bridge/intents/not-a-uuid/claim"
        };
        for (String uri : badUris) {
            MvcResult res = mvc.perform(post(java.net.URI.create("http://" + HOST + uri.replace("\\", "%5c")))
                            .with(req -> {
                                req.setLocalPort(API_PORT);
                                req.setRequestURI(uri);
                                return req;
                            })
                            .header("Host", HOST)
                            .header("Origin", ORIGIN_A)
                            .header("Sec-Fetch-Site", "none")
                            .header("Sec-Fetch-Mode", "cors")
                            .header("Sec-Fetch-Dest", "empty")
                            .header("X-RetoLab-Bridge", "1")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"nonce\":\"nonce_1234\"}"))
                    .andReturn();
            assertThat(res.getResponse().getStatus()).as("uri %s", uri).isIn(403, 404);
            assertThat(res.getResponse().getHeader("Access-Control-Allow-Origin")).isNull();
        }
    }

    @Test
    void enforcesStrictHostOriginAndRejectsBridgeHeaderOutsideBridge() throws Exception {
        String body = "{\"nonce\":\"nonce_1234\"}";
        String[] badHosts = {"localhost:" + API_PORT, "127.0.0.1:9999", "127.0.0.1", "evil.com:" + API_PORT};
        for (String h : badHosts) {
            mvc.perform(post("/api/v1/judge-bridge/pending")
                            .with(req -> { req.setLocalPort(API_PORT); return req; })
                            .header("Host", h)
                            .header("Origin", ORIGIN_A)
                            .header("Sec-Fetch-Site", "none")
                            .header("Sec-Fetch-Mode", "cors")
                            .header("Sec-Fetch-Dest", "empty")
                            .header("X-RetoLab-Bridge", "1")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isForbidden())
                    .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
        }

        // Duplicated Host
        mvc.perform(post("/api/v1/judge-bridge/pending")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST)
                        .header("Host", HOST)
                        .header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none")
                        .header("Sec-Fetch-Mode", "cors")
                        .header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden());

        String[] badOrigins = {
                "http://127.0.0.1:" + WEB_PORT,
                "http://localhost:" + WEB_PORT,
                "chrome-extension://" + EXT_UNAPPROVED,
                "null"
        };
        for (String o : badOrigins) {
            mvc.perform(post("/api/v1/judge-bridge/pending")
                            .with(req -> { req.setLocalPort(API_PORT); return req; })
                            .header("Host", HOST)
                            .header("Origin", o)
                            .header("Sec-Fetch-Site", "none")
                            .header("Sec-Fetch-Mode", "cors")
                            .header("Sec-Fetch-Dest", "empty")
                            .header("X-RetoLab-Bridge", "1")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isForbidden())
                    .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
        }

        // Duplicated Origin
        mvc.perform(post("/api/v1/judge-bridge/pending")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST)
                        .header("Origin", ORIGIN_A)
                        .header("Origin", ORIGIN_B)
                        .header("Sec-Fetch-Site", "none")
                        .header("Sec-Fetch-Mode", "cors")
                        .header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden());

        // X-RetoLab-Bridge en /api/v1/workspace y /api/v1/backup -> 403
        for (String path : List.of("/api/v1/workspace", "/api/v1/backup")) {
            mvc.perform(get(path)
                            .with(req -> { req.setLocalPort(API_PORT); return req; })
                            .header("Host", HOST))
                    .andExpect(status().isOk());
            mvc.perform(get(path)
                            .with(req -> { req.setLocalPort(API_PORT); return req; })
                            .header("Host", HOST)
                            .header("X-RetoLab-Bridge", "1"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("solo_local"));
        }
    }

    @Test
    void rejectsForbiddenHeadersOversizeBodiesAndBadContentTypes() throws Exception {
        String body = "{\"nonce\":\"nonce_1234\"}";
        String token = pairAndGetToken(EXT_A, ORIGIN_A);

        // Cookie
        mvc.perform(post("/api/v1/judge-bridge/pending")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token)
                        .header("Cookie", "sid=abc")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());

        // Transfer-Encoding: chunked
        mvc.perform(post("/api/v1/judge-bridge/pending")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token)
                        .header("Transfer-Encoding", "chunked")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());

        // Content-Encoding: gzip
        mvc.perform(post("/api/v1/judge-bridge/pending")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token)
                        .header("Content-Encoding", "gzip")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());

        // Content-Type: text/plain
        mvc.perform(post("/api/v1/judge-bridge/pending")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.TEXT_PLAIN).content(body))
                .andExpect(status().isUnsupportedMediaType());

        // Body > 4096 bytes
        String huge = "{\"nonce\":\"" + "a".repeat(4100) + "\"}";
        mvc.perform(post("/api/v1/judge-bridge/pending")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(huge))
                .andExpect(status().isPayloadTooLarge());

        // Content-Length mentiroso (10 bytes declarados, 4097 bytes reales en stream)
        byte[] oversizeBytes = huge.getBytes(StandardCharsets.UTF_8);
        mvc.perform(post("/api/v1/judge-bridge/pending")
                        .with(req -> {
                            req.setLocalPort(API_PORT);
                            req.setContent(oversizeBytes);
                            req.removeHeader("Content-Length");
                            req.addHeader("Content-Length", "10");
                            return req;
                        })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isPayloadTooLarge());

        // Método no permitido
        mvc.perform(get("/api/v1/judge-bridge/pending")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", "POST, OPTIONS"));
    }

    @Test
    void handlesOptionsPreflightWithoutBearerAndBlocksOtherExtensionAfterPairing() throws Exception {
        mvc.perform(options("/api/v1/judge-bridge/pending")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty"))
                .andExpect(status().isNoContent())
                .andExpect(header().string("Access-Control-Allow-Origin", ORIGIN_A))
                .andExpect(header().string("Access-Control-Max-Age", "0"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().doesNotExist("Access-Control-Allow-Credentials"))
                .andExpect(result -> assertThat(result.getResponse().getHeader("Vary")).contains("Origin"));

        pairAndGetToken(EXT_A, ORIGIN_A);

        // Otra extensión aprobada en config pero distinta al par activo -> 403 sin ACAO
        mvc.perform(options("/api/v1/judge-bridge/pending")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_B)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));

        // Misma extensión sigue obteniendo 204 sin mutar TTL
        var before = security.status().idleExpiresAt();
        mvc.perform(options("/api/v1/judge-bridge/pending")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty"))
                .andExpect(status().isNoContent())
                .andExpect(header().string("Access-Control-Allow-Origin", ORIGIN_A));
        assertThat(security.status().idleExpiresAt()).isEqualTo(before);
    }

    @Test
    void fullBridgeLifecycleWithoutExposingCodeInPendingOrWritingOfficialResult() throws Exception {
        fixture(116);
        UUID gen = generation();
        String token = pairAndGetToken(EXT_A, ORIGIN_A);
        String source1 = "public class Main { /* SENTINEL_ONE */ }";
        String source2 = "public class Main { /* SENTINEL_TWO */ }";
        var intent1 = judge.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, source1, Language.JAVA, null, "BRIDGE")).intent();
        judge.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, source2, Language.JAVA, null, "BRIDGE"));

        // Estado UI sin secretos
        mvc.perform(get("/api/v1/judge/bridge/pair")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paired").value(true))
                .andExpect(jsonPath("$.extensionId").value(EXT_A))
                .andExpect(result -> assertThat(result.getResponse().getContentAsString()).doesNotContain(token));

        // pending devuelve SOLO la primera entrega y SIN código
        MvcResult pendingRes = mvc.perform(post("/api/v1/judge-bridge/pending")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nonce\":\"nonce_pend1\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String pendingRaw = pendingRes.getResponse().getContentAsString();
        assertThat(pendingRaw).doesNotContain("SENTINEL_ONE").doesNotContain("SENTINEL_TWO");
        JsonNode pendingNode = json.readTree(pendingRaw);
        assertThat(pendingNode.isObject()).isTrue();
        assertThat(pendingNode.path("id").asText()).isEqualTo(intent1.id().toString());
        assertThat(pendingNode.has("code")).isFalse();
        long version1 = pendingNode.path("version").asLong();

        // claim devuelve código exacto una sola vez y <= 512 KiB
        MvcResult claimRes = mvc.perform(post("/api/v1/judge-bridge/intents/" + intent1.id() + "/claim")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nonce\":\"nonce_claim1\",\"version\":" + version1 + "}"))
                .andExpect(status().isOk())
                .andReturn();
        byte[] claimBytes = claimRes.getResponse().getContentAsByteArray();
        assertThat(claimBytes.length).isLessThanOrEqualTo(512 * 1024);
        JsonNode claimNode = json.readTree(claimBytes);
        assertThat(claimNode.path("code").asText()).isEqualTo(source1);
        assertThat(claimNode.path("codeSha256").asText()).isEqualTo(Db.hash(source1));

        // segundo claim con nonce nuevo y version antigua -> 409 sin código
        MvcResult claimAgain = mvc.perform(post("/api/v1/judge-bridge/intents/" + intent1.id() + "/claim")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nonce\":\"nonce_claim2\",\"version\":" + version1 + "}"))
                .andExpect(status().isConflict())
                .andReturn();
        assertThat(claimAgain.getResponse().getContentAsString()).doesNotContain("SENTINEL_ONE");

        // segundo claim con nonce nuevo y version POSTERIOR al claim (mata mutA en frontera HTTP) -> 409 sin código
        MvcResult claimPostVersion = mvc.perform(post("/api/v1/judge-bridge/intents/" + intent1.id() + "/claim")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nonce\":\"nonce_claim_post\",\"version\":" + (version1 + 1) + "}"))
                .andExpect(status().isConflict())
                .andReturn();
        assertThat(claimPostVersion.getResponse().getContentAsString()).doesNotContain("SENTINEL_ONE");

        // replay de nonce -> 409
        mvc.perform(post("/api/v1/judge-bridge/intents/" + intent1.id() + "/claim")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nonce\":\"nonce_claim1\",\"version\":" + version1 + "}"))
                .andExpect(status().isConflict());

        // observed deduplica por eventId y nunca crea filas en official_result
        long claimedVersion = version1 + 1;
        mvc.perform(post("/api/v1/judge-bridge/intents/" + intent1.id() + "/observed")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nonce\":\"nonce_obs1\",\"eventId\":\"ev-1\",\"version\":" + claimedVersion
                                + ",\"remoteId\":\"123456\",\"change\":\"CHANGED\",\"phase\":\"QUEUE\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(true))
                .andExpect(jsonPath("$.duplicateEvent").value(false))
                .andExpect(jsonPath("$.state").value("OBSERVED"));

        mvc.perform(post("/api/v1/judge-bridge/intents/" + intent1.id() + "/observed")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nonce\":\"nonce_obs2\",\"eventId\":\"ev-1\",\"version\":" + claimedVersion
                                + ",\"remoteId\":\"123456\",\"change\":\"CHANGED\",\"phase\":\"QUEUE\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(false))
                .andExpect(jsonPath("$.duplicateEvent").value(true));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result", Integer.class)).isZero();

        // DELETE /judge/bridge/pair revoca inmediatamente
        mvc.perform(delete("/api/v1/judge/bridge/pair")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST)
                        .header("Origin", "http://127.0.0.1:" + WEB_PORT)
                        .header("Sec-Fetch-Site", "same-origin")
                        .header("X-RetoLab", "1")
                        .header(Api.WORKSPACE, gen.toString()))
                .andExpect(status().isNoContent());

        mvc.perform(post("/api/v1/judge-bridge/pending")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nonce\":\"nonce_after_del\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void revokesOnBackupDeleteRestoreAndProfileChangeButNotOnRollback() throws Exception {
        fixture(116);
        UUID gen0 = generation();
        practice.save(116, gen0, new Practice.SaveDraft(null, "public class Main {}", Language.JAVA));
        var exported = backup.export();
        UUID gen1 = generation();
        String token1 = pairAndGetToken(EXT_A, ORIGIN_A);

        // Rollback de Backup.delete con confirmación errónea NO revoca.
        assertThatThrownBy(() -> backup.delete(gen1, "INCORRECTO")).isInstanceOf(Api.class);
        assertThat(security.status().paired()).isTrue();

        // Rollback de Backup.restore en espacio no vacío NO revoca.
        assertThatThrownBy(() -> backup.restore(gen1, exported)).isInstanceOf(Api.class);
        assertThat(security.status().paired()).isTrue();

        // Backup.delete real SÍ revoca.
        backup.delete(gen1, "BORRAR");
        assertThat(security.status().paired()).isFalse();
        mvc.perform(post("/api/v1/judge-bridge/pending")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nonce\":\"nonce_rev1\"}"))
                .andExpect(status().isUnauthorized());

        // Re-emparejar en espacio vacío -> Backup.restore real SÍ revoca.
        UUID gen2 = generation();
        String token2 = pairAndGetToken(EXT_A, ORIGIN_A);
        backup.restore(gen2, exported);
        assertThat(security.status().paired()).isFalse();
        mvc.perform(post("/api/v1/judge-bridge/pending")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nonce\":\"nonce_rev2\"}"))
                .andExpect(status().isUnauthorized());

        // Re-emparejar -> cambio de judge_profile SÍ revoca.
        UUID gen3 = generation();
        String token3 = pairAndGetToken(EXT_A, ORIGIN_A);
        judge.updateProfile(gen3, "987654");
        assertThat(security.status().paired()).isFalse();
        mvc.perform(post("/api/v1/judge-bridge/pending")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token3)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nonce\":\"nonce_rev3\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void unlinkEndpointRevokesActiveSessionAndRejectsReplay() throws Exception {
        fixture(116);
        String token = pairAndGetToken(EXT_A, ORIGIN_A);
        assertThat(security.status().paired()).isTrue();

        // Nonce inválido rechazado
        mvc.perform(post("/api/v1/judge-bridge/unlink")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nonce\":\"bad\"}"))
                .andExpect(status().isBadRequest());

        // Unlink válido -> 204 y revoca bearer
        mvc.perform(post("/api/v1/judge-bridge/unlink")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nonce\":\"nonce_unlink_01\"}"))
                .andExpect(status().isNoContent());

        assertThat(security.status().paired()).isFalse();

        // Replay del bearer antiguo -> 401
        mvc.perform(post("/api/v1/judge-bridge/pending")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nonce\":\"nonce_after_unlink\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void claimReturnsVersionUnlinkChecksWorkspaceAndOptionsEnforcesRateLimit() throws Exception {
        fixture(116);
        UUID gen = generation();
        judge.updateProfile(gen, "12345");
        String token = pairAndGetToken(EXT_A, ORIGIN_A);
        var intent = judge.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class solution{}", Language.JAVA, null, "BRIDGE")).intent();

        // P3-2: ClaimResponse incluye version exacta (version + 1).
        mvc.perform(post("/api/v1/judge-bridge/intents/" + intent.id() + "/claim")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nonce\":\"nonce_claim_ver\",\"version\":" + intent.version() + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(intent.version() + 1))
                .andExpect(jsonPath("$.pairEpoch").value(1));

        // P3-4: si cambia la época del perfil, unlink devuelve 409 espacio_cambiado y revoca sesión.
        jdbc.update("UPDATE judge_profile SET epoch = epoch + 1 WHERE id = 1");
        mvc.perform(post("/api/v1/judge-bridge/unlink")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nonce\":\"nonce_unlink_stale\"}"))
                .andExpect(status().isConflict());
        assertThat(security.status().paired()).isFalse();

        // QA-P2-5: bridgeEnabled=false -> 403 en /judge-bridge/*.
        var disabledSecurity = new JudgeBridgeSecurity(db, false, Set.of(EXT_A), clock, API_PORT);
        var disabledMvc = MockMvcBuilders.standaloneSetup(
                        new JudgeBridgeApi(disabledSecurity, judge, practice, json))
                .setControllerAdvice(new ApiErrors())
                .addFilters(new JudgeBridgeFilter(disabledSecurity, json))
                .build();
        disabledMvc.perform(post("/api/v1/judge-bridge/pending")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer dummy")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nonce\":\"nonce_dis_01\"}"))
                .andExpect(status().isForbidden());

        // QA-P2-5: OPTIONS excediendo cubo (60/min) -> 429.
        int lastStatus = 204;
        for (int i = 0; i < 65; i++) {
            lastStatus = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .options("/api/v1/judge-bridge/pending")
                            .with(req -> { req.setLocalPort(API_PORT); return req; })
                            .header("Host", HOST).header("Origin", ORIGIN_A)
                            .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty"))
                    .andReturn().getResponse().getStatus();
            if (lastStatus == 429) break;
        }
        assertThat(lastStatus).isEqualTo(429);
    }

    @Test
    void profileRejectsDisabledLookupAndPairedObservationAloneCannotStartPolling() throws Exception {
        fixture(116);
        UUID gen = generation();
        var judgeOn = new JudgeSubmissions(db, practice, learning, List.of(security), true, id -> null, security);
        var judgeOff = new JudgeSubmissions(db, practice, learning, List.of(security), false);

        var offMvc = MockMvcBuilders.standaloneSetup(new JudgeApi(judgeOff))
                .setControllerAdvice(new ApiErrors())
                .build();
        offMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/v1/judge/profile")
                        .header(Api.WORKSPACE, gen.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountId\":\"12345\",\"lookupEnabled\":true}"))
                .andExpect(status().isForbidden());

        judgeOn.updateProfile(gen, "12345", true);
        String token = pairAndGetToken(EXT_A, ORIGIN_A);
        var intent = judgeOn.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class solution{}", Language.JAVA, null, "BRIDGE")).intent();
        var onBridgeMvc = MockMvcBuilders.standaloneSetup(new JudgeBridgeApi(security, judgeOn, practice, json))
                .setControllerAdvice(new ApiErrors())
                .addFilters(new JudgeBridgeFilter(security, json))
                .build();
        onBridgeMvc.perform(post("/api/v1/judge-bridge/intents/" + intent.id() + "/claim")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nonce\":\"nonce_on_claim\",\"version\":1}"))
                .andExpect(status().isOk());
        onBridgeMvc.perform(post("/api/v1/judge-bridge/intents/" + intent.id() + "/observed")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST).header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nonce\":\"nonce_on_obs\",\"eventId\":\"ev-poll-on\",\"version\":2,\"remoteId\":\"88001\",\"change\":\"UNCHANGED\",\"phase\":\"SUBMISSION_PAGE\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("CANDIDATE"));
        assertThat(judgeOn.get(intent.id()).nextPollAt()).isNull();
    }

    @Test
    void revocationDuringBodyReadBlocksControllerExecution() throws Exception {
        fixture(116);
        UUID gen = generation();
        judge.updateProfile(gen, "12345");
        String token = pairAndGetToken(EXT_A, ORIGIN_A);
        var intent = judge.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class solution{}", Language.JAVA, null, "BRIDGE")).intent();

        String uri = "/api/v1/judge-bridge/intents/" + intent.id() + "/claim";
        byte[] payload = "{\"nonce\":\"nonce_body_race\",\"version\":1}".getBytes(StandardCharsets.UTF_8);
        var filter = new JudgeBridgeFilter(security, json);

        MockHttpServletRequest req = new MockHttpServletRequest("POST", uri) {
            @Override
            public int getContentLength() {
                return payload.length;
            }

            @Override
            public long getContentLengthLong() {
                return payload.length;
            }

            @Override
            public ServletInputStream getInputStream() {
                ByteArrayInputStream bais = new ByteArrayInputStream(payload);
                return new ServletInputStream() {
                    private boolean revokedOnce = false;

                    @Override public boolean isFinished() { return bais.available() == 0; }
                    @Override public boolean isReady() { return true; }
                    @Override public void setReadListener(ReadListener readListener) {}

                    private void revokeDuringRead() throws IOException {
                        if (!revokedOnce) {
                            revokedOnce = true;
                            String current = Files.readString(g1FixtureFile);
                            String revoked = current
                                    .replace("\"status\": \"ACTIVE\"", "\"status\": \"REVOKED\"")
                                    .replace("\"revoked\": false", "\"revoked\": true")
                                    .replace("\"revokedAt\": null", "\"revokedAt\": \"2026-12-23T12:01:00Z\"");
                            Files.writeString(g1FixtureFile, revoked);
                        }
                    }

                    @Override
                    public int read() throws IOException {
                        revokeDuringRead();
                        return bais.read();
                    }

                    @Override
                    public int read(byte[] b, int off, int len) throws IOException {
                        revokeDuringRead();
                        return bais.read(b, off, len);
                    }
                };
            }
        };
        req.setLocalPort(API_PORT);
        req.addHeader("Host", HOST);
        req.addHeader("Origin", ORIGIN_A);
        req.addHeader("Sec-Fetch-Site", "none");
        req.addHeader("Sec-Fetch-Mode", "cors");
        req.addHeader("Sec-Fetch-Dest", "empty");
        req.addHeader("X-RetoLab-Bridge", "1");
        req.addHeader("Authorization", "Bearer " + token);
        req.addHeader("Content-Length", String.valueOf(payload.length));
        req.setContentType(MediaType.APPLICATION_JSON_VALUE);

        MockHttpServletResponse res = new MockHttpServletResponse();
        var chainCalled = new java.util.concurrent.atomic.AtomicBoolean(false);
        filter.doFilter(req, res, (r, s) -> chainCalled.set(true));

        assertThat(res.getStatus()).isEqualTo(403);
        assertThat(res.getContentAsString()).contains("puente_desactivado");
        assertThat(chainCalled.get()).isFalse();
        assertThat(judge.get(intent.id()).state()).isEqualTo("CANCELED");
        assertThat(judge.get(intent.id()).closeReason()).isEqualTo("bridge_session_ended");
        assertThat(security.status().paired()).isFalse();

        // Con bridge-enabled=true y g1AuthFile=null, JudgeBridgeFilter también responde 403 fail-closed.
        var noG1Security = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, API_PORT);
        var noG1Filter = new JudgeBridgeFilter(noG1Security, json);
        MockHttpServletRequest req2 = new MockHttpServletRequest("POST", uri);
        req2.setLocalPort(API_PORT);
        req2.addHeader("Host", HOST);
        req2.addHeader("Origin", ORIGIN_A);
        req2.addHeader("Sec-Fetch-Site", "none");
        req2.addHeader("Sec-Fetch-Mode", "cors");
        req2.addHeader("Sec-Fetch-Dest", "empty");
        req2.addHeader("X-RetoLab-Bridge", "1");
        req2.addHeader("Authorization", "Bearer " + token);
        req2.setContentType(MediaType.APPLICATION_JSON_VALUE);
        req2.setContent(payload);
        MockHttpServletResponse res2 = new MockHttpServletResponse();
        noG1Filter.doFilter(req2, res2, (r, s) -> {
            throw new AssertionError("No debe invocar la cadena sin manifiesto G1");
        });
        assertThat(res2.getStatus()).isEqualTo(403);
        assertThat(res2.getContentAsString()).contains("puente_desactivado");
    }
}
