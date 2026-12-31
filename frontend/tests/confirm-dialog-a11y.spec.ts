import { expect, test } from '@playwright/test';
import type { Page, Route } from '@playwright/test';

const problemId = 595;
const generation = 'gen-confirm-dialog-1';
const revId = '11111111-1111-4111-8111-111111111111';

interface MockState {
  javaCode: string;
  revisions: Array<{ id: string; name: string; code: string; language: string; kind: string; restoredFrom: string | null; createdAt: string }>;
  restorations: Array<{ revisionId: string; version: string | null }>;
  studyPuts: Array<Record<string, unknown>>;
  activeSession: Record<string, unknown> | null;
}

function makeState(overrides: Partial<MockState> = {}): MockState {
  return {
    javaCode: '// CODIGO ACTUAL DEL USUARIO\npublic class solution {}\n',
    revisions: [
      {
        id: revId,
        name: 'Alternativa guardada',
        code: '// CODIGO DE LA REVISION\npublic class solution {}\n',
        language: 'JAVA',
        kind: 'MANUAL',
        restoredFrom: null,
        createdAt: '2026-12-28T10:00:00Z',
      },
    ],
    restorations: [],
    studyPuts: [],
    activeSession: null,
    ...overrides,
  };
}

async function installMocks(page: Page, state: MockState) {
  const fulfill = (route: Route, body: unknown, status = 200) =>
    route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });

  await page.route('**/api/v1/**', async route => {
    const request = route.request();
    const url = new URL(request.url());
    const path = url.pathname.replace('/api/v1', '');
    const method = request.method();

    if (path === '/workspace') {
      return fulfill(route, {
        generation,
        preferencesVersion: 'pref-v1',
        preferences: { goal: '', minutes: 30, concepts: [], intervals: [1, 3, 7], allowAi: false, dismissed: [] },
        skills: [],
      });
    }
    if (path === '/services') {
      return fulfill(route, {
        runner: { available: false, profiles: {}, message: null },
        ai: { configured: false, provider: '', model: '', destination: null, local: true, version: 'v0', temporary: false, serverDestination: null },
      });
    }
    if (path === '/imports/latest') return fulfill(route, null);
    if (path === '/dashboard' || path === '/learning/experiment/dashboard/main') {
      return fulfill(route, {
        resume: null, reviews: [], suggestions: [], skills: [], observations: [],
        active: path === '/dashboard' ? state.activeSession : null,
        week: { executions: 0, hints: 0, reflections: 0, reviews: 0, corrections: 0 },
        recommenderPolicy: 'hibrido-v2', fallbackFamilies: [], decisionId: null,
      });
    }
    if (path === '/sessions' && method === 'GET') return fulfill(route, []);
    if (path === `/problems/${problemId}`) {
      return fulfill(route, {
        problem: {
          id: problemId, title: 'Reto confirm dialog', volume: 1, url: 'https://aceptaelreto.com/problems/595/',
          state: 'IMPORTED', starter: false, hasSample: true, concepts: [], classification: null,
          classificationSource: null, provisional: false, needsReview: false, scheme: 'GENERIC',
          favorite: false, work: 'NEW', reviewDue: false, stats: null,
        },
        source: null,
        reading: { summary: 'Resumen.', input: 'La primera línea contiene el número de casos.', output: 'Salida.' },
        topicSource: null, sourceVersion: 'v-stub', checkedAt: null,
        drafts: {
          JAVA: { version: 'v-java-1', code: state.javaCode, updatedAt: null, language: 'JAVA' },
          C: { version: null, code: null, updatedAt: null, language: 'C' },
          CPP: { version: null, code: null, updatedAt: null, language: 'CPP' },
        },
        study: {
          version: 'v1', work: 'ACTIVE', favorite: false, notes: 'notas', personalLevel: null,
          reviewAt: null, inputScheme: null, classification: null, privateStatement: '',
        },
        tests: [{
          id: 'test-1', origin: 'PUBLIC', name: 'Muestra', stdin: '1\n', expected: '1\n',
          sourceVersion: 'v-stub', validation: null, validatedFor: null, createdAt: '2026-12-28T10:00:00Z',
        }],
      });
    }
    if (path === `/problems/${problemId}/runs`) return fulfill(route, []);
    if (path === `/problems/${problemId}/official`) return fulfill(route, []);
    if (path === `/problems/${problemId}/official-links`) return fulfill(route, []);
    if (path === `/problems/${problemId}/revisions` && method === 'GET') return fulfill(route, state.revisions);
    if (path === `/problems/${problemId}/revisions/${revId}` && method === 'GET') return fulfill(route, state.revisions[0]);
    if (path === `/problems/${problemId}/revisions` && method === 'POST') {
      const body = request.postDataJSON() as { name: string; code: string; language: string };
      const saved = {
        id: `rev-${state.revisions.length + 1}`,
        name: body.name, code: body.code, language: body.language,
        kind: 'MANUAL', restoredFrom: null, createdAt: '2026-12-29T10:00:00Z',
      };
      state.revisions.unshift(saved);
      return fulfill(route, saved, 201);
    }
    if (path === `/problems/${problemId}/restorations` && method === 'POST') {
      const body = request.postDataJSON() as { revisionId: string; version: string | null };
      state.restorations.push(body);
      const rev = state.revisions.find(r => r.id === body.revisionId) ?? state.revisions[0];
      state.javaCode = rev.code;
      return fulfill(route, { draft: { version: 'v-java-2', code: rev.code, updatedAt: '2026-12-29T10:01:00Z', language: 'JAVA' } });
    }
    if (path === `/problems/${problemId}/study` && method === 'PUT') {
      const body = request.postDataJSON() as Record<string, unknown>;
      state.studyPuts.push(body);
      return fulfill(route, { ...body, version: 'v2' });
    }
    if (path === `/problems/${problemId}/draft` && method === 'PUT') {
      const body = request.postDataJSON() as { code: string; language: string };
      state.javaCode = body.code;
      return fulfill(route, { version: `v-${Date.now()}`, code: body.code, updatedAt: '2026-12-29T10:02:00Z', language: body.language });
    }
    return fulfill(route, {});
  });
}

