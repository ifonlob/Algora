import { expect, test } from '@playwright/test';
import type { Page, Route } from '@playwright/test';

// Fases A/C/D de docs/AUDITORIA-ASTRA.md sobre la app construida, con dobles
// SOLO en la frontera HTTP (page.route). No acreditan persistencia backend:
// la verificación integral con PostgreSQL real corresponde al orquestador.

const generation = 'gen-astra-1';
const problemId = 595;
const reviewSession1 = '11111111-1111-4111-8111-111111111111';
const reviewSession2 = '22222222-2222-4222-8222-222222222222';
const practiceSession = '33333333-3333-4333-8333-333333333333';
const revisionA = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa';
const revisionB = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb';

function sessionStub(id: string, review: boolean) {
  return {
    id, problemId, goal: 'Objetivo de prueba', minutes: 30, review,
    reflection: null, autonomous: null, startedAt: '2026-12-15T10:00:00Z', finishedAt: null, revisionId: null,
  };
}

function dashboardStub(active: unknown) {
  return {
    resume: null, reviews: [], suggestions: [], skills: [], observations: [], active,
    week: { executions: 0, hints: 0, reflections: 0, reviews: 0, corrections: 0 },
    recommenderPolicy: 'hibrido-v2', fallbackFamilies: [], decisionId: null,
  };
}

function workspaceStub(gen = generation) {
  return {
    generation: gen, preferencesVersion: 'pref-v1',
    preferences: {
      goal: '', minutes: 30, concepts: [], intervals: [1, 3, 7], allowAi: false, dismissed: [], recommender: 'hibrido-v2',
    },
    skills: [],
  };
}

function problemDetailStub() {
  const draft = (language: string, code: string) => ({ version: `v-${language}`, code, updatedAt: null, language });
  return {
    problem: {
      id: problemId, title: 'Reto de prueba', volume: 1, url: 'https://aceptaelreto.com/problems/595/',
      state: 'IMPORTED', starter: false, hasSample: true, concepts: [], classification: null,
      classificationSource: null, provisional: false, needsReview: false, scheme: 'GENERIC',
      favorite: false, work: 'ACTIVE', reviewDue: false, stats: null,
    },
    source: null, reading: null, topicSource: null, sourceVersion: 'v-stub', checkedAt: null,
    drafts: {
      JAVA: draft('JAVA', '// borrador normal JAVA'),
      C: draft('C', '// borrador normal C'),
      CPP: draft('CPP', '// borrador normal CPP'),
    },
    study: {
      version: 'v1', work: 'ACTIVE', favorite: false, notes: '', personalLevel: null, reviewAt: null,
      inputScheme: null, classification: null, privateStatement: '',
    },
    tests: [{
      id: 'test-1', origin: 'PUBLIC', name: 'Muestra', stdin: '1\n', expected: '1\n', sourceVersion: 'v-stub',
      validation: null, validatedFor: null, createdAt: '2026-12-15T10:00:00Z',
    }],
  };
}

interface OfficialPayload { revisionId: string; verdict: string; date: string; reference: string; clientOperationId?: string; sessionId?: string }
type CloseScenario = 'REPLAY' | 'CLOSED' | 'PAUSED' | 'wrong-session';

