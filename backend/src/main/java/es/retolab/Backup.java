package es.retolab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
class Backup {
    private static final List<String> TABLES = List.of("problem", "problem_source", "test_case", "draft", "revision",
            "study", "classification_change", "execution", "execution_case", "official_result", "tutoring", "practice_session",
            "learning_observation", "adaptive_decision", "adaptive_choice");
    private static final List<String> PERSONAL = List.of("adaptive_choice", "adaptive_decision", "learning_observation", "tutoring", "official_result", "execution_case", "execution",
            "practice_session", "classification_change", "revision", "study", "draft");
    private static final String PROBLEM_COLUMNS =
            "id,title,discovered_at,stats,pedagogy,reviewed_source,starter,checked_at,personal_only,catalog_topics";
    private static final String FORMAT = "retolab-workspace";
    private static final Set<String> LANGUAGE_TABLES = Set.of("draft", "revision");
    private static final Set<String> SUPPORTED_LANGUAGES = Set.of("JAVA", "C", "CPP");
    private final Db db;
    private final Learning learning;

    Backup(Db db, Learning learning) {
        this.db = db;
        this.learning = learning;
    }

    ObjectNode export() {
        return db.transaction(() -> {
            db.sql.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY");
            int version = hasRows("adaptive_decision") ? 4 : 3;
            var backup = db.json.createObjectNode().put("format", FORMAT).put("version", version)
                    .put("exportedAt", OffsetDateTime.now().toString());
            backup.set("settings", db.json.valueToTree(learning.workspace().preferences()));
            ObjectNode rows = backup.putObject("tables");
            for (String table : TABLES) {
                if (!includes(version, table)) continue;
                String source = table.equals("problem") ? "(SELECT " + PROBLEM_COLUMNS + " FROM problem)" : table;
                String row = table.equals("tutoring") ? "to_jsonb(row) - 'provider_version'" : "to_jsonb(row)";
                String agg = table.equals("learning_observation")
                        ? "jsonb_agg(" + row + " ORDER BY row.finished_at,row.session_id)" : "jsonb_agg(" + row + ")";
                String json = db.sql.queryForObject("SELECT COALESCE(" + agg + ", '[]')::text FROM " + source + " row",
                        String.class);
                rows.set(table, db.parse(json));
            }
            closeInterrupted(rows);
            return backup;
        });
    }

    Learning.Workspace restore(UUID generation, JsonNode backup) {
        JsonNode rows = backup.path("tables");
        int version = backup.path("version").asInt(-1);
        long expectedTables = TABLES.stream().filter(table -> includes(version, table)).count();
        if (!FORMAT.equals(backup.path("format").asText()) || (version < 1 || version > 4)
                || !rows.isObject() || rows.size() != expectedTables) {
            throw Api.invalid("Selecciona una copia de Algora (formatos 2–4) o de RetoLab (formato 1).");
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
                || preferences.dismissed() == null || preferences.dismissed().size() > 20) {
            throw Api.invalid("Las preferencias de la copia no son válidas.");
        }
        Learning.Preferences restored = new Learning.Preferences(preferences.goal(), preferences.minutes(),
                preferences.concepts(), preferences.intervals(), false, preferences.dismissed(), preferences.recommender());
        return db.replace(generation, () -> {
            requireIdle();
            if (!Learning.Preferences.defaults().equals(learning.workspace().preferences())
                    || PERSONAL.stream().anyMatch(this::hasRows)
                    || Boolean.TRUE.equals(db.sql.queryForObject(
                        "SELECT EXISTS(SELECT 1 FROM test_case WHERE origin<>'PUBLIC')", Boolean.class))) {
                throw Api.conflict("La restauración requiere un espacio sin datos personales. Exporta el trabajo actual antes de vaciarlo.");
            }
            // Conserva una única instantánea coherente, incluidos los tests históricos y sus referencias.
            db.sql.update("DELETE FROM test_case");
            db.sql.update("DELETE FROM problem_source");
            db.sql.update("DELETE FROM problem");
            for (String table : TABLES) {
                if (!includes(version, table)) continue;
                String columns = table.equals("problem") ? "(" + PROBLEM_COLUMNS + ")" : "";
                String selection = table.equals("problem") ? PROBLEM_COLUMNS : "record.*";
                db.sql.update("INSERT INTO " + table + columns + " SELECT " + selection
                        + " FROM jsonb_populate_recordset(NULL::" + table + ", ?::jsonb) record", db.encode(rows.get(table)));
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
            // R-602/R-608/R-605: las proyecciones en sombra (BKT, Elo y FSRS)
            // no entran en la copia v3; se descartan y se reconstruyen
            // replayando las observaciones restauradas (las anclas Elo, desde
            // la pedagogía restaurada y las huellas congeladas en las
            // observaciones; FSRS, desde las sesiones restauradas).
            db.sql.update("DELETE FROM bkt_shadow_snapshot");
            db.sql.update("DELETE FROM elo_shadow_snapshot");
            db.sql.update("DELETE FROM elo_anchor");
            db.sql.update("DELETE FROM fsrs_shadow_snapshot");
            db.sql.update("UPDATE workspace SET generation=gen_random_uuid(),settings=?::jsonb", db.encode(restored));
            return learning.workspace();
        });
    }

    Learning.Workspace delete(UUID generation, String confirmation) {
        if (!"BORRAR".equals(confirmation)) throw Api.invalid("Escribe BORRAR para confirmar.");
        return db.replace(generation, () -> {
            requireIdle();
            PERSONAL.forEach(table -> db.sql.update("DELETE FROM " + table));
            db.sql.update("DELETE FROM bkt_shadow_snapshot");
            db.sql.update("DELETE FROM elo_shadow_snapshot");
            db.sql.update("DELETE FROM elo_anchor");
            db.sql.update("DELETE FROM fsrs_shadow_snapshot");
            db.sql.update("DELETE FROM test_case WHERE origin<>'PUBLIC'");
            db.sql.update("DELETE FROM problem WHERE personal_only");
            db.sql.update("UPDATE workspace SET generation=gen_random_uuid(),settings='{}'");
            return learning.workspace();
        });
    }

    private static boolean includes(int version, String table) {
        return switch (table) {
            case "adaptive_decision", "adaptive_choice" -> version >= 4;
            case "learning_observation" -> version >= 3;
            default -> true;
        };
    }

    private boolean hasRows(String table) {
        return Boolean.TRUE.equals(db.sql.queryForObject("SELECT EXISTS(SELECT 1 FROM " + table + ")", Boolean.class));
    }

    private void requireIdle() {
        if (Boolean.TRUE.equals(db.sql.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM execution WHERE state IN ('QUEUED','COMPILING','RUNNING','CANCELING'))
                    OR EXISTS(SELECT 1 FROM tutoring WHERE state IN ('QUEUED','RUNNING'))
                    OR EXISTS(SELECT 1 FROM import_job WHERE state IN ('QUEUED','RUNNING'))
                """, Boolean.class))) {
            throw Api.conflict("Espera a que terminen las ejecuciones, consultas e importaciones para cambiar el espacio.");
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
