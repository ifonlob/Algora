package es.retolab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PostConstruct;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@DependsOnDatabaseInitialization
class Runs {
    private static final Logger LOG = LoggerFactory.getLogger(Runs.class);
    private static final String RUNS = "SELECT e.*,r.language FROM execution e JOIN revision r ON r.id=e.revision_id ";

    record Start(@NotNull UUID id, @NotNull @Size(max = 65536) String code,
                 @NotNull @Size(max = 12) List<@NotNull UUID> tests, Language language) {}
    record Run(UUID id, int problemId, UUID revisionId, String sourceVersion, String state, String comparator,
               JsonNode profile, String failure, OffsetDateTime createdAt, OffsetDateTime finishedAt, Language language) {}
    record CaseResult(String outcome, CodeRunner.Result engine, Comparison.Difference difference) {}
    record Attempt(Practice.Case test, UUID attemptId, JsonNode result) {}
    record Detail(Run run, List<Attempt> cases) {}

    private final Db db;
    private final Practice practice;
    private final CodeRunner runner;

    Runs(Db db, Practice practice, CodeRunner runner) {
        this.db = db;
        this.practice = practice;
        this.runner = runner;
    }

    @PostConstruct
    void recoverInterrupted() {
        db.sql.query("""
                UPDATE execution SET state=CASE WHEN state='CANCELING' THEN 'CANCELED' ELSE 'FAILED' END,
                  failure='La aplicación se reinició durante el trabajo. Puedes ejecutarlo de nuevo.',finished_at=now()
                WHERE state IN ('COMPILING','RUNNING','CANCELING')
                RETURNING id,state
                """, row -> {
            LOG.info("ejecucion={} evento=reinicio estado={}", row.getObject("id"), row.getString("state"));
        });
    }

    Run start(int id, UUID generation, Start input) {
        Db.checkedText(input.code(), 65536, "El código");
        if (new HashSet<>(input.tests()).size() != input.tests().size()) throw Api.invalid("Una prueba solo se ejecuta una vez por trabajo.");
        Language language = Language.orJava(input.language());
        ObjectNode payload = db.json.valueToTree(input);
        // Los reintentos de trabajos Java previos a esta migración conservan su huella.
        if (language == Language.JAVA) payload.remove("language");
        String hash = Db.hash(db.encode(payload));
        return db.write(generation, () -> {
            db.sql.queryForObject("SELECT pg_advisory_xact_lock(854002) IS NULL", Boolean.class);
            Run existing = db.one(RUNS + "WHERE e.id=?", this::runRow, input.id());
            if (existing != null) {
                String saved = db.sql.queryForObject("SELECT request_hash FROM execution WHERE id=?", String.class, input.id());
                if (existing.problemId() != id || !hash.equals(saved)) throw Api.conflict("Ese identificador pertenece a otra ejecución.");
                return existing;
            }
            practice.requireProblem(id);
            var live = db.sql.queryForObject("""
                    SELECT count(*) FROM execution WHERE state IN ('QUEUED','COMPILING','RUNNING','CANCELING')
                    """, Integer.class);
            if (live != null && live >= 8) throw Api.busy("Hay ocho trabajos pendientes. Espera o cancela una ejecución.");
            // Una importación no puede mover la versión activa durante la captura de la batería.
            db.sql.queryForObject("SELECT id FROM problem WHERE id=? FOR SHARE", Integer.class, id);
            String source = practice.currentSource(id);
            List<UUID> tests = input.tests().isEmpty()
                    ? db.sql.query("SELECT id FROM test_case WHERE problem_id=? AND source_version=? ORDER BY created_at",
                        (row, n) -> row.getObject(1, UUID.class), id, source)
                    : input.tests();
            if (tests.isEmpty()) throw Api.invalid("Aún no hay muestras públicas. Importa la ficha o selecciona una prueba personal.");
            for (UUID testId : tests) {
                Practice.Case test = practice.test(id, testId);
                if (test.origin() == Practice.Origin.PUBLIC && !test.sourceVersion().equals(source)) {
                    throw Api.conflict("Cambió la muestra pública. Reabre el reto para ejecutar su nueva versión.");
                }
                if (test.origin() == Practice.Origin.VALIDATED && !java.util.Objects.equals(test.validatedFor(), source)) {
                    throw Api.conflict("Cambió el enunciado. Vuelve a verificar esta prueba y guárdala como una nueva prueba validada.");
                }
            }
            UUID revision = practice.addRevision(id, language, input.code(), "Ejecución", "RUN", null).id();
            db.sql.update("""
                    INSERT INTO execution(id,problem_id,revision_id,source_version,request_hash,state,comparator)
                    VALUES (?,?,?,?,?,'QUEUED',?)
                    """, input.id(), id, revision, source, hash, Comparison.VERSION);
            for (int position = 0; position < tests.size(); position++) {
                db.sql.update("INSERT INTO execution_case(problem_id,execution_id,test_id,position) VALUES (?,?,?,?)",
                        id, input.id(), tests.get(position), position);
            }
            return run(input.id());
        });
    }

    List<Run> history(int id, int page) {
        return db.sql.query(RUNS + "WHERE e.problem_id=? ORDER BY e.created_at DESC,e.id LIMIT 30 OFFSET ?",
                this::runRow, id, page * 30L);
    }

    Run run(UUID id) {
        Run run = db.one(RUNS + "WHERE e.id=?", this::runRow, id);
        if (run == null) throw Api.missing("No existe esta ejecución.");
        return run;
    }

