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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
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
    private final AtomicBoolean sentCredential = new AtomicBoolean();
    private final AtomicReference<String> requestedModel = new AtomicReference<>();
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
            if (exchange.getRequestHeaders().containsKey("Authorization")) sentCredential.set(true);
            calls.incrementAndGet();
            onModelsRequest.get().run();
            try (exchange) {
                byte[] out = ("{\"data\":[{\"id\":\"" + servedModel.get() + "\"}]}").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, out.length);
                exchange.getResponseBody().write(out);
            }
        });
        aiServer.createContext("/v1/chat/completions", exchange -> {
            if (exchange.getRequestHeaders().containsKey("Authorization")) sentCredential.set(true);
            requestedModel.set(db.json.readTree(exchange.getRequestBody()).path("model").asText());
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

    // Pausa después del COMMIT físico y antes de afterCompletion, sin simular JDBC.
    private static class CommitGate implements TransactionSynchronization {
        private final CountDownLatch reached = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        void install() { TransactionSynchronizationManager.registerSynchronization(this); }
        @Override public int getOrder() { return Ordered.HIGHEST_PRECEDENCE; }
        @Override public void afterCommit() {
            reached.countDown();
            try {
                if (!release.await(20, TimeUnit.SECONDS)) throw new AssertionError("commit retenido");
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new AssertionError(error);
            }
        }
        void awaitCommit() throws InterruptedException { assertThat(reached.await(10, TimeUnit.SECONDS)).isTrue(); }
        void open() { release.countDown(); }
    }

    @ParameterizedTest(name = "B1 restore={0}, remove={1}, limpieza primero={2}")
    @CsvSource({"false,false,false", "false,false,true", "true,false,false", "true,false,true",
                "false,true,false", "false,true,true", "true,true,false", "true,true,true"})
    void replacementCommittedBeforePublicationRejectsStaleChange(
            boolean restore, boolean remove, boolean cleanupFirst) throws Exception {
        var g1 = currentGeneration();
        var copy = backup.export();
        var changeGate = new CommitGate();
        var cleanupGate = new CommitGate();
        var ds = jdbc.getDataSource();
        // Instalar en la transacción propia del PUT/DELETE; su retorno es definitivo.
        var gated = new Db(jdbc, db.json, new TransactionTemplate(new DataSourceTransactionManager(ds))) {
            @Override <T> T write(UUID generation, java.util.function.Supplier<T> operation) {
                return super.write(generation, () -> {
                    if (Thread.currentThread().getName().equals("change-t05")) changeGate.install();
                    return operation.get();
                });
            }
        };
        var chat = new ChatProvider(localSettings(), gated);
        var replacing = new Backup(db, learning, chat);
        MockMvc api = MockMvcBuilders.standaloneSetup(new WorkspaceApi(null, null, null, null, null,
                null, null, null, chat, null, null, null, null, null, null, null))
                .setControllerAdvice(new ApiErrors()).build();
        var before = chat.configure(g1, new ChatProvider.Change(chat.info().version(),
                ChatProvider.Source.SERVER, "old-temp", "clave-1"));
        try (var changes = Executors.newSingleThreadExecutor(r -> new Thread(r, "change-t05"));
             var replacements = Executors.newSingleThreadExecutor()) {
            try {
                var request = remove ? delete("/api/v1/tutor/provider").param("version", before.version().toString())
                        : put("/api/v1/tutor/provider").contentType("application/json").content("""
                            {"version":"%s","source":"SERVER","model":"pending-temp","apiKey":"clave-2"}
                            """.formatted(before.version()));
                var change = changes.submit(() -> api.perform(request.header(Api.WORKSPACE, g1)));
                changeGate.awaitCommit();
                var replacement = replacements.submit(() -> db.transaction(() -> {
                    cleanupGate.install();
                    return restore ? replacing.restore(g1, copy) : replacing.delete(g1, "BORRAR");
                }));
                cleanupGate.awaitCommit();
                assertThat(currentGeneration()).isNotEqualTo(g1);
                var fixed = chat.info();
                assertThat(fixed.temporary()).isFalse();
                if (cleanupFirst) {
                    cleanupGate.open();
                    replacement.get(10, TimeUnit.SECONDS);
                }
                changeGate.open();
                change.get(10, TimeUnit.SECONDS).andExpect(status().isConflict())
                        .andExpect(jsonPath("$.code").value("espacio_cambiado"));
                cleanupGate.open();
                replacement.get(10, TimeUnit.SECONDS);
                assertThat(chat.info()).isEqualTo(fixed);
            } finally {
                changeGate.open();
                cleanupGate.open();
            }
        }
    }

    @ParameterizedTest(name = "B2 restore={0}, limpieza local={1}")
    @CsvSource({"false,false", "false,true", "true,false", "true,true"})
    void advertisedServerCompletesWorkBeforeOrWithoutCleanup(boolean restore, boolean localCleanup) throws Exception {
        var g1 = currentGeneration();
        seedProblem(701004);
        var copy = backup.export();
        var replacing = localCleanup ? backup : new Backup(db, learning);
        var old = provider.configure(g1, new ChatProvider.Change(provider.info().version(),
                ChatProvider.Source.SERVER, "old-temp", "clave-1"));
        var cleanup = new CommitGate();
        try (var executor = Executors.newSingleThreadExecutor()) {
            try {
                var replaced = executor.submit(() -> db.transaction(() -> {
                    cleanup.install();
                    return restore ? replacing.restore(g1, copy) : replacing.delete(g1, "BORRAR");
                }));
                cleanup.awaitCommit();
                var g2 = currentGeneration();
                var fixed = provider.info();
                assertThat(fixed.temporary()).isFalse();
                assertThat(fixed.version()).isNotEqualTo(old.version());
                assertThat(fixed.model()).isEqualTo("server-base");
                enableAi(g2);
                servedModel.set("server-base");
                var tutor = newTutor();
                var job = tutor.ask(701004, g2, new Tutor.Ask(Tutor.Action.HINT, 3, "ayuda", "// code",
                        null, null, true, false, Language.JAVA, fixed.version()));
                assertThat(job.state()).isEqualTo("QUEUED");
                tutor.work();
                assertThat(tutor.get(job.id()).state()).isEqualTo("DONE");
                assertThat(calls.get()).isEqualTo(2);
                assertThat(completionsCalls.get()).isOne();
                assertThat(requestedModel.get()).isEqualTo(fixed.model());
                assertThat(sentCredential.get()).isFalse();
                cleanup.open();
                replaced.get(10, TimeUnit.SECONDS);
                assertThat(provider.info()).isEqualTo(fixed);
            } finally {
                cleanup.open();
            }
        }
    }

    @Test
    void rollbackOnlyCannotReturnAnUnpublishedVersion() {
        var tx = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource())) {
            @Override public <T> T execute(TransactionCallback<T> action) {
                return super.execute(status -> {
                    T result = action.doInTransaction(status);
                    status.setRollbackOnly(); // Spring puede devolver result sin lanzar una excepción.
                    return result;
                });
            }
        };
        var chat = new ChatProvider(localSettings(), new Db(jdbc, db.json, tx));
        var fixed = chat.info();
        assertThatThrownBy(() -> chat.configure(currentGeneration(), new ChatProvider.Change(
                fixed.version(), ChatProvider.Source.SERVER, "discarded", "clave-1")))
                .isInstanceOfSatisfying(Api.class, e -> assertThat(e.status).isEqualTo(409));
        assertThat(chat.info()).isEqualTo(fixed);
    }

    @Test
    void confirmationHoldsWorkspaceLockUntilVersionIsEffective() throws Exception {
        var ds = jdbc.getDataSource();
        var published = new CountDownLatch(1);
        var checked = new CountDownLatch(1);
        var guarded = new Db(jdbc, db.json, new TransactionTemplate(new DataSourceTransactionManager(ds))) {
            @Override void withCommittedWorkspace(UUID generation, Runnable publish) {
                super.withCommittedWorkspace(generation, () -> {
                    publish.run();
                    published.countDown();
                    try {
                        assertThat(checked.await(10, TimeUnit.SECONDS)).isTrue();
                    } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(error);
                    }
                });
            }
        };
        var chat = new ChatProvider(localSettings(), guarded);
        var g1 = currentGeneration();
        var initial = chat.info();
        try (var executor = Executors.newSingleThreadExecutor()) {
            var change = executor.submit(() -> chat.configure(g1, new ChatProvider.Change(initial.version(),
                    ChatProvider.Source.SERVER, "confirmado", "clave-1")));
            AIProvider.Info effective;
            try {
                assertThat(published.await(10, TimeUnit.SECONDS)).isTrue();
                effective = chat.info();
                assertThat(effective.model()).isEqualTo("confirmado");
                assertThatThrownBy(() -> jdbc.queryForObject("SELECT generation FROM workspace FOR UPDATE NOWAIT", UUID.class))
                        .rootCause().isInstanceOfSatisfying(java.sql.SQLException.class,
                                e -> assertThat(e.getSQLState()).isEqualTo("55P03"));
            } finally {
                checked.countDown();
            }
            assertThat(change.get(10, TimeUnit.SECONDS)).isEqualTo(effective);
            new Backup(db, learning, chat).delete(g1, "BORRAR");
            assertThat(chat.info().temporary()).isFalse();
        }
    }

    @ParameterizedTest(name = "Reserva G1, sustitución confirmada={0}, remove={1}")
    @CsvSource({"false,false", "false,true", "true,false", "true,true"})
    void pendingChangeOnlyExcludesOtherAdmissionsAndWritersOfItsGeneration(
            boolean commitReplacement, boolean remove) throws Exception {
        var g1 = currentGeneration();
        seedProblem(701005);
        enableAi(g1);
        var old = provider.configure(g1, new ChatProvider.Change(provider.info().version(),
                ChatProvider.Source.SERVER, "old-temp", "clave-1"));
        var gate = new CommitGate();
        try (var executor = Executors.newSingleThreadExecutor()) {
            try {
                var change = executor.submit(() -> db.transaction(() -> {
                    gate.install();
                    return remove ? provider.remove(g1, old.version()) : provider.configure(g1,
                            new ChatProvider.Change(old.version(), ChatProvider.Source.SERVER, "nuevo", "clave-2"));
                }));
                gate.awaitCommit();
                assertThat(provider.info()).isEqualTo(old);
                var tutor = newTutor();
                assertThatThrownBy(() -> provider.remove(g1, old.version()))
                        .isInstanceOfSatisfying(Api.class, e -> assertThat(e.code).isEqualTo("proveedor_cambiado"));
                assertThatThrownBy(() -> tutor.ask(701005, g1, new Tutor.Ask(Tutor.Action.HINT, 3, "pista",
                        "// code", null, null, true, false, Language.JAVA, old.version())))
                        .isInstanceOfSatisfying(Api.class, e -> assertThat(e.code).isEqualTo("proveedor_cambiado"));
                var tx = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
                tx.executeWithoutResult(status -> {
                    new Backup(db, learning).delete(g1, "BORRAR"); // otra instancia, sin limpieza
                    if (!commitReplacement) status.setRollbackOnly();
                });
                if (commitReplacement) {
                    var g2 = currentGeneration();
                    enableAi(g2);
                    var fixed = provider.info();
                    servedModel.set("server-base");
                    var job = tutor.ask(701005, g2, new Tutor.Ask(Tutor.Action.HINT, 3, "pista",
                            "// code", null, null, true, false, Language.JAVA, fixed.version()));
                    tutor.work();
                    assertThat(tutor.get(job.id()).state()).isEqualTo("DONE");
                    var newer = provider.configure(g2, new ChatProvider.Change(fixed.version(),
                            ChatProvider.Source.SERVER, "g2", "clave-3"));
                    gate.open();
                    assertThatThrownBy(() -> change.get(10, TimeUnit.SECONDS))
                            .cause().isInstanceOfSatisfying(Api.class, e -> assertThat(e.code).isEqualTo("espacio_cambiado"));
                    assertThat(provider.info()).isEqualTo(newer);
                } else {
                    gate.open();
                    var applied = change.get(10, TimeUnit.SECONDS);
                    assertThat(provider.info()).isEqualTo(applied);
                    assertThat(applied.temporary()).isEqualTo(!remove);
                    assertThat(applied.version()).isNotEqualTo(old.version());
                }
            } finally {
                gate.open();
            }
        }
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
        var cleanup = new CommitGate();
        var executor = Executors.newFixedThreadPool(2);
        try {
            var replaceFuture = executor.submit(() -> db.transaction(() -> {
                cleanup.install();
                if (restoreMode) {
                    var empty = backup.delete(oldGen, "BORRAR");
                    return backup.restore(empty.generation(), exported);
                }
                return backup.delete(oldGen, "BORRAR");
            }));

            cleanup.awaitCommit();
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
            cleanup.open();
            replaceFuture.get(15, TimeUnit.SECONDS);

            assertThat(provider.info().temporary()).isTrue();
            assertThat(provider.info().version()).isEqualTo(newTemp.version());
            assertThat(provider.info().model()).isEqualTo("new-temp");
        } finally {
            cleanup.open();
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

    private RetolabApplication.Settings localSettings() {
        return new RetolabApplication.Settings("", "",
                "http://127.0.0.1:" + aiServer.getAddress().getPort() + "/v1", "", "server-base", false);
    }

    private static final class BarrierHolder {
        final String threadName;
        volatile CountDownLatch arrived;
        volatile CountDownLatch release;
        BarrierHolder(String threadName) { this.threadName = threadName; }
    }

    private Db barrierDb(BarrierHolder barrier) {
        var ds = jdbc.getDataSource();
        var intercepting = new JdbcTemplate(ds) {
            @Override
            public <T> T queryForObject(String query, Class<T> type) {
                T result = super.queryForObject(query, type);
                CountDownLatch a = barrier.arrived;
                CountDownLatch r = barrier.release;
                if (a != null && r != null && barrier.threadName.equals(Thread.currentThread().getName())
                        && "SELECT generation FROM workspace".equals(query)) {
                    a.countDown();
                    try {
                        if (!r.await(15, TimeUnit.SECONDS)) throw new AssertionError("reader barrier timeout");
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException(ex);
                    }
                }
                return result;
            }
        };
        return new Db(intercepting, db.json, new TransactionTemplate(new DataSourceTransactionManager(ds)));
    }

    // Segunda auditoría Astra (T05 / #125): una lectura obsoleta de info() (o GET /api/v1/services)
    // retenida tras SELECT generation FROM workspace NO debe revocar el temporal nuevo tras
    // restore o delete ni envenenar los guardados siguientes.
    @Test
    void staleReadAfterRestoreOrDeleteAndReconfigureNeverInvalidatesNewProvider() throws Exception {
        assertStaleReadDoesNotInvalidate(true);
        setupCleanupForSecondPass();
        assertStaleReadDoesNotInvalidate(false);
    }

    private void assertStaleReadDoesNotInvalidate(boolean restoreMode) throws Exception {
        var barrier = new BarrierHolder("reader-t05");
        var bDb = barrierDb(barrier);
        var bPractice = new Practice(bDb);
        var bCatalog = new Catalog(bDb, bPractice);
        var bLearning = new Learning(bDb, bCatalog, bPractice);
        var bProvider = new ChatProvider(localSettings(), bDb);
        var bBackup = new Backup(bDb, bLearning, bProvider);
        var bTutor = new Tutor(bDb, bPractice, bCatalog, null, bLearning, bProvider);
        CodeRunner emptyRunner = new CodeRunner() {
            @Override public java.util.Map<Language, CodeRunner.Profile> profiles() { return java.util.Map.of(); }
            @Override public CodeRunner.Result execute(UUID attempt, Language language, String code, String stdin,
                                                       java.util.function.Consumer<String> phase,
                                                       java.util.function.BooleanSupplier canceled) {
                throw new UnsupportedOperationException();
            }
        };
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new WorkspaceApi(bCatalog, bPractice, null, null,
                bLearning, bTutor, bBackup, emptyRunner, bProvider, null, null, null, null, null, null, null))
                .setControllerAdvice(new ApiErrors()).build();

        UUID g1 = bLearning.workspace().generation();
        var saved = bBackup.export();
        var initial = bProvider.configure(g1,
                new ChatProvider.Change(bProvider.info().version(), ChatProvider.Source.SERVER, "first", "clave-1"));
        assertThat(initial.temporary()).isTrue();

        var arrived = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        barrier.arrived = arrived;
        barrier.release = release;
        var pool = Executors.newSingleThreadExecutor(r -> new Thread(r, "reader-t05"));
        try {
            var delayedGet = pool.submit(() -> mvc.perform(get("/api/v1/services")).andReturn().getResponse());
            assertThat(arrived.await(10, TimeUnit.SECONDS)).isTrue();

            UUID g2 = (restoreMode ? bBackup.restore(g1, saved) : bBackup.delete(g1, "BORRAR")).generation();
            assertThat(g2).isNotEqualTo(g1);
            assertThat(bProvider.info().temporary()).isFalse();

            var putRes = mvc.perform(put("/api/v1/tutor/provider")
                            .header(Api.WORKSPACE, g2).contentType("application/json")
                            .content("""
                                    {"version":"%s","source":"SERVER","model":"second","apiKey":"clave-2"}
                                    """.formatted(bProvider.info().version())))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.model").value("second"))
                    .andReturn().getResponse().getContentAsString();
            UUID secondVersion = UUID.fromString(db.json.readTree(putRes).path("version").asText());
            mvc.perform(get("/api/v1/services"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.ai.version").value(secondVersion.toString()))
                    .andExpect(jsonPath("$.ai.model").value("second"));

            // Soltar la lectura obsoleta retenida antes del cambio de generación.
            release.countDown();
            var staleRes = delayedGet.get(10, TimeUnit.SECONDS);
            assertThat(staleRes.getStatus()).isEqualTo(200);

            // La lectura posterior debe seguir viendo "second" (la generación nueva NO se envenena).
            mvc.perform(get("/api/v1/services"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.ai.temporary").value(true))
                    .andExpect(jsonPath("$.ai.model").value("second"))
                    .andExpect(jsonPath("$.ai.version").value(secondVersion.toString()));

            // DELETE con la versión confirmada debe funcionar (no 409).
            mvc.perform(delete("/api/v1/tutor/provider")
                            .header(Api.WORKSPACE, g2).param("version", secondVersion.toString()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.temporary").value(false));

            // Un nuevo PUT posterior debe aplicarse de verdad (sin falso 200).
            var currentVer = bProvider.info().version();
            var control = bProvider.configure(g2,
                    new ChatProvider.Change(currentVer, ChatProvider.Source.SERVER, "control", "clave-3"));
            assertThat(bProvider.info()).isEqualTo(control);
            assertThat(bProvider.info().model()).isEqualTo("control");
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    // Segunda auditoría Astra (T05 / #125): rollback exterior tras delete/restore con una
    // lectura intermedia de provider.info() debe preservar el proveedor y no envenenar G1.
    @Test
    void outerRollbackWithIntermediateInfoReadPreservesProviderAndAllowsSubsequentConfigure() {
        assertOuterRollbackWithRead(false);
        setupCleanupForSecondPass();
        assertOuterRollbackWithRead(true);
    }

    private void assertOuterRollbackWithRead(boolean restoreMode) {
        UUID g1 = currentGeneration();
        var saved = backup.export();
        var initial = provider.configure(g1,
                new ChatProvider.Change(provider.info().version(), ChatProvider.Source.SERVER, "first", "clave-1"));

        var tx = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
        tx.executeWithoutResult(status -> {
            if (restoreMode) {
                backup.restore(g1, saved);
            } else {
                backup.delete(g1, "BORRAR");
            }
            // Lectura dentro de la transacción antes del rollback (ve la generación no confirmada).
            provider.info();
            status.setRollbackOnly();
        });

        assertThat(currentGeneration()).isEqualTo(g1);
        assertThat(provider.info()).isEqualTo(initial);
        var later = provider.configure(g1,
                new ChatProvider.Change(initial.version(), ChatProvider.Source.SERVER, "later", "clave-2"));
        assertThat(provider.info()).isEqualTo(later);
        assertThat(provider.info().model()).isEqualTo("later");
    }

    // Dos instancias independientes de ChatProvider (simulando dos JVM) sobre PostgreSQL 17:
    // tras delete en B, A no puede usar el temporal antiguo y sí puede configurar uno nuevo en G2.
    @Test
    void twoJvmsRespectWorkspaceGenerationWithoutMutatingState() {
        var providerA = new ChatProvider(localSettings(), db);
        var tutorA = new Tutor(db, practice, new Catalog(db, practice), null, learning, providerA);
        var providerB = new ChatProvider(localSettings(), db);
        var backupB = new Backup(db, learning, providerB);
        seedProblem(701003);

        UUID g1 = currentGeneration();
        var tempA = providerA.configure(g1,
                new ChatProvider.Change(providerA.info().version(), ChatProvider.Source.SERVER, "temp-a", "clave-a"));
        UUID g2 = backupB.delete(g1, "BORRAR").generation();
        assertThat(g2).isNotEqualTo(g1);

        // providerA nunca recibió revokeTemporary local, pero respeta G2 sin mutar active.
        assertThat(providerA.info().temporary()).isFalse();
        enableAi(g2);
        assertThatThrownBy(() -> tutorA.ask(701003, g2, new Tutor.Ask(Tutor.Action.HINT, 3, "ayuda",
                "// code", null, null, true, false, Language.JAVA, tempA.version())))
                .isInstanceOfSatisfying(Api.class, api -> assertThat(api.status).isIn(409, 503));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM tutoring", Integer.class)).isZero();
        assertThat(calls.get()).isZero();

        var tempA2 = providerA.configure(g2,
                new ChatProvider.Change(providerA.info().version(), ChatProvider.Source.SERVER, "temp-a2", "clave-a2"));
        assertThat(providerA.info()).isEqualTo(tempA2);
        assertThat(providerA.info().model()).isEqualTo("temp-a2");
    }

    // Si una sustitución de espacio revoca la generación mientras configure(G1) sigue pendiente
    // de completar, configure(G1) debe fallar con 409 espacio_cambiado (nunca devolver un falso 200).
    @Test
    void configureRevokedByCommittedWorkspaceReplacementBeforeCompletionReturns409NotFalse200() {
        var ds = jdbc.getDataSource();
        var revokeNow = new AtomicBoolean(false);
        var holder = new AtomicReference<ChatProvider>();
        var targetGen = new AtomicReference<UUID>();
        var intercepting = new JdbcTemplate(ds) {
            @Override
            public int update(String sql, Object... args) {
                int updated = super.update(sql, args);
                if (revokeNow.compareAndSet(true, false) && sql.contains("UPDATE tutoring SET state='CANCELED'")) {
                    holder.get().revokeTemporary(targetGen.get());
                }
                return updated;
            }
        };
        var hookDb = new Db(intercepting, db.json, new TransactionTemplate(new DataSourceTransactionManager(ds)));
        var hookProvider = new ChatProvider(localSettings(), hookDb);
        holder.set(hookProvider);

        UUID g1 = currentGeneration();
        targetGen.set(g1);
        UUID serverVer = hookProvider.info().version();
        revokeNow.set(true);

        assertThatThrownBy(() -> hookProvider.configure(g1,
                new ChatProvider.Change(serverVer, ChatProvider.Source.SERVER, "lost-on-commit", "clave-lost")))
                .isInstanceOfSatisfying(Api.class, api -> {
                    assertThat(api.status).isEqualTo(409);
                    assertThat(api.code).isEqualTo("espacio_cambiado");
                });
        assertThat(hookProvider.info().temporary()).isFalse();
    }
}
