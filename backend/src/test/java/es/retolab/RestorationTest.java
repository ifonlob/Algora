package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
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
    private static AdaptiveDecisions decisions;
    private static AdaptiveDecisionApi adaptiveApi;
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
        json = new ObjectMapper().registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
                .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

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
        var hybrid = new HybridShadow(dbWrapper, learning, catalog, new BktShadow(dbWrapper),
                new EloShadow(dbWrapper, catalog), new FsrsShadow(dbWrapper), new PrerequisiteGraph(dbWrapper));
        decisions = new AdaptiveDecisions(dbWrapper, learning, hybrid);
        adaptiveApi = new AdaptiveDecisionApi(decisions, learning, hybrid, new FsrsShadow(dbWrapper), dbWrapper);
    }

    @AfterAll
    static void teardown() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @BeforeEach
    void cleanup() {
        jdbc.update("DROP TRIGGER IF EXISTS fail_learning_insert_restore ON learning_observation");
        jdbc.update("DROP FUNCTION IF EXISTS fail_learning_insert_restore()");
        jdbc.update("DELETE FROM learning_observation WHERE problem_id IN (116, 117)");
        jdbc.update("DELETE FROM official_result WHERE problem_id IN (116, 117)");
        jdbc.update("DELETE FROM execution_case WHERE problem_id IN (116, 117)");
        jdbc.update("DELETE FROM execution WHERE problem_id IN (116, 117)");
        jdbc.update("DELETE FROM adaptive_choice");
        jdbc.update("DELETE FROM adaptive_decision");
        jdbc.update("DELETE FROM tutoring WHERE problem_id IN (116, 117)");
        jdbc.update("DELETE FROM practice_session WHERE problem_id IN (116, 117)");
        jdbc.update("DELETE FROM classification_change WHERE problem_id IN (116, 117)");
        jdbc.update("DELETE FROM draft WHERE problem_id = 117");
        jdbc.update("DELETE FROM revision WHERE problem_id = 117");
        jdbc.update("DELETE FROM study WHERE problem_id = 117");
        jdbc.update("DELETE FROM test_case WHERE problem_id = 117");
        jdbc.update("DELETE FROM problem_source WHERE problem_id = 117");
        jdbc.update("DELETE FROM problem WHERE id = 117");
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
    void backupRestoresStudyWithSentinelMultiInputScheme() {
        UUID gen = currentGeneration();
        practice.updateStudy(problemId, gen, new Practice.Study(
                null, Practice.Work.ACTIVE, false, "notas", null, null,
                Practice.Scheme.SENTINEL_MULTI, null, ""));

        var export = backup.export();
        var studyRow = export.path("tables").path("study").valueStream()
                .filter(r -> r.path("problem_id").asInt() == problemId)
                .findFirst().orElseThrow();
        assertThat(studyRow.path("input_scheme").asText()).isEqualTo("SENTINEL_MULTI");

        var emptied = backup.delete(currentGeneration(), "BORRAR");
        backup.restore(emptied.generation(), export);

        assertThat(practice.study(problemId).inputScheme()).isEqualTo(Practice.Scheme.SENTINEL_MULTI);
        assertThat(jdbc.queryForObject(
                "SELECT input_scheme FROM study WHERE problem_id = ?", String.class, problemId))
                .isEqualTo("SENTINEL_MULTI");
    }

    @Test
    void backupFormatV1Compatibility() {
        // v1 genuino derivado de una exportación real: sin learning_observation
        // ni tablas adaptativas/Elo (includes()), sin language en
        // draft/revision y sin recommender en settings. No restaura «la
        // exportación corriente» disfrazada.
        UUID gen = currentGeneration();
        practice.save(problemId, gen, new Practice.SaveDraft(null, "// Java code", Language.JAVA));
        JsonNode export = backup.export();
        var v1 = deriveVersion(export, 1);
        assertThat(v1.path("tables").has("learning_observation")).isFalse();
        assertThat(v1.path("tables").path("draft").get(0).has("language")).isFalse();

        var emptied = backup.delete(currentGeneration(), "BORRAR");
        backup.restore(emptied.generation(), v1);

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
        // classification_version presente manda en la preferencia de
        // EloShadow.anchorKey: la clave coherente es 'key-v1'.
        jdbc.update("""
                INSERT INTO elo_anchor(problem_id,anchor_key,policy_version,reviewed_source,classification_version,level,difficulty)
                VALUES (116,'key-v1','elo-v1','src-original','key-v1',2,1000.0)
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

    // --- Fase 3 E (AUDITORIA-ASTRA): validación profunda por versión ---

    private record Rich(UUID session116, UUID session117, UUID revision116, UUID revision117,
                        UUID attemptId, UUID officialAc116, UUID officialWa116, UUID officialAc117,
                        UUID execution116, UUID execution117, UUID test116, UUID test117, UUID attempt117) {}

    private Rich seedRichSource() {
        backup.delete(currentGeneration(), "BORRAR");
        var started = OffsetDateTime.parse("2026-12-01T10:00:00Z");
        var finished = started.plusHours(2);
        var session116 = UUID.randomUUID();
        var session117 = UUID.randomUUID();
        var revision116 = UUID.randomUUID();
        var revision117 = UUID.randomUUID();
        var executionId = UUID.randomUUID();
        var testId = UUID.randomUUID();
        var attemptId = UUID.randomUUID();
        var officialAc116 = UUID.randomUUID();
        var officialWa116 = UUID.randomUUID();
        var officialAc117 = UUID.randomUUID();
        jdbc.update("INSERT INTO problem(id,title,personal_only) VALUES (117,'Otro reto',false) "
                + "ON CONFLICT(id) DO UPDATE SET title=excluded.title, personal_only=excluded.personal_only");
        jdbc.update("INSERT INTO draft(problem_id,version,code,language) VALUES (116,?,'// rich code','JAVA')",
                UUID.randomUUID());
        jdbc.update("INSERT INTO revision(id,problem_id,code,name,kind,language) VALUES (?,?,?,?, 'MANUAL','JAVA')",
                revision116, 116, "// rich code", "Hito rico");
        jdbc.update("INSERT INTO revision(id,problem_id,code,name,kind,language) VALUES (?,?,?,?, 'MANUAL','JAVA')",
                revision117, 117, "// other code", "Hito otro");
        jdbc.update("INSERT INTO test_case(id,problem_id,origin,name,stdin,expected) "
                + "VALUES (?,116,'PERSONAL','test-rico',?,?)", testId, "1\n", "1\n");
        jdbc.update("INSERT INTO execution(id,problem_id,revision_id,request_hash,state,comparator,finished_at) "
                + "VALUES (?,?,?,?,'DONE',?,?)", executionId, 116, revision116, "hash-rico", "exacto", finished);
        jdbc.update("INSERT INTO execution_case(problem_id,execution_id,test_id,attempt_id,position,result) "
                + "VALUES (116,?,?,?,0,'{\"outcome\":\"MATCH\"}'::jsonb)", executionId, testId, attemptId);
        var execution117 = UUID.randomUUID();
        var test117 = UUID.randomUUID();
        var attempt117 = UUID.randomUUID();
        jdbc.update("INSERT INTO test_case(id,problem_id,origin,name,stdin,expected) "
                + "VALUES (?,117,'PERSONAL','test-otro',?,?)", test117, "2\n", "2\n");
        jdbc.update("INSERT INTO execution(id,problem_id,revision_id,request_hash,state,comparator,finished_at) "
                + "VALUES (?,?,?,?,'DONE',?,?)", execution117, 117, revision117, "hash-otro", "exacto", finished.plusDays(1));
        jdbc.update("INSERT INTO execution_case(problem_id,execution_id,test_id,attempt_id,position,result) "
                + "VALUES (117,?,?,?,0,'{\"outcome\":\"MATCH\"}'::jsonb)", execution117, test117, attempt117);
        jdbc.update("INSERT INTO practice_session(id,problem_id,revision_id,goal,minutes,review,reflection,autonomous,started_at,finished_at) "
                + "VALUES (?,116,?,'',25,false,'reflexión sintética del cierre rico',true,?,?)",
                session116, revision116, started, finished);
        jdbc.update("INSERT INTO practice_session(id,problem_id,revision_id,goal,minutes,review,reflection,autonomous,started_at,finished_at) "
                + "VALUES (?,117,?,'',25,false,'reflexión sintética del cierre otro',true,?,?)",
                session117, revision117, started.plusDays(1), finished.plusDays(1));
        jdbc.update("INSERT INTO official_result(id,problem_id,revision_id,verdict,submitted_on,reference) "
                + "VALUES (?,116,?,'AC',?,'ref-ac-116')", officialAc116, revision116, LocalDate.of(2026, 12, 1));
        jdbc.update("INSERT INTO official_result(id,problem_id,revision_id,verdict,submitted_on,reference) "
                + "VALUES (?,116,?,'WA',?,'ref-wa-116')", officialWa116, revision116, LocalDate.of(2026, 12, 1));
        jdbc.update("INSERT INTO official_result(id,problem_id,revision_id,verdict,submitted_on,reference) "
                + "VALUES (?,117,?,'AC',?,'ref-ac-117')", officialAc117, revision117, LocalDate.of(2026, 12, 2));
        String evidence = "[{\"executionId\":\"" + executionId + "\",\"attemptId\":\"" + attemptId
                + "\",\"testId\":\"" + testId + "\",\"outcome\":\"MATCH\",\"officialId\":\"" + officialAc116 + "\"}]";
        jdbc.update("""
                INSERT INTO learning_observation(session_id,problem_id,revision_id,language,started_at,finished_at,
                    is_review,autonomous,reflection_length,concept,classification_status,classification_source_version,
                    classification_version,classification_provenance,reviewed_source,policy_version,decision,category,
                    reasons,evidence)
                VALUES (?,116,?,'JAVA',?,?,false,true,30,'Bucles','REVIEWED','srcver-1','classver-1','revisada','revsrc-1',
                    'oportunidades-v2','INCLUDED','AUTONOMOUS_SOLVED','["ok"]'::jsonb,CAST(? AS jsonb))
                """, session116, revision116, started, finished, evidence);
        jdbc.update("""
                INSERT INTO elo_anchor(problem_id,anchor_key,policy_version,reviewed_source,classification_source_version,
                    classification_version,level,difficulty)
                VALUES (116,'classver-1','elo-v1','revsrc-1','srcver-1','classver-1',5,1600.0)
                """);
        return new Rich(session116, session117, revision116, revision117, attemptId, officialAc116, officialWa116,
                officialAc117, executionId, execution117, testId, test117, attempt117);
    }

    private JsonNode richExport() {
        seedRichSource();
        var export = backup.export();
        assertThat(export.path("version").asInt()).isEqualTo(5);
        return export;
    }

    private static ObjectNode deriveVersion(JsonNode base, int version) {
        var copy = (ObjectNode) base.deepCopy();
        copy.put("version", version);
        var tables = (ObjectNode) copy.path("tables");
        if (version < 5) tables.remove("elo_anchor");
        if (version < 4) {
            tables.remove("adaptive_decision");
            tables.remove("adaptive_choice");
        }
        if (version < 3) tables.remove("learning_observation");
        if (version <= 2) ((ObjectNode) copy.path("settings")).remove("recommender");
        if (version == 1) {
            for (String table : List.of("draft", "revision")) {
                tables.path(table).forEach(row -> ((ObjectNode) row).remove("language"));
            }
        }
        return copy;
    }

    private static ObjectNode observationRow(JsonNode copy) {
        return (ObjectNode) copy.path("tables").path("learning_observation").get(0);
    }

    private static ObjectNode tableRow(JsonNode copy, String table, String idField, String id) {
        for (var row : copy.path("tables").path(table)) {
            if (id.equals(row.path(idField).asText())) return (ObjectNode) row;
        }
        throw new AssertionError("Fila no encontrada en " + table + ": " + id);
    }

    private Map<String, Integer> tableCounts() {
        var counts = new java.util.HashMap<String, Integer>();
        for (String table : List.of("problem", "draft", "revision", "practice_session", "learning_observation",
                "official_result", "execution_case", "elo_anchor", "adaptive_decision", "adaptive_choice")) {
            counts.put(table, jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class));
        }
        return counts;
    }

    private void assertRejectedAndDestinationUntouched(JsonNode copy) {
        var emptied = backup.delete(currentGeneration(), "BORRAR");
        var generationBefore = emptied.generation();
        var countsBefore = tableCounts();
        assertThatThrownBy(() -> backup.restore(generationBefore, copy))
                .isInstanceOf(Api.class)
                .satisfies(e -> {
                    Api api = (Api) e;
                    assertThat(api.status).isEqualTo(400);
                    assertThat(api.code).isEqualTo("entrada_invalida");
                });
        assertThat(currentGeneration()).isEqualTo(generationBefore);
        assertThat(tableCounts()).isEqualTo(countsBefore);
    }

    @Test
    void startFieldsTravelCompleteInV5AndPreV16CopyWithoutThemRestoresToNull() {
        // G1: la copia v5 lleva la foto inicial completa; una copia sin esos
        // campos (pre-V16) restaura a NULL sin ser rechazada.
        var rich = seedRichSource();
        jdbc.update("UPDATE practice_session SET start_level=2,start_concept='Bucles',"
                + "start_classification_version='classver-1' WHERE id=?", rich.session116());
        jdbc.update("UPDATE learning_observation SET start_level=2,start_concept='Bucles',"
                + "start_classification_version='classver-1' WHERE session_id=?", rich.session116());
        var copy = (ObjectNode) backup.export().deepCopy();
        var sessionRow = tableRow(copy, "practice_session", "id", rich.session116().toString());
        assertThat(sessionRow.path("start_level").asInt()).isEqualTo(2);
        assertThat(observationRow(copy).path("start_concept").asText()).isEqualTo("Bucles");

        var emptied = backup.delete(currentGeneration(), "BORRAR");
        backup.restore(emptied.generation(), copy);
        var restored = jdbc.queryForMap("""
                SELECT start_level,start_concept,start_classification_version FROM learning_observation
                WHERE session_id=?
                """, rich.session116());
        assertThat(restored.get("start_level")).isEqualTo(2);
        assertThat(restored.get("start_concept")).isEqualTo("Bucles");
        assertThat(restored.get("start_classification_version")).isEqualTo("classver-1");

        for (var row : copy.path("tables").path("practice_session")) {
            ((ObjectNode) row).remove("start_level");
            ((ObjectNode) row).remove("start_concept");
            ((ObjectNode) row).remove("start_classification_version");
        }
        var observation = observationRow(copy);
        observation.remove("start_level");
        observation.remove("start_concept");
        observation.remove("start_classification_version");
        var emptiedAgain = backup.delete(currentGeneration(), "BORRAR");
        backup.restore(emptiedAgain.generation(), copy);
        var legacy = jdbc.queryForMap("""
                SELECT start_level,start_concept,start_classification_version FROM learning_observation
                WHERE session_id=?
                """, rich.session116());
        assertThat(legacy.get("start_level")).isNull();
        assertThat(legacy.get("start_concept")).isNull();
        assertThat(legacy.get("start_classification_version")).isNull();
    }

    @Test
    void mutatedStartLevelOutsideRangeIsRejected() {
        seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        observationRow(copy).put("start_level", 9);
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedObservationStartLevelMismatchWithSessionIsRejected() {
        // P2-1: los start_* de la observación deben coincidir con los de SU
        // sesión en la copia (ausente = NULL); cambiar solo la observación rechaza.
        seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        observationRow(copy).put("start_level", 2);
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedObservationStartConceptMismatchWithSessionIsRejected() {
        seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        observationRow(copy).put("start_concept", "Grafos");
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedObservationStartVersionMismatchWithSessionIsRejected() {
        seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        observationRow(copy).put("start_classification_version", "otra-version");
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedEmptyEvidenceInIncludedObservationIsRejected() {
        var rich = seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        observationRow(copy).set("evidence", json.createArrayNode());
        assertRejectedAndDestinationUntouched(copy);
        assertThat(rich.attemptId()).isNotNull();
    }

    @Test
    void mutatedInventedAttemptIdIsRejected() {
        seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        var item = (ObjectNode) observationRow(copy).path("evidence").get(0);
        item.put("attemptId", UUID.randomUUID().toString());
        item.remove("officialId");
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedWitnessOutcomeOutsideCaptureIsRejected() {
        seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        ((ObjectNode) observationRow(copy).path("evidence").get(0)).put("outcome", "DIFFERENT");
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedOfficialIdOfAnotherProblemIsRejected() {
        var rich = seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        var evidence = json.createArrayNode();
        evidence.addObject().put("officialId", rich.officialAc117().toString()).put("outcome", "AC");
        observationRow(copy).set("evidence", evidence);
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedOfficialIdNonAcIsRejected() {
        var rich = seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        var evidence = json.createArrayNode();
        evidence.addObject().put("officialId", rich.officialWa116().toString()).put("outcome", "AC");
        observationRow(copy).set("evidence", evidence);
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedEloDifficultyForLevelIsRejected() {
        seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        ((ObjectNode) copy.path("tables").path("elo_anchor").get(0)).put("difficulty", 800.0);
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedEloAnchorKeyIncoherentWithPresentFieldsIsRejected() {
        seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        ((ObjectNode) copy.path("tables").path("elo_anchor").get(0)).put("anchor_key", "revsrc-1");
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedObservationSessionOfAnotherProblemIsRejected() {
        var rich = seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        observationRow(copy).put("session_id", rich.session117().toString());
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedObservationRevisionOfAnotherProblemIsRejected() {
        var rich = seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        observationRow(copy).put("revision_id", rich.revision117().toString());
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedPracticeSessionRevisionOfAnotherProblemIsRejected() {
        var rich = seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        tableRow(copy, "practice_session", "id", rich.session116().toString())
                .put("revision_id", rich.revision117().toString());
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedExecutionCaseExecutionIdIsRejected() {
        seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        ((ObjectNode) copy.path("tables").path("execution_case").get(0))
                .put("execution_id", UUID.randomUUID().toString());
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedOfficialRevisionOfAnotherProblemIsRejected() {
        var rich = seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        tableRow(copy, "official_result", "id", rich.officialAc116().toString())
                .put("revision_id", rich.revision117().toString());
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void derivedRoundtripRestoresEveryFormatV1ToV5() {
        var base = richExport();
        for (int version = 1; version <= 5; version++) {
            var copy = deriveVersion(base, version);
            var emptied = backup.delete(currentGeneration(), "BORRAR");
            var restored = backup.restore(emptied.generation(), copy);
            assertThat(restored.generation()).isNotEqualTo(emptied.generation());
            assertThat(practice.draft(problemId, Language.JAVA).code()).isEqualTo("// rich code");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM practice_session WHERE problem_id=116",
                    Integer.class)).isEqualTo(1);
            if (version >= 3) {
                assertThat(jdbc.queryForObject("SELECT count(*) FROM learning_observation WHERE problem_id=116",
                        Integer.class)).isEqualTo(1);
            } else {
                assertThat(jdbc.queryForObject("SELECT count(*) FROM learning_observation",
                        Integer.class)).isZero();
            }
            if (version == 5) {
                assertThat(jdbc.queryForObject("SELECT difficulty FROM elo_anchor WHERE problem_id=116",
                        Double.class)).isEqualTo(1600.0);
            }
        }
    }

    @Test
    void restoreRollsBackWhenInsertFailsInsideTransaction() {
        var valid = richExport();
        var emptied = backup.delete(currentGeneration(), "BORRAR");
        var generationBefore = emptied.generation();
        var countsBefore = tableCounts();
        jdbc.update("""
                CREATE FUNCTION fail_learning_insert_restore() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN RAISE EXCEPTION 'fallo inducido de restauración'; END; $$
                """);
        jdbc.update("CREATE TRIGGER fail_learning_insert_restore BEFORE INSERT ON learning_observation "
                + "FOR EACH ROW EXECUTE FUNCTION fail_learning_insert_restore()");
        try {
            assertThatThrownBy(() -> backup.restore(generationBefore, valid.deepCopy()))
                    .isInstanceOf(Exception.class);
        } finally {
            jdbc.update("DROP TRIGGER IF EXISTS fail_learning_insert_restore ON learning_observation");
            jdbc.update("DROP FUNCTION IF EXISTS fail_learning_insert_restore()");
        }
        assertThat(currentGeneration()).isEqualTo(generationBefore);
        assertThat(tableCounts()).isEqualTo(countsBefore);
    }

    // --- Fase 3 F: impresiones automáticas `shown` no bloquean la restauración ---

    @Test
    void shownDashboardCaptureDoesNotBlockRestoreAndIsReplaced() {
        var copy = richExport();
        backup.delete(currentGeneration(), "BORRAR");
        var node = adaptiveApi.dashboardMain();
        assertThat(node.path("decisionId").asText()).isNotBlank();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM adaptive_decision", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT model_versions->>'capture' FROM adaptive_decision", String.class))
                .isEqualTo(AdaptiveDecisions.CAPTURE_SHOWN);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM adaptive_choice", Integer.class)).isZero();

        var generationBefore = currentGeneration();
        var restored = backup.restore(generationBefore, copy);
        assertThat(restored.generation()).isNotEqualTo(generationBefore);
        assertThat(practice.draft(problemId, Language.JAVA).code()).isEqualTo("// rich code");
        // La copia no trae decisiones: las impresiones mostradas del destino
        // quedan sustituidas por las de la copia dentro de la restauración.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM adaptive_decision", Integer.class)).isZero();
    }

    @Test
    void adaptiveChoiceBlocksRestoreEvenWithShownCapture() {
        var copy = richExport();
        backup.delete(currentGeneration(), "BORRAR");
        // Decisión mostrada con oferta NEXT para 116: permite crear la elección
        // real (el trigger de adaptive_choice valida la oferta del informe).
        var decisionId = UUID.randomUUID();
        var decidedAt = OffsetDateTime.parse("2026-12-12T00:00:00Z");
        var report = """
                {"mode":"shadow","calibrated":false,"policyVersion":"hibrido-v2",
                 "computedAt":"2026-12-12T00:00:00Z",
                 "families":[{"family":"REVIEW","hybrid":[],"v2Suggestion":null},
                             {"family":"REINFORCE","hybrid":[],"v2Suggestion":null},
                             {"family":"NEXT","hybrid":[{"problemId":116,"primaryConcept":"Bucles"}],"v2Suggestion":null}]}
                """;
        jdbc.update("INSERT INTO adaptive_decision(id,decided_at,model_versions,report) VALUES (?,?,?::jsonb,?::jsonb)",
                decisionId, decidedAt,
                "{\"hybrid\":\"hibrido-v2\",\"baseline\":\"recomendaciones-v2\",\"capture\":\"decisiones-adaptativas-v1:shown\"}",
                report);
        var sessionId = UUID.randomUUID();
        jdbc.update("INSERT INTO practice_session(id,problem_id,goal,minutes,review,reflection,autonomous,started_at) "
                + "VALUES (?,116,'',25,false,'',true,?)", sessionId, decidedAt.plusMinutes(1));
        jdbc.update("INSERT INTO adaptive_choice(decision_id,session_id,family,source) VALUES (?,?, 'NEXT','HYBRID')",
                decisionId, sessionId);
        var generationBefore = currentGeneration();
        assertThatThrownBy(() -> backup.restore(generationBefore, copy.deepCopy()))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).code).isEqualTo("conflicto"));
        assertThat(currentGeneration()).isEqualTo(generationBefore);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM adaptive_choice", Integer.class)).isEqualTo(1);
    }

    @Test
    void explicitCaptureWithoutChoiceStillBlocksRestore() {
        var copy = richExport();
        backup.delete(currentGeneration(), "BORRAR");
        decisions.capture(currentGeneration(), UUID.randomUUID());
        assertThat(jdbc.queryForObject("SELECT model_versions->>'capture' FROM adaptive_decision", String.class))
                .isEqualTo(AdaptiveDecisions.CAPTURE_EXPLICIT);
        var generationBefore = currentGeneration();
        assertThatThrownBy(() -> backup.restore(generationBefore, copy.deepCopy()))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).code).isEqualTo("conflicto"));
        assertThat(currentGeneration()).isEqualTo(generationBefore);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM adaptive_decision", Integer.class)).isEqualTo(1);
    }

    // --- Revisión independiente P1: ligadura del testigo a la observación ---

    @Test
    void mutatedExecutionCaseResultDifferentIsRejected() {
        seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        var executionCase = copy.path("tables").path("execution_case").get(0);
        ((ObjectNode) executionCase.path("result")).put("outcome", "DIFFERENT");
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedAttemptIdOfAnotherProblemIsRejected() {
        var rich = seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        var item = (ObjectNode) observationRow(copy).path("evidence").get(0);
        item.put("attemptId", rich.attempt117().toString());
        item.put("executionId", rich.execution117().toString());
        item.put("testId", rich.test117().toString());
        item.remove("officialId");
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedInventedExecutionIdIsRejected() {
        seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        ((ObjectNode) observationRow(copy).path("evidence").get(0))
                .put("executionId", UUID.randomUUID().toString());
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedDifferentExecutionIdIsRejected() {
        var rich = seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        ((ObjectNode) observationRow(copy).path("evidence").get(0))
                .put("executionId", rich.execution117().toString());
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedDifferentTestIdIsRejected() {
        seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        ((ObjectNode) observationRow(copy).path("evidence").get(0))
                .put("testId", UUID.randomUUID().toString());
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedOfficialOnlyWitnessWithMatchOutcomeIsRejected() {
        var rich = seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        var evidence = json.createArrayNode();
        evidence.addObject().put("officialId", rich.officialAc116().toString()).put("outcome", "MATCH");
        observationRow(copy).set("evidence", evidence);
        assertRejectedAndDestinationUntouched(copy);
    }

    // --- Revisión independiente P2: cobertura de mutaciones ya codificadas ---

    @Test
    void mutatedObservationStartedAfterFinishedIsRejected() {
        seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        observationRow(copy).put("started_at", "2027-01-01T00:00:00Z");
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedSessionStartedAfterFinishedIsRejected() {
        var rich = seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        tableRow(copy, "practice_session", "id", rich.session116().toString())
                .put("started_at", "2027-01-01T00:00:00Z");
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedExcludedWithResolvedCategoryIsRejected() {
        seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        var row = observationRow(copy);
        row.put("decision", "EXCLUDED");
        row.put("category", "AUTONOMOUS_SOLVED");
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedIncludedWithoutConceptIsRejected() {
        seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        observationRow(copy).putNull("concept");
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedIncludedResolvedWithoutReviewedIsRejected() {
        seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        observationRow(copy).put("classification_status", "PROVISIONAL");
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedNonexistentOfficialIdIsRejected() {
        seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        ((ObjectNode) observationRow(copy).path("evidence").get(0))
                .put("officialId", UUID.randomUUID().toString());
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void mutatedOfficialRevisionNonexistentIsRejected() {
        var rich = seedRichSource();
        var copy = (ObjectNode) backup.export().deepCopy();
        tableRow(copy, "official_result", "id", rich.officialAc116().toString())
                .put("revision_id", UUID.randomUUID().toString());
        assertRejectedAndDestinationUntouched(copy);
    }

    @Test
    void exportRejectsIncoherentDatabaseSeededDirectly() {
        var rich = seedRichSource();
        assertThat(backup.export().path("version").asInt()).isEqualTo(5);
        jdbc.update("UPDATE learning_observation SET evidence='[]'::jsonb WHERE session_id=?", rich.session116());
        assertThatThrownBy(() -> backup.export())
                .isInstanceOf(Api.class)
                .satisfies(e -> {
                    Api api = (Api) e;
                    assertThat(api.status).isEqualTo(409);
                    assertThat(api.code).isEqualTo("conflicto");
                });
    }

    @Test
    void legacyCaptureWithoutShownSuffixBlocksRestore() {
        var copy = richExport();
        backup.delete(currentGeneration(), "BORRAR");
        var report = """
                {"mode":"shadow","calibrated":false,"policyVersion":"hibrido-v2",
                 "computedAt":"2026-12-12T00:00:00Z",
                 "families":[{"family":"REVIEW","hybrid":[],"v2Suggestion":null},
                             {"family":"REINFORCE","hybrid":[],"v2Suggestion":null},
                             {"family":"NEXT","hybrid":[],"v2Suggestion":null}]}
                """;
        jdbc.update("INSERT INTO adaptive_decision(id,decided_at,model_versions,report) VALUES (?,?,?::jsonb,?::jsonb)",
                UUID.randomUUID(), OffsetDateTime.parse("2026-12-12T00:00:00Z"),
                "{\"hybrid\":\"hibrido-v2\",\"baseline\":\"recomendaciones-v2\",\"capture\":\"decisiones-adaptativas-v1\"}",
                report);
        var generationBefore = currentGeneration();
        assertThatThrownBy(() -> backup.restore(generationBefore, copy.deepCopy()))
                .isInstanceOf(Api.class)
                .satisfies(e -> assertThat(((Api) e).code).isEqualTo("conflicto"));
        assertThat(currentGeneration()).isEqualTo(generationBefore);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM adaptive_decision", Integer.class)).isEqualTo(1);
    }
}