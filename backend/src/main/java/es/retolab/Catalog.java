package es.retolab;

import com.fasterxml.jackson.databind.JsonNode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.Normalizer;
import java.time.OffsetDateTime;
import java.util.ArrayList;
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
                    classification.path("level").asInt(), problem.classificationSource());
        }, problemId);
        if (snapshot == null) throw Api.missing("El reto no está en tu catálogo. Carga su ficha con el enlace oficial.");
        return snapshot;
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
                Practice.Scheme.valueOf(scheme), row.getBoolean("favorite"), Practice.Work.valueOf(row.getString("work")),
                due != null && !due.isAfter(java.time.LocalDate.now()), db.node(row, "stats"));
    }

    static String statement(int id) { return BASE + "/problem/statement.php?id=" + id; }
}
