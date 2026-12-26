package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

@Testcontainers
class ImporterPersistenceTest {
    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17");
    private static Db db;
    private static final String VOLUMES = "/ws/volume/";
    private static final String LISTING = "/ws/volume/77/problems/";
    private static final String STATEMENT = "/problem/statement.php?id=701";
    private static final String ZIP = "/pub/problems/v007/01/sam/fixture.zip";
    private static final String CREDITS = "/problem/credits.php?id=701";
    private static final String CATEGORIES = "/ws/problem/701/cat";
    private final Map<String, HttpResponse<byte[]>> responses = new HashMap<>();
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
        importer = new Importer(db, new RetolabApplication.Settings("", "", "", "", "", false));
    }

    @Test
    void retriesAnIncompleteVolumeWithoutReimportingAnAlreadyCheckedProblem() throws IOException {
        body(VOLUMES, """
                {"subcats":[{"id":77,"name":"7","numOfProblems":2}]}
                """);
        body(LISTING, """
                {"problem":{"num":701,"title":"Ficha sintética"},
                 "nextLink":"/ws/volume/77/problems/?page=2"}
                """);
        body(LISTING + "?page=2", """
                {"problem":[{"num":702,"title":"Otra ficha sintética"}]}
                """);
        officialProblem("Primera versión", "42 \n");
        response("/problem/statement.php?id=702", 404, new byte[0]);

        assertJob(run(new Importer.Request(Importer.Mode.VOLUME, null, 7)), "PARTIAL", 1, "#702");
        JsonNode checked = currentSource();
        assertThat(db.sql.queryForObject("SELECT checked_at IS NULL FROM problem WHERE id=702", Boolean.class)).isTrue();

        responses.remove(STATEMENT); // This fixture must not be downloaded again in the volume retry.
        body("/problem/statement.php?id=702", statement("Ficha sin muestra", ""));
        assertJob(run(new Importer.Request(Importer.Mode.VOLUME, null, 7)), "DONE", 2);
        assertThat(currentSource()).isEqualTo(checked);
        assertThat(db.sql.queryForObject("SELECT count(*) FROM problem_source WHERE current", Integer.class)).isEqualTo(2);
        assertThat(rows("SELECT to_jsonb(t) FROM test_case t")).hasSize(1);
    }

    @Test
    void preservesPrivateTitleAcrossDiscoveryImportAndBackup() throws IOException {
        var practice = new Practice(db);
        var catalog = new Catalog(db, practice);
        var learning = new Learning(db, catalog, practice);
        var backup = new Backup(db, learning);
        practice.personalProblem(learning.workspace().generation(),
                new Practice.PersonalProblem(Catalog.BASE + STATEMENT, "Título privado", "Enunciado sintético"));

        var legacy = backup.export();
        ((ObjectNode) legacy.path("tables").path("study").get(0)).remove("personal_title");
        var empty = backup.delete(learning.workspace().generation(), "BORRAR");
        backup.restore(empty.generation(), legacy);
        assertThat(catalog.detail(701).problem().title()).isEqualTo("Título privado");
        assertThat(db.sql.queryForObject("SELECT personal_title FROM study WHERE problem_id=701", String.class))
                .isEqualTo("Título privado");

        ((ArrayNode) legacy.path("tables").path("study")).removeAll();
        empty = backup.delete(learning.workspace().generation(), "BORRAR");
        backup.restore(empty.generation(), legacy);

        body(VOLUMES, """
                {"subcats":[{"id":77,"name":"7","numOfProblems":1}]}
                """);
        body(LISTING, """
                {"problem":{"num":701,"title":"Ficha sintética"}}
                """);
        response(STATEMENT, 404, new byte[0]);
        assertJob(run(new Importer.Request(Importer.Mode.VOLUME, null, 7)), "FAILED", 0, "#701");
        assertThat(catalog.detail(701).problem().title()).isEqualTo("Título privado");
        officialProblem("Primera versión", "42 \n");
        assertJob(refresh(), "DONE", 1);
        assertThat(catalog.detail(701).problem().title()).isEqualTo("Título privado");
        for (String search : List.of("Título privado", "Ficha sintética")) {
            assertThat(catalog.list(new Catalog.Query(search, null, null, null, null, false, false, false, 0)).items())
                    .extracting(Catalog.Problem::id).containsExactly(701);
        }

        var adopted = backup.export();
        empty = backup.delete(learning.workspace().generation(), "BORRAR");
        assertThat(catalog.detail(701).problem().title()).isEqualTo("Ficha sintética");
        backup.restore(empty.generation(), adopted);
        assertThat(catalog.detail(701).problem().title()).isEqualTo("Título privado");
    }

    @Test
    void preservesNotebookAndSourceHistoryAcrossRetriesAndAValidChange() throws IOException {
        db.sql.update("INSERT INTO problem(id,title,personal_only) VALUES (701,'Ficha privada',true)");
        db.sql.update("""
                INSERT INTO study(problem_id,version,work,favorite,notes,private_statement)
                VALUES (701,gen_random_uuid(),'ACTIVE',true,'Nota sintética','Texto propio')
                """);
        List<JsonNode> privateStudy = rows("SELECT to_jsonb(s) FROM study s");
        officialProblem("Primera versión", "42 \n");
        assertJob(refresh(), "DONE", 1);
        assertThat(rows("SELECT to_jsonb(s) FROM study s")).isEqualTo(privateStudy);
        JsonNode source = currentSource();
        db.sql.update("UPDATE problem SET reviewed_source=?, pedagogy='{\"level\":2}' WHERE id=701",
                source.path("fingerprint").asText());
        db.sql.update("""
                UPDATE study SET classification='{"level":3}', classification_source_version=? WHERE problem_id=701
                """, source.path("fingerprint").asText());
        db.sql.update("""
                INSERT INTO draft(problem_id,language,version,code)
                VALUES (701,'JAVA',gen_random_uuid(),'Borrador Java'), (701,'C',gen_random_uuid(),'Borrador C')
                """);
        db.sql.update("""
                INSERT INTO test_case(problem_id,origin,name,stdin,expected,validation,validated_for)
                VALUES (701,'PERSONAL','Caso propio','entrada','salida',null,null),
                       (701,'VALIDATED','Caso validado','entrada','salida','Validación sintética',?)
                """, source.path("fingerprint").asText());
        List<JsonNode> drafts = rows("SELECT to_jsonb(d) FROM draft d ORDER BY language");
        List<JsonNode> study = rows("SELECT to_jsonb(s) FROM study s");
        List<JsonNode> tests = allTests();
        assertThat(tests).anySatisfy(test -> {
            assertThat(test.path("origin").asText()).isEqualTo("PUBLIC");
            assertThat(test.path("source_version")).isEqualTo(source.path("fingerprint"));
            assertThat(test.path("stdin").asText()).isEqualTo("dato\r\n");
            assertThat(test.path("expected").asText()).isEqualTo("42 \n");
        });

        assertJob(refresh(), "DONE", 1);
        assertThat(currentSource()).isEqualTo(source);
        assertThat(allTests()).isEqualTo(tests);

        response(STATEMENT, 200, new byte[0]);
        assertJob(refresh(), "FAILED", 0, "contenido vacío");
        body(STATEMENT, statement("Ficha sin enlace", ""));
        assertJob(refresh(), "FAILED", 0, "No aparece el ZIP anterior");
        officialProblem("Ficha con muestra incompleta", "42 \n");
        body(ZIP, "No es un ZIP");
        assertJob(refresh(), "FAILED", 0, "Falta sample.in o sample.out");
        assertThat(currentSource()).isEqualTo(source);
        assertThat(allTests()).isEqualTo(tests);

        officialProblem("Segunda versión", "43\n");
        assertJob(refresh(), "DONE", 1);
        JsonNode updated = currentSource();
        assertThat(updated.path("fingerprint")).isNotEqualTo(source.path("fingerprint"));
        assertThat(updated.path("metadata").path("url").asText()).isEqualTo(Catalog.BASE + STATEMENT);
        assertThat(updated.path("metadata").path("sampleUrl").asText()).isEqualTo(Catalog.BASE + ZIP);
        ObjectNode historical = source.deepCopy();
        historical.put("current", false);
        assertThat(rows("SELECT to_jsonb(s) FROM problem_source s WHERE NOT current")).containsExactly(historical);
        assertThat(allTests()).hasSize(4).containsAll(tests).anySatisfy(test -> {
            assertThat(test.path("source_version")).isEqualTo(updated.path("fingerprint"));
            assertThat(test.path("expected").asText()).isEqualTo("43\n");
        });
        assertThat(rows("SELECT to_jsonb(d) FROM draft d ORDER BY language")).isEqualTo(drafts);
        assertThat(rows("SELECT to_jsonb(s) FROM study s")).isEqualTo(study);
        assertThat(db.sql.queryForObject("SELECT reviewed_source FROM problem WHERE id=701", String.class))
                .isEqualTo(source.path("fingerprint").asText());
    }

    @Test
    void preservesLastValidStatisticsWhenTheNewObservationOmitsCounters() {
        body(VOLUMES, """
                {"subcats":[{"id":77,"name":"7","numOfProblems":1}]}
                """);
        body(LISTING, """
                {"problem":{"num":701,"title":"Ficha sintética","ac":10,"totalSubs":20,"dacu":8,"totalUsers":12}}
                """);
        body("/ws/cat/", """
                {"subcats":[{"id":2,"name":"Programación","numOfProblems":1,"numOfAllProblems":1}]}
                """);
        body("/ws/cat/2/problems", """
                {"problem":{"num":701,"title":"Ficha sintética"}}
                """);
        var catalog = new Importer.Request(Importer.Mode.CATALOG, null, null);
        assertJob(run(catalog), "DONE", 1);
        List<JsonNode> stats = rows("SELECT stats FROM problem WHERE id=701");
        List<JsonNode> topics = rows("SELECT catalog_topics FROM problem WHERE id=701");
        assertThat(stats.getFirst().path("totalUsers").asInt()).isEqualTo(12);

        db.sql.update("UPDATE source_cache SET fetched_at=now()-interval '7 hours'");
        body(LISTING, """
                {"problem":{"num":701,"title":"Título actualizado","ac":11,"totalSubs":21}}
                """);
        body("/ws/cat/2/problems", """
                {"problem":[]}
                """);
        assertJob(run(catalog), "PARTIAL", 1, "página sin problemas");
        assertThat(db.sql.queryForObject("SELECT title FROM problem WHERE id=701", String.class))
                .isEqualTo("Título actualizado");
        assertThat(rows("SELECT stats FROM problem WHERE id=701")).isEqualTo(stats);
        assertThat(rows("SELECT catalog_topics FROM problem WHERE id=701")).isEqualTo(topics);

        db.sql.update("UPDATE source_cache SET fetched_at=now()-interval '7 hours'");
        body(LISTING, """
                {"problem":{"num":701,"title":"Título actualizado","ac":11,"totalSubs":21,"dacu":9,"totalUsers":13}}
                """);
        body("/ws/cat/2/problems", """
                {"problem":{"num":701,"title":"Título actualizado"}}
                """);
        assertJob(run(catalog), "DONE", 1);
        List<JsonNode> updatedStats = rows("SELECT stats FROM problem WHERE id=701");
        List<JsonNode> updatedTopics = rows("SELECT catalog_topics FROM problem WHERE id=701");
        assertThat(updatedStats.getFirst().path("totalUsers").asInt()).isEqualTo(13);

        db.sql.update("UPDATE source_cache SET fetched_at=now()-interval '7 hours'");
        body(VOLUMES, """
                {"subcats":[]}
                """);
        assertJob(run(catalog), "FAILED", 0, "listado dinámico de volúmenes llegó incompleto");
        assertThat(rows("SELECT stats FROM problem WHERE id=701")).isEqualTo(updatedStats);
        assertThat(rows("SELECT catalog_topics FROM problem WHERE id=701")).isEqualTo(updatedTopics);
    }

    @Test
    void keepsVerifiedAuthorAndCategoriesWhenOptionalResponsesAreIncomplete() throws IOException {
        db.sql.update("""
                INSERT INTO problem(id,title,starter,pedagogy)
                VALUES (701,'Ficha sintética',true,'{"author":"Atribución inicial"}')
                """);
        officialProblem("Primera versión", "42 \n");
        body(CREDITS, "<div id='credits'><b>Autor</b><a>Autor verificado</a></div>");
        body(CATEGORIES, """
                {"category":[{"name":"Matrices"},{"name":"Bucles"}]}
                """);
        assertJob(refresh(), "DONE", 1);
        JsonNode verified = currentSource();
        assertThat(verified.path("metadata").path("author").asText()).isEqualTo("Autor verificado");
        assertThat(verified.path("metadata").path("categories").size()).isEqualTo(2);

        response(CREDITS, 404, new byte[0]);
        body(CATEGORIES, """
                {"category":[{"name":"Matrices"},{}]}
                """);
        assertJob(refresh(), "DONE", 1);
        assertThat(currentSource()).isEqualTo(verified);

        body(CREDITS, "<div id='credits'><b>Revisor</b><a>Otra atribución</a></div>");
        assertJob(refresh(), "DONE", 1);
        assertThat(currentSource()).isEqualTo(verified);

        body(CREDITS, "<div id='credits'><b>Autor</b><a>Autor corregido</a></div>");
        body(CATEGORIES, """
                {"category":{"name":"Matrices"}}
                """);
        assertJob(refresh(), "DONE", 1);
        JsonNode corrected = currentSource();
        assertThat(corrected.path("fingerprint")).isEqualTo(verified.path("fingerprint"));
        assertThat(corrected.path("metadata").path("author").asText()).isEqualTo("Autor corregido");
        assertThat(corrected.path("metadata").path("categories").get(0).asText()).isEqualTo("Matrices");
        assertThat(corrected.path("metadata").path("categories").size()).isEqualTo(1);
    }

    private Importer.Job refresh() {
        return run(new Importer.Request(Importer.Mode.PROBLEM, Catalog.BASE + STATEMENT, null));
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
            assertThat(db.sql.queryForObject("SELECT ticket IS NOT NULL FROM judge_request_gate", Boolean.class))
                    .as("El importador debe reservar el turno antes de iniciar HTTP").isTrue();
            HttpRequest incoming = invocation.getArgument(0);
            String route = incoming.uri().getRawPath();
            if (incoming.uri().getRawQuery() != null) route += "?" + incoming.uri().getRawQuery();
            HttpResponse<byte[]> fixture = responses.get(route);
            if (fixture != null) return fixture;
            if (route.startsWith("/problem/credits.php?") || route.matches("/ws/problem/\\d+/cat")) return notFound();
            throw new AssertionError("Consulta sin fixture: " + route);
        })) {
            var queued = importer.enqueue(null, request);
            importer.processQueue();
            assertThat(db.sql.queryForObject("""
                    SELECT ticket IS NULL AND next_ws_at > '-infinity' FROM judge_request_gate
                    """, Boolean.class)).as("El catálogo libera el turno y espacia el siguiente WS").isTrue();
            var finished = importer.latest();
            assertThat(finished.id()).isEqualTo(queued.id());
            return finished;
        }
    }

    private static void assertJob(Importer.Job job, String state, int processed, String... errors) {
        assertThat(job.state()).as("incidencias de importación: %s", job.errors()).isEqualTo(state);
        assertThat(job.processed()).isEqualTo(processed);
        assertThat(job.errors().size()).isEqualTo(errors.length);
        for (int i = 0; i < errors.length; i++) {
            assertThat(job.errors().get(i).asText()).contains(errors[i]);
        }
    }

    private void officialProblem(String content, String output) throws IOException {
        body(STATEMENT, statement(content, "<a title='Descargar el ejemplo' href='" + ZIP + "'>ZIP</a>"));
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (var entry : Map.of("sample.in", "dato\r\n", "sample.out", output).entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        response(ZIP, 200, bytes.toByteArray());
    }

    private static String statement(String content, String link) {
        return """
                <main id="content"><h1>Ficha sintética</h1>
                <section id="exercise"><h2>Entrada</h2><p>%s</p><h2>Salida</h2><p>Un valor</p></section>
                %s</main>
                """.formatted(content, link);
    }

    private void body(String route, String body) {
        response(route, 200, body.getBytes(StandardCharsets.UTF_8));
    }

    private void response(String route, int status, byte[] body) {
        responses.put(route, httpResponse(status, body));
    }

    private static HttpResponse<byte[]> notFound() {
        return httpResponse(404, new byte[0]);
    }

    @SuppressWarnings("unchecked")
    private static HttpResponse<byte[]> httpResponse(int status, byte[] body) {
        HttpResponse<byte[]> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        when(response.headers()).thenReturn(HttpHeaders.of(Map.of(), (name, value) -> true));
        return response;
    }

    private static JsonNode currentSource() {
        return rows("SELECT to_jsonb(s) FROM problem_source s WHERE problem_id=701 AND current").getFirst();
    }

    private static List<JsonNode> allTests() {
        return rows("SELECT to_jsonb(t) FROM test_case t ORDER BY id");
    }

    private static List<JsonNode> rows(String sql) {
        return db.sql.query(sql, (row, n) -> db.parse(row.getString(1)));
    }
}
