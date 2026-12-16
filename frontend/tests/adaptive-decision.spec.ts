import { expect, test } from '@playwright/test';
import type { Page, Route } from '@playwright/test';
import type { Workspace } from '../src/types';

// Fase 2 (#56), parte frontend. Estas pruebas fijan el contrato visible de la
// vinculación decisión→sesión con los endpoints vigentes (`dashboard/main` y
// `.../decisions/{id}/choice`): se interceptan solo esas respuestas (y, en el
// caso genérico, POST /sessions) para poder provocar éxito y fallo de forma
// determinista; el resto de la instancia desechable (workspace, problema,
// borrador y práctica) es real, igual que en el resto de la suite. El doble
// acredita el comportamiento de la pantalla bajo ese estímulo, no la
// persistencia backend de la vinculación (eso lo cubre la batería backend).

const decisionId = '11111111-1111-4111-8111-111111111111';
const problemId = 595;
const marker = 'BORRADOR_ANTERIOR_FASE2';
const conflictDetail = 'La comparativa ya tiene una elección distinta.';

type ChoicePayload = { family: string; source: string; problemId: number };

function sessionStub(review: boolean) {
  return {
    id: '22222222-2222-4222-8222-222222222222', problemId, goal: '', minutes: 30, review,
    reflection: null, autonomous: null, startedAt: '2026-12-14T10:00:00Z', finishedAt: null, revisionId: null,
  };
}

function dashboardStub(options: { decisionId: string | null; reviews?: unknown[]; suggestions?: unknown[] }) {
  return {
    resume: null,
    reviews: options.reviews ?? [{ id: problemId, title: '¿En qué volumen?', reviewAt: null }],
    suggestions: options.suggestions ?? [],
    skills: [], observations: [], active: null,
    week: { executions: 0, hints: 0, reflections: 0, reviews: 0, corrections: 0 },
    recommenderPolicy: 'hibrido-v2', fallbackFamilies: [], decisionId: options.decisionId,
  };
}

function reviewSuggestion(policyVersion = 'hibrido-v2') {
  return {
    kind: 'Consolidación', problemId, title: '¿En qué volumen?', reason: 'Repasa este reto.',
    evidence: [], family: 'REVIEW', policyVersion, reasonCodes: [], concept: null, factors: [],
  };
}

async function mockDashboard(page: Page, body: ReturnType<typeof dashboardStub>) {
  await page.route('**/api/v1/learning/experiment/dashboard/main', route =>
    route.fulfill({ contentType: 'application/json', body: JSON.stringify(body) }));
}

async function mockChoice(page: Page, captured: { payload?: ChoicePayload; calls: number }, failFirst = false) {
  await page.route('**/api/v1/learning/experiment/decisions/*/choice', async (route: Route) => {
    captured.calls += 1;
    captured.payload = route.request().postDataJSON() as ChoicePayload;
    if (failFirst && captured.calls === 1) {
      await route.fulfill({
        status: 409, contentType: 'application/json',
        body: JSON.stringify({ detail: conflictDetail, code: 'conflicto' }),
      });
      return;
    }
    await route.fulfill({
      contentType: 'application/json',
      body: JSON.stringify(sessionStub(captured.payload.family === 'REVIEW')),
    });
  });
}

/** Deja un borrador Java reconocible en la instancia desechable. */
async function seedPreviousDraft(page: Page) {
  const workspace: Workspace = await (await page.request.get('/api/v1/workspace')).json();
  const headers = { 'X-RetoLab': '1', 'X-RetoLab-Workspace': workspace.generation };
  const draftPath = `/api/v1/problems/${problemId}/draft?language=JAVA`;
  const { version } = await (await page.request.get(draftPath, { headers })).json();
  const saved = await page.request.put(draftPath, {
    headers,
    data: {
      version,
      code: `public class solution { /* ${marker} */ }`,
      language: 'JAVA',
    },
  });
  expect(saved.ok()).toBe(true);
}

async function expectRepasoWithoutPreviousDraft(page: Page) {
  await expect(page).toHaveURL(new RegExp(`/reto/${problemId}\\?repaso=1$`));
  await expect(page.getByText(/el borrador anterior está oculto/)).toBeVisible();
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  await expect(editor).toBeVisible();
  await expect(editor).not.toContainText(marker);
}

test('Inicio: practicar una sugerencia REVIEW vincula la sesión y entra en modo repaso', async ({ page }) => {
  await seedPreviousDraft(page);
  const captured: { payload?: ChoicePayload; calls: number } = { calls: 0 };
  await mockDashboard(page, dashboardStub({ decisionId, suggestions: [reviewSuggestion()] }));
  await mockChoice(page, captured);

  await page.goto('/#/');
  await page.getByRole('button', { name: 'Practicar ¿En qué volumen?' }).click();

  await expect.poll(() => captured.payload).toEqual({ family: 'REVIEW', source: 'HYBRID', problemId });
  await expectRepasoWithoutPreviousDraft(page);
});

