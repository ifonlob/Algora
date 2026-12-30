import { expect, test } from '@playwright/test';
import type { Page, Route } from '@playwright/test';
import { detectScheme, solutionTemplate } from '../src/languages';
import type { ProblemDetail, Scheme } from '../src/types';

// Sistema de plantillas: detección conservadora del esquema de entrada y
// aplicación inicial solo sin trabajo previo. Los dobles son SOLO HTTP
// (page.route); no acreditan backend ni compilación real (puerta integral).

const problemId = 595;
const generation = 'gen-templates-1';
const countText = 'La primera línea contiene el número de casos. Cada caso ocupa una línea.';

function detailWith(inputText: string | null, overrides: {
  studyScheme?: Scheme | null; problemScheme?: Scheme; withSamples?: boolean;
} = {}): ProblemDetail {
  return {
    problem: { scheme: overrides.problemScheme ?? 'GENERIC' },
    study: { inputScheme: overrides.studyScheme ?? null },
    reading: inputText === null ? null : { summary: 'Resumen', input: inputText, output: 'Salida' },
    source: null,
    // Las muestras sugieren COUNT a propósito: la detección nunca debe deducir de ellas.
    tests: overrides.withSamples ? [{ stdin: '3\n10\n20\n30\n', expected: 'x\n' }] : [],
  } as unknown as ProblemDetail;
}

