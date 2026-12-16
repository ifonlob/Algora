package es.retolab;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.text.Normalizer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Taxonomía pedagógica versionada «taxonomia-v1» (R-501).
 *
 * <p>Única fuente canónica de conceptos, escalas de nivel/confianza y
 * prerrequisitos entre conceptos para clasificaciones nuevas. Carga el
 * recurso al arrancar y falla de forma cerrada (IllegalStateException) si
 * falta, si la versión no coincide o si el grafo no es válido. Nunca
 * reescribe clasificaciones existentes ni observaciones congeladas (R-601):
 * gobierna clasificaciones nuevas.
 *
 * <p>En {@code prerequisites} de cada concepto, un id A en B significa la
 * arista A→B («A prepara para B», docs/learning-engine.md).
 */
final class Taxonomy {
    static final String VERSION = "taxonomia-v1";
    private static final String RESOURCE = "/taxonomia-v1.json";
    private static final ObjectMapper JSON = new ObjectMapper();

    static final Taxonomy INSTANCE = load();

    record Concept(String id, String name, String tramo, String definition, String examples,
                   String nonExamples, boolean coreSkill, List<String> prerequisites) {
        Concept {
            prerequisites = List.copyOf(prerequisites);
        }
    }

    private record Parsed(List<Concept> concepts, int levelMin, int levelMax,
                          List<String> confidences, List<String> provisionalVocabulary) {}

    private final List<Concept> concepts;
    private final Map<String, Concept> byId;
    private final Map<String, Concept> byExactName;
    private final Map<String, Concept> byNormalizedName;
    private final List<String> coreSkillNames;
    private final int levelMin;
    private final int levelMax;
    private final List<String> confidenceValues;
    private final List<String> provisionalVocabulary;
    private final List<String> topologicalOrder;

    private Taxonomy(Parsed parsed) {
        this.concepts = List.copyOf(parsed.concepts());
        this.byId = new LinkedHashMap<>();
        this.byExactName = new LinkedHashMap<>();
        this.byNormalizedName = new LinkedHashMap<>();
        for (Concept concept : concepts) {
            byId.put(concept.id(), concept);
            byExactName.put(concept.name(), concept);
            byNormalizedName.put(normalizeName(concept.name()), concept);
        }
        this.coreSkillNames = concepts.stream().filter(Concept::coreSkill).map(Concept::name).toList();
        this.levelMin = parsed.levelMin();
        this.levelMax = parsed.levelMax();
        this.confidenceValues = List.copyOf(parsed.confidences());
        this.provisionalVocabulary = List.copyOf(parsed.provisionalVocabulary());
        this.topologicalOrder = List.copyOf(kahn(concepts, byId));
    }

    static Taxonomy load() {
        try (InputStream in = Taxonomy.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("Falta el recurso de la taxonomía " + RESOURCE);
            }
            return fromJson(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("No se pudo leer la taxonomía " + RESOURCE + ": " + e.getMessage(), e);
        }
    }

    /** Factoría de validación: la usan la carga de arranque y las pruebas con grafos mutados. */
    static Taxonomy fromJson(String json) {
        JsonNode root;
        try {
            root = JSON.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("La taxonomía no es JSON válido: " + e.getMessage(), e);
        }
        return new Taxonomy(parse(root));
    }

