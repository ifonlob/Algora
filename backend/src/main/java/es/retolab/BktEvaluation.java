package es.retolab;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Evaluación comparada derivada del prototipo BKT (R-603), en modo sombra.
 *
 * <p>Lee el MISMO universo que {@link BktShadow}/{@code TemporalTrials}
 * (corrección H + P2-2): deduplica con {@link BktShadow#deduplicatedKeep}
 * sobre TODAS las filas de {@code learning_observation} en orden
 * {@code finished_at ASC, session_id ASC} y solo después filtra las
 * elegibles (solo {@code INCLUDED} resueltas con clasificación revisada y
 * concepto congelado) por nombre CANÓNICO ({@code Taxonomy.canonicalName}).
 * Deduplicar solo entre elegibles contaría una segunda fila cuyo testigo o
 * sesión solapada ya consumió una primera fila no elegible (p. ej. EXCLUDED
 * con el mismo testigo): la sombra la da por consumida y esta evaluación
 * también (0), nunca 1. Pasa la serie por {@link BktEvaluator}:
 * predicción previa al intento, línea base de tasa histórica previa
 * suavizada, Brier/log loss y bandas con recuentos.
 * Es de solo lectura: la evaluación es derivada, no persiste nada, no
 * reproyecta el snapshot de sombra y no toca dashboard, {@code pedagogia-v1},
 * progreso ni fechas de repaso. Sin negativos fiables en v1, el veredicto
 * sobre datos almacenados será de soporte insuficiente (la elegibilidad
 * exige ambas clases): eso es el resultado honesto, no un fallo.
 */
@Service
class BktEvaluation {

    static final String MODE = "shadow";

    /** Por qué no hay intervalo: única noción de incertidumbre representable en v1. */
    static final String UNCERTAINTY_NOTE =
            "Sin intervalo de confianza en v1: con un único estudiante y parámetros sin calibrar "
            + "sería un modelo inventado. predictionStdDev es la dispersión descriptiva de las "
            + "predicciones previas emitidas, no un intervalo; el soporte exige n>="
            + BktEvaluator.MIN_SUPPORT + " y ambas clases.";

    static final int MAX_CONCEPTS = 200;

    record Report(String mode, boolean calibrated, String policyVersion, Bkt.Params params,
                  String baseline, int minSupport, String uncertaintyNote,
                  List<BktEvaluator.ConceptResult> concepts, BktEvaluator.Metrics globalMetrics,
                  boolean globalSupported, BktEvaluator.Verdict globalVerdict,
                  List<BktEvaluator.Band> calibrationBands, int totalObservations,
                  int totalConcepts, boolean truncated) {
        Report {
            concepts = List.copyOf(concepts);
            calibrationBands = List.copyOf(calibrationBands);
        }
    }

    private record ProjectionRow(int problemId, OffsetDateTime startedAt, OffsetDateTime finishedAt,
                                 String concept, boolean eligible, boolean correct, String attemptId) {}

    private final Db db;

    BktEvaluation(Db db) {
        this.db = db;
    }

    /**
     * Evalúa un concepto si se pide, o todos los conceptos con observaciones
     * elegibles (ordenados, acotados a {@link #MAX_CONCEPTS} como en sombra).
     * Los conceptos degenerados de una copia artesanal se filtran al enumerar;
     * la petición explícita se valida. {@code totalObservations} suma lo
     * evaluado de los conceptos devueltos.
     */
    Report evaluate(String concept) {
        // Una sola lectura de TODAS las filas (orden finished_at, session_id):
        // la deduplicación corre sobre ese universo completo, como en la
        // sombra y en la extracción temporal (P2-2); después se filtran las
        // elegibles por nombre canónico. Los conceptos degenerados de una
        // copia artesanal se filtran al enumerar; la petición explícita se
        // valida y se canonicaliza.
        var rows = allRows();
        boolean[] keep = BktShadow.deduplicatedKeep(rows.stream()
                .map(r -> new BktShadow.ProjectionRow(r.problemId(), r.startedAt(), r.finishedAt(), r.attemptId()))
                .toList());
        Map<String, List<Boolean>> outcomesByCanonical = new LinkedHashMap<>();
        for (int i = 0; i < rows.size(); i++) {
            if (!keep[i] || !rows.get(i).eligible()) continue;
            var row = rows.get(i);
            outcomesByCanonical.computeIfAbsent(Taxonomy.INSTANCE.canonicalName(row.concept()),
                    ignored -> new ArrayList<>()).add(row.correct());
        }
        List<String> concepts;
        int total;
        if (concept != null) {
            checkedConcept(concept);
            concepts = List.of(Taxonomy.INSTANCE.canonicalName(concept));
            total = 1;
        } else {
            var all = outcomesByCanonical.keySet().stream().sorted().toList();
            total = all.size();
            concepts = all.subList(0, Math.min(MAX_CONCEPTS, all.size()));
        }
        var sequences = new ArrayList<BktEvaluator.ConceptSequence>(concepts.size());
        for (String name : concepts) {
            sequences.add(new BktEvaluator.ConceptSequence(name,
                    outcomesByCanonical.getOrDefault(name, List.of())));
        }
        var evaluation = BktEvaluator.evaluate(Bkt.SYNTHETIC_V1, sequences);
        return new Report(MODE, false, Bkt.VERSION, Bkt.SYNTHETIC_V1, BktEvaluator.BASELINE,
                BktEvaluator.MIN_SUPPORT, UNCERTAINTY_NOTE, evaluation.concepts(),
                evaluation.globalMetrics(), evaluation.globalSupported(), evaluation.globalVerdict(),
                evaluation.calibrationBands(), evaluation.totalObservations(), total,
                total > concepts.size());
    }

    /**
     * Todas las filas en orden cronológico, con la elegibilidad de la sombra
     * evaluada en la proyección (misma regla que {@code BktShadow.ELIGIBLE}:
     * INCLUDED + REVIEWED + concepto no degenerado + categoría resuelta). La
     * deduplicación consume también las no elegibles, como en la sombra.
     */
    private List<ProjectionRow> allRows() {
        return db.sql.query("""
                SELECT problem_id,started_at,finished_at,concept,decision,category,classification_status,evidence
                FROM learning_observation
                ORDER BY finished_at ASC, session_id ASC
                """, (row, n) -> {
            String concept = row.getString("concept");
            String category = row.getString("category");
            boolean solved = "AUTONOMOUS_SOLVED".equals(category) || "ASSISTED_SOLVED".equals(category);
            boolean eligible = "INCLUDED".equals(row.getString("decision"))
                    && "REVIEWED".equals(row.getString("classification_status"))
                    && concept != null && concept.length() <= 150 && !concept.isBlank() && solved;
            return new ProjectionRow(row.getInt("problem_id"),
                    row.getObject("started_at", OffsetDateTime.class),
                    row.getObject("finished_at", OffsetDateTime.class),
                    concept, eligible, solved,
                    BktShadow.attemptIdOf(db.node(row, "evidence")));
        });
    }

    private static void checkedConcept(String concept) {
        if (concept == null || concept.isBlank() || concept.length() > Catalog.MAX_CONCEPT_LENGTH) {
            throw Api.invalid("El concepto no es válido.");
        }
    }
}
