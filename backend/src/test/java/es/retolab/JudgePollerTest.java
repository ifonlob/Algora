package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

// T10-T12: JudgePoller en PostgreSQL 17 real (Testcontainers) con JudgeSubmissions como JudgePollStore real
// y SimulatedJudgeServer en 127.0.0.1.
@Testcontainers
class JudgePollerTest {

    static final class MutableClock extends Clock {
        private volatile Instant instant;
        private final ZoneId zone;

        MutableClock(Instant initial, ZoneId zone) {
            this.instant = initial;
            this.zone = zone;
        }

        void advance(Duration d) {
            instant = instant.plus(d);
        }

        @Override public ZoneId getZone() { return zone; }
        @Override public Clock withZone(ZoneId z) { return new MutableClock(instant, z); }
        @Override public Instant instant() { return instant; }
    }

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static JdbcTemplate jdbc;
    private static ObjectMapper json;
    private static Db db;
    private static Practice practice;
    private static Learning learning;
    private static JudgeSubmissions submissions;
    private static final Map<UUID, JudgeOwnership.Proof> proofs = new java.util.concurrent.ConcurrentHashMap<>();

    private SimulatedJudgeServer server;
    private JudgeWsClient client;
    private MutableClock clock;

    @BeforeAll
    static void setupDatabase() {
        postgres.start();
        DriverManagerDataSource ds = new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        jdbc = new JdbcTemplate(ds);
        json = new ObjectMapper();
        TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        org.flywaydb.core.Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration").load().migrate();
        db = new Db(jdbc, json, tx);
        practice = new Practice(db);
        Catalog catalog = new Catalog(db, practice);
        learning = new Learning(db, catalog, practice);
        submissions = new JudgeSubmissions(db, practice, learning, List.of(), true, proofs::get);
    }

    @AfterAll
    static void teardownDb() {
        if (postgres != null) postgres.stop();
    }

