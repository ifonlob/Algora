package es.retolab;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Grafo de prerrequisitos consultable en modo informativo (R-506).
 *
 * <p>La RELACIÓN es la del grafo canónico de la taxonomía inyectada: sus
 * {@code prerequisites} son las únicas aristas, con tipo
 * {@link EdgeType#SUGERENCIA_PEDAGOGICA} («A prepara para B»). Las
 * clasificaciones persistidas —revisadas o provisionales— no se convierten
 * aquí en aristas: en este incremento no hay tipo {@code REQUISITO_DECLARADO}
 * y ningún conteo mezcla ambos orígenes. El payload lo declara explícitamente
 * ({@code source="taxonomia"}, {@code includesReviewedClassifications=false})
 * para que frente a R-502 nadie lea este grafo como si ya incluyera aristas
 * revisadas. La versión del grafo es la de la taxonomía ({@code taxonomia-v1}).
 *
 * <p>Los recorridos son deterministas: ordenación topológica de Kahn con
 * desempate FIFO por orden de declaración en la taxonomía (la cola inicial de
 * grado cero va en ese orden y quien se libera entra al final, recorriendo
 * los dependientes también en orden de declaración). Kahn solo fija un orden
 * válido en O(V+E) sin contar el desempate; el desempate anterior es la
 * elección documentada que lo hace reproducible.
 *
 * <p>La PREPARACIÓN es otra cosa (marco de Doignon-Falmagne): una estimación
 * derivada de la evidencia del estudiante, nunca una relación del grafo ni
 * una orden. {@link #readiness} clasifica cada prerrequisito como
 * {@code CON_EVIDENCIA} si existe al menos una observación elegible de
 * aplicación (misma constante SQL de elegibilidad que BKT en
 * {@link BktShadow#ELIGIBLE}: INCLUDED revisada, concepto congelado y
 * categoría AUTONOMOUS/ASSISTED; REVIEW no cuenta), con los conteos
 * deduplicados como la proyección BKT (corrección H: el testigo repetido o
 * las sesiones solapadas del mismo reto cuentan una sola vez). Coma explícita
 * (P3b, semántica fijada por test): la deduplicación es la misma proyección
 * ciega al concepto que la sombra —por reto, no por (reto, testigo,
 * concepto)—, así que un testigo o una sesión solapada compartidos entre
 * DOS conceptos del mismo reto los consume la primera fila y el segundo
 * concepto puede perder su único elegible/atribuible y bajar de estado
 * (CON_EVIDENCIA → SIN_DATOS en el caso límite); fuera de ese caso, la
 * deduplicación solo corrige duplicados del mismo concepto y el estado no
 * cambia. Ambas proyecciones acuerdan por construcción: el mismo testigo
 * nunca es evidencia de dos conceptos a la vez. {@code SIN_EVIDENCIA} si
 * hay observaciones atribuibles por ese concepto congelado pero ninguna
 * elegible, y {@code SIN_DATOS} si no hay ninguna observación atribuible.
 * Lo desconocido es {@code SIN_DATOS}, nunca un falso ni un bloqueo: ningún
 * flujo consulta este servicio para denegar retos ({@code blocksFreeChoice}
 * es siempre {@code false} y no hay frontend en este incremento).
 *
 * <p>Sin persistencia ni migración: todo se deriva de la taxonomía y de
 * {@code learning_observation}. {@link #validateProposedEdges} es puro (no
 * persiste ni muta el grafo) y sirve para validar futuras ediciones del
 * artefacto taxonómico.
 */
@Service
class PrerequisiteGraph {
    /** Origen único de nodos y aristas en este incremento (véase la clase). */
    static final String SOURCE = "taxonomia";
    static final boolean INCLUDES_REVIEWED_CLASSIFICATIONS = false;

    static final String TIE_BREAK =
            "Kahn FIFO con desempate por orden de declaración en la taxonomía";

    enum EdgeType {
        /** A está en los prerequisites de B en la taxonomía: «A prepara para B». */
        SUGERENCIA_PEDAGOGICA
    }

    enum EvidenceState {
        CON_EVIDENCIA, SIN_EVIDENCIA, SIN_DATOS
    }

    record Node(String id, String name, String tramo, int level,
                List<String> prerequisites, List<String> dependents, boolean isolated) {
        Node {
            prerequisites = List.copyOf(prerequisites);
            dependents = List.copyOf(dependents);
        }
    }

    record Edge(String fromId, String toId, EdgeType type) {}

    record GraphReport(String version, String source, boolean includesReviewedClassifications,
                       boolean blocksFreeChoice, String tieBreak,
                       List<Node> nodes, List<Edge> edges, List<String> topologicalOrder) {
        GraphReport {
            nodes = List.copyOf(nodes);
            edges = List.copyOf(edges);
            topologicalOrder = List.copyOf(topologicalOrder);
        }
    }

    /** Arista candidata A→B: A (prerrequisito) prepara para B (dependiente), por ids. */
    record ProposedEdge(String fromId, String toId) {}

    record PrerequisiteReadiness(String conceptId, String conceptName, boolean direct, int distance,
                                 EvidenceState evidenceState, long eligibleObservations,
                                 long attributableObservations) {}

    record ReadinessReport(String conceptId, String conceptName, String tramo, int level,
                           boolean blocksFreeChoice, List<PrerequisiteReadiness> prerequisites) {
        ReadinessReport {
            prerequisites = List.copyOf(prerequisites);
        }
    }

    private record Counts(long eligible, long attributable) {}

    private final Db db;
    private final Taxonomy taxonomy;
    private final List<Node> nodes;
    private final List<Edge> edges;
    private final List<String> topologicalOrder;
    private final Map<String, Node> byId;

    @Autowired
    PrerequisiteGraph(Db db) {
        this(db, Taxonomy.INSTANCE);
    }

    /** Sin BD: grafos puros de prueba construidos desde una taxonomía arbitraria. */
    PrerequisiteGraph(Taxonomy taxonomy) {
        this(null, taxonomy);
    }

    PrerequisiteGraph(Db db, Taxonomy taxonomy) {
        if (taxonomy == null) {
            throw new IllegalStateException("El grafo de prerrequisitos necesita una taxonomía");
        }
        this.db = db;
        this.taxonomy = taxonomy;
        // Dependientes en orden de declaración del concepto dependiente.
        Map<String, List<String>> dependents = new LinkedHashMap<>();
        for (var concept : taxonomy.concepts()) {
            dependents.put(concept.id(), new ArrayList<>());
        }
        for (var concept : taxonomy.concepts()) {
            for (String prerequisite : concept.prerequisites()) {
                dependents.get(prerequisite).add(concept.id());
            }
        }
        this.topologicalOrder = List.copyOf(taxonomy.topologicalOrder());
        // Nivel = camino más largo desde una fuente, en el orden topológico.
        Map<String, Integer> levels = new HashMap<>();
        Map<String, Node> built = new LinkedHashMap<>();
        for (String id : topologicalOrder) {
            var concept = taxonomy.conceptById(id).orElseThrow();
            int level = 0;
            for (String prerequisite : concept.prerequisites()) {
                level = Math.max(level, levels.get(prerequisite) + 1);
            }
            levels.put(id, level);
        }
        // Las aristas se exponen en orden de declaración del dependiente (y, dentro
        // de él, en el orden de sus prerequisites declarados), no en orden
        // topológico: es el orden del artefacto, estable entre llamadas.
        List<Edge> builtEdges = new ArrayList<>();
        for (var concept : taxonomy.concepts()) {
            for (String prerequisite : concept.prerequisites()) {
                builtEdges.add(new Edge(prerequisite, concept.id(), EdgeType.SUGERENCIA_PEDAGOGICA));
            }
        }
        for (var concept : taxonomy.concepts()) {
            boolean isolated = concept.prerequisites().isEmpty()
                    && dependents.get(concept.id()).isEmpty();
            built.put(concept.id(), new Node(concept.id(), concept.name(), concept.tramo(),
                    levels.get(concept.id()), concept.prerequisites(),
                    dependents.get(concept.id()), isolated));
        }
        this.nodes = List.copyOf(built.values());
        this.byId = Map.copyOf(built);
        this.edges = List.copyOf(builtEdges);
    }

    GraphReport graph() {
        return new GraphReport(taxonomyVersion(), SOURCE, INCLUDES_REVIEWED_CLASSIFICATIONS,
                false, TIE_BREAK, nodes, edges, topologicalOrder);
    }

    String taxonomyVersion() {
        return Taxonomy.VERSION;
    }

    /**
     * Cierre transitivo de prerrequisitos (solo ids canónicos), en orden
     * topológico. Un concepto sin prerrequisitos —incluido uno aislado—
     * devuelve la lista vacía.
     */
    List<String> transitivePrerequisites(String conceptIdOrName) {
        var concept = resolveOrThrow(conceptIdOrName);
        Set<String> closure = new LinkedHashSet<>();
        ArrayDeque<String> pending = new ArrayDeque<>(concept.prerequisites());
        while (!pending.isEmpty()) {
            String id = pending.removeFirst();
            if (closure.add(id)) {
                pending.addAll(taxonomy.conceptById(id).orElseThrow().prerequisites());
            }
        }
        return topologicalOrder.stream().filter(closure::contains).toList();
    }

    /** Quiénes declaran a este concepto como prerrequisito directo, en orden de declaración. */
    List<String> dependentsOf(String conceptIdOrName) {
        return byId.get(resolveOrThrow(conceptIdOrName).id()).dependents();
    }

    /**
     * Valida aristas candidatas (id→id) contra el vocabulario canónico y contra
     * ciclos del grafo resultante de unirlas a las aristas vigentes. Devuelve
     * códigos estables y nunca construye ni persiste un grafo inválido:
     * {@code concepto_desconocido:<texto>} (incluye el anexo provisional, que no
     * es canónico), {@code auto_arista:<id>},
     * {@code arista_duplicada:<desde>-><hacia>} y {@code ciclo:<ids en orden de
     * declaración>} (nodos que Kahn no pudo emitir). Lista vacía = propuesta válida.
     *
     * <p>Semántica de «adiciones»: las candidatas se validan como una unión con
     * las aristas vigentes, así que proponer una arista que ya existe es
     * idempotente (unión de conjuntos: no aporta nada y no es un código de
     * error); {@code arista_duplicada} solo marca repeticiones dentro de la
     * propia colección candidata. Sin códigos nuevos: los estables existentes
     * conservan su significado.
     */
    List<String> validateProposedEdges(Collection<ProposedEdge> candidates) {
        if (candidates == null) {
            return List.of("aristas_ausentes");
        }
        List<String> errors = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        List<ProposedEdge> accepted = new ArrayList<>();
        for (ProposedEdge candidate : candidates) {
            String from = candidate == null ? null : candidate.fromId();
            String to = candidate == null ? null : candidate.toId();
            boolean valid = true;
            if (from == null || taxonomy.conceptById(from).isEmpty()) {
                errors.add("concepto_desconocido:" + (from == null ? "" : from));
                valid = false;
            }
            if (to == null || taxonomy.conceptById(to).isEmpty()) {
                errors.add("concepto_desconocido:" + (to == null ? "" : to));
                valid = false;
            }
            if (!valid) {
                continue;
            }
            if (from.equals(to)) {
                errors.add("auto_arista:" + from);
                continue;
            }
            if (!seen.add(from + "->" + to)) {
                errors.add("arista_duplicada:" + from + "->" + to);
                continue;
            }
            accepted.add(candidate);
        }
        // Ciclo sobre la unión de las vigentes y las candidatas aceptadas
        // (una candidata ya vigente se funde en la unión: adición idempotente),
        // con el mismo Kahn FIFO por declaración que la carga de la taxonomía.
        Map<String, Integer> indegree = new LinkedHashMap<>();
        Map<String, List<String>> dependents = new HashMap<>();
        for (var concept : taxonomy.concepts()) {
            indegree.put(concept.id(), 0);
        }
        Set<String> union = new LinkedHashSet<>();
        for (Edge edge : edges) {
            union.add(edge.fromId() + "->" + edge.toId());
        }
        for (ProposedEdge candidate : accepted) {
            union.add(candidate.fromId() + "->" + candidate.toId());
        }
        for (String edge : union) {
            int arrow = edge.indexOf("->");
            String from = edge.substring(0, arrow);
            String to = edge.substring(arrow + 2);
            indegree.merge(to, 1, Integer::sum);
            dependents.computeIfAbsent(from, ignored -> new ArrayList<>()).add(to);
        }
        // Dependientes en orden de declaración: se recorren así al liberar nodos
        // para que el resto sin emitir (si hay ciclo) sea estable.
        ArrayDeque<String> ready = new ArrayDeque<>();
        for (var concept : taxonomy.concepts()) {
            if (indegree.get(concept.id()) == 0) {
                ready.add(concept.id());
            }
        }
        // Los dependientes de cada nodo se visitan en el orden en que aparecen
        // como conceptos en la taxonomía (se reordenan por esa clave al liberar).
        Map<String, Integer> declaration = new HashMap<>();
        for (int i = 0; i < taxonomy.concepts().size(); i++) {
            declaration.put(taxonomy.concepts().get(i).id(), i);
        }
        dependents.values().forEach(list -> list.sort(java.util.Comparator.comparingInt(declaration::get)));
        Set<String> emitted = new HashSet<>();
        while (!ready.isEmpty()) {
            String id = ready.removeFirst();
            emitted.add(id);
            for (String dependent : dependents.getOrDefault(id, List.of())) {
                if (indegree.merge(dependent, -1, Integer::sum) == 0) {
                    ready.add(dependent);
                }
            }
        }
        if (emitted.size() != taxonomy.concepts().size()) {
            List<String> cyclic = taxonomy.concepts().stream().map(Taxonomy.Concept::id)
                    .filter(id -> !emitted.contains(id)).toList();
            errors.add("ciclo:" + String.join(",", cyclic));
        }
        return List.copyOf(errors);
    }

    /**
     * Estado de evidencia por prerrequisito directo e indirecto del concepto
     * pedido (por id o por nombre exacto). Es información, no una puerta: el
     * resultado nunca bloquea la libre elección de retos. Un concepto
     * desconocido o del anexo provisional es vocabulario inválido (400
     * {@code concepto_no_canonico}), no «sin datos».
     */
    ReadinessReport readiness(String conceptIdOrName) {
        var concept = resolveOrThrow(conceptIdOrName);
        if (db == null) {
            throw new IllegalStateException("La preparación necesita la base de observaciones");
        }
        Map<String, Integer> distance = new HashMap<>();
        ArrayDeque<String> queue = new ArrayDeque<>();
        for (String prerequisite : concept.prerequisites()) {
            if (distance.putIfAbsent(prerequisite, 1) == null) {
                queue.add(prerequisite);
            }
        }
        while (!queue.isEmpty()) {
            String id = queue.removeFirst();
            int next = distance.get(id) + 1;
            for (String prerequisite : taxonomy.conceptById(id).orElseThrow().prerequisites()) {
                if (distance.putIfAbsent(prerequisite, next) == null) {
                    queue.add(prerequisite);
                }
            }
        }
        Map<String, Long> eligibleCounts = deduplicatedCounts(true);
        Map<String, Long> attributableCounts = deduplicatedCounts(false);
        List<PrerequisiteReadiness> prerequisites = new ArrayList<>();
        for (String id : topologicalOrder) {
            Integer dist = distance.get(id);
            if (dist == null) {
                continue;
            }
            var node = byId.get(id);
            Counts counts = new Counts(eligibleCounts.getOrDefault(node.name(), 0L),
                    attributableCounts.getOrDefault(node.name(), 0L));
            EvidenceState state = counts.eligible() > 0 ? EvidenceState.CON_EVIDENCIA
                    : counts.attributable() > 0 ? EvidenceState.SIN_EVIDENCIA
                    : EvidenceState.SIN_DATOS;
            prerequisites.add(new PrerequisiteReadiness(id, node.name(), dist == 1, dist,
                    state, counts.eligible(), counts.attributable()));
        }
        var requested = byId.get(concept.id());
        return new ReadinessReport(concept.id(), concept.name(), concept.tramo(),
                requested.level(), false, prerequisites);
    }

    private record CountRow(int problemId, java.time.OffsetDateTime startedAt,
                            java.time.OffsetDateTime finishedAt, String concept, String attemptId) {}

    /**
     * Conteos deduplicados por nombre CANÓNICO (corrección H): una observación
     * congelada «bucles» cuenta para «Bucles» (Taxonomy.resolveReference);
     * «Bucles simples» no mapea y cuenta solo para su propio texto. El conteo
     * elegible se deduplica sobre el universo elegible y el atribuible sobre
     * todas las filas con concepto, ambos con la misma
     * {@link BktShadow#deduplicatedKeep} de la sombra (mismo testigo o sesiones
     * solapadas/tocándose del mismo reto cuentan una sola vez). La deduplicación
     * es ciega al concepto —una fila de otro concepto del mismo reto puede
     * consumir el testigo/grupo—, igual que en la sombra; véase la coma de la
     * clase (P3b). Las filas conservan su texto original.
     */
    private Map<String, Long> deduplicatedCounts(boolean eligibleOnly) {
        String where = eligibleOnly
                ? " WHERE concept IS NOT NULL AND (" + BktShadow.ELIGIBLE + ")"
                : " WHERE concept IS NOT NULL";
        var rows = db.sql.query("""
                SELECT problem_id,started_at,finished_at,concept,evidence FROM learning_observation
                """ + where + """
                 ORDER BY finished_at ASC, session_id ASC
                """, (row, n) -> new CountRow(row.getInt("problem_id"),
                row.getObject("started_at", java.time.OffsetDateTime.class),
                row.getObject("finished_at", java.time.OffsetDateTime.class),
                row.getString("concept"), BktShadow.attemptIdOf(db.node(row, "evidence"))));
        boolean[] keep = BktShadow.deduplicatedKeep(rows.stream()
                .map(r -> new BktShadow.ProjectionRow(r.problemId(), r.startedAt(), r.finishedAt(), r.attemptId()))
                .toList());
        Map<String, Long> counts = new HashMap<>();
        for (int i = 0; i < rows.size(); i++) {
            if (keep[i]) counts.merge(taxonomy.canonicalName(rows.get(i).concept()), 1L, Long::sum);
        }
        return counts;
    }

    /** Vocabulario canónico por id, nombre exacto o nombre normalizado; el anexo provisional no resuelve. */
    private Optional<Taxonomy.Concept> resolve(String reference) {
        return taxonomy.resolveReference(reference);
    }

    private Taxonomy.Concept resolveOrThrow(String reference) {
        return resolve(reference).orElseThrow(() -> new Api(400, "concepto_no_canonico",
                "El concepto pedido no pertenece a la taxonomía vigente."));
    }
}
