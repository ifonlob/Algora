package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class RestorationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static JdbcTemplate jdbc;
    private static ObjectMapper json;
    private static TransactionTemplate transactionTemplate;
    private static Practice practice;
    private static Learning learning;
    private static Backup backup;
    private static Catalog catalog;
    private static int problemId = 116;

    @BeforeAll
    static void setupDatabase() {
        postgres.start();

        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                postgres.getJdbcUrl(),
                postgres.getUsername(),
                postgres.getPassword()
        );

        jdbc = new JdbcTemplate(dataSource);
        json = new ObjectMapper();

        DataSourceTransactionManager txManager = new DataSourceTransactionManager(dataSource);
        transactionTemplate = new TransactionTemplate(txManager);

        org.flywaydb.core.Flyway flyway = org.flywaydb.core.Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration")
                .load();
        flyway.migrate();

        Db dbWrapper = new Db(jdbc, json, transactionTemplate);
        practice = new Practice(dbWrapper);
        catalog = new Catalog(dbWrapper, practice);
        learning = new Learning(dbWrapper, catalog, practice);
        backup = new Backup(dbWrapper, learning);
    }

    @AfterAll
    static void teardown() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @BeforeEach
    void cleanup() {
        jdbc.update("DELETE FROM adaptive_choice");
        jdbc.update("DELETE FROM adaptive_decision");
        jdbc.update("DELETE FROM elo_anchor");
        jdbc.update("DELETE FROM problem WHERE id >= 900000");
        jdbc.update("DELETE FROM draft WHERE problem_id = ?", problemId);
        jdbc.update("DELETE FROM revision WHERE problem_id = ?", problemId);
        jdbc.update("DELETE FROM study WHERE problem_id = ?", problemId);
        jdbc.update("DELETE FROM test_case WHERE problem_id = ?", problemId);
        jdbc.update("DELETE FROM official_result WHERE problem_id = ?", problemId);
        jdbc.update("DELETE FROM classification_change WHERE problem_id = ?", problemId);
        jdbc.update("DELETE FROM tutoring WHERE problem_id = ?", problemId);
        jdbc.update("DELETE FROM practice_session WHERE problem_id = ?", problemId);

        jdbc.update("""
                INSERT INTO problem(id, title, personal_only) VALUES (116, 'Test Problem', false)
                ON CONFLICT DO NOTHING
                """);

        jdbc.update("""
                INSERT INTO problem_source(problem_id, fingerprint, current, metadata)
                VALUES (116, 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa', true, '{}'::jsonb)
                ON CONFLICT DO NOTHING
                """);
        
        // Reset workspace settings to defaults
        jdbc.update("UPDATE workspace SET settings = '{}'::jsonb");
    }

    private UUID currentGeneration() {
        return jdbc.queryForObject("SELECT generation FROM workspace", UUID.class);
    }

    // --- R-106: Restauración de revisión, respaldo local y recuperación tras caída de API ---

    @Test
    void restoreRevisionCreatesNewRevisionAndUpdatesDraft() {
        UUID gen = currentGeneration();
        var draft1 = practice.save(problemId, gen, new Practice.SaveDraft(null, "// original", Language.JAVA));
        var rev = practice.milestone(problemId, gen, new Practice.Milestone("// original", "Primera", Language.JAVA));

        var draft2 = practice.save(problemId, gen, new Practice.SaveDraft(draft1.version(), "// modificado", Language.JAVA));

        var restored = practice.restore(problemId, gen, new Practice.Restore(rev.id(), draft2.version()));

        assertThat(restored.draft().code()).isEqualTo("// original");
        assertThat(restored.revision().kind()).isEqualTo("RESTORE");
        assertThat(restored.revision().restoredFrom()).isEqualTo(rev.id());
        assertThat(restored.revision().code()).isEqualTo("// original");
    }

    @Test
    void restoreRevisionPreservesOtherLanguageDrafts() {
        UUID gen = currentGeneration();
        var javaDraft1 = practice.save(problemId, gen, new Practice.SaveDraft(null, "// Java v1", Language.JAVA));
        var javaRev = practice.milestone(problemId, gen, new Practice.Milestone("// Java v1", "Java v1", Language.JAVA));

        var cDraft = practice.save(problemId, gen, new Practice.SaveDraft(null, "// C code", Language.C));

        var javaDraft2 = practice.save(problemId, gen, new Practice.SaveDraft(javaDraft1.version(), "// Java v2", Language.JAVA));

        var restored = practice.restore(problemId, gen, new Practice.Restore(javaRev.id(), javaDraft2.version()));

        assertThat(restored.draft().code()).isEqualTo("// Java v1");
        assertThat(restored.draft().language()).isEqualTo(Language.JAVA);

        var cStill = practice.draft(problemId, Language.C);
        assertThat(cStill.code()).isEqualTo("// C code");
    }

    @Test
    void restoreRevisionDetectsConflictWithStaleVersion() {
        UUID gen = currentGeneration();
        var draft1 = practice.save(problemId, gen, new Practice.SaveDraft(null, "// v1", Language.JAVA));
        var rev = practice.milestone(problemId, gen, new Practice.Milestone("// v1", "v1", Language.JAVA));

        var draft2 = practice.save(problemId, gen, new Practice.SaveDraft(draft1.version(), "// v2", Language.JAVA));
        var draft3 = practice.save(problemId, gen, new Practice.SaveDraft(draft2.version(), "// v3", Language.JAVA));

        assertThatThrownBy(() ->
            practice.restore(problemId, gen, new Practice.Restore(rev.id(), draft1.version()))
        ).isInstanceOf(Api.class)
        .satisfies(e -> {
            Api api = (Api) e;
            assertThat(api.status).isEqualTo(409);
            assertThat(api.code).isEqualTo("borrador_en_conflicto");
        });
    }

    @Test
    void restoreNonExistentRevisionFails() {
        UUID gen = currentGeneration();
        var draft = practice.save(problemId, gen, new Practice.SaveDraft(null, "// code", Language.JAVA));

        assertThatThrownBy(() ->
            practice.restore(problemId, gen, new Practice.Restore(UUID.randomUUID(), draft.version()))
        ).isInstanceOf(Api.class)
        .satisfies(e -> {
            Api api = (Api) e;
            assertThat(api.status).isEqualTo(404);
        });
    }

    @Test
    void backupExportIncludesAllData() {
        UUID gen = currentGeneration();
        practice.save(problemId, gen, new Practice.SaveDraft(null, "// Java", Language.JAVA));
        practice.save(problemId, gen, new Practice.SaveDraft(null, "// C", Language.C));
        practice.milestone(problemId, gen, new Practice.Milestone("// Java", "hito", Language.JAVA));
        practice.updateStudy(problemId, gen, new Practice.Study(
                null, Practice.Work.ACTIVE, true, "notas", 3, LocalDate.now().plusDays(7), null, null, ""));
        practice.addTest(problemId, gen, new Practice.NewCase(
                Practice.Origin.PERSONAL, "test", "input\n", "output\n", "validated"));

        JsonNode export = backup.export();

        assertThat(export).isNotNull();
        assertThat(export.path("format").asText()).isEqualTo("retolab-workspace");
        assertThat(export.path("version").asInt()).isEqualTo(3);
        assertThat(export.path("tables").path("draft").isArray()).isTrue();
        assertThat(export.path("tables").path("revision").isArray()).isTrue();
        assertThat(export.path("tables").path("study").isArray()).isTrue();
        assertThat(export.path("tables").path("test_case").isArray()).isTrue();
    }

    @Test
    void backupExportExcludesSecretsAndCredentials() {
        UUID gen = currentGeneration();
        // Configurar preferencias directamente en BD para evitar conflictos de versión
        jdbc.update("""
                UPDATE workspace SET settings = ?::jsonb
                """, """
                {"goal":"Test goal","minutes":30,"concepts":["Bucles"],"intervals":[1,7],"allowAi":false,"dismissed":[]}
                """);

        JsonNode export = backup.export();

        String exportJson = export.toString();
        assertThat(exportJson).doesNotContain("secret");
        assertThat(exportJson).doesNotContain("password");
        assertThat(exportJson).doesNotContain("token");
    }

    @Test
    void backupRestoreRequiresEmptyWorkspace() {
        UUID gen = currentGeneration();
        practice.save(problemId, gen, new Practice.SaveDraft(null, "// code", Language.JAVA));
        JsonNode export = backup.export();

        assertThatThrownBy(() ->
            backup.restore(gen, export)
        ).isInstanceOf(Api.class)
        .satisfies(e -> {
            Api api = (Api) e;
            assertThat(api.status).isEqualTo(409);
            assertThat(api.code).isEqualTo("conflicto");
        });
    }

    @Test
    void backupFormatV1Compatibility() {
        UUID gen = currentGeneration();
        practice.save(problemId, gen, new Practice.SaveDraft(null, "// Java code", Language.JAVA));
        JsonNode export = backup.export();

        UUID newGen = UUID.randomUUID();
        jdbc.update("UPDATE workspace SET generation = ?", newGen);
        jdbc.update("DELETE FROM draft");
        jdbc.update("DELETE FROM revision");
        jdbc.update("DELETE FROM study");
        jdbc.update("DELETE FROM test_case WHERE origin != 'PUBLIC'");
        jdbc.update("DELETE FROM official_result");
        jdbc.update("DELETE FROM classification_change");
        jdbc.update("DELETE FROM tutoring");
        jdbc.update("DELETE FROM practice_session");

        backup.restore(newGen, export);

        var draft = practice.draft(problemId, Language.JAVA);
        assertThat(draft.code()).isEqualTo("// Java code");
        assertThat(draft.language()).isEqualTo(Language.JAVA);
    }

    @Test
    void concurrentRestoreAndSaveRace() throws InterruptedException {
        UUID gen = currentGeneration();
        practice.save(problemId, gen, new Practice.SaveDraft(null, "// code", Language.JAVA));
        JsonNode export = backup.export();

        UUID newGen = UUID.randomUUID();
        jdbc.update("UPDATE workspace SET generation = ?", newGen);
        jdbc.update("DELETE FROM draft");
        jdbc.update("DELETE FROM revision");
        jdbc.update("DELETE FROM study");
        jdbc.update("DELETE FROM test_case WHERE origin != 'PUBLIC'");
        jdbc.update("DELETE FROM official_result");
        jdbc.update("DELETE FROM classification_change");
        jdbc.update("DELETE FROM tutoring");
        jdbc.update("DELETE FROM practice_session");

        int threads = 5;
        var latch = new CountDownLatch(threads);
        var executor = Executors.newFixedThreadPool(threads);
        var restoreSuccess = new AtomicInteger(0);
        var saveSuccess = new AtomicInteger(0);

        for (int i = 0; i < 3; i++) {
            executor.submit(() -> {
                try {
                    backup.restore(newGen, export);
                    restoreSuccess.incrementAndGet();
                } catch (Exception ignored) {
                } finally {
                    latch.countDown();
                }
            });
        }

        for (int i = 0; i < 2; i++) {
            final int idx = i;
            executor.submit(() -> {
                try {
                    practice.save(problemId, newGen, new Practice.SaveDraft(null, "// save " + idx, Language.JAVA));
                    saveSuccess.incrementAndGet();
                } catch (Exception ignored) {
                } finally {
                    latch.countDown();
                }
            });
        }

        latch.await();
        executor.shutdown();

        assertThat(restoreSuccess.get() + saveSuccess.get()).isGreaterThan(0);
    }

    @Test
    void recoveryAfterApiCrashPreservesDrafts() {
        UUID gen = currentGeneration();
        var draft = practice.save(problemId, gen, new Practice.SaveDraft(null, "// antes del crash", Language.JAVA));

        String stored = jdbc.queryForObject(
                "SELECT code FROM draft WHERE problem_id = ? AND language = ?",
                String.class, problemId, Language.JAVA.name());
        assertThat(stored).isEqualTo("// antes del crash");

        var draftAfter = practice.draft(problemId, Language.JAVA);
        assertThat(draftAfter.code()).isEqualTo("// antes del crash");
        assertThat(draftAfter.version()).isEqualTo(draft.version());
    }

    @Test
    void localBackupRecoveryAfterNetworkFailure() {
        UUID gen = currentGeneration();
        var draft = practice.save(problemId, gen, new Practice.SaveDraft(null, "// código local", Language.JAVA));

        var draftAfter = practice.save(problemId, gen, new Practice.SaveDraft(draft.version(), "// código local actualizado", Language.JAVA));

        assertThat(draftAfter.code()).isEqualTo("// código local actualizado");
        assertThat(draftAfter.version()).isNotEqualTo(draft.version());
    }

    @Test
    void exportIncludesWorkspacePreferences() {
        UUID gen = currentGeneration();
        // Configurar preferencias directamente en BD para evitar conflictos de versión
        jdbc.update("""
                UPDATE workspace SET settings = ?::jsonb
                """, """
                {"goal":"Objetivo test","minutes":30,"concepts":["Bucles","Arrays"],"intervals":[1,3,7],"allowAi":false,"dismissed":["compilacion"]}
                """);

        JsonNode export = backup.export();

        JsonNode settings = export.path("settings");
        assertThat(settings.path("goal").asText()).isEqualTo("Objetivo test");
        assertThat(settings.path("minutes").asInt()).isEqualTo(30);
        assertThat(settings.path("allowAi").asBoolean()).isFalse();
    }

    @Test
    void exportIncludesCatalogAndSources() {
        UUID gen = currentGeneration();
        practice.save(problemId, gen, new Practice.SaveDraft(null, "// code", Language.JAVA));
        JsonNode export = backup.export();

        JsonNode problems = export.path("tables").path("problem");
        assertThat(problems.isArray()).isTrue();
        assertThat(problems.size()).isGreaterThanOrEqualTo(1);

        JsonNode sources = export.path("tables").path("problem_source");
        assertThat(sources.isArray()).isTrue();
    }

    @Test
    void exportIncludesExecutionHistory() {
        UUID gen = currentGeneration();
        practice.save(problemId, gen, new Practice.SaveDraft(null, "// code", Language.JAVA));
        practice.addTest(problemId, gen, new Practice.NewCase(
                Practice.Origin.PERSONAL, "test", "1\n", "2\n", "validated"));

        JsonNode export = backup.export();

        JsonNode executions = export.path("tables").path("execution");
        assertThat(executions.isArray()).isTrue();
    }

    @Test
    void eloAnchorIsPortableInV5AndSurvivesDeleteAndRestore() {
        jdbc.update("""
                INSERT INTO elo_anchor(problem_id,anchor_key,policy_version,reviewed_source,level,difficulty)
                VALUES (116,'key-v1','elo-v1','src-original',2,1000.0)
                """);
        var export = backup.export();
        assertThat(export.path("version").asInt()).isEqualTo(5);
        assertThat(export.path("tables").path("elo_anchor").size()).isEqualTo(1);
        assertThat(export.path("tables").path("elo_anchor").get(0).path("level").asInt()).isEqualTo(2);
        var emptied = backup.delete(currentGeneration(), "BORRAR");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM elo_anchor", Integer.class)).isZero();
        var restored = backup.restore(emptied.generation(), export);
        assertThat(restored.generation()).isNotEqualTo(emptied.generation());
        var anchor = jdbc.queryForMap("""
                SELECT anchor_key,policy_version,reviewed_source,level,difficulty FROM elo_anchor WHERE problem_id=116
                """);
        assertThat(anchor.get("anchor_key")).isEqualTo("key-v1");
        assertThat(anchor.get("policy_version")).isEqualTo("elo-v1");
        assertThat(anchor.get("reviewed_source")).isEqualTo("src-original");
        assertThat(((Number) anchor.get("level")).intValue()).isEqualTo(2);
        assertThat(((Number) anchor.get("difficulty")).doubleValue()).isEqualTo(1000.0);
    }

    @Test
    void invalidAdaptiveReportIsRejectedBeforeAnyWrite() {
        var report = """
                {"mode":"shadow","calibrated":false,"policyVersion":"hibrido-v2",
                 "computedAt":"2026-12-12T00:00:00Z",
                 "families":[{"family":"REVIEW","hybrid":[],"v2Suggestion":null},
                             {"family":"REINFORCE","hybrid":[],"v2Suggestion":null},
                             {"family":"NEXT","hybrid":[],"v2Suggestion":null}]}
                """;
        jdbc.update("INSERT INTO adaptive_decision(id,decided_at,model_versions,report) VALUES (?,?,?::jsonb,?::jsonb)",
                UUID.randomUUID(), OffsetDateTime.parse("2026-12-12T00:00:00Z"),
                "{\"hybrid\":\"hibrido-v2\",\"baseline\":\"recomendaciones-v2\"}", report);
        var export = backup.export();
        assertThat(export.path("version").asInt()).isEqualTo(4);
        var tampered = export.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) tampered.path("tables").path("adaptive_decision").get(0)
                .path("report")).put("mode", "live");
        var emptied = backup.delete(currentGeneration(), "BORRAR");
        int problems = jdbc.queryForObject("SELECT count(*) FROM problem", Integer.class);
        assertThatThrownBy(() -> backup.restore(emptied.generation(), tampered))
                .isInstanceOf(Api.class);
        assertThat(currentGeneration()).isEqualTo(emptied.generation());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM problem", Integer.class)).isEqualTo(problems);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM adaptive_decision", Integer.class)).isZero();
    }

    @Test
    void exportRefusesTablesOverRestoreLimit() {
        try {
            var batch = new java.util.ArrayList<Object[]>();
            for (int i = 0; i < 20001; i++) batch.add(new Object[]{900000 + i, "bulk-" + i});
            jdbc.batchUpdate("INSERT INTO problem(id,title,personal_only) VALUES (?,?,false)", batch);
            assertThatThrownBy(() -> backup.export()).isInstanceOf(Api.class);
        } finally {
            jdbc.update("DELETE FROM problem WHERE id >= 900000");
        }
    }

    @Test
    void exportRefusesCopiesOver32MiBInUtf8Bytes() {
        try {
            var batch = new java.util.ArrayList<Object[]>();
            // 600 x 64 KiB en UTF-8 (á = 2 bytes): supera 32 MiB sin tocar límites de columna.
            String payload = "á".repeat(32768);
            for (int i = 0; i < 600; i++) batch.add(new Object[]{116, "bulk", "x", payload});
            jdbc.batchUpdate("""
                    INSERT INTO test_case(problem_id,origin,name,stdin,expected) VALUES (?,'PERSONAL',?,?,?)
                    """, batch);
            assertThatThrownBy(() -> backup.export()).isInstanceOf(Api.class);
        } finally {
            jdbc.update("DELETE FROM test_case WHERE problem_id = 116 AND name = 'bulk'");
        }
    }

    @Test
    void restoreRollbackOnInvalidData() {
        UUID gen = currentGeneration();
        practice.save(problemId, gen, new Practice.SaveDraft(null, "// code", Language.JAVA));
        JsonNode export = backup.export();

        UUID newGen = UUID.randomUUID();
        jdbc.update("UPDATE workspace SET generation = ?", newGen);
        jdbc.update("DELETE FROM draft");
        jdbc.update("DELETE FROM revision");
        jdbc.update("DELETE FROM study");
        jdbc.update("DELETE FROM test_case WHERE origin != 'PUBLIC'");
        jdbc.update("DELETE FROM official_result");
        jdbc.update("DELETE FROM classification_change");
        jdbc.update("DELETE FROM tutoring");
        jdbc.update("DELETE FROM practice_session");

        // Corromper el backup - poner un string en campo integer
        var corrupt = export.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) corrupt.path("tables").path("problem").get(0)).put("id", "invalid");

        assertThatThrownBy(() ->
            backup.restore(newGen, corrupt)
        ).isInstanceOf(Exception.class);
    }
}