    @BeforeEach
    void setUp() throws Exception {
        proofs.clear();
        jdbc.update("DELETE FROM judge_submission_budget");
        jdbc.update("UPDATE judge_request_gate SET ticket=NULL, reserved_at=NULL, next_ws_at='-infinity', next_catalog_at='-infinity'");
        jdbc.update("DELETE FROM judge_poll_scope");
        jdbc.update("DELETE FROM judge_intent_event");
        jdbc.update("DELETE FROM judge_intent");
        jdbc.update("DELETE FROM judge_profile");
        jdbc.update("DELETE FROM judge_link");
        jdbc.update("DELETE FROM learning_observation");
        jdbc.update("DELETE FROM official_result");
        jdbc.update("DELETE FROM practice_session");
        jdbc.update("DELETE FROM revision");
        jdbc.update("DELETE FROM problem");
        server = new SimulatedJudgeServer();
        client = new JudgeWsClient(server.baseUri(), json, true);
        clock = new MutableClock(Instant.now().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.close();
    }

    private UUID generation() {
        return jdbc.queryForObject("SELECT generation FROM workspace", UUID.class);
    }

    private void seedProblem(int problemId) {
        jdbc.update("""
                INSERT INTO problem(id, title, personal_only, reviewed_source, pedagogy)
                VALUES (?, 'Reto ' || ?, false, ?, '{"level":1,"concepts":["Bucles"]}'::jsonb)
                """, problemId, problemId, "a".repeat(64));
    }

    private JudgeSubmissions.Intent createPollingIntent(int problemId, Language language,
                                                        String accountId, String remoteId) {
        if (accountId != null) {
            jdbc.update("""
                    INSERT INTO judge_profile(id, judge, account_id, epoch, lookup_enabled)
                    VALUES (1, 'ACEPTA_EL_RETO', ?, 1, true)
                    ON CONFLICT (id) DO UPDATE SET account_id = EXCLUDED.account_id, lookup_enabled = true
                    """, accountId);
        }
        var prepared = submissions.prepare(problemId, generation(),
                new JudgeSubmissions.PrepareRequest(UUID.randomUUID(), null,
                        "class Main {}", language, null, "D_PLUS")).intent();
        jdbc.update("UPDATE judge_profile SET lookup_enabled = true WHERE id = 1");
        if (accountId == null) {
            jdbc.update("""
                    UPDATE judge_intent
                    SET state = 'POLLING', observed_remote_id = ?, next_poll_at = statement_timestamp(),
                        poll_started_at = statement_timestamp(),
                        poll_expires_at = statement_timestamp() + interval '5 minutes',
                        version = version + 1
                    WHERE id = ?
                    """, remoteId, prepared.id());
            return submissions.get(prepared.id());
        }
        proofs.put(prepared.id(), new JudgeOwnership.Proof(prepared.id(), generation(), prepared.judge(),
                submissions.profile().epoch(), accountId, remoteId, problemId, language));
        return submissions.reconcile(prepared.id(), generation(),
                new JudgeSubmissions.ReconcileRequest(prepared.version(), remoteId));
    }

    @Test
    void declaredAccountAndManualIdNeverAuthorizeFirstGet() {
        seedProblem(116);
        var local = new JudgeSubmissions(db, practice, learning, List.of(), true);
        jdbc.update("INSERT INTO judge_profile(id, judge, account_id, epoch, lookup_enabled) VALUES (1,'ACEPTA_EL_RETO','42',1,true)");
        var intent = local.prepare(116, generation(), new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class Main {}", Language.JAVA, null, "D_PLUS")).intent();
        var candidate = local.reconcile(intent.id(), generation(),
                new JudgeSubmissions.ReconcileRequest(intent.version(), "995"));
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.json(200,
                SimulatedJudgeServer.submissionJson("995", "99", "116", "JAVA", "AC", 1, 100, 1, "1700000000")));
        var worker = new JudgePoller(local, client, true, clock, Duration.ofSeconds(10), "no-source");
        worker.pollOnce();
        assertThat(server.requestCount()).isZero();
        assertThat(candidate.state()).isEqualTo("CANDIDATE");
        assertThat(candidate.nextPollAt()).isNull();
        assertThat(worker.contribute().lookup()).isFalse();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> local.updateProfile(generation(), "42", true))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 403);
        // Simular una cola persistida por un binario previo: tampoco permite el primer GET.
        jdbc.update("""
                UPDATE judge_intent SET state='POLLING', next_poll_at=statement_timestamp(),
                    poll_expires_at=statement_timestamp()+interval '5 minutes' WHERE id=?
                """, intent.id());
        worker.recoverLeasesOnStartup();
        assertThat(worker.pollOnce()).isFalse();
        assertThat(local.get(intent.id()).remoteErrorCode()).isEqualTo("ownership_unverified");
        assertThat(server.requestCount()).isZero();
    }

    @Test
    void bridgeRejectsForeignMissingReplayedOrAmbiguousOwnershipBeforeAnyGet() {
        seedProblem(116);
        UUID g = generation();
        var profile = submissions.updateProfile(g, "42", true);
        var worker = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "bridge");
        for (String scenario : List.of("foreign", "absent", "otherId", "otherIntent", "oldWorkspace",
                "oldEpoch", "otherProblem", "otherLanguage", "unknown", "wrongPhase", "changed")) {
            var i = submissions.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                    UUID.randomUUID(), null, "class Main {}", Language.JAVA, null, "BRIDGE")).intent();
            var claim = submissions.claimOne(g, profile.epoch(), i.id(), i.version()).orElseThrow();
            if (!scenario.equals("absent")) {
                proofs.put(i.id(), new JudgeOwnership.Proof(
                        scenario.equals("otherIntent") ? UUID.randomUUID() : i.id(),
                        scenario.equals("oldWorkspace") ? UUID.randomUUID() : g, i.judge(),
                        scenario.equals("oldEpoch") ? profile.epoch() - 1 : profile.epoch(),
                        scenario.equals("foreign") ? "99" : "42", scenario.equals("otherId") ? "996" : "995",
                        scenario.equals("otherProblem") ? 117 : 116,
                        scenario.equals("otherLanguage") ? Language.CPP : Language.JAVA));
            }
            String change = switch (scenario) {
                case "unknown" -> "UNKNOWN";
                case "changed" -> "CHANGED";
                default -> "UNCHANGED";
            };
            submissions.recordObserved(g, profile.epoch(), i.id(), scenario, claim.version(), "995", change,
                    scenario.equals("wrongPhase") ? "OTHER" : "SUBMISSION_PAGE");
            var after = submissions.get(i.id());
            assertThat(after.state()).as(scenario).isEqualTo(scenario.equals("changed") ? "OBSERVED" : "CANDIDATE");
            assertThat(after.nextPollAt()).isNull();
            assertThat(worker.pollOnce()).as(scenario).isFalse();
            assertThat(server.requestCount()).as(scenario).isZero();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM judge_submission_budget", Integer.class)).isZero();
    }

    @Test
    void exactBridgeOwnershipAllowsOnlyTheVerifiedReadAndRevocationStopsRetry() {
        seedProblem(116);
        UUID g = generation();
        var profile = submissions.updateProfile(g, "42", true);
        var i = submissions.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class Main {}", Language.JAVA, null, "BRIDGE")).intent();
        var claim = submissions.claimOne(g, profile.epoch(), i.id(), i.version()).orElseThrow();
        proofs.put(i.id(), new JudgeOwnership.Proof(i.id(), g, i.judge(), profile.epoch(), "42", "994", 116, Language.JAVA));
        var outcome = submissions.recordObserved(g, profile.epoch(), i.id(), "owned", claim.version(),
                "994", "UNCHANGED", "SUBMISSION_PAGE");
        assertThat(outcome.state()).isEqualTo("POLLING");
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.status(503, Map.of()));
        var worker = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "owned");
        assertThat(worker.pollOnce()).isTrue();
        assertThat(server.requestCount()).isOne();
        proofs.clear();
        clock.advance(Duration.ofSeconds(20));
        jdbc.update("UPDATE judge_intent SET next_poll_at=statement_timestamp() WHERE id=?", i.id());
        assertThat(worker.pollOnce()).isFalse();
        assertThat(submissions.get(i.id()).state()).isEqualTo("RECONCILE");
        assertThat(server.requestCount()).isOne();
    }

    @Test
    void queuedOwnershipIsRecheckedBeforeBudgetAndAfterReservation() {
        seedProblem(116);
        var worker = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "queue");
        for (String scenario : List.of("revoked", "replacedId", "epoch", "disabled")) {
            var intent = createPollingIntent(116, Language.JAVA, "42", "997");
            assertThat(intent.state()).isEqualTo("POLLING");
            switch (scenario) {
                case "revoked" -> proofs.clear();
                case "replacedId" -> jdbc.update("UPDATE judge_intent SET observed_remote_id='998' WHERE id=?", intent.id());
                case "epoch" -> jdbc.update("UPDATE judge_profile SET epoch=epoch+1");
                case "disabled" -> jdbc.update("UPDATE judge_profile SET lookup_enabled=false");
            }
            assertThat(worker.pollOnce()).as(scenario).isFalse();
            var rejected = submissions.get(intent.id());
            assertThat(rejected.state()).isEqualTo("RECONCILE");
            assertThat(rejected.remoteErrorCode()).isEqualTo("ownership_unverified");
            assertThat(rejected.pollCount()).isZero();
            assertThat(server.requestCount()).isZero();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM judge_submission_budget", Integer.class)).isZero();
        var last = createPollingIntent(116, Language.JAVA, "42", "999");
        var reads = new AtomicInteger();
        var revoking = new JudgeSubmissions(db, practice, learning, List.of(), true,
                id -> reads.incrementAndGet() == 1 ? proofs.get(id) : null);
        new JudgePoller(revoking, client, true, clock, Duration.ofSeconds(10), "last-check").pollOnce();
        assertThat(reads.get()).isEqualTo(2);
        assertThat(submissions.get(last.id()).remoteErrorCode()).isEqualTo("ownership_unverified");
        assertThat(server.requestCount()).isZero();
        assertThat(jdbc.queryForObject("SELECT ticket IS NULL FROM judge_request_gate", Boolean.class)).isTrue();
    }

    @Test
    void disabledByDefaultMakesZeroRequestsAndReportsCapabilityFalse() {
        seedProblem(116);
        createPollingIntent(116, Language.JAVA, "42", "9007199254740993");
        JudgePoller poller = new JudgePoller(submissions, client, false, clock, Duration.ofSeconds(10), "poller-test");

        assertThat(poller.contribute().lookup()).isFalse();
        assertThat(poller.contribute().assist()).isFalse();
        assertThat(poller.contribute().receipt()).isFalse();
        assertThat(poller.pollOnce()).isFalse();
        assertThat(server.requestCount()).isZero();
    }

    @Test
    void pollsIqThenAcWithMetricsRankingAndZeroAcademicWrites() {
        seedProblem(116);
        String bigRemote = "9007199254740993";
        var intent = createPollingIntent(116, Language.JAVA, "42", bigRemote);
        AtomicInteger call = new AtomicInteger();
        server.onRequest(req -> {
            int n = call.incrementAndGet();
            if (n == 1) {
                return SimulatedJudgeServer.MockResponse.json(200,
                        SimulatedJudgeServer.submissionJson(bigRemote, "42", "116", "JAVA", "IQ", null, null, null, "1700000000"));
            }
            return SimulatedJudgeServer.MockResponse.json(200,
                    SimulatedJudgeServer.submissionJson(bigRemote, "42", "116", "JAVA", "AC", 15, 2048, 4, "1700000010000"));
        });

        JudgePoller poller = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "poller-test");
        assertThat(poller.pollOnce()).isTrue();
        var afterIq = submissions.get(intent.id());
        assertThat(afterIq.state()).isEqualTo("POLLING");
        assertThat(afterIq.pollCount()).isEqualTo(1);
        assertThat(afterIq.remoteVerdictRaw()).isEqualTo("IQ");
        assertThat(afterIq.remoteVerdict()).isNull();
        assertThat(afterIq.nextPollAt()).isNotNull();

        // Advance both Java Clock and DB next_poll_at without sleeping
        clock.advance(Duration.ofSeconds(15));
        jdbc.update("UPDATE judge_intent SET next_poll_at = statement_timestamp() WHERE id = ?", intent.id());

        assertThat(poller.pollOnce()).isTrue();
        var afterAc = submissions.get(intent.id());
        assertThat(afterAc.state()).isEqualTo("OBSERVED");
        assertThat(afterAc.pollCount()).isEqualTo(2);
        assertThat(afterAc.remoteEvidence()).isEqualTo("WS_CONTRASTED");
        assertThat(afterAc.remoteVerdictRaw()).isEqualTo("AC");
        assertThat(afterAc.remoteVerdict()).isEqualTo("AC");
        assertThat(afterAc.remoteExecutionMs()).isEqualTo(15);
        assertThat(afterAc.remoteMemoryKib()).isEqualTo(2048);
        assertThat(afterAc.remoteRanking()).isEqualTo(4);
        assertThat(afterAc.nextPollAt()).isNull();

        // Zero academic writes
        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM learning_observation", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM judge_link", Integer.class)).isZero();
        assertThat(server.requests()).allMatch(r -> "GET".equals(r.method()));
    }

    @Test
    void mapsOlIrTlMlWithoutInventingMetrics() {
        int[] problemIds = {116, 117, 118, 119};
        String[] rawVerdicts = {"OL", "IR", "TL", "ML"};
        String[] mappedVerdicts = {"OTRO", "OTRO", "TLE", "MLE"};
        JudgePoller poller = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "poller-test");

        for (int i = 0; i < problemIds.length; i++) {
            int pid = problemIds[i];
            String raw = rawVerdicts[i];
            String remote = "900719925474100" + i;
            seedProblem(pid);
            var intent = createPollingIntent(pid, Language.CPP, "42", remote);
            server.onRequest(req -> SimulatedJudgeServer.MockResponse.json(200,
                    SimulatedJudgeServer.submissionJson(remote, "42", String.valueOf(pid), "CPP", raw, 99, 999, 2, "1700000000")));
            assertThat(poller.pollOnce()).isTrue();
            var updated = submissions.get(intent.id());
            assertThat(updated.state()).isEqualTo("OBSERVED");
            assertThat(updated.remoteVerdictRaw()).isEqualTo(raw);
            assertThat(updated.remoteVerdict()).isEqualTo(mappedVerdicts[i]);
            assertThat(updated.remoteExecutionMs()).isNull();
            assertThat(updated.remoteMemoryKib()).isNull();
            assertThat(updated.remoteRanking()).isNull();
            clock.advance(Duration.ofSeconds(10));
        }
    }

    @Test
    void stopsAttemptOnAccountProblemOrLanguageMismatch() {
        seedProblem(116);
        var intentAcct = createPollingIntent(116, Language.JAVA, "42", "501");
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.json(200,
                SimulatedJudgeServer.submissionJson("501", "999", "116", "JAVA", "AC", 5, 100, 1, "1700000000")));
        JudgePoller poller = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "poller-test");
        assertThat(poller.pollOnce()).isTrue();
        var afterAcct = submissions.get(intentAcct.id());
        assertThat(afterAcct.state()).isEqualTo("RECONCILE");
        assertThat(afterAcct.remoteVerdict()).isNull();
        assertThat(afterAcct.remoteErrorCode()).isEqualTo("mismatch");

        clock.advance(Duration.ofSeconds(10));
        var intentLang = createPollingIntent(116, Language.JAVA, "42", "502");
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.json(200,
                SimulatedJudgeServer.submissionJson("502", "42", "116", "C", "AC", 5, 100, 1, "1700000000")));
        assertThat(poller.pollOnce()).isTrue();
        var afterLang = submissions.get(intentLang.id());
        assertThat(afterLang.state()).isEqualTo("RECONCILE");
        assertThat(afterLang.remoteVerdict()).isNull();
        assertThat(afterLang.remoteErrorCode()).isEqualTo("mismatch");

        clock.advance(Duration.ofSeconds(10));
        var intentProb = createPollingIntent(116, Language.JAVA, "42", "503");
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.json(200,
                SimulatedJudgeServer.submissionJson("503", "42", "117", "JAVA", "AC", 5, 100, 1, "1700000000")));
        assertThat(poller.pollOnce()).isTrue();
        var afterProb = submissions.get(intentProb.id());
        assertThat(afterProb.state()).isEqualTo("RECONCILE");
        assertThat(afterProb.remoteVerdict()).isNull();
        assertThat(afterProb.remoteErrorCode()).isEqualTo("mismatch");
    }

    @Test
    void stopsScopeOn403Or429WithoutAutoResume() {
        seedProblem(116);
        var intent1 = createPollingIntent(116, Language.JAVA, "42", "601");
        createPollingIntent(116, Language.JAVA, "42", "602");
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.status(429,
                Map.of("Retry-After", List.of("60"))));
        JudgePoller poller = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "poller-test");

        // Persistente (F2): 429 con Retry-After=60s sobrevive a un reinicio (nueva instancia poller2).
        Instant before = clock.instant();
        assertThat(poller.pollOnce()).isTrue();
        assertThat(poller.isScopeStopped()).isTrue();
        assertThat(poller.blockedUntil()).isEqualTo(before.plusSeconds(60));
        assertThat(submissions.get(intent1.id()).state()).isEqualTo("RECONCILE");
        assertThat(server.requestCount()).isEqualTo(1);

        JudgePoller restarted = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "poller-restarted");
        assertThat(restarted.isScopeStopped()).isTrue();
        assertThat(restarted.blockedUntil()).isEqualTo(before.plusSeconds(60));
        assertThat(restarted.contribute().lookup()).isFalse();
        assertThat(restarted.pollOnce()).isFalse();
        assertThat(server.requestCount()).isEqualTo(1);

        // Tras expirar Retry-After: se reabre el ámbito, pero el intento previo sigue en RECONCILE.
        clock.advance(Duration.ofSeconds(61));
        assertThat(restarted.isScopeStopped()).isFalse();
        assertThat(restarted.contribute().lookup()).isTrue();
        assertThat(submissions.get(intent1.id()).state()).isEqualTo("RECONCILE");

        // Un nuevo intento sí puede consultarse tras expirar el 429.
        var freshAfter429 = createPollingIntent(116, Language.JAVA, "42", "602");
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.json(200,
                SimulatedJudgeServer.submissionJson("602", "42", "116", "JAVA", "AC", 1, 100, 1, "1700000000")));
        assertThat(restarted.pollOnce()).isTrue();
        assertThat(submissions.get(freshAfter429.id()).state()).isEqualTo("OBSERVED");

        // F1: 429 con HTML grande (> 64 KiB) también persiste bloqueo.
        byte[] largeHtml = ("<html>" + "x".repeat(65537) + "</html>").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var intent429 = createPollingIntent(116, Language.JAVA, "42", "603");
        clock.advance(Duration.ofSeconds(10));
        JudgePoller poller429 = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "poller-429");
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.raw(429, "text/html", largeHtml,
                Map.of("Retry-After", List.of("45"))));
        assertThat(poller429.pollOnce()).isTrue();
        assertThat(poller429.isScopeStopped()).isTrue();
        assertThat(poller429.blockedUntil()).isNotNull();
        assertThat(poller429.contribute().lookup()).isFalse();
        assertThat(submissions.get(intent429.id()).state()).isEqualTo("RECONCILE");
        assertThat(submissions.get(intent429.id()).remoteErrorCode()).isEqualTo("http_429");
        submissions.clearScopeStop();

        // F1 + F2: 403 con HTML grande (> 64 KiB) detiene de forma permanente incluso tras reinicio y +365 días.
        clock.advance(Duration.ofSeconds(10));
        createPollingIntent(116, Language.JAVA, "42", "604");
        JudgePoller poller403 = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "poller-403");
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.raw(403, "text/html", largeHtml, Map.of()));
        assertThat(poller403.pollOnce()).isTrue();
        assertThat(poller403.isScopeStopped()).isTrue();
        assertThat(poller403.blockedUntil()).isNull();
        assertThat(poller403.contribute().lookup()).isFalse();
        assertThat(poller403.contribute().reason()).isNotBlank();

        clock.advance(Duration.ofDays(365));
        JudgePoller afterRestart403 = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "poller-403-b");
        assertThat(afterRestart403.isScopeStopped()).isTrue();
        assertThat(afterRestart403.contribute().lookup()).isFalse();
        assertThat(afterRestart403.pollOnce()).isFalse();
        submissions.clearScopeStop();
        assertThat(afterRestart403.isScopeStopped()).isFalse();
    }

    @Test
    void persistentPollScopeSurvivesBackupDeleteRestoreAndConcurrent403Vs429() throws Exception {
        seedProblem(116);
        var backup = new Backup(db, learning);
        UUID g = generation();
        var intent = submissions.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class PollBackup{}", Language.JAVA, null, "D_PLUS")).intent();
        submissions.confirm(intent.id(), g, new JudgeSubmissions.ConfirmRequest(
                intent.version(), UUID.randomUUID(), true, "610",
                Practice.Verdict.AC, java.time.LocalDate.now(), "r", null, false, null, false, false, null));
        var exported = backup.export();

        // Probar la carrera de persistencia sin autorizar dos GET simultáneos.
        createPollingIntent(116, Language.JAVA, "42", "611");
        createPollingIntent(116, Language.JAVA, "42", "612");
        var start = new java.util.concurrent.CyclicBarrier(2);
        var p1 = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "p-conc-1");
        var p2 = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "p-conc-2");
        try (var pool = Executors.newFixedThreadPool(2)) {
            var f1 = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return submissions.recordScopeStop(429, clock.instant().plusSeconds(60), "429");
            });
            var f2 = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return submissions.recordScopeStop(403, null, "403");
            });
            assertThat(f1.get(10, TimeUnit.SECONDS).stopped()).isTrue();
            assertThat(f2.get(10, TimeUnit.SECONDS).httpStatus()).isEqualTo(403);
        }
        assertThat(server.requestCount()).isZero();
        var afterRace = submissions.scopeState(clock.instant());
        assertThat(afterRace.stopped()).isTrue();
        assertThat(afterRace.httpStatus()).isEqualTo(403);
        assertThat(afterRace.blockedUntil()).isNull();
        backup.delete(g, "BORRAR");
        assertThat(p1.isScopeStopped()).isTrue();
        assertThat(submissions.scopeState(clock.instant().plus(Duration.ofDays(30))).httpStatus()).isEqualTo(403);
        backup.restore(generation(), exported);
        assertThat(p2.isScopeStopped()).isTrue();
        assertThat(p2.contribute().lookup()).isFalse();
        assertThat(exported.path("tables").has("judge_poll_scope")).isFalse();
    }

    @Test
    void failsClosedWhenExpectedAccountOrLanguageIsUnavailable() {
        // F3a: sin expected_account no se otorga WS_CONTRASTED
        seedProblem(116);
        var noAccount = createPollingIntent(116, Language.JAVA, null, "650");
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.json(200,
                SimulatedJudgeServer.submissionJson("650", "42", "116", "JAVA", "AC", 5, 100, 1, "1700000000")));
        JudgePoller poller = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "poller-fc");
        assertThat(poller.pollOnce()).isFalse();
        var afterNoAccount = submissions.get(noAccount.id());
        assertThat(afterNoAccount.state()).isEqualTo("RECONCILE");
        assertThat(afterNoAccount.remoteErrorCode()).isEqualTo("account_unavailable");
        assertThat(afterNoAccount.remoteVerdict()).isNull();
        assertThat(afterNoAccount.remoteEvidence()).isNotEqualTo("WS_CONTRASTED");

        // F3b: un almacén sin revalidación tampoco autoriza la red.
        var recordedError = new java.util.concurrent.atomic.AtomicReference<String>();
        var resultCalls = new AtomicInteger();
        JudgePollStore genericStore = new JudgePollStore() {
            @Override
            public java.util.Optional<PollTask> reserveDispatch(String owner, Duration lease, UUID ticket, Instant now) {
                return java.util.Optional.of(new PollTask(
                        UUID.randomUUID(), generation(), 116, "651", "42",
                        2L, 1, null, null, owner, clock.instant().plusSeconds(30).atOffset(ZoneOffset.UTC)));
            }
            @Override
            public void finishDispatch(UUID ticket, Instant now, Duration interval) {}
            @Override
            public boolean recordPollResult(UUID id, long v, String o, PollResult r, boolean t, java.time.OffsetDateTime n) {
                resultCalls.incrementAndGet();
                return true;
            }
            @Override
            public boolean recordPollError(UUID id, long v, String o, String code, String msg, boolean ex, java.time.OffsetDateTime n) {
                recordedError.set(code);
                return ex;
            }
            @Override
            public int recoverExpiredLeases() { return 0; }
            @Override
            public PollScopeState scopeState(Instant now) { return PollScopeState.open(); }
            @Override
            public PollScopeState recordScopeStop(int httpStatus, Instant blockedUntil, String reason) {
                return new PollScopeState(true, httpStatus, blockedUntil, reason);
            }
            @Override
            public void clearScopeStop() {}
        };
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.json(200,
                SimulatedJudgeServer.submissionJson("651", "42", "116", "JAVA", "AC", 5, 100, 1, "1700000000")));
        JudgePoller genericPoller = new JudgePoller(genericStore, client, true, clock, Duration.ofSeconds(10), "poller-gen");
        assertThat(genericPoller.pollOnce()).isTrue();
        assertThat(resultCalls.get()).isZero();
        assertThat(recordedError.get()).isEqualTo("ownership_unverified");
        assertThat(server.requestCount()).isZero();
    }

    @Test
    void enforcesMaxEightGetsAndFiveMinuteWindow() {
        seedProblem(116);
        var intent = createPollingIntent(116, Language.JAVA, "42", "701");
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.json(200,
                SimulatedJudgeServer.submissionJson("701", "42", "116", "JAVA", "IQ", null, null, null, "1700000000")));
        JudgePoller poller = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "poller-test");

        for (int i = 0; i < 12; i++) {
            clock.advance(Duration.ofSeconds(15));
            jdbc.update("UPDATE judge_intent SET next_poll_at = statement_timestamp() WHERE id = ? AND state = 'POLLING'",
                    intent.id());
            poller.pollOnce();
        }
        assertThat(server.requestCount()).isEqualTo(8);
        assertThat(submissions.get(intent.id()).state()).isEqualTo("RECONCILE");
        assertThat(submissions.get(intent.id()).pollCount()).isEqualTo(8);

        // Five-minute window cutoff
        server.resetStats();
        var windowed = createPollingIntent(116, Language.JAVA, "42", "702");
        jdbc.update("UPDATE judge_intent SET poll_expires_at = ? WHERE id = ?",
                clock.instant().plusSeconds(5).atOffset(ZoneOffset.UTC), windowed.id());
        assertThat(poller.pollOnce()).isTrue();
        assertThat(server.requestCount()).isEqualTo(1);
        assertThat(submissions.get(windowed.id()).state()).isEqualTo("RECONCILE");
        assertThat(submissions.get(windowed.id()).nextPollAt()).isNull();
    }

    @Test
    void migrationCombinesOlderAttemptsAndPreservesScopeStop() {
        jdbc.execute("CREATE DATABASE quota_legacy");
        var source = new DriverManagerDataSource(postgres.getJdbcUrl().replace("/testdb", "/quota_legacy"),
                postgres.getUsername(), postgres.getPassword());
        var legacy = new JdbcTemplate(source);
        org.flywaydb.core.Flyway.configure().dataSource(source).target("22").load().migrate();
        legacy.update("INSERT INTO judge_poll_scope(judge, stopped, http_status) VALUES ('ACEPTA_EL_RETO', true, 403)");
        legacy.update("INSERT INTO problem(id, title) VALUES (716, 'Fixture')");
        legacy.update("INSERT INTO revision(problem_id, code, name, kind) VALUES (716, '', 'Fixture', 'MANUAL')");
        legacy.update("""
                INSERT INTO judge_intent(generation, problem_id, revision_id, language, code_sha256, code_bytes,
                    client_operation_id, channel, state, expires_at, observed_remote_id, poll_count,
                    poll_started_at, poll_expires_at)
                SELECT gen_random_uuid(), problem_id, id, 'JAVA', repeat('a',64), 0, gen_random_uuid(),
                    'D_PLUS', 'RECONCILE', now() + interval '10 minutes', '716', n,
                    now() - n * interval '1 minute', now() + (5-n) * interval '1 minute'
                FROM revision CROSS JOIN (VALUES (4), (5)) attempts(n)
                """);
        org.flywaydb.core.Flyway.configure().dataSource(source).load().migrate();
        assertThat(legacy.queryForObject("SELECT used FROM judge_submission_budget", Integer.class)).isEqualTo(8);
        assertThat(legacy.queryForObject("SELECT expires_at <= now() FROM judge_submission_budget", Boolean.class)).isTrue();
        assertThat(legacy.queryForObject("SELECT http_status FROM judge_poll_scope", Integer.class)).isEqualTo(403);
        assertThat(legacy.queryForObject("SELECT next_ws_at > now() FROM judge_request_gate", Boolean.class)).isTrue();
    }

    @Test
    void abandonedDispatchCannotBeReusedAfterLeaseRecovery() {
        seedProblem(116);
        createPollingIntent(116, Language.JAVA, "42", "716");
        createPollingIntent(116, Language.JAVA, "42", "717");
        UUID ticket = UUID.randomUUID();
        var task = submissions.reserveDispatch("interrupted", Duration.ofSeconds(30), ticket, clock.instant())
                .orElseThrow();
        jdbc.update("UPDATE judge_intent SET lease_until = now() - interval '1 minute' WHERE id = ?", task.intentId());
        clock.advance(Duration.ofMinutes(1));
        var restarted = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "node-b");
        restarted.recoverLeasesOnStartup();
        assertThat(restarted.pollOnce()).isFalse();
        assertThat(server.requestCount()).isZero();
        assertThat(jdbc.queryForObject("SELECT used FROM judge_submission_budget", Integer.class)).isOne();
        assertThat(jdbc.queryForObject("SELECT ticket FROM judge_request_gate", UUID.class)).isEqualTo(ticket);
    }

    @Test
    void catalogAndWsShareAnExclusiveSlotAndSpacingInBothDirections() {
        seedProblem(116);
        createPollingIntent(116, Language.JAVA, "42", "718");
        var poller = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "ws");
        var catalog = new JudgeRequestQuota(db);
        var ticket = UUID.randomUUID();
        assertThat(catalog.reserve(ticket, clock.instant(), true)).isTrue();
        assertThat(poller.pollOnce()).isFalse();
        catalog.finish(ticket, clock.instant(), Duration.ofSeconds(10), true);
        clock.advance(Duration.ofSeconds(9));
        assertThat(poller.pollOnce()).isFalse();
        assertThat(server.requestCount()).isZero();
        clock.advance(Duration.ofSeconds(1));
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.status(503, Map.of()));
        assertThat(poller.pollOnce()).isTrue();
        assertThat(server.requestCount()).isOne();
        clock.advance(Duration.ofSeconds(9));
        assertThat(catalog.reserve(ticket, clock.instant(), true)).isFalse();
        clock.advance(Duration.ofSeconds(1));
        assertThat(catalog.reserve(ticket, clock.instant(), true)).isTrue();
        catalog.finish(ticket, clock.instant(), Duration.ofSeconds(10), true);
    }

    @Test
    void concurrentWorkersCannotBothSpendTheLastRead() throws Exception {
        seedProblem(116);
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.json(200,
                SimulatedJudgeServer.submissionJson("719", "42", "116", "JAVA", "AC", 1, 100, 1, "1700000000")));
        var a = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "node-a");
        var b = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "node-b");
        for (int i = 0; i < 7; i++) {
            createPollingIntent(116, Language.JAVA, "42", "719");
            assertThat(a.pollOnce()).isTrue();
            clock.advance(Duration.ofSeconds(10));
        }
        createPollingIntent(116, Language.JAVA, "42", "719");
        createPollingIntent(116, Language.JAVA, "42", "719");
        var start = new java.util.concurrent.CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return a.pollOnce();
            });
            var second = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return b.pollOnce();
            });
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        }
        clock.advance(Duration.ofSeconds(10));
        assertThat(b.pollOnce()).isFalse();
        assertThat(server.requestCount()).isEqualTo(8);
        assertThat(server.maxConcurrent()).isOne();
        assertThat(jdbc.queryForObject("SELECT used FROM judge_submission_budget", Integer.class)).isEqualTo(8);
    }

    @Test
    void repeatedRemoteIdSharesEightReadsAcrossWorkersAndNewIntents() {
        seedProblem(116);
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.json(200,
                SimulatedJudgeServer.submissionJson("712", "42", "116", "JAVA", "AC", 1, 100, 1, "1700000000")));
        for (int i = 0; i < 10; i++) {
            var intent = createPollingIntent(116, Language.JAVA, "42", "712");
            var worker = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "node-" + i);
            assertThat(worker.pollOnce()).as("lectura %s", i + 1).isEqualTo(i < 8);
            assertThat(submissions.get(intent.id()).state()).isEqualTo(i < 8 ? "OBSERVED" : "RECONCILE");
            assertThat(submissions.get(intent.id()).pollCount()).isEqualTo(i < 8 ? 1 : 0);
            clock.advance(Duration.ofSeconds(10));
        }
        assertThat(server.requestCount()).isEqualTo(8);
    }

    @Test
    void repeatedRemoteIdCannotReopenFiveMinuteWindowAfterDeletion() {
        seedProblem(116);
        clock.advance(Duration.ofMinutes(-5));
        createPollingIntent(116, Language.JAVA, "42", "713");
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.json(200,
                SimulatedJudgeServer.submissionJson("713", "42", "116", "JAVA", "AC", 1, 100, 1, "1700000000")));
        var first = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "node-a");
        assertThat(first.pollOnce()).isTrue();
        var backup = new Backup(db, learning);
        var snapshot = backup.export();
        assertThat(snapshot.path("tables").has("judge_submission_budget")).isFalse();
        assertThat(snapshot.path("tables").has("judge_request_gate")).isFalse();
        backup.delete(generation(), "BORRAR");
        backup.restore(generation(), snapshot);
        clock.advance(Duration.ofMinutes(5));
        var repeated = createPollingIntent(116, Language.JAVA, "42", "713");
        var second = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "node-b");
        assertThat(second.pollOnce()).isFalse();
        assertThat(submissions.get(repeated.id()).state()).isEqualTo("RECONCILE");
        assertThat(server.requestCount()).isOne();
    }

    @Test
    void newWorkerCannotSpendAnotherSlotBeforeTenSeconds() throws Exception {
        seedProblem(116);
        var first = createPollingIntent(116, Language.JAVA, "42", "714");
        var next = createPollingIntent(116, Language.JAVA, "42", "715");
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.status(503, Map.of()));
        // El proceso que reserva y consume el primer turno termina antes de arrancar el segundo.
        var builder = new ProcessBuilder(System.getProperty("java.home") + "/bin/java", "-cp",
                System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                SinglePollProcess.class.getName(), postgres.getJdbcUrl(), server.baseUri().toString(),
                clock.instant().toString(), first.id().toString(), first.generation().toString()).inheritIO();
        builder.environment().put("TEST_PG_PASSWORD", postgres.getPassword());
        var process = builder.start();
        try {
            assertThat(process.waitFor(25, TimeUnit.SECONDS)).isTrue();
            assertThat(process.exitValue()).isZero();
        } finally {
            process.destroyForcibly();
        }
        assertThat(server.requestCount()).isOne();
        var restarted = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "node-b");
        restarted.recoverLeasesOnStartup();
        clock.advance(Duration.ofMillis(9999));
        assertThat(restarted.pollOnce()).isFalse();
        assertThat(submissions.get(next.id()).pollCount()).isZero();
        clock.advance(Duration.ofMillis(1));
        assertThat(restarted.pollOnce()).isTrue();
        assertThat(server.requestCount()).isEqualTo(2);
    }

    static final class SinglePollProcess {
        public static void main(String[] args) {
            var source = new DriverManagerDataSource(args[0], "test", System.getenv("TEST_PG_PASSWORD"));
            var mapper = new ObjectMapper();
            var database = new Db(new JdbcTemplate(source), mapper,
                    new TransactionTemplate(new DataSourceTransactionManager(source)));
            var localPractice = new Practice(database);
            var localLearning = new Learning(database, new Catalog(database, localPractice), localPractice);
            var proof = new JudgeOwnership.Proof(UUID.fromString(args[3]), UUID.fromString(args[4]),
                    "ACEPTA_EL_RETO", 1, "42", "714", 116, Language.JAVA);
            var store = new JudgeSubmissions(database, localPractice, localLearning, List.of(), true,
                    id -> proof.intentId().equals(id) ? proof : null);
            var local = new JudgeWsClient(java.net.URI.create(args[1]), mapper, true);
            var worker = new JudgePoller(store, local, true, Clock.fixed(Instant.parse(args[2]), ZoneOffset.UTC),
                    Duration.ofSeconds(10), "first-jvm");
            if (!worker.pollOnce()) throw new AssertionError("El primer proceso no consultó el simulador.");
        }
    }

    @Test
    void enforcesGlobalTenSecondSpacingAndSingleInFlight() throws Exception {
        seedProblem(116);
        createPollingIntent(116, Language.JAVA, "42", "801");
        createPollingIntent(116, Language.JAVA, "42", "802");
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.json(200,
                SimulatedJudgeServer.submissionJson(
                        req.path().endsWith("801") ? "801" : "802",
                        "42", "116", "JAVA", "AC", 1, 100, 1, "1700000000")));

        JudgePoller poller = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "poller-spacing");
        assertThat(poller.pollOnce()).isTrue();
        assertThat(server.requestCount()).isEqualTo(1);

        // At +9s: still blocked by global spacing
        clock.advance(Duration.ofSeconds(9));
        assertThat(poller.pollOnce()).isFalse();
        assertThat(server.requestCount()).isEqualTo(1);

        // At +10s: allowed
        clock.advance(Duration.ofSeconds(1));
        assertThat(poller.pollOnce()).isTrue();
        assertThat(server.requestCount()).isEqualTo(2);

        // Single in-flight check
        server.resetStats();
        createPollingIntent(116, Language.JAVA, "42", "803");
        createPollingIntent(116, Language.JAVA, "42", "804");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        server.onRequest(req -> {
            entered.countDown();
            try { release.await(3, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
            return SimulatedJudgeServer.MockResponse.json(200,
                    SimulatedJudgeServer.submissionJson("803", "42", "116", "JAVA", "AC", 1, 100, 1, "1700000000"));
        });
        clock.advance(Duration.ofSeconds(10));
        try (var pool = Executors.newFixedThreadPool(2)) {
            Future<Boolean> first = pool.submit(poller::pollOnce);
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            clock.advance(Duration.ofSeconds(20));
            assertThat(poller.pollOnce()).isFalse();
            var rival = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "rival");
            assertThat(rival.pollOnce()).isFalse();
            assertThat(new JudgeRequestQuota(db).reserve(UUID.randomUUID(), clock.instant(), true)).isFalse();
            assertThat(server.maxConcurrent()).isEqualTo(1);
            assertThat(server.requestCount()).isEqualTo(1);
            release.countDown();
            assertThat(first.get(3, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void recoversExpiredLeasesOnStartup() {
        seedProblem(116);
        var intent = createPollingIntent(116, Language.JAVA, "42", "901");
        jdbc.update("""
                UPDATE judge_intent
                SET lease_owner = 'crashed-node', lease_until = statement_timestamp() - interval '10 seconds',
                    next_poll_at = statement_timestamp() + interval '1 minute'
                WHERE id = ?
                """, intent.id());

        JudgePoller poller = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "poller-new");
        poller.recoverLeasesOnStartup();

        var recovered = submissions.get(intent.id());
        assertThat(recovered.state()).isEqualTo("POLLING");
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.json(200,
                SimulatedJudgeServer.submissionJson("901", "42", "116", "JAVA", "AC", 2, 128, 1, "1700000000")));
        assertThat(poller.pollOnce()).isTrue();
        assertThat(submissions.get(intent.id()).state()).isEqualTo("OBSERVED");
    }

    @Test
    void contributeExposesReadOnlyPollScopeFor403AndExpiring429() {
        JudgePoller poller = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "poller-scope");
        var openCap = poller.contribute();
        assertThat(openCap.lookup()).isTrue();
        assertThat(openCap.pollScope()).isNotNull();
        assertThat(openCap.pollScope().stopped()).isFalse();

        // 429 acotado: stopped=true con blockedUntil; al expirar vuelve a open.
        Instant until = clock.instant().plusSeconds(60);
        submissions.recordScopeStop(429, until, "Rate limited");
        var limitedCap = poller.contribute();
        assertThat(limitedCap.lookup()).isFalse();
        assertThat(limitedCap.pollScope().stopped()).isTrue();
        assertThat(limitedCap.pollScope().httpStatus()).isEqualTo(429);
        assertThat(limitedCap.pollScope().blockedUntil()).isEqualTo(until);

        clock.advance(Duration.ofSeconds(61));
        var reopenedCap = poller.contribute();
        assertThat(reopenedCap.lookup()).isTrue();
        assertThat(reopenedCap.pollScope().stopped()).isFalse();
        // P3-1: contribute() usa lectura pura y NO muta la fila de judge_poll_scope.
        assertThat(jdbc.queryForObject("SELECT stopped FROM judge_poll_scope WHERE judge='ACEPTA_EL_RETO'", Boolean.class))
                .isTrue();

        // 403 permanente: stopped=true, httpStatus=403, blockedUntil=null.
        submissions.recordScopeStop(403, null, "Forbidden");
        var forbiddenCap = poller.contribute();
        assertThat(forbiddenCap.lookup()).isFalse();
        assertThat(forbiddenCap.pollScope().stopped()).isTrue();
        assertThat(forbiddenCap.pollScope().httpStatus()).isEqualTo(403);
        assertThat(forbiddenCap.pollScope().blockedUntil()).isNull();
    }

    @Test
    void skipsPollingWhenPollExpiresAtAlreadyPassed() {
        seedProblem(116);
        var expired = createPollingIntent(116, Language.JAVA, "42", "905");
        jdbc.update("""
                UPDATE judge_intent
                SET poll_expires_at = statement_timestamp() - interval '1 second',
                    next_poll_at = statement_timestamp() - interval '2 seconds'
                WHERE id = ?
                """, expired.id());

        JudgePoller poller = new JudgePoller(submissions, client, true, clock, Duration.ofSeconds(10), "poller-exp");
        assertThat(poller.pollOnce()).isFalse();
        assertThat(submissions.get(expired.id()).state()).isEqualTo("RECONCILE");
        assertThat(server.requestCount()).isEqualTo(0);
    }
}