test('RES-06: Restaurar revisión usa diálogo accesible sin window.confirm, gestiona foco/Escape y confirma', async ({ page }) => {
  const state = makeState();
  await installMocks(page, state);
  const nativeDialogs: string[] = [];
  page.on('dialog', d => { nativeDialogs.push(d.message()); void d.dismiss(); });

  await page.goto(`/#/reto/${problemId}`);
  await page.getByRole('button', { name: 'Historial', exact: true }).click();
  await page.getByRole('combobox', { name: 'Revisión para comparar' }).selectOption(revId);
  const restoreBtn = page.getByRole('button', { name: 'Restaurar esta revisión' });
  await expect(restoreBtn).toBeVisible();

  // (1) Escape cancela sin restaurar y devuelve foco al botón disparador
  await restoreBtn.click();
  const dlg = page.getByRole('dialog');
  await expect(dlg).toBeVisible();
  await expect(dlg.getByRole('button', { name: 'Cancelar' })).toBeFocused();
  await expect(dlg).toContainText('¿Restaurar este código en el borrador de Java?');
  await page.keyboard.press('Tab');
  await expect(dlg.getByRole('button', { name: 'Restaurar' })).toBeFocused();
  await page.keyboard.press('Shift+Tab');
  await expect(dlg.getByRole('button', { name: 'Cancelar' })).toBeFocused();
  await page.keyboard.press('Escape');
  await expect(dlg).toHaveCount(0);
  await expect(restoreBtn).toBeFocused();
  expect(state.restorations).toHaveLength(0);

  // (2) Botón Cancelar cancela sin restaurar y devuelve foco
  await restoreBtn.click();
  await expect(dlg).toBeVisible();
  await dlg.getByRole('button', { name: 'Cancelar' }).click();
  await expect(dlg).toHaveCount(0);
  await expect(restoreBtn).toBeFocused();
  expect(state.restorations).toHaveLength(0);

  // (3) Confirmar ejecuta la restauración
  await restoreBtn.click();
  await dlg.getByRole('button', { name: 'Restaurar' }).click();
  await expect(dlg).toHaveCount(0);
  await expect.poll(() => state.restorations).toHaveLength(1);
  expect(state.restorations[0].revisionId).toBe(revId);
  expect(nativeDialogs).toEqual([]);
});

