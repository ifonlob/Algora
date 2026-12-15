package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Map;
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
 * Inventario de cobertura R-203 sobre PostgreSQL 17 real. Fixtures sintéticos:
 * cada ficha aísla una dimensión (fuente, muestra, comprobación o clasificación).
 */
@Testcontainers
class CatalogCoverageInventoryTest {
    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17");
    private static Db db;
    private static Catalog catalog;
    private static final String FP_A = "a".repeat(64);
    private static final String FP_B = "b".repeat(64);
    private static final String FP_C = "c".repeat(64);
    private static final String FP_D = "d".repeat(64);
    private static final String FP_E_OLD = "e".repeat(64);
    private static final String FP_F = "f".repeat(64);
    private static final String FP_1 = "1".repeat(64);

    @BeforeAll
    static void migrate() {
        var source = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Flyway.configure().dataSource(source).load().migrate();
        db = new Db(new JdbcTemplate(source), new ObjectMapper().findAndRegisterModules(),
                new TransactionTemplate(new DataSourceTransactionManager(source)));
        catalog = new Catalog(db, new Practice(db));
    }

    @BeforeEach
    void reset() {
        db.sql.execute("TRUNCATE import_job, source_cache, problem CASCADE");
    }

    private static String pedagogy(int level) {
        return "{\"level\":" + level + ",\"concepts\":[\"Bucles\"],\"confidence\":\"ALTA\","
                + "\"reason\":\"Revisión sintética\",\"summary\":\"Resumen sintético\"}";
    }

    private static String catalogTopicsWithEstimate(int level) {
        return "{\"concepts\":[\"Bucles\"],\"categories\":[],\"estimate\":{\"level\":" + level
                + ",\"concepts\":[\"Bucles\"],\"prerequisites\":[],\"reason\":\"Estimación sintética\","
                + "\"confidence\":\"BAJA\"}}";
    }

    private static String catalogTopicsWithStaleStatementEstimate(String estimateHash) {
        return "{\"concepts\":[\"Bucles\"],\"categories\":[],\"statementEstimate\":{\"hash\":\"" + estimateHash
                + "\",\"readOn\":\"2026-12-01\",\"estimate\":{\"level\":2,\"concepts\":[\"Bucles\"],"
                + "\"prerequisites\":[],\"reason\":\"Estimación por enunciado sintética\",\"confidence\":\"BAJA\"}}}";
    }

    private void problemStatement(int id, String fingerprint, String metadataStatementHash, String catalogTopics) {
        OffsetDateTime discovered = OffsetDateTime.now().minusDays(5);
        OffsetDateTime checkedAt = OffsetDateTime.now().minusDays(1);
        db.sql.update("""
                INSERT INTO problem(id,title,discovered_at,checked_at,catalog_topics)
                VALUES (?,?,?,?,?::jsonb)
                """, id, "Ficha sintética " + id, discovered, checkedAt, catalogTopics);
        db.sql.update("INSERT INTO problem_source(problem_id,fingerprint,metadata) VALUES (?,?, ?::jsonb)",
                id, fingerprint, "{\"statementHash\":\"" + metadataStatementHash + "\"}");
        db.sql.update("""
                INSERT INTO test_case(problem_id,origin,name,stdin,expected,source_version,validation)
                VALUES (?,'PUBLIC','Muestra','1\\n','1\\n',?,'ZIP sintético comprobado')
                """, id, fingerprint);
    }

    private void problem(int id, String fingerprint, String pedagogyJson, String reviewedSource,
                         String catalogTopics, boolean checked, boolean sample) {
        OffsetDateTime discovered = OffsetDateTime.now().minusDays(5);
        OffsetDateTime checkedAt = checked ? OffsetDateTime.now().minusDays(1) : null;
        db.sql.update("""
                INSERT INTO problem(id,title,discovered_at,checked_at,pedagogy,reviewed_source,catalog_topics)
                VALUES (?,?,?,?,?::jsonb,?,?::jsonb)
                """, id, "Ficha sintética " + id, discovered, checkedAt, pedagogyJson, reviewedSource, catalogTopics);
        if (fingerprint != null) {
            db.sql.update("INSERT INTO problem_source(problem_id,fingerprint,metadata) VALUES (?,?, '{}'::jsonb)",
                    id, fingerprint);
        }
        if (sample) {
            db.sql.update("""
                    INSERT INTO test_case(problem_id,origin,name,stdin,expected,source_version,validation)
                    VALUES (?,'PUBLIC','Muestra','1\\n','1\\n',?,'ZIP sintético comprobado')
                    """, id, fingerprint);
        }
    }

