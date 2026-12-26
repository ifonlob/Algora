package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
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
    private static Db dbWrapper;
    private static Practice practice;
    private static Learning learning;
    private static Backup backup;
    private static MockMvc mvc;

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
        dbWrapper = new Db(jdbc, json, transactionTemplate);
        practice = new Practice(dbWrapper);
        learning = new Learning(dbWrapper, new Catalog(dbWrapper, practice), practice);
        backup = new Backup(dbWrapper, learning);
        mvc = MockMvcBuilders.standaloneSetup(new WorkspaceApi(new Catalog(dbWrapper, practice), practice,
                null, null, learning, null, null, null, null, null, null, null, null, null, null, null, null)).build();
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
    void startSessionFreezesReviewedSnapshotAndCaptureCopiesItDespiteReclassification() {
        // Astra G: la foto inicial se congela al ABRIR la sesión; reclasificar
        // durante la sesión cambia el cierre, pero no la foto de inicio y la
        // observación copia exactamente esa foto inicial.
        var fixture = reviewedFixture(601901, "b".repeat(64));
        UUID sessionId = startSession(fixture.problemId(), false);
        var atStart = jdbc.queryForMap("""
                SELECT start_level,start_concept,start_classification_version FROM practice_session WHERE id=?
                """, sessionId);
        String expectedStartVersion = new Catalog(dbWrapper, practice)
                .reviewedLevel(fixture.problemId()).version();
        assertThat(atStart.get("start_level")).isEqualTo(1);
        assertThat(atStart.get("start_concept")).isEqualTo("Bucles");
        assertThat(atStart.get("start_classification_version")).isEqualTo(expectedStartVersion);

        UUID runRevision = createRevision(fixture.problemId(), CODE);
        execute(fixture, runRevision, "MATCH");
        jdbc.update("UPDATE problem SET pedagogy='{\"level\":5,\"concepts\":[\"Grafos\"]}'::jsonb WHERE id=?",
                fixture.problemId());
        closeSession(sessionId, true, CODE);

        var captured = jdbc.queryForMap("""
                SELECT concept,classification_version,start_level,start_concept,start_classification_version
                FROM learning_observation WHERE session_id=?
                """, sessionId);
        assertThat(captured.get("concept")).isEqualTo("Grafos");
        assertThat(captured.get("classification_version"))
                .isNotEqualTo(captured.get("start_classification_version"));
        assertThat(captured.get("start_level")).isEqualTo(1);
        assertThat(captured.get("start_concept")).isEqualTo("Bucles");
        assertThat(captured.get("start_classification_version")).isEqualTo(expectedStartVersion);
    }

    @Test
    void startSessionWithoutReviewedClassificationFreezesNullsNeverProvisional() {
        // Sin revisión utilizable la foto inicial va íntegra a NULL: nunca la
        // estimación provisional vigente, que podría no haber existido al decidir.
        int problemId = 601902;
        String fingerprint = "c".repeat(64);
        jdbc.update("""
                INSERT INTO problem(id,title,personal_only,pedagogy,catalog_topics)
                VALUES (?, 'Reto sintético provisional', false, '{}'::jsonb,
                    '{"concepts":[],"categories":[],"estimate":{"level":2,"concepts":["Bucles"]}}'::jsonb)
                """, problemId);
        jdbc.update("""
                INSERT INTO problem_source(problem_id,fingerprint,current,metadata)
                VALUES (?, ?, true, '{}'::jsonb)
                """, problemId, fingerprint);

        UUID sessionId = startSession(problemId, false);
        var atStart = jdbc.queryForMap("""
                SELECT start_level,start_concept,start_classification_version FROM practice_session WHERE id=?
                """, sessionId);
        assertThat(atStart.get("start_level")).isNull();
        assertThat(atStart.get("start_concept")).isNull();
        assertThat(atStart.get("start_classification_version")).isNull();
    }

    @Test
    void startSessionWithDegeneratePrimaryConceptFreezesWholeTripletAsNull() {
        // P3(a): primario revisado degenerado (vacío) ⇒ la foto inicial es la
        // tripleta completa en NULL, nunca una foto parcial nivel+versión.
        var fixture = fixture(601903, "d".repeat(64), "{\"level\":1,\"concepts\":[\"\"]}",
                "d".repeat(64), null);
        UUID sessionId = startSession(fixture.problemId(), false);
        var atStart = jdbc.queryForMap("""
                SELECT start_level,start_concept,start_classification_version FROM practice_session WHERE id=?
                """, sessionId);
        assertThat(atStart.get("start_level")).isNull();
        assertThat(atStart.get("start_concept")).isNull();
        assertThat(atStart.get("start_classification_version")).isNull();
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
        assertThat(row.policyVersion()).isEqualTo("oportunidades-v2");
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
    void explicitBlankCodeAtCloseDoesNotRecoverSavedDraft() {
        var fixture = reviewedFixture(601050, "1".repeat(63) + "a");
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID runRevision = createRevision(fixture.problemId(), CODE);
        execute(fixture, runRevision, "MATCH");
        practice.save(fixture.problemId(), currentGeneration(),
                new Practice.SaveDraft(null, CODE, Language.JAVA));

        var closed = closeSession(sessionId, true, "");

        assertThat(closed.revisionId()).isNull();
        assertThat(observations(fixture.problemId())).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("EXCLUDED");
            assertThat(row.reasons()).containsExactly("sin_revision");
            assertThat(row.revisionId()).isNull();
            assertThat(row.evidence()).isEmpty();
        });
        assertThat(new BktShadow(dbWrapper).readState("Bucles").observations()).isZero();

        // Solo espacios equivale a vacío explícito: tampoco recupera el borrador.
        var blank = reviewedFixture(601068, "1".repeat(63) + "c");
        UUID blankSession = startSession(blank.problemId(), false);
        practice.save(blank.problemId(), currentGeneration(),
                new Practice.SaveDraft(null, CODE, Language.JAVA));
        assertThat(closeSession(blankSession, true, "   ").revisionId()).isNull();
        assertThat(observations(blank.problemId())).singleElement().satisfies(row ->
                assertThat(row.reasons()).containsExactly("sin_revision"));
    }

    @Test
    void omittedCodeAtCloseRecoversSavedDraft() {
        var fixture = reviewedFixture(601051, "1".repeat(63) + "b");
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID runRevision = createRevision(fixture.problemId(), CODE);
        execute(fixture, runRevision, "MATCH");
        practice.save(fixture.problemId(), currentGeneration(),
                new Practice.SaveDraft(null, CODE, Language.JAVA));

        var closed = closeSession(sessionId, true, null);

        assertThat(closed.revisionId()).isNotNull();
        assertThat(jdbc.queryForObject("SELECT code FROM revision WHERE id=?",
                String.class, closed.revisionId())).isEqualTo(CODE);
        assertThat(observations(fixture.problemId())).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("INCLUDED");
            assertThat(row.category()).isEqualTo("AUTONOMOUS_SOLVED");
            assertThat(row.revisionId()).isEqualTo(closed.revisionId());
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

    // Fase 1 (corrección A/B de AUDITORIA-ASTRA): sin doble de Practice. El
    // flujo real es hito A → AC declarado sobre A (con sessionId si procede)
    // → al cerrar con el código de A se crea una revisión de cierre nueva B
    // con igual código/lenguaje que A pero distinto UUID.
    private UUID milestone(Fixture fixture, String code) {
        return practice.milestone(fixture.problemId(), currentGeneration(),
                new Practice.Milestone(code, "Hito sintético", Language.JAVA)).id();
    }

    private Practice.Official declareViaApi(int problemId, UUID revisionId, Practice.Verdict verdict,
                                            UUID sessionId, UUID clientOperationId) {
        return declareViaApi(problemId, revisionId, verdict, sessionId, clientOperationId,
                "referencia sintética");
    }

    private Practice.Official declareViaApi(int problemId, UUID revisionId, Practice.Verdict verdict,
                                            UUID sessionId, UUID clientOperationId, String reference) {
        return practice.declare(problemId, currentGeneration(),
                new Practice.Declare(revisionId, verdict, java.time.LocalDate.now(java.time.ZoneOffset.UTC),
                        reference, clientOperationId, sessionId, null));
    }

    /** Fila legada (pre-V15): sin declared_at (NULL = desconocido) ni client_operation_id. */
    private UUID declareLegacyOfficial(int problemId, UUID revisionId, String verdict, UUID sessionId,
                                       java.time.LocalDate date) {
        return jdbc.queryForObject("""
                INSERT INTO official_result(problem_id,revision_id,verdict,submitted_on,reference,session_id)
                VALUES (?,?,?,?,?,?) RETURNING id
                """, UUID.class, problemId, revisionId, verdict, date, "referencia sintética", sessionId);
    }

    @Test
    void acDeclaredDuringFirstPauseIsPreservedButNotCountedAfterRetry() {
        var fixture = reviewedFixture(601099, "7".repeat(64));
        var generation = currentGeneration();
        UUID session = startSession(fixture.problemId(), false);
        UUID revision = milestone(fixture, CODE);
        UUID operation = UUID.randomUUID();
        learning.pauseSession(session, generation);
        var official = declareViaApi(fixture.problemId(), revision, Practice.Verdict.AC, session, operation);
        learning.resumeSession(session, generation);
        learning.pauseSession(session, generation);
        learning.resumeSession(session, generation);
        assertThat(declareViaApi(fixture.problemId(), revision, Practice.Verdict.AC, session, operation))
                .isEqualTo(official);
        closeSession(session, true, CODE);
        closeSession(session, true, CODE);
        assertThat(jdbc.queryForObject("SELECT id FROM official_result WHERE session_id=?", UUID.class, session))
                .isEqualTo(official.id());
        assertThat(observations(fixture.problemId())).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("EXCLUDED");
            assertThat(row.evidence()).isEmpty();
        });
    }

    @Test
    void officialAcWithoutLocalMatchIsIncludedWithOfficialWitnessAndCountsOnceInBkt() {
        var fixture = reviewedFixture(601052, "2".repeat(63) + "a");
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        execute(fixture, revisionA, "DIFFERENT");
        var official = declareViaApi(fixture.problemId(), revisionA, Practice.Verdict.AC,
                sessionId, UUID.randomUUID());

        var closed = closeSession(sessionId, true, CODE);
        assertThat(closed.revisionId()).isNotNull().isNotEqualTo(revisionA);

        assertThat(observations(fixture.problemId())).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("INCLUDED");
            assertThat(row.category()).isEqualTo("AUTONOMOUS_SOLVED");
            assertThat(row.autonomous()).isTrue();
            assertThat(row.policyVersion()).isEqualTo("oportunidades-v2");
            assertThat(row.revisionId()).isEqualTo(closed.revisionId());
            assertThat(row.evidence()).hasSize(1);
            var item = row.evidence().get(0);
            assertThat(item.path("officialId").asText()).isEqualTo(official.id().toString());
            assertThat(item.path("outcome").asText()).isEqualTo("AC");
            assertThat(item.has("attemptId")).isFalse();
            assertThat(item.has("executionId")).isFalse();
        });
        assertThat(new BktShadow(dbWrapper).readState("Bucles").observations()).isEqualTo(1);

        // Recierre idempotente: ni segunda oportunidad ni BKT duplicado.
        closeSession(sessionId, true, CODE);
        assertThat(observations(fixture.problemId())).hasSize(1);
        assertThat(new BktShadow(dbWrapper).readState("Bucles").observations()).isEqualTo(1);
    }

    @Test
    void localMatchPlusOfficialAcIsSingleOpportunityWithBothWitnesses() {
        var fixture = reviewedFixture(601053, "2".repeat(63) + "b");
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        UUID runId = execute(fixture, revisionA, "MATCH");
        UUID attemptId = jdbc.queryForObject(
                "SELECT attempt_id FROM execution_case WHERE execution_id=?", UUID.class, runId);
        var official = declareViaApi(fixture.problemId(), revisionA, Practice.Verdict.AC,
                sessionId, UUID.randomUUID());

        closeSession(sessionId, true, CODE);

        assertThat(observations(fixture.problemId())).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("INCLUDED");
            assertThat(row.evidence()).hasSize(1);
            var item = row.evidence().get(0);
            assertThat(item.path("executionId").asText()).isEqualTo(runId.toString());
            assertThat(item.path("attemptId").asText()).isEqualTo(attemptId.toString());
            assertThat(item.path("officialId").asText()).isEqualTo(official.id().toString());
        });
        assertThat(new BktShadow(dbWrapper).readState("Bucles").observations()).isEqualTo(1);
    }

    @Test
    void assistedSessionWithOfficialAcStaysAssisted() {
        var fixture = reviewedFixture(601054, "2".repeat(63) + "c");
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        declareViaApi(fixture.problemId(), revisionA, Practice.Verdict.AC, sessionId, UUID.randomUUID());

        closeSession(sessionId, false, CODE);

        assertThat(observations(fixture.problemId())).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("INCLUDED");
            assertThat(row.category()).isEqualTo("ASSISTED_SOLVED");
            assertThat(row.autonomous()).isFalse();
        });
    }

    @Test
    void officialAcWithoutSessionLinkDoesNotCountEvenWhenClosingTextMatches() {
        var fixture = reviewedFixture(601055, "2".repeat(63) + "d");
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        // AC sobre A sin vincular la sesión: no se deduce por igualdad de texto.
        declareViaApi(fixture.problemId(), revisionA, Practice.Verdict.AC, null, UUID.randomUUID());

        closeSession(sessionId, true, CODE);

        assertThat(observations(fixture.problemId())).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("EXCLUDED");
            assertThat(row.reasons()).containsExactly("sin_testigo_elegible");
            assertThat(row.evidence()).isEmpty();
        });
        assertThat(new BktShadow(dbWrapper).readState("Bucles").observations()).isZero();
    }

    // Issue #108: confirmar el AC por la API (como hace JudgeActions con la
    // sesión vinculada) debe cerrar la sesión en la misma operación y
    // capturar una única oportunidad: sin cierre manual posterior no hay
    // BKT/Elo y el reto sigue abierto en el Inicio.
    @Test
    void confirmingAcThroughApiClosesLinkedSessionAndCapturesExactlyOnce() throws Exception {
        var fixture = reviewedFixture(601201, "6".repeat(64));
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        UUID operation = UUID.randomUUID();
        String body = """
                {"revisionId":"%s","verdict":"AC","date":"%s","reference":"Confirmación manual desde el editor",\
                "clientOperationId":"%s","sessionId":"%s"}
                """.formatted(revisionA, java.time.LocalDate.now(java.time.ZoneOffset.UTC), operation, sessionId);

        var result = mvc.perform(post("/api/v1/problems/{id}/official", fixture.problemId())
                        .header(Api.WORKSPACE, currentGeneration())
                        .contentType("application/json").content(body))
                .andExpect(status().isCreated())
                .andReturn();
        String officialId = new ObjectMapper().readTree(result.getResponse().getContentAsString()).path("id").asText();

        // La sesión queda cerrada y ya no es la activa del dashboard.
        assertThat(jdbc.queryForObject("SELECT finished_at IS NOT NULL FROM practice_session WHERE id=?",
                Boolean.class, sessionId)).isTrue();
        assertThat(learning.dashboard().active()).isNull();
        // Una sola observación INCLUDED con el testigo oficial.
        assertThat(observations(fixture.problemId())).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("INCLUDED");
            assertThat(row.category()).isEqualTo("ASSISTED_SOLVED");
            assertThat(row.autonomous()).isFalse();
            assertThat(row.evidence()).hasSize(1);
            assertThat(row.evidence().get(0).path("officialId").asText()).isEqualTo(officialId);
            assertThat(row.evidence().get(0).path("outcome").asText()).isEqualTo("AC");
        });
        // BKT y Elo se actualizan exactamente una vez.
        assertThat(new BktShadow(dbWrapper).readState("Bucles").observations()).isEqualTo(1);
        assertThat(new EloShadow(dbWrapper, new Catalog(dbWrapper, practice)).shadow().counts().applied()).isOne();

        // Reintento idempotente con la misma operación: misma fila, sin duplicar
        // oficial, observación ni actualizaciones adaptativas.
        mvc.perform(post("/api/v1/problems/{id}/official", fixture.problemId())
                        .header(Api.WORKSPACE, currentGeneration())
                        .contentType("application/json").content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(officialId));
        mvc.perform(post("/api/v1/problems/{id}/official", fixture.problemId())
                        .param("includeClose", "true").header(Api.WORKSPACE, currentGeneration())
                        .contentType("application/json").content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.official.id").value(officialId))
                .andExpect(jsonPath("$.fresh").value(false))
                .andExpect(jsonPath("$.closedSessionId").isEmpty())
                .andExpect(jsonPath("$.closeReason").value("REPLAY"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result WHERE problem_id=?",
                Integer.class, fixture.problemId())).isOne();
        assertThat(observations(fixture.problemId())).hasSize(1);
        assertThat(new BktShadow(dbWrapper).readState("Bucles").observations()).isEqualTo(1);
        assertThat(new EloShadow(dbWrapper, new Catalog(dbWrapper, practice)).shadow().counts().applied()).isOne();
    }

    // #108 (recuperación): un AC vinculado registrado cuando confirmar aún no
    // cerraba la sesión deja la sesión abierta; la recuperación la cierra una
    // sola vez con la revisión aceptada y es idempotente.
    @Test
    void recoveryClosesOpenSessionWithPreviouslyDeclaredAcExactlyOnce() {
        var fixture = reviewedFixture(601202, "6".repeat(63) + "a");
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        // Alta directa (comportamiento histórico): registrada pero sin cierre.
        declareViaApi(fixture.problemId(), revisionA, Practice.Verdict.AC, sessionId, UUID.randomUUID());
        assertThat(learning.dashboard().active()).isNotNull();

        assertThat(learning.recoverConfirmedAcSessions(currentGeneration())).containsExactly(sessionId);
        assertThat(jdbc.queryForObject("SELECT finished_at IS NOT NULL FROM practice_session WHERE id=?",
                Boolean.class, sessionId)).isTrue();
        assertThat(observations(fixture.problemId())).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("INCLUDED");
            assertThat(row.category()).isEqualTo("ASSISTED_SOLVED");
        });
        assertThat(new BktShadow(dbWrapper).readState("Bucles").observations()).isEqualTo(1);

        assertThat(learning.recoverConfirmedAcSessions(currentGeneration())).isEmpty();
        assertThat(observations(fixture.problemId())).hasSize(1);
        assertThat(new BktShadow(dbWrapper).readState("Bucles").observations()).isEqualTo(1);
        assertThat(new EloShadow(dbWrapper, new Catalog(dbWrapper, practice)).shadow().counts().applied()).isOne();
    }

    // #108: un AC declarado durante una pausa se conserva pero no cierra ni
    // cuenta tras reanudar (semántica de pausas intacta).
    @Test
    void acDeclaredDuringPauseThroughApiDoesNotCloseSession() throws Exception {
        var fixture = reviewedFixture(601203, "6".repeat(63) + "b");
        var generation = currentGeneration();
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        learning.pauseSession(sessionId, generation);
        String body = """
                {"revisionId":"%s","verdict":"AC","date":"%s","reference":"Confirmación manual desde el editor",\
                "clientOperationId":"%s","sessionId":"%s"}
                """.formatted(revisionA, java.time.LocalDate.now(java.time.ZoneOffset.UTC),
                UUID.randomUUID(), sessionId);
        mvc.perform(post("/api/v1/problems/{id}/official", fixture.problemId())
                        .param("includeClose", "true").header(Api.WORKSPACE, generation)
                        .contentType("application/json").content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.fresh").value(true))
                .andExpect(jsonPath("$.closedSessionId").isEmpty())
                .andExpect(jsonPath("$.closeReason").value("PAUSED"));
        assertThat(jdbc.queryForObject("SELECT finished_at IS NULL AND paused_at IS NOT NULL FROM practice_session WHERE id=?",
                Boolean.class, sessionId)).isTrue();

        learning.resumeSession(sessionId, generation);
        closeSession(sessionId, true, CODE);
        assertThat(observations(fixture.problemId())).singleElement().satisfies(row ->
                assertThat(row.decision()).isEqualTo("EXCLUDED"));
        assertThat(new BktShadow(dbWrapper).readState("Bucles").observations()).isZero();
    }

    // Certificación #108: dos confirmaciones concurrentes con operaciones
    // distintas sobre la misma sesión cerrada por la primera no duplican
    // observación ni efectos BKT/Elo (la segunda encuentra la sesión cerrada).
    @Test
    void concurrentApiConfirmsCloseLinkedSessionExactlyOnce() throws Exception {
        var fixture = reviewedFixture(601301, "7".repeat(63) + "a");
        var generation = currentGeneration();
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        var requests = List.of(
                new Practice.Declare(revisionA, Practice.Verdict.AC, java.time.LocalDate.now(java.time.ZoneOffset.UTC),
                        "referencia sintética", UUID.randomUUID(), sessionId, null),
                new Practice.Declare(revisionA, Practice.Verdict.AC, java.time.LocalDate.now(java.time.ZoneOffset.UTC),
                        "referencia sintética", UUID.randomUUID(), sessionId, null));
        var executor = Executors.newFixedThreadPool(2);
        var ready = new CountDownLatch(2);
        var go = new CountDownLatch(1);
        var futures = new ArrayList<java.util.concurrent.Future<Practice.Official>>();
        try {
            for (var request : requests) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    go.await(10, TimeUnit.SECONDS);
                    return learning.declareOfficial(fixture.problemId(), generation, request);
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            futures.get(0).get(30, TimeUnit.SECONDS);
            futures.get(1).get(30, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result WHERE problem_id=?",
                Integer.class, fixture.problemId())).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT finished_at IS NOT NULL FROM practice_session WHERE id=?",
                Boolean.class, sessionId)).isTrue();
        assertThat(observations(fixture.problemId())).hasSize(1);
        assertThat(new BktShadow(dbWrapper).readState("Bucles").observations()).isEqualTo(1);
        assertThat(new EloShadow(dbWrapper, new Catalog(dbWrapper, practice)).shadow().counts().applied()).isOne();
    }

    // Certificación #108: si el cierre falla a mitad de la operación, el alta
    // del AC se revierte con él (atomicidad): ni oficial ni observación.
    @Test
    void failureDuringLinkedCloseRollsBackOfficialAndCapture() {
        var fixture = reviewedFixture(601302, "7".repeat(63) + "b");
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        jdbc.update("""
                CREATE OR REPLACE FUNCTION fallo_cierre_ac() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN RAISE EXCEPTION 'fallo inducido de certificacion'; END; $$
                """);
        jdbc.update("""
                CREATE TRIGGER fallo_cierre_ac BEFORE UPDATE OF reflection ON practice_session
                FOR EACH ROW WHEN (NEW.reflection = '__fallo_inducido__')
                EXECUTE FUNCTION fallo_cierre_ac()
                """);
        try {
            String body = """
                    {"revisionId":"%s","verdict":"AC","date":"%s","reference":"Confirmación manual desde el editor",\
                    "clientOperationId":"%s","sessionId":"%s","reflection":"__fallo_inducido__",\
                    "autonomous":false,"scheduleReview":false}
                    """.formatted(revisionA, java.time.LocalDate.now(java.time.ZoneOffset.UTC),
                    UUID.randomUUID(), sessionId);
            try {
                mvc.perform(post("/api/v1/problems/{id}/official", fixture.problemId())
                        .header(Api.WORKSPACE, currentGeneration())
                        .contentType("application/json").content(body));
            } catch (Exception expected) {
                // Sin advice en el MockMvc autónomo, el fallo puede propagarse.
            }
            assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result WHERE problem_id=?",
                    Integer.class, fixture.problemId())).isZero();
            assertThat(jdbc.queryForObject("SELECT finished_at IS NULL FROM practice_session WHERE id=?",
                    Boolean.class, sessionId)).isTrue();
            assertThat(observations(fixture.problemId())).isEmpty();
        } finally {
            jdbc.update("DROP TRIGGER IF EXISTS fallo_cierre_ac ON practice_session");
            jdbc.update("DROP FUNCTION IF EXISTS fallo_cierre_ac()");
        }
    }

    // Certificación #108: una sesión de otro reto se rechaza sin efectos.
    @Test
    void apiAcWithForeignSessionIsRejectedWithoutEffects() throws Exception {
        var fixture = reviewedFixture(601303, "7".repeat(63) + "c");
        var other = reviewedFixture(601304, "7".repeat(63) + "d");
        UUID revisionA = milestone(fixture, CODE);
        UUID foreignSession = jdbc.queryForObject("""
                INSERT INTO practice_session(problem_id,goal,minutes,review,finished_at)
                VALUES (?,'ajena',25,false,now()) RETURNING id
                """, UUID.class, other.problemId());
        String body = """
                {"revisionId":"%s","verdict":"AC","date":"%s","reference":"Confirmación manual desde el editor",\
                "clientOperationId":"%s","sessionId":"%s"}
                """.formatted(revisionA, java.time.LocalDate.now(java.time.ZoneOffset.UTC),
                UUID.randomUUID(), foreignSession);
        // Sin @ControllerAdvice en el MockMvc autónomo, el rechazo de la API
        // (400 en la instancia real) se propaga como la propia excepción.
        assertThatThrownBy(() -> mvc.perform(post("/api/v1/problems/{id}/official", fixture.problemId())
                        .header(Api.WORKSPACE, currentGeneration())
                        .contentType("application/json").content(body)))
                .isInstanceOfSatisfying(jakarta.servlet.ServletException.class, error ->
                        assertThat(error.getCause()).isInstanceOfSatisfying(Api.class,
                                api -> assertThat(api.status).isEqualTo(400)));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result WHERE problem_id=?",
                Integer.class, fixture.problemId())).isZero();
    }

    // Certificación #108: un AC tardío sobre una sesión cerrada se registra,
    // pero no cierra la sesión siguiente ni reescribe la observación EXCLUDED.
    @Test
    void lateApiAcDoesNotCloseNextSessionOrRewriteObservation() throws Exception {
        var fixture = reviewedFixture(601305, "7".repeat(63) + "e");
        UUID first = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        closeSession(first, true, CODE);
        UUID second = startSession(fixture.problemId(), false);
        String body = """
                {"revisionId":"%s","verdict":"AC","date":"%s","reference":"Confirmación manual desde el editor",\
                "clientOperationId":"%s","sessionId":"%s"}
                """.formatted(revisionA, java.time.LocalDate.now(java.time.ZoneOffset.UTC),
                UUID.randomUUID(), first);
        mvc.perform(post("/api/v1/problems/{id}/official", fixture.problemId())
                        .header(Api.WORKSPACE, currentGeneration())
                        .contentType("application/json").content(body))
                .andExpect(status().isCreated());
        assertThat(learning.dashboard().active().id()).isEqualTo(second);
        assertThat(observations(fixture.problemId())).singleElement().satisfies(row -> {
            assertThat(row.sessionId()).isEqualTo(first);
            assertThat(row.decision()).isEqualTo("EXCLUDED");
        });
        closeSession(second, true, CODE);
        assertThat(observations(fixture.problemId())).hasSize(2)
                .allSatisfy(row -> assertThat(row.decision()).isEqualTo("EXCLUDED"));
        assertThat(new BktShadow(dbWrapper).readState("Bucles").observations()).isZero();
        assertThat(new EloShadow(dbWrapper, new Catalog(dbWrapper, practice)).shadow().counts().applied()).isZero();
    }

    // Certificación #108: un borrador posterior distinto no cambia el código
    // de cierre: es el exacto enviado y aceptado por el juez.
    @Test
    void modifiedDraftDoesNotChangeClosingRevisionCode() throws Exception {
        var fixture = reviewedFixture(601306, "7".repeat(63) + "f");
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        practice.save(fixture.problemId(), currentGeneration(),
                new Practice.SaveDraft(null, "// borrador posterior distinto", Language.JAVA));
        String body = """
                {"revisionId":"%s","verdict":"AC","date":"%s","reference":"Confirmación manual desde el editor",\
                "clientOperationId":"%s","sessionId":"%s"}
                """.formatted(revisionA, java.time.LocalDate.now(java.time.ZoneOffset.UTC),
                UUID.randomUUID(), sessionId);
        mvc.perform(post("/api/v1/problems/{id}/official", fixture.problemId())
                        .header(Api.WORKSPACE, currentGeneration())
                        .contentType("application/json").content(body))
                .andExpect(status().isCreated());
        String closingCode = jdbc.queryForObject("""
                SELECT r.code FROM practice_session s JOIN revision r ON r.id=s.revision_id WHERE s.id=?
                """, String.class, sessionId);
        assertThat(closingCode).isEqualTo(CODE);
        assertThat(observations(fixture.problemId())).singleElement().satisfies(row ->
                assertThat(row.decision()).isEqualTo("INCLUDED"));
    }

    // Certificación #108: en un repaso, el AC cierra sin valoración declarada:
    // FSRS no inventa estado y BKT/Elo ignoran la categoría REVIEW.
    @Test
    void reviewAcClosesWithoutRatingFsrsOrBktEloEffects() throws Exception {
        var fixture = reviewedFixture(601307, "8".repeat(63) + "a");
        UUID sessionId = startSession(fixture.problemId(), true);
        UUID revisionA = milestone(fixture, CODE);
        String body = """
                {"revisionId":"%s","verdict":"AC","date":"%s","reference":"Confirmación manual desde el editor",\
                "clientOperationId":"%s","sessionId":"%s"}
                """.formatted(revisionA, java.time.LocalDate.now(java.time.ZoneOffset.UTC),
                UUID.randomUUID(), sessionId);
        mvc.perform(post("/api/v1/problems/{id}/official", fixture.problemId())
                        .header(Api.WORKSPACE, currentGeneration())
                        .contentType("application/json").content(body))
                .andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("SELECT finished_at IS NOT NULL FROM practice_session WHERE id=?",
                Boolean.class, sessionId)).isTrue();
        assertThat(observations(fixture.problemId())).singleElement().satisfies(row ->
                assertThat(row.category()).isEqualTo("REVIEW"));
        assertThat(new BktShadow(dbWrapper).readState("Bucles").observations()).isZero();
        assertThat(new EloShadow(dbWrapper, new Catalog(dbWrapper, practice)).shadow().counts().applied()).isZero();
        assertThat(new FsrsShadow(dbWrapper).shadow(null, OffsetDateTime.now(java.time.ZoneOffset.UTC))
                .totalProblems()).isZero();
    }

    // Certificación #108: pedagogia-v1 intacta — un AC sin MATCH local, aunque
    // se declare autónomo con reflexión, no acredita aplicación autónoma en el
    // dashboard (evidenceSessions sigue exigiendo el testigo local).
    @Test
    void officialOnlyAcDoesNotFeedPedagogiaAutonomousEvidence() throws Exception {
        var fixture = reviewedFixture(601308, "8".repeat(63) + "b");
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        execute(fixture, revisionA, "DIFFERENT");
        String body = """
                {"revisionId":"%s","verdict":"AC","date":"%s","reference":"Confirmación manual desde el editor",\
                "clientOperationId":"%s","sessionId":"%s","reflection":"%s",\
                "autonomous":true,"scheduleReview":false}
                """.formatted(revisionA, java.time.LocalDate.now(java.time.ZoneOffset.UTC),
                UUID.randomUUID(), sessionId, REFLECTION);
        mvc.perform(post("/api/v1/problems/{id}/official", fixture.problemId())
                        .header(Api.WORKSPACE, currentGeneration())
                        .contentType("application/json").content(body))
                .andExpect(status().isCreated());
        assertThat(observations(fixture.problemId())).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("INCLUDED");
            assertThat(row.category()).isEqualTo("AUTONOMOUS_SOLVED");
        });
        assertThat(new BktShadow(dbWrapper).readState("Bucles").observations()).isEqualTo(1);
        var skill = learning.dashboard().skills().stream()
                .filter(s -> s.name().equals("Bucles")).findFirst().orElseThrow();
        assertThat(skill.autonomous()).doesNotContain(fixture.problemId());
    }

    @Test
    void officialAcForAnotherRevisionDoesNotCount() {
        var fixture = reviewedFixture(601056, "2".repeat(63) + "e");
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID otherRevision = createRevision(fixture.problemId(), "class Otra {}");
        declareViaApi(fixture.problemId(), otherRevision, Practice.Verdict.AC, null, UUID.randomUUID());

        closeSession(sessionId, true, CODE);

        assertThat(observations(fixture.problemId())).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("EXCLUDED");
            assertThat(row.reasons()).containsExactly("sin_testigo_elegible");
            assertThat(row.evidence()).isEmpty();
        });
        assertThat(new BktShadow(dbWrapper).readState("Bucles").observations()).isZero();
    }

    @Test
    void officialWaDoesNotCreateWitnessNorNegative() {
        var fixture = reviewedFixture(601057, "2".repeat(63) + "f");
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        declareViaApi(fixture.problemId(), revisionA, Practice.Verdict.WA, sessionId, UUID.randomUUID());

        closeSession(sessionId, true, CODE);

        assertThat(observations(fixture.problemId())).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("EXCLUDED");
            assertThat(row.category()).isEqualTo("INSUFFICIENT_EVIDENCE");
            assertThat(row.evidence()).isEmpty();
        });
        assertThat(new BktShadow(dbWrapper).readState("Bucles").observations()).isZero();
    }

    @Test
    void officialCeOnExactRevisionCreatesNeitherWitnessNorConceptualNegative() {
        var fixture = reviewedFixture(601058, "3".repeat(63) + "a");
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        declareViaApi(fixture.problemId(), revisionA, Practice.Verdict.CE, sessionId, UUID.randomUUID());

        closeSession(sessionId, true, CODE);

        assertThat(observations(fixture.problemId())).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("EXCLUDED");
            assertThat(row.category()).isEqualTo("INSUFFICIENT_EVIDENCE");
            assertThat(row.reasons()).containsExactly("sin_testigo_elegible");
            assertThat(row.evidence()).isEmpty();
            assertThat(row.concept()).isNull();
        });
        assertThat(new BktShadow(dbWrapper).readState("Bucles").observations()).isZero();
        assertThat(new EloShadow(dbWrapper, new Catalog(dbWrapper, practice)).shadow().counts().applied()).isZero();
    }

    @Test
    void officialAcSubmittedAfterClosingDateDoesNotCountAsWitness() {
        var fixture = reviewedFixture(601059, "3".repeat(63) + "b");
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        execute(fixture, revisionA, "DIFFERENT");
        // Legado (declared_at NULL) con fecha posterior al cierre UTC: no cuenta.
        declareLegacyOfficial(fixture.problemId(), revisionA, "AC", sessionId,
                java.time.LocalDate.now(java.time.ZoneOffset.UTC).plusDays(1));

        closeSession(sessionId, true, CODE);

        assertThat(observations(fixture.problemId())).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("EXCLUDED");
            assertThat(row.category()).isEqualTo("INSUFFICIENT_EVIDENCE");
            assertThat(row.reasons()).containsExactly("sin_testigo_elegible");
            assertThat(row.evidence()).isEmpty();
        });
        assertThat(new BktShadow(dbWrapper).readState("Bucles").observations()).isZero();
    }

    @Test
    void legacyOfficialAcWithoutDeclaredAtCountsWhenSubmittedOnOrBeforeClose() {
        var fixture = reviewedFixture(601060, "3".repeat(63) + "c");
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        UUID officialId = declareLegacyOfficial(fixture.problemId(), revisionA, "AC", sessionId,
                java.time.LocalDate.now(java.time.ZoneOffset.UTC));

        closeSession(sessionId, true, CODE);

        assertThat(observations(fixture.problemId())).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("INCLUDED");
            assertThat(row.category()).isEqualTo("AUTONOMOUS_SOLVED");
            assertThat(row.evidence().get(0).path("officialId").asText()).isEqualTo(officialId.toString());
        });
    }

    @Test
    void declareDtoAcceptsOldJsonWithoutNewFieldsAndNewJsonWithThem() throws Exception {
        // El ObjectMapper de la app (Spring Boot) trae el módulo JavaTime que
        // este mapper de test no registra por defecto.
        var mapper = new ObjectMapper()
                .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());
        UUID revisionId = UUID.randomUUID();
        var legacy = mapper.readValue("""
                {"revisionId":"%s","verdict":"AC","date":"2026-12-15","reference":"referencia sintética"}
                """.formatted(revisionId), Practice.Declare.class);
        assertThat(legacy.clientOperationId()).isNull();
        assertThat(legacy.sessionId()).isNull();
        assertThat(legacy.correctsId()).isNull();
        assertThat(legacy.reflection()).isNull();
        assertThat(legacy.autonomous()).isNull();
        assertThat(legacy.scheduleReview()).isNull();
        assertThat(legacy.revisionId()).isEqualTo(revisionId);

        UUID operation = UUID.randomUUID();
        UUID session = UUID.randomUUID();
        UUID corrects = UUID.randomUUID();
        var current = mapper.readValue("""
                {"revisionId":"%s","verdict":"WA","date":"2026-12-15","reference":"referencia sintética",
                 "clientOperationId":"%s","sessionId":"%s","correctsId":"%s"}
                """.formatted(revisionId, operation, session, corrects), Practice.Declare.class);
        assertThat(current.clientOperationId()).isEqualTo(operation);
        assertThat(current.sessionId()).isEqualTo(session);
        assertThat(current.correctsId()).isEqualTo(corrects);
        assertThat(current.reflection()).isNull();
        assertThat(current.autonomous()).isNull();
        assertThat(current.scheduleReview()).isNull();

        var closing = mapper.readValue("""
                {"revisionId":"%s","verdict":"AC","date":"2026-12-15","reference":"referencia sintética",
                 "reflection":"reflexión de cierre","autonomous":true,"scheduleReview":false}
                """.formatted(revisionId), Practice.Declare.class);
        assertThat(closing.reflection()).isEqualTo("reflexión de cierre");
        assertThat(closing.autonomous()).isTrue();
        assertThat(closing.scheduleReview()).isFalse();
    }

    @Test
    void declareRetryWithSameClientOperationReturnsSameRowOnce() {
        var fixture = reviewedFixture(601061, "3".repeat(63) + "d");
        UUID revisionA = milestone(fixture, CODE);
        UUID clientOperation = UUID.randomUUID();

        var first = declareViaApi(fixture.problemId(), revisionA, Practice.Verdict.AC, null, clientOperation);
        var retry = declareViaApi(fixture.problemId(), revisionA, Practice.Verdict.AC, null, clientOperation);

        assertThat(retry.id()).isEqualTo(first.id());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result WHERE problem_id=? AND client_operation_id=?",
                Integer.class, fixture.problemId(), clientOperation)).isOne();
    }

    @Test
    void concurrentDeclareRetryWithSameClientOperationReturnsSameRowOnce() throws Exception {
        var fixture = reviewedFixture(601062, "3".repeat(63) + "e");
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        UUID clientOperation = UUID.randomUUID();
        UUID generation = currentGeneration();
        var request = new Practice.Declare(revisionA, Practice.Verdict.AC,
                java.time.LocalDate.now(java.time.ZoneOffset.UTC), "referencia sintética",
                clientOperation, sessionId, null);

        var executor = Executors.newFixedThreadPool(2);
        var ready = new CountDownLatch(2);
        var go = new CountDownLatch(1);
        var futures = new ArrayList<java.util.concurrent.Future<Practice.Official>>();
        try {
            for (int i = 0; i < 2; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    go.await(10, TimeUnit.SECONDS);
                    return practice.declare(fixture.problemId(), generation, request);
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            var first = futures.get(0).get(30, TimeUnit.SECONDS);
            var second = futures.get(1).get(30, TimeUnit.SECONDS);
            assertThat(second.id()).isEqualTo(first.id());
        } finally {
            executor.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result WHERE problem_id=? AND client_operation_id=?",
                Integer.class, fixture.problemId(), clientOperation)).isOne();
    }

    @Test
    void declareSameClientOperationWithDifferentPayloadConflicts() {
        var fixture = reviewedFixture(601063, "3".repeat(63) + "f");
        UUID revisionA = milestone(fixture, CODE);
        UUID clientOperation = UUID.randomUUID();
        declareViaApi(fixture.problemId(), revisionA, Practice.Verdict.AC, null, clientOperation);

        assertThatThrownBy(() -> declareViaApi(fixture.problemId(), revisionA, Practice.Verdict.AC,
                null, clientOperation, "otra referencia"))
                .isInstanceOfSatisfying(Api.class, error -> assertThat(error.status).isEqualTo(409));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result WHERE client_operation_id=?",
                Integer.class, clientOperation)).isOne();
    }

    @Test
    void declareRejectsSessionOrCorrectionFromAnotherProblem() {
        var fixture = reviewedFixture(601064, "4".repeat(63) + "a");
        var other = reviewedFixture(601065, "4".repeat(63) + "b");
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        UUID otherRevision = milestone(other, CODE);
        UUID otherSession = jdbc.queryForObject("""
                INSERT INTO practice_session(problem_id,goal,minutes,review,finished_at)
                VALUES (?,'ajena',25,false,now()) RETURNING id
                """, UUID.class, other.problemId());
        var otherOfficial = declareViaApi(other.problemId(), otherRevision, Practice.Verdict.AC,
                null, UUID.randomUUID());

        assertThatThrownBy(() -> declareViaApi(fixture.problemId(), revisionA, Practice.Verdict.AC,
                otherSession, UUID.randomUUID()))
                .isInstanceOf(Api.class);
        assertThatThrownBy(() -> declareViaApi(fixture.problemId(), revisionA, Practice.Verdict.AC,
                UUID.randomUUID(), UUID.randomUUID()))
                .isInstanceOf(Api.class);
        assertThatThrownBy(() -> practice.declare(fixture.problemId(), currentGeneration(),
                new Practice.Declare(revisionA, Practice.Verdict.AC,
                        java.time.LocalDate.now(java.time.ZoneOffset.UTC), "referencia sintética",
                        UUID.randomUUID(), sessionId, otherOfficial.id())))
                .isInstanceOf(Api.class);

        // Corrección del mismo reto: válida y trazable.
        var original = declareViaApi(fixture.problemId(), revisionA, Practice.Verdict.WA,
                null, UUID.randomUUID());
        var correction = practice.declare(fixture.problemId(), currentGeneration(),
                new Practice.Declare(revisionA, Practice.Verdict.AC,
                        java.time.LocalDate.now(java.time.ZoneOffset.UTC), "referencia sintética",
                        UUID.randomUUID(), sessionId, original.id()));
        assertThat(jdbc.queryForObject("SELECT corrects_id FROM official_result WHERE id=?",
                UUID.class, correction.id())).isEqualTo(original.id());
    }

    @Test
    void lateOfficialAcAfterCloseDoesNotRewriteObservation() {
        var fixture = reviewedFixture(601066, "4".repeat(63) + "c");
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);

        var closed = closeSession(sessionId, true, CODE);
        var before = observations(fixture.problemId());
        assertThat(before).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("EXCLUDED");
            assertThat(row.reasons()).containsExactly("sin_testigo_elegible");
        });

        var late = declareViaApi(fixture.problemId(), revisionA, Practice.Verdict.AC,
                sessionId, UUID.randomUUID());
        jdbc.update("""
                UPDATE official_result SET declared_at=(SELECT finished_at FROM practice_session WHERE id=?)
                    + interval '1 minute' WHERE id=?
                """, sessionId, late.id());
        closeSession(sessionId, true, CODE);

        assertThat(closed.revisionId()).isNotNull();
        assertThat(observations(fixture.problemId())).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result WHERE id=?",
                Integer.class, late.id())).isOne();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"created_at", "finished_at", "declared_at"})
    void restoreRollsBackWhenOneOfTwoWitnessesFallsWithinAPause(String field) {
        var fixture = reviewedFixture(601098, "8".repeat(64));
        var generation = currentGeneration();
        UUID session = startSession(fixture.problemId(), false);
        UUID revision = milestone(fixture, CODE);
        var first = learning.pauseSession(session, generation).pausedAt();
        learning.resumeSession(session, generation);
        execute(fixture, revision, "MATCH");
        var second = learning.pauseSession(session, generation).pausedAt();
        learning.resumeSession(session, generation);
        var official = declareViaApi(fixture.problemId(), revision, Practice.Verdict.AC, session, UUID.randomUUID());
        closeSession(session, true, CODE);
        var copy = backup.export();
        var witness = (ObjectNode) copy.at("/tables/learning_observation/0/evidence/0");
        assertThat(witness.hasNonNull("attemptId")).isTrue();
        assertThat(witness.path("officialId").asText()).isEqualTo(official.id().toString());
        // El identificador redundante no es obligatorio: resolver por el intento.
        witness.remove("executionId");
        var invalid = copy.deepCopy();
        String table = field.equals("declared_at") ? "official_result" : "execution";
        ((ObjectNode) invalid.at("/tables/" + table + "/0")).put(field,
                (field.equals("created_at") ? first : second).toString());
        var empty = backup.delete(generation, "BORRAR");
        assertThatThrownBy(() -> backup.restore(empty.generation(), invalid))
                .isInstanceOfSatisfying(Api.class, e -> {
                    assertThat(e.status).isEqualTo(400);
                    assertThat(e.code).isEqualTo("entrada_invalida");
                });
        assertThat(currentGeneration()).isEqualTo(empty.generation());
        assertThat(observations(fixture.problemId())).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM practice_session", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM execution", Integer.class)).isZero();

        if (field.equals("declared_at")) {
            ((ObjectNode) copy.at("/tables/official_result/0")).putNull("declared_at");
        }
        backup.restore(empty.generation(), copy);
        assertThat(observations(fixture.problemId())).singleElement()
                .satisfies(row -> assertThat(row.decision()).isEqualTo("INCLUDED"));
        assertThat(jdbc.queryForObject("SELECT declared_at IS NULL FROM official_result WHERE id=?",
                Boolean.class, official.id())).isEqualTo(field.equals("declared_at"));
    }

    @Test
    void backupRoundTripKeepsOfficialEvidenceWithoutFormatChange() {
        var fixture = reviewedFixture(601067, "4".repeat(63) + "d");
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        UUID clientOperation = UUID.randomUUID();
        var official = declareViaApi(fixture.problemId(), revisionA, Practice.Verdict.AC,
                sessionId, clientOperation);
        closeSession(sessionId, true, CODE);
        var before = observations(fixture.problemId());
        assertThat(before).singleElement().satisfies(row ->
                assertThat(row.evidence().get(0).path("officialId").asText())
                        .isEqualTo(official.id().toString()));

        var exported = backup.export();
        assertThat(exported.path("tables").path("learning_observation").get(0).path("evidence").get(0)
                .path("officialId").asText()).isEqualTo(official.id().toString());
        var copiedOfficial = exported.path("tables").path("official_result").get(0);
        assertThat(copiedOfficial.path("client_operation_id").asText()).isEqualTo(clientOperation.toString());
        assertThat(copiedOfficial.path("session_id").asText()).isEqualTo(sessionId.toString());
        assertThat(copiedOfficial.path("declared_at").isNull()).isFalse();

        var empty = backup.delete(currentGeneration(), "BORRAR");
        backup.restore(empty.generation(), exported);
        assertThat(observations(fixture.problemId())).isEqualTo(before);
    }

    @Test
    void backupRejectsCorrectsPointingToAnotherProblemOrItself() {
        var fixtureA = reviewedFixture(601070, "5".repeat(63) + "a");
        var fixtureB = reviewedFixture(601071, "5".repeat(63) + "b");
        var officialA = declareViaApi(fixtureA.problemId(), milestone(fixtureA, CODE), Practice.Verdict.AC,
                null, UUID.randomUUID()).id();
        var officialB = declareViaApi(fixtureB.problemId(), milestone(fixtureB, CODE), Practice.Verdict.AC,
                null, UUID.randomUUID()).id();
        var exported = backup.export();

        for (String target : List.of(officialB.toString(), officialA.toString())) {
            var mutated = exported.deepCopy();
            for (var row : mutated.path("tables").path("official_result")) {
                if (row.path("id").asText().equals(officialA.toString())) {
                    ((ObjectNode) row).put("corrects_id", target);
                }
            }
            var empty = backup.delete(currentGeneration(), "BORRAR");
            org.assertj.core.api.Assertions.assertThatThrownBy(
                    () -> backup.restore(empty.generation(), mutated))
                    .isInstanceOf(es.retolab.Api.class);
            // El rechazo es previo a escribir: la copia íntegra sí restaura después.
            backup.restore(empty.generation(), exported.deepCopy());
            backup.delete(currentGeneration(), "BORRAR");
        }
    }

    private static MockMvc mvcWithAdvice() {
        return MockMvcBuilders.standaloneSetup(new WorkspaceApi(new Catalog(dbWrapper, practice), practice,
                        null, null, learning, null, null, null, null, null, null, null, null, null, null, null, null))
                .setControllerAdvice(new ApiErrors()).build();
    }

    // T01a (A-P1-1): barrera determinista PG con trigger BEFORE INSERT retenido por
    // una tercera conexión. Ambas peticiones con igual clientOperationId deben
    // devolver 201 con el mismo id oficial, una observación y un ancla, cero 500.
    @Test
    void concurrentIdenticalClientOperationIdReturns201WithSameOfficialAndZero500() throws Exception {
        var fixture = reviewedFixture(601401, "8".repeat(63) + "a");
        UUID generation = currentGeneration();
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        UUID clientOp = UUID.randomUUID();
        long lockKey = 987654321L;
        var apiMvc = mvcWithAdvice();
        String body = """
                {"revisionId":"%s","verdict":"AC","date":"%s","reference":"Confirmación concurrente sintética",\
                "clientOperationId":"%s","sessionId":"%s","reflection":"%s","autonomous":false,"scheduleReview":false}
                """.formatted(revisionA, java.time.LocalDate.now(java.time.ZoneOffset.UTC),
                clientOp, sessionId, REFLECTION);

        jdbc.update("""
                CREATE OR REPLACE FUNCTION esperar_barrera_ac() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.client_operation_id = '%s'::uuid THEN
                        PERFORM pg_advisory_xact_lock(%d);
                    END IF;
                    RETURN NEW;
                END; $$;
                """.formatted(clientOp, lockKey));
        jdbc.update("""
                CREATE TRIGGER esperar_barrera_ac BEFORE INSERT ON official_result
                FOR EACH ROW EXECUTE FUNCTION esperar_barrera_ac()
                """);

        var ds = jdbc.getDataSource();
        var executor = Executors.newFixedThreadPool(2);
        try (var holder = ds.getConnection()) {
            holder.setAutoCommit(false);
            try (var st = holder.createStatement()) {
                st.execute("SELECT pg_advisory_lock(" + lockKey + ")");
            }
            var f1 = executor.submit(() -> apiMvc.perform(post("/api/v1/problems/{id}/official", fixture.problemId())
                    .header(Api.WORKSPACE, generation).contentType("application/json").content(body)).andReturn());
            var f2 = executor.submit(() -> apiMvc.perform(post("/api/v1/problems/{id}/official", fixture.problemId())
                    .header(Api.WORKSPACE, generation).contentType("application/json").content(body)).andReturn());

            long deadline = System.currentTimeMillis() + 10_000;
            while (System.currentTimeMillis() < deadline) {
                Integer waiting = jdbc.queryForObject("""
                        SELECT count(*) FROM pg_locks
                        WHERE locktype='advisory' AND NOT granted AND objid=%d
                        """.formatted(lockKey), Integer.class);
                if (waiting != null && waiting >= 2) break;
                Thread.sleep(25);
            }
            try (var st = holder.createStatement()) {
                st.execute("SELECT pg_advisory_unlock(" + lockKey + ")");
            }
            holder.commit();

            var r1 = f1.get(30, TimeUnit.SECONDS).getResponse();
            var r2 = f2.get(30, TimeUnit.SECONDS).getResponse();
            assertThat(r1.getStatus()).as("first response body: %s", r1.getContentAsString()).isEqualTo(201);
            assertThat(r2.getStatus()).as("second response body: %s", r2.getContentAsString()).isEqualTo(201);
            assertThat(json.readTree(r1.getContentAsString()).path("id").asText())
                    .isEqualTo(json.readTree(r2.getContentAsString()).path("id").asText());
        } finally {
            executor.shutdownNow();
            jdbc.update("DROP TRIGGER IF EXISTS esperar_barrera_ac ON official_result");
            jdbc.update("DROP FUNCTION IF EXISTS esperar_barrera_ac()");
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result WHERE problem_id=?",
                Integer.class, fixture.problemId())).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM revision WHERE problem_id=? AND name='Cierre de sesión'",
                Integer.class, fixture.problemId())).isOne();
        assertThat(observations(fixture.problemId())).hasSize(1);
        assertThat(new BktShadow(dbWrapper).readState("Bucles").observations()).isOne();
        assertThat(new EloShadow(dbWrapper, new Catalog(dbWrapper, practice)).shadow().counts().applied()).isOne();
    }

    // T01b (A-P1-1): ráfaga de 32 llamadas concurrentes con pool limitado e igual
    // clientOperationId; cero errores 500 y un único efecto persistido.
    @Test
    void burstOf32IdenticalClientOperationIdsReturnsSameOfficialWithoutErrors() throws Exception {
        var fixture = reviewedFixture(601402, "8".repeat(63) + "b");
        UUID generation = currentGeneration();
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        UUID clientOp = UUID.randomUUID();
        var request = new Practice.Declare(revisionA, Practice.Verdict.AC,
                java.time.LocalDate.now(java.time.ZoneOffset.UTC), "Ráfaga 32", clientOp, sessionId, null,
                REFLECTION, false, false);
        var executor = Executors.newFixedThreadPool(8);
        var start = new CountDownLatch(1);
        var futures = new ArrayList<java.util.concurrent.Future<Practice.Official>>();
        try {
            for (int i = 0; i < 32; i++) {
                futures.add(executor.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return learning.declareOfficial(fixture.problemId(), generation, request);
                }));
            }
            start.countDown();
            var ids = new ArrayList<UUID>();
            for (var f : futures) ids.add(f.get(30, TimeUnit.SECONDS).id());
            assertThat(ids).hasSize(32).containsOnly(ids.getFirst());
        } finally {
            executor.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result WHERE problem_id=?",
                Integer.class, fixture.problemId())).isOne();
        assertThat(observations(fixture.problemId())).hasSize(1);
        assertThat(new EloShadow(dbWrapper, new Catalog(dbWrapper, practice)).shadow().counts().applied()).isOne();
    }

    // T02 (A+1): idempotencia completa de campos de cierre; cambiar reflection,
    // autonomous, scheduleReview o cualquier campo base con el mismo clientOperationId
    // debe devolver 409 conflicto; omitir (null) y predeterminados ("", false, false) son equivalentes.
    @Test
    void sameClientOperationIdRejectsDivergentClosingAndBaseFieldsAndEquatesDefaults() throws Exception {
        var fixture = reviewedFixture(601403, "8".repeat(63) + "c");
        UUID generation = currentGeneration();
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        UUID revisionB = milestone(fixture, CODE + " // b");
        var today = java.time.LocalDate.now(java.time.ZoneOffset.UTC);
        UUID clientOp = UUID.randomUUID();
        var apiMvc = mvcWithAdvice();

        // Alta inicial con campos de cierre omitidos (null).
        String initial = """
                {"revisionId":"%s","verdict":"AC","date":"%s","reference":"Confirmación manual",\
                "clientOperationId":"%s","sessionId":"%s"}
                """.formatted(revisionA, today, clientOp, sessionId);
        var created = apiMvc.perform(post("/api/v1/problems/{id}/official", fixture.problemId())
                        .header(Api.WORKSPACE, generation).contentType("application/json").content(initial))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String officialId = json.readTree(created).path("id").asText();

        // Equivalencia entre null y predeterminados ("", false, false).
        String defaultsRetry = """
                {"revisionId":"%s","verdict":"AC","date":"%s","reference":"Confirmación manual",\
                "clientOperationId":"%s","sessionId":"%s","reflection":"","autonomous":false,"scheduleReview":false}
                """.formatted(revisionA, today, clientOp, sessionId);
        var retryRes = apiMvc.perform(post("/api/v1/problems/{id}/official", fixture.problemId())
                        .header(Api.WORKSPACE, generation).contentType("application/json").content(defaultsRetry))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(retryRes).path("id").asText()).isEqualTo(officialId);

        // Divergencias en cada campo de cierre y base deben devolver 409 conflicto.
        var divergent = List.of(
                new Practice.Declare(revisionA, Practice.Verdict.AC, today, "Confirmación manual",
                        clientOp, sessionId, null, "reflexión distinta", false, false),
                new Practice.Declare(revisionA, Practice.Verdict.AC, today, "Confirmación manual",
                        clientOp, sessionId, null, "", true, false),
                new Practice.Declare(revisionA, Practice.Verdict.AC, today, "Confirmación manual",
                        clientOp, sessionId, null, "", false, true),
                new Practice.Declare(revisionA, Practice.Verdict.WA, today, "Confirmación manual",
                        clientOp, sessionId, null, "", false, false),
                new Practice.Declare(revisionB, Practice.Verdict.AC, today, "Confirmación manual",
                        clientOp, sessionId, null, "", false, false),
                new Practice.Declare(revisionA, Practice.Verdict.AC, today.minusDays(1), "Confirmación manual",
                        clientOp, sessionId, null, "", false, false),
                new Practice.Declare(revisionA, Practice.Verdict.AC, today, "Otra referencia",
                        clientOp, sessionId, null, "", false, false),
                new Practice.Declare(revisionA, Practice.Verdict.AC, today, "Confirmación manual",
                        clientOp, null, null, "", false, false),
                new Practice.Declare(revisionA, Practice.Verdict.AC, today, "Confirmación manual",
                        clientOp, sessionId, UUID.fromString(officialId), "", false, false)
        );
        for (var req : divergent) {
            assertThatThrownBy(() -> learning.declareOfficial(fixture.problemId(), generation, req))
                    .as("Expected 409 for divergent request: %s", req)
                    .isInstanceOfSatisfying(Api.class, api -> assertThat(api.status).isEqualTo(409));
        }

        // Fallo inducido tras insertar revierte también la huella en memoria.
        UUID rollbackOp = UUID.randomUUID();
        UUID session2 = startSession(fixture.problemId(), false);
        jdbc.update("""
                CREATE OR REPLACE FUNCTION fallo_huella_ac() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN RAISE EXCEPTION 'fallo inducido huella'; END; $$
                """);
        jdbc.update("""
                CREATE TRIGGER fallo_huella_ac BEFORE UPDATE OF reflection ON practice_session
                FOR EACH ROW WHEN (NEW.reflection = '__fallo_huella__')
                EXECUTE FUNCTION fallo_huella_ac()
                """);
        try {
            var failing = new Practice.Declare(revisionA, Practice.Verdict.AC, today, "Fallo",
                    rollbackOp, session2, null, "__fallo_huella__", false, false);
            assertThatThrownBy(() -> learning.declareOfficial(fixture.problemId(), generation, failing))
                    .isInstanceOf(RuntimeException.class);
        } finally {
            jdbc.update("DROP TRIGGER IF EXISTS fallo_huella_ac ON practice_session");
            jdbc.update("DROP FUNCTION IF EXISTS fallo_huella_ac()");
        }
        var afterRollback = new Practice.Declare(revisionA, Practice.Verdict.AC, today, "Tras rollback",
                rollbackOp, session2, null, "otra reflexión válida", true, false);
        assertThat(learning.declareOfficial(fixture.problemId(), generation, afterRollback).reference())
                .isEqualTo("Tras rollback");

        // clientOperationId nulo mantiene inserción libre.
        var free1 = learning.declareOfficial(fixture.problemId(), generation,
                new Practice.Declare(revisionA, Practice.Verdict.AC, today, "Libre", null, null, null));
        var free2 = learning.declareOfficial(fixture.problemId(), generation,
                new Practice.Declare(revisionA, Practice.Verdict.AC, today, "Libre", null, null, null));
        assertThat(free1.id()).isNotEqualTo(free2.id());
    }

    // T03 (A+2): la recuperación administrativa no debe cerrar una sesión reanudada
    // cuyo AC vinculado fue declarado durante una pausa previa; sí recupera un AC
    // posterior activo o legado sin pausa bloqueante.
    @Test
    void recoveryExcludesAcDeclaredDuringPreviousPauseButRecoversEligibleAc() {
        var fixture = reviewedFixture(601404, "8".repeat(63) + "d");
        UUID generation = currentGeneration();
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);

        learning.pauseSession(sessionId, generation);
        declareViaApi(fixture.problemId(), revisionA, Practice.Verdict.AC, sessionId, UUID.randomUUID());
        learning.resumeSession(sessionId, generation);

        assertThat(learning.recoverConfirmedAcSessions(generation)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT finished_at IS NULL FROM practice_session WHERE id=?",
                Boolean.class, sessionId)).isTrue();
        assertThat(observations(fixture.problemId())).isEmpty();
        assertThat(new BktShadow(dbWrapper).readState("Bucles").observations()).isZero();
        assertThat(new EloShadow(dbWrapper, new Catalog(dbWrapper, practice)).shadow().counts().applied()).isZero();

        // Varias pausas: un AC posterior declarado con la sesión activa sí se recupera una vez.
        learning.pauseSession(sessionId, generation);
        learning.resumeSession(sessionId, generation);
        UUID eligibleAc = declareViaApi(fixture.problemId(), revisionA, Practice.Verdict.AC, sessionId, UUID.randomUUID()).id();
        assertThat(learning.recoverConfirmedAcSessions(generation)).containsExactly(sessionId);
        assertThat(learning.recoverConfirmedAcSessions(generation)).isEmpty();
        assertThat(observations(fixture.problemId())).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("INCLUDED");
            assertThat(row.evidence().get(0).path("officialId").asText()).isEqualTo(eligibleAc.toString());
        });
        assertThat(new BktShadow(dbWrapper).readState("Bucles").observations()).isOne();

        // Caso legado (declared_at NULL) sin pausa bloqueante sí se recupera una vez.
        UUID legacySession = startSession(fixture.problemId(), false);
        UUID legacyAc = jdbc.queryForObject("""
                INSERT INTO official_result(problem_id,revision_id,verdict,submitted_on,reference,declared_at,session_id)
                VALUES (?,?, 'AC', CURRENT_DATE, 'Legado pre-V15', NULL, ?) RETURNING id
                """, UUID.class, fixture.problemId(), revisionA, legacySession);
        assertThat(legacyAc).isNotNull();
        assertThat(learning.recoverConfirmedAcSessions(generation)).containsExactly(legacySession);
        assertThat(learning.recoverConfirmedAcSessions(generation)).isEmpty();
    }

    // A+1 (Astra 9fa2c26): segunda instancia de Practice (reinicio / otra JVM)
    // y ciclo exportar → borrar → restaurar deben seguir devolviendo 409 ante
    // un reintento con distinto cierre para el mismo clientOperationId.
    @Test
    void divergentRetryAfterRestartOrRestoreReturns409() {
        var fixture = reviewedFixture(601405, "9".repeat(63) + "a");
        UUID generation = currentGeneration();
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        var today = java.time.LocalDate.now(java.time.ZoneOffset.UTC);
        UUID clientOp = UUID.randomUUID();
        var original = new Practice.Declare(revisionA, Practice.Verdict.AC, today, "Idempotencia durable",
                clientOp, sessionId, null, "reflexión original", false, false);
        var created = learning.declareOfficial(fixture.problemId(), generation, original);

        // Segunda instancia (simula reinicio de JVM / segunda JVM con la misma BD).
        var restartedPractice = new Practice(dbWrapper);
        var restartedLearning = new Learning(dbWrapper, new Catalog(dbWrapper, restartedPractice), restartedPractice);
        var divergent = new Practice.Declare(revisionA, Practice.Verdict.AC, today, "Idempotencia durable",
                clientOp, sessionId, null, "reflexión distinta", false, false);
        var divergentAuto = new Practice.Declare(revisionA, Practice.Verdict.AC, today, "Idempotencia durable",
                clientOp, sessionId, null, "reflexión original", true, false);
        var divergentSched = new Practice.Declare(revisionA, Practice.Verdict.AC, today, "Idempotencia durable",
                clientOp, sessionId, null, "reflexión original", false, true);

        assertThat(restartedLearning.declareOfficial(fixture.problemId(), generation, original).id())
                .isEqualTo(created.id());
        for (var req : List.of(divergent, divergentAuto, divergentSched)) {
            assertThatThrownBy(() -> restartedLearning.declareOfficial(fixture.problemId(), generation, req))
                    .as("Expected 409 after restart for: %s", req)
                    .isInstanceOfSatisfying(Api.class, api -> assertThat(api.status).isEqualTo(409));
        }

        // Exportar → borrar → restaurar v5 (generación nueva, IDs conservados).
        var exported = backup.export();
        var empty = backup.delete(generation, "BORRAR");
        var restored = backup.restore(empty.generation(), exported);
        assertThat(restored.generation()).isNotEqualTo(generation);
        assertThat(restartedLearning.declareOfficial(fixture.problemId(), restored.generation(), original).id())
                .isEqualTo(created.id());
        for (var req : List.of(divergent, divergentAuto, divergentSched)) {
            assertThatThrownBy(() -> restartedLearning.declareOfficial(fixture.problemId(), restored.generation(), req))
                    .as("Expected 409 after restore for: %s", req)
                    .isInstanceOfSatisfying(Api.class, api -> assertThat(api.status).isEqualTo(409));
        }
    }

    // A+2 (Astra 9fa2c26): contraejemplo sin trigger ni fechas fabricadas.
    // Sesión pausada retenida con FOR UPDATE; en cola PUT resume y POST AC;
    // al liberar con COMMIT, el AC queda en paused_periods y NO debe cerrar.
    @Test
    void directAcQueuedBehindResumeOnLockedPausedSessionDoesNotCloseSession() throws Exception {
        var fixture = reviewedFixture(601406, "9".repeat(63) + "b");
        UUID generation = currentGeneration();
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        learning.pauseSession(sessionId, generation);
        var today = java.time.LocalDate.now(java.time.ZoneOffset.UTC);
        var request = new Practice.Declare(revisionA, Practice.Verdict.AC, today, "AC concurrente en pausa",
                UUID.randomUUID(), sessionId, null, REFLECTION, false, false);

        var ds = jdbc.getDataSource();
        var executor = Executors.newFixedThreadPool(2);
        try (var holder = ds.getConnection()) {
            holder.setAutoCommit(false);
            try (var st = holder.createStatement()) {
                st.execute("SELECT id FROM practice_session WHERE id='" + sessionId + "' FOR UPDATE");
            }
            var resumeFuture = executor.submit(() -> learning.resumeSession(sessionId, generation));
            waitForLockWaiters("FROM practice_session WHERE id=", 1);
            var declareFuture = executor.submit(() -> learning.declareOfficial(fixture.problemId(), generation, request));
            // Espera a que el POST de AC también esté bloqueado en la fila de sesión
            // o, si el INSERT ya corrió y quedó esperando en lockSession, también en espera.
            waitForTotalActiveWaiters(2);
            holder.commit();

            resumeFuture.get(30, TimeUnit.SECONDS);
            declareFuture.get(30, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }

        Boolean inPause = jdbc.queryForObject("""
                SELECT (s.paused_periods @> o.declared_at) IS TRUE
                FROM practice_session s JOIN official_result o ON o.session_id=s.id
                WHERE s.id=?
                """, Boolean.class, sessionId);
        assertThat(inPause).isTrue();
        assertThat(jdbc.queryForObject("SELECT finished_at IS NULL FROM practice_session WHERE id=?",
                Boolean.class, sessionId)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM revision WHERE problem_id=? AND name='Cierre de sesión'",
                Integer.class, fixture.problemId())).isZero();
        assertThat(observations(fixture.problemId())).isEmpty();
        assertThat(new EloShadow(dbWrapper, new Catalog(dbWrapper, practice)).shadow().counts().applied()).isZero();
    }

    // A+2 (Astra 9fa2c26): INSERT retenido con trigger hasta después de reanudar.
    @Test
    void directAcInsertHeldAcrossResumeDoesNotCloseSession() throws Exception {
        var fixture = reviewedFixture(601407, "9".repeat(63) + "c");
        UUID generation = currentGeneration();
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        UUID clientOp = UUID.randomUUID();
        long lockKey = 987654322L;
        learning.pauseSession(sessionId, generation);

        jdbc.update("""
                CREATE OR REPLACE FUNCTION retener_ac_pausa() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.client_operation_id = '%s'::uuid THEN
                        PERFORM pg_advisory_xact_lock(%d);
                    END IF;
                    RETURN NEW;
                END; $$;
                """.formatted(clientOp, lockKey));
        jdbc.update("""
                CREATE TRIGGER retener_ac_pausa BEFORE INSERT ON official_result
                FOR EACH ROW EXECUTE FUNCTION retener_ac_pausa()
                """);

        var ds = jdbc.getDataSource();
        var executor = Executors.newFixedThreadPool(1);
        try (var holder = ds.getConnection()) {
            holder.setAutoCommit(false);
            try (var st = holder.createStatement()) {
                st.execute("SELECT pg_advisory_lock(" + lockKey + ")");
            }
            var declareFuture = executor.submit(() -> learning.declareOfficial(fixture.problemId(), generation,
                    new Practice.Declare(revisionA, Practice.Verdict.AC,
                            java.time.LocalDate.now(java.time.ZoneOffset.UTC), "AC retenido en pausa",
                            clientOp, sessionId, null, REFLECTION, false, false)));
            waitForAdvisoryWaiters(lockKey, 1);
            // La pausa avanza y se cierra mientras el INSERT del AC sigue retenido.
            learning.resumeSession(sessionId, generation);
            try (var st = holder.createStatement()) {
                st.execute("SELECT pg_advisory_unlock(" + lockKey + ")");
            }
            holder.commit();
            declareFuture.get(30, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
            jdbc.update("DROP TRIGGER IF EXISTS retener_ac_pausa ON official_result");
            jdbc.update("DROP FUNCTION IF EXISTS retener_ac_pausa()");
        }

        assertThat(jdbc.queryForObject("SELECT finished_at IS NULL FROM practice_session WHERE id=?",
                Boolean.class, sessionId)).isTrue();
        assertThat(observations(fixture.problemId())).isEmpty();
        assertThat(new EloShadow(dbWrapper, new Catalog(dbWrapper, practice)).shadow().counts().applied()).isZero();
    }

    // P3-3 (Astra 9fa2c26): U+001C (blanco para Java String.isBlank(), no para
    // POSIX [[:space:]]) en un AC anterior NO debe ocultar un AC posterior válido.
    @Test
    void recoverySkipsU001CBlankRevisionAndSelectsNextValidAc() {
        var fixture = reviewedFixture(601408, "9".repeat(63) + "d");
        UUID generation = currentGeneration();
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID blankRev = milestone(fixture, "\u001c");
        UUID validRev = milestone(fixture, "// valido");

        declareViaApi(fixture.problemId(), blankRev, Practice.Verdict.AC, sessionId, UUID.randomUUID());
        UUID validAc = declareViaApi(fixture.problemId(), validRev, Practice.Verdict.AC, sessionId, UUID.randomUUID()).id();

        assertThat(learning.recoverConfirmedAcSessions(generation)).containsExactly(sessionId);
        assertThat(observations(fixture.problemId())).singleElement().satisfies(row -> {
            assertThat(row.decision()).isEqualTo("INCLUDED");
            assertThat(row.evidence().get(0).path("officialId").asText()).isEqualTo(validAc.toString());
        });
        assertThat(learning.recoverConfirmedAcSessions(generation)).isEmpty();
    }

    // A+2 (Astra 9fa2c26): cronología anómala en copia (antes de started_at,
    // declared_at futuro o legado con submitted_on futuro) no debe cerrar la sesión.
    @Test
    void recoveryRejectsAnomalousChronologyFromRestoredOfficialRows() {
        var fixture = reviewedFixture(601409, "9".repeat(63) + "e");
        UUID generation = currentGeneration();
        UUID revisionA = milestone(fixture, CODE);

        UUID beforeStart = startSession(fixture.problemId(), false);
        jdbc.update("""
                INSERT INTO official_result(problem_id,revision_id,verdict,submitted_on,reference,declared_at,session_id)
                VALUES (?,?,'AC',CURRENT_DATE,'Antes del inicio',
                    (SELECT started_at - interval '5 minutes' FROM practice_session WHERE id=?),?)
                """, fixture.problemId(), revisionA, beforeStart, beforeStart);
        assertThat(learning.recoverConfirmedAcSessions(generation)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT finished_at IS NULL FROM practice_session WHERE id=?",
                Boolean.class, beforeStart)).isTrue();
        jdbc.update("UPDATE practice_session SET finished_at=started_at+interval '1 second' WHERE id=?", beforeStart);

        UUID futureDeclared = startSession(fixture.problemId(), false);
        jdbc.update("""
                INSERT INTO official_result(problem_id,revision_id,verdict,submitted_on,reference,declared_at,session_id)
                VALUES (?,?,'AC',CURRENT_DATE,'Futuro',statement_timestamp() + interval '1 hour',?)
                """, fixture.problemId(), revisionA, futureDeclared);
        assertThat(learning.recoverConfirmedAcSessions(generation)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT finished_at IS NULL FROM practice_session WHERE id=?",
                Boolean.class, futureDeclared)).isTrue();
        jdbc.update("UPDATE practice_session SET finished_at=started_at+interval '1 second' WHERE id=?", futureDeclared);

        UUID futureLegacy = startSession(fixture.problemId(), false);
        jdbc.update("""
                INSERT INTO official_result(problem_id,revision_id,verdict,submitted_on,reference,declared_at,session_id)
                VALUES (?,?,'AC',CURRENT_DATE + 2,'Legado futuro',NULL,?)
                """, fixture.problemId(), revisionA, futureLegacy);
        assertThat(learning.recoverConfirmedAcSessions(generation)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT finished_at IS NULL FROM practice_session WHERE id=?",
                Boolean.class, futureLegacy)).isTrue();
    }

    private void waitForLockWaiters(String queryFragment, int expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            Integer waiting = jdbc.queryForObject("""
                    SELECT count(*) FROM pg_stat_activity
                    WHERE wait_event_type='Lock' AND query LIKE ?
                    """, Integer.class, "%" + queryFragment + "%");
            if (waiting != null && waiting >= expected) return;
            Thread.sleep(20);
        }
        throw new AssertionError("No aparecieron " + expected + " esperas para " + queryFragment);
    }

    private void waitForTotalActiveWaiters(int expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            Integer waiting = jdbc.queryForObject("""
                    SELECT count(*) FROM pg_stat_activity
                    WHERE datname=current_database() AND wait_event_type='Lock'
                    """, Integer.class);
            if (waiting != null && waiting >= expected) return;
            Thread.sleep(20);
        }
        // Si el INSERT no se bloquea hasta después de que el lock holder suelte,
        // damos un pequeño margen para garantizar que la transacción de declareOfficial entró.
        Thread.sleep(150);
    }

    private void waitForAdvisoryWaiters(long lockKey, int expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            Integer waiting = jdbc.queryForObject("""
                    SELECT count(*) FROM pg_locks
                    WHERE locktype='advisory' AND NOT granted AND objid=?
                    """, Integer.class, lockKey);
            if (waiting != null && waiting >= expected) return;
            Thread.sleep(20);
        }
        throw new AssertionError("No aparecieron " + expected + " esperas advisory para " + lockKey);
    }

    // A+1 (V19): ráfaga de 16 peticiones alternando dos reflexiones, privacidad
    // de close_fingerprint_v1, política estricta para legado sin huella, fallo
    // diferido al commit y validación de copias v1–v5 / huellas mal formadas.
    @Test
    void v19DurableCloseFingerprintCoversAlternatingBurstLegacyPrivacyAndBackups() throws Exception {
        var fixture = reviewedFixture(601410, "a".repeat(63) + "1");
        UUID generation = currentGeneration();
        UUID sessionId = startSession(fixture.problemId(), false);
        UUID revisionA = milestone(fixture, CODE);
        var today = java.time.LocalDate.now(java.time.ZoneOffset.UTC);
        UUID opBurst = UUID.randomUUID();
        var apiMvc = mvcWithAdvice();

        // 16 peticiones concurrentes alternando dos reflexiones distintas.
        String bodyA = """
                {"revisionId":"%s","verdict":"AC","date":"%s","reference":"Alternancia",\
                "clientOperationId":"%s","sessionId":"%s","reflection":"reflexión A","autonomous":false,"scheduleReview":false}
                """.formatted(revisionA, today, opBurst, sessionId);
        String bodyB = """
                {"revisionId":"%s","verdict":"AC","date":"%s","reference":"Alternancia",\
                "clientOperationId":"%s","sessionId":"%s","reflection":"reflexión B","autonomous":false,"scheduleReview":false}
                """.formatted(revisionA, today, opBurst, sessionId);
        var executor = Executors.newFixedThreadPool(8);
        var start = new CountDownLatch(1);
        var futures = new ArrayList<java.util.concurrent.Future<Integer>>();
        try {
            for (int i = 0; i < 16; i++) {
                String payload = (i % 2 == 0) ? bodyA : bodyB;
                futures.add(executor.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return apiMvc.perform(post("/api/v1/problems/{id}/official", fixture.problemId())
                                    .header(Api.WORKSPACE, generation).contentType("application/json").content(payload))
                            .andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
            var statuses = new ArrayList<Integer>();
            for (var f : futures) statuses.add(f.get(30, TimeUnit.SECONDS));
            assertThat(statuses.stream().filter(s -> s == 201).count()).isEqualTo(8);
            assertThat(statuses.stream().filter(s -> s == 409).count()).isEqualTo(8);
        } finally {
            executor.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result WHERE problem_id=?",
                Integer.class, fixture.problemId())).isOne();
        assertThat(observations(fixture.problemId())).hasSize(1);
        assertThat(new BktShadow(dbWrapper).readState("Bucles").observations()).isOne();
        assertThat(new EloShadow(dbWrapper, new Catalog(dbWrapper, practice)).shadow().counts().applied()).isOne();

        // Privacidad: el DTO HTTP no expone close_fingerprint_v1 ni reflection;
        // dos operaciones con igual cierre producen huellas distintas (vinculadas al opId).
        var secondOp = UUID.randomUUID();
        var secondJson = apiMvc.perform(post("/api/v1/problems/{id}/official", fixture.problemId())
                        .header(Api.WORKSPACE, generation).contentType("application/json")
                        .content("""
                                {"revisionId":"%s","verdict":"WA","date":"%s","reference":"Mismo cierre",\
                                "clientOperationId":"%s","reflection":"reflexión A","autonomous":false,"scheduleReview":false}
                                """.formatted(revisionA, today, secondOp)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        assertThat(secondJson).doesNotContain("close_fingerprint_v1").doesNotContain("closeFingerprint")
                .doesNotContain("reflexión A");
        String fp1 = jdbc.queryForObject("SELECT close_fingerprint_v1 FROM official_result WHERE client_operation_id=?",
                String.class, opBurst);
        var thirdOp = UUID.randomUUID();
        learning.declareOfficial(fixture.problemId(), generation, new Practice.Declare(
                revisionA, Practice.Verdict.WA, today, "Mismo cierre", thirdOp, null, null, "reflexión A", false, false));
        String fp3 = jdbc.queryForObject("SELECT close_fingerprint_v1 FROM official_result WHERE client_operation_id=?",
                String.class, thirdOp);
        assertThat(fp1).matches("[0-9a-f]{64}");
        assertThat(fp3).matches("[0-9a-f]{64}").isNotEqualTo(fp1);

        // Fallo diferido al commit sobre elo_anchor revierte todo (oficial, cierre, huella y repaso).
        UUID deferredOp = UUID.randomUUID();
        UUID sessionDeferred = startSession(fixture.problemId(), false);
        jdbc.update("DELETE FROM elo_anchor WHERE problem_id=?", fixture.problemId());
        jdbc.update("""
                CREATE OR REPLACE FUNCTION fallo_diferido_elo() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN RAISE EXCEPTION 'fallo diferido elo_anchor'; END; $$;
                """);
        jdbc.update("""
                CREATE CONSTRAINT TRIGGER fallo_diferido_elo AFTER INSERT ON elo_anchor
                DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION fallo_diferido_elo()
                """);
        try {
            var deferredReq = new Practice.Declare(revisionA, Practice.Verdict.AC, today, "Diferido",
                    deferredOp, sessionDeferred, null, "primera reflexión", false, true);
            assertThatThrownBy(() -> learning.declareOfficial(fixture.problemId(), generation, deferredReq))
                    .isInstanceOf(RuntimeException.class);
        } finally {
            jdbc.update("DROP TRIGGER IF EXISTS fallo_diferido_elo ON elo_anchor");
            jdbc.update("DROP FUNCTION IF EXISTS fallo_diferido_elo()");
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result WHERE client_operation_id=?",
                Integer.class, deferredOp)).isZero();
        assertThat(jdbc.queryForObject("SELECT finished_at IS NULL FROM practice_session WHERE id=?",
                Boolean.class, sessionDeferred)).isTrue();
        assertThat(jdbc.queryForList("SELECT review_at FROM study WHERE problem_id=?",
                Object.class, fixture.problemId())).allMatch(java.util.Objects::isNull);
        // Al retirar el fallo, se puede registrar con otra reflexión; reintentar la primera da 409.
        learning.declareOfficial(fixture.problemId(), generation, new Practice.Declare(
                revisionA, Practice.Verdict.AC, today, "Diferido", deferredOp, sessionDeferred, null,
                "segunda reflexión", false, false));
        assertThatThrownBy(() -> learning.declareOfficial(fixture.problemId(), generation, new Practice.Declare(
                revisionA, Practice.Verdict.AC, today, "Diferido", deferredOp, sessionDeferred, null,
                "primera reflexión", false, true)))
                .isInstanceOfSatisfying(Api.class, api -> assertThat(api.status).isEqualTo(409));

        // Legado pre-V19 (client_operation_id != null, close_fingerprint_v1 IS NULL):
        // legible en official(), pero cualquier reintento devuelve 409 por no ser verificable.
        UUID legacyOp = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO official_result(problem_id,revision_id,verdict,submitted_on,reference,declared_at,client_operation_id)
                VALUES (?,?,'WA',?,'Legado pre-V19',statement_timestamp(),?)
                """, fixture.problemId(), revisionA, today, legacyOp);
        assertThat(practice.official(fixture.problemId(), 0))
                .anyMatch(o -> legacyOp.equals(o.clientOperationId()));
        assertThatThrownBy(() -> learning.declareOfficial(fixture.problemId(), generation, new Practice.Declare(
                revisionA, Practice.Verdict.WA, today, "Legado pre-V19", legacyOp, null, null, "", false, false)))
                .isInstanceOfSatisfying(Api.class, api -> assertThat(api.status).isEqualTo(409));

        // Copias v1–v5 y rechazo de close_fingerprint_v1 mal formada (0 filas importadas).
        var exported = backup.export();
        var badFp = (ObjectNode) exported.deepCopy();
        ((ObjectNode) badFp.at("/tables/official_result/0")).put("close_fingerprint_v1", "NO-ES-HEX");
        var empty = backup.delete(generation, "BORRAR");
        assertThatThrownBy(() -> backup.restore(empty.generation(), badFp))
                .isInstanceOfSatisfying(Api.class, api -> assertThat(api.status).isEqualTo(400));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result", Integer.class)).isZero();

        var badOrphanFp = (ObjectNode) exported.deepCopy();
        for (var row : badOrphanFp.path("tables").path("official_result")) {
            ((ObjectNode) row).putNull("client_operation_id");
            ((ObjectNode) row).put("close_fingerprint_v1", "a".repeat(64));
            break;
        }
        assertThatThrownBy(() -> backup.restore(empty.generation(), badOrphanFp))
                .isInstanceOfSatisfying(Api.class, api -> assertThat(api.status).isEqualTo(400));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result", Integer.class)).isZero();

        // Proyección sintética v1–v4 (sin close_fingerprint_v1) también restaura limpia.
        for (int v = 1; v <= 4; v++) {
            var copy = (ObjectNode) exported.deepCopy();
            copy.put("version", v);
            var tables = (ObjectNode) copy.path("tables");
            if (v < 5) tables.remove("elo_anchor");
            if (v < 4) { tables.remove("adaptive_decision"); tables.remove("adaptive_choice"); }
            if (v < 3) tables.remove("learning_observation");
            if (v == 1) {
                for (var t : List.of("draft", "revision")) {
                    for (var row : tables.path(t)) ((ObjectNode) row).remove("language");
                }
            }
            for (var row : tables.path("official_result")) ((ObjectNode) row).remove("close_fingerprint_v1");
            var restoredWs = backup.restore(currentGeneration(), copy);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM official_result WHERE close_fingerprint_v1 IS NOT NULL",
                    Integer.class)).isZero();
            backup.delete(restoredWs.generation(), "BORRAR");
        }
        // Restauración v5 completa conserva close_fingerprint_v1.
        var restoredV5 = backup.restore(currentGeneration(), exported);
        assertThat(jdbc.queryForObject("SELECT close_fingerprint_v1 FROM official_result WHERE client_operation_id=?",
                String.class, opBurst)).isEqualTo(fp1);
        assertThat(restoredV5.generation()).isNotEqualTo(generation);
    }
}
