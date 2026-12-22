package es.retolab;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** T05 (S-P2-2): revocación de conexión temporal de ChatProvider al restaurar o borrar el espacio. */
@Testcontainers
class WorkspaceProviderRevocationTest {
    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb").withUsername("test").withPassword("test");

    private static Db db;
    private static JdbcTemplate jdbc;
    private static Learning learning;
    private static Practice practice;
    private HttpServer aiServer;
    private ChatProvider provider;
    private Backup backup;
    private final AtomicInteger calls = new AtomicInteger();

    @BeforeAll
    static void setupDb() {
        postgres.start();
        var ds = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        jdbc = new JdbcTemplate(ds);
        var json = new ObjectMapper().registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
                .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        org.flywaydb.core.Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration").load().migrate();
        db = new Db(jdbc, json, new TransactionTemplate(new DataSourceTransactionManager(ds)));
        practice = new Practice(db);
        learning = new Learning(db, new Catalog(db, practice), practice);
    }

    @AfterAll
    static void stopDb() {
        if (postgres != null) postgres.stop();
    }

    @BeforeEach
    void setupServer() throws IOException {
        calls.set(0);
        aiServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        aiServer.createContext("/", exchange -> {
            calls.incrementAndGet();
            try (exchange) {
                byte[] out = "{\"data\":[]}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, out.length);
                exchange.getResponseBody().write(out);
            }
        });
        aiServer.start();
        var settings = new RetolabApplication.Settings("", "",
                "http://127.0.0.1:" + aiServer.getAddress().getPort() + "/v1", "", "server-base", false);
        provider = new ChatProvider(settings, db);
        backup = new Backup(db, learning, provider, practice);
        jdbc.update("DELETE FROM tutoring");
        jdbc.update("DELETE FROM practice_session");
        jdbc.update("DELETE FROM revision");
        jdbc.update("DELETE FROM draft");
        jdbc.update("DELETE FROM study");
        jdbc.update("DELETE FROM problem");
        jdbc.update("UPDATE workspace SET settings='{}'::jsonb, generation=gen_random_uuid()");
    }

    @AfterEach
    void stopServer() { aiServer.stop(0); }

    private UUID currentGeneration() {
        return jdbc.queryForObject("SELECT generation FROM workspace", UUID.class);
    }

    @Test
    void deleteAndRestoreRevokeTemporaryProviderWhilePreservingServerDefaultAndRollback() {
        UUID initialGen = currentGeneration();
        String secret = "clave-temporal-sintetica-123";
        var tempInfo = provider.configure(initialGen,
                new ChatProvider.Change(provider.info().version(), ChatProvider.Source.SERVER, "temp-model", secret));
        assertThat(tempInfo.temporary()).isTrue();
        var exported = backup.export();
        assertThat(exported.toString()).doesNotContain(secret);

        // Fallo / rollback en restauración no revoca el proveedor temporal ni cambia generación.
        assertThatThrownBy(() -> backup.restore(initialGen, db.json.createObjectNode().put("format", "invalido")))
                .isInstanceOf(Api.class);
        assertThat(provider.info().version()).isEqualTo(tempInfo.version());
        assertThat(provider.info().temporary()).isTrue();

        // Borrado del espacio revoca el proveedor temporal y conserva la configuración fija de servidor.
        var afterDelete = backup.delete(initialGen, "BORRAR");
        assertThat(afterDelete.generation()).isNotEqualTo(initialGen);
        assertThat(provider.info().temporary()).isFalse();
        assertThat(provider.info().model()).isEqualTo("server-base");
        assertThat(provider.info().version()).isNotEqualTo(tempInfo.version());
        assertThatThrownBy(() -> provider.explain(tempInfo.version(), "pista", db.json.createObjectNode(), false, () -> false))
                .isInstanceOf(CancellationException.class);
        assertThat(calls.get()).isZero();

        // Reconfigurar con generación antigua falla con 409 espacio_cambiado.
        assertThatThrownBy(() -> provider.configure(initialGen,
                new ChatProvider.Change(provider.info().version(), ChatProvider.Source.SERVER, "late-model", "late-key")))
                .isInstanceOfSatisfying(Api.class, api -> assertThat(api.status).isEqualTo(409));

        // Restauración también revoca proveedor temporal y desactiva allowAi.
        var tempBeforeRestore = provider.configure(afterDelete.generation(),
                new ChatProvider.Change(provider.info().version(), ChatProvider.Source.SERVER, "temp-2", "clave-2"));
        assertThat(tempBeforeRestore.temporary()).isTrue();
        var afterRestore = backup.restore(afterDelete.generation(), exported);
        assertThat(afterRestore.preferences().allowAi()).isFalse();
        assertThat(provider.info().temporary()).isFalse();
        assertThat(provider.info().model()).isEqualTo("server-base");
        assertThat(provider.info().version()).isNotEqualTo(tempBeforeRestore.version());
        assertThat(calls.get()).isZero();
    }
}
