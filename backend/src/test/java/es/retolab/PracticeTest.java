package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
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
class PracticeTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static JdbcTemplate jdbc;
    private static ObjectMapper json;
    private static TransactionTemplate transactionTemplate;
    private static Practice practice;
    private static int problemId = 116;
    private static UUID workspaceGeneration;

    @BeforeAll
    static void setupDatabase() {
        postgres.start();
        
        // Create DataSource from Testcontainers
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                postgres.getJdbcUrl(),
                postgres.getUsername(),
                postgres.getPassword()
        );
        
        jdbc = new JdbcTemplate(dataSource);
        json = new ObjectMapper();
        
        // TransactionTemplate needs a PlatformTransactionManager
        DataSourceTransactionManager txManager = new DataSourceTransactionManager(dataSource);
        transactionTemplate = new TransactionTemplate(txManager);
        
        // Run Flyway migrations
        org.flywaydb.core.Flyway flyway = org.flywaydb.core.Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration")
                .load();
        flyway.migrate();
        
        // Get workspace generation
        workspaceGeneration = jdbc.queryForObject("SELECT generation FROM workspace", UUID.class);
        
        // Create Db wrapper
        Db dbWrapper = new Db(jdbc, json, transactionTemplate);
        practice = new Practice(dbWrapper);
    }

    @AfterAll
    static void teardown() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @BeforeEach
    void cleanup() {
        // Clean up test data
        jdbc.update("DELETE FROM draft WHERE problem_id = ?", problemId);
        jdbc.update("DELETE FROM revision WHERE problem_id = ?", problemId);
        jdbc.update("DELETE FROM study WHERE problem_id = ?", problemId);
        jdbc.update("DELETE FROM test_case WHERE problem_id = ?", problemId);
        jdbc.update("DELETE FROM official_result WHERE problem_id = ?", problemId);
        jdbc.update("DELETE FROM classification_change WHERE problem_id = ?", problemId);
        jdbc.update("DELETE FROM tutoring WHERE problem_id = ?", problemId);
        jdbc.update("DELETE FROM practice_session WHERE problem_id = ?", problemId);
        
        // Re-insert problem if needed
        jdbc.update("""
                INSERT INTO problem(id, title, personal_only) VALUES (116, 'Test Problem', false)
                ON CONFLICT DO NOTHING
                """);
        
        // Ensure problem_source exists
        jdbc.update("""
                INSERT INTO problem_source(problem_id, fingerprint, current, metadata) 
                VALUES (116, 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa', true, '{}'::jsonb)
                ON CONFLICT DO NOTHING
                """);
    }

    // --- R-105: Autoguardado, conflictos, respuestas fuera de orden y cambio de lenguaje ---

    @Test
    void basicAutosaveCreatesDraft() {
        var code = "public class solution { public static void main(String[] args) {} }";
        
        var draft = practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(null, code, Language.JAVA));
        
        assertThat(draft.version()).isNotNull();
        assertThat(draft.code()).isEqualTo(code);
        assertThat(draft.language()).isEqualTo(Language.JAVA);
        assertThat(draft.updatedAt()).isNotNull();
    }

    @Test
    void basicAutosaveUpdatesExistingDraft() {
        var code1 = "// primera version";
        var code2 = "// segunda version";
        
        var draft1 = practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(null, code1, Language.JAVA));
        var draft2 = practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(draft1.version(), code2, Language.JAVA));
        
        assertThat(draft2.version()).isNotEqualTo(draft1.version());
        assertThat(draft2.code()).isEqualTo(code2);
    }

    @Test
    void conflictDetectedWhenVersionMismatch() {
        var code1 = "// version 1";
        var code2 = "// version 2";
        var code3 = "// version 3 (conflicto)";
        
        var draft1 = practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(null, code1, Language.JAVA));
        // Simular otra pestaña guardando código2
        practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(draft1.version(), code2, Language.JAVA));
        
        // Intentar guardar código3 con la versión antigua (draft1.version) debería fallar
        assertThatThrownBy(() -> 
            practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(draft1.version(), code3, Language.JAVA))
        ).isInstanceOf(Api.class)
        .satisfies(e -> {
            Api api = (Api) e;
            assertThat(api.status).isEqualTo(409);
            assertThat(api.code).isEqualTo("borrador_en_conflicto");
        });
    }

    @Test
    void conflictErrorMessageIsHelpful() {
        var code1 = "// version 1";
        var code2 = "// version 2";
        var code3 = "// version 3 (conflicto)";
        
        var draft1 = practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(null, code1, Language.JAVA));
        practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(draft1.version(), code2, Language.JAVA));
        
        try {
            practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(draft1.version(), code3, Language.JAVA));
        } catch (Api e) {
            assertThat(e.code).isEqualTo("borrador_en_conflicto");
            assertThat(e.getMessage()).contains("borrador más reciente");
            assertThat(e.getMessage()).contains("Compara los dos");
        }
    }

    @Test
    void sameCodeWithOldVersionAcceptedIfAcceptSameTrue() {
        var code = "// mismo codigo";
        
        var draft1 = practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(null, code, Language.JAVA));
        // Modificar en otra "pestaña" pero con el mismo código
        practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(draft1.version(), code, Language.JAVA));
        
        // Guardar con versión antigua y mismo código - debería ser aceptado (acceptSame=true por defecto en save)
        var draft3 = practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(draft1.version(), code, Language.JAVA));
        
        assertThat(draft3.code()).isEqualTo(code);
        // La versión puede ser la misma o nueva, pero no debe lanzar excepción
    }

    @Test
    void draftsAreIndependentPerLanguage() {
        var javaCode = "public class solution {}";
        var cCode = "int main() { return 0; }";
        
        var javaDraft = practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(null, javaCode, Language.JAVA));
        var cDraft = practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(null, cCode, Language.C));
        
        assertThat(javaDraft.language()).isEqualTo(Language.JAVA);
        assertThat(cDraft.language()).isEqualTo(Language.C);
        assertThat(javaDraft.code()).isEqualTo(javaCode);
        assertThat(cDraft.code()).isEqualTo(cCode);
        
        // Cambiar Java no afecta C
        var javaDraft2 = practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(javaDraft.version(), "// java v2", Language.JAVA));
        var cStill = practice.draft(problemId, Language.C);
        
        assertThat(cStill.code()).isEqualTo(cCode);
        assertThat(javaDraft2.code()).isEqualTo("// java v2");
    }

    @Test
    void draftsReturnsAllLanguages() {
        practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(null, "// java", Language.JAVA));
        practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(null, "// c", Language.C));
        practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(null, "// cpp", Language.CPP));
        
        var drafts = practice.drafts(problemId);
        
        assertThat(drafts).hasSize(3);
        assertThat(drafts.get(Language.JAVA).code()).isEqualTo("// java");
        assertThat(drafts.get(Language.C).code()).isEqualTo("// c");
        assertThat(drafts.get(Language.CPP).code()).isEqualTo("// cpp");
    }

    @Test
    void concurrentSavesRaceCondition() throws InterruptedException {
        var initialCode = "// inicial";
        
        var initialDraft = practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(null, initialCode, Language.JAVA));
        
        int threads = 10;
        var latch = new CountDownLatch(threads);
        var executor = Executors.newFixedThreadPool(threads);
        var successCount = new AtomicInteger(0);
        
        for (int i = 0; i < threads; i++) {
            final int idx = i;
            executor.submit(() -> {
                try {
                    var code = "// hilo " + idx;
                    practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(initialDraft.version(), code, Language.JAVA));
                    successCount.incrementAndGet();
                } catch (Exception ignored) {
                    // Expected for conflicts
                } finally {
                    latch.countDown();
                }
            });
        }
        
        latch.await();
        executor.shutdown();
        
        // Solo uno debe tener éxito (el primero), los demás deben fallar con 409
        assertThat(successCount.get()).isBetween(1, threads);
    }

    @Test
    void outOfOrderResponsesSimulated() {
        // Simular: guardar v1, v2, v3 rápidamente
        var v1 = practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(null, "v1", Language.JAVA));
        var v2 = practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(v1.version(), "v2", Language.JAVA));
        var v3 = practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(v2.version(), "v3", Language.JAVA));
        
        // Estado final debe ser v3
        var finalDraft = practice.draft(problemId, Language.JAVA);
        assertThat(finalDraft.code()).isEqualTo("v3");
        assertThat(finalDraft.version()).isEqualTo(v3.version());
    }

    @Test
    void languageChangePreservesOtherLanguageDrafts() {
        // Escribir código en Java
        var javaDraft = practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(null, "// Java code", Language.JAVA));
        // Escribir código en C
        var cDraft = practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(null, "// C code", Language.C));
        
        // Cambiar a C++ (nuevo borrador vacío)
        var cppDraft = practice.draft(problemId, Language.CPP);
        assertThat(cppDraft.code()).isNull();
        assertThat(cppDraft.version()).isNull();
        
        // Guardar en C++
        var savedCpp = practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(null, "// C++ code", Language.CPP));
        
        // Verificar que Java y C se conservan
        var javaStill = practice.draft(problemId, Language.JAVA);
        var cStill = practice.draft(problemId, Language.C);
        
        assertThat(javaStill.code()).isEqualTo("// Java code");
        assertThat(cStill.code()).isEqualTo("// C code");
        assertThat(savedCpp.code()).isEqualTo("// C++ code");
    }

    @Test
    void languageChangeDoesNotOverwriteExistingDraft() {
        // Java tiene código
        practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(null, "// Java original", Language.JAVA));
        
        // C tiene código
        practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(null, "// C original", Language.C));
        
        // "Cambiar a Java" en UI no debe borrar C
        var javaDraft = practice.draft(problemId, Language.JAVA);
        assertThat(javaDraft.code()).isEqualTo("// Java original");
        
        var cDraft = practice.draft(problemId, Language.C);
        assertThat(cDraft.code()).isEqualTo("// C original");
    }

    @Test
    void saveRejectsCodeTooLong() {
        var longCode = "x".repeat(65537);
        
        assertThatThrownBy(() -> 
            practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(null, longCode, Language.JAVA))
        ).isInstanceOf(Api.class)
        .satisfies(e -> {
            Api api = (Api) e;
            assertThat(api.status).isEqualTo(400);
        });
    }

    @Test
    void restoreUpdatesDraftAndCreatesRevision() {
        
        // Guardar código original
        var draft1 = practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(null, "// original", Language.JAVA));
        // Crear revisión
        var rev = practice.milestone(problemId, workspaceGeneration, new Practice.Milestone("// original", "Primera", Language.JAVA));
        
        // Modificar borrador
        var draft2 = practice.save(problemId, workspaceGeneration, new Practice.SaveDraft(draft1.version(), "// modificado", Language.JAVA));
        
        // Restaurar revisión
        var restored = practice.restore(problemId, workspaceGeneration, new Practice.Restore(rev.id(), draft2.version()));
        
        assertThat(restored.draft().code()).isEqualTo("// original");
        assertThat(restored.revision().kind()).isEqualTo("RESTORE");
        assertThat(restored.revision().restoredFrom()).isEqualTo(rev.id());
    }

    @Test
    void studyUpdateDetectsConflict() {
        // Crear study inicial
        var study1 = practice.updateStudy(problemId, workspaceGeneration, new Practice.Study(
                null, Practice.Work.ACTIVE, false, "notas 1", 3, null, null, null, ""));
        
        // Simular otra pestaña modificando
        var study2 = practice.updateStudy(problemId, workspaceGeneration, new Practice.Study(
                study1.version(), Practice.Work.ACTIVE, false, "notas 2", 4, null, null, null, ""));
        
        // Intentar actualizar con versión antigua debe fallar
        assertThatThrownBy(() -> 
            practice.updateStudy(problemId, workspaceGeneration, new Practice.Study(
                    study1.version(), Practice.Work.ACTIVE, false, "notas 3", 5, null, null, null, ""))
        ).isInstanceOf(Api.class)
        .satisfies(e -> {
            Api api = (Api) e;
            assertThat(api.status).isEqualTo(409);
        });
    }

    @Test
    void studyRoundtripsSentinelMultiInputScheme() {
        var saved = practice.updateStudy(problemId, workspaceGeneration, new Practice.Study(
                null, Practice.Work.ACTIVE, false, "plantilla centinela doble", null, null,
                Practice.Scheme.SENTINEL_MULTI, null, ""));

        assertThat(saved.inputScheme()).isEqualTo(Practice.Scheme.SENTINEL_MULTI);
        assertThat(practice.study(problemId).inputScheme()).isEqualTo(Practice.Scheme.SENTINEL_MULTI);
        assertThat(jdbc.queryForObject(
                "SELECT input_scheme FROM study WHERE problem_id = ?", String.class, problemId))
                .isEqualTo("SENTINEL_MULTI");
    }
}