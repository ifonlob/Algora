package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TaxonomyTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonNode resource(String name) throws Exception {
        try (InputStream in = TaxonomyTest.class.getResourceAsStream(name)) {
            assertThat(in).as("recurso %s en el classpath", name).isNotNull();
            return JSON.readTree(in);
        }
    }

    private static String resourceText(String name) throws Exception {
        try (InputStream in = TaxonomyTest.class.getResourceAsStream(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static List<JsonNode> classifications(JsonNode catalog) {
        List<JsonNode> result = new ArrayList<>();
        if (catalog.isArray()) {
            for (JsonNode entry : catalog) {
                if (entry.has("level")) result.add(entry);
            }
        } else {
            catalog.elements().forEachRemaining(wrapper -> result.add(wrapper.path("estimate")));
        }
        return result;
    }

    private static ObjectNode mutatedTaxonomy(String conceptId, String addedPrerequisite) throws Exception {
        ObjectNode copy = (ObjectNode) resource("/taxonomia-v1.json").deepCopy();
        for (JsonNode concept : copy.path("concepts")) {
            if (concept.path("id").asText().equals(conceptId)) {
                ((com.fasterxml.jackson.databind.node.ArrayNode) concept.path("prerequisites")).add(addedPrerequisite);
            }
        }
        return copy;
    }

    @Test
    void resourceLoadsWithVersionUniqueIdsAndNamesAndExistingPrerequisites() throws Exception {
        assertThat(resource("/taxonomia-v1.json").path("version").asText()).isEqualTo("taxonomia-v1");
        assertThat(Taxonomy.VERSION).isEqualTo("taxonomia-v1");
        var concepts = Taxonomy.INSTANCE.concepts();
        assertThat(concepts).isNotEmpty();
        Set<String> ids = new HashSet<>();
        Set<String> normalizedNames = new HashSet<>();
        for (var concept : concepts) {
            assertThat(concept.id()).matches("[a-z0-9]+(-[a-z0-9]+)*");
            assertThat(ids.add(concept.id())).as("id único %s", concept.id()).isTrue();
            assertThat(normalizedNames.add(Taxonomy.normalizeName(concept.name())))
                    .as("nombre único normalizado %s", concept.name()).isTrue();
            assertThat(concept.name()).isNotBlank();
            assertThat(concept.tramo()).isNotBlank();
            assertThat(concept.definition()).isNotBlank();
            assertThat(concept.examples()).isNotBlank();
            assertThat(concept.nonExamples()).isNotBlank();
        }
        for (var concept : concepts) {
            for (String prerequisite : concept.prerequisites()) {
                assertThat(ids).contains(prerequisite);
                assertThat(prerequisite).isNotEqualTo(concept.id());
            }
        }
    }

    @Test
    void resolveReferenceAcceptsIdExactAndNormalizedNameButNotAnnexVariants() {
        // Por id, por nombre exacto y por nombre normalizado (trim/minúsculas/sin diacríticos).
        assertThat(Taxonomy.INSTANCE.resolveReference("bucles"))
                .map(Taxonomy.Concept::name).contains("Bucles");
        assertThat(Taxonomy.INSTANCE.resolveReference("Bucles"))
                .map(Taxonomy.Concept::id).contains("bucles");
        assertThat(Taxonomy.INSTANCE.resolveReference("  BUCLES "))
                .map(Taxonomy.Concept::name).contains("Bucles");
        assertThat(Taxonomy.INSTANCE.resolveReference("Ordenacion"))
                .map(Taxonomy.Concept::name).contains("Ordenación");
        assertThat(Taxonomy.INSTANCE.resolveReference("tipos-y-desbordamientos"))
                .map(Taxonomy.Concept::name).contains("Tipos y desbordamientos");
        // Una variante libre con sufijo NO es el concepto canónico.
        assertThat(Taxonomy.INSTANCE.resolveReference("Bucles simples")).isEmpty();
        assertThat(Taxonomy.INSTANCE.resolveReference("Intervalos")).isEmpty();
        assertThat(Taxonomy.INSTANCE.resolveReference(null)).isEmpty();
        assertThat(Taxonomy.INSTANCE.resolveReference("  ")).isEmpty();
        // Canonico-or-original para proyecciones: lo no canónico conserva su texto.
        assertThat(Taxonomy.INSTANCE.canonicalName("bucles")).isEqualTo("Bucles");
        assertThat(Taxonomy.INSTANCE.canonicalName("Bucles simples")).isEqualTo("Bucles simples");
        assertThat(Taxonomy.INSTANCE.canonicalName(null)).isNull();
    }

    @Test
    void prerequisiteGraphIsAcyclicAndKahnCoversEveryConcept() {
        var order = Taxonomy.INSTANCE.topologicalOrder();
        assertThat(order).containsExactlyInAnyOrderElementsOf(
                Taxonomy.INSTANCE.concepts().stream().map(Taxonomy.Concept::id).toList());
        var position = new java.util.HashMap<String, Integer>();
        for (int i = 0; i < order.size(); i++) position.put(order.get(i), i);
        for (var concept : Taxonomy.INSTANCE.concepts()) {
            for (String prerequisite : concept.prerequisites()) {
                assertThat(position.get(prerequisite)).isLessThan(position.get(concept.id()));
            }
        }
    }

    @Test
    void mutatedGraphWithCycleIsRejected() throws Exception {
        // «arrays» ya declara «bucles» como prerrequisito: añadir «arrays» a «bucles» cierra un ciclo.
        assertThatThrownBy(() -> Taxonomy.fromJson(mutatedTaxonomy("bucles", "arrays").toString()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("ciclo");
    }

    @Test
    void mutatedGraphWithSelfEdgeIsRejected() throws Exception {
        assertThatThrownBy(() -> Taxonomy.fromJson(mutatedTaxonomy("bucles", "bucles").toString()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("sí mismo");
    }

    @Test
    void reviewedCatalogConceptsAreCanonical() throws Exception {
        Set<String> canonicalNames = new HashSet<>(
                Taxonomy.INSTANCE.concepts().stream().map(Taxonomy.Concept::name).toList());
        for (JsonNode classification : classifications(resource("/catalogo-inicial.json"))) {
            for (JsonNode concept : classification.path("concepts")) {
                assertThat(canonicalNames).contains(concept.asText());
            }
            for (JsonNode prerequisite : classification.path("prerequisites")) {
                assertThat(canonicalNames).contains(prerequisite.asText());
            }
        }
    }

    @Test
    void provisionalCatalogConceptsAreCanonicalOrInTheProvisionalAnnex() throws Exception {
        Set<String> canonicalNames = new HashSet<>(
                Taxonomy.INSTANCE.concepts().stream().map(Taxonomy.Concept::name).toList());
        Set<String> annex = new HashSet<>(Taxonomy.INSTANCE.provisionalVocabulary());
        for (JsonNode classification : classifications(resource("/catalogo-estimaciones-enunciado.json"))) {
            for (String field : List.of("concepts", "prerequisites")) {
                for (JsonNode value : classification.path(field)) {
                    String text = value.asText();
                    assertThat(canonicalNames.contains(text) || annex.contains(text))
                            .as("%s de estimaciones provisionales: canónico o anexo (%s)", field, text).isTrue();
                }
            }
        }
    }

    @Test
    void observedScalesBelongToTheDeclaredScales() throws Exception {
        for (String file : List.of("/catalogo-inicial.json", "/catalogo-estimaciones-enunciado.json")) {
            for (JsonNode classification : classifications(resource(file))) {
                int level = classification.path("level").asInt();
                assertThat(level).isBetween(Taxonomy.INSTANCE.levelMin(), Taxonomy.INSTANCE.levelMax());
                assertThat(Taxonomy.INSTANCE.confidenceValues())
                        .contains(classification.path("confidence").asText());
            }
        }
    }

    @Test
    void learningSkillsEqualTheCoreSkillNamesInOrder() {
        assertThat(Learning.SKILLS).containsExactlyElementsOf(Taxonomy.INSTANCE.coreSkillNames());
        // Identidad con la lista literal anterior a R-501: misma salida, mismo orden.
        assertThat(Learning.SKILLS).containsExactly(
                "Entrada y salida", "Enteros", "Condicionales", "Bucles", "Aritmética",
                "Arrays", "Cadenas", "Colecciones", "Map y Set", "Tipos y desbordamientos",
                "Recursión", "Búsqueda", "Ordenación", "Complejidad");
    }

    @Test
    void validateClassificationAcceptsTheRealReviewedForm() throws Exception {
        for (JsonNode classification : classifications(resource("/catalogo-inicial.json"))) {
            assertThat(Taxonomy.INSTANCE.validateClassification(classification))
                    .as("clasificación revisada real válida").isEmpty();
        }
    }

    @Test
    void validateClassificationRejectsUnknownConceptLevelOutOfScaleAndConfidenceOutOfEnum() throws Exception {
        JsonNode valid = classifications(resource("/catalogo-inicial.json")).get(0);
        ObjectNode unknownConcept = valid.deepCopy();
        ((com.fasterxml.jackson.databind.node.ArrayNode) unknownConcept.path("concepts")).set(0, JSON.getNodeFactory().textNode("Concepto inexistente"));
        assertThat(Taxonomy.INSTANCE.validateClassification(unknownConcept)).anyMatch(e -> e.contains("concepto_desconocido"));

        ObjectNode levelOut = valid.deepCopy();
        levelOut.put("level", 99);
        assertThat(Taxonomy.INSTANCE.validateClassification(levelOut)).anyMatch(e -> e.contains("nivel_fuera_de_escala"));

        ObjectNode confidenceOut = valid.deepCopy();
        confidenceOut.put("confidence", "SEGURA");
        assertThat(Taxonomy.INSTANCE.validateClassification(confidenceOut)).anyMatch(e -> e.contains("confianza_fuera_de_enum"));

        ObjectNode unknownPrerequisite = valid.deepCopy();
        ((com.fasterxml.jackson.databind.node.ArrayNode) unknownPrerequisite.path("prerequisites")).add("Prerrequisito inexistente");
        assertThat(Taxonomy.INSTANCE.validateClassification(unknownPrerequisite))
                .anyMatch(e -> e.contains("prerrequisito_desconocido"));

        ObjectNode emptyConcepts = valid.deepCopy();
        emptyConcepts.set("concepts", JSON.getNodeFactory().arrayNode());
        assertThat(Taxonomy.INSTANCE.validateClassification(emptyConcepts)).anyMatch(e -> e.contains("sin_conceptos"));
    }

    @Test
    void wrongVersionIsRejected() throws Exception {
        ObjectNode copy = (ObjectNode) resource("/taxonomia-v1.json").deepCopy();
        copy.put("version", "taxonomia-v999");
        assertThatThrownBy(() -> Taxonomy.fromJson(copy.toString()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Versión");
    }

    @Test
    void resourceTextLoadsThroughTheSameFactory() throws Exception {
        assertThat(Taxonomy.fromJson(resourceText("/taxonomia-v1.json")).concepts())
                .hasSize(Taxonomy.INSTANCE.concepts().size());
    }
}
