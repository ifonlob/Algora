package es.retolab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Revisión explícita de clasificaciones (R-502): una clasificación provisional
 * pasa a revisada solo por un acto del usuario, con justificación, procedencia
 * completa y validación taxonómica ({@code taxonomia-v1}). Nunca automática,
 * nunca desde una estimación obsoleta y nunca con vocabulario del anexo
 * provisional. La procedencia vive en el JSONB {@code problem.pedagogy}
 * (objeto {@code provenance}); el historial durable es la fila en
 * {@code classification_change}. Sin migración.
 *
 * <p>Promover no es evidencia de aprendizaje: solo habilita las capturas R-601
 * posteriores. Nunca reescribe observaciones ya capturadas ni convierte una
 * EXCLUDED pasada en INCLUDED. No toca {@code study.classification}
 * (la precedencia personal &gt; revisada &gt; provisional de {@code Catalog}
 * queda intacta) ni la semántica de {@code needsReview}.
 */
@Service
class ClassificationReview {
    static final int MAX_JUSTIFICATION = 1000;
    static final int MAX_BATCH = 50;
    static final String REJECTED_CODE = "clasificacion_rechazada";

    static final String JUSTIFICACION_OBLIGATORIA = "justificacion_obligatoria";
    static final String JUSTIFICACION_EXCEDIDA = "justificacion_excedida";
    static final String JUSTIFICACION_INVALIDA = "justificacion_invalida";
    static final String ORIGEN_OBLIGATORIO = "origen_obligatorio";
    static final String PROBLEMA_NO_ENCONTRADO = "problema_no_encontrado";
    static final String SIN_FUENTE_ACTUAL = "sin_fuente_actual";
    static final String ESTIMACION_OBSOLETA = "estimacion_obsoleta";
    static final String CLASIFICACION_OBSOLETA = "clasificacion_obsoleta";
    static final String SIN_ESTIMACION_APLICABLE = "sin_estimacion_aplicable";
    static final String CLASIFICACION_MANUAL_OBLIGATORIA = "clasificacion_manual_obligatoria";
    static final String STATUS_PROMOTED = "PROMOTED";
    static final String STATUS_ALREADY = "ALREADY_REVIEWED";
    static final String STATUS_REJECTED = "REJECTED";

    enum Origin { PROVISIONAL, MANUAL }

    record Candidate(int problemId, Integer level, List<String> concepts, List<String> prerequisites,
                     String confidence, String estimateSource, String estimateHash) {}
    record CandidatePage(List<Candidate> items, int page, int size, boolean more) {}

    /**
     * Entrada por ficha de un lote. Las anotaciones espejan las reglas que el
     * servicio aplica por ficha; el lote no cascada Bean Validation sobre los
     * elementos a propósito, para que un rechazo por ficha no aborte el resto
     * (los códigos viajan en el informe). El endpoint individual sí valida en
     * el borde con {@link PromotionRequest}.
     */
    record Promotion(@NotNull @Min(100) @Max(999999) Integer problemId,
                     @NotBlank @Size(max = MAX_JUSTIFICATION) String justification,
                     @NotNull Origin origin, @Valid Practice.Classification classification) {}

    record PromotionRequest(@NotBlank @Size(max = MAX_JUSTIFICATION) String justification,
                            @NotNull Origin origin, @Valid Practice.Classification classification) {}

    record BatchPromotion(@NotNull @Size(min = 1, max = MAX_BATCH) List<Promotion> items) {}

    record Outcome(int problemId, String status, List<String> codes, JsonNode classification, JsonNode provenance) {}
    record BatchItem(int problemId, String status, List<String> codes) {}
    record BatchReport(List<BatchItem> items) {}

