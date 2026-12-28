import { expect, test } from '@playwright/test';
import type { Route } from '@playwright/test';

// Fase 6 (#60), flujo de práctica sobre dobles. Sigue el patrón de
// adaptive-decision.spec.ts: se interceptan las respuestas que determinan el
// contrato visible (dashboard/main, choice, /dashboard del editor, official y
// el cierre de sesión) y el resto —problema 595, editor y guardado de la
// revisión— es la instancia desechable real de CI. Los dobles acreditan el
// comportamiento de pantalla bajo esos estímulos, no la persistencia backend.

const decisionId = '11111111-1111-4111-8111-111111111111';
const problemId = 595;
const sessionId = '22222222-2222-4222-8222-222222222222';

function sessionStub(finished = false) {
  return {
    id: sessionId, problemId, goal: 'Objetivo de prueba', minutes: 30, review: false,
    reflection: null, autonomous: null, startedAt: '2026-12-15T10:00:00Z',
    finishedAt: finished ? '2026-12-15T10:30:00Z' : null, revisionId: null,
  };
}

function dashboardStub(options: { active?: unknown; suggestions?: unknown[]; fallbackFamilies?: string[] } = {}) {
  return {
    resume: null, reviews: [], suggestions: options.suggestions ?? [], skills: [], observations: [],
    active: options.active ?? null,
    week: { executions: 0, hints: 0, reflections: 0, reviews: 0, corrections: 0 },
    recommenderPolicy: 'hibrido-v2', fallbackFamilies: options.fallbackFamilies ?? [], decisionId,
  };
}

function nextSuggestion(reason: string) {
  return {
    kind: 'Siguiente desafío', problemId, title: '¿En qué volumen?', reason,
    evidence: [], family: 'NEXT', policyVersion: 'hibrido-v2', reasonCodes: [], concept: null, factors: [],
  };
}

function todayInput() {
  const now = new Date();
  return new Date(now.getTime() - now.getTimezoneOffset() * 60000).toISOString().slice(0, 10);
}