    private static String pedagogyWithScheme(String scheme) {
        return "{\"level\":2,\"concepts\":[\"Bucles\"],\"confidence\":\"ALTA\","
                + "\"reason\":\"Revisión sintética\",\"summary\":\"Resumen sintético\","
                + "\"scheme\":\"" + scheme + "\"}";
    }

    @Test
    void unknownPedagogySchemeFallsBackToGenericWithoutBreakingCatalog() {
        problem(301, FP_A, pedagogyWithScheme("ESQUEMA_FUTURO_DESCONOCIDO"), FP_A, null, true, false);

        assertThat(catalog.detail(301).problem().scheme()).isEqualTo(Practice.Scheme.GENERIC);
        assertThat(catalog.list(new Catalog.Query(null, null, null, null, null, false, false, false, 0))
                .items()).extracting(Catalog.Problem::id).contains(301);
    }

    @Test
    void sentinelMultiPedagogySchemeResolvesFromCatalog() {
        problem(302, FP_B, pedagogyWithScheme("SENTINEL_MULTI"), FP_B, null, true, false);

        assertThat(catalog.detail(302).problem().scheme()).isEqualTo(Practice.Scheme.SENTINEL_MULTI);
    }

    private Map<Integer, Catalog.InventoryEntry> byId(Catalog.CoverageInventory inventory) {
        var map = new java.util.LinkedHashMap<Integer, Catalog.InventoryEntry>();
        for (var entry : inventory.entries()) map.put(entry.id(), entry);
        return map;
    }

    private void fixtures() {
        // 101 completa: fuente actual + muestra pública + revisada vigente + comprobada.
        problem(101, FP_A, pedagogy(2), FP_A, null, true, true);
        // 102 sin muestras públicas de la versión vigente (revisada vigente y comprobada).
        problem(102, FP_B, pedagogy(3), FP_B, null, true, false);
        // 103 provisional: estimación por categorías con nivel, sin revisión vigente.
        problem(103, FP_C, null, null, catalogTopicsWithEstimate(1), true, true);
        // 201 obsoleta: pedagogía revisada contra FP_E_OLD, fuente actual FP_D.
        problem(201, FP_D, pedagogy(4), FP_E_OLD, null, true, true);
        // 202 sin clasificar: fuente y muestra, sin pedagogía ni estimación.
        problem(202, FP_F, null, null, null, true, true);
        // 203 sin fuente actual (nunca comprobada no: checked_at presente para aislar).
        problem(203, null, null, null, null, true, false);
        // 204 sin comprobar: resto completo y revisado vigente, checked_at nulo.
        problem(204, FP_1, pedagogy(2), FP_1, null, false, true);
    }