async function installMocks(page: Page, state: {
  active: ReturnType<typeof sessionStub> | null;
  officialPayloads: OfficialPayload[];
  officialList: OfficialPayload[];
  officialPlan: Array<'fail' | 'ok'>;
  closeScenario?: CloseScenario;
  backupFails: boolean;
}) {
  const revisions = [
    { id: revisionA, code: 'public class solution { /* A */ }', name: 'Revisión A', kind: 'MANUAL', restoredFrom: null, createdAt: '2026-12-15T10:00:00Z', language: 'JAVA' },
    { id: revisionB, code: 'public class solution { /* B */ }', name: 'Revisión B', kind: 'MANUAL', restoredFrom: null, createdAt: '2026-12-15T10:01:00Z', language: 'JAVA' },
  ];
  const fulfill = (route: Route, body: unknown, status = 200) => route.fulfill({
    status, contentType: 'application/json', body: JSON.stringify(body),
  });
  await page.route('**/api/v1/**', async route => {
    const request = route.request();
    const url = new URL(request.url());
    const path = url.pathname.replace('/api/v1', '');
    const method = request.method();
    try {
      if (path === '/workspace') return fulfill(route, workspaceStub());
      if (path === '/services') return fulfill(route, {
        runner: { available: false, profiles: {}, message: null },
        ai: { configured: false, provider: '', model: '', destination: null, local: true, version: 'v0', temporary: false, serverDestination: null },
      });
      if (path === '/imports/latest') return fulfill(route, null);
      if (path === '/dashboard' || path === '/learning/experiment/dashboard/main') return fulfill(route, dashboardStub(state.active));
      if (path === '/sessions' && method === 'GET') return fulfill(route, []);
      if (path === '/backup' && method === 'POST') {
        if (state.backupFails) return fulfill(route, { detail: 'La restauración requiere un espacio sin datos personales.', code: 'espacio_ocupado' }, 409);
        return fulfill(route, workspaceStub('gen-astra-2'));
      }
      if (path === '/personal-data/deletion') return fulfill(route, workspaceStub('gen-astra-3'));
      const sessionMatch = /^\/sessions\/([^/]+)$/.exec(path);
      if (sessionMatch && method === 'PUT') {
        state.active = null;
        return fulfill(route, { ...sessionStub(sessionMatch[1]!, true), finishedAt: '2026-12-15T10:30:00Z' });
      }
      if (path === `/problems/${problemId}`) return fulfill(route, problemDetailStub());
      if (path === `/problems/${problemId}/runs`) return fulfill(route, []);
      if (path === `/problems/${problemId}/revisions` && method === 'GET') return fulfill(route, revisions);
      const revisionMatch = new RegExp(`^/problems/${problemId}/revisions/([^/]+)$`).exec(path);
      if (revisionMatch) return fulfill(route, revisions.find(item => item.id === revisionMatch[1]) ?? revisions[0]);
      if (path === `/problems/${problemId}/official`) {
        if (method === 'POST') {
          const payload = request.postDataJSON() as OfficialPayload;
          state.officialPayloads.push(payload);
          if (state.officialPlan.shift() === 'fail') {
            return fulfill(route, { detail: 'Respuesta perdida simulada.', code: 'error_servicio' }, 503);
          }
          const item = { id: `44444444-4444-4444-8444-${String(state.officialList.length).padStart(12, '0')}`,
            revisionId: payload.revisionId, verdict: payload.verdict, date: payload.date,
            reference: payload.reference, sessionId: payload.sessionId, provenance: 'DECLARADO' };
          state.officialList = [item];
          if (url.searchParams.get('includeClose') === 'true') {
            const wrong = state.closeScenario === 'wrong-session';
            return fulfill(route, {
              official: item, fresh: state.closeScenario !== 'REPLAY',
              closeReason: wrong ? 'CLOSED' : state.closeScenario,
              closedSessionId: wrong ? reviewSession1 : state.closeScenario === 'CLOSED' ? payload.sessionId : null,
            }, 201);
          }
          return fulfill(route, item, 201);
        }
        return fulfill(route, state.officialList);
      }
      return fulfill(route, { detail: `Sin doble HTTP para ${method} ${path}`, code: 'sin_doble' }, 404);
    } catch {
      return fulfill(route, { detail: 'Doble HTTP defectuoso.', code: 'doble_defectuoso' }, 500);
    }
  });
}

function stateWith(active: ReturnType<typeof sessionStub> | null) {
  return { active, officialPayloads: [] as OfficialPayload[], officialList: [] as OfficialPayload[],
    officialPlan: [] as Array<'fail' | 'ok'>, closeScenario: undefined as CloseScenario | undefined, backupFails: false };
}

const uuidPattern = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

