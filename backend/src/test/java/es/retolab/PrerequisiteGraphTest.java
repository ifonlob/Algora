package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Grafo puro de prerrequisitos (R-506), sin BD: taxonomías mutadas vía
 * {@code Taxonomy.fromJson} y un DAG fixture hecho a mano como oráculo literal.
 */
class PrerequisiteGraphTest {

    private static String concept(String id, String name, String prerequisites) {
        return """
                {"id":"%s","name":"%s","coreSkill":false,"tramo":"Fundamentos",\
                "definition":"Definición de %s","examples":"Ejemplo de %s",\
                "nonExamples":"No ejemplo de %s","prerequisites":[%s]}\
                """.formatted(id, name, name, name, name, prerequisites);
    }

    private static String fixtureJson(String aPrerequisites) {
        return """
                {"version":"taxonomia-v1",\
                "scales":{"level":{"min":1,"max":5},\
                "confidence":{"values":[{"value":"ALTA"}]}},\
                "concepts":[%s,%s,%s,%s,%s,%s],"provisionalVocabulary":[]}\
                """
                .formatted(concept("a", "Concepto A", aPrerequisites),
                        concept("aislado", "Concepto aislado", ""),
                        concept("b", "Concepto B", "\"a\""),
                        concept("c", "Concepto C", "\"a\""),
                        concept("d", "Concepto D", "\"b\",\"c\""),
                        concept("e", "Concepto E", "\"d\""));
    }

    private static PrerequisiteGraph fixture() {
        return new PrerequisiteGraph(Taxonomy.fromJson(fixtureJson("")));
    }

    /** Mismo DAG que el fixture, pero con dependientes declarados antes que sus prerrequisitos. */
    private static String shuffledFixtureJson() {
        return """
                {"version":"taxonomia-v1",\
                "scales":{"level":{"min":1,"max":5},\
                "confidence":{"values":[{"value":"ALTA"}]}},\
                "concepts":[%s,%s,%s,%s,%s],"provisionalVocabulary":[]}\
                """
                .formatted(concept("d", "Concepto D", "\"b\",\"c\""),
                        concept("b", "Concepto B", "\"a\""),
                        concept("a", "Concepto A", ""),
                        concept("c", "Concepto C", "\"a\""),
                        concept("e", "Concepto E", "\"d\""));
    }

    @Test
    void topologicalOrderIsValidDeterministicAndUsesDeclarationFifoTieBreak() {
        var graph = fixture();
        // Oráculo literal del desempate documentado: Kahn FIFO; la cola inicial
        // (grado cero) va en orden de declaración (a, aislado) y los nodos que
        // se liberan se añaden al final en el orden en que se recorren sus
        // dependientes (también de declaración). Kahn por sí solo no fija este
        // orden entre nodos sin relación: lo fija el desempate.
        assertThat(graph.graph().topologicalOrder())
                .containsExactly("a", "aislado", "b", "c", "d", "e");
        assertThat(fixture().graph().topologicalOrder()).isEqualTo(graph.graph().topologicalOrder());
        assertThat(graph.graph().topologicalOrder()).isEqualTo(graph.graph().topologicalOrder());
    }

    /**
     * Declaración barajada (d, b, a, c, e): un dependiente (d, b) se declara
     * antes que su prerrequisito (a). Oráculo calculado a mano para Kahn FIFO:
     * grado cero inicial solo a → [a]; al emitir a se liberan b y c en ese
     * orden de declaración entre dependientes → [a, b, c]; al emitir c se
     * libera d → [a, b, c, d]; luego e. Distinto del orden de declaración.
     */
    @Test
    void shuffledDeclarationStillYieldsFifoKahnOrderNotDeclarationOrder() {
        var graph = new PrerequisiteGraph(Taxonomy.fromJson(shuffledFixtureJson()));
        var report = graph.graph();
        assertThat(report.nodes()).extracting(PrerequisiteGraph.Node::id)
                .containsExactly("d", "b", "a", "c", "e");
        assertThat(report.topologicalOrder()).containsExactly("a", "b", "c", "d", "e");
        Map<String, Integer> levels = report.nodes().stream()
                .collect(Collectors.toMap(PrerequisiteGraph.Node::id, PrerequisiteGraph.Node::level));
        assertThat(levels).containsExactlyInAnyOrderEntriesOf(
                Map.of("a", 0, "b", 1, "c", 1, "d", 2, "e", 3));
        assertThat(graph.transitivePrerequisites("e")).containsExactly("a", "b", "c", "d");
        // Alcance explícito del payload frente a R-502.
        assertThat(report.source()).isEqualTo("taxonomia");
        assertThat(report.includesReviewedClassifications()).isFalse();
    }

