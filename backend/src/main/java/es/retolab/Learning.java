package es.retolab;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
class Learning {
    static final List<String> SKILLS = List.of("Entrada y salida", "Enteros", "Condicionales", "Bucles", "Aritmética",
            "Arrays", "Cadenas", "Colecciones", "Map y Set", "Tipos y desbordamientos", "Recursión",
            "Búsqueda", "Ordenación", "Complejidad");

    record Preferences(@NotNull @Size(max = 250) String goal, @NotNull @Min(5) @Max(180) Integer minutes,
                       @NotNull @Size(max = 10) List<@NotBlank @Size(max = 60) String> concepts,
                       @NotNull @Size(min = 1, max = 8) List<@NotNull @Min(1) @Max(365) Integer> intervals,
                       boolean allowAi, @NotNull @Size(max = 20) List<@Size(max = 32) String> dismissed) {
        static Preferences defaults() {
            return new Preferences("", 25, List.of(), List.of(2, 7, 21), false, List.of());
        }
    }

    record Workspace(UUID generation, UUID preferencesVersion, Preferences preferences, List<String> skills) {}
    record StartSession(@Min(100) @Max(999999) int problemId, @NotNull @Size(max = 250) String goal,
                        @Min(5) @Max(180) int minutes, boolean review) {}
    record EndSession(@NotNull @Size(max = 4000) String reflection, boolean autonomous, boolean scheduleReview,
                      @Size(max = 65536) String code, Language language) {}
    record Session(UUID id, int problemId, UUID revisionId, String goal, int minutes, boolean review,
                   String reflection, Boolean autonomous, OffsetDateTime startedAt, OffsetDateTime finishedAt) {}
    record Skill(String name, String level, List<Integer> practiced, List<Integer> autonomous, List<Integer> reviewed) {}
    record Evidence(UUID runId, int problemId, UUID revisionId, OffsetDateTime at) {}
    record Observation(String category, String label, int frequency, String confidence, List<Evidence> attempts) {}
    record Suggestion(String kind, Integer problemId, String title, String reason, List<Evidence> evidence) {}
    record Challenge(int id, String title) {}
    record Weekly(int executions, int hints, int reflections, int reviews, int corrections) {}
    record Dashboard(Challenge resume, List<Challenge> reviews, List<Suggestion> suggestions, List<Skill> skills,
                     List<Observation> observations, Session active, Weekly week) {}
    private record Activity(Catalog.Problem problem, List<Evidence> runs, Set<Integer> autonomous, Set<Integer> reviewed) {}
    private record SessionEvidence(int problemId, boolean subsequentReview) {}

    private final Db db;
    private final Catalog catalog;
    private final Practice practice;

    Learning(Db db, Catalog catalog, Practice practice) {
        this.db = db;
        this.catalog = catalog;
        this.practice = practice;
    }

    Workspace workspace() {
        return db.one("SELECT generation,preferences_version,settings FROM workspace", (row, n) -> {
            JsonNode settings = db.node(row, "settings");
            Preferences prefs = settings.isEmpty() ? Preferences.defaults() : db.json.convertValue(settings, Preferences.class);
            return new Workspace(row.getObject("generation", UUID.class),
                    row.getObject("preferences_version", UUID.class), prefs, SKILLS);
        });
    }

    Workspace preferences(UUID generation, UUID version, Preferences input) {
        Db.checkedText(input.goal(), 1000, "El objetivo");
        if (!SKILLS.containsAll(input.concepts()) || !input.dismissed().stream().allMatch(
                s -> Set.of("compilacion", "ejecucion", "formato", "limites").contains(s))) {
            throw Api.invalid("Revisa los conceptos o las observaciones.");
        }
        return db.replace(generation, () -> {
            int updated = db.sql.update("""
                    UPDATE workspace SET settings=?::jsonb,preferences_version=gen_random_uuid()
                    WHERE preferences_version=?
                    """, db.encode(input), version);
            if (updated == 0) {
                throw new Api(409, "preferencias_en_conflicto",
                        "Las preferencias cambiaron en otra pestaña. Recarga para ver los valores guardados antes de volver a guardar.");
            }
            if (!input.allowAi()) {
                db.sql.update("UPDATE tutoring SET state='CANCELED' WHERE provider<>'local' AND state IN ('QUEUED','RUNNING')");
            }
            return workspace();
        });
    }