    @Test
    void classifiesEachFixtureAndAggregatesByVolume() {
        fixtures();
        var before = OffsetDateTime.now();
        var inventory = catalog.coverageInventory(0, 30);
        assertThat(inventory.countedAt()).isNotNull().isAfterOrEqualTo(before);
        var entries = byId(inventory);

        var complete = entries.get(101);
        assertThat(complete.incidences()).isEmpty();
        assertThat(complete.classificationState()).isEqualTo("REVIEWED");
        assertThat(complete.hasCurrentSource()).isTrue();
        assertThat(complete.hasPublicSample()).isTrue();
        assertThat(complete.checkedAt()).isNotNull();
        assertThat(complete.discoveredAt()).isNotNull();
        assertThat(complete.sourceVersion()).isEqualTo(FP_A);
        assertThat(complete.reviewedSource()).isEqualTo(FP_A);
        assertThat(complete.volume()).isEqualTo(1);

        assertThat(entries.get(102).incidences()).containsExactly("SIN_MUESTRAS_PUBLICAS");
        assertThat(entries.get(102).classificationState()).isEqualTo("REVIEWED");
        assertThat(entries.get(103).incidences()).containsExactly("CLASIFICACION_PROVISIONAL");
        assertThat(entries.get(103).classificationState()).isEqualTo("PROVISIONAL");
        assertThat(entries.get(201).incidences()).containsExactly("CLASIFICACION_OBSOLETA");
        assertThat(entries.get(201).classificationState()).isEqualTo("STALE");
        assertThat(entries.get(201).sourceVersion()).isEqualTo(FP_D);
        assertThat(entries.get(201).reviewedSource()).isEqualTo(FP_E_OLD);
        assertThat(entries.get(202).incidences()).containsExactly("SIN_CLASIFICAR");
        assertThat(entries.get(202).classificationState()).isEqualTo("UNCLASSIFIED");
        assertThat(entries.get(203).incidences()).contains("SIN_FUENTE_ACTUAL")
                .doesNotContain("SIN_MUESTRAS_PUBLICAS");
        assertThat(entries.get(203).classificationState()).isEqualTo("UNCLASSIFIED");
        assertThat(entries.get(204).incidences()).containsExactly("SIN_COMPROBAR");
        assertThat(entries.get(204).checkedAt()).isNull();
        assertThat(entries.get(204).classificationState()).isEqualTo("REVIEWED");

        // Las incidencias de clasificación son mutuamente excluyentes por ficha.
        for (var entry : entries.values()) {
            long classificationIncidences = entry.incidences().stream()
                    .filter(code -> code.startsWith("CLASIFICACION") || code.equals("SIN_CLASIFICAR")).count();
            assertThat(classificationIncidences).isLessThanOrEqualTo(1);
        }

        var totals = inventory.totals();
        assertThat(totals.discovered()).isEqualTo(7);
        assertThat(totals.withCurrentSource()).isEqualTo(6);
        assertThat(totals.withPublicSample()).isEqualTo(5);
        assertThat(totals.classified()).isEqualTo(4);
        assertThat(totals.reviewed()).isEqualTo(3);
        assertThat(totals.incidences()).containsEntry("SIN_FUENTE_ACTUAL", 1)
                .containsEntry("SIN_MUESTRAS_PUBLICAS", 1)
                .containsEntry("SIN_COMPROBAR", 1)
                .containsEntry("CLASIFICACION_PROVISIONAL", 1)
                .containsEntry("CLASIFICACION_OBSOLETA", 1)
                .containsEntry("SIN_CLASIFICAR", 2);
        assertThat(totals.sampleCoverage()).isEqualTo(5.0 / 7);
        assertThat(totals.didacticCoverage()).isEqualTo(3.0 / 7);

        assertThat(inventory.volumes()).extracting(Catalog.VolumeCoverage::volume).containsExactly(1, 2);
        var vol1 = inventory.volumes().get(0);
        assertThat(vol1.discovered()).isEqualTo(3);
        assertThat(vol1.withCurrentSource()).isEqualTo(3);
        assertThat(vol1.withPublicSample()).isEqualTo(2);
        assertThat(vol1.classified()).isEqualTo(3);
        assertThat(vol1.reviewed()).isEqualTo(2);
        assertThat(vol1.sampleCoverage()).isEqualTo(2.0 / 3);
        assertThat(vol1.didacticCoverage()).isEqualTo(2.0 / 3);
        var vol2 = inventory.volumes().get(1);
        assertThat(vol2.discovered()).isEqualTo(4);
        assertThat(vol2.withCurrentSource()).isEqualTo(3);
        assertThat(vol2.withPublicSample()).isEqualTo(3);
        assertThat(vol2.classified()).isEqualTo(1);
        assertThat(vol2.reviewed()).isEqualTo(1);
        assertThat(vol2.incidences()).containsEntry("CLASIFICACION_OBSOLETA", 1)
                .containsEntry("SIN_CLASIFICAR", 2)
                .containsEntry("SIN_FUENTE_ACTUAL", 1)
                .containsEntry("SIN_COMPROBAR", 1);
    }

