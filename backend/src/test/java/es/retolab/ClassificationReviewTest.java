package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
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
 * Revisión explícita de clasificaciones (R-502) sobre PostgreSQL 17 real:
 * candidatos provisionales aplicables, promoción con justificación/procedencia,
 * rechazos sin escritura, idempotencia, lote mixto y compatibilidad R-601.
 * Datos sintéticos desechables; sin red.
 */
@Testcontainers
class ClassificationReviewTest {
    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17");

    private static Db db;
    private static Catalog catalog;
    private static Practice practice;
    private static Learning learning;
    private static ClassificationReview review;

    private static final String FP_A = "a".repeat(64);
    private static final String FP_B = "b".repeat(64);
    private static final String FP_C = "c".repeat(64);
    private static final String FP_D = "d".repeat(64);
    private static final String FP_E = "e".repeat(64);
    private static final String FP_F = "f".repeat(64);
    private static final String FP_1 = "1".repeat(64);
    private static final String FP_2 = "2".repeat(64);
    private static final String STMT_HASH = "3".repeat(64);
    private static final String CODE = "// solucion sintetica";
    private static final String REFLECTION = "Reflexión sintética suficientemente larga para el cierre.";

    @BeforeAll
    static void migrate() {
        var source = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Flyway.configure().dataSource(source).load().migrate();
        db = new Db(new JdbcTemplate(source), new ObjectMapper().findAndRegisterModules(),
                new TransactionTemplate(new DataSourceTransactionManager(source)));
        practice = new Practice(db);
        catalog = new Catalog(db, practice);
        learning = new Learning(db, catalog, practice);
        review = new ClassificationReview(db);
    }

    @BeforeEach
    void reset() {
        db.sql.execute("TRUNCATE import_job, source_cache, problem CASCADE");
    }

    private UUID generation() {
        return db.sql.queryForObject("SELECT generation FROM workspace", UUID.class);
    }

    private static String estimateJson(int level, String concepts, String prerequisites, String confidence) {
        return "{\"level\":" + level + ",\"concepts\":" + concepts + ",\"prerequisites\":" + prerequisites
                + ",\"reason\":\"Estimación sintética revisada a mano\",\"confidence\":\"" + confidence + "\"}";
    }

    private void problemWithStatementEstimate(int id, String fingerprint, String metadataStatementHash,
                                              String estimateHash, String estimate) {
        db.sql.update("""
                INSERT INTO problem(id,title,discovered_at,checked_at,catalog_topics)
                VALUES (?,'Ficha sintética',now(),now(),?::jsonb)
                """, id, "{\"concepts\":[],\"categories\":[],\"statementEstimate\":{\"hash\":\"" + estimateHash
                + "\",\"readOn\":\"2026-12-01\",\"estimate\":" + estimate + "}}");
        db.sql.update("INSERT INTO problem_source(problem_id,fingerprint,metadata) VALUES (?,?,?::jsonb)",
                id, fingerprint, "{\"statementHash\":\"" + metadataStatementHash + "\"}");
    }

    private void problemWithTopicsEstimate(int id, String fingerprint, String estimate) {
        db.sql.update("""
                INSERT INTO problem(id,title,discovered_at,checked_at,catalog_topics)
                VALUES (?,'Ficha sintética',now(),now(),?::jsonb)
                """, id, "{\"concepts\":[],\"categories\":[],\"estimate\":" + estimate + "}");
        if (fingerprint != null) {
            db.sql.update("INSERT INTO problem_source(problem_id,fingerprint,metadata) VALUES (?,?, '{}'::jsonb)",
                    id, fingerprint);
        }
    }

    private void problemReviewed(int id, String fingerprint) {
        db.sql.update("""
                INSERT INTO problem(id,title,discovered_at,checked_at,pedagogy,reviewed_source)
                VALUES (?,'Ficha sintética',now(),now(),?::jsonb,?)
                """, id, "{\"level\":2,\"concepts\":[\"Bucles\"],\"confidence\":\"ALTA\","
                + "\"reason\":\"Revisión sintética previa\"}", fingerprint);
        db.sql.update("INSERT INTO problem_source(problem_id,fingerprint,metadata) VALUES (?,?, '{}'::jsonb)",
                id, fingerprint);
    }

