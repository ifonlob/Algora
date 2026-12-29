package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** TDD de la máquina de estados G2-A++ y compuerta atómica de un solo uso /authorize-submit. */
@Testcontainers
class JudgeG2APlusPlusAutoSubmitTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static final String EXT_A = "liokkefmgjlcllmdpdggpofhofifmbho";
    private static final int API_PORT = 8741;
    private static final String ORIGIN_A = "chrome-extension://" + EXT_A;
    private static final String HOST = "127.0.0.1:" + API_PORT;
    private static final String CODE_JAVA = "class Main { public static void main(String[] a) { System.out.println(\"Hola\"); } }\n";

    private static JdbcTemplate jdbc;
    private static ObjectMapper json;
    private static Db db;
    private static Practice practice;
    private static Catalog catalog;
    private static Learning learning;

    @TempDir
    Path tempDir;

    private Path g1File;
    private JudgeBridgeSecurityTest.MutableClock clock;
    private UUID workspaceGen;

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
        clock = new JudgeBridgeSecurityTest.MutableClock(
                Instant.now().truncatedTo(ChronoUnit.SECONDS), ZoneOffset.UTC);
        jdbc.update("DELETE FROM judge_poll_scope");
        jdbc.update("DELETE FROM judge_intent_event");
        jdbc.update("DELETE FROM judge_intent");
        jdbc.update("DELETE FROM judge_profile");
        jdbc.update("DELETE FROM judge_link");
        jdbc.update("DELETE FROM learning_observation");
        jdbc.update("DELETE FROM official_result");
        jdbc.update("DELETE FROM practice_session");
        jdbc.update("DELETE FROM revision");
        jdbc.update("DELETE FROM problem_source");
        jdbc.update("DELETE FROM problem");
        String fp = Db.hash("problem-116-g2app");
        jdbc.update("""
                INSERT INTO problem(id,title,personal_only,reviewed_source,pedagogy)
                VALUES (116, 'Hola mundo', false, ?, '{"level":1,"concepts":["Bucles"]}'::jsonb)
                """, fp);
        jdbc.update("""
                INSERT INTO problem_source(problem_id,fingerprint,current,metadata)
                VALUES (116, ?, true, '{}'::jsonb)
                """, fp);
        workspaceGen = jdbc.queryForObject("SELECT generation FROM workspace", UUID.class);
        g1File = tempDir.resolve("g1-auth.json");
    }

    private void writeG1(boolean includeG2AppScopes, boolean revoked) throws IOException {
        LocalDate received = clock.instant().atZone(ZoneOffset.UTC).toLocalDate();
        LocalDate until = received.plusDays(60);
        String scopes = includeG2AppScopes
                ? "[\"form_autofill\",\"passive_submission_id\",\"passive_submission_verdict\",\"local_private_storage\",\"direct_ce_only\",\"user_initiated_auto_submit\",\"background_submission_tab\"]"
                : "[\"form_autofill\",\"passive_submission_id\",\"passive_submission_verdict\",\"local_private_storage\",\"direct_ce_only\"]";
        Files.writeString(g1File, """
                {
                  "schemaVersion": 1,
                  "gate": "G1",
                  "status": "%s",
                  "revoked": %s,
                  "revokedAt": %s,
                  "mode": "G2_A_EXPERIMENTAL",
                  "operator": "aceptaelreto.com",
                  "provenance": "https://aceptaelreto.com/doc/contact.php",
                  "receivedDate": "%s",
                  "validUntil": "%sT23:00:00Z",
                  "manualSubmitOnly": true,
                  "lookupAllowed": false,
                  "scopes": %s,
                  "browsers": ["chrome", "chromium", "brave"],
                  "languages": ["JAVA", "C", "CPP"],
                  "allowedExtensionIds": ["%s"]
                }
                """.formatted(
                revoked ? "REVOKED" : "ACTIVE",
                revoked,
                revoked ? "\"2026-12-29T00:00:00Z\"" : "null",
                received, until, scopes, EXT_A), StandardCharsets.UTF_8);
    }

    private record Harness(JudgeBridgeSecurity security, JudgeSubmissions judge, MockMvc mvc, String token) {}

    private Harness createHarness(boolean autoSubmitFlag, boolean bgTabFlag, boolean manifestHas7Scopes) throws Exception {
        writeG1(manifestHas7Scopes, false);
        var security = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, API_PORT,
                g1File, true, autoSubmitFlag, bgTabFlag);
        var judge = new JudgeSubmissions(db, practice, learning, List.of(security), false, null, security, null);
        var api = new JudgeBridgeApi(security, judge, practice, json);
        var mvc = MockMvcBuilders.standaloneSetup(api, new JudgeApi(judge))
                .setControllerAdvice(new ApiErrors())
                .addFilters(new JudgeBridgeFilter(security, json))
                .build();
        var issued = security.startPairing(workspaceGen, EXT_A);
        var session = security.completePairing(issued.code(), EXT_A, API_PORT);
        return new Harness(security, judge, mvc, session.token());
    }

    private MvcResult bridgePost(Harness h, String path, Object payload) throws Exception {
        String body = json.writeValueAsString(payload);
        return h.mvc().perform(post(path)
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST)
                        .header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none")
                        .header("Sec-Fetch-Mode", "cors")
                        .header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1")
                        .header("Authorization", "Bearer " + h.token())
                        .header("Content-Length", String.valueOf(body.getBytes(StandardCharsets.UTF_8).length))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn();
    }

    private static String nonce() {
        return "n-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    @Test
    void singleUseAuthorizeSubmitLifecycleIdempotencyAndNoDoubleAuthorization() throws Exception {
        Harness h = createHarness(true, true, true);
        UUID opId = UUID.randomUUID();
        var prep = h.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                opId, null, CODE_JAVA, Language.JAVA, null, "BRIDGE", true));
        assertThat(prep.created()).isTrue();
        assertThat(prep.intent().observedPhase()).isEqualTo("AUTO_SUBMIT_PREPARED");

        // Doble clic con mismo clientOperationId es idempotente; cambiar autoSubmit a false choca 409
        var replay = h.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                opId, null, CODE_JAVA, Language.JAVA, null, "BRIDGE", true));
        assertThat(replay.created()).isFalse();
        assertThat(replay.intent().id()).isEqualTo(prep.intent().id());
        assertThatThrownBy(() -> h.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE", true)))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).code).isEqualTo("envio_auto_en_curso"));
        assertThatThrownBy(() -> h.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                opId, null, CODE_JAVA, Language.JAVA, null, "BRIDGE", false)))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).status).isEqualTo(409));

        // /pending y /claim exponen autoSubmitAuthorized=true
        MvcResult pend = bridgePost(h, "/api/v1/judge-bridge/pending", new JudgeBridgeApi.PendingRequest(nonce()));
        assertThat(pend.getResponse().getStatus()).isEqualTo(200);
        JsonNode pendJson = json.readTree(pend.getResponse().getContentAsString());
        assertThat(pendJson.path("autoSubmitAuthorized").asBoolean()).isTrue();

        MvcResult claimRes = bridgePost(h, "/api/v1/judge-bridge/intents/" + prep.intent().id() + "/claim",
                new JudgeBridgeApi.ClaimRequest(nonce(), prep.intent().version()));
        assertThat(claimRes.getResponse().getStatus()).isEqualTo(200);
        JsonNode claimJson = json.readTree(claimRes.getResponse().getContentAsString());
        assertThat(claimJson.path("autoSubmitAuthorized").asBoolean()).isTrue();
        long ver = claimJson.path("version").asLong();
        String sha = claimJson.path("codeSha256").asText();

        // Progreso monótono: BG_TAB_OPENING -> FORM_RECOGNIZED -> INTEGRITY_VERIFIED
        for (String ph : List.of("BG_TAB_OPENING", "FORM_RECOGNIZED", "INTEGRITY_VERIFIED")) {
            MvcResult pr = bridgePost(h, "/api/v1/judge-bridge/intents/" + prep.intent().id() + "/progress",
                    new JudgeBridgeApi.ProgressRequest(nonce(), "ev-" + ph, ver, ph, null, null));
            assertThat(pr.getResponse().getStatus()).isEqualTo(200);
            JsonNode prJson = json.readTree(pr.getResponse().getContentAsString());
            assertThat(prJson.path("applied").asBoolean()).isTrue();
            assertThat(prJson.path("observedPhase").asText()).isEqualTo(ph);
            ver = prJson.path("version").asLong();
        }

        // Discrepancia de SHA/lenguaje/problema rechaza /authorize-submit sin consumir el intento
        assertThat(bridgePost(h, "/api/v1/judge-bridge/intents/" + prep.intent().id() + "/authorize-submit",
                new JudgeBridgeApi.AuthorizeSubmitRequest(nonce(), ver, 116, Language.CPP, sha))
                .getResponse().getStatus()).isEqualTo(409);
        assertThat(bridgePost(h, "/api/v1/judge-bridge/intents/" + prep.intent().id() + "/authorize-submit",
                new JudgeBridgeApi.AuthorizeSubmitRequest(nonce(), ver, 117, Language.JAVA, sha))
                .getResponse().getStatus()).isEqualTo(409);
        assertThat(bridgePost(h, "/api/v1/judge-bridge/intents/" + prep.intent().id() + "/authorize-submit",
                new JudgeBridgeApi.AuthorizeSubmitRequest(nonce(), ver, 116, Language.JAVA, "0".repeat(64)))
                .getResponse().getStatus()).isEqualTo(409);

        // Autorización atómica de UN SOLO USO
        MvcResult auth1 = bridgePost(h, "/api/v1/judge-bridge/intents/" + prep.intent().id() + "/authorize-submit",
                new JudgeBridgeApi.AuthorizeSubmitRequest(nonce(), ver, 116, Language.JAVA, sha));
        assertThat(auth1.getResponse().getStatus()).isEqualTo(200);
        JsonNode auth1Json = json.readTree(auth1.getResponse().getContentAsString());
        assertThat(auth1Json.path("authorized").asBoolean()).isTrue();
        assertThat(auth1Json.path("observedPhase").asText()).isEqualTo("AUTO_SUBMIT_AUTHORIZED");
        ver = auth1Json.path("version").asLong();

        // Segunda llamada a /authorize-submit SIEMPRE rechazada (409) — at-most-once garantizado
        MvcResult auth2 = bridgePost(h, "/api/v1/judge-bridge/intents/" + prep.intent().id() + "/authorize-submit",
                new JudgeBridgeApi.AuthorizeSubmitRequest(nonce(), ver, 116, Language.JAVA, sha));
        assertThat(auth2.getResponse().getStatus()).isEqualTo(409);

        // Tras autorización ya NO se permite cancelar silenciosamente (409 envio_ya_autorizado)
        assertThatThrownBy(() -> h.judge().cancel(prep.intent().id(), workspaceGen))
                .isInstanceOf(Api.class)
                .satisfies(e -> {
                    assertThat(((Api) e).status).isEqualTo(409);
                    assertThat(((Api) e).code).isEqualTo("envio_ya_autorizado");
                });

        // Marcar AUTO_SUBMIT_DISPATCHED -> SUBMISSION_PAGE -> PAGE_VERDICT_OBSERVED (AC)
        MvcResult disp = bridgePost(h, "/api/v1/judge-bridge/intents/" + prep.intent().id() + "/progress",
                new JudgeBridgeApi.ProgressRequest(nonce(), "ev-disp", ver, "AUTO_SUBMIT_DISPATCHED", null, null));
        assertThat(disp.getResponse().getStatus()).isEqualTo(200);
        ver = json.readTree(disp.getResponse().getContentAsString()).path("version").asLong();

        // El POST se autorizó a tiempo; la respuesta de la página puede llegar tras la caducidad.
        jdbc.update("""
                UPDATE judge_intent
                SET prepared_at = statement_timestamp() - interval '11 minutes',
                    expires_at = statement_timestamp() - interval '1 minute'
                WHERE id = ?
                """, prep.intent().id());
        MvcResult obsSub = bridgePost(h, "/api/v1/judge-bridge/intents/" + prep.intent().id() + "/observed",
                new JudgeBridgeApi.ObservedRequest(nonce(), "ev-sub", ver, "991001", "UNCHANGED", "SUBMISSION_PAGE"));
        assertThat(obsSub.getResponse().getStatus()).isEqualTo(200);
        JsonNode lateObserved = json.readTree(obsSub.getResponse().getContentAsString());
        assertThat(lateObserved.path("applied").asBoolean()).isTrue();
        assertThat(lateObserved.path("observedRemoteId").asText()).isEqualTo("991001");
        ver = lateObserved.path("version").asLong();

        MvcResult obsAc = bridgePost(h, "/api/v1/judge-bridge/intents/" + prep.intent().id() + "/observed",
                new JudgeBridgeApi.ObservedRequest(nonce(), "ev-ac", ver, "991001", "UNCHANGED", "PAGE_VERDICT_OBSERVED", "AC"));
        assertThat(obsAc.getResponse().getStatus()).isEqualTo(200);
        JudgeSubmissions.Intent done = h.judge().get(prep.intent().id());
        assertThat(done.state()).isEqualTo("OBSERVED");
        assertThat(done.remoteEvidence()).isEqualTo("OBSERVED_ID");
        assertThat(done.remoteVerdict()).isEqualTo("AC");

        // P2-5: tras avanzar a PAGE_VERDICT_OBSERVED, replay con autoSubmit=true sigue siendo idempotente
        // y replay con autoSubmit=false sigue rechazándose con 409.
        var replayRequest = new JudgeSubmissions.PrepareRequest(
                opId, null, CODE_JAVA, Language.JAVA, null, "BRIDGE", true);
        MvcResult lateReplay = h.mvc().perform(post("/api/v1/problems/116/judge-submissions")
                        .header(Api.WORKSPACE, workspaceGen)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(replayRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(prep.intent().id().toString()))
                .andReturn();
        assertThat(json.readTree(lateReplay.getResponse().getContentAsString()).path("observedPhase").asText())
                .isEqualTo("PAGE_VERDICT_OBSERVED");
        assertThatThrownBy(() -> h.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                opId, null, CODE_JAVA, Language.JAVA, null, "BRIDGE", false)))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).status).isEqualTo(409));
    }

    @Test
    void auditRegressionsCancelManualObservedOverwritePendingPriorityAndNulCheck() throws Exception {
        Harness h = createHarness(true, true, true);

        // P1-1: cancelar un intento BRIDGE manual (autoSubmit=false, observedPhase=null) en CLAIMED devuelve 200 CANCELED
        var manual = h.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE", false)).intent();
        MvcResult mClaim = bridgePost(h, "/api/v1/judge-bridge/intents/" + manual.id() + "/claim",
                new JudgeBridgeApi.ClaimRequest(nonce(), manual.version()));
        assertThat(mClaim.getResponse().getStatus()).isEqualTo(200);
        JudgeSubmissions.Intent canceledManual = h.judge().cancel(manual.id(), workspaceGen);
        assertThat(canceledManual.state()).isEqualTo("CANCELED");

        // P3-1: un intento manual PREPARED antiguo no bloquea un intento G2-A++ más reciente en /pending
        var olderManual = h.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE", false)).intent();
        var newerAuto = h.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE", true)).intent();
        MvcResult pend = bridgePost(h, "/api/v1/judge-bridge/pending", new JudgeBridgeApi.PendingRequest(nonce()));
        assertThat(pend.getResponse().getStatus()).isEqualTo(200);
        JsonNode pendJson = json.readTree(pend.getResponse().getContentAsString());
        assertThat(pendJson.path("id").asText()).isEqualTo(newerAuto.id().toString());
        assertThat(pendJson.path("autoSubmitAuthorized").asBoolean()).isTrue();
        h.judge().cancel(olderManual.id(), workspaceGen);

        // P2-4: /observed con remoteId=null no puede sobrescribir AUTO_SUBMIT_AUTHORIZED ni evadir cancel()
        MvcResult aClaim = bridgePost(h, "/api/v1/judge-bridge/intents/" + newerAuto.id() + "/claim",
                new JudgeBridgeApi.ClaimRequest(nonce(), newerAuto.version()));
        JsonNode aClaimJson = json.readTree(aClaim.getResponse().getContentAsString());
        long ver = aClaimJson.path("version").asLong();
        String sha = aClaimJson.path("codeSha256").asText();
        MvcResult aAuth = bridgePost(h, "/api/v1/judge-bridge/intents/" + newerAuto.id() + "/authorize-submit",
                new JudgeBridgeApi.AuthorizeSubmitRequest(nonce(), ver, 116, Language.JAVA, sha));
        assertThat(aAuth.getResponse().getStatus()).isEqualTo(200);
        ver = json.readTree(aAuth.getResponse().getContentAsString()).path("version").asLong();

        MvcResult spoofObs = bridgePost(h, "/api/v1/judge-bridge/intents/" + newerAuto.id() + "/observed",
                new JudgeBridgeApi.ObservedRequest(nonce(), "ev-spoof", ver, null, "UNKNOWN", "CUSTOM_PHASE"));
        assertThat(spoofObs.getResponse().getStatus()).isEqualTo(200);
        assertThat(json.readTree(spoofObs.getResponse().getContentAsString()).path("applied").asBoolean()).isFalse();
        assertThat(h.judge().get(newerAuto.id()).observedPhase()).isEqualTo("AUTO_SUBMIT_AUTHORIZED");
        assertThatThrownBy(() -> h.judge().cancel(newerAuto.id(), workspaceGen))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).code).isEqualTo("envio_ya_autorizado"));

        // P3-3: byte NUL en errorMessage o eventId reservado se rechaza con 400 (nunca 500)
        assertThat(bridgePost(h, "/api/v1/judge-bridge/intents/" + newerAuto.id() + "/progress",
                new JudgeBridgeApi.ProgressRequest(nonce(), "ev-nul", ver, "AUTO_SUBMIT_UNCERTAIN",
                        "ERR", "mensaje\u0000malicioso"))
                .getResponse().getStatus()).isEqualTo(400);
        assertThat(bridgePost(h, "/api/v1/judge-bridge/intents/" + newerAuto.id() + "/progress",
                new JudgeBridgeApi.ProgressRequest(nonce(), "__algora_auto_submit__", ver, "AUTO_SUBMIT_UNCERTAIN",
                        "ERR", "mensaje"))
                .getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    void enforcesFailClosedOnDisabledFlagsRevocationExpiryScopeStopManualIntentAndUncertainSubmit() throws Exception {
        // 1) Flags apagados o 5 alcances rechazan prepare(autoSubmit=true) con 403
        Harness disabled = createHarness(false, false, true);
        assertThatThrownBy(() -> disabled.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE", true)))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).status).isEqualTo(403));

        // 2) Un intento normal G2-A (autoSubmit=false) JAMÁS puede invocar /authorize-submit
        Harness active = createHarness(true, true, true);
        var manualPrep = active.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE", false)).intent();
        MvcResult mClaim = bridgePost(active, "/api/v1/judge-bridge/intents/" + manualPrep.id() + "/claim",
                new JudgeBridgeApi.ClaimRequest(nonce(), manualPrep.version()));
        JsonNode mJson = json.readTree(mClaim.getResponse().getContentAsString());
        assertThat(mJson.path("autoSubmitAuthorized").asBoolean()).isFalse();
        assertThat(bridgePost(active, "/api/v1/judge-bridge/intents/" + manualPrep.id() + "/authorize-submit",
                new JudgeBridgeApi.AuthorizeSubmitRequest(nonce(), mJson.path("version").asLong(),
                        116, Language.JAVA, mJson.path("codeSha256").asText()))
                .getResponse().getStatus()).isEqualTo(409);

        // 3) Resultado incierto tras autorización -> RECONCILE + AUTO_SUBMIT_UNCERTAIN (bloquea cualquier reintento)
        var uncPrep = active.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE", true)).intent();
        MvcResult uClaim = bridgePost(active, "/api/v1/judge-bridge/intents/" + uncPrep.id() + "/claim",
                new JudgeBridgeApi.ClaimRequest(nonce(), uncPrep.version()));
        long uVer = json.readTree(uClaim.getResponse().getContentAsString()).path("version").asLong();
        String uSha = json.readTree(uClaim.getResponse().getContentAsString()).path("codeSha256").asText();
        MvcResult uAuth = bridgePost(active, "/api/v1/judge-bridge/intents/" + uncPrep.id() + "/authorize-submit",
                new JudgeBridgeApi.AuthorizeSubmitRequest(nonce(), uVer, 116, Language.JAVA, uSha));
        uVer = json.readTree(uAuth.getResponse().getContentAsString()).path("version").asLong();
        MvcResult uUnc = bridgePost(active, "/api/v1/judge-bridge/intents/" + uncPrep.id() + "/progress",
                new JudgeBridgeApi.ProgressRequest(nonce(), "ev-unc", uVer, "AUTO_SUBMIT_UNCERTAIN",
                        "TAB_CLOSED_AFTER_AUTH", "La pestaña se cerró tras autorizar el envío; comprueba manualmente antes de reintentar."));
        assertThat(uUnc.getResponse().getStatus()).isEqualTo(200);
        JudgeSubmissions.Intent uncIntent = active.judge().get(uncPrep.id());
        assertThat(uncIntent.state()).isEqualTo("RECONCILE");
        assertThat(uncIntent.observedPhase()).isEqualTo("AUTO_SUBMIT_UNCERTAIN");
        assertThat(uncIntent.remoteErrorCode()).isEqualTo("TAB_CLOSED_AFTER_AUTH");
        assertThat(active.judge().blockingAutoSubmit(116)).extracting(JudgeSubmissions.Intent::id)
                .containsExactly(uncIntent.id());
        assertThatThrownBy(() -> active.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE", true)))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).code).isEqualTo("envio_auto_en_curso"));
        assertThatThrownBy(() -> active.judge().cancel(uncIntent.id(), workspaceGen))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).code).isEqualTo("envio_ya_autorizado"));
        var noSubmission = active.judge().reconcile(uncIntent.id(), workspaceGen,
                new JudgeSubmissions.ReconcileRequest(uncIntent.version(), null, true));
        assertThat(noSubmission.state()).isEqualTo("CANCELED");
        assertThat(noSubmission.remoteErrorCode()).isEqualTo("no_submission_attested");

        // 4) Parada global HTTP 429 bloquea /authorize-submit con 409 ambito_detenido
        var stopPrep = active.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE", true)).intent();
        MvcResult sClaim = bridgePost(active, "/api/v1/judge-bridge/intents/" + stopPrep.id() + "/claim",
                new JudgeBridgeApi.ClaimRequest(nonce(), stopPrep.version()));
        long sVer = json.readTree(sClaim.getResponse().getContentAsString()).path("version").asLong();
        String sSha = json.readTree(sClaim.getResponse().getContentAsString()).path("codeSha256").asText();
        active.judge().recordScopeStop(429, Instant.now().plusSeconds(120), "HTTP 429");
        MvcResult sAuth = bridgePost(active, "/api/v1/judge-bridge/intents/" + stopPrep.id() + "/authorize-submit",
                new JudgeBridgeApi.AuthorizeSubmitRequest(nonce(), sVer, 116, Language.JAVA, sSha));
        assertThat(sAuth.getResponse().getStatus()).isEqualTo(409);
        assertThat(sAuth.getResponse().getContentAsString()).contains("ambito_detenido");
        active.judge().clearScopeStop();

        // 5) Expiración inmediatamente antes de /authorize-submit -> 409 envio_expirado
        jdbc.update("UPDATE judge_intent SET prepared_at = statement_timestamp() - interval '15 minutes', expires_at = statement_timestamp() - interval '1 minute' WHERE id = ?",
                stopPrep.id());
        assertThat(bridgePost(active, "/api/v1/judge-bridge/intents/" + stopPrep.id() + "/authorize-submit",
                new JudgeBridgeApi.AuthorizeSubmitRequest(nonce(), sVer, 116, Language.JAVA, sSha))
                .getResponse().getStatus()).isEqualTo(409);

        // 6) Revocación de G1 inmediatamente antes de /authorize-submit -> 403/401 fail-closed
        var revPrep = active.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE", true)).intent();
        MvcResult rClaim = bridgePost(active, "/api/v1/judge-bridge/intents/" + revPrep.id() + "/claim",
                new JudgeBridgeApi.ClaimRequest(nonce(), revPrep.version()));
        long rVer = json.readTree(rClaim.getResponse().getContentAsString()).path("version").asLong();
        String rSha = json.readTree(rClaim.getResponse().getContentAsString()).path("codeSha256").asText();
        writeG1(true, true);
        int revStatus = bridgePost(active, "/api/v1/judge-bridge/intents/" + revPrep.id() + "/authorize-submit",
                new JudgeBridgeApi.AuthorizeSubmitRequest(nonce(), rVer, 116, Language.JAVA, rSha))
                .getResponse().getStatus();
        assertThat(revStatus).isIn(401, 403);

        // 7) Degradación a 5 alcances (G2-A+) rechaza /authorize-submit con 403 autoenvio_desactivado
        Harness downgraded = createHarness(true, true, true);
        var dPrep = downgraded.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE", true)).intent();
        MvcResult dClaim = bridgePost(downgraded, "/api/v1/judge-bridge/intents/" + dPrep.id() + "/claim",
                new JudgeBridgeApi.ClaimRequest(nonce(), dPrep.version()));
        long dVer = json.readTree(dClaim.getResponse().getContentAsString()).path("version").asLong();
        String dSha = json.readTree(dClaim.getResponse().getContentAsString()).path("codeSha256").asText();
        writeG1(false, false);
        MvcResult dAuth = bridgePost(downgraded, "/api/v1/judge-bridge/intents/" + dPrep.id() + "/authorize-submit",
                new JudgeBridgeApi.AuthorizeSubmitRequest(nonce(), dVer, 116, Language.JAVA, dSha));
        assertThat(dAuth.getResponse().getStatus()).isEqualTo(403);
        assertThat(dAuth.getResponse().getContentAsString()).contains("autoenvio_desactivado");
    }

    @Test
    void preSubmitCheckRevalidaSesionAntesDelDespacho() throws Exception {
        Harness h = createHarness(true, true, true);
        UUID opId = UUID.randomUUID();
        var prep = h.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                opId, null, CODE_JAVA, Language.JAVA, null, "BRIDGE", true)).intent();
        MvcResult claimRes = bridgePost(h, "/api/v1/judge-bridge/intents/" + prep.id() + "/claim",
                new JudgeBridgeApi.ClaimRequest(nonce(), prep.version()));
        long ver = json.readTree(claimRes.getResponse().getContentAsString()).path("version").asLong();
        String sha = json.readTree(claimRes.getResponse().getContentAsString()).path("codeSha256").asText();
        for (String ph : List.of("BG_TAB_OPENING", "FORM_RECOGNIZED", "INTEGRITY_VERIFIED")) {
            MvcResult pr = bridgePost(h, "/api/v1/judge-bridge/intents/" + prep.id() + "/progress",
                    new JudgeBridgeApi.ProgressRequest(nonce(), "ev-" + ph, ver, ph, null, null));
            assertThat(pr.getResponse().getStatus()).isEqualTo(200);
            ver = json.readTree(pr.getResponse().getContentAsString()).path("version").asLong();
        }
        MvcResult auth = bridgePost(h, "/api/v1/judge-bridge/intents/" + prep.id() + "/authorize-submit",
                new JudgeBridgeApi.AuthorizeSubmitRequest(nonce(), ver, 116, Language.JAVA, sha));
        assertThat(auth.getResponse().getStatus()).isEqualTo(200);
        ver = json.readTree(auth.getResponse().getContentAsString()).path("version").asLong();

        // P2-1: /pre-submit-check con sesión y época vigentes valida y devuelve valid=true
        MvcResult checkOk = bridgePost(h, "/api/v1/judge-bridge/intents/" + prep.id() + "/pre-submit-check",
                new JudgeBridgeApi.PreSubmitCheckRequest(nonce(), ver));
        assertThat(checkOk.getResponse().getStatus()).isEqualTo(200);
        JsonNode checkJson = json.readTree(checkOk.getResponse().getContentAsString());
        assertThat(checkJson.path("valid").asBoolean()).isTrue();
        assertThat(checkJson.path("observedPhase").asText()).isEqualTo("AUTO_SUBMIT_AUTHORIZED");
        MvcResult stale = bridgePost(h, "/api/v1/judge-bridge/intents/" + prep.id() + "/pre-submit-check",
                new JudgeBridgeApi.PreSubmitCheckRequest(nonce(), ver - 1));
        assertThat(stale.getResponse().getStatus()).isEqualTo(200);
        assertThat(json.readTree(stale.getResponse().getContentAsString()).path("valid").booleanValue()).isFalse();
        jdbc.update("""
                UPDATE judge_intent
                SET prepared_at = statement_timestamp() - interval '15 minutes',
                    expires_at = statement_timestamp() - interval '1 minute'
                WHERE id = ?
                """, prep.id());
        MvcResult expired = bridgePost(h, "/api/v1/judge-bridge/intents/" + prep.id() + "/pre-submit-check",
                new JudgeBridgeApi.PreSubmitCheckRequest(nonce(), ver));
        assertThat(expired.getResponse().getStatus()).isEqualTo(409);
        assertThat(json.readTree(expired.getResponse().getContentAsString()).path("code").asText())
                .isEqualTo("envio_expirado");

        // Cambiar la época del perfil entre autorización y pre-submit-check -> 409 fail-closed
        // El perfil todavía no existe (epoch implícito 0); se crea en la época 1.
        jdbc.update("""
                INSERT INTO judge_profile(account_id) VALUES ('1')""");
        jdbc.update("UPDATE judge_profile SET epoch = epoch + 1 WHERE id = 1");
        MvcResult checkBad = bridgePost(h, "/api/v1/judge-bridge/intents/" + prep.id() + "/pre-submit-check",
                new JudgeBridgeApi.PreSubmitCheckRequest(nonce(), ver));
        assertThat(checkBad.getResponse().getStatus()).isEqualTo(409);
        assertThat(json.readTree(checkBad.getResponse().getContentAsString()).path("code").asText())
                .isEqualTo("espacio_cambiado");
    }

    @Test
    void reconcilePermiteIntentoClaimedPostAutorizacion() throws Exception {
        Harness h = createHarness(true, true, true);
        UUID opId = UUID.randomUUID();
        var prep = h.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                opId, null, CODE_JAVA, Language.JAVA, null, "BRIDGE", true)).intent();
        MvcResult claimRes = bridgePost(h, "/api/v1/judge-bridge/intents/" + prep.id() + "/claim",
                new JudgeBridgeApi.ClaimRequest(nonce(), prep.version()));
        long ver = json.readTree(claimRes.getResponse().getContentAsString()).path("version").asLong();
        String sha = json.readTree(claimRes.getResponse().getContentAsString()).path("codeSha256").asText();
        for (String ph : List.of("BG_TAB_OPENING", "FORM_RECOGNIZED", "INTEGRITY_VERIFIED")) {
            MvcResult pr = bridgePost(h, "/api/v1/judge-bridge/intents/" + prep.id() + "/progress",
                    new JudgeBridgeApi.ProgressRequest(nonce(), "ev-" + ph, ver, ph, null, null));
            assertThat(pr.getResponse().getStatus()).isEqualTo(200);
            ver = json.readTree(pr.getResponse().getContentAsString()).path("version").asLong();
        }
        MvcResult auth = bridgePost(h, "/api/v1/judge-bridge/intents/" + prep.id() + "/authorize-submit",
                new JudgeBridgeApi.AuthorizeSubmitRequest(nonce(), ver, 116, Language.JAVA, sha));
        assertThat(auth.getResponse().getStatus()).isEqualTo(200);
        ver = json.readTree(auth.getResponse().getContentAsString()).path("version").asLong();
        assertThat(h.judge().get(prep.id()).observedPhase()).isEqualTo("AUTO_SUBMIT_AUTHORIZED");

        var reconciliation = new JudgeSubmissions.ReconcileRequest(ver, "991001");
        assertThatThrownBy(() -> h.judge().reconcile(prep.id(), workspaceGen, reconciliation))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).status).isEqualTo(409));
        jdbc.update("""
                UPDATE judge_intent
                SET prepared_at = statement_timestamp() - interval '15 minutes',
                    expires_at = statement_timestamp() - interval '1 minute'
                WHERE id = ?
                """, prep.id());
        JudgeSubmissions.Intent reconciled = h.judge().reconcile(prep.id(), workspaceGen,
                reconciliation);
        assertThat(reconciled.state()).isEqualTo("CANDIDATE");
        assertThat(reconciled.observedRemoteId()).isEqualTo("991001");
    }

    @Test
    void cambiarOEliminarPerfilConservaElBloqueoPostAutorizacion() throws Exception {
        Harness h = createHarness(true, true, true);
        var prep = h.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE", true)).intent();
        String path = "/api/v1/judge-bridge/intents/" + prep.id();
        MvcResult claim = bridgePost(h, path + "/claim", new JudgeBridgeApi.ClaimRequest(nonce(), prep.version()));
        assertThat(claim.getResponse().getStatus()).isEqualTo(200);
        JsonNode claimed = json.readTree(claim.getResponse().getContentAsString());
        MvcResult auth = bridgePost(h, path + "/authorize-submit", new JudgeBridgeApi.AuthorizeSubmitRequest(
                nonce(), claimed.path("version").asLong(), 116, Language.JAVA, prep.codeSha256()));
        assertThat(auth.getResponse().getStatus()).isEqualTo(200);

        h.judge().updateProfile(workspaceGen, "991");
        assertThat(h.judge().get(prep.id()).observedPhase()).isEqualTo("AUTO_SUBMIT_UNCERTAIN");
        h.judge().deleteProfile(workspaceGen);
        assertThat(h.judge().blockingAutoSubmit(116)).extracting(JudgeSubmissions.Intent::id)
                .containsExactly(prep.id());
        Harness pairedAgain = createHarness(true, true, true);
        assertThatThrownBy(() -> pairedAgain.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE", true)))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).code).isEqualTo("envio_auto_en_curso"));
    }
}