test('Inicio: si la vinculación falla, muestra error, no navega y permite reintentar', async ({ page }) => {
  const captured: { payload?: ChoicePayload; calls: number } = { calls: 0 };
  await mockDashboard(page, dashboardStub({ decisionId, suggestions: [reviewSuggestion()] }));
  await mockChoice(page, captured, true);

  await page.goto('/#/');
  await page.getByRole('button', { name: 'Practicar ¿En qué volumen?' }).click();

  const alert = page.getByRole('alert');
  await expect(alert).toContainText(conflictDetail);
  await expect(page.getByRole('button', { name: 'Recargar inicio' })).toBeVisible();
  await expect(page.getByRole('heading', { name: 'Tu espacio de práctica' })).toBeVisible();
  expect(page.url()).not.toContain(`/reto/${problemId}`);

  await page.getByRole('button', { name: 'Reintentar vinculación' }).click();
  await expect(page).toHaveURL(new RegExp(`/reto/${problemId}\\?repaso=1$`));
});

test('Plan: un repaso coincidente con la sugerencia mostrada se inicia vinculado y con el borrador oculto', async ({ page }) => {
  await seedPreviousDraft(page);
  const captured: { payload?: ChoicePayload; calls: number } = { calls: 0 };
  await mockDashboard(page, dashboardStub({ decisionId, suggestions: [reviewSuggestion()] }));
  await mockChoice(page, captured);

  await page.goto('/#/plan');
  await page.getByRole('button', { name: /Iniciar repaso del reto 595/ }).click();

  await expect.poll(() => captured.payload).toEqual({ family: 'REVIEW', source: 'HYBRID', problemId });
  await expectRepasoWithoutPreviousDraft(page);
});

test('Plan: sin sugerencia coincidente, el repaso crea una sesión genérica de repaso', async ({ page }) => {
  await seedPreviousDraft(page);
  const captured: { payload?: ChoicePayload; calls: number } = { calls: 0 };
  await mockDashboard(page, dashboardStub({
    decisionId,
    suggestions: [{
      kind: 'Siguiente desafío', problemId: 116, title: 'Otro reto', reason: 'Siguiente paso.',
      evidence: [], family: 'NEXT', policyVersion: 'hibrido-v2', reasonCodes: [], concept: null, factors: [],
    }],
  }));
  await mockChoice(page, captured);
  let genericPayload: { problemId: number; review: boolean } | undefined;
  await page.route('**/api/v1/sessions', async (route: Route) => {
    if (route.request().method() !== 'POST') return route.continue();
    genericPayload = route.request().postDataJSON() as { problemId: number; review: boolean };
    await route.fulfill({ contentType: 'application/json', body: JSON.stringify(sessionStub(true)) });
  });

  await page.goto('/#/plan');
  await page.getByRole('button', { name: /Iniciar repaso del reto 595/ }).click();

  await expect.poll(() => genericPayload).toMatchObject({ problemId, review: true });
  expect(captured.payload).toBeUndefined();
  await expectRepasoWithoutPreviousDraft(page);
});

test('Progreso: un candidato REVIEW sin capturar enlaza con el borrador oculto', async ({ page }) => {
  await mockDashboard(page, dashboardStub({ decisionId, suggestions: [] }));
  await page.route('**/api/v1/learning/hybrid/shadow', route => route.fulfill({
    contentType: 'application/json',
    body: JSON.stringify({
      policyVersion: 'hibrido-v2', computedAt: '2026-12-14T10:00:00Z',
      families: [{
        family: 'REVIEW',
        v2Suggestion: { ...reviewSuggestion('recomendaciones-v2') },
        totalCandidates: 1, truncated: false,
        hybrid: [{ problemId, title: '¿En qué volumen?', score: 0.5, factors: [] }],
      }],
    }),
  }));

  await page.goto('/#/progreso');
  await page.getByRole('button', { name: 'Consultar comparación' }).click();
  await page.locator('summary', { hasText: '595' }).click();
  await expect(page.getByRole('link', { name: /Abrir reto #595/ }))
    .toHaveAttribute('href', `#/reto/${problemId}?repaso=1`);
});

test('Plan: si la vinculación del repaso falla, muestra el error en el Plan y no navega', async ({ page }) => {
  const captured: { payload?: ChoicePayload; calls: number } = { calls: 0 };
  await mockDashboard(page, dashboardStub({ decisionId, suggestions: [reviewSuggestion()] }));
  await mockChoice(page, captured, true);
  let genericCalls = 0;
  await page.route('**/api/v1/sessions', async (route: Route) => {
    if (route.request().method() !== 'POST') return route.continue();
    genericCalls += 1;
    await route.fulfill({ contentType: 'application/json', body: JSON.stringify(sessionStub(true)) });
  });

  await page.goto('/#/plan');
  const start = page.getByRole('button', { name: /Iniciar repaso del reto 595/ });
  await start.click();

  await expect(page.getByRole('alert')).toContainText(conflictDetail);
  await expect(page.getByRole('heading', { name: 'Repasos pendientes' })).toBeVisible();
  expect(page.url()).toContain('/plan');
  expect(genericCalls).toBe(0);
  await expect(start).toBeEnabled();
});
