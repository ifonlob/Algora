package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.flywaydb.core.Flyway;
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

/** Regresión permanente #154 (#153): rollback transaccional, cierre concurrente 1+11 y conflicto 409. */
@Testcontainers
class OfficialCloseConcurrencyTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static JdbcTemplate jdbc;
    private static Db db;
    private static Practice practice;
    private static Learning learning;
    private static BktShadow bktShadow;
    private static EloShadow eloShadow;
    private static FsrsShadow fsrsShadow;

    @BeforeAll
    static void setupDatabase() {
        postgres.start();
        var ds = new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        jdbc = new JdbcTemplate(ds);
        var json = new ObjectMapper();
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration")
                .load()
                .migrate();
        db = new Db(jdbc, json, tx);
        practice = new Practice(db);
        var catalog = new Catalog(db, practice);
        learning = new Learning(db, catalog, practice);
        bktShadow = new BktShadow(db);
        eloShadow = new EloShadow(db, catalog);
        fsrsShadow = new FsrsShadow(db);
    }

    @AfterAll
    static void teardown() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @BeforeEach
    void cleanup() {
        jdbc.execute("DROP TRIGGER IF EXISTS fail_audit_observation ON learning_observation");
        jdbc.execute("DROP FUNCTION IF EXISTS fail_audit_observation()");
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
        jdbc.update("DELETE FROM problem_source");
        jdbc.update("DELETE FROM problem");
        String fp = "a".repeat(64);
        jdbc.update("""
                INSERT INTO problem(id, title, personal_only, reviewed_source, pedagogy)
                VALUES (116, 'Reto 116', false, ?, '{"level":1,"concepts":["Bucles"]}'::jsonb)
                """, fp);
        jdbc.update("""
                INSERT INTO problem_source(problem_id, fingerprint, current, metadata)
                VALUES (116, ?, true, '{}'::jsonb)
                """, fp);
    }

    private String counts() {
        return jdbc.queryForObject("""
                SELECT (SELECT count(*) FROM official_result)
                    || '|' || (SELECT count(*) FROM practice_session WHERE finished_at IS NOT NULL)
                    || '|' || (SELECT count(*) FROM learning_observation)
                    || '|' || (SELECT count(*) FROM practice_session WHERE review_rating IS NOT NULL)
                """, String.class);
    }

    @Test
    void injectedFailureRollsBackThenTwelveConcurrentRequestsCloseOnceAndConflictReturns409() throws Exception {
        UUID generation = jdbc.queryForObject("SELECT generation FROM workspace", UUID.class);
        var session = learning.startSession(generation, new Learning.StartSession(116, "Auditoría", 25, false));
        var revA = practice.milestone(116, generation, new Practice.Milestone("// A", "// A", Language.JAVA));
        var revB = practice.milestone(116, generation, new Practice.Milestone("// B", "// B", Language.JAVA));
        UUID opId = UUID.randomUUID();
        var reqA = new Practice.Declare(
                revA.id(), Practice.Verdict.AC, LocalDate.now(), "Sintética",
                opId, session.id(), null, "", false, false, null);

        // 1. Fallo inyectado al escribir learning_observation: rollback total a 0|0|0|0.
        jdbc.execute("""
                CREATE FUNCTION fail_audit_observation() RETURNS trigger LANGUAGE plpgsql AS
                $$ BEGIN RAISE EXCEPTION 'audit-only'; END $$;
                CREATE TRIGGER fail_audit_observation
                BEFORE INSERT ON learning_observation
                FOR EACH ROW EXECUTE FUNCTION fail_audit_observation()
                """);
        assertThatThrownBy(() -> learning.declareOfficialWithCloseStatus(116, generation, reqA))
                .hasStackTraceContaining("audit-only");
        assertThat(counts()).isEqualTo("0|0|0|0");
        assertThat(learning.dashboard().active()).isNotNull();
        assertThat(learning.dashboard().active().id()).isEqualTo(session.id());

        jdbc.execute("DROP TRIGGER fail_audit_observation ON learning_observation");
        jdbc.execute("DROP FUNCTION fail_audit_observation()");

        // 2. 12 hilos simultáneos con la misma clave de operación: 1 CLOSED + 11 REPLAY.
        int threads = 12;
        var barrier = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Learning.OfficialDeclareResult> results = new ArrayList<>();
        try {
            List<Future<Learning.OfficialDeclareResult>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    return learning.declareOfficialWithCloseStatus(116, generation, reqA);
                }));
            }
            for (Future<Learning.OfficialDeclareResult> f : futures) {
                results.add(f.get(30, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }

        assertThat(results.stream().map(r -> r.official().id()).collect(Collectors.toSet())).hasSize(1);
        assertThat(results).allSatisfy(r -> assertThat(r.official().revisionId()).isEqualTo(revA.id()));
        assertThat(results.stream().filter(r ->
                r.fresh() && session.id().equals(r.closedSessionId()) && "CLOSED".equals(r.closeReason())).count())
                .isEqualTo(1);
        assertThat(results.stream().filter(r ->
                !r.fresh() && r.closedSessionId() == null && "REPLAY".equals(r.closeReason())).count())
                .isEqualTo(11);
        assertThat(counts()).isEqualTo("1|1|1|0");

        String closedCode = jdbc.queryForObject(
                "SELECT r.code FROM practice_session s JOIN revision r ON r.id = s.revision_id WHERE s.id = ?",
                String.class, session.id());
        assertThat(closedCode).isEqualTo("// A");

        // 3. Reutilizar clientOperationId con distinta revisión (B) -> 409; BKT/Elo intactos; FSRS ratingCount == 0.
        var bktBefore = bktShadow.shadow(null).states();
        var eloBefore = eloShadow.shadow();
        var reqB = new Practice.Declare(
                revB.id(), Practice.Verdict.AC, LocalDate.now(), "Sintética",
                opId, session.id(), null, "", false, false, null);
        assertThatThrownBy(() -> learning.declareOfficialWithCloseStatus(116, generation, reqB))
                .isInstanceOfSatisfying(Api.class, api -> assertThat(api.status).isEqualTo(409));

        assertThat(counts()).isEqualTo("1|1|1|0");
        assertThat(bktShadow.shadow(null).states())
                .usingRecursiveFieldByFieldElementComparatorIgnoringFields("computedAt")
                .isEqualTo(bktBefore);
        var eloAfter = eloShadow.shadow();
        assertThat(eloAfter.rating()).isEqualTo(eloBefore.rating());
        assertThat(eloAfter.counts()).isEqualTo(eloBefore.counts());
        assertThat(eloAfter.problems()).isEqualTo(eloBefore.problems());
        var fsrs = fsrsShadow.shadow(null, OffsetDateTime.now());
        assertThat(fsrs.problems()).allSatisfy(p -> assertThat(p.ratingCount()).isZero());
    }
}
