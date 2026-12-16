import { expect, test } from '@playwright/test';
import type { Page, Route } from '@playwright/test';

// Apartado J (frontend) de docs/AUDITORIA-ASTRA.md: estados honestos de carga,
// error y evidencia. Dobles SOLO en la frontera HTTP (page.route); no acreditan
// backend real (la verificación integral corresponde al orquestador).

const generation = 'gen-j-1';
const problemId = 595;
const revisionA = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa';
const revisionB = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb';

type OfficialBehavior =
  | { kind: 'list'; items: unknown[] }
  | { kind: 'error' }
  | { kind: 'hold'; gate: Promise<void>; items: unknown[] };

interface JState {
  dashboardFails: boolean;
  dashboard: Record<string, unknown>;
  official: OfficialBehavior;
}

function workspaceStub() {
  return {
    generation, preferencesVersion: 'pref-v1',
    preferences: {
      goal: '', minutes: 30, concepts: [], intervals: [1, 3, 7], allowAi: false, dismissed: [],
      recommender: 'hibrido-v2',
    },
    skills: [],
  };
}

function dashboardStub(overrides: Record<string, unknown> = {}) {
  return {
    resume: null, reviews: [], suggestions: [], skills: [], observations: [], active: null,
    week: { executions: 0, hints: 0, reflections: 0, reviews: 0, corrections: 0 },
    recommenderPolicy: 'hibrido-v2', fallbackFamilies: [], decisionId: null,
    ...overrides,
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

async function installMocks(page: Page, state: JState) {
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
      if (path === '/dashboard') return fulfill(route, dashboardStub());
      if (path === '/learning/experiment/dashboard/main') {
        if (state.dashboardFails) {
          return fulfill(route, { detail: 'Fallo simulado del panel de progreso.', code: 'error_servicio' }, 503);
        }
        return fulfill(route, state.dashboard);
      }
      if (path === '/sessions' && method === 'GET') return fulfill(route, []);
      if (path === '/catalog/coverage') return fulfill(route, {
        discovered: 1, imported: 1, withSamples: 1, indexed: 1, withConcepts: 1, classified: 0, reviewed: 0,
        volumes: [1], concepts: ['CONCEPTOMARCA'], levels: [],
      });
      if (path === '/catalog') return fulfill(route, {
        items: [{
          id: 595, title: 'Reto de prueba', volume: 1, url: 'https://aceptaelreto.com/problems/595/',
          state: 'IMPORTED', starter: false, hasSample: true, concepts: ['CONCEPTOMARCA'], classification: null,
          classificationSource: null, provisional: false, needsReview: false, scheme: 'GENERIC',
          favorite: false, work: 'NEW', reviewDue: false, stats: null,
        }],
        page: 0, more: false,
      });
      if (path === `/problems/${problemId}`) return fulfill(route, problemDetailStub());
      if (path === `/problems/${problemId}/runs`) return fulfill(route, []);
      if (path === `/problems/${problemId}/revisions` && method === 'GET') return fulfill(route, revisions);
      const revisionMatch = new RegExp(`^/problems/${problemId}/revisions/([^/]+)$`).exec(path);
      if (revisionMatch) return fulfill(route, revisions.find(item => item.id === revisionMatch[1]) ?? revisions[0]);
      if (path === `/problems/${problemId}/official`) {
        const behavior = state.official;
        if (behavior.kind === 'hold') await behavior.gate;
        if (behavior.kind === 'error') {
          return fulfill(route, { detail: 'Fallo simulado al consultar oficiales.', code: 'error_servicio' }, 503);
        }
        return fulfill(route, behavior.items);
      }
      return fulfill(route, { detail: `Sin doble HTTP para ${method} ${path}`, code: 'sin_doble' }, 404);
    } catch {
      return fulfill(route, { detail: 'Doble HTTP defectuoso.', code: 'doble_defectuoso' }, 500);
    }
  });
}

function stateWith(overrides: Partial<JState>): JState {
  return {
    dashboardFails: false,
    dashboard: dashboardStub(),
    official: { kind: 'list', items: [] },
    ...overrides,
  };
}

async function enableBlind(page: Page) {
  await page.addInitScript(() => {
    localStorage.setItem('retolab:display:v1', JSON.stringify({ theme: 'light', font: 14, blind: true }));
  });
}

