package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.offset;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.LocalDate;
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
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Persistencia y lectura en sombra del prototipo FSRS (R-605) sobre
 * PostgreSQL 17 real: replay desde sesiones de repaso valoradas, snapshot
 * reconstruible fuera de la copia v3, fallback sin valoraciones y endpoint
 * de solo lectura. Reloj controlado: {@code computedAt} fijo en tests.
 */
@Testcontainers
class FsrsShadowTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static JdbcTemplate jdbc;
    private static Db dbWrapper;
    private static FsrsShadow shadow;
    private static Backup backup;
    private static Practice practice;
    private static Catalog catalog;
    private static Learning learning;

    private static final OffsetDateTime BASE = OffsetDateTime.parse("2026-01-01T10:00:00Z");
    private static final OffsetDateTime COMPUTED_AT = OffsetDateTime.parse("2026-02-15T12:00:00Z");

    @BeforeAll
    static void setupDatabase() {
        postgres.start();
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        var json = new ObjectMapper();
        var transactionTemplate = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        org.flywaydb.core.Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration").load().migrate();
        dbWrapper = new Db(jdbc, json, transactionTemplate);
        practice = new Practice(dbWrapper);
        catalog = new Catalog(dbWrapper, practice);
        learning = new Learning(dbWrapper, catalog, practice);
        backup = new Backup(dbWrapper, learning);
        shadow = new FsrsShadow(dbWrapper);
    }

    @AfterAll
    static void teardown() {
        if (postgres != null) postgres.stop();
    }

    @BeforeEach
    void cleanup() {
        jdbc.update("DELETE FROM fsrs_shadow_snapshot");
        jdbc.update("DELETE FROM learning_observation");
        jdbc.update("DELETE FROM practice_session");
        jdbc.update("DELETE FROM study");
        jdbc.update("DELETE FROM problem_source");
        jdbc.update("DELETE FROM problem");
        jdbc.update("UPDATE workspace SET settings='{}'::jsonb");
    }

    private void problem(int id) {
        jdbc.update("INSERT INTO problem(id,title,personal_only) VALUES (?, 'Reto sintético R-605', false)", id);
    }

    private void studyReviewAt(int problemId, LocalDate reviewAt) {
        jdbc.update("""
                INSERT INTO study(problem_id,version,work,favorite,notes,review_at,private_statement)
                VALUES (?,gen_random_uuid(),'REVIEW',false,'',?,'')
                """, problemId, reviewAt);
    }

    /** Siembra una sesión cerrada; rating=null es un cierre sin valoración. */
    private UUID session(int problemId, OffsetDateTime finishedAt, UUID sessionId,
                         boolean review, String rating) {
        jdbc.update("""
                INSERT INTO practice_session(id,problem_id,goal,minutes,review,reflection,autonomous,
                    started_at,finished_at,review_rating)
                VALUES (?,?,'',25,?,'reflexión sintética',true,?,?,?)
                """, sessionId, problemId, review, finishedAt.minusHours(1), finishedAt, rating);
        return sessionId;
    }

    private UUID rated(int problemId, OffsetDateTime finishedAt, String rating) {
        return session(problemId, finishedAt, UUID.randomUUID(), true, rating);
    }

    @Test
    void knownChainMatchesOraclePersistsSnapshotAndDoesNotWriteReviewAt() throws Exception {
        problem(605201);
        studyReviewAt(605201, LocalDate.of(2026, 2, 10));
        rated(605201, BASE, "GOOD");
        // Un repaso cerrado sin valoración entre medias no cuenta ni se convierte.
        session(605201, BASE.plusDays(5), UUID.randomUUID(), true, null);
        rated(605201, BASE.plusDays(10), "GOOD");
        var last = rated(605201, BASE.plusDays(30), "GOOD");

        var state = shadow.recompute(605201, COMPUTED_AT);
        // Literales del oráculo independiente (ver FsrsShadowReplayTest).
        assertThat(state.status()).isEqualTo(FsrsShadow.STATUS_CON_PROPUESTA);
        assertThat(state.ratingCount()).isEqualTo(3);
        assertThat(state.stability()).isCloseTo(31.52660748712204, offset(31.52660748712204 * 1e-9));
        assertThat(state.difficulty()).isCloseTo(3.4650395775094553, offset(1e-9));
        assertThat(state.stabilityFast()).isCloseTo(598.6594126369916, offset(598.6594126369916 * 1e-9));
        assertThat(state.proposedIntervalDays()).isEqualTo(96L);
        assertThat(state.proposedReviewAt()).isEqualTo(LocalDate.of(2026, 5, 7));
        assertThat(state.reviewAt()).isEqualTo(LocalDate.of(2026, 2, 10));
        assertThat(state.deltaDays()).isEqualTo(86L);
        assertThat(state.lastRatedSessionId()).isEqualTo(last);
        assertThat(state.lastRating()).isEqualTo("GOOD");
        assertThat(state.computedAt().toInstant()).isEqualTo(COMPUTED_AT.toInstant());

        // Snapshot persistido por (problema, política), derivado y reconstruible.
        var row = jdbc.queryForMap("""
                SELECT stability,difficulty,stability_fast,rating_count,last_session_id,last_rating,
                    desired_retention,computed_at,params FROM fsrs_shadow_snapshot
                WHERE problem_id=605201 AND policy_version='fsrs-v1'
                """);
        assertThat(((Number) row.get("stability")).doubleValue())
                .isCloseTo(31.52660748712204, offset(1e-9));
        assertThat(((Number) row.get("rating_count")).intValue()).isEqualTo(3);
        assertThat(row.get("last_session_id")).isEqualTo(last);
        assertThat(row.get("last_rating")).isEqualTo("GOOD");
        assertThat(((Number) row.get("desired_retention")).doubleValue()).isEqualTo(0.90);
        assertThat(((java.sql.Timestamp) row.get("computed_at")).toInstant())
                .isEqualTo(COMPUTED_AT.toInstant());
        var params = new ObjectMapper().readTree(row.get("params").toString());
        assertThat(params.path("desiredRetention").asDouble()).isEqualTo(0.90);
        assertThat(params.path("parameters")).hasSize(34);
        assertThat(params.path("parameters").get(3).asDouble()).isEqualTo(11.7841);

        // Jamás escribe la programación vigente.
        assertThat(jdbc.queryForObject("SELECT review_at FROM study WHERE problem_id=605201",
                LocalDate.class)).isEqualTo(LocalDate.of(2026, 2, 10));

        // Informe sombra: marca explícita, sin calibrar, parámetros versionados.
        var report = shadow.shadow(605201, COMPUTED_AT);
        assertThat(report.mode()).isEqualTo("shadow");
        assertThat(report.calibrated()).isFalse();
        assertThat(report.policyVersion()).isEqualTo("fsrs-v1");
        assertThat(report.params().desiredRetention()).isEqualTo(0.90);
        assertThat(report.params().parameters()).hasSize(34);
        assertThat(report.problems()).singleElement().isEqualTo(state);
        assertThat(report.totalProblems()).isEqualTo(1);
        assertThat(report.truncated()).isFalse();
        assertThat(report.computedAt().toInstant()).isEqualTo(COMPUTED_AT.toInstant());

        jdbc.update("DELETE FROM practice_session WHERE problem_id=605201");
        assertThat(shadow.shadow(null, COMPUTED_AT).problems()).isEmpty();
        assertThat(shadow.shadow(605201, COMPUTED_AT).problems()).singleElement()
                .satisfies(unrated -> assertThat(unrated.ratingCount()).isZero());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM fsrs_shadow_snapshot WHERE problem_id=605201",
                Integer.class)).isOne();
    }

    @Test
    void partialRatingsSkipUnratedSessionsWithoutConvertingThem() {
        problem(605202);
        rated(605202, BASE, "GOOD");
        session(605202, BASE.plusDays(5), UUID.randomUUID(), true, null);
        session(605202, BASE.plusDays(6), UUID.randomUUID(), false, null);
        rated(605202, BASE.plusDays(10), "HARD");

        var state = shadow.recompute(605202, COMPUTED_AT);
        // Cadena valorada GOOD -> HARD a 10 días (oráculo Python; la sesión sin
        // rating no acorta el intervalo transcurrido entre cierres valorados).
        assertThat(state.ratingCount()).isEqualTo(2);
        assertThat(state.stability()).isCloseTo(9.893250587469248, offset(1e-8));
        assertThat(state.difficulty()).isCloseTo(6.116977809835307, offset(1e-9));
        assertThat(state.stabilityFast()).isCloseTo(120.35738728934099, offset(1e-7));
        assertThat(state.proposedIntervalDays()).isEqualTo(10L);
        assertThat(state.proposedReviewAt()).isEqualTo(LocalDate.of(2026, 1, 21));
        assertThat(state.lastRating()).isEqualTo("HARD");
        // Sin study previa no hay reviewAt ni delta inventados.
        assertThat(state.reviewAt()).isNull();
        assertThat(state.deltaDays()).isNull();
    }

    @Test
    void noRatingsHasNoProposalAndPersistsNoGhostRow() {
        problem(605203);
        studyReviewAt(605203, LocalDate.of(2026, 3, 1));
        session(605203, BASE, UUID.randomUUID(), true, null);
        session(605203, BASE.plusDays(2), UUID.randomUUID(), false, null);

        var state = shadow.recompute(605203, COMPUTED_AT);
        assertThat(state.status()).isEqualTo(FsrsShadow.STATUS_SIN_VALORACIONES);
        assertThat(state.ratingCount()).isZero();
        assertThat(state.proposedReviewAt()).isNull();
        assertThat(state.proposedIntervalDays()).isNull();
        assertThat(state.stability()).isNull();
        assertThat(state.reviewAt()).isEqualTo(LocalDate.of(2026, 3, 1));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM fsrs_shadow_snapshot WHERE problem_id=605203",
                Integer.class)).isZero();
        // El listado sin problema solo incluye problemas con valoraciones o snapshot.
        assertThat(shadow.shadow(null, COMPUTED_AT).problems())
                .extracting(FsrsShadow.ProblemShadow::problemId).doesNotContain(605203);

        // Un snapshot previo se borra cuando dejan de existir valoraciones.
        rated(605203, BASE.plusDays(4), "GOOD");
        assertThat(shadow.recompute(605203, COMPUTED_AT).ratingCount()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM fsrs_shadow_snapshot WHERE problem_id=605203",
                Integer.class)).isOne();
        jdbc.update("UPDATE practice_session SET review_rating=NULL WHERE problem_id=605203");
        var cleared = shadow.recompute(605203, COMPUTED_AT);
        assertThat(cleared.status()).isEqualTo(FsrsShadow.STATUS_SIN_VALORACIONES);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM fsrs_shadow_snapshot WHERE problem_id=605203",
                Integer.class)).isZero();
    }

    @Test
    void sameInstantRatingsReplayInIdOrderWithZeroElapsed() {
        problem(605204);
        var firstById = UUID.fromString("00000000-0000-0000-0000-000000000001");
        var secondById = UUID.fromString("00000000-0000-0000-0000-000000000002");
        // Inserción en orden inverso al determinista (finished_at ASC, id ASC).
        session(605204, BASE, secondById, true, "AGAIN");
        session(605204, BASE, firstById, true, "GOOD");

        var state = shadow.recompute(605204, COMPUTED_AT);
        assertThat(state.ratingCount()).isEqualTo(2);
        assertThat(state.lastRatedSessionId()).isEqualTo(secondById);
        assertThat(state.lastRating()).isEqualTo("AGAIN");
        assertThat(state.stability()).isCloseTo(1.124891043008348, offset(1e-9));
        assertThat(state.difficulty()).isCloseTo(9.260038704573313, offset(1e-9));
        assertThat(state.stabilityFast()).isCloseTo(0.06263636019430652, offset(1e-11));
        assertThat(state.proposedReviewAt()).isEqualTo(LocalDate.of(2026, 1, 2));
    }

    @Test
    void boundedStateSnapshotRejectsNonFiniteValues() {
        problem(605205);
        rated(605205, BASE, "EASY");
        // La tabla rechaza estados no finitos o fuera de rango (guarda de BD,
        // segunda línea tras la guarda del servicio).
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO fsrs_shadow_snapshot(problem_id,policy_version,stability,difficulty,
                    stability_fast,rating_count,last_rated_at,last_session_id,last_rating,
                    desired_retention,params,computed_at)
                VALUES (605205,'fsrs-v1','Infinity'::double precision,5,8,1,now(),gen_random_uuid(),
                    'EASY',0.9,'{}'::jsonb,?)
                """, COMPUTED_AT)).isInstanceOf(RuntimeException.class);
    }

    @Test
    void recomputeAfterDeletingSnapshotIsIdentical() {
        problem(605206);
        rated(605206, BASE, "GOOD");
        rated(605206, BASE.plusDays(10), "EASY");
        var before = shadow.recompute(605206, COMPUTED_AT);
        jdbc.update("DELETE FROM fsrs_shadow_snapshot");
        // La lectura recalcula antes de responder: el snapshot nunca es la verdad.
        assertThat(shadow.recompute(605206, COMPUTED_AT)).isEqualTo(before);
    }

    @Test
    void reconstructionAfterBackupV3RestoreIsIdentical() throws Exception {
        problem(605207);
        studyReviewAt(605207, LocalDate.of(2026, 2, 10));
        rated(605207, BASE, "GOOD");
        session(605207, BASE.plusDays(3), UUID.randomUUID(), true, null);
        rated(605207, BASE.plusDays(10), "GOOD");
        var before = shadow.recompute(605207, COMPUTED_AT);

        var copy = backup.export();
        assertThat(copy.path("version").asInt()).isEqualTo(3);
        // La proyección FSRS no entra en la copia v3; practice_session sí (con rating).
        assertThat(copy.path("tables").has("fsrs_shadow_snapshot")).isFalse();
        assertThat(copy.path("tables").path("practice_session")).hasSize(3);

        var generation = jdbc.queryForObject("SELECT generation FROM workspace", UUID.class);
        var empty = backup.delete(generation, "BORRAR");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM fsrs_shadow_snapshot", Integer.class)).isZero();
        backup.restore(empty.generation(), copy);

        var after = shadow.recompute(605207, COMPUTED_AT);
        assertThat(after.stability()).isEqualTo(before.stability());
        assertThat(after.difficulty()).isEqualTo(before.difficulty());
        assertThat(after.stabilityFast()).isEqualTo(before.stabilityFast());
        assertThat(after.ratingCount()).isEqualTo(before.ratingCount());
        assertThat(after.proposedReviewAt()).isEqualTo(before.proposedReviewAt());
        assertThat(after.reviewAt()).isEqualTo(before.reviewAt());
        assertThat(after.lastRatedSessionId()).isEqualTo(before.lastRatedSessionId());
        assertThat(jdbc.queryForObject("SELECT review_at FROM study WHERE problem_id=605207",
                LocalDate.class)).isEqualTo(LocalDate.of(2026, 2, 10));
    }

    @Test
    void listingIsBoundedAt200WithTotalAndTruncated() {
        // I2: el límite 200 y el total cuentan solo valoraciones antes del
        // corte; el fixture siembra todas antes de COMPUTED_AT.
        int total = 201;
        for (int i = 0; i < total; i++) {
            int id = 605300 + i;
            problem(id);
            rated(id, BASE.plusMinutes(i), "GOOD");
        }
        var report = shadow.shadow(null, COMPUTED_AT);
        assertThat(report.totalProblems()).isEqualTo(total);
        assertThat(report.problems()).hasSize(200);
        assertThat(report.truncated()).isTrue();
        assertThat(report.problems()).extracting(FsrsShadow.ProblemShadow::problemId)
                .containsExactlyElementsOf(
                        java.util.stream.IntStream.range(605300, 605300 + 200).boxed().toList());
    }

    @Test
    void listingUniverseIsFilteredByCutBeforeCounting() {
        // I2: el universo sin problema se filtra por el corte estricto
        // (finished_at < computedAt) antes de contar y limitar: un reto
        // valorado solo tras el corte, o exactamente en el corte, no se lista
        // ni cuenta, aunque su replay individual sea SIN_VALORACIONES.
        problem(605501);
        rated(605501, COMPUTED_AT.plusDays(1), "GOOD");
        problem(605502);
        rated(605502, COMPUTED_AT, "GOOD");
        problem(605503);
        rated(605503, BASE, "GOOD");

        var report = shadow.shadow(null, COMPUTED_AT);

        assertThat(report.totalProblems()).isEqualTo(1);
        assertThat(report.truncated()).isFalse();
        assertThat(report.problems()).extracting(FsrsShadow.ProblemShadow::problemId)
                .containsExactly(605503);
        // El estado individual sigue siendo honesto (sin propuesta inventada).
        assertThat(shadow.shadow(605501, COMPUTED_AT).problems()).singleElement()
                .satisfies(p -> assertThat(p.status()).isEqualTo(FsrsShadow.STATUS_SIN_VALORACIONES));
        assertThat(shadow.shadow(605502, COMPUTED_AT).problems()).singleElement()
                .satisfies(p -> assertThat(p.status()).isEqualTo(FsrsShadow.STATUS_SIN_VALORACIONES));
    }

    @Test
    void endpointReturnsShadowReportAndHonestStatusesOverHttp() throws Exception {
        problem(605401);
        studyReviewAt(605401, LocalDate.of(2026, 2, 10));
        rated(605401, BASE, "GOOD");
        rated(605401, BASE.plusDays(10), "GOOD");
        rated(605401, BASE.plusDays(30), "GOOD");
        problem(605402);
        session(605402, BASE, UUID.randomUUID(), true, null);

        var api = new WorkspaceApi(catalog, practice, null, null, learning, null,
                backup, null, null, null, new BktShadow(dbWrapper),
                null, new EloShadow(dbWrapper, catalog), shadow, null, null);
        // El standalone no trae el JavaTimeModule de la app real: se registra el
        // mismo formato ISO para las fechas (LocalDate) que emite Spring Boot.
        var jsonMapper = new ObjectMapper().registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        var mvc = MockMvcBuilders.standaloneSetup(api).setControllerAdvice(new ApiErrors())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(jsonMapper)).build();

        mvc.perform(get("/api/v1/learning/fsrs/shadow").param("problemId", "605401"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("shadow"))
                .andExpect(jsonPath("$.calibrated").value(false))
                .andExpect(jsonPath("$.policyVersion").value("fsrs-v1"))
                .andExpect(jsonPath("$.params.desiredRetention").value(0.90))
                .andExpect(jsonPath("$.params.parameters[3]").value(11.7841))
                .andExpect(jsonPath("$.computedAt").exists())
                .andExpect(jsonPath("$.totalProblems").value(1))
                .andExpect(jsonPath("$.problems[0].problemId").value(605401))
                .andExpect(jsonPath("$.problems[0].status").value("CON_PROPUESTA"))
                .andExpect(jsonPath("$.problems[0].ratingCount").value(3))
                .andExpect(jsonPath("$.problems[0].proposedReviewAt").value("2026-05-07"))
                .andExpect(jsonPath("$.problems[0].proposedIntervalDays").value(96))
                .andExpect(jsonPath("$.problems[0].reviewAt").value("2026-02-10"))
                .andExpect(jsonPath("$.problems[0].deltaDays").value(86));

        // Sin valoraciones: fallback honesto, sin fecha inventada.
        mvc.perform(get("/api/v1/learning/fsrs/shadow").param("problemId", "605402"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.problems[0].status").value("SIN_VALORACIONES"))
                .andExpect(jsonPath("$.problems[0].ratingCount").value(0))
                .andExpect(jsonPath("$.problems[0].proposedReviewAt").value(nullValue()));

        // Sin problema: lista acotada de los calculables.
        mvc.perform(get("/api/v1/learning/fsrs/shadow"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalProblems").value(1))
                .andExpect(jsonPath("$.truncated").value(false));

        // Patrón del proyecto: problema ausente 404, entrada mal formada 400.
        mvc.perform(get("/api/v1/learning/fsrs/shadow").param("problemId", "999999"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/learning/fsrs/shadow").param("problemId", "abc"))
                .andExpect(status().isBadRequest());

        // La lectura HTTP jamás escribe la programación vigente.
        assertThat(jdbc.queryForObject("SELECT review_at FROM study WHERE problem_id=605401",
                LocalDate.class)).isEqualTo(LocalDate.of(2026, 2, 10));
        assertThat(List.of(605401)).isNotEmpty();
    }
}
