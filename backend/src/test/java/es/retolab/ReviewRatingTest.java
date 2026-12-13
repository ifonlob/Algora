package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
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

// R-604: valoración explícita del repaso (review_rating, V12). La unidad es
// el problema; el rating es un hecho de la sesión de repaso, nunca evidencia
// de dominio: la captura R-601 no cambia (la observación REVIEW sigue sin
// rating). PostgreSQL 17 real vía Testcontainers, patrón SessionsReviewTest.
@Testcontainers
class ReviewRatingTest {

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
        jdbc.update("DELETE FROM bkt_shadow_snapshot");
        jdbc.update("DELETE FROM elo_shadow_snapshot");
        jdbc.update("DELETE FROM elo_anchor");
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

    private void fixture(int problemId, String fingerprint) {
        jdbc.update("""
                INSERT INTO problem(id,title,personal_only,reviewed_source,pedagogy)
                VALUES (?, 'Reto sintético R-604', false, ?, '{"level":1,"concepts":["Bucles"]}'::jsonb)
                """, problemId, fingerprint);
        jdbc.update("""
                INSERT INTO problem_source(problem_id,fingerprint,current,metadata)
                VALUES (?,?,true,'{}'::jsonb)
                """, problemId, fingerprint);
        jdbc.update("""
                INSERT INTO test_case(problem_id,origin,name,stdin,expected,source_version,validation)
                VALUES (?,'PUBLIC','Muestra sintética','entrada','salida',?,'Validación sintética')
                """, problemId, fingerprint);
    }

    private Learning.Session startSession(int problemId, boolean review) {
        return learning.startSession(currentGeneration(),
                new Learning.StartSession(problemId, "objetivo sintético", 25, review));
    }

    private String storedRating(UUID sessionId) {
        return jdbc.queryForObject("SELECT review_rating FROM practice_session WHERE id=?",
                String.class, sessionId);
    }

    private Learning.EndSession end(String rating) {
        return new Learning.EndSession(REFLECTION, true, false, CODE, Language.JAVA, rating);
    }

    @Test
    void validRatingPersistsOnReviewClose() {
        fixture(604001, "a".repeat(64));
        var session = startSession(604001, true);

        var finished = learning.endSession(session.id(), currentGeneration(), end("GOOD"));

        assertThat(finished.finishedAt()).isNotNull();
        assertThat(finished.reviewRating()).isEqualTo(Learning.ReviewRating.GOOD);
        assertThat(storedRating(session.id())).isEqualTo("GOOD");
        // R-601 no cambia: exactamente una observación, sin rating en ella.
        assertThat(learning.learningObservations(604001)).hasSize(1);
    }

    @Test
    void nullRatingOnReviewClosesAndStoresNull() {
        fixture(604002, "b".repeat(64));
        var session = startSession(604002, true);

        var finished = learning.endSession(session.id(), currentGeneration(),
                new Learning.EndSession(REFLECTION, true, false, CODE, Language.JAVA));

        assertThat(finished.finishedAt()).isNotNull();
        assertThat(finished.reviewRating()).isNull();
        assertThat(storedRating(session.id())).isNull();
    }

