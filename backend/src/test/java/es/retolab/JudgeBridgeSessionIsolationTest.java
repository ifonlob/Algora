package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.ObjectProvider;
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

/** TDD de aislamiento estricto de sesiones BRIDGE y ciclo G2-A sin perfil declarado. */
@Testcontainers
class JudgeBridgeSessionIsolationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static final String EXT_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String EXT_B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    private static final String ORIGIN_A = "chrome-extension://" + EXT_A;
    private static final String ORIGIN_B = "chrome-extension://" + EXT_B;
    private static final int API_PORT = 8741;
    private static final int WEB_PORT = 5173;
    private static final String HOST = "127.0.0.1:" + API_PORT;

    private static JdbcTemplate jdbc;
    private static ObjectMapper json;
    private static Db db;
    private static Practice practice;
    private static Catalog catalog;
    private static Learning learning;

    private JudgeBridgeSecurityTest.MutableClock clock;
    private JudgeBridgeSecurity security;
    private JudgeSubmissions judge;
    private Backup backup;
    private MockMvc mvc;
    @TempDir
    Path g1FixtureDir;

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
    void setup() {
        clock = new JudgeBridgeSecurityTest.MutableClock(Instant.parse("2026-12-28T12:00:00Z"), ZoneOffset.UTC);
        jdbc.update("DELETE FROM judge_intent_event");
        jdbc.update("DELETE FROM judge_intent");
        jdbc.update("DELETE FROM judge_profile");
        jdbc.update("DELETE FROM judge_link");
        jdbc.update("DELETE FROM judge_submission_budget");
        jdbc.update("DELETE FROM judge_poll_scope");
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

        Path g1FixtureFile = JudgeBridgeSecurityTest.writeSyntheticG1Fixture(
                g1FixtureDir, clock, Set.of(EXT_A, EXT_B));
        security = new JudgeBridgeSecurity(db, true, Set.of(EXT_A, EXT_B), clock, API_PORT, g1FixtureFile);
        judge = new JudgeSubmissions(db, practice, learning, List.of(security), false, null, security);
        backup = new Backup(db, learning, null, List.of(security));

        var bridgeFilter = new JudgeBridgeFilter(security, json);
        var localFilter = new LocalApiFilter(json, API_PORT, WEB_PORT);
        mvc = MockMvcBuilders.standaloneSetup(
                        new JudgeApi(judge),
                        new JudgeBridgeApi(security, judge, practice, json))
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

    private String pair(String extensionId, String origin) throws Exception {
        UUID gen = generation();
        MvcResult issued = mvc.perform(post("/api/v1/judge/bridge/pair")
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
        String code = json.readTree(issued.getResponse().getContentAsString()).path("code").asText();
        String body = "{\"code\":\"" + code + "\"}";
        MvcResult completed = mvc.perform(post("/api/v1/judge-bridge/pair/complete")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST)
                        .header("Origin", origin)
                        .header("Sec-Fetch-Site", "none")
                        .header("Sec-Fetch-Mode", "cors")
                        .header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1")
                        .header("Content-Length", String.valueOf(body.getBytes(StandardCharsets.UTF_8).length))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();
        return json.readTree(completed.getResponse().getContentAsString()).path("token").asText();
    }

    private MvcResult bridgePost(String path, String origin, String token, String jsonBody) throws Exception {
        return mvc.perform(post(path)
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST)
                        .header("Origin", origin)
                        .header("Sec-Fetch-Site", "none")
                        .header("Sec-Fetch-Mode", "cors")
                        .header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonBody))
                .andReturn();
    }

    private JudgeSubmissions.Intent prepareBridge(int problemId, String code) {
        return judge.prepare(problemId, generation(), new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, code, Language.JAVA, null, "BRIDGE")).intent();
    }

    @Test
    void prepareBridgeRequiresActiveSessionAndIsolatesConcurrentRevoke() throws Exception {
        fixture(116);
        UUID gen = generation();
        int revisionsBefore = jdbc.queryForObject("SELECT count(*) FROM revision", Integer.class);

        // Sin sesión activa -> 409 puente_no_emparejado sin crear intento ni revisión huérfana.
        assertThatThrownBy(() -> judge.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class NoSession {}", Language.JAVA, null, "BRIDGE")))
                .isInstanceOf(Api.class)
                .satisfies(err -> {
                    Api api = (Api) err;
                    assertThat(api.status).isEqualTo(409);
                    assertThat(api.code).isEqualTo("puente_no_emparejado");
                });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM judge_intent", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM revision", Integer.class)).isEqualTo(revisionsBefore);

        // Flujo manual D+ sigue funcionando siempre sin sesión ni perfil.
        var dPlus = judge.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class DPlusOk {}", Language.JAVA, null, "D_PLUS")).intent();
        assertThat(dPlus.channel()).isEqualTo("D_PLUS");
        assertThat(dPlus.state()).isEqualTo("PREPARED");

        // Revocación concurrente con múltiples prepare(BRIDGE) no genera deadlock ni deja PREPARED huérfanos.
        var pool = Executors.newFixedThreadPool(4);
        try {
            for (int round = 0; round < 10; round++) {
                pair(EXT_A, ORIGIN_A);
                var start = new CountDownLatch(1);
                var done = new CountDownLatch(3);
                AtomicInteger deadlocks = new AtomicInteger();
                final int r = round;
                Future<?> p1 = pool.submit(() -> {
                    try {
                        start.await();
                        judge.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                                UUID.randomUUID(), null, "class R" + r + "A {}", Language.JAVA, null, "BRIDGE"));
                    } catch (Api ignored) {
                        // Rechazo esperado si la revocación ganó.
                    } catch (Exception e) {
                        deadlocks.incrementAndGet();
                    } finally {
                        done.countDown();
                    }
                });
                Future<?> p2 = pool.submit(() -> {
                    try {
                        start.await();
                        judge.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                                UUID.randomUUID(), null, "class R" + r + "B {}", Language.JAVA, null, "BRIDGE"));
                    } catch (Api ignored) {
                        // Rechazo esperado si la revocación ganó.
                    } catch (Exception e) {
                        deadlocks.incrementAndGet();
                    } finally {
                        done.countDown();
                    }
                });
                Future<?> rev = pool.submit(() -> {
                    try {
                        start.await();
                        security.revoke(gen);
                    } catch (Exception e) {
                        deadlocks.incrementAndGet();
                    } finally {
                        done.countDown();
                    }
                });
                start.countDown();
                assertThat(done.await(15, TimeUnit.SECONDS)).isTrue();
                p1.get();
                p2.get();
                rev.get();
                assertThat(deadlocks.get()).isZero();
                int survivingBridgePrepared = jdbc.queryForObject("""
                        SELECT count(*) FROM judge_intent WHERE channel = 'BRIDGE' AND state = 'PREPARED'
                        """, Integer.class);
                assertThat(survivingBridgePrepared).isZero();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void unlinkRevokeAndReplacementIsolatePreparedAndClaimedWhilePreservingHistoryAndDPlus() throws Exception {
        fixture(116);
        UUID gen = generation();

        // Históricos y D+ deben sobrevivir intactos a todos los eventos de sesión.
        var dPlus = judge.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class KeepDPlus {}", Language.JAVA, null, "D_PLUS")).intent();

        String t1 = pair(EXT_A, ORIGIN_A);
        var prepUnlink = prepareBridge(116, "class PrepUnlink {}");
        var claimUnlink = prepareBridge(116, "class ClaimUnlink {}");
        var candKeep = prepareBridge(116, "class CandKeep {}");
        var obsKeep = prepareBridge(116, "class ObsKeep {}");
        var declKeep = prepareBridge(116, "class DeclKeep {}");

        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + claimUnlink.id() + "/claim",
                ORIGIN_A, t1, "{\"nonce\":\"n_cu_1111\",\"version\":1}").getResponse().getStatus()).isEqualTo(200);
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + candKeep.id() + "/claim",
                ORIGIN_A, t1, "{\"nonce\":\"n_ck_1111\",\"version\":1}").getResponse().getStatus()).isEqualTo(200);
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + candKeep.id() + "/observed",
                ORIGIN_A, t1, "{\"nonce\":\"n_ck_obs1\",\"eventId\":\"ev-ck\",\"version\":2,\"remoteId\":\"1001\",\"change\":\"UNCHANGED\",\"phase\":\"SUBMISSION_PAGE\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + obsKeep.id() + "/claim",
                ORIGIN_A, t1, "{\"nonce\":\"n_ok_1111\",\"version\":1}").getResponse().getStatus()).isEqualTo(200);
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + obsKeep.id() + "/observed",
                ORIGIN_A, t1, "{\"nonce\":\"n_ok_obs1\",\"eventId\":\"ev-ok\",\"version\":2,\"remoteId\":\"1002\",\"change\":\"CHANGED\",\"phase\":\"SUBMISSION_PAGE\"}").getResponse().getStatus()).isEqualTo(200);
        var confirmed = judge.confirm(declKeep.id(), gen, new JudgeSubmissions.ConfirmRequest(
                declKeep.version(), UUID.randomUUID(), true, "1003", Practice.Verdict.AC,
                LocalDate.of(2026, 12, 28), "Confirmación manual", null, null, null, null, null, null));
        assertThat(confirmed.judgeLink().accountId()).isNull();

        // 1) UNLINK aísla PREPARED -> CANCELED y CLAIMED -> RECONCILE; preserva el resto y D+.
        assertThat(bridgePost("/api/v1/judge-bridge/unlink", ORIGIN_A, t1, "{\"nonce\":\"n_unlink_1\"}")
                .getResponse().getStatus()).isEqualTo(204);
        assertThat(judge.get(prepUnlink.id()).state()).isEqualTo("CANCELED");
        assertThat(judge.get(prepUnlink.id()).closeReason()).isEqualTo("bridge_session_ended");
        assertThat(judge.get(claimUnlink.id()).state()).isEqualTo("RECONCILE");
        assertThat(judge.get(claimUnlink.id()).remoteErrorCode()).isEqualTo("bridge_session_ended");
        assertThat(judge.get(candKeep.id()).state()).isEqualTo("CANDIDATE");
        assertThat(judge.get(obsKeep.id()).state()).isEqualTo("OBSERVED");
        assertThat(judge.get(declKeep.id()).state()).isEqualTo("DECLARED");
        assertThat(judge.get(dPlus.id()).state()).isEqualTo("PREPARED");

        // 2) DELETE /judge/bridge/pair también aísla PREPARED y CLAIMED.
        String t2 = pair(EXT_A, ORIGIN_A);
        var prepRevoke = prepareBridge(116, "class PrepRevoke {}");
        var claimRevoke = prepareBridge(116, "class ClaimRevoke {}");
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + claimRevoke.id() + "/claim",
                ORIGIN_A, t2, "{\"nonce\":\"n_cr_2222\",\"version\":1}").getResponse().getStatus()).isEqualTo(200);
        mvc.perform(delete("/api/v1/judge/bridge/pair")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST)
                        .header("Origin", "http://127.0.0.1:" + WEB_PORT)
                        .header("Sec-Fetch-Site", "same-origin")
                        .header("X-RetoLab", "1")
                        .header(Api.WORKSPACE, gen.toString()))
                .andExpect(status().isNoContent());
        assertThat(judge.get(prepRevoke.id()).state()).isEqualTo("CANCELED");
        assertThat(judge.get(claimRevoke.id()).state()).isEqualTo("RECONCILE");
        assertThat(judge.get(dPlus.id()).state()).isEqualTo("PREPARED");

        // 3) Sustitución directa por nuevo completePairing (sin unlink previo) también aísla la sesión anterior.
        String t3 = pair(EXT_A, ORIGIN_A);
        var prepReplace = prepareBridge(116, "class PrepReplace {}");
        var claimReplace = prepareBridge(116, "class ClaimReplace {}");
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + claimReplace.id() + "/claim",
                ORIGIN_A, t3, "{\"nonce\":\"n_cp_3333\",\"version\":1}").getResponse().getStatus()).isEqualTo(200);
        String t4 = pair(EXT_B, ORIGIN_B);
        assertThat(judge.get(prepReplace.id()).state()).isEqualTo("CANCELED");
        assertThat(judge.get(claimReplace.id()).state()).isEqualTo("RECONCILE");
        assertThat(bridgePost("/api/v1/judge-bridge/pending", ORIGIN_B, t4, "{\"nonce\":\"n_pend_t4\"}")
                .getResponse().getContentAsString()).isEqualTo("null");
        assertThat(judge.get(dPlus.id()).state()).isEqualTo("PREPARED");
    }

    @Test
    void newSessionCannotSeeClaimOrObservePreviousSessionIntents() throws Exception {
        fixture(116);
        UUID gen = generation();

        String t1 = pair(EXT_A, ORIGIN_A);
        var oldPrepared = prepareBridge(116, "class OldPrepared {}");
        var oldClaimed = prepareBridge(116, "class OldClaimed {}");
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + oldClaimed.id() + "/claim",
                ORIGIN_A, t1, "{\"nonce\":\"n_old_clm1\",\"version\":1}").getResponse().getStatus()).isEqualTo(200);

        // Emparejar S2 (otra extensión/sesión)
        String t2 = pair(EXT_B, ORIGIN_B);
        // Incluso si una fila PREPARED sobreviviera artificialmente en BD (simulando carrera/regresión),
        // S2 NO debe verla en /pending ni poder reclamarla en /claim ni mutarla en /observed.
        jdbc.update("UPDATE judge_intent SET state = 'PREPARED', close_reason = NULL, version = version + 1 WHERE id = ?",
                oldPrepared.id());
        jdbc.update("UPDATE judge_intent SET state = 'CLAIMED', remote_error_code = NULL, version = version + 1 WHERE id = ?",
                oldClaimed.id());
        long prepVersion = judge.get(oldPrepared.id()).version();
        long claimVersion = judge.get(oldClaimed.id()).version();

        MvcResult pend = bridgePost("/api/v1/judge-bridge/pending", ORIGIN_B, t2, "{\"nonce\":\"n_s2_pend1\"}");
        assertThat(pend.getResponse().getStatus()).isEqualTo(200);
        assertThat(pend.getResponse().getContentAsString()).isEqualTo("null");

        MvcResult claimOld = bridgePost("/api/v1/judge-bridge/intents/" + oldPrepared.id() + "/claim",
                ORIGIN_B, t2, "{\"nonce\":\"n_s2_clm1\",\"version\":" + prepVersion + "}");
        assertThat(claimOld.getResponse().getStatus()).isEqualTo(409);
        assertThat(claimOld.getResponse().getContentAsString()).contains("reclamo_rechazado");
        assertThat(judge.get(oldPrepared.id()).state()).isEqualTo("PREPARED");

        MvcResult obsOld = bridgePost("/api/v1/judge-bridge/intents/" + oldClaimed.id() + "/observed",
                ORIGIN_B, t2, "{\"nonce\":\"n_s2_obs1\",\"eventId\":\"ev-cross\",\"version\":" + claimVersion
                        + ",\"remoteId\":\"9001\",\"change\":\"UNCHANGED\",\"phase\":\"SUBMISSION_PAGE\"}");
        assertThat(obsOld.getResponse().getStatus()).isEqualTo(409);
        assertThat(judge.get(oldClaimed.id()).observedRemoteId()).isNull();

        // Confirmar también que la expiración temporal de sesión impide continuar y aísla al re-emparejar.
        clock.advance(Duration.ofMinutes(35));
        assertThat(bridgePost("/api/v1/judge-bridge/pending", ORIGIN_B, t2, "{\"nonce\":\"n_s2_exp1\"}")
                .getResponse().getStatus()).isEqualTo(401);
        assertThat(gen).isNotNull();
    }

    @Test
    void fullG2ACycleWorksWithEmptyJudgeProfileEpochZeroAndZeroWsLookups() throws Exception {
        fixture(116);
        UUID gen = generation();

        // Perfil vacío: configured=false, accountId=null, epoch=0, lookupEnabled=false.
        mvc.perform(get("/api/v1/judge/profile")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configured").value(false))
                .andExpect(jsonPath("$.accountId").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.epoch").value(0))
                .andExpect(jsonPath("$.lookupEnabled").value(false));

        // G2-B sigue estrictamente bloqueado sin fuente de titularidad.
        mvc.perform(put("/api/v1/judge/profile")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST)
                        .header("Origin", "http://127.0.0.1:" + WEB_PORT)
                        .header("Sec-Fetch-Site", "same-origin")
                        .header("X-RetoLab", "1")
                        .header(Api.WORKSPACE, gen.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountId\":\"12345\",\"lookupEnabled\":true}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("consulta_desactivada"));

        // Emparejar sin perfil (pairEpoch = 0) y completar ciclo G2-A completo.
        String token = pair(EXT_A, ORIGIN_A);
        var intent = prepareBridge(116, "class EmptyProfileG2A {}");
        assertThat(intent.expectedAccount()).isNull();

        MvcResult pendingRes = bridgePost("/api/v1/judge-bridge/pending", ORIGIN_A, token, "{\"nonce\":\"n_g2a_p1\"}");
        assertThat(pendingRes.getResponse().getStatus()).isEqualTo(200);
        JsonNode pendingNode = json.readTree(pendingRes.getResponse().getContentAsString());
        assertThat(pendingNode.path("id").asText()).isEqualTo(intent.id().toString());
        assertThat(pendingNode.path("expectedAccount").isNull()).isTrue();

        MvcResult claimRes = bridgePost("/api/v1/judge-bridge/intents/" + intent.id() + "/claim",
                ORIGIN_A, token, "{\"nonce\":\"n_g2a_c1\",\"version\":1}");
        assertThat(claimRes.getResponse().getStatus()).isEqualTo(200);
        assertThat(json.readTree(claimRes.getResponse().getContentAsString()).path("pairEpoch").asLong()).isZero();

        MvcResult obsRes = bridgePost("/api/v1/judge-bridge/intents/" + intent.id() + "/observed",
                ORIGIN_A, token, "{\"nonce\":\"n_g2a_o1\",\"eventId\":\"ev-g2a-1\",\"version\":2,\"remoteId\":\"55001\",\"change\":\"UNCHANGED\",\"phase\":\"SUBMISSION_PAGE\"}");
        assertThat(obsRes.getResponse().getStatus()).isEqualTo(200);
        assertThat(json.readTree(obsRes.getResponse().getContentAsString()).path("state").asText()).isEqualTo("CANDIDATE");

        var confirmed = judge.confirm(intent.id(), gen, new JudgeSubmissions.ConfirmRequest(
                3L, UUID.randomUUID(), true, "55001", Practice.Verdict.AC,
                LocalDate.of(2026, 12, 28), "Envío G2-A sin perfil", null, null, null, null, null, null));
        assertThat(confirmed.judgeLink().accountId()).isNull();
        assertThat(confirmed.judgeLink().remoteEvidence()).isEqualTo("OBSERVED_ID");
        assertThat(confirmed.judgeLink().binding()).isEqualTo("DECLARADO");

        // Backup v6 export -> BORRAR -> restore conservando judge_profile vacío y account_id=null.
        String exported = backup.export().toString();
        assertThat(exported).doesNotContain("\"judge_profile\"");
        assertThat(exported).contains("\"55001\"");
        backup.delete(gen, "BORRAR");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM judge_link", Integer.class)).isZero();
        backup.restore(generation(), json.readTree(exported));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM judge_profile", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT account_id FROM judge_link WHERE remote_id = '55001'", String.class))
                .isNull();
        assertThat(jdbc.queryForObject("SELECT imported_history FROM judge_link WHERE remote_id = '55001'", Boolean.class))
                .isTrue();

        // Cero consultas WS, cero presupuesto gastado, cero paradas.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM judge_submission_budget", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM judge_poll_scope", Integer.class)).isZero();

        // Re-emparejar y desvincular limpiamente con perfil vacío.
        String tokenAfterRestore = pair(EXT_A, ORIGIN_A);
        assertThat(bridgePost("/api/v1/judge-bridge/unlink", ORIGIN_A, tokenAfterRestore, "{\"nonce\":\"n_g2a_u1\"}")
                .getResponse().getStatus()).isEqualTo(204);
    }

    @Test
    void concurrentClaimAndObservedRaceAgainstRevokeAndReplacementNeverLeakOrDeadlock() throws Exception {
        fixture(116);
        UUID gen = generation();
        var pool = Executors.newFixedThreadPool(4);
        try {
            for (int i = 0; i < 10; i++) {
                String t1 = pair(EXT_A, ORIGIN_A);
                var intent = prepareBridge(116, "class Race" + i + " {}");
                var start = new CountDownLatch(1);
                var done = new CountDownLatch(2);
                AtomicInteger unexpected = new AtomicInteger();

                final int idx = i;
                Future<Integer> claimFuture = pool.submit(() -> {
                    try {
                        start.await();
                        return bridgePost("/api/v1/judge-bridge/intents/" + intent.id() + "/claim",
                                ORIGIN_A, t1, "{\"nonce\":\"n_rc_" + idx + "_00\",\"version\":1}")
                                .getResponse().getStatus();
                    } catch (Exception e) {
                        unexpected.incrementAndGet();
                        return -1;
                    } finally {
                        done.countDown();
                    }
                });
                Future<String> replaceFuture = pool.submit(() -> {
                    try {
                        start.await();
                        return pair(EXT_B, ORIGIN_B);
                    } catch (Exception e) {
                        unexpected.incrementAndGet();
                        return null;
                    } finally {
                        done.countDown();
                    }
                });

                start.countDown();
                assertThat(done.await(15, TimeUnit.SECONDS)).isTrue();
                int claimStatus = claimFuture.get();
                String t2 = replaceFuture.get();
                assertThat(unexpected.get()).isZero();
                assertThat(t2).isNotNull();
                assertThat(claimStatus).isIn(200, 401, 409);

                // Tras el reemplazo por S2, el intento de S1 NUNCA puede aparecer en /pending ni estar en PREPARED.
                assertThat(judge.get(intent.id()).state()).isIn("CANCELED", "RECONCILE");
                MvcResult s2Pend = bridgePost("/api/v1/judge-bridge/pending", ORIGIN_B, t2,
                        "{\"nonce\":\"n_r2p_" + i + "_00\"}");
                assertThat(s2Pend.getResponse().getStatus()).isEqualTo(200);
                assertThat(s2Pend.getResponse().getContentAsString()).isEqualTo("null");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void dbFailureDuringRevokeAndCompletePairingNeverRecoversStaleAuthOrTransfersIntents() throws Exception {
        fixture(116);
        UUID gen = generation();

        jdbc.execute("""
                CREATE OR REPLACE FUNCTION retolab_fail_intent_update()
                RETURNS trigger AS $$
                BEGIN
                    RAISE EXCEPTION 'injected_db_failure';
                END;
                $$ LANGUAGE plpgsql
                """);

        // Caso A: fallo de BD durante revoke/unlink mantiene la revocación fail-closed en RAM.
        String t1 = pair(EXT_A, ORIGIN_A);
        var prep1 = prepareBridge(116, "class FailRevokePrep {}");
        var claim1 = prepareBridge(116, "class FailRevokeClaim {}");
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + claim1.id() + "/claim",
                ORIGIN_A, t1, "{\"nonce\":\"n_fr_clm1\",\"version\":1}").getResponse().getStatus()).isEqualTo(200);

        try {
            jdbc.execute("""
                    CREATE TRIGGER trg_fail_intent_update
                    BEFORE UPDATE ON judge_intent
                    FOR EACH ROW EXECUTE FUNCTION retolab_fail_intent_update()
                    """);
            assertThatThrownBy(() -> security.revoke(gen))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessageContaining("injected_db_failure");
        } finally {
            jdbc.execute("DROP TRIGGER IF EXISTS trg_fail_intent_update ON judge_intent");
        }

        // S1 queda revocada inmediatamente en RAM y prepare(BRIDGE) exige nuevo emparejamiento.
        assertThat(bridgePost("/api/v1/judge-bridge/pending", ORIGIN_A, t1, "{\"nonce\":\"n_fr_p1\"}")
                .getResponse().getStatus()).isEqualTo(401);
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + prep1.id() + "/claim",
                ORIGIN_A, t1, "{\"nonce\":\"n_fr_c2\",\"version\":1}").getResponse().getStatus()).isEqualTo(401);
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + claim1.id() + "/observed",
                ORIGIN_A, t1, "{\"nonce\":\"n_fr_o1\",\"eventId\":\"ev-fr1\",\"version\":2,\"remoteId\":\"7001\",\"change\":\"UNCHANGED\",\"phase\":\"SUBMISSION_PAGE\"}")
                .getResponse().getStatus()).isEqualTo(401);
        assertThatThrownBy(() -> prepareBridge(116, "class NoPairAfterDbFail {}"))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).code).isEqualTo("puente_no_emparejado"));

        // Al emparejar S2 tras recuperarse la BD, los intentos previos quedan aislados y no se transfieren.
        String t2 = pair(EXT_B, ORIGIN_B);
        assertThat(judge.get(prep1.id()).state()).isEqualTo("CANCELED");
        assertThat(judge.get(claim1.id()).state()).isEqualTo("RECONCILE");
        assertThat(bridgePost("/api/v1/judge-bridge/pending", ORIGIN_B, t2, "{\"nonce\":\"n_fr_s2p\"}")
                .getResponse().getContentAsString()).isEqualTo("null");
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + prep1.id() + "/claim",
                ORIGIN_B, t2, "{\"nonce\":\"n_fr_s2c\",\"version\":" + judge.get(prep1.id()).version() + "}")
                .getResponse().getStatus()).isEqualTo(409);
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + claim1.id() + "/observed",
                ORIGIN_B, t2, "{\"nonce\":\"n_fr_s2o\",\"eventId\":\"ev-fr2\",\"version\":" + judge.get(claim1.id()).version()
                        + ",\"remoteId\":\"7002\",\"change\":\"UNCHANGED\",\"phase\":\"SUBMISSION_PAGE\"}")
                .getResponse().getStatus()).isEqualTo(409);

        // Caso B: fallo de BD durante completePairing consume el código y no activa S3 ni transfiere intentos.
        var prep2 = prepareBridge(116, "class FailPairPrep {}");
        var claim2 = prepareBridge(116, "class FailPairClaim {}");
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + claim2.id() + "/claim",
                ORIGIN_B, t2, "{\"nonce\":\"n_fp_clm1\",\"version\":1}").getResponse().getStatus()).isEqualTo(200);

        MvcResult issued = mvc.perform(post("/api/v1/judge/bridge/pair")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST)
                        .header("Origin", "http://127.0.0.1:" + WEB_PORT)
                        .header("Sec-Fetch-Site", "same-origin")
                        .header("X-RetoLab", "1")
                        .header(Api.WORKSPACE, gen.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"extensionId\":\"" + EXT_A + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String code = json.readTree(issued.getResponse().getContentAsString()).path("code").asText();
        String body = "{\"code\":\"" + code + "\"}";

        try {
            jdbc.execute("""
                    CREATE TRIGGER trg_fail_intent_update
                    BEFORE UPDATE ON judge_intent
                    FOR EACH ROW EXECUTE FUNCTION retolab_fail_intent_update()
                    """);
            assertThatThrownBy(() -> security.completePairing(code, EXT_A, API_PORT))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessageContaining("injected_db_failure");
        } finally {
            jdbc.execute("DROP TRIGGER IF EXISTS trg_fail_intent_update ON judge_intent");
            jdbc.execute("DROP FUNCTION IF EXISTS retolab_fail_intent_update()");
        }

        // El mismo código ya quedó consumido y no puede reutilizarse.
        MvcResult retry = mvc.perform(post("/api/v1/judge-bridge/pair/complete")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST)
                        .header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none")
                        .header("Sec-Fetch-Mode", "cors")
                        .header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1")
                        .header("Content-Length", String.valueOf(body.getBytes(StandardCharsets.UTF_8).length))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn();
        assertThat(retry.getResponse().getStatus()).isEqualTo(401);

        // Un nuevo emparejamiento válido tras recuperarse la BD aísla completamente prep2/claim2.
        String t3 = pair(EXT_A, ORIGIN_A);
        assertThat(judge.get(prep2.id()).state()).isEqualTo("CANCELED");
        assertThat(judge.get(claim2.id()).state()).isEqualTo("RECONCILE");
        assertThat(bridgePost("/api/v1/judge-bridge/pending", ORIGIN_A, t3, "{\"nonce\":\"n_fp_s3p\"}")
                .getResponse().getContentAsString()).isEqualTo("null");
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + prep2.id() + "/claim",
                ORIGIN_A, t3, "{\"nonce\":\"n_fp_s3c\",\"version\":" + judge.get(prep2.id()).version() + "}")
                .getResponse().getStatus()).isEqualTo(409);
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + claim2.id() + "/observed",
                ORIGIN_A, t3, "{\"nonce\":\"n_fp_s3o\",\"eventId\":\"ev-fp1\",\"version\":" + judge.get(claim2.id()).version()
                        + ",\"remoteId\":\"7003\",\"change\":\"UNCHANGED\",\"phase\":\"SUBMISSION_PAGE\"}")
                .getResponse().getStatus()).isEqualTo(409);
    }

    @Test
    void unexpectedJvmRestartIsolatesResidualPreparedAndClaimedIntents() throws Exception {
        fixture(116);
        UUID gen = generation();

        var dPlus = judge.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class RestartDPlus {}", Language.JAVA, null, "D_PLUS")).intent();
        String t1 = pair(EXT_A, ORIGIN_A);
        var prep = prepareBridge(116, "class RestartPrep {}");
        var claim = prepareBridge(116, "class RestartClaim {}");
        var cand = prepareBridge(116, "class RestartCand {}");
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + claim.id() + "/claim",
                ORIGIN_A, t1, "{\"nonce\":\"n_rs_clm1\",\"version\":1}").getResponse().getStatus()).isEqualTo(200);
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + cand.id() + "/claim",
                ORIGIN_A, t1, "{\"nonce\":\"n_rs_cnd1\",\"version\":1}").getResponse().getStatus()).isEqualTo(200);
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + cand.id() + "/observed",
                ORIGIN_A, t1, "{\"nonce\":\"n_rs_obs1\",\"eventId\":\"ev-rs1\",\"version\":2,\"remoteId\":\"8001\",\"change\":\"UNCHANGED\",\"phase\":\"SUBMISSION_PAGE\"}")
                .getResponse().getStatus()).isEqualTo(200);

        // Simular reinicio inesperado de JVM: instancias completamente nuevas con RAM vacía sobre la misma BD.
        Path g1FixtureFile = JudgeBridgeSecurityTest.writeSyntheticG1Fixture(
                g1FixtureDir, clock, Set.of(EXT_A, EXT_B));
        var restartedSecurity = new JudgeBridgeSecurity(db, true, Set.of(EXT_A, EXT_B), clock, API_PORT, g1FixtureFile);
        var restartedJudge = new JudgeSubmissions(db, practice, learning, List.of(restartedSecurity),
                false, null, restartedSecurity);
        var restartedMvc = MockMvcBuilders.standaloneSetup(
                        new JudgeApi(restartedJudge),
                        new JudgeBridgeApi(restartedSecurity, restartedJudge, practice, json))
                .setControllerAdvice(new ApiErrors())
                .addFilters(new JudgeBridgeFilter(restartedSecurity, json), new LocalApiFilter(json, API_PORT, WEB_PORT))
                .build();

        // El token previo al reinicio no sirve y prepare(BRIDGE) exige reemparejar.
        MvcResult oldPending = restartedMvc.perform(post("/api/v1/judge-bridge/pending")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST)
                        .header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none")
                        .header("Sec-Fetch-Mode", "cors")
                        .header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1")
                        .header("Authorization", "Bearer " + t1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nonce\":\"n_rs_oldp\"}"))
                .andReturn();
        assertThat(oldPending.getResponse().getStatus()).isEqualTo(401);
        assertThatThrownBy(() -> restartedJudge.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class AfterRestartNoPair {}", Language.JAVA, null, "BRIDGE")))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).code).isEqualTo("puente_no_emparejado"));
        assertThat(restartedJudge.get(dPlus.id()).state()).isEqualTo("PREPARED");
        assertThat(restartedJudge.get(cand.id()).state()).isEqualTo("CANDIDATE");

        // Al emparejar S2 tras el reinicio, los residuales PREPARED/CLAIMED quedan aislados.
        MvcResult issued = restartedMvc.perform(post("/api/v1/judge/bridge/pair")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST)
                        .header("Origin", "http://127.0.0.1:" + WEB_PORT)
                        .header("Sec-Fetch-Site", "same-origin")
                        .header("X-RetoLab", "1")
                        .header(Api.WORKSPACE, gen.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"extensionId\":\"" + EXT_B + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String code = json.readTree(issued.getResponse().getContentAsString()).path("code").asText();
        String body = "{\"code\":\"" + code + "\"}";
        MvcResult completed = restartedMvc.perform(post("/api/v1/judge-bridge/pair/complete")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST)
                        .header("Origin", ORIGIN_B)
                        .header("Sec-Fetch-Site", "none")
                        .header("Sec-Fetch-Mode", "cors")
                        .header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1")
                        .header("Content-Length", String.valueOf(body.getBytes(StandardCharsets.UTF_8).length))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();
        String t2 = json.readTree(completed.getResponse().getContentAsString()).path("token").asText();

        assertThat(restartedJudge.get(prep.id()).state()).isEqualTo("CANCELED");
        assertThat(restartedJudge.get(prep.id()).closeReason()).isEqualTo("bridge_session_ended");
        assertThat(restartedJudge.get(claim.id()).state()).isEqualTo("RECONCILE");
        assertThat(restartedJudge.get(claim.id()).remoteErrorCode()).isEqualTo("bridge_session_ended");
        assertThat(restartedJudge.get(dPlus.id()).state()).isEqualTo("PREPARED");
        assertThat(restartedJudge.get(cand.id()).state()).isEqualTo("CANDIDATE");

        MvcResult s2Pending = restartedMvc.perform(post("/api/v1/judge-bridge/pending")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST)
                        .header("Origin", ORIGIN_B)
                        .header("Sec-Fetch-Site", "none")
                        .header("Sec-Fetch-Mode", "cors")
                        .header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1")
                        .header("Authorization", "Bearer " + t2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nonce\":\"n_rs_s2p1\"}"))
                .andReturn();
        assertThat(s2Pending.getResponse().getStatus()).isEqualTo(200);
        assertThat(s2Pending.getResponse().getContentAsString()).isEqualTo("null");

        long prepVer = restartedJudge.get(prep.id()).version();
        MvcResult s2Claim = restartedMvc.perform(post("/api/v1/judge-bridge/intents/" + prep.id() + "/claim")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST)
                        .header("Origin", ORIGIN_B)
                        .header("Sec-Fetch-Site", "none")
                        .header("Sec-Fetch-Mode", "cors")
                        .header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1")
                        .header("Authorization", "Bearer " + t2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nonce\":\"n_rs_s2c1\",\"version\":" + prepVer + "}"))
                .andReturn();
        assertThat(s2Claim.getResponse().getStatus()).isEqualTo(409);
        assertThat(s2Claim.getResponse().getContentAsString()).contains("reclamo_rechazado");

        long claimVer = restartedJudge.get(claim.id()).version();
        MvcResult s2Obs = restartedMvc.perform(post("/api/v1/judge-bridge/intents/" + claim.id() + "/observed")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST)
                        .header("Origin", ORIGIN_B)
                        .header("Sec-Fetch-Site", "none")
                        .header("Sec-Fetch-Mode", "cors")
                        .header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1")
                        .header("Authorization", "Bearer " + t2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nonce\":\"n_rs_s2o1\",\"eventId\":\"ev-rs-x\",\"version\":" + claimVer
                                + ",\"remoteId\":\"8002\",\"change\":\"UNCHANGED\",\"phase\":\"SUBMISSION_PAGE\"}"))
                .andReturn();
        assertThat(s2Obs.getResponse().getStatus()).isEqualTo(409);
        assertThat(s2Obs.getResponse().getContentAsString()).contains("reclamo_rechazado");
    }

    @Test
    void productionWiringRequiresSessionGuardAndRejectsUnfilteredPortCalls() {
        fixture(116);
        UUID gen = generation();

        Constructor<?> autowired = Arrays.stream(JudgeSubmissions.class.getDeclaredConstructors())
                .filter(c -> c.isAnnotationPresent(Autowired.class))
                .findFirst()
                .orElseThrow();
        Class<?>[] params = autowired.getParameterTypes();
        assertThat(params).contains(JudgeBridgeSessionGuard.class);
        assertThat(params[params.length - 1]).isEqualTo(JudgeBridgeSessionGuard.class);
        assertThat(params[params.length - 1]).isNotEqualTo(ObjectProvider.class);

        autowired.setAccessible(true);
        assertThatThrownBy(() -> autowired.newInstance(db, practice, learning, null, false, null, null, null))
                .hasCauseInstanceOf(NullPointerException.class);

        UUID randomIntent = UUID.randomUUID();
        assertThatThrownBy(() -> judge.findPending(gen, 0L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("sin ámbito de sesión");
        assertThatThrownBy(() -> judge.claimOne(gen, 0L, randomIntent, 1L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("sin ámbito de sesión");
        assertThatThrownBy(() -> judge.recordObserved(gen, 0L, randomIntent, "ev-unfiltered", 1L,
                "123", "UNCHANGED", "SUBMISSION_PAGE"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("sin ámbito de sesión");
    }

    @Test
    void concurrentObservedRaceAgainstRevokeAndReplacementNeverLeaksOrDeadlocks() throws Exception {
        fixture(116);
        UUID gen = generation();
        var pool = Executors.newFixedThreadPool(4);
        try {
            // (a) observed concurrente contra revoke
            for (int i = 0; i < 10; i++) {
                String t1 = pair(EXT_A, ORIGIN_A);
                var intent = prepareBridge(116, "class ObsRevRace" + i + " {}");
                assertThat(bridgePost("/api/v1/judge-bridge/intents/" + intent.id() + "/claim",
                        ORIGIN_A, t1, "{\"nonce\":\"n_or_cl_" + i + "\",\"version\":1}")
                        .getResponse().getStatus()).isEqualTo(200);
                var start = new CountDownLatch(1);
                var done = new CountDownLatch(2);
                AtomicInteger unexpected = new AtomicInteger();
                final int idx = i;

                Future<Integer> obsFuture = pool.submit(() -> {
                    try {
                        start.await();
                        return bridgePost("/api/v1/judge-bridge/intents/" + intent.id() + "/observed",
                                ORIGIN_A, t1, "{\"nonce\":\"n_or_ob_" + idx + "\",\"eventId\":\"ev-or-" + idx
                                        + "\",\"version\":2,\"remoteId\":\"" + (9100 + idx)
                                        + "\",\"change\":\"UNCHANGED\",\"phase\":\"SUBMISSION_PAGE\"}")
                                .getResponse().getStatus();
                    } catch (Exception e) {
                        unexpected.incrementAndGet();
                        return -1;
                    } finally {
                        done.countDown();
                    }
                });
                Future<?> revFuture = pool.submit(() -> {
                    try {
                        start.await();
                        security.revoke(gen);
                    } catch (Exception e) {
                        unexpected.incrementAndGet();
                    } finally {
                        done.countDown();
                    }
                });
                start.countDown();
                assertThat(done.await(15, TimeUnit.SECONDS)).isTrue();
                int obsStatus = obsFuture.get();
                revFuture.get();
                assertThat(unexpected.get()).isZero();
                assertThat(obsStatus).isIn(200, 401, 409);

                var after = judge.get(intent.id());
                if (obsStatus == 200) {
                    assertThat(after.state()).isEqualTo("CANDIDATE");
                    assertThat(after.observedRemoteId()).isEqualTo(String.valueOf(9100 + idx));
                } else {
                    assertThat(after.state()).isEqualTo("RECONCILE");
                    assertThat(after.observedRemoteId()).isNull();
                    int events = jdbc.queryForObject(
                            "SELECT count(*) FROM judge_intent_event WHERE intent_id = ?", Integer.class, intent.id());
                    assertThat(events).isZero();
                }
            }

            // (b) observed concurrente contra sustitución de sesión (pair S2)
            for (int i = 0; i < 10; i++) {
                String t1 = pair(EXT_A, ORIGIN_A);
                var intent = prepareBridge(116, "class ObsRepRace" + i + " {}");
                assertThat(bridgePost("/api/v1/judge-bridge/intents/" + intent.id() + "/claim",
                        ORIGIN_A, t1, "{\"nonce\":\"n_op_cl_" + i + "\",\"version\":1}")
                        .getResponse().getStatus()).isEqualTo(200);
                var start = new CountDownLatch(1);
                var done = new CountDownLatch(2);
                AtomicInteger unexpected = new AtomicInteger();
                final int idx = i;

                Future<Integer> obsFuture = pool.submit(() -> {
                    try {
                        start.await();
                        return bridgePost("/api/v1/judge-bridge/intents/" + intent.id() + "/observed",
                                ORIGIN_A, t1, "{\"nonce\":\"n_op_ob_" + idx + "\",\"eventId\":\"ev-op-" + idx
                                        + "\",\"version\":2,\"remoteId\":\"" + (9200 + idx)
                                        + "\",\"change\":\"UNCHANGED\",\"phase\":\"SUBMISSION_PAGE\"}")
                                .getResponse().getStatus();
                    } catch (Exception e) {
                        unexpected.incrementAndGet();
                        return -1;
                    } finally {
                        done.countDown();
                    }
                });
                Future<String> repFuture = pool.submit(() -> {
                    try {
                        start.await();
                        return pair(EXT_B, ORIGIN_B);
                    } catch (Exception e) {
                        unexpected.incrementAndGet();
                        return null;
                    } finally {
                        done.countDown();
                    }
                });
                start.countDown();
                assertThat(done.await(15, TimeUnit.SECONDS)).isTrue();
                int obsStatus = obsFuture.get();
                String t2 = repFuture.get();
                assertThat(unexpected.get()).isZero();
                assertThat(t2).isNotNull();
                assertThat(obsStatus).isIn(200, 401, 409);

                var after = judge.get(intent.id());
                if (obsStatus == 200) {
                    assertThat(after.state()).isEqualTo("CANDIDATE");
                    assertThat(after.observedRemoteId()).isEqualTo(String.valueOf(9200 + idx));
                } else {
                    assertThat(after.state()).isEqualTo("RECONCILE");
                    assertThat(after.observedRemoteId()).isNull();
                    int events = jdbc.queryForObject(
                            "SELECT count(*) FROM judge_intent_event WHERE intent_id = ?", Integer.class, intent.id());
                    assertThat(events).isZero();
                }

                // S2 nunca puede observar el intento de S1 tras la carrera.
                MvcResult s2Obs = bridgePost("/api/v1/judge-bridge/intents/" + intent.id() + "/observed",
                        ORIGIN_B, t2, "{\"nonce\":\"n_op_s2_" + idx + "\",\"eventId\":\"ev-op-s2-" + idx
                                + "\",\"version\":" + after.version()
                                + ",\"remoteId\":\"9999\",\"change\":\"UNCHANGED\",\"phase\":\"SUBMISSION_PAGE\"}");
                assertThat(s2Obs.getResponse().getStatus()).isEqualTo(409);
                assertThat(s2Obs.getResponse().getContentAsString()).contains("reclamo_rechazado");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void expiryWithControlledClockBlocksOldSessionAndIsolatesOnRepair() throws Exception {
        fixture(116);
        // 1) Expiración por inactividad (>10 min)
        String tIdle = pair(EXT_A, ORIGIN_A);
        var idlePrep = prepareBridge(116, "class IdlePrep {}");
        var idleClaim = prepareBridge(116, "class IdleClaim {}");
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + idleClaim.id() + "/claim",
                ORIGIN_A, tIdle, "{\"nonce\":\"n_id_clm1\",\"version\":1}").getResponse().getStatus()).isEqualTo(200);

        clock.advance(Duration.ofMinutes(11));
        assertThat(bridgePost("/api/v1/judge-bridge/pending", ORIGIN_A, tIdle, "{\"nonce\":\"n_id_p1\"}")
                .getResponse().getStatus()).isEqualTo(401);
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + idlePrep.id() + "/claim",
                ORIGIN_A, tIdle, "{\"nonce\":\"n_id_c2\",\"version\":1}").getResponse().getStatus()).isEqualTo(401);
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + idleClaim.id() + "/observed",
                ORIGIN_A, tIdle, "{\"nonce\":\"n_id_o1\",\"eventId\":\"ev-id1\",\"version\":2,\"remoteId\":\"8501\",\"change\":\"UNCHANGED\",\"phase\":\"SUBMISSION_PAGE\"}")
                .getResponse().getStatus()).isEqualTo(401);
        assertThatThrownBy(() -> prepareBridge(116, "class IdleNoPair {}"))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).code).isEqualTo("puente_no_emparejado"));

        String tAfterIdle = pair(EXT_B, ORIGIN_B);
        assertThat(judge.get(idlePrep.id()).state()).isEqualTo("CANCELED");
        assertThat(judge.get(idleClaim.id()).state()).isEqualTo("RECONCILE");
        assertThat(bridgePost("/api/v1/judge-bridge/pending", ORIGIN_B, tAfterIdle, "{\"nonce\":\"n_id_s2p\"}")
                .getResponse().getContentAsString()).isEqualTo("null");
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + idlePrep.id() + "/claim",
                ORIGIN_B, tAfterIdle, "{\"nonce\":\"n_id_s2c\",\"version\":" + judge.get(idlePrep.id()).version() + "}")
                .getResponse().getStatus()).isEqualTo(409);
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + idleClaim.id() + "/observed",
                ORIGIN_B, tAfterIdle, "{\"nonce\":\"n_id_s2o\",\"eventId\":\"ev-id2\",\"version\":" + judge.get(idleClaim.id()).version()
                        + ",\"remoteId\":\"8502\",\"change\":\"UNCHANGED\",\"phase\":\"SUBMISSION_PAGE\"}")
                .getResponse().getStatus()).isEqualTo(409);

        // 2) Expiración absoluta (>30 min), manteniendo actividad periódica antes de vencer
        var absPrep = prepareBridge(116, "class AbsPrep {}");
        var absClaim = prepareBridge(116, "class AbsClaim {}");
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + absClaim.id() + "/claim",
                ORIGIN_B, tAfterIdle, "{\"nonce\":\"n_ab_clm1\",\"version\":1}").getResponse().getStatus()).isEqualTo(200);
        for (int step = 0; step < 4; step++) {
            clock.advance(Duration.ofMinutes(7));
            assertThat(bridgePost("/api/v1/judge-bridge/pending", ORIGIN_B, tAfterIdle, "{\"nonce\":\"n_ab_hb_" + step + "\"}")
                    .getResponse().getStatus()).isEqualTo(200);
        }
        clock.advance(Duration.ofMinutes(3));
        assertThat(bridgePost("/api/v1/judge-bridge/pending", ORIGIN_B, tAfterIdle, "{\"nonce\":\"n_ab_exp\"}")
                .getResponse().getStatus()).isEqualTo(401);
        assertThatThrownBy(() -> prepareBridge(116, "class AbsNoPair {}"))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).code).isEqualTo("puente_no_emparejado"));

        String tAfterAbs = pair(EXT_A, ORIGIN_A);
        assertThat(judge.get(absPrep.id()).state()).isEqualTo("CANCELED");
        assertThat(judge.get(absClaim.id()).state()).isEqualTo("RECONCILE");
        assertThat(bridgePost("/api/v1/judge-bridge/pending", ORIGIN_A, tAfterAbs, "{\"nonce\":\"n_ab_s3p\"}")
                .getResponse().getContentAsString()).isEqualTo("null");
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + absPrep.id() + "/claim",
                ORIGIN_A, tAfterAbs, "{\"nonce\":\"n_ab_s3c\",\"version\":" + judge.get(absPrep.id()).version() + "}")
                .getResponse().getStatus()).isEqualTo(409);
        assertThat(bridgePost("/api/v1/judge-bridge/intents/" + absClaim.id() + "/observed",
                ORIGIN_A, tAfterAbs, "{\"nonce\":\"n_ab_s3o\",\"eventId\":\"ev-ab2\",\"version\":" + judge.get(absClaim.id()).version()
                        + ",\"remoteId\":\"8503\",\"change\":\"UNCHANGED\",\"phase\":\"SUBMISSION_PAGE\"}")
                .getResponse().getStatus()).isEqualTo(409);
    }
}
