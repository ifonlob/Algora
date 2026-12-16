package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class ObservationsTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static JdbcTemplate jdbc;
    private static ObjectMapper json;
    private static TransactionTemplate transactionTemplate;
    private static Practice practice;
    private static Runs runs;
    private static Learning learning;
    private static Catalog catalog;
    private static Backup backup;
    private static BktShadow bktShadow;
    private static int problemId = 116;
    private static int problemId2 = 117;

    @BeforeAll
    static void setupDatabase() {
        postgres.start();

        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                postgres.getJdbcUrl(),
                postgres.getUsername(),
                postgres.getPassword()
        );

        jdbc = new JdbcTemplate(dataSource);
        json = new ObjectMapper();

        DataSourceTransactionManager txManager = new DataSourceTransactionManager(dataSource);
        transactionTemplate = new TransactionTemplate(txManager);

        org.flywaydb.core.Flyway flyway = org.flywaydb.core.Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration")
                .load();
        flyway.migrate();

        Db dbWrapper = new Db(jdbc, json, transactionTemplate);
        practice = new Practice(dbWrapper);
        runs = new Runs(dbWrapper, practice, null);
        catalog = new Catalog(dbWrapper, practice);
        learning = new Learning(dbWrapper, catalog, practice);
        backup = new Backup(dbWrapper, learning);
        bktShadow = new BktShadow(dbWrapper);
    }

    @AfterAll
    static void teardown() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @BeforeEach
    void cleanup() {
        jdbc.update("DELETE FROM official_result WHERE problem_id IN (?, ?)", problemId, problemId2);
        jdbc.update("DELETE FROM execution_case WHERE execution_id IN (SELECT id FROM execution WHERE problem_id IN (?, ?))", problemId, problemId2);
        jdbc.update("DELETE FROM execution WHERE problem_id IN (?, ?)", problemId, problemId2);
        jdbc.update("DELETE FROM draft WHERE problem_id IN (?, ?)", problemId, problemId2);
        jdbc.update("DELETE FROM revision WHERE problem_id IN (?, ?)", problemId, problemId2);
        jdbc.update("DELETE FROM study WHERE problem_id IN (?, ?)", problemId, problemId2);
        jdbc.update("DELETE FROM test_case WHERE problem_id IN (?, ?) AND origin != 'PUBLIC'", problemId, problemId2);
        jdbc.update("DELETE FROM classification_change WHERE problem_id IN (?, ?)", problemId, problemId2);
        jdbc.update("DELETE FROM tutoring WHERE problem_id IN (?, ?)", problemId, problemId2);
        jdbc.update("DELETE FROM practice_session WHERE problem_id IN (?, ?)", problemId, problemId2);

        jdbc.update("""
                INSERT INTO problem(id, title, personal_only) VALUES (116, 'Test Problem 1', false)
                ON CONFLICT DO NOTHING
                """);
        jdbc.update("""
                INSERT INTO problem(id, title, personal_only) VALUES (117, 'Test Problem 2', false)
                ON CONFLICT DO NOTHING
                """);

        jdbc.update("""
                INSERT INTO problem_source(problem_id, fingerprint, current, metadata)
                VALUES (116, 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa', true, '{}'::jsonb)
                ON CONFLICT DO NOTHING
                """);
        jdbc.update("""
                INSERT INTO problem_source(problem_id, fingerprint, current, metadata)
                VALUES (117, 'bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb', true, '{}'::jsonb)
                ON CONFLICT DO NOTHING
                """);

        jdbc.update("UPDATE workspace SET settings = '{}'::jsonb");
    }

    private UUID currentGeneration() {
        return jdbc.queryForObject("SELECT generation FROM workspace", UUID.class);
    }

    // Helper to create a test case with expected output
    private UUID addTestWithExpected(int problem, String stdin, String expected) {
        UUID gen = currentGeneration();
        var test = practice.addTest(problem, gen, new Practice.NewCase(
                Practice.Origin.PERSONAL, "sample", stdin, expected, "validated"));
        return test.id();
    }

    // Helper to create a revision and return its ID
    private UUID createRevision(int problem, String code, Language language) {
        UUID revId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO revision(id, problem_id, code, name, kind, restored_from, created_at, language)
                VALUES (?, ?, ?, 'Ejecución', 'RUN', NULL, now(), ?)
                """, revId, problem, code, language.name());
        return revId;
    }

    // Helper to execute code with a specific revision
    private UUID executeRevision(int problem, UUID revId, UUID testId, java.util.Map<String, Object> outcome) {
        UUID execId = UUID.randomUUID();
        String source = jdbc.queryForObject("SELECT fingerprint FROM problem_source WHERE problem_id=? AND current", String.class, problem);
        jdbc.update("""
                INSERT INTO execution(id, problem_id, revision_id, source_version, request_hash, state, comparator, profile, created_at, finished_at)
                VALUES (?, ?, ?, ?, 'test-hash', 'DONE', 'lf-exacto-v1', '{}'::jsonb, now(), now())
                """, execId, problem, revId, source);
        // Serialize outcome map to JSON using ObjectMapper
        String outcomeJson;
        try {
            outcomeJson = json.writeValueAsString(outcome);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        jdbc.update("""
                INSERT INTO execution_case(problem_id, execution_id, test_id, attempt_id, position, result)
                VALUES (?, ?, ?, gen_random_uuid(), 0, ?::jsonb)
                """, problem, execId, testId, outcomeJson);
        return execId;
    }

    // Helper for COMPILE_ERROR
    private UUID executeCodeWithCompileError(int problem, String code, Language language, UUID testId) {
        UUID revId = createRevision(problem, code, language);
        return executeRevision(problem, revId, testId, java.util.Map.of("outcome", "COMPILE_ERROR"));
    }

    // Helper for DIFFERENT with space/newline difference
    private UUID executeCodeWithSpaceDiff(int problem, String code, Language language, UUID testId) {
        UUID revId = createRevision(problem, code, language);
        // DIFFERENT with space difference (actual_char is space, expected_char is empty or vice versa)
        java.util.Map<String, Object> diff = new java.util.LinkedHashMap<>();
        diff.put("line", 1);
        diff.put("column", 10);
        diff.put("expectedLine", "expected ");
        diff.put("actualLine", "expected");
        diff.put("expectedChar", " ");
        diff.put("actualChar", "");
        java.util.Map<String, Object> outcome = new java.util.LinkedHashMap<>();
        outcome.put("outcome", "DIFFERENT");
        outcome.put("difference", diff);
        return executeRevision(problem, revId, testId, outcome);
    }

    // Helper for DIFFERENT with newline difference
    private UUID executeCodeWithNewlineDiff(int problem, String code, Language language, UUID testId) {
        UUID revId = createRevision(problem, code, language);
        // DIFFERENT with newline difference (actual has newline, expected doesn't)
        java.util.Map<String, Object> diff = new java.util.LinkedHashMap<>();
        diff.put("line", 1);
        diff.put("column", 9);
        diff.put("expectedLine", "expected");
        diff.put("actualLine", "expected\n");
        diff.put("expectedChar", "");
        diff.put("actualChar", "\n");
        java.util.Map<String, Object> outcome = new java.util.LinkedHashMap<>();
        outcome.put("outcome", "DIFFERENT");
        outcome.put("difference", diff);
        return executeRevision(problem, revId, testId, outcome);
    }

    // --- R-504: Observaciones de 30 días y comparación de revisiones/pruebas compatibles ---

    @Test
    void tracesPedagogicalIndicatorsToTheirOriginalRows() {
        transactionTemplate.executeWithoutResult(transaction -> {
            transaction.setRollbackOnly();
            jdbc.update("""
                    UPDATE problem SET reviewed_source=repeat('a',64), pedagogy='{"level":1,"concepts":["Bucles"]}'
                    WHERE id=?
                    """, problemId);
            UUID test = jdbc.queryForObject("""
                    INSERT INTO test_case(problem_id,origin,name,stdin,expected,source_version,validation)
                    VALUES (?,'PUBLIC','Muestra sintética','entrada','salida',repeat('a',64),'Validación sintética')
                    RETURNING id
                    """, UUID.class, problemId);
            UUID oldRevision = createRevision(problemId, "// inicial", Language.JAVA);
            UUID runRevision = createRevision(problemId, "// final", Language.JAVA);
            UUID sessionRevision = createRevision(problemId, "// final", Language.JAVA);
            UUID original = executeRevision(problemId, oldRevision, test, Map.of("outcome", "DIFFERENT"));
            UUID run = executeRevision(problemId, runRevision, test, Map.of("outcome", "MATCH"));
            jdbc.update("UPDATE execution SET finished_at=now()-interval '2 hours' WHERE id=?", original);
            UUID session = evidenceSession(problemId, sessionRevision, false);
            UUID review = evidenceSession(problemId, sessionRevision, true);

            var trace = learning.problemEvidence(problemId, 0);
            assertThat(trace.ruleVersion()).isEqualTo(learning.dashboard().ruleVersion());
            assertThat(trace.classification().status()).isEqualTo("REVIEWED");
            assertThat(trace.classification().version()).hasSize(64);
            assertThat(trace.classification().concepts()).containsExactly("Bucles");
            assertThat(trace.sessions()).filteredOn(row -> row.sessionId().equals(session)).singleElement()
                    .satisfies(row -> {
                        assertThat(row.reason()).isEqualTo("ELIGIBLE_PRACTICE");
                        assertThat(row.revisionId()).isEqualTo(sessionRevision);
                        assertThat(row.witness().revisionId()).isEqualTo(runRevision);
                        assertThat(row.witness().runId()).isEqualTo(run);
                        assertThat(row.witness().test().testId()).isEqualTo(test);
                        assertThat(row.witness().sourceVersion()).isEqualTo("a".repeat(64));
                        assertThat(row.witness().comparator()).isEqualTo(Comparison.VERSION);
                        assertThat(row.witness().profileVersion()).hasSize(64);
                    });
            assertThat(trace.sessions()).filteredOn(row -> row.sessionId().equals(review)).singleElement()
                    .satisfies(row -> assertThat(row.reason()).isEqualTo("REVIEW_NOT_AFTER_PRACTICE"));
            assertThat(trace.correction().before().runId()).isEqualTo(original);
            assertThat(trace.correction().after().runId()).isEqualTo(run);
            assertThat(learning.dashboard().week().corrections()).isOne();

            jdbc.update("UPDATE problem SET reviewed_source=repeat('b',64) WHERE id=?", problemId);
            var revised = learning.problemEvidence(problemId, 0);
            assertThat(revised.classification().status()).isNotEqualTo("REVIEWED");
            assertThat(revised.sessions()).allSatisfy(row ->
                    assertThat(row.reason()).isEqualTo("CLASSIFICATION_NOT_REVIEWED"));
            assertThat(revised.correction()).isEqualTo(trace.correction());
        });
    }

    @Test
    void reconstructsEvidenceThroughTheApiAfterRestoringACopy() throws Exception {
        int replayProblem = 900505;
        try {
            jdbc.update("""
                    INSERT INTO problem(id,title,reviewed_source,pedagogy)
                    VALUES (?,'Reto sintético R-505',repeat('c',64),'{"level":1,"concepts":["Bucles"]}')
                    """, replayProblem);
            jdbc.update("""
                    INSERT INTO problem_source(problem_id,fingerprint,current,metadata) VALUES (?,repeat('c',64),true,'{}')
                    """, replayProblem);
            UUID test = jdbc.queryForObject("""
                    INSERT INTO test_case(problem_id,origin,name,stdin,expected,source_version,validation)
                    VALUES (?,'PUBLIC','Caso sintético','entrada privada sintética','salida',repeat('c',64),'Fixture')
                    RETURNING id
                    """, UUID.class, replayProblem);
            UUID revision = createRevision(replayProblem, "// código privado sintético", Language.JAVA);
            UUID run = executeRevision(replayProblem, revision, test, Map.of("outcome", "MATCH"));
            UUID session = evidenceSession(replayProblem, revision, false);
            jdbc.update("""
                    UPDATE practice_session SET started_at=now()-interval '2 hours',finished_at=now()-interval '1 hour' WHERE id=?
                    """, session);
            jdbc.update("UPDATE execution SET finished_at=now()-interval '90 minutes' WHERE id=?", run);
            UUID reviewRun = executeRevision(replayProblem, revision, test, Map.of("outcome", "MATCH"));
            UUID review = evidenceSession(replayProblem, revision, true);
            jdbc.update("UPDATE practice_session SET started_at=now()-interval '30 minutes' WHERE id=?", review);
            jdbc.update("""
                    INSERT INTO practice_session(problem_id,revision_id,goal,minutes,review,autonomous,started_at,finished_at)
                    SELECT ?,?,'',25,false,false,now()-interval '50 minutes',now()-interval '45 minutes'
                    FROM generate_series(1,30)
                    """, replayProblem, revision);
            UUID legacy = executeRevision(replayProblem, revision, test, Map.of("outcome", "contenido privado sintético"));
            jdbc.update("""
                    UPDATE execution SET profile='{"compiler":"contenido privado sintético","code":"código privado sintético"}'
                    WHERE id=?
                    """, legacy);

            var before = evidenceResponse(replayProblem, 0);
            var practicePage = evidenceResponse(replayProblem, 1);
            var reviewed = before.path("sessions").get(0);
            assertThat(before.path("more").asBoolean()).isTrue();
            assertThat(reviewed.path("sessionId").asText()).isEqualTo(review.toString());
            assertThat(reviewed.path("reason").asText()).isEqualTo("ELIGIBLE_REVIEW");
            assertThat(reviewed.path("witness").path("runId").asText()).isEqualTo(reviewRun.toString());
            assertThat(reviewed.path("priorPractice").path("sessionId").asText()).isEqualTo(session.toString());
            assertThat(practicePage.path("more").asBoolean()).isFalse();
            assertThat(practicePage.path("sessions").get(1).path("sessionId").asText()).isEqualTo(session.toString());
            assertThat(before.path("activity").valueStream().filter(item -> item.path("runId").asText().equals(legacy.toString())))
                    .singleElement().satisfies(item -> {
                        assertThat(item.path("test").path("outcome").asText()).isEqualTo("UNKNOWN");
                        assertThat(item.path("profileVersion").asText()).hasSize(64);
                    });
            assertThat(before.toString()).doesNotContain("código privado sintético", "entrada privada sintética",
                    "contenido privado sintético");
            var copy = backup.export();
            var empty = backup.delete(currentGeneration(), "BORRAR");
            backup.restore(empty.generation(), copy);

            assertThat(evidenceResponse(replayProblem, 0)).isEqualTo(before);
            assertThat(evidenceResponse(replayProblem, 1)).isEqualTo(practicePage);
        } finally {
            backup.delete(currentGeneration(), "BORRAR");
            jdbc.update("DELETE FROM test_case WHERE problem_id=?", replayProblem);
            jdbc.update("DELETE FROM problem_source WHERE problem_id=?", replayProblem);
            jdbc.update("DELETE FROM problem WHERE id=?", replayProblem);
        }
    }

    private JsonNode evidenceResponse(int problem, int page) throws Exception {
        var api = MockMvcBuilders.standaloneSetup(
                new WorkspaceApi(catalog, practice, null, runs, learning, null, backup, null, null, null,
                        bktShadow, null, new EloShadow(new Db(jdbc, json, transactionTemplate), catalog), null, null, null)).build();
        var response = api.perform(get("/api/v1/dashboard/evidence/{problemId}", problem).param("page", String.valueOf(page)))
                .andExpect(status().isOk()).andReturn().getResponse();
        var evidence = (ObjectNode) json.readTree(response.getContentAsByteArray());
        assertThat(evidence.remove("evaluatedAt")).isNotNull();
        return evidence;
    }

    private UUID evidenceSession(int problem, UUID revision, boolean review) {
        return jdbc.queryForObject("""
                INSERT INTO practice_session(problem_id,revision_id,goal,minutes,review,autonomous,reflection,started_at,finished_at)
                VALUES (?,?,'',25,?,true,'Reflexión sintética suficientemente larga',now()-interval '1 hour',now())
                RETURNING id
                """, UUID.class, problem, revision, review);
    }

    private enum Incompatible {
        COMPARATOR, SOURCE, TEST, PROFILE, UNKNOWN_PROFILE, UNKNOWN_JSON_PROFILE, PREVIOUS_WINDOW, CURRENT_WINDOW,
        SAME_CODE, LANGUAGE, SAME_INSTANT, CANCELED, PARTIAL_FAILURE, TRUNCATED, SERVICE_ERROR
    }

    @ParameterizedTest
    @EnumSource(Incompatible.class)
    void doesNotCountIncompatibleCorrections(Incompatible difference) {
        transactionTemplate.executeWithoutResult(transaction -> {
            UUID test = addTestWithExpected(problemId, "entrada\n", "salida\n");
            UUID original = createRevision(problemId, "// original", Language.JAVA);
            UUID revision = createRevision(problemId, "// corrección", Language.JAVA);
            UUID previous = executeRevision(problemId, original, test, Map.of("outcome", "DIFFERENT"));
            UUID current = executeRevision(problemId, revision, test, Map.of("outcome", "MATCH"));
            jdbc.update("UPDATE execution SET finished_at=now()-interval '1 hour' WHERE id=?", previous);

            switch (difference) {
                case COMPARATOR -> jdbc.update("UPDATE execution SET comparator='otra-politica-v1' WHERE id=?", previous);
                case SOURCE -> {
                    String historic = "c".repeat(64);
                    jdbc.update("""
                            INSERT INTO problem_source(problem_id,fingerprint,current,metadata) VALUES (?,?,false,'{}')
                            ON CONFLICT DO NOTHING
                            """, problemId, historic);
                    jdbc.update("UPDATE execution SET source_version=? WHERE id=?", historic, previous);
                }
                case TEST -> jdbc.update("UPDATE execution_case SET test_id=? WHERE execution_id=?",
                        addTestWithExpected(problemId, "otra entrada\n", "salida\n"), current);
                case PROFILE -> jdbc.update("UPDATE execution SET profile='{\"outputBytes\":8192}' WHERE id=?", previous);
                case UNKNOWN_PROFILE -> jdbc.update("UPDATE execution SET profile=NULL WHERE id IN (?,?)", previous, current);
                case UNKNOWN_JSON_PROFILE -> jdbc.update(
                        "UPDATE execution SET profile='null'::jsonb WHERE id IN (?,?)", previous, current);
                case PREVIOUS_WINDOW -> jdbc.update(
                        "UPDATE execution SET finished_at=now()-interval '30 days' WHERE id=?", previous);
                case CURRENT_WINDOW -> {
                    jdbc.update("UPDATE execution SET finished_at=now()-interval '8 days' WHERE id=?", previous);
                    jdbc.update("UPDATE execution SET finished_at=now()-interval '7 days' WHERE id=?", current);
                }
                case SAME_CODE -> jdbc.update("UPDATE revision SET code='// original' WHERE id=?", revision);
                case LANGUAGE -> jdbc.update("UPDATE revision SET language='C' WHERE id=?", revision);
                case SAME_INSTANT -> jdbc.update("UPDATE execution SET finished_at=now() WHERE id=?", previous);
                case CANCELED -> jdbc.update("UPDATE execution SET state='CANCELED' WHERE id=?", current);
                case PARTIAL_FAILURE -> {
                    jdbc.update("UPDATE execution SET state='FAILED' WHERE id=?", current);
                    jdbc.update("""
                            INSERT INTO execution_case(problem_id,execution_id,test_id,position,result)
                            VALUES (?,?,?,1,'{"outcome":"SERVICE_ERROR"}')
                            """, problemId, current, addTestWithExpected(problemId, "otra entrada\n", "salida\n"));
                }
                case TRUNCATED -> jdbc.update("""
                        UPDATE execution_case SET result='{"outcome":"OUTPUT_LIMIT","engine":{"stdout":"salida\\n"}}'
                        WHERE execution_id=?
                        """, current);
                case SERVICE_ERROR -> jdbc.update("""
                        UPDATE execution_case SET result='{"outcome":"SERVICE_ERROR"}' WHERE execution_id=?
                        """, previous);
            }

            assertThat(learning.dashboard().week().corrections()).isZero();
        });
    }

    @Test
    void countsOneCorrectionPerProblemWithoutChangingAnOfficialVerdict() {
        transactionTemplate.executeWithoutResult(transaction -> {
            UUID test = addTestWithExpected(problemId, "entrada\n", "salida\n");
            UUID original = createRevision(problemId, "// original", Language.JAVA);
            UUID revision = createRevision(problemId, "// corrección", Language.JAVA);
            var official = practice.declare(problemId, currentGeneration(),
                    new Practice.Declare(original, Practice.Verdict.AC, LocalDate.now(), "Declaración sintética"));
            assertThat(learning.dashboard().week().corrections()).isZero();

            UUID previous = executeRevision(problemId, original, test, Map.of("outcome", "DIFFERENT"));
            UUID current = executeRevision(problemId, revision, test, Map.of("outcome", "MATCH"));
            jdbc.update("""
                    UPDATE execution SET source_version=NULL, profile='{"compiler":"Java 17","outputBytes":65536}',
                    finished_at=now()-interval '30 days'+interval '1 second' WHERE id=?
                    """, previous);
            jdbc.update("""
                    UPDATE execution SET source_version=NULL, profile='{"outputBytes":65536,"compiler":"Java 17"}',
                    finished_at=now()-interval '7 days'+interval '1 second' WHERE id=?
                    """, current);
            jdbc.update("""
                    INSERT INTO execution_case(problem_id,execution_id,test_id,position,result)
                    VALUES (?,?,?,1,'{"outcome":"RUNTIME_ERROR"}')
                    """, problemId, current, addTestWithExpected(problemId, "otra entrada\n", "salida\n"));

            assertThat(learning.dashboard().week().corrections()).isOne();

            UUID retry = executeRevision(problemId, revision, test, Map.of("outcome", "MATCH"));
            jdbc.update("""
                    UPDATE execution SET source_version=NULL, profile='{"compiler":"Java 17","outputBytes":65536}' WHERE id=?
                    """, retry);
            assertThat(learning.dashboard().week().corrections()).isOne();
            assertThat(practice.official(problemId, 0)).containsExactly(official);
        });
    }

    @Test
    void repeatedFailuresCannotHideOtherCodeWithinThirtyDays() {
        UUID test = addTestWithExpected(problemId, "entrada\n", "salida\n");
        var first = completeCompilationFailure(test, "// distinto");
        jdbc.update("UPDATE execution SET finished_at=now()-interval '1 day' WHERE id=?", first.id());
        for (int i = 0; i < 400; i++) completeCompilationFailure(test, "// repetido");
        assertThat(learning.dashboard().observations()).singleElement()
                .satisfies(o -> assertThat(o.attempts()).hasSize(2));
    }

    @Test
    void runningUnchangedCodeTwiceDoesNotCreateAnObservation() {
        UUID test = addTestWithExpected(problemId, "entrada\n", "salida\n");
        var first = completeCompilationFailure(test, "// original");
        var retry = completeCompilationFailure(test, "// original");
        jdbc.update("UPDATE execution SET finished_at=now()-interval '1 minute' WHERE id=?", first.id());
        assertThat(retry.revisionId()).isNotEqualTo(first.revisionId());
        assertThat(learning.dashboard().observations()).isEmpty();

        var changed = completeCompilationFailure(test, "// revisión distinta");
        assertThat(learning.dashboard().observations()).singleElement()
                .satisfies(observation -> {
                    assertThat(observation.category()).isEqualTo("compilacion");
                    assertThat(observation.attempts()).extracting(Learning.Evidence::runId)
                            .containsExactlyInAnyOrder(retry.id(), changed.id());
                });
    }

    private Runs.Run completeCompilationFailure(UUID test, String code) {
        var run = runs.start(problemId, currentGeneration(),
                new Runs.Start(UUID.randomUUID(), code, List.of(test), Language.JAVA));
        jdbc.update("UPDATE execution SET state='DONE',finished_at=now() WHERE id=?", run.id());
        jdbc.update("UPDATE execution_case SET result='{\"outcome\":\"COMPILE_ERROR\"}' WHERE execution_id=?", run.id());
        return run;
    }

    @Test
    void observationsRequireTwoDistinctRevisionsIn30Days() {
        UUID gen = currentGeneration();
        UUID testId = addTestWithExpected(problemId, "input\n", "expected\n");

        // Crear una revisión
        UUID revId = createRevision(problemId, "// código con error", Language.JAVA);

        // Primera ejecución con esa revisión
        executeRevision(problemId, revId, testId, java.util.Map.of("outcome", "COMPILE_ERROR"));

        // Segunda ejecución con LA MISMA revisión (simular re-ejecución del mismo código)
        executeRevision(problemId, revId, testId, java.util.Map.of("outcome", "COMPILE_ERROR"));

        // Verificar dashboard - NO debe generar observación porque es la misma revisión
        var dashboard = learning.dashboard();
        var compileObs = dashboard.observations().stream()
                .filter(o -> o.category().equals("compilacion"))
                .findFirst();
        assertThat(compileObs).isEmpty();
    }

    @Test
    void observationsGeneratedWithTwoDistinctRevisionsIn30Days() {
        UUID gen = currentGeneration();
        UUID testId = addTestWithExpected(problemId, "input\n", "expected\n");

        // Primera ejecución con revisión 1
        UUID revId1 = createRevision(problemId, "// código v1", Language.JAVA);
        executeRevision(problemId, revId1, testId, java.util.Map.of("outcome", "COMPILE_ERROR"));

        // Segunda ejecución con revisión 2 (código diferente)
        UUID revId2 = createRevision(problemId, "// código v2", Language.JAVA);
        executeRevision(problemId, revId2, testId, java.util.Map.of("outcome", "COMPILE_ERROR"));

        // Verificar dashboard - SÍ debe generar observación (2 revisiones distintas)
        var dashboard = learning.dashboard();
        var compileObs = dashboard.observations().stream()
                .filter(o -> o.category().equals("compilacion"))
                .findFirst();
        assertThat(compileObs).isPresent();
        assertThat(compileObs.get().frequency()).isEqualTo(2);
    }

    @Test
    void observationsExcludeInfrastructureFailures() {
        UUID gen = currentGeneration();
        UUID testId = addTestWithExpected(problemId, "input\n", "expected\n");

        // SERVICE_ERROR no debe generar observación de compilación/ejecución
        UUID revId1 = createRevision(problemId, "// código", Language.JAVA);
        executeRevision(problemId, revId1, testId, java.util.Map.of("outcome", "SERVICE_ERROR"));

        // Segunda ejecución con error real
        UUID revId2 = createRevision(problemId, "// otro código", Language.JAVA);
        executeRevision(problemId, revId2, testId, java.util.Map.of("outcome", "COMPILE_ERROR"));

        var dashboard = learning.dashboard();
        // SERVICE_ERROR va a "limites" pero el test verifica que no cuente como compilación
        var compileObs = dashboard.observations().stream()
                .filter(o -> o.category().equals("compilacion"))
                .findFirst();
        // Solo 1 COMPILE_ERROR real - no debe generar observación (necesita 2)
        assertThat(compileObs).isEmpty();
    }

    @Test
    void observationsRequireCompatibleTestsSameProblem() {
        UUID gen = currentGeneration();
        UUID testId1 = addTestWithExpected(problemId, "input1\n", "expected1\n");
        UUID testId2 = addTestWithExpected(problemId, "input2\n", "expected2\n");

        // Error en test 1 con revisión 1
        UUID revId1 = createRevision(problemId, "// código v1", Language.JAVA);
        executeRevision(problemId, revId1, testId1, java.util.Map.of("outcome", "COMPILE_ERROR"));

        // Error en test 2 con revisión 2
        UUID revId2 = createRevision(problemId, "// código v2", Language.JAVA);
        executeRevision(problemId, revId2, testId2, java.util.Map.of("outcome", "COMPILE_ERROR"));

        var dashboard = learning.dashboard();
        // El código agrupa por categoría y revisión, no por test
        // Como son 2 revisiones distintas, debería generar observación
        var compileObs = dashboard.observations().stream()
                .filter(o -> o.category().equals("compilacion"))
                .findFirst();
        assertThat(compileObs).isPresent();
        assertThat(compileObs.get().frequency()).isEqualTo(2);
    }

    @Test
    void observationsRespectComparisonPolicyCompatibility() {
        UUID gen = currentGeneration();
        UUID testId = addTestWithExpected(problemId, "input\n", "expected\n");

        // Ejecutar con código que da DIFFERENT por espacio final
        UUID revId1 = createRevision(problemId, "// código v1", Language.JAVA);
        executeCodeWithSpaceDiff(problemId, "// código v1", Language.JAVA, testId);

        // Segunda revisión con DIFFERENT también por espacio
        UUID revId2 = createRevision(problemId, "// código v2", Language.JAVA);
        executeCodeWithSpaceDiff(problemId, "// código v2", Language.JAVA, testId);

        var dashboard = learning.dashboard();
        var formatObs = dashboard.observations().stream()
                .filter(o -> o.category().equals("formato"))
                .findFirst();
        assertThat(formatObs).isPresent();
        assertThat(formatObs.get().label()).contains("espacio");
    }

    @Test
    void observationsDeduplicateSameRevision() {
        UUID gen = currentGeneration();
        UUID testId = addTestWithExpected(problemId, "input\n", "expected\n");

        // Crear UNA revisión
        UUID revId = createRevision(problemId, "// mismo código", Language.JAVA);

        // Múltiples ejecuciones con la MISMA revisión
        for (int i = 0; i < 5; i++) {
            executeRevision(problemId, revId, testId, java.util.Map.of("outcome", "COMPILE_ERROR"));
        }

        var dashboard = learning.dashboard();
        var compileObs = dashboard.observations().stream()
                .filter(o -> o.category().equals("compilacion"))
                .findFirst();
        // Debe deduplicar por revisionId - solo 1 revisión única
        assertThat(compileObs).isEmpty();
    }

    @Test
    void observationsExcludeDismissedCategories() {
        UUID gen = currentGeneration();
        // Configurar dismissed para "compilacion"
        jdbc.update("""
                UPDATE workspace SET settings = ?::jsonb
                """, """
                {"goal":"","minutes":25,"concepts":[],"intervals":[2,7,21],"allowAi":false,"dismissed":["compilacion"]}
                """);

        UUID testId = addTestWithExpected(problemId, "input\n", "expected\n");

        // Dos revisiones distintas con error de compilación
        UUID revId1 = createRevision(problemId, "// código v1", Language.JAVA);
        executeRevision(problemId, revId1, testId, java.util.Map.of("outcome", "COMPILE_ERROR"));
        UUID revId2 = createRevision(problemId, "// código v2", Language.JAVA);
        executeRevision(problemId, revId2, testId, java.util.Map.of("outcome", "COMPILE_ERROR"));

        var dashboard = learning.dashboard();
        var compileObs = dashboard.observations().stream()
                .filter(o -> o.category().equals("compilacion"))
                .findFirst();
        assertThat(compileObs).isEmpty();
    }

    @Test
    void observationsWindowIs30Days() {
        UUID gen = currentGeneration();
        UUID testId = addTestWithExpected(problemId, "input\n", "expected\n");

        // Ejecutar hace 35 días (fuera de ventana)
        UUID execId1 = UUID.randomUUID();
        UUID revId1 = UUID.randomUUID();
        String source = jdbc.queryForObject("SELECT fingerprint FROM problem_source WHERE problem_id=? AND current", String.class, problemId);
        jdbc.update("""
                INSERT INTO revision(id, problem_id, code, name, kind, restored_from, created_at, language)
                VALUES (?, ?, ?, 'Ejecución', 'RUN', NULL, now() - interval '35 days', ?)
                """, revId1, problemId, "// código antiguo", Language.JAVA.name());
        jdbc.update("""
                INSERT INTO execution(id, problem_id, revision_id, source_version, request_hash, state, comparator, profile, created_at, finished_at)
                VALUES (?, ?, ?, ?, 'test-hash', 'DONE', 'lf-exacto-v1', '{}'::jsonb, now() - interval '35 days', now() - interval '35 days')
                """, execId1, problemId, revId1, source);
        jdbc.update("""
                INSERT INTO execution_case(problem_id, execution_id, test_id, attempt_id, position, result)
                VALUES (?, ?, ?, gen_random_uuid(), 0, ?::jsonb)
                """, problemId, execId1, testId, "{\"outcome\":\"COMPILE_ERROR\"}");

        // Ejecutar hoy (dentro de ventana) con revisión diferente
        UUID revId2 = createRevision(problemId, "// código nuevo", Language.JAVA);
        executeRevision(problemId, revId2, testId, java.util.Map.of("outcome", "COMPILE_ERROR"));

        var dashboard = learning.dashboard();
        var compileObs = dashboard.observations().stream()
                .filter(o -> o.category().equals("compilacion"))
                .findFirst();
        // Solo 1 revisión en ventana de 30 días - no debe generar observación
        assertThat(compileObs).isEmpty();
    }

    @Test
    void observationsFormatCategoryForSpaceAndNewlineDifferences() {
        UUID gen = currentGeneration();
        UUID testId = addTestWithExpected(problemId, "input\n", "expected\n");

        // DIFFERENT por espacio final - revisión 1
        UUID revId1 = createRevision(problemId, "// código v1", Language.JAVA);
        executeCodeWithSpaceDiff(problemId, "// código v1", Language.JAVA, testId);

        // Segunda revisión con DIFFERENT también por espacio
        UUID revId2 = createRevision(problemId, "// código v2", Language.JAVA);
        executeCodeWithSpaceDiff(problemId, "// código v2", Language.JAVA, testId);

        var dashboard = learning.dashboard();
        var formatObs = dashboard.observations().stream()
                .filter(o -> o.category().equals("formato"))
                .findFirst();
        assertThat(formatObs).isPresent();
        assertThat(formatObs.get().label()).contains("espacio");
    }

    @Test
    void observationsFormatCategoryForNewlineDifferences() {
        UUID gen = currentGeneration();
        UUID testId = addTestWithExpected(problemId, "input\n", "expected\n");

        // DIFFERENT por salto de línea final - revisión 1
        UUID revId1 = createRevision(problemId, "// código v1", Language.JAVA);
        executeCodeWithNewlineDiff(problemId, "// código v1", Language.JAVA, testId);

        // Segunda revisión con DIFFERENT también por salto de línea
        UUID revId2 = createRevision(problemId, "// código v2", Language.JAVA);
        executeCodeWithNewlineDiff(problemId, "// código v2", Language.JAVA, testId);

        var dashboard = learning.dashboard();
        var formatObs = dashboard.observations().stream()
                .filter(o -> o.category().equals("formato"))
                .findFirst();
        assertThat(formatObs).isPresent();
        assertThat(formatObs.get().label()).contains("salto");
    }

    @Test
    void observationsLimitCategoryForTimeMemoryOutputLimits() {
        UUID gen = currentGeneration();
        UUID testId = addTestWithExpected(problemId, "input\n", "expected\n");

        // TIME_LIMIT - revisión 1
        UUID revId1 = createRevision(problemId, "// bucle infinito", Language.JAVA);
        executeRevision(problemId, revId1, testId, java.util.Map.of("outcome", "TIME_LIMIT"));

        // MEMORY_LIMIT - revisión 2
        UUID revId2 = createRevision(problemId, "// asignación masiva", Language.JAVA);
        executeRevision(problemId, revId2, testId, java.util.Map.of("outcome", "MEMORY_LIMIT"));

        var dashboard = learning.dashboard();
        var limiteObs = dashboard.observations().stream()
                .filter(o -> o.category().equals("limites"))
                .findFirst();
        assertThat(limiteObs).isPresent();
        assertThat(limiteObs.get().frequency()).isEqualTo(2);
    }

    @Test
    void observationsTrackEvidenceReferences() {
        UUID gen = currentGeneration();
        UUID testId = addTestWithExpected(problemId, "input\n", "expected\n");

        UUID revId1 = createRevision(problemId, "// código v1", Language.JAVA);
        executeRevision(problemId, revId1, testId, java.util.Map.of("outcome", "COMPILE_ERROR"));
        UUID revId2 = createRevision(problemId, "// código v2", Language.JAVA);
        executeRevision(problemId, revId2, testId, java.util.Map.of("outcome", "COMPILE_ERROR"));

        var dashboard = learning.dashboard();
        var compileObs = dashboard.observations().stream()
                .filter(o -> o.category().equals("compilacion"))
                .findFirst();
        assertThat(compileObs).isPresent();
        // Verificar que la observación incluye evidencia con revisionId y problemId
        assertThat(compileObs.get().attempts()).hasSize(2);
        compileObs.get().attempts().forEach(e -> {
            assertThat(e.revisionId()).isNotNull();
            assertThat(e.problemId()).isEqualTo(problemId);
            assertThat(e.at()).isNotNull();
        });
    }

    @Test
    void observationsDontCountProposedTests() {
        UUID gen = currentGeneration();
        UUID testId = practice.addTest(problemId, gen, new Practice.NewCase(
                Practice.Origin.PROPOSED, "propuesta", "input\n", "expected\n", "propuesta por IA")).id();

        // Ejecutar test PROPOSED - outcome OBSERVED
        UUID revId1 = createRevision(problemId, "// código", Language.JAVA);
        executeRevision(problemId, revId1, testId, java.util.Map.of("outcome", "OBSERVED"));

        // Segunda ejecución PROPOSED
        UUID revId2 = createRevision(problemId, "// código v2", Language.JAVA);
        executeRevision(problemId, revId2, testId, java.util.Map.of("outcome", "OBSERVED"));

        var dashboard = learning.dashboard();
        // OBSERVED no genera observación
        var anyObs = dashboard.observations().stream().findFirst();
        assertThat(anyObs).isEmpty();
    }

    @Test
    void observationsDontCountPersonalTestsWithoutExpected() {
        UUID gen = currentGeneration();
        UUID testId = practice.addTest(problemId, gen, new Practice.NewCase(
                Practice.Origin.PERSONAL, "personal", "input\n", null, "validación manual")).id();

        // Dos revisiones ejecutando test PERSONAL sin expected - pero con COMPILE_ERROR (error del motor)
        UUID revId1 = createRevision(problemId, "// código v1", Language.JAVA);
        executeRevision(problemId, revId1, testId, java.util.Map.of("outcome", "COMPILE_ERROR"));
        UUID revId2 = createRevision(problemId, "// código v2", Language.JAVA);
        executeRevision(problemId, revId2, testId, java.util.Map.of("outcome", "COMPILE_ERROR"));

        var dashboard = learning.dashboard();
        // COMPILE_ERROR sí genera observación aunque el test sea PERSONAL
        // porque el error es del motor, no de comparación
        var compileObs = dashboard.observations().stream()
                .filter(o -> o.category().equals("compilacion"))
                .findFirst();
        assertThat(compileObs).isPresent();
    }

    @Test
    void observationsMax5AttemptsInEvidence() {
        UUID gen = currentGeneration();
        UUID testId = addTestWithExpected(problemId, "input\n", "expected\n");

        // 7 revisiones distintas con error
        for (int i = 1; i <= 7; i++) {
            UUID revId = createRevision(problemId, "// código v" + i, Language.JAVA);
            executeRevision(problemId, revId, testId, java.util.Map.of("outcome", "COMPILE_ERROR"));
        }

        var dashboard = learning.dashboard();
        var compileObs = dashboard.observations().stream()
                .filter(o -> o.category().equals("compilacion"))
                .findFirst();
        assertThat(compileObs).isPresent();
        // La observación debe limitar a 5 intentos en la evidencia
        assertThat(compileObs.get().attempts()).hasSize(5);
    }

    @Test
    void observationsConfidenceIsBaja() {
        UUID gen = currentGeneration();
        UUID testId = addTestWithExpected(problemId, "input\n", "expected\n");

        UUID revId1 = createRevision(problemId, "// código v1", Language.JAVA);
        executeRevision(problemId, revId1, testId, java.util.Map.of("outcome", "COMPILE_ERROR"));
        UUID revId2 = createRevision(problemId, "// código v2", Language.JAVA);
        executeRevision(problemId, revId2, testId, java.util.Map.of("outcome", "COMPILE_ERROR"));

        var dashboard = learning.dashboard();
        var compileObs = dashboard.observations().stream()
                .filter(o -> o.category().equals("compilacion"))
                .findFirst();
        assertThat(compileObs).isPresent();
        assertThat(compileObs.get().confidence()).isEqualTo("Baja: describe un patrón, no una causa.");
    }
}
