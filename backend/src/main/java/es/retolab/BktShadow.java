package es.retolab;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

    // Los tiempos congelados siguen siendo los de predicción y disponibilidad.
    // Solo la intersección usa los tramos activos: [inicio,cierre] menos pausas [p,r).
    static final String ACTIVE_WINDOWS = """
            , CASE WHEN paused_periods IS NOT NULL AND started_at <= finished_at THEN
                (SELECT coalesce(jsonb_agg(jsonb_build_array(lower(w), upper(w), upper_inc(w))), '[]'::jsonb)
                 FROM unnest(tstzmultirange(tstzrange(started_at, finished_at, '[]')) - paused_periods) w)
              END AS active_windows
            FROM learning_observation
            JOIN (SELECT id AS session_id, paused_periods FROM practice_session) s USING (session_id)
            """;

    private record Window(OffsetDateTime start, OffsetDateTime end, boolean inclusive) {}
    private record Segment(int index, Window window) {}

    record ProjectionRow(int problemId, List<Window> windows, String attemptId) {
        ProjectionRow(int problemId, OffsetDateTime start, OffsetDateTime finish, String attemptId) {
            this(problemId, start == null || finish == null ? List.of()
                    : List.of(new Window(start, finish, true)), attemptId);
        }
    }

    static ProjectionRow projection(Db db, ResultSet row) throws SQLException {
        int problem = row.getInt("problem_id");
        String attempt = attemptIdOf(db.node(row, "evidence"));
        var active = db.node(row, "active_windows");
        if (active == null) {
            return new ProjectionRow(problem, row.getObject("started_at", OffsetDateTime.class),
                    row.getObject("finished_at", OffsetDateTime.class), attempt);
        }
        var windows = new ArrayList<Window>();
        for (var w : active) {
            windows.add(new Window(OffsetDateTime.parse(w.get(0).asText()),
                    OffsetDateTime.parse(w.get(1).asText()), w.get(2).asBoolean()));
        }
        return new ProjectionRow(problem, windows, attempt);
    }

    private record FullRow(int problemId, UUID sessionId, OffsetDateTime finishedAt,
                           String concept, boolean eligible, ProjectionRow projection) {}

    /**
     * Deduplicación de evidencias en proyección (sin reescribir hechos):
     * (a) un mismo testigo ({@code attemptId} del JSON de evidencia) cuenta una
     * sola vez —la primera aparición en el orden de entrada
     * ({@code finished_at, session_id})—; (b) las sesiones del mismo reto con
     * tramos activos que comparten algún instante forman un
     * grupo (componente conexa) representado solo por su primera observación
     * en ese mismo orden: si el representante no es elegible, el grupo no
     * aporta (nunca se convierte un UNKNOWN en acierto). La entrada debe venir
     * ya ordenada por (finished_at, session_id) de la consulta. Devuelve, en
     * paralelo a la entrada, qué filas sobreviven como representantes únicos.
     */
    static boolean[] deduplicatedKeep(List<ProjectionRow> rowsInOrder) {
        boolean[] keep = new boolean[rowsInOrder.size()];
        int[] parent = new int[rowsInOrder.size()];
        Map<Integer, List<Segment>> byProblem = new HashMap<>();
        for (int i = 0; i < rowsInOrder.size(); i++) {
            parent[i] = i;
            var row = rowsInOrder.get(i);
            var segments = byProblem.computeIfAbsent(row.problemId(), ignored -> new ArrayList<>());
            for (var window : row.windows()) segments.add(new Segment(i, window));
        }
        // Los tramos separados de una sesión enlazan componentes sin rellenar la pausa.
        for (var segments : byProblem.values()) {
            segments.sort(java.util.Comparator.comparing(s -> s.window().start()));
            Segment furthest = null;
            for (var segment : segments) {
                var w = segment.window();
                if (furthest == null || w.start().isAfter(furthest.window().end())
                        || (w.start().isEqual(furthest.window().end()) && !furthest.window().inclusive())) {
                    furthest = segment;
                    continue;
                }
                int a = root(parent, furthest.index());
                int b = root(parent, segment.index());
                parent[Math.max(a, b)] = Math.min(a, b);
                if (w.end().isAfter(furthest.window().end())
                        || (w.end().isEqual(furthest.window().end()) && w.inclusive())) {
                    furthest = segment;
                }
            }
        }
        Set<String> seenAttempts = new HashSet<>();
        for (int i = 0; i < rowsInOrder.size(); i++) {
            String attemptId = rowsInOrder.get(i).attemptId();
            boolean firstWitness = attemptId == null || attemptId.isBlank() || seenAttempts.add(attemptId);
            keep[i] = parent[i] == i && firstWitness;
        }
        return keep;
    }

    private static int root(int[] parent, int i) {
        while (parent[i] != i) {
            parent[i] = parent[parent[i]];
            i = parent[i];
        }
        return i;
    }

    /** attemptId del primer elemento del JSON de evidencia, o null si no hay testigo. */
    static String attemptIdOf(com.fasterxml.jackson.databind.JsonNode evidence) {
        if (evidence == null || !evidence.isArray() || evidence.isEmpty()) {
            return null;
        }
        String attempt = evidence.get(0).path("attemptId").asText("");
        if (!attempt.isBlank()) return attempt;
        // Fase 6 (#60): testigo solo oficial (oportunidades-v2) sin attemptId
        // inventado: clave estable propia para la deduplicación de fase 4.
        String official = evidence.get(0).path("officialId").asText("");
        return official.isBlank() ? null : "official:" + official;
    }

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
                        state.concept(), Bkt.VERSION);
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
                    """, this::stateRow, state.concept(), Bkt.VERSION, state.mastery(), state.observations(), state.correct(),
                    state.lastFinishedAt(), state.lastSessionId(), db.encode(Bkt.SYNTHETIC_V1));
        });
    }

    /**
     * Replay sin persistencia para los consumidores que ya tienen una foto del espacio.
     * La proyección agrupa por el nombre CANÓNICO (Taxonomy.resolveReference:
     * «bucles» cuenta para «Bucles»; «Bucles simples» no mapea) y deduplica
     * testigos/sesiones solapadas vía {@link #deduplicatedKeep}; las filas
     * congeladas conservan su texto original. Lo no canónico conserva su
     * agrupación exacta.
     */
    State readState(String concept) {
        checkedConcept(concept);
        String canonical = Taxonomy.INSTANCE.canonicalName(concept);
        // Problemas con alguna elegible cuyo concepto proyecta a este canónico.
        var universe = db.sql.query("""
                SELECT problem_id, concept FROM learning_observation
                WHERE concept IS NOT NULL AND """ + ELIGIBLE,
                (row, n) -> new FullRow(row.getInt("problem_id"), null, null,
                        row.getString("concept"), true, null));
        Set<Integer> problemIds = new HashSet<>();
        for (var row : universe) {
            if (canonical.equals(Taxonomy.INSTANCE.canonicalName(row.concept()))) {
                problemIds.add(row.problemId());
            }
        }
        List<Applied> applied = new ArrayList<>();
        if (!problemIds.isEmpty()) {
            String placeholders = String.join(",", problemIds.stream().map(ignored -> "?").toList());
            var all = db.sql.query("""
                    SELECT problem_id,session_id,started_at,finished_at,concept,decision,category,
                        classification_status,evidence %s
                    WHERE problem_id IN (%s)
                    ORDER BY finished_at ASC, session_id ASC
                    """.formatted(ACTIVE_WINDOWS, placeholders), (row, n) -> new FullRow(row.getInt("problem_id"),
                    row.getObject("session_id", UUID.class),
                    row.getObject("finished_at", OffsetDateTime.class),
                    row.getString("concept"),
                    eligible(row.getString("decision"), row.getString("category"),
                            row.getString("classification_status"), row.getString("concept")),
                    projection(db, row)),
                    problemIds.toArray());
            boolean[] keep = deduplicatedKeep(all.stream().map(FullRow::projection).toList());
            for (int i = 0; i < all.size(); i++) {
                var row = all.get(i);
                if (keep[i] && row.eligible() && canonical.equals(Taxonomy.INSTANCE.canonicalName(row.concept()))) {
                    applied.add(new Applied(row.sessionId(), row.finishedAt(), true));
                }
            }
        }
        var outcomes = applied.stream().map(Applied::correct).toList();
        int correct = (int) outcomes.stream().filter(Boolean::booleanValue).count();
        double mastery = applied.isEmpty() ? Bkt.SYNTHETIC_V1.initialMastery()
                : Bkt.replay(Bkt.SYNTHETIC_V1, outcomes).getLast();
        Applied last = applied.isEmpty() ? null : applied.getLast();
        return new State(canonical, mastery, Bkt.predict(Bkt.SYNTHETIC_V1, mastery), applied.size(), correct,
                last == null ? null : last.finishedAt(), last == null ? null : last.sessionId(), null);
    }

    /** Misma elegibilidad que la constante SQL {@link #ELIGIBLE}, evaluada en la proyección. */
    private static boolean eligible(String decision, String category, String classificationStatus, String concept) {
        return "INCLUDED".equals(decision) && "REVIEWED".equals(classificationStatus) && concept != null
                && ("AUTONOMOUS_SOLVED".equals(category) || "ASSISTED_SOLVED".equals(category));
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
            // El universo se enumera por nombre canónico: las variantes congeladas
            // («bucles») suman un único concepto proyectado («Bucles»).
            var raw = db.sql.query("""
                    SELECT DISTINCT concept FROM learning_observation
                    WHERE """ + ELIGIBLE,
                    (row, n) -> row.getString("concept"));
            var canonicalAll = raw.stream()
                    .filter(name -> name != null && name.length() <= 150 && !name.isBlank())
                    .map(Taxonomy.INSTANCE::canonicalName)
                    .distinct().sorted().toList();
            total = canonicalAll.size();
            concepts = canonicalAll.subList(0, Math.min(MAX_CONCEPTS, canonicalAll.size()));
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