    @Test
    void topologicalOrderRespectsEveryEdgeOfTheRealTaxonomy() {
        var report = new PrerequisiteGraph(Taxonomy.INSTANCE).graph();
        Map<String, Integer> position = new java.util.HashMap<>();
        for (int i = 0; i < report.topologicalOrder().size(); i++) {
            position.put(report.topologicalOrder().get(i), i);
        }
        assertThat(report.topologicalOrder()).hasSize(20);
        assertThat(report.version()).isEqualTo("taxonomia-v1");
        assertThat(report.source()).isEqualTo("taxonomia");
        assertThat(report.includesReviewedClassifications()).isFalse();
        assertThat(report.blocksFreeChoice()).isFalse();
        for (var edge : report.edges()) {
            assertThat(position.get(edge.fromId())).as("prerrequisito antes que dependiente: %s", edge)
                    .isLessThan(position.get(edge.toId()));
            assertThat(edge.type()).isEqualTo(PrerequisiteGraph.EdgeType.SUGERENCIA_PEDAGOGICA);
        }
    }

    @Test
    void isolatedNodeIsPresentWithLevelZero() {
        var graph = fixture();
        var node = graph.graph().nodes().stream()
                .filter(n -> n.id().equals("aislado")).findFirst().orElseThrow();
        assertThat(node.name()).isEqualTo("Concepto aislado");
        assertThat(node.tramo()).isEqualTo("Fundamentos");
        assertThat(node.level()).isZero();
        assertThat(node.isolated()).isTrue();
        assertThat(node.prerequisites()).isEmpty();
        assertThat(node.dependents()).isEmpty();
        assertThat(graph.graph().nodes()).extracting(PrerequisiteGraph.Node::id)
                .containsExactly("a", "aislado", "b", "c", "d", "e");
    }

    @Test
    void transitiveClosureMatchesHandMadeOracle() {
        var graph = fixture();
        // Oráculo literal, escrito a mano desde el fixture (sin reusar el algoritmo).
        assertThat(graph.transitivePrerequisites("e")).containsExactly("a", "b", "c", "d");
        assertThat(graph.transitivePrerequisites("Concepto D")).containsExactly("a", "b", "c");
        assertThat(graph.transitivePrerequisites("a")).isEmpty();
        assertThat(graph.transitivePrerequisites("aislado")).isEmpty();
    }

    @Test
    void dependentsAndLevelsAreDeterministic() {
        var graph = fixture();
        assertThat(graph.dependentsOf("a")).containsExactly("b", "c");
        assertThat(graph.dependentsOf("d")).containsExactly("e");
        assertThat(graph.dependentsOf("e")).isEmpty();
        Map<String, Integer> levels = graph.graph().nodes().stream()
                .collect(Collectors.toMap(PrerequisiteGraph.Node::id, PrerequisiteGraph.Node::level));
        // Nivel = camino más largo desde una fuente: a/aislado 0, b/c 1, d 2, e 3.
        assertThat(levels).containsExactlyInAnyOrderEntriesOf(
                Map.of("a", 0, "aislado", 0, "b", 1, "c", 1, "d", 2, "e", 3));
    }

    @Test
    void edgesAreExactlyTheTaxonomyPrerequisites() {
        var edges = fixture().graph().edges();
        assertThat(edges).extracting(e -> e.fromId() + "->" + e.toId())
                .containsExactlyInAnyOrder("a->b", "a->c", "b->d", "c->d", "d->e");
        assertThat(edges).allSatisfy(e ->
                assertThat(e.type()).isEqualTo(PrerequisiteGraph.EdgeType.SUGERENCIA_PEDAGOGICA));
    }

