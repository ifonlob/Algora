package es.retolab;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class Learning {
    private static final String RULE_VERSION = "pedagogia-v1";
    /** R-507: política del recomendador (reglas explicables, sin ranking probabilístico). */
    static final String SUGGESTION_POLICY = "recomendaciones-v2";
    static final String OBSERVATION_POLICY = "oportunidades-v2";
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
              AND (s.paused_periods @> e.created_at) IS NOT TRUE
              AND (s.paused_periods @> e.finished_at) IS NOT TRUE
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
                       boolean allowAi, @NotNull @Size(max = 20) List<@Size(max = 32) String> dismissed,
                       @Pattern(regexp = "hibrido-v2|recomendaciones-v2") String recommender) {
        public Preferences {
            if (recommender == null) recommender = "hibrido-v2";
        }
        static Preferences defaults() {
            return new Preferences("", 25, List.of(), List.of(2, 7, 21), false, List.of(), "hibrido-v2");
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
                   ReviewRating reviewRating, Integer startLevel, String startConcept,
                   String startClassificationVersion, OffsetDateTime pausedAt) {}
    record Skill(String name, String level, List<Integer> practiced, List<Integer> autonomous, List<Integer> reviewed) {}
    record TestEvidence(UUID testId, UUID attemptId, String origin, String outcome) {}
    record Evidence(UUID runId, int problemId, UUID revisionId, OffsetDateTime at, Language language,
                    String sourceVersion, String comparator, String profileVersion, TestEvidence test) {}
    record Observation(String category, String label, int frequency, String confidence, List<Evidence> attempts) {}
    /**
     * Sugerencia auditable (R-507). Los cinco primeros componentes son el contrato
     * heredado; los aditivos son {@code family} (REVIEW/REINFORCE/NEXT),
     * {@code policyVersion} ({@code recomendaciones-v2}), {@code reasonCodes}
     * (códigos estables que dispararon la regla), {@code concept} (concepto
     * primario {@code concepts[0]} de la clasificación revisada) y
     * {@code factors} (valores calculados de esos códigos). El texto
     * {@code reason} se deriva de los códigos/factores, no es independiente.
     */
    record Suggestion(String kind, Integer problemId, String title, String reason, List<Evidence> evidence,
                      String family, String policyVersion, List<String> reasonCodes, String concept,
                      List<String> factors) {}
    record Challenge(int id, String title, LocalDate reviewAt) {}
    record Weekly(int executions, int hints, int reflections, int reviews, int corrections) {}
    record Dashboard(Challenge resume, List<Challenge> reviews, List<Suggestion> suggestions, List<Skill> skills,
                     List<Observation> observations, Session active, Weekly week, String ruleVersion,
                     String suggestionPolicy) {}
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
                               OffsetDateTime createdAt, Integer startLevel, String startConcept,
                               String startClassificationVersion) {}
    private record WitnessCapture(UUID runId, UUID attemptId, UUID testId, String outcome) {}
    private record ClassificationCapture(boolean stale, String reviewedSource) {}
    /** Foto única de captura (fase 4, #58): clasificación, stale y reviewed_source del mismo corte. */
    private record CaptureSnapshot(Catalog.ClassificationEvidence classification, boolean stale, String reviewedSource) {}
    private record Activity(Catalog.Problem problem, List<Evidence> runs, Set<Integer> autonomous, Set<Integer> reviewed) {}
    private record Eligible(Activity activity, String primary, List<String> concepts) {}
    /** Resultado interno de v2 (R-507): sugerencias elegidas y, por familia, el pool ordenado del que salieron. */
    private record SuggestionComputation(List<Suggestion> suggestions, List<Eligible> reviewPool,
                                         List<Eligible> reinforcePool, List<Eligible> nextPool, List<Eligible> eligible) {}
    /**
     * Candidato de la foto híbrida (R-609): el pool ya ordenado por v2 dentro de
     * su familia ({@code baseOrder} = puesto en ese pool), con la fecha de
     * repaso vigente (futura incluida, no solo vencidos) y la última actividad
     * de la ventana de 60 días de R-507 (nula si no hubo ejecuciones en ella).
     */
    record HybridSource(int problemId, String title, String family, String primaryConcept,
                        LocalDate reviewAt, OffsetDateTime lastActivityAt, int baseOrder) {}
    /**
     * Foto de datos del comparador sombra R-609: pools v2, sugerencias v2
     * elegidas y preferencias. {@code fsrsByProblem} (K1) es la única lectura
     * FSRS de la foto, por problema elegible sin fecha vigente: la consumen
     * el pool REVIEW de {@link #hybridSnapshot} y {@code HybridShadow} sin
     * releer {@code FsrsShadow.readState} para el mismo candidato.
     */
    record HybridSnapshot(List<HybridSource> candidates, List<Suggestion> v2Suggestions,
                          Preferences preferences, OffsetDateTime computedAt, boolean coldStart,
                          Map<Integer, FsrsShadow.ProblemShadow> fsrsByProblem) {
        HybridSnapshot {
            fsrsByProblem = fsrsByProblem == null ? Map.of() : Map.copyOf(fsrsByProblem);
        }
    }
    private record ActivityData(Challenge resume, List<Challenge> due, Map<Integer, LocalDate> dueDates,
                                List<Activity> activity, List<Skill> skills, List<Observation> observations) {}
    private record SessionEvidence(int problemId, boolean subsequentReview) {}
    private record CorrectionCases(UUID before, UUID after) {}

    private final Db db;
    private final Catalog catalog;
    private final Practice practice;
    private final EloShadow elo;
    private final FsrsShadow fsrs;

    Learning(Db db, Catalog catalog, Practice practice) {
        this(db, catalog, practice, new EloShadow(db, catalog), new FsrsShadow(db));
    }

    @Autowired
    Learning(Db db, Catalog catalog, Practice practice, EloShadow elo, FsrsShadow fsrs) {
        this.db = db;
        this.catalog = catalog;
        this.practice = practice;
        this.elo = elo;
        this.fsrs = fsrs != null ? fsrs : new FsrsShadow(db);
    }

    void rebuildEloAfterRestore() {
        elo.rebuildAfterRestore();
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
        return db.one("SELECT * FROM practice_session WHERE finished_at IS NULL AND paused_at IS NULL", this::sessionRow);
    }

    List<Session> pausedSessions() {
        return db.sql.query("""
                SELECT * FROM practice_session WHERE finished_at IS NULL AND paused_at IS NOT NULL
                ORDER BY paused_at DESC, id
                """, this::sessionRow);
    }

    Session lockSession(UUID id) {
        Session current = db.one("SELECT * FROM practice_session WHERE id=? FOR UPDATE", this::sessionRow, id);
        if (current == null) throw Api.missing("No existe la sesión.");
        return current;
    }

    Session switchSession(UUID generation, UUID previous, java.util.function.Supplier<Session> open) {
        return switchSession(generation, previous, ignored -> false, open);
    }

    Session switchSession(UUID generation, UUID previous, java.util.function.Predicate<UUID> replay,
                          java.util.function.Supplier<Session> open) {
        if (previous == null) return open.get();
        // Serializa el cambio con las escrituras del cuaderno. Los db.write
        // anidados participan en la misma transacción (también la elección).
        return db.replace(generation, () -> {
            var current = activeSession();
            if (current != null && replay.test(current.id())) return open.get();
            if (current == null || !current.id().equals(previous)) {
                throw Api.conflict("La sesión activa cambió. Comprueba qué reto está abierto antes de cambiar.");
            }
            pauseSession(previous, generation);
            return open.get();
        });
    }

    Session pauseSession(UUID id, UUID generation) {
        return db.write(generation, () -> {
            Session current = lockSession(id);
            if (current.finishedAt() != null) throw Api.conflict("La sesión ya está cerrada.");
            if (current.pausedAt() != null) return current;
            return db.one("UPDATE practice_session SET paused_at=statement_timestamp() WHERE id=? RETURNING *",
                    this::sessionRow, id);
        });
    }

    Session resumeSession(UUID id, UUID generation) {
        try {
            return db.write(generation, () -> {
                Session current = lockSession(id);
                if (current.finishedAt() != null) throw Api.conflict("La sesión ya está cerrada.");
                if (current.pausedAt() == null) return current;
                // El índice de activa arbitra también dos reanudaciones de filas distintas.
                return db.one("""
                        UPDATE practice_session SET paused_at=NULL,
                            paused_periods=coalesce(paused_periods, '{}'::tstzmultirange)
                                + tstzmultirange(tstzrange(paused_at, statement_timestamp(), '[)'))
                        WHERE id=? RETURNING *
                        """, this::sessionRow, id);
            });
        } catch (org.springframework.dao.DuplicateKeyException conflict) {
            throw Api.conflict("Pausa o termina la sesión activa antes de reanudar otra.");
        }
    }

    List<Session> sessions(int page) {
        return db.sql.query("SELECT * FROM practice_session ORDER BY started_at DESC LIMIT 30 OFFSET ?",
                this::sessionRow, page * 30L);
    }

    Session startSession(UUID generation, StartSession input) {
        Db.checkedText(input.goal(), 1000, "El objetivo");
        return db.write(generation, () -> {
            practice.requireProblem(input.problemId());
            // Foto inicial (corrección G): en esta misma transacción de escritura
            // se congela la clasificación REVISADA vigente en este instante
            // (nivel, versión —la misma huella que Catalog.reviewedLevel— y
            // concepto primario). Sin revisión utilizable va todo a NULL:
            // jamás una estimación provisional, que podría ser posterior a la
            // decisión de abrir la sesión. Así queda también para las sesiones
            // iniciadas vía AdaptiveDecisions, que pasan por aquí.
            // Ventana READ COMMITTED (P3c): la transacción de escritura corre
            // con el aislamiento por defecto y el SELECT de
            // evidenceClassification es una foto coherente de un único
            // instante (el de esa sentencia), pero no bloquea la fila de
            // clasificación: una reclasificación concurrente que commitee
            // entre ese SELECT y el INSERT no se ve en esta foto (la verá la
            // sesión siguiente). La foto es, sin excepción, la vigente al
            // ejecutar el SELECT de apertura, nunca una posterior al inicio.
            Catalog.ClassificationEvidence reviewed = catalog.evidenceClassification(input.problemId());
            Integer startLevel = null;
            String startConcept = null;
            String startVersion = null;
            String primary = "REVIEWED".equals(reviewed.status()) && reviewed.level() != null
                    && reviewed.version() != null && !reviewed.concepts().isEmpty()
                    ? reviewed.concepts().getFirst() : null;
            // P3(a): primario ausente o degenerado (vacío/>150) anula la
            // tripleta completa; jamás una foto parcial nivel+versión sin
            // concepto, que la evaluación temporal trataría como utilizable
            // a medias (ancla sí, concepto no).
            if (primary != null && !primary.isBlank()
                    && primary.length() <= Catalog.MAX_CONCEPT_LENGTH) {
                startLevel = reviewed.level();
                startVersion = reviewed.version();
                startConcept = primary;
            }
            Session session = db.one("""
                    INSERT INTO practice_session(started_at,problem_id,goal,minutes,review,
                        start_level,start_concept,start_classification_version)
                    VALUES (statement_timestamp(),?,?,?,?,?,?,?)
                    ON CONFLICT DO NOTHING RETURNING *
                    """, this::sessionRow, input.problemId(), input.goal(), input.minutes(), input.review(),
                    startLevel, startConcept, startVersion);
            if (session == null) {
                if (Boolean.TRUE.equals(db.sql.queryForObject("""
                        SELECT EXISTS (SELECT FROM practice_session WHERE problem_id=? AND review=?
                            AND finished_at IS NULL AND paused_at IS NOT NULL)
                        """, Boolean.class, input.problemId(), input.review()))) {
                    throw Api.conflict("Esta sesión está en pausa. Reanúdala para continuar.");
                }
                throw Api.conflict("Ya tienes una sesión activa. Páusala o termínala antes de iniciar otra.");
            }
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
            Session current = lockSession(id);
            if (current.finishedAt() != null) return current;
            if (current.pausedAt() != null) throw Api.conflict("Reanuda la sesión antes de cerrarla.");
            if (!current.review() && rating != null) {
                throw Api.invalid("La valoración AGAIN/HARD/GOOD/EASY solo se registra al cerrar un repaso.");
            }
            if (current.review() && (input.code() == null || input.code().isBlank() || input.language() == null)) {
                throw Api.invalid("Cierra el repaso desde su editor para registrar el código y el lenguaje que practicaste.");
            }
            Language language = Language.orJava(input.language());
            String code = input.code();
            // Semántica de cierre (hallazgo B): código OMITIDO (null) recupera
            // el borrador guardado, como hasta ahora (cierre desde Plan o con
            // el editor aún sin enviar su contenido). Código EXPLÍCITAMENTE
            // vacío o solo espacios ("" / "   ") significa «cierro sin
            // código»: NO se recupera ningún borrador y la sesión se cierra
            // sin revisión, de modo que la captura queda EXCLUDED
            // sin_revision en vez de atribuir al cierre un contenido que el
            // usuario acababa de vaciar. Los repasos ya exigen arriba código
            // no blanco, así que esta distinción solo aplica fuera de repaso.
            if (code == null) {
                Practice.Draft draft = input.language() == null ? practice.latestDraft(current.problemId())
                        : practice.draft(current.problemId(), language);
                if (draft != null && draft.code() != null && !draft.code().isBlank()) {
                    code = draft.code();
                    language = draft.language();
                }
            } else if (code.isBlank()) {
                code = null;
            }
            UUID revision = code == null ? null
                    : practice.addRevision(current.problemId(), language, code, "Cierre de sesión", "MANUAL", null).id();
            Session finished = db.one("""
                    UPDATE practice_session SET finished_at=statement_timestamp(),revision_id=?,reflection=?,autonomous=?,review_rating=?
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

    /**
     * Declaración oficial por la API (#108). Un AC <b>nuevo</b> vinculado a una
     * sesión abierta y no pausada la cierra en la misma transacción que el
     * alta: la revisión de cierre lleva el código y lenguaje exactos enviados
     * al juez, la captura de la oportunidad ocurre una sola vez (con su
     * efecto BKT/Elo) y el repaso solo se programa si la declaración lo pide.
     * La autonomía y la reflexión son exclusivamente las declaradas en la
     * propia confirmación ({@code Declare.autonomous/reflection}): un AC
     * nunca convierte por sí solo una sesión en autónoma. Un reintento
     * idempotente ({@code fresh == false}), un AC declarado en pausa, tras el
     * cierre o sin vínculo no cierran ni reescriben nada: se conserva el
     * comportamiento histórico de las oportunidades-v2.
     */
    record OfficialDeclareResult(Practice.Official official, boolean fresh, UUID closedSessionId, String closeReason) {}
    private record CloseOutcome(UUID closedSessionId, String reason) {}

    Practice.Official declareOfficial(int problem, UUID generation, Practice.Declare request) {
        return declareOfficialWithCloseStatus(problem, generation, request).official();
    }

    OfficialDeclareResult declareOfficialWithCloseStatus(int problem, UUID generation, Practice.Declare request) {
        Db.checkedText(request.reflection(), 16000, "La reflexión");
        ReviewRating rating = parseReviewRating(request.reviewRating());
        if (rating != null && (request.verdict() != Practice.Verdict.AC || request.sessionId() == null)) {
            throw Api.invalid("La valoración del repaso solo se registra al cerrar un repaso con un AC vinculado a su sesión.");
        }
        return db.write(generation, () -> {
            var outcome = practice.declareOutcome(problem, generation, request);
            if (!outcome.fresh()) {
                return new OfficialDeclareResult(outcome.official(), false, null, "REPLAY");
            }
            if (request.verdict() != Practice.Verdict.AC) {
                return new OfficialDeclareResult(outcome.official(), true, null, "NOT_AC");
            }
            if (request.sessionId() == null) {
                return new OfficialDeclareResult(outcome.official(), true, null, "NO_SESSION");
            }
            CloseOutcome closed = closeSessionWithSentRevision(problem, generation, request.sessionId(),
                    outcome.official().id(), request.revisionId(), request.reflection(),
                    Boolean.TRUE.equals(request.autonomous()), Boolean.TRUE.equals(request.scheduleReview()), rating);
            return new OfficialDeclareResult(outcome.official(), true, closed.closedSessionId(), closed.reason());
        });
    }

    private boolean isOfficialEligibleForOpenSession(UUID sessionId, UUID officialId) {
        return Boolean.TRUE.equals(db.sql.queryForObject("""
                SELECT EXISTS(
                    SELECT 1 FROM practice_session s
                    JOIN official_result o ON o.id=? AND o.session_id=s.id
                        AND o.problem_id=s.problem_id AND o.verdict='AC'
                    WHERE s.id=? AND s.finished_at IS NULL AND s.paused_at IS NULL
                      AND (s.paused_periods @> o.declared_at) IS NOT TRUE
                      AND (
                          (o.declared_at IS NOT NULL AND o.declared_at >= s.started_at
                              AND o.declared_at <= statement_timestamp())
                          OR (o.declared_at IS NULL
                              AND o.submitted_on <= (statement_timestamp() AT TIME ZONE 'UTC')::date)
                      )
                )
                """, Boolean.class, officialId, sessionId));
    }

    /**
     * Cierra la sesión indicada con el código exacto de la revisión enviada
     * al juez, reutilizando el cierre normal (revisión de cierre nueva,
     * captura única y, en su caso, limpieza/programación del repaso). Devuelve
     * {@code false} sin efectos si la sesión ya está cerrada, en pausa, es de
     * otro reto, el oficial no es cronológicamente elegible bajo lock o la
     * revisión enviada no tiene código utilizable. La transacción es la del
     * llamante ({@code endSession} participa en ella).
     */
    private CloseOutcome closeSessionWithSentRevision(int problem, UUID generation, UUID sessionId, UUID officialId,
                                                    UUID revisionId, String reflection, boolean autonomous,
                                                    boolean scheduleReview, ReviewRating rating) {
        Session current = lockSession(sessionId);
        if (current.problemId() != problem) {
            if (rating != null) throw Api.invalid("La sesión indicada no pertenece a este reto.");
            return new CloseOutcome(null, "OTHER_PROBLEM");
        }
        if (rating != null && !current.review()) {
            throw Api.invalid("La valoración AGAIN/HARD/GOOD/EASY solo se registra al cerrar un repaso.");
        }
        if (current.finishedAt() != null) {
            if (rating != null) {
                throw Api.conflict("La sesión de repaso ya está cerrada; no se pudo registrar la valoración.");
            }
            return new CloseOutcome(null, "ALREADY_CLOSED");
        }
        if (current.pausedAt() != null) {
            if (rating != null) {
                throw Api.conflict("Reanuda la sesión de repaso antes de registrar la valoración.");
            }
            return new CloseOutcome(null, "PAUSED");
        }
        if (!isOfficialEligibleForOpenSession(sessionId, officialId)) {
            if (rating != null) {
                throw Api.conflict("La sesión de repaso no es elegible para registrar la valoración.");
            }
            return new CloseOutcome(null, "CHRONOLOGY_INELIGIBLE");
        }
        Practice.Revision sent = practice.revision(problem, revisionId);
        if (sent.code() == null || sent.code().isBlank()) {
            if (rating != null) {
                throw Api.conflict("La revisión enviada no tiene código utilizable para cerrar el repaso.");
            }
            return new CloseOutcome(null, "NO_CODE");
        }
        endSession(sessionId, generation, new EndSession(reflection == null ? "" : reflection,
                autonomous, scheduleReview, sent.code(), sent.language(), rating == null ? null : rating.name()));
        return new CloseOutcome(sessionId, "CLOSED");
    }

    /**
     * Recuperación segura de AC anteriores a #108 (#108): cierra, una sola
     * vez y con la revisión exacta ya aceptada, las sesiones que quedaron
     * abiertas pese a tener un AC vinculado registrado. Idempotente: las
     * sesiones cerradas (incluidas las ya capturadas como EXCLUDED, que no se
     * reescriben) y las pausadas quedan fuera; repetir la llamada no duplica
     * oficiales, intentos, observaciones ni actualizaciones BKT/Elo. Sin
     * declaración de autonomía ni repaso: es un cierre administrativo.
     */
    List<UUID> recoverConfirmedAcSessions(UUID generation) {
        return db.write(generation, () -> {
            var candidates = db.sql.query("""
                    SELECT s.id AS session_id, o.id AS official_id, o.revision_id AS revision_id, r.code AS code
                    FROM practice_session s
                    JOIN official_result o ON o.session_id=s.id AND o.problem_id=s.problem_id AND o.verdict='AC'
                    JOIN revision r ON r.problem_id=o.problem_id AND r.id=o.revision_id
                    WHERE s.finished_at IS NULL AND s.paused_at IS NULL
                      AND (s.paused_periods @> o.declared_at) IS NOT TRUE
                      AND (
                          (o.declared_at IS NOT NULL AND o.declared_at >= s.started_at
                              AND o.declared_at <= statement_timestamp())
                          OR (o.declared_at IS NULL
                              AND o.submitted_on <= (statement_timestamp() AT TIME ZONE 'UTC')::date)
                      )
                    ORDER BY s.id, o.declared_at NULLS LAST, o.id
                    """, (row, n) -> new AcCandidate(row.getObject("session_id", UUID.class),
                    row.getObject("official_id", UUID.class), row.getObject("revision_id", UUID.class),
                    row.getString("code")));
            var bySession = new java.util.LinkedHashMap<UUID, List<AcCandidate>>();
            for (var candidate : candidates) {
                if (candidate.code() == null || candidate.code().isBlank()) continue;
                bySession.computeIfAbsent(candidate.sessionId(), ignored -> new ArrayList<>()).add(candidate);
            }
            var closed = new ArrayList<UUID>();
            for (var entry : bySession.entrySet()) {
                Session current = lockSession(entry.getKey());
                if (current.finishedAt() != null || current.pausedAt() != null) continue;
                for (var candidate : entry.getValue()) {
                    if (closeSessionWithSentRevision(current.problemId(), generation, candidate.sessionId(),
                            candidate.officialId(), candidate.revisionId(), "", false, false, null).closedSessionId() != null) {
                        closed.add(candidate.sessionId());
                        break;
                    }
                }
            }
            return List.copyOf(closed);
        });
    }

    private record AcCandidate(UUID sessionId, UUID officialId, UUID revisionId, String code) {}

    // R-601 (oportunidades-v2 desde fase 6): captura en modo sombra, misma transacción que el cierre.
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
        // Fase 6 (#60) + corrección A (oportunidades-v2): testigo oficial
        // elegible = AC declarado ANTES del cierre y (a) sobre la revisión
        // EXACTA de la sesión, o (b) vinculado explícitamente a esta sesión
        // (session_id), con la revisión enviada de igual código y lenguaje
        // que la revisión de cierre. La vía (b) es la que hace alcanzable el
        // AC en el cierre normal: cerrar crea una revisión nueva B, así que
        // el AC sobre la revisión enviada A nunca coincide por UUID; sin
        // session_id tampoco se deduce identidad por igualdad de texto.
        // «Declarado antes del cierre»: declared_at <= finishedAt cuando el
        // instante de registro se conoce (filas desde V15); en legado
        // (declared_at NULL) submitted_on <= fecha UTC de cierre. Un AC
        // declarado en pausa o DESPUÉS del cierre no es testigo aquí ni reescribe esta
        // observación histórica: queda solo en official_result. Otros
        // veredictos (WA/CE/…) no crean testigo ni cuentan como fallo. Si
        // hay testigo local y AC, es UNA sola oportunidad (abajo).
        UUID officialId = revisionId == null ? null : db.one("""
                SELECT candidates.id FROM (
                    SELECT o.id AS id, 0 AS priority, o.submitted_on, o.declared_at
                    FROM official_result o
                    WHERE o.problem_id=? AND o.revision_id=? AND o.verdict='AC'
                      AND ((o.declared_at IS NOT NULL AND o.declared_at<=?)
                           OR (o.declared_at IS NULL AND o.submitted_on<=?))
                    UNION ALL
                    SELECT o.id, 1, o.submitted_on, o.declared_at
                    FROM official_result o
                    JOIN revision sent ON sent.id=o.revision_id
                    JOIN revision closing ON closing.id=?
                    WHERE o.problem_id=? AND o.session_id=? AND o.verdict='AC'
                      AND sent.language=closing.language AND sent.code=closing.code
                      AND ((o.declared_at IS NOT NULL AND o.declared_at<=?)
                           OR (o.declared_at IS NULL AND o.submitted_on<=?))
                ) candidates
                JOIN practice_session s ON s.id=?
                WHERE (s.paused_periods @> candidates.declared_at) IS NOT TRUE
                  AND (candidates.declared_at IS NULL OR candidates.declared_at >= s.started_at)
                ORDER BY priority,submitted_on,candidates.id LIMIT 1
                """, (row, n) -> row.getObject("id", UUID.class), finished.problemId(), revisionId,
                finished.finishedAt(), finished.finishedAt()
                        .withOffsetSameInstant(java.time.ZoneOffset.UTC).toLocalDate(),
                revisionId, finished.problemId(), finished.id(), finished.finishedAt(),
                finished.finishedAt().withOffsetSameInstant(java.time.ZoneOffset.UTC).toLocalDate(), finished.id());
        // Una sola consulta/foto para clasificación + versión + reviewed_source/stale:
        // dos sentencias separadas podían mezclar cortes si la clasificación cambiaba
        // entre ambas. La semántica replicada es la exacta de Catalog.evidenceClassification
        // y de la anterior condición stale (mismas tres condiciones de needsReview).
        var snapshot = db.one("""
                SELECT p.pedagogy,p.reviewed_source,p.catalog_topics,s.fingerprint,
                    s.metadata AS source_metadata,st.classification AS personal_classification,
                    st.classification_source_version
                FROM problem p LEFT JOIN problem_source s ON s.problem_id=p.id AND s.current
                LEFT JOIN study st ON st.problem_id=p.id WHERE p.id=?
                """, (row, n) -> captureSnapshot(
                nonNullJson(db.node(row, "pedagogy")), row.getString("reviewed_source"),
                nonNullJson(db.node(row, "catalog_topics")), row.getString("fingerprint"),
                nonNullJson(db.node(row, "source_metadata")),
                nonNullJson(db.node(row, "personal_classification")),
                row.getString("classification_source_version")),
                finished.problemId());
        if (snapshot == null) throw Api.missing("El reto no está en tu catálogo. Carga su ficha con el enlace oficial.");
        var classification = snapshot.classification();
        var capture = new ClassificationCapture(snapshot.stale(), snapshot.reviewedSource());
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
        } else if (witness == null && officialId == null) {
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
            if (officialId != null) item.put("officialId", officialId.toString());
        } else if (officialId != null) {
            // Solo AC: outcome oficial sin attemptId inventado; la dedup de
            // fase 4 usa official:{id} como testigo propio estable
            // (BktShadow.attemptIdOf).
            var item = evidenceNode.addObject();
            item.put("officialId", officialId.toString());
            item.put("outcome", "AC");
        }
        int reflectionLength = finished.reflection() == null ? 0 : finished.reflection().strip().length();
        int inserted = db.sql.update("""
                INSERT INTO learning_observation(session_id,problem_id,revision_id,language,started_at,finished_at,
                    is_review,autonomous,reflection_length,concept,classification_status,classification_source_version,
                    classification_version,classification_provenance,reviewed_source,policy_version,decision,category,
                    reasons,evidence,start_level,start_concept,start_classification_version)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?::jsonb,?,?,?)
                ON CONFLICT(session_id) DO NOTHING
                """, finished.id(), finished.problemId(), revisionId, language == null ? null : language.name(),
                finished.startedAt(), finished.finishedAt(), finished.review(), finished.autonomous(),
                reflectionLength, concept, status, classification.sourceVersion(), classification.version(),
                classification.provenance(), capture == null ? null : capture.reviewedSource(),
                OBSERVATION_POLICY, decision, category, db.encode(reasons), evidenceNode.toString(),
                finished.startLevel(), finished.startConcept(), finished.startClassificationVersion());
        if (inserted > 0 && !excluded && !finished.review()) {
            elo.afterObservation(finished.id(), classification);
        }
    }

    private static JsonNode nonNullJson(JsonNode node) {
        return node == null || node.isNull() ? null : node;
    }

    private static String jsonText(JsonNode node) {
        return node == null || node.isMissingNode() || node.isNull() ? null : node.asText();
    }

    /** Nivel anclable 1–5, misma regla que Catalog.reviewedDifficultyLevel (privado allí). */
    private static Integer captureLevel(JsonNode classification) {
        if (classification == null) return null;
        JsonNode level = classification.path("level");
        if (!level.isIntegralNumber() || !level.canConvertToInt()) return null;
        int value = level.intValue();
        return value >= 1 && value <= 5 ? value : null;
    }

    /**
     * Replica, sobre la fila cruda de la foto única, la clasificación evidenciable de
     * Catalog (personal ligada a la huella, pedagogía semilla vigente, estimación de
     * enunciado no obsoleta o estimación por categorías) y la condición `stale` de
     * needsReview (pedagogía obsoleta, personal obsoleta o estimación obsoleta).
     */
    private static CaptureSnapshot captureSnapshot(JsonNode pedagogy, String reviewedSource, JsonNode catalogTopics,
                                                   String fingerprint, JsonNode metadata,
                                                   JsonNode personalClassification, String personalSourceVersion) {
        JsonNode personal = Objects.equals(fingerprint, personalSourceVersion) ? personalClassification : null;
        boolean seedHasLevel = pedagogy != null && pedagogy.hasNonNull("level");
        JsonNode reviewed = personal != null ? personal
                : (seedHasLevel && Objects.equals(fingerprint, reviewedSource) ? pedagogy : null);
        String statementHash = catalogTopics == null ? null
                : jsonText(catalogTopics.path("statementEstimate").path("hash"));
        boolean staleEstimate = fingerprint != null && statementHash != null
                && !statementHash.equals(metadata == null ? null : jsonText(metadata.path("statementHash")));
        JsonNode estimateHolder = catalogTopics == null ? null : catalogTopics.path("statementEstimate");
        JsonNode statementEstimate = staleEstimate || estimateHolder == null ? null
                : nonNullJson(estimateHolder.get("estimate"));
        JsonNode catalogEstimate = catalogTopics == null ? null : nonNullJson(catalogTopics.get("estimate"));
        JsonNode classification = reviewed != null ? reviewed
                : (statementEstimate != null ? statementEstimate : catalogEstimate);
        // Catalog convierte a null una clasificación sin nivel presente (problemRow).
        if (classification != null && !classification.hasNonNull("level")) classification = null;
        boolean provisional = classification != null && reviewed == null;
        String provenance = null;
        if (provisional) {
            provenance = statementEstimate != null ? "Estimación a partir del enunciado"
                    : "Estimación por categorías oficiales";
        } else if (classification != null) {
            provenance = classification.has("id") ? "Revisión inicial de Algora" : "Revisión personal";
        }
        String source = Catalog.evidenceSource(fingerprint);
        Catalog.ClassificationEvidence evidence;
        if (classification == null) {
            evidence = new Catalog.ClassificationEvidence("UNCLASSIFIED", source, null, List.of(), null, null);
        } else if (provisional) {
            evidence = new Catalog.ClassificationEvidence("PROVISIONAL", source, null, List.of(), null, provenance);
        } else {
            evidence = new Catalog.ClassificationEvidence("REVIEWED", source, Db.hash(classification.toString()),
                    classification.path("concepts").valueStream().map(JsonNode::asText).toList(),
                    captureLevel(classification), provenance);
        }
        boolean stale = (pedagogy != null && fingerprint != null && !Objects.equals(reviewedSource, fingerprint))
                || (personalClassification != null && !Objects.equals(fingerprint, personalSourceVersion))
                || staleEstimate;
        return new CaptureSnapshot(evidence, stale, reviewedSource);
    }

    List<LearningObservation> learningObservations(Integer problemId) {
        String where = problemId == null ? "" : "WHERE problem_id=? ";
        Object[] args = problemId == null ? new Object[]{} : new Object[]{problemId};
        return db.sql.query("""
                SELECT id,session_id,problem_id,revision_id,language,started_at,finished_at,is_review,autonomous,
                    reflection_length,concept,classification_status,classification_source_version,classification_version,
                    classification_provenance,reviewed_source,policy_version,decision,category,reasons,evidence,created_at,
                    start_level,start_concept,start_classification_version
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
                reasonList, db.node(row, "evidence"), row.getObject("created_at", OffsetDateTime.class),
                row.getObject("start_level", Integer.class), row.getString("start_concept"),
                row.getString("start_classification_version"));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Dashboard dashboard() {
        Preferences prefs = workspace().preferences();
        var data = activityData(prefs);
        var suggestions = suggestions(data.activity(), data.due(), data.dueDates(), data.observations(), data.skills(), prefs);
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
        return new Dashboard(data.resume(), data.due(), suggestions, data.skills(), data.observations(), activeSession(), week, RULE_VERSION,
                SUGGESTION_POLICY);
    }

    /**
     * Foto de actividad común de {@link #dashboard()} y de la comparativa
     * híbrida en sombra (R-609): las mismas consultas y reglas vigentes, para
     * que ambas comparaciones lean la misma foto de datos. Extraída sin
     * cambiar ninguna consulta.
     */
    private ActivityData activityData(Preferences prefs) {
        var classified = catalog.classifiedForLearning();
        Challenge resume = db.one("""
                SELECT p.id,p.title,st.review_at FROM draft d JOIN problem p ON p.id=d.problem_id
                LEFT JOIN study st ON st.problem_id=p.id ORDER BY d.updated_at DESC LIMIT 1
                """, this::challenge);
        // I1: sin LIMIT previo al filtro de elegibilidad de computeSuggestions
        // (muestra, nivel, no aparcado): truncar aquí expulsaba vencidos
        // activos tras 40 aparcados. Se leen todos en el mismo orden.
        List<Challenge> due = db.sql.query("""
                SELECT p.id,p.title,st.review_at FROM study st JOIN problem p ON p.id=st.problem_id
                WHERE st.review_at<=CURRENT_DATE ORDER BY st.review_at,p.id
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
        Map<Integer, LocalDate> dueDates = new LinkedHashMap<>();
        db.sql.query("""
                SELECT problem_id,review_at FROM study
                WHERE review_at<=CURRENT_DATE ORDER BY review_at,problem_id
                """, (row, n) -> {
            Integer problemId = row.getInt(1);
            dueDates.put(problemId, row.getObject(2, LocalDate.class));
            return problemId;
        });
        return new ActivityData(resume, due, dueDates, activity, skills, observations);
    }

    /**
     * Foto para la comparativa híbrida en sombra (R-609): los pools por
     * familia ya ordenados por {@code recomendaciones-v2} (el primer elemento
     * de cada pool es, por construcción, la sugerencia v2 de esa familia) más
     * las sugerencias v2 elegidas. Solo lectura: no escribe nada y no altera
     * {@link #dashboard()} ni las reglas {@code pedagogia-v1}. La fecha de
     * repaso de cada candidato es la vigente en {@code study} (incluidas las
     * futuras, que v2 no lista como vencidas) y la última actividad es la de
     * la ventana de 60 días ya usada por v2.
     *
     * <p>Pool REVIEW híbrido (no el de v2): al pool convencional —cuya primera
     * {@code Suggestion} v2 sigue intacta en {@code v2Suggestions} para comparar—
     * se incorporan los elegibles <b>sin</b> {@code study.review_at} cuya
     * propuesta FSRS (replay con el {@code computedAt} de esta foto) esté
     * vencida o sea hoy, ordenados junto a los convencionales por fecha
     * efectiva (la vigente, o la propuesta cuando falta) y problema. Un reto ya
     * en el pool convencional no se duplica; una fecha vigente futura nunca es
     * sustituida por FSRS (la fecha vigente manda y el reto ni siquiera se
     * evalúa por FSRS); sin valoración no hay propuesta ni entrada. En el
     * {@code HybridSource} resultante, {@code reviewAt} sigue siendo la fecha
     * vigente (nula para los incorporados por FSRS: el factor {@code repaso}
     * deriva su fecha efectiva de la misma propuesta en {@code HybridShadow}).
     * Nada de esto escribe {@code study.review_at}.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    HybridSnapshot hybridSnapshot(OffsetDateTime computedAt) {
        if (computedAt == null) {
            throw new IllegalArgumentException("La foto híbrida en sombra exige un computedAt explícito.");
        }
        Preferences prefs = workspace().preferences();
        var data = activityData(prefs);
        var computation = computeSuggestions(data.activity(), data.due(), data.dueDates(), data.observations(), data.skills(), prefs);
        Map<Integer, LocalDate> reviewDates = new HashMap<>();
        db.sql.query("SELECT problem_id,review_at FROM study WHERE review_at IS NOT NULL ORDER BY problem_id",
                (row, n) -> {
                    reviewDates.put(row.getInt(1), row.getObject(2, LocalDate.class));
                    return null;
                });
        // K1: una sola lectura FSRS por elegible sin fecha vigente en esta foto.
        var fsrsByProblem = new HashMap<Integer, FsrsShadow.ProblemShadow>();
        for (Eligible eligible : computation.eligible()) {
            int problemId = eligible.activity().problem().id();
            if (reviewDates.get(problemId) == null) {
                fsrsByProblem.put(problemId, fsrs.readState(problemId, computedAt));
            }
        }
        var candidates = new ArrayList<HybridSource>();
        addReviewPool(candidates, computation, reviewDates,
                computedAt.withOffsetSameInstant(java.time.ZoneOffset.UTC).toLocalDate(), fsrsByProblem);
        addPool(candidates, Hybrid.FAMILY_REINFORCE, computation.reinforcePool(), reviewDates);
        addPool(candidates, Hybrid.FAMILY_NEXT, computation.nextPool(), reviewDates);
        boolean cold = candidates.isEmpty() && data.activity().stream().allMatch(a -> a.runs().isEmpty());
        if (cold) {
            // Starter de arranque en frío: nivel 1 sin actividad, por id.
            var starters = computation.eligible().stream().filter(e -> level(e.activity()) == 1)
                    .filter(e -> e.activity().runs().isEmpty())
                    .sorted(Comparator.comparingInt(e -> e.activity().problem().id())).toList();
            addPool(candidates, Hybrid.FAMILY_NEXT, starters, reviewDates);
        } else {
            // Fase 6 (#60): fuera del arranque en frío, una familia híbrida no
            // queda vacía por heredar las exclusiones de señal de v2
            // (objetivo/observación/prerrequisito practicado). REVIEW vacío
            // se respeta: no se inventan vencimientos. Los rellenos no
            // repiten retos ya presentes en otra familia (la composición
            // mostrada deduplica entre familias) y no alteran la referencia
            // v2, que sigue publicándose tal cual en v2Suggestions.
            var used = new HashSet<Integer>();
            candidates.forEach(c -> used.add(c.problemId()));
            if (computation.reinforcePool().isEmpty()) {
                var reinforceFill = computation.eligible().stream()
                        .filter(e -> !used.contains(e.activity().problem().id()))
                        .filter(e -> !e.activity().autonomous().contains(e.activity().problem().id()))
                        .filter(e -> !e.activity().runs().isEmpty())
                        .sorted(Comparator
                                .comparing((Eligible e) -> lastActivity(e),
                                        Comparator.nullsLast(Comparator.reverseOrder()))
                                .thenComparingInt(e -> level(e.activity()))
                                .thenComparingInt(e -> e.activity().problem().id()))
                        .toList();
                addPool(candidates, Hybrid.FAMILY_REINFORCE, reinforceFill, reviewDates);
                reinforceFill.forEach(e -> used.add(e.activity().problem().id()));
            }
            if (computation.nextPool().isEmpty()) {
                var nextFill = computation.eligible().stream()
                        .filter(e -> !used.contains(e.activity().problem().id()))
                        .filter(e -> e.activity().runs().isEmpty())
                        .sorted(Comparator.comparingInt((Eligible e) -> level(e.activity()))
                                .thenComparingInt(e -> e.activity().problem().id()))
                        .toList();
                addPool(candidates, Hybrid.FAMILY_NEXT, nextFill, reviewDates);
            }
            if (candidates.isEmpty()) {
                // Sin candidatos convencionales pero con actividad reciente
                // (no es arranque en frío): exploración NEXT de nivel 1.
                var starters = computation.eligible().stream().filter(e -> level(e.activity()) == 1)
                        .filter(e -> e.activity().runs().isEmpty())
                        .sorted(Comparator.comparingInt(e -> e.activity().problem().id())).toList();
                addPool(candidates, Hybrid.FAMILY_NEXT, starters, reviewDates);
            }
        }
        return new HybridSnapshot(List.copyOf(candidates), computation.suggestions(), prefs, computedAt, cold, fsrsByProblem);
    }

    private static void addPool(List<HybridSource> candidates, String family, List<Eligible> pool,
                                Map<Integer, LocalDate> reviewDates) {
        for (int i = 0; i < pool.size(); i++) {
            Eligible eligible = pool.get(i);
            var problem = eligible.activity().problem();
            candidates.add(new HybridSource(problem.id(), problem.title(), family, eligible.primary(),
                    reviewDates.get(problem.id()), lastActivity(eligible), i));
        }
    }

    private void addReviewPool(List<HybridSource> candidates, SuggestionComputation computation,
                               Map<Integer, LocalDate> reviewDates, LocalDate today,
                               Map<Integer, FsrsShadow.ProblemShadow> fsrsByProblem) {
        record Due(Eligible eligible, LocalDate effective) {}
        var entries = new ArrayList<Due>();
        var conventional = new HashSet<Integer>();
        for (Eligible eligible : computation.reviewPool()) {
            int problemId = eligible.activity().problem().id();
            conventional.add(problemId);
            entries.add(new Due(eligible, reviewDates.get(problemId)));
        }
        for (Eligible eligible : computation.eligible()) {
            int problemId = eligible.activity().problem().id();
            if (conventional.contains(problemId)) {
                continue; // ya está en el pool convencional: sin duplicar
            }
            if (reviewDates.get(problemId) != null) {
                continue; // fecha vigente presente (futura incluida): manda y nunca se sustituye por FSRS
            }
            var shadow = fsrsByProblem.get(problemId);
            if (shadow == null || !FsrsShadow.STATUS_CON_PROPUESTA.equals(shadow.status())
                    || shadow.proposedReviewAt() == null
                    || shadow.proposedReviewAt().isAfter(today)) {
                continue; // sin valoración utilizable o propuesta aún futura
            }
            entries.add(new Due(eligible, shadow.proposedReviewAt()));
        }
        entries.sort(Comparator.comparing(Due::effective, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparingInt(entry -> entry.eligible().activity().problem().id()));
        for (int i = 0; i < entries.size(); i++) {
            Eligible eligible = entries.get(i).eligible();
            var problem = eligible.activity().problem();
            // reviewAt conserva la fecha vigente (nula en los incorporados por FSRS).
            candidates.add(new HybridSource(problem.id(), problem.title(), Hybrid.FAMILY_REVIEW,
                    eligible.primary(), reviewDates.get(problem.id()), lastActivity(eligible), i));
        }
    }

    private static OffsetDateTime lastActivity(Eligible eligible) {
        return eligible.activity().runs().stream()
                .map(Evidence::at).filter(java.util.Objects::nonNull).max(OffsetDateTime::compareTo).orElse(null);
    }

    private List<Evidence> activityEvidence() {
        // Fase 6 (#60): actividad por reto (3 últimas ejecuciones de cada
        // problema en la ventana de 60 días), sin tope global que expulse a
        // un reto practicado hace días si hubo >300 ejecuciones posteriores
        // en otros retos (falso «sin actividad reciente»/novedad 1).
        return db.sql.query("SELECT * FROM (SELECT " + CASE_COLUMNS + """
                , ROW_NUMBER() OVER (PARTITION BY e.problem_id
                    ORDER BY e.finished_at DESC,e.id DESC) AS rn
                FROM execution e JOIN revision er ON er.id=e.revision_id
                JOIN LATERAL (
                    SELECT test_id,attempt_id,result FROM execution_case
                    WHERE execution_id=e.id AND result->>'outcome' NOT IN ('SERVICE_ERROR','CANCELED')
                    ORDER BY position LIMIT 1
                ) c ON true JOIN test_case t ON t.id=c.test_id
                WHERE e.state='DONE' AND e.finished_at>now()-interval '60 days'
                ) ranked WHERE ranked.rn<=3
                ORDER BY finished_at DESC,id DESC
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
                ORDER BY e.finished_at DESC,e.id,c.position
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

    /**
     * Recomendador determinista R-507, política {@code recomendaciones-v2}.
     *
     * <p>No cambia qué cuenta como evidencia: reutiliza {@code pedagogia-v1}
     * (ventana de 60 días, sesión con testigo MATCH, reflexión ≥25 y autonomía
     * declarada vía {@link #evidenceSessions()}; observaciones de 30 días vía
     * {@link #observations(Preferences)}; actividad de 60 días vía
     * {@link #activityEvidence()}) y no consume BKT, Elo, FSRS ni el grafo de
     * prerrequisitos R-506: la taxonomía se usa solo como información declarada
     * de preparación ({@code Taxonomy.INSTANCE}), sin bloquear retos.
     *
     * <p>Base elegible común: reto con clasificación revisada vigente (los
     * {@code Activity} ya proceden de {@code Catalog.classifiedForLearning()}),
     * con muestra pública, no aparcado ({@code work != PARKED}), nivel 1–2
     * (nivel 1 si {@code minutes < 15}, criterio temporal heredado) y concepto
     * primario {@code concepts[0]} presente. Un reto sin clasificar revisada
     * nunca entra. Como máximo una sugerencia por familia y tres en total
     * (límite heredado como máximo, no como relleno exacto): si una familia no
     * tiene candidato auditable, se omite en vez de inventar un reto.
     *
     * <p>Familias, en este orden de prioridad (un reto ya elegido no se repite):
     * <ul>
     *   <li>{@code REVIEW} (Consolidación): {@code study.review_at} vencido o de
     *       hoy, en el orden de la consulta de vencidos ({@code review_at ASC,
     *       id ASC}); código {@code repaso_vencido}.</li>
     *   <li>{@code REINFORCE} (Refuerzo): algún concepto del reto es objetivo del
     *       usuario ({@code concepto_objetivo}) o el reto aparece en los intentos
     *       de una observación vigente ({@code dificultad_observada}), y el reto
     *       no tiene aplicación autónoma vigente {@code pedagogia-v1}. Orden:
     *       frecuencia máxima de observación descendente, observación sí/no,
     *       primario objetivo, cualquier concepto objetivo, nivel e id.</li>
     *   <li>{@code NEXT} (Siguiente desafío): sin trabajo reciente (sin
     *       ejecuciones en la actividad de 60 días) y con señal suficiente: el
     *       concepto primario es objetivo ({@code concepto_objetivo}) o al menos
     *       un prerrequisito directo de ese primario —taxonomía
     *       {@code taxonomia-v1}, o los prerrequisitos declarados en la revisada
     *       si el concepto no es canónico— está practicado, es decir, aparece en
     *       {@code Skill.practiced} ({@code prerrequisitos_practicados}). Orden:
     *       primario objetivo, nº de prerrequisitos practicados, nivel e id.
     *       Sin señal, no hay sugerencia NEXT.</li>
     * </ul>
     * {@code reason} se construye desde los códigos y factores de la elección;
     * {@code evidence} enlaza intentos ya existentes (actividad u observación),
     * nunca código ni notas. Sin aleatoriedad ni {@code now()} fuera de las
     * ventanas y vencimientos ya existentes: mismas entradas, mismo orden.
     */
    private List<Suggestion> suggestions(List<Activity> items, List<Challenge> due, Map<Integer, LocalDate> dueDates,
                                         List<Observation> observations, List<Skill> skills, Preferences prefs) {
        return computeSuggestions(items, due, dueDates, observations, skills, prefs).suggestions();
    }

    // R-609: mismo cálculo que suggestions() (sin cambiar predicados ni orden),
    // capturando además el pool ordenado de cada familia para la comparativa
    // sombra: el primer elemento de cada pool es la sugerencia v2 elegida.
    private SuggestionComputation computeSuggestions(List<Activity> items, List<Challenge> due, Map<Integer, LocalDate> dueDates,
                                         List<Observation> observations, List<Skill> skills, Preferences prefs) {
        int maxLevel = prefs.minutes() != null && prefs.minutes() < 15 ? 1 : 2;
        Set<String> goalConcepts = prefs.concepts() == null ? Set.of() : new HashSet<>(prefs.concepts());
        Set<String> practicedConcepts = new HashSet<>();
        skills.forEach(skill -> {
            if (!skill.practiced().isEmpty()) practicedConcepts.add(skill.name());
        });
        Map<Integer, List<Observation>> observationsByProblem = new HashMap<>();
        observations.forEach(observation -> observation.attempts().forEach(attempt ->
                observationsByProblem.computeIfAbsent(attempt.problemId(), ignored -> new ArrayList<>())
                        .add(observation)));
        List<Eligible> eligible = items.stream()
                .filter(a -> a.problem().hasSample() && a.problem().work() != Practice.Work.PARKED)
                .filter(a -> level(a) >= 1 && level(a) <= maxLevel)
                .map(a -> new Eligible(a, primaryConcept(a.problem()), conceptsOf(a.problem())))
                .filter(e -> e.primary() != null)
                .toList();
        var selected = new HashSet<Integer>();
        var result = new ArrayList<Suggestion>();

        Map<Integer, Integer> dueOrder = new HashMap<>();
        for (int i = 0; i < due.size(); i++) dueOrder.put(due.get(i).id(), i);
        var reviewPool = eligible.stream()
                .filter(e -> dueOrder.containsKey(e.activity().problem().id()))
                .sorted(Comparator.comparingInt((Eligible e) -> dueOrder.get(e.activity().problem().id()))
                        .thenComparingInt(e -> e.activity().problem().id()))
                .toList();
        reviewPool.stream()
                .findFirst()
                .ifPresent(chosen -> {
                    int id = chosen.activity().problem().id();
                    LocalDate reviewAt = dueDates.get(id);
                    long daysOverdue = reviewAt == null ? 0 : ChronoUnit.DAYS.between(reviewAt, LocalDate.now());
                    var factors = new ArrayList<String>();
                    factors.add("repaso_vencido=true");
                    if (reviewAt != null) factors.add("review_at=" + reviewAt);
                    factors.add("dias_vencido=" + daysOverdue);
                    String reason = "Repaso vencido" + (reviewAt == null ? "" : " el " + reviewAt)
                            + " (hace " + daysOverdue + " día(s)): intenta resolverlo antes de recuperar tu código.";
                    selected.add(id);
                    result.add(suggestion("REVIEW", chosen, List.of("repaso_vencido"), factors, reason,
                            chosen.activity().runs().stream().limit(3).toList()));
                });

        Comparator<Eligible> reinforceOrder = Comparator
                .comparingInt((Eligible e) -> observationFrequency(e, observationsByProblem)).reversed()
                .thenComparing(Comparator.comparingInt(
                        (Eligible e) -> observationsByProblem.containsKey(e.activity().problem().id()) ? 1 : 0)
                        .reversed())
                .thenComparing(Comparator.comparingInt(
                        (Eligible e) -> goalConcepts.contains(e.primary()) ? 1 : 0).reversed())
                .thenComparing(Comparator.comparingInt(
                        (Eligible e) -> e.concepts().stream().anyMatch(goalConcepts::contains) ? 1 : 0).reversed())
                .thenComparingInt(e -> level(e.activity()))
                .thenComparingInt(e -> e.activity().problem().id());
        var reinforcePool = eligible.stream()
                .filter(e -> !selected.contains(e.activity().problem().id()))
                .filter(e -> !e.activity().autonomous().contains(e.activity().problem().id()))
                .filter(e -> e.concepts().stream().anyMatch(goalConcepts::contains)
                        || observationsByProblem.containsKey(e.activity().problem().id()))
                .sorted(reinforceOrder)
                .toList();
        reinforcePool.stream()
                .findFirst()
                .ifPresent(chosen -> {
                    int id = chosen.activity().problem().id();
                    List<String> matchedGoals = chosen.concepts().stream().filter(goalConcepts::contains).toList();
                    List<Observation> own = observationsByProblem.getOrDefault(id, List.of());
                    var codes = new ArrayList<String>();
                    var factors = new ArrayList<String>();
                    var reasons = new ArrayList<String>();
                    if (!matchedGoals.isEmpty()) {
                        codes.add("concepto_objetivo");
                        matchedGoals.forEach(concept -> factors.add("concepto_objetivo=" + concept));
                        reasons.add("Tu concepto objetivo " + String.join(", ", matchedGoals)
                                + " aún no tiene aplicación autónoma vigente en este reto.");
                    }
                    if (!own.isEmpty()) {
                        codes.add("dificultad_observada");
                        own.stream().map(Observation::category).distinct().sorted().forEach(category -> {
                            int frequency = own.stream().filter(o -> o.category().equals(category))
                                    .mapToInt(Observation::frequency).max().orElse(0);
                            factors.add("observacion=" + category + ":frecuencia=" + frequency);
                        });
                        reasons.add("Se observó dificultad reciente de "
                                + String.join(", ", own.stream().map(Observation::category).distinct().sorted()
                                        .map(Learning::categoryLabel).toList()) + " en este reto.");
                    }
                    factors.add("sin_aplicacion_autonoma=true");
                    Map<UUID, Evidence> evidence = new LinkedHashMap<>();
                    own.forEach(observation -> observation.attempts().stream()
                            .filter(attempt -> attempt.problemId() == id)
                            .forEach(attempt -> evidence.putIfAbsent(attempt.runId(), attempt)));
                    chosen.activity().runs().forEach(run -> evidence.putIfAbsent(run.runId(), run));
                    selected.add(id);
                    result.add(suggestion("REINFORCE", chosen, codes, factors, String.join(" ", reasons),
                            evidence.values().stream().limit(3).toList()));
                });

        Map<Integer, List<String>> practisedPrerequisites = new HashMap<>();
        eligible.forEach(e -> practisedPrerequisites.put(e.activity().problem().id(),
                prerequisiteNames(e).stream().filter(practicedConcepts::contains).toList()));
        Comparator<Eligible> nextOrder = Comparator
                .comparingInt((Eligible e) -> goalConcepts.contains(e.primary()) ? 1 : 0).reversed()
                .thenComparing(Comparator.comparingInt(
                        (Eligible e) -> practisedPrerequisites.getOrDefault(
                                e.activity().problem().id(), List.of()).size()).reversed())
                .thenComparingInt(e -> level(e.activity()))
                .thenComparingInt(e -> e.activity().problem().id());
        var nextPool = eligible.stream()
                .filter(e -> !selected.contains(e.activity().problem().id()))
                .filter(e -> e.activity().runs().isEmpty())
                .filter(e -> goalConcepts.contains(e.primary())
                        || !practisedPrerequisites.getOrDefault(e.activity().problem().id(), List.of()).isEmpty())
                .sorted(nextOrder)
                .toList();
        nextPool.stream()
                .findFirst()
                .ifPresent(chosen -> {
                    int id = chosen.activity().problem().id();
                    boolean primaryGoal = goalConcepts.contains(chosen.primary());
                    List<String> practised = practisedPrerequisites.getOrDefault(id, List.of());
                    var codes = new ArrayList<String>();
                    var factors = new ArrayList<String>();
                    var reasons = new ArrayList<String>();
                    if (primaryGoal) {
                        codes.add("concepto_objetivo");
                        factors.add("concepto_objetivo=" + chosen.primary());
                        reasons.add("El concepto primario " + chosen.primary()
                                + " es un objetivo tuyo y este reto no tiene trabajo reciente (últimos 60 días).");
                    }
                    if (!practised.isEmpty()) {
                        codes.add("prerrequisitos_practicados");
                        practised.forEach(p -> factors.add("prerrequisito_practicado=" + p));
                        reasons.add("Sus prerrequisitos ya practicados incluyen " + String.join(", ", practised) + ".");
                    }
                    factors.add("sin_trabajo_reciente=true");
                    selected.add(id);
                    result.add(suggestion("NEXT", chosen, codes, factors, String.join(" ", reasons), List.of()));
                });
        return new SuggestionComputation(List.copyOf(result), reviewPool, reinforcePool, nextPool, eligible);
    }

    private static Suggestion suggestion(String family, Eligible chosen, List<String> reasonCodes,
                                         List<String> factors, String reason, List<Evidence> evidence) {
        String kind = switch (family) {
            case "REVIEW" -> "Consolidación";
            case "REINFORCE" -> "Refuerzo";
            default -> "Siguiente desafío";
        };
        var problem = chosen.activity().problem();
        return new Suggestion(kind, problem.id(), problem.title(), reason, List.copyOf(evidence), family,
                SUGGESTION_POLICY, List.copyOf(reasonCodes), chosen.primary(), List.copyOf(factors));
    }

    private static int observationFrequency(Eligible candidate,
                                            Map<Integer, List<Observation>> observationsByProblem) {
        return observationsByProblem.getOrDefault(candidate.activity().problem().id(), List.of()).stream()
                .mapToInt(Observation::frequency).max().orElse(0);
    }

    private static String categoryLabel(String category) {
        return switch (category) {
            case "compilacion" -> "compilación";
            case "ejecucion" -> "ejecución";
            case "formato" -> "formato";
            default -> "límites";
        };
    }

    private static List<String> conceptsOf(Catalog.Problem problem) {
        if (problem.classification() == null) return List.of();
        return problem.classification().path("concepts").valueStream().map(JsonNode::asText)
                .filter(text -> !text.isBlank()).toList();
    }

    private static String primaryConcept(Catalog.Problem problem) {
        List<String> concepts = conceptsOf(problem);
        return concepts.isEmpty() ? null : concepts.getFirst();
    }

    /**
     * Prerrequisitos directos del concepto primario según la taxonomía
     * {@code taxonomia-v1}; si el primario no es canónico, los declarados en la
     * clasificación revisada del reto. Solo información de preparación: no
     * bloquea ninguna familia por sí mismo.
     */
    private static List<String> prerequisiteNames(Eligible candidate) {
        String primary = candidate.primary();
        var concept = Taxonomy.INSTANCE.conceptByName(primary)
                .or(() -> Taxonomy.INSTANCE.conceptById(primary));
        var names = new ArrayList<String>();
        if (concept.isPresent()) {
            concept.get().prerequisites().forEach(prerequisiteId ->
                    Taxonomy.INSTANCE.conceptById(prerequisiteId).ifPresent(c -> names.add(c.name())));
        } else if (candidate.activity().problem().classification() != null) {
            candidate.activity().problem().classification().path("prerequisites").valueStream()
                    .map(JsonNode::asText).filter(text -> !text.isBlank()).forEach(names::add);
        }
        return names.stream().distinct().toList();
    }

    private static int level(Activity a) { return a.problem().classification().path("level").asInt(); }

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

    static ReviewRating parseReviewRating(String value) {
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
                ReviewRating.parse(row.getString("review_rating")),
                row.getObject("start_level", Integer.class), row.getString("start_concept"),
                row.getString("start_classification_version"), row.getObject("paused_at", OffsetDateTime.class));
    }
}