test.describe('detección de esquemas', () => {
  test('el esquema de catálogo no basta para suponer el valor de parada (155 y 217)', () => {
    const unknown = detailWith('Dos enteros por caso para las coordenadas de la esquina superior derecha. Consulta la condición de parada exacta en el original.', { problemScheme: 'SENTINEL' });
    expect(detectScheme(unknown)).toBe('GENERIC');
    expect(detectScheme(detailWith('Un número por línea, de hasta 1000. El cero termina la entrada.', { problemScheme: 'SENTINEL' }))).toBe('SENTINEL');
    expect(detectScheme(detailWith(null, { problemScheme: 'SENTINEL_MULTI' }))).toBe('GENERIC');
    expect(detectScheme(detailWith('El centinela es -1.'))).toBe('GENERIC');
  });

  test('frases claras de cada esquema', () => {
    expect(detectScheme(detailWith('El primer número indica cuántos casos hay.'))).toBe('COUNT');
    expect(detectScheme(detailWith(countText))).toBe('COUNT');
    expect(detectScheme(detailWith('Se procesarán parejas de números. El proceso termina cuando ambos son 0.'))).toBe('SENTINEL_MULTI');
    expect(detectScheme(detailWith('La entrada consta de dos números por caso y ambos a cero indican el fin; termina con 0 0'))).toBe('SENTINEL_MULTI');
    expect(detectScheme(detailWith('Se procesan parejas de números; el proceso termina con cero y cero.'))).toBe('SENTINEL_MULTI');
    expect(detectScheme(detailWith('Se procesan parejas de números; el proceso termina con 0 y 0.'))).toBe('SENTINEL_MULTI');
    expect(detectScheme(detailWith('La entrada termina con un cero.'))).toBe('SENTINEL');
    expect(detectScheme(detailWith('Un valor centinela 0 marca el fin de los casos.'))).toBe('SENTINEL');
    expect(detectScheme(detailWith('Se leerán casos hasta el fin de la entrada.'))).toBe('EOF');
    expect(detectScheme(detailWith('Sin número previo, se leerán valores hasta EOF.'))).toBe('EOF');
    expect(detectScheme(detailWith('Hay un solo caso de prueba.'))).toBe('SINGLE');
    expect(detectScheme(detailWith('Es el único caso del problema.'))).toBe('SINGLE');
  });

  test('ante la duda devuelve GENERIC y nunca deduce de las muestras', () => {
    expect(detectScheme(detailWith('Escribe un número y muestra el doble.'))).toBe('GENERIC');
    expect(detectScheme(detailWith('La entrada contiene varios valores separados por espacios.'))).toBe('GENERIC');
    expect(detectScheme(detailWith('Imprime el valor si termina en cero.'))).toBe('GENERIC');
    expect(detectScheme(detailWith('Un solo número puede ser grande.'))).toBe('GENERIC');
    // «Ambos»/«termina» sin un cero explícito no son SENTINEL_MULTI.
    expect(detectScheme(detailWith('La entrada consta de dos números enteros, ambos positivos; el programa termina al leerlos.'))).toBe('GENERIC');
    expect(detectScheme(detailWith(null, { withSamples: true }))).toBe('GENERIC');
    expect(detectScheme(detailWith('Resuelve el problema descrito.', { withSamples: true }))).toBe('GENERIC');
  });

  test('las negaciones no disparan COUNT ni SENTINEL; puede ganar EOF', () => {
    expect(detectScheme(detailWith('No hay número de casos previo: se leerán valores hasta el fin de la entrada.'))).toBe('EOF');
    expect(detectScheme(detailWith('No hay centinela: se lee hasta EOF.'))).toBe('EOF');
    expect(detectScheme(detailWith('No hay número de casos: se lee hasta EOF.'))).toBe('EOF');
    expect(detectScheme(detailWith('Sin número de casos previo, se leerán valores hasta el fin de la entrada.'))).toBe('EOF');
    // «Ambos mayores/distintos de cero» describe positividad, no un centinela.
    expect(detectScheme(detailWith('La entrada son dos números enteros, ambos mayores que cero, y el programa termina al leerlos.'))).toBe('GENERIC');
    expect(detectScheme(detailWith('No termina con 0 0: se lee hasta el fin de la entrada.'))).toBe('EOF');
  });

  test('prioridad: ficha, luego esquema revisado, luego texto', () => {
    expect(detectScheme(detailWith(countText, { studyScheme: 'EOF' }))).toBe('EOF');
    expect(detectScheme(detailWith('La entrada termina con un cero.', { problemScheme: 'COUNT' }))).toBe('COUNT');
    expect(detectScheme(detailWith(countText, { problemScheme: 'GENERIC' }))).toBe('COUNT');
  });

  test('plantillas Java con la estructura casoDePrueba', () => {
    const count = solutionTemplate('JAVA', 'COUNT');
    expect(count).toContain('static Scanner in;');
    expect(count).toContain('in = new Scanner(System.in, "UTF-8")');
    expect(count).toContain('static void casoDePrueba()');
    expect(count).toContain('int numeroCasos = in.nextInt();');
    expect(count).not.toContain('resolverCaso');
    expect(count).not.toContain('hayOtroCaso');

    const sentinel = solutionTemplate('JAVA', 'SENTINEL');
    expect(sentinel).toContain('static boolean casoDePrueba()');
    expect(sentinel).toContain('if (valor == 0)');
    expect(sentinel).toContain('return false;');
    expect(sentinel).not.toContain('hayOtroCaso');

    const multi = solutionTemplate('JAVA', 'SENTINEL_MULTI');
    expect(multi).toContain('static boolean casoDePrueba()');
    expect(multi).toContain('int primero = in.nextInt();');
    expect(multi).toContain('int segundo = in.nextInt();');
    expect(multi).toContain('if (primero == 0 && segundo == 0)');

    const eof = solutionTemplate('JAVA', 'EOF');
    expect(eof).toContain('static boolean casoDePrueba()');
    expect(eof).toContain('if (!in.hasNext())');
    expect(eof).toContain('buclará infinitamente');

    const single = solutionTemplate('JAVA', 'SINGLE');
    expect(single).toContain('static void casoDePrueba() {');
    expect(single).toContain('casoDePrueba();');
    expect(single).not.toContain('while');

    const generic = solutionTemplate('JAVA', 'GENERIC');
    expect(generic).toContain('Revisa cómo termina la entrada antes de añadir un bucle.');
    expect(generic).not.toContain('while');
    expect(generic).not.toContain('nextInt()');

    const fast = solutionTemplate('JAVA', 'SENTINEL', true);
    expect(fast).toContain('static Lector in;');
    expect(fast).toContain('static boolean casoDePrueba() throws Exception');
    expect(fast).toContain('in = new Lector();');
  });

  test('plantillas C y C++ consumen la entrada en EOF y centinelas', () => {
    const cSentinel = solutionTemplate('C', 'SENTINEL');
    expect(cSentinel).toContain('while (scanf("%d", &primero) == 1)');
    expect(cSentinel).toContain('if (primero == 0) break;');

    const cMulti = solutionTemplate('C', 'SENTINEL_MULTI');
    expect(cMulti).toContain('scanf("%d %d", &primero, &segundo) == 2');
    expect(cMulti).toContain('if (primero == 0 && segundo == 0) break;');
    expect(cMulti).toContain('resolverCaso(primero, segundo)');

    const cppMulti = solutionTemplate('CPP', 'SENTINEL_MULTI');
    expect(cppMulti).toContain('std::cin >> primero >> segundo');
    expect(cppMulti).toContain('if (primero == 0 && segundo == 0) break;');

    const cppEof = solutionTemplate('CPP', 'EOF');
    expect(cppEof).toContain('while (std::cin >> primero)');
    expect(cppEof).toContain('debe consumir el resto del caso');
  });
});

