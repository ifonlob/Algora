package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
 * Endpoint de señales por revisión almacenada (R-606): solo lectura, sin
 * código en la solicitud ni en la respuesta, propuestas siempre
 * «propuesta» y 404 si la revisión no pertenece al reto pedido.
 */
@Testcontainers
class StaticSignalsEndpointTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static JdbcTemplate jdbc;
    private static MockMvc mvc;

    @BeforeAll
    static void setupDatabase() {
        postgres.start();
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        org.flywaydb.core.Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration").load().migrate();
        Db dbWrapper = new Db(jdbc, new ObjectMapper(),
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
        var api = new WorkspaceApi(null, new Practice(dbWrapper), null, null, null, null,
                null, null, null, null, null, null, null, null, null, null);
        mvc = MockMvcBuilders.standaloneSetup(api).setControllerAdvice(new ApiErrors()).build();
    }

    @AfterAll
    static void teardown() {
        if (postgres != null) postgres.stop();
    }

    @BeforeEach
    void cleanup() {
        jdbc.update("DELETE FROM revision");
        jdbc.update("DELETE FROM problem");
    }

    private UUID revision(int problemId, String language, String code) {
        jdbc.update("INSERT INTO problem(id,title,personal_only) VALUES (?, 'Reto sintético R-606', false)",
                problemId);
        return jdbc.queryForObject("""
                INSERT INTO revision(problem_id,code,name,kind,language)
                VALUES (?,?, 'Sintética', 'MANUAL', ?) RETURNING id
                """, UUID.class, problemId, code, language);
    }

    @Test
    void signalsOfStoredRevisionAreReturnedWithoutCode() throws Exception {
        String code = """
                class solution {
                    public static void main(String[] args) {
                        for (int i = 0; i < 1; i++) { }
                        System.out.println("oculto-para-la-api");
                    }
                }
                """;
        var revisionId = revision(606001, "JAVA", code);

        var body = mvc.perform(get("/api/v1/problems/606001/revisions/{revisionId}/signals", revisionId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revisionId").value(revisionId.toString()))
                .andExpect(jsonPath("$.problemId").value(606001))
                .andExpect(jsonPath("$.language").value("JAVA"))
                .andExpect(jsonPath("$.analysis.policyVersion").value("señales-v1"))
                .andExpect(jsonPath("$.analysis.braceBalanced").value(true))
                .andReturn().getResponse().getContentAsString();
        var json = new ObjectMapper().readTree(body);
        var signals = json.path("analysis").path("signals");
        java.util.function.Function<String, Integer> signalCount = signalCode -> {
            for (var signal : signals) {
                if (signal.path("code").asText().equals(signalCode)) return signal.path("count").asInt();
            }
            return null;
        };
        assertThat(signalCount.apply("LOOPS")).isEqualTo(1);
        assertThat(signalCount.apply("CONSOLE_OUTPUT")).isEqualTo(1);
        var proposals = json.path("analysis").path("proposals");
        assertThat(proposals).isNotEmpty();
        for (var proposal : proposals) {
            assertThat(proposal.path("status").asText()).isEqualTo("propuesta");
        }
        assertThat(proposals.toString()).contains("bucles").contains("entrada-y-salida");
        // Ni el código ni su literal salen por la API de señales (el campo
        // «code» de cada señal es el código estable de la señal, no el código fuente).
        assertThat(body).doesNotContain("oculto-para-la-api");
        assertThat(body).doesNotContain("for (int i");
        assertThat(json.has("code")).isFalse();
        assertThat(json.path("analysis").has("code")).isFalse();
    }

    @Test
    void revisionFromAnotherProblemIsNotFound() throws Exception {
        var revisionId = revision(606002, "C", "int main(void) { return 0; }");
        mvc.perform(get("/api/v1/problems/606999/revisions/{revisionId}/signals", revisionId))
                .andExpect(status().isNotFound());
    }
}
