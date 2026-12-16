package es.retolab;

import com.fasterxml.jackson.databind.JsonNode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.Normalizer;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
class Catalog {
    static final String BASE = "https://aceptaelreto.com";
    static final int PAGE_SIZE = 30;
    static final int MAX_CONCEPT_LENGTH = 150;
    private static final Pattern DISPLAY_ID = Pattern.compile("^#\\h*([0-9]{1,6})\\b");
    private static final Pattern SOURCE_HASH = Pattern.compile("[0-9a-f]{64}");
    private static final String PERSONAL_CLASSIFICATION = """
            CASE WHEN s.fingerprint IS NOT DISTINCT FROM st.classification_source_version THEN st.classification END
            """;
    private static final String REVIEWED_CLASSIFICATION = "COALESCE(" + PERSONAL_CLASSIFICATION + ", " + """
            CASE WHEN s.fingerprint IS NOT DISTINCT FROM p.reviewed_source AND p.pedagogy->>'level' IS NOT NULL
                 THEN p.pedagogy END)
            """;
    private static final String STALE_STATEMENT_ESTIMATE = """
            (s.fingerprint IS NOT NULL
             AND (p.catalog_topics #>> '{statementEstimate,hash}') IS NOT NULL
             AND (s.metadata->>'statementHash') IS DISTINCT FROM (p.catalog_topics #>> '{statementEstimate,hash}'))
            """;
    private static final String STATEMENT_ESTIMATE = "CASE WHEN NOT " + STALE_STATEMENT_ESTIMATE
            + " THEN NULLIF(p.catalog_topics #> '{statementEstimate,estimate}', 'null'::jsonb) END";
    private static final String CLASSIFICATION = "COALESCE(" + REVIEWED_CLASSIFICATION + ", " + STATEMENT_ESTIMATE
            + ", NULLIF(p.catalog_topics->'estimate', 'null'::jsonb))";
    private static final String CONCEPTS = "COALESCE((" + REVIEWED_CLASSIFICATION + ")->'concepts','[]'::jsonb)"
            + " || COALESCE((" + STATEMENT_ESTIMATE + ")->'concepts','[]'::jsonb)"
            + " || COALESCE(p.catalog_topics->'concepts','[]'::jsonb)";
    private static final String WORK = """
            COALESCE(st.work, CASE WHEN EXISTS (SELECT 1 FROM draft d WHERE d.problem_id=p.id) THEN 'ACTIVE' ELSE 'NEW' END)
            """;
    private static final String FROM = """
            FROM problem p LEFT JOIN problem_source s ON s.problem_id=p.id AND s.current
            LEFT JOIN study st ON st.problem_id=p.id
            """;
    private static final String SELECT = """
            SELECT p.id,COALESCE(st.personal_title,p.title) AS title,p.volume,p.starter,p.stats,p.checked_at,s.fingerprint,s.metadata,
                p.pedagogy,p.reviewed_source,p.catalog_topics, st.favorite, st.review_at,
                (st.classification IS NOT NULL AND s.fingerprint IS DISTINCT FROM st.classification_source_version) AS stale_personal,
            """ + WORK + " AS work, " + """
                EXISTS(SELECT 1 FROM test_case t WHERE t.problem_id=p.id AND t.source_version=s.fingerprint) AS sample,
            """ + CLASSIFICATION + " AS classification, (" + REVIEWED_CLASSIFICATION + ") IS NOT NULL AS reviewed, "
            + "(" + STATEMENT_ESTIMATE + ") IS NOT NULL AS estimated_from_statement, "
            + STALE_STATEMENT_ESTIMATE + " AS stale_statement_estimate, " + CONCEPTS + " AS concepts " + FROM;

