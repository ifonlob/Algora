import { expect, test } from '@playwright/test';
import type { Locator, Page } from '@playwright/test';
import { readNavigation, readOutline } from '../src/editorNavigation';

test('navegación descarta rangos incompletos, duplicados y límites UTF-16 inválidos', { tag: '@sin-runner' }, () => {
  const code = '/*😀*/\r\nitem';
  expect(readNavigation([
    { from: 8, to: 12, kind: 'write' }, { from: 8, to: 12, kind: 'write' },
    { from: 3, to: 4 }, { from: 7, to: 10 }, { from: 0, to: 0 }, { from: 8, to: 13 },
  ], code)).toEqual([{ from: 8, to: 12, kind: 'write' }]);
  expect(readOutline([
    { name: 'item', kind: 13, from: 8, to: 12, start: 8, end: 12 },
    { name: 'inválido', kind: 13, from: 2, to: 4, start: 4, end: 6 },
  ], code).map(symbol => symbol.name)).toEqual(['item']);
});

const generation = process.env.ALGORA_EDITOR_E2E_GENERATION;
const samples = [
  { language: 'JAVA', label: 'Java', source: '/*😀*/\nclass Outer {\n int target(){return 1;}\n int use(){return target();}\n}' },
  { language: 'C', label: 'C', source: '/*😀*/\nint target(void);\nint target(void){return 1;}\nint use(void){return target();}' },
  { language: 'CPP', label: 'C++', source: '/*😀*/\nint target();\nint target(){return 1;}\nint use(){return target();}' },
];

async function open(page: Page, colorScheme: 'light' | 'dark') {
  await page.emulateMedia({ colorScheme });
  await page.setViewportSize({ width: colorScheme === 'light' ? 1440 : 390, height: 900 });
  await page.goto('/#/ajustes');
  await page.getByLabel('Asistencia del editor').selectOption('full');
  await page.getByRole('checkbox', { name: /Sugerencias y diagnósticos automáticos/ }).uncheck();
  await page.goto('/#/reto/116');
  if (colorScheme === 'dark') await page.getByRole('tab', { name: 'Editor' }).click();
  await expect(page.locator('html')).toHaveAttribute('data-theme', colorScheme);
}

async function atUse(editor: Locator, source: string) {
  await editor.press('Control+Home');
  for (let line = 0; line < 3; line++) await editor.press('ArrowDown');
  await editor.press('Home');
  const column = source.split('\n')[3].indexOf('target');
  for (let char = 0; char <= column; char++) await editor.press('ArrowRight');
}

async function selected(editor: Locator) {
  return editor.evaluate(element => element.ownerDocument.getSelection()?.toString());
}

async function clickUse(page: Page, editor: Locator, button: 'left' | 'right') {
  const { x, y } = await editor.locator('.cm-line').nth(3).evaluate(line => {
    const walker = document.createTreeWalker(line, NodeFilter.SHOW_TEXT);
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      const start = node.textContent?.indexOf('target') ?? -1;
      if (start < 0) continue;
      const range = document.createRange();
      range.setStart(node, start + 2);
      range.setEnd(node, start + 3);
      const rect = range.getBoundingClientRect();
      return { x: rect.x + rect.width / 2, y: rect.y + rect.height / 2 };
    }
    throw new Error('No se encontró target en la llamada');
  });
  if (button === 'left') await page.keyboard.down('Control');
  try { await page.mouse.click(x, y, { button }); }
  finally { if (button === 'left') await page.keyboard.up('Control'); }
}