    private ClassificationReview.Promotion provisional(int id, String justification) {
        return new ClassificationReview.Promotion(id, justification, ClassificationReview.Origin.PROVISIONAL, null);
    }

    private ClassificationReview.Promotion manual(int id, Practice.Classification classification) {
        return new ClassificationReview.Promotion(id, "Revisada leyendo enunciado y muestras.",
                ClassificationReview.Origin.MANUAL, classification);
    }

    private JsonNode pedagogy(int id) {
        return db.one("SELECT pedagogy FROM problem WHERE id=?", (row, n) -> db.node(row, "pedagogy"), id);
    }

    private int changes(int id) {
        return db.sql.queryForObject("SELECT count(*) FROM classification_change WHERE problem_id=?",
                Integer.class, id);
    }

    @Test
    void candidatesListApplicableProvisionalExcludingReviewedStaleAndSourceless() {
        problemWithStatementEstimate(502101, FP_A, STMT_HASH, STMT_HASH,
                estimateJson(2, "[\"Bucles\",\"Arrays\"]", "[\"Enteros\"]", "MEDIA"));
        problemWithTopicsEstimate(502102, FP_B,
                estimateJson(1, "[\"Enteros\"]", "[]", "BAJA"));
        problemReviewed(502103, FP_C);
        // Estimación de enunciado obsoleta: el hash guardado no coincide con el del metadato.
        problemWithStatementEstimate(502104, FP_D, FP_1, FP_2,
                estimateJson(3, "[\"Bucles\"]", "[]", "MEDIA"));
        // Sin fuente actual: la estimación por categorías no es aplicable como candidata.
        problemWithTopicsEstimate(502105, null,
                estimateJson(1, "[\"Enteros\"]", "[]", "BAJA"));
        // Pedagogía semilla obsoleta (needsReview): excluida aunque haya estimación por categorías.
        db.sql.update("""
                INSERT INTO problem(id,title,discovered_at,checked_at,pedagogy,reviewed_source,catalog_topics)
                VALUES (502106,'Ficha sintética',now(),now(),?::jsonb,?,?::jsonb)
                """, "{\"level\":1,\"concepts\":[\"Enteros\"],\"confidence\":\"ALTA\",\"reason\":\"vieja\"}",
                FP_E, "{\"concepts\":[],\"categories\":[],\"estimate\":"
                        + estimateJson(1, "[\"Enteros\"]", "[]", "BAJA") + "}");
        db.sql.update("INSERT INTO problem_source(problem_id,fingerprint,metadata) VALUES (502106,?,'{}'::jsonb)", FP_F);
        problemWithStatementEstimate(502107, FP_1, STMT_HASH, STMT_HASH,
                estimateJson(4, "[\"Grafos\"]", "[\"Colecciones\"]", "MEDIA"));

        var first = review.candidates(0, 2);
        assertThat(first.items()).extracting(ClassificationReview.Candidate::problemId)
                .containsExactly(502101, 502102);
        assertThat(first.more()).isTrue();
        var only = first.items().get(0);
        assertThat(only.level()).isEqualTo(2);
        assertThat(only.concepts()).containsExactly("Bucles", "Arrays");
        assertThat(only.prerequisites()).containsExactly("Enteros");
        assertThat(only.confidence()).isEqualTo("MEDIA");
        assertThat(only.estimateSource()).isEqualTo("STATEMENT_ESTIMATE");
        assertThat(only.estimateHash()).isEqualTo(STMT_HASH);
        var topics = first.items().get(1);
        assertThat(topics.estimateSource()).isEqualTo("TOPICS_ESTIMATE");
        assertThat(topics.estimateHash()).isNull();

        var second = review.candidates(1, 2);
        assertThat(second.items()).extracting(ClassificationReview.Candidate::problemId)
                .containsExactly(502107);
        assertThat(second.more()).isFalse();
        assertThat(review.candidates(9, 2).items()).isEmpty();
        assertThatThrownBy(() -> review.candidates(-1, 30)).isInstanceOfSatisfying(Api.class,
                api -> assertThat(api.status).isEqualTo(400));
        assertThatThrownBy(() -> review.candidates(0, 101)).isInstanceOfSatisfying(Api.class,
                api -> assertThat(api.status).isEqualTo(400));
    }

