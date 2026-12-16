package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.offset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Persistencia y lectura en sombra del prototipo Elo (R-608) sobre
 * PostgreSQL 17 real: elegibilidad de primera oportunidad por problema,
 * anclas congeladas por huella de la observación, caché V11 ignorada
 * y reconstrucción idéntica tras exportar/restaurar la copia v3.
 */
@Testcontainers
class EloShadowTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static JdbcTemplate jdbc;
    private static EloShadow shadow;
    private static Backup backup;
    private static Catalog catalog;
    private static Db dbWrapper;

    private static final OffsetDateTime BASE = OffsetDateTime.parse("2026-01-01T10:00:00Z");

    @BeforeAll
    static void setupDatabase() {
        postgres.start();
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        var json = new ObjectMapper();
        var transactionTemplate = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        org.flywaydb.core.Flyway flyway = org.flywaydb.core.Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration").load();
        flyway.migrate();
        dbWrapper = new Db(jdbc, json, transactionTemplate);
        Practice practice = new Practice(dbWrapper);
        catalog = new Catalog(dbWrapper, practice);
        Learning learning = new Learning(dbWrapper, catalog, practice);
        backup = new Backup(dbWrapper, learning);
        shadow = new EloShadow(dbWrapper, catalog);
    }

    @AfterAll
    static void teardown() {
        if (postgres != null) postgres.stop();
    }

    @BeforeEach
    void cleanup() {
        jdbc.update("DELETE FROM elo_shadow_snapshot");
        jdbc.update("DELETE FROM elo_anchor");
        jdbc.update("DELETE FROM official_result");
        jdbc.update("DELETE FROM learning_observation");
        jdbc.update("DELETE FROM practice_session");
        jdbc.update("DELETE FROM revision");
        jdbc.update("DELETE FROM study");
        jdbc.update("DELETE FROM problem_source");
        jdbc.update("DELETE FROM problem");
        jdbc.update("UPDATE workspace SET settings='{}'::jsonb");
    }

    private static String fingerprint(int problemId) {
        return String.format("%064x", (long) problemId);
    }

    /** Problema con clasificación revisada semilla vigente de nivel dado. */
    private String reviewedProblem(int id, int level) {
        String source = fingerprint(id);
        jdbc.update("""
                INSERT INTO problem(id,title,personal_only,pedagogy,reviewed_source)
                VALUES (?, 'Reto sintético R-608', false, ?::jsonb, ?)
                """, id, "{\"level\":" + level + ",\"concepts\":[\"Bucles\"]}", source);
        jdbc.update("INSERT INTO problem_source(problem_id,fingerprint,metadata) VALUES (?,?,'{}'::jsonb)",
                id, source);
        return source;
    }

    private void problemWithoutReviewedLevel(int id) {
        jdbc.update("INSERT INTO problem(id,title,personal_only) VALUES (?, 'Reto sin revisar R-608', false)", id);
        jdbc.update("INSERT INTO problem_source(problem_id,fingerprint,metadata) VALUES (?,?,'{}'::jsonb)",
                id, fingerprint(id));
    }

    private UUID observation(int problemId, String decision, String category, String status,
                             String concept, String reviewedSource, String classificationSourceVersion,
                             String classificationVersion, OffsetDateTime finishedAt) {
        UUID sessionId = UUID.randomUUID();
        // Testigo oficial AC genuino (E): una INCLUDED sin testigo válido ya
        // no supera la validación de exportación/restauración.
        var officialId = UUID.randomUUID();
        var witnessRevision = UUID.randomUUID();
        jdbc.update("INSERT INTO revision(id,problem_id,code,name,kind,language) "
                + "VALUES (?,?, 'class Solution {}','Testigo','RUN','JAVA')", witnessRevision, problemId);
        jdbc.update("INSERT INTO official_result(id,problem_id,revision_id,verdict,submitted_on,reference) "
                + "VALUES (?, ?, ?, 'AC', ?, 'ref-testigo')", officialId, problemId, witnessRevision,
                finishedAt.toLocalDate());
        String evidence = "[{\"officialId\":\"" + officialId + "\",\"outcome\":\"AC\"}]";
        jdbc.update("""
                INSERT INTO practice_session(id,problem_id,revision_id,goal,minutes,review,reflection,autonomous,started_at,finished_at)
                VALUES (?,?,?,'',25,false,'reflexión sintética',true,?,?)
                """, sessionId, problemId, witnessRevision, finishedAt.minusHours(1), finishedAt);
        jdbc.update("""
                INSERT INTO learning_observation(session_id,problem_id,revision_id,started_at,finished_at,is_review,
                    reflection_length,concept,classification_status,classification_source_version,
                    classification_version,reviewed_source,policy_version,decision,category,reasons,evidence)
                VALUES (?,?,?,?,?,false,10,?,?,?,?,?, 'oportunidades-v1',?,?,'["ok"]'::jsonb,CAST(? AS jsonb))
                """, sessionId, problemId, witnessRevision, finishedAt.minusHours(1), finishedAt, concept, status,
                classificationSourceVersion, classificationVersion, reviewedSource, decision, category, evidence);
        return sessionId;
    }

    /**
     * Versión REAL de la clasificación revisada vigente del problema: la
     * misma que calcula {@code Catalog} (hash del JSON de clasificación,
     * nivel incluido). Solo con esta huella puede derivarse un ancla si
     * la clasificación congelada está presente (corrección R-608).
     */
    private String realClassificationVersion(int problemId) {
        var reviewed = catalog.reviewedLevel(problemId);
        assertThat(reviewed).isNotNull();
        return reviewed.version();
    }

    private void changeReviewedLevel(int problemId, int level) {
        jdbc.update("UPDATE problem SET pedagogy=jsonb_set(pedagogy,'{level}',?::jsonb) WHERE id=?",
                level + "", problemId);
    }

    /** Observación candidata anclable: INCLUDED resuelta con las huellas reales del problema. */
    private UUID anchoredObservation(int problemId, String source, OffsetDateTime finishedAt) {
        return observation(problemId, "INCLUDED", "AUTONOMOUS_SOLVED", "REVIEWED", "Bucles",
                source, source, realClassificationVersion(problemId), finishedAt);
    }

    /** Observación con ventana y testigo explícitos (solapes y attemptId compartido). */
    private UUID timedObservation(int problemId, String decision, String category, String status,
                                  String concept, String reviewedSource, String classificationSourceVersion,
                                  String classificationVersion, OffsetDateTime startedAt,
                                  OffsetDateTime finishedAt, String attemptId) {
        UUID sessionId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO practice_session(id,problem_id,goal,minutes,review,reflection,autonomous,started_at,finished_at)
                VALUES (?,?,'',25,false,'reflexión sintética',true,?,?)
                """, sessionId, problemId, startedAt, finishedAt);
        String evidence = attemptId == null ? "[]"
                : "[{\"executionId\":\"" + UUID.randomUUID() + "\",\"attemptId\":\"" + attemptId
                        + "\",\"testId\":\"" + UUID.randomUUID() + "\",\"outcome\":\"MATCH\"}]";
        jdbc.update("""
                INSERT INTO learning_observation(session_id,problem_id,started_at,finished_at,is_review,
                    reflection_length,concept,classification_status,classification_source_version,
                    classification_version,reviewed_source,policy_version,decision,category,reasons,evidence)
                VALUES (?,?,?, ?,false,10,?,?,?,?,?, 'oportunidades-v1',?,?,'["ok"]'::jsonb,CAST(? AS jsonb))
                """, sessionId, problemId, startedAt, finishedAt, concept, status,
                classificationSourceVersion, classificationVersion, reviewedSource, decision, category, evidence);
        return sessionId;
    }

    private void materialize() {
        dbWrapper.replace(null, () -> {
            shadow.rebuildAfterRestore();
            return null;
        });
    }

    private void seedLegacySnapshot(UUID sessionId, OffsetDateTime finishedAt) {
        jdbc.update("""
                INSERT INTO elo_shadow_snapshot(policy_version,rating,applied,last_finished_at,last_session_id,params)
                VALUES ('elo-v1',999,1,?,?,'{}'::jsonb)
                """, finishedAt, sessionId);
    }

    /** Oráculo independiente: fórmula clásica literal sobre los eventos aplicados. */
    private double expectedRating(List<double[]> appliedDifficultyScore) {
        double rating = 1200.0;
        for (double[] event : appliedDifficultyScore) {
            double e = 1.0 / (1.0 + Math.pow(10.0, (event[0] - rating) / 400.0));
            rating = rating + 32.0 * (event[1] - e);
        }
        return rating;
    }

    @Test
    void onlyFirstEligibleOpportunityPerProblemUpdatesWithExactCounts() throws Exception {
        String source1 = reviewedProblem(608001, 3); // D=1200
        String source2 = reviewedProblem(608002, 2); // D=1000
        problemWithoutReviewedLevel(608003);

        // Se insertan desordenadas a propósito: manda (finished_at, session_id).
        var p2applied = anchoredObservation(608002, source2, BASE.plusDays(4));
        var p1applied = anchoredObservation(608001, source1, BASE);
        observation(608001, "INCLUDED", "ASSISTED_SOLVED", "REVIEWED", "Bucles",
                source1, source1, realClassificationVersion(608001), BASE.plusDays(1)); // posterior ignorada
        observation(608001, "INCLUDED", "REVIEW", "REVIEWED", "Bucles",
                source1, source1, realClassificationVersion(608001), BASE.plusDays(2)); // repaso: nunca actualiza
        observation(608001, "EXCLUDED", "INSUFFICIENT_EVIDENCE", "NONE", null,
                null, null, null, BASE.plusDays(3)); // EXCLUDED: nunca (sin negativos v1)
        observation(608003, "INCLUDED", "AUTONOMOUS_SOLVED", "REVIEWED", "Bucles",
                fingerprint(699999), fingerprint(699999), "hash-ajeno", BASE.plusDays(5)); // sin ancla
        observation(608003, "INCLUDED", "AUTONOMOUS_SOLVED", "REVIEWED", "Bucles",
                fingerprint(699999), fingerprint(699999), "hash-ajeno", BASE.plusDays(6)); // posterior
        observation(608002, "INCLUDED", "REVIEW", "REVIEWED", "Bucles",
                source2, source2, realClassificationVersion(608002), BASE.plusDays(7)); // repaso: nunca actualiza

        materialize();
        var report = shadow.shadow();

        assertThat(report.mode()).isEqualTo("shadow");
        assertThat(report.calibrated()).isFalse();
        assertThat(report.policyVersion()).isEqualTo("elo-v1");
        assertThat(report.params()).isEqualTo(Elo.INITIAL_V1);
        assertThat(report.counts().applied()).isEqualTo(2);
        assertThat(report.counts().posteriorIgnored()).isEqualTo(2);
        assertThat(report.counts().reviewIgnored()).isEqualTo(2);
        assertThat(report.counts().withoutAnchor()).isEqualTo(1);
        assertThat(report.counts().excluded()).isEqualTo(1);
        assertThat(report.totalProblems()).isEqualTo(2);
        assertThat(report.truncated()).isFalse();

        double afterFirst = expectedRating(List.of(new double[] {1200.0, 1}));
        assertThat(afterFirst).isEqualTo(1216.0);
        double expectedFinal = expectedRating(List.of(new double[] {1200.0, 1}, new double[] {1000.0, 1}));
        assertThat(report.rating()).isCloseTo(expectedFinal, offset(1e-9));

        // Por problema aplicado, en orden de aplicación.
        assertThat(report.problems()).hasSize(2);
        var first = report.problems().get(0);
        assertThat(first.problemId()).isEqualTo(608001);
        assertThat(first.level()).isEqualTo(3);
        assertThat(first.difficulty()).isEqualTo(1200.0);
        assertThat(first.expected()).isEqualTo(0.5);
        assertThat(first.score()).isEqualTo(1);
        assertThat(first.inHypothesisBand()).isFalse();
        assertThat(first.sessionId()).isEqualTo(p1applied);
        assertThat(first.reviewedSource()).isEqualTo(source1);

        var second = report.problems().get(1);
        double expectedSecond = 1.0 / (1.0 + Math.pow(10.0, (1000.0 - 1216.0) / 400.0));
        assertThat(second.problemId()).isEqualTo(608002);
        assertThat(second.level()).isEqualTo(2);
        assertThat(second.difficulty()).isEqualTo(1000.0);
        assertThat(second.expected()).isCloseTo(expectedSecond, offset(1e-12));
        assertThat(second.score()).isEqualTo(1);
        assertThat(second.inHypothesisBand()).isTrue();
        assertThat(second.sessionId()).isEqualTo(p2applied);

        // Banda hipótesis 0.60–0.80: soporte = 1 de 2 aplicadas (solo la segunda).
        assertThat(report.bandSupport()).isEqualTo(1);

        assertThat(second.finishedAt().toInstant()).isEqualTo(BASE.plusDays(4).toInstant());
        assertThat(report.params().k()).isEqualTo(32.0);
        assertThat(report.params().initialRating()).isEqualTo(1200.0);
        assertThat(report.params().difficultyForLevel(3)).isEqualTo(1200.0);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM elo_shadow_snapshot", Integer.class)).isZero();

        // Anclas congeladas solo para los problemas aplicados; sin fila fantasma
        // para el problema sin ancla.
        assertThat(jdbc.queryForObject(
                "SELECT level FROM elo_anchor WHERE problem_id=608001 AND policy_version='elo-v1'",
                Integer.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject(
                "SELECT difficulty FROM elo_anchor WHERE problem_id=608002 AND policy_version='elo-v1'",
                Double.class)).isEqualTo(1000.0);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM elo_anchor WHERE problem_id=608003", Integer.class)).isZero();
    }

    @Test
    void frozenAnchorSurvivesReviewedLevelChange() {
        String source = reviewedProblem(608011, 2); // D=1000 en el primer uso
        anchoredObservation(608011, source, BASE);

        materialize();
        var before = shadow.shadow();
        double ratingBefore = before.rating();
        assertThat(before.problems().getFirst().difficulty()).isEqualTo(1000.0);

        // Nueva revisión con otro nivel bajo la misma fuente: el historial
        // Elo ya fijado no se reescribe (replay usa el ancla congelada).
        changeReviewedLevel(608011, 5);

        var after = shadow.shadow();
        assertThat(after.rating()).isEqualTo(ratingBefore);
        assertThat(after.problems().getFirst().level()).isEqualTo(2);
        assertThat(after.problems().getFirst().difficulty()).isEqualTo(1000.0);
        assertThat(jdbc.queryForObject(
                "SELECT level FROM elo_anchor WHERE problem_id=608011", Integer.class)).isEqualTo(2);
    }

    @Test
    void levelChangeBeforeFirstUseIsWithoutAnchorAndCreatesNoAnchor() {
        String source = reviewedProblem(608012, 2);
        anchoredObservation(608012, source, BASE);
        // Todavía no ha habido ninguna lectura sombra: no existe ancla.
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM elo_anchor WHERE problem_id=608012", Integer.class)).isZero();

        // Solo cambia el nivel (misma huella de enunciado/fuente): la
        // classification_version congelada (nivel 2) ya no coincide con la
        // vigente (nivel 5), así que no se deriva el nivel actual.
        changeReviewedLevel(608012, 5);
        assertThat(catalog.reviewedLevel(608012).level()).isEqualTo(5);

        var report = shadow.shadow();
        assertThat(report.rating()).isEqualTo(1200.0);
        assertThat(report.counts().applied()).isZero();
        assertThat(report.counts().withoutAnchor()).isEqualTo(1);
        assertThat(report.problems()).isEmpty();
        // Sin fila de ancla con el nivel nuevo ni snapshot fantasma.
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM elo_anchor WHERE problem_id=608012", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM elo_shadow_snapshot", Integer.class)).isZero();
    }

    @Test
    void restoreWithLevelOnlyChangeLeavesHistoricalOpportunityWithoutAnchor() throws Exception {
        String source = reviewedProblem(608013, 2);
        anchoredObservation(608013, source, BASE);
        // Dato histórico sin materialización: no hay ancla que sobreviva al cambio.
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM elo_anchor WHERE problem_id=608013", Integer.class)).isZero();

        // Solo cambia el nivel bajo la misma huella de fuente; la copia
        // ya contiene la clasificación nueva, la observación la antigua.
        changeReviewedLevel(608013, 5);
        var copy = backup.export();
        assertThat(copy.path("version").asInt()).isEqualTo(3);

        var generation = jdbc.queryForObject("SELECT generation FROM workspace", UUID.class);
        var empty = backup.delete(generation, "BORRAR");
        backup.restore(empty.generation(), copy);
        assertThat(catalog.reviewedLevel(608013).level()).isEqualTo(5);

        // Fallo cerrado tras restaurar: la oportunidad histórica queda
        // «sin ancla», nunca reaplica con la D del nivel nuevo.
        var report = shadow.shadow();
        assertThat(report.rating()).isEqualTo(1200.0);
        assertThat(report.counts().applied()).isZero();
        assertThat(report.counts().withoutAnchor()).isEqualTo(1);
        assertThat(report.problems()).isEmpty();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM elo_anchor WHERE problem_id=608013", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM elo_shadow_snapshot", Integer.class)).isZero();
    }

    @Test
    void problemWithoutReviewedAnchorIsCountedWithoutGhostRows() {
        problemWithoutReviewedLevel(608021);
        // Ni siquiera una observación REVIEWED artesanal inventa dificultad:
        // no hay clasificación revisada vigente que corresponda a su huella.
        observation(608021, "INCLUDED", "AUTONOMOUS_SOLVED", "REVIEWED", "Bucles",
                fingerprint(608021), fingerprint(608021), "hash-x", BASE);
        // Una provisional vigente tampoco ancla nunca.
        jdbc.update("""
                UPDATE problem SET catalog_topics=?::jsonb WHERE id=608021
                """, "{\"estimate\":{\"level\":4,\"concepts\":[\"Bucles\"]},\"concepts\":[],\"categories\":[]}");

        var report = shadow.shadow();
        assertThat(report.rating()).isEqualTo(1200.0);
        assertThat(report.counts().applied()).isZero();
        assertThat(report.counts().withoutAnchor()).isEqualTo(1);
        assertThat(report.problems()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM elo_anchor", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM elo_shadow_snapshot", Integer.class)).isZero();
    }

    @Test
    void reviewAndExcludedOnlyLeaveInitialRatingAndNoSnapshot() {
        String source = reviewedProblem(608031, 4);
        observation(608031, "INCLUDED", "REVIEW", "REVIEWED", "Bucles",
                source, source, realClassificationVersion(608031), BASE);
        observation(608031, "EXCLUDED", "INSUFFICIENT_EVIDENCE", "PROVISIONAL", null,
                null, null, null, BASE.plusDays(1));

        var report = shadow.shadow();
        assertThat(report.rating()).isEqualTo(1200.0);
        assertThat(report.counts().applied()).isZero();
        assertThat(report.counts().reviewIgnored()).isEqualTo(1);
        assertThat(report.counts().excluded()).isEqualTo(1);
        assertThat(report.computedAt()).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM elo_shadow_snapshot", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM elo_anchor", Integer.class)).isZero();
    }

    @Test
    void noEvidenceIgnoresLegacySnapshotWithoutWritingOrDeletingIt() {
        String source = reviewedProblem(608041, 1);
        UUID session = anchoredObservation(608041, source, BASE);
        seedLegacySnapshot(session, BASE);
        materialize();
        assertThat(shadow.shadow().counts().applied()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM elo_shadow_snapshot", Integer.class)).isOne();

        jdbc.update("DELETE FROM learning_observation");
        var report = shadow.shadow();
        assertThat(report.rating()).isEqualTo(1200.0);
        assertThat(report.counts().applied()).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM elo_shadow_snapshot", Integer.class)).isOne();
        materialize();
        assertThat(jdbc.queryForObject("SELECT rating FROM elo_shadow_snapshot", Double.class)).isEqualTo(999.0);
    }

    @Test
    void reconstructionAfterBackupV3RestoreIsIdentical() throws Exception {
        String source1 = reviewedProblem(608051, 2);
        String source2 = reviewedProblem(608052, 4);
        UUID first = anchoredObservation(608051, source1, BASE);
        anchoredObservation(608052, source2, BASE.plusDays(1));
        observation(608051, "INCLUDED", "REVIEW", "REVIEWED", "Bucles",
                source1, source1, realClassificationVersion(608051), BASE.plusDays(2));
        materialize();
        seedLegacySnapshot(first, BASE);
        var before = shadow.shadow();

        var exported = backup.export();
        // La exportación actual es v5 con anclas portables; este escenario
        // cubre la reconstrucción desde v3 (sin anclas en la copia).
        var copy = (com.fasterxml.jackson.databind.node.ObjectNode) exported.deepCopy();
        copy.put("version", 3);
        ((com.fasterxml.jackson.databind.node.ObjectNode) copy.path("tables")).remove("elo_anchor");
        ((com.fasterxml.jackson.databind.node.ObjectNode) copy.path("tables")).remove("adaptive_decision");
        ((com.fasterxml.jackson.databind.node.ObjectNode) copy.path("tables")).remove("adaptive_choice");
        assertThat(copy.path("version").asInt()).isEqualTo(3);
        assertThat(copy.path("tables").has("elo_anchor")).isFalse();
        assertThat(copy.path("tables").has("elo_shadow_snapshot")).isFalse();
        assertThat(copy.path("tables").path("learning_observation")).hasSize(3);

        var generation = jdbc.queryForObject("SELECT generation FROM workspace", UUID.class);
        var empty = backup.delete(generation, "BORRAR");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM elo_anchor", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM elo_shadow_snapshot", Integer.class)).isZero();
        backup.restore(empty.generation(), copy);

        // Se reconstruyen idénticos desde la pedagogía restaurada y la
        // reviewed_source congelada en cada observación.
        var after = shadow.shadow();
        assertThat(after.rating()).isEqualTo(before.rating());
        assertThat(after.counts()).isEqualTo(before.counts());
        assertThat(after.problems()).isEqualTo(before.problems());
        assertThat(after.bandSupport()).isEqualTo(before.bandSupport());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM elo_shadow_snapshot", Integer.class)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT level FROM elo_anchor WHERE problem_id=608051", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "SELECT difficulty FROM elo_anchor WHERE problem_id=608052", Double.class)).isEqualTo(1400.0);
    }

    @Test
    void listingIsBoundedAt200WithTotalAndTruncated() {
        int total = 201;
        for (int i = 0; i < total; i++) {
            int id = 608100 + i;
            String source = reviewedProblem(id, (i % 5) + 1);
            anchoredObservation(id, source, BASE.plusDays(i));
        }
        var report = shadow.shadow();
        assertThat(report.counts().applied()).isEqualTo(total);
        assertThat(report.totalProblems()).isEqualTo(total);
        assertThat(report.problems()).hasSize(200);
        assertThat(report.truncated()).isTrue();
        // El rating replaya las 201 aplicadas, no solo las listadas.
        var events = new java.util.ArrayList<double[]>();
        for (int i = 0; i < total; i++) {
            events.add(new double[] {800.0 + ((i % 5) + 1 - 1) * 200.0, 1});
        }
        assertThat(report.rating()).isCloseTo(expectedRating(events), offset(1e-9));
    }

    @Test
    void readsNeverInsertOrRewriteEloProjections() {
        String source = reviewedProblem(608062, 3);
        UUID session = anchoredObservation(608062, source, BASE);

        assertThat(shadow.shadow().rating()).isEqualTo(1216.0);
        assertThat(shadow.shadow().counts().applied()).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM elo_anchor", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM elo_shadow_snapshot", Integer.class)).isZero();

        materialize();
        seedLegacySnapshot(session, BASE);
        var anchorBefore = jdbc.queryForMap("SELECT xmin::text,ctid::text,created_at FROM elo_anchor");
        var snapshotBefore = jdbc.queryForMap("SELECT xmin::text,ctid::text,computed_at FROM elo_shadow_snapshot");
        assertThat(shadow.shadow().rating()).isEqualTo(1216.0);
        assertThat(shadow.shadow().counts().applied()).isOne();
        assertThat(jdbc.queryForMap("SELECT xmin::text,ctid::text,created_at FROM elo_anchor")).isEqualTo(anchorBefore);
        assertThat(jdbc.queryForMap("SELECT xmin::text,ctid::text,computed_at FROM elo_shadow_snapshot")).isEqualTo(snapshotBefore);
    }

    @Test
    void personalReviewWithNullSeedSourceStillUsesFrozenClassificationVersion() {
        int id = 608063;
        problemWithoutReviewedLevel(id);
        jdbc.update("""
                INSERT INTO study(problem_id,version,work,favorite,notes,private_statement,
                    classification,classification_source_version)
                VALUES (?,gen_random_uuid(),'NEW',false,'','',
                    '{"level":3,"concepts":["Bucles"]}'::jsonb,?)
                """, id, fingerprint(id));
        observation(id, "INCLUDED", "AUTONOMOUS_SOLVED", "REVIEWED", "Bucles",
                null, fingerprint(id), realClassificationVersion(id), BASE);

        var report = shadow.shadow();
        assertThat(report.rating()).isEqualTo(1216.0);
        assertThat(report.problems()).singleElement().satisfies(problem -> {
            assertThat(problem.level()).isEqualTo(3);
            assertThat(problem.reviewedSource()).isNull();
        });
    }

    @Test
    void earlierEvidenceChangesReplayWithoutOverwritingLaterFrozenAnchor() {
        String source = reviewedProblem(608064, 3);
        UUID later = anchoredObservation(608064, source, BASE.plusDays(2));
        materialize();
        var originalAnchor = jdbc.queryForMap("SELECT xmin::text,ctid::text,difficulty FROM elo_anchor");

        changeReviewedLevel(608064, 5);
        UUID earlier = anchoredObservation(608064, source, BASE);
        materialize();
        var report = shadow.shadow();
        assertThat(report.counts().applied()).isOne();
        assertThat(report.counts().posteriorIgnored()).isOne();
        assertThat(report.problems()).singleElement().satisfies(problem -> {
            assertThat(problem.sessionId()).isEqualTo(earlier).isNotEqualTo(later);
            assertThat(problem.level()).isEqualTo(5);
        });
        assertThat(report.rating()).isCloseTo(expectedRating(List.of(new double[]{1600.0, 1})), offset(1e-9));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM elo_shadow_snapshot", Integer.class)).isZero();
        assertThat(jdbc.queryForMap("SELECT xmin::text,ctid::text,difficulty FROM elo_anchor WHERE level=3"))
                .isEqualTo(originalAnchor);
    }

    @Test
    void overlappingSessionsSharingWitnessConsumeTheProblemOnlyOnce() {
        String source1 = reviewedProblem(608101, 3); // D=1200
        String source2 = reviewedProblem(608102, 3);
        String attempt = UUID.randomUUID().toString();
        // Mismo reto, sesiones solapadas y mismo attemptId: una sola oportunidad,
        // la segunda queda como posterior ignorada (trazabilidad en counts).
        var first = timedObservation(608101, "INCLUDED", "AUTONOMOUS_SOLVED", "REVIEWED", "Bucles",
                source1, source1, realClassificationVersion(608101),
                BASE.minusHours(2), BASE, attempt);
        timedObservation(608101, "INCLUDED", "AUTONOMOUS_SOLVED", "REVIEWED", "Bucles",
                source1, source1, realClassificationVersion(608101),
                BASE.minusHours(1), BASE.plusHours(1), attempt);
        // Grupo solapado cuyo representante es EXCLUDED: no aporta ni consume
        // una segunda ocasión; su elegible solapada es posterior ignorada.
        timedObservation(608102, "EXCLUDED", "INSUFFICIENT_EVIDENCE", "NONE", null,
                null, null, null, BASE.minusHours(2), BASE, null);
        timedObservation(608102, "INCLUDED", "AUTONOMOUS_SOLVED", "REVIEWED", "Bucles",
                source2, source2, realClassificationVersion(608102),
                BASE.minusHours(1), BASE.plusHours(1), null);

        var report = shadow.shadow();
        assertThat(report.counts().applied()).isEqualTo(1);
        assertThat(report.counts().posteriorIgnored()).isEqualTo(2);
        assertThat(report.counts().withoutAnchor()).isZero();
        assertThat(report.counts().excluded()).isEqualTo(1);
        assertThat(report.rating()).isEqualTo(1216.0);
        assertThat(report.problems()).singleElement().satisfies(p -> {
            assertThat(p.problemId()).isEqualTo(608101);
            assertThat(p.sessionId()).isEqualTo(first);
        });
    }

    @Test
    void endpointReturnsShadowReportOverHttp() throws Exception {
        String source = reviewedProblem(608061, 3);
        anchoredObservation(608061, source, BASE);

        Practice practice = new Practice(dbWrapper);
        Learning learning = new Learning(dbWrapper, catalog, practice);
        var api = new WorkspaceApi(catalog, practice, null, null, learning, null,
                new Backup(dbWrapper, learning), null, null, null, new BktShadow(dbWrapper), null, shadow,
                new FsrsShadow(dbWrapper), null, null);
        var mvc = MockMvcBuilders.standaloneSetup(api).build();

        mvc.perform(get("/api/v1/learning/elo/shadow"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("shadow"))
                .andExpect(jsonPath("$.calibrated").value(false))
                .andExpect(jsonPath("$.policyVersion").value("elo-v1"))
                .andExpect(jsonPath("$.params.k").value(32.0))
                .andExpect(jsonPath("$.params.initialRating").value(1200.0))
                .andExpect(jsonPath("$.counts.applied").value(1))
                .andExpect(jsonPath("$.problems[0].problemId").value(608061))
                .andExpect(jsonPath("$.problems[0].level").value(3))
                .andExpect(jsonPath("$.problems[0].difficulty").value(1200.0))
                .andExpect(jsonPath("$.problems[0].score").value(1));
    }
}
