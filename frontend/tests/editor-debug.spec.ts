import { expect, test } from '@playwright/test';

const generation = process.env.ALGORA_EDITOR_E2E_GENERATION;
test.skip(!generation, 'Solo con cuaderno desechable y depuradores reales.');
const code = '#include <stdio.h>\nint main(){\n int i=0;\n while(i<4){\n  i++;\n }\n printf("%d",i);\n return 0;\n}';

for (const colorScheme of ['light', 'dark'] as const) {
  test(`Depurar con condición, vigilancia, cambio y salida · ${colorScheme}`, async ({ page }) => {
    expect((await (await page.request.get('/api/v1/workspace')).json()).generation).toBe(generation);
    await page.emulateMedia({ colorScheme });
    await page.setViewportSize({ width: colorScheme === 'light' ? 1400 : 390, height: 900 });
    await page.goto('/#/reto/116');
    if (colorScheme === 'dark') await page.getByRole('tab', { name: 'Editor' }).click();
    await page.getByLabel('Lenguaje').selectOption('C');
    const editor = page.getByRole('textbox', { name: 'Código C', exact: true });
    await editor.fill(code);
    await page.getByRole('button', { name: 'Depurar', exact: true }).click();
    const panel = page.getByRole('region', { name: 'Depuración' });
    const button = (name: string) => panel.getByRole('button', { name, exact: true });
    await panel.getByLabel('Línea de pausa').fill('5');
    await button('Añadir punto').click();
    await panel.getByLabel('Condición en línea 5').fill('i == 2');
    await expect(page.locator('.cm-debug-point')).toHaveCount(1);
    await button('Iniciar').click();
    await expect(panel.getByRole('status')).toContainText('Línea 3');
    await button('Continuar').click();
    await expect(panel.getByRole('status')).toContainText('Línea 5');
    await expect(page.locator('.cm-debug-current')).toContainText('i++;');
    await panel.getByLabel('Expresión a vigilar').fill('i + 1');
    await button('Vigilar').click();
    await expect(panel.getByText('i + 1 = 3')).toBeVisible();
    await button('Paso por encima').click();
    await expect(panel.getByText('i + 1 = 4')).toBeVisible();
    await expect(panel.getByText('antes: 2')).toBeVisible();
    await button('Continuar').click();
    await expect(panel.getByRole('status')).toContainText('Finalizado');
    await expect(panel.getByLabel('Salida estándar')).toHaveText('4');
    await button('Reiniciar').click();
    await expect(panel.getByRole('status')).toContainText('Línea 3');
    await button('Detener').click();
    await expect(panel.getByRole('status')).toContainText('Detenido');
    await button('Cerrar depuración').press('Escape');
    await expect(editor).toBeFocused();
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  });
}

test('editar durante el arranque retira la sesión y descarta respuestas tardías', async ({ page }) => {
  expect((await (await page.request.get('/api/v1/workspace')).json()).generation).toBe(generation);
  await page.goto('/#/reto/116');
  await page.getByLabel('Lenguaje').selectOption('C');
  const editor = page.getByRole('textbox', { name: 'Código C', exact: true });
  await editor.fill(code);
  let release!: () => void;
  const held = new Promise<void>(resolve => { release = resolve; });
  await page.route('**/api/v1/debug', async route => {
    if (route.request().postDataJSON().action !== 'start') return route.continue();
    const response = await route.fetch();
    await held;
    await route.fulfill({ response });
  });
  await page.getByRole('button', { name: 'Depurar', exact: true }).click();
  const panel = page.getByRole('region', { name: 'Depuración' });
  const stop = page.waitForResponse(r => r.url().endsWith('/debug') && r.request().postDataJSON().action === 'stop');
  await panel.getByRole('button', { name: 'Iniciar', exact: true }).click();
  await editor.fill('int main(){}');
  release();
  expect((await stop).ok()).toBe(true);
  await expect(page.locator('.cm-debug-current')).toHaveCount(0);
  await expect(panel.getByRole('status')).not.toContainText('Línea');
});