    @Test
    void provisionalPromotionFromStatementEstimateWritesProvenanceHistoryAndReviewedCatalog() {
        problemWithStatementEstimate(502201, FP_A, STMT_HASH, STMT_HASH,
                estimateJson(2, "[\"Bucles\",\"Arrays\"]", "[\"Enteros\"]", "MEDIA"));
        assertThat(catalog.detail(502201).problem().provisional()).isTrue();

        var outcome = review.promote(generation(), provisional(502201, "  Leí el enunciado y las muestras.  "));

        assertThat(outcome.status()).isEqualTo("PROMOTED");
        assertThat(outcome.codes()).isEmpty();
        var saved = pedagogy(502201);
        assertThat(saved.path("level").asInt()).isEqualTo(2);
        assertThat(saved.path("concepts").valueStream().map(JsonNode::asText).toList())
                .containsExactly("Bucles", "Arrays");
        assertThat(saved.path("prerequisites").valueStream().map(JsonNode::asText).toList())
                .containsExactly("Enteros");
        assertThat(saved.path("confidence").asText()).isEqualTo("MEDIA");
        assertThat(saved.path("reason").asText()).isEqualTo("Estimación sintética revisada a mano");
        var provenance = saved.path("provenance");
        assertThat(provenance.path("source").asText()).isEqualTo("STATEMENT_ESTIMATE");
        assertThat(provenance.path("estimateHash").asText()).isEqualTo(STMT_HASH);
        assertThat(provenance.path("taxonomyVersion").asText()).isEqualTo("taxonomia-v1");
        assertThat(provenance.path("justification").asText()).isEqualTo("Leí el enunciado y las muestras.");
        assertThat(OffsetDateTime.parse(provenance.path("reviewedAt").asText())).isNotNull();
        assertThat(outcome.provenance().path("source").asText()).isEqualTo("STATEMENT_ESTIMATE");
        assertThat(db.sql.queryForObject("SELECT reviewed_source FROM problem WHERE id=502201", String.class))
                .isEqualTo(FP_A);

        var change = db.one("""
                SELECT previous,replacement FROM classification_change WHERE problem_id=502201
                """, (row, n) -> java.util.List.of(db.node(row, "previous"), db.node(row, "replacement")));
        assertThat(change).hasSize(2);
        assertThat(change.get(0).isNull()).isTrue();
        assertThat(change.get(1)).isEqualTo(saved);

        var problem = catalog.detail(502201).problem();
        assertThat(problem.provisional()).isFalse();
        assertThat(problem.needsReview()).isFalse();
        assertThat(problem.classification().path("concepts").get(0).asText()).isEqualTo("Bucles");
        assertThat(review.candidates(0, 30).items()).extracting(ClassificationReview.Candidate::problemId)
                .doesNotContain(502201);
    }

