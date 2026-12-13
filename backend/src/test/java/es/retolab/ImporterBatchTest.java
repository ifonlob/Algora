package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.flywaydb.core.Flyway;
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

/**
 * Lotes revisables de muestras (R-204): modo BATCH del importador sobre PostgreSQL 17 real
 * con los dobles DNS/HTTP de {@link ImporterPersistenceTest}. Sin red real.
 */
@Testcontainers
class ImporterBatchTest {
    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17");
    private static Db db;
    private final Map<String, HttpResponse<byte[]>> responses = new HashMap<>();
    private final List<String> requested = new ArrayList<>();
    private Importer importer;

    @BeforeAll
    static void migrate() {
        var source = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Flyway.configure().dataSource(source).load().migrate();
        db = new Db(new JdbcTemplate(source), new ObjectMapper().findAndRegisterModules(),
                new TransactionTemplate(new DataSourceTransactionManager(source)));
    }

    @BeforeEach
    void reset() {
        db.sql.execute("TRUNCATE import_job, source_cache, problem CASCADE");
        responses.clear();
        requested.clear();
        importer = new Importer(db, new RetolabApplication.Settings("", "", "", "", "", false));
    }

    @Test
    void mixedBatchClassifiesEachProblemAndPreservesFailedData() throws IOException {
        officialProblem(701, "dato701\n", "salida 701\n");
        officialProblem(702, "dato702\n", "salida 702\n");
        // 702 ya está preparada antes del lote: debe omitirse sin petición de red.
        assertJob(doneRefresh(702), "DONE", 1);

        body(statementRoute(703), statement("Ficha sin muestra", ""));
        response(statementRoute(704), 404, new byte[0]);
        String previousFingerprint = Db.hash("fuente-previa-704");
        db.sql.update("""
                INSERT INTO problem(id,title,checked_at)
                VALUES (704,'Ficha previa 704',now()-interval '13 hours')
                """);
        db.sql.update("INSERT INTO problem_source(problem_id,fingerprint,current,metadata) VALUES (704,?,true,'{}'::jsonb)",
                previousFingerprint);
        var previousProblem = rows("SELECT to_jsonb(p) FROM problem p WHERE id=704").getFirst();
        var previousSource = currentSource(704);

        requested.clear();
        var job = runBatch(List.of(701, 702, 703, 704));

        assertThat(job.mode()).isEqualTo(Importer.Mode.BATCH);
        assertThat(job.target()).isNull();
        assertJob(job, "PARTIAL", 2);
        var errors = errorTexts(job);
        assertThat(errors).hasSize(2);
        assertThat(errors.get(0)).startsWith("#703 SIN_MUESTRA_PUBLICA: ");
        assertThat(errors.get(1)).startsWith("#704 FALLO_IMPORTACION: ").contains("HTTP 404");

        // Orden de la petición, sin red para la ya preparada.
        assertThat(statementRequests(701)).isEqualTo(1);
        assertThat(statementRequests(702)).isEqualTo(0);
        assertThat(statementRequests(703)).isEqualTo(1);
        assertThat(statementRequests(704)).isEqualTo(1);

        // Correspondencia: la muestra persistida es la servida por el doble, para la huella vigente.
        var sample = rows("SELECT to_jsonb(t) FROM test_case t WHERE problem_id=701").getFirst();
        assertThat(sample.path("origin").asText()).isEqualTo("PUBLIC");
        assertThat(sample.path("stdin").asText()).isEqualTo("dato701\n");
        assertThat(sample.path("expected").asText()).isEqualTo("salida 701\n");
        assertThat(sample.path("source_version").asText())
                .isEqualTo(currentSource(701).path("fingerprint").asText());

        // 703 importó ficha y fuente vigente, pero sin muestra: no cuenta como preparada.
        assertThat(currentSource(703).path("fingerprint").asText()).isNotBlank();
        assertThat(rows("SELECT to_jsonb(t) FROM test_case t WHERE problem_id=703")).isEmpty();

        // La ficha con fallo conserva intactos sus datos previos (R-202).
        assertThat(rows("SELECT to_jsonb(p) FROM problem p WHERE id=704")).containsExactly(previousProblem);
        assertThat(currentSource(704)).isEqualTo(previousSource);
        assertThat(rows("SELECT to_jsonb(t) FROM test_case t WHERE problem_id=704")).isEmpty();
    }

    @Test
    void rerunningTheSameBatchOmitsEverythingWithoutNetworkOrDuplicates() throws IOException {
        officialProblem(701, "dato701\n", "salida 701\n");
        officialProblem(702, "dato702\n", "salida 702\n");
        assertJob(runBatch(List.of(701, 702)), "DONE", 2);
        assertThat(rows("SELECT to_jsonb(t) FROM test_case t")).hasSize(2);

        responses.clear(); // Cualquier petición adicional haría fallar el doble.
        requested.clear();
        assertJob(runBatch(List.of(701, 702)), "DONE", 2);
        assertThat(requested).isEmpty();
        assertThat(rows("SELECT to_jsonb(t) FROM test_case t")).hasSize(2);
        assertThat(db.sql.queryForObject("SELECT count(*) FROM problem_source WHERE current", Integer.class))
                .isEqualTo(2);
    }

