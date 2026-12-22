package es.retolab;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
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
    private final AtomicInteger completionsCalls = new AtomicInteger();
    private final AtomicReference<String> servedModel = new AtomicReference<>("old-temp");
    private final AtomicReference<Runnable> onModelsRequest = new AtomicReference<>(() -> {});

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
        completionsCalls.set(0);
        servedModel.set("old-temp");
        onModelsRequest.set(() -> {});
        aiServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        aiServer.createContext("/v1/models", exchange -> {
            calls.incrementAndGet();
            onModelsRequest.get().run();
            try (exchange) {
                byte[] out = ("{\"data\":[{\"id\":\"" + servedModel.get() + "\"}]}").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, out.length);
                exchange.getResponseBody().write(out);
            }
        });
        aiServer.createContext("/v1/chat/completions", exchange -> {
            calls.incrementAndGet();
            completionsCalls.incrementAndGet();
            try (exchange) {
                String answer = "{\"observation\":\"ok\",\"hypothesis\":\"\",\"nextStep\":\"next\",\"proposedCode\":null}";
                String payload = "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":"
                        + db.json.writeValueAsString(answer) + "}}]}";
                byte[] out = payload.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, out.length);
                exchange.getResponseBody().write(out);
            }
        });
        aiServer.start();
        var settings = new RetolabApplication.Settings("", "",
                "http://127.0.0.1:" + aiServer.getAddress().getPort() + "/v1", "", "server-base", false);
        provider = new ChatProvider(settings, db);
        backup = new Backup(db, learning, provider);
        jdbc.update("DELETE FROM tutoring");
        jdbc.update("DELETE FROM practice_session");
        jdbc.update("DELETE FROM revision");
        jdbc.update("DELETE FROM draft");
        jdbc.update("DELETE FROM study");
        jdbc.update("DELETE FROM problem_source");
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

    private void seedProblem(int id) {
        jdbc.update("INSERT INTO problem(id,title,personal_only) VALUES (?, 'Reto sintético tutor', false)", id);
        jdbc.update("INSERT INTO problem_source(problem_id,fingerprint,current,metadata) VALUES (?,?,true,'{}'::jsonb)",
                id, "a".repeat(64));
    }

    private void enableAi(UUID generation) {
        var ws = learning.workspace();
        var prefs = ws.preferences();
        learning.preferences(generation, ws.preferencesVersion(), new Learning.Preferences(
                prefs.goal(), prefs.minutes(), prefs.concepts(), prefs.intervals(), true, prefs.dismissed(), prefs.recommender()));
    }

    private Tutor newTutor() {
        var catalog = new Catalog(db, practice);
        return new Tutor(db, practice, catalog, null, learning, provider);
    }

    // P2-1 (Astra 9fa2c26): si el commit de configure falla en un constraint trigger
    // diferido sobre tutoring, active NO debe publicar la versión nueva y el trabajo
    // encolado debe seguir completándose con la versión confirmada anterior.
    @Test
    void deferredCommitFailureOnConfigureKeepsConfirmedProviderAndCompletesQueuedJob() {
        UUID gen = currentGeneration();
        seedProblem(701001);
        enableAi(gen);
        var tempV0 = provider.configure(gen,
                new ChatProvider.Change(provider.info().version(), ChatProvider.Source.SERVER, "old-temp", "clave-v0"));
        var tutor = newTutor();
        var job = tutor.ask(701001, gen, new Tutor.Ask(Tutor.Action.HINT, 3, "ayuda", "// code",
                null, null, true, false, Language.JAVA, tempV0.version()));
        assertThat(job.state()).isEqualTo("QUEUED");

        jdbc.update("""
                CREATE OR REPLACE FUNCTION fallo_diferido_tutoring() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN RAISE EXCEPTION 'fallo diferido en commit tutoring'; END; $$;
                """);
        jdbc.update("""
                CREATE CONSTRAINT TRIGGER fallo_diferido_tutoring AFTER UPDATE ON tutoring
                DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION fallo_diferido_tutoring()
                """);
        try {
            assertThatThrownBy(() -> provider.configure(gen,
                    new ChatProvider.Change(tempV0.version(), ChatProvider.Source.SERVER, "new-uncommitted", "clave-v1")))
                    .isInstanceOf(TransactionSystemException.class);
        } finally {
            jdbc.update("DROP TRIGGER IF EXISTS fallo_diferido_tutoring ON tutoring");
            jdbc.update("DROP FUNCTION IF EXISTS fallo_diferido_tutoring()");
        }

        assertThat(provider.info().version()).isEqualTo(tempV0.version());
        assertThat(provider.info().model()).isEqualTo("old-temp");
        tutor.work();
        assertThat(tutor.get(job.id()).state()).isEqualTo("DONE");
        assertThat(completionsCalls.get()).isEqualTo(1);
    }

    // P2-1 (Astra 9fa2c26): remove dentro de una transacción exterior no debe
    // ser visible en otro hilo antes del commit ni tras un rollback.
    @Test
    void removeInsideOuterRollbackTransactionNeverPublishesChangeToOtherThreads() throws Exception {
        UUID gen = currentGeneration();
        var temp = provider.configure(gen,
                new ChatProvider.Change(provider.info().version(), ChatProvider.Source.SERVER, "old-temp", "clave-temp"));
        var executor = Executors.newSingleThreadExecutor();
        try {
            assertThatThrownBy(() -> db.transaction(() -> {
                provider.remove(gen, temp.version());
                try {
                    var seen = executor.submit(() -> provider.info()).get(10, TimeUnit.SECONDS);
                    assertThat(seen.version()).isEqualTo(temp.version());
                    assertThat(seen.temporary()).isTrue();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
                throw new IllegalStateException("rollback exterior");
            })).hasMessageContaining("rollback exterior");
        } finally {
            executor.shutdownNow();
        }
        assertThat(provider.info().version()).isEqualTo(temp.version());
        assertThat(provider.info().temporary()).isTrue();
    }

    // P3-4 (Astra 9fa2c26): deteniendo el afterCommit de restore y delete, otro hilo
    // sobre la generación nueva NO debe ver ni poder usar la conexión temporal antigua
    // ni siquiera reactivando allowAi; un temporal nuevo creado antes de liberar la
    // limpieza sí debe sobrevivir.
    @Test
    void stalledAfterCommitOnDeleteAndRestoreNeverAllowsOldTempProviderOnNewGeneration() throws Exception {
        assertStalledAfterCommitBlocksOldProvider(false);
        setupCleanupForSecondPass();
        assertStalledAfterCommitBlocksOldProvider(true);
    }

    private void setupCleanupForSecondPass() {
        calls.set(0);
        completionsCalls.set(0);
        jdbc.update("DELETE FROM tutoring");
        jdbc.update("DELETE FROM practice_session");
        jdbc.update("DELETE FROM revision");
        jdbc.update("DELETE FROM draft");
        jdbc.update("DELETE FROM study");
        jdbc.update("DELETE FROM problem_source");
        jdbc.update("DELETE FROM problem");
        jdbc.update("UPDATE workspace SET settings='{}'::jsonb, generation=gen_random_uuid()");
    }

    private void assertStalledAfterCommitBlocksOldProvider(boolean restoreMode) throws Exception {
        UUID oldGen = currentGeneration();
        seedProblem(701002);
        var exported = backup.export();
        var oldTemp = provider.configure(oldGen,
                new ChatProvider.Change(provider.info().version(), ChatProvider.Source.SERVER, "old-temp", "clave-vieja"));
        var enteredAfterCommit = new CountDownLatch(1);
        var releaseAfterCommit = new CountDownLatch(1);
        var stalled = new AtomicBoolean(false);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var replaceFuture = executor.submit(() -> db.transaction(() -> {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public int getOrder() {
                        return Ordered.HIGHEST_PRECEDENCE;
                    }

                    @Override
                    public void afterCommit() {
                        stalled.set(true);
                        enteredAfterCommit.countDown();
                        try {
                            releaseAfterCommit.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                });
                if (restoreMode) {
                    var empty = backup.delete(oldGen, "BORRAR");
                    return backup.restore(empty.generation(), exported);
                }
                return backup.delete(oldGen, "BORRAR");
            }));

            assertThat(enteredAfterCommit.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(stalled.get()).isTrue();
            UUID newGen = currentGeneration();
            assertThat(newGen).isNotEqualTo(oldGen);

            // En la generación nueva, incluso antes de que afterCommit continúe:
            assertThat(provider.info().temporary()).isFalse();
            assertThat(provider.info().version()).isNotEqualTo(oldTemp.version());

            enableAi(newGen);
            var tutor = newTutor();
            assertThatThrownBy(() -> tutor.ask(701002, newGen, new Tutor.Ask(Tutor.Action.HINT, 3, "ayuda",
                    "// code", null, null, true, false, Language.JAVA, oldTemp.version())))
                    .isInstanceOfSatisfying(Api.class, api -> assertThat(api.status).isIn(409, 503));
            assertThat(jdbc.queryForObject("SELECT count(*) FROM tutoring", Integer.class)).isZero();
            assertThat(calls.get()).isZero();

            // Configurar un temporal NUEVO en la generación nueva antes de soltar la limpieza vieja.
            var newTemp = provider.configure(newGen,
                    new ChatProvider.Change(provider.info().version(), ChatProvider.Source.SERVER, "new-temp", "clave-nueva"));
            releaseAfterCommit.countDown();
            replaceFuture.get(15, TimeUnit.SECONDS);

            assertThat(provider.info().temporary()).isTrue();
            assertThat(provider.info().version()).isEqualTo(newTemp.version());
            assertThat(provider.info().model()).isEqualTo("new-temp");
        } finally {
            releaseAfterCommit.countDown();
            executor.shutdownNow();
        }
    }

    // In-flight explain() durante backup.delete debe cancelarse antes de /chat/completions.
    @Test
    void inFlightExplainIsCanceledWhenSpaceIsDeleted() throws Exception {
        UUID gen = currentGeneration();
        var temp = provider.configure(gen,
                new ChatProvider.Change(provider.info().version(), ChatProvider.Source.SERVER, "old-temp", "clave-inflight"));
        var inModels = new CountDownLatch(1);
        var releaseModels = new CountDownLatch(1);
        onModelsRequest.set(() -> {
            inModels.countDown();
            try {
                releaseModels.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        var executor = Executors.newSingleThreadExecutor();
        try {
            var explainFuture = executor.submit(() -> provider.explain(
                    temp.version(), "pista", db.json.createObjectNode().put("reto", 116), false, () -> false));
            assertThat(inModels.await(10, TimeUnit.SECONDS)).isTrue();
            backup.delete(gen, "BORRAR");
            releaseModels.countDown();
            assertThatThrownBy(() -> explainFuture.get(15, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(CancellationException.class);
            assertThat(completionsCalls.get()).isZero();
        } finally {
            releaseModels.countDown();
            executor.shutdownNow();
        }
    }
}