    @Test
    void rejectsWithoutWritingBlankOrOversizedJustificationStaleAnnexLevelAndSourceless() {
        problemWithStatementEstimate(502301, FP_A, STMT_HASH, STMT_HASH,
                estimateJson(2, "[\"Bucles\"]", "[]", "MEDIA"));

        assertThatThrownBy(() -> review.promote(generation(), provisional(502301, "   ")))
                .isInstanceOfSatisfying(Api.class, api -> {
                    assertThat(api.status).isEqualTo(400);
                    assertThat(api.getMessage()).contains("justificacion_obligatoria");
                });
        assertThatThrownBy(() -> review.promote(generation(), provisional(502301, "x".repeat(1001))))
                .isInstanceOfSatisfying(Api.class, api -> assertThat(api.getMessage())
                        .contains("justificacion_excedida"));
        assertThat(pedagogy(502301)).isNull();
        assertThat(changes(502301)).isZero();

        // Estimación obsoleta en modo PROVISIONAL.
        problemWithStatementEstimate(502302, FP_B, FP_1, FP_2,
                estimateJson(2, "[\"Bucles\"]", "[]", "MEDIA"));
        assertThatThrownBy(() -> review.promote(generation(), provisional(502302, "Justificación válida.")))
                .isInstanceOfSatisfying(Api.class, api -> assertThat(api.getMessage())
                        .contains("estimacion_obsoleta"));
        assertThat(pedagogy(502302)).isNull();
        assertThat(changes(502302)).isZero();

        // Concepto del anexo provisional («Intervalos») en PROVISIONAL y en MANUAL.
        problemWithStatementEstimate(502303, FP_C, STMT_HASH, STMT_HASH,
                estimateJson(3, "[\"Intervalos\",\"Ordenación\"]", "[\"Arrays\"]", "MEDIA"));
        assertThatThrownBy(() -> review.promote(generation(), provisional(502303, "Justificación válida.")))
                .isInstanceOfSatisfying(Api.class, api -> assertThat(api.getMessage())
                        .contains("concepto_desconocido:Intervalos"));
        assertThat(pedagogy(502303)).isNull();

        var annexManual = new Practice.Classification(2, List.of("Intervalos"), List.of("Arrays"),
                "Razón manual suficiente.", Practice.Confidence.MEDIA);
        assertThatThrownBy(() -> review.promote(generation(), manual(502301, annexManual)))
                .isInstanceOfSatisfying(Api.class, api -> assertThat(api.getMessage())
                        .contains("concepto_desconocido:Intervalos"));
        assertThat(pedagogy(502301)).isNull();

        // Nivel fuera de escala y clasificación manual ausente.
        var levelOut = new Practice.Classification(6, List.of("Bucles"), List.of(),
                "Razón manual suficiente.", Practice.Confidence.ALTA);
        assertThatThrownBy(() -> review.promote(generation(), manual(502301, levelOut)))
                .isInstanceOfSatisfying(Api.class, api -> assertThat(api.getMessage())
                        .contains("nivel_fuera_de_escala"));
        assertThatThrownBy(() -> review.promote(generation(),
                new ClassificationReview.Promotion(502301, "Justificación válida.",
                        ClassificationReview.Origin.MANUAL, null)))
                .isInstanceOfSatisfying(Api.class, api -> assertThat(api.getMessage())
                        .contains("clasificacion_manual_obligatoria"));
        assertThat(pedagogy(502301)).isNull();
        assertThat(changes(502301)).isZero();

        // Sin fuente actual no hay huella contra la que revisar.
        problemWithTopicsEstimate(502304, null, estimateJson(1, "[\"Enteros\"]", "[]", "BAJA"));
        assertThatThrownBy(() -> review.promote(generation(), provisional(502304, "Justificación válida.")))
                .isInstanceOfSatisfying(Api.class, api -> assertThat(api.getMessage())
                        .contains("sin_fuente_actual"));
        assertThat(changes(502304)).isZero();
    }

    @Test
    void duplicateAfterCanonicalNormalizationIsRejectedWithoutWritingInBothOrigins() {
        // MANUAL: «arrays» (id) y «Arrays» (nombre) son el mismo concepto canónico.
        problemWithTopicsEstimate(502901, FP_A, estimateJson(2, "[\"Bucles\"]", "[]", "MEDIA"));
        var manualDuplicate = new Practice.Classification(3, List.of("arrays", "Arrays"), List.of("Bucles"),
                "Razón manual suficiente.", Practice.Confidence.ALTA);
        assertThatThrownBy(() -> review.promote(generation(), manual(502901, manualDuplicate)))
                .isInstanceOfSatisfying(Api.class, api -> assertThat(api.getMessage())
                        .contains("concepto_duplicado:Arrays"));
        assertThat(pedagogy(502901)).isNull();
        assertThat(changes(502901)).isZero();

        // MANUAL en prerequisites: «bucles» (id) y «Bucles» (nombre).
        var manualPrerequisiteDuplicate = new Practice.Classification(3, List.of("Arrays"),
                List.of("bucles", "Bucles"), "Razón manual suficiente.", Practice.Confidence.ALTA);
        assertThatThrownBy(() -> review.promote(generation(), manual(502901, manualPrerequisiteDuplicate)))
                .isInstanceOfSatisfying(Api.class, api -> assertThat(api.getMessage())
                        .contains("prerrequisito_duplicado:Bucles"));
        assertThat(pedagogy(502901)).isNull();
        assertThat(changes(502901)).isZero();

        // PROVISIONAL: la estimación por enunciado mezcla id y nombre en concepts…
        problemWithStatementEstimate(502902, FP_B, STMT_HASH, STMT_HASH,
                estimateJson(2, "[\"arrays\",\"Arrays\"]", "[\"Enteros\"]", "MEDIA"));
        assertThatThrownBy(() -> review.promote(generation(), provisional(502902, "Justificación válida.")))
                .isInstanceOfSatisfying(Api.class, api -> assertThat(api.getMessage())
                        .contains("concepto_duplicado:Arrays"));
        assertThat(pedagogy(502902)).isNull();
        assertThat(changes(502902)).isZero();

        // …y en prerequisites.
        problemWithStatementEstimate(502903, FP_C, STMT_HASH, STMT_HASH,
                estimateJson(2, "[\"Arrays\"]", "[\"bucles\",\"Bucles\"]", "MEDIA"));
        assertThatThrownBy(() -> review.promote(generation(), provisional(502903, "Justificación válida.")))
                .isInstanceOfSatisfying(Api.class, api -> assertThat(api.getMessage())
                        .contains("prerrequisito_duplicado:Bucles"));
        assertThat(pedagogy(502903)).isNull();
        assertThat(changes(502903)).isZero();
    }