    record Query(String search, Integer volume, String concept, Integer level, Practice.Work work,
                 boolean favorite, boolean due, boolean review, int page) {}
    record Problem(int id, String title, int volume, String url, String state, boolean starter, boolean hasSample,
                   List<String> concepts, JsonNode classification, String classificationSource, boolean provisional, boolean needsReview,
                   Practice.Scheme scheme,
                   boolean favorite, Practice.Work work, boolean reviewDue, JsonNode stats) {}
    record Detail(Problem problem, JsonNode source, JsonNode reading, JsonNode topicSource, String sourceVersion, OffsetDateTime checkedAt,
                  Practice.Draft draft, Map<Language, Practice.Draft> drafts, Practice.Study study, List<Practice.Case> tests) {}
    record Coverage(int discovered, int imported, int withSamples, int indexed, int withConcepts, int classified, int reviewed, List<Integer> volumes,
                     List<String> concepts, List<Integer> levels) {}
    record Page(List<Problem> items, int page, boolean more) {}
    record ClassificationEvidence(String status, String sourceVersion, String version,
                                  List<String> concepts, Integer level, String provenance) {}

    /** Códigos estables de incidencia del inventario R-203, derivados solo de la BD local. */
    static final String INC_SIN_FUENTE = "SIN_FUENTE_ACTUAL";
    static final String INC_SIN_MUESTRAS = "SIN_MUESTRAS_PUBLICAS";
    static final String INC_SIN_COMPROBAR = "SIN_COMPROBAR";
    static final String INC_CLAS_PROVISIONAL = "CLASIFICACION_PROVISIONAL";
    static final String INC_CLAS_OBSOLETA = "CLASIFICACION_OBSOLETA";
    static final String INC_SIN_CLASIFICAR = "SIN_CLASIFICAR";
    static final List<String> INCIDENCE_CODES = List.of(INC_SIN_FUENTE, INC_SIN_MUESTRAS, INC_SIN_COMPROBAR,
            INC_CLAS_PROVISIONAL, INC_CLAS_OBSOLETA, INC_SIN_CLASIFICAR);
    /** Estados de clasificación del inventario: REVIEWED, PROVISIONAL, STALE o UNCLASSIFIED. */
    record InventoryEntry(int id, int volume, OffsetDateTime discoveredAt, OffsetDateTime checkedAt,
                          boolean hasCurrentSource, boolean hasPublicSample, String classificationState,
                          String sourceVersion, String reviewedSource, String classificationSourceVersion,
                          List<String> incidences) {}
    record InventorySummary(int discovered, int withCurrentSource, int withPublicSample, int classified, int reviewed,
                            Map<String, Integer> incidences, Double sampleCoverage, Double didacticCoverage) {}
    record VolumeCoverage(int volume, int discovered, int withCurrentSource, int withPublicSample, int classified, int reviewed,
                          Map<String, Integer> incidences, Double sampleCoverage, Double didacticCoverage) {}
    record CoverageInventory(OffsetDateTime countedAt, InventorySummary totals, List<VolumeCoverage> volumes,
                             List<InventoryEntry> entries, int page, int size, boolean more) {}

    private final Db db;
    private final Practice practice;

    Catalog(Db db, Practice practice) {
        this.db = db;
        this.practice = practice;
    }

