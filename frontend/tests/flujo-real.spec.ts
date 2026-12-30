import { expect, test } from '@playwright/test';
import type { APIRequestContext } from '@playwright/test';
import type { Dashboard, Session } from '../src/types';

// Aislamiento entre specs (#108): otra spec (o una corrida anterior de esta)
// puede dejar una sesión activa. Se cierra por API al empezar los tests que
// la suponen inexistente; los contadores compartidos se comparan por delta.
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

// Exclusivo de una instancia desechable recién sembrada con muestras y runner.
const generation = process.env.ALGORA_E2E_GENERATION;
test.skip(!generation, 'Indica la generación del cuaderno desechable.');

test('repaso directo: solo se puede escribir tras identificar la sesión', async ({ page, request }) => {
  expect((await (await request.get('/api/v1/workspace')).json()).generation).toBe(generation);
  await finishActiveSession(request);
  await page.goto('/#/reto/621?repaso=1');
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  await expect(editor).toContainText('public class solution');
  await editor.press('Control+a');
  await editor.press('X');
  await expect(editor).toContainText('public class solution');
  await expect(page.getByRole('button', { name: 'Notas', exact: true })).toBeDisabled();
});

test('Inicio → cambiar de sesión → plantilla → ejecución → declaración y cierre reales', async ({ page, context, request }) => {
  test.setTimeout(120_000);
  const api = '/api/v1';
  const get = async (path: string) => {
    const response = await request.get(api + path);
    expect(response.ok()).toBeTruthy();
    return response.json();
  };
  expect((await get('/workspace')).generation).toBe(generation);
  await finishActiveSession(request);
  const eloBefore = (await get('/learning/elo/shadow')).counts.applied as number;
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  const button = (name: string) => page.getByRole('button', { name, exact: true });
  const go = (name: string) => page.getByRole('link', { name, exact: true }).click();
  const change = async (code: string) => {
    await editor.focus();
    await page.keyboard.press('Control+a');
    await page.keyboard.insertText(code);
    await expect.poll(async () => (await get('/problems/116/draft')).code).toBe(code);
  };
  await page.goto('/');
  const choice = page.waitForResponse(r => r.url().endsWith('/choice'));
  await button('Practicar ¡Hola mundo!').click();
  const a = await (await choice).json();
  expect(a.problemId).toBe(116);
  await change('// trabajo de A');
  await go('Plan de práctica');
  await page.getByLabel('ID del reto').fill('217', { timeout: 5000 });
  await button('Iniciar sesión').click();
  await button('Suspender y cambiar').click();
  await expect(page).toHaveURL(/reto\/217$/);
  await page.reload();
  await expect(page.getByText(/Sesión abierta ·/)).toBeVisible();
  await go('Inicio');
  await button('Retomar #116').click();
  await button('Suspender y cambiar').click();
  await expect(editor).toHaveText('// trabajo de A');
  expect((await get('/dashboard')).active.id).toBe(a.id);
  expect(await get('/learning-observations?problemId=116')).toEqual([]);
  await page.getByText('Plantillas', { exact: true }).click();
  await page.locator('.editor-foot').getByRole('combobox', { name: 'Esquema' }).selectOption('COUNT');
  const confirmDlg = page.getByRole('dialog');
  await expect(confirmDlg).toBeVisible();
  await confirmDlg.getByRole('button', { name: 'Aplicar plantilla' }).click();
  await expect(editor).toContainText('numeroCasos');
  const saved = (await get('/problems/116/revisions'))[0];
  expect((await get(`/problems/116/revisions/${saved.id}`)).code).toBe('// trabajo de A');
  const code = `import java.util.Scanner;
public class solution {
  public static void main(String[] args) {
    for (int n = new Scanner(System.in).nextInt(); n > 0; n--) System.out.println("Hola mundo.");
  }
}`;
  await change(code);
  await page.getByRole('button', { name: /Ejecutar muestras/ }).click();
  await expect.poll(async () => {
    const run = (await get('/problems/116/runs'))[0];
    return run && (await get(`/runs/${run.id}`)).cases[0]?.result?.outcome;
  }, { timeout: 30000 }).toBe('MATCH');
  await context.route('https://aceptaelreto.com/**', route => route.fulfill({ body: 'Juez simulado' }));
  const popup = context.waitForEvent('page');
  await button('Enviar al juez').click();
  await expect(await popup).toHaveURL(/send\.php\?id=116/);
  const sent = (await get('/problems/116/revisions'))[0];
  expect((await get(`/problems/116/revisions/${sent.id}`)).code).toBe(code);
  await change(code + '\n// edición posterior');
  await page.reload();
  await button('Confirmar AC').click();
  await expect(page.getByText(/Revisión anterior ·/)).toBeVisible();
  // #108: la confirmación del AC cierra la sesión en la misma operación; la
  // declaración de cierre (reflexión/autonomía) va en el propio diálogo.
  await page.getByRole('dialog').getByLabel(/Reflexión \(opcional\)/).fill('He practicado la lectura y la repetición del saludo.');
  await page.getByRole('dialog').getByLabel(/Puedo volver a explicar/).check();
  await page.getByRole('dialog').getByLabel(/Confirmo que revisé el veredicto/).check();
  const response = page.waitForResponse(r => r.url().endsWith('/confirm') && r.request().method() === 'POST');
  await page.getByRole('dialog').getByRole('button', { name: 'Sí, registrar AC de hoy' }).click();
  const confirm = await response;
  const payload = confirm.request().postDataJSON();
  expect(payload).toMatchObject({ attested: true, sessionId: a.id, verdict: 'AC', close: true, autonomous: true, scheduleReview: false });
  expect(payload.clientOperationId).toBeTruthy();
  await expect(page.getByText(/Aceptación del juez \(AC\) registrada/)).toBeVisible();
  await expect.poll(async () => (await get('/dashboard')).active).toBeNull();
  await expect(page.getByText('Terminar sesión y reflexionar')).toHaveCount(0);
  const retry = await request.post(confirm.url(), { headers: { 'X-RetoLab': '1', 'X-RetoLab-Workspace': generation! }, data: payload });
  const confirmBody = await confirm.json();
  expect(confirmBody.official.revisionId).toBe(sent.id);
  expect((await retry.json()).official.id).toBe(confirmBody.official.id);
  expect(await get('/problems/116/official')).toHaveLength(1);
  const observations = await get('/learning-observations?problemId=116');
  expect(observations).toHaveLength(1);
  expect(observations[0]).toMatchObject({ sessionId: a.id, decision: 'INCLUDED', category: 'AUTONOMOUS_SOLVED' });
  expect(observations[0].evidence.some((e: { officialId?: string }) => e.officialId)).toBeTruthy();
  expect(observations[0].evidence.some((e: { attemptId?: string }) => e.attemptId)).toBeTruthy();
  expect(observations[0].evidence).toHaveLength(1);
  const bkt = await get('/learning/bkt/shadow');
  const state = bkt.states.find((s: { lastSessionId: string }) => s.lastSessionId === a.id);
  expect(state).toBeTruthy();
  expect(state.observations).toBeGreaterThanOrEqual(1);
  expect(state.correct).toBeGreaterThanOrEqual(1);
  const elo = await get('/learning/elo/shadow');
  expect(elo.counts.applied).toBe(eloBefore + 1);
  expect(elo.problems.some((p: { sessionId: string }) => p.sessionId === a.id)).toBeTruthy();
  const hybrid = await get('/learning/hybrid/shadow');
  const next = hybrid.families.find((f: { family: string }) => f.family === 'NEXT');
  const candidate = next.hybrid.find((c: { primaryConcept: string }) => c.primaryConcept === state.concept);
  expect(candidate.factors.find((f: { name: string }) => f.name === 'necesidad').value)
    .toBeCloseTo(1 - state.mastery);
  expect((await get('/learning/fsrs/shadow')).totalProblems).toBe(0);
  expect((await get('/problems/116')).study.reviewAt).toBeNull();
  await go('Inicio');
  await expect(page.getByRole('heading', { name: 'Qué practicar ahora' })).toBeVisible();
  expect((await get('/learning/experiment/dashboard/main')).recommenderPolicy).toBe('hibrido-v2');
  console.log({ session: a.id, revision: sent.id, operation: payload.clientOperationId, observation: observations.find((o: { sessionId: string }) => o.sessionId === a.id)?.id });
});