test('C: el repaso recupera su respaldo tras recargar, se descarta al cerrar y el siguiente empieza en plantilla', async ({ page }) => {
  const state = stateWith(sessionStub(reviewSession1, true));
  await installMocks(page, state);

  await page.goto(`/#/reto/${problemId}?repaso=1`);
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  await expect(editor).toBeVisible();
  await expect(editor).not.toContainText('// borrador normal JAVA');
  await editor.click();
  await editor.press('Control+A');
  await page.keyboard.insertText('REVIEW_ONE_SOLO_DE_ESTA_SESION');
  await expect(editor).toContainText('REVIEW_ONE_SOLO_DE_ESTA_SESION');
  await expect.poll(() => page.evaluate(id => Object.keys(localStorage).some(key => key.includes(`repaso:${id}`)), reviewSession1))
    .toBe(true);

  // Recarga dentro del MISMO repaso: recupera su trabajo (previousTabId).
  await page.reload();
  const editorAfterReload = page.getByRole('textbox', { name: 'Código Java' });
  await expect(editorAfterReload).toContainText('REVIEW_ONE_SOLO_DE_ESTA_SESION');

  // Cierre con éxito: el respaldo de ESTE repaso se descarta.
  await page.getByText('Terminar sesión y reflexionar').click();
  await page.getByRole('button', { name: 'Cerrar sesión' }).click();
  await expect.poll(() => page.evaluate(id => Object.keys(localStorage).some(key => key.includes(`repaso:${id}`)), reviewSession1))
    .toBe(false);

  // Segundo repaso del mismo reto: empieza en la plantilla, sin revelar el código anterior.
  state.active = sessionStub(reviewSession2, true);
  await page.reload();
  const secondEditor = page.getByRole('textbox', { name: 'Código Java' });
  await expect(secondEditor).toBeVisible();
  await expect(secondEditor).toContainText('public class solution');
  await expect(secondEditor).not.toContainText('REVIEW_ONE_SOLO_DE_ESTA_SESION');

  // Ni cambiando de lenguaje aparece el código del repaso anterior.
  await page.getByLabel('Lenguaje').selectOption('C');
  await expect(page.getByRole('textbox', { name: 'Código C' })).not.toContainText('REVIEW_ONE_SOLO_DE_ESTA_SESION');

  // Sin sesión de repaso conocida: plantilla, nunca un respaldo de otro repaso.
  state.active = null;
  await page.reload();
  await expect(page.getByRole('textbox', { name: 'Código C' })).not.toContainText('REVIEW_ONE_SOLO_DE_ESTA_SESION');
  await page.getByLabel('Lenguaje').selectOption('JAVA');
  const unknownEditor = page.getByRole('textbox', { name: 'Código Java' });
  await expect(unknownEditor).toContainText('public class solution');
  await expect(unknownEditor).not.toContainText('REVIEW_ONE_SOLO_DE_ESTA_SESION');
});

async function seedLocalBackups(page: Page) {
  await page.addInitScript(gen => {
    const at = Date.now();
    localStorage.setItem(`retolab:draft:${gen}:595:repaso:sesion-previa:tab-1`,
      JSON.stringify({ version: null, code: 'SOLO_LOCAL_NO_SINCRONIZADO', at }));
    localStorage.setItem(`retolab:draft:${gen}:116:practica:tab-2`,
      JSON.stringify({ version: 'v-java', code: 'PRACTICA_LOCAL_116', at }));
    localStorage.setItem(`retolab:language:${gen}:595:practica`, JSON.stringify('JAVA'));
  }, generation);
}

