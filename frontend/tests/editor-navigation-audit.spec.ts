import { expect, test } from '@playwright/test';

const generation = process.env.ALGORA_EDITOR_E2E_GENERATION;
test.skip(!generation, 'Solo en la instancia desechable');

test.beforeEach(async ({ page, request }) => {
  expect((await (await request.get('/api/v1/workspace')).json()).generation).toBe(generation);
  await page.goto('/#/ajustes');
  await page.getByLabel('Asistencia del editor').selectOption('full');
  await page.getByRole('checkbox', { name: /Sugerencias y diagnósticos automáticos/ }).uncheck();
  await page.goto('/#/reto/116');
  await page.getByLabel('Lenguaje').selectOption('JAVA');
});

test('el historial pertenece al ejercicio, lenguaje e instantánea', async ({ page }) => {
  test.setTimeout(60_000);
  const editor = page.getByRole('textbox', { name: 'Código Java', exact: true });
  const back = page.getByRole('button', { name: 'Atrás', exact: true });
  const forward = page.getByRole('button', { name: 'Adelante', exact: true });
  async function jump() {
    await editor.fill('class X { int field; int f(){return field;} }');
    await editor.press('Control+End');
    for (let i = 0; i < 6; i++) await editor.press('ArrowLeft');
    await editor.press('F12');
    await expect(back).toBeEnabled({ timeout: 12_000 });
    await back.click();
    await expect(forward).toBeEnabled();
  }
  await jump();
  await editor.press('Space');
  await expect(forward).toBeDisabled();
  await jump();
  await page.getByLabel('Lenguaje').selectOption('C');
  await expect(forward).toBeDisabled();
  await page.getByLabel('Lenguaje').selectOption('JAVA');
  await expect(forward).toBeDisabled();
  await jump();
  await forward.click();
  await expect(back).toBeEnabled();
  await page.goto('/#/reto/117');
  await expect(page.getByText('La fiesta aburrida', { exact: false }).first()).toBeVisible();
  await expect(back).toBeDisabled();
  await expect(forward).toBeDisabled();
});

test('se advierte del límite en estructura y referencias', async ({ page }) => {
  const editor = page.getByRole('textbox', { name: 'Código Java', exact: true });
  await editor.fill(Array.from({ length: 81 }, (_, i) => `class S${i}{}`).join('\n'));
  await page.getByRole('button', { name: 'Estructura', exact: true }).click();
  const panel = page.getByRole('region', { name: 'Estructura del documento' });
  await expect(panel.getByRole('button', { name: /· Línea/ })).toHaveCount(80, { timeout: 12_000 });
  await expect(panel.getByText(/primeros 80/)).toBeVisible();
  await panel.getByRole('button', { name: 'Cerrar estructura' }).click();
  await editor.fill(`class S {void f(){int v=0;\n${'v++;\n'.repeat(80)}}}`);
  await editor.press('Control+Home');
  await editor.press('ArrowDown');
  await editor.press('Shift+F12');
  await expect(page.getByRole('region', { name: 'Resultado de asistencia' }).getByText(/80 referencias/)).toBeVisible();
  await expect(editor.locator('.editor-navigation-mark')).toHaveCount(0);
});

test('cerrar estructura cancela la petición pendiente y descarta su ruta', async ({ page }) => {
  const editor = page.getByRole('textbox', { name: 'Código Java', exact: true });
  await editor.fill('class Pending {}');
  const toggle = page.getByRole('button', { name: 'Estructura', exact: true });
  let release!: () => void;
  const held = new Promise<void>(resolve => { release = resolve; });
  await page.route('**/editor/analyze', async route => {
    await held;
    await route.fulfill({ json: [{ name: 'Pending', kind: 5, from: 6, to: 13, start: 0, end: 16 }] })
      .catch(() => undefined);
  });
  const pending = page.waitForRequest('**/editor/analyze');
  await toggle.click();
  await pending;
  const failure = page.waitForEvent('requestfailed', { predicate: r => r.url().endsWith('/editor/analyze'), timeout: 2500 });
  try {
    await toggle.click();
    await failure;
    await expect(page.getByRole('navigation', { name: 'Ruta semántica' })).toHaveCount(0);
  } finally { release(); }
});

for (const colorScheme of ['light', 'dark'] as const) {
  test(`Estructura permite cancelar con Escape y no roba el foco al terminar · ${colorScheme}`, async ({ page }) => {
    await page.emulateMedia({ colorScheme });
    const editor = page.getByRole('textbox', { name: 'Código Java', exact: true });
    await editor.fill('class Pending {}');
    let release!: () => void;
    const held = new Promise<void>(resolve => { release = resolve; });
    await page.route('**/editor/analyze', async route => {
      await held;
      await route.fulfill({ json: [] }).catch(() => undefined);
    });
    const toggle = page.getByRole('button', { name: 'Estructura', exact: true });
    const close = page.getByRole('button', { name: 'Cerrar estructura' });
    try {
      await toggle.click();
      await expect(close).toBeFocused({ timeout: 1500 });
      await page.keyboard.press('Escape');
      await expect(toggle).toBeFocused();
      await toggle.click();
      await expect(close).toBeFocused();
      await editor.focus();
    } finally {
      release();
    }
    await expect(page.getByRole('status').filter({ hasText: 'No se encontraron símbolos' })).toBeVisible();
    await expect(editor).toBeFocused();
  });
}

test('la edición sigue disponible durante una definición Java en frío', async ({ page, request }) => {
  const native = await request.post('/api/v1/editor/analyze', {
    headers: { 'X-RetoLab': '1' }, data: { language: 'C', operation: 'documentSymbol', code: 'int n;', offset: 0 },
  });
  expect(native.ok()).toBeTruthy();
  const editor = page.getByRole('textbox', { name: 'Código Java', exact: true });
  await editor.fill('class Cold {int x; int f(){return x;}}');
  await editor.press('Control+End');
  for (let i = 0; i < 4; i++) await editor.press('ArrowLeft');
  const pending = page.waitForRequest('**/editor/analyze');
  await editor.press('F12');
  await pending;
  const started = Date.now();
  await editor.fill('class Edited {}');
  await expect(editor).toHaveText('class Edited {}');
  expect(Date.now() - started).toBeLessThan(1000);
  await expect(page.getByRole('button', { name: 'Atrás', exact: true })).toBeDisabled();
});