test('plantillas en los tres lenguajes y recuperación de vacío intencional', async ({ page, request }) => {
  expect((await (await request.get('/api/v1/workspace')).json()).generation).toBe(generation);
  const drafts = async () => (await (await request.get('/api/v1/problems/595')).json()).drafts;
  // Sin suponer borrador virgen: otra spec puede haber practicado el 595.
  const revisionsBefore = (await (await request.get('/api/v1/problems/595/revisions')).json()).length as number;
  await page.goto('/#/reto/595');
  await page.getByText('Plantillas', { exact: true }).click();
  const scheme = page.getByRole('combobox', { name: 'Esquema' });
  const language = page.getByRole('combobox', { name: 'Lenguaje' });
  const editor = page.getByRole('textbox', { name: /^Código / });
  const dialogs: string[] = [];
  page.on('dialog', async d => { dialogs.push(d.message()); await d.dismiss(); });
  const apply = page.getByRole('dialog').getByRole('button', { name: 'Aplicar plantilla' });
  async function expectTemplate(text: string) {
    // Un borrador previo requiere confirmación; una plantilla intacta cambia directamente.
    await expect(apply.or(editor.filter({ hasText: text })).first()).toBeVisible();
    if (await apply.isVisible()) await apply.click();
    await expect(editor).toContainText(text);
  }
  for (const lang of ['JAVA', 'C', 'CPP']) {
    await language.selectOption(lang);
    for (const [value, java, c] of [
      ['EOF', '!in.hasNext()', 'resolverCaso debe consumir'],
      ['SENTINEL', 'valor == 0', 'primero == 0'],
      ['SENTINEL_MULTI', 'segundo == 0', 'segundo == 0'],
      ['GENERIC', 'Revisa cómo termina', 'Revisa cómo termina'],
      ['SINGLE', 'static void casoDePrueba()', 'resolverCaso('],
      ['COUNT', 'int numeroCasos', 'int casos'],
    ]) {
      await scheme.selectOption(value);
      await expectTemplate(lang === 'JAVA' ? java : c);
      await expect(scheme).toHaveValue(value);
      if (value === 'SINGLE') await expect(editor).not.toContainText('Revisa cómo termina');
    }
    if (lang === 'JAVA') {
      await page.getByLabel(/BufferedReader/).check();
      await expectTemplate('static Lector in;');
    }
    await expect.poll(async () => (await drafts())[lang].code).toContain(lang === 'JAVA' ? 'static Lector in;' : 'int casos');
  }
  expect(dialogs).toEqual([]);
  await page.reload();
  await expect(editor).toContainText('std::cin');
  await language.selectOption('C');
  await expect(editor).toContainText('scanf');
  await language.selectOption('JAVA');
  await expect(editor).toContainText('static Lector in;');
  await editor.focus();
  await page.keyboard.press('Control+a');
  await page.keyboard.press('Backspace');
  await expect.poll(async () => (await drafts()).JAVA.code).toBe('');
  await page.reload();
  await expect(editor).toHaveText('');
  await page.getByText('Plantillas', { exact: true }).click();
  await scheme.selectOption('EOF');
  await expect(apply).toBeVisible();
  await apply.click();
  await expect(editor).toContainText('!in.hasNext()');
  expect(dialogs).toEqual([]);
  const revisions = (await (await request.get('/api/v1/problems/595/revisions')).json());
  expect(revisions.length).toBeGreaterThanOrEqual(revisionsBefore + 1);
  expect((await (await request.get(`/api/v1/problems/595/revisions/${revisions[0].id}`)).json()).code).toBe('');
});