    @Test
    void manualPromotionWithoutEstimateNormalizesIdsAndPreservesPreviousExtras() {
        String previous = "{\"level\":1,\"concepts\":[\"Enteros\"],\"confidence\":\"ALTA\","
                + "\"reason\":\"revisión anterior\",\"scheme\":\"COUNT\",\"summary\":\"Resumen viejo\"}";
        db.sql.update("""
                INSERT INTO problem(id,title,discovered_at,checked_at,pedagogy,reviewed_source)
                VALUES (502401,'Ficha sintética',now(),now(),?::jsonb,?)
                """, previous, FP_E);
        db.sql.update("INSERT INTO problem_source(problem_id,fingerprint,metadata) VALUES (502401,?,'{}'::jsonb)", FP_A);
        assertThat(catalog.detail(502401).problem().needsReview()).isTrue();

        var classification = new Practice.Classification(3, List.of("arrays", "Bucles"), List.of("bucles"),
                "El enunciado exige guardar y recorrer por índice.", Practice.Confidence.ALTA);
        var outcome = review.promote(generation(), manual(502401, classification));

        assertThat(outcome.status()).isEqualTo("PROMOTED");
        var saved = pedagogy(502401);
        // Los ids de la taxonomía se normalizan a nombres canónicos (concepts[0] alimenta R-601).
        assertThat(saved.path("concepts").valueStream().map(JsonNode::asText).toList())
                .containsExactly("Arrays", "Bucles");
        assertThat(saved.path("prerequisites").valueStream().map(JsonNode::asText).toList())
                .containsExactly("Bucles");
        assertThat(saved.path("scheme").asText()).isEqualTo("COUNT");
        assertThat(saved.path("summary").asText()).isEqualTo("Resumen viejo");
        var provenance = saved.path("provenance");
        assertThat(provenance.path("source").asText()).isEqualTo("MANUAL");
        assertThat(provenance.has("estimateHash")).isFalse();
        assertThat(provenance.path("taxonomyVersion").asText()).isEqualTo("taxonomia-v1");
        assertThat(db.sql.queryForObject("SELECT reviewed_source FROM problem WHERE id=502401", String.class))
                .isEqualTo(FP_A);

        var change = db.one("SELECT previous,replacement FROM classification_change WHERE problem_id=502401",
                (row, n) -> java.util.List.of(db.node(row, "previous"), db.node(row, "replacement")));
        assertThat(db.parse(previous)).isEqualTo(change.get(0));
        assertThat(change.get(1)).isEqualTo(saved);
        assertThat(catalog.detail(502401).problem().needsReview()).isFalse();
        assertThat(catalog.detail(502401).problem().provisional()).isFalse();
    }

    @Test
    void secondPromotionOnCurrentReviewedIsIdempotent() {
        problemWithStatementEstimate(502501, FP_A, STMT_HASH, STMT_HASH,
                estimateJson(2, "[\"Bucles\"]", "[]", "MEDIA"));
        var first = review.promote(generation(), provisional(502501, "Primera revisión."));
        var second = review.promote(generation(), provisional(502501, "Segunda revisión distinta."));

        assertThat(first.status()).isEqualTo("PROMOTED");
        assertThat(second.status()).isEqualTo("ALREADY_REVIEWED");
        assertThat(second.codes()).isEmpty();
        assertThat(second.classification()).isEqualTo(first.classification());
        assertThat(second.provenance().path("justification").asText()).isEqualTo("Primera revisión.");
        assertThat(changes(502501)).isEqualTo(1);
    }