    Session activeSession() {
        return db.one("SELECT * FROM practice_session WHERE finished_at IS NULL", this::sessionRow);
    }

    List<Session> sessions(int page) {
        return db.sql.query("SELECT * FROM practice_session ORDER BY started_at DESC LIMIT 30 OFFSET ?",
                this::sessionRow, page * 30L);
    }

    Session startSession(UUID generation, StartSession input) {
        Db.checkedText(input.goal(), 1000, "El objetivo");
        return db.write(generation, () -> {
            practice.requireProblem(input.problemId());
            Session session = db.one("""
                    INSERT INTO practice_session(problem_id,goal,minutes,review) VALUES (?,?,?,?)
                    ON CONFLICT DO NOTHING RETURNING *
                    """, this::sessionRow, input.problemId(), input.goal(), input.minutes(), input.review());
            if (session == null) throw Api.conflict("Ya tienes una sesión abierta. Termínala antes de iniciar otra.");
            return session;
        });
    }

    Session endSession(UUID id, UUID generation, EndSession input) {
        Db.checkedText(input.reflection(), 16000, "La reflexión");
        return db.write(generation, () -> {
            Session current = db.one("SELECT * FROM practice_session WHERE id=? FOR UPDATE", this::sessionRow, id);
            if (current == null) throw Api.missing("No existe la sesión.");
            if (current.finishedAt() != null) return current;
            if (current.review() && (input.code() == null || input.language() == null)) {
                throw Api.invalid("Cierra el repaso desde su editor para registrar el código y el lenguaje que practicaste.");
            }
            Language language = Language.orJava(input.language());
            String code = input.code();
            if (code == null) {
                Practice.Draft draft = input.language() == null ? practice.latestDraft(current.problemId())
                        : practice.draft(current.problemId(), language);
                if (draft != null) {
                    code = draft.code();
                    language = draft.language();
                }
            }
            UUID revision = code == null ? null
                    : practice.addRevision(current.problemId(), language, code, "Cierre de sesión", "MANUAL", null).id();
            Session finished = db.one("""
                    UPDATE practice_session SET finished_at=now(),revision_id=?,reflection=?,autonomous=?
                    WHERE id=? RETURNING *
                    """, this::sessionRow, revision, input.reflection(), input.autonomous(), id);
            if (input.scheduleReview()) {
                int reviews = db.sql.queryForObject("""
                        SELECT count(*) FROM practice_session WHERE problem_id=? AND review AND finished_at IS NOT NULL
                        """, Integer.class, current.problemId());
                List<Integer> intervals = workspace().preferences().intervals();
                LocalDate due = LocalDate.now().plusDays(intervals.get(Math.min(reviews, intervals.size() - 1)));
                db.sql.update("""
                        INSERT INTO study(problem_id,version,work,favorite,notes,review_at,private_statement)
                        VALUES (?,gen_random_uuid(),'REVIEW',false,'',?,'')
                        ON CONFLICT(problem_id) DO UPDATE SET review_at=excluded.review_at,work='REVIEW',
                            version=gen_random_uuid(),updated_at=now()
                        """, current.problemId(), due);
            } else if (current.review()) {
                db.sql.update("""
                        UPDATE study SET review_at=NULL,work='ACTIVE',version=gen_random_uuid(),updated_at=now()
                        WHERE problem_id=?
                        """, current.problemId());
            }
            return finished;
        });
    }

