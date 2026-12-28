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

/** TDD offline para G2-A+: observación pasiva de veredicto visible en página de envío sin WS ni Ed25519. */
@Testcontainers
class JudgeG2APlusVerdictObserveTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static final String EXT_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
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
    private static Backup backup;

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
        backup = new Backup(db, learning);
    }

    @AfterAll
    static void teardown() {
        if (postgres != null) postgres.stop();
    }

    @BeforeEach
    void setup() {
        clock = new JudgeBridgeSecurityTest.MutableClock(
                Instant.now().truncatedTo(ChronoUnit.SECONDS), ZoneOffset.UTC);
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
        jdbc.update("DELETE FROM practice_session");
        jdbc.update("DELETE FROM revision");
        jdbc.update("DELETE FROM draft");
        jdbc.update("DELETE FROM problem_source");
        jdbc.update("DELETE FROM problem");
        jdbc.update("UPDATE workspace SET settings='{}'::jsonb");
        String fp = Db.hash("problem-116-fixture");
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

    private void writeG1(boolean includeVerdictScope) throws IOException {
        LocalDate received = clock.instant().atZone(ZoneOffset.UTC).toLocalDate();
        LocalDate until = received.plusDays(30);
        String scopes = includeVerdictScope
                ? "[\"form_autofill\",\"passive_submission_id\",\"local_private_storage\",\"direct_ce_only\",\"passive_submission_verdict\"]"
                : "[\"form_autofill\",\"passive_submission_id\",\"local_private_storage\",\"direct_ce_only\"]";
        Files.writeString(g1File, """
                {
                  "schemaVersion": 1,
                  "gate": "G1",
                  "status": "ACTIVE",
                  "revoked": false,
                  "revokedAt": null,
                  "mode": "G2_A_EXPERIMENTAL",
                  "operator": "aceptaelreto.com",
                  "provenance": "https://aceptaelreto.com/doc/contact.php",
                  "receivedDate": "%s",
                  "validUntil": "%s",
                  "manualSubmitOnly": true,
                  "lookupAllowed": false,
                  "scopes": %s,
                  "browsers": ["chrome", "chromium", "brave"],
                  "languages": ["JAVA", "C", "CPP"],
                  "allowedExtensionIds": ["%s"]
                }
                """.formatted(received, until, scopes, EXT_A), StandardCharsets.UTF_8);
    }

    private record Harness(JudgeBridgeSecurity security, JudgeSubmissions judge, MockMvc mvc,
                           String token, UUID intentId, long candidateVersion) {}

    private Harness setupHarness(boolean verdictObserveFlag, boolean manifestIncludesVerdictScope,
                                 String remoteId, String change) throws Exception {
        writeG1(manifestIncludesVerdictScope);
        var security = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, API_PORT,
                g1File, verdictObserveFlag);
        var judge = new JudgeSubmissions(db, practice, learning, List.of(security), false, null, security, null);
        var api = new JudgeBridgeApi(security, judge, practice, json);
        var filter = new JudgeBridgeFilter(security, json);
        var mvc = MockMvcBuilders.standaloneSetup(api)
                .setControllerAdvice(new ApiErrors())
                .addFilters(filter)
                .build();

        var issued = security.startPairing(workspaceGen, EXT_A);
        var session = security.completePairing(issued.code(), EXT_A, API_PORT);
        assertThat(session.verdictObserve()).isEqualTo(verdictObserveFlag && manifestIncludesVerdictScope);

        var prepared = judge.prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE")).intent();
        var claimed = judge.claimOne(workspaceGen, 0L,
                security.activePairId(workspaceGen).orElseThrow(), prepared.id(), prepared.version()).orElseThrow();

        String initBody = json.writeValueAsString(new JudgeBridgeApi.ObservedRequest(
                "nonce-" + UUID.randomUUID().toString().substring(0, 12),
                "ev-init-" + UUID.randomUUID().toString().substring(0, 8),
                claimed.version(),
                remoteId,
                change,
                "SUBMISSION_PAGE"));
        MvcResult obsResult = mvc.perform(post("/api/v1/judge-bridge/intents/" + prepared.id() + "/observed")
                        .with(req -> { req.setLocalPort(API_PORT); return req; })
                        .header("Host", HOST)
                        .header("Origin", ORIGIN_A)
                        .header("Sec-Fetch-Site", "none")
                        .header("Sec-Fetch-Mode", "cors")
                        .header("Sec-Fetch-Dest", "empty")
                        .header("X-RetoLab-Bridge", "1")
                        .header("Authorization", "Bearer " + session.token())
                        .header("Content-Length", String.valueOf(initBody.getBytes(StandardCharsets.UTF_8).length))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(initBody))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode obsJson = json.readTree(obsResult.getResponse().getContentAsString());
        return new Harness(security, judge, mvc, session.token(), prepared.id(), obsJson.path("version").asLong());
    }

    private MvcResult postObserved(Harness h, String eventId, long version, String remoteId,
                                   String change, String phase, String verdictRaw) throws Exception {
        String body = json.writeValueAsString(new JudgeBridgeApi.ObservedRequest(
                "nonce-" + UUID.randomUUID().toString().substring(0, 12),
                eventId,
                version,
                remoteId,
                change,
                phase,
                verdictRaw));
        return h.mvc().perform(post("/api/v1/judge-bridge/intents/" + h.intentId() + "/observed")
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

    @Test
    void disabledByDefaultAndRequiresG1VerdictScope() throws Exception {
        // 1) Flag apagado aunque el manifiesto tenga el scope de veredicto
        Harness flagOff = setupHarness(false, true, "9001001", "UNCHANGED");
        assertThat(flagOff.security().status().verdictObserve()).isFalse();
        assertThat(flagOff.security().verdictObserveEnabled()).isFalse();
        assertThat(flagOff.judge().hasOwnershipSource()).isFalse();
        MvcResult r1 = postObserved(flagOff, "ev-verdict-1", flagOff.candidateVersion(),
                "9001001", "UNCHANGED", "PAGE_VERDICT_PENDING", "IQ");
        assertThat(r1.getResponse().getStatus()).isEqualTo(403);
        assertThat(r1.getResponse().getContentAsString()).contains("observacion_veredicto_desactivada");

        // 2) Flag encendido pero manifiesto G1 solo con 4 alcances G2-A (sin passive_submission_verdict)
        Harness scopeMissing = setupHarness(true, false, "9001002", "UNCHANGED");
        assertThat(scopeMissing.security().isEnabled()).isTrue();
        assertThat(scopeMissing.security().isVerdictObserveEnabled()).isFalse();
        assertThat(scopeMissing.security().status().verdictObserve()).isFalse();
        MvcResult r2 = postObserved(scopeMissing, "ev-verdict-2", scopeMissing.candidateVersion(),
                "9001002", "UNCHANGED", "PAGE_VERDICT_OBSERVED", "AC");
        assertThat(r2.getResponse().getStatus()).isEqualTo(403);
        assertThat(r2.getResponse().getContentAsString()).contains("observacion_veredicto_desactivada");
    }

    @Test
    void pendingToAcFlowPreservesObservedIdNoMetricsNoWsAndExportsCleanBackupV6() throws Exception {
        Harness h = setupHarness(true, true, "9002001", "UNCHANGED");
        assertThat(h.security().status().verdictObserve()).isTrue();
        assertThat(h.judge().hasOwnershipSource()).isFalse();

        // IQ pendiente mantiene CANDIDATE y remote_evidence=OBSERVED_ID
        MvcResult iqRes = postObserved(h, "ev-iq-1", h.candidateVersion(),
                "9002001", "UNCHANGED", "PAGE_VERDICT_PENDING", "IQ");
        assertThat(iqRes.getResponse().getStatus()).isEqualTo(200);
        JsonNode iqNode = json.readTree(iqRes.getResponse().getContentAsString());
        assertThat(iqNode.path("applied").asBoolean()).isTrue();
        assertThat(iqNode.path("state").asText()).isEqualTo("CANDIDATE");
        assertThat(iqNode.path("remoteVerdictRaw").asText()).isEqualTo("IQ");
        assertThat(iqNode.path("remoteVerdict").isNull()).isTrue();
        long vAfterIq = iqNode.path("version").asLong();

        // Duplicado por eventId y por repetición de IQ
        MvcResult iqDup1 = postObserved(h, "ev-iq-1", vAfterIq,
                "9002001", "UNCHANGED", "PAGE_VERDICT_PENDING", "IQ");
        assertThat(json.readTree(iqDup1.getResponse().getContentAsString()).path("duplicateEvent").asBoolean()).isTrue();
        MvcResult iqDup2 = postObserved(h, "ev-iq-2", vAfterIq,
                "9002001", "UNCHANGED", "PAGE_VERDICT_PENDING", "IQ");
        assertThat(json.readTree(iqDup2.getResponse().getContentAsString()).path("applied").asBoolean()).isFalse();
        assertThat(json.readTree(iqDup2.getResponse().getContentAsString()).path("duplicateEvent").asBoolean()).isTrue();

        // Transición IQ -> AC (solo observación visual: nunca WS_CONTRASTED ni métricas)
        MvcResult acRes = postObserved(h, "ev-ac-1", vAfterIq,
                "9002001", "UNCHANGED", "PAGE_VERDICT_OBSERVED", "AC");
        assertThat(acRes.getResponse().getStatus()).isEqualTo(200);
        JsonNode acNode = json.readTree(acRes.getResponse().getContentAsString());
        assertThat(acNode.path("applied").asBoolean()).isTrue();
        assertThat(acNode.path("state").asText()).isEqualTo("OBSERVED");
        assertThat(acNode.path("remoteVerdictRaw").asText()).isEqualTo("AC");
        assertThat(acNode.path("remoteVerdict").asText()).isEqualTo("AC");
        long vAfterAc = acNode.path("version").asLong();

        // Intento de regresión AC -> WA o AC -> IQ rechazado (no sobrescribe)
        MvcResult waLate = postObserved(h, "ev-wa-late", vAfterAc,
                "9002001", "UNCHANGED", "PAGE_VERDICT_OBSERVED", "WA");
        assertThat(json.readTree(waLate.getResponse().getContentAsString()).path("applied").asBoolean()).isFalse();
        assertThat(json.readTree(waLate.getResponse().getContentAsString()).path("remoteVerdict").asText()).isEqualTo("AC");

        JudgeSubmissions.Intent intent = h.judge().get(h.intentId());
        assertThat(intent.remoteEvidence()).isEqualTo("OBSERVED_ID");
        assertThat(intent.observedPhase()).isEqualTo("PAGE_VERDICT_OBSERVED");
        assertThat(intent.remoteVerdictRaw()).isEqualTo("AC");
        assertThat(intent.remoteVerdict()).isEqualTo("AC");
        assertThat(intent.remoteExecutionMs()).isNull();
        assertThat(intent.remoteMemoryKib()).isNull();
        assertThat(intent.remoteRanking()).isNull();
        assertThat(intent.remoteSubmittedAt()).isNull();
        assertThat(intent.expectedAccount()).isNull();

        // Confirmación humana conserva binding=DECLARADO y remote_evidence=OBSERVED_ID sin métricas
        var confirmed = h.judge().confirm(h.intentId(), workspaceGen, new JudgeSubmissions.ConfirmRequest(
                vAfterAc, UUID.randomUUID(), true, "9002001", Practice.Verdict.AC,
                LocalDate.now(ZoneOffset.UTC), "Veredicto observado en página y revisado", null, null,
                "", true, false, null));
        assertThat(confirmed.judgeLink().binding()).isEqualTo("DECLARADO");
        assertThat(confirmed.judgeLink().remoteEvidence()).isEqualTo("OBSERVED_ID");
        assertThat(confirmed.judgeLink().accountId()).isNull();
        assertThat(confirmed.judgeLink().executionMs()).isNull();
        assertThat(confirmed.judgeLink().memoryKib()).isNull();
        assertThat(confirmed.judgeLink().ranking()).isNull();

        // Backup v6 roundtrip limpio (incluye judge_link con OBSERVED_ID, sin datos de judge_intent)
        JsonNode exported = backup.export();
        assertThat(json.writeValueAsString(exported)).doesNotContain("judge_intent");
        jdbc.update("DELETE FROM judge_intent_event");
        jdbc.update("DELETE FROM judge_intent");
        jdbc.update("DELETE FROM judge_link");
        jdbc.update("DELETE FROM learning_observation");
        jdbc.update("DELETE FROM official_result");
        jdbc.update("DELETE FROM revision");
        backup.restore(workspaceGen, exported);
        assertThat(h.judge().officialLinks(116)).hasSize(1);
        assertThat(h.judge().officialLinks(116).getFirst().remoteEvidence()).isEqualTo("OBSERVED_ID");
        assertThat(h.judge().officialLinks(116).getFirst().importedHistory()).isTrue();
    }

    @Test
    void enforcesValidationMismatchChangedPreservationTlMappingExpiryAndWsProtection() throws Exception {
        Harness h = setupHarness(true, true, "9003001", "CHANGED");

        // Fase/veredicto incompatibles o veredicto inválido
        assertThat(postObserved(h, "ev-bad-1", h.candidateVersion(),
                "9003001", "UNCHANGED", "PAGE_VERDICT_OBSERVED", "IQ").getResponse().getStatus()).isEqualTo(400);
        assertThat(postObserved(h, "ev-bad-2", h.candidateVersion(),
                "9003001", "UNCHANGED", "PAGE_VERDICT_PENDING", "AC").getResponse().getStatus()).isEqualTo(400);
        assertThat(postObserved(h, "ev-bad-3", h.candidateVersion(),
                "9003001", "UNCHANGED", "PAGE_VERDICT_OBSERVED", "UNKNOWN").getResponse().getStatus()).isEqualTo(400);
        assertThat(postObserved(h, "ev-bad-4", h.candidateVersion(),
                null, "UNCHANGED", "PAGE_VERDICT_OBSERVED", "AC").getResponse().getStatus()).isEqualTo(400);

        // Discrepancia de remoteId -> 409 discrepancia_envio
        MvcResult mismatch = postObserved(h, "ev-mismatch", h.candidateVersion(),
                "9999999", "UNCHANGED", "PAGE_VERDICT_OBSERVED", "AC");
        assertThat(mismatch.getResponse().getStatus()).isEqualTo(409);
        assertThat(mismatch.getResponse().getContentAsString()).contains("discrepancia_envio");

        // TL mapeado a TLE preservando observed_change=CHANGED (no se degrada a UNCHANGED)
        MvcResult tlRes = postObserved(h, "ev-tl", h.candidateVersion(),
                "9003001", "UNCHANGED", "PAGE_VERDICT_OBSERVED", "TL");
        assertThat(tlRes.getResponse().getStatus()).isEqualTo(200);
        JudgeSubmissions.Intent afterTl = h.judge().get(h.intentId());
        assertThat(afterTl.observedChange()).isEqualTo("CHANGED");
        assertThat(afterTl.remoteVerdictRaw()).isEqualTo("TL");
        assertThat(afterTl.remoteVerdict()).isEqualTo("TLE");
        assertThat(afterTl.remoteEvidence()).isEqualTo("OBSERVED_ID");

        // No sobrescribir un intento ya contrastado por WS
        jdbc.update("""
                UPDATE judge_intent
                SET remote_evidence = 'WS_CONTRASTED', remote_verdict_raw = 'AC', remote_verdict = 'AC',
                    remote_execution_ms = 12, remote_memory_kib = 512, remote_ranking = 3, version = version + 1
                WHERE id = ?
                """, h.intentId());
        long wsVersion = h.judge().get(h.intentId()).version();
        MvcResult overwriteWs = postObserved(h, "ev-overwrite-ws", wsVersion,
                "9003001", "UNCHANGED", "PAGE_VERDICT_OBSERVED", "WA");
        assertThat(json.readTree(overwriteWs.getResponse().getContentAsString()).path("applied").asBoolean()).isFalse();
        assertThat(h.judge().get(h.intentId()).remoteEvidence()).isEqualTo("WS_CONTRASTED");
        assertThat(h.judge().get(h.intentId()).remoteExecutionMs()).isEqualTo(12);
    }

    @Test
    void blocksAfterRevocationScopeDowngradeExpiryAndCrossSession() throws Exception {
        // 1) Revocación (unlink) bloquea reporte posterior
        Harness revoked = setupHarness(true, true, "9004001", "UNCHANGED");
        revoked.security().revoke(workspaceGen);
        assertThat(postObserved(revoked, "ev-after-revoke", revoked.candidateVersion(),
                "9004001", "UNCHANGED", "PAGE_VERDICT_OBSERVED", "AC").getResponse().getStatus()).isEqualTo(401);

        // 2) Degradación del manifiesto G1 en caliente bloquea inmediatamente
        Harness downgrade = setupHarness(true, true, "9004002", "UNCHANGED");
        writeG1(false);
        MvcResult afterDowngrade = postObserved(downgrade, "ev-after-downgrade", downgrade.candidateVersion(),
                "9004002", "UNCHANGED", "PAGE_VERDICT_OBSERVED", "AC");
        assertThat(afterDowngrade.getResponse().getStatus()).isEqualTo(403);
        assertThat(afterDowngrade.getResponse().getContentAsString()).contains("observacion_veredicto_desactivada");

        // 3) Ventana expirada (> expires_at + 5 min) no aplica el veredicto
        Harness expired = setupHarness(true, true, "9004003", "UNCHANGED");
        jdbc.update("UPDATE judge_intent SET prepared_at = statement_timestamp() - interval '16 minutes', expires_at = statement_timestamp() - interval '6 minutes' WHERE id = ?",
                expired.intentId());
        MvcResult afterExp = postObserved(expired, "ev-after-exp", expired.candidateVersion(),
                "9004003", "UNCHANGED", "PAGE_VERDICT_OBSERVED", "AC");
        assertThat(json.readTree(afterExp.getResponse().getContentAsString()).path("applied").asBoolean()).isFalse();
        assertThat(expired.judge().get(expired.intentId()).remoteVerdict()).isNull();

        // 4) Sesión B no puede reportar veredicto sobre intento de sesión A
        Harness cross = setupHarness(true, true, "9004004", "UNCHANGED");
        var issuedB = cross.security().startPairing(workspaceGen, EXT_A);
        var sessionB = cross.security().completePairing(issuedB.code(), EXT_A, API_PORT);
        assertThatThrownBy(() -> cross.judge().recordObserved(
                workspaceGen, 0L, cross.security().activePairId(workspaceGen).orElseThrow(),
                cross.intentId(), "ev-cross", cross.candidateVersion(),
                "9004004", "UNCHANGED", "PAGE_VERDICT_OBSERVED", "AC"))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).status).isEqualTo(409));
        assertThat(sessionB.verdictObserve()).isTrue();
    }
}
