package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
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

/**
 * TDD offline de G2-B: recibos criptográficos Ed25519 ({@link JudgeReceiptVerifier} /
 * {@link JudgeReceiptOwnershipStore}), bloqueo fail-closed por defecto y flujo completo de
 * recepción automática de veredictos vía {@link JudgePoller} contra un servidor loopback simulado.
 */
@Testcontainers
class JudgeG2BReceiptAndPollingTest {
    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static final String ISSUER = "https://aceptaelreto.com";
    private static final String EXT_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final int API_PORT = 8741;
    private static final int WEB_PORT = 5173;
    private static final String HOST = "127.0.0.1:" + API_PORT;
    private static final Base64.Encoder B64URL = Base64.getUrlEncoder().withoutPadding();

    private static JdbcTemplate jdbc;
    private static ObjectMapper json;
    private static Db db;
    private static Practice practice;
    private static Catalog catalog;
    private static Learning learning;

    private JudgeBridgeSecurityTest.MutableClock clock;
    private KeyPair keyPair;
    private KeyPair otherKeyPair;
    private Path keysetFile;
    private JudgeReceiptVerifier verifier;
    private JudgeReceiptOwnershipStore receiptStore;
    private JudgeBridgeSecurity security;
    private JudgeSubmissions judge;
    private HttpServer mockJudge;
    private JudgeWsClient wsClient;
    private JudgePoller poller;
    private MockMvc mvc;
    private AtomicReference<String> nextJsonBody;
    private AtomicInteger nextHttpStatus;
    private AtomicReference<String> nextRetryAfter;
    private AtomicInteger wsRequests;

    @TempDir
    Path tempDir;

