package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Señales estáticas léxicas {@code señales-v1} (R-606): núcleo puro y
 * determinista, sin ejecución del código analizado. Las propuestas nunca
 * son clasificaciones revisadas: estado siempre «propuesta» y conceptos
 * canónicos de taxonomia-v1 verificados contra {@link Taxonomy}.
 */
class StaticSignalsTest {

    private static int count(StaticSignals.Analysis analysis, String code) {
        return analysis.signals().stream()
                .filter(signal -> signal.code().equals(code))
                .mapToInt(StaticSignals.Signal::count)
                .sum();
    }

    private static boolean present(StaticSignals.Analysis analysis, String code) {
        return count(analysis, code) > 0;
    }

    private static StaticSignals.Analysis analyze(String code, Language language) {
        return StaticSignals.analyze(code, language);
    }

    @Test
    void javaPositiveSignalsFromRealCode() {
        String code = """
                import java.util.*;
                class solution {
                    static int f(int n) {
                        if (n <= 1) return 1;
                        return n * f(n - 1);
                    }
                    public static void main(String[] args) {
                        Scanner sc = new Scanner(System.in);
                        Map<String,Integer> map = new HashMap<>();
                        Set<Integer> set = new HashSet<>();
                        List<Integer> list = new ArrayList<>();
                        int[] a = new int[3];
                        for (int i = 0; i < 3; i++) { list.add(a[i]); }
                        while (sc.hasNext()) { int x = sc.nextInt(); if (x > 0) map.put("k", x); }
                        Arrays.sort(a);
                        System.out.println(list.size());
                    }
                }
                """;
        var analysis = analyze(code, Language.JAVA);
        assertThat(analysis.policyVersion()).isEqualTo("señales-v1");
        assertThat(analysis.language()).isEqualTo(Language.JAVA);
        assertThat(analysis.braceBalanced()).isTrue();
        assertThat(present(analysis, "LOOPS")).isTrue();
        assertThat(count(analysis, "CONDITIONALS")).isGreaterThanOrEqualTo(2);
        assertThat(count(analysis, "CONSOLE_INPUT")).isEqualTo(2); // Scanner: tipo y constructor
        assertThat(count(analysis, "CONSOLE_OUTPUT")).isEqualTo(1); // System.out
        assertThat(count(analysis, "RECURSION")).isEqualTo(1); // f llama a f
        assertThat(count(analysis, "MAIN_RECURSION")).isZero();
        assertThat(present(analysis, "MAP")).isTrue();
        assertThat(present(analysis, "SET")).isTrue();
        assertThat(present(analysis, "LIST")).isTrue();
        assertThat(present(analysis, "ARRAY")).isTrue();
        assertThat(count(analysis, "SORT")).isEqualTo(1); // se reconoce, nunca penaliza
    }

    @Test
    void cPositiveSignalsFromRealCode() {
        String code = """
                #include <stdio.h>
                #include <stdlib.h>
                int f(int n) {
                    if (n <= 1) return 1;
                    return n * f(n - 1);
                }
                int cmp(const void *a, const void *b) { return *(int*)a - *(int*)b; }
                int main(void) {
                    int a[10];
                    int x;
                    scanf("%d", &x);
                    for (int i = 0; i < x; i++) { a[i] = i; }
                    do { x--; } while (x > 3);
                    qsort(a, x, sizeof(int), cmp);
                    printf("%d\\n", f(x));
                    return 0;
                }
                """;
        var analysis = analyze(code, Language.C);
        assertThat(present(analysis, "LOOPS")).isTrue();
        assertThat(count(analysis, "CONDITIONALS")).isEqualTo(1);
        assertThat(count(analysis, "CONSOLE_INPUT")).isEqualTo(1); // scanf(
        assertThat(count(analysis, "CONSOLE_OUTPUT")).isEqualTo(1); // printf(
        assertThat(count(analysis, "RECURSION")).isEqualTo(1);
        assertThat(count(analysis, "ARRAY")).isEqualTo(1); // int a[10]
        assertThat(count(analysis, "SORT")).isEqualTo(1); // qsort(
        // C no tiene colecciones de la biblioteca estándar en este prototipo.
        assertThat(present(analysis, "MAP")).isFalse();
        assertThat(present(analysis, "LIST")).isFalse();
    }