    private static Parsed parse(JsonNode root) {
        if (root == null || !root.isObject()) {
            throw new IllegalStateException("La taxonomía debe ser un objeto JSON");
        }
        String version = root.path("version").asText("");
        if (!VERSION.equals(version)) {
            throw new IllegalStateException("Versión de taxonomía no soportada: «" + version
                    + "» (se esperaba «" + VERSION + "»)");
        }
        JsonNode levelScale = root.path("scales").path("level");
        int levelMin = levelScale.path("min").asInt(Integer.MIN_VALUE);
        int levelMax = levelScale.path("max").asInt(Integer.MAX_VALUE);
        if (levelMin == Integer.MIN_VALUE || levelMax == Integer.MAX_VALUE || levelMin > levelMax) {
            throw new IllegalStateException("Escala de nivel inválida en la taxonomía");
        }
        List<String> confidences = new ArrayList<>();
        for (JsonNode value : root.path("scales").path("confidence").path("values")) {
            String confidence = value.path("value").asText("");
            if (confidence.isBlank() || confidences.contains(confidence)) {
                throw new IllegalStateException("Valor de confianza vacío o duplicado en la taxonomía: «" + confidence + "»");
            }
            confidences.add(confidence);
        }
        if (confidences.isEmpty()) {
            throw new IllegalStateException("La taxonomía no declara valores de confianza");
        }

        JsonNode conceptsNode = root.path("concepts");
        if (!conceptsNode.isArray() || conceptsNode.isEmpty()) {
            throw new IllegalStateException("La taxonomía no declara conceptos");
        }
        List<Concept> concepts = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        Set<String> normalizedNames = new HashSet<>();
        for (JsonNode node : conceptsNode) {
            String id = node.path("id").asText("");
            String name = node.path("name").asText("");
            String tramo = node.path("tramo").asText("");
            String definition = node.path("definition").asText("");
            String examples = node.path("examples").asText("");
            String nonExamples = node.path("nonExamples").asText("");
            if (id.isBlank() || name.isBlank() || tramo.isBlank() || definition.isBlank()
                    || examples.isBlank() || nonExamples.isBlank()) {
                throw new IllegalStateException("Concepto con campos obligatorios vacíos: " + node);
            }
            if (!ids.add(id)) {
                throw new IllegalStateException("Id de concepto duplicado en la taxonomía: «" + id + "»");
            }
            if (!normalizedNames.add(normalizeName(name))) {
                throw new IllegalStateException("Nombre de concepto duplicado tras normalizar: «" + name + "»");
            }
            List<String> prerequisites = new ArrayList<>();
            for (JsonNode prerequisite : node.path("prerequisites")) {
                prerequisites.add(prerequisite.asText(""));
            }
            concepts.add(new Concept(id, name, tramo, definition, examples, nonExamples,
                    node.path("coreSkill").asBoolean(false), prerequisites));
        }
        Map<String, Concept> byId = new HashMap<>();
        for (Concept concept : concepts) byId.put(concept.id(), concept);
        for (Concept concept : concepts) {
            for (String prerequisite : concept.prerequisites()) {
                if (prerequisite.isBlank() || !byId.containsKey(prerequisite)) {
                    throw new IllegalStateException("Prerrequisito inexistente «" + prerequisite
                            + "» en el concepto «" + concept.id() + "»");
                }
                if (prerequisite.equals(concept.id())) {
                    throw new IllegalStateException("El concepto «" + concept.id()
                            + "» se declara prerrequisito de sí mismo");
                }
            }
        }
        // La ordenación de Kahn valida la aciclicidad en la carga (falla si hay ciclo).
        kahn(concepts, byId);

        List<String> provisional = new ArrayList<>();
        for (JsonNode entry : root.path("provisionalVocabulary")) {
            String text = entry.path("text").asText("");
            if (text.isBlank()) {
                throw new IllegalStateException("Entrada del anexo provisional sin texto");
            }
            provisional.add(text);
        }
        return new Parsed(concepts, levelMin, levelMax, confidences, provisional);
    }

    /**
     * Ordenación topológica de Kahn sobre la arista prerrequisito→concepto.
     * Falla con IllegalStateException si queda algún nodo sin emitir (ciclo).
     * El orden de desempate es el orden de declaración, por determinismo.
     */
    private static List<String> kahn(List<Concept> concepts, Map<String, Concept> byId) {
        Map<String, Integer> indegree = new LinkedHashMap<>();
        Map<String, List<String>> dependents = new HashMap<>();
        for (Concept concept : concepts) {
            indegree.put(concept.id(), concept.prerequisites().size());
            for (String prerequisite : concept.prerequisites()) {
                dependents.computeIfAbsent(prerequisite, ignored -> new ArrayList<>()).add(concept.id());
            }
        }
        ArrayDeque<String> ready = new ArrayDeque<>();
        for (Concept concept : concepts) {
            if (indegree.get(concept.id()) == 0) ready.add(concept.id());
        }
        List<String> order = new ArrayList<>();
        while (!ready.isEmpty()) {
            String id = ready.removeFirst();
            order.add(id);
            for (String dependent : dependents.getOrDefault(id, List.of())) {
                if (indegree.merge(dependent, -1, Integer::sum) == 0) ready.add(dependent);
            }
        }
        if (order.size() != concepts.size()) {
            Set<String> emitted = new HashSet<>(order);
            List<String> cyclic = concepts.stream().map(Concept::id).filter(id -> !emitted.contains(id)).toList();
            throw new IllegalStateException("El grafo de prerrequisitos contiene un ciclo en: " + cyclic);
        }
        return order;
    }

    /** Nombre normalizado para detectar duplicados: trim + minúsculas + sin diacríticos. */
    static String normalizeName(String name) {
        String decomposed = Normalizer.normalize(name.trim().toLowerCase(Locale.ROOT), Normalizer.Form.NFD);
        return decomposed.replaceAll("\\p{M}+", "");
    }