    @Test
    void mixedBatchPromotesEachIndependentlyAndBatchValidationWritesNothing() {
        problemWithStatementEstimate(502601, FP_A, STMT_HASH, STMT_HASH,
                estimateJson(2, "[\"Bucles\"]", "[]", "MEDIA"));
        problemReviewed(502602, FP_B);
        problemWithStatementEstimate(502603, FP_C, STMT_HASH, STMT_HASH,
                estimateJson(3, "[\"Intervalos\"]", "[]", "MEDIA"));

        var report = review.promoteBatch(generation(), new ClassificationReview.BatchPromotion(List.of(
                provisional(502601, "Revisada la 601."),
                provisional(502602, "La 602 ya estaba revisada."),
                provisional(502603, "La 603 trae un concepto del anexo."))));

        assertThat(report.items()).extracting(ClassificationReview.BatchItem::problemId)
                .containsExactly(502601, 502602, 502603);
        assertThat(report.items()).extracting(ClassificationReview.BatchItem::status)
                .containsExactly("PROMOTED", "ALREADY_REVIEWED", "REJECTED");
        assertThat(report.items().get(2).codes()).contains("concepto_desconocido:Intervalos");
        assertThat(pedagogy(502601)).isNotNull();
        assertThat(pedagogy(502603)).isNull();
        assertThat(changes(502601)).isEqualTo(1);
        assertThat(changes(502602)).isZero();
        assertThat(changes(502603)).isZero();

        List<ClassificationReview.BatchPromotion> invalid = List.of(
                new ClassificationReview.BatchPromotion(List.of()),
                new ClassificationReview.BatchPromotion(IntStream.rangeClosed(502610, 502660).boxed()
                        .map(id -> provisional(id, "x")).toList()),
                new ClassificationReview.BatchPromotion(List.of(
                        provisional(502601, "duplicada"), provisional(502601, "otra duplicada"))));
        for (var batch : invalid) {
            assertThatThrownBy(() -> review.promoteBatch(generation(), batch))
                    .isInstanceOfSatisfying(Api.class, api -> assertThat(api.status).isEqualTo(400));
        }
        assertThat(changes(502601)).isEqualTo(1);
    }

    // --- Compatibilidad R-601 ---

    private UUID witnessedSession(int problemId, String fingerprint, UUID testId) {
        UUID sessionId = learning.startSession(generation(),
                new Learning.StartSession(problemId, "objetivo sintético", 25, false)).id();
        UUID runRevision = UUID.randomUUID();
        db.sql.update("""
                INSERT INTO revision(id,problem_id,code,name,kind,language)
                VALUES (?,?,?,'Ejecución','RUN','JAVA')
                """, runRevision, problemId, CODE);
        UUID execution = UUID.randomUUID();
        db.sql.update("""
                INSERT INTO execution(id,problem_id,revision_id,source_version,request_hash,state,comparator,profile,created_at,finished_at)
                VALUES (?,?,?,?,'test-hash','DONE','lf-exacto-v1','{}'::jsonb,now(),now())
                """, execution, problemId, runRevision, fingerprint);
        db.sql.update("""
                INSERT INTO execution_case(problem_id,execution_id,test_id,attempt_id,position,result)
                VALUES (?,?,?,gen_random_uuid(),0,'{"outcome":"MATCH"}'::jsonb)
                """, problemId, execution, testId);
        learning.endSession(sessionId, generation(),
                new Learning.EndSession(REFLECTION, true, false, CODE, Language.JAVA));
        return sessionId;
    }