test('AC sin ejecución local: un único testigo, sin inferir autonomía ni recuerdo', async ({ page, request }) => {
  const get = async (path: string) => (await request.get('/api/v1' + path)).json();
  expect((await get('/workspace')).generation).toBe(generation);
  await finishActiveSession(request);
  const observationsBefore = (await get('/learning-observations?problemId=635')).length as number;
  const before = (await get('/learning/elo/shadow')).counts.applied;
  await page.goto('/#/plan');
  await page.getByLabel('ID del reto').fill('635');
  await page.getByRole('button', { name: 'Iniciar sesión' }).click();
  await expect(page.getByText(/Sesión abierta ·/)).toBeVisible();
  const session = (await get('/dashboard')).active;
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  await editor.press('Control+a');
  await page.keyboard.insertText('public class solution { /* declaración de prueba */ }');
  await page.getByRole('button', { name: 'Historial', exact: true }).click();
  const quick = page.locator('header.workbench-header').getByRole('button', { name: 'Confirmar AC', exact: true });
  await quick.click();
  await page.getByRole('dialog').getByRole('button', { name: 'Cancelar' }).click();
  expect(await get('/problems/635/revisions')).toEqual([]);
  await quick.click();
  await page.getByRole('button', { name: 'Sí, registrar AC de hoy' }).click();
  await expect(page.getByText('AC · Declarado por mí')).toBeVisible();
  // #108: sin declaración en el diálogo, la sesión se cierra como asistida y
  // sin programar repaso; ya no hay cierre manual posterior.
  await expect.poll(async () => (await get('/dashboard')).active).toBeNull();
  await expect(page.getByText('Terminar sesión y reflexionar')).toHaveCount(0);
  const official = (await get('/problems/635/official'))
    .find((o: { sessionId: string }) => o.sessionId === session.id);
  const observations635 = await get('/learning-observations?problemId=635');
  expect(observations635).toHaveLength(observationsBefore + 1);
  expect(observations635.find((o: { sessionId: string }) => o.sessionId === session.id)).toMatchObject({
    sessionId: session.id, category: 'ASSISTED_SOLVED', autonomous: false, decision: 'INCLUDED',
    evidence: [{ officialId: official.id, outcome: 'AC' }],
  });
  expect((await get('/learning/bkt/shadow')).states.some((s: {lastSessionId: string}) => s.lastSessionId === session.id)).toBe(true);
  expect((await get('/learning/elo/shadow')).counts.applied).toBe(before + 1);
  expect((await get('/learning/fsrs/shadow')).totalProblems).toBe(0);
});