test('J: Progreso con blind y sin práctica no afirma evidencia', async ({ page }) => {
  const state = stateWith({
    dashboard: dashboardStub({
      skills: [{ name: 'Bucles', level: 'Sin evidencia', practiced: [], autonomous: [], reviewed: [] }],
    }),
  });
  await installMocks(page, state);
  await enableBlind(page);

  await page.goto('/#/progreso');
  await expect(page.getByText(/Aún no hay evidencia de práctica registrada en los últimos 60 días/)).toBeVisible();
  await expect(page.getByText(/Hay evidencia de práctica registrada en los últimos 60 días/)).toHaveCount(0);
  const bodyText = await page.locator('body').innerText();
  expect(bodyText).not.toContain('Bucles');
});

test('J: Progreso con blind y con evidencia la afirma sin nombrar conceptos', async ({ page }) => {
  const state = stateWith({
    dashboard: dashboardStub({
      skills: [{ name: 'Bucles', level: 'Aplicación autónoma', practiced: [595], autonomous: [595], reviewed: [] }],
    }),
  });
  await installMocks(page, state);
  await enableBlind(page);

  await page.goto('/#/progreso');
  await expect(page.getByText(/Hay evidencia de práctica registrada en los últimos 60 días/)).toBeVisible();
  await expect(page.getByText(/Aún no hay evidencia de práctica registrada/)).toHaveCount(0);
  const bodyText = await page.locator('body').innerText();
  expect(bodyText).not.toContain('Bucles');
  expect(bodyText).not.toContain('Aplicación autónoma');
});

test('J: error del dashboard en Progreso muestra reintento y no afirma evidencia', async ({ page }) => {
  const state = stateWith({ dashboardFails: true });
  await installMocks(page, state);
  await enableBlind(page);

  await page.goto('/#/progreso');
  await expect(page.getByText(/Fallo simulado del panel de progreso/)).toBeVisible();
  await expect(page.getByText(/evidencia de práctica registrada en los últimos 60 días/)).toHaveCount(0);

  state.dashboardFails = false;
  await page.getByRole('button', { name: 'Reintentar' }).click();
  await expect(page.getByText(/Aún no hay evidencia de práctica registrada en los últimos 60 días/)).toBeVisible();
});

test('J: chip oficial en carga no dice «no registrado»', async ({ page }) => {
  let release: () => void = () => undefined;
  const gate = new Promise<void>(resolve => { release = resolve; });
  const state = stateWith({ official: { kind: 'hold', gate, items: [] } });
  await installMocks(page, state);

  await page.goto(`/#/reto/${problemId}`);
  await expect(page.getByText('Oficial: consultando…', { exact: true })).toBeVisible();
  await expect(page.getByText('Oficial: no registrado', { exact: true })).toHaveCount(0);

  release();
  await expect(page.getByText('Oficial: no registrado', { exact: true })).toBeVisible();
});

test('J: chip oficial con error ofrece reintento y no contradice a la lista', async ({ page }) => {
  const state = stateWith({ official: { kind: 'error' } });
  await installMocks(page, state);

  await page.goto(`/#/reto/${problemId}`);
  await expect(page.getByText('Oficial: no disponible', { exact: true })).toBeVisible();
  await expect(page.getByText('Oficial: no registrado', { exact: true })).toHaveCount(0);
  const retry = page.getByRole('button', { name: 'Reintentar oficial' });
  await expect(retry).toBeVisible();

  state.official = { kind: 'list', items: [] };
  await retry.click();
  await expect(page.getByText('Oficial: no registrado', { exact: true })).toBeVisible();
});

test('J: chip oficial sin registro confirmado lo dice solo tras cargar la lista vacía', async ({ page }) => {
  const state = stateWith({ official: { kind: 'list', items: [] } });
  await installMocks(page, state);

  await page.goto(`/#/reto/${problemId}`);
  await expect(page.getByText('Oficial: no registrado', { exact: true })).toBeVisible();
  await expect(page.getByText('Oficial: consultando…', { exact: true })).toHaveCount(0);
});

