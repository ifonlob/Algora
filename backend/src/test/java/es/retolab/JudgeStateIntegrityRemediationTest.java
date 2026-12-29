package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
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
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** TDD de remediación PR B (#196): H-04–H-09, F4, F8 y concurrencia sin deadlocks. */
@Testcontainers
class JudgeStateIntegrityRemediationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static final String EXT_A = "liokkefmgjlcllmdpdggpofhofifmbho";
    private static final int API_PORT = 8741;
    private static final String CODE_JAVA = "class Main { public static void main(String[] a) {} }\n";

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
        String fp = Db.hash("problem-116-rem-b");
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

    private void writeG1(boolean revoked) throws IOException {
        LocalDate received = clock.instant().atZone(ZoneOffset.UTC).toLocalDate();
        LocalDate until = received.plusDays(60);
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
                  "scopes": ["form_autofill","passive_submission_id","passive_submission_verdict","local_private_storage","direct_ce_only","user_initiated_auto_submit","background_submission_tab"],
                  "browsers": ["chrome", "chromium", "brave"],
                  "languages": ["JAVA", "C", "CPP"],
                  "allowedExtensionIds": ["%s"]
                }
                """.formatted(
                revoked ? "REVOKED" : "ACTIVE",
                revoked,
                revoked ? "\"2026-12-29T00:00:00Z\"" : "null",
                received, until, EXT_A), StandardCharsets.UTF_8);
    }

    private record Harness(JudgeBridgeSecurity security, JudgeSubmissions judge, Backup backup, UUID pairId) {}

    private Harness createHarness() throws Exception {
        writeG1(false);
        var security = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, API_PORT,
                g1File, true, true, true);
        var judge = new JudgeSubmissions(db, practice, learning, List.of(security), false, null, security, null);
        var backup = new Backup(db, learning, null, List.of(security));
        var issued = security.startPairing(workspaceGen, EXT_A);
        security.completePairing(issued.code(), EXT_A, API_PORT);
        UUID pairId = security.activePairId(workspaceGen).orElseThrow();
        return new Harness(security, judge, backup, pairId);
    }

    private JudgeBridgeIntentPort.PendingIntent prepareAndClaimAuto(Harness h, long epoch) {
        var prep = h.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE", true));
        return h.judge().claimOne(workspaceGen, epoch, h.pairId(), prep.intent().id(), prep.intent().version())
                .orElseThrow();
    }

    private JudgeSubmissions.Intent prepareClaimToCandidateIq(Harness h, long epoch, String remoteId) {
        var claimed = prepareAndClaimAuto(h, epoch);
        var subPage = h.judge().recordObserved(workspaceGen, epoch, h.pairId(), claimed.id(),
                "ev-sub-" + UUID.randomUUID(), claimed.version(), remoteId, "UNCHANGED", "SUBMISSION_PAGE");
        assertThat(subPage.applied()).isTrue();
        var iq = h.judge().recordObserved(workspaceGen, epoch, h.pairId(), claimed.id(),
                "ev-iq-" + UUID.randomUUID(), subPage.version(), remoteId, "UNCHANGED", "PAGE_VERDICT_PENDING", "IQ");
        assertThat(iq.applied()).isTrue();
        assertThat(iq.state()).isEqualTo("CANDIDATE");
        assertThat(iq.remoteVerdictRaw()).isEqualTo("IQ");
        return h.judge().get(claimed.id());
    }

    private void shiftIntentToExpired(UUID intentId, int minutesAgo) {
        jdbc.update("""
                UPDATE judge_intent
                SET prepared_at = statement_timestamp() - make_interval(mins => ?),
                    claimed_at = CASE WHEN claimed_at IS NULL THEN NULL
                        ELSE statement_timestamp() - make_interval(mins => ?) END,
                    expires_at = statement_timestamp() - make_interval(mins => ?)
                WHERE id = ?
                """, minutesAgo + 15, minutesAgo + 14, minutesAgo, intentId);
    }

    @Test
    void h04_h05_h06_candidateProtectsRemoteIdPhaseIqAndAvoids500() throws Exception {
        var h = createHarness();
        var candidate = prepareClaimToCandidateIq(h, 0L, "1001");

        // H-06 (A1a): remoteId=null sin veredicto sobre CANDIDATE NO debe lanzar excepción (ni 409 ni 500) ni mutar estado.
        var nullResHolder = new java.util.concurrent.atomic.AtomicReference<JudgeBridgeIntentPort.ObservedOutcome>();
        assertThatCode(() -> nullResHolder.set(h.judge().recordObserved(workspaceGen, 0L, h.pairId(), candidate.id(),
                "ev-null-send", candidate.version(), null, "UNKNOWN", "SEND_PAGE")))
                .doesNotThrowAnyException();
        var nullRes = nullResHolder.get();
        assertThat(nullRes.applied()).isFalse();
        assertThat(nullRes.state()).isEqualTo("CANDIDATE");
        assertThat(nullRes.observedRemoteId()).isEqualTo("1001");
        assertThat(nullRes.observedPhase()).isEqualTo("PAGE_VERDICT_PENDING");
        assertThat(nullRes.remoteVerdictRaw()).isEqualTo("IQ");

        // H-04 (A1b): remoteId contradictorio (2002 vs 1001), incluso con CHANGED, debe rechazarse con 409 discrepancia_envio.
        for (String chg : List.of("UNCHANGED", "CHANGED")) {
            assertThatThrownBy(() -> h.judge().recordObserved(workspaceGen, 0L, h.pairId(), candidate.id(),
                    "ev-other-id-" + chg, candidate.version(), "2002", chg, "SUBMISSION_PAGE"))
                    .isInstanceOf(Api.class)
                    .satisfies(ex -> {
                        Api api = (Api) ex;
                        assertThat(api.status).isEqualTo(409);
                        assertThat(api.code).isEqualTo("discrepancia_envio");
                    });
        }
        var afterMismatch = h.judge().get(candidate.id());
        assertThat(afterMismatch.observedRemoteId()).isEqualTo("1001");
        assertThat(afterMismatch.observedPhase()).isEqualTo("PAGE_VERDICT_PENDING");
        assertThat(afterMismatch.remoteVerdictRaw()).isEqualTo("IQ");
        assertThat(afterMismatch.version()).isEqualTo(candidate.version());

        // H-05 (A1c): eventos tardíos SUBMISSION_PAGE/SEND_PAGE sin veredicto sobre mismo remoteId no regresan fase ni borran IQ.
        for (String latePhase : List.of("SUBMISSION_PAGE", "SEND_PAGE")) {
            var lateSameId = h.judge().recordObserved(workspaceGen, 0L, h.pairId(), candidate.id(),
                    "ev-late-" + latePhase, candidate.version(), "1001", "UNCHANGED", latePhase);
            assertThat(lateSameId.applied()).isFalse();
            assertThat(lateSameId.state()).isEqualTo("CANDIDATE");
            assertThat(lateSameId.observedPhase()).isEqualTo("PAGE_VERDICT_PENDING");
            assertThat(lateSameId.remoteVerdictRaw()).isEqualTo("IQ");
        }
        var afterLate = h.judge().get(candidate.id());
        assertThat(afterLate.version()).isEqualTo(candidate.version());
        assertThat(afterLate.observedPhase()).isEqualTo("PAGE_VERDICT_PENDING");
        assertThat(afterLate.remoteVerdictRaw()).isEqualTo("IQ");
        assertThat(afterLate.observedChange()).isEqualTo("UNCHANGED");

        // Idempotencia: veredicto terminal AC sigue protegiendo frente a WA/IQ tardíos.
        var ac = h.judge().recordObserved(workspaceGen, 0L, h.pairId(), candidate.id(),
                "ev-ac", candidate.version(), "1001", "UNCHANGED", "PAGE_VERDICT_OBSERVED", "AC");
        assertThat(ac.applied()).isTrue();
        var dupAc = h.judge().recordObserved(workspaceGen, 0L, h.pairId(), candidate.id(),
                "ev-ac", candidate.version(), "1001", "UNCHANGED", "PAGE_VERDICT_OBSERVED", "AC");
        assertThat(dupAc.duplicateEvent()).isTrue();
        var lateWa = h.judge().recordObserved(workspaceGen, 0L, h.pairId(), candidate.id(),
                "ev-late-wa", ac.version(), "1001", "UNCHANGED", "PAGE_VERDICT_OBSERVED", "WA");
        assertThat(lateWa.applied()).isFalse();
        assertThat(lateWa.remoteVerdict()).isEqualTo("AC");

        // Promoción legítima CHANGED desde CANDIDATE conserva PAGE_VERDICT_PENDING e IQ.
        var cand2 = prepareClaimToCandidateIq(h, 0L, "3003");
        var promoted = h.judge().recordObserved(workspaceGen, 0L, h.pairId(), cand2.id(),
                "ev-chg-3003", cand2.version(), "3003", "CHANGED", "SUBMISSION_PAGE");
        assertThat(promoted.applied()).isTrue();
        assertThat(promoted.state()).isEqualTo("OBSERVED");
        assertThat(promoted.observedChange()).isEqualTo("CHANGED");
        assertThat(promoted.observedPhase()).isEqualTo("PAGE_VERDICT_PENDING");
        assertThat(promoted.remoteVerdictRaw()).isEqualTo("IQ");
    }

    @Test
    void h07_progressExpiresPreAuthButPreservesPostAuthForConservativeRecovery() throws Exception {
        var h = createHarness();

        // Pre-auth expirado: recordAutoSubmitProgress debe expirar a EXPIRED y devolver applied=false.
        var preAuth = prepareAndClaimAuto(h, 0L);
        shiftIntentToExpired(preAuth.id(), 2);
        var preRes = h.judge().recordAutoSubmitProgress(workspaceGen, 0L, h.pairId(), preAuth.id(),
                "ev-pre-expired", preAuth.version(), "BG_TAB_OPENING", null, null);
        assertThat(preRes.applied()).isFalse();
        assertThat(preRes.state()).isEqualTo("EXPIRED");
        assertThat(h.judge().get(preAuth.id()).state()).isEqualTo("EXPIRED");

        // Pre-auth INTERVENTION_REQUIRED tras expirar también debe expirar.
        var preAuth2 = prepareAndClaimAuto(h, 0L);
        shiftIntentToExpired(preAuth2.id(), 2);
        var interRes = h.judge().recordAutoSubmitProgress(workspaceGen, 0L, h.pairId(), preAuth2.id(),
                "ev-inter-expired", preAuth2.version(), "INTERVENTION_REQUIRED", "LOGIN_REQUIRED", "Inicia sesión.");
        assertThat(interRes.applied()).isFalse();
        assertThat(interRes.state()).isEqualTo("EXPIRED");

        // Post-auth expirado (> 5 min): NUNCA pasa a EXPIRED; sigue aceptando AUTO_SUBMIT_UNCERTAIN -> RECONCILE.
        var postAuth = prepareAndClaimAuto(h, 0L);
        var auth = h.judge().authorizeAutoSubmit(workspaceGen, 0L, h.pairId(), postAuth.id(),
                postAuth.version(), 116, Language.JAVA, postAuth.codeSha256());
        var dispatched = h.judge().recordAutoSubmitProgress(workspaceGen, 0L, h.pairId(), postAuth.id(),
                "ev-disp-exp", auth.version(), "AUTO_SUBMIT_DISPATCHED", null, null);
        shiftIntentToExpired(postAuth.id(), 10);
        var uncertain = h.judge().recordAutoSubmitProgress(workspaceGen, 0L, h.pairId(), postAuth.id(),
                "ev-unc-after-exp", dispatched.version(), "AUTO_SUBMIT_UNCERTAIN", "TIMEOUT", "Resultado incierto.");
        assertThat(uncertain.applied()).isTrue();
        assertThat(uncertain.state()).isEqualTo("RECONCILE");
        assertThat(uncertain.observedPhase()).isEqualTo("AUTO_SUBMIT_UNCERTAIN");
    }

    @Test
    void h08_observedAndProgressValidateVersionBeforeLazyExpiration() throws Exception {
        var h = createHarness();

        // PREPARED expirado + /observed con versión obsoleta (999): NO debe mutar a EXPIRED ni subir versión.
        var prep = h.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE", false)).intent();
        shiftIntentToExpired(prep.id(), 2);
        long vBefore = h.judge().get(prep.id()).version();
        var staleObs = h.judge().recordObserved(workspaceGen, 0L, h.pairId(), prep.id(),
                "ev-stale-ver", 999L, "5005", "UNCHANGED", "SUBMISSION_PAGE");
        assertThat(staleObs.applied()).isFalse();
        var afterStale = h.judge().get(prep.id());
        assertThat(afterStale.state()).isEqualTo("PREPARED");
        assertThat(afterStale.version()).isEqualTo(vBefore);

        // CLAIMED expirado + /observed y /progress con versión obsoleta (999): NO debe mutar a EXPIRED.
        var claimed = prepareAndClaimAuto(h, 0L);
        shiftIntentToExpired(claimed.id(), 2);
        long vClaimed = h.judge().get(claimed.id()).version();
        var staleClaimedObs = h.judge().recordObserved(workspaceGen, 0L, h.pairId(), claimed.id(),
                "ev-stale-cl-obs", 999L, "5006", "UNCHANGED", "SUBMISSION_PAGE");
        assertThat(staleClaimedObs.applied()).isFalse();
        var staleProg = h.judge().recordAutoSubmitProgress(workspaceGen, 0L, h.pairId(), claimed.id(),
                "ev-stale-prog", 999L, "BG_TAB_OPENING", null, null);
        assertThat(staleProg.applied()).isFalse();
        var staleInter = h.judge().recordAutoSubmitProgress(workspaceGen, 0L, h.pairId(), claimed.id(),
                "ev-stale-inter", 999L, "INTERVENTION_REQUIRED", "LOGIN_REQUIRED", "x");
        assertThat(staleInter.applied()).isFalse();
        var afterStaleClaimed = h.judge().get(claimed.id());
        assertThat(afterStaleClaimed.state()).isEqualTo("CLAIMED");
        assertThat(afterStaleClaimed.version()).isEqualTo(vClaimed);
    }

    @Test
    void h09_g1RevocationAndNaturalExpiryIsolateDbAndUnblockReconcileAndBackup() throws Exception {
        var h = createHarness();
        var prep = h.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE", false)).intent();
        var postAuth = prepareAndClaimAuto(h, 0L);
        h.judge().authorizeAutoSubmit(workspaceGen, 0L, h.pairId(), postAuth.id(),
                postAuth.version(), 116, Language.JAVA, postAuth.codeSha256());

        // Revocar G1 en disco y comprobar aislamiento inmediato en BD sin DELETE /pair manual.
        writeG1(true);
        assertThat(h.security().isEnabled()).isFalse();

        var prepAfter = h.judge().get(prep.id());
        var postAfter = h.judge().get(postAuth.id());
        assertThat(prepAfter.state()).isEqualTo("CANCELED");
        assertThat(prepAfter.closeReason()).isEqualTo("bridge_session_ended");
        assertThat(postAfter.state()).isEqualTo("RECONCILE");
        assertThat(postAfter.remoteErrorCode()).isEqualTo("bridge_session_ended");

        // Conciliación manual sin envío y Backup.delete("BORRAR") deben quedar desbloqueados.
        var reconciled = h.judge().reconcile(postAuth.id(), workspaceGen,
                new JudgeSubmissions.ReconcileRequest(postAfter.version(), null, true));
        assertThat(reconciled.state()).isEqualTo("CANCELED");
        h.backup().delete(workspaceGen, "BORRAR");
        workspaceGen = jdbc.queryForObject("SELECT generation FROM workspace", UUID.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM judge_intent", Integer.class)).isZero();

        // H-09 dentro de transacción activa (workspace FOR SHARE): sin self-deadlock y sin revertir aislamiento.
        writeG1(false);
        var issuedTx = h.security().startPairing(workspaceGen, EXT_A);
        h.security().completePairing(issuedTx.code(), EXT_A, API_PORT);
        UUID pairTx = h.security().activePairId(workspaceGen).orElseThrow();
        var prepTx = h.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE", false)).intent();
        writeG1(true);
        assertThatThrownBy(() -> h.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE", false)))
                .isInstanceOf(Api.class)
                .satisfies(ex -> assertThat(((Api) ex).code).isEqualTo("puente_no_emparejado"));
        assertThat(h.judge().get(prepTx.id()).state()).isEqualTo("CANCELED");
        assertThat(h.judge().get(prepTx.id()).closeReason()).isEqualTo("bridge_session_ended");
        assertThat(pairTx).isNotNull();

        // Expiración natural de sesión también aísla intentos activos.
        writeG1(false);
        var issued2 = h.security().startPairing(workspaceGen, EXT_A);
        h.security().completePairing(issued2.code(), EXT_A, API_PORT);
        var claimed2 = prepareAndClaimAuto(
                new Harness(h.security(), h.judge(), h.backup(), h.security().activePairId(workspaceGen).orElseThrow()),
                0L);
        clock.advance(Duration.ofMinutes(11)); // supera idleExpiresAt (10 min)
        assertThat(h.security().activePairId(workspaceGen)).isEmpty();
        var afterExpiry = h.judge().get(claimed2.id());
        assertThat(afterExpiry.state()).isEqualTo("RECONCILE");
        assertThat(afterExpiry.remoteErrorCode()).isEqualTo("bridge_session_ended");
        h.backup().delete(workspaceGen, "BORRAR");
        workspaceGen = jdbc.queryForObject("SELECT generation FROM workspace", UUID.class);

        // Negativas y positiva de Backup.requireIdle() (y reconcile post-restart sin RAM).
        var issued3 = h.security().startPairing(workspaceGen, EXT_A);
        h.security().completePairing(issued3.code(), EXT_A, API_PORT);
        UUID pair3 = h.security().activePairId(workspaceGen).orElseThrow();
        var preAuthActive = h.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE", true)).intent();
        h.judge().claimOne(workspaceGen, 0L, pair3, preAuthActive.id(), preAuthActive.version()).orElseThrow();
        // Pre-auth vigente sigue bloqueando BORRAR.
        assertThatThrownBy(() -> h.backup().delete(workspaceGen, "BORRAR")).isInstanceOf(Api.class);
        // Pre-auth expirado (tras crash JVM) desbloquea BORRAR.
        shiftIntentToExpired(preAuthActive.id(), 3);
        h.backup().delete(workspaceGen, "BORRAR");
        workspaceGen = jdbc.queryForObject("SELECT generation FROM workspace", UUID.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM judge_intent", Integer.class)).isZero();

        // Post-auth expirado tras crash JVM (nueva instancia security con RAM vacía) SIGUE bloqueando BORRAR hasta conciliar.
        var freshSec = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, API_PORT, g1File, true, true, true);
        var freshJudge = new JudgeSubmissions(db, practice, learning, List.of(freshSec), false, null, freshSec, null);
        var freshBackup = new Backup(db, learning, null, List.of(freshSec));
        var issued4 = freshSec.startPairing(workspaceGen, EXT_A);
        freshSec.completePairing(issued4.code(), EXT_A, API_PORT);
        UUID pair4 = freshSec.activePairId(workspaceGen).orElseThrow();
        var postCrashPrep = freshJudge.prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE", true)).intent();
        var postCrashClaim = freshJudge.claimOne(workspaceGen, 0L, pair4, postCrashPrep.id(), postCrashPrep.version()).orElseThrow();
        freshJudge.authorizeAutoSubmit(workspaceGen, 0L, pair4, postCrashClaim.id(), postCrashClaim.version(),
                116, Language.JAVA, postCrashClaim.codeSha256());
        shiftIntentToExpired(postCrashClaim.id(), 3);
        var restartedSec = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, API_PORT, g1File, true, true, true);
        var restartedJudge = new JudgeSubmissions(db, practice, learning, List.of(restartedSec), false, null, restartedSec, null);
        var restartedBackup = new Backup(db, learning, null, List.of(restartedSec));
        assertThatThrownBy(() -> restartedBackup.delete(workspaceGen, "BORRAR")).isInstanceOf(Api.class);
        var postCrashNow = restartedJudge.get(postCrashClaim.id());
        var recNoSub = restartedJudge.reconcile(postCrashClaim.id(), workspaceGen,
                new JudgeSubmissions.ReconcileRequest(postCrashNow.version(), null, true));
        assertThat(recNoSub.state()).isEqualTo("CANCELED");
        restartedBackup.delete(workspaceGen, "BORRAR");
        workspaceGen = jdbc.queryForObject("SELECT generation FROM workspace", UUID.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM judge_intent", Integer.class)).isZero();
        // H-09 post-crash + re-emparejamiento de S2 antes de expires_at: sigue permitiendo conciliar el huérfano de S1.
        var issued5 = restartedSec.startPairing(workspaceGen, EXT_A);
        restartedSec.completePairing(issued5.code(), EXT_A, API_PORT);
        UUID pair5 = restartedSec.activePairId(workspaceGen).orElseThrow();
        var orphanPrep = restartedJudge.prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE", true)).intent();
        var orphanClaim = restartedJudge.claimOne(workspaceGen, 0L, pair5, orphanPrep.id(), orphanPrep.version()).orElseThrow();
        restartedJudge.authorizeAutoSubmit(workspaceGen, 0L, pair5, orphanClaim.id(), orphanClaim.version(),
                116, Language.JAVA, orphanClaim.codeSha256());
        var s2Sec = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, API_PORT, g1File, true, true, true);
        var s2Judge = new JudgeSubmissions(db, practice, learning, List.of(s2Sec), false, null, s2Sec, null);
        var s2Issued = s2Sec.startPairing(workspaceGen, EXT_A);
        s2Sec.completePairing(s2Issued.code(), EXT_A, API_PORT);
        var orphanNow = s2Judge.get(orphanClaim.id());
        var orphanReconciled = s2Judge.reconcile(orphanClaim.id(), workspaceGen,
                new JudgeSubmissions.ReconcileRequest(orphanNow.version(), null, true));
        assertThat(orphanReconciled.state()).isEqualTo("CANCELED");
    }

    @Test
    void h09_concurrentRevokePrepareObservedProgressHasZeroDeadlocks() throws Exception {
        var allowedStatuses = Set.of(401, 403, 409);
        for (int iter = 0; iter < 5; iter++) {
            var h = createHarness();
            var claimed = prepareAndClaimAuto(h, 0L);
            var start = new CountDownLatch(1);
            var pool = Executors.newFixedThreadPool(4);
            var unexpected = new AtomicInteger();
            List<Future<?>> futures = new ArrayList<>();
            try {
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        writeG1(true);
                        h.security().isEnabled();
                    } catch (Exception e) {
                        unexpected.incrementAndGet();
                    }
                    return null;
                }));
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        h.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE", false));
                    } catch (Api expectedApi) {
                        if (!allowedStatuses.contains(expectedApi.status)) unexpected.incrementAndGet();
                    } catch (Exception e) {
                        unexpected.incrementAndGet();
                    }
                    return null;
                }));
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        h.judge().recordAutoSubmitProgress(workspaceGen, 0L, h.pairId(), claimed.id(),
                                "ev-conc-prog-" + UUID.randomUUID(), claimed.version(), "BG_TAB_OPENING", null, null);
                    } catch (Api expectedApi) {
                        if (!allowedStatuses.contains(expectedApi.status)) unexpected.incrementAndGet();
                    } catch (Exception e) {
                        unexpected.incrementAndGet();
                    }
                    return null;
                }));
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        h.judge().recordObserved(workspaceGen, 0L, h.pairId(), claimed.id(),
                                "ev-conc-obs-" + UUID.randomUUID(), claimed.version(), "9001", "UNCHANGED", "SUBMISSION_PAGE");
                    } catch (Api expectedApi) {
                        if (!allowedStatuses.contains(expectedApi.status)) unexpected.incrementAndGet();
                    } catch (Exception e) {
                        unexpected.incrementAndGet();
                    }
                    return null;
                }));
                start.countDown();
                for (var f : futures) {
                    f.get(10, TimeUnit.SECONDS);
                }
            } finally {
                pool.shutdownNow();
                pool.awaitTermination(5, TimeUnit.SECONDS);
            }
            assertThat(unexpected.get()).isZero();
            assertThat(h.security().activePairId(workspaceGen)).isEmpty();
            // Tras finalizar la revocación, no debe quedar ningún PREPARED ni CLAIMED sin aislar.
            int activeLeft = jdbc.queryForObject(
                    "SELECT count(*) FROM judge_intent WHERE state IN ('PREPARED','CLAIMED') AND channel = 'BRIDGE'",
                    Integer.class);
            assertThat(activeLeft).isZero();
        }
    }

    @Test
    void f4_activePairIdRejectsImmediatelyWhenProfileEpochChangesBeforeResetHook() throws Exception {
        // Caso 1: activePairId() debe ser el PRIMERO en detectar el cambio de epoch (mata M83).
        var h1 = createHarness();
        jdbc.update("""
                INSERT INTO judge_profile(id, judge, account_id, epoch, lookup_enabled, updated_at)
                VALUES (1, 'ACEPTA_EL_RETO', '4242', 1, false, now())
                """);
        assertThat(h1.security().activePairId(workspaceGen)).isEmpty();
        assertThatThrownBy(() -> h1.judge().prepare(116, workspaceGen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, CODE_JAVA, Language.JAVA, null, "BRIDGE", false)))
                .isInstanceOf(Api.class)
                .satisfies(ex -> {
                    Api api = (Api) ex;
                    assertThat(api.status).isEqualTo(409);
                    assertThat(api.code).isEqualTo("puente_no_emparejado");
                });

        // Caso 2: isSessionActive() con sesión nueva en epoch=1 y cambio 1 -> 2.
        var issued2 = h1.security().startPairing(workspaceGen, EXT_A);
        h1.security().completePairing(issued2.code(), EXT_A, API_PORT);
        UUID pair2 = h1.security().activePairId(workspaceGen).orElseThrow();
        jdbc.update("UPDATE judge_profile SET epoch = 2 WHERE id = 1");
        assertThat(h1.security().isSessionActive(pair2, workspaceGen)).isFalse();

        // Caso 3: bindPreparedIntent() tras borrado de perfil (epoch 2 -> 0).
        var issued3 = h1.security().startPairing(workspaceGen, EXT_A);
        h1.security().completePairing(issued3.code(), EXT_A, API_PORT);
        UUID pair3 = h1.security().activePairId(workspaceGen).orElseThrow();
        jdbc.update("DELETE FROM judge_profile WHERE id = 1");
        assertThat(h1.security().bindPreparedIntent(pair3, UUID.randomUUID())).isFalse();
    }

    @Test
    void f8_reconcileWithRemoteIdClearsStaleAutoSubmitPhaseWithoutEnablingG2B() throws Exception {
        var h = createHarness();
        var postAuth = prepareAndClaimAuto(h, 0L);
        var auth = h.judge().authorizeAutoSubmit(workspaceGen, 0L, h.pairId(), postAuth.id(),
                postAuth.version(), 116, Language.JAVA, postAuth.codeSha256());
        var uncertain = h.judge().recordAutoSubmitProgress(workspaceGen, 0L, h.pairId(), postAuth.id(),
                "ev-unc-f8", auth.version(), "AUTO_SUBMIT_UNCERTAIN", "TIMEOUT", "Incertidumbre.");
        assertThat(uncertain.observedPhase()).isEqualTo("AUTO_SUBMIT_UNCERTAIN");

        var reconciled = h.judge().reconcile(postAuth.id(), workspaceGen,
                new JudgeSubmissions.ReconcileRequest(uncertain.version(), "778899", false));
        assertThat(reconciled.state()).isEqualTo("CANDIDATE");
        assertThat(reconciled.observedRemoteId()).isEqualTo("778899");
        assertThat(reconciled.observedPhase()).isNull();
        assertThat(reconciled.remoteErrorCode()).isNull();
        assertThat(reconciled.remoteErrorMessage()).isNull();
        assertThat(reconciled.nextPollAt()).isNull();
        assertThat(reconciled.remoteEvidence()).isEqualTo("OBSERVED_ID");
        assertThat(h.judge().blockingAutoSubmit(116, workspaceGen)).isEmpty();

        // Caso mismo remoteId ya fijado + fase obsoleta AUTO_SUBMIT_UNCERTAIN (mata M84 directamente).
        var sameIdPrep = prepareAndClaimAuto(h, 0L);
        var sameIdAuth = h.judge().authorizeAutoSubmit(workspaceGen, 0L, h.pairId(), sameIdPrep.id(),
                sameIdPrep.version(), 116, Language.JAVA, sameIdPrep.codeSha256());
        var sameIdUnc = h.judge().recordAutoSubmitProgress(workspaceGen, 0L, h.pairId(), sameIdPrep.id(),
                "ev-unc-same-id", sameIdAuth.version(), "AUTO_SUBMIT_UNCERTAIN", "TIMEOUT", "Incertidumbre.");
        jdbc.update("UPDATE judge_intent SET observed_remote_id = '778899' WHERE id = ?", sameIdPrep.id());
        var recSameAuto = h.judge().reconcile(sameIdPrep.id(), workspaceGen,
                new JudgeSubmissions.ReconcileRequest(sameIdUnc.version(), "778899", false));
        assertThat(recSameAuto.observedPhase()).isNull();
        assertThat(recSameAuto.remoteErrorCode()).isNull();
        assertThat(recSameAuto.remoteErrorMessage()).isNull();

        // Negativa F8: reconcile(mismo remoteId) sobre CANDIDATE con PAGE_VERDICT_PENDING+IQ preserva ambos.
        var cand = prepareClaimToCandidateIq(h, 0L, "889900");
        var recSame = h.judge().reconcile(cand.id(), workspaceGen,
                new JudgeSubmissions.ReconcileRequest(cand.version(), "889900", false));
        assertThat(recSame.observedPhase()).isEqualTo("PAGE_VERDICT_PENDING");
        assertThat(recSame.remoteVerdictRaw()).isEqualTo("IQ");
    }
}