test('RES-06: restauración única y modal ocupado hasta la respuesta', async ({ page }) => {
  const state = makeState();
  await installMocks(page, state);
  let release!: () => void;
  const gate = new Promise<void>(resolve => { release = resolve; });
  let requests = 0;
  await page.route('**/restorations', async route => {
    requests++;
    await gate;
    await route.fallback();
  });
  await page.goto(`/#/reto/${problemId}`);
  await page.getByRole('button', { name: 'Historial', exact: true }).click();
  await page.getByRole('combobox', { name: 'Revisión para comparar' }).selectOption(revId);
  const trigger = page.getByRole('button', { name: 'Restaurar esta revisión' });
  await trigger.click();
  const modal = page.getByRole('dialog', { name: 'Restaurar revisión' });
  const confirm = modal.getByRole('button', { name: 'Restaurar', exact: true });
  try {
    await confirm.evaluate((button: HTMLButtonElement) => { button.click(); button.click(); });
    await expect.poll(() => requests).toBeGreaterThan(0);
    await page.keyboard.press('Escape');
    await expect.soft(modal).toHaveAttribute('aria-busy', 'true', { timeout: 3000 });
    expect(requests).toBe(1);
    await expect(confirm).toBeDisabled();
    await expect(modal.getByRole('button', { name: 'Cancelar' })).toBeDisabled();
  } finally { release(); }
  await expect(modal).toHaveCount(0);
  await expect(trigger).toBeFocused();
  await expect(page.getByRole('textbox', { name: 'Código Java' })).toContainText('CODIGO DE LA REVISION');
  expect(state.restorations).toHaveLength(1);
});

test('RES-06: aplicar plantilla en práctica y repaso usa diálogo accesible sin window.confirm', async ({ page }) => {
  const state = makeState();
  await installMocks(page, state);
  const nativeDialogs: string[] = [];
  page.on('dialog', d => { nativeDialogs.push(d.message()); void d.dismiss(); });

  await page.goto(`/#/reto/${problemId}`);
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  await expect(editor).toContainText('// CODIGO ACTUAL DEL USUARIO');

  await page.getByText('Plantillas', { exact: true }).click();
  const scheme = page.locator('.editor-foot').getByRole('combobox', { name: 'Esquema' });

  // (1) Escape conserva el código, no crea revisión y devuelve foco al selector Esquema
  await scheme.selectOption('EOF');
  const dlg = page.getByRole('dialog');
  await expect(dlg).toBeVisible();
  await expect(dlg.getByRole('button', { name: 'Cancelar' })).toBeFocused();
  await expect(dlg).toContainText('antes se guardará una revisión con tu código actual');
  await page.keyboard.press('Escape');
  await expect(dlg).toHaveCount(0);
  await expect(scheme).toHaveValue('');
  await expect(scheme).toBeFocused();
  await expect(editor).toContainText('// CODIGO ACTUAL DEL USUARIO');
  expect(state.revisions).toHaveLength(1);

  // (2) Confirmar guarda revisión previa y aplica plantilla
  await scheme.selectOption('EOF');
  await expect(dlg).toBeVisible();
  await dlg.getByRole('button', { name: 'Aplicar plantilla' }).click();
  await expect(dlg).toHaveCount(0);
  await expect(editor).toContainText('!in.hasNext()');
  await expect(scheme).toBeFocused();
  await expect.poll(() => state.revisions.some(r => r.name === 'Antes de aplicar plantilla')).toBe(true);
  expect(nativeDialogs).toEqual([]);

  // (3) Modo repaso muestra advertencia específica y tampoco usa window.confirm
  const reviewState = makeState({
    activeSession: {
      id: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',
      problemId,
      review: true,
      goal: 'Repasar',
      minutes: 20,
      verdict: null,
      reflection: null,
      autonomous: null,
      startedAt: '2026-12-29T10:00:00Z',
      finishedAt: null,
      revisionId: null,
    },
  });
  await page.unrouteAll({ behavior: 'wait' });
  await installMocks(page, reviewState);
  await page.goto(`/#/reto/${problemId}?repaso=1`);
  const reviewEditor = page.getByRole('textbox', { name: 'Código Java' });
  await expect(reviewEditor).toContainText('numeroCasos');
  await reviewEditor.fill('// REPASO PREVIO');
  await page.getByText('Plantillas', { exact: true }).click();
  await page.locator('.editor-foot').getByRole('combobox', { name: 'Esquema' }).selectOption('SENTINEL');
  await expect(dlg).toBeVisible();
  await expect(dlg).toContainText('en este repaso; no se guardará una revisión en tu historial');
  await dlg.getByRole('button', { name: 'Aplicar plantilla' }).click();
  await expect(dlg).toHaveCount(0);
  await expect(reviewEditor).toContainText('valor == 0');
  expect(nativeDialogs).toEqual([]);
});