// ---------- Dobles HTTP para el editor ----------

interface DraftStub { version: string | null; code: string | null; updatedAt: string | null; language: string }

interface MockState {
  drafts: Record<string, DraftStub>;
  study: Record<string, unknown>;
  activeSession: unknown;
  revisions: Array<Record<string, unknown>>;
  studyPuts: Array<Record<string, unknown>>;
  draftPuts: Array<Record<string, unknown>>;
}

function noDraft(language: string): DraftStub {
  return { version: null, code: null, updatedAt: null, language };
}

function makeState(overrides: Partial<MockState> = {}): MockState {
  return {
    drafts: { JAVA: noDraft('JAVA'), C: noDraft('C'), CPP: noDraft('CPP') },
    study: {
      version: 'v1', work: 'NEW', favorite: false, notes: 'notas-intactas', personalLevel: null,
      reviewAt: null, inputScheme: null, classification: null, privateStatement: '',
    },
    activeSession: null,
    revisions: [],
    studyPuts: [],
    draftPuts: [],
    ...overrides,
  };
}

function reviewSession(id: string) {
  return {
    id, problemId, goal: 'Repaso de prueba', minutes: 20, review: true,
    reflection: null, autonomous: null, startedAt: '2026-12-15T10:00:00Z', finishedAt: null, revisionId: null,
  };
}

function detailStub(state: MockState) {
  return {
    problem: {
      id: problemId, title: 'Reto de plantillas', volume: 1, url: 'https://aceptaelreto.com/problems/595/',
      state: 'IMPORTED', starter: false, hasSample: true, concepts: [], classification: null,
      classificationSource: null, provisional: false, needsReview: false, scheme: 'GENERIC',
      favorite: false, work: 'NEW', reviewDue: false, stats: null,
    },
    source: null,
    reading: { summary: 'Resumen del reto.', input: countText, output: 'Una línea por caso.' },
    topicSource: null, sourceVersion: 'v-stub', checkedAt: null,
    drafts: state.drafts,
    study: state.study,
    tests: [{
      id: 'test-1', origin: 'PUBLIC', name: 'Muestra', stdin: '2\n306\n12\n', expected: '3\n0\n',
      sourceVersion: 'v-stub', validation: null, validatedFor: null, createdAt: '2026-12-15T10:00:00Z',
    }],
  };
}