    Page list(Query filter) {
        if (filter.page() < 0 || filter.page() > 40000 || (filter.level() != null
                && (filter.level() < 0 || filter.level() > 5))) throw Api.invalid("Revisa los filtros del catálogo.");
        var sql = new StringBuilder(SELECT + " WHERE true");
        var args = new ArrayList<>();
        if (filter.search() != null && !filter.search().isBlank()) {
            String search = filter.search().strip();
            var displayedId = DISPLAY_ID.matcher(search);
            if (displayedId.find()) {
                sql.append(" AND p.id=?");
                args.add(Integer.parseInt(displayedId.group(1)));
            } else {
                String q = Normalizer.normalize(search.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                        .replaceAll("\\p{M}+", "").replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
                if (!q.isEmpty()) {
                    sql.append("""
                             AND (strpos(regexp_replace(translate(lower(p.title),'áéíóúüñ','aeiouun'),
                                    '[^[:alnum:]]+', ' ', 'g'),?)>0
                                  OR strpos(regexp_replace(translate(lower(st.personal_title),'áéíóúüñ','aeiouun'),
                                    '[^[:alnum:]]+', ' ', 'g'),?)>0 OR strpos(p.id::text,?)=1)
                            """);
                args.add(q);
                args.add(q);
                args.add(q);
                }
            }
        }
        if (filter.volume() != null) {
            sql.append(" AND p.volume=?");
            args.add(filter.volume());
        }
        if (filter.concept() != null && !filter.concept().isBlank()) {
            sql.append(" AND (").append(CONCEPTS).append(") @> to_jsonb(ARRAY[?::text])");
            args.add(filter.concept());
        }
        if (filter.level() != null) {
            sql.append(" AND COALESCE((").append(CLASSIFICATION).append("->>'level')::integer,0)=?");
            args.add(filter.level());
        }
        if (filter.work() != null) {
            sql.append(" AND ").append(WORK).append("=?");
            args.add(filter.work().name());
        }
        if (filter.favorite()) sql.append(" AND st.favorite");
        if (filter.due()) sql.append(" AND st.review_at<=CURRENT_DATE");
        if (filter.review()) sql.append(" AND (st.work='REVIEW' OR st.review_at IS NOT NULL)");
        sql.append(" ORDER BY p.starter DESC,p.id LIMIT ? OFFSET ?");
        args.add(PAGE_SIZE + 1);
        args.add(filter.page() * (long) PAGE_SIZE);
        List<Problem> rows = db.sql.query(sql.toString(), this::problemRow, args.toArray());
        return new Page(rows.subList(0, Math.min(PAGE_SIZE, rows.size())), filter.page(), rows.size() > PAGE_SIZE);
    }

    Detail detail(int id) {
        return db.transaction(() -> {
            Detail detail = db.one(SELECT + " WHERE p.id=?", (row, n) -> {
                var drafts = practice.drafts(id);
                return new Detail(problemRow(row, n), db.node(row, "metadata"), editorialReading(row),
                        db.node(row, "catalog_topics"), row.getString("fingerprint"),
                        row.getObject("checked_at", OffsetDateTime.class), drafts.get(Language.JAVA),
                        drafts, practice.study(id), practice.tests(id, 0));
            }, id);
            if (detail == null) throw Api.missing("El reto no está en tu catálogo. Carga su ficha con el enlace oficial.");
            return detail;
        });
    }

    private JsonNode editorialReading(ResultSet row) throws SQLException {
        if (!java.util.Objects.equals(row.getString("fingerprint"), row.getString("reviewed_source"))) return null;
        JsonNode pedagogy = db.node(row, "pedagogy");
        if (pedagogy == null || !pedagogy.has("summary")) return null;
        return db.json.createObjectNode()
                .put("summary", pedagogy.path("summary").asText(""))
                .put("input", pedagogy.path("input").asText("Consulta la entrada en el original."))
                .put("output", pedagogy.path("output").asText("Consulta la salida en el original."));
    }

    Coverage coverage() {
        return db.one("""
                WITH entries AS (
                    SELECT p.volume, s.fingerprint, p.catalog_topics IS NOT NULL AS indexed,
                        EXISTS(SELECT 1 FROM test_case t WHERE t.problem_id=p.id
                            AND t.source_version=s.fingerprint) AS sample,
                """ + CLASSIFICATION + " AS classification, (" + REVIEWED_CLASSIFICATION + ") IS NOT NULL AS reviewed, "
                + CONCEPTS + " AS concepts " + FROM + """
                )
                SELECT count(*) AS discovered, count(fingerprint) AS imported,
                    count(*) FILTER (WHERE sample) AS samples,
                    count(*) FILTER (WHERE indexed) AS indexed,
                    count(*) FILTER (WHERE jsonb_array_length(concepts)>0) AS with_concepts,
                    count(*) FILTER (WHERE classification->>'level' IS NOT NULL) AS classified,
                    count(*) FILTER (WHERE reviewed) AS reviewed,
                    ARRAY(SELECT DISTINCT volume FROM entries ORDER BY volume) AS volumes,
                    ARRAY(SELECT DISTINCT (classification->>'level')::integer AS level FROM entries
                          WHERE classification->>'level' IS NOT NULL ORDER BY level) AS levels,
                    ARRAY(SELECT DISTINCT concept
                          FROM entries CROSS JOIN LATERAL
                            jsonb_array_elements_text(concepts) AS labels(concept)
                          WHERE concept IS NOT NULL ORDER BY concept) AS concepts
                FROM entries
                """, (row, n) -> new Coverage(row.getInt("discovered"), row.getInt("imported"),
                row.getInt("samples"), row.getInt("indexed"), row.getInt("with_concepts"),
                row.getInt("classified"), row.getInt("reviewed"), List.of((Integer[]) row.getArray("volumes").getArray()),
                List.of((String[]) row.getArray("concepts").getArray()), List.of((Integer[]) row.getArray("levels").getArray())));
    }

    /**
     * Inventario de cobertura por ficha y volumen (R-203). Foto sobre la BD local:
     * {@code countedAt} es el instante de esta consulta, no una medición en vivo del
     * catálogo oficial. Reutiliza la semántica de {@link #coverage()} y de
     * {@link #problemRow}: fuente actual, muestra de la versión vigente, clasificación
     * revisada/provisional y pedagogía obsoleta. Sin red ni importación implícita.
     */
    CoverageInventory coverageInventory(int page, int size) {
        if (page < 0 || page > 40000 || size < 1 || size > 100) {
            throw Api.invalid("Revisa la paginación del inventario de cobertura.");
        }
        OffsetDateTime countedAt = OffsetDateTime.now();
        // Una sola lectura ordenada por volumen e id: agregados y página comparten la misma foto.
        // «classifiedLevel» replica coverage(): nivel presente en CLASSIFICATION vigente.
        List<InventoryRow> all = db.sql.query("""
                SELECT p.id,p.volume,p.discovered_at,p.checked_at,s.fingerprint,p.reviewed_source,
                    st.classification_source_version,
                    (st.classification IS NOT NULL AND s.fingerprint IS DISTINCT FROM st.classification_source_version) AS stale_personal,
                    (s.fingerprint IS NOT NULL AND p.pedagogy IS NOT NULL
                     AND s.fingerprint IS DISTINCT FROM p.reviewed_source) AS seed_stale,
                    EXISTS(SELECT 1 FROM test_case t WHERE t.problem_id=p.id
                        AND t.source_version=s.fingerprint) AS sample,
                """ + CLASSIFICATION + " AS classification, (" + REVIEWED_CLASSIFICATION + ") IS NOT NULL AS reviewed, "
                + STALE_STATEMENT_ESTIMATE + " AS stale_statement_estimate " + FROM + """
                ORDER BY p.volume,p.id
                """, (row, n) -> {
            String fingerprint = row.getString("fingerprint");
            boolean hasSource = fingerprint != null;
            boolean hasSample = row.getBoolean("sample");
            boolean reviewed = row.getBoolean("reviewed");
            JsonNode classification = db.node(row, "classification");
            boolean classified = classification != null && classification.hasNonNull("level");
            boolean seedStale = row.getBoolean("seed_stale");
            boolean stalePersonal = row.getBoolean("stale_personal");
            // Misma condición que needsReview en problemRow: semilla, personal o estimación de enunciado obsoleta.
            boolean staleStatementEstimate = row.getBoolean("stale_statement_estimate");
            String state;
            if (reviewed) {
                state = "REVIEWED";
            } else if (seedStale || stalePersonal || staleStatementEstimate) {
                state = "STALE";
            } else if (classified) {
                state = "PROVISIONAL";
            } else {
                state = "UNCLASSIFIED";
            }
            var incidences = new ArrayList<String>();
            if (!hasSource) incidences.add(INC_SIN_FUENTE);
            if (hasSource && !hasSample) incidences.add(INC_SIN_MUESTRAS);
            OffsetDateTime checkedAt = row.getObject("checked_at", OffsetDateTime.class);
            if (checkedAt == null) incidences.add(INC_SIN_COMPROBAR);
            switch (state) {
                case "PROVISIONAL" -> incidences.add(INC_CLAS_PROVISIONAL);
                case "STALE" -> incidences.add(INC_CLAS_OBSOLETA);
                case "UNCLASSIFIED" -> incidences.add(INC_SIN_CLASIFICAR);
                default -> { }
            }
            return new InventoryRow(new InventoryEntry(row.getInt("id"), row.getInt("volume"),
                    row.getObject("discovered_at", OffsetDateTime.class), checkedAt,
                    hasSource, hasSample, state, fingerprint, row.getString("reviewed_source"),
                    row.getString("classification_source_version"), List.copyOf(incidences)), classified);
        });
        InventorySummary totals = summarize(all);
        var byVolume = new LinkedHashMap<Integer, List<InventoryRow>>();
        for (var row : all) byVolume.computeIfAbsent(row.entry().volume(), v -> new ArrayList<>()).add(row);
        var volumes = new ArrayList<VolumeCoverage>();
        for (var group : byVolume.entrySet()) {
            var summary = summarize(group.getValue());
            volumes.add(new VolumeCoverage(group.getKey(), summary.discovered(), summary.withCurrentSource(),
                    summary.withPublicSample(), summary.classified(), summary.reviewed(), summary.incidences(),
                    summary.sampleCoverage(), summary.didacticCoverage()));
        }
        long offset = (long) page * size;
        int from = (int) Math.min(offset, all.size());
        int to = (int) Math.min(offset + size, all.size());
        var entries = all.subList(from, to).stream().map(InventoryRow::entry).toList();
        return new CoverageInventory(countedAt, totals, List.copyOf(volumes), entries, page, size, to < all.size());
    }

    private record InventoryRow(InventoryEntry entry, boolean classifiedLevel) {}

    private static InventorySummary summarize(List<InventoryRow> rows) {
        var incidences = new LinkedHashMap<String, Integer>();
        for (String code : INCIDENCE_CODES) incidences.put(code, 0);
        int withSource = 0;
        int withSample = 0;
        int classified = 0;
        int reviewed = 0;
        for (var row : rows) {
            var entry = row.entry();
            if (entry.hasCurrentSource()) withSource++;
            if (entry.hasPublicSample()) withSample++;
            if (row.classifiedLevel()) classified++;
            if ("REVIEWED".equals(entry.classificationState())) reviewed++;
            for (String code : entry.incidences()) incidences.merge(code, 1, Integer::sum);
        }
        int discovered = rows.size();
        Double sampleCoverage = discovered == 0 ? null : (double) withSample / discovered;
        Double didacticCoverage = discovered == 0 ? null : (double) reviewed / discovered;
        return new InventorySummary(discovered, withSource, withSample, classified, reviewed, incidences,
                sampleCoverage, didacticCoverage);
    }

    List<Problem> classifiedForLearning() {
        return db.sql.query(SELECT + " WHERE (" + REVIEWED_CLASSIFICATION + "->>'level') IS NOT NULL ORDER BY p.id", this::problemRow);
    }

    ClassificationEvidence evidenceClassification(int problemId) {
        var snapshot = db.one(SELECT + " WHERE p.id=?", (row, n) -> {
            var problem = problemRow(row, n);
            var classification = problem.classification();
            var source = evidenceSource(row.getString("fingerprint"));
            if (classification == null || classification.path("level").isNull()) {
                return new ClassificationEvidence("UNCLASSIFIED", source, null, List.of(), null, null);
            }
            if (problem.provisional()) {
                return new ClassificationEvidence("PROVISIONAL", source, null, List.of(), null, problem.classificationSource());
            }
            return new ClassificationEvidence("REVIEWED", source, Db.hash(classification.toString()),
                    classification.path("concepts").valueStream().map(JsonNode::asText).toList(),
                    reviewedDifficultyLevel(classification), problem.classificationSource());
        }, problemId);
        if (snapshot == null) throw Api.missing("El reto no está en tu catálogo. Carga su ficha con el enlace oficial.");
        return snapshot;
    }

    /**
     * Clasificación revisada vigente anclable para Elo (R-608): nivel 1–5
     * con la semántica exacta de {@code REVIEWED_CLASSIFICATION} de esta
     * clase (personal ligada a la huella actual o pedagogía semilla con
     * {@code reviewed_source} igual a la huella actual y nivel). Devuelve
     * {@code null} si el problema no existe o su clasificación vigente no
     * es revisada con nivel: una provisional nunca ancla. Expone además
     * la huella del JSON revisado, la versión de fuente evidenciable y
     * la {@code reviewed_source} vigente para contrastarlas con las
     * huellas congeladas en una observación.
     */
    record ReviewedLevel(int level, String version, String sourceVersion, String reviewedSource) {}

    ReviewedLevel reviewedLevel(int problemId) {
        return db.one(SELECT + " WHERE p.id=?", (row, n) -> {
            if (!row.getBoolean("reviewed")) return null;
            JsonNode classification = db.node(row, "classification");
            Integer level = reviewedDifficultyLevel(classification);
            if (level == null) return null;
            return new ReviewedLevel(level, Db.hash(classification.toString()),
                    evidenceSource(row.getString("fingerprint")), row.getString("reviewed_source"));
        }, problemId);
    }

    private static Integer reviewedDifficultyLevel(JsonNode classification) {
        if (classification == null) return null;
        JsonNode level = classification.path("level");
        if (!level.isIntegralNumber() || !level.canConvertToInt()) return null;
        int value = level.intValue();
        return value >= 1 && value <= 5 ? value : null;
    }

    /**
     * Esquema de entrada declarado en la pedagogía revisada. Un valor
     * desconocido o futuro (p. ej. de una revisión posterior del catálogo)
     * no debe romper el catálogo: se degrada a GENERIC, que es la plantilla
     * neutra, en vez de propagar el IllegalArgumentException de valueOf.
     */
    static Practice.Scheme resolveScheme(String scheme) {
        if (scheme == null) return Practice.Scheme.GENERIC;
        try {
            return Practice.Scheme.valueOf(scheme);
        } catch (IllegalArgumentException e) {
            return Practice.Scheme.GENERIC;
        }
    }

    static String evidenceSource(String sourceVersion) {
        if (sourceVersion == null || SOURCE_HASH.matcher(sourceVersion).matches()) return sourceVersion;
        return "sha256:" + Db.hash(sourceVersion);
    }

    private Problem problemRow(ResultSet row, int ignored) throws SQLException {
        int id = row.getInt("id");
        String version = row.getString("fingerprint");
        boolean hasSample = row.getBoolean("sample");
        String state = hasSample ? "SAMPLES" : version != null ? "IMPORTED" : "DISCOVERED";
        JsonNode classification = db.node(row, "classification");
        if (classification != null && classification.path("level").isMissingNode()) classification = null;
        List<String> concepts = db.node(row, "concepts").valueStream().map(JsonNode::asText).distinct().toList();
        JsonNode pedagogy = db.node(row, "pedagogy");
        boolean seedStale = version != null && pedagogy != null && !version.equals(row.getString("reviewed_source"));
        boolean needsReview = seedStale || row.getBoolean("stale_personal") || row.getBoolean("stale_statement_estimate");
        String scheme = pedagogy != null && !seedStale ? pedagogy.path("scheme").asText("GENERIC") : "GENERIC";
        boolean provisional = classification != null && !row.getBoolean("reviewed");
        String provenance = null;
        if (provisional) {
            provenance = row.getBoolean("estimated_from_statement")
                    ? "Estimación a partir del enunciado" : "Estimación por categorías oficiales";
        } else if (classification != null) {
            provenance = classification.has("id") ? "Revisión inicial de Algora" : "Revisión personal";
        }
        var due = row.getObject("review_at", java.time.LocalDate.class);
        return new Problem(id, row.getString("title"), row.getInt("volume"), statement(id), state,
                row.getBoolean("starter"), hasSample, concepts, classification, provenance, provisional, needsReview,
                resolveScheme(scheme), row.getBoolean("favorite"), Practice.Work.valueOf(row.getString("work")),
                due != null && !due.isAfter(java.time.LocalDate.now()), db.node(row, "stats"));
    }

    static String statement(int id) { return BASE + "/problem/statement.php?id=" + id; }
}