    @Test
    void cppPositiveSignalsFromRealCode() {
        String code = """
                #include <iostream>
                #include <vector>
                #include <unordered_map>
                #include <set>
                #include <algorithm>
                int f(int n) {
                    if (n <= 1) return 1;
                    return n * f(n - 1);
                }
                int main() {
                    std::vector<int> v(3);
                    std::unordered_map<int,int> m;
                    std::set<int> s;
                    int a[4];
                    int x;
                    std::cin >> x;
                    for (int i = 0; i < x; i++) { v[i] = i; a[i] = i; }
                    std::sort(v.begin(), v.end());
                    std::cout << f(x);
                    return 0;
                }
                """;
        var analysis = analyze(code, Language.CPP);
        assertThat(present(analysis, "LOOPS")).isTrue();
        assertThat(count(analysis, "CONSOLE_INPUT")).isEqualTo(1); // std::cin
        assertThat(count(analysis, "CONSOLE_OUTPUT")).isEqualTo(1); // std::cout
        assertThat(count(analysis, "RECURSION")).isEqualTo(1);
        assertThat(count(analysis, "ARRAY")).isEqualTo(1); // int a[4], no v[i]/a[i]
        assertThat(present(analysis, "MAP")).isTrue(); // unordered_map<
        assertThat(present(analysis, "SET")).isTrue(); // set<
        assertThat(present(analysis, "LIST")).isTrue(); // vector<
        assertThat(count(analysis, "SORT")).isEqualTo(1); // std::sort(
    }

    @Test
    void patternsInsideCommentsAndLiteralsDoNotCount() {
        String java = """
                class solution {
                    public static void main(String[] args) {
                        // for while if Scanner System.out HashMap sort f(
                        /* for (int i=0;;) {} while Scanner */
                        String s = "for while if Scanner System.out";
                        char c = 'f';
                        System.out.println(s);
                    }
                }
                """;
        var javaAnalysis = analyze(java, Language.JAVA);
        assertThat(count(javaAnalysis, "LOOPS")).isZero();
        assertThat(count(javaAnalysis, "CONDITIONALS")).isZero();
        assertThat(count(javaAnalysis, "CONSOLE_INPUT")).isZero();
        assertThat(count(javaAnalysis, "CONSOLE_OUTPUT")).isEqualTo(1); // solo el real
        assertThat(present(javaAnalysis, "MAP")).isFalse();
        assertThat(present(javaAnalysis, "SORT")).isFalse();

        String c = """
                #include <stdio.h>
                int main(void) {
                    // scanf printf for while if
                    const char *msg = "scanf( printf( for";
                    printf("%s", msg);
                    return 0;
                }
                """;
        var cAnalysis = analyze(c, Language.C);
        assertThat(count(cAnalysis, "LOOPS")).isZero();
        assertThat(count(cAnalysis, "CONSOLE_INPUT")).isZero();
        assertThat(count(cAnalysis, "CONSOLE_OUTPUT")).isEqualTo(1);

        String cpp = """
                #include <iostream>
                int main() {
                    /* std::cin std::cout for while */
                    const char *msg = "cin cout vector<";
                    std::cout << msg;
                    return 0;
                }
                """;
        var cppAnalysis = analyze(cpp, Language.CPP);
        assertThat(count(cppAnalysis, "CONSOLE_INPUT")).isZero();
        assertThat(count(cppAnalysis, "CONSOLE_OUTPUT")).isEqualTo(1);
        assertThat(present(cppAnalysis, "LIST")).isFalse();
        assertThat(count(cppAnalysis, "LOOPS")).isZero();
    }

    @Test
    void cppRawStringsWithEmptyDelimiterAndEncodingPrefixesAreDiscarded() {
        // Delimitador vacío: el cierre es )" y las comillas internas no terminan el literal.
        var empty = analyze("const char *s = R\"(say \"for\" while)\";", Language.CPP);
        assertThat(count(empty, "LOOPS")).isZero();

        var u8 = analyze("const char *s = u8R\"(for)\";", Language.CPP);
        assertThat(count(u8, "LOOPS")).isZero();

        var u = analyze("const char *s = uR\"delim(for)delim\";", Language.CPP);
        assertThat(count(u, "LOOPS")).isZero();

        var bigU = analyze("const char *s = UR\"(for)\";", Language.CPP);
        assertThat(count(bigU, "LOOPS")).isZero();

        var wide = analyze("const wchar_t *s = LR\"(for)\";", Language.CPP);
        assertThat(count(wide, "LOOPS")).isZero();

        // El descarte termina en el cierre correcto: un bucle real posterior sí cuenta (1).
        var after = analyze("const char *s = R\"(for)\"; for (int i = 0; i < 1; i++) { }", Language.CPP);
        assertThat(count(after, "LOOPS")).isEqualTo(1);
    }

