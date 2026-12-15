package es.retolab;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Extracción real sin fuga hacia {@link TemporalEvaluation} (fase 4, #58).
 *
 * <p>Reglas de cronología, sin excepciones: {@code predictAt = started_at} de la
 * sesión y {@code availableAt = finished_at}; solo entran hechos con
 * {@code availableAt < predictAt} de otro hecho (lo garantiza
 * {@code TemporalEvaluation.evaluate}, que revela por disponibilidad). Las
 * observaciones pasan antes por la proyección canónica de Taxonomy y por la
 * deduplicación de BktShadow (mismo testigo o sesiones solapadas/tocándose del
 * mismo reto cuentan una sola vez; un representante no elegible no aporta).
 * Solo hay positivos elegibles en v1 —un UNKNOWN nunca se convierte en fallo—
 * así que con datos reales monoclasse el soporte es INSUFFICIENT con métricas
 * nulas. No recalibra nada ni escribe snapshots; solo lee. Cada extracción
 * BKT/Elo se hace dentro de una única foto repetible de solo lectura
 * ({@link Db#readSnapshot}): observaciones y anclas del mismo corte.
 *
 * <p><b>Foto inicial (corrección G).</b> El concepto del ensayo BKT es
 * {@code start_concept} y la dificultad Elo se busca por
 * {@code start_classification_version}: lo conocido al ABRIR la sesión, no lo
 * congelado al cierre (una reclasificación durante la sesión no reescribe la
 * predicción histórica). Una fila legada sin foto inicial ({@code start_*}
 * NULL) se abstiene: en BKT se excluye del ensayo y en Elo entra con
 * {@code difficulty=null}, aunque exista ancla por la versión del cierre.
 * Las sombras en vivo ({@code BktShadow}/{@code EloShadow} a «ahora») no
 * cambian: a ahora el cierre ya se conoce.
 *
 * <p><b>Elo.</b> La dificultad sale únicamente de una fila de {@code elo_anchor}
 * por (problema, {@code start_classification_version}): si no existe,
 * {@code difficulty=null} (abstención de TemporalEvaluation, que además consume
 * la primera oportunidad por problema). Nunca se inventa el nivel vigente.
 *
 * <p><b>FSRS.</b> Solo sesiones de repaso con valoración explícita; la etiqueta
 * es recuerdo declarado ({@code correct = rating != AGAIN}), nunca un resultado
 * de ejecución.
 */
@Service
class TemporalTrials {

    private record ObsRow(int problemId, UUID sessionId, OffsetDateTime startedAt, OffsetDateTime finishedAt,
                          String concept, String decision, String category, String classificationStatus,
                          String classificationVersion, String attemptId,
                          String startConcept, String startClassificationVersion) {}

    private final Db db;

    TemporalTrials(Db db) {
        this.db = db;
    }

    TemporalEvaluation.Report bkt(OffsetDateTime from, OffsetDateTime until) {
        var window = window(from, until);
        return db.readSnapshot(() -> {
            var trials = new ArrayList<TemporalEvaluation.ConceptTrial>();
            for (ObsRow row : deduplicatedObservations()) {
                if (!eligible(row) || row.startConcept() == null || !chronological(row)) continue;
                trials.add(new TemporalEvaluation.ConceptTrial(
                        attempt(row), Taxonomy.INSTANCE.canonicalName(row.startConcept())));
            }
            return TemporalEvaluation.bkt(window, trials);
        });
    }

    TemporalEvaluation.Report elo(OffsetDateTime from, OffsetDateTime until) {
        var window = window(from, until);
        return db.readSnapshot(() -> {
            Map<String, Double> anchors = frozenAnchors();
            var trials = new ArrayList<TemporalEvaluation.EloTrial>();
            for (ObsRow row : deduplicatedObservations()) {
                if (!eligible(row) || !chronological(row)) continue;
                Double difficulty = row.startClassificationVersion() == null ? null
                        : anchors.get(row.problemId() + "|" + row.startClassificationVersion());
                trials.add(new TemporalEvaluation.EloTrial(attempt(row), row.problemId(), difficulty));
            }
            return TemporalEvaluation.elo(window, trials);
        });
    }

    TemporalEvaluation.Report fsrs(OffsetDateTime from, OffsetDateTime until) {
        var window = window(from, until);
        var trials = new ArrayList<TemporalEvaluation.ReviewTrial>();
        db.sql.query("""
                SELECT id,problem_id,started_at,finished_at,review_rating FROM practice_session
                WHERE review AND finished_at IS NOT NULL AND review_rating IS NOT NULL
                  AND started_at IS NOT NULL
                ORDER BY finished_at ASC, id ASC
                """, (row, n) -> {
            var started = row.getObject("started_at", OffsetDateTime.class);
            var finished = row.getObject("finished_at", OffsetDateTime.class);
            if (finished.isBefore(started)) return null;
            trials.add(new TemporalEvaluation.ReviewTrial(
                    row.getObject("id", UUID.class).toString(), started.toInstant(), finished.toInstant(),
                    row.getInt("problem_id"), Learning.ReviewRating.valueOf(row.getString("review_rating"))));
            return null;
        });
        return TemporalEvaluation.fsrs(window, trials);
    }

    /** Ventana REAL [from, until), validada como GET /evaluation (AdaptiveDecisionApi). */
    private static TemporalEvaluation.Window window(OffsetDateTime from, OffsetDateTime until) {
        if (from == null || until == null || !from.isBefore(until) || until.isAfter(OffsetDateTime.now())) {
            throw Api.invalid("El corte debe ser posterior al inicio y no estar en el futuro.");
        }
        return new TemporalEvaluation.Window(TemporalEvaluation.Origin.REAL, from.toInstant(), until.toInstant());
    }

    private List<ObsRow> deduplicatedObservations() {
        var rows = db.sql.query("""
                SELECT problem_id,session_id,started_at,finished_at,concept,decision,category,
                    classification_status,classification_version,evidence,
                    start_concept,start_classification_version
                FROM learning_observation
                ORDER BY finished_at ASC, session_id ASC
                """, (row, n) -> new ObsRow(row.getInt("problem_id"),
                row.getObject("session_id", UUID.class),
                row.getObject("started_at", OffsetDateTime.class),
                row.getObject("finished_at", OffsetDateTime.class),
                row.getString("concept"), row.getString("decision"), row.getString("category"),
                row.getString("classification_status"), row.getString("classification_version"),
                BktShadow.attemptIdOf(db.node(row, "evidence")),
                row.getString("start_concept"), row.getString("start_classification_version")));
        boolean[] keep = BktShadow.deduplicatedKeep(rows.stream()
                .map(r -> new BktShadow.ProjectionRow(r.problemId(), r.startedAt(), r.finishedAt(), r.attemptId()))
                .toList());
        var kept = new ArrayList<ObsRow>();
        for (int i = 0; i < rows.size(); i++) {
            if (keep[i]) kept.add(rows.get(i));
        }
        return kept;
    }

    private Map<String, Double> frozenAnchors() {
        Map<String, Double> anchors = new HashMap<>();
        db.sql.query("""
                SELECT problem_id,anchor_key,difficulty FROM elo_anchor WHERE policy_version=?
                """, (row, n) -> {
            anchors.put(row.getInt("problem_id") + "|" + row.getString("anchor_key"), row.getDouble("difficulty"));
            return null;
        }, Elo.VERSION);
        return anchors;
    }

    /** Elegible de aplicación (misma regla BKT/Elo v1): solo resueltos revisados; nunca negativos. */
    private static boolean eligible(ObsRow row) {
        return "INCLUDED".equals(row.decision()) && "REVIEWED".equals(row.classificationStatus())
                && ("AUTONOMOUS_SOLVED".equals(row.category()) || "ASSISTED_SOLVED".equals(row.category()));
    }

    private static boolean chronological(ObsRow row) {
        return row.startedAt() != null && row.finishedAt() != null && !row.finishedAt().isBefore(row.startedAt());
    }

    private static TemporalEvaluation.Attempt attempt(ObsRow row) {
        return new TemporalEvaluation.Attempt(row.sessionId().toString(),
                row.startedAt().toInstant(), row.finishedAt().toInstant(), true);
    }
}