    private record Snapshot(int id, JsonNode pedagogy, String reviewedSource, JsonNode catalogTopics,
                            String fingerprint, JsonNode metadata, JsonNode personal, String personalSourceVersion) {
        private JsonNode statementEstimate() {
            return catalogTopics == null ? null : objectOrNull(catalogTopics.path("statementEstimate"));
        }

        private String statementEstimateHash() {
            var estimate = statementEstimate();
            return estimate == null ? null : textOrNull(estimate.path("hash"));
        }

        private String metadataStatementHash() {
            return metadata == null ? null : textOrNull(metadata.path("statementHash"));
        }

        private boolean staleStatementEstimate() {
            return fingerprint != null && statementEstimateHash() != null
                    && !Objects.equals(metadataStatementHash(), statementEstimateHash());
        }

        private JsonNode statementApplicableEstimate() {
            var estimate = statementEstimate();
            if (estimate == null || staleStatementEstimate()) return null;
            return present(estimate.path("estimate")) ? estimate.path("estimate") : null;
        }

        private JsonNode topicsEstimate() {
            if (catalogTopics == null) return null;
            JsonNode estimate = catalogTopics.path("estimate");
            return present(estimate) ? estimate : null;
        }

        /** Estimación provisional que Catalog mostraría: enunciado aplicable o, en su defecto, por categorías. */
        private JsonNode applicableEstimate() {
            var fromStatement = statementApplicableEstimate();
            return fromStatement != null ? fromStatement : topicsEstimate();
        }

        private String estimateSource() {
            return statementApplicableEstimate() != null ? "STATEMENT_ESTIMATE" : "TOPICS_ESTIMATE";
        }

        private boolean seedStale() {
            return fingerprint != null && present(pedagogy) && !fingerprint.equals(reviewedSource);
        }

        private boolean stalePersonal() {
            return present(personal) && !Objects.equals(fingerprint, personalSourceVersion);
        }

        private boolean needsReview() {
            return seedStale() || stalePersonal() || staleStatementEstimate();
        }

        /** Misma precedencia que Catalog.REVIEWED_CLASSIFICATION: personal vigente, luego pedagogía vigente con nivel. */
        private JsonNode reviewed() {
            if (present(personal) && Objects.equals(fingerprint, personalSourceVersion)) return personal;
            if (present(pedagogy) && Objects.equals(fingerprint, reviewedSource)
                    && pedagogy.hasNonNull("level")) return pedagogy;
            return null;
        }
    }

    private record Normalized(int level, List<String> concepts, List<String> prerequisites,
                              String reason, String confidence) {}

    private final Db db;

    ClassificationReview(Db db) {
        this.db = db;
    }

    // --- Candidatos -----------------------------------------------------

    /**
     * Fichas con clasificación provisional APLICABLE: la que {@code Catalog}
     * mostraría hoy como provisional (fuente actual presente, estimación no
     * obsoleta, sin clasificación revisada vigente y sin ninguna condición de
     * {@code needsReview}). Orden determinista por id; paginación acotada
     * como el inventario R-203 (page 0–40000, size 1–100). Lee todas las
     * fichas ordenadas por su clave primaria y filtra en memoria: el catálogo
     * local es pequeño y no hace falta un índice nuevo (sin migración).
     */
    CandidatePage candidates(int page, int size) {
        if (page < 0 || page > 40000 || size < 1 || size > 100) {
            throw Api.invalid("Revisa la paginación de candidatas a revisión.");
        }
        var all = new ArrayList<Candidate>();
        for (var snapshot : snapshots()) {
            var candidate = candidateOf(snapshot);
            if (candidate != null) all.add(candidate);
        }
        long offset = (long) page * size;
        int from = (int) Math.min(offset, all.size());
        int to = (int) Math.min(offset + size, all.size());
        return new CandidatePage(List.copyOf(all.subList(from, to)), page, size, to < all.size());
    }

