package es.retolab;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Prototipo BKT en modo sombra (R-602, política {@code bkt-v1}).
 *
 * <p>La serie por concepto se construye SOLO desde {@code learning_observation}
 * con {@code decision='INCLUDED'} y categoría {@code AUTONOMOUS_SOLVED} o
 * {@code ASSISTED_SOLVED} (outcome correcto), en orden
 * {@code finished_at ASC, session_id ASC}, agrupadas por el concepto congelado
 * de la observación. {@code REVIEW} se excluye (mide retención, dominio de
 * R-604/FSRS, no aplicación nueva) y todo {@code EXCLUDED} se excluye (en la
 * política v1 no existen negativos fiables: un fallo de compilación o sin
 * testigo nunca es un «fallo» BKT). Consecuencia: con los datos actuales solo
 * habrá actualizaciones por acierto; el núcleo {@link Bkt} sí acepta acierto/
 * fallo explícitos para futuros negativos evaluables.
 *
 * <p>El snapshot {@code bkt_shadow_snapshot} es una proyección reconstruible:
 * {@link #recompute} replaya desde las observaciones y hace upsert; nunca se
 * lee como verdad si no hay snapshot (se puede recalcular). No entra en la
 * copia v3: tras restaurar una copia v3 el estado se reconstruye idéntico
 * replayando las observaciones restauradas. Este servicio no modifica
 * dashboard, {@code pedagogia-v1}, progreso ni fechas de repaso. Un conteo
 * pequeño de observaciones es evidencia insuficiente para interpretar el
 * número: el estado devuelve predicción y conteos, sin intervalos inventados.
 */
@Service
class BktShadow {
    static final String MODE = "shadow";
    static final int MAX_CONCEPTS = 200;

    private static final String ELIGIBLE =
            " decision='INCLUDED' AND category IN ('AUTONOMOUS_SOLVED','ASSISTED_SOLVED') ";

    record State(String concept, double mastery, double nextPrediction, int observations, int correct,
                 OffsetDateTime lastFinishedAt, UUID lastSessionId, OffsetDateTime computedAt) {}

    record ShadowReport(String mode, boolean calibrated, String policyVersion, Bkt.Params params,
                        List<State> states) {
        ShadowReport {
            states = List.copyOf(states);
        }
    }

    private record Applied(UUID sessionId, OffsetDateTime finishedAt, boolean correct) {}

    private final Db db;

    BktShadow(Db db) {
        this.db = db;
    }

    /**
     * Replaya las observaciones elegibles del concepto, persiste el snapshot
     * por (concepto, política) y devuelve el estado resultante. Sin
     * observaciones elegibles el estado es el inicial (n=0).
     */
    State recompute(String concept) {
        checkedConcept(concept);
        return db.transaction(() -> {
            var applied = db.sql.query("""
                    SELECT session_id, finished_at, category FROM learning_observation
                    WHERE concept=? AND """ + ELIGIBLE + """
                    ORDER BY finished_at ASC, session_id ASC
                    """, (row, n) -> new Applied(row.getObject("session_id", UUID.class),
                    row.getObject("finished_at", OffsetDateTime.class),
                    true), // elegible en ELIGIBLE ⇒ outcome correcto (resuelto)
                    concept);
            var outcomes = applied.stream().map(Applied::correct).toList();
            int correct = (int) outcomes.stream().filter(Boolean::booleanValue).count();
            var states = Bkt.replay(Bkt.SYNTHETIC_V1, outcomes);
            double mastery = states.isEmpty() ? Bkt.SYNTHETIC_V1.initialMastery() : states.getLast();
            Applied last = applied.isEmpty() ? null : applied.getLast();
            return db.one("""
                    INSERT INTO bkt_shadow_snapshot(concept,policy_version,mastery,observations,correct,
                        last_finished_at,last_session_id,params)
                    VALUES (?,?,?,?,?,?,?,?::jsonb)
                    ON CONFLICT(concept,policy_version) DO UPDATE SET
                        mastery=excluded.mastery,observations=excluded.observations,correct=excluded.correct,
                        last_finished_at=excluded.last_finished_at,last_session_id=excluded.last_session_id,
                        params=excluded.params,computed_at=now()
                    RETURNING *
                    """, this::stateRow, concept, Bkt.VERSION, mastery, applied.size(), correct,
                    last == null ? null : last.finishedAt(), last == null ? null : last.sessionId(),
                    db.encode(Bkt.SYNTHETIC_V1));
        });
    }

    /**
     * Lectura en sombra: un concepto si se pide, o todos los conceptos con
     * observaciones elegibles o snapshot (acotado a {@link #MAX_CONCEPTS}).
     * Cada estado se recalcula replayando: el snapshot nunca es la verdad
     * si no existe todavía.
     */
    ShadowReport shadow(String concept) {
        List<String> concepts;
        if (concept != null) {
            checkedConcept(concept);
            concepts = List.of(concept);
        } else {
            concepts = db.sql.query("""
                    SELECT concept FROM (
                        SELECT DISTINCT concept FROM learning_observation
                        WHERE """ + ELIGIBLE + """
                        UNION
                        SELECT concept FROM bkt_shadow_snapshot WHERE policy_version=?
                    ) concepts ORDER BY concept LIMIT ?
                    """, (row, n) -> row.getString("concept"), Bkt.VERSION, MAX_CONCEPTS);
        }
        var states = new ArrayList<State>(concepts.size());
        for (String name : concepts) {
            states.add(recompute(name));
        }
        return new ShadowReport(MODE, false, Bkt.VERSION, Bkt.SYNTHETIC_V1, states);
    }

    private State stateRow(ResultSet row, int ignored) throws SQLException {
        double mastery = row.getDouble("mastery");
        return new State(row.getString("concept"), mastery,
                Bkt.predict(Bkt.SYNTHETIC_V1, mastery), row.getInt("observations"), row.getInt("correct"),
                row.getObject("last_finished_at", OffsetDateTime.class),
                row.getObject("last_session_id", UUID.class),
                row.getObject("computed_at", OffsetDateTime.class));
    }

    private static void checkedConcept(String concept) {
        if (concept == null || concept.isBlank() || concept.length() > Catalog.MAX_CONCEPT_LENGTH) {
            throw Api.invalid("El concepto no es válido.");
        }
    }
}
