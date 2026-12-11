package es.retolab;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Evaluación comparada derivada del prototipo BKT (R-603), en modo sombra.
 *
 * <p>Lee las mismas observaciones elegibles que {@link BktShadow} —solo
 * {@code INCLUDED} resueltas con clasificación revisada y concepto
 * congelado, en orden {@code finished_at ASC, session_id ASC}— y las pasa
 * por {@link BktEvaluator}: predicción previa al intento, línea base de
 * tasa histórica previa suavizada, Brier/log loss y bandas con recuentos.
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

    private record Applied(UUID sessionId, OffsetDateTime finishedAt, boolean correct) {}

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
        List<String> concepts;
        int total;
        if (concept != null) {
            checkedConcept(concept);
            concepts = List.of(concept);
            total = 1;
        } else {
            String valid = " WHERE length(concept)<=150 AND btrim(concept)<>''";
            total = db.sql.queryForObject("""
                    SELECT count(*) FROM (SELECT DISTINCT concept FROM learning_observation WHERE """
                    + BktShadow.ELIGIBLE + ") concepts" + valid, Integer.class);
            concepts = db.sql.query("""
                    SELECT DISTINCT concept FROM learning_observation WHERE """
                    + BktShadow.ELIGIBLE + " AND length(concept)<=150 AND btrim(concept)<>''"
                    + " ORDER BY concept LIMIT ?",
                    (row, n) -> row.getString("concept"), MAX_CONCEPTS);
        }
        var sequences = new ArrayList<BktEvaluator.ConceptSequence>(concepts.size());
        for (String name : concepts) {
            sequences.add(new BktEvaluator.ConceptSequence(name, outcomesOf(name)));
        }
        var evaluation = BktEvaluator.evaluate(Bkt.SYNTHETIC_V1, sequences);
        return new Report(MODE, false, Bkt.VERSION, Bkt.SYNTHETIC_V1, BktEvaluator.BASELINE,
                BktEvaluator.MIN_SUPPORT, UNCERTAINTY_NOTE, evaluation.concepts(),
                evaluation.globalMetrics(), evaluation.globalSupported(), evaluation.globalVerdict(),
                evaluation.calibrationBands(), evaluation.totalObservations(), total,
                total > concepts.size());
    }

    /** Resultados elegibles del concepto en orden cronológico (misma semántica que en sombra). */
    private List<Boolean> outcomesOf(String concept) {
        var applied = db.sql.query("""
                SELECT session_id, finished_at, category FROM learning_observation
                WHERE concept=? AND """ + BktShadow.ELIGIBLE + """
                ORDER BY finished_at ASC, session_id ASC
                """, (row, n) -> new Applied(row.getObject("session_id", UUID.class),
                row.getObject("finished_at", OffsetDateTime.class),
                "AUTONOMOUS_SOLVED".equals(row.getString("category"))
                        || "ASSISTED_SOLVED".equals(row.getString("category"))),
                concept);
        return applied.stream().map(Applied::correct).toList();
    }

    private static void checkedConcept(String concept) {
        if (concept == null || concept.isBlank() || concept.length() > Catalog.MAX_CONCEPT_LENGTH) {
            throw Api.invalid("El concepto no es válido.");
        }
    }
}
