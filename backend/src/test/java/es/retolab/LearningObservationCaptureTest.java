package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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

@Testcontainers
class LearningObservationCaptureTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static JdbcTemplate jdbc;
    private static ObjectMapper json;
    private static TransactionTemplate transactionTemplate;
    private static Practice practice;
    private static Learning learning;
    private static Backup backup;

    private static final String REFLECTION = "Reflexión sintética suficientemente larga para el cierre.";
    private static final String CODE = "// solucion sintetica";

    record Fixture(int problemId, String fingerprint, UUID testId) {}
    record Scenario(Fixture fixture, UUID sessionId, Learning.Session closed, UUID runId, UUID attemptId) {}

    @BeforeAll
    static void setupDatabase() {
        postgres.start();
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        json = new ObjectMapper();
        transactionTemplate = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        org.flywaydb.core.Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration").load().migrate();
        Db dbWrapper = new Db(jdbc, json, transactionTemplate);
        practice = new Practice(dbWrapper);
        learning = new Learning(dbWrapper, new Catalog(dbWrapper, practice), practice);
        backup = new Backup(dbWrapper, learning);
    }

    @AfterAll
    static void teardown() {
        if (postgres != null) postgres.stop();
    }

    @BeforeEach
    void cleanup() {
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

    private UUID currentGeneration() {
        return jdbc.queryForObject("SELECT generation FROM workspace", UUID.class);
    }

    private Fixture reviewedFixture(int problemId, String fingerprint) {
        return fixture(problemId, fingerprint, "{\"level\":1,\"concepts\":[\"Bucles\"]}", fingerprint, null);
    }

    private Fixture fixture(int problemId, String fingerprint, String pedagogy, String reviewedSource,
                            String catalogTopics) {
        jdbc.update("""
                INSERT INTO problem(id,title,personal_only,reviewed_source,pedagogy,catalog_topics)
                VALUES (?, 'Reto sintético R-601', false, ?, CAST(? AS jsonb), CAST(? AS jsonb))
                """, problemId, reviewedSource, pedagogy, catalogTopics);
        jdbc.update("""
                INSERT INTO problem_source(problem_id,fingerprint,current,metadata)
                VALUES (?,?,true,'{}'::jsonb)
                """, problemId, fingerprint);
        UUID test = jdbc.queryForObject("""
                INSERT INTO test_case(problem_id,origin,name,stdin,expected,source_version,validation)
                VALUES (?,'PUBLIC','Muestra sintética','entrada','salida',?,'Validación sintética')
                RETURNING id
                """, UUID.class, problemId, fingerprint);
        return new Fixture(problemId, fingerprint, test);
    }

    private UUID createRevision(int problemId, String code) {
        UUID revId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO revision(id,problem_id,code,name,kind,restored_from,created_at,language)
                VALUES (?,?,?,'Ejecución','RUN',NULL,now(),'JAVA')
                """, revId, problemId, code);
        return revId;
    }

    private UUID execute(Fixture fixture, UUID revisionId, String outcome) {
        UUID execId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO execution(id,problem_id,revision_id,source_version,request_hash,state,comparator,profile,created_at,finished_at)
                VALUES (?,?,?,?,'test-hash','DONE','lf-exacto-v1','{}'::jsonb,now(),now())
                """, execId, fixture.problemId(), revisionId, fixture.fingerprint());
        jdbc.update("""
                INSERT INTO execution_case(problem_id,execution_id,test_id,attempt_id,position,result)
                VALUES (?,?,?,gen_random_uuid(),0,?::jsonb)
                """, fixture.problemId(), execId, fixture.testId(), "{\"outcome\":\"" + outcome + "\"}");
        return execId;
    }

    private UUID startSession(int problemId, boolean review) {
        return learning.startSession(currentGeneration(),
                new Learning.StartSession(problemId, "objetivo sintético", 25, review)).id();
    }

    private Learning.Session closeSession(UUID sessionId, boolean autonomous, String code) {
        return learning.endSession(sessionId, currentGeneration(),
                new Learning.EndSession(REFLECTION, autonomous, false, code, Language.JAVA));
    }

    private Scenario witnessScenario(Fixture fixture, boolean review, boolean autonomous, String outcome) {
        UUID sessionId = startSession(fixture.problemId(), review);
        UUID runRevision = createRevision(fixture.problemId(), CODE);
        UUID runId = execute(fixture, runRevision, outcome);
        UUID attemptId = jdbc.queryForObject(
                "SELECT attempt_id FROM execution_case WHERE execution_id=?", UUID.class, runId);
        var closed = closeSession(sessionId, autonomous, CODE);
        return new Scenario(fixture, sessionId, closed, runId, attemptId);
    }

    private List<Learning.LearningObservation> observations(int problemId) {
        return learning.learningObservations(problemId);
    }

    @Test
    void capturesIncludedAutonomousObservationFrozenAtClose() {
        var fixture = reviewedFixture(601001, "a".repeat(64));
        var scenario = witnessScenario(fixture, false, true, "MATCH");

        var rows = observations(fixture.problemId());
        assertThat(rows).hasSize(1);
        var row = rows.getFirst();
        assertThat(row.sessionId()).isEqualTo(scenario.sessionId());
        assertThat(row.problemId()).isEqualTo(fixture.problemId());
        assertThat(row.revisionId()).isEqualTo(scenario.closed().revisionId());
        assertThat(row.language()).isEqualTo(Language.JAVA);
        assertThat(row.startedAt()).isEqualTo(scenario.closed().startedAt());
        assertThat(row.finishedAt()).isEqualTo(scenario.closed().finishedAt());
        assertThat(row.review()).isFalse();
        assertThat(row.autonomous()).isTrue();
        assertThat(row.reflectionLength()).isEqualTo(REFLECTION.strip().length());
        assertThat(row.decision()).isEqualTo("INCLUDED");
        assertThat(row.category()).isEqualTo("AUTONOMOUS_SOLVED");
        assertThat(row.reasons()).containsExactly("ok");
        assertThat(row.concept()).isEqualTo("Bucles");
        assertThat(row.classificationStatus()).isEqualTo("REVIEWED");
        assertThat(row.classificationSourceVersion()).isEqualTo(fixture.fingerprint());
        assertThat(row.classificationVersion()).hasSize(64);
        assertThat(row.reviewedSource()).isEqualTo(fixture.fingerprint());
        assertThat(row.policyVersion()).isEqualTo("oportunidades-v1");
        assertThat(row.evidence()).hasSize(1);
        var witness = row.evidence().get(0);
        assertThat(witness.path("executionId").asText()).isEqualTo(scenario.runId().toString());
        assertThat(witness.path("attemptId").asText()).isEqualTo(scenario.attemptId().toString());
        assertThat(witness.path("testId").asText()).isEqualTo(fixture.testId().toString());
        assertThat(witness.path("outcome").asText()).isEqualTo("MATCH");
        assertThat(witness.fieldNames()).toIterable().containsExactlyInAnyOrder(
                "executionId", "attemptId", "testId", "outcome");
        // Modo sombra: el dashboard vigente no cambia.
        assertThat(learning.dashboard().ruleVersion()).isEqualTo("pedagogia-v1");
    }

    @Test
    void capturesAssistedAndReviewCategories() {
        var assisted = reviewedFixture(601002, "b".repeat(64));
        witnessScenario(assisted, false, false, "MATCH");
        assertThat(observations(assisted.problemId())).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("INCLUDED");
            assertThat(row.category()).isEqualTo("ASSISTED_SOLVED");
            assertThat(row.reasons()).containsExactly("ok");
        });

        var review = reviewedFixture(601003, "c".repeat(64));
        witnessScenario(review, true, true, "MATCH");
        assertThat(observations(review.problemId())).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("INCLUDED");
            assertThat(row.category()).isEqualTo("REVIEW");
            assertThat(row.reasons()).containsExactly("ok", "sesion_repaso");
            assertThat(row.review()).isTrue();
        });
    }

    @Test
    void doubleSequentialCloseKeepsSingleObservation() {
        var fixture = reviewedFixture(601004, "d".repeat(64));
        var scenario = witnessScenario(fixture, false, true, "MATCH");
        var first = observations(fixture.problemId()).getFirst();

        var again = closeSession(scenario.sessionId(), true, CODE);

        assertThat(again.finishedAt()).isEqualTo(scenario.closed().finishedAt());
        assertThat(observations(fixture.problemId())).containsExactly(first);
    }

    @Test
    void concurrentCloseKeepsSingleObservationWithoutExceptions() throws Exception {
        var fixture = reviewedFixture(601005, "e".repeat(64));
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID runRevision = createRevision(fixture.problemId(), CODE);
        execute(fixture, runRevision, "MATCH");

        var executor = Executors.newFixedThreadPool(2);
        var ready = new CountDownLatch(2);
        var go = new CountDownLatch(1);
        var futures = new ArrayList<java.util.concurrent.Future<Learning.Session>>();
        try {
            for (int i = 0; i < 2; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    go.await(10, TimeUnit.SECONDS);
                    return closeSession(sessionId, true, CODE);
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            for (var future : futures) {
                assertThat(future.get(30, TimeUnit.SECONDS).finishedAt()).isNotNull();
            }
        } finally {
            executor.shutdownNow();
        }
        assertThat(observations(fixture.problemId())).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM learning_observation WHERE session_id=?",
                Integer.class, sessionId)).isOne();
    }

    @Test
    void sessionWithoutRevisionIsExcludedWithoutInventedConcept() {
        var fixture = reviewedFixture(601006, "1".repeat(64));
        UUID sessionId = startSession(fixture.problemId(), false);

        closeSession(sessionId, false, null);

        assertThat(observations(fixture.problemId())).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("EXCLUDED");
            assertThat(row.category()).isEqualTo("INSUFFICIENT_EVIDENCE");
            assertThat(row.reasons()).containsExactly("sin_revision");
            assertThat(row.revisionId()).isNull();
            assertThat(row.language()).isNull();
            assertThat(row.concept()).isNull();
            assertThat(row.classificationStatus()).isEqualTo("REVIEWED");
            assertThat(row.evidence()).isEmpty();
        });
    }

    @Test
    void onlyDifferentRunIsExcludedWithoutEligibleWitness() {
        var fixture = reviewedFixture(601007, "2".repeat(64));
        witnessScenario(fixture, false, true, "DIFFERENT");

        assertThat(observations(fixture.problemId())).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("EXCLUDED");
            assertThat(row.category()).isEqualTo("INSUFFICIENT_EVIDENCE");
            assertThat(row.reasons()).containsExactly("sin_testigo_elegible");
            assertThat(row.concept()).isNull();
            assertThat(row.evidence()).isEmpty();
        });
    }

    @Test
    void provisionalClassificationIsExcludedWithoutConcept() {
        var fixture = fixture(601008, "3".repeat(64), null, null,
                "{\"concepts\":[],\"categories\":[],\"estimate\":{\"level\":1,\"concepts\":[\"Bucles\"]}}");
        witnessScenario(fixture, false, true, "MATCH");

        assertThat(observations(fixture.problemId())).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("EXCLUDED");
            assertThat(row.reasons()).containsExactly("clasificacion_provisional");
            assertThat(row.classificationStatus()).isEqualTo("PROVISIONAL");
            assertThat(row.classificationVersion()).isNull();
            assertThat(row.concept()).isNull();
            assertThat(row.evidence()).hasSize(1);
        });
    }

    @Test
    void staleClassificationIsExcludedWithoutConcept() {
        String other = "f".repeat(64);
        var fixture = fixture(601009, "4".repeat(64),
                "{\"level\":1,\"concepts\":[\"Bucles\"]}", other, null);
        witnessScenario(fixture, false, true, "MATCH");

        assertThat(observations(fixture.problemId())).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("EXCLUDED");
            assertThat(row.reasons()).containsExactly("clasificacion_obsoleta");
            assertThat(row.classificationStatus()).isEqualTo("STALE");
            assertThat(row.reviewedSource()).isEqualTo(other);
            assertThat(row.concept()).isNull();
        });
    }

    @Test
    void classificationChangeAfterCloseDoesNotAlterObservation() {
        var fixture = reviewedFixture(601010, "5".repeat(64));
        witnessScenario(fixture, false, true, "MATCH");
        var before = observations(fixture.problemId());

        jdbc.update("""
                UPDATE problem SET pedagogy='{"level":2,"concepts":["Arrays"]}'::jsonb,
                    reviewed_source=repeat('9',64) WHERE id=?
                """, fixture.problemId());

        assertThat(observations(fixture.problemId())).isEqualTo(before);
        assertThat(observations(fixture.problemId()).getFirst().concept()).isEqualTo("Bucles");
    }

    @Test
    void reconstructionOrderIsDeterministicWithFinishedAtTie() {
        var fixture = reviewedFixture(601011, "6".repeat(64));
        witnessScenario(fixture, false, true, "MATCH");
        witnessScenario(fixture, false, false, "MATCH");
        assertThat(observations(fixture.problemId())).hasSize(2);

        jdbc.update("""
                UPDATE learning_observation
                SET started_at=timestamptz '2026-01-01 00:00:00+00' - interval '1 hour',
                    finished_at=timestamptz '2026-01-01 00:00:00+00'
                WHERE problem_id=?
                """, fixture.problemId());
        jdbc.update("""
                UPDATE practice_session
                SET started_at=timestamptz '2026-01-01 00:00:00+00' - interval '1 hour',
                    finished_at=timestamptz '2026-01-01 00:00:00+00'
                WHERE problem_id=?
                """, fixture.problemId());

        var rows = observations(fixture.problemId());
        var expected = rows.stream().map(Learning.LearningObservation::sessionId)
                .sorted((a, b) -> a.toString().compareTo(b.toString())).toList();
        assertThat(rows.stream().map(Learning.LearningObservation::sessionId).toList()).containsExactlyElementsOf(expected);
        assertThat(learning.learningObservations(null)).isEqualTo(rows);
    }

    @Test
    void historicalClosedSessionHasNoFabricatedObservation() {
        var fixture = reviewedFixture(601012, "7".repeat(64));
        UUID sessionId = jdbc.queryForObject("""
                INSERT INTO practice_session(problem_id,goal,minutes,review,reflection,autonomous,started_at,finished_at)
                VALUES (?,'',25,false,? ,true,now()-interval '2 hours',now()-interval '1 hour')
                RETURNING id
                """, UUID.class, fixture.problemId(), REFLECTION);

        var returned = closeSession(sessionId, true, CODE);

        assertThat(returned.id()).isEqualTo(sessionId);
        assertThat(returned.finishedAt()).isEqualTo(jdbc.queryForObject(
                "SELECT finished_at FROM practice_session WHERE id=?", OffsetDateTime.class, sessionId));
        assertThat(observations(fixture.problemId())).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM learning_observation", Integer.class)).isZero();
    }

    @Test
    void backupV3RoundTripReconstructsIdentically() {
        var fixture = reviewedFixture(601013, "8".repeat(64));
        witnessScenario(fixture, false, true, "MATCH");
        var before = observations(fixture.problemId());

        var exported = backup.export();
        var copy = (com.fasterxml.jackson.databind.node.ObjectNode) exported.deepCopy();
        copy.put("version", 3);
        ((com.fasterxml.jackson.databind.node.ObjectNode) copy.path("tables")).remove("elo_anchor");
        ((com.fasterxml.jackson.databind.node.ObjectNode) copy.path("tables")).remove("adaptive_decision");
        ((com.fasterxml.jackson.databind.node.ObjectNode) copy.path("tables")).remove("adaptive_choice");
        assertThat(copy.path("version").asInt()).isEqualTo(3);
        assertThat(copy.path("tables").path("learning_observation")).hasSize(1);

        var empty = backup.delete(currentGeneration(), "BORRAR");
        assertThat(observations(fixture.problemId())).isEmpty();
        backup.restore(empty.generation(), copy);

        assertThat(observations(fixture.problemId())).isEqualTo(before);
    }

    @Test
    void backupV2RestoresWithZeroObservationsAndOperationalApp() {
        var fixture = reviewedFixture(601014, "9".repeat(64));
        witnessScenario(fixture, false, true, "MATCH");
        assertThat(observations(fixture.problemId())).hasSize(1);

        var copy = (ObjectNode) backup.export().deepCopy();
        copy.put("version", 2);
        ((ObjectNode) copy.path("tables")).remove("learning_observation");
        ((ObjectNode) copy.path("tables")).remove("adaptive_decision");
        ((ObjectNode) copy.path("tables")).remove("adaptive_choice");
        ((ObjectNode) copy.path("tables")).remove("elo_anchor");

        var empty = backup.delete(currentGeneration(), "BORRAR");
        backup.restore(empty.generation(), copy);

        assertThat(observations(fixture.problemId())).isEmpty();
        assertThat(learning.dashboard().ruleVersion()).isEqualTo("pedagogia-v1");
    }
}
