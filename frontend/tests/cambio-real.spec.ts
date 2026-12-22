import { expect, test } from '@playwright/test';

// Base de muestras vacía salvo un repaso de 217 para hoy (docs/verificacion.md).
// Un solo caso autocontenido: la segunda parte continúa desde el estado que
// deja la primera, sin truncados externos entre medias.
const generation = process.env.ALGORA_SWITCH_GENERATION;
test.skip(!generation, 'Requiere cuaderno desechable con dos recomendaciones.');

test('Inicio: cambiar de recomendación, recuperar y alternar sin reatribuir', async ({ page, request, context }) => {
  const get = async (path: string) => (await request.get(`/api/v1${path}`)).json();
  expect((await get('/workspace')).generation).toBe(generation);
  expect(await get('/sessions')).toEqual([]);
  const button = (name: string) => page.getByRole('button', { name, exact: true });
  const go = (name: string) => page.getByRole('link', { name, exact: true }).click();
  const goNav = (name: string) => page.getByRole('navigation', { name: 'Navegación principal' })
    .getByRole('link', { name, exact: true }).click();
  const confirm = () => button('Suspender y cambiar').click();
  const confirmIn = (p: typeof page) => p.getByRole('button', { name: 'Suspender y cambiar' }).click();
  const a = 'Practicar ¡Hola mundo!';
  const b = 'Practicar ¿Qué lado de la calle?';
  const choices: string[] = [];
  page.on('request', r => {
    const path = new URL(r.url()).pathname;
    if (path.endsWith('/choice')) choices.push(path);
  });
  await page.goto('/');
  await expect(button(b)).toBeVisible();
  await button(a).dblclick();
  await expect(page).toHaveURL(/reto\/116$/);
  const first = (await get('/dashboard')).active;
  await page.goBack();
  await button(b).click();
  await confirm();
  await expect(page).toHaveURL(/reto\/217\?repaso=1$/);
  expect(new Set(choices).size).toBe(2);
  const second = (await get('/dashboard')).active;
  const headers = { 'X-RetoLab': '1', 'X-RetoLab-Workspace': generation! };
  // Forzar el rechazo de la elección histórica y comprobar rollback de la pausa.
  const conflict = await request.put(`${choices[0]}?previous=${second.id}`, { headers,
    data: { family: 'REVIEW', source: 'HYBRID', problemId: 217 } });
  expect(conflict.status()).toBe(409);
  expect((await get('/dashboard')).active.id).toBe(second.id);
  await go('Plan de práctica');
  await page.getByLabel('ID del reto').fill('621');
  await button('Iniciar sesión').click();
  await confirm();
  await expect(page).toHaveURL(/reto\/621$/);
  await page.reload();
  for (const [label, session] of [[a, first], [b, second], [a, first]] as const) {
    await go('Inicio');
    await button(label).click();
    await confirm();
    await expect(page).toHaveURL(new RegExp(`/reto/${session.problemId}\\b`));
    expect((await get('/dashboard')).active.id).toBe(session.id);
  }
  expect(choices).toHaveLength(2);
  expect(await get('/sessions')).toHaveLength(3);
  expect(await get('/learning-observations')).toEqual([]);
  await go('Inicio');
  await button(b).click();
  await context.setOffline(true);
  await confirm();
  await expect(page.getByRole('dialog')).toHaveCount(0);
  await context.setOffline(false);
  expect((await get('/dashboard')).active.id).toBe(first.id);
  await page.reload();
  await button('Retomar #217 · Repaso').click();
  await confirm();
  await expect(page).toHaveURL(/reto\/217\?repaso=1$/);

  // Borrador de A conservado al suspender y reanudar.
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  await goNav('Inicio');
  await expect(page.getByRole('link', { name: 'Continuar o finalizar', exact: true })).toHaveAttribute('href', '#/reto/217?repaso=1');
  await button(a).click();
  await confirm();
  await expect(page).toHaveURL(/reto\/116$/);
  await editor.focus();
  await page.keyboard.press('Control+a');
  await page.keyboard.insertText('// borrador de A que debe sobrevivir');
  await expect.poll(async () => (await get('/problems/116/draft')).code).toContain('debe sobrevivir');
  await goNav('Inicio');
  await button(b).click();
  await confirm();
  await expect(page).toHaveURL(/reto\/217\?repaso=1$/);
  // Reanudar A desde Plan, con el borrador intacto.
  await goNav('Plan de práctica');
  await button('Retomar #116').click();
  await confirm();
  await expect(page).toHaveURL(/reto\/116$/);
  await expect(editor).toContainText('debe sobrevivir');
  // Suspender vía Plan hacia 621 y reanudar desde Catálogo.
  await goNav('Plan de práctica');
  await page.getByLabel('ID del reto').fill('621');
  await button('Iniciar sesión').click();
  await confirm();
  await expect(page).toHaveURL(/reto\/621$/);
  await goNav('Catálogo');
  await button('Retomar #116').click();
  await confirm();
  await expect(page).toHaveURL(/reto\/116$/);
  // Reanudar el repaso suspendido desde Progreso.
  await goNav('Progreso');
  await button('Retomar #217 · Repaso').click();
  await confirm();
  await expect(page).toHaveURL(/reto\/217\?repaso=1$/);
  // Dejar 621 activa y reanudar 217 desde dos pestañas a la vez.
  await goNav('Plan de práctica');
  await page.getByLabel('ID del reto').fill('621');
  await button('Iniciar sesión').click();
  await confirm();
  await expect(page).toHaveURL(/reto\/621$/);
  const other = await context.newPage();
  await other.goto('/');
  await goNav('Inicio');
  await Promise.all([
    button('Retomar #217 · Repaso').click(),
    other.getByRole('button', { name: 'Retomar #217 · Repaso' }).click(),
  ]);
  await Promise.all([confirm(), confirmIn(other)]);
  await expect.poll(async () => (await get('/dashboard')).active?.problemId).toBe(217);
  const actives = (await get('/sessions'))
    .filter((s: { finishedAt: unknown; pausedAt: unknown }) => !s.finishedAt && !s.pausedAt).length;
  expect(actives).toBe(1);
  // Reanudar no genera elecciones ni reatribuye a decisiones nuevas.
  expect(choices).toHaveLength(2);
  expect(await get('/learning-observations')).toEqual([]);
});
