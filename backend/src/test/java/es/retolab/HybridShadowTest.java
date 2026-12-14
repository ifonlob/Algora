package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.offset;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
        jdbc.update("""
                INSERT INTO practice_session(id,problem_id,goal,minutes,review,reflection,autonomous,started_at,finished_at)
                VALUES (?,?,'',25,false,'reflexión sintética',true,?,?)
                """, sessionId, problemId, finishedAt.minusHours(1), finishedAt);
        jdbc.update("""
                INSERT INTO learning_observation(session_id,problem_id,started_at,finished_at,is_review,
                    reflection_length,concept,classification_status,classification_source_version,
                    classification_version,reviewed_source,policy_version,decision,category,reasons,evidence)
                VALUES (?,?,?, ?,false,10,?,'REVIEWED',?,?,?, 'oportunidades-v1','INCLUDED','AUTONOMOUS_SOLVED','["ok"]'::jsonb,'[]'::jsonb)
                """, sessionId, problemId, finishedAt.minusHours(1), finishedAt, concept,
                fingerprint(problemId), version, fingerprint(problemId));
    }

    private void ratedReview(int problemId, OffsetDateTime finishedAt, String rating) {
        jdbc.update("""
                INSERT INTO practice_session(problem_id,goal,minutes,review,reflection,autonomous,started_at,finished_at,review_rating)
                VALUES (?,'' ,25,true,'reflexión sintética',true,?,?,?)
                """, problemId, finishedAt.minusHours(1), finishedAt, rating);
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
        var workspace = new WorkspaceApi(catalog, practice, null, null, learning, null,
                null, null, null, null, bktShadow, null, eloShadow, fsrsShadow, hybrid, null);
        var dashboard = new AdaptiveDecisionApi(decisions, learning, hybrid, fsrsShadow, dbWrapper);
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
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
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
            "true,MATCH,AUTONOMOUS_SOLVED",
            "false,MATCH,ASSISTED_SOLVED",
            "true,DIFFERENT,INSUFFICIENT_EVIDENCE"
    })
    void firstCompletedSessionKeepsExplorationWithoutGoalsOrDueReviews(
            boolean autonomous, String outcome, String category) throws Exception {
        classified(609611, List.of("Entrada y salida"), 1);
        classified(609612, List.of("Entrada y salida"), 1);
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
        assertThat(learning.learningObservations(609611)).singleElement().satisfies(observation ->
                assertThat(observation.category()).isEqualTo(category));
        assertThat(learning.dashboard().suggestions()).isEmpty();

        var after = dbWrapper.parse(mvc.perform(get("/api/v1/learning/experiment/dashboard/main"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.recommenderPolicy").value("hibrido-v2"))
                .andExpect(jsonPath("$.fallbackFamilies").isEmpty())
                .andExpect(jsonPath("$.coldStart").value(false))
                .andExpect(jsonPath("$.suggestions[0].problemId").value(609612))
                .andReturn().getResponse().getContentAsString());
        var newId = UUID.fromString(after.path("decisionId").asText());
        assertThat(newId).isNotEqualTo(coldId);
        mvc.perform(get("/api/v1/learning/experiment/dashboard/main"))
                .andExpect(jsonPath("$.decisionId").value(newId.toString()));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM adaptive_decision", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM adaptive_choice", Integer.class)).isEqualTo(1);

        var shadow = hybrid.shadow(OffsetDateTime.now(ZoneOffset.UTC));
        var next = shadow.families().get(2).hybrid();
        boolean eligible = outcome.equals("MATCH");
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
        if (projection.equals("elo_shadow_snapshot")) eloShadow.shadow();
        var mvc = recommendationEndpoints(new AdaptiveDecisions(dbWrapper, learning, hybrid));
        try (var executor = Executors.newSingleThreadExecutor()) {
            var request = dbWrapper.transaction(() -> {
                eloShadow.shadow();
                var response = executor.submit(() -> mvc.perform(get("/api/v1" + path)).andReturn());
                // Commit only after the hybrid transaction has taken its snapshot and blocked on the same row.
                await().atMost(Duration.ofSeconds(10)).until(() -> Boolean.TRUE.equals(jdbc.queryForObject("""
                        SELECT EXISTS (SELECT 1 FROM pg_stat_activity
                        WHERE datname=current_database() AND wait_event_type='Lock' AND query LIKE ?)
                        """, Boolean.class, "INSERT INTO " + projection + "%")));
                return response;
            });
            var result = request.get(10, TimeUnit.SECONDS).getResponse();
            var body = dbWrapper.parse(result.getContentAsString());
            assertThat(result.getStatus()).isEqualTo(200);
            if (path.endsWith("/main")) {
                assertThat(body.path("recommenderPolicy").asText())
                        .as("fallback %s: %s", body.path("fallbackFamilies"), body.path("fallbackReason"))
                        .isEqualTo("hibrido-v2");
                assertThat(body.path("decisionId").isTextual()).isTrue();
            } else {
                assertThat(body.path("policyVersion").asText()).isEqualTo("hibrido-v2");
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"40001,3", "23514,1"})
    void persistentProjectionFailureKeepsFallbackAndBoundsRetries(String sqlState, int attempts) throws Exception {
        classified(609631, List.of("Bucles"), 1);
        preferences(List.of("Bucles"));
        observation(609631, "Bucles", OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(1));
        jdbc.execute("CREATE SEQUENCE fixture_hybrid_attempts");
        jdbc.execute("""
                CREATE FUNCTION fixture_hybrid_failure() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    PERFORM nextval('fixture_hybrid_attempts');
                    RAISE EXCEPTION 'Fallo controlado de proyección' USING ERRCODE = TG_ARGV[0];
                END;
                $$;
                """);
        jdbc.execute("""
                CREATE TRIGGER fixture_hybrid_failure BEFORE INSERT ON elo_shadow_snapshot
                FOR EACH ROW EXECUTE FUNCTION fixture_hybrid_failure('%s')
                """.formatted(sqlState));
        try {
            recommendationEndpoints(new AdaptiveDecisions(dbWrapper, learning, hybrid))
                    .perform(get("/api/v1/learning/experiment/dashboard/main"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.recommenderPolicy").value("recomendaciones-v2"))
                    .andExpect(jsonPath("$.fallbackFamilies[0]").value("ALL"))
                    .andExpect(jsonPath("$.suggestions[0].problemId").value(609631))
                    .andExpect(jsonPath("$.decisionId").value(nullValue()));
            // Una secuencia permite contar intentos incluyendo las transacciones revertidas.
            assertThat(jdbc.queryForObject("SELECT last_value FROM fixture_hybrid_attempts", Long.class)).isEqualTo(attempts);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM adaptive_decision", Integer.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM elo_anchor", Integer.class)).isZero();
        } finally {
            jdbc.execute("DROP TRIGGER fixture_hybrid_failure ON elo_shadow_snapshot");
            jdbc.execute("DROP FUNCTION fixture_hybrid_failure()");
            jdbc.execute("DROP SEQUENCE fixture_hybrid_attempts");
        }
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
}