    @BeforeAll
    static void setupDb() {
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
    static void stopDb() {
        if (postgres != null) postgres.stop();
    }

    @BeforeEach
    void setup() throws Exception {
        clock = new JudgeBridgeSecurityTest.MutableClock(
                Instant.now().truncatedTo(ChronoUnit.SECONDS), ZoneOffset.UTC);
        jdbc.update("DELETE FROM judge_intent_event");
        jdbc.update("DELETE FROM judge_intent");
        jdbc.update("DELETE FROM judge_profile");
        jdbc.update("DELETE FROM judge_link");
        jdbc.update("DELETE FROM judge_submission_budget");
        jdbc.update("DELETE FROM judge_poll_scope");
        jdbc.update("UPDATE judge_request_gate SET ticket = NULL, reserved_at = NULL, next_ws_at = '-infinity', next_catalog_at = '-infinity'");
        jdbc.update("DELETE FROM official_result");
        jdbc.update("DELETE FROM learning_observation");
        jdbc.update("DELETE FROM practice_session");
        jdbc.update("DELETE FROM revision");
        jdbc.update("DELETE FROM draft");
        jdbc.update("DELETE FROM study");
        jdbc.update("DELETE FROM problem_source");
        jdbc.update("DELETE FROM problem");

        KeyPairGenerator kpg = KeyPairGenerator.getInstance("Ed25519");
        keyPair = kpg.generateKeyPair();
        otherKeyPair = kpg.generateKeyPair();
        keysetFile = tempDir.resolve("operator-keyset.json");
        writeKeyset("ACTIVE", "aer-test-1", keyPair);

        verifier = new JudgeReceiptVerifier(json, keysetFile, clock);
        receiptStore = new JudgeReceiptOwnershipStore(verifier, clock);
        Path g1Fixture = JudgeBridgeSecurityTest.writeSyntheticG1Fixture(tempDir, clock, Set.of(EXT_A));
        security = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, API_PORT, g1Fixture);
        judge = new JudgeSubmissions(db, practice, learning, List.of(security, receiptStore),
                true, receiptStore, security, receiptStore);

        nextJsonBody = new AtomicReference<>();
        nextHttpStatus = new AtomicInteger(200);
        nextRetryAfter = new AtomicReference<>(null);
        wsRequests = new AtomicInteger(0);

        mockJudge = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockJudge.createContext("/ws/submission/", exchange -> {
            wsRequests.incrementAndGet();
            int status = nextHttpStatus.get();
            if (nextRetryAfter.get() != null) {
                exchange.getResponseHeaders().set("Retry-After", nextRetryAfter.get());
            }
            byte[] bytes = (nextJsonBody.get() == null ? "{}" : nextJsonBody.get())
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (var out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        mockJudge.start();

        URI judgeUri = URI.create("http://127.0.0.1:" + mockJudge.getAddress().getPort());
        wsClient = new JudgeWsClient(judgeUri, json, true, clock);
        poller = new JudgePoller(judge, wsClient, true, clock, Duration.ofSeconds(10), "g2b-test-poller");

        mvc = MockMvcBuilders.standaloneSetup(new JudgeApi(judge))
                .setControllerAdvice(new ApiErrors())
                .addFilters(new LocalApiFilter(json, API_PORT, WEB_PORT))
                .build();
        fixture(116);
    }

    @AfterEach
    void teardown() {
        if (mockJudge != null) {
            mockJudge.stop(0);
        }
    }

    private void fixture(int problemId) {
        String fp = "a".repeat(64);
        jdbc.update("""
                INSERT INTO problem(id,title,personal_only,reviewed_source,pedagogy)
                VALUES (?, 'Reto sintético ' || ?, false, ?, '{"level":1,"concepts":["Bucles"]}'::jsonb)
                """, problemId, problemId, fp);
        jdbc.update("""
                INSERT INTO problem_source(problem_id,fingerprint,current,metadata)
                VALUES (?,?,true,'{}'::jsonb)
                """, problemId, fp);
    }

    private UUID generation() {
        return jdbc.queryForObject("SELECT generation FROM workspace", UUID.class);
    }

    private void writeKeyset(String status, String kid, KeyPair kp) throws IOException {
        Map<String, Object> key = Map.of(
                "kid", kid,
                "publicKeyBase64Url", B64URL.encodeToString(kp.getPublic().getEncoded()),
                "status", status);
        Map<String, Object> doc = Map.of(
                "issuer", ISSUER,
                "audience", JudgeReceiptVerifier.EXPECTED_AUDIENCE,
                "keys", List.of(key));
        Files.writeString(keysetFile, json.writeValueAsString(doc), StandardCharsets.UTF_8);
        Files.setLastModifiedTime(keysetFile, FileTime.from(Instant.now().plusMillis(500 + System.nanoTime() % 10000)));
    }

    private String signReceipt(KeyPair kp, String kid, String alg, String iss, String aud,
                               String sub, String submissionId, int problemId, String language,
                               String jti, long iat, long exp) throws Exception {
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("alg", alg);
        header.put("typ", JudgeReceiptVerifier.EXPECTED_TYPE);
        header.put("kid", kid);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("iss", iss);
        payload.put("aud", aud);
        payload.put("sub", sub);
        payload.put("submission_id", submissionId);
        payload.put("problem_id", problemId);
        payload.put("language", language);
        payload.put("jti", jti);
        payload.put("iat", iat);
        payload.put("exp", exp);
        String h = B64URL.encodeToString(json.writeValueAsBytes(header));
        String p = B64URL.encodeToString(json.writeValueAsBytes(payload));
        byte[] input = (h + "." + p).getBytes(StandardCharsets.US_ASCII);
        Signature sig = Signature.getInstance("Ed25519");
        sig.initSign(kp.getPrivate());
        sig.update(input);
        return h + "." + p + "." + B64URL.encodeToString(sig.sign());
    }

    private String validReceipt(String accountId, String remoteId, int problemId, String lang, String jti)
            throws Exception {
        long now = clock.instant().getEpochSecond();
        return signReceipt(keyPair, "aer-test-1", "EdDSA", ISSUER,
                JudgeReceiptVerifier.EXPECTED_AUDIENCE, accountId, remoteId, problemId, lang, jti, now, now + 240);
    }

    private JudgeSubmissions.Intent prepareObservedCandidate(String accountId, String remoteId, Language lang) {
        UUID gen = generation();
        if (accountId != null) {
            judge.updateProfile(gen, accountId, true);
        }
        var issued = security.startPairing(gen, EXT_A);
        security.completePairing(issued.code(), EXT_A, API_PORT);
        var intent = judge.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class Main {}", lang, null, "BRIDGE")).intent();
        var claimed = judge.claimOne(gen, judge.profile().epoch(),
                security.activePairId(gen).orElseThrow(), intent.id(), intent.version()).orElseThrow();
        var obs = judge.recordObserved(gen, judge.profile().epoch(),
                security.activePairId(gen).orElseThrow(), intent.id(), "ev-" + UUID.randomUUID(),
                claimed.version(), remoteId, "UNCHANGED", "SUBMISSION_PAGE");
        assertThat(obs.state()).isEqualTo("CANDIDATE");
        return judge.get(intent.id());
    }

    @Test
    void disabledByDefaultRejectsReceiptsAndKeepsLookupFalse() throws Exception {
        UUID gen = generation();
        var defaultJudge = new JudgeSubmissions(db, practice, learning, List.of(security), false, null, security, null);
        var defaultMvc = MockMvcBuilders.standaloneSetup(new JudgeApi(defaultJudge))
                .setControllerAdvice(new ApiErrors())
                .addFilters(new LocalApiFilter(json, API_PORT, WEB_PORT))
                .build();

        assertThat(defaultJudge.hasOwnershipSource()).isFalse();
        assertThat(new JudgeReceiptOwnershipStore(verifier, clock).contribute().lookup()).isFalse();

        defaultMvc.perform(post("/api/v1/judge-submissions/{id}/ownership-receipt", UUID.randomUUID())
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST)
                        .header("Origin", "http://127.0.0.1:" + WEB_PORT)
                        .header("Sec-Fetch-Site", "same-origin")
                        .header("X-RetoLab", "1")
                        .header(Api.WORKSPACE, gen.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":1,\"receipt\":\"a.b.c\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("recibos_desactivados"));
    }

    @Test
    void fullG2BFlowWithSignedEd25519ReceiptPollsIqThenAcWaAndCeAndConfirmsManually() throws Exception {
        UUID gen = generation();

        // 1) JAVA: IQ -> AC (con tiempo, memoria y ranking) -> confirmación manual
        var javaIntent = prepareObservedCandidate("12345", "90001", Language.JAVA);
        String javaReceipt = validReceipt("12345", "90001", 116, "JAVA", "jti-java-00001");
        mvc.perform(post("/api/v1/judge-submissions/{id}/ownership-receipt", javaIntent.id())
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST)
                        .header("Origin", "http://127.0.0.1:" + WEB_PORT)
                        .header("Sec-Fetch-Site", "same-origin")
                        .header("X-RetoLab", "1")
                        .header(Api.WORKSPACE, gen.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("version", javaIntent.version(), "receipt", javaReceipt))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("POLLING"));

        nextJsonBody.set("{\"num\":90001,\"user\":{\"id\":12345},\"problem\":{\"num\":116},\"language\":\"JAVA\",\"result\":\"IQ\"}");
        assertThat(poller.pollOnce()).isTrue();
        var afterIq = judge.get(javaIntent.id());
        assertThat(afterIq.state()).isEqualTo("POLLING");
        assertThat(afterIq.remoteVerdictRaw()).isEqualTo("IQ");
        assertThat(afterIq.pollCount()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result", Integer.class)).isZero();

        clock.advance(Duration.ofSeconds(20));
        jdbc.update("UPDATE judge_intent SET next_poll_at = statement_timestamp() WHERE id = ?", javaIntent.id());
        nextJsonBody.set("{\"num\":90001,\"user\":{\"id\":12345},\"problem\":{\"num\":116},\"language\":\"JAVA\",\"result\":\"AC\",\"executionTime\":142,\"memoryUsed\":32768,\"ranking\":7}");
        assertThat(poller.pollOnce()).isTrue();
        var afterAc = judge.get(javaIntent.id());
        assertThat(afterAc.state()).isEqualTo("OBSERVED");
        assertThat(afterAc.remoteEvidence()).isEqualTo("WS_CONTRASTED");
        assertThat(afterAc.remoteVerdict()).isEqualTo("AC");
        assertThat(afterAc.remoteExecutionMs()).isEqualTo(142);
        assertThat(afterAc.remoteMemoryKib()).isEqualTo(32768);
        assertThat(afterAc.remoteRanking()).isEqualTo(7);

        var confirmed = judge.confirm(javaIntent.id(), gen, new JudgeSubmissions.ConfirmRequest(
                afterAc.version(), UUID.randomUUID(), true, "90001", Practice.Verdict.AC,
                LocalDate.of(2026, 12, 28), "G2-B simulado", null, null, null, null, null, null));
        assertThat(confirmed.judgeLink().remoteEvidence()).isEqualTo("WS_CONTRASTED");
        assertThat(confirmed.judgeLink().accountId()).isEqualTo("12345");

        // 2) CE: sin métricas inventadas (executionMs/memoryKib/ranking == null)
        clock.advance(Duration.ofSeconds(20));
        var ceIntent = prepareObservedCandidate("12345", "90002", Language.CPP);
        judge.submitOwnershipReceipt(ceIntent.id(), gen, new JudgeSubmissions.SubmitReceiptRequest(
                ceIntent.version(), validReceipt("12345", "90002", 116, "CPP", "jti-cpp-00002")));
        nextJsonBody.set("{\"num\":90002,\"user\":{\"id\":12345},\"problem\":{\"num\":116},\"language\":\"CPP\",\"result\":\"CE\",\"executionTime\":99,\"memoryUsed\":1024,\"ranking\":1}");
        assertThat(poller.pollOnce()).isTrue();
        var afterCe = judge.get(ceIntent.id());
        assertThat(afterCe.state()).isEqualTo("OBSERVED");
        assertThat(afterCe.remoteVerdict()).isEqualTo("CE");
        assertThat(afterCe.remoteExecutionMs()).isNull();
        assertThat(afterCe.remoteMemoryKib()).isNull();
        assertThat(afterCe.remoteRanking()).isNull();
        assertThat(wsRequests.get()).isEqualTo(3);
    }

    @Test
    void rejectsTamperedAlgNoneUnknownKidRevokedKidExpiredTtlReplayAndClaimMismatches() throws Exception {
        UUID gen = generation();
        var intent = prepareObservedCandidate("12345", "91001", Language.JAVA);
        long now = clock.instant().getEpochSecond();

        // Firma manipulada (otra clave)
        String badSig = signReceipt(otherKeyPair, "aer-test-1", "EdDSA", ISSUER,
                JudgeReceiptVerifier.EXPECTED_AUDIENCE, "12345", "91001", 116, "JAVA", "jti-bad-sig-1", now, now + 120);
        assertThatThrownBy(() -> judge.submitOwnershipReceipt(intent.id(), gen,
                new JudgeSubmissions.SubmitReceiptRequest(intent.version(), badSig)))
                .isInstanceOf(Api.class).satisfies(e -> assertThat(((Api) e).code).isEqualTo("recibo_firma_invalida"));

        // alg=none
        String algNone = signReceipt(keyPair, "aer-test-1", "none", ISSUER,
                JudgeReceiptVerifier.EXPECTED_AUDIENCE, "12345", "91001", 116, "JAVA", "jti-alg-none1", now, now + 120);
        assertThatThrownBy(() -> judge.submitOwnershipReceipt(intent.id(), gen,
                new JudgeSubmissions.SubmitReceiptRequest(intent.version(), algNone)))
                .isInstanceOf(Api.class).satisfies(e -> assertThat(((Api) e).code).isEqualTo("recibo_algoritmo_invalido"));

        // kid desconocido
        String badKid = signReceipt(keyPair, "aer-unknown", "EdDSA", ISSUER,
                JudgeReceiptVerifier.EXPECTED_AUDIENCE, "12345", "91001", 116, "JAVA", "jti-bad-kid-1", now, now + 120);
        assertThatThrownBy(() -> judge.submitOwnershipReceipt(intent.id(), gen,
                new JudgeSubmissions.SubmitReceiptRequest(intent.version(), badKid)))
                .isInstanceOf(Api.class).satisfies(e -> assertThat(((Api) e).code).isEqualTo("recibo_clave_desconocida"));

        // TTL > 5 min
        String longTtl = signReceipt(keyPair, "aer-test-1", "EdDSA", ISSUER,
                JudgeReceiptVerifier.EXPECTED_AUDIENCE, "12345", "91001", 116, "JAVA", "jti-long-ttl1", now, now + 600);
        assertThatThrownBy(() -> judge.submitOwnershipReceipt(intent.id(), gen,
                new JudgeSubmissions.SubmitReceiptRequest(intent.version(), longTtl)))
                .isInstanceOf(Api.class).satisfies(e -> assertThat(((Api) e).code).isEqualTo("recibo_ttl_excesivo"));

        // Expirado
        String expired = signReceipt(keyPair, "aer-test-1", "EdDSA", ISSUER,
                JudgeReceiptVerifier.EXPECTED_AUDIENCE, "12345", "91001", 116, "JAVA", "jti-expired-1", now - 200, now - 10);
        assertThatThrownBy(() -> judge.submitOwnershipReceipt(intent.id(), gen,
                new JudgeSubmissions.SubmitReceiptRequest(intent.version(), expired)))
                .isInstanceOf(Api.class).satisfies(e -> assertThat(((Api) e).code).isEqualTo("recibo_expirado"));

        // Discrepancia en cuenta / envío / problema / lenguaje
        for (String[] mismatch : new String[][] {
                {"99999", "91001", "116", "JAVA", "jti-mm-sub-1"},
                {"12345", "99999", "116", "JAVA", "jti-mm-rem-1"},
                {"12345", "91001", "117", "JAVA", "jti-mm-prb-1"},
                {"12345", "91001", "116", "CPP", "jti-mm-lng-1"},
        }) {
            String r = validReceipt(mismatch[0], mismatch[1], Integer.parseInt(mismatch[2]), mismatch[3], mismatch[4]);
            assertThatThrownBy(() -> judge.submitOwnershipReceipt(intent.id(), gen,
                    new JudgeSubmissions.SubmitReceiptRequest(intent.version(), r)))
                    .isInstanceOf(Api.class).satisfies(e -> assertThat(((Api) e).code).isEqualTo("recibo_discrepancia"));
        }

        // Recibo válido entra a POLLING y su replay jti se rechaza
        String okReceipt = validReceipt("12345", "91001", 116, "JAVA", "jti-valid-rep");
        var polling = judge.submitOwnershipReceipt(intent.id(), gen,
                new JudgeSubmissions.SubmitReceiptRequest(intent.version(), okReceipt));
        assertThat(polling.state()).isEqualTo("POLLING");
        assertThat(receiptStore.find(intent.id())).isNotNull();

        // updateProfile (invocado en prepareObservedCandidate) revoca la prueba anterior en memoria.
        var intent2 = prepareObservedCandidate("12345", "91001", Language.JAVA);
        assertThat(receiptStore.find(polling.id())).isNull();
        assertThatThrownBy(() -> judge.submitOwnershipReceipt(intent2.id(), gen,
                new JudgeSubmissions.SubmitReceiptRequest(intent2.version(), okReceipt)))
                .isInstanceOf(Api.class).satisfies(e -> assertThat(((Api) e).code).isEqualTo("recibo_repetido"));

        // Revocación en caliente de kid invalida inmediatamente una prueba activa y bloquea el GET (0 peticiones HTTP).
        String revokeReceipt = validReceipt("12345", "91001", 116, "JAVA", "jti-revoke-kid-1");
        var pollingRevoke = judge.submitOwnershipReceipt(intent2.id(), gen,
                new JudgeSubmissions.SubmitReceiptRequest(intent2.version(), revokeReceipt));
        assertThat(pollingRevoke.state()).isEqualTo("POLLING");
        assertThat(receiptStore.find(pollingRevoke.id())).isNotNull();

        writeKeyset("REVOKED", "aer-test-1", keyPair);
        assertThat(receiptStore.find(pollingRevoke.id())).isNull();
        assertThat(poller.pollOnce()).isFalse();
        assertThat(wsRequests.get()).isZero();
    }

    @Test
    void handles429RetryAfterMalformedJsonAndProfileRevocationSafely() throws Exception {
        UUID gen = generation();
        var intent = prepareObservedCandidate("12345", "92001", Language.JAVA);
        judge.submitOwnershipReceipt(intent.id(), gen, new JudgeSubmissions.SubmitReceiptRequest(
                intent.version(), validReceipt("12345", "92001", 116, "JAVA", "jti-429-00001")));

        // JSON malformado pasa a RECONCILE sin escribir official_result.
        nextHttpStatus.set(200);
        nextJsonBody.set("{not-json");
        assertThat(poller.pollOnce()).isTrue();
        var afterBadJson = judge.get(intent.id());
        assertThat(afterBadJson.state()).isEqualTo("RECONCILE");
        assertThat(afterBadJson.remoteErrorCode()).isEqualTo("invalid_json");

        // HTTP 429 con Retry-After detiene el ámbito global.
        clock.advance(Duration.ofSeconds(20));
        var intent429 = prepareObservedCandidate("12345", "92002", Language.JAVA);
        judge.submitOwnershipReceipt(intent429.id(), gen, new JudgeSubmissions.SubmitReceiptRequest(
                intent429.version(), validReceipt("12345", "92002", 116, "JAVA", "jti-429-00002")));
        nextHttpStatus.set(429);
        nextRetryAfter.set("120");
        nextJsonBody.set("{\"error\":\"rate_limited\"}");
        assertThat(poller.pollOnce()).isTrue();
        assertThat(judge.get(intent429.id()).state()).isEqualTo("RECONCILE");
        assertThat(judge.get(intent429.id()).remoteErrorCode()).isEqualTo("http_429");
        assertThat(poller.isScopeStopped()).isTrue();
        assertThat(poller.blockedUntil()).isEqualTo(clock.instant().plusSeconds(120));

        // Limpiar parada de prueba para verificar revocación de recibos al cancelar un intento.
        judge.clearScopeStop();
        var intentCancel = prepareObservedCandidate("12345", "92003", Language.JAVA);
        judge.submitOwnershipReceipt(intentCancel.id(), gen, new JudgeSubmissions.SubmitReceiptRequest(
                intentCancel.version(), validReceipt("12345", "92003", 116, "JAVA", "jti-rev-00003")));
        assertThat(receiptStore.find(intentCancel.id())).isNotNull();
        judge.cancel(intentCancel.id(), gen);
        assertThat(receiptStore.find(intentCancel.id())).isNull();
    }

    @Test
    void enforcesStrictJwsHeaderUtf8RedactionKeysetHardeningNonConsumingCanPollFalseAndJvmRestartFailClosed()
            throws Exception {
        UUID gen = generation();
        long now = clock.instant().getEpochSecond();

        // 1) Cabecera crit y cabeceras extra (jwk/b64) rechazadas
        for (Map<String, Object> badHeader : List.<Map<String, Object>>of(
                Map.of("alg", "EdDSA", "kid", "aer-test-1", "crit", List.of("exp")),
                Map.of("alg", "EdDSA", "kid", "aer-test-1", "jwk", Map.of("kty", "OKP")),
                Map.of("alg", "EdDSA", "kid", "aer-test-1", "b64", false))) {
            Map<String, Object> payload = Map.of(
                    "iss", ISSUER,
                    "aud", JudgeReceiptVerifier.EXPECTED_AUDIENCE,
                    "sub", "12345",
                    "submission_id", "93001",
                    "problem_id", 116,
                    "language", "JAVA",
                    "jti", "jti-hdr-" + UUID.randomUUID().toString().substring(0, 8),
                    "iat", now,
                    "exp", now + 120);
            String h = B64URL.encodeToString(json.writeValueAsBytes(badHeader));
            String p = B64URL.encodeToString(json.writeValueAsBytes(payload));
            Signature sig = Signature.getInstance("Ed25519");
            sig.initSign(keyPair.getPrivate());
            sig.update((h + "." + p).getBytes(StandardCharsets.US_ASCII));
            String token = h + "." + p + "." + B64URL.encodeToString(sig.sign());
            assertThatThrownBy(() -> verifier.verify(token))
                    .isInstanceOf(Api.class)
                    .satisfies(e -> assertThat(((Api) e).code).isEqualTo("recibo_invalido"));
        }

        // 2) UTF-8 malformado rechazado
        byte[] invalidUtf8 = new byte[] { '{', '"', 'a', '"', ':', (byte) 0xFF, '}' };
        String badH = B64URL.encodeToString(invalidUtf8);
        String okP = B64URL.encodeToString("{\"iss\":\"x\"}".getBytes(StandardCharsets.UTF_8));
        Signature sigUtf8 = Signature.getInstance("Ed25519");
        sigUtf8.initSign(keyPair.getPrivate());
        sigUtf8.update((badH + "." + okP).getBytes(StandardCharsets.US_ASCII));
        String utf8Token = badH + "." + okP + "." + B64URL.encodeToString(sigUtf8.sign());
        assertThatThrownBy(() -> verifier.verify(utf8Token))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).code).isEqualTo("recibo_invalido"));

        // 3) Base64URL no canónico (flip incondicional de bit sobrante bajo en firma Ed25519 de 64 bytes)
        String validTok = validReceipt("12345", "93001", 116, "JAVA", "jti-canon-0001");
        String[] parts = validTok.split("\\.");
        byte[] sigRaw = Base64.getUrlDecoder().decode(parts[2]);
        assertThat(sigRaw.length).isEqualTo(64);
        String b64Alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        char last = parts[2].charAt(parts[2].length() - 1);
        char mutated = b64Alphabet.charAt(b64Alphabet.indexOf(last) ^ 1);
        String nonCanonicalSig = parts[2].substring(0, parts[2].length() - 1) + mutated;
        assertThat(Base64.getUrlDecoder().decode(nonCanonicalSig)).isEqualTo(sigRaw);
        String nonCanonicalTok = parts[0] + "." + parts[1] + "." + nonCanonicalSig;
        assertThatThrownBy(() -> verifier.verify(nonCanonicalTok))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).code).isEqualTo("recibo_invalido"));

        // 4) Redacción en toString() de todos los records sensibles
        String secretToken = "eyJhbGciOiJFZERTQSJ9.secretpayload.secretsig";
        assertThat(new JudgeSubmissions.SubmitReceiptRequest(1L, secretToken).toString())
                .doesNotContain(secretToken).contains("REDACTED");
        var verified = verifier.verify(validTok);
        assertThat(verified.toString())
                .doesNotContain("jti-canon-0001").doesNotContain("12345").doesNotContain("93001").contains("REDACTED");
        var proof = new JudgeOwnership.Proof(UUID.randomUUID(), gen, JudgeSubmissions.JUDGE, 1L,
                "12345", "93001", 116, Language.JAVA);
        assertThat(proof.toString())
                .doesNotContain("12345").doesNotContain("93001").contains("REDACTED");
        var storedProof = new JudgeReceiptOwnershipStore.StoredProof(proof, "aer-test-1", "jti-canon-0001", clock.instant());
        assertThat(storedProof.toString())
                .doesNotContain("jti-canon-0001").doesNotContain("12345").doesNotContain("93001").contains("REDACTED");

        // 5) Keyset symlink rechazado, sustitución de igual tamaño/mtime detectada y revocación total apaga isConfigured
        Path linkPath = tempDir.resolve("symlink-keyset.json");
        Files.createSymbolicLink(linkPath, keysetFile);
        var symlinkVerifier = new JudgeReceiptVerifier(json, linkPath, clock);
        assertThat(symlinkVerifier.isConfigured()).isFalse();
        assertThatThrownBy(() -> symlinkVerifier.verify(validTok))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).code).isEqualTo("recibos_desactivados"));

        // Sustitución de igual tamaño y mismo mtime (aer-test-1 -> aer-test-2, misma clave) invalida caché por SHA-256
        FileTime fixedTime = FileTime.from(Instant.parse("2026-12-28T18:00:00Z"));
        writeKeyset("ACTIVE", "aer-test-1", keyPair);
        Files.setLastModifiedTime(keysetFile, fixedTime);
        assertThat(verifier.isKeyActive("aer-test-1")).isTrue();
        writeKeyset("ACTIVE", "aer-test-2", keyPair);
        Files.setLastModifiedTime(keysetFile, fixedTime);
        assertThat(verifier.isKeyActive("aer-test-1")).isFalse();
        assertThat(verifier.isKeyActive("aer-test-2")).isTrue();
        // Todas las claves revocadas -> isConfigured() == false
        writeKeyset("REVOKED", "aer-test-2", keyPair);
        assertThat(verifier.isConfigured()).isFalse();
        // Restaurar clave activa para las pruebas siguientes
        writeKeyset("ACTIVE", "aer-test-1", keyPair);
        assertThat(verifier.isConfigured()).isTrue();

        // 6) canPoll=false (parada 429 activa) NO consume jti; al levantarse la parada se usa una sola vez
        var intentStop = prepareObservedCandidate("12345", "93005", Language.JAVA);
        String reusableReceipt = validReceipt("12345", "93005", 116, "JAVA", "jti-stop-reuse");
        judge.recordScopeStop(429, clock.instant().plusSeconds(60), "Stop test");
        assertThatThrownBy(() -> judge.submitOwnershipReceipt(intentStop.id(), gen,
                new JudgeSubmissions.SubmitReceiptRequest(intentStop.version(), reusableReceipt)))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).code).isEqualTo("ambito_detenido"));
        assertThat(receiptStore.find(intentStop.id())).isNull();
        // Al levantar la parada, el mismo recibo no fue consumido y sí entra a POLLING
        judge.clearScopeStop();
        var afterLift = judge.submitOwnershipReceipt(intentStop.id(), gen,
                new JudgeSubmissions.SubmitReceiptRequest(intentStop.version(), reusableReceipt));
        assertThat(afterLift.state()).isEqualTo("POLLING");
        // Un segundo intento con ese mismo recibo sí se rechaza como replay
        var intentReplay = prepareObservedCandidate("12345", "93005", Language.JAVA);
        assertThatThrownBy(() -> judge.submitOwnershipReceipt(intentReplay.id(), gen,
                new JudgeSubmissions.SubmitReceiptRequest(intentReplay.version(), reusableReceipt)))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).code).isEqualTo("recibo_repetido"));

        // 7) Reinicio inesperado de JVM con intento en POLLING: RAM vacía -> RECONCILE sin GET ni débito de presupuesto
        var intentJvm = prepareObservedCandidate("12345", "93006", Language.JAVA);
        String jvmReceipt = validReceipt("12345", "93006", 116, "JAVA", "jti-jvm-restart");
        var jvmPolling = judge.submitOwnershipReceipt(intentJvm.id(), gen,
                new JudgeSubmissions.SubmitReceiptRequest(intentJvm.version(), jvmReceipt));
        assertThat(jvmPolling.state()).isEqualTo("POLLING");
        jdbc.update("UPDATE judge_request_gate SET ticket = NULL, reserved_at = NULL, next_ws_at = '-infinity', next_catalog_at = '-infinity'");
        int wsBefore = wsRequests.get();

        var freshStore = new JudgeReceiptOwnershipStore(new JudgeReceiptVerifier(json, keysetFile, clock), clock);
        var freshJudge = new JudgeSubmissions(db, practice, learning, List.of(security, freshStore),
                true, freshStore, security, freshStore);
        var freshPoller = new JudgePoller(freshJudge, wsClient, true, clock, Duration.ofSeconds(10), "restarted-poller");
        freshPoller.recoverLeasesOnStartup();
        assertThat(freshPoller.pollOnce()).isFalse();
        var afterRestart = freshJudge.get(intentJvm.id());
        assertThat(afterRestart.state()).isEqualTo("RECONCILE");
        assertThat(afterRestart.remoteErrorCode()).isEqualTo("ownership_unverified");
        assertThat(wsRequests.get()).isEqualTo(wsBefore);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM judge_submission_budget", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result", Integer.class)).isZero();

        // 8) deleteProfile y onWorkspaceReplaced revocan recibos en RAM
        var intentDel = prepareObservedCandidate("12345", "93007", Language.JAVA);
        judge.submitOwnershipReceipt(intentDel.id(), gen, new JudgeSubmissions.SubmitReceiptRequest(
                intentDel.version(), validReceipt("12345", "93007", 116, "JAVA", "jti-del-prof-1")));
        assertThat(receiptStore.find(intentDel.id())).isNotNull();
        judge.deleteProfile(gen);
        assertThat(receiptStore.find(intentDel.id())).isNull();
    }
}
