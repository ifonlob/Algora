import { expect, test } from '@playwright/test';

const generation = process.env.ALGORA_EDITOR_E2E_GENERATION;
test.use({ trace: 'off' });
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
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
    await button('Continuar').click();
    await expect(panel.getByRole('status')).toContainText('Línea 5');
    await expect(page.locator('.cm-debug-current')).toContainText('i++;');
    await panel.getByLabel('Expresión a vigilar').fill('i + 1');
    await button('Vigilar').click();
    await expect(panel.getByText('i + 1 = 3')).toBeVisible();
    if (colorScheme === 'dark') {
      const tab = page.getByRole('tab', { name: 'Editor' });
      await tab.press('ArrowLeft');
      await page.getByRole('tab', { name: 'Enunciado' }).press('ArrowRight');
      await expect(tab).toBeFocused();
      await expect(panel.getByText('i + 1 = 3')).toBeVisible();
    }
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

for (const cancel of [true, false]) test(`${cancel ? 'Cancelar' : 'Editar'} con arranque pendiente`, async ({ page }) => {
  expect((await (await page.request.get('/api/v1/workspace')).json()).generation).toBe(generation);
  await page.goto('/#/reto/116');
  await page.getByLabel('Lenguaje').selectOption('C');
  const editor = page.getByRole('textbox', { name: 'Código C', exact: true });
  await editor.fill(code);
  let release!: () => void;
  const held = new Promise<void>(resolve => { release = resolve; });
  let arrived!: () => void;
  const pending = new Promise<void>(resolve => { arrived = resolve; });
  let token: string;
  await page.route('**/api/v1/debug', async route => {
    if (route.request().postDataJSON().action !== 'start') return route.continue();
    const response = await route.fetch();
    token = (await response.json()).token;
    arrived();
    await held;
    await route.fulfill({ response });
  });
  await page.getByRole('button', { name: 'Depurar', exact: true }).click();
  const panel = page.getByRole('region', { name: 'Depuración' });
  const stop = page.waitForResponse(r => r.url().endsWith('/debug') && r.request().postDataJSON().action === 'stop');
  await panel.getByRole('button', { name: 'Iniciar', exact: true }).click();
  await pending;
  if (cancel) {
    await panel.getByRole('button', { name: 'Cancelar' }).click();
    await expect(panel.getByRole('status')).toContainText('Deteniendo');
    await expect(panel.getByRole('button', { name: 'Iniciar' })).toBeDisabled();
  } else await editor.fill('int main(){}');
  release();
  const response = await stop;
  expect(response.ok() && response.request().postDataJSON().token === token!).toBe(true);
  if (cancel) await expect(panel.getByRole('status')).toContainText('Detenido');
  await expect(page.locator('.cm-debug-current')).toHaveCount(0);
  await expect(panel.getByRole('status')).not.toContainText('Línea');
});

test('JDI: entrada personalizada, matriz, llamada, selección del marco y salida', async ({ page }) => {
  expect((await (await page.request.get('/api/v1/workspace')).json()).generation).toBe(generation);
  await page.goto('/#/reto/116');
  await page.getByLabel('Lenguaje').selectOption('JAVA');
  await page.getByRole('textbox', { name: 'Código Java', exact: true }).fill(
    'public class solution {\n static int twice(int n){\n  return n+n;\n }\n public static void main(String[] args){\n' +
    '  int[][] m={{new java.util.Scanner(System.in).nextInt()}};\n  int x=twice(m[0][0]);\n  System.out.println(x);\n }\n}');
  await page.getByRole('button', { name: 'Depurar', exact: true }).click();
  const panel = page.getByRole('region', { name: 'Depuración' });
  const button = (name: string) => panel.getByRole('button', { name, exact: true });
  await panel.getByLabel('Entrada de depuración').selectOption('custom');
  await panel.getByLabel('Datos de entrada').fill('21');
  await button('Iniciar').press('Enter');
  await expect(panel.getByRole('status')).toContainText('Línea 6');
  await button('Paso por encima').click();
  await expect(panel.getByRole('status')).toContainText('Línea 7');
  await button('Entrar').click();
  await expect(panel.getByRole('status')).toContainText('Línea 3');
  await button('#1 main · L7').click();
  await expect(page.locator('.cm-debug-current')).toContainText('return n+n');
  await expect(page.locator('.cm-debug-frame')).toContainText('twice(m');
  await panel.locator('summary').filter({ hasText: 'int[][]' }).click();
  await panel.locator('summary').filter({ hasText: '[0]' }).click();
  await expect(panel.getByText('[0] int = 21', { exact: true })).toBeVisible();
  await button('Salir de función').click();
  await expect(panel.getByRole('status')).toContainText('Línea 7');
  await expect(panel.getByText('[0] int = 21', { exact: true })).toBeVisible();
  await button('Continuar').click();
  await expect(panel.getByLabel('Salida estándar')).toHaveText('42');
});

