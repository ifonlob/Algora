import { expect, test } from '@playwright/test';
import type { APIRequestContext } from '@playwright/test';

// Aislamiento entre specs (#108): otra spec puede dejar una sesión activa
// (p. ej. el repaso final de flujo-real). Se cierra por API antes de medir
// líneas base; las aserciones posteriores son deltas, no absolutos de BD vacía.
async function finishActiveSession(request: APIRequestContext) {
  const dashboard = await (await request.get('/api/v1/dashboard')).json();
  if (!dashboard.active) return;
  const generation = (await (await request.get('/api/v1/workspace')).json()).generation;
  const closed = await request.put(`/api/v1/sessions/${dashboard.active.id}`, {
    headers: { 'X-RetoLab': '1', 'X-RetoLab-Workspace': generation },
    data: { reflection: '', autonomous: false, scheduleReview: false, code: '// limpieza entre pruebas', language: 'JAVA' },
  });
  expect(closed.ok(), 'limpieza: cerrar la sesión activa heredada').toBeTruthy();
}

// Issue #108, contra una instancia desechable real (sin dobles de ruta salvo
// el formulario externo del juez): confirmar el AC cierra la sesión vinculada
// en la misma operación, captura una única observación (BKT/Elo +1) y el reto
// deja de estar abierto/pendiente en Inicio, también tras recargar.
test('confirmar AC tras preparar el envío sin sesión: re-vincula, cierra y captura una vez', async ({ page, context, request }) => {
  test.setTimeout(120_000);
  const api = '/api/v1';
  const get = async (path: string) => {
    const response = await request.get(api + path);
    expect(response.ok()).toBeTruthy();
    return response.json();
  };
  const generation = (await get('/workspace')).generation;
  const headers = { 'X-RetoLab': '1', 'X-RetoLab-Workspace': generation };
  await finishActiveSession(request);
  const officialsBefore = (await get('/problems/595/official')).length as number;
  const observationsBefore = (await get('/learning-observations?problemId=595')).length as number;

  // Clasificación revisada personal para que la captura sea elegible (BKT).
  const detail = await get('/problems/595');
  const study = await request.put('/api/v1/problems/595/study', { headers, data: {
    ...detail.study,
    classification: { level: 1, concepts: ['Bucles'], prerequisites: [], reason: 'Clasificación sintética E2E', confidence: 'ALTA' },
  } });
  expect(study.ok()).toBeTruthy();

  const bktBefore = ((await get('/learning/bkt/shadow')).states
    .find((s: { concept: string }) => s.concept === 'Bucles')?.observations ?? 0) as number;
  const eloBefore = (await get('/learning/elo/shadow')).counts.applied as number;

  const code = '// solucion sintetica para confirmar el AC';
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  await page.goto('/#/reto/595');
  await expect(editor).toBeVisible();
  await editor.focus();
  await page.keyboard.press('Control+a');
  await page.keyboard.insertText(code);
  await expect.poll(async () => (await get('/problems/595/draft')).code).toBe(code);

  // Preparar el envío ANTES de abrir la sesión: la instantánea nace sin
  // sessionId (el escenario del bug). El juez externo se simula por ruta.
  await context.route('https://aceptaelreto.com/**', route => route.fulfill({ body: 'Juez simulado' }));
  const popup = context.waitForEvent('page');
  await page.getByRole('button', { name: 'Enviar al juez', exact: true }).click();
  await expect(await popup).toHaveURL(/send\.php\?id=595/);
  await popup.then(p => p.close());

  // Abrir la sesión ya con el envío preparado y confirmar el AC.
  await page.getByRole('button', { name: 'Iniciar o retomar sesión' }).click();
  await expect(page.getByText(/Sesión abierta ·/)).toBeVisible();
  await expect.poll(async () => (await get('/dashboard')).active).toBeTruthy();
  const session = (await get('/dashboard')).active;
  await page.getByRole('button', { name: 'Confirmar AC', exact: true }).click();
  await expect(page.getByText(/Al registrar el AC se (?:intentará cerrar|cerrará) la sesión actual/)).toBeVisible();
  await page.getByRole('dialog').getByLabel(/Reflexión \(opcional\)/).fill('Reflexión sintética del AC confirmado.');
  await page.getByRole('dialog').getByLabel(/Confirmo que revisé el veredicto/).check();
  const response = page.waitForResponse(r => r.url().endsWith('/confirm') && r.request().method() === 'POST');
  await page.getByRole('dialog').getByRole('button', { name: 'Sí, registrar AC de hoy' }).click();
  const confirmResponse = await response;
  const payload = confirmResponse.request().postDataJSON();
  expect(payload).toMatchObject({
    attested: true,
    verdict: 'AC',
    sessionId: session.id,
    close: true,
    autonomous: false,
    scheduleReview: false,
  });
  expect(payload.clientOperationId).toBeTruthy();

  // La sesión se cerró con la confirmación: sin barra de cierre ni activa.
  await expect(page.getByText(/Aceptación del juez \(AC\) registrada/)).toBeVisible();
  await expect(page.getByText(/La sesión actual se ha cerrado/)).toBeVisible();
  await expect(page.getByText('Terminar sesión y reflexionar')).toHaveCount(0);
  await expect.poll(async () => (await get('/dashboard')).active).toBeNull();
  expect(await get('/problems/595/official')).toHaveLength(officialsBefore + 1);
  const observations = await get('/learning-observations?problemId=595');
  expect(observations).toHaveLength(observationsBefore + 1);
  expect(observations.find((o: { sessionId: string }) => o.sessionId === session.id))
    .toMatchObject({ sessionId: session.id, decision: 'INCLUDED', category: 'ASSISTED_SOLVED' });
  expect(await get('/problems/595')).toMatchObject({ study: { reviewAt: null } });
  await expect.poll(async () => ((await get('/learning/bkt/shadow')).states
    .find((s: { concept: string }) => s.concept === 'Bucles')?.observations ?? 0)).toBe(bktBefore + 1);
  expect((await get('/learning/elo/shadow')).counts.applied).toBe(eloBefore + 1);

  // Reintento idempotente: ni otro oficial ni otra observación/BKT.
  const retry = await request.post(confirmResponse.url(), { headers, data: payload });
  expect((await retry.json()).official.id).toBe((await confirmResponse.json()).official.id);
  expect(await get('/problems/595/official')).toHaveLength(officialsBefore + 1);
  expect(await get('/learning-observations?problemId=595')).toHaveLength(observationsBefore + 1);

  // Persistencia tras recargar: sin sesión abierta y con el AC visible.
  await page.reload();
  await expect(editor).toBeVisible();
  await expect(page.getByText('Terminar sesión y reflexionar')).toHaveCount(0);
  await expect(page.getByText(/Oficial: AC declarado/)).toBeVisible();
  expect((await get('/dashboard')).active).toBeNull();

  // Inicio: ya no hay sesión abierta ni repaso pendiente de este reto.
  await page.getByRole('link', { name: 'Inicio', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Qué practicar ahora' })).toBeVisible();
  await expect(page.getByText('Sesión abierta')).toHaveCount(0);
  await expect(page.getByText('Estás al día')).toBeVisible();
});

test('confirmación rápida desde Historial también cierra la sesión vinculada', async ({ page, request }) => {
  test.setTimeout(120_000);
  const api = '/api/v1';
  const get = async (path: string) => {
    const response = await request.get(api + path);
    expect(response.ok()).toBeTruthy();
    return response.json();
  };
  await finishActiveSession(request);
  const observationsBefore = (await get('/learning-observations?problemId=595')).length as number;
  const bktBefore = ((await get('/learning/bkt/shadow')).states
    .find((s: { concept: string }) => s.concept === 'Bucles')?.observations ?? 0) as number;

  await page.goto('/#/reto/595');
  await page.getByRole('button', { name: 'Iniciar o retomar sesión' }).click();
  await expect(page.getByText(/Sesión abierta ·/)).toBeVisible();
  await expect.poll(async () => (await get('/dashboard')).active).toBeTruthy();
  const session = (await get('/dashboard')).active;

  await page.getByRole('button', { name: 'Historial', exact: true }).click();
  await page.getByLabel('Nombre de la alternativa').fill(`Revisión AC ${Date.now()}`);
  await page.getByRole('button', { name: 'Guardar revisión' }).click();
  await expect(page.getByText('Revisión guardada.')).toBeVisible();
  const quick = page.locator('.history').getByRole('button', { name: 'Confirmar aceptación del juez', exact: true });
  await quick.click();
  const response = page.waitForResponse(r => r.url().endsWith('/official?includeClose=true') && r.request().method() === 'POST');
  await page.getByRole('button', { name: 'Sí, registrar AC de hoy' }).click();
  const declaration = await response;
  const payload = declaration.request().postDataJSON();
  expect(await declaration.json()).toMatchObject({
    official: { revisionId: payload.revisionId, sessionId: session.id }, closedSessionId: session.id, closeReason: 'CLOSED',
  });
  expect(payload).toMatchObject({ verdict: 'AC', sessionId: session.id });
  await expect(page.getByRole('status').filter({ hasText: /AC declarado para la revisión/ }))
    .toContainText(/cerrado con esta revisión/);

  await expect.poll(async () => (await get('/dashboard')).active).toBeNull();
  await expect(page.getByText('Terminar sesión y reflexionar')).toHaveCount(0);
  const observations = await get('/learning-observations?problemId=595');
  expect(observations).toHaveLength(observationsBefore + 1);
  expect(observations.find((o: { sessionId: string }) => o.sessionId === session.id))
    .toMatchObject({ sessionId: session.id, decision: 'INCLUDED' });
  await expect.poll(async () => ((await get('/learning/bkt/shadow')).states
    .find((s: { concept: string }) => s.concept === 'Bucles')?.observations ?? 0)).toBe(bktBefore + 1);

  // La recuperación de sesiones ya cerradas por confirmación no hace nada.
  const generation = (await get('/workspace')).generation;
  const recovered = await request.post('/api/v1/learning/recover-confirmed-ac',
    { headers: { 'X-RetoLab': '1', 'X-RetoLab-Workspace': generation }, data: {} });
  expect(recovered.ok()).toBeTruthy();
  expect(await recovered.json()).not.toContain(session.id);
  expect(await get('/learning-observations?problemId=595')).toHaveLength(observationsBefore + 1);
});