    private List<Snapshot> snapshots() {
        return db.sql.query("""
                SELECT p.id,p.pedagogy,p.reviewed_source,p.catalog_topics,s.fingerprint,s.metadata,
                    st.classification,st.classification_source_version
                FROM problem p LEFT JOIN problem_source s ON s.problem_id=p.id AND s.current
                LEFT JOIN study st ON st.problem_id=p.id
                ORDER BY p.id
                """, (row, n) -> snapshotRow(row.getInt("id"), row));
    }

    private Snapshot snapshot(int id) {
        return db.one("""
                SELECT p.id,p.pedagogy,p.reviewed_source,p.catalog_topics,s.fingerprint,s.metadata,
                    st.classification,st.classification_source_version
                FROM problem p LEFT JOIN problem_source s ON s.problem_id=p.id AND s.current
                LEFT JOIN study st ON st.problem_id=p.id
                WHERE p.id=?
                """, (row, n) -> snapshotRow(row.getInt("id"), row), id);
    }

    private Snapshot snapshotRow(int id, java.sql.ResultSet row) throws java.sql.SQLException {
        return new Snapshot(id, db.node(row, "pedagogy"), row.getString("reviewed_source"),
                db.node(row, "catalog_topics"), row.getString("fingerprint"), db.node(row, "metadata"),
                db.node(row, "classification"), row.getString("classification_source_version"));
    }

    private Candidate candidateOf(Snapshot snapshot) {
        if (snapshot.fingerprint() == null || snapshot.reviewed() != null || snapshot.needsReview()) return null;
        JsonNode estimate = snapshot.applicableEstimate();
        if (estimate == null || !estimate.path("level").isIntegralNumber()) return null;
        String confidence = textOrNull(estimate.path("confidence"));
        return new Candidate(snapshot.id(), estimate.path("level").asInt(), texts(estimate.path("concepts")),
                texts(estimate.path("prerequisites")), confidence, snapshot.estimateSource(),
                "STATEMENT_ESTIMATE".equals(snapshot.estimateSource()) ? snapshot.statementEstimateHash() : null);
    }

    // --- Promoción --------------------------------------------------------

    Outcome promote(UUID generation, int problemId, PromotionRequest request) {
        if (request == null) throw Api.invalid("Faltan los datos de la revisión.");
        return rejectIfNeeded(promote(generation,
                new Promotion(problemId, request.justification(), request.origin(), request.classification())));
    }

    Outcome promote(UUID generation, Promotion input) {
        return rejectIfNeeded(evaluateInWrite(generation, input));
    }

    /**
     * Lote acotado (máx. {@value #MAX_BATCH} ids distintos, como R-204): la
     * validación estructural del lote (vacío, tamaño, ids fuera de rango o
     * repetidos) devuelve 400 sin ninguna escritura; después, cada ficha se
     * evalúa en su propia transacción {@code db.write} y un rechazo por ficha
     * no aborta las demás. El informe persiste solo en la respuesta; el
     * historial durable es {@code classification_change}.
     */
    BatchReport promoteBatch(UUID generation, BatchPromotion request) {
        var items = validateBatch(request);
        var results = new ArrayList<BatchItem>();
        for (var item : items) {
            var outcome = evaluateInWrite(generation, item);
            results.add(new BatchItem(outcome.problemId(), outcome.status(), outcome.codes()));
        }
        return new BatchReport(List.copyOf(results));
    }

    private static List<Promotion> validateBatch(BatchPromotion request) {
        if (request == null || request.items() == null || request.items().isEmpty()) {
            throw Api.invalid("El lote debe incluir al menos una ficha.");
        }
        var items = request.items();
        if (items.size() > MAX_BATCH) {
            throw Api.invalid("El lote admite como máximo " + MAX_BATCH + " fichas.");
        }
        if (items.stream().anyMatch(item -> item == null || item.problemId() == null
                || item.problemId() < 100 || item.problemId() > 999999)) {
            throw Api.invalid("Cada ficha del lote debe tener un identificador entre 100 y 999999.");
        }
        if (new HashSet<>(items.stream().map(Promotion::problemId).toList()).size() != items.size()) {
            throw Api.invalid("El lote no puede repetir la misma ficha.");
        }
        return List.copyOf(items);
    }

