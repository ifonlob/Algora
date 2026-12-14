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
 * <p>El snapshot {@code bkt_shadow_snapshot} es una proyección reconstruible
 * y mera caché: {@link #recompute} replaya desde las observaciones y hace
 * upsert solo si hay observaciones elegibles (con n=0 no persiste nada y
 * borra un snapshot previo). Nunca se lee como verdad: siempre se recalcula
 * antes de responder. No entra en la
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

    // classification_status='REVIEWED' y concept NOT NULL son defensa en profundidad:
    // hoy los garantiza la captura V8, pero una copia v3 artesanal podría colar
    // un INCLUDED provisional o sin concepto. Misma elegibilidad reutilizada por
    // la evaluación derivada (R-603) y como criterio de aplicación elegible de la
    // preparación del grafo (R-506, PrerequisiteGraph): un solo sitio para el SQL.

    static final String ELIGIBLE =
            " decision='INCLUDED' AND classification_status='REVIEWED' AND concept IS NOT NULL"
            + " AND category IN ('AUTONOMOUS_SOLVED','ASSISTED_SOLVED') ";

    record State(String concept, double mastery, double nextPrediction, int observations, int correct,
                 OffsetDateTime lastFinishedAt, UUID lastSessionId, OffsetDateTime computedAt) {}

    record ShadowReport(String mode, boolean calibrated, String policyVersion, Bkt.Params params,
                        List<State> states, int totalConcepts, boolean truncated) {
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
     * Replaya las observaciones elegibles del concepto y devuelve el estado.
     * Materialización derivada explícita (no se llama desde GET): si hay
     * observaciones elegibles persiste el upsert por (concepto, política); si
     * no hay ninguna (n=0) NO persiste nada —devuelve el estado inicial
     * calculado en memoria— y borra un snapshot previo de ese concepto en la
     * misma transacción, bajo el bloqueo de generación. Nunca es la fuente.
     */
    State recompute(String concept) {
        return db.write(null, () -> {
            State state = readState(concept);
            if (state.observations() == 0) {
                db.sql.update("DELETE FROM bkt_shadow_snapshot WHERE concept=? AND policy_version=?",
                        concept, Bkt.VERSION);
                return state;
            }
            return db.one("""
                    INSERT INTO bkt_shadow_snapshot(concept,policy_version,mastery,observations,correct,
                        last_finished_at,last_session_id,params)
                    VALUES (?,?,?,?,?,?,?,?::jsonb)
                    ON CONFLICT(concept,policy_version) DO UPDATE SET
                        mastery=excluded.mastery,observations=excluded.observations,correct=excluded.correct,
                        last_finished_at=excluded.last_finished_at,last_session_id=excluded.last_session_id,
                        params=excluded.params,computed_at=now()
                    RETURNING *
                    """, this::stateRow, concept, Bkt.VERSION, state.mastery(), state.observations(), state.correct(),
                    state.lastFinishedAt(), state.lastSessionId(), db.encode(Bkt.SYNTHETIC_V1));
        });
    }

    /** Replay sin persistencia para los consumidores que ya tienen una foto del espacio. */
    State readState(String concept) {
        checkedConcept(concept);
        var applied = db.sql.query("""
                SELECT session_id, finished_at FROM learning_observation
                WHERE concept=? AND """ + ELIGIBLE + """
                ORDER BY finished_at ASC, session_id ASC
                """, (row, n) -> new Applied(row.getObject("session_id", UUID.class),
                row.getObject("finished_at", OffsetDateTime.class),
                true), // elegible en ELIGIBLE ⇒ outcome correcto (resuelto)
                concept);
        var outcomes = applied.stream().map(Applied::correct).toList();
        int correct = (int) outcomes.stream().filter(Boolean::booleanValue).count();
        double mastery = applied.isEmpty() ? Bkt.SYNTHETIC_V1.initialMastery()
                : Bkt.replay(Bkt.SYNTHETIC_V1, outcomes).getLast();
        Applied last = applied.isEmpty() ? null : applied.getLast();
        return new State(concept, mastery, Bkt.predict(Bkt.SYNTHETIC_V1, mastery), applied.size(), correct,
                last == null ? null : last.finishedAt(), last == null ? null : last.sessionId(), null);
    }

    /**
     * Lectura en sombra: un concepto si se pide, o todos los conceptos con
     * observaciones elegibles (acotado a
     * {@link #MAX_CONCEPTS}, con {@code totalConcepts} y {@code truncated}
     * cuando el total supera lo devuelto). La foto es de solo lectura y
     * el snapshot no forma parte del universo. Los conceptos degenerados (&gt;150 caracteres o en
     * blanco, posibles en una copia v3 artesanal) se filtran al enumerar para
     * no abortar el listado; la petición explícita de un concepto sí se valida.
     */
    ShadowReport shadow(String concept) {
        return db.readSnapshot(() -> report(concept, db.snapshotTime()));
    }

    private ShadowReport report(String concept, OffsetDateTime computedAt) {
        List<String> concepts;
        int total;
        if (concept != null) {
            checkedConcept(concept);
            concepts = List.of(concept);
            total = 1;
        } else {
            String universe = """
                    SELECT DISTINCT concept FROM learning_observation
                    WHERE """ + ELIGIBLE;
            String valid = " WHERE length(concept)<=150 AND btrim(concept)<>''";
            total = db.sql.queryForObject("SELECT count(*) FROM (" + universe + ") concepts" + valid,
                    Integer.class);
            concepts = db.sql.query("SELECT concept FROM (" + universe + ") concepts" + valid
                    + " ORDER BY concept LIMIT ?",
                    (row, n) -> row.getString("concept"), MAX_CONCEPTS);
        }
        var states = new ArrayList<State>(concepts.size());
        for (String name : concepts) {
            var state = readState(name);
            states.add(state.observations() == 0 ? state : new State(state.concept(), state.mastery(),
                    state.nextPrediction(), state.observations(), state.correct(), state.lastFinishedAt(),
                    state.lastSessionId(), computedAt));
        }
        return new ShadowReport(MODE, false, Bkt.VERSION, Bkt.SYNTHETIC_V1, states, total, total > states.size());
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