async function installMocks(page: Page, state: MockState) {
  const fulfill = (route: Route, body: unknown, status = 200) => route.fulfill({
    status, contentType: 'application/json', body: JSON.stringify(body),
  });
  await page.route('**/api/v1/**', async route => {
    const request = route.request();
    const url = new URL(request.url());
    const path = url.pathname.replace('/api/v1', '');
    const method = request.method();
    try {
      if (path === '/workspace') return fulfill(route, {
        generation, preferencesVersion: 'pref-v1',
        preferences: { goal: '', minutes: 30, concepts: [], intervals: [1, 3, 7], allowAi: false, dismissed: [] },
        skills: [],
      });
      if (path === '/services') return fulfill(route, {
        runner: { available: false, profiles: {}, message: null },
        ai: { configured: false, provider: '', model: '', destination: null, local: true, version: 'v0', temporary: false, serverDestination: null },
      });
      if (path === '/imports/latest') return fulfill(route, null);
      if (path === '/dashboard') return fulfill(route, {
        resume: null, reviews: [], suggestions: [], skills: [], observations: [],
        active: state.activeSession,
        week: { executions: 0, hints: 0, reflections: 0, reviews: 0, corrections: 0 },
        recommenderPolicy: 'hibrido-v2', fallbackFamilies: [], decisionId: null,
      });
      if (path === '/learning/experiment/dashboard/main') return fulfill(route, {
        resume: null, reviews: [], suggestions: [], skills: [], observations: [], active: null,
        week: { executions: 0, hints: 0, reflections: 0, reviews: 0, corrections: 0 },
        recommenderPolicy: 'hibrido-v2', fallbackFamilies: [], decisionId: null,
      });
      if (path === '/sessions' && method === 'GET') return fulfill(route, []);
      if (path === `/problems/${problemId}`) return fulfill(route, detailStub(state));
      if (path === `/problems/${problemId}/runs`) return fulfill(route, []);
      if (path === `/problems/${problemId}/official`) return fulfill(route, []);
      if (path === `/problems/${problemId}/draft`) {
        const language = url.searchParams.get('language') ?? 'JAVA';
        if (method === 'PUT') {
          const payload = request.postDataJSON() as Record<string, unknown>;
          state.draftPuts.push(payload);
          const saved: DraftStub = {
            version: `v-${state.draftPuts.length}`, code: String(payload.code ?? ''),
            updatedAt: null, language: String(payload.language ?? language),
          };
          state.drafts[saved.language] = saved;
          return fulfill(route, saved);
        }
        return fulfill(route, state.drafts[language] ?? noDraft(language));
      }
      if (path === `/problems/${problemId}/revisions`) {
        if (method === 'POST') {
          const payload = request.postDataJSON() as Record<string, unknown>;
          state.revisions.push(payload);
          return fulfill(route, {
            id: 'eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee', code: payload.code ?? null,
            name: payload.name ?? '', kind: 'MANUAL', restoredFrom: null,
            createdAt: '2026-12-15T10:00:00Z', language: payload.language ?? 'JAVA',
          }, 201);
        }
        return fulfill(route, []);
      }
      if (path === `/problems/${problemId}/study` && method === 'PUT') {
        const payload = request.postDataJSON() as Record<string, unknown>;
        state.studyPuts.push(payload);
        state.study = { ...state.study, ...payload };
        return fulfill(route, state.study);
      }
      return fulfill(route, { detail: `Sin doble HTTP para ${method} ${path}`, code: 'sin_doble' }, 404);
    } catch {
      return fulfill(route, { detail: 'Doble HTTP defectuoso.', code: 'doble_defectuoso' }, 500);
    }
  });
}

test('sin borrador: se aplica la plantilla detectada (COUNT) y la automática la muestra', async ({ page }) => {
  const state = makeState();
  await installMocks(page, state);

  await page.goto(`/#/reto/${problemId}`);
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  await expect(editor).toBeVisible();
  await expect(editor).toContainText('static void casoDePrueba()');
  await expect(editor).toContainText('int numeroCasos = in.nextInt();');
  await expect(editor).toContainText('for (int i = 0; i < numeroCasos; i++)');

  await page.getByText('Plantillas', { exact: true }).click();
  const schemeSelect = page.locator('.editor-foot').getByRole('combobox', { name: 'Esquema' });
  await expect(schemeSelect).toHaveValue('');
  await expect(schemeSelect.locator('option:checked')).toHaveText('Automática · Número de casos');
  await expect(page.locator('.editor-foot').getByText(/Automática: Número de casos/)).toBeVisible();
});

test('595: elegir EOF y activar lector rápido cambia directamente la plantilla sin trabajo', async ({ page }) => {
  const state = makeState();
  await installMocks(page, state);
  const dialogs: string[] = [];
  page.on('dialog', dialog => { dialogs.push(dialog.message()); void dialog.dismiss(); });
  await page.goto(`/#/reto/${problemId}`);
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  await expect(editor).toContainText('int numeroCasos = in.nextInt();');
  await page.getByText('Plantillas', { exact: true }).click();
  const scheme = page.getByRole('combobox', { name: 'Esquema' });
  await scheme.selectOption('EOF');
  await expect(editor).toContainText('if (!in.hasNext())');
  await page.getByRole('checkbox', { name: /BufferedReader/ }).check();
  await expect(editor).toContainText('static Lector in;');
  await expect(editor).toContainText('if (!in.hasNext())');
  expect(dialogs).toEqual([]);
  expect(state.revisions).toHaveLength(0);
  expect(state.studyPuts).toHaveLength(1);
  const language = page.getByRole('combobox', { name: 'Lenguaje' });
  await language.selectOption('C');
  await expect(scheme).toHaveValue('');
  await language.selectOption('JAVA');
  await expect(scheme).toHaveValue('EOF');
  await expect(editor).toContainText('static Lector in;');
});

