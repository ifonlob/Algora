package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
        UUID execId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO execution(id,problem_id,revision_id,source_version,request_hash,state,comparator,profile,created_at,finished_at)
                VALUES (?,?,?,?,'test-hash','DONE','lf-exacto-v1','{}'::jsonb,now(),now())
                """, execId, fixture.problemId(), revisionId, fixture.fingerprint());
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
