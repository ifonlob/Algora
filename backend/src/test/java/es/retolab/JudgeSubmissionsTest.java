package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

// T06-T09, T14: dominio J-03 en PostgreSQL 17 real (V20/V21), contrato de bytes,
// máquina de estados, CAS, confirm atómico, carrera UNIQUE(judge, remote_id),
// reviewRating y puertos desacoplados JudgePollStore / JudgeBridgeIntentPort.
@Testcontainers
class JudgeSubmissionsTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static JdbcTemplate jdbc;
    private static ObjectMapper json;
    private static TransactionTemplate tx;
    private static Db db;
    private static Catalog catalog;
    private static Practice practice;
    private static Learning learning;
    private static JudgeSubmissions judge;
    private static final AtomicInteger hookCalls = new AtomicInteger();
    private static final AtomicReference<UUID> lastHookGeneration = new AtomicReference<>();

    private static final String FP_116 = "a".repeat(64);
    private static final String FP_117 = "b".repeat(64);

    @BeforeAll
    static void setupDatabase() {
        postgres.start();
        DriverManagerDataSource ds = new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        jdbc = new JdbcTemplate(ds);
        json = new ObjectMapper();
        tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        org.flywaydb.core.Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration").load().migrate();
        db = new Db(jdbc, json, tx);
        practice = new Practice(db);
        catalog = new Catalog(db, practice);
        learning = new Learning(db, catalog, practice);
        WorkspaceResetHook hook = prev -> {
            hookCalls.incrementAndGet();
            lastHookGeneration.set(prev);
        };
        judge = new JudgeSubmissions(db, practice, learning, List.of(hook));
    }

    @AfterAll
    static void teardown() {
        if (postgres != null) postgres.stop();
    }

    @BeforeEach
    void cleanup() {
        hookCalls.set(0);
        lastHookGeneration.set(null);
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
    }

    private UUID generation() {
        return jdbc.queryForObject("SELECT generation FROM workspace", UUID.class);
    }

    private void fixture(int problemId, String fingerprint) {
        jdbc.update("""
                INSERT INTO problem(id,title,personal_only,reviewed_source,pedagogy)
                VALUES (?, 'Reto sintético ' || ?, false, ?, '{"level":1,"concepts":["Bucles"]}'::jsonb)
                """, problemId, problemId, fingerprint);
        jdbc.update("""
                INSERT INTO problem_source(problem_id,fingerprint,current,metadata)
                VALUES (?,?,true,'{}'::jsonb)
                """, problemId, fingerprint);
    }

    private void personalFixture(int problemId) {
        jdbc.update("INSERT INTO problem(id,title,personal_only) VALUES (?, 'Personal', true)", problemId);
    }

    @Test
    void profileLifecycleAndEpochBumpCancelsNonTerminalIntents() {
        assertThat(judge.profile()).isNull();
        UUID g1 = generation();

        var created = judge.updateProfile(g1, "12345");
        assertThat(created.accountId()).isEqualTo("12345");
        assertThat(created.epoch()).isEqualTo(1L);
        assertThat(created.lookupEnabled()).isFalse();
        assertThat(hookCalls.get()).isEqualTo(1);
        assertThat(lastHookGeneration.get()).isEqualTo(g1);

        fixture(116, FP_116);
        var prepared = judge.prepare(116, g1, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "int main(){return 0;}", Language.C, null, "D_PLUS"));
        assertThat(prepared.created()).isTrue();
        assertThat(prepared.intent().expectedAccount()).isEqualTo("12345");

        var updated = judge.updateProfile(g1, "67890");
        assertThat(updated.epoch()).isEqualTo(2L);
        assertThat(updated.lookupEnabled()).isFalse();
        assertThat(hookCalls.get()).isEqualTo(2);
        assertThat(judge.get(prepared.intent().id()).state()).isEqualTo("CANCELED");

        assertThatThrownBy(() -> judge.updateProfile(g1, "0123"))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(400);
        assertThatThrownBy(() -> judge.updateProfile(g1, "abc"))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(400);

        judge.deleteProfile(g1);
        assertThat(judge.profile()).isNull();
        assertThat(hookCalls.get()).isEqualTo(3);
    }

    @Test
    void prepareByteContractIdempotencyAndOfficialProblemGuard() {
        fixture(116, FP_116);
        personalFixture(999);
        UUID g = generation();

        // Reto personal rechazado
        assertThatThrownBy(() -> judge.prepare(999, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "int main(){}", Language.C, null, "D_PLUS")))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(400);

        // BOM + CRLF + multibyte UTF-8 preservados exactamente
        String rawCode = "\uFEFF// ñ á € 🚀\r\npublic class Main { public static void main(String[] a) {} }\r\n";
        byte[] rawBytes = rawCode.getBytes(StandardCharsets.UTF_8);
        String expectedSha = Db.hash(rawBytes);

        UUID opId = UUID.randomUUID();
        var req = new JudgeSubmissions.PrepareRequest(opId, null, rawCode, Language.JAVA, null, "D_PLUS");
        var first = judge.prepare(116, g, req);
        assertThat(first.created()).isTrue();
        assertThat(first.intent().codeBytes()).isEqualTo(rawBytes.length);
        assertThat(first.intent().codeSha256()).isEqualTo(expectedSha);
        assertThat(first.intent().state()).isEqualTo("PREPARED");
        assertThat(first.intent().sendUrl()).isEqualTo("https://aceptaelreto.com/problem/send.php?id=116");
        assertThat(first.intent().expiresAt()).isAfter(first.intent().preparedAt());
        assertThat(Duration.between(first.intent().preparedAt(), first.intent().expiresAt()))
                .isEqualTo(Duration.ofMinutes(10));

        // La revisión guardada preserva CRLF/BOM/Unicode
        assertThat(practice.revision(116, first.intent().revisionId()).code()).isEqualTo(rawCode);

        // Replay idéntico devuelve created=false con el mismo intent
        var replay = judge.prepare(116, g, req);
        assertThat(replay.created()).isFalse();
        assertThat(replay.intent().id()).isEqualTo(first.intent().id());
        assertThat(replay.intent().revisionId()).isEqualTo(first.intent().revisionId());

        // Misma clientOperationId con código distinto -> 409
        var divergent = new JudgeSubmissions.PrepareRequest(opId, null, rawCode + " ", Language.JAVA, null, "D_PLUS");
        assertThatThrownBy(() -> judge.prepare(116, g, divergent))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(409);

        // Lecturas puras no mutan ni siquiera si está vencido
        jdbc.update("UPDATE judge_intent SET prepared_at=now()-interval '20 minutes', expires_at=now()-interval '10 minutes' WHERE id=?",
                first.intent().id());
        var fetched = judge.get(first.intent().id());
        assertThat(fetched.state()).isEqualTo("PREPARED");
        assertThat(judge.listByProblem(116, 0)).hasSize(1);
    }

    @Test
    void compositeForeignKeysAndChecksEnforcedInPostgres() {
        fixture(116, FP_116);
        fixture(117, FP_117);
        UUID g = generation();

        var rev116 = practice.addRevision(116, Language.JAVA, "class A{}", "A", "MANUAL", null);
        var rev117 = practice.addRevision(117, Language.CPP, "int main(){}", "B", "MANUAL", null);
        var ses117 = learning.startSession(g, new Learning.StartSession(117, "s", 25, false));

        // FK cruzada (problem_id, revision_id, language) en judge_intent
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO judge_intent(generation,problem_id,revision_id,language,code_sha256,code_bytes,
                    client_operation_id,channel,state,expires_at)
                VALUES (?,?,?,?,?,?,?,?, 'PREPARED', statement_timestamp()+interval '10 minutes')
                """, g, 116, rev116.id(), "CPP", "0".repeat(64), 8, UUID.randomUUID(), "D_PLUS"))
                .isInstanceOf(DataIntegrityViolationException.class);

        // FK cruzada session de otro reto
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO judge_intent(generation,problem_id,revision_id,language,code_sha256,code_bytes,
                    session_id,client_operation_id,channel,state,expires_at)
                VALUES (?,?,?,?,?,?,?,?,?, 'PREPARED', statement_timestamp()+interval '10 minutes')
                """, g, 116, rev116.id(), "JAVA", "0".repeat(64), 8, ses117.id(), UUID.randomUUID(), "D_PLUS"))
                .isInstanceOf(DataIntegrityViolationException.class);

        // CHECK DECLARED exige official_result_id y confirm_operation_id
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO judge_intent(generation,problem_id,revision_id,language,code_sha256,code_bytes,
                    client_operation_id,channel,state,expires_at)
                VALUES (?,?,?,?,?,?,?,?, 'DECLARED', statement_timestamp()+interval '10 minutes')
                """, g, 116, rev116.id(), "JAVA", "0".repeat(64), 8, UUID.randomUUID(), "D_PLUS"))
                .isInstanceOf(DataIntegrityViolationException.class);

        // FK cruzada en judge_link
        var off116 = practice.declare(116, g, new Practice.Declare(rev116.id(), Practice.Verdict.AC, LocalDate.now(), "ref"));
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO judge_link(official_result_id,remote_id,problem_id,revision_id,language,channel,
                    remote_evidence,binding,observed_at)
                VALUES (?,?,?,?,?,'D_PLUS','OBSERVED_ID','DECLARADO',now())
                """, off116.id(), "1001", 117, rev117.id(), "CPP"))
                .isInstanceOf(DataIntegrityViolationException.class);

        // CHECK binding solo DECLARADO
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO judge_link(official_result_id,remote_id,problem_id,revision_id,language,channel,
                    remote_evidence,binding,observed_at)
                VALUES (?,?,?,?,?,'D_PLUS','OBSERVED_ID','PROBADO',now())
                """, off116.id(), "1002", 116, rev116.id(), "JAVA"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void confirmAtomicityCloseGuardAndRetryIdempotency() {
        fixture(116, FP_116);
        UUID g = generation();
        var session = learning.startSession(g, new Learning.StartSession(116, "practica", 25, false));
        var prepared = judge.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "public class Main{}", Language.JAVA, session.id(), "D_PLUS")).intent();

        // Pasar a OBSERVED vía bridge port
        judge.updateProfile(g, "42");
        var preparedBridge = judge.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "public class Main{}", Language.JAVA, session.id(), "BRIDGE")).intent();
        var claimed = judge.claimOne(g, 1L, preparedBridge.id(), 1L);
        assertThat(claimed).isPresent();
        var observed = judge.recordObserved(g, 1L, preparedBridge.id(), "evt-1", claimed.get().version(),
                "90001", "CHANGED", "DONE");
        assertThat(observed.applied()).isTrue();
        assertThat(observed.state()).isEqualTo("OBSERVED");

        // AC con sesión abierta y close=false -> 409 sin escribir official_result ni consumir confirm_operation_id
        UUID confirmOp = UUID.randomUUID();
        var rejectReq = new JudgeSubmissions.ConfirmRequest(observed.version(), confirmOp, true, "90001",
                Practice.Verdict.AC, LocalDate.now(), "Envío 90001", session.id(), false,
                "Reflexión suficientemente larga para probar el cierre.", true, true, null);
        assertThatThrownBy(() -> judge.confirm(preparedBridge.id(), g, rejectReq))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(409);
        assertThat(judge.get(preparedBridge.id()).state()).isEqualTo("OBSERVED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result", Integer.class)).isZero();
        assertThat(judge.get(preparedBridge.id()).confirmOperationId()).isNull();

        // Confirmación válida con close=true cierra la sesión y enlaza judge_link
        var okReq = new JudgeSubmissions.ConfirmRequest(observed.version(), confirmOp, true, "90001",
                Practice.Verdict.AC, LocalDate.now(), "Envío 90001", session.id(), true,
                "Reflexión suficientemente larga para probar el cierre.", true, true, null);
        var result = judge.confirm(preparedBridge.id(), g, okReq);
        assertThat(result.official().verdict()).isEqualTo(Practice.Verdict.AC);
        assertThat(result.judgeLink()).isNotNull();
        assertThat(result.judgeLink().binding()).isEqualTo("DECLARADO");
        assertThat(result.judgeLink().remoteId()).isEqualTo("90001");
        assertThat(result.closedSessionId()).isEqualTo(session.id());
        assertThat(result.closeReason()).isEqualTo("CLOSED");
        assertThat(judge.officialLinks(116)).hasSize(1);
        assertThat(practice.official(116, 0).getFirst().provenance()).isEqualTo("DECLARADO");

        // Reintento tras commit con la misma version anterior (confirm_base_version) -> 200 idempotente
        var retry = judge.confirm(preparedBridge.id(), g, okReq);
        assertThat(retry.official().id()).isEqualTo(result.official().id());
        assertThat(retry.closedSessionId()).isEqualTo(session.id());

        // Reintento con distinto payload -> 409
        var divergent = new JudgeSubmissions.ConfirmRequest(observed.version(), confirmOp, true, "90001",
                Practice.Verdict.WA, LocalDate.now(), "Envío 90001", session.id(), true,
                "Reflexión suficientemente larga para probar el cierre.", true, true, null);
        assertThatThrownBy(() -> judge.confirm(preparedBridge.id(), g, divergent))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(409);

        // El otro intento no puede ser cancelado si está declarado; sí si sigue PREPARED
        assertThatThrownBy(() -> judge.cancel(preparedBridge.id(), g))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(409);
        assertThat(judge.get(prepared.id()).state()).isEqualTo("CANCELED"); // cancelado por updateProfile
    }

    @Test
    void concurrentConfirmWithSameRemoteIdProducesSingleLinkAndConflict() throws Exception {
        fixture(116, FP_116);
        UUID g = generation();
        var i1 = judge.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "int main(){return 1;}", Language.C, null, "D_PLUS")).intent();
        var i2 = judge.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "int main(){return 2;}", Language.C, null, "D_PLUS")).intent();

        var ready = new CountDownLatch(2);
        var go = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var f1 = pool.submit(() -> {
                ready.countDown();
                go.await(5, TimeUnit.SECONDS);
                return judge.confirm(i1.id(), g, new JudgeSubmissions.ConfirmRequest(
                        i1.version(), UUID.randomUUID(), true, "77777",
                        Practice.Verdict.AC, LocalDate.now(), "Race 1", null, false, null, false, false, null));
            });
            var f2 = pool.submit(() -> {
                ready.countDown();
                go.await(5, TimeUnit.SECONDS);
                return judge.confirm(i2.id(), g, new JudgeSubmissions.ConfirmRequest(
                        i2.version(), UUID.randomUUID(), true, "77777",
                        Practice.Verdict.AC, LocalDate.now(), "Race 2", null, false, null, false, false, null));
            });
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();

            int successes = 0;
            int conflicts = 0;
            for (var f : List.of(f1, f2)) {
                try {
                    f.get(10, TimeUnit.SECONDS);
                    successes++;
                } catch (Exception e) {
                    assertThat(e.getCause()).isInstanceOf(Api.class);
                    assertThat(((Api) e.getCause()).status).isEqualTo(409);
                    conflicts++;
                }
            }
            assertThat(successes).isEqualTo(1);
            assertThat(conflicts).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM judge_link WHERE remote_id='77777'", Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result", Integer.class)).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void reviewRatingSupportAndFingerprintCompatibility() {
        fixture(116, FP_116);
        UUID g = generation();

        // Compatibilidad con close_fingerprint_v1 sin reviewRating (igual que v1.1.1)
        var rev = practice.addRevision(116, Language.JAVA, "class Main{}", "M", "MANUAL", null);
        UUID opNoRating = UUID.randomUUID();
        String v1Canonical = "algora-official-close-v1\0" + 116 + "\0" + opNoRating
                + "\0" + 0 + ":" + "\0" + "0" + "\0" + "0";
        String expectedV1Hash = Db.hash(v1Canonical);
        var noRating = new Practice.Declare(rev.id(), Practice.Verdict.AC, LocalDate.now(), "Sin rating",
                opNoRating, null, null, "", false, false);
        practice.declare(116, g, noRating);
        String storedHash = jdbc.queryForObject(
                "SELECT close_fingerprint_v1 FROM official_result WHERE client_operation_id=?",
                String.class, opNoRating);
        assertThat(storedHash).isEqualTo(expectedV1Hash);

        // Retry cambiando reviewRating de null a GOOD -> 409
        var withRatingDiff = new Practice.Declare(rev.id(), Practice.Verdict.AC, LocalDate.now(), "Sin rating",
                opNoRating, null, null, "", false, false, "GOOD");
        assertThatThrownBy(() -> practice.declare(116, g, withRatingDiff))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(409);

        // reviewRating en sesión NO de repaso -> 400
        var normal = learning.startSession(g, new Learning.StartSession(116, "normal", 25, false));
        assertThatThrownBy(() -> learning.declareOfficialWithCloseStatus(116, g,
                new Practice.Declare(rev.id(), Practice.Verdict.AC, LocalDate.now(), "No repaso",
                        UUID.randomUUID(), normal.id(), null, "Reflexión suficiente para cerrar.", true, false, "EASY")))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(400);

        // reviewRating en sesión pausada -> 409 (primero cerrar la normal)
        learning.endSession(normal.id(), g, new Learning.EndSession("Reflexión de cierre normal.", true, false, "class Main{}", Language.JAVA));
        var review = learning.startSession(g, new Learning.StartSession(116, "repaso", 25, true));
        learning.pauseSession(review.id(), g);
        assertThatThrownBy(() -> learning.declareOfficialWithCloseStatus(116, g,
                new Practice.Declare(rev.id(), Practice.Verdict.AC, LocalDate.now(), "Pausado",
                        UUID.randomUUID(), review.id(), null, "Reflexión de cierre repaso.", true, false, "HARD")))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(409);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result WHERE reference='Pausado'", Integer.class)).isZero();

        // Reanudar y confirmar con reviewRating=GOOD -> guarda rating y captura observación una sola vez
        learning.resumeSession(review.id(), g);
        UUID reviewOp = UUID.randomUUID();
        var reviewRes = learning.declareOfficialWithCloseStatus(116, g,
                new Practice.Declare(rev.id(), Practice.Verdict.AC, LocalDate.now(), "Repaso OK",
                        reviewOp, review.id(), null, "Reflexión suficientemente larga para repaso.", true, true, "GOOD"));
        assertThat(reviewRes.fresh()).isTrue();
        assertThat(reviewRes.closedSessionId()).isEqualTo(review.id());
        assertThat(reviewRes.closeReason()).isEqualTo("CLOSED");
        assertThat(jdbc.queryForObject("SELECT review_rating FROM practice_session WHERE id=?",
                String.class, review.id())).isEqualTo("GOOD");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM learning_observation WHERE session_id=?",
                Integer.class, review.id())).isEqualTo(1);

        // Replay del mismo cierre con reviewRating=GOOD -> REPLAY idempotente
        var replay = learning.declareOfficialWithCloseStatus(116, g,
                new Practice.Declare(rev.id(), Practice.Verdict.AC, LocalDate.now(), "Repaso OK",
                        reviewOp, review.id(), null, "Reflexión suficientemente larga para repaso.", true, true, "GOOD"));
        assertThat(replay.fresh()).isFalse();
        assertThat(replay.closeReason()).isEqualTo("REPLAY");

        // reviewRating en sesión ya cerrada (nueva operación) -> 409 sin escribir official_result ni alterar rating
        assertThatThrownBy(() -> learning.declareOfficialWithCloseStatus(116, g,
                new Practice.Declare(rev.id(), Practice.Verdict.AC, LocalDate.now(), "Cerrada",
                        UUID.randomUUID(), review.id(), null, "Reflexión.", true, false, "EASY")))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(409);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result WHERE reference='Cerrada'", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT review_rating FROM practice_session WHERE id=?",
                String.class, review.id())).isEqualTo("GOOD");

        // reviewRating con verdict != AC -> 400
        assertThatThrownBy(() -> learning.declareOfficialWithCloseStatus(116, g,
                new Practice.Declare(rev.id(), Practice.Verdict.WA, LocalDate.now(), "No AC",
                        UUID.randomUUID(), review.id(), null, "Reflexión.", true, false, "HARD")))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(400);

        // reviewRating sin sessionId -> 400
        assertThatThrownBy(() -> learning.declareOfficialWithCloseStatus(116, g,
                new Practice.Declare(rev.id(), Practice.Verdict.AC, LocalDate.now(), "Sin sesion",
                        UUID.randomUUID(), null, null, "Reflexión.", true, false, "GOOD")))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(400);

        // reviewRating inválido -> 400
        assertThatThrownBy(() -> learning.declareOfficialWithCloseStatus(116, g,
                new Practice.Declare(rev.id(), Practice.Verdict.AC, LocalDate.now(), "Invalido",
                        UUID.randomUUID(), review.id(), null, "Reflexión.", true, false, "BAD")))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(400);
    }

    @Test
    void bridgePortDedupAndPollStoreLeaseRecovery() {
        fixture(116, FP_116);
        UUID g = generation();
        judge.updateProfile(g, "55");
        var intent = judge.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "int main(){}", Language.C, null, "BRIDGE")).intent();

        assertThat(judge.findPending(g, 1L)).hasSize(1);
        assertThat(judge.findPending(g, 99L)).isEmpty();

        var claim = judge.claimOne(g, 1L, intent.id(), 1L);
        assertThat(claim).isPresent();
        // Segundo claim con versión vieja falla
        assertThat(judge.claimOne(g, 1L, intent.id(), 1L)).isEmpty();

        // Evento repetido es deduplicado aunque haya subido la versión
        var e1 = judge.recordObserved(g, 1L, intent.id(), "event-abc", claim.get().version(), "88001", "CHANGED", "QUEUED");
        assertThat(e1.applied()).isTrue();
        var e1Dup = judge.recordObserved(g, 1L, intent.id(), "event-abc", claim.get().version(), "88001", "CHANGED", "QUEUED");
        assertThat(e1Dup.applied()).isFalse();
        assertThat(e1Dup.duplicateEvent()).isTrue();

        // reconcile en PREPARED/RECONCILE/CANDIDATE nunca resetea poll_count ni poll_expires_at
        var i2 = judge.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "int main(){return 0;}", Language.C, null, "D_PLUS")).intent();
        OffsetDateTime fixedExpiry = OffsetDateTime.now().plusMinutes(5).withNano(0);
        jdbc.update("UPDATE judge_intent SET state='RECONCILE', poll_count=3, poll_expires_at=? WHERE id=?",
                fixedExpiry, i2.id());
        var reconciled = judge.reconcile(i2.id(), g, new JudgeSubmissions.ReconcileRequest(1L, "88002"));
        assertThat(reconciled.state()).isEqualTo("CANDIDATE");
        assertThat(reconciled.pollCount()).isEqualTo(3);
        assertThat(reconciled.pollExpiresAt().toInstant()).isEqualTo(fixedExpiry.toInstant());

        // Simular POLLING listo para JudgePollStore
        jdbc.update("""
                UPDATE judge_intent SET state='POLLING', observed_remote_id='88002',
                    next_poll_at=statement_timestamp()-interval '1 second',
                    poll_started_at=statement_timestamp(),
                    poll_expires_at=statement_timestamp()+interval '2 minutes',
                    lease_owner=NULL, lease_until=NULL
                WHERE id=?
                """, i2.id());
        var task = judge.claimNextDue("worker-1", Duration.ofSeconds(30));
        assertThat(task).isPresent();
        assertThat(task.get().intentId()).isEqualTo(i2.id());
        assertThat(task.get().pollCount()).isEqualTo(4);
        assertThat(judge.claimNextDue("worker-2", Duration.ofSeconds(30))).isEmpty();

        // Expirar lease y recuperar
        jdbc.update("UPDATE judge_intent SET lease_until=statement_timestamp()-interval '1 second' WHERE id=?", i2.id());
        assertThat(judge.recoverExpiredLeases()).isEqualTo(1);
        var task2 = judge.claimNextDue("worker-2", Duration.ofSeconds(30));
        assertThat(task2).isPresent();
        assertThat(task2.get().pollCount()).isEqualTo(5);

        // Registrar resultado WS terminal
        boolean recorded = judge.recordPollResult(task2.get().intentId(), task2.get().version(), "worker-2",
                new JudgePollStore.PollResult("AC", "AC", 12, 2048, 15, OffsetDateTime.now(), "DONE", "WS_CONTRASTED"),
                true, null);
        assertThat(recorded).isTrue();
        var done = judge.get(i2.id());
        assertThat(done.state()).isEqualTo("OBSERVED");
        assertThat(done.remoteEvidence()).isEqualTo("WS_CONTRASTED");
        assertThat(done.remoteVerdictRaw()).isEqualTo("AC");
        assertThat(done.remoteRanking()).isEqualTo(15);
    }

    @Test
    void confirmWsContrastedPreservesOrDegradesEvidence() {
        fixture(116, FP_116);
        UUID g = generation();
        OffsetDateTime submittedAt = OffsetDateTime.now().minusMinutes(1).withNano(0);

        // 1. Coincidencia exacta conserva WS_CONTRASTED + métricas + ranking
        var exact = judge.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "int main(){return 1;}", Language.C, null, "D_PLUS")).intent();
        jdbc.update("""
                UPDATE judge_intent SET state='OBSERVED', observed_remote_id='99990',
                    remote_evidence='WS_CONTRASTED', remote_verdict_raw='AC', remote_verdict='AC',
                    remote_execution_ms=12, remote_memory_kib=2048, remote_ranking=15,
                    remote_submitted_at=?
                WHERE id=?
                """, submittedAt, exact.id());
        var exactRes = judge.confirm(exact.id(), g, new JudgeSubmissions.ConfirmRequest(
                exact.version(), UUID.randomUUID(), true, "99990",
                Practice.Verdict.AC, LocalDate.now(), "Exacto", null, false, null, false, false, null));
        assertThat(exactRes.judgeLink().remoteEvidence()).isEqualTo("WS_CONTRASTED");
        assertThat(exactRes.judgeLink().verdictRaw()).isEqualTo("AC");
        assertThat(exactRes.judgeLink().executionMs()).isEqualTo(12);
        assertThat(exactRes.judgeLink().memoryKib()).isEqualTo(2048);
        assertThat(exactRes.judgeLink().ranking()).isEqualTo(15);

        // 2. Divergencia de veredicto degrada a OBSERVED_ID y anula métricas/ranking
        var diffVerdict = judge.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "int main(){return 2;}", Language.C, null, "D_PLUS")).intent();
        jdbc.update("""
                UPDATE judge_intent SET state='OBSERVED', observed_remote_id='99991',
                    remote_evidence='WS_CONTRASTED', remote_verdict_raw='AC', remote_verdict='AC',
                    remote_execution_ms=10, remote_memory_kib=1024, remote_ranking=3
                WHERE id=?
                """, diffVerdict.id());
        var diffVerdictRes = judge.confirm(diffVerdict.id(), g, new JudgeSubmissions.ConfirmRequest(
                diffVerdict.version(), UUID.randomUUID(), true, "99991",
                Practice.Verdict.WA, LocalDate.now(), "Diverge veredicto", null, false, null, false, false, null));
        assertThat(diffVerdictRes.judgeLink().remoteEvidence()).isEqualTo("OBSERVED_ID");
        assertThat(diffVerdictRes.judgeLink().verdictRaw()).isNull();
        assertThat(diffVerdictRes.judgeLink().verdict()).isEqualTo("WA");
        assertThat(diffVerdictRes.judgeLink().executionMs()).isNull();
        assertThat(diffVerdictRes.judgeLink().memoryKib()).isNull();
        assertThat(diffVerdictRes.judgeLink().ranking()).isNull();

        // 3. Divergencia de remoteId degrada a OBSERVED_ID y anula métricas/ranking
        var diffRemote = judge.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "int main(){return 3;}", Language.C, null, "D_PLUS")).intent();
        jdbc.update("""
                UPDATE judge_intent SET state='OBSERVED', observed_remote_id='99992',
                    remote_evidence='WS_CONTRASTED', remote_verdict_raw='AC', remote_verdict='AC',
                    remote_execution_ms=10, remote_memory_kib=1024, remote_ranking=3
                WHERE id=?
                """, diffRemote.id());
        var diffRemoteRes = judge.confirm(diffRemote.id(), g, new JudgeSubmissions.ConfirmRequest(
                diffRemote.version(), UUID.randomUUID(), true, "99993",
                Practice.Verdict.AC, LocalDate.now(), "Diverge remote", null, false, null, false, false, null));
        assertThat(diffRemoteRes.judgeLink().remoteEvidence()).isEqualTo("OBSERVED_ID");
        assertThat(diffRemoteRes.judgeLink().verdictRaw()).isNull();
        assertThat(diffRemoteRes.judgeLink().executionMs()).isNull();
        assertThat(diffRemoteRes.judgeLink().memoryKib()).isNull();
        assertThat(diffRemoteRes.judgeLink().ranking()).isNull();
    }

    @Test
    void reconcileChangingRemoteIdClearsStaleVerdictAndRecordObservedProtectsPolling() {
        fixture(116, FP_116);
        UUID g = generation();
        judge.updateProfile(g, "77");
        var intent = judge.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "int main(){}", Language.C, null, "BRIDGE")).intent();
        jdbc.update("""
                UPDATE judge_intent SET state='RECONCILE', observed_remote_id='88100',
                    remote_evidence='WS_CONTRASTED', remote_verdict_raw='AC', remote_verdict='AC',
                    remote_execution_ms=22, remote_memory_kib=4096, remote_ranking=7,
                    remote_submitted_at=statement_timestamp()
                WHERE id=?
                """, intent.id());

        // Mismo remoteId conserva evidencia contrastada
        var same = judge.reconcile(intent.id(), g, new JudgeSubmissions.ReconcileRequest(intent.version(), "88100"));
        assertThat(same.remoteEvidence()).isEqualTo("WS_CONTRASTED");
        assertThat(same.remoteVerdictRaw()).isEqualTo("AC");
        assertThat(same.remoteExecutionMs()).isEqualTo(22);

        // Cambiar remoteId limpia veredicto y métricas previas
        var changed = judge.reconcile(intent.id(), g, new JudgeSubmissions.ReconcileRequest(same.version(), "88101"));
        assertThat(changed.state()).isEqualTo("CANDIDATE");
        assertThat(changed.observedRemoteId()).isEqualTo("88101");
        assertThat(changed.remoteEvidence()).isEqualTo("OBSERVED_ID");
        assertThat(changed.remoteVerdictRaw()).isNull();
        assertThat(changed.remoteVerdict()).isNull();
        assertThat(changed.remoteExecutionMs()).isNull();
        assertThat(changed.remoteMemoryKib()).isNull();
        assertThat(changed.remoteRanking()).isNull();
        assertThat(changed.remoteSubmittedAt()).isNull();

        // recordObserved no sobrescribe POLLING activo ni toca su lease
        jdbc.update("""
                UPDATE judge_intent SET state='POLLING', lease_owner='w1',
                    lease_until=statement_timestamp()+interval '1 minute',
                    next_poll_at=statement_timestamp()+interval '30 seconds'
                WHERE id=?
                """, intent.id());
        var skipped = judge.recordObserved(g, 1L, intent.id(), "evt-poll", changed.version(),
                "88101", "CHANGED", "DONE");
        assertThat(skipped.applied()).isFalse();
        assertThat(skipped.state()).isEqualTo("POLLING");
        assertThat(jdbc.queryForObject("SELECT lease_owner FROM judge_intent WHERE id=?",
                String.class, intent.id())).isEqualTo("w1");

        // recordObserved sobre CLAIMED limpia lease_owner/lease_until/next_poll_at
        jdbc.update("""
                UPDATE judge_intent SET state='CLAIMED', lease_owner='stale',
                    lease_until=statement_timestamp()+interval '1 minute',
                    next_poll_at=statement_timestamp()+interval '30 seconds'
                WHERE id=?
                """, intent.id());
        var cleaned = judge.recordObserved(g, 1L, intent.id(), "evt-claim", changed.version(),
                "88102", "CHANGED", "DONE");
        assertThat(cleaned.applied()).isTrue();
        assertThat(cleaned.state()).isEqualTo("OBSERVED");
        assertThat(jdbc.queryForObject("SELECT lease_owner FROM judge_intent WHERE id=?",
                String.class, intent.id())).isNull();
        assertThat(jdbc.queryForObject("SELECT lease_until FROM judge_intent WHERE id=?",
                OffsetDateTime.class, intent.id())).isNull();
        assertThat(jdbc.queryForObject("SELECT next_poll_at FROM judge_intent WHERE id=?",
                OffsetDateTime.class, intent.id())).isNull();
    }

    @Test
    void pollStoreErrorsRejectionsExhaustionAndNullNextPollToReconcile() {
        fixture(116, FP_116);
        UUID g = generation();
        var intent = judge.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "int main(){return 9;}", Language.C, null, "BRIDGE")).intent();
        jdbc.update("""
                UPDATE judge_intent SET state='POLLING', observed_remote_id='88200',
                    next_poll_at=statement_timestamp()-interval '1 second',
                    poll_started_at=statement_timestamp(),
                    poll_expires_at=statement_timestamp()+interval '5 minutes',
                    poll_count=6
                WHERE id=?
                """, intent.id());

        var task = judge.claimNextDue("w-a", Duration.ofSeconds(30)).orElseThrow();
        assertThat(task.pollCount()).isEqualTo(7);

        // Rechazos CAS por expectedVersion o leaseOwner ajeno
        assertThat(judge.recordPollError(task.intentId(), task.version() + 99, "w-a", "TIMEOUT", "err", false,
                OffsetDateTime.now().plusSeconds(10))).isFalse();
        assertThat(judge.recordPollError(task.intentId(), task.version(), "w-other", "TIMEOUT", "err", false,
                OffsetDateTime.now().plusSeconds(10))).isFalse();

        // Error transitorio mantiene POLLING y guarda error
        assertThat(judge.recordPollError(task.intentId(), task.version(), "w-a", "HTTP_503", "Temporal", false,
                OffsetDateTime.now().minusSeconds(1))).isTrue();
        var afterErr = judge.get(intent.id());
        assertThat(afterErr.state()).isEqualTo("POLLING");
        assertThat(afterErr.remoteErrorCode()).isEqualTo("HTTP_503");

        // Último intento (poll_count=8): recordPollError pasa a RECONCILE por agotamiento.
        var taskLast = judge.claimNextDue("w-b", Duration.ofSeconds(30)).orElseThrow();
        assertThat(taskLast.pollCount()).isEqualTo(8);
        assertThat(judge.recordPollError(taskLast.intentId(), taskLast.version(), "w-b", "X", "Y", false,
                OffsetDateTime.now().plusSeconds(10))).isTrue();
        assertThat(judge.get(intent.id()).state()).isEqualTo("RECONCILE");

        // recoverExpiredLeases sobre poll_count=8 con lease expirado -> RECONCILE
        jdbc.update("""
                UPDATE judge_intent SET state='POLLING', poll_count=8, lease_owner='dead',
                    lease_until=statement_timestamp()-interval '1 second',
                    next_poll_at=statement_timestamp()+interval '1 minute'
                WHERE id=?
                """, intent.id());
        assertThat(judge.recoverExpiredLeases()).isEqualTo(1);
        assertThat(judge.get(intent.id()).state()).isEqualTo("RECONCILE");

        // recordPollResult con terminal=false, nextPollAt=null, verdict=null -> RECONCILE (no OBSERVED)
        jdbc.update("""
                UPDATE judge_intent SET state='POLLING', poll_count=1, lease_owner='w-c',
                    lease_until=statement_timestamp()+interval '30 seconds',
                    next_poll_at=statement_timestamp(),
                    poll_expires_at=statement_timestamp()+interval '5 minutes'
                WHERE id=?
                """, intent.id());
        var fresh = judge.get(intent.id());
        assertThat(judge.recordPollResult(intent.id(), fresh.version(), "w-c",
                new JudgePollStore.PollResult("IQ", null, null, null, null, null, "IN_QUEUE", "OBSERVED_ID"),
                false, null)).isTrue();
        assertThat(judge.get(intent.id()).state()).isEqualTo("RECONCILE");

        // Lease expirado rechazado en recordPollError
        jdbc.update("""
                UPDATE judge_intent SET state='POLLING', lease_owner='w-d',
                    lease_until=statement_timestamp()-interval '1 second'
                WHERE id=?
                """, intent.id());
        var exp = judge.get(intent.id());
        assertThat(judge.recordPollError(intent.id(), exp.version(), "w-d", "EXP", "Expirado", false,
                OffsetDateTime.now().plusSeconds(10))).isFalse();
    }

    @Test
    void concurrentPrepareWithCodeCreatesSingleRevision() throws Exception {
        fixture(116, FP_116);
        UUID g = generation();
        UUID opId = UUID.randomUUID();
        String code = "public class Main { public static void main(String[] args) {} }";
        var ready = new CountDownLatch(2);
        var go = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var req = new JudgeSubmissions.PrepareRequest(opId, null, code, Language.JAVA, null, "D_PLUS");
            var f1 = pool.submit(() -> {
                ready.countDown();
                go.await(5, TimeUnit.SECONDS);
                return judge.prepare(116, g, req);
            });
            var f2 = pool.submit(() -> {
                ready.countDown();
                go.await(5, TimeUnit.SECONDS);
                return judge.prepare(116, g, req);
            });
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();

            var r1 = f1.get(10, TimeUnit.SECONDS);
            var r2 = f2.get(10, TimeUnit.SECONDS);
            assertThat(r1.created() ^ r2.created()).isTrue();
            assertThat(r1.intent().id()).isEqualTo(r2.intent().id());
            assertThat(r1.intent().revisionId()).isEqualTo(r2.intent().revisionId());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM revision WHERE problem_id=116", Integer.class))
                    .isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void claimOneWithPostClaimVersionAndNonPreparedStatesReturnsEmpty() {
        fixture(116, FP_116);
        UUID g = generation();
        judge.updateProfile(g, "12345");
        long epoch = judge.profile().epoch();

        // Caso principal (mata mutA): reclamar de nuevo con la versión posterior al primer claim.
        var bridge = judge.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class ClaimOnce{}", Language.JAVA, null, "BRIDGE")).intent();
        var first = judge.claimOne(g, epoch, bridge.id(), bridge.version()).orElseThrow();
        assertThat(first.state()).isEqualTo("CLAIMED");
        assertThat(first.version()).isEqualTo(bridge.version() + 1);
        var beforeRetry = judge.get(bridge.id());
        assertThat(beforeRetry.claimedAt()).isNotNull();

        assertThat(judge.claimOne(g, epoch, bridge.id(), first.version())).isEmpty();
        var afterRetry = judge.get(bridge.id());
        assertThat(afterRetry.version()).isEqualTo(first.version());
        assertThat(afterRetry.state()).isEqualTo("CLAIMED");
        assertThat(afterRetry.claimedAt()).isEqualTo(beforeRetry.claimedAt());

        // Estados no-PREPARED con su versión vigente tampoco pueden reclamarse.
        for (String state : List.of("CANDIDATE", "RECONCILE", "OBSERVED", "CANCELED")) {
            var other = judge.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                    UUID.randomUUID(), null, "class S_" + state + "{}", Language.JAVA, null, "BRIDGE")).intent();
            jdbc.update("UPDATE judge_intent SET state = ?, version = version + 1 WHERE id = ?", state, other.id());
            var updated = judge.get(other.id());
            assertThat(judge.claimOne(g, epoch, updated.id(), updated.version()))
                    .as("state=%s con version vigente no debe reclamarse", state)
                    .isEmpty();
        }
    }

    @Test
    void emptyProfileReturns200JsonContract() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new JudgeApi(judge))
                .setControllerAdvice(new ApiErrors())
                .build();
        UUID g = generation();

        // Sin fila en judge_profile: 200 OK con JSON explícito (nunca cuerpo vacío).
        mvc.perform(MockMvcRequestBuilders.get("/api/v1/judge/profile"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(MockMvcResultMatchers.jsonPath("$.configured").value(false))
                .andExpect(MockMvcResultMatchers.jsonPath("$.judge").value("ACEPTA_EL_RETO"))
                .andExpect(MockMvcResultMatchers.jsonPath("$.accountId").doesNotExist())
                .andExpect(MockMvcResultMatchers.jsonPath("$.epoch").value(0))
                .andExpect(MockMvcResultMatchers.jsonPath("$.lookupEnabled").value(false))
                .andExpect(MockMvcResultMatchers.jsonPath("$.updatedAt").doesNotExist());

        // Tras PUT: configured=true, epoch=1.
        mvc.perform(MockMvcRequestBuilders.put("/api/v1/judge/profile")
                        .header(Api.WORKSPACE, g.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountId\":\"12345\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.configured").value(true))
                .andExpect(MockMvcResultMatchers.jsonPath("$.accountId").value("12345"))
                .andExpect(MockMvcResultMatchers.jsonPath("$.epoch").value(1));

        mvc.perform(MockMvcRequestBuilders.get("/api/v1/judge/profile"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.configured").value(true))
                .andExpect(MockMvcResultMatchers.jsonPath("$.accountId").value("12345"))
                .andExpect(MockMvcResultMatchers.jsonPath("$.epoch").value(1));

        // Tras DELETE (204): GET vuelve a devolver 200 con configured=false.
        mvc.perform(MockMvcRequestBuilders.delete("/api/v1/judge/profile")
                        .header(Api.WORKSPACE, g.toString()))
                .andExpect(MockMvcResultMatchers.status().isNoContent());

        mvc.perform(MockMvcRequestBuilders.get("/api/v1/judge/profile"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.configured").value(false))
                .andExpect(MockMvcResultMatchers.jsonPath("$.epoch").value(0));
    }

    @Test
    void pollScopeStopPersistenceExpirationAndConcurrency() throws Exception {
        fixture(116, FP_116);
        UUID g = generation();
        Instant t0 = Instant.parse("2026-12-24T12:00:00Z");

        var pollingIntent = judge.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class PollScope{}", Language.JAVA, null, "D_PLUS")).intent();
        jdbc.update("""
                UPDATE judge_intent SET state='POLLING', observed_remote_id='424242',
                    next_poll_at=statement_timestamp()-interval '1 second',
                    poll_started_at=statement_timestamp(),
                    poll_expires_at=statement_timestamp()+interval '5 minutes'
                WHERE id=?
                """, pollingIntent.id());

        // Estado inicial abierto.
        assertThat(judge.scopeState(t0).stopped()).isFalse();

        // 429 con Retry-After acotado: persiste, pasa otros POLLING a RECONCILE y bloquea claimNextDue.
        Instant until120 = t0.plusSeconds(120);
        var stopped429 = judge.recordScopeStop(429, until120, "Rate limit");
        assertThat(stopped429.stopped()).isTrue();
        assertThat(stopped429.httpStatus()).isEqualTo(429);
        assertThat(stopped429.blockedUntil()).isEqualTo(until120);
        assertThat(judge.get(pollingIntent.id()).state()).isEqualTo("RECONCILE");

        jdbc.update("""
                UPDATE judge_intent SET state='POLLING',
                    next_poll_at=statement_timestamp()-interval '1 second',
                    poll_expires_at=statement_timestamp()+interval '5 minutes'
                WHERE id=?
                """, pollingIntent.id());
        assertThat(judge.claimNextDue("w-blocked", Duration.ofSeconds(30))).isEmpty();
        assertThat(judge.scopeState(t0.plusSeconds(119)).stopped()).isTrue();

        // Expiración limpia el bloqueo 429 automáticamente.
        assertThat(judge.scopeState(t0.plusSeconds(120)).stopped()).isFalse();
        assertThat(judge.claimNextDue("w-open", Duration.ofSeconds(30))).isPresent();

        // Concurrencia: 429(60s) vs 429(300s) conserva el mayor (300s).
        var pool = Executors.newFixedThreadPool(2);
        try {
            var r1 = new CountDownLatch(2);
            var go1 = new CountDownLatch(1);
            var f1 = pool.submit(() -> {
                r1.countDown();
                go1.await(5, TimeUnit.SECONDS);
                return judge.recordScopeStop(429, t0.plusSeconds(60), "Short");
            });
            var f2 = pool.submit(() -> {
                r1.countDown();
                go1.await(5, TimeUnit.SECONDS);
                return judge.recordScopeStop(429, t0.plusSeconds(300), "Long");
            });
            assertThat(r1.await(5, TimeUnit.SECONDS)).isTrue();
            go1.countDown();
            f1.get(10, TimeUnit.SECONDS);
            f2.get(10, TimeUnit.SECONDS);
            assertThat(judge.scopeState(t0).blockedUntil()).isEqualTo(t0.plusSeconds(300));

            // 429(300s) vs 429(null) => blocked_until null (indefinido domina).
            var r2 = new CountDownLatch(2);
            var go2 = new CountDownLatch(1);
            var g1 = pool.submit(() -> {
                r2.countDown();
                go2.await(5, TimeUnit.SECONDS);
                return judge.recordScopeStop(429, t0.plusSeconds(300), "Bounded");
            });
            var g2 = pool.submit(() -> {
                r2.countDown();
                go2.await(5, TimeUnit.SECONDS);
                return judge.recordScopeStop(429, null, "Unbounded");
            });
            assertThat(r2.await(5, TimeUnit.SECONDS)).isTrue();
            go2.countDown();
            g1.get(10, TimeUnit.SECONDS);
            g2.get(10, TimeUnit.SECONDS);
            var unbounded = judge.scopeState(t0.plus(Duration.ofDays(365)));
            assertThat(unbounded.stopped()).isTrue();
            assertThat(unbounded.blockedUntil()).isNull();

            // 403 vs 429(300s) => 403 permanente (blocked_until null, 403 domina).
            judge.clearScopeStop();
            var r3 = new CountDownLatch(2);
            var go3 = new CountDownLatch(1);
            var h1 = pool.submit(() -> {
                r3.countDown();
                go3.await(5, TimeUnit.SECONDS);
                return judge.recordScopeStop(403, null, "Forbidden");
            });
            var h2 = pool.submit(() -> {
                r3.countDown();
                go3.await(5, TimeUnit.SECONDS);
                return judge.recordScopeStop(429, t0.plusSeconds(300), "Rate limit");
            });
            assertThat(r3.await(5, TimeUnit.SECONDS)).isTrue();
            go3.countDown();
            h1.get(10, TimeUnit.SECONDS);
            h2.get(10, TimeUnit.SECONDS);
            var forbidden = judge.scopeState(t0.plus(Duration.ofDays(365)));
            assertThat(forbidden.stopped()).isTrue();
            assertThat(forbidden.httpStatus()).isEqualTo(403);
            assertThat(forbidden.blockedUntil()).isNull();

            // clearScopeStop reabre explícitamente.
            judge.clearScopeStop();
            assertThat(judge.scopeState(t0).stopped()).isFalse();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void recordObservedRoutesUnchangedRemoteIdBasedOnLookupPermissionAndScope() {
        fixture(116, FP_116);
        UUID g = generation();
        judge.updateProfile(g, "42");

        // Con serverLookupEnabled=false: PUT con lookupEnabled=true se rechaza fail-closed (403).
        assertThatThrownBy(() -> judge.updateProfile(g, "42", true))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).status).isEqualTo(403));

        // Con serverLookupEnabled=false: UNCHANGED + remoteId pasa a CANDIDATE (sin polling).
        var i1 = judge.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class solution{}", Language.JAVA, null, "BRIDGE")).intent();
        var c1 = judge.claimOne(g, 1L, i1.id(), 1L).orElseThrow();
        var o1 = judge.recordObserved(g, 1L, i1.id(), "evt-u1", c1.version(), "70001", "UNCHANGED", "SUBMISSION_PAGE");
        assertThat(o1.applied()).isTrue();
        assertThat(o1.state()).isEqualTo("CANDIDATE");
        assertThat(o1.observedRemoteId()).isEqualTo("70001");
        assertThat(judge.get(i1.id()).nextPollAt()).isNull();

        // Solo una prueba independiente permite pasar a POLLING.
        var proofs = new java.util.HashMap<UUID, JudgeOwnership.Proof>();
        var judgeLookupOn = new JudgeSubmissions(db, practice, learning, List.of(), true, proofs::get);
        var prof = judgeLookupOn.updateProfile(g, "42", true);
        assertThat(prof.lookupEnabled()).isTrue();
        var i2 = judgeLookupOn.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class solution{int x;}", Language.JAVA, null, "BRIDGE")).intent();
        var c2 = judgeLookupOn.claimOne(g, prof.epoch(), i2.id(), 1L).orElseThrow();
        proofs.put(i2.id(), new JudgeOwnership.Proof(i2.id(), g, i2.judge(), prof.epoch(), "42", "70002", 116, Language.JAVA));
        var o2 = judgeLookupOn.recordObserved(g, prof.epoch(), i2.id(), "evt-u2", c2.version(), "70002", "UNCHANGED", "SUBMISSION_PAGE");
        assertThat(o2.applied()).isTrue();
        assertThat(o2.state()).isEqualTo("POLLING");
        assertThat(judgeLookupOn.get(i2.id()).nextPollAt()).isNotNull();
        assertThat(judgeLookupOn.get(i2.id()).pollExpiresAt()).isNotNull();

        // Si el ámbito está detenido (403/429), UNCHANGED + remoteId pasa a CANDIDATE (no POLLING).
        judgeLookupOn.recordScopeStop(403, null, "Blocked");
        var i3 = judgeLookupOn.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class solution{int y;}", Language.JAVA, null, "BRIDGE")).intent();
        var c3 = judgeLookupOn.claimOne(g, prof.epoch(), i3.id(), 1L).orElseThrow();
        proofs.put(i3.id(), new JudgeOwnership.Proof(i3.id(), g, i3.judge(), prof.epoch(), "42", "70003", 116, Language.JAVA));
        var o3 = judgeLookupOn.recordObserved(g, prof.epoch(), i3.id(), "evt-u3", c3.version(), "70003", "UNCHANGED", "SUBMISSION_PAGE");
        assertThat(o3.applied()).isTrue();
        assertThat(o3.state()).isEqualTo("CANDIDATE");
        assertThat(judgeLookupOn.get(i3.id()).nextPollAt()).isNull();

        // Con CHANGED + remoteId y lookup activo: pasa a OBSERVED (nunca POLLING automático).
        judgeLookupOn.clearScopeStop();
        var i4 = judgeLookupOn.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class solution{int z;}", Language.JAVA, null, "BRIDGE")).intent();
        var c4 = judgeLookupOn.claimOne(g, prof.epoch(), i4.id(), 1L).orElseThrow();
        var o4 = judgeLookupOn.recordObserved(g, prof.epoch(), i4.id(), "evt-u4", c4.version(), "70004", "CHANGED", "SUBMISSION_PAGE");
        assertThat(o4.applied()).isTrue();
        assertThat(o4.state()).isEqualTo("OBSERVED");
        assertThat(judgeLookupOn.get(i4.id()).nextPollAt()).isNull();
    }

    @Test
    void recordObservedHardeningRejectsDPlusClearsStaleMetadataAndRespectsReadOnlyScope() {
        fixture(116, FP_116);
        UUID g = generation();
        var judgeLookupOn = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> null);
        var prof = judgeLookupOn.updateProfile(g, "42", true);

        // P2-2: recordObserved rechaza intentos D_PLUS con 409 Conflict.
        var dPlus = judgeLookupOn.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class solution{}", Language.JAVA, null, "D_PLUS")).intent();
        assertThatThrownBy(() -> judgeLookupOn.recordObserved(g, prof.epoch(), dPlus.id(), "evt-dp",
                dPlus.version(), "71000", "UNCHANGED", "SUBMISSION_PAGE"))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).status).isEqualTo(409));

        // H-04: recordObserved rechaza cambiar observed_remote_id en CANDIDATE (409 discrepancia_envio).
        // La limpieza de remote_* previos y error_* se realiza únicamente en reconcile() explícito.
        var bridge = judgeLookupOn.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "int main(){return 0;}", Language.C, null, "BRIDGE")).intent();
        var claimed = judgeLookupOn.claimOne(g, prof.epoch(), bridge.id(), 1L).orElseThrow();
        jdbc.update("""
                UPDATE judge_intent SET state='CANDIDATE', observed_remote_id='71001',
                    remote_evidence='WS_CONTRASTED', remote_verdict_raw='AC', remote_verdict='AC',
                    remote_execution_ms=15, remote_memory_kib=2048, remote_ranking=4,
                    remote_submitted_at=statement_timestamp(),
                    remote_error_code='http_500', remote_error_message='Viejo error'
                WHERE id=?
                """, bridge.id());
        assertThatThrownBy(() -> judgeLookupOn.recordObserved(g, prof.epoch(), bridge.id(), "evt-swap",
                claimed.version(), "71002", "CHANGED", "SUBMISSION_PAGE"))
                .isInstanceOf(Api.class)
                .satisfies(e -> {
                    Api api = (Api) e;
                    assertThat(api.status).isEqualTo(409);
                    assertThat(api.code).isEqualTo("discrepancia_envio");
                });
        var unchanged = judgeLookupOn.get(bridge.id());
        assertThat(unchanged.observedRemoteId()).isEqualTo("71001");
        assertThat(unchanged.remoteVerdict()).isEqualTo("AC");

        var changed = judgeLookupOn.reconcile(bridge.id(), g,
                new JudgeSubmissions.ReconcileRequest(claimed.version(), "71002", false));
        assertThat(changed.observedRemoteId()).isEqualTo("71002");
        var refreshed = judgeLookupOn.get(bridge.id());
        assertThat(refreshed.remoteEvidence()).isEqualTo("OBSERVED_ID");
        assertThat(refreshed.remoteVerdictRaw()).isNull();
        assertThat(refreshed.remoteVerdict()).isNull();
        assertThat(refreshed.remoteExecutionMs()).isNull();
        assertThat(refreshed.remoteMemoryKib()).isNull();
        assertThat(refreshed.remoteRanking()).isNull();
        assertThat(refreshed.remoteSubmittedAt()).isNull();
        assertThat(refreshed.remoteErrorCode()).isNull();
        assertThat(refreshed.remoteErrorMessage()).isNull();

        // P3-1: scopeStateReadOnly devuelve open si 429 acotado ya expiró SIN ejecutar UPDATE en BD.
        Instant t0 = Instant.parse("2026-12-24T12:00:00Z");
        judgeLookupOn.recordScopeStop(429, t0.plusSeconds(60), "Temporal");
        var roExpired = judgeLookupOn.scopeStateReadOnly(t0.plusSeconds(61));
        assertThat(roExpired.stopped()).isFalse();
        assertThat(jdbc.queryForObject("SELECT stopped FROM judge_poll_scope WHERE judge='ACEPTA_EL_RETO'", Boolean.class))
                .isTrue();

        // Tras expirar 429, UNKNOWN no acredita la procedencia.
        judgeLookupOn.recordScopeStop(429, Instant.now().minusSeconds(5), "Ya vencido");
        var b2 = judgeLookupOn.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "int main(){return 1;}", Language.CPP, null, "BRIDGE")).intent();
        var c2 = judgeLookupOn.claimOne(g, prof.epoch(), b2.id(), 1L).orElseThrow();
        var o2 = judgeLookupOn.recordObserved(g, prof.epoch(), b2.id(), "evt-exp",
                c2.version(), "71003", "UNKNOWN", "SUBMISSION_PAGE");
        assertThat(o2.state()).isEqualTo("CANDIDATE");
        assertThat(judgeLookupOn.get(b2.id()).nextPollAt()).isNull();

        // QA-P3: confirmar OL/IR/TL/ML preserva verdictRaw y mapea verdict canónico en judge_link.
        String[][] cases = {{"OL", "OTRO"}, {"IR", "OTRO"}, {"TL", "TLE"}, {"ML", "MLE"}};
        int idx = 0;
        for (String[] pair : cases) {
            idx++;
            var it = judgeLookupOn.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                    UUID.randomUUID(), null, "int main(){return " + (10 + idx) + ";}", Language.C, null, "D_PLUS")).intent();
            String rid = "7200" + idx;
            jdbc.update("""
                    UPDATE judge_intent SET state='OBSERVED', observed_remote_id=?,
                        remote_evidence='WS_CONTRASTED', remote_verdict_raw=?, remote_verdict=?
                    WHERE id=?
                    """, rid, pair[0], pair[1], it.id());
            var conf = judgeLookupOn.confirm(it.id(), g, new JudgeSubmissions.ConfirmRequest(
                    it.version(), UUID.randomUUID(), true, rid, Practice.Verdict.valueOf(pair[1]),
                    LocalDate.now(), "Mapeo " + pair[0], null, false, null, false, false, null));
            assertThat(conf.judgeLink().verdictRaw()).isEqualTo(pair[0]);
            assertThat(conf.judgeLink().verdict()).isEqualTo(pair[1]);
        }
    }
}