test('el teclado conserva el foco al aplicar; un fallo de revisión protege el trabajo y la ficha', async ({ page }) => {
  const state = makeState();
  await installMocks(page, state);
  await page.route(`**/problems/${problemId}/revisions`, route =>
    route.fulfill({ status: 503, json: { detail: 'No se pudo guardar la revisión previa.' } }));
  await page.goto(`/#/reto/${problemId}`);
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  await expect(editor).toContainText('int numeroCasos = in.nextInt();');
  await page.getByText('Plantillas', { exact: true }).click();
  const scheme = page.getByRole('combobox', { name: 'Esquema' });
  await scheme.press('End');
  await expect.poll(() => state.studyPuts).toHaveLength(1);
  await expect(scheme).toBeEnabled();
  await expect(scheme).toBeFocused();
  await editor.fill('// pendiente');
  await expect(editor).toContainText('// pendiente');
  await scheme.press('Home');
  const dlg = page.getByRole('dialog');
  await expect(dlg).toBeVisible();
  await dlg.getByRole('button', { name: 'Aplicar plantilla' }).click();
  await expect(page.getByText('No se pudo guardar la revisión previa.')).toBeVisible();
  await expect(editor).toContainText('// pendiente');
  await expect(scheme).toHaveValue(String(state.studyPuts[0].inputScheme));
  expect(state.studyPuts).toHaveLength(1);
  await expect.poll(() => state.drafts.JAVA.code).toBe('// pendiente');
});

test('con borrador "" guardado en el servidor NO se aplica la plantilla sin confirmación y revisión', async ({ page }) => {
  const state = makeState({
    drafts: {
      JAVA: { version: 'v-java-vacio', code: '', updatedAt: null, language: 'JAVA' },
      C: noDraft('C'), CPP: noDraft('CPP'),
    },
  });
  await installMocks(page, state);

  await page.goto(`/#/reto/${problemId}`);
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  await expect(editor).toBeVisible();
  await expect.poll(async () => (await editor.textContent())?.trim()).toBe('');
  const dialogs: string[] = [];
  page.on('dialog', dialog => { dialogs.push(dialog.message()); void dialog.dismiss(); });
  await page.getByText('Plantillas', { exact: true }).click();
  await page.getByRole('combobox', { name: 'Esquema' }).selectOption('EOF');
  const dlg = page.getByRole('dialog');
  await expect(dlg).toBeVisible();
  await dlg.getByRole('button', { name: 'Aplicar plantilla' }).click();
  await expect(editor).toContainText('if (!in.hasNext())');
  expect(dialogs).toEqual([]);
  expect(state.revisions).toEqual([{ name: 'Antes de aplicar plantilla', code: '', language: 'JAVA' }]);
});

test('con borrador con código manda el borrador guardado', async ({ page }) => {
  const state = makeState({
    drafts: {
      JAVA: { version: 'v-java-1', code: '// MI TRABAJO GUARDADO\npublic class solution {}', updatedAt: null, language: 'JAVA' },
      C: noDraft('C'), CPP: noDraft('CPP'),
    },
  });
  await installMocks(page, state);

  await page.goto(`/#/reto/${problemId}`);
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  await expect(editor).toContainText('// MI TRABAJO GUARDADO');
  await expect(editor).not.toContainText('int numeroCasos = in.nextInt();');
});

