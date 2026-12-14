package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Evaluación temporal real (fase 4, #58) sobre PostgreSQL 17: extracción sin fuga
 * desde learning_observation/practice_session hacia TemporalEvaluation, con
 * conceptos canónicos, deduplicación de testigos/sesiones solapadas y abstención
 * Elo sin ancla congelada. predictAt=started_at, availableAt=finished_at.
 */
@Testcontainers
class TemporalTrialsTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static JdbcTemplate jdbc;
    private static Db db;
    private static TemporalTrials trials;

    private static final OffsetDateTime T0 = OffsetDateTime.parse("2026-01-01T00:00:00Z");

    @BeforeAll
    static void setupDatabase() {
        postgres.start();
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        org.flywaydb.core.Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration").load().migrate();
        db = new Db(jdbc, new ObjectMapper(),
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
        trials = new TemporalTrials(db);
    }

    @AfterAll
    static void teardown() {
        if (postgres != null) postgres.stop();
    }

    @BeforeEach
    void cleanup() {
        jdbc.update("DELETE FROM elo_anchor");
        jdbc.update("DELETE FROM learning_observation");
        jdbc.update("DELETE FROM practice_session");
        jdbc.update("DELETE FROM problem");
    }

    private void problem(int id) {
        jdbc.update("INSERT INTO problem(id,title,personal_only) VALUES (?, 'Reto sintético temporal', false)", id);
    }

    private UUID observation(int problemId, String concept, OffsetDateTime startedAt,
                             OffsetDateTime finishedAt, String classificationVersion, String attemptId) {
        UUID sessionId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO practice_session(id,problem_id,goal,minutes,review,reflection,autonomous,started_at,finished_at)
                VALUES (?,?,'',25,false,'reflexión sintética',true,?,?)
                """, sessionId, problemId, startedAt, finishedAt);
        String evidence = attemptId == null ? "[]"
                : "[{\"executionId\":\"" + UUID.randomUUID() + "\",\"attemptId\":\"" + attemptId
                        + "\",\"testId\":\"" + UUID.randomUUID() + "\",\"outcome\":\"MATCH\"}]";
        jdbc.update("""
                INSERT INTO learning_observation(session_id,problem_id,started_at,finished_at,is_review,
                    reflection_length,concept,classification_status,classification_source_version,
                    classification_version,reviewed_source,policy_version,decision,category,reasons,evidence)
                VALUES (?,?,?, ?,false,10,?,'REVIEWED',?,?,'src','oportunidades-v1','INCLUDED','AUTONOMOUS_SOLVED','["ok"]'::jsonb,CAST(? AS jsonb))
                """, sessionId, problemId, startedAt, finishedAt, concept,
                classificationVersion == null ? null : "src", classificationVersion, evidence);
        return sessionId;
    }

    private UUID reviewSession(int problemId, String rating, OffsetDateTime startedAt, OffsetDateTime finishedAt) {
        UUID sessionId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO practice_session(id,problem_id,goal,minutes,review,reflection,autonomous,started_at,finished_at,review_rating)
                VALUES (?,?,'',25,true,'reflexión sintética',true,?,?,?)
                """, sessionId, problemId, startedAt, finishedAt, rating);
        return sessionId;
    }

    @Test
    void bktExtractionIsCanonicalDeduplicatedAndSingleClassIsInsufficient() {
        problem(580001);
        String attempt = UUID.randomUUID().toString();
        // Solapadas con el mismo testigo: solo la primera (por finished_at) entra.
        var first = observation(580001, "bucles", T0, T0.plusHours(6), "v1", attempt);
        observation(580001, "Bucles", T0.plusHours(3), T0.plusHours(9), "v1", attempt);
        // Tercera, ya sin solape ni testigo repetido.
        var third = observation(580001, "Bucles", T0.plusDays(1), T0.plusDays(1).plusHours(6), "v1", null);
        // Fuera de ventana: no se predice.
        observation(580001, "Bucles", T0.plusDays(10), T0.plusDays(10).plusHours(1), "v1", null);

        var report = trials.bkt(T0.minusDays(1), T0.plusDays(3));
        assertThat(report.support()).isEqualTo(TemporalEvaluation.Support.INSUFFICIENT);
        assertThat(report.metrics()).isNull();
        assertThat(report.predictions()).hasSize(2);
        assertThat(report.predictions().get(0).id()).isEqualTo(first.toString());
        assertThat(report.predictions().get(0).model()).isCloseTo(0.41, org.assertj.core.api.Assertions.offset(1e-12));
        assertThat(report.predictions().get(0).baseline()).isEqualTo(0.5);
        assertThat(report.predictions().get(1).id()).isEqualTo(third.toString());
        // La primera ya estaba disponible (finished < started de la tercera): entra en el estado.
        assertThat(report.predictions().get(1).model()).isCloseTo(0.696829268292683,
                org.assertj.core.api.Assertions.offset(1e-9));
        assertThat(report.predictions().get(1).baseline()).isEqualTo(2.0 / 3.0);
        assertThat(report.pending()).isZero();
    }

    @Test
    void eloExtractionUsesOnlyFrozenAnchorAndAbstainsOtherwise() {
        problem(580002);
        problem(580003);
        // Ancla congelada por (problema, classification_version): nivel 3 -> D=1200.
        jdbc.update("""
                INSERT INTO elo_anchor(problem_id,anchor_key,policy_version,reviewed_source,
                    classification_source_version,classification_version,level,difficulty)
                VALUES (580002,'version-anclada','elo-v1','src','src','version-anclada',3,1200)
                """);
        var anchored = observation(580002, "Bucles", T0, T0.plusHours(2), "version-anclada", null);
        // Sin fila de ancla para su versión congelada: abstención, nunca nivel vigente inventado.
        var unanchored = observation(580003, "Bucles", T0.plusDays(1), T0.plusDays(1).plusHours(2),
                "version-sin-ancla", null);

        var report = trials.elo(T0.minusDays(1), T0.plusDays(3));
        assertThat(report.abstentions()).isEqualTo(1);
        assertThat(report.predictions()).singleElement().satisfies(prediction -> {
            assertThat(prediction.id()).isEqualTo(anchored.toString());
            assertThat(prediction.model()).isEqualTo(0.5);
            assertThat(prediction.correct()).isTrue();
        });
        assertThat(report.support()).isEqualTo(TemporalEvaluation.Support.INSUFFICIENT);
        assertThat(report.metrics()).isNull();
        assertThat(unanchored).isNotNull();
    }

    @Test
    void fsrsExtractionOnlyRatedReviewsAndAgainsAreNotRemembered() {
        problem(580004);
        var first = reviewSession(580004, "GOOD", T0, T0.plusHours(1));
        var second = reviewSession(580004, "AGAIN", T0.plusDays(5), T0.plusDays(5).plusHours(1));
        // Sin valoración: nunca entra.
        jdbc.update("""
                INSERT INTO practice_session(id,problem_id,goal,minutes,review,reflection,autonomous,started_at,finished_at)
                VALUES (?,580004,'',25,true,'reflexión sintética',true,?,?)
                """, UUID.randomUUID(), T0.plusDays(2), T0.plusDays(2).plusHours(1));

        var report = trials.fsrs(T0.minusDays(1), T0.plusDays(10));
        assertThat(report.abstentions()).isEqualTo(1); // la primera valoración no tiene estado previo
        assertThat(report.predictions()).singleElement().satisfies(prediction -> {
            assertThat(prediction.id()).isEqualTo(second.toString());
            assertThat(prediction.correct()).isFalse(); // AGAIN = no recuerdo declarado
        });
        assertThat(report.support()).isEqualTo(TemporalEvaluation.Support.INSUFFICIENT);
        assertThat(report.metrics()).isNull();
        assertThat(first).isNotNull();
    }

    @Test
    void windowMustBeNonEmptyAndNotInTheFuture() {
        assertThatThrownBy(() -> trials.bkt(T0.plusDays(1), T0))
                .isInstanceOfSatisfying(Api.class, api -> assertThat(api.status).isEqualTo(400));
        assertThatThrownBy(() -> trials.elo(T0, OffsetDateTime.now().plusDays(1)))
                .isInstanceOfSatisfying(Api.class, api -> assertThat(api.status).isEqualTo(400));
    }

    @Test
    void endpointExposesTemporalEvaluationAndRejectsBadWindowOrModel() throws Exception {
        problem(580005);
        observation(580005, "Bucles", T0, T0.plusHours(2), "v1", null);

        var practice = new Practice(db);
        var catalog = new Catalog(db, practice);
        var learning = new Learning(db, catalog, practice);
        var api = new WorkspaceApi(catalog, practice, null, null, learning, null, null, null, null, null,
                null, null, null, null, null, null, trials);
        var mvc = MockMvcBuilders.standaloneSetup(api).setControllerAdvice(new ApiErrors()).build();

        mvc.perform(get("/api/v1/learning/temporal/bkt")
                        .param("from", T0.minusDays(1).toString()).param("until", T0.plusDays(2).toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.support").value("INSUFFICIENT"))
                .andExpect(jsonPath("$.metrics").doesNotExist())
                .andExpect(jsonPath("$.predictions.length()").value(1));

        mvc.perform(get("/api/v1/learning/temporal/elo")
                        .param("from", T0.plusDays(2).toString()).param("until", T0.toString()))
                .andExpect(status().isBadRequest());

        mvc.perform(get("/api/v1/learning/temporal/otro")
                        .param("from", T0.minusDays(1).toString()).param("until", T0.plusDays(2).toString()))
                .andExpect(status().isBadRequest());
    }
}