    Detail detail(UUID id) {
        Run run = run(id);
        return new Detail(run, db.sql.query("""
                SELECT test_id,attempt_id,result FROM execution_case WHERE execution_id=? ORDER BY position
                """, (row, n) -> new Attempt(practice.test(run.problemId(), row.getObject("test_id", UUID.class)),
                row.getObject("attempt_id", UUID.class), db.node(row, "result")), id));
    }

    Run cancel(UUID id, UUID generation) {
        return db.write(generation, () -> {
            db.sql.update("""
                    UPDATE execution SET state=CASE WHEN state='QUEUED' THEN 'CANCELED' ELSE 'CANCELING' END,
                      finished_at=CASE WHEN state='QUEUED' THEN now() END
                    WHERE id=? AND state IN ('QUEUED','COMPILING','RUNNING')
                    """, id);
            return run(id);
        });
    }

    @Scheduled(fixedDelay = 220)
    void work() {
        Run run = db.write(null, () -> {
            db.sql.update("""
                    UPDATE execution SET state='FAILED',finished_at=now(),failure='El trabajo expiró en la cola.'
                    WHERE state='QUEUED' AND created_at<now()-interval '30 minutes'
                    """);
            UUID id = db.one("""
                    UPDATE execution SET state='COMPILING' WHERE id=(
                      SELECT id FROM execution WHERE state='QUEUED'
                      AND NOT EXISTS(SELECT 1 FROM execution WHERE state IN ('COMPILING','RUNNING','CANCELING'))
                      ORDER BY created_at LIMIT 1 FOR UPDATE SKIP LOCKED) RETURNING id
                    """, (row, n) -> row.getObject("id", UUID.class));
            return id == null ? null : run(id);
        });
        if (run == null) return;
        String failure = null;
        try {
            CodeRunner.Profile profile = runner.profiles().get(run.language());
            if (profile == null) {
                finish(run.id(), "El compilador de " + run.language().label + " no está disponible. Tu revisión se conserva.");
                return;
            }
            db.sql.update("UPDATE execution SET profile=?::jsonb WHERE id=?", db.encode(profile), run.id());
            String code = practice.revision(run.problemId(), run.revisionId()).code();
            for (Attempt attempt : detail(run.id()).cases()) {
                if (canceling(run.id())) break;
                phase(run.id(), "COMPILING");
                LOG.info("ejecucion={} intento={} lenguaje={}", run.id(), attempt.attemptId(), run.language());
                CodeRunner.Result result = runner.execute(attempt.attemptId(), run.language(), code, attempt.test().stdin(),
                        state -> phase(run.id(), state), () -> canceling(run.id()));
                if (!"CANCELED".equals(result.outcome())) {
                    db.sql.update("UPDATE execution_case SET result=?::jsonb WHERE attempt_id=?",
                            db.encode(evaluate(attempt.test(), result)), attempt.attemptId());
                }
                if ("SERVICE_ERROR".equals(result.outcome())) {
                    failure = "El ejecutor no completó la prueba. Revisa su disponibilidad y vuelve a intentarlo.";
                    break;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failure = "La aplicación se detuvo durante el trabajo.";
        } catch (IOException | RuntimeException e) {
            failure = "El ejecutor aislado no está disponible o no respondió. Tu revisión se conserva.";
        }
        finish(run.id(), failure);
    }

    private void finish(UUID id, String failure) {
        String state = db.one("""
                UPDATE execution SET state=CASE WHEN state='CANCELING' THEN 'CANCELED'
                  WHEN ?::text IS NULL THEN 'DONE' ELSE 'FAILED' END, finished_at=now(), failure=?
                WHERE id=? AND state IN ('COMPILING','RUNNING','CANCELING')
                RETURNING state
                """, (row, n) -> row.getString("state"), failure, failure, id);
        if (state != null) LOG.info("ejecucion={} estado={}", id, state);
    }

    static CaseResult evaluate(Practice.Case test, CodeRunner.Result result) {
        if (!"OK".equals(result.outcome())) return new CaseResult(result.outcome(), result, null);
        if (test.expected() == null || test.origin() == Practice.Origin.PROPOSED) {
            return new CaseResult("OBSERVED", result, null);
        }
        Comparison.Difference difference = Comparison.firstDifference(test.expected(), result.stdout());
        return new CaseResult(difference == null ? "MATCH" : "DIFFERENT", result, difference);
    }

    private void phase(UUID id, String phase) {
        if ("COMPILING".equals(phase) || "RUNNING".equals(phase)) {
            db.sql.update("UPDATE execution SET state=? WHERE id=? AND state IN ('COMPILING','RUNNING') AND state<>?",
                    phase, id, phase);
        }
    }

    private boolean canceling(UUID id) {
        return "CANCELING".equals(db.sql.queryForObject("SELECT state FROM execution WHERE id=?", String.class, id));
    }

    private Run runRow(ResultSet row, int ignored) throws SQLException {
        return new Run(row.getObject("id", UUID.class), row.getInt("problem_id"), row.getObject("revision_id", UUID.class),
                row.getString("source_version"), row.getString("state"), row.getString("comparator"),
                db.node(row, "profile"), row.getString("failure"), row.getObject("created_at", OffsetDateTime.class),
                row.getObject("finished_at", OffsetDateTime.class), Language.valueOf(row.getString("language")));
    }
}