    @Test
    void identifierEndingInRawPrefixIsNotARawString() {
        // varR no es prefijo válido (hay letras de identificador antes de la secuencia):
        // la cadena ordinaria "(a" termina en la segunda comilla y el for siguiente cuenta.
        var analysis = analyze("auto s = varR\"(a\" for )\";", Language.CPP);
        assertThat(count(analysis, "LOOPS")).isEqualTo(1);
    }

    @Test
    void doWhileContributesTwoKeywordHitsAndTernaryIsNotConditional() {
        var loop = analyze("int main(void) { int x = 5; do { x--; } while (x > 3); return x; }", Language.C);
        assertThat(count(loop, "LOOPS")).isEqualTo(2); // do + while, un solo bucle

        var ternary = analyze("class solution { static int f(int x) { return x > 0 ? 1 : 2; } }",
                Language.JAVA);
        assertThat(count(ternary, "CONDITIONALS")).isZero();
    }

    @Test
    void javaTextBlockContentDoesNotCount() {
        String code = "class solution { public static void main(String[] args) {"
                + " String s = \"\"\"\n for while if Scanner \n \"\"\";"
                + " } }";
        var analysis = analyze(code, Language.JAVA);
        assertThat(count(analysis, "LOOPS")).isZero();
        assertThat(count(analysis, "CONDITIONALS")).isZero();
        assertThat(count(analysis, "CONSOLE_INPUT")).isZero();
    }

    @Test
    void mainRecursionIsReportedApartFromRecursion() {
        String java = """
                class solution {
                    public static void main(String[] args) {
                        if (args.length == 0) main(new String[0]);
                    }
                }
                """;
        var analysis = analyze(java, Language.JAVA);
        assertThat(count(analysis, "MAIN_RECURSION")).isEqualTo(1);
        assertThat(count(analysis, "RECURSION")).isZero();

        String c = """
                int main(void) { return main(); }
                """;
        var cAnalysis = analyze(c, Language.C);
        assertThat(count(cAnalysis, "MAIN_RECURSION")).isEqualTo(1);
        assertThat(count(cAnalysis, "RECURSION")).isZero();
    }

    @Test
    void indirectRecursionIsNotClaimed() {
        // Limitación documentada: f→g→f no es autollamada directa.
        String code = """
                int f(int n);
                int g(int n);
                int f(int n) { return g(n); }
                int g(int n) { return f(n); }
                """;
        var analysis = analyze(code, Language.C);
        assertThat(count(analysis, "RECURSION")).isZero();
    }

    @Test
    void proposalsMapToCanonicalConceptsAndAreAlwaysProposals() {
        String code = """
                import java.util.*;
                class solution {
                    static int f(int n) { if (n <= 1) return 1; return f(n - 1); }
                    public static void main(String[] args) {
                        Scanner sc = new Scanner(System.in);
                        Map<String,Integer> m = new HashMap<>();
                        List<Integer> l = new ArrayList<>();
                        int[] a = {1};
                        for (int i = 0; sc.hasNext(); i++) { l.add(a[i]); }
                        Arrays.sort(a);
                        System.out.println(m.size());
                    }
                }
                """;
        var analysis = analyze(code, Language.JAVA);
        assertThat(analysis.proposals()).isNotEmpty();
        for (var proposal : analysis.proposals()) {
            assertThat(proposal.status()).isEqualTo("propuesta");
            assertThat(proposal.status()).isEqualTo(StaticSignals.PROPOSAL_STATUS);
            var concept = Taxonomy.INSTANCE.conceptById(proposal.conceptId());
            assertThat(concept).as("concepto canónico %s", proposal.conceptId()).isPresent();
            assertThat(concept.get().name()).isEqualTo(proposal.conceptName());
            assertThat(proposal.signalCodes()).isNotEmpty();
        }
        assertThat(analysis.proposals()).extracting(StaticSignals.Proposal::conceptId)
                .contains("bucles", "condicionales", "entrada-y-salida", "recursion",
                        "map-y-set", "colecciones", "arrays", "ordenacion");
        // Una propuesta no lleva nivel ni confianza de clasificación revisada:
        // el tipo no expone esos campos (contraste estructural del contrato).
        var fields = java.util.Arrays.stream(StaticSignals.Proposal.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName).toList();
        assertThat(fields).containsExactly("conceptId", "conceptName", "status", "signalCodes");
    }