    private Outcome rejectIfNeeded(Outcome outcome) {
        if (!STATUS_REJECTED.equals(outcome.status())) return outcome;
        if (outcome.codes().contains(PROBLEMA_NO_ENCONTRADO)) {
            throw Api.missing("El reto no está en tu catálogo. Carga su ficha con el enlace oficial.");
        }
        throw new Api(400, REJECTED_CODE,
                "No se pudo revisar la clasificación (" + String.join(", ", outcome.codes()) + ").");
    }

    private Outcome evaluateInWrite(UUID generation, Promotion input) {
        return db.write(generation, () -> evaluate(input));
    }

    private Outcome evaluate(Promotion input) {
        int problemId = input.problemId();
        var justificationCodes = justificationCodes(input.justification());
        if (!justificationCodes.isEmpty()) return rejected(problemId, justificationCodes);
        if (input.origin() == null) return rejected(problemId, List.of(ORIGEN_OBLIGATORIO));

        var snapshot = snapshot(problemId);
        if (snapshot == null) return rejected(problemId, List.of(PROBLEMA_NO_ENCONTRADO));

        var reviewed = snapshot.reviewed();
        if (reviewed != null) {
            // Idempotente: ya revisada vigente para la huella actual. Sin escritura ni historial nuevo.
            JsonNode provenance = reviewed.path("provenance");
            return new Outcome(problemId, STATUS_ALREADY, List.of(), reviewed.deepCopy(),
                    provenance.isObject() ? provenance.deepCopy() : null);
        }
        if (snapshot.fingerprint() == null) return rejected(problemId, List.of(SIN_FUENTE_ACTUAL));

        Normalized normalized;
        String source;
        String estimateHash = null;
        if (input.origin() == Origin.PROVISIONAL) {
            if (snapshot.staleStatementEstimate()) return rejected(problemId, List.of(ESTIMACION_OBSOLETA));
            if (snapshot.seedStale() || snapshot.stalePersonal()) {
                return rejected(problemId, List.of(CLASIFICACION_OBSOLETA));
            }
            JsonNode estimate = snapshot.applicableEstimate();
            if (estimate == null) return rejected(problemId, List.of(SIN_ESTIMACION_APLICABLE));
            var codes = validateEstimate(estimate);
            if (!codes.isEmpty()) return rejected(problemId, codes);
            normalized = normalize(estimate.path("level").asInt(), texts(estimate.path("concepts")),
                    texts(estimate.path("prerequisites")), textOrNull(estimate.path("reason")),
                    textOrNull(estimate.path("confidence")));
            source = snapshot.estimateSource();
            if ("STATEMENT_ESTIMATE".equals(source)) estimateHash = snapshot.statementEstimateHash();
        } else {
            if (input.classification() == null) {
                return rejected(problemId, List.of(CLASIFICACION_MANUAL_OBLIGATORIA));
            }
            var codes = validateManual(input.classification());
            if (!codes.isEmpty()) return rejected(problemId, codes);
            var manual = input.classification();
            normalized = normalize(manual.level(), manual.concepts(), manual.prerequisites(),
                    manual.reason(), manual.confidence().name());
            source = "MANUAL";
        }

        var provenance = db.json.createObjectNode();
        provenance.put("source", source);
        if (estimateHash != null) provenance.put("estimateHash", estimateHash);
        provenance.put("taxonomyVersion", Taxonomy.VERSION);
        provenance.put("justification", input.justification().strip());
        provenance.put("reviewedAt", OffsetDateTime.now().toString());

        var pedagogy = snapshot.pedagogy() != null && snapshot.pedagogy().isObject()
                ? (ObjectNode) snapshot.pedagogy().deepCopy() : db.json.createObjectNode();
        pedagogy.remove("provenance");
        pedagogy.put("level", normalized.level());
        pedagogy.set("concepts", stringArray(normalized.concepts()));
        pedagogy.set("prerequisites", stringArray(normalized.prerequisites()));
        pedagogy.put("reason", normalized.reason());
        pedagogy.put("confidence", normalized.confidence());
        pedagogy.set("provenance", provenance);

        // Guarda condicional sobre la foto leída: si otra promoción ganó en paralelo,
        // la fila ya no coincide y esta transacción no duplica historial.
        int updated = db.sql.update("""
                UPDATE problem SET pedagogy=?::jsonb, reviewed_source=?
                WHERE id=? AND pedagogy IS NOT DISTINCT FROM ?::jsonb AND reviewed_source IS NOT DISTINCT FROM ?
                """, db.encode(pedagogy), snapshot.fingerprint(), problemId,
                snapshot.pedagogy() == null ? null : db.encode(snapshot.pedagogy()), snapshot.reviewedSource());
        if (updated != 1) {
            var now = snapshot(problemId);
            var winner = now == null ? null : now.reviewed();
            if (winner != null) {
                JsonNode winnerProvenance = winner.path("provenance");
                return new Outcome(problemId, STATUS_ALREADY, List.of(), winner.deepCopy(),
                        winnerProvenance.isObject() ? winnerProvenance.deepCopy() : null);
            }
            return rejected(problemId, List.of("edicion_en_conflicto"));
        }
        db.sql.update("""
                INSERT INTO classification_change(problem_id,previous,replacement) VALUES (?,?::jsonb,?::jsonb)
                """, problemId,
                snapshot.pedagogy() == null ? "null" : db.encode(snapshot.pedagogy()), db.encode(pedagogy));
        return new Outcome(problemId, STATUS_PROMOTED, List.of(), pedagogy.deepCopy(), provenance.deepCopy());
    }