test('aplicar manualmente otra plantilla pide confirmación, guarda revisión previa y persiste la elección', async ({ page }) => {
  const state = makeState({
    drafts: {
      JAVA: { version: 'v-java-1', code: '// MI CODIGO PREVIO', updatedAt: null, language: 'JAVA' },
      C: noDraft('C'), CPP: noDraft('CPP'),
    },
  });
  await installMocks(page, state);
  const dialogs: string[] = [];
  page.on('dialog', dialog => { dialogs.push(dialog.message()); void dialog.dismiss(); });

  await page.goto(`/#/reto/${problemId}`);
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  await expect(editor).toContainText('// MI CODIGO PREVIO');

  await page.getByText('Plantillas', { exact: true }).click();
  await page.locator('.editor-foot').getByRole('combobox', { name: 'Esquema' }).selectOption('SENTINEL_MULTI');

  const dlg = page.getByRole('dialog');
  await expect(dlg).toBeVisible();
  await expect(dlg).toContainText('Se sustituirá el contenido del editor de este lenguaje; antes se guardará una revisión con tu código actual.');
  await dlg.getByRole('button', { name: 'Aplicar plantilla' }).click();
  expect(dialogs).toEqual([]);
  await expect.poll(() => state.revisions).toHaveLength(1);
  expect(state.revisions[0]).toMatchObject({
    name: 'Antes de aplicar plantilla', code: '// MI CODIGO PREVIO', language: 'JAVA',
  });
  await expect.poll(() => state.studyPuts).toHaveLength(1);
  expect(state.studyPuts[0]).toMatchObject({ inputScheme: 'SENTINEL_MULTI', notes: 'notas-intactas', version: 'v1' });
  await expect(editor).toContainText('static boolean casoDePrueba()');
  await expect(editor).toContainText('if (primero == 0 && segundo == 0)');
});

test('cancelar la confirmación conserva el código y no guarda revisión ni ficha', async ({ page }) => {
  const state = makeState({
    drafts: {
      JAVA: { version: 'v-java-1', code: '// MI CODIGO PREVIO', updatedAt: null, language: 'JAVA' },
      C: noDraft('C'), CPP: noDraft('CPP'),
    },
  });
  await installMocks(page, state);
  const dialogs: string[] = [];
  page.on('dialog', dialog => { dialogs.push(dialog.message()); void dialog.dismiss(); });

  await page.goto(`/#/reto/${problemId}`);
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  await expect(editor).toContainText('// MI CODIGO PREVIO');

  await page.getByText('Plantillas', { exact: true }).click();
  await page.locator('.editor-foot').getByRole('combobox', { name: 'Esquema' }).selectOption('SENTINEL');
  const dlg = page.getByRole('dialog');
  await expect(dlg).toBeVisible();
  await dlg.getByRole('button', { name: 'Cancelar' }).click();
  await expect(dlg).toHaveCount(0);
  expect(dialogs).toEqual([]);
  await expect(page.getByRole('combobox', { name: 'Esquema' })).toHaveValue('');

  await expect(page.getByText('Plantilla aplicada. Revisa el formato de entrada antes de resolver el caso.')).toHaveCount(0);
  await expect(editor).toContainText('// MI CODIGO PREVIO');
  expect(state.revisions).toHaveLength(0);
  expect(state.studyPuts).toHaveLength(0);
});

test('en repaso aplicar una plantilla solo edita el respaldo local: sin revisión ni ficha', async ({ page }) => {
  const sessionA = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa';
  const state = makeState({ activeSession: reviewSession(sessionA) });
  await installMocks(page, state);
  const dialogs: string[] = [];
  page.on('dialog', dialog => { dialogs.push(dialog.message()); void dialog.dismiss(); });

  await page.goto(`/#/reto/${problemId}?repaso=1`);
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  await expect(editor).toContainText('int numeroCasos = in.nextInt();');
  await editor.fill('// CODIGO PREVIO DEL REPASO');

  await page.getByText('Plantillas', { exact: true }).click();
  await page.locator('.editor-foot').getByRole('combobox', { name: 'Esquema' }).selectOption('SENTINEL_MULTI');

  const dlg = page.getByRole('dialog');
  await expect(dlg).toBeVisible();
  await expect(dlg).toContainText(
    'Se sustituirá el contenido del editor de este lenguaje en este repaso; '
    + 'no se guardará una revisión en tu historial y tu código actual solo quedará '
    + 'en el respaldo local de esta sesión.',
  );
  await dlg.getByRole('button', { name: 'Aplicar plantilla' }).click();
  expect(dialogs).toEqual([]);
  await expect(editor).toContainText('static boolean casoDePrueba()');
  await expect(editor).toContainText('if (primero == 0 && segundo == 0)');
  await page.reload();
  await expect(editor).toContainText('if (primero == 0 && segundo == 0)');
  await page.getByText('Plantillas', { exact: true }).click();
  await page.getByRole('button', { name: /Recuperar código anterior/ }).click();
  await expect(dlg).toBeVisible();
  await dlg.getByRole('button', { name: 'Recuperar código' }).click();
  await expect(dlg).toHaveCount(0);
  await expect(editor).toContainText('// CODIGO PREVIO DEL REPASO');
  expect(state.revisions).toHaveLength(0);
  expect(state.studyPuts).toHaveLength(0);
  expect(state.draftPuts).toHaveLength(0);
});