test('J: chip oficial con AC declara su revisión y fecha, sin atribuirlo al editor', async ({ page }) => {
  const state = stateWith({
    official: {
      kind: 'list',
      items: [{
        id: 'oficial-1', revisionId: revisionB, verdict: 'AC', date: '2026-12-10',
        reference: 'Envío aaaa', provenance: 'DECLARADO',
      }],
    },
  });
  await installMocks(page, state);

  await page.goto(`/#/reto/${problemId}`);
  const chip = page.getByText(`Oficial: AC declarado · revisión ${revisionB.slice(0, 8)} · 2026-12-10`, { exact: true });
  await expect(chip).toBeVisible();
  await expect(page.getByText(`Oficial: AC declarado · revisión ${revisionA.slice(0, 8)}`, { exact: false })).toHaveCount(0);
});

test('J: con blind, la ruta por tema del catálogo no filtra el concepto en DOM ni en enlaces', async ({ page }) => {
  const state = stateWith({});
  await installMocks(page, state);
  await enableBlind(page);

  await page.goto('/#/catalogo?tema=CONCEPTOMARCA');
  await expect(page.getByRole('link', { name: /#595.*Reto de prueba/ })).toBeVisible();
  const bodyText = await page.locator('body').innerText();
  expect(bodyText).not.toContain('CONCEPTOMARCA');
  const html = await page.evaluate(() => document.documentElement.innerHTML);
  expect(html).not.toContain('tema=CONCEPTOMARCA');
  expect(html).not.toContain('Ruta por tema');
});

async function expectNoTopicLeak(page: Page) {
  const hrefs = await page.evaluate(() =>
    [...document.querySelectorAll<HTMLAnchorElement>('a[href]')].map(link => link.getAttribute('href') ?? ''));
  expect(hrefs.some(href => href.includes('tema=Barcos'))).toBe(false);
  expect(hrefs.some(href => href.includes('Barcos'))).toBe(false);
  expect(await page.locator('body').innerText()).not.toContain('Barcos');
  const html = await page.evaluate(() => document.documentElement.innerHTML);
  expect(html).not.toContain('tema=Barcos');
}

test('J: reto abierto con ?tema= y blind activo no filtra el concepto en enlaces ni texto', async ({ page }) => {
  const state = stateWith({});
  await installMocks(page, state);
  await enableBlind(page);

  await page.goto(`/#/reto/${problemId}?tema=Barcos`);
  await expect(page.getByRole('textbox', { name: 'Código Java' })).toBeVisible();
  // Navegación lateral y enlace «Catálogo» del espacio de práctica, sin tema.
  await expect(page.getByRole('link', { name: 'Catálogo', exact: true }).first()).toHaveAttribute('href', '#/catalogo');
  await expectNoTopicLeak(page);
});

test('J: activar blind en Ajustes con el reto abierto por ?tema= retira el tema de los enlaces al volver', async ({ page }) => {
  const state = stateWith({});
  await installMocks(page, state);

  await page.goto(`/#/reto/${problemId}?tema=Barcos`);
  await expect(page.getByRole('textbox', { name: 'Código Java' })).toBeVisible();
  await expect(page.getByRole('link', { name: 'Catálogo', exact: true }).first())
    .toHaveAttribute('href', '#/catalogo?tema=Barcos');

  await page.getByRole('link', { name: 'Ajustes', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Ajustes' })).toBeVisible();
  await page.getByRole('checkbox', { name: /Modo sin pistas/ }).check();

  await page.goBack();
  await expect(page.getByRole('textbox', { name: 'Código Java' })).toBeVisible();
  await expect(page.getByRole('link', { name: 'Catálogo', exact: true }).first()).toHaveAttribute('href', '#/catalogo');
  await expectNoTopicLeak(page);
});

test('J: la lista oficial en Historial no afirma «sin registro» mientras la consulta falla', async ({ page }) => {
  const state = stateWith({ official: { kind: 'error' } });
  await installMocks(page, state);

  await page.goto(`/#/reto/${problemId}`);
  await expect(page.getByText('Oficial: no disponible', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Historial', exact: true }).click();
  await expect(page.getByText(/Fallo simulado al consultar oficiales/)).toBeVisible();
  await expect(page.getByText('No hay un resultado oficial registrado.')).toHaveCount(0);
});