test('D: restaurar archiva los respaldos locales, ofrece descarga y no los borra', async ({ page }) => {
  const state = stateWith(null);
  await installMocks(page, state);
  await seedLocalBackups(page);

  await page.goto('/#/ajustes');
  await expect(page.getByLabel('Restaurar una copia')).toBeVisible();
  await page.locator('input[type="file"]').setInputFiles({
    name: 'copia.json', mimeType: 'application/json',
    buffer: Buffer.from(JSON.stringify({ formato: 'algora-v5' })),
  });
  await page.getByRole('button', { name: 'Restaurar', exact: true }).click();

  await expect(page.getByText(/respaldos locales anteriores.*archivados sin borrarse|archivaron sin borrarse/)).toBeVisible();
  const storage = await page.evaluate(() => Object.fromEntries(Object.entries(localStorage)));
  const keys = Object.keys(storage);
  expect(keys.some(key => key.startsWith('retolab:draft:'))).toBe(false);
  expect(keys.some(key => key.startsWith('retolab:language:'))).toBe(false);
  expect(keys.some(key => key.startsWith('retolab:archive:') && key.includes('retolab:draft:'))).toBe(true);
  expect(keys.some(key => key.startsWith('retolab:archive:') && key.includes('SOLO_LOCAL'))).toBe(false);
  const archivedValues = keys.filter(key => key.startsWith('retolab:archive:')).map(key => JSON.parse(storage[key]!));
  expect(archivedValues.some(item => item.code === 'SOLO_LOCAL_NO_SINCRONIZADO')).toBe(true);

  const downloadPromise = page.waitForEvent('download');
  await page.getByRole('button', { name: 'Descargar respaldos locales archivados' }).click();
  const download = await downloadPromise;
  const path = await download.path();
  expect(path).toBeTruthy();
  const { readFile } = await import('node:fs/promises');
  const archive = JSON.parse(await readFile(path!, 'utf8'));
  const item = archive.respaldos.find((entry: { code: string }) => entry.code === 'SOLO_LOCAL_NO_SINCRONIZADO');
  expect(item).toMatchObject({
    key: `retolab:draft:${generation}:595:repaso:sesion-previa:tab-1`,
    problem: 595, language: 'JAVA', mode: 'repaso', sessionId: 'sesion-previa', generation, version: null,
  });
  expect(typeof item.at).toBe('number');
  expect(archive.respaldos.some((entry: { languagePreference?: string }) => entry.languagePreference === 'JAVA')).toBe(true);
});

test('D: si la restauración falla no se archiva ni se borra nada local', async ({ page }) => {
  const state = stateWith(null);
  state.backupFails = true;
  await installMocks(page, state);
  await seedLocalBackups(page);

  await page.goto('/#/ajustes');
  await page.locator('input[type="file"]').setInputFiles({
    name: 'copia.json', mimeType: 'application/json',
    buffer: Buffer.from(JSON.stringify({ formato: 'algora-v5' })),
  });
  await page.getByRole('button', { name: 'Restaurar', exact: true }).click();

  await expect(page.getByText('La restauración requiere un espacio sin datos personales.')).toBeVisible();
  const keys = await page.evaluate(() => Object.keys(localStorage));
  expect(keys.some(key => key.startsWith('retolab:draft:') && key.includes('595'))).toBe(true);
  expect(keys.some(key => key.startsWith('retolab:language:'))).toBe(true);
  expect(keys.some(key => key.startsWith('retolab:archive:'))).toBe(false);
});