    private static Outcome rejected(int problemId, List<String> codes) {
        return new Outcome(problemId, STATUS_REJECTED, List.copyOf(codes), null, null);
    }

    // --- Validación -------------------------------------------------------

    private static List<String> justificationCodes(String justification) {
        if (justification == null || justification.strip().isEmpty()) return List.of(JUSTIFICACION_OBLIGATORIA);
        if (justification.indexOf('\0') >= 0) return List.of(JUSTIFICACION_INVALIDA);
        if (justification.length() > MAX_JUSTIFICATION) return List.of(JUSTIFICACION_EXCEDIDA);
        return List.of();
    }

    private List<String> validateEstimate(JsonNode estimate) {
        // Asimetría consciente (F-2): una estimación sin campo `prerequisites` se promueve
        // con lista vacía (textsOrNull la trata como ausente), porque las estimaciones
        // generadas siempre lo traen; solo MANUAL exige el campo presente.
        var codes = new ArrayList<>(Taxonomy.INSTANCE.validateClassification(estimate));
        addBeanCodes(codes, textsOrNull(estimate.path("concepts")), textsOrNull(estimate.path("prerequisites")),
                textOrNull(estimate.path("reason")));
        return codes;
    }

    private List<String> validateManual(Practice.Classification manual) {
        var node = db.json.createObjectNode();
        if (manual.level() != null) node.put("level", manual.level());
        if (manual.concepts() != null) node.set("concepts", stringArrayAllowingNulls(manual.concepts()));
        if (manual.prerequisites() != null) node.set("prerequisites", stringArrayAllowingNulls(manual.prerequisites()));
        if (manual.confidence() != null) node.put("confidence", manual.confidence().name());
        var codes = new ArrayList<>(Taxonomy.INSTANCE.validateClassification(node));
        if (manual.prerequisites() == null) codes.add("prerrequisitos_obligatorios");
        // Bean Validation de Practice.Classification (tamaños, reason, elementos, duplicados),
        // que validateClassification no re-chequea por diseño (R-501).
        addBeanCodes(codes, manual.concepts(), manual.prerequisites(), manual.reason());
        return codes;
    }