test('sin espacio para otra copia en repaso, se conserva el respaldo original', async ({ page }) => {
  const state = makeState({ activeSession: reviewSession('aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa') });
  await installMocks(page, state);
  await page.goto(`/#/reto/${problemId}?repaso=1`);
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  await expect(editor).toContainText('int numeroCasos = in.nextInt();');
  await editor.fill('// trabajo sin copia adicional');
  await expect(page.getByText('Guardado en navegador', { exact: true })).toBeVisible();
  await page.evaluate(() => {
    const write = Storage.prototype.setItem;
    Storage.prototype.setItem = function (key, value) {
      if (key.startsWith('retolab:draft:')) throw new DOMException('Sin espacio', 'QuotaExceededError');
      write.call(this, key, value);
    };
  });
  await page.getByText('Plantillas', { exact: true }).click();
  await page.getByRole('combobox', { name: 'Esquema' }).selectOption('EOF');
  const dlg = page.getByRole('dialog');
  await expect(dlg).toBeVisible();
  await dlg.getByRole('button', { name: 'Aplicar plantilla' }).click();
  await expect(page.getByText(/No se pudo respaldar el código anterior del repaso/)).toBeVisible();
  await expect(editor).toContainText('// trabajo sin copia adicional');
  await page.reload();
  await expect(editor).toContainText('// trabajo sin copia adicional');
  expect(state.revisions).toHaveLength(0);
  expect(state.studyPuts).toHaveLength(0);
  expect(state.draftPuts).toHaveLength(0);
});

test('un repaso nuevo no hereda la plantilla ni el código del anterior', async ({ page }) => {
  const sessionA = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa';
  const sessionB = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb';
  const state = makeState({
    activeSession: reviewSession(sessionA),
    drafts: {
      JAVA: { version: 'v-java-1', code: '// BORRADOR NORMAL OCULTO', updatedAt: null, language: 'JAVA' },
      C: noDraft('C'), CPP: noDraft('CPP'),
    },
  });
  await installMocks(page, state);

  await page.goto(`/#/reto/${problemId}?repaso=1`);
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  await expect(editor).toContainText('int numeroCasos = in.nextInt();');
  await editor.fill('// CODIGO DE LA SESION A');
  await expect(editor).toContainText('// CODIGO DE LA SESION A');

  state.activeSession = reviewSession(sessionB);
  await page.reload();
  await expect(editor).toContainText('int numeroCasos = in.nextInt();');
  await expect(editor).not.toContainText('CODIGO DE LA SESION A');
});

test('cambiar de lenguaje conserva el borrador de cada lenguaje', async ({ page }) => {
  const state = makeState();
  await installMocks(page, state);

  await page.goto(`/#/reto/${problemId}`);
  const language = page.getByRole('combobox', { name: 'Lenguaje' });
  const java = page.getByRole('textbox', { name: 'Código Java' });
  await expect(java).toContainText('int numeroCasos = in.nextInt();');
  await java.fill('// JAVA EDITADO');

  await language.selectOption('C');
  const c = page.getByRole('textbox', { name: 'Código C', exact: true });
  await expect(c).toContainText('#include <stdio.h>');
  await expect(c).toContainText('scanf("%d", &casos) == 1');
  await c.fill('#include <stdio.h>\n// C EDITADO');

  await language.selectOption('JAVA');
  await expect(page.getByRole('textbox', { name: 'Código Java' })).toContainText('// JAVA EDITADO');

  await language.selectOption('C');
  await expect(page.getByRole('textbox', { name: 'Código C', exact: true })).toContainText('// C EDITADO');
});
