import type { Language, Scheme } from './types';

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

export function solutionTemplate(language: Language, scheme: Scheme, fast = false) {
  if (language === 'JAVA') return javaTemplate(scheme, fast);

  const c = language === 'C';
  const repeated = scheme === 'EOF' || scheme === 'SENTINEL';
  const parameter = repeated ? 'int primero' : c ? 'void' : '';
  const read = c ? (name: string) => `scanf("%d", &${name}) == 1` : (name: string) => `std::cin >> ${name}`;
  const flow = {
    GENERIC: '    // Revisa cómo termina la entrada antes de añadir un bucle.\n    resolverCaso();',
    SINGLE: '    resolverCaso();',
    COUNT: `    int casos;
    if (!(${read('casos')})) return 0;
    for (int i = 0; i < casos; ++i) {
        resolverCaso();
    }`,
    EOF: '',
    SENTINEL: '',
  };
  const loop = `    int primero;
    // Ajusta la primera lectura al tipo y formato del enunciado.
    while (${read('primero')}) {
${scheme === 'SENTINEL' ? '        // Comprueba aquí el centinela del enunciado y sal con break.\n' : ''}        resolverCaso(primero);
    }`;
  const setup = c ? '' : '    std::ios::sync_with_stdio(false);\n    std::cin.tie(nullptr);\n\n';

  return `#include <${c ? 'stdio.h' : 'iostream'}>

static void resolverCaso(${parameter}) {
${repeated ? '    // Usa primero como primer dato del caso.\n    (void)primero;\n' : ''}    // Lee ${repeated ? 'el resto del' : 'un'} caso y escribe su respuesta.
}

int main(${c ? 'void' : ''}) {
${setup}${repeated ? loop : flow[scheme]}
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
  const flow = {
    GENERIC: '        // Revisa cómo termina la entrada antes de añadir un bucle.\n        resolverCaso(in);',
    SINGLE: '        resolverCaso(in);',
    COUNT: '        int casos = in.nextInt();\n        for (int i = 0; i < casos; i++) {\n            resolverCaso(in);\n        }',
    EOF: '        while (in.hasNext()) {\n            resolverCaso(in);\n        }',
    SENTINEL: `        while (hayOtroCaso(in)) {
            resolverCaso(in);
        }`,
  }[scheme];
  const sentinel = scheme === 'SENTINEL' ? `
    static boolean hayOtroCaso(${reader} in)${fast ? ' throws Exception' : ''} {
        // Lee el inicio de un caso y comprueba el centinela del enunciado.
        // Conserva cualquier dato que resolverCaso necesite.
        return false;
    }
` : '';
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
    public static void main(String[] args)${fast ? ' throws Exception' : ''} {
        ${reader} in = ${start};
${flow}
    }

    static void resolverCaso(${reader} in)${fast ? ' throws Exception' : ''} {
        // Lee un caso y escribe su respuesta.
    }
${sentinel}${efficient}}
`;
}
