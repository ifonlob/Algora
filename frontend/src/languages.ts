import type { Language, ProblemDetail, Scheme } from './types';

export const defaultLanguage: Language = 'JAVA';
export const languages = {
  JAVA: { label: 'Java', file: 'solution.java' },
  C: { label: 'C', file: 'solution.c' },
  CPP: { label: 'C++', file: 'solution.cpp' },
} as const satisfies Record<Language, { label: string; file: string }>;
export const languageIds = Object.keys(languages) as Language[];

export function isLanguage(value: unknown): value is Language {
  return typeof value === 'string' && Object.hasOwn(languages, value);
}

const schemes: readonly Scheme[] = ['GENERIC', 'COUNT', 'SENTINEL', 'SENTINEL_MULTI', 'EOF', 'SINGLE'];

export function isScheme(value: unknown): value is Scheme {
  return typeof value === 'string' && (schemes as readonly string[]).includes(value);
}

/**
 * Extrae texto plano de forma recursiva (cadenas y números de objetos y
 * arrays), con un presupuesto de caracteres para no recorrer estructuras
 * enormes. Solo se aplica a `reading` y `source` del detalle del problema.
 */
function collectText(value: unknown, out: string[], budget: { left: number }) {
  if (budget.left <= 0) return;
  if (typeof value === 'string') {
    out.push(value);
    budget.left -= value.length;
  } else if (typeof value === 'number' && Number.isFinite(value)) {
    const text = String(value);
    out.push(text);
    budget.left -= text.length;
  } else if (Array.isArray(value)) {
    for (const item of value) collectText(item, out, budget);
  } else if (value !== null && typeof value === 'object') {
    for (const item of Object.values(value)) collectText(item, out, budget);
  }
}

function normalize(text: string) {
  const combiningMarks = new RegExp('[\u0300-\u036f]', 'g');
  return text.normalize('NFD').replace(combiningMarks, '').toLowerCase().replace(/\s+/g, ' ');
}

/**
 * Patrones de ALTA confianza sobre el enunciado ya normalizado (minúsculas,
 * sin acentos, espacios colapsados). Están pensados para frases explícitas de
 * Acepta el Reto en español; ante cualquier duda no deben casar y el resultado
 * es GENERIC (plantilla neutra). Nunca se miran las muestras ni las pruebas:
 * deducir el esquema de los ejemplos sería frágil y podría inducir a error.
 *
 * SENTINEL_MULTI: pareja de valores más una condición de cero explícita en
 * la ventana («0 0», «ambos … 0», «cero y cero», «0 y 0»). «Ambos», «termina»
 * o «centinela» sin un cero no bastan: serían falsos positivos.
 * COUNT: solo frases con marco verbal («el primer valor indica cuántos
 * casos…», «la primera línea contiene el número de casos»); la frase pelada
 * «número de casos» no basta.
 * SENTINEL: una terminación explícita con un cero
 * referido a un valor («termina con un cero», «termina cuando … 0»).
 * EOF: «hasta el fin de la entrada», «hasta EOF» o «sin número previo».
 * SINGLE: solo menciones explícitas a un único caso («un solo caso»).
 * COUNT, SENTINEL y SENTINEL_MULTI pasan por una guarda de negación («no hay número de
 * casos», «sin número de casos previo», «no hay centinela» no disparan);
 * EOF no pasa por ella y puede ganar («sin número previo»).
 */
