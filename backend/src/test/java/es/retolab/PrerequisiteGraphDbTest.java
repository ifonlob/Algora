package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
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
 * Grafo de prerrequisitos sobre PostgreSQL 17 real (R-506): el grafo expuesto
 * coincide con la taxonomía, una clasificación en BD no crea aristas y la
 * preparación se deriva solo de observaciones congeladas elegibles, sin
 * bloquear jamás la elección.
 */
@Testcontainers
class PrerequisiteGraphDbTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static JdbcTemplate jdbc;
    private static Db db;
    private static PrerequisiteGraph graph;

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
        db = new Db(jdbc, json, transactionTemplate);
        graph = new PrerequisiteGraph(db);
    }

    @AfterAll
    static void teardown() {
        if (postgres != null) postgres.stop();
    }

    @BeforeEach
    void cleanup() {
        jdbc.update("DELETE FROM learning_observation");
        jdbc.update("DELETE FROM practice_session");
        jdbc.update("DELETE FROM problem");
    }

    private void problem(int id) {
        jdbc.update("INSERT INTO problem(id,title,personal_only) VALUES (?, 'Reto sintético R-506', false)", id);
    }

    private void observation(int problemId, String concept, String decision, String category,
                             String classificationStatus) {
        var sessionId = UUID.randomUUID();
        boolean review = "REVIEW".equals(category);
        jdbc.update("""
                INSERT INTO practice_session(id,problem_id,goal,minutes,review,reflection,autonomous,started_at,finished_at)
                VALUES (?,?,'',25,?,'reflexión sintética',true,?,?)
                """, sessionId, problemId, review, BASE.minusHours(1), BASE);
        jdbc.update("""
                INSERT INTO learning_observation(session_id,problem_id,started_at,finished_at,is_review,
                    reflection_length,concept,classification_status,policy_version,decision,category,reasons,evidence)
                VALUES (?,?,?, ?,?,10,?,?,'oportunidades-v1',?,?,'["ok"]'::jsonb,'[]'::jsonb)
                """, sessionId, problemId, BASE.minusHours(1), BASE, review, concept,
                classificationStatus, decision, category);
    }

    /** Oráculo independiente: aristas leídas directamente de la taxonomía. */
    private static LinkedHashSet<String> taxonomyEdges() {
        var edges = new LinkedHashSet<String>();
        for (var concept : Taxonomy.INSTANCE.concepts()) {
            for (String prerequisite : concept.prerequisites()) {
                edges.add(prerequisite + "->" + concept.id());
            }
        }
        return edges;
    }

    @Test
    void graphMatchesTaxonomyAndClassificationInDbCreatesNoEdge() {
        // Una clasificación (sin fuente revisada vigente) que declara Grafos como
        // prerrequisito de Arrays NO debe convertirse en arista del grafo: las
        // únicas aristas son las de la taxonomía versionada.
        jdbc.update("""
                INSERT INTO problem(id,title,personal_only,pedagogy)
                VALUES (506001,'Reto sintético R-506',false,
                    '{"concepts":["Arrays"],"prerequisites":["Grafos"],"level":3,"confidence":"MEDIA"}'::jsonb)
                """);

        // El grafo se (re)construye DESPUÉS de sembrar la ficha: ni siquiera un
        // servicio recién creado a partir de esa BD convierte su clasificación
        // en arista.
        var report = new PrerequisiteGraph(db).graph();
        assertThat(report.version()).isEqualTo("taxonomia-v1");
        assertThat(report.source()).isEqualTo("taxonomia");
        assertThat(report.includesReviewedClassifications()).isFalse();
        assertThat(report.blocksFreeChoice()).isFalse();
        assertThat(report.nodes()).hasSize(20);
        assertThat(report.nodes()).extracting(PrerequisiteGraph.Node::id)
                .containsExactlyInAnyOrderElementsOf(
                        Taxonomy.INSTANCE.concepts().stream().map(Taxonomy.Concept::id).toList());
        assertThat(report.topologicalOrder()).hasSize(20);
        assertThat(report.edges()).extracting(e -> e.fromId() + "->" + e.toId())
                .containsExactlyInAnyOrderElementsOf(taxonomyEdges());
        assertThat(report.edges()).extracting(PrerequisiteGraph.Edge::type)
                .containsOnly(PrerequisiteGraph.EdgeType.SUGERENCIA_PEDAGOGICA);
        assertThat(report.edges()).extracting(e -> e.fromId() + "->" + e.toId())
                .doesNotContain("grafos->arrays");
    }

    @Test
    void readinessDistinguishesEvidenceStatesWithoutBlocking() {
        problem(506002);
        // Bucles: aplicación elegible (INCLUDED + AUTONOMOUS_SOLVED + REVIEWED).
        observation(506002, "Bucles", "INCLUDED", "AUTONOMOUS_SOLVED", "REVIEWED");
        // Enteros: solo REVIEW (retención, no aplicación) y una EXCLUDED con
        // concept=null, como la captura real de R-601 (concepto solo en
        // INCLUDED); ninguna cuenta como aplicación y solo la REVIEW es
        // atribuible por el concepto congelado.
        observation(506002, "Enteros", "INCLUDED", "REVIEW", "REVIEWED");
        observation(506002, null, "EXCLUDED", "INSUFFICIENT_EVIDENCE", "PROVISIONAL");
        // Condicionales: sin ninguna observación atribuible.

        var report = graph.readiness("Arrays");
        assertThat(report.conceptId()).isEqualTo("arrays");
        assertThat(report.blocksFreeChoice()).isFalse();
        Map<String, PrerequisiteGraph.PrerequisiteReadiness> byId = report.prerequisites().stream()
                .collect(Collectors.toMap(PrerequisiteGraph.PrerequisiteReadiness::conceptId, p -> p));
        // Cierre transitivo de Arrays: directos bucles/enteros; indirecto condicionales.
        assertThat(byId.keySet()).containsExactlyInAnyOrder("bucles", "enteros", "condicionales");

        assertThat(byId.get("bucles").evidenceState())
                .isEqualTo(PrerequisiteGraph.EvidenceState.CON_EVIDENCIA);
        assertThat(byId.get("bucles").eligibleObservations()).isEqualTo(1);
        assertThat(byId.get("bucles").direct()).isTrue();
        assertThat(byId.get("bucles").distance()).isEqualTo(1);

        assertThat(byId.get("enteros").evidenceState())
                .isEqualTo(PrerequisiteGraph.EvidenceState.SIN_EVIDENCIA);
        assertThat(byId.get("enteros").eligibleObservations()).isZero();
        // Atribuible solo la REVIEW (la EXCLUDED lleva concept=null, como en la
        // captura real); aun así basta para SIN_EVIDENCIA sin ser CON_EVIDENCIA.
        assertThat(byId.get("enteros").attributableObservations()).isEqualTo(1);
        assertThat(byId.get("enteros").direct()).isTrue();

        assertThat(byId.get("condicionales").evidenceState())
                .isEqualTo(PrerequisiteGraph.EvidenceState.SIN_DATOS);
        assertThat(byId.get("condicionales").eligibleObservations()).isZero();
        assertThat(byId.get("condicionales").attributableObservations()).isZero();
        assertThat(byId.get("condicionales").direct()).isFalse();
        assertThat(byId.get("condicionales").distance()).isEqualTo(2);

        // Resolver por id y por nombre da el mismo concepto.
        assertThat(graph.readiness("arrays").conceptName()).isEqualTo("Arrays");
    }

    @Test
    void variantObservationCountsForCanonicalPrerequisiteButFreeVariantDoesNot() {
        problem(506004);
        // La observación congelada dice «bucles»; la proyección la cuenta para «Bucles».
        observation(506004, "bucles", "INCLUDED", "AUTONOMOUS_SOLVED", "REVIEWED");
        // «Bucles simples» no mapea: suma atribuible a su propio texto, no a Bucles.
        observation(506004, "Bucles simples", "INCLUDED", "AUTONOMOUS_SOLVED", "REVIEWED");

        var report = graph.readiness("Arrays");
        Map<String, PrerequisiteGraph.PrerequisiteReadiness> byId = report.prerequisites().stream()
                .collect(Collectors.toMap(PrerequisiteGraph.PrerequisiteReadiness::conceptId, p -> p));
        assertThat(byId.get("bucles").evidenceState())
                .isEqualTo(PrerequisiteGraph.EvidenceState.CON_EVIDENCIA);
        assertThat(byId.get("bucles").eligibleObservations()).isEqualTo(1);
        assertThat(byId.get("bucles").attributableObservations()).isEqualTo(1);

        // La petición también se resuelve normalizada (por id, exacto o normalizado).
        assertThat(graph.readiness("  BUCLES ").conceptId()).isEqualTo("bucles");
        assertThat(graph.readiness("bucles").conceptName()).isEqualTo("Bucles");
    }

    @Test
    void unknownOrAnnexConceptIsInvalidVocabularyNotMissingData() {
        for (String ref : new ArrayList<>(java.util.List.of("Intervalos", "Bucles simples", "no-existe", " ", ""))) {
            assertThatThrownBy(() -> graph.readiness(ref))
                    .as("referencia %s", ref)
                    .isInstanceOfSatisfying(Api.class, api -> {
                        assertThat(api.status).isEqualTo(400);
                        assertThat(api.code).isEqualTo("concepto_no_canonico");
                    });
        }
        assertThatThrownBy(() -> graph.readiness(null))
                .isInstanceOfSatisfying(Api.class, api -> assertThat(api.code).isEqualTo("concepto_no_canonico"));
    }

    @Test
    void endpointsExposeGraphAndReadinessOverHttp() throws Exception {
        problem(506003);
        observation(506003, "Bucles", "INCLUDED", "ASSISTED_SOLVED", "REVIEWED");

        var practice = new Practice(db);
        var catalog = new Catalog(db, practice);
        var learning = new Learning(db, catalog, practice);
        var api = new WorkspaceApi(catalog, practice, null, null, learning, null,
                new Backup(db, learning), null, null, null, null, null, null, null, null, graph);
        var mvc = MockMvcBuilders.standaloneSetup(api).setControllerAdvice(new ApiErrors()).build();

        mvc.perform(get("/api/v1/learning/graph"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value("taxonomia-v1"))
                .andExpect(jsonPath("$.source").value("taxonomia"))
                .andExpect(jsonPath("$.includesReviewedClassifications").value(false))
                .andExpect(jsonPath("$.blocksFreeChoice").value(false))
                .andExpect(jsonPath("$.nodes.length()").value(20))
                .andExpect(jsonPath("$.edges.length()").value(taxonomyEdges().size()))
                .andExpect(jsonPath("$.edges[0].type").value("SUGERENCIA_PEDAGOGICA"))
                .andExpect(jsonPath("$.topologicalOrder.length()").value(20));

        mvc.perform(get("/api/v1/learning/graph/readiness").param("concept", "Arrays"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conceptId").value("arrays"))
                .andExpect(jsonPath("$.blocksFreeChoice").value(false))
                .andExpect(jsonPath("$.prerequisites[?(@.conceptId=='bucles')].evidenceState")
                        .value("CON_EVIDENCIA"));

        // Vocabulario no canónico (anexo provisional): 400 con código estable,
        // nunca un informe SIN_DATOS ni una denegación de elección.
        mvc.perform(get("/api/v1/learning/graph/readiness").param("concept", "Intervalos"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("concepto_no_canonico"));
    }
}
