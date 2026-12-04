package es.retolab;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

final class CatalogTopics {
    static final String RULE_VERSION = "categorias-programacion-v1";

    record Category(int id, String name) {}
    record Estimate(int level, List<String> concepts, List<String> prerequisites, String reason, Practice.Confidence confidence) {}
    record StatementEstimate(String hash, LocalDate readOn, Estimate estimate) {}
    record Metadata(List<Category> categories, List<String> concepts, Estimate estimate, OffsetDateTime observedAt,
                    String ruleVersion, StatementEstimate statementEstimate) {}

    private record Rule(int level, String concept, List<String> prerequisites) {}

    // Los nombres proceden de la rama pública «Programación». El nivel es de RetoLab.
    private static final Map<String, Rule> RULES = Map.ofEntries(
            Map.entry("Expresiones", rule(1, "Expresiones", "Enteros")),
            Map.entry("Condicionales", rule(1, "Condicionales", "Expresiones")),
            Map.entry("Bucles simples", rule(1, "Bucles", "Enteros")),
            Map.entry("Bucles anidados", rule(2, "Bucles", "Bucles simples")),
            Map.entry("Procesamiento de la entrada", rule(2, "Entrada y salida", "Bucles")),
            Map.entry("Generación de la salida", rule(2, "Entrada y salida", "Cadenas")),
            Map.entry("Recursión", rule(3, "Recursión", "Condicionales", "Funciones")),
            Map.entry("Límite de la representación", rule(2, "Tipos y desbordamientos", "Enteros")),
            Map.entry("Arrays", rule(2, "Arrays", "Bucles")),
            Map.entry("Arrays multidimensionales", rule(3, "Arrays", "Arrays", "Bucles anidados")),
            Map.entry("Estructuras simples", rule(2, "Estructuras de datos", "Tipos")),
            Map.entry("Cadenas", rule(2, "Cadenas", "Entrada y salida")),
            Map.entry("Pilas", rule(3, "Colecciones", "Bucles")),
            Map.entry("Listas", rule(3, "Colecciones", "Arrays", "Bucles")),
            Map.entry("Colas", rule(3, "Colecciones", "Bucles")),
            Map.entry("Colas de prioridad", rule(4, "Colecciones", "Ordenación", "Colas")),
            Map.entry("Conjuntos", rule(3, "Map y Set", "Bucles")),
            Map.entry("Árboles", rule(4, "Árboles", "Recursión", "Estructuras de datos")),
            Map.entry("Tablas hash", rule(3, "Map y Set", "Colecciones")),
            Map.entry("Conjuntos disjuntos", rule(5, "Conjuntos disjuntos", "Arrays", "Grafos")),
            Map.entry("Ad-hoc", rule(0, "Ad-hoc")),
            Map.entry("Recorridos", rule(2, "Recorridos", "Bucles")),
            Map.entry("Búsqueda", rule(2, "Búsqueda", "Bucles")),
            Map.entry("Búsqueda binaria", rule(3, "Búsqueda", "Arrays", "Ordenación")),
            Map.entry("Ordenación", rule(3, "Ordenación", "Arrays")),
            Map.entry("Algoritmos voraces", rule(4, "Algoritmos voraces", "Ordenación", "Complejidad")),
            Map.entry("Programación dinámica", rule(5, "Programación dinámica", "Arrays", "Recursión", "Complejidad")),
            Map.entry("Divide y vencerás", rule(4, "Divide y vencerás", "Recursión", "Complejidad")),
            Map.entry("Búsqueda exhaustiva, vuelta atrás", rule(4, "Búsqueda", "Recursión", "Complejidad")),
            Map.entry("Búsqueda en el espacio de soluciones", rule(4, "Búsqueda", "Búsqueda", "Complejidad")),
            Map.entry("Extracción de dígitos", rule(2, "Aritmética", "Enteros")),
            Map.entry("Números primos", rule(3, "Aritmética", "Bucles", "Divisibilidad")),
            Map.entry("Números grandes", rule(3, "Tipos y desbordamientos", "Aritmética", "Cadenas")),
            Map.entry("Factorial", rule(2, "Aritmética", "Bucles", "Enteros")),
            Map.entry("Sucesiones aritméticas", rule(2, "Aritmética", "Enteros")),
            Map.entry("Bases de numeración", rule(3, "Aritmética", "Enteros", "Cadenas")),
            Map.entry("Otras", rule(0, "Matemáticas")),
            Map.entry("Grafos", rule(4, "Grafos", "Colecciones", "Recorridos")),
            Map.entry("Geometría", rule(3, "Geometría", "Aritmética")));

    private CatalogTopics() {}

    static Metadata from(List<Category> categories, OffsetDateTime observedAt, StatementEstimate statementEstimate) {
        var concepts = new LinkedHashSet<String>();
        Rule strongest = null;
        var strongestCategories = new ArrayList<String>();
        for (Category category : categories) {
            Rule rule = RULES.get(category.name());
            concepts.add(rule == null ? category.name() : rule.concept());
            // «Otras» no identifica un tema por sí solo; se filtra como Matemáticas.
            if (!category.name().equals("Otras")) concepts.add(category.name());
            if (rule == null || rule.level() == 0) continue;
            if (strongest == null || rule.level() > strongest.level()) {
                strongest = rule;
                strongestCategories.clear();
            }
            if (rule.level() == strongest.level()) strongestCategories.add(category.name());
        }
        List<String> labels = List.copyOf(concepts);
        Estimate estimate = strongest == null ? null : new Estimate(strongest.level(), labels, strongest.prerequisites(),
                "Se toma como referencia la técnica más exigente indicada en las categorías oficiales: "
                        + String.join(", ", strongestCategories)
                        + ". Nivel provisional: falta revisar el enunciado y sus restricciones.",
                Practice.Confidence.BAJA);
        return new Metadata(categories, labels, estimate, observedAt, RULE_VERSION, statementEstimate);
    }

    private static Rule rule(int level, String concept, String... prerequisites) {
        return new Rule(level, concept, List.of(prerequisites));
    }
}