    @Test
    void noMainUnbalancedOrEmptyCodeDoesNotThrow() {
        var unbalanced = analyze("class solution { void f() { for (int i = 0;;) {", Language.JAVA);
        assertThat(unbalanced.braceBalanced()).isFalse();
        assertThat(count(unbalanced, "LOOPS")).isEqualTo(1); // señal parcial documentada

        var noMain = analyze("int f(int n) { return n; }", Language.C);
        assertThat(noMain.braceBalanced()).isTrue();
        assertThat(count(noMain, "MAIN_RECURSION")).isZero();

        var empty = analyze("", Language.CPP);
        assertThat(empty.signals()).allSatisfy(signal -> assertThat(signal.count()).isZero());
        assertThat(empty.proposals()).isEmpty();

        var nullCode = analyze(null, Language.JAVA);
        assertThat(nullCode.proposals()).isEmpty();
        assertThat(nullCode.signals()).allSatisfy(signal -> assertThat(signal.count()).isZero());
    }

    @Test
    void deterministicAndMonotonicWithFixedSeedSnippets() {
        var random = new Random(60620261211L);
        String[] javaFragments = {
            "if (x > 0) { y++; }",
            "while (x > 9) { x--; }",
            "String s = \"for Scanner\";",
            "// for while if\n",
            "char c = 'w';",
            "y += 2;",
            "/* while */ y = 0;",
        };
        int checked = 0;
        for (int trial = 0; trial < 400; trial++) {
            var body = new StringBuilder("int x = 0; int y = 0;");
            int fragments = 1 + random.nextInt(4);
            for (int i = 0; i < fragments; i++) body.append(' ').append(javaFragments[random.nextInt(javaFragments.length)]);
            String base = "class solution { public static void main(String[] args) { " + body + " } }";
            // Añadir un for real (sin cerrar main todavía) no retira señales previas.
            String extended = "class solution { public static void main(String[] args) { " + body
                    + " for (int i = 0; i < 1; i++) { y++; } } }";
            var first = analyze(base, Language.JAVA);
            var second = analyze(base, Language.JAVA);
            assertThat(first).isEqualTo(second); // determinismo: mismo código ⇒ mismas señales
            var after = analyze(extended, Language.JAVA);
            assertThat(count(after, "LOOPS")).isGreaterThan(count(first, "LOOPS"));
            for (var signal : first.signals()) {
                assertThat(count(after, signal.code()))
                        .as("monotonicidad de %s", signal.code())
                        .isGreaterThanOrEqualTo(signal.count());
            }
            checked++;
        }
        assertThat(checked).isEqualTo(400);
    }

    @Test
    void arrayIndexingDoesNotCountAsArrayDeclarationInC() {
        String code = """
                int main(void) {
                    int a[3];
                    int i = 0;
                    a[i] = 1;
                    int y = a[i];
                    return a[i] + y;
                }
                """;
        var analysis = analyze(code, Language.C);
        assertThat(count(analysis, "ARRAY")).isEqualTo(1); // solo int a[3]
        assertThat(analysis.proposals()).extracting(StaticSignals.Proposal::conceptId)
                .contains("arrays");
    }

    @Test
    void everySignalCarriesItsPatternAndProposalsOnlyFromPresentSignals() {
        var analysis = analyze("int main(void) { return 0; }", Language.C);
        assertThat(analysis.signals()).allSatisfy(signal -> {
            assertThat(signal.code()).isNotBlank();
            assertThat(signal.pattern()).isNotBlank();
            assertThat(signal.present()).isEqualTo(signal.count() > 0);
        });
        assertThat(analysis.proposals()).isEmpty();
        // Las señales del lenguaje están presentes aunque cuenten 0 (presencia/conteo explícitos).
        assertThat(analysis.signals()).extracting(StaticSignals.Signal::code)
                .contains("LOOPS", "CONDITIONALS", "CONSOLE_INPUT", "CONSOLE_OUTPUT",
                        "RECURSION", "MAIN_RECURSION", "ARRAY", "SORT");
    }
}
