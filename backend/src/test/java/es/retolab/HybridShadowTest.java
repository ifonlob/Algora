package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.offset;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Comparativa híbrida en sombra (R-609) sobre PostgreSQL 17 real
 * (Testcontainers, Flyway hasta V13): mismo pool que v2 por familia, top
 * híbrido con factores explicados junto a la elección de
 * {@code recomendaciones-v2}, factores de modelo ausentes como {@code null}
 * (nunca 0), y cero escrituras en {@code study} ni en el dashboard.
 */
@Testcontainers
class HybridShadowTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static JdbcTemplate jdbc;
    private static Db dbWrapper;
    private static Practice practice;
    private static Catalog catalog;
    private static Learning learning;
    private static BktShadow bktShadow;
    private static EloShadow eloShadow;
    private static FsrsShadow fsrsShadow;
    private static HybridShadow hybrid;

    @BeforeAll
    static void setupDatabase() {
        postgres.start();
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        var json = new ObjectMapper().registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        var transactionTemplate = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        org.flywaydb.core.Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration").load().migrate();
        dbWrapper = new Db(jdbc, json, transactionTemplate);
        practice = new Practice(dbWrapper);
        catalog = new Catalog(dbWrapper, practice);
        learning = new Learning(dbWrapper, catalog, practice);
        bktShadow = new BktShadow(dbWrapper);
        eloShadow = new EloShadow(dbWrapper, catalog);
        fsrsShadow = new FsrsShadow(dbWrapper);
        hybrid = new HybridShadow(dbWrapper, learning, catalog, bktShadow, eloShadow, fsrsShadow, new PrerequisiteGraph(dbWrapper));
    }

    @AfterAll
    static void teardown() {
        if (postgres != null) postgres.stop();
    }

    @BeforeEach
    void cleanup() {
        jdbc.update("DELETE FROM adaptive_choice");
        jdbc.update("DELETE FROM adaptive_decision");
        jdbc.update("DELETE FROM bkt_shadow_snapshot");
        jdbc.update("DELETE FROM elo_shadow_snapshot");
        jdbc.update("DELETE FROM elo_anchor");
        jdbc.update("DELETE FROM fsrs_shadow_snapshot");
        jdbc.update("DELETE FROM official_result WHERE problem_id BETWEEN 609000 AND 609999");
        jdbc.update("DELETE FROM learning_observation WHERE problem_id BETWEEN 609000 AND 609999");
        jdbc.update("DELETE FROM practice_session WHERE problem_id BETWEEN 609000 AND 609999");
        jdbc.update("DELETE FROM execution_case WHERE problem_id BETWEEN 609000 AND 609999");
        jdbc.update("DELETE FROM execution WHERE problem_id BETWEEN 609000 AND 609999");
        jdbc.update("DELETE FROM revision WHERE problem_id BETWEEN 609000 AND 609999");
        jdbc.update("DELETE FROM draft WHERE problem_id BETWEEN 609000 AND 609999");
        jdbc.update("DELETE FROM study WHERE problem_id BETWEEN 609000 AND 609999");
        jdbc.update("DELETE FROM test_case WHERE problem_id BETWEEN 609000 AND 609999");
        jdbc.update("DELETE FROM problem_source WHERE problem_id BETWEEN 609000 AND 609999");
        jdbc.update("DELETE FROM problem WHERE id BETWEEN 609000 AND 609999");
        jdbc.update("UPDATE workspace SET settings='{}'::jsonb");
    }

    private static String fingerprint(int id) {
        return String.format("%064d", id);
    }

    private void preferences(List<String> concepts) throws Exception {
        jdbc.update("UPDATE workspace SET settings=?::jsonb", new ObjectMapper().writeValueAsString(Map.of(
                "goal", "", "minutes", 25, "concepts", concepts,
                "intervals", List.of(2, 7, 21), "allowAi", false, "dismissed", List.of())));
    }

    /** Problema con clasificación revisada vigente (reviewed_source = huella actual) y muestra pública. */
    private void classified(int id, List<String> concepts, int level) throws Exception {
        String conceptsJson = new ObjectMapper().writeValueAsString(concepts);
        String pedagogy = "{\"level\":" + level + ",\"concepts\":" + conceptsJson
                + ",\"prerequisites\":[]}";
        jdbc.update("""
                INSERT INTO problem(id,title,personal_only,reviewed_source,pedagogy)
                VALUES (?, ?, false, ?, ?::jsonb)
                """, id, "Reto sintético " + id, fingerprint(id), pedagogy);
        jdbc.update("""
                INSERT INTO problem_source(problem_id,fingerprint,current,metadata)
                VALUES (?, ?, true, '{}'::jsonb)
                """, id, fingerprint(id));
        jdbc.update("""
                INSERT INTO test_case(problem_id,origin,name,stdin,expected,source_version,validation)
                VALUES (?,'PUBLIC','Muestra sintética','entrada','salida',?,'Fixture sintética')
                """, id, fingerprint(id));
    }

    /** Observación INCLUDED resuelta anclable (BKT + Elo) con la versión real de la revisada vigente. */
    private void observation(int problemId, String concept, OffsetDateTime finishedAt) {
        UUID sessionId = UUID.randomUUID();
        String version = catalog.reviewedLevel(problemId).version();
        // Testigo oficial AC genuino en la copia (E): sin él, una INCLUDED
        // con evidence vacía ya no es exportable/restaurable.
        var officialId = UUID.randomUUID();
        var witnessRevision = UUID.randomUUID();
        jdbc.update("INSERT INTO revision(id,problem_id,code,name,kind,language) "
                + "VALUES (?,?, 'class Solution {}','Testigo','RUN','JAVA')", witnessRevision, problemId);
        jdbc.update("INSERT INTO official_result(id,problem_id,revision_id,verdict,submitted_on,reference) "
                + "VALUES (?, ?, ?, 'AC', ?, 'ref-testigo')", officialId, problemId, witnessRevision,
                finishedAt.toLocalDate());
        String evidence = "[{\"officialId\":\"" + officialId + "\",\"outcome\":\"AC\"}]";
        jdbc.update("""
                INSERT INTO practice_session(id,problem_id,revision_id,goal,minutes,review,reflection,autonomous,started_at,finished_at)
                VALUES (?,?,?,'',25,false,'reflexión sintética',true,?,?)
                """, sessionId, problemId, witnessRevision, finishedAt.minusHours(1), finishedAt);
        jdbc.update("""
                INSERT INTO learning_observation(session_id,problem_id,revision_id,started_at,finished_at,is_review,
                    reflection_length,concept,classification_status,classification_source_version,
                    classification_version,reviewed_source,policy_version,decision,category,reasons,evidence)
                VALUES (?,?,?,?,?,false,10,?,'REVIEWED',?,?,?, 'oportunidades-v1','INCLUDED','AUTONOMOUS_SOLVED','["ok"]'::jsonb,CAST(? AS jsonb))
                """, sessionId, problemId, witnessRevision, finishedAt.minusHours(1), finishedAt, concept,
                fingerprint(problemId), version, fingerprint(problemId), evidence);
    }

    private void ratedReview(int problemId, OffsetDateTime finishedAt, String rating) {
        jdbc.update("""
                INSERT INTO practice_session(problem_id,goal,minutes,review,reflection,autonomous,started_at,finished_at,review_rating)
                VALUES (?,'' ,25,true,'reflexión sintética',true,?,?,?)
                """, problemId, finishedAt.minusHours(1), finishedAt, rating);
    }

    private String executionWitness(int problemId, String outcome) {
        String code = "class Solution {}";
        var revision = practice.addRevision(problemId, Language.JAVA, code, "Ejecución de prueba", "RUN", null);
        var execution = jdbc.queryForObject("""
                INSERT INTO execution(id,problem_id,revision_id,source_version,request_hash,state,comparator,profile,finished_at)
                VALUES (gen_random_uuid(),?,?,?,'fixture','DONE','lf-exacto-v1','{}'::jsonb,clock_timestamp()) RETURNING id
                """, UUID.class, problemId, revision.id(), fingerprint(problemId));
        jdbc.update("""
                INSERT INTO execution_case(problem_id,execution_id,test_id,attempt_id,position,result)
                SELECT ?,?,id,gen_random_uuid(),0,jsonb_build_object('outcome',?::text)
                FROM test_case WHERE problem_id=?
                """, problemId, execution, outcome, problemId);
        return code;
    }

    /** Ejecución DONE aislada en un instante dado (actividad reciente de 60 días). */
    private void executionAt(int problemId, OffsetDateTime finishedAt, String outcome) {
        var revision = practice.addRevision(problemId, Language.JAVA, "class Solution {}",
                "Ejecución de prueba", "RUN", null);
        var execution = jdbc.queryForObject("""
                INSERT INTO execution(id,problem_id,revision_id,source_version,request_hash,state,comparator,profile,created_at,finished_at)
                VALUES (gen_random_uuid(),?,?,?,'fixture','DONE','lf-exacto-v1','{}'::jsonb,?,?) RETURNING id
                """, UUID.class, problemId, revision.id(), fingerprint(problemId), finishedAt, finishedAt);
        jdbc.update("""
                INSERT INTO execution_case(problem_id,execution_id,test_id,attempt_id,position,result)
                SELECT ?,?,id,gen_random_uuid(),0,jsonb_build_object('outcome',?::text)
                FROM test_case WHERE problem_id=?
                """, problemId, execution, outcome, problemId);
    }

    private static void waitFor(CountDownLatch latch) {
        try {
            if (!latch.await(15, TimeUnit.SECONDS)) throw new AssertionError("Barrera de prueba sin liberar");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private void studyReviewAt(int problemId, LocalDate reviewAt) {
        jdbc.update("""
                INSERT INTO study(problem_id,version,work,favorite,notes,review_at,private_statement)
                VALUES (?,gen_random_uuid(),'REVIEW',false,'',?,'')
                """, problemId, reviewAt);
    }

    private static Hybrid.FactorContribution factor(Hybrid.ScoredCandidate candidate, String name) {
        return candidate.factors().stream().filter(f -> f.name().equals(name)).findFirst().orElseThrow();
    }

    private MockMvc recommendationEndpoints(AdaptiveDecisions decisions) {
        return recommendationEndpoints(decisions, hybrid);
    }

    private MockMvc recommendationEndpoints(AdaptiveDecisions decisions, HybridShadow ranking) {
        var workspace = new WorkspaceApi(catalog, practice, null, null, learning, null,
                null, null, null, null, bktShadow, null, eloShadow, fsrsShadow, ranking, null);
        var dashboard = new AdaptiveDecisionApi(decisions, learning, ranking, fsrsShadow, dbWrapper);
        return MockMvcBuilders.standaloneSetup(workspace, dashboard).setControllerAdvice(new ApiErrors())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(dbWrapper.json)).build();
    }

    private static double expectedMasteryAfterCorrects(int corrects) {
        double p = 0.30;
        for (int i = 0; i < corrects; i++) {
            double q = p * (1 - 0.10) / (p * (1 - 0.10) + (1 - p) * 0.20);
            p = q + (1 - q) * 0.15;
        }
        return p;
    }

    @Test
    void hybridDiffersFromV2WithinReinforceAndExplainsAbsentFactors() throws Exception {
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        classified(609201, List.of("Bucles"), 1);
        classified(609202, List.of("Arrays"), 1);
        preferences(List.of("Bucles", "Arrays"));
        // Maestría BKT de Bucles tras 3 aciertos elegibles; Arrays sin observaciones (AUSENTE, no 0).
        observation(609201, "Bucles", now.minusDays(20));
        observation(609201, "Bucles", now.minusDays(19));
        observation(609201, "Bucles", now.minusDays(18));

        var dashboardBefore = learning.dashboard();
        assertThat(dashboardBefore.suggestions()).extracting(Learning.Suggestion::problemId)
                .containsExactly(609201, 609202);

        var report = hybrid.shadow(now);

        assertThat(report.mode()).isEqualTo("shadow");
        assertThat(report.calibrated()).isFalse();
        assertThat(report.policyVersion()).isEqualTo("hibrido-v2");
        assertThat(report.weights().necesidad()).isEqualTo(Hybrid.WEIGHT_NECESIDAD);
        assertThat(report.deferredFactors()).isEmpty();
        assertThat(report.families()).extracting(HybridShadow.FamilyComparison::family)
                .containsExactly("REVIEW", "REINFORCE", "NEXT");

        var review = report.families().get(0);
        assertThat(review.hybrid()).isEmpty();
        assertThat(review.v2Suggestion()).isNull();
        assertThat(review.totalCandidates()).isZero();

        var reinforce = report.families().get(1);
        assertThat(reinforce.totalCandidates()).isEqualTo(2);
        assertThat(reinforce.v2Suggestion()).satisfies(suggestion -> {
            assertThat(suggestion.problemId()).isEqualTo(609201);
            assertThat(suggestion.family()).isEqualTo("REINFORCE");
            assertThat(suggestion.policyVersion()).isEqualTo("recomendaciones-v2");
            assertThat(suggestion.reasonCodes()).containsExactly("concepto_objetivo");
        });
        // v2 desempata por id (609201); el híbrido reordena dentro de la familia:
        // Arrays no tiene necesidad BKT (ausente) y renormiza sin arrastrar una maestría alta.
        assertThat(reinforce.hybrid()).extracting(Hybrid.ScoredCandidate::problemId)
                .containsExactly(609202, 609201);
        var top = reinforce.hybrid().get(0);
        assertThat(top.score()).isGreaterThan(reinforce.hybrid().get(1).score());
        assertThat(factor(top, "necesidad").present()).isFalse();
        assertThat(factor(top, "necesidad").value()).isNull();
        assertThat(factor(top, "repaso").present()).isFalse();
        assertThat(factor(top, "repaso").value()).isNull();
        assertThat(factor(top, "adecuacion").present()).isTrue();
        assertThat(factor(top, "adecuacion").value()).isBetween(0.0, 1.0);
        assertThat(factor(top, "novedad").value()).isEqualTo(1.0);
        assertThat(factor(top, "objetivo").value()).isEqualTo(1.0);
        assertThat(top.availableWeight()).isCloseTo(0.45, offset(1e-12));
        assertThat(top.personalizacion()).isEqualTo(Hybrid.PERSONALIZACION_PRESENTE);

        var second = reinforce.hybrid().get(1);
        assertThat(factor(second, "necesidad").present()).isTrue();
        assertThat(factor(second, "necesidad").value())
                .isCloseTo(1.0 - expectedMasteryAfterCorrects(3), offset(1e-12));
        assertThat(second.availableWeight()).isCloseTo(0.80, offset(1e-12));

        // NEXT conserva a su único candidato (el primero lo tomó REINFORCE en v2).
        var next = report.families().get(2);
        assertThat(next.hybrid()).extracting(Hybrid.ScoredCandidate::problemId).containsExactly(609202);
        assertThat(next.v2Suggestion().problemId()).isEqualTo(609202);

        // Sombra pura: ni study ni el dashboard cambian tras la comparativa.
        assertThat(learning.dashboard().suggestions()).isEqualTo(dashboardBefore.suggestions());
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM study WHERE problem_id BETWEEN 609000 AND 609999", Integer.class)).isZero();
    }

    @Test
    void goalFactorMatchesCanonicalAliases() throws Exception {
        // Astra H: el objetivo «Bucles» coincide con el primario «bucles».
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        classified(609301, List.of("bucles"), 1);
        preferences(List.of("Bucles"));
        // Actividad previa: sin ella el candidato caería en arranque en frío
        // (factores null por diseño, no por el matching de objetivo).
        observation(609301, "bucles", now.minusDays(20));
        executionWitness(609301, "MATCH");

        var report = hybrid.shadow(now);
        var candidate = report.families().stream()
                .flatMap(family -> family.hybrid().stream())
                .filter(scored -> scored.problemId() == 609301)
                .findFirst().orElseThrow();
        assertThat(factor(candidate, "objetivo").value()).isEqualTo(1.0);
    }

    @Test
    void repasoUsesVigenteDateFirstAndFsrsProposalOnlyAsFallback() throws Exception {
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        LocalDate today = now.withOffsetSameInstant(ZoneOffset.UTC).toLocalDate();
        classified(609301, List.of("Bucles"), 1);
        classified(609302, List.of("Arrays"), 1);
        preferences(List.of("Bucles", "Arrays"));
        // 609301: sin fecha vigente, con valoración de repaso hace 30 días (propuesta FSRS vencida).
        ratedReview(609301, now.minusDays(30), "GOOD");
        // 609302: fecha vigente dentro de 45 días (manda sobre cualquier propuesta).
        studyReviewAt(609302, today.plusDays(45));

        var report = hybrid.shadow(now);
        var reinforce = report.families().get(1);
        var byId = reinforce.hybrid().stream()
                .collect(java.util.stream.Collectors.toMap(Hybrid.ScoredCandidate::problemId, c -> c));

        assertThat(factor(byId.get(609301), "repaso").present()).isTrue();
        assertThat(factor(byId.get(609301), "repaso").value()).isEqualTo(1.0);
        assertThat(factor(byId.get(609302), "repaso").value()).isCloseTo(0.5, offset(1e-12));

        // FSRS jamás escribió la programación vigente.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM study WHERE problem_id=609301",
                Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT review_at FROM study WHERE problem_id=609302",
                LocalDate.class)).isEqualTo(today.plusDays(45));
    }

    @Test
    void fsrsDueWithoutVigenteDateEntersHybridReviewShownButFutureVigenteAndUnratedDoNot() throws Exception {
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        LocalDate today = now.withOffsetSameInstant(ZoneOffset.UTC).toLocalDate();
        int dueByFsrs = 609851, futureVigente = 609852, unrated = 609853;
        classified(dueByFsrs, List.of("Bucles"), 1);
        classified(futureVigente, List.of("Arrays"), 1);
        classified(unrated, List.of("Enteros"), 1);
        preferences(List.of("Bucles", "Arrays", "Enteros"));
        // GOOD hace 30 días sin fecha vigente: propuesta FSRS vencida → entra en REVIEW híbrido.
        ratedReview(dueByFsrs, now.minusDays(30), "GOOD");
        // Misma valoración, pero la fecha vigente futura manda: no entra por FSRS.
        ratedReview(futureVigente, now.minusDays(30), "GOOD");
        studyReviewAt(futureVigente, today.plusDays(45));
        // Sin valoración no hay propuesta FSRS ni entrada.

        var report = hybrid.shadow(now);
        var review = report.families().get(0);
        assertThat(review.hybrid()).extracting(Hybrid.ScoredCandidate::problemId)
                .containsExactly(dueByFsrs);
        // La sugerencia v2 REVIEW sigue siendo la convencional: aquí ninguna (sin vencidas vigentes).
        assertThat(review.v2Suggestion()).isNull();

        // Y es la sugerencia mostrada del dashboard principal híbrido.
        var decisions = new AdaptiveDecisions(dbWrapper, learning, hybrid);
        var api = new AdaptiveDecisionApi(decisions, learning, hybrid, fsrsShadow, dbWrapper);
        var node = api.dashboardMain();
        assertThat(node.path("suggestions").valueStream()
                .filter(s -> "REVIEW".equals(s.path("family").asText()))
                .map(s -> s.path("problemId").asInt())).containsExactly(dueByFsrs);
        assertThat(node.path("suggestions").valueStream()
                .filter(s -> "REVIEW".equals(s.path("family").asText()))
                .findFirst().orElseThrow().path("policyVersion").asText()).isEqualTo("hibrido-v2");

        // Jamás se escribió study.review_at desde FSRS.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM study WHERE problem_id=?",
                Integer.class, dueByFsrs)).isZero();
        assertThat(jdbc.queryForObject("SELECT review_at FROM study WHERE problem_id=?",
                LocalDate.class, futureVigente)).isEqualTo(today.plusDays(45));
    }

    @Test
    void nextUsesDirectPrerequisiteEvidenceOnlyWhenAllAreObserved() throws Exception {
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        classified(609411, List.of("Bucles"), 1);
        classified(609412, List.of("Arrays"), 2);
        classified(609413, List.of("Enteros"), 1);
        classified(609414, List.of("Arrays"), 2);
        preferences(List.of("Arrays"));
        observation(609411, "Bucles", now.minusDays(2));
        var before = hybrid.shadow(now).families().get(2).hybrid();
        assertThat(before).singleElement().satisfies(c ->
                assertThat(factor(c, "grafo_prerrequisitos").value()).isNull());
        observation(609413, "Enteros", now.minusDays(1));
        var after = hybrid.shadow(now).families().get(2).hybrid();
        assertThat(after).singleElement().satisfies(c ->
                assertThat(factor(c, "grafo_prerrequisitos").value()).isEqualTo(1.0));
    }

    @Test
    void coldStartDoesNotInventPersonalSignals() throws Exception {
        classified(609401, List.of("Bucles"), 1);
        preferences(List.of());
        var report = hybrid.shadow(OffsetDateTime.now(ZoneOffset.UTC));
        var candidates = report.families().stream().flatMap(f -> f.hybrid().stream()).toList();
        assertThat(candidates).isNotEmpty().allSatisfy(c -> assertThat(c.score()).isNull());
    }

    @Test
    void absentModelFactorsAreNullNotZeroAndHttpComparesWithV2() throws Exception {
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        classified(609401, List.of("Bucles"), 1);
        preferences(List.of("Bucles"));

        var report = hybrid.shadow(now);
        var reinforce = report.families().get(1);
        assertThat(reinforce.hybrid()).singleElement().satisfies(candidate -> {
            assertThat(candidate.problemId()).isEqualTo(609401);
            assertThat(factor(candidate, "necesidad").present()).isFalse();
            assertThat(factor(candidate, "necesidad").value()).isNull();
            assertThat(factor(candidate, "repaso").present()).isFalse();
            assertThat(factor(candidate, "repaso").value()).isNull();
            // Un nivel revisado no sustituye el historial del estudiante.
            assertThat(factor(candidate, "adecuacion").value()).isNull();
            assertThat(candidate.availableWeight()).isCloseTo(0.20, offset(1e-12));
        });
        assertThat(reinforce.v2Suggestion().problemId()).isEqualTo(609401);

        var api = new WorkspaceApi(catalog, practice, null, null, learning, null,
                null, null, null, null, bktShadow, null, eloShadow, fsrsShadow, hybrid, null);
        var jsonMapper = new ObjectMapper().registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        var mvc = MockMvcBuilders.standaloneSetup(api).setControllerAdvice(new ApiErrors())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(jsonMapper)).build();

        mvc.perform(get("/api/v1/learning/hybrid/shadow"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("shadow"))
                .andExpect(jsonPath("$.calibrated").value(false))
                .andExpect(jsonPath("$.policyVersion").value("hibrido-v2"))
                .andExpect(jsonPath("$.weights.necesidad").value(0.35))
                .andExpect(jsonPath("$.weights.adecuacion").value(0.25))
                .andExpect(jsonPath("$.weights.repaso").value(0.20))
                .andExpect(jsonPath("$.deferredFactors").isEmpty())
                .andExpect(jsonPath("$.weights.grafoPrerrequisitos").value(0.10))
                .andExpect(jsonPath("$.families[0].family").value("REVIEW"))
                .andExpect(jsonPath("$.families[0].hybrid").isEmpty())
                .andExpect(jsonPath("$.families[0].v2Suggestion").value(nullValue()))
                .andExpect(jsonPath("$.families[1].v2Suggestion.problemId").value(609401))
                .andExpect(jsonPath("$.families[1].v2Suggestion.policyVersion").value("recomendaciones-v2"))
                .andExpect(jsonPath("$.families[1].v2Suggestion.reasonCodes[0]").value("concepto_objetivo"))
                .andExpect(jsonPath("$.families[1].hybrid[0].problemId").value(609401))
                .andExpect(jsonPath("$.families[1].hybrid[0].personalizacion").value("PRESENTE"))
                .andExpect(jsonPath("$.families[1].hybrid[0].availableWeight").exists())
                .andExpect(jsonPath("$.families[1].hybrid[0].factors[0].name").value("necesidad"))
                .andExpect(jsonPath("$.families[1].hybrid[0].factors[0].value").value(nullValue()))
                .andExpect(jsonPath("$.families[1].hybrid[0].factors[0].present").value(false))
                .andExpect(jsonPath("$.families[1].hybrid[0].factors[0].weight").value(0.35))
                .andExpect(jsonPath("$.families[1].hybrid[0].factors[2].name").value("repaso"))
                .andExpect(jsonPath("$.families[1].hybrid[0].factors[2].value").value(nullValue()));

        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM study WHERE problem_id BETWEEN 609000 AND 609999", Integer.class)).isZero();
    }

    @Test
    void explicitCaptureAndChoiceAreImmutableAndSurviveBackup() throws Exception {
        classified(609501, List.of("Bucles"), 1);
        preferences(List.of("Bucles"));
        var generation = learning.workspace().generation();
        var decisions = new AdaptiveDecisions(dbWrapper, learning, hybrid);
        var id = UUID.randomUUID();
        var from = OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(1);
        hybrid.shadow(OffsetDateTime.now(ZoneOffset.UTC));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM adaptive_decision", Integer.class)).isZero();
        var saved = decisions.capture(generation, id);
        assertThat(decisions.followUp(id).outcome()).isEqualTo(AdaptiveDecisions.Outcome.PENDING);
        assertThatThrownBy(() -> jdbc.update("UPDATE adaptive_decision SET decided_at=now() WHERE id=?", id))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        preferences(List.of());
        assertThat(decisions.capture(generation, id)).isEqualTo(saved);
        assertThatThrownBy(() -> decisions.start(generation, id,
                new AdaptiveDecisions.Selection("REINFORCE", AdaptiveDecisions.Source.HYBRID, 609502)))
                .isInstanceOf(Api.class);
        var choice = new AdaptiveDecisions.Selection("REINFORCE", AdaptiveDecisions.Source.BASELINE, 609501);
        var session = decisions.start(generation, id, choice);
        assertThat(decisions.start(generation, id, choice).id()).isEqualTo(session.id());
        learning.pauseSession(session.id(), generation);
        assertThatThrownBy(() -> decisions.start(generation, id, choice))
                .isInstanceOfSatisfying(Api.class, e -> assertThat(e.status).isEqualTo(409));
        assertThat(decisions.followUp(id).outcome()).isEqualTo(AdaptiveDecisions.Outcome.PENDING);
        assertThat(learning.resumeSession(session.id(), generation)).isEqualTo(session);
        assertThat(decisions.start(generation, id, choice)).isEqualTo(session);
        assertThat(decisions.followUp(id).outcome()).isEqualTo(AdaptiveDecisions.Outcome.PENDING);
        var chosenAt = jdbc.queryForObject("SELECT chosen_at FROM adaptive_choice WHERE decision_id=?",
                OffsetDateTime.class, id);
        assertThat(decisions.evaluate(from, chosenAt).stream().filter(r -> r.family().equals("REINFORCE")))
                .singleElement().satisfies(r -> assertThat(r.pending()).isEqualTo(1));
        assertThat(decisions.evaluate(from, OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(1)).stream()
                .filter(r -> r.family().equals("REINFORCE"))).singleElement().satisfies(r -> assertThat(r.paired()).isEqualTo(1));
        learning.endSession(session.id(), generation, new Learning.EndSession("", false, false, null, null));
        assertThat(decisions.followUp(id)).isEqualTo(new AdaptiveDecisions.FollowUp(session.id(), null,
                AdaptiveDecisions.Outcome.UNKNOWN, null));
        assertThatThrownBy(() -> decisions.start(generation, id, choice))
                .isInstanceOf(Api.class);
        var backup = new Backup(dbWrapper, learning);
        var copy = backup.export();
        assertThat(copy.path("version").asInt()).isEqualTo(4);
        assertThat(copy.path("tables").path("adaptive_decision").get(0).path("model_versions").path("fsrs").asText())
                .isEqualTo(FsrsShadow.VERSION);
        var empty = backup.delete(generation, "BORRAR");
        assertThat(backup.export().path("version").asInt()).isEqualTo(3);
        var invalidCopy = copy.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) invalidCopy.path("tables").path("adaptive_choice").get(0))
                .put("family", "REVIEW");
        assertThatThrownBy(() -> backup.restore(empty.generation(), invalidCopy))
                .isInstanceOf(Api.class);
        var restored = backup.restore(empty.generation(), copy);
        assertThat(decisions.capture(restored.generation(), id)).isEqualTo(saved);
        assertThat(decisions.followUp(id).sessionId()).isEqualTo(session.id());
        assertThat(decisions.followUp(id).outcome()).isEqualTo(AdaptiveDecisions.Outcome.UNKNOWN);
    }

    @Test
    void onlyExplicitRecallCanBeNegativeAndIsNotASolveObservation() throws Exception {
        classified(609503, List.of("Bucles"), 1);
        studyReviewAt(609503, LocalDate.now().minusDays(1));
        var decisions = new AdaptiveDecisions(dbWrapper, learning, hybrid);
        UUID generation = learning.workspace().generation();
        UUID id = UUID.randomUUID();
        decisions.capture(generation, id);
        var selection = new AdaptiveDecisions.Selection("REVIEW", AdaptiveDecisions.Source.HYBRID, 609503);
        var session = decisions.start(generation, id, selection);
        learning.endSession(session.id(), generation,
                new Learning.EndSession("", false, false, "class Test {}", Language.JAVA, "AGAIN"));
        assertThat(decisions.followUp(id)).isEqualTo(new AdaptiveDecisions.FollowUp(session.id(), null,
                AdaptiveDecisions.Outcome.NEGATIVE, "DECLARED_RECALL"));
    }

    @Test
    void mainDashboardUsesHybridByDefaultCapturesOnceAndHonoursV2Preference() throws Exception {
        classified(609601, List.of("Bucles"), 1);
        preferences(List.of("Bucles"));
        var decisions = new AdaptiveDecisions(dbWrapper, learning, hybrid);
        var api = new AdaptiveDecisionApi(decisions, learning, hybrid, fsrsShadow, dbWrapper);
        var node = api.dashboardMain();
        assertThat(node.path("recommenderPolicy").asText()).isEqualTo("hibrido-v2");
        assertThat(node.path("decisionId").asText()).isNotBlank();
        assertThat(node.path("suggestions").valueStream()
                .anyMatch(s -> "hibrido-v2".equals(s.path("policyVersion").asText()))).isTrue();
        var firstId = node.path("decisionId").asText();
        assertThat(api.dashboardMain().path("decisionId").asText()).isEqualTo(firstId);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM adaptive_decision", Integer.class)).isEqualTo(1);
        var workspace = learning.workspace();
        var prefs = workspace.preferences();
        learning.preferences(workspace.generation(), workspace.preferencesVersion(),
                new Learning.Preferences(prefs.goal(), prefs.minutes(), prefs.concepts(), prefs.intervals(),
                        prefs.allowAi(), prefs.dismissed(), "recomendaciones-v2"));
        assertThat(api.dashboardMain().path("recommenderPolicy").asText()).isEqualTo("recomendaciones-v2");
    }

    @ParameterizedTest
    @CsvSource({
            "true,MATCH,AUTONOMOUS_SOLVED,false",
            "false,MATCH,ASSISTED_SOLVED,false",
            "true,DIFFERENT,INSUFFICIENT_EVIDENCE,false",
            "true,MATCH,AUTONOMOUS_SOLVED,true"
    })
    void firstCompletedSessionKeepsExplorationWithoutGoalsOrDueReviews(
            boolean autonomous, String outcome, String category, boolean personal) throws Exception {
        classified(609611, List.of("Entrada y salida"), 1);
        classified(609612, List.of("Entrada y salida"), 1);
        if (personal) {
            jdbc.update("""
                    INSERT INTO study(problem_id,version,work,favorite,notes,private_statement,
                        classification,classification_source_version)
                    SELECT id,gen_random_uuid(),'NEW',false,'','',pedagogy,reviewed_source FROM problem WHERE id=609611
                    """);
            jdbc.update("UPDATE problem SET reviewed_source=NULL,pedagogy=NULL WHERE id=609611");
        }
        var generation = learning.workspace().generation();
        var decisions = new AdaptiveDecisions(dbWrapper, learning, hybrid);
        var mvc = recommendationEndpoints(decisions);
        var cold = dbWrapper.parse(mvc.perform(get("/api/v1/learning/experiment/dashboard/main"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.coldStart").value(true))
                .andExpect(jsonPath("$.suggestions[0].problemId").value(609611))
                .andReturn().getResponse().getContentAsString());
        var coldId = UUID.fromString(cold.path("decisionId").asText());
        var session = decisions.start(generation, coldId,
                new AdaptiveDecisions.Selection("NEXT", AdaptiveDecisions.Source.HYBRID, 609611));
        String code = "class Solution {}";
        var revision = practice.addRevision(609611, Language.JAVA, code, "Ejecución de prueba", "RUN", null);
        var execution = jdbc.queryForObject("""
                INSERT INTO execution(id,problem_id,revision_id,source_version,request_hash,state,comparator,profile,finished_at)
                VALUES (gen_random_uuid(),609611,?,?,'fixture','DONE','lf-exacto-v1','{}'::jsonb,clock_timestamp()) RETURNING id
                """, UUID.class, revision.id(), fingerprint(609611));
        jdbc.update("""
                INSERT INTO execution_case(problem_id,execution_id,test_id,attempt_id,position,result)
                SELECT 609611,?,id,gen_random_uuid(),0,jsonb_build_object('outcome',?::text)
                FROM test_case WHERE problem_id=609611
                """, execution, outcome);
        var end = new Learning.EndSession("Reflexión de la primera sesión de prueba.", autonomous, false, code, Language.JAVA);
        learning.endSession(session.id(), generation, end);
        learning.endSession(session.id(), generation, end);
        boolean eligible = outcome.equals("MATCH");
        assertThat(learning.learningObservations(609611)).singleElement().satisfies(observation -> {
            assertThat(observation.category()).isEqualTo(category);
            if (personal) assertThat(observation.reviewedSource()).isNull();
        });
        // El ancla nace en el cierre, no en la primera lectura. Reclasificar
        // antes de la primera consulta no cambia la dificultad histórica.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM elo_anchor WHERE problem_id=609611", Integer.class))
                .isEqualTo(eligible ? 1 : 0);
        if (personal) {
            jdbc.update("UPDATE study SET classification=jsonb_set(classification,'{level}','3') WHERE problem_id=609611");
            assertThat(eloShadow.shadow().problems()).singleElement().satisfies(p -> assertThat(p.level()).isEqualTo(1));
        }
        assertThat(learning.dashboard().suggestions()).isEmpty();

        var after = dbWrapper.parse(mvc.perform(get("/api/v1/learning/experiment/dashboard/main"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.recommenderPolicy").value("hibrido-v2"))
                .andExpect(jsonPath("$.fallbackFamilies").isEmpty())
                .andExpect(jsonPath("$.coldStart").value(false))
                .andReturn().getResponse().getContentAsString());
        // Fase 6 (#60): sin aplicación autónoma vigente en 609611 (asistida o
        // sin MATCH), REINFORCE se rellena con ese reto practicado y NEXT
        // conserva la exploración; con aplicación autónoma, NEXT es primero.
        var shown = after.path("suggestions").valueStream()
                .map(s -> s.path("family").asText() + ":" + s.path("problemId").asInt()).toList();
        if (autonomous && eligible) {
            assertThat(shown).containsExactly("NEXT:609612");
        } else {
            assertThat(shown).containsExactly("REINFORCE:609611", "NEXT:609612");
        }
        var newId = UUID.fromString(after.path("decisionId").asText());
        assertThat(newId).isNotEqualTo(coldId);
        mvc.perform(get("/api/v1/learning/experiment/dashboard/main"))
                .andExpect(jsonPath("$.decisionId").value(newId.toString()));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM adaptive_decision", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM adaptive_choice", Integer.class)).isEqualTo(1);

        var shadow = hybrid.shadow(OffsetDateTime.now(ZoneOffset.UTC));
        var next = shadow.families().get(2).hybrid();
        assertThat(next).singleElement().satisfies(candidate -> {
            assertThat(candidate.problemId()).isEqualTo(609612);
            assertThat(factor(candidate, "necesidad").present()).isEqualTo(eligible);
            assertThat(factor(candidate, "adecuacion").present()).isEqualTo(eligible);
            assertThat(factor(candidate, "repaso").value()).isNull();
            assertThat(factor(candidate, "objetivo").value()).isNull();
            assertThat(factor(candidate, "grafo_prerrequisitos").value()).isNull();
            assertThat(candidate.availableWeight()).isCloseTo(eligible ? 0.70 : 0.10, offset(1e-12));
        });
    }

    @ParameterizedTest
    @CsvSource({
            "/learning/experiment/dashboard/main,elo_anchor",
            "/learning/hybrid/shadow,elo_shadow_snapshot"
    })
    void recommendationEndpointsSurviveConcurrentFirstEloProjection(String path, String projection) throws Exception {
        classified(609621, List.of("Bucles"), 1);
        classified(609622, List.of("Bucles"), 1);
        preferences(List.of("Bucles"));
        observation(609621, "Bucles", OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(1));
        if (projection.equals("elo_shadow_snapshot")) {
            jdbc.update("""
                    INSERT INTO elo_shadow_snapshot(policy_version,rating,applied,last_finished_at,last_session_id,params)
                    SELECT 'elo-v1',999,1,finished_at,session_id,'{}'::jsonb
                    FROM learning_observation WHERE problem_id=609621
                    """);
        }
        var mvc = recommendationEndpoints(new AdaptiveDecisions(dbWrapper, learning, hybrid));
        try (var executor = Executors.newSingleThreadExecutor()) {
            var result = dbWrapper.write(learning.workspace().generation(), () -> {
                if (projection.equals("elo_anchor")) eloShadow.rebuildAfterRestore();
                else jdbc.update("UPDATE elo_shadow_snapshot SET computed_at=clock_timestamp()");
                var response = executor.submit(() -> mvc.perform(get("/api/v1" + path)).andReturn());
                // La consulta debe completar incluso cuando el escritor aún
                // retiene la fila: volver a esperar y reintentar no basta.
                try {
                    return response.get(10, TimeUnit.SECONDS).getResponse();
                } catch (Exception failure) {
                    throw new AssertionError("El ranking esperó una escritura Elo", failure);
                }
            });
            var body = dbWrapper.parse(result.getContentAsString());
            assertThat(result.getStatus()).isEqualTo(200);
            if (path.endsWith("/main")) {
                assertThat(body.path("recommenderPolicy").asText())
                        .as("fallback %s", body.path("fallbackFamilies"))
                        .isEqualTo("hibrido-v2");
                assertThat(body.path("decisionId").isTextual()).isTrue();
            } else {
                assertThat(body.path("policyVersion").asText()).isEqualTo("hibrido-v2");
            }
        }
    }

    @Test
    void hybridRankingDoesNotMaterializeAnyModelEvenWhenAllHaveEvidence() throws Exception {
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        classified(609625, List.of("Bucles"), 1);
        preferences(List.of("Bucles"));
        observation(609625, "Bucles", now.minusDays(1));
        ratedReview(609625, now.minusDays(30), "GOOD");

        var candidate = hybrid.shadow(now).families().get(1).hybrid().getFirst();
        for (String name : List.of("necesidad", "adecuacion", "repaso")) {
            assertThat(factor(candidate, name).present()).as(name).isTrue();
        }
        for (String table : List.of("elo_anchor", "elo_shadow_snapshot", "bkt_shadow_snapshot", "fsrs_shadow_snapshot")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class)).as(table).isZero();
        }
    }

    @ParameterizedTest
    @CsvSource({"1,false", "8,false", "16,false", "32,false", "1,true", "8,true", "16,true", "32,true"})
    void simultaneousRecommendationReadsRemainHybridWithOrWithoutNewEvidence(
            int readers, boolean newEvidence) throws Exception {
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        classified(609626, List.of("Bucles"), 2);
        classified(609627, List.of("Arrays"), 2);
        preferences(List.of("Bucles", "Arrays"));
        observation(609626, "Bucles", now.minusDays(1));
        ratedReview(609626, now.minusDays(30), "GOOD");
        var mvc = recommendationEndpoints(new AdaptiveDecisions(dbWrapper, learning, hybrid));
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch ready = new CountDownLatch(readers + (newEvidence ? 1 : 0));
        try (var executor = Executors.newFixedThreadPool(readers + (newEvidence ? 1 : 0))) {
            Future<?> writer = newEvidence ? executor.submit(() -> {
                ready.countDown();
                if (!start.await(15, TimeUnit.SECONDS)) throw new AssertionError("barrera de inicio");
                dbWrapper.write(learning.workspace().generation(), () -> {
                    observation(609627, "Arrays", now.minusMinutes(1));
                    return null;
                });
                return null;
            }) : null;
            List<Future<?>> requests = new ArrayList<>();
            for (int i = 0; i < readers; i++) {
                requests.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(15, TimeUnit.SECONDS)) throw new AssertionError("barrera de inicio");
                    mvc.perform(get("/api/v1/learning/hybrid/shadow"))
                            .andExpect(status().isOk()).andExpect(jsonPath("$.policyVersion").value("hibrido-v2"));
                    mvc.perform(get("/api/v1/learning/experiment/dashboard/main"))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.recommenderPolicy").value("hibrido-v2"))
                            .andExpect(jsonPath("$.fallbackFamilies").isEmpty())
                            .andExpect(jsonPath("$.suggestions[0].policyVersion").value("hibrido-v2"))
                            .andExpect(jsonPath("$.decisionId").isString());
                    var elo = eloShadow.shadow();
                    int applied = elo.counts().applied();
                    assertThat(applied).isBetween(1, newEvidence ? 2 : 1);
                    assertThat(elo.problems()).hasSize(applied);
                    double ratingWithOne = 1200.0 + 32.0 / (1.0 + Math.pow(10.0, 200.0 / 400.0));
                    double ratingWithTwo = ratingWithOne + 32.0 / (1.0 + Math.pow(10.0, (ratingWithOne - 1000.0) / 400.0));
                    assertThat(elo.rating()).isCloseTo(applied == 1 ? ratingWithOne : ratingWithTwo, offset(1e-12));
                    return null;
                }));
            }
            assertThat(ready.await(15, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            if (writer != null) writer.get(30, TimeUnit.SECONDS);
            for (var request : requests) request.get(30, TimeUnit.SECONDS);
        }
        assertThat(eloShadow.shadow().counts().applied()).isEqualTo(newEvidence ? 2 : 1);
        for (String table : List.of("elo_anchor", "elo_shadow_snapshot", "bkt_shadow_snapshot", "fsrs_shadow_snapshot")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class)).as(table).isZero();
        }
    }

    @Test
    void restoreInFlightIsInvisibleToModelReadsUntilCommit() throws Exception {
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        classified(609628, List.of("Bucles"), 2);
        preferences(List.of("Bucles"));
        observation(609628, "Bucles", now.minusDays(1));
        var backup = new Backup(dbWrapper, learning);
        var copy = backup.export();
        var empty = backup.delete(learning.workspace().generation(), "BORRAR");
        try (var executor = Executors.newSingleThreadExecutor()) {
            dbWrapper.transaction(() -> {
                backup.restore(empty.generation(), copy);
                var reader = executor.submit(() -> {
                    var elo = eloShadow.shadow();
                    assertThat(elo.rating()).isEqualTo(1200.0);
                    assertThat(elo.counts().applied()).isZero();
                    var report = hybrid.shadow(now);
                    assertThat(report.families().stream().flatMap(f -> f.hybrid().stream()))
                            .allSatisfy(c -> assertThat(factor(c, "adecuacion").present()).isFalse());
                    return null;
                });
                try {
                    reader.get(10, TimeUnit.SECONDS);
                } catch (Exception failure) {
                    throw new AssertionError("La lectura anterior debe terminar sin esperar al restore", failure);
                }
                return null;
            });
        }
        assertThat(eloShadow.shadow().rating()).isCloseTo(1200.0 + 32.0 / (1.0 + Math.sqrt(10.0)), offset(1e-12));
        assertThat(hybrid.shadow(now).families().get(1).hybrid()).singleElement().satisfies(c ->
                assertThat(factor(c, "adecuacion").present()).isTrue());
    }

    @Test
    void rankingAlreadyReadCannotCaptureDecisionIntoRestoredGeneration() throws Exception {
        var backup = new Backup(dbWrapper, learning);
        var restoredCopy = backup.export(); // destino sin los datos del cuaderno que calcula el ranking
        classified(609629, List.of("Bucles"), 1);
        preferences(List.of("Bucles"));
        observation(609629, "Bucles", OffsetDateTime.now(ZoneOffset.UTC).minusDays(1));
        var oldGeneration = learning.workspace().generation();
        var read = new CountDownLatch(1);
        var continueRequest = new CountDownLatch(1);
        var pausedRanking = new HybridShadow(dbWrapper, learning, catalog, bktShadow, eloShadow, fsrsShadow,
                new PrerequisiteGraph(dbWrapper)) {
            @Override
            ShadowReport compute(OffsetDateTime computedAt) {
                var report = super.compute(computedAt);
                read.countDown();
                try {
                    if (!continueRequest.await(15, TimeUnit.SECONDS)) throw new AssertionError("restore sin commit");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
                return report;
            }
        };
        var mvc = recommendationEndpoints(new AdaptiveDecisions(dbWrapper, learning, pausedRanking), pausedRanking);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var response = executor.submit(() -> mvc.perform(get("/api/v1/learning/experiment/dashboard/main"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.fallbackFamilies[0]").value("CAPTURA"))
                    .andExpect(jsonPath("$.decisionId").value(nullValue()))
                    .andReturn());
            try {
                assertThat(read.await(15, TimeUnit.SECONDS)).isTrue();
                var empty = backup.delete(oldGeneration, "BORRAR");
                assertThat(backup.restore(empty.generation(), restoredCopy).generation()).isNotEqualTo(oldGeneration);
            } finally {
                continueRequest.countDown();
            }
            response.get(15, TimeUnit.SECONDS);
        }
        for (String table : List.of("adaptive_decision", "elo_anchor", "elo_shadow_snapshot")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class)).as(table).isZero();
        }
    }

    @Test
    void overlappingPracticeRequestsKeepBothClosuresWithoutPublishingGlobalEloCache() throws Exception {
        int first = 609632, second = 609633;
        classified(first, List.of("Bucles"), 3);
        classified(second, List.of("Arrays"), 3);
        var generation = learning.workspace().generation();
        var session = learning.startSession(generation, new Learning.StartSession(first, "", 25, false));
        var code = executionWitness(first, "MATCH");
        var paused = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        // La captura ya no pasa por Catalog.evidenceClassification (fase 4: una
        // sola consulta/foto en Learning); la pausa equivalente es justo tras
        // capturar la observación, aún dentro de la transacción de cierre.
        var pausingElo = new EloShadow(dbWrapper, catalog) {
            @Override
            void afterObservation(UUID sessionId, Catalog.ClassificationEvidence classification) {
                paused.countDown();
                waitFor(release);
                super.afterObservation(sessionId, classification);
            }
        };
        var firstLearning = new Learning(dbWrapper, catalog, practice, pausingElo, null);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var firstClose = executor.submit(() -> firstLearning.endSession(session.id(), generation,
                    new Learning.EndSession("Reflexión de la primera sesión.", true, false, code, Language.JAVA)));
            Future<Learning.Session> secondClose;
            try {
                waitFor(paused);
                secondClose = executor.submit(() -> {
                    var next = learning.startSession(generation, new Learning.StartSession(second, "", 25, false));
                    var nextCode = executionWitness(second, "MATCH");
                    return learning.endSession(next.id(), generation,
                            new Learning.EndSession("Reflexión de la segunda sesión.", true, false, nextCode, Language.JAVA));
                });
                // El índice de sesión abierta serializa el alta normal, no el lector Elo.
                await().atMost(Duration.ofSeconds(10)).until(() -> Boolean.TRUE.equals(jdbc.queryForObject("""
                        SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE datname=current_database()
                            AND wait_event_type='Lock' AND query LIKE 'INSERT INTO practice_session%')
                        """, Boolean.class)));
            } finally {
                release.countDown();
            }
            assertThat(firstClose.get(15, TimeUnit.SECONDS).finishedAt()).isNotNull();
            assertThat(secondClose.get(15, TimeUnit.SECONDS).finishedAt()).isNotNull();
        }
        var report = eloShadow.shadow();
        assertThat(report.counts()).isEqualTo(new EloShadow.Counts(2, 0, 0, 0, 0));
        assertThat(report.problems()).extracting(EloShadow.AppliedProblem::problemId).containsExactly(first, second);
        var anchors = jdbc.queryForList("""
                SELECT problem_id,anchor_key,policy_version,level,difficulty,reviewed_source,classification_version
                FROM elo_anchor ORDER BY problem_id
                """);
        assertThat(anchors).containsExactly(expectedAnchor(first), expectedAnchor(second));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM elo_shadow_snapshot", Integer.class)).isZero();
    }

    private Map<String, Object> expectedAnchor(int id) {
        String version = catalog.reviewedLevel(id).version();
        return Map.of("problem_id", id, "anchor_key", version, "policy_version", "elo-v1",
                "level", 3, "difficulty", 1200.0, "reviewed_source", fingerprint(id), "classification_version", version);
    }

    @ParameterizedTest
    @CsvSource({"/learning/elo/shadow,problems", "/learning/hybrid/shadow,families",
            "/learning/experiment/dashboard/main,suggestions"})
    void restoreBetweenModelReadsKeepsOneCompleteGeneration(String path, String reportField) throws Exception {
        int id = 609635, other = 609636;
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        classified(id, List.of("Bucles"), 1);
        classified(other, List.of("Arrays"), 1);
        preferences(List.of("Bucles", "Arrays"));
        observation(id, "Bucles", now.minusHours(1));
        observation(other, "Arrays", now.minusMinutes(1));
        ratedReview(id, now.minusHours(1), "EASY");
        var backup = new Backup(dbWrapper, learning);
        var nextCopy = backup.export();
        backup.delete(learning.workspace().generation(), "BORRAR");
        preferences(List.of("Bucles"));
        observation(id, "Bucles", now.minusDays(4));
        ratedReview(id, now.minusDays(40), "AGAIN");

        var ordinary = recommendationEndpoints(new AdaptiveDecisions(dbWrapper, learning, hybrid));
        var old = dbWrapper.parse(ordinary.perform(get("/api/v1" + path)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        var read = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pausedCatalog = new Catalog(dbWrapper, practice) {
            @Override
            ReviewedLevel reviewedLevel(int problemId) {
                read.countDown(); // las observaciones Elo ya se leyeron; la clasificación aún no.
                waitFor(release);
                return super.reviewedLevel(problemId);
            }
        };
        var pausedFsrs = new FsrsShadow(dbWrapper) {
            @Override
            ProblemShadow readState(int problemId, OffsetDateTime at) {
                read.countDown(); // Elo y BKT ya se leyeron; FSRS aún no.
                waitFor(release);
                return super.readState(problemId, at);
            }
        };
        var elo = new EloShadow(dbWrapper, pausedCatalog);
        // K1: la única lectura FSRS de la foto híbrida ocurre en
        // Learning.hybridSnapshot; la pausa se inyecta ahí (misma expectativa:
        // la petición en vuelo conserva la generación antigua completa).
        var pausedLearning = new Learning(dbWrapper, catalog, practice, eloShadow, pausedFsrs);
        var rank = new HybridShadow(dbWrapper, pausedLearning, catalog, bktShadow, eloShadow, pausedFsrs,
                new PrerequisiteGraph(dbWrapper));
        var api = new WorkspaceApi(catalog, practice, null, null, pausedLearning, null,
                backup, null, null, null, bktShadow, null, elo, fsrsShadow, rank, null);
        var dashboard = new AdaptiveDecisionApi(new AdaptiveDecisions(dbWrapper, pausedLearning, rank),
                pausedLearning, rank, fsrsShadow, dbWrapper);
        var mvc = MockMvcBuilders.standaloneSetup(api, dashboard).setControllerAdvice(new ApiErrors())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(dbWrapper.json)).build();
        try (var executor = Executors.newSingleThreadExecutor()) {
            var request = executor.submit(() -> mvc.perform(get("/api/v1" + path)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString());
            try {
                waitFor(read);
                var empty = backup.delete(learning.workspace().generation(), "BORRAR");
                backup.restore(empty.generation(), nextCopy);
            } finally {
                release.countDown();
            }
            var inFlight = dbWrapper.parse(request.get(15, TimeUnit.SECONDS));
            assertThat(inFlight.path(reportField)).isEqualTo(old.path(reportField));
            if (path.endsWith("/main")) {
                assertThat(inFlight.path("fallbackFamilies").get(0).asText()).isEqualTo("CAPTURA");
                assertThat(inFlight.path("decisionId").isNull()).isTrue();
            }
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM adaptive_decision", Integer.class)).isZero();
        var fresh = dbWrapper.parse(ordinary.perform(get("/api/v1" + path)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(fresh.path(reportField)).isNotEqualTo(old.path(reportField));
        assertThat(eloShadow.shadow().counts().applied()).isEqualTo(2);
        for (String table : List.of("elo_shadow_snapshot", "bkt_shadow_snapshot", "fsrs_shadow_snapshot")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class)).as(table).isZero();
        }
    }

    @ParameterizedTest
    @CsvSource({"bkt,true", "bkt,false", "fsrs,true", "fsrs,false"})
    void standaloneModelReadCannotAlterRestoredGeneration(String model, boolean oldEvidence) throws Exception {
        int id = 609634;
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        classified(id, List.of("Bucles"), 1);
        observation(id, "Bucles", now.minusDays(2));
        ratedReview(id, now.minusDays(2), "EASY");
        var backup = new Backup(dbWrapper, learning);
        var nextCopy = backup.export();
        backup.delete(learning.workspace().generation(), "BORRAR");
        if (oldEvidence) {
            observation(id, "Bucles", now.minusDays(5));
            observation(id, "Bucles", now.minusDays(4));
            ratedReview(id, now.minusDays(5), "AGAIN");
            ratedReview(id, now.minusDays(4), "AGAIN");
        }
        var read = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pausedBkt = new BktShadow(dbWrapper) {
            @Override
            State readState(String concept) {
                var state = super.readState(concept);
                read.countDown();
                waitFor(release);
                return state;
            }
        };
        var pausedFsrs = new FsrsShadow(dbWrapper) {
            @Override
            ProblemShadow readState(int problemId, OffsetDateTime at) {
                var state = super.readState(problemId, at);
                read.countDown();
                waitFor(release);
                return state;
            }
        };
        var api = new WorkspaceApi(catalog, practice, null, null, learning, null,
                backup, null, null, null, pausedBkt, null, eloShadow, pausedFsrs, hybrid, null);
        var mvc = MockMvcBuilders.standaloneSetup(api).setControllerAdvice(new ApiErrors())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(dbWrapper.json)).build();
        String table = model + "_shadow_snapshot";
        String query = "SELECT xmin::text,ctid::text,last_session_id FROM " + table;
        try (var executor = Executors.newSingleThreadExecutor()) {
            var request = executor.submit(() -> mvc.perform(get("/api/v1/learning/" + model + "/shadow")
                            .param("concept", "Bucles").param("problemId", String.valueOf(id)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath(model.equals("bkt") ? "$.states[0].observations" : "$.problems[0].ratingCount")
                            .value(oldEvidence ? 2 : 0)).andReturn());
            Map<String, Object> restoredRow;
            try {
                waitFor(read);
                var empty = backup.delete(learning.workspace().generation(), "BORRAR");
                backup.restore(empty.generation(), nextCopy);
                if (model.equals("bkt")) bktShadow.recompute("Bucles");
                else fsrsShadow.recompute(id, now);
                restoredRow = jdbc.queryForMap(query);
            } finally {
                release.countDown();
            }
            request.get(15, TimeUnit.SECONDS);
            assertThat(jdbc.queryForList(query)).containsExactly(restoredRow);
        }
    }

    @Test
    void brokenRankingCodeDoesNotMasqueradeAsConventionalSuccess() throws Exception {
        classified(609630, List.of("Bucles"), 1);
        preferences(List.of("Bucles"));
        var failingRead = new BktShadow(dbWrapper) {
            @Override
            State readState(String concept) {
                throw new IllegalStateException("Fallo de programación del fixture");
            }
        };
        var failingRank = new HybridShadow(dbWrapper, learning, catalog, failingRead, eloShadow, fsrsShadow,
                new PrerequisiteGraph(dbWrapper));
        recommendationEndpoints(new AdaptiveDecisions(dbWrapper, learning, failingRank), failingRank)
                .perform(get("/api/v1/learning/experiment/dashboard/main"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.detail").value("No se pudo completar la operación. Vuelve a intentarlo."))
                .andExpect(result -> assertThat(result.getResolvedException()).isInstanceOf(IllegalStateException.class));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM adaptive_decision", Integer.class)).isZero();
    }

    @ParameterizedTest
    @CsvSource({"40001,3", "23514,1"})
    void persistentReadFailureKeepsFallbackAndBoundsRetries(String sqlState, int attempts) throws Exception {
        classified(609631, List.of("Bucles"), 1);
        preferences(List.of("Bucles"));
        observation(609631, "Bucles", OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(1));
        var counter = new AtomicInteger();
        var failingRead = new BktShadow(dbWrapper) {
            @Override
            State readState(String concept) {
                assertThat(jdbc.queryForObject("SHOW transaction_read_only", String.class)).isEqualTo("on");
                assertThat(jdbc.queryForObject("SHOW transaction_isolation", String.class)).isEqualTo("repeatable read");
                counter.incrementAndGet();
                jdbc.execute("""
                        DO $$ BEGIN RAISE EXCEPTION 'Fallo controlado de lectura' USING ERRCODE = '%s'; END $$;
                        """.formatted(sqlState));
                throw new AssertionError("PostgreSQL debía abortar la lectura");
            }
        };
        var failingRank = new HybridShadow(dbWrapper, learning, catalog, failingRead, eloShadow, fsrsShadow,
                new PrerequisiteGraph(dbWrapper));
        recommendationEndpoints(new AdaptiveDecisions(dbWrapper, learning, failingRank), failingRank)
                .perform(get("/api/v1/learning/experiment/dashboard/main"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recommenderPolicy").value("recomendaciones-v2"))
                .andExpect(jsonPath("$.fallbackFamilies[0]").value("ALL"))
                .andExpect(jsonPath("$.suggestions[0].problemId").value(609631))
                .andExpect(jsonPath("$.fallbackReason").doesNotExist())
                .andExpect(jsonPath("$.decisionId").value(nullValue()));
        assertThat(counter.get()).isEqualTo(attempts);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM adaptive_decision", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM elo_anchor", Integer.class)).isZero();
    }

    @Test
    void futureReviewDateDoesNotClaimDueReviewAndUsesNeutralExplanationOutsideColdStart() throws Exception {
        // J: una fecha a 30 días da urgencia ≈0,667 (>0,25 histórico) pero no
        // está vencida ni es hoy: no puede decir «toca repasar». Sin ninguna
        // frase sobre umbral y fuera de arranque en frío, la explicación es
        // neutra y no afirma ausencia de evidencia ni falta de personalización.
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        LocalDate today = now.withOffsetSameInstant(ZoneOffset.UTC).toLocalDate();
        classified(609641, List.of("Bucles"), 1);
        preferences(List.of());
        executionAt(609641, now, "MATCH");
        studyReviewAt(609641, today.plusDays(30));

        var candidate = hybrid.shadow(now).families().get(1).hybrid().stream()
                .filter(c -> c.problemId() == 609641).findFirst().orElseThrow();
        assertThat(factor(candidate, "repaso").value()).isBetween(0.25, 0.99);
        assertThat(factor(candidate, "repaso").value()).isLessThan(1.0);

        var decisions = new AdaptiveDecisions(dbWrapper, learning, hybrid);
        var body = dbWrapper.parse(recommendationEndpoints(decisions)
                .perform(get("/api/v1/learning/experiment/dashboard/main"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.coldStart").value(false))
                .andReturn().getResponse().getContentAsString());
        assertThat(body.path("fallbackReason").isMissingNode()).isTrue();
        var shown = body.path("suggestions").valueStream()
                .filter(s -> s.path("problemId").asInt() == 609641).findFirst().orElseThrow();
        assertThat(shown.path("reason").asText())
                .doesNotContain("toca repasar este ejercicio")
                .doesNotContain("Exploración inicial")
                .doesNotContain("no hay evidencias")
                .contains("clasificación del catálogo")
                .contains("señales disponibles");
    }

    @Test
    void dueReviewDateClaimsReviewOnlyAtUrgencyOne() throws Exception {
        // J: con factor repaso == 1.0 (vencido) sí procede «toca repasar».
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        LocalDate today = now.withOffsetSameInstant(ZoneOffset.UTC).toLocalDate();
        classified(609642, List.of("Bucles"), 1);
        preferences(List.of());
        executionAt(609642, now, "MATCH");
        studyReviewAt(609642, today.minusDays(1));

        var candidate = hybrid.shadow(now).families().get(0).hybrid().stream()
                .filter(c -> c.problemId() == 609642).findFirst().orElseThrow();
        assertThat(factor(candidate, "repaso").value()).isEqualTo(1.0);

        var decisions = new AdaptiveDecisions(dbWrapper, learning, hybrid);
        var body = dbWrapper.parse(recommendationEndpoints(decisions)
                .perform(get("/api/v1/learning/experiment/dashboard/main"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        var shown = body.path("suggestions").valueStream()
                .filter(s -> s.path("problemId").asInt() == 609642 && "REVIEW".equals(s.path("family").asText()))
                .findFirst().orElseThrow();
        assertThat(shown.path("reason").asText()).contains("toca repasar este ejercicio");
    }

    @Test
    void coldStartKeepsExplorationExplanation() throws Exception {
        // J: «Exploración inicial…» solo en arranque en frío real.
        classified(609643, List.of("Bucles"), 1);
        preferences(List.of());
        var decisions = new AdaptiveDecisions(dbWrapper, learning, hybrid);
        var body = dbWrapper.parse(recommendationEndpoints(decisions)
                .perform(get("/api/v1/learning/experiment/dashboard/main"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.coldStart").value(true))
                .andReturn().getResponse().getContentAsString());
        assertThat(body.path("suggestions").get(0).path("reason").asText())
                .contains("Exploración inicial")
                .contains("aún no hay evidencias para personalizar");
    }

    @EnabledIfSystemProperty(named = "algora.benchmark", matches = "true")
    @ParameterizedTest
    @CsvSource({"5,5,5", "1000,250,40", "2000,500,40"})
    void readOnlyModelBenchmark(int observations, int reviews, int problems) throws Exception {
        int baseId = 609700;
        for (int id = baseId; id < baseId + problems; id++) classified(id, List.of("Bucles"), 1);
        preferences(List.of("Bucles"));
        jdbc.update("""
                WITH rows AS (
                    INSERT INTO practice_session(problem_id,goal,minutes,review,autonomous,started_at,finished_at)
                    SELECT ? + i % ?,'',25,false,true,
                        now()-interval '31 days'+i*interval '1 minute',
                        now()-interval '30 days'+i*interval '1 minute'
                    FROM generate_series(0,? - 1) g(i)
                    RETURNING id,problem_id,started_at,finished_at
                )
                INSERT INTO learning_observation(session_id,problem_id,started_at,finished_at,is_review,
                    reflection_length,concept,classification_status,classification_source_version,classification_version,
                    reviewed_source,policy_version,decision,category,reasons,evidence)
                SELECT id,problem_id,started_at,finished_at,false,10,'Bucles','REVIEWED',
                    lpad(problem_id::text,64,'0'),?,lpad(problem_id::text,64,'0'),'oportunidades-v1',
                    'INCLUDED','AUTONOMOUS_SOLVED','["ok"]'::jsonb,'[]'::jsonb
                FROM rows
                """, baseId, problems, observations, catalog.reviewedLevel(baseId).version());
        jdbc.update("""
                INSERT INTO practice_session(problem_id,goal,minutes,review,started_at,finished_at,review_rating)
                SELECT ? + i % ?,'',25,true,now()-interval '31 days'+i*interval '1 hour',
                    now()-interval '30 days'+i*interval '1 hour','GOOD'
                FROM generate_series(0,? - 1) g(i)
                """, baseId, problems, reviews);
        var mvc = recommendationEndpoints(new AdaptiveDecisions(dbWrapper, learning, hybrid));
        int samples = 35, warmup = 5;
        for (String endpoint : List.of("elo/shadow", "bkt/shadow", "fsrs/shadow", "experiment/dashboard/main")) {
            long[] times = new long[samples];
            for (int i = -warmup; i < samples; i++) {
                long started = System.nanoTime();
                var response = mvc.perform(get("/api/v1/learning/" + endpoint)).andExpect(status().isOk());
                if (endpoint.endsWith("/main")) response.andExpect(jsonPath("$.recommenderPolicy").value("hibrido-v2"));
                if (i >= 0) times[i] = System.nanoTime() - started;
            }
            Arrays.sort(times);
            System.out.printf(java.util.Locale.ROOT,
                    "MODEL_BENCH observations=%d reviews=%d problems=%d n=%d %s median_ms=%.2f p95_ms=%.2f%n",
                    observations, reviews, problems, samples, endpoint, times[samples / 2] / 1e6,
                    times[(int) Math.ceil(samples * 0.95) - 1] / 1e6);
        }
        for (String table : List.of("elo_anchor", "elo_shadow_snapshot", "bkt_shadow_snapshot", "fsrs_shadow_snapshot")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class)).as(table).isZero();
        }
    }

    @Test
    void shownOfferDeduplicatesHybridAcrossFamiliesAndEvaluatesShownTop() throws Exception {
        int b = 609711, a = 609712, c = 609713, d = 609714;
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        LocalDate today = now.withOffsetSameInstant(ZoneOffset.UTC).toLocalDate();
        classified(b, List.of("Enteros"), 1);
        classified(a, List.of("Arrays"), 1);
        classified(c, List.of("Cadenas"), 1);
        classified(d, List.of("Bucles"), 1);
        preferences(List.of("Arrays", "Bucles", "Enteros", "Cadenas"));
        // Necesidad BKT: Bucles y Enteros con maestría alta (3 aciertos); Cadenas con 1.
        observation(d, "Bucles", now.minusDays(20));
        observation(d, "Bucles", now.minusDays(19));
        observation(d, "Bucles", now.minusDays(18));
        observation(b, "Enteros", now.minusDays(20));
        observation(b, "Enteros", now.minusDays(19));
        observation(b, "Enteros", now.minusDays(18));
        observation(c, "Cadenas", now.minusDays(18));
        // D es el top v2 de REVIEW (vencido antes); A también vence hoy pero no es
        // el elegido v2, así que permanece en el pool de REINFORCE.
        studyReviewAt(d, today.minusDays(1));
        studyReviewAt(a, today);

        // Precondición sobre el ranking bruto real (PostgreSQL).
        var shadow = hybrid.shadow(now);
        assertThat(shadow.families().get(0).hybrid()).extracting(Hybrid.ScoredCandidate::problemId)
                .containsExactly(a, d);
        assertThat(shadow.families().get(1).hybrid()).extracting(Hybrid.ScoredCandidate::problemId)
                .containsExactly(a, c, b);
        assertThat(shadow.families().get(1).v2Suggestion().problemId()).isEqualTo(b);

        var decisions = new AdaptiveDecisions(dbWrapper, learning, hybrid);
        var api = new AdaptiveDecisionApi(decisions, learning, hybrid, fsrsShadow, dbWrapper);
        var from = OffsetDateTime.now(ZoneOffset.UTC).minusDays(1);
        var node = api.dashboardMain();
        var decisionId = UUID.fromString(node.path("decisionId").asText());
        // Lo MOSTRADO: REVIEW enseña A; REINFORCE no puede repetir A y enseña C.
        assertThat(node.path("suggestions").valueStream()
                .filter(s -> "REVIEW".equals(s.path("family").asText()))
                .map(s -> s.path("problemId").asInt())).containsExactly(a);
        assertThat(node.path("suggestions").valueStream()
                .filter(s -> "REINFORCE".equals(s.path("family").asText()))
                .map(s -> s.path("problemId").asInt())).containsExactly(c);

        // La decisión persistida es la oferta mostrada: REINFORCE empieza en C, sin A.
        var persisted = dbWrapper.parse(jdbc.queryForObject(
                "SELECT report::text FROM adaptive_decision WHERE id=?", String.class, decisionId));
        var reinforce = persisted.path("families").get(1);
        assertThat(reinforce.path("hybrid").valueStream().map(x -> x.path("problemId").asInt()))
                .containsExactly(c, b);
        assertThat(reinforce.path("v2Suggestion").path("problemId").asInt()).isEqualTo(b);
        assertThat(reinforce.path("totalCandidates").asInt()).isEqualTo(3);
        assertThat(reinforce.path("truncated").asBoolean()).isFalse();

        var generation = learning.workspace().generation();
        decisions.start(generation, decisionId,
                new AdaptiveDecisions.Selection("REINFORCE", AdaptiveDecisions.Source.HYBRID, c));
        var until = OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(1);
        assertThat(decisions.evaluate(from, until).stream()
                .filter(r -> r.family().equals("REINFORCE"))).singleElement().satisfies(r -> {
            assertThat(r.paired()).isEqualTo(1);
            assertThat(r.hybridMatches()).isEqualTo(1);
            assertThat(r.baselineMatches()).isZero();
        });
    }

    private void insertStoredDecision(UUID id, OffsetDateTime decidedAt, boolean coldStart,
                                      String baseline, String capture, int hybridProblem) throws Exception {
        insertStoredDecision(id, decidedAt, coldStart, baseline, capture, hybridProblem, null);
    }

    private void insertStoredDecision(UUID id, OffsetDateTime decidedAt, boolean coldStart,
                                      String baseline, String capture, int hybridProblem,
                                      String observations) throws Exception {
        var candidate = new Hybrid.ScoredCandidate(hybridProblem, "Sintético", "NEXT", "Arrays", 0,
                0.5, 0.55, Hybrid.PERSONALIZACION_PRESENTE,
                List.of(new Hybrid.FactorContribution("novedad", 1.0, Hybrid.WEIGHT_NOVEDAD, true)));
        var report = new HybridShadow.ShadowReport(HybridShadow.MODE, false, Hybrid.VERSION,
                HybridShadow.WEIGHTS, List.of(),
                List.of(new HybridShadow.FamilyComparison("NEXT", List.of(candidate), null, 1, false, coldStart)),
                decidedAt);
        var versions = new java.util.LinkedHashMap<String, String>();
        versions.put("hybrid", Hybrid.VERSION);
        versions.put("baseline", baseline);
        versions.put("capture", capture);
        if (observations != null) versions.put("observations", observations);
        jdbc.update("""
                INSERT INTO adaptive_decision(id,decided_at,model_versions,report)
                VALUES (?,?,?::jsonb,?::jsonb)
                """, id, decidedAt,
                dbWrapper.encode(versions),
                dbWrapper.encode(report));
    }

    @Test
    void evaluateSeparatesColdStartAndUsesSavedBaselinePolicy() throws Exception {
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        insertStoredDecision(UUID.randomUUID(), now.minusDays(3).minusHours(1), true, "baseline-sintetica-v9",
                "decisiones-adaptativas-v1:shown", 609711);
        insertStoredDecision(UUID.randomUUID(), now.minusDays(2).minusHours(1), false, "baseline-sintetica-v9",
                "decisiones-adaptativas-v1:explicit", 609712);
        // Legada: capture sin sufijo de origen se trata como explícita.
        insertStoredDecision(UUID.randomUUID(), now.minusDays(1).minusHours(1), false, "otra-baseline-v1",
                "decisiones-adaptativas-v1", 609713);
        var decisions = new AdaptiveDecisions(dbWrapper, learning, hybrid);
        var results = decisions.evaluate(now.minusDays(4), now.plusMinutes(1)).stream()
                .filter(r -> r.family().equals("NEXT")).toList();
        assertThat(results).extracting(r -> r.policy() + "|" + r.baselinePolicy() + "|" + r.decisions())
                .containsExactlyInAnyOrder(
                        "hibrido-v2:cold-start:shown:obs=sin-registrar|baseline-sintetica-v9|1",
                        "hibrido-v2:obs=sin-registrar|baseline-sintetica-v9|1",
                        "hibrido-v2:obs=sin-registrar|otra-baseline-v1|1");
    }

    @Test
    void evaluateSeparatesObservationsVersionAndDeclaresChoiceMatchMeasure() throws Exception {
        // K3: dos decisiones idénticas salvo model_versions.observations van
        // en cohortes separadas; el resultado declara que mide coincidencia
        // con la elección registrada, no eficacia pedagógica.
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        insertStoredDecision(UUID.randomUUID(), now.minusDays(2).minusHours(1), false, "baseline-sintetica-v9",
                "decisiones-adaptativas-v1:explicit", 609751, "oportunidades-v1");
        insertStoredDecision(UUID.randomUUID(), now.minusDays(1).minusHours(1), false, "baseline-sintetica-v9",
                "decisiones-adaptativas-v1:explicit", 609751, "oportunidades-v2");
        var decisions = new AdaptiveDecisions(dbWrapper, learning, hybrid);
        var results = decisions.evaluate(now.minusDays(3), now.plusMinutes(1)).stream()
                .filter(r -> r.family().equals("NEXT")).toList();
        assertThat(results).extracting(r -> r.policy() + "|" + r.decisions()).containsExactlyInAnyOrder(
                "hibrido-v2:obs=oportunidades-v1|1",
                "hibrido-v2:obs=oportunidades-v2|1");
        assertThat(results).allSatisfy(r ->
                assertThat(r.measure()).isEqualTo("coincidencia con la elección registrada"));
    }

    @Test
    void switchStartsReviewOnlyAfterPracticeWasPaused() throws Exception {
        classified(609731, List.of("Bucles"), 1);
        var generation = learning.workspace().generation();
        var practice = learning.startSession(generation, new Learning.StartSession(609731, "", 20, false));
        var review = learning.switchSession(generation, practice.id(), () -> learning.startSession(generation,
                new Learning.StartSession(609731, "", 20, true)));
        assertThat(review.startedAt()).isAfterOrEqualTo(learning.pausedSessions().getFirst().pausedAt());
    }

    @Test
    void closingSessionWithoutEvidenceChangeProducesNewDecisionIdAndAcceptsNewChoice() throws Exception {
        classified(609731, List.of("Bucles"), 1);
        preferences(List.of("Bucles"));
        var decisions = new AdaptiveDecisions(dbWrapper, learning, hybrid);
        var api = new AdaptiveDecisionApi(decisions, learning, hybrid, fsrsShadow, dbWrapper);
        var generation = learning.workspace().generation();
        var first = api.dashboardMain();
        var firstId = UUID.fromString(first.path("decisionId").asText());
        // Recargar sin cerrar ninguna sesión: mismo id.
        assertThat(UUID.fromString(api.dashboardMain().path("decisionId").asText())).isEqualTo(firstId);
        var shown = first.path("suggestions").valueStream()
                .filter(s -> s.path("problemId").asInt() == 609731).findFirst().orElseThrow();
        var selection = new AdaptiveDecisions.Selection(shown.path("family").asText(),
                AdaptiveDecisions.Source.HYBRID, 609731);
        var session = decisions.start(generation, firstId, selection);
        var next = api.dashboardMain().path("decisionId").asText();
        assertThat(next).isNotEqualTo(firstId.toString());
        assertThat(decisions.start(generation, firstId, selection).id()).isEqualTo(session.id());
        assertThat(api.dashboardMain().path("decisionId").asText()).isEqualTo(next);
        // Cierre sin ejecución ni evidencia elegible nueva.
        learning.endSession(session.id(), generation,
                new Learning.EndSession("", false, false, null, null));
        var second = api.dashboardMain();
        var secondId = UUID.fromString(second.path("decisionId").asText());
        assertThat(secondId.toString()).isNotEqualTo(next);
        assertThat(secondId).isNotEqualTo(firstId);
        var shownAgain = second.path("suggestions").valueStream()
                .filter(s -> s.path("problemId").asInt() == 609731).findFirst().orElseThrow();
        var newSession = decisions.start(generation, secondId, new AdaptiveDecisions.Selection(
                shownAgain.path("family").asText(), AdaptiveDecisions.Source.HYBRID, 609731));
        assertThat(newSession.id()).isNotEqualTo(session.id());
    }

    @Test
    void reclassifyingPrimaryConceptSameDayChangesDecisionId() throws Exception {
        classified(609741, List.of("Bucles", "Arrays"), 1);
        preferences(List.of());
        var api = new AdaptiveDecisionApi(new AdaptiveDecisions(dbWrapper, learning, hybrid),
                learning, hybrid, fsrsShadow, dbWrapper);
        var firstId = UUID.fromString(api.dashboardMain().path("decisionId").asText());
        jdbc.update("""
                UPDATE problem SET pedagogy='{"level":1,"concepts":["Arrays","Bucles"],"prerequisites":[]}'::jsonb
                WHERE id=609741
                """);
        var secondId = UUID.fromString(api.dashboardMain().path("decisionId").asText());
        assertThat(secondId).isNotEqualTo(firstId);
        assertThat(UUID.fromString(api.dashboardMain().path("decisionId").asText())).isEqualTo(secondId);
    }

    @Test
    void evaluateSeparatesShownDashboardCaptureFromExplicitComparisonCapture() throws Exception {
        int b = 609711, a = 609712, c = 609713, d = 609714;
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        LocalDate today = now.withOffsetSameInstant(ZoneOffset.UTC).toLocalDate();
        classified(b, List.of("Enteros"), 1);
        classified(a, List.of("Arrays"), 1);
        classified(c, List.of("Cadenas"), 1);
        classified(d, List.of("Bucles"), 1);
        preferences(List.of("Arrays", "Bucles", "Enteros", "Cadenas"));
        observation(d, "Bucles", now.minusDays(20));
        observation(d, "Bucles", now.minusDays(19));
        observation(d, "Bucles", now.minusDays(18));
        observation(b, "Enteros", now.minusDays(20));
        observation(b, "Enteros", now.minusDays(19));
        observation(b, "Enteros", now.minusDays(18));
        observation(c, "Cadenas", now.minusDays(18));
        studyReviewAt(d, today.minusDays(1));
        studyReviewAt(a, today);

        // Precondición: ranking bruto REINFORCE [A,C,B], v2=B (mismo escenario que fase 2).
        var shadow = hybrid.shadow(now);
        assertThat(shadow.families().get(1).hybrid()).extracting(Hybrid.ScoredCandidate::problemId)
                .containsExactly(a, c, b);
        assertThat(shadow.families().get(1).v2Suggestion().problemId()).isEqualTo(b);

        var generation = learning.workspace().generation();
        var decisions = new AdaptiveDecisions(dbWrapper, learning, hybrid);
        var api = new AdaptiveDecisionApi(decisions, learning, hybrid, fsrsShadow, dbWrapper);
        var from = OffsetDateTime.now(ZoneOffset.UTC).minusDays(1);

        // Ruta dashboard: oferta mostrada (REINFORCE empieza en C), origen :shown.
        var shownId = UUID.fromString(api.dashboardMain().path("decisionId").asText());
        assertThat(jdbc.queryForObject("SELECT model_versions->>'capture' FROM adaptive_decision WHERE id=?",
                String.class, shownId)).isEqualTo("decisiones-adaptativas-v1:shown");

        // Ruta explícita PUT: ranking bruto (REINFORCE empieza en A), origen :explicit.
        var explicitId = UUID.randomUUID();
        decisions.capture(generation, explicitId);
        assertThat(jdbc.queryForObject("SELECT model_versions->>'capture' FROM adaptive_decision WHERE id=?",
                String.class, explicitId)).isEqualTo("decisiones-adaptativas-v1:explicit");
        var explicitReport = dbWrapper.parse(jdbc.queryForObject(
                "SELECT report::text FROM adaptive_decision WHERE id=?", String.class, explicitId));
        assertThat(explicitReport.path("families").get(1).path("hybrid").get(0).path("problemId").asInt())
                .isEqualTo(a);

        var shownSession = decisions.start(generation, shownId,
                new AdaptiveDecisions.Selection("REINFORCE", AdaptiveDecisions.Source.HYBRID, c));
        // Una sola sesión abierta por espacio: se cierra antes de la elección explícita.
        // La evaluación empareja por chosen_at, así que el cierre no altera el conteo.
        learning.endSession(shownSession.id(), generation,
                new Learning.EndSession("", false, false, null, null));
        decisions.start(generation, explicitId,
                new AdaptiveDecisions.Selection("REINFORCE", AdaptiveDecisions.Source.HYBRID, a));

        var until = OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(1);
        var results = decisions.evaluate(from, until).stream()
                .filter(r -> r.family().equals("REINFORCE")).toList();
        assertThat(results).extracting(r -> r.policy() + "|" + r.decisions() + "|" + r.paired()
                        + "|" + r.hybridMatches() + "|" + r.baselineMatches())
                .containsExactlyInAnyOrder(
                        "hibrido-v2:shown:obs=" + Learning.OBSERVATION_POLICY + "|1|1|1|0",
                        "hibrido-v2:obs=" + Learning.OBSERVATION_POLICY + "|1|1|1|0");
    }

    private record ChoiceAttempt(Learning.Session session, Exception failure) {}

    private List<ChoiceAttempt> concurrentChoices(AdaptiveDecisions decisions, UUID generation, UUID id,
                                                  AdaptiveDecisions.Selection first,
                                                  AdaptiveDecisions.Selection second) throws Exception {
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Future<ChoiceAttempt> f1 = executor.submit(() -> {
                ready.countDown();
                if (!start.await(15, TimeUnit.SECONDS)) throw new AssertionError("barrera de inicio");
                try {
                    return new ChoiceAttempt(decisions.start(generation, id, first), null);
                } catch (RuntimeException failure) {
                    return new ChoiceAttempt(null, failure);
                }
            });
            Future<ChoiceAttempt> f2 = executor.submit(() -> {
                ready.countDown();
                if (!start.await(15, TimeUnit.SECONDS)) throw new AssertionError("barrera de inicio");
                try {
                    return new ChoiceAttempt(decisions.start(generation, id, second), null);
                } catch (RuntimeException failure) {
                    return new ChoiceAttempt(null, failure);
                }
            });
            assertThat(ready.await(15, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            return List.of(f1.get(30, TimeUnit.SECONDS), f2.get(30, TimeUnit.SECONDS));
        }
    }

    @Test
    void parallelIdenticalChoicesShareOneSessionAndParallelDistinctChoicesConflictOnce() throws Exception {
        classified(609801, List.of("Bucles"), 1);
        classified(609802, List.of("Arrays"), 1);
        preferences(List.of("Bucles", "Arrays"));
        var generation = learning.workspace().generation();
        var decisions = new AdaptiveDecisions(dbWrapper, learning, hybrid);

        // Idénticos en paralelo: una sola sesión y una sola fila de elección.
        var sameId = UUID.randomUUID();
        decisions.capture(generation, sameId);
        var same = new AdaptiveDecisions.Selection("REINFORCE", AdaptiveDecisions.Source.BASELINE, 609801);
        var identical = concurrentChoices(decisions, generation, sameId, same, same);
        assertThat(identical).allSatisfy(attempt -> {
            assertThat(attempt.failure()).isNull();
            assertThat(attempt.session()).isNotNull();
        });
        assertThat(identical.get(0).session().id()).isEqualTo(identical.get(1).session().id());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM adaptive_choice WHERE decision_id=?",
                Integer.class, sameId)).isEqualTo(1);
        // Solo hay una sesión abierta por espacio: se cierra antes de la segunda fase.
        learning.endSession(identical.get(0).session().id(), generation,
                new Learning.EndSession("", false, false, null, null));

        // Distintos en paralelo: exactamente un éxito y un conflicto, sin duplicados.
        var distinctId = UUID.randomUUID();
        decisions.capture(generation, distinctId);
        var byBaseline = new AdaptiveDecisions.Selection("REINFORCE", AdaptiveDecisions.Source.BASELINE, 609801);
        var byHybrid = new AdaptiveDecisions.Selection("REINFORCE", AdaptiveDecisions.Source.HYBRID, 609802);
        var distinct = concurrentChoices(decisions, generation, distinctId, byBaseline, byHybrid);
        assertThat(distinct.stream().filter(attempt -> attempt.session() != null)).hasSize(1);
        assertThat(distinct.stream().filter(attempt -> attempt.failure() != null)).singleElement()
                .satisfies(attempt -> assertThat(attempt.failure()).isInstanceOf(Api.class));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM adaptive_choice WHERE decision_id=?",
                Integer.class, distinctId)).isEqualTo(1);
        var winner = distinct.stream().filter(attempt -> attempt.session() != null).findFirst().orElseThrow();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM practice_session WHERE id=? AND problem_id IN (609801,609802)",
                Integer.class, winner.session().id())).isEqualTo(1);
    }

    @Test
    void emptyDatabaseReturnsDeclaredFamiliesWithoutCandidatesOrError() {
        var report = hybrid.shadow(OffsetDateTime.now(ZoneOffset.UTC));

        assertThat(report.families()).extracting(HybridShadow.FamilyComparison::family)
                .containsExactly("REVIEW", "REINFORCE", "NEXT");
        assertThat(report.families()).allSatisfy(family -> {
            assertThat(family.hybrid()).isEmpty();
            assertThat(family.v2Suggestion()).isNull();
            assertThat(family.totalCandidates()).isZero();
            assertThat(family.truncated()).isFalse();
        });
        assertThat(learning.dashboard().suggestions()).isEmpty();
    }

    @Test
    void recentActivityOutsideGlobalTop300IsNotNewForThatProblem() throws Exception {
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        int practiced = 609901, busy = 609902;
        classified(practiced, List.of("Bucles"), 1);
        classified(busy, List.of("Arrays"), 1);
        preferences(List.of("Bucles"));
        // El reto practicado hace 10 días recibe >300 ejecuciones posteriores
        // en otro reto: con el LIMIT 300 global perdería su actividad.
        executionAt(practiced, now.minusDays(10), "MATCH");
        for (int i = 0; i < 305; i++) executionAt(busy, now.minusMinutes(30).plusSeconds(i), "MATCH");

        assertThat(learning.problemEvidence(practiced, 0).activity()).hasSize(1);
        assertThat(learning.problemEvidence(busy, 0).activity()).hasSizeLessThanOrEqualTo(3);
        assertThat(learning.dashboard().suggestions()).noneSatisfy(s -> {
            assertThat(s.family()).isEqualTo("NEXT");
            assertThat(s.problemId()).isEqualTo(practiced);
        });

        var report = hybrid.shadow(now);
        var reinforce = report.families().get(1).hybrid().stream()
                .filter(c -> c.problemId() == practiced).findFirst().orElseThrow();
        assertThat(factor(reinforce, "novedad").value()).isNotEqualTo(1.0);
        assertThat(factor(reinforce, "novedad").value()).isCloseTo(10.0 / 60.0, offset(0.02));
        assertThat(report.families().get(2).hybrid()).extracting(Hybrid.ScoredCandidate::problemId)
                .doesNotContain(practiced);
    }

    @Test
    void nextFamilyIsFilledByExplorationOutsideColdStartWhenV2NextIsEmpty() throws Exception {
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        classified(609911, List.of("Bucles"), 1);
        classified(609912, List.of("Enteros"), 1);
        classified(609913, List.of("Entrada y salida"), 2);
        preferences(List.of("Bucles"));
        executionAt(609911, now.minusDays(1), "MATCH");

        var snapshot = learning.hybridSnapshot(now);
        assertThat(snapshot.coldStart()).isFalse();
        assertThat(snapshot.candidates()).extracting(Learning.HybridSource::family)
                .doesNotContain("REVIEW");
        var next = snapshot.candidates().stream()
                .filter(c -> "NEXT".equals(c.family()))
                .sorted(java.util.Comparator.comparingInt(Learning.HybridSource::baseOrder)).toList();
        // Exploración: elegibles sin actividad reciente, por nivel e id.
        assertThat(next).extracting(Learning.HybridSource::problemId)
                .containsExactly(609912, 609913);
        // La referencia v2 no cambia: sin señal NEXT, v2 no sugiere NEXT.
        assertThat(snapshot.v2Suggestions()).noneSatisfy(s ->
                assertThat(s.family()).isEqualTo("NEXT"));
        // Sin duplicar retos entre familias.
        assertThat(snapshot.candidates()).extracting(Learning.HybridSource::problemId)
                .doesNotHaveDuplicates();
    }

    @Test
    void reinforceFamilyIsFilledByRecentActivityWhenV2ReinforceIsEmpty() throws Exception {
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        classified(609921, List.of("Bucles"), 2);
        classified(609922, List.of("Arrays"), 1);
        classified(609923, List.of("Enteros"), 1);
        preferences(List.of());
        var recent = now.minusDays(1);
        executionAt(609921, recent, "MATCH");
        executionAt(609922, recent, "MATCH");
        executionAt(609923, now.minusDays(5), "MATCH");

        var snapshot = learning.hybridSnapshot(now);
        assertThat(snapshot.coldStart()).isFalse();
        assertThat(snapshot.candidates()).extracting(Learning.HybridSource::family)
                .doesNotContain("REVIEW");
        var reinforce = snapshot.candidates().stream()
                .filter(c -> "REINFORCE".equals(c.family()))
                .sorted(java.util.Comparator.comparingInt(Learning.HybridSource::baseOrder)).toList();
        // Con actividad reciente y sin aplicación autónoma vigente: actividad
        // reciente (más reciente primero), nivel e id.
        assertThat(reinforce).extracting(Learning.HybridSource::problemId)
                .containsExactly(609922, 609921, 609923);
        assertThat(snapshot.v2Suggestions()).noneSatisfy(s ->
                assertThat(s.family()).isEqualTo("REINFORCE"));
        assertThat(snapshot.candidates()).extracting(Learning.HybridSource::problemId)
                .doesNotHaveDuplicates();
    }
}