    @Test
    void promotionEnablesOnlyFutureCapturesAndSourceChangeFreezesHistory() {
        problemWithStatementEstimate(502701, FP_A, STMT_HASH, STMT_HASH,
                estimateJson(2, "[\"Arrays\",\"Bucles\"]", "[\"Enteros\"]", "MEDIA"));
        UUID testId = db.sql.queryForObject("""
                INSERT INTO test_case(problem_id,origin,name,stdin,expected,source_version,validation)
                VALUES (502701,'PUBLIC','Muestra sintética','entrada','salida',?,'Validación sintética')
                RETURNING id
                """, UUID.class, FP_A);

        witnessedSession(502701, FP_A, testId);
        var before = learning.learningObservations(502701);
        assertThat(before).hasSize(1);
        assertThat(before.get(0).decision()).isEqualTo("EXCLUDED");
        assertThat(before.get(0).classificationStatus()).isEqualTo("PROVISIONAL");
        assertThat(before.get(0).concept()).isNull();

        var promoted = review.promote(generation(), provisional(502701, "Confirmada tras leer el enunciado."));
        assertThat(promoted.status()).isEqualTo("PROMOTED");

        witnessedSession(502701, FP_A, testId);
        var after = learning.learningObservations(502701);
        assertThat(after).hasSize(2);
        // La observación anterior sigue congelada tal cual; promover no la convierte en INCLUDED.
        assertThat(after.get(0)).isEqualTo(before.get(0));
        assertThat(after.get(1).decision()).isEqualTo("INCLUDED");
        assertThat(after.get(1).classificationStatus()).isEqualTo("REVIEWED");
        assertThat(after.get(1).concept()).isEqualTo("Arrays");

        // Cambia la huella de la fuente vigente: lo capturado queda intacto y Catalog vuelve a STALE.
        db.sql.update("INSERT INTO problem_source(problem_id,fingerprint,current,metadata)"
                + " VALUES (502701,?,false,'{}'::jsonb)", FP_B);
        db.sql.update("UPDATE problem_source SET current=false WHERE problem_id=502701 AND fingerprint=?", FP_A);
        db.sql.update("UPDATE problem_source SET current=true WHERE problem_id=502701 AND fingerprint=?", FP_B);
        assertThat(catalog.detail(502701).problem().needsReview()).isTrue();
        assertThat(learning.learningObservations(502701)).isEqualTo(after);
    }

    @Test
    void httpEndpointsExposeCandidatesIndividualAndBatch() throws Exception {
        problemWithStatementEstimate(502801, FP_A, STMT_HASH, STMT_HASH,
                estimateJson(2, "[\"Bucles\"]", "[]", "MEDIA"));
        problemReviewed(502802, FP_B);
        MockMvc api = MockMvcBuilders.standaloneSetup(new WorkspaceApi(catalog, practice, null, null, learning,
                        null, null, null, null, review, null, null, null, null, null, null))
                .setControllerAdvice(new ApiErrors()).build();
        String generation = generation().toString();

        api.perform(get("/api/v1/catalog/classification-candidates").param("page", "0").param("size", "30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].problemId").value(502801))
                .andExpect(jsonPath("$.items[0].estimateSource").value("STATEMENT_ESTIMATE"))
                .andExpect(jsonPath("$.items[0].estimateHash").value(STMT_HASH));

        api.perform(post("/api/v1/problems/502801/classification-review")
                        .header("X-RetoLab-Workspace", generation)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"justification\":\"Revisada a mano.\",\"origin\":\"PROVISIONAL\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PROMOTED"))
                .andExpect(jsonPath("$.classification.concepts[0]").value("Bucles"))
                .andExpect(jsonPath("$.provenance.source").value("STATEMENT_ESTIMATE"));

        api.perform(post("/api/v1/problems/502801/classification-review")
                        .header("X-RetoLab-Workspace", generation)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"justification\":\"Otra vez.\",\"origin\":\"PROVISIONAL\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ALREADY_REVIEWED"));
        assertThat(changes(502801)).isEqualTo(1);

        api.perform(post("/api/v1/catalog/classification-review-batches")
                        .header("X-RetoLab-Workspace", generation)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":["
                                + "{\"problemId\":502801,\"justification\":\"Ya revisada.\",\"origin\":\"PROVISIONAL\"},"
                                + "{\"problemId\":502801,\"justification\":\"Duplicada en el lote.\",\"origin\":\"PROVISIONAL\"}]}"))
                .andExpect(status().isBadRequest());
        // El lote duplicado se rechaza entero: ninguna escritura adicional.
        assertThat(changes(502801)).isEqualTo(1);
        assertThat(changes(502802)).isZero();
    }
}