    Dashboard dashboard() {
        Preferences prefs = workspace().preferences();
        var classified = catalog.classifiedForLearning();
        Challenge resume = db.one("""
                SELECT p.id,p.title FROM draft d JOIN problem p ON p.id=d.problem_id ORDER BY d.updated_at DESC LIMIT 1
                """, this::challenge);
        List<Challenge> due = db.sql.query("""
                SELECT p.id,p.title FROM study st JOIN problem p ON p.id=st.problem_id
                WHERE st.review_at<=CURRENT_DATE ORDER BY st.review_at,p.id LIMIT 40
                """, this::challenge);
        var recent = db.sql.query("""
                SELECT e.id,e.problem_id,e.revision_id,e.finished_at FROM execution e
                WHERE e.state='DONE' AND e.finished_at>now()-interval '60 days'
                  AND EXISTS (SELECT 1 FROM execution_case c WHERE c.execution_id=e.id AND
                    c.result->>'outcome' NOT IN ('SERVICE_ERROR','CANCELED'))
                ORDER BY e.finished_at DESC LIMIT 300
                """, this::evidence);
        Set<Integer> autonomous = new HashSet<>();
        Set<Integer> reviewed = new HashSet<>();
        for (SessionEvidence evidence : evidenceSessions()) {
            autonomous.add(evidence.problemId());
            if (evidence.subsequentReview()) reviewed.add(evidence.problemId());
        }
        List<Activity> activity = classified.stream().map(p -> new Activity(p,
                recent.stream().filter(r -> r.problemId() == p.id()).toList(), autonomous, reviewed)).toList();
        List<String> skillNames = new ArrayList<>(SKILLS);
        classified.forEach(p -> p.classification().path("concepts").forEach(concept -> {
            if (!skillNames.contains(concept.asText())) skillNames.add(concept.asText());
        }));
        List<Skill> skills = skillNames.stream().map(name -> skill(name, activity)).toList();
        var observations = observations(prefs);
        var suggestions = suggestions(activity, due, observations, skills, prefs, recent);
        Weekly week = db.one("""
                SELECT
                  (SELECT count(*) FROM execution WHERE created_at>now()-interval '7 days') AS executions,
                  (SELECT count(*) FROM tutoring WHERE state='DONE' AND created_at>now()-interval '7 days') AS hints,
                  (SELECT count(*) FROM practice_session WHERE finished_at>now()-interval '7 days'
                     AND btrim(reflection)<>'') AS reflections,
                  (SELECT count(*) FROM practice_session WHERE review AND finished_at>now()-interval '7 days') AS reviews,
                  (SELECT count(DISTINCT e.problem_id) FROM execution e JOIN execution_case ok ON ok.execution_id=e.id
                   WHERE e.state='DONE' AND e.finished_at>now()-interval '7 days' AND ok.result->>'outcome'='MATCH'
                    AND EXISTS (
                      SELECT 1 FROM execution older JOIN execution_case failed ON failed.execution_id=older.id
                      JOIN revision old_rev ON old_rev.id=older.revision_id JOIN revision new_rev ON new_rev.id=e.revision_id
                      WHERE older.problem_id=e.problem_id AND failed.test_id=ok.test_id AND older.state='DONE'
                        AND older.finished_at<e.finished_at AND older.finished_at>now()-interval '30 days'
                         AND older.comparator=e.comparator AND older.profile=e.profile
                         AND older.source_version IS NOT DISTINCT FROM e.source_version
                         AND old_rev.language=new_rev.language AND old_rev.code<>new_rev.code
                         AND failed.result->>'outcome' IN ('DIFFERENT','COMPILE_ERROR','RUNTIME_ERROR')
                    )) AS corrections
                """, (r, n) -> new Weekly(r.getInt(1), r.getInt(2), r.getInt(3), r.getInt(4), r.getInt(5)));
        return new Dashboard(resume, due, suggestions, skills, observations, activeSession(), week);
    }

    private List<SessionEvidence> evidenceSessions() {
        return db.sql.query("""
                WITH eligible AS (
                    SELECT s.problem_id, s.review, s.started_at, s.finished_at FROM practice_session s
                    JOIN revision r ON r.id=s.revision_id
                    JOIN problem_source src ON src.problem_id=s.problem_id AND src.current
                    WHERE s.finished_at>now()-interval '60 days' AND s.autonomous AND length(btrim(s.reflection))>=25
                      AND EXISTS (
                        SELECT 1 FROM execution e JOIN revision er ON er.id=e.revision_id
                        WHERE e.problem_id=s.problem_id AND e.state='DONE' AND e.source_version=src.fingerprint
                          AND er.language=r.language AND er.code=r.code AND e.finished_at BETWEEN s.started_at AND s.finished_at
                          AND EXISTS (SELECT 1 FROM execution_case c JOIN test_case t ON t.id=c.test_id
                                      WHERE c.execution_id=e.id AND t.origin IN ('PUBLIC','VALIDATED') AND c.result->>'outcome'='MATCH')
                          AND NOT EXISTS (SELECT 1 FROM execution_case c WHERE c.execution_id=e.id
                                      AND COALESCE(c.result->>'outcome','') NOT IN ('MATCH','OBSERVED')))
                )
                SELECT problem_id, MAX(started_at) FILTER (WHERE review)
                    > MIN(finished_at) FILTER (WHERE NOT review) AS subsequent_review
                FROM eligible GROUP BY problem_id HAVING bool_or(NOT review)
                """, (r, n) -> new SessionEvidence(r.getInt("problem_id"), r.getBoolean("subsequent_review")));
    }