    @Test
    void proposedEdgesRejectCycleSelfEdgeUnknownOrAnnexAndDuplicates() {
        var graph = fixture();
        // Ciclo: e->a cerraría a→b→d→e→a contra las aristas vigentes.
        assertThat(graph.validateProposedEdges(List.of(new PrerequisiteGraph.ProposedEdge("e", "a"))))
                .anyMatch(code -> code.startsWith("ciclo:"));
        assertThat(graph.validateProposedEdges(List.of(new PrerequisiteGraph.ProposedEdge("a", "a"))))
                .containsExactly("auto_arista:a");
        // Ids no canónicos, incluido un texto del estilo del anexo provisional.
        assertThat(graph.validateProposedEdges(List.of(
                new PrerequisiteGraph.ProposedEdge("intervalos", "a"),
                new PrerequisiteGraph.ProposedEdge("a", "no-existe"))))
                .containsExactly("concepto_desconocido:intervalos", "concepto_desconocido:no-existe");
        assertThat(graph.validateProposedEdges(List.of(
                new PrerequisiteGraph.ProposedEdge("aislado", "a"),
                new PrerequisiteGraph.ProposedEdge("aislado", "a"))))
                .containsExactly("arista_duplicada:aislado->a");
        // Una propuesta válida no devuelve códigos y no construye nada persistente.
        assertThat(graph.validateProposedEdges(List.of(new PrerequisiteGraph.ProposedEdge("aislado", "a"))))
                .isEmpty();
        // Adición idempotente: proponer una arista ya vigente (a->b) se funde en
        // la unión, no es error ni arista_duplicada (esa es solo dentro de la
        // colección candidata); el grafo no cambia.
        assertThat(graph.validateProposedEdges(List.of(new PrerequisiteGraph.ProposedEdge("a", "b"))))
                .isEmpty();
        assertThat(graph.graph().edges()).extracting(e -> e.fromId() + "->" + e.toId())
                .doesNotContain("aislado->a");
    }

    /**
     * Propiedad sobre DAGs generados con semilla fija (sin librería PBT en el
     * pom: invariantes comprobables sin reimplementar Kahn como único oráculo).
     * El cierre esperado se calcula por expansión repetida hasta punto fijo,
     * un método distinto del recorrido por cola del servicio.
     */
    @Test
    void generatedDagsRespectValidityClosureAndDeterminismInvariants() {
        var random = new java.util.Random(506L);
        for (int iteration = 0; iteration < 120; iteration++) {
            int n = 1 + random.nextInt(9);
            List<List<String>> prerequisites = new ArrayList<>();
            var concepts = new ArrayList<String>();
            for (int i = 0; i < n; i++) {
                List<String> prereqs = new ArrayList<>();
                for (int j = 0; j < i; j++) {
                    if (random.nextBoolean()) prereqs.add("n" + j);
                }
                prerequisites.add(prereqs);
                String joined = String.join(",", prereqs.stream().map(p -> "\"" + p + "\"").toList());
                concepts.add(concept("n" + i, "Concepto n" + i, joined));
            }
            String json = """
                    {"version":"taxonomia-v1",\
                    "scales":{"level":{"min":1,"max":5},\
                    "confidence":{"values":[{"value":"ALTA"}]}},\
                    "concepts":[%s],"provisionalVocabulary":[]}\
                    """.formatted(String.join(",", concepts));
            var graph = new PrerequisiteGraph(Taxonomy.fromJson(json));
            var report = graph.graph();
            assertThat(report.topologicalOrder()).hasSize(n);
            assertThat(new PrerequisiteGraph(Taxonomy.fromJson(json)).graph().topologicalOrder())
                    .as("determinista en la iteración %s", iteration)
                    .isEqualTo(report.topologicalOrder());
            Map<String, Integer> position = new java.util.HashMap<>();
            for (int i = 0; i < n; i++) position.put(report.topologicalOrder().get(i), i);
            for (var edge : report.edges()) {
                assertThat(position.get(edge.fromId())).isLessThan(position.get(edge.toId()));
            }
            // Cierre por expansión hasta punto fijo (oráculo independiente) para el último nodo.
            if (n > 0) {
                var expected = new java.util.LinkedHashSet<String>();
                boolean grew = true;
                while (grew) {
                    grew = false;
                    for (String id : new ArrayList<>(expected)) {
                        for (String prereq : prerequisites.get(Integer.parseInt(id.substring(1)))) {
                            if (expected.add(prereq)) grew = true;
                        }
                    }
                    for (String prereq : prerequisites.get(n - 1)) {
                        if (expected.add(prereq)) grew = true;
                    }
                }
                assertThat(new java.util.LinkedHashSet<>(graph.transitivePrerequisites("n" + (n - 1))))
                        .as("cierre en la iteración %s", iteration).isEqualTo(expected);
            }
        }
    }

    @Test
    void loadingTaxonomyWithCycleIsRejected() {
        // a declara e como prerrequisito: e→d→b→a→e en sentido de preparación.
        assertThatThrownBy(() -> Taxonomy.fromJson(fixtureJson("\"e\"")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("ciclo");
        assertThatThrownBy(() -> new PrerequisiteGraph(Taxonomy.fromJson(fixtureJson("\"a\""))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("sí mismo");
    }
}
