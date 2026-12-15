package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.UUID;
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

// R-508: sesiones, reflexión, repaso y vencimiento. Inventario en
// docs/verificacion.md (campaña R-508). La captura R-601 (oportunidades-v1)
// y las reglas pedagogia-v1 no cambian: estos tests fijan además que un
// cierre sigue produciendo exactamente una observación.
@Testcontainers
class SessionsReviewTest {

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

    private static final String REFLECTION = "Reflexión sintética suficientemente larga para el cierre.";
    private static final String CODE = "// solucion sintetica";

    record Fixture(int problemId, String fingerprint, UUID testId) {}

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
        jdbc.update("""
                INSERT INTO problem(id,title,personal_only,reviewed_source,pedagogy)
                VALUES (?, 'Reto sintético R-508', false, ?, '{"level":1,"concepts":["Bucles"]}'::jsonb)
                """, problemId, fingerprint);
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

    private void executeMatch(Fixture fixture, UUID revisionId) {
        finishMatch(fixture, queueExecution(fixture, revisionId));
    }

    private UUID queueExecution(Fixture fixture, UUID revisionId) {
        UUID execId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO execution(id,problem_id,revision_id,source_version,request_hash,state,comparator,profile)
                VALUES (?,?,?,?,'test-hash','QUEUED','lf-exacto-v1','{}'::jsonb)
                """, execId, fixture.problemId(), revisionId, fixture.fingerprint());
        return execId;
    }

    private void finishMatch(Fixture fixture, UUID execId) {
        jdbc.update("UPDATE execution SET state='DONE',finished_at=now() WHERE id=?", execId);
        jdbc.update("""
                INSERT INTO execution_case(problem_id,execution_id,test_id,attempt_id,position,result)
                VALUES (?,?,?,gen_random_uuid(),0,'{"outcome":"MATCH"}'::jsonb)
                """, fixture.problemId(), execId, fixture.testId());
    }

    private Learning.Session startSession(int problemId, boolean review) {
        return learning.startSession(currentGeneration(),
                new Learning.StartSession(problemId, "objetivo sintético", 25, review));
    }

    private int revisionCount(int problemId) {
        return jdbc.queryForObject("SELECT count(*) FROM revision WHERE problem_id=?", Integer.class, problemId);
    }

    @Test
    void pauseFreesSlotWithoutClosingOrCountingMatchesDuringPause() throws Exception {
        var fixture = reviewedFixture(508099, "f".repeat(64));
        var session = startSession(fixture.problemId(), false);
        var api = new WorkspaceApi(null, practice, null, null, learning, null, null, null,
                null, null, null, null, null, null, null, null);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(api)
                .defaultRequest(get("/").header("Host", "localhost").header("X-RetoLab", "1").content(new byte[0]))
                .addFilters(new LocalApiFilter(json))
                .setControllerAdvice(new ApiErrors()).build();
        var generation = currentGeneration();
        String path = "/api/v1/sessions/" + session.id();
        mvc.perform(put(path).header(Api.WORKSPACE, generation)).andExpect(status().isUnsupportedMediaType());
        mvc.perform(put(path + "/pause").header(Api.WORKSPACE, generation).content("{}")
                .contentType("application/json")).andExpect(status().isBadRequest());
        mvc.perform(put(path + "/pause").header(Api.WORKSPACE, generation).header("Sec-Fetch-Site", "cross-site"))
                .andExpect(status().isForbidden());
        var paused = mvc.perform(put(path + "/pause").header(Api.WORKSPACE, generation))
                .andExpect(status().isOk()).andExpect(jsonPath("$.pausedAt").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        mvc.perform(put(path + "/pause").header(Api.WORKSPACE, generation))
                .andExpect(status().isOk()).andExpect(result ->
                        assertThat(result.getResponse().getContentAsString()).isEqualTo(paused));
        assertThat(learning.activeSession()).isNull();
        assertThatThrownBy(() -> startSession(fixture.problemId(), false))
                .isInstanceOfSatisfying(Api.class, e -> assertThat(e.status).isEqualTo(409));
        var close = new Learning.EndSession(REFLECTION, true, false, CODE, Language.JAVA);
        assertThatThrownBy(() -> learning.endSession(session.id(), generation, close))
                .isInstanceOfSatisfying(Api.class, e -> assertThat(e.status).isEqualTo(409));
        assertThat(revisionCount(fixture.problemId())).isZero();
        assertThat(learning.learningObservations(fixture.problemId())).isEmpty();
        var review = startSession(fixture.problemId(), true);
        mvc.perform(put(path + "/resume").header(Api.WORKSPACE, generation)).andExpect(status().isConflict());
        executeMatch(fixture, createRevision(fixture.problemId(), CODE));
        mvc.perform(put("/api/v1/sessions/{id}/pause", review.id()).header(Api.WORKSPACE, generation))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/sessions/paused")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2)).andExpect(jsonPath("$[0].id").value(review.id().toString()));
        mvc.perform(put(path + "/resume").header(Api.WORKSPACE, UUID.randomUUID())).andExpect(status().isConflict());
        mvc.perform(put("/api/v1/sessions/{id}/resume", UUID.randomUUID()).header(Api.WORKSPACE, generation))
                .andExpect(status().isNotFound());
        for (int i = 0; i < 2; i++) {
            mvc.perform(put(path + "/resume").header(Api.WORKSPACE, generation)).andExpect(status().isOk());
            assertThat(learning.activeSession()).isEqualTo(session);
        }
        learning.endSession(session.id(), generation, close);
        assertThat(jdbc.queryForObject("SELECT decision FROM learning_observation WHERE session_id=?",
                String.class, session.id())).isEqualTo("EXCLUDED");
        assertThat(learning.problemEvidence(fixture.problemId(), 0).sessions()).singleElement()
                .satisfies(trace -> assertThat(trace.witness()).isNull());
        mvc.perform(put(path + "/pause").header(Api.WORKSPACE, generation)).andExpect(status().isConflict());
        learning.resumeSession(review.id(), generation);
        learning.endSession(review.id(), generation, close);
        assertThat(jdbc.queryForObject("SELECT decision FROM learning_observation WHERE session_id=?",
                String.class, review.id())).isEqualTo("INCLUDED");
    }

    @Test
    void simultaneousResumesHaveOneWinnerAndOneConflict() throws Exception {
        var fixture = reviewedFixture(508098, "e".repeat(64));
        var generation = currentGeneration();
        var first = learning.pauseSession(startSession(fixture.problemId(), false).id(), generation);
        var second = learning.pauseSession(startSession(fixture.problemId(), true).id(), generation);
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var results = java.util.stream.Stream.of(first, second).map(session -> pool.submit(() -> {
                barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                try {
                    learning.resumeSession(session.id(), generation);
                    return 200;
                } catch (Api e) {
                    return e.status;
                }
            })).toList();
            assertThat(java.util.List.of(results.getFirst().get(), results.getLast().get()))
                    .containsExactlyInAnyOrder(200, 409);
        }
        assertThat(learning.pausedSessions()).singleElement().satisfies(loser -> {
            assertThat(loser).isIn(first, second);
            assertThat(learning.activeSession().id()).isNotEqualTo(loser.id());
        });
    }

    @Test
    void matchQueuedWhilePausedAndFinishedAfterResumeIsNotSessionEvidence() {
        var fixture = reviewedFixture(508096, "c".repeat(64));
        var generation = currentGeneration();
        var session = startSession(fixture.problemId(), false);
        learning.pauseSession(session.id(), generation);
        UUID queued = queueExecution(fixture, createRevision(fixture.problemId(), CODE));
        learning.resumeSession(session.id(), generation);
        finishMatch(fixture, queued);
        learning.endSession(session.id(), generation,
                new Learning.EndSession(REFLECTION, true, false, CODE, Language.JAVA));
        assertThat(learning.learningObservations(fixture.problemId())).singleElement()
                .satisfies(row -> assertThat(row.decision()).isEqualTo("EXCLUDED"));
        assertThat(learning.problemEvidence(fixture.problemId(), 0).sessions()).singleElement()
                .satisfies(trace -> assertThat(trace.witness()).isNull());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"paused_at", "paused_periods"})
    void futurePauseRejectsRestoreAndRollsBack(String field) {
        var fixture = reviewedFixture(508095, "b".repeat(64));
        var backup = new Backup(new Db(jdbc, json, transactionTemplate), learning);
        var session = startSession(fixture.problemId(), false);
        learning.pauseSession(session.id(), currentGeneration());
        learning.resumeSession(session.id(), currentGeneration());
        var copy = backup.export();
        var invalid = copy.deepCopy();
        var row = (com.fasterxml.jackson.databind.node.ObjectNode) invalid.at("/tables/practice_session/0");
        var future = jdbc.queryForObject("SELECT now() + interval '1 day'", java.time.OffsetDateTime.class);
        if (field.equals("paused_at")) {
            row.put(field, future.toString());
        } else {
            String periods = row.path(field).asText();
            row.put(field, periods.substring(0, periods.length() - 1) + ",[" + future + "," + future.plusHours(1) + ")}");
        }
        var empty = backup.delete(currentGeneration(), "BORRAR");
        assertThatThrownBy(() -> backup.restore(empty.generation(), invalid))
                .isInstanceOfSatisfying(Api.class, e -> assertThat(e.status).isEqualTo(400));
        assertThat(currentGeneration()).isEqualTo(empty.generation());
        assertThat(learning.activeSession()).isNull();
        assertThat(learning.pausedSessions()).isEmpty();
        backup.restore(empty.generation(), copy);
        assertThat(learning.activeSession()).isEqualTo(session);
    }

    @Test
    void backupKeepsPauseHistoryAndAcceptsLegacyRows() {
        var fixture = reviewedFixture(508097, "d".repeat(64));
        var generation = currentGeneration();
        var backup = new Backup(new Db(jdbc, json, transactionTemplate), learning);
        var session = startSession(fixture.problemId(), false);
        jdbc.update("INSERT INTO draft(problem_id,language,version,code) VALUES (?,'JAVA',gen_random_uuid(),?)",
                fixture.problemId(), CODE);
        var draft = practice.draft(fixture.problemId(), Language.JAVA);
        var legacy = backup.export();
        ((com.fasterxml.jackson.databind.node.ObjectNode) legacy.at("/tables/practice_session/0"))
                .remove(java.util.List.of("paused_at", "paused_periods"));
        learning.pauseSession(session.id(), generation);
        executeMatch(fixture, createRevision(fixture.problemId(), CODE));
        learning.resumeSession(session.id(), generation);
        var paused = learning.pauseSession(session.id(), generation);
        var active = startSession(fixture.problemId(), true);
        assertThat(practice.draft(fixture.problemId(), Language.JAVA)).isEqualTo(draft);
        var copy = backup.export();
        var empty = backup.delete(generation, "BORRAR");
        var invalid = copy.deepCopy();
        invalid.at("/tables/practice_session").forEach(s -> {
            if (s.hasNonNull("paused_at")) {
                ((com.fasterxml.jackson.databind.node.ObjectNode) s).put("paused_at", "2000-01-01T00:00:00Z");
            }
        });
        assertThatThrownBy(() -> backup.restore(empty.generation(), invalid))
                .isInstanceOfSatisfying(Api.class, e -> assertThat(e.status).isEqualTo(400));
        var twoActive = copy.deepCopy();
        twoActive.at("/tables/practice_session").forEach(s ->
                ((com.fasterxml.jackson.databind.node.ObjectNode) s).remove("paused_at"));
        assertThatThrownBy(() -> backup.restore(empty.generation(), twoActive))
                .isInstanceOfSatisfying(Api.class, e -> assertThat(e.status).isEqualTo(400));
        var restored = backup.restore(empty.generation(), copy);
        assertThat(learning.pausedSessions()).containsExactly(paused);
        assertThat(learning.activeSession()).isEqualTo(active);
        learning.pauseSession(active.id(), restored.generation());
        learning.resumeSession(session.id(), restored.generation());
        learning.endSession(session.id(), restored.generation(),
                new Learning.EndSession(REFLECTION, true, false, CODE, Language.JAVA));
        assertThat(jdbc.queryForObject("SELECT decision FROM learning_observation WHERE session_id=?",
                String.class, session.id())).isEqualTo("EXCLUDED");
        backup.restore(backup.delete(restored.generation(), "BORRAR").generation(), legacy);
        assertThat(learning.activeSession()).isEqualTo(session);
        assertThat(learning.pausedSessions()).isEmpty();
        legacy.put("version", 1);
        ((com.fasterxml.jackson.databind.node.ObjectNode) legacy.path("tables")).remove("learning_observation");
        ((com.fasterxml.jackson.databind.node.ObjectNode) legacy.at("/tables/draft/0")).remove("language");
        backup.restore(backup.delete(currentGeneration(), "BORRAR").generation(), legacy);
        assertThat(learning.activeSession()).isEqualTo(session);
        assertThat(practice.draft(fixture.problemId(), Language.JAVA)).isEqualTo(draft);
    }

    @Test
    void reviewCloseWithBlankCodeIsRejectedAndSessionStaysOpen() {
        var fixture = reviewedFixture(508001, "a".repeat(64));
        var session = startSession(fixture.problemId(), true);

        assertThatThrownBy(() -> learning.endSession(session.id(), currentGeneration(),
                new Learning.EndSession(REFLECTION, true, false, "   ", Language.JAVA)))
                .isInstanceOfSatisfying(Api.class, error -> {
                    assertThat(error.status).isEqualTo(400);
                    assertThat(error.code).isEqualTo("entrada_invalida");
                    assertThat(error.getMessage()).contains("código y el lenguaje");
                });

        assertThat(learning.activeSession()).isNotNull();
        assertThat(learning.activeSession().id()).isEqualTo(session.id());
        assertThat(revisionCount(fixture.problemId())).isZero();
        assertThat(learning.learningObservations(fixture.problemId())).isEmpty();
    }

    @Test
    // Corrección B: solo el código OMITIDO (null) recupera el borrador; un
    // "" explícito cierra sin revisión (ver LearningObservationCaptureTest
    // explicitBlankCodeAtCloseDoesNotRecoverSavedDraft).
    void nonReviewCloseWithOmittedCodeFallsBackToDraftInsteadOfEmptyRevision() {
        var fixture = reviewedFixture(508002, "b".repeat(64));
        jdbc.update("""
                INSERT INTO draft(problem_id,language,version,code) VALUES (?,'JAVA',gen_random_uuid(),?)
                """, fixture.problemId(), CODE);
        var session = startSession(fixture.problemId(), false);

        var finished = learning.endSession(session.id(), currentGeneration(),
                new Learning.EndSession(REFLECTION, true, false, null, null));

        assertThat(finished.finishedAt()).isNotNull();
        assertThat(finished.revisionId()).isNotNull();
        assertThat(jdbc.queryForObject("SELECT code FROM revision WHERE id=?", String.class,
                finished.revisionId())).isEqualTo(CODE);
    }

    @Test
    void startReviewSessionDoesNotExposePreviousRevision() {
        var fixture = reviewedFixture(508003, "c".repeat(64));
        UUID previous = createRevision(fixture.problemId(), "// código anterior oculto");

        var session = startSession(fixture.problemId(), true);

        assertThat(session.review()).isTrue();
        assertThat(session.revisionId()).isNull();
        assertThat(session.reflection()).isNull();
        assertThat(session.autonomous()).isNull();
        assertThat(session.finishedAt()).isNull();
        assertThat(learning.activeSession().revisionId()).isNull();
        assertThat(previous).isNotNull();
    }

    @Test
    void closingMissingSessionReportsNotFound() {
        assertThatThrownBy(() -> learning.endSession(UUID.randomUUID(), currentGeneration(),
                new Learning.EndSession(REFLECTION, true, false, CODE, Language.JAVA)))
                .isInstanceOfSatisfying(Api.class, error -> {
                    assertThat(error.status).isEqualTo(404);
                    assertThat(error.code).isEqualTo("no_encontrado");
                    assertThat(error.getMessage()).contains("sesión");
                });
    }

    @Test
    void duplicateCloseKeepsSingleObservationAndDoesNotReschedule() {
        var fixture = reviewedFixture(508004, "d".repeat(64));
        var session = startSession(fixture.problemId(), false);
        UUID runRevision = createRevision(fixture.problemId(), CODE);
        executeMatch(fixture, runRevision);

        var first = learning.endSession(session.id(), currentGeneration(),
                new Learning.EndSession(REFLECTION, true, false, CODE, Language.JAVA));
        var again = learning.endSession(session.id(), currentGeneration(),
                new Learning.EndSession(REFLECTION, true, true, "// otro código", Language.JAVA));

        assertThat(again.finishedAt()).isEqualTo(first.finishedAt());
        assertThat(again.revisionId()).isEqualTo(first.revisionId());
        assertThat(again.reflection()).isEqualTo(first.reflection());
        // R-601: exactamente una observación por cierre, sin duplicar al repetir.
        assertThat(learning.learningObservations(fixture.problemId())).hasSize(1);
        // El segundo cierre no crea revisión ni programa repaso.
        assertThat(revisionCount(fixture.problemId())).isEqualTo(2); // testigo + cierre
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM study WHERE problem_id=? AND review_at IS NOT NULL",
                Integer.class, fixture.problemId())).isZero();
    }

    @Test
    void closeWithoutSufficientReflectionStillClosesButStaysIneligibleForPedagogiaV1() {
        // F-013: la reflexión es opcional al cerrar; pedagogia-v1 la exige
        // (>=25 caracteres tras btrim) solo para acreditar aplicación autónoma.
        var fixture = reviewedFixture(508005, "e".repeat(64));
        var session = startSession(fixture.problemId(), false);

        var finished = learning.endSession(session.id(), currentGeneration(),
                new Learning.EndSession("corta", true, false, CODE, Language.JAVA));

        assertThat(finished.finishedAt()).isNotNull();
        var trace = learning.problemEvidence(fixture.problemId(), 0);
        assertThat(trace.sessions()).singleElement()
                .satisfies(row -> assertThat(row.reason()).isEqualTo("REFLECTION_TOO_SHORT"));
        // La captura R-601 registra la longitud sin excluir por ella.
        assertThat(learning.learningObservations(fixture.problemId())).singleElement()
                .satisfies(row -> assertThat(row.reflectionLength()).isEqualTo(5));
    }

    @Test
    void dashboardReviewsExposeStoredDueDate() {
        var fixture = reviewedFixture(508006, "f".repeat(64));
        jdbc.update("""
                INSERT INTO study(problem_id,version,work,favorite,notes,review_at,private_statement)
                VALUES (?,gen_random_uuid(),'REVIEW',false,'',?,'')
                """, fixture.problemId(), LocalDate.now().minusDays(2));

        assertThat(learning.dashboard().reviews()).singleElement()
                .satisfies(challenge -> {
                    assertThat(challenge.id()).isEqualTo(fixture.problemId());
                    assertThat(challenge.reviewAt()).isEqualTo(LocalDate.now().minusDays(2));
                });
    }
}
