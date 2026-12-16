import { expect, test } from '@playwright/test';

// Base de muestras vacía salvo un repaso de 217 para hoy (docs/verificacion.md).
const generation = process.env.ALGORA_SWITCH_GENERATION;
test.skip(!generation, 'Requiere cuaderno desechable con dos recomendaciones.');

test('Inicio: cambiar de recomendación, recuperar y alternar sin reatribuir', async ({ page, request, context }) => {
  const get = async (path: string) => (await request.get(`/api/v1${path}`)).json();
  expect((await get('/workspace')).generation).toBe(generation);
  expect(await get('/sessions')).toEqual([]);
  const button = (name: string) => page.getByRole('button', { name, exact: true });
  const go = (name: string) => page.getByRole('link', { name, exact: true }).click();
  const confirm = () => button('Suspender y cambiar').click();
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
});