const sentinelPair = '(0\\s+0|0\\s+y\\s+0|cero\\s+y\\s+cero)';
const sentinelMultiPatterns: RegExp[] = [
  new RegExp(`\\bambos\\s+(son|valen|es|iguales a|a)\\s+(0|cero)\\b`),
  new RegExp(`\\b(termina|finaliza|acaba|detiene)\\b[^.]{0,60}\\bambos\\b[^.]{0,40}\\b(0|cero)\\b`),
  new RegExp(`\\b(termina|finaliza|acaba|detiene|hasta|cuando)\\b[^.]{0,60}\\b${sentinelPair}\\b`),
  new RegExp(`\\b${sentinelPair}\\b[^.]{0,60}\\b(termina|finaliza|acaba|detiene|fin|centinela|indica|marca)\\b`),
  new RegExp(`\\b(dos\\s+(numeros|valores|enteros)|pareja\\s+de\\s+(numeros|valores|enteros)|par\\s+de\\s+(numeros|valores|enteros))\\b[^.]{0,80}\\b${sentinelPair}\\b`),
  new RegExp(`\\b(dos\\s+(numeros|valores|enteros)|pareja\\s+de\\s+(numeros|valores|enteros)|par\\s+de\\s+(numeros|valores|enteros))\\b[^.]{0,80}\\bambos\\s+(son|valen|es|iguales a|a)\\s+(0|cero)\\b`),
  new RegExp(`\\b${sentinelPair}\\b[^.]{0,80}\\b(dos\\s+(numeros|valores|enteros)|pareja|par|ambos)\\b`),
];

const countPatterns: RegExp[] = [
  /\bindica\s+cuantos\s+casos\b/,
  /\bprimer\s+(numero|valor|entero)\b[^.]{0,50}\b(cuantos casos|indica cuantos|numero de casos|cantidad de casos)\b/,
  /\bprimer\s+numero\b[^.]{0,30}\bindica\b[^.]{0,30}\bcasos\b/,
  /\bcuantos\s+casos\s+(hay|contiene|incluye|vienen|se van a procesar|debes procesar)\b/,
  /\b(contiene|incluye|indica|senala|especifica)\b[^.]{0,25}\b(numero|cantidad) de casos\b/,
  /\bprimera\s+linea\b[^.]{0,50}\b(numero|cantidad) de casos\b/,
  /\b(numero|cantidad) de casos\b[^.]{0,40}\b(indica|contiene|senala|especifica)\b/,
];

const sentinelPatterns: RegExp[] = [
  /\bcentinela\s+(es\s+)?(cero|0)\b/,
  /\b(termina|finaliza|acaba|detiene)\s+con\s+(un\s+)?(cero|0)\b/,
  /\b(termina|finaliza|acaba|detiene|para)\s+cuando\b[^.]{0,50}\b(cero|0)\b/,
  /\bhasta\s+que\b[^.]{0,60}\b(un\s+)?(cero|0)\b/,
  /\b(un\s+)?(cero|0)\s+(marca|indica|senala)\s+(el\s+)?fin\b/,
  /\b(un\s+)?(cero|0)\s+(termina|finaliza|detiene)\b/,
  /\bprimer\s+(valor|numero)\b[^.]{0,40}\b0\b[^.]{0,40}\b(termina|detiene|finaliza|para)\b/,
];

const eofPatterns: RegExp[] = [
  /\bhasta\s+(el\s+)?fin\s+de\s+la\s+entrada\b/,
  /\bhasta\s+(el\s+)?final\s+de\s+la\s+entrada\b/,
  /\bhasta\s+eof\b/,
  /\bhasta\s+que\s+(se\s+)?(agote|acabe|termine)\s+la\s+entrada\b/,
  /\bleer\s+hasta\s+agotar\s+la\s+entrada\b/,
  /\bsin\s+(ningun\s+)?numero\s+previo\b/,
  /\bno\s+hay\s+(un\s+)?numero\s+previo\b/,
];

const singlePatterns: RegExp[] = [
  /\bun\s+solo\s+caso\b/,
  /\bunico\s+caso\b/,
  /\bcaso\s+(unico|solo)\b/,
  /\b(solo|solamente)\s+hay\s+un\s+caso\b/,
];

/**
 * ¿Algún patrón casa fuera de una negación inmediata («no hay …», «sin …»,
 * «nunca hay …» en los ~40 caracteres previos dentro de la misma frase)?
 * Una coincidencia negada no cuenta, pero otra posterior en una frase
 * distinta sí puede contar. Se aplica solo a COUNT y SENTINEL.
 */