    @Test
    void totalsAgreeWithGlobalCoverageSemantics() {
        fixtures();
        var inventory = catalog.coverageInventory(0, 30);
        var coverage = catalog.coverage();
        assertThat(inventory.totals().discovered()).isEqualTo(coverage.discovered());
        assertThat(inventory.totals().withCurrentSource()).isEqualTo(coverage.imported());
        assertThat(inventory.totals().withPublicSample()).isEqualTo(coverage.withSamples());
        assertThat(inventory.totals().classified()).isEqualTo(coverage.classified());
        assertThat(inventory.totals().reviewed()).isEqualTo(coverage.reviewed());
    }

    @Test
    void emptyDatabaseReturnsZeroedInventoryWithCountedAt() {
        var inventory = catalog.coverageInventory(0, 30);
        assertThat(inventory.countedAt()).isNotNull();
        assertThat(inventory.entries()).isEmpty();
        assertThat(inventory.volumes()).isEmpty();
        assertThat(inventory.more()).isFalse();
        var totals = inventory.totals();
        assertThat(totals.discovered()).isZero();
        assertThat(totals.withCurrentSource()).isZero();
        assertThat(totals.withPublicSample()).isZero();
        assertThat(totals.classified()).isZero();
        assertThat(totals.reviewed()).isZero();
        assertThat(totals.incidences()).containsValues(0, 0, 0, 0, 0, 0);
        assertThat(totals.sampleCoverage()).isNull();
        assertThat(totals.didacticCoverage()).isNull();
    }

    @Test
    void paginationIsDeterministicAcrossPages() {
        for (int id = 401; id <= 407; id++) problem(id, null, null, null, null, true, false);
        var ids = new ArrayList<Integer>();
        for (int page = 0; page < 5; page++) {
            var inventory = catalog.coverageInventory(page, 3);
            for (var entry : inventory.entries()) ids.add(entry.id());
            if (!inventory.more()) break;
        }
        assertThat(ids).containsExactly(401, 402, 403, 404, 405, 406, 407);
        assertThat(catalog.coverageInventory(9, 3).entries()).isEmpty();
        assertThat(catalog.coverageInventory(9, 3).more()).isFalse();
        assertThat(catalog.coverageInventory(0, 3).more()).isTrue();
    }

    @Test
    void staleStatementEstimateCountsAsObsoleteLikeNeedsReview() {
        // 301: estimación de enunciado sobre otra huella que la del metadato vigente;
        // sin pedagogía ni clasificación personal. Catalog la marca needsReview.
        problemStatement(301, FP_A, "1".repeat(64), catalogTopicsWithStaleStatementEstimate("2".repeat(64)));
        // 302 completa en el mismo volumen, para el agregado.
        problem(302, FP_B, pedagogy(2), FP_B, null, true, true);

        assertThat(catalog.detail(301).problem().needsReview()).isTrue();
        var inventory = catalog.coverageInventory(0, 30);
        var entries = byId(inventory);
        assertThat(entries.get(301).classificationState()).isEqualTo("STALE");
        assertThat(entries.get(301).incidences()).containsExactly("CLASIFICACION_OBSOLETA");
        assertThat(entries.get(302).classificationState()).isEqualTo("REVIEWED");
        assertThat(entries.get(302).incidences()).isEmpty();

        var vol3 = inventory.volumes().stream().filter(v -> v.volume() == 3).findFirst().orElseThrow();
        assertThat(vol3.discovered()).isEqualTo(2);
        assertThat(vol3.reviewed()).isEqualTo(1);
        assertThat(vol3.incidences()).containsEntry("CLASIFICACION_OBSOLETA", 1)
                .containsEntry("SIN_CLASIFICAR", 0);
        assertThat(inventory.totals().incidences()).containsEntry("CLASIFICACION_OBSOLETA", 1);
    }

    @Test
    void rejectsInvalidPagination() {
        assertThatThrownBy(() -> catalog.coverageInventory(-1, 30)).isInstanceOf(Api.class);
        assertThatThrownBy(() -> catalog.coverageInventory(0, 0)).isInstanceOf(Api.class);
        assertThatThrownBy(() -> catalog.coverageInventory(0, 101)).isInstanceOf(Api.class);
    }
}