test('A: el reintento tras perder la respuesta reutiliza clientOperationId; una nueva declaración genera otro', async ({ page }) => {
  const state = stateWith(sessionStub(practiceSession, false));
  state.officialPlan = ['fail', 'ok', 'ok', 'ok'];
  await installMocks(page, state);

  await page.goto(`/#/reto/${problemId}`);
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  await expect(editor).toBeVisible();
  // La práctica normal conserva su borrador del servidor.
  await expect(editor).toContainText('// borrador normal JAVA');

  await page.getByRole('button', { name: 'Historial', exact: true }).click();
  const revisionSelect = page.getByLabel('Revisión para comparar');
  await expect(revisionSelect).toBeVisible();
  await revisionSelect.selectOption(revisionA);

  const quick = page.locator('.history').getByRole('button', { name: 'Confirmar aceptación del juez', exact: true });
  await expect(quick).toBeEnabled();
  await quick.click();
  const confirm = page.getByRole('button', { name: 'Sí, registrar AC de hoy' });
  await confirm.click();
  await expect(page.getByText('Respuesta perdida simulada.')).toBeVisible();

  // Reintento de la MISMA confirmación: mismo clientOperationId y sessionId conocido.
  state.closeScenario = 'REPLAY';
  await confirm.click();
  const notice = page.getByRole('status').filter({ hasText: /AC declarado para la revisión/ });
  await expect(notice).toContainText('aaaaaaaa');
  await expect(notice).toContainText(/no se pudo confirmar el cierre/i);
  await expect(notice).toContainText(/no garantiza aprendizaje automático/);
  expect(state.officialPayloads).toHaveLength(2);
  expect(state.officialPayloads[0]!.clientOperationId).toMatch(uuidPattern);
  expect(state.officialPayloads[1]!.clientOperationId).toBe(state.officialPayloads[0]!.clientOperationId);
  expect(state.officialPayloads[0]!.sessionId).toBe(practiceSession);
  expect(state.officialPayloads[1]!.revisionId).toBe(revisionA);

  // Segunda confirmación tras el éxito: otro clientOperationId.
  state.closeScenario = 'CLOSED';
  await quick.click();
  await confirm.click();
  await expect.poll(() => state.officialPayloads.length).toBe(3);
  await expect(notice).toContainText(/cerrado con esta revisión/);
  expect(state.officialPayloads[2]!.clientOperationId).not.toBe(state.officialPayloads[0]!.clientOperationId);
  expect(state.officialPayloads[2]!.clientOperationId).toMatch(uuidPattern);

  // Confirmar otra revisión: también otro.
  state.closeScenario = 'PAUSED';
  await revisionSelect.selectOption(revisionB);
  await quick.click();
  await confirm.click();
  await expect.poll(() => state.officialPayloads.length).toBe(4);
  await expect(notice).toContainText('bbbbbbbb');
  await expect(notice).toContainText(/suspendida/);
  await expect(notice).not.toContainText(/cerrado/);
  expect(state.officialPayloads[3]).toMatchObject({ revisionId: revisionB, sessionId: practiceSession });
  expect(state.officialPayloads[3]!.clientOperationId).not.toBe(state.officialPayloads[2]!.clientOperationId);

  // Un cierre referido a otra sesión no acredita el solicitado.
  state.closeScenario = 'wrong-session';
  await quick.click();
  await confirm.click();
  await expect(notice).toContainText(/no se pudo confirmar el cierre/i);
  await expect(notice).not.toContainText(/cerrado con esta revisión/);
});

test('A: el formulario genérico conserva Declare ampliado y reutiliza su clientOperationId al reintentar', async ({ page }) => {
  const state = stateWith(sessionStub(practiceSession, false));
  state.officialPlan = ['fail', 'ok', 'ok'];
  await installMocks(page, state);

  await page.goto(`/#/reto/${problemId}`);
  await page.getByRole('button', { name: 'Historial', exact: true }).click();
  await page.getByLabel('Revisión para comparar').selectOption(revisionA);
  await page.getByText('Registrar envío manualmente').click();
  await page.getByLabel('Referencia del envío').fill('Referencia genérica uno');
  const submit = page.getByRole('button', { name: 'Registrar veredicto' });
  await submit.click();
  await expect(page.getByText('Respuesta perdida simulada.')).toBeVisible();

  await submit.click();
  await expect(page.getByText('Resultado oficial declarado.')).toBeVisible();
  expect(state.officialPayloads).toHaveLength(2);
  expect(state.officialPayloads[1]!.clientOperationId).toBe(state.officialPayloads[0]!.clientOperationId);
  expect(state.officialPayloads[0]).toMatchObject({ revisionId: revisionA, reference: 'Referencia genérica uno', sessionId: practiceSession });

  await page.getByLabel('Referencia del envío').fill('Referencia genérica dos');
  await submit.click();
  await expect.poll(() => state.officialPayloads.length).toBe(3);
  expect(state.officialPayloads[2]!.clientOperationId).not.toBe(state.officialPayloads[0]!.clientOperationId);
});