test('C++: error de compilación y recuperación al editar', async ({ page }) => {
  expect((await (await page.request.get('/api/v1/workspace')).json()).generation).toBe(generation);
  await page.goto('/#/reto/116');
  await page.getByLabel('Lenguaje').selectOption('CPP');
  const editor = page.getByRole('textbox', { name: 'Código C++', exact: true });
  await editor.fill('int main(){ int = ; }');
  await page.getByRole('button', { name: 'Depurar', exact: true }).click();
  const panel = page.getByRole('region', { name: 'Depuración' });
  await panel.getByRole('button', { name: 'Iniciar' }).click();
  await expect(panel.getByRole('status')).toContainText('Error de compilación');
  await expect(panel.getByLabel('Errores del programa')).toContainText('error:');
  await editor.fill('int main(){\n int i=0;\n return i;\n}');
  await panel.getByRole('button', { name: 'Iniciar' }).click();
  await expect(panel.getByRole('status')).toContainText('Línea 2');
  await panel.getByRole('button', { name: 'Detener' }).click();
  await expect(panel.getByRole('status')).toContainText('Detenido');
});

test('la prueba elegida se congela hasta reiniciar y el margen coloca un punto real', async ({ page }) => {
  expect((await (await page.request.get('/api/v1/workspace')).json()).generation).toBe(generation);
  await page.route('**/api/v1/problems/116', async route => {
    const response = await route.fetch();
    const detail = await response.json();
    const tests = ['17', '28'].map(stdin => ({ name: `Ejemplo ${stdin}`, stdin, id: stdin, origin: 'PUBLIC' }));
    await route.fulfill({ response, json: { ...detail, tests } });
  });
  await page.goto('/#/reto/116');
  await page.getByLabel('Lenguaje').selectOption('C');
  await page.getByRole('textbox', { name: 'Código C', exact: true }).fill(
    '#include <stdio.h>\nint main(){\n int i=0;\n scanf("%d",&i);\n printf("%d",i);\n return 0;\n}');
  await page.getByRole('button', { name: 'Depurar', exact: true }).click();
  const panel = page.getByRole('region', { name: 'Depuración' });
  const button = (name: string) => panel.getByRole('button', { name, exact: true });
  await page.locator('.cm-debug-gutter .cm-gutterElement').nth(4).click();
  await expect(panel.getByLabel('Condición en línea 5')).toBeVisible();
  await button('Iniciar').click();
  await expect(panel.getByRole('status')).toContainText('Inicio · Línea 2 · main');
  await page.getByRole('combobox', { name: 'Prueba', exact: true }).selectOption('28');
  await button('Continuar').click();
  await expect(panel.getByRole('status')).toContainText('Línea 5');
  await button('Continuar').click();
  await expect(panel.getByLabel('Salida estándar')).toHaveText('17');
  await expect(panel.getByLabel('Entrada utilizada')).toHaveText('17');
  await button('Reiniciar').click();
  await expect(panel.getByRole('status')).toContainText('Inicio · Línea 2 · main');
  await expect(panel.getByLabel('Entrada utilizada')).toHaveText('28');
  await button('Detener').click();
  await expect(panel.getByRole('status')).toContainText('Detenido');
});

test('una pausa incompleta no sustituye la vista de práctica', async ({ page }) => {
  expect((await (await page.request.get('/api/v1/workspace')).json()).generation).toBe(generation);
  await page.route('**/api/v1/debug', async route => {
    if (route.request().postDataJSON().action !== 'poll') return route.continue();
    await route.fulfill({ json: { state: 'PAUSED', seq: 2, reason: 'step', frames: [], stdout: '', stderr: '' } });
  });
  await page.goto('/#/reto/116');
  await page.getByLabel('Lenguaje').selectOption('C');
  const editor = page.getByRole('textbox', { name: 'Código C', exact: true });
  await editor.fill(code);
  await page.getByRole('button', { name: 'Depurar', exact: true }).click();
  const panel = page.getByRole('region', { name: 'Depuración' });
  const stop = page.waitForResponse(r => r.url().endsWith('/debug') && r.request().postDataJSON().action === 'stop');
  await panel.getByRole('button', { name: 'Iniciar', exact: true }).click();
  await expect(panel.getByRole('status')).toContainText('estado incompleto');
  expect((await stop).ok()).toBe(true);
  await expect(editor).toBeEditable();
  await expect(page.locator('.cm-debug-current')).toHaveCount(0);
});