    List<Concept> concepts() {
        return concepts;
    }

    Optional<Concept> conceptById(String id) {
        return Optional.ofNullable(byId.get(id));
    }

    Optional<Concept> conceptByName(String name) {
        return Optional.ofNullable(byExactName.get(name));
    }

    /**
     * Resolución canónica de una referencia de proyección: por id, por nombre
     * exacto o por nombre normalizado (trim, minúsculas, sin diacríticos).
     * «bucles» → Bucles; «Bucles simples» no resuelve a ningún concepto.
     * Solo cambia la agrupación en proyecciones: los textos congelados de las
     * observaciones nunca se reescriben.
     */
    Optional<Concept> resolveReference(String reference) {
        if (reference == null || reference.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(byId.get(reference))
                .or(() -> Optional.ofNullable(byExactName.get(reference)))
                .or(() -> Optional.ofNullable(byNormalizedName.get(normalizeName(reference))));
    }

    /** Nombre canónico si la referencia resuelve; en caso contrario el texto original (null si null). */
    String canonicalName(String reference) {
        if (reference == null) {
            return null;
        }
        return resolveReference(reference).map(Concept::name).orElse(reference);
    }

    /**
     * Identidad de concepto para matching/diversidad (corrección H): nombre
     * canónico si la referencia resuelve («bucles» ≡ «Bucles»); si no resuelve,
     * el texto normalizado (trim, minúsculas, sin diacríticos) como identidad
     * propia. Nunca fusiona un desconocido con un canónico distinto.
     */
    String conceptIdentity(String reference) {
        if (reference == null) {
            return null;
        }
        return resolveReference(reference).map(Concept::name)
                .orElseGet(() -> normalizeName(reference));
    }

    /** Nombres de los conceptos core (coreSkill) en el orden declarado de la taxonomía. */
    List<String> coreSkillNames() {
        return coreSkillNames;
    }

    List<String> provisionalVocabulary() {
        return provisionalVocabulary;
    }

    List<String> topologicalOrder() {
        return topologicalOrder;
    }

    int levelMin() {
        return levelMin;
    }

    int levelMax() {
        return levelMax;
    }

    List<String> confidenceValues() {
        return confidenceValues;
    }

    /**
     * Validador de subconjunto taxonómico para una clasificación con la
     * forma de los datos ({@code catalogo-inicial.json}): objeto con
     * {@code level} entero dentro de la escala declarada, {@code concepts}
     * array no vacío de nombres canónicos (o ids), {@code prerequisites}
     * array de nombres canónicos o ids (ausente = vacío) y
     * {@code confidence} texto exacto del enum declarado. Los campos
     * extra se ignoran y no se re-chequean límites de Bean Validation de
     * {@code Practice.Classification} (tamaños, {@code reason} obligatoria,
     * duplicados): se alineará con esa forma cuando se cablee en R-502.
     * Devuelve códigos de error estables; lista vacía = válida en lo
     * taxonómico.
     */
    List<String> validateClassification(JsonNode classification) {
        List<String> errors = new ArrayList<>();
        if (classification == null || !classification.isObject()) {
            errors.add("clasificacion_no_objeto");
            return errors;
        }
        JsonNode level = classification.path("level");
        if (!level.isIntegralNumber() || level.asInt() < levelMin || level.asInt() > levelMax) {
            errors.add("nivel_fuera_de_escala");
        }
        JsonNode concepts = classification.path("concepts");
        if (!concepts.isArray() || concepts.isEmpty()) {
            errors.add("sin_conceptos");
        } else {
            for (JsonNode concept : concepts) {
                String text = concept.isTextual() ? concept.asText() : "";
                if (!isCanonical(text)) errors.add("concepto_desconocido:" + text);
            }
        }
        JsonNode prerequisites = classification.path("prerequisites");
        if (!prerequisites.isMissingNode() && !prerequisites.isNull()) {
            if (!prerequisites.isArray()) {
                errors.add("prerrequisitos_no_lista");
            } else {
                for (JsonNode prerequisite : prerequisites) {
                    String text = prerequisite.isTextual() ? prerequisite.asText() : "";
                    if (!isCanonical(text)) errors.add("prerrequisito_desconocido:" + text);
                }
            }
        }
        String confidence = classification.path("confidence").asText("");
        if (!confidenceValues.contains(confidence)) {
            errors.add("confianza_fuera_de_enum:" + confidence);
        }
        return errors;
    }

    private boolean isCanonical(String text) {
        return text != null && (byId.containsKey(text) || byExactName.containsKey(text));
    }
}
