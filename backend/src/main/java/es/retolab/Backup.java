package es.retolab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
class Backup {
    private static final Logger LOG = LoggerFactory.getLogger(Backup.class);
    private static final List<String> TABLES = List.of("problem", "problem_source", "test_case", "draft", "revision",
            "study", "classification_change", "execution", "execution_case", "official_result", "tutoring", "practice_session",
            "learning_observation", "adaptive_decision", "adaptive_choice", "elo_anchor", "judge_link");
    private static final List<String> PERSONAL = List.of("judge_link", "elo_anchor", "adaptive_choice", "adaptive_decision",
            "learning_observation", "tutoring", "official_result", "execution_case", "execution",
            "practice_session", "classification_change", "revision", "study", "draft");
    private static final Set<String> JUDGE_LINK_ALLOWED_FIELDS = Set.of(
            "official_result_id", "judge", "remote_id", "account_id", "problem_id", "revision_id",
            "language", "channel", "remote_evidence", "binding", "verdict_raw", "verdict",
            "execution_ms", "memory_kib", "ranking", "remote_submitted_at", "observed_at", "imported_history");
    private static final Set<String> JUDGE_LINK_VERDICTS_RAW = Set.of(
            "AC", "PE", "WA", "CE", "RTE", "TL", "ML", "OL", "RF", "IR");
    private static final Set<String> JUDGE_LINK_VERDICTS = Set.of(
            "AC", "WA", "PE", "CE", "RTE", "TLE", "MLE", "RF", "OTRO");
    private static final Set<String> JUDGE_LINK_METRIC_VERDICTS = Set.of("AC", "PE", "WA");
    private static final java.util.regex.Pattern CANONICAL_JUDGE_ID =
            java.util.regex.Pattern.compile("^[1-9][0-9]{0,15}$");
    private static final String PROBLEM_COLUMNS =
            "id,title,discovered_at,stats,pedagogy,reviewed_source,starter,checked_at,personal_only,catalog_topics";
    private static final String FORMAT = "retolab-workspace";
    private static final Set<String> LANGUAGE_TABLES = Set.of("draft", "revision");
    private static final Set<String> SUPPORTED_LANGUAGES = Set.of("JAVA", "C", "CPP");
    private final Db db;
    private final Learning learning;
    private final ChatProvider chatProvider;
    private final List<WorkspaceResetHook> resetHooks;

    Backup(Db db, Learning learning) {
        this(db, learning, null, List.of());
    }

    Backup(Db db, Learning learning, ChatProvider chatProvider) {
        this(db, learning, chatProvider, List.of());
    }

    Backup(Db db, Learning learning, ChatProvider chatProvider, List<WorkspaceResetHook> resetHooks) {
        this.db = db;
        this.learning = learning;
        this.chatProvider = chatProvider;
        this.resetHooks = resetHooks == null ? List.of() : List.copyOf(resetHooks);
    }

    @Autowired
    Backup(Db db, Learning learning, ChatProvider chatProvider, ObjectProvider<WorkspaceResetHook> resetHooks) {
        this(db, learning, chatProvider, resetHooks == null ? List.of() : resetHooks.orderedStream().toList());
    }