    @Test
    void batchValidationRejectsWithoutCreatingJobs() {
        List<List<Integer>> invalid = List.of(
                List.of(),
                IntStream.rangeClosed(100, 150).boxed().toList(), // 51 ids
                List.of(701, 701),
                List.of(99),
                List.of(1000000),
                Arrays.asList(701, null));
        for (var ids : invalid) {
            assertThatThrownBy(() -> importer.enqueue(null,
                    new Importer.Request(Importer.Mode.BATCH, null, null, ids)))
                    .isInstanceOfSatisfying(Api.class, api -> assertThat(api.status).isEqualTo(400));
        }
        assertThatThrownBy(() -> importer.enqueue(null,
                new Importer.Request(Importer.Mode.BATCH, null, null, null)))
                .isInstanceOfSatisfying(Api.class, api -> assertThat(api.status).isEqualTo(400));
        assertThat(db.sql.queryForObject("SELECT count(*) FROM import_job", Integer.class)).isZero();
    }

    @Test
    void batchOfOnlyOmittedProblemsIsDone() throws IOException {
        officialProblem(701, "dato701\n", "salida 701\n");
        assertJob(doneRefresh(701), "DONE", 1);

        responses.clear();
        requested.clear();
        assertJob(runBatch(List.of(701)), "DONE", 1);
        assertThat(requested).isEmpty();
    }

    @Test
    void batchWithSingleFailureIsFailed() {
        response(statementRoute(705), 404, new byte[0]);
        var job = runBatch(List.of(705));
        assertJob(job, "FAILED", 0);
        assertThat(errorTexts(job)).hasSize(1);
        assertThat(errorTexts(job).get(0)).startsWith("#705 FALLO_IMPORTACION: ");
    }

    private Importer.Job doneRefresh(int id) throws IOException {
        return run(new Importer.Request(Importer.Mode.PROBLEM, Catalog.BASE + statementRoute(id), null));
    }

    private Importer.Job runBatch(List<Integer> ids) {
        return run(new Importer.Request(Importer.Mode.BATCH, null, null, ids));
    }

    private Importer.Job run(Importer.Request request) {
        InetAddress official;
        try {
            official = InetAddress.getByAddress(new byte[]{(byte) 192, 0, 2, 1});
        } catch (IOException e) {
            throw new AssertionError(e);
        }
        try (var dns = mockStatic(InetAddress.class, invocation -> {
            if (invocation.getMethod().getName().equals("getAllByName")
                    && "aceptaelreto.com".equals(invocation.getArgument(0))) return new InetAddress[]{official};
            return invocation.callRealMethod(); // PostgreSQL still opens its real local connection.
        }); var http = mockStatic(Http.class, invocation -> {
            HttpRequest incoming = invocation.getArgument(0);
            String route = incoming.uri().getRawPath();
            if (incoming.uri().getRawQuery() != null) route += "?" + incoming.uri().getRawQuery();
            requested.add(route);
            HttpResponse<byte[]> fixture = responses.get(route);
            if (fixture != null) return fixture;
            if (route.startsWith("/problem/credits.php?") || route.matches("/ws/problem/\\d+/cat")) return notFound();
            throw new AssertionError("Consulta sin fixture: " + route);
        })) {
            var queued = importer.enqueue(null, request);
            importer.processQueue();
            var finished = importer.latest();
            assertThat(finished.id()).isEqualTo(queued.id());
            return finished;
        }
    }

    private long statementRequests(int id) {
        return requested.stream().filter(statementRoute(id)::equals).count();
    }

    private static void assertJob(Importer.Job job, String state, int processed) {
        assertThat(job.state()).as("incidencias de importación: %s", job.errors()).isEqualTo(state);
        assertThat(job.processed()).isEqualTo(processed);
    }

    private static List<String> errorTexts(Importer.Job job) {
        return job.errors().valueStream().map(JsonNode::asText).toList();
    }

    private void officialProblem(int id, String stdin, String expected) throws IOException {
        String zip = "/pub/problems/v007/01/sam/fixture" + id + ".zip";
        body(statementRoute(id), statement("Ficha " + id,
                "<a title='Descargar el ejemplo' href='" + zip + "'>ZIP</a>"));
        var bytes = new ByteArrayOutputStream();
        try (var out = new ZipOutputStream(bytes)) {
            for (var entry : Map.of("sample.in", stdin, "sample.out", expected).entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey()));
                out.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        response(zip, 200, bytes.toByteArray());
    }

    private static String statementRoute(int id) {
        return "/problem/statement.php?id=" + id;
    }

    private static String statement(String title, String link) {
        return """
                <main id="content"><h1>%s</h1>
                <section id="exercise"><h2>Entrada</h2><p>Entrada</p><h2>Salida</h2><p>Un valor</p></section>
                %s</main>
                """.formatted(title, link);
    }

    private void body(String route, String content) {
        response(route, 200, content.getBytes(StandardCharsets.UTF_8));
    }

    private void response(String route, int status, byte[] content) {
        responses.put(route, httpResponse(status, content));
    }

    private static HttpResponse<byte[]> notFound() {
        return httpResponse(404, new byte[0]);
    }

    @SuppressWarnings("unchecked")
    private static HttpResponse<byte[]> httpResponse(int status, byte[] content) {
        HttpResponse<byte[]> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(content);
        when(response.headers()).thenReturn(HttpHeaders.of(Map.of(), (name, value) -> true));
        return response;
    }

    private static JsonNode currentSource(int id) {
        return rows("SELECT to_jsonb(s) FROM problem_source s WHERE problem_id=" + id + " AND current").getFirst();
    }

    private static List<JsonNode> rows(String sql) {
        return db.sql.query(sql, (row, n) -> db.parse(row.getString(1)));
    }
}