test('sesión abandonada, Inicio, Catálogo, repaso suspendido y pestaña obsoleta', async ({ page, request, context }) => {
  const get = async (path: string) => (await request.get('/api/v1' + path)).json();
  expect((await get('/workspace')).generation).toBe(generation);
  await finishActiveSession(request);
  const headers = { 'X-RetoLab': '1', 'X-RetoLab-Workspace': generation! };
  const start = await request.post('/api/v1/sessions', { headers,
    data: { problemId: 621, goal: 'Repaso', minutes: 25, review: true } });
  expect(start.status()).toBe(201);
  const review = await start.json();
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  const button = (name: string) => page.getByRole('button', { name, exact: true });
  await page.goto('/#/reto/621?repaso=1');
  await editor.press('Control+a');
  await page.keyboard.insertText('// SOLO REPASO 621');
  await expect(editor).toContainText('SOLO REPASO 621');
  await page.getByText('Plantillas', { exact: true }).click();
  await page.getByRole('combobox', { name: 'Esquema' }).selectOption('EOF');
  const reviewDlg = page.getByRole('dialog');
  await expect(reviewDlg).toBeVisible();
  await reviewDlg.getByRole('button', { name: 'Aplicar plantilla' }).click();
  await expect(editor).toContainText('!in.hasNext()');
  // Solo hay confirmación si se reemplaza trabajo, no una plantilla intacta.
  await editor.press('Control+End');
  await page.keyboard.insertText('\n// CAMBIO POSTERIOR');
  await expect(editor).toContainText('CAMBIO POSTERIOR');
  await page.getByRole('button', { name: /Recuperar código anterior/ }).click();
  await expect(reviewDlg).toBeVisible();
  await reviewDlg.getByRole('button', { name: 'Recuperar código' }).click();
  await expect(reviewDlg).toHaveCount(0);
  await expect(editor).toContainText('SOLO REPASO 621');
  await page.reload();
  await expect(editor).toContainText('SOLO REPASO 621');
  const nav = page.getByRole('navigation', { name: 'Navegación principal' });
  const offered = page.waitForResponse(r => r.url().endsWith('/learning/experiment/dashboard/main'));
  await nav.getByText('Inicio').click();
  const dashboard: Dashboard = await (await offered).json();
  expect(dashboard.decisionId, 'La oferta híbrida debe tener una decisión vigente').toBeTruthy();
  const target = dashboard.suggestions.find(s => s.problemId && s.family !== 'REVIEW');
  if (!target) throw new Error('Se necesita una sugerencia de práctica para suspender el repaso');
  const suggestion = page.getByRole('button', { name: `Practicar ${target.title}`, exact: true });
  await suggestion.click();
  await button('Cancelar').click();
  expect((await get('/dashboard')).active.id).toBe(review.id);
  // El flujo anterior deja #217 suspendido. Retomarlo conserva su decisión original.
  const paused: Session[] = await get('/sessions/paused');
  const previous = paused.find(s => s.problemId === target.problemId && !s.review);
  const expectedPath = previous ? `/api/v1/sessions/${previous.id}/resume`
    : `/api/v1/learning/experiment/decisions/${dashboard.decisionId}/choice`;
  await suggestion.click();
  const selected = page.waitForResponse(r =>
    (r.request().method() === 'PUT' && /\/(choice|resume)$/.test(new URL(r.url()).pathname)) ||
    (r.request().method() === 'POST' && new URL(r.url()).pathname.endsWith('/sessions')));
  await button('Suspender y cambiar').click();
  const chosen = await selected;
  const url = new URL(chosen.url());
  expect(url.pathname).toBe(expectedPath);
  expect(url.searchParams.get('previous')).toBe(review.id);
  expect(chosen.ok()).toBeTruthy();
  const session = await chosen.json();
  expect(session.problemId).toBe(target.problemId);
  if (previous) {
    expect(session.id).toBe(previous.id);
  } else {
    const replay = await request.put(chosen.url(), { headers, data: chosen.request().postDataJSON() });
    expect(replay.ok()).toBeTruthy();
    expect((await replay.json()).id).toBe(session.id);
  }
  console.log('Cambio verificado:', previous ? 'resume' : 'choice', 'reto:', session.problemId);
  await expect(page).toHaveURL(new RegExp(`/reto/${session.problemId}$`));
  await nav.getByText('Catálogo').click();
  // La oferta puede incluir el 149. El cambio exige un destino distinto.
  const destination = session.problemId === 149 ? 155 : 149;
  await page.getByLabel('Buscar por ID o título').fill(String(destination));
  await page.getByRole('link', { name: new RegExp(`#${destination}\\D`) }).click();
  await button('Iniciar o retomar sesión').click();
  await button('Suspender y cambiar').click();
  await expect(page.getByText(/Sesión abierta ·/)).toBeVisible();
  const active = (await get('/dashboard')).active;
  expect(active.problemId).toBe(destination);
  const stale = await context.newPage();
  await stale.goto('/#/');
  const resume = stale.getByRole('button', { name: 'Retomar #621 · Repaso' });
  await expect(resume).toBeVisible();
  await nav.getByText('Plan de práctica').click();
  await button('Retomar #621 · Repaso').click();
  await button('Suspender y cambiar').click();
  await expect(editor).toContainText('SOLO REPASO 621');
  expect((await get('/dashboard')).active.id).toBe(review.id);
  await page.getByText('Terminar sesión y reflexionar').click();
  await page.getByLabel('Programar el próximo repaso').uncheck();
  await button('Cerrar sesión').click();
  await expect.poll(async () => (await get('/dashboard')).active).toBeNull();
  await resume.click();
  await stale.getByRole('button', { name: 'Suspender y cambiar' }).click();
  await expect(stale.getByRole('alert')).toContainText('ya no está suspendida');
  expect((await get('/dashboard')).active).toBeNull();
  const attempts = await Promise.all([session.id, active.id].map(id =>
    request.put(`/api/v1/sessions/${id}/resume`, { headers })));
  expect(attempts.map(r => r.status()).sort()).toEqual([200, 409]);
  const winner = (await get('/dashboard')).active;
  expect((await request.put(`/api/v1/sessions/${winner.id}/pause`, { headers })).ok()).toBeTruthy();
  await page.goto('/#/plan');
  await page.getByLabel('ID del reto').fill('621');
  await page.getByLabel(/Empezar como repaso/).check();
  await button('Iniciar sesión').click();
  await expect(editor).toContainText('public class solution');
  await expect(editor).not.toContainText('SOLO REPASO 621');
  expect((await get('/dashboard')).active.id).not.toBe(review.id);
  expect((await get('/learning/fsrs/shadow')).totalProblems).toBe(0);
});