test('flujo completo: Inicio → editor → confirmar AC → cerrar sesión sin repaso → Inicio actualizado', async ({ page }) => {
  let updated = false;
  let sessionActive = true;
  let choicePayload: { family: string; source: string; problemId: number } | undefined;
  let finishPayload: { scheduleReview?: boolean } | undefined;
  let officialPayload: { revisionId: string; verdict: string; date: string; reference: string } | undefined;
  let officialList: unknown[] = [];

  await page.route('**/api/v1/learning/experiment/dashboard/main', async route => {
    const suggestions = [nextSuggestion(updated
      ? 'Recomendación actualizada tras cerrar la sesión.'
      : 'Motivo anterior al cierre de la sesión.')];
    await route.fulfill({ contentType: 'application/json', body: JSON.stringify(dashboardStub({ suggestions })) });
  });
  await page.route('**/api/v1/learning/experiment/decisions/*/choice', async (route: Route) => {
    choicePayload = route.request().postDataJSON();
    await route.fulfill({ contentType: 'application/json', body: JSON.stringify(sessionStub()) });
  });
  await page.route(/\/api\/v1\/dashboard(\?.*)?$/, async route => {
    const body = dashboardStub({ active: sessionActive ? sessionStub() : null });
    await route.fulfill({ contentType: 'application/json', body: JSON.stringify(body) });
  });
  await page.route(url => url.pathname === `/api/v1/problems/${problemId}/official`, async (route: Route) => {
    if (route.request().method() === 'POST') {
      officialPayload = route.request().postDataJSON();
      const item = {
        id: '33333333-3333-4333-8333-333333333333', revisionId: officialPayload!.revisionId,
        verdict: 'AC', date: officialPayload!.date, reference: officialPayload!.reference, provenance: 'DECLARADO',
      };
      officialList = [item];
      await route.fulfill({ status: 201, json: { official: item, closedSessionId: null, closeReason: 'REPLAY', fresh: false } });
      return;
    }
    await route.fulfill({ contentType: 'application/json', body: JSON.stringify(officialList) });
  });
  await page.route(`**/api/v1/sessions/${sessionId}`, async (route: Route) => {
    finishPayload = route.request().postDataJSON();
    sessionActive = false;
    updated = true;
    await route.fulfill({ contentType: 'application/json', body: JSON.stringify(sessionStub(true)) });
  });

  // Inicio: practicar la recomendación vincula la sesión y abre el editor.
  await page.goto('/#/');
  await page.getByRole('button', { name: 'Practicar ¿En qué volumen?' }).click();
  await expect.poll(() => choicePayload).toEqual({ family: 'NEXT', source: 'HYBRID', problemId });
  await expect(page).toHaveURL(new RegExp(`/reto/${problemId}$`));
  await expect(page.getByRole('textbox', { name: 'Código Java' })).toBeVisible();

  // Guardar una revisión real y seleccionarla para la confirmación rápida de AC.
  await page.getByRole('button', { name: 'Historial', exact: true }).click();
  await page.getByLabel('Nombre de la alternativa').fill(`Revisión flujo ${Date.now()}`);
  await page.getByRole('button', { name: 'Guardar revisión' }).click();
  await expect(page.getByText('Revisión guardada.')).toBeVisible();
  const revisionSelect = page.getByLabel('Revisión para comparar');
  await expect.poll(() => revisionSelect.inputValue()).not.toBe('');
  const selectedRevision = await revisionSelect.inputValue();

  // Confirmación visible en dos pasos: registra AC de hoy sin tocar el formulario genérico.
  const quickAc = page.locator('.history').getByRole('button', { name: 'Confirmar aceptación del juez', exact: true });
  await expect(quickAc).toBeEnabled();
  await quickAc.click();
  await expect(page.getByText(/Vas a registrar el AC de la revisión seleccionada con fecha de hoy/)).toBeVisible();
  await page.getByRole('button', { name: 'Sí, registrar AC de hoy' }).click();
  await expect.poll(() => officialPayload).toMatchObject({
    revisionId: selectedRevision, verdict: 'AC', date: todayInput(),
  });
  await expect(page.getByRole('status').filter({ hasText: /AC declarado para la revisión/ }))
    .toContainText(/no se pudo confirmar el cierre/i);
  await expect(page.getByText('AC · Declarado por mí')).toBeVisible();
  await expect(page.getByText(new RegExp(`Oficial: AC declarado · revisión ${selectedRevision.slice(0, 8)}`))).toBeVisible();

  // Cerrar la sesión sin programar repaso.
  await page.getByText('Terminar sesión y reflexionar').click();
  await page.getByRole('checkbox', { name: /Programar el próximo repaso/ }).uncheck();
  await page.getByRole('button', { name: 'Cerrar sesión' }).click();
  await expect.poll(() => finishPayload).toMatchObject({ scheduleReview: false });
  await expect(page.getByText('Terminar sesión y reflexionar')).toHaveCount(0);

  // Al volver a Inicio, la recomendación mostrada es la actualizada.
  await page.getByRole('link', { name: 'Inicio', exact: true }).click();
  await expect(page.getByText('Recomendación actualizada tras cerrar la sesión.')).toBeVisible();
});

test('Plan: si GET /sessions falla muestra error con reintento y solo tras éxito el vacío', async ({ page }) => {
  let failSessions = true;
  await page.route('**/api/v1/sessions', async (route: Route) => {
    if (route.request().method() !== 'GET') return route.continue();
    if (failSessions) {
      await route.fulfill({
        status: 500, contentType: 'application/json',
        body: JSON.stringify({ detail: 'Fallo simulado al consultar las sesiones.', code: 'error_servicio' }),
      });
      return;
    }
    await route.fulfill({ contentType: 'application/json', body: '[]' });
  });

  await page.goto('/#/plan');
  const section = page.locator('section', { has: page.getByRole('heading', { name: 'Sesiones recientes' }) });
  await expect(section.getByRole('alert')).toContainText('Fallo simulado al consultar las sesiones.');
  await expect(section.getByText('Aún no hay sesiones cerradas.')).toHaveCount(0);

  failSessions = false;
  await section.getByRole('button', { name: 'Reintentar' }).click();
  await expect(section.getByText('Aún no hay sesiones cerradas.')).toBeVisible();
});