    private void scheduleVolatileCleanup(UUID previousGeneration) {
        Runnable cleanup = () -> {
            if (chatProvider != null) chatProvider.revokeTemporary(previousGeneration);
            for (WorkspaceResetHook hook : resetHooks) {
                try {
                    hook.onWorkspaceReplaced(previousGeneration);
                } catch (RuntimeException e) {
                    LOG.warn("Error en hook de reinicio de espacio ({})", e.getClass().getSimpleName());
                }
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == STATUS_COMMITTED) cleanup.run();
                }
            });
        } else {
            cleanup.run();
        }
    }

    ObjectNode export() {
        return db.transaction(() -> {
            db.sql.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY");
            int version = hasRows("judge_link") ? 6 : hasRows("elo_anchor") ? 5 : hasRows("adaptive_decision") ? 4 : 3;
            var backup = db.json.createObjectNode().put("format", FORMAT).put("version", version)
                    .put("exportedAt", OffsetDateTime.now().toString());
            backup.set("settings", db.json.valueToTree(learning.workspace().preferences()));
            ObjectNode rows = backup.putObject("tables");
            for (String table : TABLES) {
                if (!includes(version, table)) continue;
                String source = table.equals("problem") ? "(SELECT " + PROBLEM_COLUMNS + " FROM problem)" : table;
                String row = switch (table) {
                    case "tutoring" -> "to_jsonb(row) - 'provider_version'";
                    case "official_result" -> "CASE WHEN row.close_fingerprint_v1 IS NULL "
                            + "THEN to_jsonb(row) - 'close_fingerprint_v1' ELSE to_jsonb(row) END";
                    case "judge_link" -> "to_jsonb(row) - 'imported_history'";
                    default -> "to_jsonb(row)";
                };
                String agg = table.equals("learning_observation")
                        ? "jsonb_agg(" + row + " ORDER BY row.finished_at,row.session_id)" : "jsonb_agg(" + row + ")";
                String json = db.sql.queryForObject("SELECT COALESCE(" + agg + ", '[]')::text FROM " + source + " row",
                        String.class);
                rows.set(table, db.parse(json));
            }
            closeInterrupted(rows);
            // G2: lo exportado debe ser restaurable. Sin subir límites. La
            // medición va tras closeInterrupted (que muta el nodo) y se
            // ejecuta la misma validación profunda que exige restore.
            for (String table : TABLES) {
                if (includes(version, table) && rows.path(table).size() > 20000) {
                    throw Api.conflict("La copia supera el límite de 20000 registros por tabla y no se entregará una copia que la restauración rechace.");
                }
            }
            if (db.encode(backup).getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 32 * 1024 * 1024) {
                throw Api.conflict("La copia supera los 32 MiB restaurables y no se entregará.");
            }
            try {
                validateCopiedTables(version, rows);
            } catch (Api invalid) {
                throw Api.conflict("La copia generada no superaría la validación de restauración y no se entregará.");
            }
            return backup;
        });
    }

    Learning.Workspace restore(UUID generation, JsonNode backup) {
        JsonNode rows = backup.path("tables");
        if (!backup.path("version").isIntegralNumber()) {
            throw Api.invalid("Selecciona una copia de Algora (formatos 2–6) o de RetoLab (formato 1).");
        }
        int version = backup.path("version").asInt(-1);
        long expectedTables = TABLES.stream().filter(table -> includes(version, table)).count();
        if (!FORMAT.equals(backup.path("format").asText()) || (version < 1 || version > 6)
                || !rows.isObject() || rows.size() != expectedTables
                || TABLES.stream().anyMatch(t -> includes(version, t) && !rows.has(t))) {
            throw Api.invalid("Selecciona una copia de Algora (formatos 2–6) o de RetoLab (formato 1).");
        }
        for (String table : TABLES) {
            if (!includes(version, table)) continue;
            JsonNode contents = rows.path(table);
            if (!contents.isArray() || contents.size() > 20000 || !contents.valueStream().allMatch(JsonNode::isObject)) {
                throw Api.invalid("La copia no está completa o supera el límite de registros.");
            }
            if (LANGUAGE_TABLES.contains(table)) {
                for (JsonNode row : contents) {
                    if (version == 1) ((ObjectNode) row).put("language", Language.JAVA.name());
                    else if (!SUPPORTED_LANGUAGES.contains(row.path("language").asText())) {
                        throw Api.invalid("La copia contiene un lenguaje de solución no reconocido.");
                    }
                }
            }
            if (table.equals("tutoring")) {
                for (JsonNode row : contents) ((ObjectNode) row).remove("provider_version");
            }
        }
        validateCopiedTables(version, rows);
        Learning.Preferences preferences;
        try {
            preferences = db.json.convertValue(backup.path("settings"), Learning.Preferences.class);
        } catch (IllegalArgumentException e) {
            throw Api.invalid("No se pudieron leer las preferencias de la copia.");
        }
        if (preferences == null || preferences.goal() == null || preferences.goal().length() > 250
                || preferences.minutes() == null || preferences.minutes() < 5 || preferences.minutes() > 180
                || preferences.concepts() == null || preferences.concepts().size() > 10
                || !Learning.SKILLS.containsAll(preferences.concepts())
                || preferences.intervals() == null || preferences.intervals().isEmpty() || preferences.intervals().size() > 8
                || preferences.intervals().stream().anyMatch(i -> i == null || i < 1 || i > 365)
                || preferences.dismissed() == null || preferences.dismissed().size() > 20
                || !java.util.Set.of("hibrido-v2", "recomendaciones-v2").contains(preferences.recommender())) {
            throw Api.invalid("Las preferencias de la copia no son válidas.");
        }
        Learning.Preferences restored = new Learning.Preferences(preferences.goal(), preferences.minutes(),
                preferences.concepts(), preferences.intervals(), false, preferences.dismissed(), preferences.recommender());
        return db.replace(generation, () -> {
            requireIdle();
            Tutor.lockQueue(db);
            UUID previousGeneration = db.sql.queryForObject("SELECT generation FROM workspace", UUID.class);
            // F (AUDITORIA-ASTRA): la impresión automática mostrada
            // (model_versions.capture = CAPTURE_SHOWN, la que crea
            // GET /learning/experiment/dashboard/main al abrir Inicio) sin
            // ninguna adaptive_choice no es actividad del usuario y no bloquea
            // la restauración: se sustituye atómicamente dentro de esta misma
            // transacción por las filas de la copia (reemplazar el cuaderno).
            // Decisión: cualquier adaptive_choice, una captura explícita del
            // usuario (PUT /decisions, incluidas las legadas sin sufijo, que
            // cuentan como explícitas) o el resto de tablas PERSONAL sí
            // mantienen el rechazo de espacio ocupado.
            boolean onlyShownDecisions = PERSONAL.stream()
                    .filter(table -> !"adaptive_decision".equals(table))
                    .noneMatch(this::hasRows)
                    && !hasRows("judge_profile")
                    && !hasRows("judge_intent")
                    && !Boolean.TRUE.equals(db.sql.queryForObject(
                        "SELECT EXISTS(SELECT 1 FROM adaptive_decision "
                                + "WHERE COALESCE(model_versions->>'capture','') <> ?)",
                        Boolean.class, AdaptiveDecisions.CAPTURE_SHOWN));
            if (!Learning.Preferences.defaults().equals(learning.workspace().preferences())
                    || !onlyShownDecisions
                    || Boolean.TRUE.equals(db.sql.queryForObject(
                        "SELECT EXISTS(SELECT 1 FROM test_case WHERE origin<>'PUBLIC')", Boolean.class))) {
                throw Api.conflict("La restauración requiere un espacio sin datos personales. Exporta el trabajo actual antes de vaciarlo.");
            }
            db.sql.update("DELETE FROM judge_intent_event");
            db.sql.update("DELETE FROM judge_intent");
            db.sql.update("DELETE FROM judge_profile");
            db.sql.update("DELETE FROM judge_link");
            db.sql.update("DELETE FROM adaptive_decision WHERE model_versions->>'capture' = ?",
                    AdaptiveDecisions.CAPTURE_SHOWN);
            // Conserva una única instantánea coherente, incluidos los tests históricos y sus referencias.
            db.sql.update("DELETE FROM test_case");
            db.sql.update("DELETE FROM problem_source");
            db.sql.update("DELETE FROM problem");
            for (String table : TABLES) {
                if (!includes(version, table)) continue;
                try {
                    if (table.equals("judge_link")) {
                        db.sql.update("""
                                INSERT INTO judge_link(official_result_id,judge,remote_id,account_id,problem_id,
                                    revision_id,language,channel,remote_evidence,binding,verdict_raw,verdict,
                                    execution_ms,memory_kib,ranking,remote_submitted_at,observed_at,imported_history)
                                SELECT record.official_result_id,record.judge,record.remote_id,record.account_id,
                                    record.problem_id,record.revision_id,record.language,record.channel,
                                    record.remote_evidence,record.binding,record.verdict_raw,record.verdict,
                                    record.execution_ms,record.memory_kib,record.ranking,record.remote_submitted_at,
                                    record.observed_at,true
                                FROM jsonb_populate_recordset(NULL::judge_link, ?::jsonb) record
                                """, db.encode(rows.get(table)));
                    } else {
                        String columns = table.equals("problem") ? "(" + PROBLEM_COLUMNS + ")" : "";
                        String selection = table.equals("problem") ? PROBLEM_COLUMNS : "record.*";
                        db.sql.update("INSERT INTO " + table + columns + " SELECT " + selection
                                + " FROM jsonb_populate_recordset(NULL::" + table + ", ?::jsonb) record", db.encode(rows.get(table)));
                    }
                } catch (org.springframework.dao.DataIntegrityViolationException invalid) {
                    // PostgreSQL valida los multirrangos y la unicidad entre filas.
                    if (table.equals("judge_link")) {
                        throw Api.invalid("La copia contiene enlaces oficiales del juez no válidos.");
                    }
                    if (!table.equals("practice_session")) throw invalid;
                    throw Api.invalid("La copia contiene sesiones o intervalos de pausa no válidos.");
                }
            }
            // Tras convertir los multirrangos, upper devuelve el extremo del último
            // tramo. Validar aquí (no en un CHECK temporal) mantiene el rollback.
            if (Boolean.TRUE.equals(db.sql.queryForObject("""
                    SELECT EXISTS (SELECT FROM practice_session WHERE finished_at IS NULL
                        AND (paused_at > statement_timestamp() OR upper(paused_periods) > statement_timestamp()))
                    """, Boolean.class))) {
                throw Api.invalid("La copia contiene una sesión abierta con una pausa en el futuro.");
            }
            // Comprobar cada testigo, incluso si hay otro válido en el mismo ítem.
            // executionId es opcional; el intento identifica la ejecución real.
            if (Boolean.TRUE.equals(db.sql.queryForObject("""
                    SELECT EXISTS (
                        SELECT FROM learning_observation o
                        JOIN practice_session s ON s.id=o.session_id
                        CROSS JOIN LATERAL jsonb_array_elements(o.evidence) AS witness(item)
                        LEFT JOIN execution_case c ON c.attempt_id=nullif(btrim(item->>'attemptId'),'')::uuid
                        LEFT JOIN execution e ON e.id=c.execution_id
                        LEFT JOIN official_result ac ON ac.id=nullif(btrim(item->>'officialId'),'')::uuid
                        WHERE s.paused_periods IS NOT NULL AND (
                            s.paused_periods @> e.created_at OR s.paused_periods @> e.finished_at
                            OR s.paused_periods @> ac.declared_at)
                    )
                    """, Boolean.class))) {
                throw Api.invalid("La copia contiene una evidencia registrada durante una pausa de su sesión.");
            }
            db.sql.update("""
                    INSERT INTO study(problem_id,version,work,favorite,notes,private_statement,personal_title)
                    SELECT id,gen_random_uuid(),'NEW',false,'','',title FROM problem WHERE personal_only
                    ON CONFLICT(problem_id) DO UPDATE SET personal_title=excluded.personal_title
                    WHERE study.personal_title IS NULL
                    """);
            db.sql.update("""
                    UPDATE execution SET state='FAILED',failure='Trabajo pendiente en el momento de la copia.', finished_at=now()
                    WHERE state IN ('QUEUED','RUNNING','COMPILING','CANCELING')
                    """);
            db.sql.update("""
                    UPDATE tutoring SET state='FAILED',failure='Consulta pendiente en el momento de la copia.'
                    WHERE state IN ('QUEUED','RUNNING')
                    """);
            db.sql.update("DELETE FROM source_cache");
            db.sql.update("DELETE FROM import_job");
            // Las proyecciones en sombra quedan fuera de la copia. En v5 las
            // anclas ya vienen fijadas en la copia y se conservan tal cual
            // (rebuild respeta la fila existente); en v<5 se reconstruyen.
            db.sql.update("DELETE FROM bkt_shadow_snapshot");
            db.sql.update("DELETE FROM elo_shadow_snapshot");
            if (version < 5) {
                db.sql.update("DELETE FROM elo_anchor");
            }
            db.sql.update("DELETE FROM fsrs_shadow_snapshot");
            learning.rebuildEloAfterRestore();
            db.sql.update("UPDATE workspace SET generation=gen_random_uuid(),settings=?::jsonb", db.encode(restored));
            scheduleVolatileCleanup(previousGeneration);
            return learning.workspace();
        });
    }

    Learning.Workspace delete(UUID generation, String confirmation) {
        if (!"BORRAR".equals(confirmation)) throw Api.invalid("Escribe BORRAR para confirmar.");
        return db.replace(generation, () -> {
            requireIdle();
            Tutor.lockQueue(db);
            UUID previousGeneration = db.sql.queryForObject("SELECT generation FROM workspace", UUID.class);
            db.sql.update("DELETE FROM judge_intent_event");
            db.sql.update("DELETE FROM judge_intent");
            db.sql.update("DELETE FROM judge_profile");
            PERSONAL.forEach(table -> db.sql.update("DELETE FROM " + table));
            db.sql.update("DELETE FROM bkt_shadow_snapshot");
            db.sql.update("DELETE FROM elo_shadow_snapshot");
            db.sql.update("DELETE FROM elo_anchor");
            db.sql.update("DELETE FROM fsrs_shadow_snapshot");
            db.sql.update("DELETE FROM test_case WHERE origin<>'PUBLIC'");
            db.sql.update("DELETE FROM problem WHERE personal_only");
            db.sql.update("UPDATE workspace SET generation=gen_random_uuid(),settings='{}'");
            scheduleVolatileCleanup(previousGeneration);
            return learning.workspace();
        });
    }

    private static boolean includes(int version, String table) {
        return switch (table) {
            case "judge_link" -> version >= 6;
            case "elo_anchor" -> version >= 5;
            case "adaptive_decision", "adaptive_choice" -> version >= 4;
            case "learning_observation" -> version >= 3;
            default -> true;
        };
    }

    // G3/G4: validación estructural y relacional completa ANTES de escribir.
    // La transacción de restauración es la red de seguridad (rollback), pero
    // un informe o una referencia inválidos se rechazan con error estable.
    static void validateCopiedTables(int version, JsonNode rows) {
        java.util.function.Supplier<Api> invalid = () -> Api.invalid("La copia no está completa o supera el límite de registros.");
        java.util.Set<String> problems = idsOf(rows, "problem", "id", invalid);
        java.util.Map<String, JsonNode> sessions = new java.util.HashMap<>();
        if (includes(version, "practice_session")) {
            rows.path("practice_session").forEach(r -> {
                if (sessions.put(r.path("id").asText(), r) != null) throw invalid.get();
            });
        }
        unique(rows, "learning_observation", invalid, "id");
        unique(rows, "learning_observation", invalid, "session_id");
        // E (AUDITORIA-ASTRA): mapas de la copia para validar coherencia de
        // contenido (no solo existencia) ANTES de escribir nada.
        var revisionsById = new java.util.HashMap<String, JsonNode>();
        rows.path("revision").forEach(r -> revisionsById.put(r.path("id").asText(), r));
        var executionsById = new java.util.HashMap<String, JsonNode>();
        rows.path("execution").forEach(r -> executionsById.put(r.path("id").asText(), r));
        var attemptsById = new java.util.HashMap<String, JsonNode>();
        rows.path("execution_case").forEach(r -> {
            String attempt = r.path("attempt_id").asText();
            if (!attempt.isBlank()) attemptsById.put(attempt, r);
        });
        // PK/FK principales del resto de tablas (rechazo antes de escribir).
        unique(rows, "problem_source", invalid, "problem_id", "fingerprint");
        unique(rows, "test_case", invalid, "id");
        unique(rows, "draft", invalid, "problem_id", "language");
        unique(rows, "revision", invalid, "id");
        unique(rows, "study", invalid, "problem_id");
        unique(rows, "classification_change", invalid, "id");
        unique(rows, "execution", invalid, "id");
        unique(rows, "execution_case", invalid, "attempt_id");
        unique(rows, "execution_case", invalid, "execution_id", "position");
        unique(rows, "execution_case", invalid, "execution_id", "test_id");
        unique(rows, "official_result", invalid, "id");
        // V15: idempotencia y trazabilidad de official_result. Las copias
        // v1–v5 anteriores a V15 no traen las columnas nuevas (quedan null
        // al poblar el recordset): solo se valida lo presente. La unicidad
        // parcial (problem_id, client_operation_id) se comprueba omitiendo
        // los nulos; session_id/corrects_id deben existir y ser del mismo
        // reto. Las FK diferidas de V15 hacen el resto al confirmar.
        idsOf(rows, "official_result", "id", invalid);
        var officialProblemById = new java.util.HashMap<String, Integer>();
        var officialVerdictById = new java.util.HashMap<String, String>();
        var officialsById = new java.util.HashMap<String, JsonNode>();
        rows.path("official_result").forEach(r -> {
            officialProblemById.put(r.path("id").asText(), r.path("problem_id").asInt(-1));
            officialVerdictById.put(r.path("id").asText(), r.path("verdict").asText());
            officialsById.put(r.path("id").asText(), r);
        });
        var clientOperations = new java.util.HashSet<String>();
        rows.path("official_result").forEach(r -> {
            if (r.has("provenance") && !r.path("provenance").isNull()) {
                JsonNode prov = r.path("provenance");
                if (!prov.isTextual() || !"DECLARADO".equals(prov.asText())) {
                    throw invalid.get();
                }
            }
            JsonNode operation = r.path("client_operation_id");
            if (!operation.isMissingNode() && !operation.isNull() && !operation.asText().isBlank()
                    && !clientOperations.add(r.path("problem_id").asText() + "|" + operation.asText())) {
                throw invalid.get();
            }
            JsonNode closeFingerprint = r.path("close_fingerprint_v1");
            if (!closeFingerprint.isMissingNode() && !closeFingerprint.isNull()
                    && (!closeFingerprint.isTextual() || !closeFingerprint.asText().matches("[0-9a-f]{64}")
                            || operation.isMissingNode() || operation.isNull() || operation.asText().isBlank())) {
                throw invalid.get();
            }
            JsonNode session = r.path("session_id");
            if (!session.isMissingNode() && !session.isNull() && !session.asText().isBlank()) {
                JsonNode linked = sessions.get(session.asText());
                if (linked == null || linked.path("problem_id").asInt(-1) != r.path("problem_id").asInt(-2)) {
                    throw invalid.get();
                }
            }
            JsonNode officialRevision = r.path("revision_id");
            if (!officialRevision.isMissingNode() && !officialRevision.isNull()
                    && !officialRevision.asText().isBlank()) {
                JsonNode linkedRevision = revisionsById.get(officialRevision.asText());
                if (linkedRevision == null
                        || linkedRevision.path("problem_id").asInt(-1) != r.path("problem_id").asInt(-2)) {
                    throw invalid.get();
                }
            }
            JsonNode corrects = r.path("corrects_id");
            if (!corrects.isMissingNode() && !corrects.isNull() && !corrects.asText().isBlank()) {
                Integer correctedProblem = officialProblemById.get(corrects.asText());
                if (correctedProblem == null || corrects.asText().equals(r.path("id").asText())
                        || correctedProblem != r.path("problem_id").asInt(-2)) {
                    throw invalid.get();
                }
            }
        });
        unique(rows, "tutoring", invalid, "id");
        for (String table : List.of("problem_source", "test_case", "draft", "revision", "study",
                "classification_change", "execution", "official_result", "tutoring")) {
            if (includes(version, table)) {
                rows.path(table).forEach(r -> {
                    if (!problems.contains(r.path("problem_id").asText())) throw invalid.get();
                });
            }
        }
        if (includes(version, "practice_session")) {
            rows.path("practice_session").forEach(s -> {
                validateStartFields(s, invalid);
                JsonNode sessionRevision = s.path("revision_id");
                if (!sessionRevision.isMissingNode() && !sessionRevision.isNull()
                        && !sessionRevision.asText().isBlank()) {
                    JsonNode linked = revisionsById.get(sessionRevision.asText());
                    if (linked == null
                            || linked.path("problem_id").asInt(-1) != s.path("problem_id").asInt(-2)) {
                        throw invalid.get();
                    }
                }
                if (present(s, "paused_at") && (present(s, "finished_at") || present(s, "revision_id")
                        || present(s, "review_rating") || present(s, "reflection") || present(s, "autonomous"))) {
                    throw invalid.get();
                }
                String boundary = present(s, "paused_at") ? "paused_at" : "finished_at";
                if (present(s, "started_at") && present(s, boundary)) {
                    try {
                        if (OffsetDateTime.parse(s.path(boundary).asText())
                                .isBefore(OffsetDateTime.parse(s.path("started_at").asText()))) {
                            throw invalid.get();
                        }
                    } catch (RuntimeException e) {
                        if (e instanceof Api) throw e;
                        throw invalid.get();
                    }
                }
            });
        }
        rows.path("execution_case").forEach(c -> {
            JsonNode execution = executionsById.get(c.path("execution_id").asText());
            if (execution == null
                    || execution.path("problem_id").asInt(-1) != c.path("problem_id").asInt(-2)) {
                throw invalid.get();
            }
        });
        if (includes(version, "learning_observation")) {
            rows.path("learning_observation").forEach(r -> {
                validateStartFields(r, invalid);
                JsonNode session = sessions.get(r.path("session_id").asText());
                if (session == null || present(session, "paused_at") || !problems.contains(r.path("problem_id").asText())
                        || session.path("problem_id").asInt(-1) != r.path("problem_id").asInt(-2)) {
                    throw invalid.get();
                }
                // P2-1 (revisión): la foto inicial de la observación es copia
                // de la de SU sesión; los tres start_* deben coincidir campo a
                // campo tratando ausente como NULL (copia pre-V16: NULL=NULL
                // en ambos lados y no se rechaza).
                for (String field : List.of("start_level", "start_concept", "start_classification_version")) {
                    if (!java.util.Objects.equals(startFieldText(session, field), startFieldText(r, field))) {
                        throw invalid.get();
                    }
                }
                JsonNode revisionNode = r.path("revision_id");
                JsonNode revision = null;
                if (!revisionNode.isMissingNode() && !revisionNode.isNull()
                        && !revisionNode.asText().isBlank()) {
                    revision = revisionsById.get(revisionNode.asText());
                    if (revision == null
                            || revision.path("problem_id").asInt(-1) != r.path("problem_id").asInt(-2)) {
                        throw invalid.get();
                    }
                }
                // Idioma de la revisión si ambos están presentes (en v1 el
                // lenguaje se normaliza a JAVA antes de validar y esta tabla
                // ni siquiera forma parte de la copia).
                if (revision != null && present(r, "language") && present(revision, "language")
                        && !r.path("language").asText().equals(revision.path("language").asText())) {
                    throw invalid.get();
                }
                if (present(r, "started_at") && present(r, "finished_at")) {
                    try {
                        if (OffsetDateTime.parse(r.path("finished_at").asText())
                                .isBefore(OffsetDateTime.parse(r.path("started_at").asText()))) {
                            throw invalid.get();
                        }
                    } catch (RuntimeException e) {
                        if (e instanceof Api) throw e;
                        throw invalid.get();
                    }
                }
                // Coherencia decisión/categoría/clasificación/concepto según
                // V8 y la captura vigente (Learning.captureObservation).
                String decision = r.path("decision").asText();
                String category = r.path("category").asText();
                boolean included = "INCLUDED".equals(decision);
                if (included) {
                    if (!Set.of("AUTONOMOUS_SOLVED", "ASSISTED_SOLVED", "REVIEW").contains(category)) {
                        throw invalid.get();
                    }
                    if (!present(r, "concept") || r.path("concept").asText().isBlank()) {
                        throw invalid.get();
                    }
                    if (("AUTONOMOUS_SOLVED".equals(category) || "ASSISTED_SOLVED".equals(category))
                            && !"REVIEWED".equals(r.path("classification_status").asText())) {
                        throw invalid.get();
                    }
                } else if ("EXCLUDED".equals(decision)) {
                    if (!"INSUFFICIENT_EVIDENCE".equals(category)) {
                        throw invalid.get();
                    }
                } else {
                    throw invalid.get();
                }
                JsonNode evidence = r.path("evidence");
                if (evidence.isMissingNode() || !evidence.isArray()) {
                    throw invalid.get();
                }
                boolean validWitness = false;
                for (JsonNode item : evidence) {
                    if (!item.isObject()) throw invalid.get();
                    String outcome = item.path("outcome").asText();
                    boolean captureOutcome = "MATCH".equals(outcome) || "AC".equals(outcome);
                    if (item.hasNonNull("outcome") && !captureOutcome) throw invalid.get();
                    // P1 (revisión independiente): ligadura del testigo a la
                    // observación. Toda referencia afirmada debe existir en
                    // la copia, ser del mismo problema, estar ligada a esta
                    // observación y tener el outcome que produce la captura
                    // (con attemptId ⇒ MATCH; solo officialId ⇒ AC; ambos ⇒
                    // MATCH). Una referencia inválida rechaza la copia
                    // aunque otro campo del mismo ítem sí sea válido.
                    boolean claimedAttempt = item.hasNonNull("attemptId")
                            && !item.path("attemptId").asText().isBlank();
                    boolean claimedOfficial = item.hasNonNull("officialId")
                            && !item.path("officialId").asText().isBlank();
                    if (claimedAttempt) {
                        if (!"MATCH".equals(outcome)) throw invalid.get();
                        JsonNode attemptCase = attemptsById.get(item.path("attemptId").asText());
                        if (attemptCase == null
                                || attemptCase.path("problem_id").asInt(-1) != r.path("problem_id").asInt(-2)
                                || !"MATCH".equals(attemptCase.path("result").path("outcome").asText())) {
                            throw invalid.get();
                        }
                        if (item.hasNonNull("executionId")
                                && !item.path("executionId").asText().equals(
                                        attemptCase.path("execution_id").asText())) {
                            throw invalid.get();
                        }
                        if (item.hasNonNull("testId")
                                && !item.path("testId").asText().equals(
                                        attemptCase.path("test_id").asText())) {
                            throw invalid.get();
                        }
                    }
                    if (claimedOfficial) {
                        if (!claimedAttempt && !"AC".equals(outcome)) throw invalid.get();
                        JsonNode official = officialsById.get(item.path("officialId").asText());
                        if (official == null
                                || official.path("problem_id").asInt(-1) != r.path("problem_id").asInt(-2)
                                || !"AC".equals(official.path("verdict").asText())) {
                            throw invalid.get();
                        }
                        // Si la copia trae los campos (generación V15: la
                        // clave session_id está presente aunque sea null),
                        // el AC debe ser el de la revisión de la observación
                        // o el vinculado a su sesión, como en la captura.
                        // En copias anteriores sin esos campos no se exige.
                        if (official.has("session_id")) {
                            boolean revisionMatches = r.hasNonNull("revision_id")
                                    && official.hasNonNull("revision_id")
                                    && official.path("revision_id").asText()
                                            .equals(r.path("revision_id").asText());
                            boolean sessionMatches = official.hasNonNull("session_id")
                                    && official.path("session_id").asText()
                                            .equals(r.path("session_id").asText());
                            if (!revisionMatches && !sessionMatches) throw invalid.get();
                        }
                    }
                    if (included && captureOutcome && (claimedAttempt || claimedOfficial)) {
                        validWitness = true;
                    }
                }
                if (included && !validWitness) throw invalid.get();
            });
        }
        if (version >= 4) {
            java.util.Map<String, JsonNode> decisions = new java.util.HashMap<>();
            rows.path("adaptive_decision").forEach(r -> {
                if (decisions.put(r.path("id").asText(), r) != null) throw invalid.get();
                validateReport(r, problems, invalid);
            });
            rows.path("adaptive_choice").forEach(choice -> {
                var decision = decisions.get(choice.path("decision_id").asText());
                var session = sessions.get(choice.path("session_id").asText());
                if (decision == null || session == null) throw invalid.get();
                validateChoice(choice, decision, session, invalid);
            });
            unique(rows, "adaptive_choice", invalid, "decision_id", "session_id");
        }
        if (version >= 5) {
            var seen = new java.util.HashSet<String>();
            rows.path("elo_anchor").forEach(a -> {
                String key = a.path("problem_id").asText() + "|" + a.path("anchor_key").asText()
                        + "|" + a.path("policy_version").asText();
                int level = a.path("level").asInt(-1);
                double difficulty = a.path("difficulty").asDouble(Double.NaN);
                if (!seen.add(key) || !problems.contains(a.path("problem_id").asText())
                        || level < 1 || level > 5 || !Double.isFinite(difficulty)
                        || a.path("anchor_key").asText().isBlank() || a.path("anchor_key").asText().length() > 255
                        || a.path("policy_version").asText().isBlank()
                        || a.path("policy_version").asText().length() > 100) {
                    throw invalid.get();
                }
                // E: con elo-v1, D es exactamente el mapeo por nivel y la
                // clave sigue la preferencia de EloShadow.anchorKey sobre
                // los campos presentes de la fila (sin exigir campos
                // ausentes/null en copias antiguas).
                if (Elo.VERSION.equals(a.path("policy_version").asText())) {
                    if (Double.compare(difficulty, Elo.INITIAL_V1.difficultyForLevel(level)) != 0) {
                        throw invalid.get();
                    }
                    String expectedKey = null;
                    for (String field : List.of("classification_version", "reviewed_source",
                            "classification_source_version")) {
                        JsonNode candidate = a.path(field);
                        if (!candidate.isMissingNode() && !candidate.isNull() && candidate.isTextual()) {
                            String text = candidate.asText();
                            if (!text.isBlank() && text.length() <= 255) {
                                expectedKey = text;
                                break;
                            }
                        }
                    }
                    if (expectedKey != null && !expectedKey.equals(a.path("anchor_key").asText())) {
                        throw invalid.get();
                    }
                }
            });
        }
        if (version >= 6) {
            validateJudgeLinks(rows.path("judge_link"), officialsById, revisionsById, invalid);
        }
    }

    private static void validateJudgeLinks(JsonNode links, Map<String, JsonNode> officialsById,
                                           Map<String, JsonNode> revisionsById,
                                           java.util.function.Supplier<Api> invalid) {
        var seenOfficial = new java.util.HashSet<String>();
        var seenRemote = new java.util.HashSet<String>();
        for (JsonNode r : links) {
            var fieldNames = r.fieldNames();
            while (fieldNames.hasNext()) {
                if (!JUDGE_LINK_ALLOWED_FIELDS.contains(fieldNames.next())) {
                    throw invalid.get();
                }
            }
            if (r.has("imported_history") && !r.path("imported_history").isNull()
                    && !r.path("imported_history").isBoolean()) {
                throw invalid.get();
            }
            String officialId = requireUuidField(r, "official_result_id", invalid);
            if (!seenOfficial.add(officialId)) throw invalid.get();
            JsonNode official = officialsById.get(officialId);
            if (official == null) throw invalid.get();

            JsonNode problemNode = r.path("problem_id");
            if (!problemNode.isIntegralNumber() || !problemNode.canConvertToInt()) throw invalid.get();
            int problemId = problemNode.asInt(-1);
            String revisionId = requireUuidField(r, "revision_id", invalid);
            if (official.path("problem_id").asInt(-2) != problemId
                    || !revisionId.equals(official.path("revision_id").asText())) {
                throw invalid.get();
            }
            String language = requireTextField(r, "language", invalid);
            if (!SUPPORTED_LANGUAGES.contains(language)) throw invalid.get();
            JsonNode rev = revisionsById.get(revisionId);
            if (rev == null || rev.path("problem_id").asInt(-2) != problemId
                    || (present(rev, "language") && !language.equals(rev.path("language").asText()))) {
                throw invalid.get();
            }
            String judge = requireTextField(r, "judge", invalid);
            if (!JudgeSubmissions.JUDGE.equals(judge)) throw invalid.get();
            String remoteId = requireTextField(r, "remote_id", invalid);
            if (!CANONICAL_JUDGE_ID.matcher(remoteId).matches()
                    || !seenRemote.add(judge + "|" + remoteId)) {
                throw invalid.get();
            }
            if (present(r, "account_id")) {
                JsonNode account = r.path("account_id");
                if (!account.isTextual() || !CANONICAL_JUDGE_ID.matcher(account.asText()).matches()) {
                    throw invalid.get();
                }
            }
            String binding = requireTextField(r, "binding", invalid);
            if (!"DECLARADO".equals(binding)) throw invalid.get();
            String channel = requireTextField(r, "channel", invalid);
            if (!JudgeSubmissions.CHANNELS.contains(channel)) throw invalid.get();
            String evidence = requireTextField(r, "remote_evidence", invalid);
            if (!JudgeSubmissions.LINK_EVIDENCES.contains(evidence)) throw invalid.get();

            String verdictRaw = null;
            if (present(r, "verdict_raw")) {
                verdictRaw = requireTextField(r, "verdict_raw", invalid);
                if (!JUDGE_LINK_VERDICTS_RAW.contains(verdictRaw)) throw invalid.get();
            }
            String verdict = null;
            if (present(r, "verdict")) {
                verdict = requireTextField(r, "verdict", invalid);
                if (!JUDGE_LINK_VERDICTS.contains(verdict)) throw invalid.get();
            }
            if ("WS_CONTRASTED".equals(evidence) && (verdictRaw == null || verdict == null)) {
                throw invalid.get();
            }
            boolean hasExecMs = present(r, "execution_ms");
            if (hasExecMs && (!r.path("execution_ms").isIntegralNumber()
                    || !r.path("execution_ms").canConvertToInt()
                    || r.path("execution_ms").asInt(-1) < 0)) {
                throw invalid.get();
            }
            boolean hasMem = present(r, "memory_kib");
            if (hasMem && (!r.path("memory_kib").isIntegralNumber()
                    || !r.path("memory_kib").canConvertToInt()
                    || r.path("memory_kib").asInt(-1) < 0)) {
                throw invalid.get();
            }
            if ((hasExecMs || hasMem) && (verdict == null || !JUDGE_LINK_METRIC_VERDICTS.contains(verdict))) {
                throw invalid.get();
            }
            if (present(r, "ranking")) {
                if (!r.path("ranking").isIntegralNumber()
                        || !r.path("ranking").canConvertToInt()
                        || r.path("ranking").asInt(0) < 1
                        || !"AC".equals(verdict)) {
                    throw invalid.get();
                }
            }
            if (present(r, "remote_submitted_at")) {
                parseIsoTimestamp(r.path("remote_submitted_at"), invalid);
            }
            parseIsoTimestamp(r.path("observed_at"), invalid);
        }
    }

    private static String requireUuidField(JsonNode row, String field, java.util.function.Supplier<Api> invalid) {
        String text = requireTextField(row, field, invalid);
        try {
            return UUID.fromString(text).toString();
        } catch (IllegalArgumentException e) {
            throw invalid.get();
        }
    }

    private static String requireTextField(JsonNode row, String field, java.util.function.Supplier<Api> invalid) {
        JsonNode node = row.path(field);
        if (!node.isTextual() || node.asText().isBlank()) throw invalid.get();
        return node.asText();
    }

    private static void parseIsoTimestamp(JsonNode node, java.util.function.Supplier<Api> invalid) {
        if (!node.isTextual() || node.asText().isBlank()) throw invalid.get();
        try {
            OffsetDateTime.parse(node.asText());
        } catch (RuntimeException e) {
            throw invalid.get();
        }
    }
    /**
     * Foto inicial V16 (corrección G): las filas viajan completas en la copia
     * y solo se validan si los campos están presentes. Las copias pre-V16
     * sin esos campos (o con NULL) restauran a NULL y nunca se rechazan por
     * ello; un valor presente fuera de rango/longitud sí rechaza la copia.
     */
    private static void validateStartFields(JsonNode row, java.util.function.Supplier<Api> invalid) {
        if (present(row, "start_level")) {
            JsonNode level = row.path("start_level");
            if (!level.isIntegralNumber() || level.asInt(-1) < 1 || level.asInt(-1) > 5) {
                throw invalid.get();
            }
        }
        if (present(row, "start_concept")) {
            JsonNode concept = row.path("start_concept");
            if (!concept.isTextual() || concept.asText().isBlank() || concept.asText().length() > 150) {
                throw invalid.get();
            }
        }
        if (present(row, "start_classification_version")) {
            JsonNode version = row.path("start_classification_version");
            if (!version.isTextual() || version.asText().isBlank() || version.asText().length() > 255) {
                throw invalid.get();
            }
        }
    }

    /** Valor de un campo start_* como texto comparable; ausente o null = null (copias pre-V16). */
    private static String startFieldText(JsonNode row, String field) {
        JsonNode value = row.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asText();
    }

    private static boolean present(JsonNode row, String field) {
        JsonNode value = row.path(field);
        return !value.isMissingNode() && !value.isNull();
    }

    private static java.util.Set<String> idsOf(JsonNode rows, String table, String field,
                                               java.util.function.Supplier<Api> invalid) {
        var ids = new java.util.HashSet<String>();
        rows.path(table).forEach(r -> {
            if (!ids.add(r.path(field).asText())) throw invalid.get();
        });
        return ids;
    }

    private static void unique(JsonNode rows, String table, java.util.function.Supplier<Api> invalid,
                               String... fields) {
        var seen = new java.util.HashSet<String>();
        rows.path(table).forEach(r -> {
            var key = new StringBuilder();
            for (String field : fields) key.append(r.path(field).asText()).append('|');
            if (!seen.add(key.toString())) throw invalid.get();
        });
    }

    private static void validateReport(JsonNode row, java.util.Set<String> problems,
                                       java.util.function.Supplier<Api> invalid) {
        var report = row.path("report");
        try {
            OffsetDateTime.parse(row.path("decided_at").asText());
            OffsetDateTime.parse(report.path("computedAt").asText());
        } catch (RuntimeException e) {
            throw invalid.get();
        }
        if (!row.path("model_versions").isObject()
                || !"shadow".equals(report.path("mode").asText())
                || report.path("calibrated").asBoolean(true)
                || report.path("policyVersion").asText().isBlank()
                || !report.path("families").isArray() || report.path("families").size() != 3) {
            throw invalid.get();
        }
        try {
            if (!OffsetDateTime.parse(row.path("decided_at").asText()).toInstant()
                    .equals(OffsetDateTime.parse(report.path("computedAt").asText()).toInstant())) {
                throw invalid.get();
            }
        } catch (RuntimeException e) {
            if (e instanceof Api) throw e;
            throw invalid.get();
        }
        var versions = row.path("model_versions");
        if (!report.path("policyVersion").asText().equals(versions.path("hybrid").asText())
                || !Learning.SUGGESTION_POLICY.equals(versions.path("baseline").asText())) {
            throw invalid.get();
        }
        var expected = List.of("REVIEW", "REINFORCE", "NEXT");
        for (int i = 0; i < 3; i++) {
            var family = report.path("families").get(i);
            if (!expected.get(i).equals(family.path("family").asText()) || !family.path("hybrid").isArray()) {
                throw invalid.get();
            }
            var seen = new java.util.HashSet<String>();
            for (var candidate : family.path("hybrid")) {
                if (!seen.add(candidate.path("problemId").asText())
                        || candidate.path("primaryConcept").asText().isBlank()
                        || !problems.contains(candidate.path("problemId").asText())) {
                    throw invalid.get();
                }
            }
            var v2 = family.path("v2Suggestion");
            if (v2.isNull()) {
                // sin referencia convencional en esta familia: válido
            } else if (!v2.isObject() || !v2.path("problemId").isIntegralNumber()
                    || !problems.contains(v2.path("problemId").asText())) {
                throw invalid.get();
            }
        }
    }

    private static void validateChoice(JsonNode choice, JsonNode decision, JsonNode session,
                                       java.util.function.Supplier<Api> invalid) {
        String familyName = choice.path("family").asText();
        String source = choice.path("source").asText();
        int problemId = session.path("problem_id").asInt(-1);
        try {
            if (!OffsetDateTime.parse(session.path("started_at").asText())
                    .isAfter(OffsetDateTime.parse(decision.path("decided_at").asText()))) {
                throw invalid.get();
            }
        } catch (RuntimeException e) {
            if (e instanceof Api) throw e;
            throw invalid.get();
        }
        try {
            var chosenAt = OffsetDateTime.parse(choice.path("chosen_at").asText());
            var startedAt = OffsetDateTime.parse(session.path("started_at").asText());
            if (chosenAt.isBefore(startedAt)) throw invalid.get();
            if (session.path("finished_at").isTextual()
                    && OffsetDateTime.parse(session.path("finished_at").asText()).isBefore(chosenAt)) {
                throw invalid.get();
            }
        } catch (RuntimeException e) {
            if (e instanceof Api) throw e;
            throw invalid.get();
        }
        boolean review = session.path("review").asBoolean(false);
        if (review != "REVIEW".equals(familyName)) throw invalid.get();
        JsonNode offered = null;
        for (var family : decision.path("report").path("families")) {
            if (familyName.equals(family.path("family").asText())) offered = family;
        }
        if (offered == null || problemId < 0) throw invalid.get();
        boolean ok = switch (source) {
            case "BASELINE" -> offered.path("v2Suggestion").path("problemId").asInt(-1) == problemId;
            case "HYBRID" -> {
                boolean found = false;
                for (var candidate : offered.path("hybrid")) {
                    if (candidate.path("problemId").asInt(-1) == problemId) found = true;
                }
                yield found;
            }
            default -> false;
        };
        if (!ok) throw invalid.get();
    }

    private boolean hasRows(String table) {
        return Boolean.TRUE.equals(db.sql.queryForObject("SELECT EXISTS(SELECT 1 FROM " + table + ")", Boolean.class));
    }

    private void requireIdle() {
        if (Boolean.TRUE.equals(db.sql.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM execution WHERE state IN ('QUEUED','COMPILING','RUNNING','CANCELING'))
                    OR EXISTS(SELECT 1 FROM tutoring WHERE state IN ('QUEUED','RUNNING'))
                    OR EXISTS(SELECT 1 FROM import_job WHERE state IN ('QUEUED','RUNNING'))
                    OR EXISTS(SELECT 1 FROM judge_intent
                        WHERE state IN ('CANDIDATE','POLLING')
                           OR (state = 'CLAIMED' AND (
                               expires_at > statement_timestamp()
                               OR observed_phase IN ('AUTO_SUBMIT_AUTHORIZED','AUTO_SUBMIT_DISPATCHED')
                           ))
                           OR lease_until > statement_timestamp())
                """, Boolean.class))) {
            throw Api.conflict("Espera a que terminen las ejecuciones, consultas, importaciones o envíos activos para cambiar el espacio.");
        }
    }

    private static void closeInterrupted(ObjectNode rows) {
        var active = Map.of("execution", List.of("QUEUED", "RUNNING", "COMPILING", "CANCELING"),
                "tutoring", List.of("QUEUED", "RUNNING"));
        active.forEach((table, states) -> rows.path(table).forEach(item -> {
            if (states.contains(item.path("state").asText())) {
                ((ObjectNode) item).put("state", "FAILED").put("failure", "Trabajo pendiente cuando se creó la copia.");
                if (table.equals("execution")) ((ObjectNode) item).put("finished_at", OffsetDateTime.now().toString());
            }
        }));
    }
}