    private Skill skill(String name, List<Activity> activity) {
        List<Activity> related = activity.stream().filter(a -> contains(a.problem(), name)).toList();
        var practiced = related.stream().filter(a -> !a.runs().isEmpty())
                .map(a -> a.problem().id()).toList();
        var autonomous = related.stream().filter(a -> a.autonomous().contains(a.problem().id()))
                .map(a -> a.problem().id()).toList();
        var reviewed = related.stream().filter(a -> a.reviewed().contains(a.problem().id()))
                .map(a -> a.problem().id()).toList();
        String level = autonomous.size() >= 2 ? reviewed.isEmpty() ? "Aplicación autónoma" : "Consolidación observada"
                : practiced.isEmpty() ? "Por explorar · evidencia insuficiente" : "En práctica";
        return new Skill(name, level, practiced, autonomous, reviewed);
    }

    private List<Observation> observations(Preferences prefs) {
        var candidates = db.sql.query("""
                SELECT e.id,e.problem_id,e.revision_id,e.finished_at,c.result->>'outcome' AS outcome,
                       r.language,encode(sha256(convert_to(r.code,'UTF8')),'hex') AS code_hash,
                       c.result->'difference'->>'actualChar' AS actual_char,
                       c.result->'difference'->>'expectedChar' AS expected_char
                FROM execution e JOIN execution_case c ON c.execution_id=e.id
                JOIN revision r ON r.id=e.revision_id
                WHERE e.state='DONE' AND e.finished_at>now()-interval '30 days' AND
                  c.result->>'outcome' IN ('COMPILE_ERROR','RUNTIME_ERROR','DIFFERENT','TIME_LIMIT','MEMORY_LIMIT','OUTPUT_LIMIT')
                ORDER BY e.finished_at DESC LIMIT 400
                """, (row, n) -> {
            String category = switch (row.getString("outcome")) {
                case "COMPILE_ERROR" -> "compilacion";
                case "RUNTIME_ERROR" -> "ejecucion";
                case "DIFFERENT" -> space(row.getString("actual_char")) || space(row.getString("expected_char"))
                        ? "formato" : null;
                default -> "limites";
            };
            var code = new ObservedCode(row.getInt("problem_id"), row.getString("language"), row.getString("code_hash"));
            return new PatternEvidence(category, code, evidence(row, n));
        });
        var groups = new LinkedHashMap<String, Map<ObservedCode, Evidence>>();
        for (PatternEvidence candidate : candidates) {
            if (candidate.category() == null || prefs.dismissed().contains(candidate.category())) continue;
            groups.computeIfAbsent(candidate.category(), ignored -> new LinkedHashMap<>())
                    .putIfAbsent(candidate.code(), candidate.evidence());
        }
        return groups.entrySet().stream().filter(entry -> entry.getValue().size() >= 2).map(entry -> {
            String label = switch (entry.getKey()) {
                case "compilacion" -> "Errores de compilación repetidos. Revisa los diagnósticos originales.";
                case "ejecucion" -> "Fallos durante la ejecución. Los diagnósticos no bastan para atribuir una causa común.";
                case "formato" -> "Diferencias en las que interviene un espacio, un salto o el final de salida.";
                default -> "Trabajos detenidos por límites del entorno local.";
            };
            return new Observation(entry.getKey(), label, entry.getValue().size(), "Baja: describe un patrón, no una causa.",
                    entry.getValue().values().stream().limit(5).toList());
        }).toList();
    }

    private record ObservedCode(int problemId, String language, String codeHash) {}
    private record PatternEvidence(String category, ObservedCode code, Evidence evidence) {}
    private static boolean space(String value) { return value == null || value.isBlank(); }