function hasUnguardedMatch(patterns: RegExp[], text: string): boolean {
  return patterns.some(pattern => {
    const flags = pattern.flags.includes('g') ? pattern.flags : `${pattern.flags}g`;
    const regex = new RegExp(pattern.source, flags);
    let match: RegExpExecArray | null;
    while ((match = regex.exec(text)) !== null) {
      const sentenceStart = Math.max(
        text.lastIndexOf('.', match.index - 1),
        text.lastIndexOf(':', match.index - 1),
        text.lastIndexOf(';', match.index - 1),
      ) + 1;
      const before = text.slice(sentenceStart, match.index).slice(-40);
      if (!/\b(no|sin|nunca)\b[^.;:]{0,40}$/.test(before)) return true;
      if (regex.lastIndex === match.index) regex.lastIndex += 1;
    }
    return false;
  });
}

/**
 * Esquema de entrada con el que elegir la plantilla inicial y la opción
 * «Automática» del selector. Prioridad: elección guardada en la ficha
 * (`study.inputScheme`), esquema revisado del problema si no es GENERIC y,
 * por último, detección conservadora desde el texto del enunciado
 * (`reading` y `source`; nunca desde muestras/pruebas). Sin coincidencia
 * clara devuelve GENERIC. La detección no se persiste por sí sola: solo se
 * guarda en la ficha la elección manual del usuario al aplicar una plantilla.
 */
export function detectScheme(detail: Pick<ProblemDetail, 'problem' | 'study' | 'reading' | 'source'>): Scheme {
  if (isScheme(detail.study?.inputScheme)) return detail.study.inputScheme;
  const scheme = detail.problem?.scheme;
  // El catálogo puede indicar centinela sin especificar su valor (reto 155).
  // Solo la descripción de entrada puede justificar los ceros de la plantilla.
  const input = normalize(detail.reading?.input ?? '');
  const multi = hasUnguardedMatch(sentinelMultiPatterns, input);
  const single = !multi && hasUnguardedMatch(sentinelPatterns, input);
  if (scheme === 'SENTINEL_MULTI') return multi ? scheme : 'GENERIC';
  if (scheme === 'SENTINEL') return single ? scheme : 'GENERIC';
  if (isScheme(scheme) && scheme !== 'GENERIC') return scheme;

  const parts: string[] = [];
  const budget = { left: 20_000 };
  collectText(detail.reading, parts, budget);
  collectText(detail.source, parts, budget);
  const text = normalize(parts.join(' '));
  if (!text) return 'GENERIC';
  if (multi) return 'SENTINEL_MULTI';
  if (hasUnguardedMatch(countPatterns, text)) return 'COUNT';
  if (single) return 'SENTINEL';
  if (eofPatterns.some(pattern => pattern.test(text))) return 'EOF';
  if (singlePatterns.some(pattern => pattern.test(text))) return 'SINGLE';
  return 'GENERIC';
}

export function solutionTemplate(language: Language, scheme: Scheme, fast = false) {
  if (language === 'JAVA') return javaTemplate(scheme, fast);

  const c = language === 'C';
  const readOne = (name: string) => c ? `scanf("%d", &${name}) == 1` : `std::cin >> ${name}`;
  const setup = c ? '' : '    std::ios::sync_with_stdio(false);\n    std::cin.tie(nullptr);\n\n';
  const signature = scheme === 'SENTINEL_MULTI' ? 'int primero, int segundo'
    : scheme === 'SENTINEL' || scheme === 'EOF' ? 'int primero'
    : c ? 'void' : '';
  const bodyUse = scheme === 'SENTINEL_MULTI'
    ? '    // Usa primero y segundo como primer dato del caso.\n    (void)primero;\n    (void)segundo;\n'
    : scheme === 'SENTINEL' || scheme === 'EOF'
      ? '    // Usa primero como primer dato del caso.\n    (void)primero;\n' : '';
  const flow: Record<Scheme, string> = {
    GENERIC: '    // Revisa cómo termina la entrada antes de añadir un bucle.\n    resolverCaso();',
    SINGLE: '    resolverCaso();',
    COUNT: `    int casos;
    if (!(${readOne('casos')})) return 0;
    for (int i = 0; i < casos; ++i) {
        resolverCaso();
    }`,
    EOF: `    int primero;
    // OJO: resolverCaso debe consumir el resto del caso en cada llamada o el bucle no avanzará.
    while (${readOne('primero')}) {
        resolverCaso(primero);
    }`,
    SENTINEL: `    int primero;
    // Ajusta la primera lectura al tipo y formato del enunciado.
    while (${readOne('primero')}) {
        if (primero == 0) break; // Cambia la condición si el centinela del enunciado es otro.
        resolverCaso(primero);
    }`,
    SENTINEL_MULTI: `    int primero, segundo;
    // Ajusta la lectura al tipo y formato del enunciado.
    while (${c ? 'scanf("%d %d", &primero, &segundo) == 2' : 'std::cin >> primero >> segundo'}) {
        if (primero == 0 && segundo == 0) break; // Cambia la condición si el centinela compuesto del enunciado es otro.
        resolverCaso(primero, segundo);
    }`,
  };

  return `#include <${c ? 'stdio.h' : 'iostream'}>

static void resolverCaso(${signature}) {
${bodyUse}    // Lee ${scheme === 'SENTINEL' || scheme === 'EOF' || scheme === 'SENTINEL_MULTI' ? 'el resto del' : 'un'} caso y escribe su respuesta.
}

int main(${c ? 'void' : ''}) {
${setup}${flow[scheme]}
    return 0;
}
`;
}