test('editor: si la consulta de sesión/dashboard falla, muestra estado propio con reintento', async ({ page }) => {
  let failDashboard = true;
  await page.route(/\/api\/v1\/dashboard(\?.*)?$/, async (route: Route) => {
    if (failDashboard) {
      await route.fulfill({
        status: 500, contentType: 'application/json',
        body: JSON.stringify({ detail: 'Fallo simulado del dashboard.', code: 'error_servicio' }),
      });
      return;
    }
    await route.fulfill({
      contentType: 'application/json',
      body: JSON.stringify(dashboardStub({ active: null })),
    });
  });

  await page.goto(`/#/reto/${problemId}`);
  await expect(page.getByRole('textbox', { name: 'Código Java' })).toBeVisible();
  await expect(page.getByText(/No se pudo comprobar si hay una sesión abierta para cerrar\. Reintenta la consulta\./)).toBeVisible();

  failDashboard = false;
  await page.getByRole('button', { name: /Reintentar consulta de sesión/ }).click();
  await expect(page.getByText(/No se pudo comprobar si hay una sesión abierta para cerrar\. Reintenta la consulta\./)).toHaveCount(0);
});

test('Inicio en modo sin pistas: el motivo visible no nombra conceptos ni niveles', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('retolab:display:v1', JSON.stringify({ theme: 'light', font: 14, blind: true }));
  });
  const suggestions = [
    {
      ...nextSuggestion('Necesitas reforzar CONCEPTOMARCA en un nivel Intermedio alto según tu estimación.'),
      concept: 'CONCEPTOMARCA',
    },
    {
      kind: 'Refuerzo', problemId: 116, title: 'Otro reto', evidence: [], family: 'REINFORCE',
      policyVersion: 'recomendaciones-v2', reasonCodes: [], concept: 'CONCEPTOMARCA', factors: [],
      reason: 'SUGERENCIA_CONVENCIONAL_CONCEPTOMARCA: practica ese concepto de nivel Básico.',
    },
  ];
  await page.route('**/api/v1/learning/experiment/dashboard/main', route => route.fulfill({
    contentType: 'application/json', body: JSON.stringify(dashboardStub({ suggestions })),
  }));

  await page.goto('/#/');
  await expect(page.getByText(/El motivo concreto está oculto mientras dure el modo sin pistas/)).toHaveCount(2);
  const bodyText = await page.locator('body').innerText();
  expect(bodyText).not.toContain('CONCEPTOMARCA');
  expect(bodyText).not.toContain('SUGERENCIA_CONVENCIONAL');
  expect(bodyText).not.toContain('Intermedio alto');
  expect(bodyText).not.toContain('hibrido-v2');
});

test('Inicio: fallback ALL y sugerencias vacías se explican sin nombres técnicos ni pantalla muda', async ({ page }) => {
  await page.route('**/api/v1/learning/experiment/dashboard/main', route => route.fulfill({
    contentType: 'application/json',
    body: JSON.stringify({
      ...dashboardStub({ suggestions: [], fallbackFamilies: ['ALL'] }),
      decisionId: null,
    }),
  }));

  await page.goto('/#/');
  await expect(page.getByText(/motor adaptativo no está disponible temporalmente/)).toBeVisible();
  await expect(page.getByText('Aún sin recomendaciones')).toBeVisible();
  await expect(page.getByRole('link', { name: /Explorar catálogo/ }).first()).toBeVisible();
  expect(await page.locator('body').innerText()).not.toContain('DataAccessException');
});
