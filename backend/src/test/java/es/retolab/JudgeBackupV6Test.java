package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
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

// T15: Copias v6 (judge_link), compatibilidad v1-v5, validación estricta anti-spoofing,
// imported_history=true forzado en restore, requireIdle y hooks tras COMMIT.
@Testcontainers
class JudgeBackupV6Test {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static JdbcTemplate jdbc;
    private static ObjectMapper json;
    private static TransactionTemplate tx;
    private static Db db;
    private static Practice practice;
    private static Learning learning;
    private static JudgeSubmissions judge;
    private static Backup backup;
    private static final AtomicInteger resetHookCount = new AtomicInteger();

    private static final String FP_116 = "c".repeat(64);
    private static final String FP_117 = "d".repeat(64);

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
        learning = new Learning(db, new Catalog(db, practice), practice);
        WorkspaceResetHook hook = prev -> resetHookCount.incrementAndGet();
        judge = new JudgeSubmissions(db, practice, learning, List.of(hook));
        backup = new Backup(db, learning, null, List.of(hook));
    }

    @AfterAll
    static void teardown() {
        if (postgres != null) postgres.stop();
    }

    @BeforeEach
    void cleanup() {
        resetHookCount.set(0);
        jdbc.update("DELETE FROM judge_intent_event");
        jdbc.update("DELETE FROM judge_intent");
        jdbc.update("DELETE FROM judge_profile");
        jdbc.update("DELETE FROM judge_link");
        jdbc.update("DELETE FROM bkt_shadow_snapshot");
        jdbc.update("DELETE FROM elo_shadow_snapshot");
        jdbc.update("DELETE FROM elo_anchor");
        jdbc.update("DELETE FROM fsrs_shadow_snapshot");
        jdbc.update("DELETE FROM adaptive_choice");
        jdbc.update("DELETE FROM adaptive_decision");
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

    private void fixture(int id, String fp) {
        jdbc.update("""
                INSERT INTO problem(id,title,personal_only,reviewed_source,pedagogy)
                VALUES (?, 'Reto ' || ?, false, ?, '{"level":1,"concepts":["Bucles"]}'::jsonb)
                """, id, id, fp);
        jdbc.update("""
                INSERT INTO problem_source(problem_id,fingerprint,current,metadata)
                VALUES (?,?,true,'{}'::jsonb)
                """, id, fp);
    }

    @Test
    void exportVersionV5WhenJudgeLinkEmptyAndV6RoundtripForcesImportedHistoryTrue() {
        fixture(116, FP_116);
        UUID g = generation();
        jdbc.update("""
                INSERT INTO elo_anchor(problem_id,anchor_key,policy_version,level,difficulty)
                VALUES (116, 'anchor-1', 'elo-v1', 1, ?)
                """, Elo.INITIAL_V1.difficultyForLevel(1));

        // Sin judge_link -> v5 (sin incluir tabla judge_link)
        ObjectNode v5 = backup.export();
        assertThat(v5.path("version").asInt()).isEqualTo(5);
        assertThat(v5.path("tables").has("judge_link")).isFalse();

        // Con perfil, intento y judge_link -> v6, sin exportar judge_profile ni judge_intent
        judge.updateProfile(g, "12345");
        var intent = judge.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "public class Main{}", Language.JAVA, null, "D_PLUS")).intent();
        var confirmed = judge.confirm(intent.id(), g, new JudgeSubmissions.ConfirmRequest(
                intent.version(), UUID.randomUUID(), true, "55555",
                Practice.Verdict.AC, LocalDate.now(), "Envío 55555", null, false, null, false, false, null));
        assertThat(confirmed.judgeLink().importedHistory()).isFalse();

        ObjectNode v6 = backup.export();
        assertThat(v6.path("version").asInt()).isEqualTo(6);
        assertThat(v6.path("tables").has("judge_link")).isTrue();
        assertThat(v6.path("tables").has("judge_profile")).isFalse();
        assertThat(v6.path("tables").has("judge_intent")).isFalse();
        assertThat(v6.path("tables").has("judge_intent_event")).isFalse();
        // El export omite imported_history para respetar G2
        assertThat(v6.path("tables").path("judge_link").get(0).has("imported_history")).isFalse();

        // Aunque una copia manipulada traiga imported_history=false, restore fuerza TRUE
        ((ObjectNode) v6.path("tables").path("judge_link").get(0)).put("imported_history", false);

        // Vaciar y restaurar
        resetHookCount.set(0);
        backup.delete(g, "BORRAR");
        assertThat(resetHookCount.get()).isEqualTo(1);
        assertThat(judge.profile()).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM judge_intent", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM judge_link", Integer.class)).isZero();

        UUID gAfterDelete = generation();
        backup.restore(gAfterDelete, v6);
        assertThat(resetHookCount.get()).isEqualTo(2);

        Boolean imported = jdbc.queryForObject("SELECT imported_history FROM judge_link", Boolean.class);
        assertThat(imported).isTrue();
    }

    @Test
    void restoreRejectsTamperedV6AndSpoofedProvenanceWithFullRollback() {
        fixture(116, FP_116);
        fixture(117, FP_117);
        UUID g = generation();
        var i1 = judge.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class A{}", Language.JAVA, null, "D_PLUS")).intent();
        judge.confirm(i1.id(), g, new JudgeSubmissions.ConfirmRequest(
                i1.version(), UUID.randomUUID(), true, "11111",
                Practice.Verdict.AC, LocalDate.now(), "r1", null, false, null, false, false, null));
        ObjectNode validV6 = backup.export();

        backup.delete(g, "BORRAR");
        resetHookCount.set(0);
        UUID emptyGen = generation();

        // 1. binding = PROBADO
        ObjectNode badBinding = validV6.deepCopy();
        ((ObjectNode) badBinding.path("tables").path("judge_link").get(0)).put("binding", "PROBADO");
        assertThatThrownBy(() -> backup.restore(emptyGen, badBinding))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(400);

        // 2. provenance = JUEZ_OFICIAL en official_result
        ObjectNode badProv = validV6.deepCopy();
        ((ObjectNode) badProv.path("tables").path("official_result").get(0)).put("provenance", "JUEZ_OFICIAL");
        assertThatThrownBy(() -> backup.restore(emptyGen, badProv))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(400);

        // 3. columna extra / secreto / código en judge_link
        ObjectNode extraCol = validV6.deepCopy();
        ((ObjectNode) extraCol.path("tables").path("judge_link").get(0)).put("secret_token", "xyz");
        assertThatThrownBy(() -> backup.restore(emptyGen, extraCol))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(400);

        // 4. remote_id no canónico
        ObjectNode badRemote = validV6.deepCopy();
        ((ObjectNode) badRemote.path("tables").path("judge_link").get(0)).put("remote_id", "00123");
        assertThatThrownBy(() -> backup.restore(emptyGen, badRemote))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(400);

        // 5. FK cruzada (problem_id distinto al de official_result)
        ObjectNode badProblem = validV6.deepCopy();
        ((ObjectNode) badProblem.path("tables").path("judge_link").get(0)).put("problem_id", 117);
        assertThatThrownBy(() -> backup.restore(emptyGen, badProblem))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(400);

        // 6. remote_id duplicado entre dos enlaces
        ObjectNode dupRemote = validV6.deepCopy();
        ArrayNode links = (ArrayNode) dupRemote.path("tables").path("judge_link");
        links.add(links.get(0).deepCopy());
        assertThatThrownBy(() -> backup.restore(emptyGen, dupRemote))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(400);

        // Todo sigue limpio y hook no se disparó en ningún rollback
        assertThat(jdbc.queryForObject("SELECT count(*) FROM judge_link", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result", Integer.class)).isZero();
        assertThat(resetHookCount.get()).isZero();
    }

    @Test
    void restoreRejectsNonEmptyJudgeTablesAndRequireIdleRules() {
        fixture(116, FP_116);
        UUID g = generation();
        var rev = practice.addRevision(116, Language.JAVA, "class M{}", "M", "MANUAL", null);
        practice.declare(116, g, new Practice.Declare(rev.id(), Practice.Verdict.AC, LocalDate.now(), "ok"));
        ObjectNode validV3 = backup.export();
        backup.delete(g, "BORRAR");
        UUID g2 = generation();

        // Con judge_profile presente -> restore 409
        judge.updateProfile(g2, "99");
        assertThatThrownBy(() -> backup.restore(g2, validV3))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(409);

        // delete() en PREPARED permitido
        var intent = judge.prepare(116, g2, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class M{}", Language.JAVA, null, "D_PLUS")).intent();
        assertThat(intent.state()).isEqualTo("PREPARED");
        backup.delete(g2, "BORRAR");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM judge_profile", Integer.class)).isZero();

        // En CLAIMED / POLLING -> delete() bloqueado con 409
        UUID g3 = generation();
        var iActive = judge.prepare(116, g3, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class M{}", Language.JAVA, null, "BRIDGE")).intent();
        jdbc.update("UPDATE judge_intent SET state='POLLING', next_poll_at=? WHERE id=?",
                OffsetDateTime.now().plusMinutes(1), iActive.id());
        assertThatThrownBy(() -> backup.delete(g3, "BORRAR"))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(409);

        // En OBSERVED / RECONCILE -> delete() permitido
        jdbc.update("UPDATE judge_intent SET state='OBSERVED', next_poll_at=NULL WHERE id=?", iActive.id());
        backup.delete(g3, "BORRAR");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM judge_intent", Integer.class)).isZero();

        // Rollback en updateProfile no invoca WorkspaceResetHook
        resetHookCount.set(0);
        UUID g4 = generation();
        tx.executeWithoutResult(status -> {
            judge.updateProfile(g4, "12345");
            status.setRollbackOnly();
        });
        assertThat(resetHookCount.get()).isZero();
        assertThat(judge.profile()).isNull();
    }

    @Test
    void restoreAcceptsLegacyV1ToV5IncludingOfficialCloseFingerprint() {
        fixture(116, FP_116);
        UUID g = generation();
        var rev = practice.addRevision(116, Language.JAVA, "class L{}", "L", "MANUAL", null);
        // Uno con fingerprint, uno sin fingerprint
        practice.declare(116, g, new Practice.Declare(rev.id(), Practice.Verdict.AC, LocalDate.now(), "con-fp",
                UUID.randomUUID(), null, null, "", false, false));
        practice.declare(116, g, new Practice.Declare(rev.id(), Practice.Verdict.WA, LocalDate.now(), "sin-fp"));
        ObjectNode v3 = backup.export();
        assertThat(v3.path("version").asInt()).isEqualTo(3);

        backup.delete(g, "BORRAR");
        backup.restore(generation(), v3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result", Integer.class)).isEqualTo(2);

        // v1 (sin learning_observation, sin language en revision/draft)
        ObjectNode v1 = v3.deepCopy();
        v1.put("version", 1);
        ObjectNode tables = (ObjectNode) v1.path("tables");
        tables.remove("learning_observation");
        tables.path("revision").forEach(r -> ((ObjectNode) r).remove("language"));
        backup.delete(generation(), "BORRAR");
        backup.restore(generation(), v1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result", Integer.class)).isEqualTo(2);
    }

    @Test
    void deleteBlockedInClaimedCandidateAndActiveLeaseAndRestoreRejectsNonEmptyIntent() {
        fixture(116, FP_116);
        UUID g = generation();
        var rev = practice.addRevision(116, Language.JAVA, "class L{}", "L", "MANUAL", null);
        practice.declare(116, g, new Practice.Declare(rev.id(), Practice.Verdict.AC, LocalDate.now(), "ok"));
        ObjectNode validV3 = backup.export();
        backup.delete(g, "BORRAR");

        UUID g2 = generation();
        var intent = judge.prepare(116, g2, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class L{}", Language.JAVA, null, "BRIDGE")).intent();

        // restore rechazado cuando judge_profile está vacío pero judge_intent tiene fila
        assertThat(judge.profile()).isNull();
        assertThatThrownBy(() -> backup.restore(g2, validV3))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(409);

        // CLAIMED -> delete 409
        jdbc.update("UPDATE judge_intent SET state='CLAIMED' WHERE id=?", intent.id());
        assertThatThrownBy(() -> backup.delete(g2, "BORRAR"))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(409);

        // CANDIDATE -> delete 409
        jdbc.update("UPDATE judge_intent SET state='CANDIDATE' WHERE id=?", intent.id());
        assertThatThrownBy(() -> backup.delete(g2, "BORRAR"))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(409);

        // RECONCILE con lease_until > now() -> delete 409
        jdbc.update("UPDATE judge_intent SET state='RECONCILE', lease_owner='w', lease_until=statement_timestamp()+interval '1 minute' WHERE id=?",
                intent.id());
        assertThatThrownBy(() -> backup.delete(g2, "BORRAR"))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(409);

        // Al vencer lease -> delete permitido
        jdbc.update("UPDATE judge_intent SET lease_owner=NULL, lease_until=NULL WHERE id=?", intent.id());
        backup.delete(g2, "BORRAR");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM judge_intent", Integer.class)).isZero();
    }

    @Test
    void validateJudgeLinksRejectsWsWithoutVerdictMetricsRankingIqAndIntegerOverflow() {
        fixture(116, FP_116);
        UUID g = generation();
        var i1 = judge.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class A{}", Language.JAVA, null, "D_PLUS")).intent();
        judge.confirm(i1.id(), g, new JudgeSubmissions.ConfirmRequest(
                i1.version(), UUID.randomUUID(), true, "11112",
                Practice.Verdict.AC, LocalDate.now(), "r1", null, false, null, false, false, null));
        ObjectNode validV6 = backup.export();
        backup.delete(g, "BORRAR");
        UUID emptyGen = generation();

        // WS_CONTRASTED sin verdict_raw
        ObjectNode wsNoRaw = validV6.deepCopy();
        ObjectNode l1 = (ObjectNode) wsNoRaw.path("tables").path("judge_link").get(0);
        l1.put("remote_evidence", "WS_CONTRASTED").putNull("verdict_raw").put("verdict", "AC");
        assertThatThrownBy(() -> backup.restore(emptyGen, wsNoRaw))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(400);

        // WS_CONTRASTED sin verdict
        ObjectNode wsNoVerdict = validV6.deepCopy();
        ObjectNode l2 = (ObjectNode) wsNoVerdict.path("tables").path("judge_link").get(0);
        l2.put("remote_evidence", "WS_CONTRASTED").put("verdict_raw", "AC").putNull("verdict");
        assertThatThrownBy(() -> backup.restore(emptyGen, wsNoVerdict))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(400);

        // ranking con veredicto no-AC
        ObjectNode rankingWa = validV6.deepCopy();
        ObjectNode l3 = (ObjectNode) rankingWa.path("tables").path("judge_link").get(0);
        l3.put("verdict", "WA").put("ranking", 1);
        assertThatThrownBy(() -> backup.restore(emptyGen, rankingWa))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(400);

        // métricas en CE y TLE
        for (String v : List.of("CE", "TLE")) {
            ObjectNode metricsBad = validV6.deepCopy();
            ObjectNode lm = (ObjectNode) metricsBad.path("tables").path("judge_link").get(0);
            lm.put("verdict", v).put("execution_ms", 10);
            assertThatThrownBy(() -> backup.restore(emptyGen, metricsBad))
                    .isInstanceOf(Api.class).extracting("status").isEqualTo(400);
        }

        // verdict_raw = 'IQ'
        ObjectNode iq = validV6.deepCopy();
        ((ObjectNode) iq.path("tables").path("judge_link").get(0)).put("verdict_raw", "IQ");
        assertThatThrownBy(() -> backup.restore(emptyGen, iq))
                .isInstanceOf(Api.class).extracting("status").isEqualTo(400);

        // Overflow entero (> Integer.MAX_VALUE)
        long overflow = ((long) Integer.MAX_VALUE) + 1L;
        for (String field : List.of("problem_id", "execution_ms", "memory_kib", "ranking")) {
            ObjectNode ov = validV6.deepCopy();
            ObjectNode lo = (ObjectNode) ov.path("tables").path("judge_link").get(0);
            lo.put("verdict", "AC").put(field, overflow);
            assertThatThrownBy(() -> backup.restore(emptyGen, ov))
                    .isInstanceOf(Api.class).extracting("status").isEqualTo(400);
        }
    }

    @Test
    void resetHookFailureDoesNotPreventSubsequentHooks() {
        AtomicInteger secondHookCalls = new AtomicInteger();
        WorkspaceResetHook failing = prev -> { throw new RuntimeException("boom"); };
        WorkspaceResetHook second = prev -> secondHookCalls.incrementAndGet();
        var judgeWithHooks = new JudgeSubmissions(db, practice, learning, List.of(failing, second));
        var backupWithHooks = new Backup(db, learning, null, List.of(failing, second));

        UUID g = generation();
        judgeWithHooks.updateProfile(g, "123");
        assertThat(secondHookCalls.get()).isEqualTo(1);
        backupWithHooks.delete(g, "BORRAR");
        assertThat(secondHookCalls.get()).isEqualTo(2);
    }

    @Test
    void validateCopiedTablesRejectsNonDeclaradoBindingBeforeTouchingDatabase() {
        fixture(116, FP_116);
        UUID g = generation();
        var intent = judge.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class BindingCheck{}", Language.JAVA, null, "D_PLUS")).intent();
        judge.confirm(intent.id(), g, new JudgeSubmissions.ConfirmRequest(
                intent.version(), UUID.randomUUID(), true, "77701",
                Practice.Verdict.AC, LocalDate.now(), "r-bind", null, false, null, false, false, null));
        ObjectNode validV6 = backup.export();
        backup.delete(g, "BORRAR");
        UUID emptyGen = generation();

        // Capa Java pura: ningún SQL ni CHECK de PostgreSQL puede intervenir (mata mutB).
        for (String badBinding : List.of("PROBADO", "VERIFICADO", "")) {
            ObjectNode tampered = validV6.deepCopy();
            ((ObjectNode) tampered.path("tables").path("judge_link").get(0)).put("binding", badBinding);
            assertThatThrownBy(() -> Backup.validateCopiedTables(6, tampered.path("tables")))
                    .as("binding=%s debe ser rechazado en Java por validateCopiedTables", badBinding)
                    .isInstanceOf(Api.class)
                    .extracting("status").isEqualTo(400);
        }
        ObjectNode nullBinding = validV6.deepCopy();
        ((ObjectNode) nullBinding.path("tables").path("judge_link").get(0)).putNull("binding");
        assertThatThrownBy(() -> Backup.validateCopiedTables(6, nullBinding.path("tables")))
                .as("binding=null debe ser rechazado en Java por validateCopiedTables")
                .isInstanceOf(Api.class)
                .extracting("status").isEqualTo(400);

        // Prueba en PostgreSQL 17: el trigger BEFORE INSERT ON judge_link NO debe dispararse nunca.
        jdbc.execute("DROP TRIGGER IF EXISTS judge_link_insert_probe ON judge_link");
        jdbc.execute("DROP FUNCTION IF EXISTS probe_judge_link_insert()");
        jdbc.execute("DROP SEQUENCE IF EXISTS judge_link_probe_seq");
        jdbc.execute("CREATE SEQUENCE judge_link_probe_seq");
        jdbc.execute("""
                CREATE FUNCTION probe_judge_link_insert() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    PERFORM nextval('judge_link_probe_seq');
                    RETURN NEW;
                END $$
                """);
        jdbc.execute("CREATE TRIGGER judge_link_insert_probe BEFORE INSERT ON judge_link FOR EACH ROW EXECUTE FUNCTION probe_judge_link_insert()");
        try {
            ObjectNode tampered = validV6.deepCopy();
            ((ObjectNode) tampered.path("tables").path("judge_link").get(0)).put("binding", "PROBADO");
            assertThatThrownBy(() -> backup.restore(emptyGen, tampered))
                    .isInstanceOf(Api.class)
                    .extracting("status").isEqualTo(400);
            Boolean insertedAttempt = jdbc.queryForObject("SELECT is_called FROM judge_link_probe_seq", Boolean.class);
            assertThat(insertedAttempt)
                    .as("backup.restore debe rechazar binding=PROBADO en Java antes de tocar PostgreSQL")
                    .isFalse();
        } finally {
            jdbc.execute("DROP TRIGGER IF EXISTS judge_link_insert_probe ON judge_link");
            jdbc.execute("DROP FUNCTION IF EXISTS probe_judge_link_insert()");
            jdbc.execute("DROP SEQUENCE IF EXISTS judge_link_probe_seq");
        }
    }

    @Test
    void pollScopeSurvivesBackupExportDeleteAndRestore() {
        fixture(116, FP_116);
        UUID g = generation();
        Instant t0 = Instant.parse("2026-12-24T12:00:00Z");
        Instant until = t0.plusSeconds(600);

        var intent = judge.prepare(116, g, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class ScopeBackup{}", Language.JAVA, null, "D_PLUS")).intent();
        judge.confirm(intent.id(), g, new JudgeSubmissions.ConfirmRequest(
                intent.version(), UUID.randomUUID(), true, "88801",
                Practice.Verdict.AC, LocalDate.now(), "r-scope", null, false, null, false, false, null));

        // Registrar parada 429 en judge_poll_scope.
        judge.recordScopeStop(429, until, "Rate limit persisted");

        // Export v6 NO incluye judge_poll_scope.
        ObjectNode exported = backup.export();
        assertThat(exported.path("version").asInt()).isEqualTo(6);
        assertThat(exported.path("tables").has("judge_poll_scope")).isFalse();

        // BORRAR conserva el bloqueo operativo judge_poll_scope.
        backup.delete(g, "BORRAR");
        var afterDelete = judge.scopeState(t0);
        assertThat(afterDelete.stopped()).isTrue();
        assertThat(afterDelete.httpStatus()).isEqualTo(429);
        assertThat(afterDelete.blockedUntil()).isEqualTo(until);

        // restore() sobre espacio personal vacío NO falla con 409 y conserva el bloqueo.
        UUID emptyGen = generation();
        backup.restore(emptyGen, exported);
        var afterRestore = judge.scopeState(t0);
        assertThat(afterRestore.stopped()).isTrue();
        assertThat(afterRestore.httpStatus()).isEqualTo(429);
        assertThat(afterRestore.blockedUntil()).isEqualTo(until);

        // También con 403 permanente.
        judge.recordScopeStop(403, null, "Forbidden persisted");
        backup.delete(generation(), "BORRAR");
        var after403Delete = judge.scopeState(t0.plusSeconds(999999));
        assertThat(after403Delete.stopped()).isTrue();
        assertThat(after403Delete.httpStatus()).isEqualTo(403);
        assertThat(after403Delete.blockedUntil()).isNull();
        backup.restore(generation(), exported);
        var after403Restore = judge.scopeState(t0.plusSeconds(999999));
        assertThat(after403Restore.stopped()).isTrue();
        assertThat(after403Restore.httpStatus()).isEqualTo(403);
        assertThat(after403Restore.blockedUntil()).isNull();

        judge.clearScopeStop();
    }
}