for (const colorScheme of ['light', 'dark'] as const) {
  test(`navegación real, referencias, estructura e historial · ${colorScheme}`, async ({ page, request }, info) => {
    test.skip(!generation, 'Requiere la instancia de prueba con analizadores reales.');
    test.setTimeout(120_000);
    expect((await (await request.get('/api/v1/workspace')).json()).generation).toBe(generation);
    await open(page, colorScheme);
    for (const { language, label, source } of samples) {
      await page.getByLabel('Lenguaje').selectOption(language);
      const editor = page.getByRole('textbox', { name: `Código ${label}`, exact: true });
      await editor.fill(source);
      await atUse(editor, source);
      await editor.press('F12');
      const back = page.getByRole('button', { name: 'Atrás', exact: true });
      const forward = page.getByRole('button', { name: 'Adelante', exact: true });
      await expect(back).toBeEnabled({ timeout: 12_000 });
      expect(await selected(editor)).toBe('target');
      await back.click();
      expect(await selected(editor)).toBe('');
      await clickUse(page, editor, 'left');
      await expect.poll(() => selected(editor), { timeout: 12_000 }).toBe('target');
      await back.click();
      await forward.click();
      expect(await selected(editor)).toBe('target');
      await back.click();
      await editor.press('Shift+F12');
      const results = page.getByRole('region', { name: 'Resultado de asistencia' });
      await expect(results.getByRole('heading', { name: 'Referencias' })).toBeFocused({ timeout: 12_000 });
      await expect(results.getByRole('button', { name: /^Línea/ })).toHaveCount(language === 'JAVA' ? 2 : 3);
      await expect(editor.locator('.editor-navigation-mark')).toHaveCount(language === 'JAVA' ? 2 : 3);
      await results.getByRole('heading').press('Escape');
      await expect(editor).toBeFocused();
      await editor.press('Shift+F10');
      const menu = page.getByRole('region', { name: 'Menú de navegación' });
      await expect(menu.getByRole('button', { name: 'Definición', exact: true })).toBeFocused();
      await menu.getByRole('button', { name: 'Definición', exact: true }).press('Escape');
      await clickUse(page, editor, 'right');
      await expect(menu.getByRole('button', { name: 'Definición', exact: true })).toBeFocused();
      await menu.getByRole('button', { name: 'Declaración', exact: true }).click();
      await expect.poll(() => selected(editor), { timeout: 12_000 }).toBe('target');
      await page.getByRole('button', { name: 'Estructura', exact: true }).click();
      const outline = page.getByRole('region', { name: 'Estructura del documento' });
      const use = outline.getByRole('button', { name: /^use · Línea/ });
      await expect(use).toBeVisible({ timeout: 12_000 });
      await expect(outline.getByRole('button', { name: 'Cerrar estructura' })).toBeFocused();
      await page.keyboard.press('Tab');
      await expect(outline.getByRole('button', { name: /· Línea/ }).first()).toBeFocused();
      await use.click();
      const breadcrumbs = page.getByRole('navigation', { name: 'Ruta semántica' });
      await expect(breadcrumbs.getByRole('button', { name: 'use' })).toBeVisible();
      if (language === 'JAVA') await expect(breadcrumbs.getByRole('button', { name: 'Outer' })).toBeVisible();
      await page.screenshot({ path: info.outputPath(`navegacion-${language}-${colorScheme}.png`) });
      await editor.press('End');
      await editor.press('Space');
      await expect(breadcrumbs).toHaveCount(0);
      await expect(back).toBeDisabled();
    }
  });
}

test('una definición tardía no desplaza la selección tras editar', async ({ page, request }) => {
  test.skip(!generation, 'Requiere la instancia desechable.');
  expect((await (await request.get('/api/v1/workspace')).json()).generation).toBe(generation);
  let release!: () => void;
  const held = new Promise<void>(resolve => { release = resolve; });
  await page.route('**/editor/analyze', async route => {
    if (route.request().postDataJSON().operation !== 'definition') return route.continue();
    await held;
    await route.fulfill({ json: [{ from: 1, to: 4 }] }).catch(() => undefined);
  });
  try {
    await open(page, 'light');
    await page.getByLabel('Lenguaje').selectOption('JAVA');
    const editor = page.getByRole('textbox', { name: 'Código Java', exact: true });
    await editor.fill(samples[0].source);
    await atUse(editor, samples[0].source);
    const pending = page.waitForRequest(request => request.url().endsWith('/editor/analyze') &&
      request.postDataJSON().operation === 'definition');
    await editor.press('F12');
    await pending;
    await editor.fill('class Different {}');
    release();
    await expect(editor).toHaveText('class Different {}');
    await expect(page.getByRole('button', { name: 'Atrás', exact: true })).toBeDisabled();
    await expect(page.getByRole('region', { name: 'Resultado de asistencia' })).toHaveCount(0);
  } finally { release(); }
});

test('navegación reintenta un turno ocupado sin perder el origen', async ({ page, request }) => {
  test.skip(!generation, 'Requiere la instancia desechable.');
  expect((await (await request.get('/api/v1/workspace')).json()).generation).toBe(generation);
  let attempts = 0;
  await page.route('**/editor/analyze', async route => {
    if (route.request().postDataJSON().operation !== 'definition') return route.continue();
    attempts++;
    if (attempts === 1) return route.fulfill({ status: 429, json: { message: 'Analizador ocupado' } });
    return route.continue();
  });
  await open(page, 'light');
  await page.getByLabel('Lenguaje').selectOption('JAVA');
  const editor = page.getByRole('textbox', { name: 'Código Java', exact: true });
  await editor.fill(samples[0].source);
  await atUse(editor, samples[0].source);
  await editor.press('F12');
  await expect(page.getByRole('button', { name: 'Atrás', exact: true })).toBeEnabled({ timeout: 12_000 });
  expect(await selected(editor)).toBe('target');
  expect(attempts).toBe(2);
});