    private static void addBeanCodes(List<String> codes, List<String> concepts, List<String> prerequisites,
                                     String reason) {
        Set<String> added = new HashSet<>(codes);
        java.util.function.Consumer<String> add = code -> {
            if (added.add(code)) codes.add(code);
        };
        if (concepts != null && concepts.size() > 12) add.accept("conceptos_excedidos");
        if (prerequisites != null && prerequisites.size() > 12) add.accept("prerrequisitos_excedidos");
        addElementCodes(codes, concepts, "concepto");
        addElementCodes(codes, prerequisites, "prerrequisito");
        if (reason == null || reason.strip().isEmpty()) {
            add.accept("razon_obligatoria");
        } else {
            if (reason.length() > 400) add.accept("razon_excedida");
            if (reason.indexOf('\0') >= 0) add.accept("razon_invalida");
        }
    }

    private static void addElementCodes(List<String> codes, List<String> values, String kind) {
        if (values == null) return;
        var seen = new LinkedHashSet<String>();
        String blankCode = kind + "_vacio";
        String longCode = kind + "_excedido";
        for (String value : values) {
            if (value == null || value.strip().isEmpty()) {
                if (!codes.contains(blankCode)) codes.add(blankCode);
                continue;
            }
            if (value.length() > 60 && !codes.contains(longCode)) codes.add(longCode);
            // Duplicados tras normalizar id→nombre canónico: «arrays» y «Arrays» colisionan (F-1).
            String canonical = canonicalName(value);
            if (!seen.add(canonical)) {
                String duplicate = kind + "_duplicado:" + canonical;
                if (!codes.contains(duplicate)) codes.add(duplicate);
            }
        }
    }

    private static Normalized normalize(int level, List<String> concepts, List<String> prerequisites,
                                        String reason, String confidence) {
        return new Normalized(level, canonicalNames(concepts), canonicalNames(prerequisites),
                reason == null ? "" : reason.strip(), confidence);
    }

    private static String canonicalName(String value) {
        return Taxonomy.INSTANCE.conceptById(value).map(Taxonomy.Concept::name).orElse(value);
    }

    /** Un id de la taxonomía se guarda como su nombre canónico (concepts[0] alimenta R-601). */
    private static List<String> canonicalNames(List<String> values) {
        if (values == null) return List.of();
        var result = new ArrayList<String>(values.size());
        for (String value : values) result.add(canonicalName(value));
        return List.copyOf(result);
    }

    private ArrayNode stringArray(List<String> values) {
        var array = db.json.createArrayNode();
        values.forEach(array::add);
        return array;
    }

    private ArrayNode stringArrayAllowingNulls(List<String> values) {
        var array = db.json.createArrayNode();
        for (String value : values) {
            if (value == null) array.addNull(); else array.add(value);
        }
        return array;
    }

    // --- Semántica Catalog replicada sobre la foto cruda -------------------
    // Misma precedencia y mismas tres condiciones de needsReview que Catalog:
    // personal vigente > pedagogía revisada vigente > estimación de enunciado
    // aplicable > estimación por categorías. Sin redefinir needsReview.

    private static boolean present(JsonNode node) {
        return node != null && !node.isNull() && !node.isMissingNode();
    }

    private static String textOrNull(JsonNode node) {
        return node != null && node.isTextual() ? node.asText() : null;
    }

    private static List<String> texts(JsonNode node) {
        var stored = textsOrNull(node);
        return stored == null ? List.of() : stored;
    }

    private static List<String> textsOrNull(JsonNode node) {
        if (!present(node) || !node.isArray()) return null;
        var result = new ArrayList<String>();
        for (JsonNode item : node) result.add(item.isTextual() ? item.asText() : null);
        return result;
    }

    private static JsonNode objectOrNull(JsonNode node) {
        return present(node) && node.isObject() ? node : null;
    }
}