    @Test
    void invalidRatingIsRejectedWithoutClosing() {
        fixture(604003, "c".repeat(64));
        var session = startSession(604003, true);

        assertThatThrownBy(() -> learning.endSession(session.id(), currentGeneration(), end("PERFECT")))
                .isInstanceOfSatisfying(Api.class, error -> {
                    assertThat(error.status).isEqualTo(400);
                    assertThat(error.code).isEqualTo("entrada_invalida");
                });

        assertThat(learning.activeSession()).isNotNull();
        assertThat(learning.activeSession().id()).isEqualTo(session.id());
        assertThat(storedRating(session.id())).isNull();
        assertThat(learning.learningObservations(604003)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM revision WHERE problem_id=604003",
                Integer.class)).isZero();
    }

    @Test
    void ratingOnNonReviewSessionIsRejectedWithoutClosing() {
        // Semántica elegida en R-604: rechazar (400), no ignorar en silencio.
        fixture(604004, "d".repeat(64));
        var session = startSession(604004, false);

        assertThatThrownBy(() -> learning.endSession(session.id(), currentGeneration(), end("EASY")))
                .isInstanceOfSatisfying(Api.class, error -> assertThat(error.status).isEqualTo(400));

        assertThat(learning.activeSession()).isNotNull();
        assertThat(storedRating(session.id())).isNull();
        assertThat(learning.learningObservations(604004)).isEmpty();
    }

    @Test
    void duplicateCloseDoesNotChangeStoredRating() {
        fixture(604005, "e".repeat(64));
        var session = startSession(604005, true);
        var first = learning.endSession(session.id(), currentGeneration(), end("GOOD"));

        var again = learning.endSession(session.id(), currentGeneration(),
                new Learning.EndSession(REFLECTION, true, true, "// otro código", Language.JAVA, "EASY"));

        assertThat(again.finishedAt()).isEqualTo(first.finishedAt());
        assertThat(again.reviewRating()).isEqualTo(Learning.ReviewRating.GOOD);
        assertThat(storedRating(session.id())).isEqualTo("GOOD");
        assertThat(learning.learningObservations(604005)).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM revision WHERE problem_id=604005",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void duplicateCloseWithInvalidRatingIsRejectedAndRatingUnchanged() {
        fixture(604006, "f".repeat(64));
        var session = startSession(604006, true);
        learning.endSession(session.id(), currentGeneration(), end("HARD"));

        assertThatThrownBy(() -> learning.endSession(session.id(), currentGeneration(), end("good")))
                .isInstanceOfSatisfying(Api.class, error -> assertThat(error.status).isEqualTo(400));
        assertThat(storedRating(session.id())).isEqualTo("HARD");
    }

    @Test
    void backupV3RoundtripPreservesRatingAndV2RestoresNull() {
        fixture(604007, "1".repeat(64));
        var session = startSession(604007, true);
        learning.endSession(session.id(), currentGeneration(), end("HARD"));

        var export = backup.export();
        var sessions = export.path("tables").path("practice_session");
        assertThat(sessions.size()).isEqualTo(1);
        assertThat(sessions.get(0).path("review_rating").asText()).isEqualTo("HARD");

        // v3 íntegra sobrevive al roundtrip (borrado explícito + restauración).
        backup.delete(currentGeneration(), "BORRAR");
        backup.restore(currentGeneration(), export);
        assertThat(storedRating(session.id())).isEqualTo("HARD");

        // La misma copia degradada a v2 (sin learning_observation ni
        // review_rating, como una copia previa a V12) restaura con null.
        var v2 = export.deepCopy();
        ((ObjectNode) v2).put("version", 2);
        ((ObjectNode) v2.path("tables")).remove("learning_observation");
        v2.path("tables").path("practice_session").forEach(row -> ((ObjectNode) row).remove("review_rating"));

        backup.delete(currentGeneration(), "BORRAR");
        backup.restore(currentGeneration(), v2);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM practice_session WHERE id=? AND finished_at IS NOT NULL",
                Integer.class, session.id())).isEqualTo(1);
        assertThat(storedRating(session.id())).isNull();
    }

    @Test
    void endSessionJsonWithoutRatingStillDeserializes() throws Exception {
        // Aditivo para el cliente actual: sin reviewRating llega null y el
        // cierre de repaso sigue siendo posible sin valoración.
        var without = json.readValue("""
                {"reflection":"x","autonomous":true,"scheduleReview":false,"code":"c","language":"JAVA"}
                """, Learning.EndSession.class);
        assertThat(without.reviewRating()).isNull();

        var with = json.readValue("""
                {"reflection":"x","autonomous":true,"scheduleReview":false,"code":"c","language":"JAVA","reviewRating":"EASY"}
                """, Learning.EndSession.class);
        assertThat(with.reviewRating()).isEqualTo("EASY");
    }

    @Test
    void simulationNeverAltersStoredReviewAt() {
        fixture(604008, "2".repeat(64));
        jdbc.update("""
                INSERT INTO study(problem_id,version,work,favorite,notes,review_at,private_statement)
                VALUES (?,gen_random_uuid(),'REVIEW',false,'',?,'')
                """, 604008, LocalDate.of(2026, 12, 20));

        var results = ReviewSimulation.compare(new ReviewSimulation.Profile(
                42L, 40, 180, java.util.List.of(2, 7, 21), 0.90));

        assertThat(results).hasSize(2);
        assertThat(jdbc.queryForObject("SELECT review_at FROM study WHERE problem_id=604008",
                LocalDate.class)).isEqualTo(LocalDate.of(2026, 12, 20));
    }
}
