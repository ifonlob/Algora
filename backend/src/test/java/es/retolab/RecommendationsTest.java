package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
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
 * Recomendador explicable (R-507, recomendaciones-v2) sobre PostgreSQL 17 real:
 * familias REVIEW/REINFORCE/NEXT con predicados deterministas apoyados en la
 * evidencia vigente pedagogia-v1 (60 días, testigo MATCH, reflexión y autonomía
 * declarada) y en las observaciones de 30 días. Sin BKT ni IA.
 */
@Testcontainers
class RecommendationsTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static JdbcTemplate jdbc;
    private static ObjectMapper json;
    private static Practice practice;
    private static Catalog catalog;
    private static Learning learning;

    @BeforeAll
    static void setupDatabase() {
        postgres.start();
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        json = new ObjectMapper();
        var transactionTemplate = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        org.flywaydb.core.Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration").load().migrate();
        Db dbWrapper = new Db(jdbc, json, transactionTemplate);
        practice = new Practice(dbWrapper);
        catalog = new Catalog(dbWrapper, practice);
        learning = new Learning(dbWrapper, catalog, practice);
    }

    @AfterAll
    static void teardown() {
        if (postgres != null) postgres.stop();
    }

    @BeforeEach
    void cleanup() {
        jdbc.update("DELETE FROM tutoring WHERE problem_id BETWEEN 907000 AND 907999");
        jdbc.update("DELETE FROM learning_observation WHERE problem_id BETWEEN 907000 AND 907999");
        jdbc.update("DELETE FROM practice_session WHERE problem_id BETWEEN 907000 AND 907999");
        jdbc.update("DELETE FROM official_result WHERE problem_id BETWEEN 907000 AND 907999");
        jdbc.update("DELETE FROM execution_case WHERE problem_id BETWEEN 907000 AND 907999");
        jdbc.update("DELETE FROM execution WHERE problem_id BETWEEN 907000 AND 907999");
        jdbc.update("DELETE FROM draft WHERE problem_id BETWEEN 907000 AND 907999");
        jdbc.update("DELETE FROM revision WHERE problem_id BETWEEN 907000 AND 907999");
        jdbc.update("DELETE FROM study WHERE problem_id BETWEEN 907000 AND 907999");
        jdbc.update("DELETE FROM test_case WHERE problem_id BETWEEN 907000 AND 907999");
        jdbc.update("DELETE FROM classification_change WHERE problem_id BETWEEN 907000 AND 907999");
        jdbc.update("DELETE FROM problem_source WHERE problem_id BETWEEN 907000 AND 907999");
        jdbc.update("DELETE FROM problem WHERE id BETWEEN 907000 AND 907999");
        jdbc.update("UPDATE workspace SET settings='{}'::jsonb");
    }

    private static String fingerprint(int id) {
        return String.format("%064d", id);
    }

    private void preferences(List<String> concepts) throws Exception {
        preferences(concepts, 25);
    }

    private void preferences(List<String> concepts, int minutes) throws Exception {
        jdbc.update("UPDATE workspace SET settings=?::jsonb", json.writeValueAsString(Map.of(
                "goal", "", "minutes", minutes, "concepts", concepts,
                "intervals", List.of(2, 7, 21), "allowAi", false, "dismissed", List.of())));
    }

    /** Problema con clasificación revisada vigente (reviewed_source = huella actual) y muestra pública. */
    private void classified(int id, List<String> concepts, List<String> prerequisites, int level) throws Exception {
        String pedagogy = "{\"level\":" + level
                + ",\"concepts\":" + json.writeValueAsString(concepts)
                + ",\"prerequisites\":" + json.writeValueAsString(prerequisites) + "}";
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

    private void unclassified(int id) {
        jdbc.update("INSERT INTO problem(id,title,personal_only) VALUES (?, ?, false)", id, "Sin clasificar " + id);
        jdbc.update("""
                INSERT INTO problem_source(problem_id,fingerprint,current,metadata)
                VALUES (?, ?, true, '{}'::jsonb)
                """, id, fingerprint(id));
        jdbc.update("""
                INSERT INTO test_case(problem_id,origin,name,stdin,expected,source_version,validation)
                VALUES (?,'PUBLIC','Muestra sintética','entrada','salida',?,'Fixture sintética')
                """, id, fingerprint(id));
    }

    private UUID run(int problemId, String code, String outcome, int daysAgo) {
        UUID revision = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO revision(id,problem_id,code,name,kind,created_at,language)
                VALUES (?,?,?,'Ejecución','RUN',now()-(? || ' days')::interval,'JAVA')
                """, revision, problemId, code, String.valueOf(daysAgo));
        UUID test = jdbc.queryForObject(
                "SELECT id FROM test_case WHERE problem_id=? AND origin='PUBLIC'", UUID.class, problemId);
        UUID execution = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO execution(id,problem_id,revision_id,source_version,request_hash,state,comparator,profile,created_at,finished_at)
                VALUES (?,?,?,?, 'test-hash','DONE','lf-exacto-v1','{}'::jsonb,
                        now()-(? || ' days')::interval,now()-(? || ' days')::interval)
                """, execution, problemId, revision, fingerprint(problemId),
                String.valueOf(daysAgo), String.valueOf(daysAgo));
        jdbc.update("""
                INSERT INTO execution_case(problem_id,execution_id,test_id,attempt_id,position,result)
                VALUES (?,?,?,gen_random_uuid(),0,?::jsonb)
                """, problemId, execution, test, "{\"outcome\":\"" + outcome + "\"}");
        return execution;
    }

    private void due(int problemId, int daysAgo) {
        jdbc.update("""
                INSERT INTO study(problem_id,version,work,favorite,notes,review_at,private_statement)
                VALUES (?,gen_random_uuid(),'REVIEW',false,'',CURRENT_DATE-?, '')
                ON CONFLICT(problem_id) DO UPDATE SET review_at=EXCLUDED.review_at,work='REVIEW'
                """, problemId, daysAgo);
    }

    @Test
    void dueReviewAppearsAsReviewWithCodeEvidenceAndPolicy() throws Exception {
        classified(907101, List.of("Bucles"), List.of("Enteros"), 1);
        UUID practiced = run(907101, "// práctica de bucles", "MATCH", 2);
        due(907101, 3);

        var dashboard = learning.dashboard();

        assertThat(dashboard.ruleVersion()).isEqualTo("pedagogia-v1");
        assertThat(dashboard.suggestionPolicy()).isEqualTo("recomendaciones-v2");
        assertThat(dashboard.suggestions()).filteredOn(s -> "REVIEW".equals(s.family())).singleElement()
                .satisfies(s -> {
                    assertThat(s.kind()).isEqualTo("Consolidación");
                    assertThat(s.problemId()).isEqualTo(907101);
                    assertThat(s.title()).isEqualTo("Reto sintético 907101");
                    assertThat(s.policyVersion()).isEqualTo("recomendaciones-v2");
                    assertThat(s.reasonCodes()).containsExactly("repaso_vencido");
                    assertThat(s.concept()).isEqualTo("Bucles");
                    assertThat(s.factors()).contains("dias_vencido=3");
                    assertThat(s.factors()).anyMatch(f -> f.startsWith("review_at="));
                    assertThat(s.reason()).contains("vencido");
                    assertThat(s.evidence()).extracting(Learning.Evidence::runId).containsExactly(practiced);
                });
    }

    @Test
    void goalConceptWithObservedDifficultyAppearsAsReinforceWithoutAutonomousApplication() throws Exception {
        classified(907111, List.of("Bucles", "Entrada y salida"), List.of(), 1);
        UUID first = run(907111, "// código v1", "COMPILE_ERROR", 2);
        UUID second = run(907111, "// código v2 distinto", "COMPILE_ERROR", 1);
        preferences(List.of("Bucles"));

        var dashboard = learning.dashboard();

        assertThat(dashboard.suggestions()).filteredOn(s -> "REINFORCE".equals(s.family())).singleElement()
                .satisfies(s -> {
                    assertThat(s.kind()).isEqualTo("Refuerzo");
                    assertThat(s.problemId()).isEqualTo(907111);
                    assertThat(s.reasonCodes()).containsExactly("concepto_objetivo", "dificultad_observada");
                    assertThat(s.concept()).isEqualTo("Bucles");
                    assertThat(s.factors()).contains("concepto_objetivo=Bucles");
                    assertThat(s.factors()).anyMatch(f -> f.startsWith("observacion=compilacion"));
                    assertThat(s.reason()).contains("Bucles").contains("compilación");
                    assertThat(s.evidence()).extracting(Learning.Evidence::runId)
                            .containsExactlyInAnyOrder(first, second);
                });
    }

    @Test
    void nextUsesPractisedTaxonomicPrerequisiteOfPrimaryConcept() throws Exception {
        classified(907121, List.of("Enteros"), List.of(), 1);
        run(907121, "// enteros practicados", "MATCH", 1);
        classified(907122, List.of("Bucles"), List.of("Enteros"), 1);

        var dashboard = learning.dashboard();

        assertThat(dashboard.suggestions()).extracting(Learning.Suggestion::family)
                .containsExactly("NEXT");
        assertThat(dashboard.suggestions()).singleElement().satisfies(s -> {
            assertThat(s.kind()).isEqualTo("Siguiente desafío");
            assertThat(s.problemId()).isEqualTo(907122);
            assertThat(s.reasonCodes()).containsExactly("prerrequisitos_practicados");
            assertThat(s.concept()).isEqualTo("Bucles");
            assertThat(s.factors()).contains("prerrequisito_practicado=Enteros");
            assertThat(s.reason()).contains("Enteros");
            assertThat(s.evidence()).isEmpty();
        });
    }

    @Test
    void nextIsAbsentWithoutGoalOrPractisedPrerequisiteSignal() throws Exception {
        classified(907131, List.of("Bucles"), List.of("Enteros"), 1);

        var dashboard = learning.dashboard();

        assertThat(dashboard.suggestions()).isEmpty();
    }

    @Test
    void unclassifiedProblemIsNeverSuggestedEvenIfDue() throws Exception {
        unclassified(907141);
        run(907141, "// sin clasificar", "MATCH", 1);
        due(907141, 1);

        var dashboard = learning.dashboard();

        assertThat(dashboard.reviews()).extracting(Learning.Challenge::id).contains(907141);
        assertThat(dashboard.suggestions()).isEmpty();
    }

    @Test
    void goalAlignsNextAfterReinforceWithoutDuplicatingProblem() throws Exception {
        classified(907151, List.of("Bucles"), List.of("Enteros"), 1);
        classified(907152, List.of("Bucles"), List.of("Enteros"), 1);
        preferences(List.of("Bucles"));

        var dashboard = learning.dashboard();

        assertThat(dashboard.suggestions()).extracting(Learning.Suggestion::problemId)
                .containsExactly(907151, 907152);
        assertThat(dashboard.suggestions()).extracting(Learning.Suggestion::family)
                .containsExactly("REINFORCE", "NEXT");
        assertThat(dashboard.suggestions()).extracting(Learning.Suggestion::reasonCodes)
                .containsExactly(List.of("concepto_objetivo"), List.of("concepto_objetivo"));
    }

    @Test
    void deterministicOrderOnePerFamilyAndAtMostThree() throws Exception {
        classified(907161, List.of("Bucles"), List.of(), 1);
        run(907161, "// repaso antiguo", "MATCH", 10);
        due(907161, 5);
        classified(907162, List.of("Arrays"), List.of(), 1);
        run(907162, "// repaso reciente", "MATCH", 9);
        due(907162, 1);
        classified(907163, List.of("Bucles"), List.of(), 1);
        classified(907164, List.of("Bucles"), List.of(), 1);
        preferences(List.of("Bucles"));

        var first = learning.dashboard().suggestions();
        var second = learning.dashboard().suggestions();

        assertThat(second).isEqualTo(first);
        assertThat(first).hasSizeLessThanOrEqualTo(3);
        assertThat(first).extracting(Learning.Suggestion::family)
                .containsExactly("REVIEW", "REINFORCE", "NEXT");
        // REVIEW: primero el vencimiento más antiguo (907161), no el menor id hallado al azar.
        assertThat(first.get(0).problemId()).isEqualTo(907161);
        assertThat(first.stream().map(Learning.Suggestion::problemId).distinct().count()).isEqualTo(first.size());
    }

    @Test
    void autonomouslyAppliedGoalProblemIsNotReinforced() throws Exception {
        classified(907171, List.of("Bucles"), List.of(), 1);
        UUID run = run(907171, "// solución aplicada", "MATCH", 0);
        UUID sessionRevision = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO revision(id,problem_id,code,name,kind,created_at,language)
                VALUES (?,?, '// solución aplicada','Ejecución','RUN',now(),'JAVA')
                """, sessionRevision, 907171);
        jdbc.update("""
                INSERT INTO practice_session(problem_id,revision_id,goal,minutes,review,autonomous,reflection,started_at,finished_at)
                VALUES (?,?,'',25,false,true,'Reflexión sintética suficientemente larga',
                        now()-interval '2 hours',now()-interval '1 hour')
                """, 907171, sessionRevision);
        jdbc.update("UPDATE execution SET finished_at=now()-interval '90 minutes' WHERE id=?", run);
        preferences(List.of("Bucles"));

        var dashboard = learning.dashboard();

        assertThat(dashboard.suggestions()).isEmpty();
    }

    @Test
    void withoutAnyEligibleDataSuggestionsAreEmptyNotForced() throws Exception {
        var dashboard = learning.dashboard();

        assertThat(dashboard.suggestions()).isEmpty();
    }

    @Test
    void dueGoalProblemAppearsOnlyAsReviewWithoutDuplicatingAcrossFamilies() throws Exception {
        classified(907191, List.of("Bucles"), List.of("Enteros"), 1);
        due(907191, 2);
        preferences(List.of("Bucles"));

        var dashboard = learning.dashboard();

        assertThat(dashboard.suggestions()).extracting(Learning.Suggestion::family)
                .containsExactly("REVIEW");
        assertThat(dashboard.suggestions()).singleElement().satisfies(s -> {
            assertThat(s.problemId()).isEqualTo(907191);
            assertThat(s.reasonCodes()).containsExactly("repaso_vencido");
        });
    }

    @Test
    void nextTieBreakIsLowestLevelThenLowestId() throws Exception {
        classified(907201, List.of("Enteros"), List.of(), 1);
        run(907201, "// enteros practicados", "MATCH", 1);
        classified(907211, List.of("Bucles"), List.of(), 2);
        classified(907212, List.of("Bucles"), List.of(), 1);
        classified(907210, List.of("Bucles"), List.of(), 1);

        var dashboard = learning.dashboard();

        assertThat(dashboard.suggestions()).extracting(Learning.Suggestion::family)
                .containsExactly("NEXT");
        assertThat(dashboard.suggestions()).singleElement().satisfies(s -> {
            assertThat(s.problemId()).isEqualTo(907210);
            assertThat(s.reasonCodes()).containsExactly("prerrequisitos_practicados");
        });
    }

    @Test
    void shortTimePreferenceExcludesLevel2FromEveryFamily() throws Exception {
        classified(907221, List.of("Bucles"), List.of(), 2);
        classified(907222, List.of("Bucles"), List.of(), 1);
        preferences(List.of("Bucles"), 10);

        var dashboard = learning.dashboard();

        assertThat(dashboard.suggestions()).extracting(Learning.Suggestion::problemId)
                .containsExactly(907222);
        assertThat(dashboard.suggestions()).extracting(Learning.Suggestion::family)
                .containsExactly("REINFORCE");
    }

    @Test
    void fortyParkedDueProblemsDoNotHideThe41stActiveDueProblem() throws Exception {
        // I1: la cola de vencidos no se trunca antes de filtrar elegibilidad:
        // 40 aparcados vencidos (ids menores, misma fecha) no pueden expulsar
        // al 41º activo vencido de la lista ni de la sugerencia REVIEW.
        for (int i = 0; i < 40; i++) {
            int id = 907300 + i;
            classified(id, List.of("Bucles"), List.of(), 1);
            jdbc.update("""
                    INSERT INTO study(problem_id,version,work,favorite,notes,review_at,private_statement)
                    VALUES (?,gen_random_uuid(),'PARKED',false,'',CURRENT_DATE-1,'')
                    """, id);
        }
        classified(907340, List.of("Bucles"), List.of(), 1);
        due(907340, 1);

        var dashboard = learning.dashboard();

        assertThat(dashboard.reviews()).extracting(Learning.Challenge::id).contains(907340);
        assertThat(dashboard.suggestions()).filteredOn(s -> "REVIEW".equals(s.family())).singleElement()
                .satisfies(s -> assertThat(s.problemId()).isEqualTo(907340));
    }

    @Test
    void suggestionJsonKeepsLegacyFieldsAndAddsAuditFields() throws Exception {
        classified(907181, List.of("Bucles"), List.of("Enteros"), 1);
        run(907181, "// práctica", "MATCH", 2);
        due(907181, 3);
        var api = new WorkspaceApi(catalog, practice, null, null, learning, null, null, null, null, null, null, null, null, null, null, null);
        var mvc = MockMvcBuilders.standaloneSetup(api).build();

        mvc.perform(get("/api/v1/dashboard"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ruleVersion").value("pedagogia-v1"))
                .andExpect(jsonPath("$.suggestionPolicy").value("recomendaciones-v2"))
                .andExpect(jsonPath("$.suggestions[0].kind").value("Consolidación"))
                .andExpect(jsonPath("$.suggestions[0].problemId").value(907181))
                .andExpect(jsonPath("$.suggestions[0].title").value("Reto sintético 907181"))
                .andExpect(jsonPath("$.suggestions[0].reason").exists())
                .andExpect(jsonPath("$.suggestions[0].evidence[0].runId").exists())
                .andExpect(jsonPath("$.suggestions[0].family").value("REVIEW"))
                .andExpect(jsonPath("$.suggestions[0].policyVersion").value("recomendaciones-v2"))
                .andExpect(jsonPath("$.suggestions[0].reasonCodes[0]").value("repaso_vencido"))
                .andExpect(jsonPath("$.suggestions[0].concept").value("Bucles"))
                .andExpect(jsonPath("$.suggestions[0].factors[0]").exists());
    }
}