    private List<Suggestion> suggestions(List<Activity> items, List<Challenge> due, List<Observation> observations,
                                         List<Skill> skills, Preferences prefs, List<Evidence> recent) {
        var selected = new HashSet<Integer>();
        var result = new ArrayList<Suggestion>();
        Set<String> practiced = new HashSet<>(List.of("Enteros"));
        skills.stream().filter(s -> !s.practiced().isEmpty()).forEach(s -> practiced.add(s.name()));
        var eligible = items.stream().filter(a -> a.problem().hasSample() && a.problem().work() != Practice.Work.PARKED)
                .filter(a -> prefs.concepts().isEmpty() || prefs.concepts().stream().anyMatch(c -> contains(a.problem(), c)))
                .filter(a -> level(a) <= (prefs.minutes() < 15 ? 1 : 2))
                .filter(a -> prerequisites(a, practiced)).toList();
        Activity reinforcement = observations.stream().flatMap(o -> o.attempts().stream())
                .flatMap(e -> eligible.stream().filter(a -> a.problem().id() == e.problemId()))
                .findFirst().orElseGet(() -> fresh(eligible, selected, 1));
        add(result, selected, "Refuerzo", reinforcement, reinforcement != null && !reinforcement.runs().isEmpty()
                ? "Vuelve a una revisión reciente y reproduce el primer fallo con una prueba pequeña."
                : "Empieza con un formato corto de entrada y salida para afianzar la rutina.");
        Activity consolidation = due.stream().flatMap(d -> eligible.stream().filter(a -> a.problem().id() == d.id()))
                .filter(a -> !selected.contains(a.problem().id())).findFirst()
                .orElseGet(() -> fresh(eligible, selected, 1));
        add(result, selected, "Consolidación", consolidation, consolidation != null && consolidation.problem().reviewDue()
                ? "El intervalo que programaste ya venció. Intenta resolverlo antes de recuperar tu código."
                : "Repite la rutina con otro reto inicial y explica qué espera cada línea del ejemplo.");
        int nextLevel = recent.isEmpty() ? 1 : 2;
        Activity challenge = fresh(eligible, selected, nextLevel);
        add(result, selected, "Siguiente desafío", challenge, nextLevel == 1
                ? "Ejercicio de fundamentos para empezar a reunir evidencia."
                : "Reto sin intento reciente que encaja con los prerrequisitos practicados.");
        return result;
    }

    private static Activity fresh(List<Activity> eligible, Set<Integer> selected, int level) {
        return eligible.stream().filter(a -> a.runs().isEmpty() && !selected.contains(a.problem().id()) && level(a) == level)
                .findFirst().orElse(null);
    }

    private static boolean prerequisites(Activity activity, Set<String> practiced) {
        for (JsonNode node : activity.problem().classification().path("prerequisites")) {
            if (!practiced.contains(node.asText())) return false;
        }
        return true;
    }

    private static int level(Activity a) { return a.problem().classification().path("level").asInt(); }

    private static void add(List<Suggestion> list, Set<Integer> selected, String kind, Activity chosen, String reason) {
        if (chosen == null) {
            list.add(new Suggestion(kind, null, null, "Datos insuficientes para sugerir un reto con estos filtros.", List.of()));
        } else {
            selected.add(chosen.problem().id());
            list.add(new Suggestion(kind, chosen.problem().id(), chosen.problem().title(), reason,
                    chosen.runs().stream().limit(3).toList()));
        }
    }

    private static boolean contains(Catalog.Problem p, String name) {
        for (JsonNode concept : p.classification().path("concepts")) {
            if (concept.asText().equals(name)) return true;
        }
        return false;
    }

    private Evidence evidence(ResultSet row, int ignored) throws SQLException {
        return new Evidence(row.getObject("id", UUID.class), row.getInt("problem_id"), row.getObject("revision_id", UUID.class),
                row.getObject("finished_at", OffsetDateTime.class));
    }

    private Challenge challenge(ResultSet row, int ignored) throws SQLException {
        return new Challenge(row.getInt("id"), row.getString("title"));
    }

    private Session sessionRow(ResultSet row, int ignored) throws SQLException {
        return new Session(row.getObject("id", UUID.class), row.getInt("problem_id"), row.getObject("revision_id", UUID.class),
                row.getString("goal"), row.getInt("minutes"), row.getBoolean("review"), row.getString("reflection"),
                row.getObject("autonomous", Boolean.class), row.getObject("started_at", OffsetDateTime.class),
                row.getObject("finished_at", OffsetDateTime.class));
    }
}
