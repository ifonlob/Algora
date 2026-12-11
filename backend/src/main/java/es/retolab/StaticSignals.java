package es.retolab;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Analizador estático léxico y determinista de código Java/C/C++ (R-606,
 * política {@code señales-v1}). Prototipo evaluable: no compila ni ejecuta
 * el código analizado, no accede a red ni a base de datos y no escribe
 * clasificaciones. Sus salidas son <b>señales</b> y <b>propuestas</b> de
 * conceptos canónicos de {@code taxonomia-v1}; jamás evidencia de dominio
 * ni clasificación revisada (véase docs/learning-engine.md).
 *
 * <p><b>Preproceso.</b> Antes de buscar patrones se descartan comentarios
 * de línea ({@code //}) y de bloque ({@code /* ... *}{@code /}), literales
 * de cadena y de carácter (y bloques de texto Java {@code """..."""}) y
 * literales crudos C++ (prefijos {@code R}, {@code u8R}, {@code uR},
 * {@code UR} y {@code LR}, con delimitador posiblemente vacío:
 * {@code R"delim(...)delim"}), sustituyéndolos por
 * espacios (conservando saltos de línea). En C/C++ también se descartan
 * las directivas del preprocesador (líneas {@code #...} con sus
 * continuaciones {@code \}, incluidos los cuerpos de macros: limitación
 * documentada). Después se tokeniza en identificadores/palabras clave,
 * números y símbolos. Sin {@code main} o con llaves desbalanceadas no se
 * lanza excepción: se devuelven las señales parciales obtenibles y
 * {@code braceBalanced=false}. Código {@code null} se trata como vacío y
 * lenguaje {@code null} como Java (convención del proyecto).
 *
 * <p><b>Patrón léxico exacto de cada señal</b> (sobre los tokens ya
 * limpios; «palabra» = token identificador completo, sin subcadenas):
 * <ul>
 *   <li>{@code LOOPS}: cualquier token palabra en {@code {for, while, do}}.
 *       Un {@code do...while} aporta 2 aciertos (do y while) a un único
 *       bucle: la señal afirma presencia, no conteo de bucles.</li>
 *   <li>{@code CONDITIONALS}: cualquier token palabra {@code if}
 *       ({@code else if} cuenta su {@code if}; el ternario no cuenta).</li>
 *   <li>{@code CONSOLE_INPUT} (Java): token palabra {@code Scanner}.
 *       {@code BufferedReader}/{@code System.in} a pelo no cuentan.</li>
 *   <li>{@code CONSOLE_OUTPUT} (Java): secuencia de tokens
 *       {@code System . out}.</li>
 *   <li>{@code CONSOLE_INPUT} (C): llamada a palabra en
 *       {@code {scanf, fscanf, sscanf, gets, fgets}} inmediatamente
 *       seguida del token {@code (}.</li>
 *   <li>{@code CONSOLE_OUTPUT} (C): llamada a palabra en
 *       {@code {printf, fprintf, sprintf, snprintf, puts, putchar, fputs,
 *       fputc}} inmediatamente seguida de {@code (}.</li>
 *   <li>{@code CONSOLE_INPUT} (C++): token palabra {@code cin}
 *       ({@code std::cin} cuenta su token {@code cin}).</li>
 *   <li>{@code CONSOLE_OUTPUT} (C++): token palabra {@code cout}.</li>
 *   <li>{@code RECURSION}: dentro del cuerpo {@code {...}} de una
 *       definición detectada de la función/método {@code f} (patrón
 *       {@code f} + lista de parámetros equilibrada + bloque
 *       {@code {...}} a continuación, admitiendo calificadores entre
 *       {@code )} y {@code {}, aparece una llamada {@code f(} con
 *       {@code f ≠ main}. La sobrecarga con el mismo nombre y las
 *       llamadas cualificadas cuentan igual (no hay resolución de
 *       nombres); la recursión indirecta (f→g→f) no se detecta.</li>
 *   <li>{@code MAIN_RECURSION}: el mismo patrón restringido a
 *       {@code main(} dentro de la definición de {@code main}. Se
 *       informa aparte y nunca se suma a {@code RECURSION}.</li>
 *   <li>{@code MAP}/{@code SET}/{@code LIST} (Java): token palabra en
 *       {@code {Map, HashMap, TreeMap, LinkedHashMap, Hashtable,
 *       SortedMap, NavigableMap}}, {@code {Set, HashSet, TreeSet,
 *       LinkedHashSet, SortedSet, NavigableSet}} y {@code {List,
 *       ArrayList, LinkedList, Collection, Deque, ArrayDeque, Queue}}
 *       respectivamente.</li>
 *   <li>{@code MAP}/{@code SET}/{@code LIST} (C++): token palabra en el
 *       conjunto correspondiente {@code {map, unordered_map, multimap,
 *       unordered_multimap}}, {@code {set, unordered_set, multiset,
 *       unordered_multiset}} o {@code {vector, list, deque, queue, stack,
 *       priority_queue}} <b>inmediatamente seguido</b> del token
 *       {@code <} (uso como tipo parametrizado, no como variable).</li>
 *   <li>{@code ARRAY} (Java): secuencia adyacente {@code [ ]} (declarador
 *       {@code tipo[] nombre} o {@code tipo nombre[]}) o {@code new}
 *       + tipo + {@code [} no seguido de {@code ]} (creación
 *       {@code new tipo[n]}).</li>
 *   <li>{@code ARRAY} (C/C++): nombre declarador seguido de {@code [} e
 *       inmediatamente precedido (saltando un {@code *} opcional) por un
 *       token de tipo primitivo ({@code int}, {@code char}, {@code long},
 *       {@code unsigned}, {@code size_t}, {@code auto}…) o por un
 *       identificador no palabra clave en posición de tipo (p. ej.
 *       {@code string nombres[3]}). La indexación {@code a[i]} tras
 *       {@code =}, {@code (}, {@code return} o {@code .} no cuenta; las
 *       listas de declaradores ({@code int x, a[3];}) escapan a la regla.</li>
 *   <li>{@code SORT}: llamada a palabra en {@code {sort, qsort}}
 *       inmediatamente seguida de {@code (} (cubre {@code Arrays.sort},
 *       {@code Collections.sort}, {@code std::sort} y {@code qsort}).
 *       Señal neutra: se reconoce, nunca se penaliza.</li>
 * </ul>
 *
 * <p><b>Mapeo a propuestas</b> (tabla fija de esta política; el estado es
 * siempre {@code propuesta} y el tipo {@link Proposal} no expone nivel,
 * confianza ni justificación de clasificación revisada):
 * LOOPS→{@code bucles}, CONDITIONALS→{@code condicionales},
 * CONSOLE_INPUT/CONSOLE_OUTPUT→{@code entrada-y-salida},
 * RECURSION/MAIN_RECURSION→{@code recursion},
 * MAP/SET→{@code map-y-set}, LIST→{@code colecciones},
 * ARRAY→{@code arrays}, SORT→{@code ordenacion}. Solo se proponen
 * conceptos de señales presentes, fusionando por concepto cuando dos
 * señales apuntan al mismo. La incorporación a indicadores o
 * clasificaciones es decisión de R-607, no de este prototipo.
 */
final class StaticSignals {
    static final String VERSION = "señales-v1";
    static final String PROPOSAL_STATUS = "propuesta";

    private StaticSignals() {
    }

    /**
     * Señal estructural: código estable, conteo de aciertos del patrón
     * léxico (0 = ausente) y descripción exacta de ese patrón.
     */
    record Signal(String code, int count, String pattern) {
        boolean present() {
            return count > 0;
        }
    }

    /**
     * Propuesta de concepto canónico derivada de señales presentes.
     * Sin campos de clasificación revisada (nivel/confianza/justificación):
     * confundirla con una revisión exigiría fabricar esos datos.
     */
    record Proposal(String conceptId, String conceptName, String status, List<String> signalCodes) {
        Proposal {
            signalCodes = List.copyOf(signalCodes);
        }
    }

    /** Resultado completo: política, lenguaje interpretado, equilibrio de
     * llaves, todas las señales del lenguaje (también con conteo 0) y las
     * propuestas derivadas en orden fijo de señal. */
    record Analysis(String policyVersion, Language language, boolean braceBalanced,
                    List<Signal> signals, List<Proposal> proposals) {
        Analysis {
            signals = List.copyOf(signals);
            proposals = List.copyOf(proposals);
        }
    }

    /** Informe para el endpoint por revisión almacenada (sin código en la respuesta). */
    record RevisionReport(UUID revisionId, int problemId, Language language, Analysis analysis) {
    }

    private record ConceptTarget(String conceptId, String conceptName) {
    }

    private static final String LOOPS_PATTERN = "token palabra ∈ {for, while, do}";
    private static final String CONDITIONALS_PATTERN = "token palabra if";
    private static final String RECURSION_PATTERN =
            "llamada f( dentro del cuerpo {…} de la definición de f, con f ≠ main";
    private static final String MAIN_RECURSION_PATTERN =
            "llamada main( dentro del cuerpo {…} de la definición de main";
    private static final String SORT_PATTERN =
            "llamada a sort o qsort inmediatamente seguida de (";
    private static final String JAVA_MAP_PATTERN =
            "token palabra ∈ {Map, HashMap, TreeMap, LinkedHashMap, Hashtable, SortedMap, NavigableMap}";
    private static final String JAVA_SET_PATTERN =
            "token palabra ∈ {Set, HashSet, TreeSet, LinkedHashSet, SortedSet, NavigableSet}";
    private static final String JAVA_LIST_PATTERN =
            "token palabra ∈ {List, ArrayList, LinkedList, Collection, Deque, ArrayDeque, Queue}";
    private static final String CPP_MAP_PATTERN =
            "token palabra ∈ {map, unordered_map, multimap, unordered_multimap} seguido de <";
    private static final String CPP_SET_PATTERN =
            "token palabra ∈ {set, unordered_set, multiset, unordered_multiset} seguido de <";
    private static final String CPP_LIST_PATTERN =
            "token palabra ∈ {vector, list, deque, queue, stack, priority_queue} seguido de <";
    private static final String JAVA_ARRAY_PATTERN =
            "secuencia [ ] adyacente, o new + tipo + [ no seguido de ]";
    private static final String C_ARRAY_PATTERN =
            "nombre declarador + [ precedido por token de tipo (salto de un * opcional)";

    private static final Set<String> JAVA_MAPS =
            Set.of("Map", "HashMap", "TreeMap", "LinkedHashMap", "Hashtable", "SortedMap", "NavigableMap");
    private static final Set<String> JAVA_SETS =
            Set.of("Set", "HashSet", "TreeSet", "LinkedHashSet", "SortedSet", "NavigableSet");
    private static final Set<String> JAVA_LISTS =
            Set.of("List", "ArrayList", "LinkedList", "Collection", "Deque", "ArrayDeque", "Queue");
    private static final Set<String> CPP_MAPS =
            Set.of("map", "unordered_map", "multimap", "unordered_multimap");
    private static final Set<String> CPP_SETS =
            Set.of("set", "unordered_set", "multiset", "unordered_multiset");
    private static final Set<String> CPP_LISTS =
            Set.of("vector", "list", "deque", "queue", "stack", "priority_queue");
    private static final Set<String> C_INPUT_CALLS = Set.of("scanf", "fscanf", "sscanf", "gets", "fgets");
    private static final Set<String> C_OUTPUT_CALLS =
            Set.of("printf", "fprintf", "sprintf", "snprintf", "puts", "putchar", "fputs", "fputc");
    private static final Set<String> SORT_CALLS = Set.of("sort", "qsort");
    private static final Set<String> PRIMITIVE_TYPES = Set.of("void", "char", "short", "int", "long",
            "float", "double", "bool", "signed", "unsigned", "byte", "wchar_t", "char16_t", "char32_t",
            "size_t", "auto");
    private static final Set<String> KEYWORDS = Set.of(
            "if", "else", "for", "while", "do", "switch", "case", "catch", "return", "new", "delete",
            "sizeof", "throw", "throws", "try", "finally", "synchronized", "static", "void", "char",
            "short", "int", "long", "float", "double", "bool", "signed", "unsigned", "const", "class",
            "struct", "union", "enum", "interface", "extends", "implements", "public", "private",
            "protected", "virtual", "override", "final", "abstract", "namespace", "using", "typedef",
            "template", "typename", "operator", "this", "super", "instanceof", "goto",
            "volatile", "mutable", "explicit", "friend", "inline", "extern", "register", "auto",
            "break", "continue", "default", "package", "import");

    private static final Map<String, ConceptTarget> PROPOSAL_TARGETS = proposalTargets();

    private static Map<String, ConceptTarget> proposalTargets() {
        Map<String, ConceptTarget> targets = new LinkedHashMap<>();
        targets.put("LOOPS", new ConceptTarget("bucles", "Bucles"));
        targets.put("CONDITIONALS", new ConceptTarget("condicionales", "Condicionales"));
        targets.put("CONSOLE_INPUT", new ConceptTarget("entrada-y-salida", "Entrada y salida"));
        targets.put("CONSOLE_OUTPUT", new ConceptTarget("entrada-y-salida", "Entrada y salida"));
        targets.put("RECURSION", new ConceptTarget("recursion", "Recursión"));
        targets.put("MAIN_RECURSION", new ConceptTarget("recursion", "Recursión"));
        targets.put("MAP", new ConceptTarget("map-y-set", "Map y Set"));
        targets.put("SET", new ConceptTarget("map-y-set", "Map y Set"));
        targets.put("LIST", new ConceptTarget("colecciones", "Colecciones"));
        targets.put("ARRAY", new ConceptTarget("arrays", "Arrays"));
        targets.put("SORT", new ConceptTarget("ordenacion", "Ordenación"));
        return Map.copyOf(targets);
    }

    /**
     * Analiza {@code code} en {@code language} (null ⇒ vacío/Java) sin
     * ejecutar nada. Determinista: misma entrada, misma salida.
     */
    static Analysis analyze(String code, Language language) {
        Language lang = Language.orJava(language);
        String source = code == null ? "" : code;
        List<String> tokens = tokenize(stripCommentsAndLiterals(source, lang));

        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, String> patterns = new LinkedHashMap<>();
        define(counts, patterns, "LOOPS", LOOPS_PATTERN,
                countWord(tokens, "for") + countWord(tokens, "while") + countWord(tokens, "do"));
        define(counts, patterns, "CONDITIONALS", CONDITIONALS_PATTERN, countWord(tokens, "if"));

        if (lang == Language.JAVA) {
            define(counts, patterns, "CONSOLE_INPUT", "token palabra Scanner", countWord(tokens, "Scanner"));
            define(counts, patterns, "CONSOLE_OUTPUT", "secuencia de tokens System . out",
                    countSequence(tokens, "System", ".", "out"));
        } else if (lang == Language.C) {
            define(counts, patterns, "CONSOLE_INPUT",
                    "llamada a {scanf, fscanf, sscanf, gets, fgets} seguida de (",
                    countCalls(tokens, C_INPUT_CALLS));
            define(counts, patterns, "CONSOLE_OUTPUT",
                    "llamada a {printf, fprintf, sprintf, snprintf, puts, putchar, fputs, fputc} seguida de (",
                    countCalls(tokens, C_OUTPUT_CALLS));
        } else {
            define(counts, patterns, "CONSOLE_INPUT", "token palabra cin", countWord(tokens, "cin"));
            define(counts, patterns, "CONSOLE_OUTPUT", "token palabra cout", countWord(tokens, "cout"));
        }

        int[] recursion = countSelfCalls(tokens);
        define(counts, patterns, "RECURSION", RECURSION_PATTERN, recursion[0]);
        define(counts, patterns, "MAIN_RECURSION", MAIN_RECURSION_PATTERN, recursion[1]);

        if (lang == Language.JAVA) {
            define(counts, patterns, "MAP", JAVA_MAP_PATTERN, countWords(tokens, JAVA_MAPS));
            define(counts, patterns, "SET", JAVA_SET_PATTERN, countWords(tokens, JAVA_SETS));
            define(counts, patterns, "LIST", JAVA_LIST_PATTERN, countWords(tokens, JAVA_LISTS));
            define(counts, patterns, "ARRAY", JAVA_ARRAY_PATTERN, countJavaArrays(tokens));
        } else if (lang == Language.CPP) {
            define(counts, patterns, "MAP", CPP_MAP_PATTERN, countFollowedBy(tokens, CPP_MAPS, "<"));
            define(counts, patterns, "SET", CPP_SET_PATTERN, countFollowedBy(tokens, CPP_SETS, "<"));
            define(counts, patterns, "LIST", CPP_LIST_PATTERN, countFollowedBy(tokens, CPP_LISTS, "<"));
            define(counts, patterns, "ARRAY", C_ARRAY_PATTERN, countCArrays(tokens));
        } else {
            define(counts, patterns, "ARRAY", C_ARRAY_PATTERN, countCArrays(tokens));
        }
        define(counts, patterns, "SORT", SORT_PATTERN, countCalls(tokens, SORT_CALLS));

        var signals = new ArrayList<Signal>();
        for (var entry : counts.entrySet()) {
            signals.add(new Signal(entry.getKey(), entry.getValue(), patterns.get(entry.getKey())));
        }
        return new Analysis(VERSION, lang, bracesBalanced(tokens), signals, proposals(signals));
    }

    private static void define(Map<String, Integer> counts, Map<String, String> patterns,
                               String code, String pattern, int count) {
        counts.put(code, count);
        patterns.put(code, pattern);
    }

    private static List<Proposal> proposals(List<Signal> signals) {
        Map<String, ConceptTarget> byConcept = new LinkedHashMap<>();
        Map<String, List<String>> codesByConcept = new LinkedHashMap<>();
        for (Signal signal : signals) {
            if (!signal.present()) continue;
            ConceptTarget target = PROPOSAL_TARGETS.get(signal.code());
            if (target == null) continue;
            byConcept.putIfAbsent(target.conceptId(), target);
            codesByConcept.computeIfAbsent(target.conceptId(), ignored -> new ArrayList<>())
                    .add(signal.code());
        }
        var proposals = new ArrayList<Proposal>();
        for (var entry : byConcept.entrySet()) {
            ConceptTarget target = entry.getValue();
            proposals.add(new Proposal(target.conceptId(), target.conceptName(), PROPOSAL_STATUS,
                    codesByConcept.get(entry.getKey())));
        }
        return proposals;
    }

    // ---------- conteos sobre tokens ----------

    private static int countWord(List<String> tokens, String word) {
        int count = 0;
        for (String token : tokens) if (token.equals(word)) count++;
        return count;
    }

    private static int countWords(List<String> tokens, Set<String> words) {
        int count = 0;
        for (String token : tokens) if (words.contains(token)) count++;
        return count;
    }

    private static int countCalls(List<String> tokens, Set<String> names) {
        int count = 0;
        for (int i = 0; i + 1 < tokens.size(); i++) {
            if (names.contains(tokens.get(i)) && tokens.get(i + 1).equals("(")) count++;
        }
        return count;
    }

    private static int countFollowedBy(List<String> tokens, Set<String> words, String next) {
        int count = 0;
        for (int i = 0; i + 1 < tokens.size(); i++) {
            if (words.contains(tokens.get(i)) && tokens.get(i + 1).equals(next)) count++;
        }
        return count;
    }

    private static int countSequence(List<String> tokens, String... parts) {
        int count = 0;
        for (int i = 0; i + parts.length <= tokens.size(); i++) {
            boolean matches = true;
            for (int j = 0; j < parts.length; j++) {
                if (!tokens.get(i + j).equals(parts[j])) { matches = false; break; }
            }
            if (matches) count++;
        }
        return count;
    }

    private static int countJavaArrays(List<String> tokens) {
        int count = 0;
        for (int i = 0; i < tokens.size(); i++) {
            if (tokens.get(i).equals("[") && i + 1 < tokens.size() && tokens.get(i + 1).equals("]")) count++;
            if (tokens.get(i).equals("new") && i + 2 < tokens.size()
                    && isIdentifier(tokens.get(i + 1)) && tokens.get(i + 2).equals("[")
                    && !(i + 3 < tokens.size() && tokens.get(i + 3).equals("]"))) count++;
        }
        return count;
    }

    private static int countCArrays(List<String> tokens) {
        int count = 0;
        for (int i = 1; i + 1 < tokens.size(); i++) {
            String name = tokens.get(i);
            if (!isIdentifier(name) || KEYWORDS.contains(name) || !tokens.get(i + 1).equals("[")) continue;
            int prev = i - 1;
            if (tokens.get(prev).equals("*")) prev--;
            if (prev < 0) continue;
            String before = tokens.get(prev);
            boolean primitive = PRIMITIVE_TYPES.contains(before);
            boolean typeName = isIdentifier(before) && !KEYWORDS.contains(before);
            if (primitive || typeName) count++;
        }
        return count;
    }

    /** [recursión directa, recursión de main] por definición detectada. */
    private static int[] countSelfCalls(List<String> tokens) {
        int direct = 0;
        int mainDirect = 0;
        int n = tokens.size();
        for (int i = 0; i + 1 < n; i++) {
            String name = tokens.get(i);
            if (!isIdentifier(name) || KEYWORDS.contains(name) || !tokens.get(i + 1).equals("(")) continue;
            if (i > 0 && tokens.get(i - 1).equals("new")) continue;
            int closeParen = matching(tokens, i + 1, "(", ")");
            if (closeParen < 0) continue;
            int openBrace = openingBraceAfterHeader(tokens, closeParen + 1);
            if (openBrace < 0) continue;
            int closeBrace = matching(tokens, openBrace, "{", "}");
            int end = closeBrace < 0 ? n : closeBrace;
            for (int k = openBrace + 1; k + 1 < end; k++) {
                if (tokens.get(k).equals(name) && tokens.get(k + 1).equals("(")) {
                    if (name.equals("main")) mainDirect++; else direct++;
                }
            }
        }
        return new int[] {direct, mainDirect};
    }

    /** Tras los parámetros: primer {@code {} en ≤16 tokens sin {@code ; = ( ) }} intermedios. */
    private static int openingBraceAfterHeader(List<String> tokens, int from) {
        for (int k = from; k < tokens.size() && k < from + 16; k++) {
            String token = tokens.get(k);
            if (token.equals("{")) return k;
            if (token.equals(";") || token.equals("=") || token.equals("(") || token.equals(")")
                    || token.equals("}")) return -1;
        }
        return -1;
    }

    private static int matching(List<String> tokens, int open, String openToken, String closeToken) {
        int depth = 0;
        for (int i = open; i < tokens.size(); i++) {
            if (tokens.get(i).equals(openToken)) depth++;
            if (tokens.get(i).equals(closeToken)) {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private static boolean bracesBalanced(List<String> tokens) {
        int depth = 0;
        boolean balanced = true;
        for (String token : tokens) {
            if (token.equals("{")) depth++;
            if (token.equals("}")) {
                if (depth == 0) balanced = false; else depth--;
            }
        }
        return balanced && depth == 0;
    }

    private static boolean isIdentifier(String token) {
        if (token.isEmpty() || !Character.isJavaIdentifierStart(token.charAt(0))) return false;
        for (int i = 1; i < token.length(); i++) {
            if (!Character.isJavaIdentifierPart(token.charAt(i))) return false;
        }
        return true;
    }

    // ---------- limpieza y tokenización ----------

    private static String stripCommentsAndLiterals(String code, Language language) {
        int n = code.length();
        var out = new StringBuilder(n);
        boolean nonJava = language != Language.JAVA;
        int i = 0;
        while (i < n) {
            char c = code.charAt(i);
            // Directiva del preprocesador C/C++: solo espacios desde el inicio de línea.
            if (nonJava && c == '#' && onlySpacesSinceNewline(out)) {
                i = skipPreprocessorLine(code, i, out);
                continue;
            }
            if (c == '/' && i + 1 < n && code.charAt(i + 1) == '/') {
                while (i < n && code.charAt(i) != '\n') { out.append(' '); i++; }
                continue;
            }
            if (c == '/' && i + 1 < n && code.charAt(i + 1) == '*') {
                out.append("  ");
                i += 2;
                while (i < n && !(code.charAt(i) == '*' && i + 1 < n && code.charAt(i + 1) == '/')) {
                    out.append(code.charAt(i) == '\n' ? '\n' : ' ');
                    i++;
                }
                if (i < n) { out.append("  "); i += 2; }
                continue;
            }
            if (language == Language.JAVA && code.startsWith("\"\"\"", i)) {
                i = skipDelimited(code, i, out, "\"\"\"");
                continue;
            }
            if (language == Language.CPP) {
                int rawQuote = rawStringQuote(code, i);
                if (rawQuote >= 0) {
                    int openParen = code.indexOf('(', rawQuote + 1);
                    if (openParen >= rawQuote + 1 && openParen - (rawQuote + 1) <= 16
                            && validRawDelimiter(code, rawQuote + 1, openParen)) {
                        String delimiter = code.substring(rawQuote + 1, openParen);
                        String terminator = ")" + delimiter + "\"";
                        int end = code.indexOf(terminator, openParen);
                        int stop = end < 0 ? n : end + terminator.length();
                        appendBlank(code, i, stop, out);
                        i = stop;
                        continue;
                    }
                }
            }
            if (c == '"') {
                i = skipQuoted(code, i, out, '"');
                continue;
            }
            if (c == '\'' && !digitSeparator(code, i)) {
                i = skipQuoted(code, i, out, '\'');
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    /**
     * Índice de la comilla de apertura si en {@code i} empieza un raw string
     * C++ ({@code R"}, {@code u8R"}, {@code uR"}, {@code UR"} o {@code LR"}),
     * o -1. Criterio de borde: la secuencia de prefijo válida no puede ir
     * precedida de un carácter de identificador (sería la cola de un
     * identificador ordinario como {@code varR}, no un prefijo).
     */
    private static int rawStringQuote(String code, int i) {
        int quote;
        if (code.startsWith("u8R\"", i)) {
            quote = i + 3;
        } else if (code.startsWith("uR\"", i) || code.startsWith("UR\"", i) || code.startsWith("LR\"", i)) {
            quote = i + 2;
        } else if (code.charAt(i) == 'R' && i + 1 < code.length() && code.charAt(i + 1) == '"') {
            quote = i + 1;
        } else {
            return -1;
        }
        if (i > 0 && Character.isJavaIdentifierPart(code.charAt(i - 1))) return -1;
        return quote;
    }

    /** Delimitador raw string válido (posible vacío): sin espacios ni {@code " \ ( )} (máx. 16, ya acotado). */
    private static boolean validRawDelimiter(String code, int from, int to) {
        for (int i = from; i < to; i++) {
            char c = code.charAt(i);
            if (Character.isWhitespace(c) || c == '"' || c == '\\' || c == '(' || c == ')') return false;
        }
        return true;
    }

    private static boolean onlySpacesSinceNewline(StringBuilder out) {
        for (int i = out.length() - 1; i >= 0; i--) {
            char c = out.charAt(i);
            if (c == '\n') return true;
            if (c != ' ' && c != '\t' && c != '\r') return false;
        }
        return true;
    }

    private static int skipPreprocessorLine(String code, int from, StringBuilder out) {
        int n = code.length();
        int i = from;
        while (i < n) {
            char c = code.charAt(i);
            if (c == '\n') {
                boolean continues = out.length() > 0 && lastNonInsertedBackslash(code, i);
                out.append('\n');
                i++;
                if (!continues) return i;
                continue;
            }
            out.append(' ');
            i++;
        }
        return i;
    }

    private static boolean lastNonInsertedBackslash(String code, int newline) {
        int i = newline - 1;
        while (i >= 0 && (code.charAt(i) == '\r' || code.charAt(i) == ' ')) i--;
        return i >= 0 && code.charAt(i) == '\\';
    }

    private static int skipQuoted(String code, int from, StringBuilder out, char quote) {
        int n = code.length();
        int i = from;
        out.append(' '); // comilla de apertura
        i++;
        while (i < n) {
            char c = code.charAt(i);
            if (c == '\n') return i; // literal sin cerrar: corte limpio en el salto
            out.append(' ');
            i++;
            if (c == '\\' && i < n && code.charAt(i) != '\n') {
                out.append(' ');
                i++;
            } else if (c == quote) {
                return i;
            }
        }
        return i;
    }

    private static int skipDelimited(String code, int from, StringBuilder out, String delimiter) {
        int end = code.indexOf(delimiter, from + delimiter.length());
        int stop = end < 0 ? code.length() : end + delimiter.length();
        appendBlank(code, from, stop, out);
        return stop;
    }

    private static void appendBlank(String code, int from, int to, StringBuilder out) {
        for (int i = from; i < to; i++) out.append(code.charAt(i) == '\n' ? '\n' : ' ');
    }

    private static boolean digitSeparator(String code, int quote) {
        return quote > 0 && Character.isDigit(code.charAt(quote - 1))
                && quote + 1 < code.length() && Character.isDigit(code.charAt(quote + 1));
    }

    private static List<String> tokenize(String stripped) {
        var tokens = new ArrayList<String>();
        int n = stripped.length();
        int i = 0;
        while (i < n) {
            char c = stripped.charAt(i);
            if (Character.isWhitespace(c)) { i++; continue; }
            if (Character.isJavaIdentifierStart(c)) {
                int j = i + 1;
                while (j < n && Character.isJavaIdentifierPart(stripped.charAt(j))) j++;
                tokens.add(stripped.substring(i, j));
                i = j;
                continue;
            }
            if (Character.isDigit(c)) {
                int j = i + 1;
                while (j < n && (Character.isJavaIdentifierPart(stripped.charAt(j)) || stripped.charAt(j) == '.')) j++;
                tokens.add(stripped.substring(i, j));
                i = j;
                continue;
            }
            if (stripped.startsWith("...", i)) { tokens.add("..."); i += 3; continue; }
            String two = i + 1 < n ? stripped.substring(i, i + 2) : "";
            if (two.equals("::") || two.equals("->") || two.equals("<<") || two.equals(">>")
                    || two.equals("&&") || two.equals("||") || two.equals("==") || two.equals("!=")
                    || two.equals("<=") || two.equals(">=") || two.equals("++") || two.equals("--")
                    || two.equals("+=") || two.equals("-=") || two.equals("*=") || two.equals("/=")
                    || two.equals("%=")) {
                tokens.add(two);
                i += 2;
                continue;
            }
            tokens.add(String.valueOf(c));
            i++;
        }
        return tokens;
    }
}