function javaTemplate(scheme: Scheme, fast: boolean) {
  const reader = fast ? 'Lector' : 'Scanner';
  const imports = fast ? `import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.StringTokenizer;` : 'import java.util.Scanner;';
  const start = fast ? 'new Lector()' : 'new Scanner(System.in, "UTF-8").useLocale(java.util.Locale.US)';
  const throwsClause = fast ? ' throws Exception' : '';
  const repeated = scheme === 'SENTINEL' || scheme === 'SENTINEL_MULTI' || scheme === 'EOF';
  const flow: Record<Scheme, string> = {
    GENERIC: '        // Revisa cómo termina la entrada antes de añadir un bucle.\n        casoDePrueba();',
    SINGLE: '        casoDePrueba();',
    COUNT: '        int numeroCasos = in.nextInt();\n        for (int i = 0; i < numeroCasos; i++) {\n            casoDePrueba();\n        }',
    EOF: '        // OJO: casoDePrueba debe consumir la entrada de cada caso o buclará infinitamente.\n        while (casoDePrueba()) {\n        }',
    SENTINEL: '        while (casoDePrueba()) {\n        }',
    SENTINEL_MULTI: '        while (casoDePrueba()) {\n        }',
  };
  const casoDePrueba = repeated ? `    static boolean casoDePrueba()${throwsClause} {
${scheme === 'SENTINEL' ? `        int valor = in.nextInt();
        if (valor == 0) {
            return false;
        }
        // Usa valor como primer dato del caso.` : scheme === 'SENTINEL_MULTI' ? `        int primero = in.nextInt();
        int segundo = in.nextInt();
        if (primero == 0 && segundo == 0) {
            return false;
        }
        // Usa primero y segundo como primer dato del caso.` : `        if (!in.hasNext()) {
            return false;
        }
        // OJO: este método debe consumir la entrada del caso en cada llamada;
        // si no lo hace, el bucle de main no avanzará y buclará infinitamente.`}
        // Lee un caso y escribe su respuesta.
        return true;
    }
` : `    static void casoDePrueba()${throwsClause} {
        // Lee un caso y escribe su respuesta.
    }
`;
  const efficient = fast ? `
    static class Lector {
        private final BufferedReader lector =
                new BufferedReader(new InputStreamReader(System.in,
                    java.nio.charset.StandardCharsets.UTF_8));
        private StringTokenizer tokens;

        boolean hasNext() throws java.io.IOException {
            while (tokens == null || !tokens.hasMoreTokens()) {
                String linea = lector.readLine();
                if (linea == null) return false;
                tokens = new StringTokenizer(linea);
            }
            return true;
        }

        String next() throws java.io.IOException {
            if (!hasNext()) throw new java.util.NoSuchElementException();
            return tokens.nextToken();
        }

        int nextInt() throws java.io.IOException {
            return Integer.parseInt(next());
        }
    }
` : '';
  return `${imports}

public class solution {
    static ${reader} in;

    public static void main(String[] args)${throwsClause} {
        in = ${start};
${flow[scheme]}
    }

${casoDePrueba}${efficient}}
`;
}
