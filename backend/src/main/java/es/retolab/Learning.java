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
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class Learning {
    private static final String RULE_VERSION = "pedagogia-v1";
    private static final String OBSERVATION_POLICY = "oportunidades-v1";
    private static final int EVIDENCE_PAGE_SIZE = 30;
    private static final Set<String> EVIDENCE_OUTCOMES = Set.of("MATCH", "DIFFERENT", "OBSERVED", "COMPILE_ERROR",
            "RUNTIME_ERROR", "TIME_LIMIT", "MEMORY_LIMIT", "OUTPUT_LIMIT", "SERVICE_ERROR", "CANCELED");
    private static final String SESSION_WINDOW = "s.finished_at>now()-interval '60 days'";
    private static final String REFLECTION = "length(btrim(s.reflection))>=25";
    private static final String SESSION_RULE = SESSION_WINDOW + " AND s.autonomous AND " + REFLECTION;
    private static final String SESSION_WITNESS = """
            FROM execution e JOIN revision er ON er.id=e.revision_id
            JOIN execution_case c ON c.execution_id=e.id JOIN test_case t ON t.id=c.test_id
            WHERE e.problem_id=s.problem_id AND e.state='DONE' AND e.source_version=src.fingerprint
              AND er.language=r.language AND er.code=r.code AND e.finished_at BETWEEN s.started_at AND s.finished_at
              AND t.origin IN ('PUBLIC','VALIDATED') AND c.result->>'outcome'='MATCH'
              AND NOT EXISTS (SELECT 1 FROM execution_case other WHERE other.execution_id=e.id
                              AND COALESCE(other.result->>'outcome','') NOT IN ('MATCH','OBSERVED'))
            """;
    private static final String CORRECTION_MATCH = """
            e.state='DONE' AND e.finished_at>now()-interval '7 days' AND c.result->>'outcome'='MATCH'
            """;
    private static final String CORRECTION_WITNESS = """
            FROM execution older JOIN execution_case failed ON failed.execution_id=older.id
            JOIN revision old_rev ON old_rev.id=older.revision_id
            WHERE older.problem_id=e.problem_id AND failed.test_id=c.test_id AND older.state='DONE'
              AND older.finished_at<e.finished_at AND older.finished_at>now()-interval '30 days'
              AND older.comparator=e.comparator AND older.profile=e.profile AND jsonb_typeof(e.profile)='object'
              AND older.source_version IS NOT DISTINCT FROM e.source_version
              AND old_rev.language=er.language AND old_rev.code<>er.code
              AND failed.result->>'outcome' IN ('DIFFERENT','COMPILE_ERROR','RUNTIME_ERROR')
            """;
    private static final String CASE_COLUMNS = """
            e.id,e.problem_id,e.revision_id,e.finished_at,e.source_version,e.comparator,e.profile,er.language,
            c.test_id,c.attempt_id,t.origin,c.result->>'outcome' AS outcome
            """;
    private static final String CASE_RELATIONS = """
            FROM execution e JOIN revision er ON er.id=e.revision_id
            JOIN execution_case c ON c.execution_id=e.id JOIN test_case t ON t.id=c.test_id
            """;
    // R-501: los 14 nombres core y su orden proceden de la taxonomía versionada
    // (taxonomia-v1); salida idéntica a la lista literal anterior.
    static final List<String> SKILLS = Taxonomy.INSTANCE.coreSkillNames();

    record Preferences(@NotNull @Size(max = 250) String goal, @NotNull @Min(5) @Max(180) Integer minutes,
                       @NotNull @Size(max = 10) List<@NotBlank @Size(max = 60) String> concepts,
                       @NotNull @Size(min = 1, max = 8) List<@NotNull @Min(1) @Max(365) Integer> intervals,
                       boolean allowAi, @NotNull @Size(max = 20) List<@Size(max = 32) String> dismissed) {
        static Preferences defaults() {
            return new Preferences("", 25, List.of(), List.of(2, 7, 21), false, List.of());
        }
    }

    /**
     * R-604: valoración explícita del repaso, declarada por el usuario al
     * cerrarlo. Describe la recuperación del planteamiento de ESTE problema
     * (recuerdo y aplicación), nunca la duración, las muestras superadas ni
     * un resultado de ejecución. No es evidencia de dominio: no alimenta
     * pedagogia-v1 ni la captura R-601.
     */
    enum ReviewRating {
        AGAIN(1), HARD(2), GOOD(3), EASY(4);
        final int fsrsRating;

        ReviewRating(int fsrsRating) { this.fsrsRating = fsrsRating; }

        static ReviewRating parse(String value) {
            return value == null ? null : valueOf(value);
        }
    }

    record Workspace(UUID generation, UUID preferencesVersion, Preferences preferences, List<String> skills) {}
    record StartSession(@Min(100) @Max(999999) int problemId, @NotNull @Size(max = 250) String goal,
                        @Min(5) @Max(180) int minutes, boolean review) {}
    record EndSession(@NotNull @Size(max = 4000) String reflection, boolean autonomous, boolean scheduleReview,
                      @Size(max = 65536) String code, Language language,
                      @Size(max = 5) String reviewRating) {
        /** Compatibilidad aditiva: el cliente actual no envía valoración. */
        EndSession(String reflection, boolean autonomous, boolean scheduleReview,
                   String code, Language language) {
            this(reflection, autonomous, scheduleReview, code, language, null);
        }
    }
    record Session(UUID id, int problemId, UUID revisionId, String goal, int minutes, boolean review,
                   String reflection, Boolean autonomous, OffsetDateTime startedAt, OffsetDateTime finishedAt,
                   ReviewRating reviewRating) {}
    record Skill(String name, String level, List<Integer> practiced, List<Integer> autonomous, List<Integer> reviewed) {}
    record TestEvidence(UUID testId, UUID attemptId, String origin, String outcome) {}
    record Evidence(UUID runId, int problemId, UUID revisionId, OffsetDateTime at, Language language,
                    String sourceVersion, String comparator, String profileVersion, TestEvidence test) {}
    record Observation(String category, String label, int frequency, String confidence, List<Evidence> attempts) {}
    record Suggestion(String kind, Integer problemId, String title, String reason, List<Evidence> evidence) {}
    record Challenge(int id, String title, LocalDate reviewAt) {}
    record Weekly(int executions, int hints, int reflections, int reviews, int corrections) {}
    record Dashboard(Challenge resume, List<Challenge> reviews, List<Suggestion> suggestions, List<Skill> skills,
                     List<Observation> observations, Session active, Weekly week, String ruleVersion) {}
    record PracticeAnchor(UUID sessionId, OffsetDateTime finishedAt) {}
    record SessionTrace(UUID sessionId, UUID revisionId, Language language, OffsetDateTime startedAt,
                        OffsetDateTime finishedAt, boolean review, String reason, Evidence witness, PracticeAnchor priorPractice) {}
    record CorrectionTrace(Evidence before, Evidence after) {}
    record ObservationTrace(String category, int frequency, List<Evidence> attempts) {}
    record ProblemEvidence(int problemId, String ruleVersion, OffsetDateTime evaluatedAt,
                           Catalog.ClassificationEvidence classification, List<Evidence> activity, List<SessionTrace> sessions,
                           int page, boolean more, CorrectionTrace correction, List<ObservationTrace> observations) {}
    record LearningObservation(UUID id, UUID sessionId, int problemId, UUID revisionId, Language language,
                               OffsetDateTime startedAt, OffsetDateTime finishedAt, boolean review, Boolean autonomous,
                               int reflectionLength, String concept, String classificationStatus,
                               String classificationSourceVersion, String classificationVersion,
                               String classificationProvenance, String reviewedSource, String policyVersion,
                               String decision, String category, List<String> reasons, JsonNode evidence,
                               OffsetDateTime createdAt) {}
    private record WitnessCapture(UUID runId, UUID attemptId, UUID testId, String outcome) {}
    private record ClassificationCapture(boolean stale, String reviewedSource) {}
    private record Activity(Catalog.Problem problem, List<Evidence> runs, Set<Integer> autonomous, Set<Integer> reviewed) {}
    private record SessionEvidence(int problemId, boolean subsequentReview) {}
    private record CorrectionCases(UUID before, UUID after) {}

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
        // R-604: la valoración mal formada se rechaza siempre, antes de
        // cualquier efecto (también en un cierre duplicado); nunca se deriva
        // de duración, muestras ni resultados: solo vale la declarada.
        ReviewRating rating = parseReviewRating(input.reviewRating());
        return db.write(generation, () -> {
            Session current = db.one("SELECT * FROM practice_session WHERE id=? FOR UPDATE", this::sessionRow, id);
            if (current == null) throw Api.missing("No existe la sesión.");
            if (current.finishedAt() != null) return current;
            if (!current.review() && rating != null) {
                throw Api.invalid("La valoración AGAIN/HARD/GOOD/EASY solo se registra al cerrar un repaso.");
            }
            if (current.review() && (input.code() == null || input.code().isBlank() || input.language() == null)) {
                throw Api.invalid("Cierra el repaso desde su editor para registrar el código y el lenguaje que practicaste.");
            }
            Language language = Language.orJava(input.language());
            String code = input.code();
            if (code == null || code.isBlank()) {
                code = null;
                Practice.Draft draft = input.language() == null ? practice.latestDraft(current.problemId())
                        : practice.draft(current.problemId(), language);
                if (draft != null && draft.code() != null && !draft.code().isBlank()) {
                    code = draft.code();
                    language = draft.language();
                }
            }
            UUID revision = code == null ? null
                    : practice.addRevision(current.problemId(), language, code, "Cierre de sesión", "MANUAL", null).id();
            Session finished = db.one("""
                    UPDATE practice_session SET finished_at=now(),revision_id=?,reflection=?,autonomous=?,review_rating=?
                    WHERE id=? RETURNING *
                    """, this::sessionRow, revision, input.reflection(), input.autonomous(),
                    rating == null ? null : rating.name(), id);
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
            captureObservation(finished);
            return finished;
        });
    }

    // R-601 (oportunidades-v1): captura en modo sombra, misma transacción que el cierre.
    // No alimenta pedagogia-v1 ni el dashboard. Sin backfill: solo se invoca tras cerrar
    // una sesión abierta; el retorno temprano de endSession no fabrica observaciones.
    // La categoría autónoma/asistida es la autonomía declarada al cerrar; no se infiere
    // ayuda por ausencia de tutorías ni se usa tutoría DONE nivel 5 (REVEALED): su
    // vínculo a la revisión de cierre sería frágil y la declaración ya la recoge.
    private void captureObservation(Session finished) {
        UUID revisionId = finished.revisionId();
        Language language = revisionId == null ? null : db.one("SELECT language FROM revision WHERE id=?",
                (row, n) -> Language.valueOf(row.getString(1)), revisionId);
        WitnessCapture witness = revisionId == null ? null : db.one("""
                SELECT witness.run_id,witness.attempt_id,witness.test_id,witness.outcome
                FROM practice_session s
                JOIN revision r ON r.id=s.revision_id
                JOIN problem_source src ON src.problem_id=s.problem_id AND src.current
                LEFT JOIN LATERAL (
                    SELECT e.id AS run_id,c.attempt_id AS attempt_id,c.test_id AS test_id,
                           c.result->>'outcome' AS outcome
                """ + SESSION_WITNESS + """
                    ORDER BY e.finished_at,e.id,c.position LIMIT 1
                ) witness ON true
                WHERE s.id=? AND witness.run_id IS NOT NULL
                """, (row, n) -> new WitnessCapture(row.getObject("run_id", UUID.class),
                row.getObject("attempt_id", UUID.class), row.getObject("test_id", UUID.class),
                row.getString("outcome")), finished.id());
        var classification = catalog.evidenceClassification(finished.problemId());
        var capture = db.one("""
                SELECT p.reviewed_source AS reviewed_source,
                    ((p.pedagogy IS NOT NULL AND s.fingerprint IS NOT NULL
                      AND p.reviewed_source IS DISTINCT FROM s.fingerprint)
                     OR (st.classification IS NOT NULL
                      AND s.fingerprint IS DISTINCT FROM st.classification_source_version)
                     OR (s.fingerprint IS NOT NULL
                      AND (p.catalog_topics #>> '{statementEstimate,hash}') IS NOT NULL
                      AND (s.metadata->>'statementHash') IS DISTINCT FROM
                          (p.catalog_topics #>> '{statementEstimate,hash}'))) AS stale
                FROM problem p LEFT JOIN problem_source s ON s.problem_id=p.id AND s.current
                LEFT JOIN study st ON st.problem_id=p.id WHERE p.id=?
                """, (row, n) -> new ClassificationCapture(row.getBoolean("stale"), row.getString("reviewed_source")),
                finished.problemId());
        String status;
        if ("REVIEWED".equals(classification.status())) status = "REVIEWED";
        else if (capture != null && capture.stale()) status = "STALE";
        else if ("PROVISIONAL".equals(classification.status())) status = "PROVISIONAL";
        else status = "NONE";
        String primary = "REVIEWED".equals(status) && !classification.concepts().isEmpty()
                ? classification.concepts().getFirst() : null;
        var reasons = new ArrayList<String>();
        boolean excluded = false;
        if (revisionId == null) {
            reasons.add("sin_revision");
            excluded = true;
        } else if (witness == null) {
            reasons.add("sin_testigo_elegible");
            excluded = true;
        }
        switch (status) {
            case "PROVISIONAL" -> {
                reasons.add("clasificacion_provisional");
                excluded = true;
            }
            case "STALE" -> {
                reasons.add("clasificacion_obsoleta");
                excluded = true;
            }
            case "NONE" -> {
                reasons.add("clasificacion_no_revisada");
                excluded = true;
            }
            default -> {
                if (primary == null) {
                    reasons.add("sin_concepto_primario");
                    excluded = true;
                }
            }
        }
        if (finished.review()) reasons.add("sesion_repaso");
        String decision = excluded ? "EXCLUDED" : "INCLUDED";
        String category = excluded ? "INSUFFICIENT_EVIDENCE" : finished.review() ? "REVIEW"
                : Boolean.TRUE.equals(finished.autonomous()) ? "AUTONOMOUS_SOLVED" : "ASSISTED_SOLVED";
        if (!excluded) reasons.add(0, "ok");
        String concept = excluded ? null : primary;
        var evidenceNode = db.json.createArrayNode();
        if (witness != null) {
            var item = evidenceNode.addObject();
            item.put("executionId", witness.runId().toString());
            item.put("attemptId", witness.attemptId().toString());
            item.put("testId", witness.testId().toString());
            item.put("outcome", witness.outcome());
        }
        int reflectionLength = finished.reflection() == null ? 0 : finished.reflection().strip().length();
        db.sql.update("""
                INSERT INTO learning_observation(session_id,problem_id,revision_id,language,started_at,finished_at,
                    is_review,autonomous,reflection_length,concept,classification_status,classification_source_version,
                    classification_version,classification_provenance,reviewed_source,policy_version,decision,category,
                    reasons,evidence)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?::jsonb)
                ON CONFLICT(session_id) DO NOTHING
                """, finished.id(), finished.problemId(), revisionId, language == null ? null : language.name(),
                finished.startedAt(), finished.finishedAt(), finished.review(), finished.autonomous(),
                reflectionLength, concept, status, classification.sourceVersion(), classification.version(),
                classification.provenance(), capture == null ? null : capture.reviewedSource(),
                OBSERVATION_POLICY, decision, category, db.encode(reasons), evidenceNode.toString());
    }

    List<LearningObservation> learningObservations(Integer problemId) {
        String where = problemId == null ? "" : "WHERE problem_id=? ";
        Object[] args = problemId == null ? new Object[]{} : new Object[]{problemId};
        return db.sql.query("""
                SELECT id,session_id,problem_id,revision_id,language,started_at,finished_at,is_review,autonomous,
                    reflection_length,concept,classification_status,classification_source_version,classification_version,
                    classification_provenance,reviewed_source,policy_version,decision,category,reasons,evidence,created_at
                FROM learning_observation
                """ + where + "ORDER BY finished_at ASC,session_id ASC", this::learningObservationRow, args);
    }

    private LearningObservation learningObservationRow(ResultSet row, int ignored) throws SQLException {
        String language = row.getString("language");
        JsonNode reasons = db.node(row, "reasons");
        List<String> reasonList = reasons == null ? List.of()
                : reasons.valueStream().map(JsonNode::asText).toList();
        return new LearningObservation(row.getObject("id", UUID.class), row.getObject("session_id", UUID.class),
                row.getInt("problem_id"), row.getObject("revision_id", UUID.class),
                language == null ? null : Language.valueOf(language),
                row.getObject("started_at", OffsetDateTime.class), row.getObject("finished_at", OffsetDateTime.class),
                row.getBoolean("is_review"), row.getObject("autonomous", Boolean.class), row.getInt("reflection_length"),
                row.getString("concept"), row.getString("classification_status"),
                row.getString("classification_source_version"), row.getString("classification_version"),
                row.getString("classification_provenance"), row.getString("reviewed_source"),
                row.getString("policy_version"), row.getString("decision"), row.getString("category"),
                reasonList, db.node(row, "evidence"), row.getObject("created_at", OffsetDateTime.class));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Dashboard dashboard() {
        Preferences prefs = workspace().preferences();
        var classified = catalog.classifiedForLearning();
        Challenge resume = db.one("""
                SELECT p.id,p.title,st.review_at FROM draft d JOIN problem p ON p.id=d.problem_id
                LEFT JOIN study st ON st.problem_id=p.id ORDER BY d.updated_at DESC LIMIT 1
                """, this::challenge);
        List<Challenge> due = db.sql.query("""
                SELECT p.id,p.title,st.review_at FROM study st JOIN problem p ON p.id=st.problem_id
                WHERE st.review_at<=CURRENT_DATE ORDER BY st.review_at,p.id LIMIT 40
                """, this::challenge);
        var recent = activityEvidence();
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
                  (SELECT count(DISTINCT e.problem_id)
                """ + CASE_RELATIONS + " WHERE " + CORRECTION_MATCH
                + " AND EXISTS (SELECT 1 " + CORRECTION_WITNESS + ")) AS corrections",
                (r, n) -> new Weekly(r.getInt(1), r.getInt(2), r.getInt(3), r.getInt(4), r.getInt(5)));
        return new Dashboard(resume, due, suggestions, skills, observations, activeSession(), week, RULE_VERSION);
    }

    private List<Evidence> activityEvidence() {
        return db.sql.query("SELECT " + CASE_COLUMNS + """
                FROM execution e JOIN revision er ON er.id=e.revision_id
                JOIN LATERAL (
                    SELECT test_id,attempt_id,result FROM execution_case
                    WHERE execution_id=e.id AND result->>'outcome' NOT IN ('SERVICE_ERROR','CANCELED')
                    ORDER BY position LIMIT 1
                ) c ON true JOIN test_case t ON t.id=c.test_id
                WHERE e.state='DONE' AND e.finished_at>now()-interval '60 days'
                ORDER BY e.finished_at DESC,e.id LIMIT 300
                """, this::evidence);
    }

    private List<SessionEvidence> evidenceSessions() {
        return db.sql.query("""
                WITH eligible AS (
                    SELECT s.problem_id, s.review, s.started_at, s.finished_at FROM practice_session s
                    JOIN revision r ON r.id=s.revision_id
                    JOIN problem_source src ON src.problem_id=s.problem_id AND src.current
                     WHERE %s AND EXISTS (SELECT 1 %s)
                 )
                 SELECT problem_id, MAX(started_at) FILTER (WHERE review)
                    > MIN(finished_at) FILTER (WHERE NOT review) AS subsequent_review
                FROM eligible GROUP BY problem_id HAVING bool_or(NOT review)
                """.formatted(SESSION_RULE, SESSION_WITNESS),
                (r, n) -> new SessionEvidence(r.getInt("problem_id"), r.getBoolean("subsequent_review")));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    ProblemEvidence problemEvidence(int problemId, int page) {
        var classification = catalog.evidenceClassification(problemId);
        boolean reviewed = "REVIEWED".equals(classification.status());
        var firstPractice = reviewed ? db.one("""
                SELECT s.id,s.finished_at FROM practice_session s
                JOIN revision r ON r.id=s.revision_id JOIN problem_source src ON src.problem_id=s.problem_id AND src.current
                WHERE s.problem_id=? AND NOT s.review AND %s AND EXISTS (SELECT 1 %s)
                ORDER BY s.finished_at,s.id LIMIT 1
                """.formatted(SESSION_RULE, SESSION_WITNESS), (row, n) ->
                new PracticeAnchor(row.getObject("id", UUID.class), row.getObject("finished_at", OffsetDateTime.class)),
                problemId) : null;
        var sessions = db.sql.query("""
                SELECT s.id AS session_id,r.id AS session_revision_id,r.language AS session_language,
                    s.started_at AS session_start,s.finished_at AS session_end,s.review,s.autonomous,
                    src.fingerprint IS NOT NULL AS has_source, %s AS in_window, %s AS reflected, witness.*
                FROM practice_session s LEFT JOIN revision r ON r.id=s.revision_id
                LEFT JOIN problem_source src ON src.problem_id=s.problem_id AND src.current
                LEFT JOIN LATERAL (
                    SELECT %s %s
                    ORDER BY e.finished_at,e.id,c.position LIMIT 1
                ) witness ON true
                WHERE s.problem_id=? AND s.finished_at IS NOT NULL
                ORDER BY s.finished_at DESC,s.id LIMIT ? OFFSET ?
                """.formatted(SESSION_WINDOW, REFLECTION, CASE_COLUMNS, SESSION_WITNESS), (row, n) -> {
            UUID revision = row.getObject("session_revision_id", UUID.class);
            OffsetDateTime started = row.getObject("session_start", OffsetDateTime.class);
            boolean review = row.getBoolean("review");
            Evidence witness = row.getObject("id") == null ? null : evidence(row, n);
            String reason = sessionReason(row, reviewed, revision, witness, firstPractice, started, review);
            return new SessionTrace(row.getObject("session_id", UUID.class), revision,
                    revision == null ? null : Language.valueOf(row.getString("session_language")),
                    started, row.getObject("session_end", OffsetDateTime.class), review, reason, witness, review ? firstPractice : null);
        }, problemId, EVIDENCE_PAGE_SIZE + 1, page * (long) EVIDENCE_PAGE_SIZE);
        var observations = observationGroups(workspace().preferences()).entrySet().stream()
                .filter(entry -> entry.getValue().size() >= 2)
                .map(entry -> new ObservationTrace(entry.getKey(), entry.getValue().size(), entry.getValue().values().stream()
                        .filter(attempt -> attempt.problemId() == problemId).toList()))
                .filter(observation -> !observation.attempts().isEmpty()).toList();
        var activity = reviewed ? activityEvidence().stream()
                .filter(attempt -> attempt.problemId() == problemId).toList() : List.<Evidence>of();
        return new ProblemEvidence(problemId, RULE_VERSION,
                db.sql.queryForObject("SELECT now()", (row, n) -> row.getObject(1, OffsetDateTime.class)), classification,
                activity,
                sessions.stream().limit(EVIDENCE_PAGE_SIZE).toList(), page, sessions.size() > EVIDENCE_PAGE_SIZE,
                correction(problemId), observations);
    }

    private static String sessionReason(ResultSet row, boolean reviewed, UUID revision, Evidence witness,
                                        PracticeAnchor firstPractice, OffsetDateTime started, boolean review) throws SQLException {
        if (!row.getBoolean("in_window")) return "OUTSIDE_WINDOW";
        if (revision == null) return "NO_REVISION";
        if (!reviewed) return "CLASSIFICATION_NOT_REVIEWED";
        if (!row.getBoolean("has_source")) return "NO_CURRENT_SOURCE";
        if (!row.getBoolean("autonomous")) return "AUTONOMY_NOT_DECLARED";
        if (!row.getBoolean("reflected")) return "REFLECTION_TOO_SHORT";
        if (witness == null) return "NO_ELIGIBLE_RUN";
        if (!review) return "ELIGIBLE_PRACTICE";
        return firstPractice != null && started.isAfter(firstPractice.finishedAt()) ? "ELIGIBLE_REVIEW" : "REVIEW_NOT_AFTER_PRACTICE";
    }

    private CorrectionTrace correction(int problemId) {
        var pair = db.one("SELECT witness.attempt_id AS before,c.attempt_id AS after " + CASE_RELATIONS
                + " JOIN LATERAL (SELECT failed.attempt_id " + CORRECTION_WITNESS + """
                    ORDER BY older.finished_at DESC,older.id LIMIT 1
                ) witness ON true
                WHERE e.problem_id=? AND
                """ + CORRECTION_MATCH + " ORDER BY e.finished_at DESC,e.id,c.position LIMIT 1",
                (row, n) -> new CorrectionCases(row.getObject("before", UUID.class), row.getObject("after", UUID.class)), problemId);
        return pair == null ? null : new CorrectionTrace(caseEvidence(pair.before()), caseEvidence(pair.after()));
    }

    private Evidence caseEvidence(UUID attemptId) {
        return db.one("SELECT " + CASE_COLUMNS + CASE_RELATIONS + " WHERE c.attempt_id=?", this::evidence, attemptId);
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

    private Map<String, Map<ObservedCode, Evidence>> observationGroups(Preferences prefs) {
        var candidates = db.sql.query("SELECT " + CASE_COLUMNS + """
                , encode(sha256(convert_to(er.code,'UTF8')),'hex') AS code_hash,
                       c.result->'difference'->>'actualChar' AS actual_char,
                       c.result->'difference'->>'expectedChar' AS expected_char
                """ + CASE_RELATIONS + """
                WHERE e.state='DONE' AND e.finished_at>now()-interval '30 days' AND
                  c.result->>'outcome' IN ('COMPILE_ERROR','RUNTIME_ERROR','DIFFERENT','TIME_LIMIT','MEMORY_LIMIT','OUTPUT_LIMIT')
                ORDER BY e.finished_at DESC,e.id,c.position LIMIT 400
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
        return groups;
    }

    private List<Observation> observations(Preferences prefs) {
        return observationGroups(prefs).entrySet().stream().filter(entry -> entry.getValue().size() >= 2).map(entry -> {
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
        String outcome = row.getString("outcome");
        String comparator = row.getString("comparator");
        JsonNode profile = db.node(row, "profile");
        return new Evidence(row.getObject("id", UUID.class), row.getInt("problem_id"), row.getObject("revision_id", UUID.class),
                row.getObject("finished_at", OffsetDateTime.class), Language.valueOf(row.getString("language")),
                Catalog.evidenceSource(row.getString("source_version")),
                Comparison.VERSION.equals(comparator) ? comparator : "sha256:" + Db.hash(comparator),
                profile != null && profile.isObject() ? Db.hash(profile.toString()) : null,
                new TestEvidence(row.getObject("test_id", UUID.class), row.getObject("attempt_id", UUID.class),
                        row.getString("origin"), outcome != null && EVIDENCE_OUTCOMES.contains(outcome) ? outcome : "UNKNOWN"));
    }

    private Challenge challenge(ResultSet row, int ignored) throws SQLException {
        return new Challenge(row.getInt("id"), row.getString("title"), row.getObject("review_at", LocalDate.class));
    }

    private static ReviewRating parseReviewRating(String value) {
        if (value == null) return null;
        try {
            return ReviewRating.valueOf(value);
        } catch (IllegalArgumentException ignored) {
            throw Api.invalid("La valoración del repaso debe ser AGAIN, HARD, GOOD o EASY.");
        }
    }

    private Session sessionRow(ResultSet row, int ignored) throws SQLException {
        return new Session(row.getObject("id", UUID.class), row.getInt("problem_id"), row.getObject("revision_id", UUID.class),
                row.getString("goal"), row.getInt("minutes"), row.getBoolean("review"), row.getString("reflection"),
                row.getObject("autonomous", Boolean.class), row.getObject("started_at", OffsetDateTime.class),
                row.getObject("finished_at", OffsetDateTime.class),
                ReviewRating.parse(row.getString("review_rating")));
    }
}
