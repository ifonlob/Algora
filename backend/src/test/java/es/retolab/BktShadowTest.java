package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
 * Persistencia y lectura en sombra del prototipo BKT (R-602) sobre PostgreSQL 17
 * real: elegibilidad desde learning_observation, snapshot reconstruible y
 * reconstrucción idéntica tras exportar/restaurar la copia v3 (la proyección
 * no entra en la copia).
 */
@Testcontainers
class BktShadowTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static JdbcTemplate jdbc;
    private static BktShadow shadow;
    private static Backup backup;

    private static final OffsetDateTime BASE = OffsetDateTime.parse("2026-01-01T10:00:00Z");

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
        Db dbWrapper = new Db(jdbc, json, transactionTemplate);
        Practice practice = new Practice(dbWrapper);
        Learning learning = new Learning(dbWrapper, new Catalog(dbWrapper, practice), practice);
        backup = new Backup(dbWrapper, learning);
        shadow = new BktShadow(dbWrapper);
    }

    @AfterAll
    static void teardown() {
        if (postgres != null) postgres.stop();
    }

    @BeforeEach
    void cleanup() {
        jdbc.update("DELETE FROM bkt_shadow_snapshot");
        jdbc.update("DELETE FROM official_result");
        jdbc.update("DELETE FROM learning_observation");
        jdbc.update("DELETE FROM practice_session");
        jdbc.update("DELETE FROM revision");
        jdbc.update("DELETE FROM problem");
        jdbc.update("UPDATE workspace SET settings='{}'::jsonb");
    }

    private void problem(int id) {
        jdbc.update("INSERT INTO problem(id,title,personal_only) VALUES (?, 'Reto sintético R-602', false)", id);
    }

    /** Siembra una observación; devuelve el session_id usado como desempate cronológico. */
    private UUID observation(int problemId, String concept, String decision, String category,
                             OffsetDateTime finishedAt, UUID sessionId) {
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
                    reflection_length,concept,classification_status,policy_version,decision,category,reasons,evidence)
                VALUES (?,?,?,?,?,false,10,?,'REVIEWED','oportunidades-v1',?,?,'["ok"]'::jsonb,CAST(? AS jsonb))
                """, sessionId, problemId, witnessRevision, finishedAt.minusHours(1), finishedAt, concept, decision, category, evidence);
        return sessionId;
    }

    /** Observación con ventana y testigo explícitos (solapes y attemptId compartido). */
    private UUID timedObservation(int problemId, String concept, String decision, String category,
                                  OffsetDateTime startedAt, OffsetDateTime finishedAt, UUID sessionId,
                                  String attemptId) {
        jdbc.update("""
                INSERT INTO practice_session(id,problem_id,goal,minutes,review,reflection,autonomous,started_at,finished_at)
                VALUES (?,?,'',25,false,'reflexión sintética',true,?,?)
                """, sessionId, problemId, startedAt, finishedAt);
        String evidence = attemptId == null ? "[]"
                : "[{\"executionId\":\"" + UUID.randomUUID() + "\",\"attemptId\":\"" + attemptId
                        + "\",\"testId\":\"" + UUID.randomUUID() + "\",\"outcome\":\"MATCH\"}]";
        jdbc.update("""
                INSERT INTO learning_observation(session_id,problem_id,started_at,finished_at,is_review,
                    reflection_length,concept,classification_status,policy_version,decision,category,reasons,evidence)
                VALUES (?,?,?, ?,false,10,?,'REVIEWED','oportunidades-v1',?,?,'["ok"]'::jsonb,CAST(? AS jsonb))
                """, sessionId, problemId, startedAt, finishedAt, concept, decision, category, evidence);
        return sessionId;
    }

    private double expectedAfterCorrects(int corrects) {
        // Ancla independiente del snapshot: aritmética literal, paso a paso, del
        // vector sintético (L0,T,G,S)=(0.30,0.15,0.20,0.10) para puros aciertos,
        // sin usar Bkt.replay como oráculo de sí mismo.
        double p = 0.30;
        for (int i = 0; i < corrects; i++) {
            double q = p * (1 - 0.10) / (p * (1 - 0.10) + (1 - p) * 0.20);
            p = q + (1 - q) * 0.15;
        }
        return p;
    }

    @Test
    void shadowIgnoresReviewAndExcludedAndCountsCorrectly() throws Exception {
        problem(602001);
        problem(602002);
        var first = observation(602001, "Bucles", "INCLUDED", "AUTONOMOUS_SOLVED", BASE, UUID.randomUUID());
        observation(602001, "Bucles", "INCLUDED", "ASSISTED_SOLVED", BASE.plusDays(1), UUID.randomUUID());
        var last = observation(602001, "Bucles", "INCLUDED", "AUTONOMOUS_SOLVED", BASE.plusDays(2), UUID.randomUUID());
        // REVIEW mide retención (R-604/FSRS), no aplicación nueva: excluida del BKT.
        observation(602001, "Bucles", "INCLUDED", "REVIEW", BASE.plusDays(3), UUID.randomUUID());
        // EXCLUDED nunca es un fallo BKT en la política v1.
        observation(602001, null, "EXCLUDED", "INSUFFICIENT_EVIDENCE", BASE.plusDays(4), UUID.randomUUID());
        // Defensa de elegibilidad: un INCLUDED con clasificación provisional (solo
        // posible vía copia artesanal; la captura V8 no lo produce) tampoco cuenta.
        var provisional = observation(602001, "Bucles", "INCLUDED", "AUTONOMOUS_SOLVED",
                BASE.plusDays(5), UUID.randomUUID());
        jdbc.update("UPDATE learning_observation SET classification_status='PROVISIONAL' WHERE session_id=?",
                provisional);
        observation(602002, "Arrays", "INCLUDED", "AUTONOMOUS_SOLVED", BASE, UUID.randomUUID());

        var bucles = shadow.recompute("Bucles");
        assertThat(bucles.observations()).isEqualTo(3);
        assertThat(bucles.correct()).isEqualTo(3);
        assertThat(bucles.mastery()).isEqualTo(expectedAfterCorrects(3));
        assertThat(bucles.lastSessionId()).isEqualTo(last);
        assertThat(bucles.lastFinishedAt()).isEqualTo(BASE.plusDays(2));
        assertThat(first).isNotEqualTo(last);

        var arrays = shadow.recompute("Arrays");
        assertThat(arrays.observations()).isEqualTo(1);
        assertThat(arrays.mastery()).isCloseTo(0.7097560975609756, org.assertj.core.api.Assertions.offset(1e-9));

        // Snapshot persistido con política y parámetros versionados.
        var row = jdbc.queryForMap("""
                SELECT mastery, observations, correct, last_session_id, last_finished_at, params
                FROM bkt_shadow_snapshot WHERE concept='Bucles' AND policy_version='bkt-v1'
                """);
        assertThat(((Number) row.get("mastery")).doubleValue()).isEqualTo(expectedAfterCorrects(3));
        assertThat(((Number) row.get("observations")).intValue()).isEqualTo(3);
        assertThat(((Number) row.get("correct")).intValue()).isEqualTo(3);
        assertThat(row.get("last_session_id")).isEqualTo(last);
        var params = new ObjectMapper().readTree(row.get("params").toString());
        assertThat(params.path("initialMastery").asDouble()).isEqualTo(0.30);
        assertThat(params.path("transition").asDouble()).isEqualTo(0.15);
        assertThat(params.path("guess").asDouble()).isEqualTo(0.20);
        assertThat(params.path("slip").asDouble()).isEqualTo(0.10);

        // Lectura sombra: marca explícita, sin calibrar, predicción del siguiente intento.
        var report = shadow.shadow("Bucles");
        assertThat(report.mode()).isEqualTo("shadow");
        assertThat(report.calibrated()).isFalse();
        assertThat(report.policyVersion()).isEqualTo("bkt-v1");
        assertThat(report.params()).isEqualTo(Bkt.SYNTHETIC_V1);
        assertThat(report.states()).singleElement().satisfies(state -> {
            assertThat(state.nextPrediction()).isEqualTo(Bkt.predict(Bkt.SYNTHETIC_V1, state.mastery()));
            assertThat(state.nextPrediction()).isBetween(0.0, 1.0);
            assertThat(state.computedAt()).isNotNull();
        });

        // Un concepto pedido sin observaciones (n=0) no contamina el listado.
        shadow.shadow("SinObservaciones");
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM bkt_shadow_snapshot WHERE concept='SinObservaciones'", Integer.class)).isZero();

        // Sin concepto: solo conceptos con observaciones elegibles, aunque exista una caché anterior.
        jdbc.update("UPDATE bkt_shadow_snapshot SET concept='SoloEnCache' WHERE concept='Bucles'");
        var all = shadow.shadow(null);
        assertThat(all.states()).extracting(BktShadow.State::concept)
                .containsExactlyInAnyOrder("Bucles", "Arrays");
        assertThat(all.totalConcepts()).isEqualTo(2);
        assertThat(all.truncated()).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM bkt_shadow_snapshot WHERE concept='SoloEnCache'",
                Integer.class)).isOne();
    }

    @Test
    void chronologicalOrderUsesSessionIdAsTieBreak() {
        problem(602003);
        // El empate se siembra en retos distintos: dos sesiones del mismo reto
        // con la misma ventana se solapan y la fase 4 las deduplica (representa
        // solo la primera), lo que nada dice sobre el desempate global.
        problem(602009);
        var early = UUID.fromString("00000000-0000-0000-0000-000000000001");
        var low = UUID.fromString("00000000-0000-0000-0000-000000000002");
        var high = UUID.fromString("00000000-0000-0000-0000-000000000003");
        // Se insertan en orden inverso al cronológico; manda finished_at y, en empate, session_id.
        observation(602009, "Bucles", "INCLUDED", "AUTONOMOUS_SOLVED", BASE.plusDays(5), high);
        observation(602003, "Bucles", "INCLUDED", "AUTONOMOUS_SOLVED", BASE, early);
        observation(602003, "Bucles", "INCLUDED", "AUTONOMOUS_SOLVED", BASE.plusDays(5), low);

        var state = shadow.recompute("Bucles");
        assertThat(state.observations()).isEqualTo(3);
        // El último aplicado es el de mayor session_id entre los del último finished_at.
        assertThat(state.lastSessionId()).isEqualTo(high);
        assertThat(state.lastFinishedAt()).isEqualTo(BASE.plusDays(5));
        assertThat(state.mastery()).isEqualTo(expectedAfterCorrects(3));
    }

    @Test
    void recomputeAfterDeletingSnapshotIsIdentical() {
        problem(602004);
        observation(602004, "Bucles", "INCLUDED", "AUTONOMOUS_SOLVED", BASE, UUID.randomUUID());
        observation(602004, "Bucles", "INCLUDED", "ASSISTED_SOLVED", BASE.plusDays(1), UUID.randomUUID());

        var before = shadow.recompute("Bucles");
        jdbc.update("DELETE FROM bkt_shadow_snapshot WHERE concept='Bucles'");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM bkt_shadow_snapshot", Integer.class)).isZero();

        var after = shadow.recompute("Bucles");
        assertThat(after.mastery()).isEqualTo(before.mastery());
        assertThat(after.observations()).isEqualTo(before.observations());
        assertThat(after.correct()).isEqualTo(before.correct());
        assertThat(after.lastSessionId()).isEqualTo(before.lastSessionId());
        assertThat(after.lastFinishedAt()).isEqualTo(before.lastFinishedAt());
    }

    @Test
    void unknownConceptHasInitialStateWithNoObservations() {
        var report = shadow.shadow("ConceptoInexistente");
        assertThat(report.states()).singleElement().satisfies(state -> {
            assertThat(state.observations()).isZero();
            assertThat(state.correct()).isZero();
            assertThat(state.mastery()).isEqualTo(0.30);
            assertThat(state.nextPrediction()).isCloseTo(0.41, org.assertj.core.api.Assertions.offset(1e-12));
            assertThat(state.lastSessionId()).isNull();
            assertThat(state.lastFinishedAt()).isNull();
        });
        // Bloqueante R-602: la lectura n=0 no crea snapshot fantasma…
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM bkt_shadow_snapshot WHERE concept='ConceptoInexistente'",
                Integer.class)).isZero();
        // …ni aparece después en el listado sin concepto.
        assertThat(shadow.shadow(null).states()).extracting(BktShadow.State::concept)
                .doesNotContain("ConceptoInexistente");
    }

    @Test
    void recomputeWithNoEligibleObservationsDeletesStaleSnapshot() {
        problem(602007);
        observation(602007, "Bucles", "INCLUDED", "AUTONOMOUS_SOLVED", BASE, UUID.randomUUID());
        assertThat(shadow.recompute("Bucles").observations()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM bkt_shadow_snapshot WHERE concept='Bucles'",
                Integer.class)).isOne();

        // Si las observaciones dejan de ser elegibles, el snapshot previo se borra:
        // deja de ser calculable = deja de estar.
        jdbc.update("DELETE FROM learning_observation");
        var state = shadow.recompute("Bucles");
        assertThat(state.observations()).isZero();
        assertThat(state.mastery()).isEqualTo(0.30);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM bkt_shadow_snapshot WHERE concept='Bucles'",
                Integer.class)).isZero();
        assertThat(shadow.shadow(null).states()).extracting(BktShadow.State::concept).doesNotContain("Bucles");
    }

    @Test
    void listingSkipsDegenerateConceptsFromCraftedCopy() {
        problem(602008);
        observation(602008, "Bucles", "INCLUDED", "AUTONOMOUS_SOLVED", BASE, UUID.randomUUID());
        // Conceptos degenerados que solo puede colar una copia artesanal: el
        // listado los filtra sin abortar entero.
        observation(602008, "   ", "INCLUDED", "AUTONOMOUS_SOLVED", BASE.plusDays(1), UUID.randomUUID());
        observation(602008, "X".repeat(200), "INCLUDED", "AUTONOMOUS_SOLVED", BASE.plusDays(2), UUID.randomUUID());
        jdbc.update("""
                INSERT INTO bkt_shadow_snapshot(concept,policy_version,mastery,observations,correct,
                    last_finished_at,last_session_id,params)
                VALUES ('  ','bkt-v1',0.5,2,2,?::timestamptz,gen_random_uuid(),'{}'::jsonb)
                """, BASE.plusDays(3));

        var all = shadow.shadow(null);
        assertThat(all.states()).extracting(BktShadow.State::concept).containsExactly("Bucles");
        assertThat(all.totalConcepts()).isEqualTo(1);
        assertThat(all.truncated()).isFalse();
    }

    @Test
    void reconstructionAfterBackupV3RestoreIsIdentical() {
        problem(602005);
        observation(602005, "Bucles", "INCLUDED", "AUTONOMOUS_SOLVED", BASE, UUID.randomUUID());
        observation(602005, "Bucles", "INCLUDED", "AUTONOMOUS_SOLVED", BASE.plusDays(1), UUID.randomUUID());
        observation(602005, "Bucles", "INCLUDED", "REVIEW", BASE.plusDays(2), UUID.randomUUID());
        var before = shadow.recompute("Bucles");

        var copy = backup.export();
        assertThat(copy.path("version").asInt()).isEqualTo(3);
        // La proyección BKT no entra en la copia v3.
        assertThat(copy.path("tables").has("bkt_shadow_snapshot")).isFalse();
        assertThat(copy.path("tables").path("learning_observation")).hasSize(3);

        var generation = jdbc.queryForObject("SELECT generation FROM workspace", UUID.class);
        var empty = backup.delete(generation, "BORRAR");
        // Al borrar/restaurar, la proyección se descarta: se reconstruye replayando.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM bkt_shadow_snapshot", Integer.class)).isZero();
        backup.restore(empty.generation(), copy);

        var after = shadow.recompute("Bucles");
        assertThat(after.mastery()).isEqualTo(before.mastery());
        assertThat(after.observations()).isEqualTo(before.observations());
        assertThat(after.correct()).isEqualTo(before.correct());
        assertThat(after.lastSessionId()).isEqualTo(before.lastSessionId());
        assertThat(after.lastFinishedAt()).isEqualTo(before.lastFinishedAt());
    }

    @Test
    void canonicalVariantsGroupTogetherAndOverlappingDuplicateWitnessCountsOnce() {
        problem(602101);
        String attempt = UUID.randomUUID().toString();
        // Solapadas del mismo reto y con el MISMO testigo: una sola aplicación.
        // La variante «bucles» proyecta al canónico «Bucles» sin reescribir la fila.
        var first = timedObservation(602101, "bucles", "INCLUDED", "AUTONOMOUS_SOLVED",
                BASE.minusHours(2), BASE, UUID.randomUUID(), attempt);
        timedObservation(602101, "Bucles", "INCLUDED", "AUTONOMOUS_SOLVED",
                BASE.minusHours(1), BASE.plusHours(1), UUID.randomUUID(), attempt);

        var state = shadow.recompute("Bucles");
        assertThat(state.concept()).isEqualTo("Bucles");
        assertThat(state.observations()).isEqualTo(1);
        assertThat(state.correct()).isEqualTo(1);
        assertThat(state.lastSessionId()).isEqualTo(first);
        assertThat(state.mastery()).isCloseTo(expectedAfterCorrects(1),
                org.assertj.core.api.Assertions.offset(1e-12));

        // Pedir por la variante resuelve al mismo estado canónico.
        var byVariant = shadow.readState("  BUCLES ");
        assertThat(byVariant.concept()).isEqualTo("Bucles");
        assertThat(byVariant.observations()).isEqualTo(1);

        // «Bucles simples» NO mapea al canónico: serie exacta distinta y vacía.
        assertThat(shadow.readState("Bucles simples").observations()).isZero();
        assertThat(shadow.shadow(null).states()).extracting(BktShadow.State::concept)
                .containsExactly("Bucles");

        // La observación congelada conserva su texto original.
        assertThat(jdbc.queryForObject("SELECT concept FROM learning_observation WHERE session_id=?",
                String.class, first)).isEqualTo("bucles");
    }

    @Test
    void overlappingGroupWithIneligibleRepresentativeContributesNothing() {
        problem(602102);
        // Grupo solapado cuyo representante (primero por finished_at) es EXCLUDED:
        // la elegible posterior del grupo no se convierte en acierto (UNKNOWN no cuenta).
        timedObservation(602102, null, "EXCLUDED", "INSUFFICIENT_EVIDENCE",
                BASE.minusHours(2), BASE, UUID.randomUUID(), null);
        timedObservation(602102, "Arrays", "INCLUDED", "AUTONOMOUS_SOLVED",
                BASE.minusHours(1), BASE.plusHours(1), UUID.randomUUID(), null);

        var state = shadow.recompute("Arrays");
        assertThat(state.observations()).isZero();
        assertThat(state.correct()).isZero();
        assertThat(state.mastery()).isEqualTo(0.30);
    }

    @Test
    void endpointReturnsShadowReportOverHttp() throws Exception {
        problem(602006);
        observation(602006, "Bucles", "INCLUDED", "AUTONOMOUS_SOLVED", BASE, UUID.randomUUID());

        Db dbWrapper = new Db(jdbc, new ObjectMapper(),
                new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource())));
        Practice practice = new Practice(dbWrapper);
        Catalog catalog = new Catalog(dbWrapper, practice);
        Learning learning = new Learning(dbWrapper, catalog, practice);
        var api = new WorkspaceApi(catalog, practice, null, null, learning, null,
                new Backup(dbWrapper, learning), null, null, null, new BktShadow(dbWrapper),
                new BktEvaluation(dbWrapper), new EloShadow(dbWrapper, catalog),
                new FsrsShadow(dbWrapper), null, null);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(api).build();

        mvc.perform(get("/api/v1/learning/bkt/shadow").param("concept", "Bucles"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("shadow"))
                .andExpect(jsonPath("$.calibrated").value(false))
                .andExpect(jsonPath("$.policyVersion").value("bkt-v1"))
                .andExpect(jsonPath("$.params.initialMastery").value(0.30))
                .andExpect(jsonPath("$.params.transition").value(0.15))
                .andExpect(jsonPath("$.params.guess").value(0.20))
                .andExpect(jsonPath("$.params.slip").value(0.10))
                .andExpect(jsonPath("$.states[0].concept").value("Bucles"))
                .andExpect(jsonPath("$.states[0].observations").value(1))
                .andExpect(jsonPath("$.states[0].correct").value(1));
    }
}
