package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.List;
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
 * Evaluación derivada sobre las observaciones elegibles reales (R-603) en
 * PostgreSQL 17: la elegibilidad es la de {@code BktShadow} (las filas REVIEW
 * o EXCLUDED sembradas no entran en ningún conteo) y, sin negativos en v1, el
 * veredicto real es de soporte insuficiente aunque crezcan los conteos.
 */
@Testcontainers
class BktEvaluationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static JdbcTemplate jdbc;
    private static BktEvaluation evaluation;

    private static final OffsetDateTime BASE = OffsetDateTime.parse("2026-01-01T10:00:00Z");

    @BeforeAll
    static void setupDatabase() {
        postgres.start();
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        var json = new ObjectMapper();
        var transactionTemplate = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        org.flywaydb.core.Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration").load().migrate();
        evaluation = new BktEvaluation(new Db(jdbc, json, transactionTemplate));
    }

    @AfterAll
    static void teardown() {
        if (postgres != null) postgres.stop();
    }

    @BeforeEach
    void cleanup() {
        jdbc.update("DELETE FROM bkt_shadow_snapshot");
        jdbc.update("DELETE FROM learning_observation");
        jdbc.update("DELETE FROM practice_session");
        jdbc.update("DELETE FROM problem");
        jdbc.update("UPDATE workspace SET settings='{}'::jsonb");
    }

    private void problem(int id) {
        jdbc.update("INSERT INTO problem(id,title,personal_only) VALUES (?, 'Reto sintético R-603', false)", id);
    }

    private UUID observation(int problemId, String concept, String decision, String category,
                             OffsetDateTime finishedAt) {
        return observation(problemId, concept, decision, category, finishedAt, null);
    }

    private UUID observation(int problemId, String concept, String decision, String category,
                             OffsetDateTime finishedAt, String attemptId) {
        UUID sessionId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO practice_session(id,problem_id,goal,minutes,review,reflection,autonomous,started_at,finished_at)
                VALUES (?,?,'',25,false,'reflexión sintética',true,?,?)
                """, sessionId, problemId, finishedAt.minusHours(1), finishedAt);
        String evidence = attemptId == null ? "[]"
                : "[{\"executionId\":\"" + UUID.randomUUID() + "\",\"attemptId\":\"" + attemptId
                        + "\",\"testId\":\"" + UUID.randomUUID() + "\",\"outcome\":\"MATCH\"}]";
        jdbc.update("""
                INSERT INTO learning_observation(session_id,problem_id,started_at,finished_at,is_review,
                    reflection_length,concept,classification_status,policy_version,decision,category,reasons,evidence)
                VALUES (?,?,?, ?,false,10,?,'REVIEWED','oportunidades-v1',?,?,'["ok"]'::jsonb,CAST(? AS jsonb))
                """, sessionId, problemId, finishedAt.minusHours(1), finishedAt, concept, decision, category, evidence);
        return sessionId;
    }

    private double expectedAfterCorrects(int corrects) {
        double p = 0.30;
        for (int i = 0; i < corrects; i++) {
            double q = p * (1 - 0.10) / (p * (1 - 0.10) + (1 - p) * 0.20);
            p = q + (1 - q) * 0.15;
        }
        return p;
    }

    @Test
    void evaluationIgnoresReviewExcludedAndProvisional() {
        problem(603001);
        observation(603001, "Bucles", "INCLUDED", "AUTONOMOUS_SOLVED", BASE);
        observation(603001, "Bucles", "INCLUDED", "ASSISTED_SOLVED", BASE.plusDays(1));
        observation(603001, "Bucles", "INCLUDED", "REVIEW", BASE.plusDays(2));
        observation(603001, null, "EXCLUDED", "INSUFFICIENT_EVIDENCE", BASE.plusDays(3));
        var provisional = observation(603001, "Bucles", "INCLUDED", "AUTONOMOUS_SOLVED", BASE.plusDays(4));
        jdbc.update("UPDATE learning_observation SET classification_status='PROVISIONAL' WHERE session_id=?",
                provisional);
        // Día propio sin solape: la deduplicación por testigo/sesiones del mismo
        // reto es la semántica vigente y dos sesiones idénticas contarían una vez.
        observation(603001, "Arrays", "INCLUDED", "AUTONOMOUS_SOLVED", BASE.plusDays(5));

        var report = evaluation.evaluate("Bucles");
        assertThat(report.mode()).isEqualTo("shadow");
        assertThat(report.calibrated()).isFalse();
        assertThat(report.policyVersion()).isEqualTo("bkt-v1");
        assertThat(report.baseline()).isEqualTo(BktEvaluator.BASELINE);
        assertThat(report.minSupport()).isEqualTo(30);
        var bucles = report.concepts().getFirst();
        assertThat(bucles.n()).isEqualTo(2);
        assertThat(bucles.correct()).isEqualTo(2);
        assertThat(bucles.currentMastery()).isEqualTo(expectedAfterCorrects(2));
        assertThat(bucles.supported()).isFalse();
        assertThat(bucles.metrics()).isNull();
        assertThat(bucles.verdict()).isEqualTo(BktEvaluator.Verdict.INSUFFICIENT_SUPPORT);
        // Global: solo 3 elegibles y de una sola clase ⇒ sin métricas afirmadas.
        assertThat(report.totalObservations()).isEqualTo(2);
        assertThat(report.globalSupported()).isFalse();
        assertThat(report.globalMetrics()).isNull();
        assertThat(report.calibrationBands()).hasSize(10);
        assertThat(report.calibrationBands().stream().mapToInt(BktEvaluator.Band::n).sum()).isEqualTo(2);

        var all = evaluation.evaluate(null);
        assertThat(all.concepts()).extracting(BktEvaluator.ConceptResult::concept)
                .containsExactlyInAnyOrder("Arrays", "Bucles");
        assertThat(all.totalObservations()).isEqualTo(3);
        assertThat(all.totalConcepts()).isEqualTo(2);
        assertThat(all.truncated()).isFalse();
    }

    @Test
    void manyRealCorrectOnlyObservationsAreStillInconclusive() {
        problem(603002);
        for (int i = 0; i < 40; i++) {
            observation(603002, "Bucles", "INCLUDED", "AUTONOMOUS_SOLVED", BASE.plusDays(i));
        }

        var report = evaluation.evaluate("Bucles");
        var bucles = report.concepts().getFirst();
        assertThat(bucles.n()).isEqualTo(40);
        assertThat(bucles.correct()).isEqualTo(40);
        // n≥30 pero sin clase de fallo: la evaluación real sigue sin concluir (v1 sin negativos).
        assertThat(bucles.supported()).isFalse();
        assertThat(bucles.metrics()).isNull();
        assertThat(bucles.meanModelPrediction()).isNotNull();
        assertThat(report.globalMetrics()).isNull();
        assertThat(report.globalVerdict()).isEqualTo(BktEvaluator.Verdict.INSUFFICIENT_SUPPORT);
        // La evaluación es derivada y de solo lectura: no reproyecta el snapshot de sombra.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM bkt_shadow_snapshot", Integer.class)).isZero();
    }

    @Test
    void canonicalAliasesWithSharedWitnessCountOnceLikeShadow() {
        // Contraejemplo Astra H: dos sesiones del mismo reto con «Bucles» y
        // «bucles» y el mismo testigo en la segunda ⇒ 1 concepto y 1 observación.
        problem(603010);
        String attempt = UUID.randomUUID().toString();
        observation(603010, "Bucles", "INCLUDED", "AUTONOMOUS_SOLVED", BASE, attempt);
        observation(603010, "bucles", "INCLUDED", "AUTONOMOUS_SOLVED", BASE.plusDays(1), attempt);

        var all = evaluation.evaluate(null);
        assertThat(all.totalConcepts()).isEqualTo(1);
        assertThat(all.totalObservations()).isEqualTo(1);
        assertThat(all.concepts()).singleElement().satisfies(result -> {
            assertThat(result.concept()).isEqualTo("Bucles");
            assertThat(result.n()).isEqualTo(1);
            assertThat(result.correct()).isEqualTo(1);
        });

        // La petición explícita se canonicaliza y el resultado usa el nombre canónico.
        var explicit = evaluation.evaluate("bucles");
        assertThat(explicit.concepts()).singleElement().satisfies(result -> {
            assertThat(result.concept()).isEqualTo("Bucles");
            assertThat(result.n()).isEqualTo(1);
        });
        assertThat(evaluation.evaluate("BUCLES").concepts().getFirst().concept()).isEqualTo("Bucles");
    }

    @Test
    void sharedWitnessWithExcludedFirstRowCountsZeroInEvaluationAndShadow() {
        // P2-2 (test cruzado): la deduplicación corre sobre TODAS las filas,
        // como en BktShadow/TemporalTrials. La primera fila (EXCLUDED) consume
        // el testigo compartido; la segunda (INCLUDED, mismo testigo) no cuenta
        // ni en la evaluación ni en la sombra.
        problem(603020);
        String attempt = UUID.randomUUID().toString();
        observation(603020, "Bucles", "EXCLUDED", "INSUFFICIENT_EVIDENCE", BASE, attempt);
        observation(603020, "Bucles", "INCLUDED", "AUTONOMOUS_SOLVED", BASE.plusDays(1), attempt);

        var all = evaluation.evaluate(null);
        assertThat(all.totalConcepts()).isZero();
        assertThat(all.totalObservations()).isZero();
        assertThat(evaluation.evaluate("Bucles").concepts().getFirst().n()).isZero();

        var shadowDb = new Db(jdbc, new ObjectMapper(),
                new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource())));
        assertThat(new BktShadow(shadowDb).readState("Bucles").observations()).isZero();
    }

    @Test
    void unknownConceptHasInitialStateWithNoCounts() {
        var report = evaluation.evaluate("ConceptoInexistente");
        var state = report.concepts().getFirst();
        assertThat(state.n()).isZero();
        assertThat(state.correct()).isZero();
        assertThat(state.meanModelPrediction()).isNull();
        assertThat(state.predictionStdDev()).isNull();
        assertThat(state.currentMastery()).isEqualTo(0.30);
        assertThat(state.nextPrediction()).isCloseTo(0.41, org.assertj.core.api.Assertions.offset(1e-12));
    }

    @Test
    void endpointReturnsEvaluationOverHttp() throws Exception {
        problem(603003);
        observation(603003, "Bucles", "INCLUDED", "AUTONOMOUS_SOLVED", BASE);

        Db dbWrapper = new Db(jdbc, new ObjectMapper(),
                new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource())));
        Practice practice = new Practice(dbWrapper);
        Catalog catalog = new Catalog(dbWrapper, practice);
        Learning learning = new Learning(dbWrapper, catalog, practice);
        var api = new WorkspaceApi(catalog, practice, null, null, learning, null,
                new Backup(dbWrapper, learning), null, null, null, new BktShadow(dbWrapper),
                new BktEvaluation(dbWrapper), null, null, null, null);
        var mvc = MockMvcBuilders.standaloneSetup(api).build();

        mvc.perform(get("/api/v1/learning/bkt/evaluation").param("concept", "Bucles"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("shadow"))
                .andExpect(jsonPath("$.calibrated").value(false))
                .andExpect(jsonPath("$.policyVersion").value("bkt-v1"))
                .andExpect(jsonPath("$.baseline").value(BktEvaluator.BASELINE))
                .andExpect(jsonPath("$.minSupport").value(30))
                .andExpect(jsonPath("$.concepts[0].concept").value("Bucles"))
                .andExpect(jsonPath("$.concepts[0].n").value(1))
                .andExpect(jsonPath("$.concepts[0].correct").value(1))
                .andExpect(jsonPath("$.concepts[0].metrics").value(nullValue()))
                .andExpect(jsonPath("$.concepts[0].verdict").value("INSUFFICIENT_SUPPORT"))
                .andExpect(jsonPath("$.globalMetrics").value(nullValue()))
                .andExpect(jsonPath("$.globalVerdict").value("INSUFFICIENT_SUPPORT"))
                .andExpect(jsonPath("$.calibrationBands").isArray())
                .andExpect(jsonPath("$.calibrationBands.length()").value(10));
    }
}
