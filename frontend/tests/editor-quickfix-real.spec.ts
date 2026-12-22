import { expect, test } from '@playwright/test';
import { readFile } from 'node:fs/promises';

const generation = process.env.ALGORA_EDITOR_E2E_GENERATION;
test.skip(!generation, 'Requiere una instancia desechable con los analizadores locales.');

const cases = [
  { language: 'JAVA', label: 'Java', source: 'JavacTask', title: /Cambiar 'valu' por 'value'/,
    invalid: 'class A { int f(){ int value=1; return valu; } }', fixed: 'return value;', token: 'valu' },
  { language: 'C', label: 'C', source: 'clangd', title: /Include <stdio\.h>/,
    invalid: 'int f(){ return printf("x"); }', fixed: '#include <stdio.h>', token: 'printf' },
  { language: 'CPP', label: 'C++', source: 'clangd', title: /std::cout/,
    invalid: '#include <iostream>\nint f(){ cout << 1; return 0; }', fixed: 'std::cout', token: 'cout' },
] as const;

for (const colorScheme of ['light', 'dark'] as const) {
  test(`correcciones reales con los tres motores · ${colorScheme}`, async ({ page, request }, info) => {
    const workspace = await request.get('/api/v1/workspace');
    expect(workspace.ok()).toBe(true);
    expect((await workspace.json()).generation, 'No escribir fuera del cuaderno desechable').toBe(generation);
    await page.emulateMedia({ colorScheme });
    await page.setViewportSize({ width: colorScheme === 'light' ? 1440 : 390, height: 900 });
    await page.goto('/#/ajustes');
    await page.getByLabel('Asistencia del editor').selectOption('full');
    await page.getByRole('checkbox', { name: /Sugerencias y diagnósticos automáticos/ }).check();
    await page.goto('/#/reto/116');
    if (colorScheme === 'dark') await page.getByRole('tab', { name: 'Editor' }).click();
    await expect(page.locator('html')).toHaveAttribute('data-theme', colorScheme);
    const panel = page.getByRole('region', { name: 'Correcciones', exact: true });

    for (const item of cases) {
      await page.getByLabel('Lenguaje').selectOption(item.language);
      const editor = page.getByRole('textbox', { name: `Código ${item.label}`, exact: true });
      await editor.fill(item.invalid);
      await expect(editor.locator('.cm-lintRange-error').first()).toContainText(item.token);
      await editor.press('Control+.');
      await expect(panel.getByRole('heading', { name: 'Correcciones' })).toBeFocused();
      await expect(panel.getByText(item.source, { exact: false }).first()).toBeVisible();
      const apply = panel.getByRole('button', { name: new RegExp(`Aplicar: .*${item.title.source.replace(/^\/|\/$/g, '')}`) });
      await expect(panel.getByText(item.title).first()).toBeVisible();
      await expect(apply).toBeVisible();
      await page.screenshot({ path: info.outputPath(`correcciones-${item.language}-${colorScheme}.png`) });
      await apply.click();
      await expect(panel).toHaveCount(0);
      await expect(editor).toBeFocused();
      await expect(editor).toContainText(item.fixed);
      await expect(editor.locator('.cm-lintRange-error')).toHaveCount(0);
      await editor.press('Control+z');
      for (const part of item.invalid.split('\n')) await expect(editor).toContainText(part);
      await expect(editor.locator('.cm-lintRange-error').first()).toContainText(item.token);
    }

    await page.getByLabel('Lenguaje').selectOption('JAVA');
    const java = page.getByRole('textbox', { name: 'Código Java', exact: true });
    await java.fill('class A { List<String> l; }');
    await expect(java.locator('.cm-lintRange-error')).toHaveText('List');
    await java.press('Control+.');
    await expect(panel.getByText('Importar java.util.List').first()).toBeVisible();
    await panel.getByRole('button', { name: /Aplicar: Importar java\.util\.List/ }).click();
    await expect(java).toContainText('import java.util.List;');
    await expect(java.locator('.cm-lintRange-error')).toHaveCount(0);
    await java.press('Control+z');
    await expect(java).toContainText('class A { List<String> l; }');

    await java.fill('class A { int f(){ return "x"; } }');
    await expect(java.locator('.cm-lintRange-error')).toHaveText('"x"');
    await java.press('Control+.');
    await expect(panel.getByText('No hay correcciones seguras para estos diagnósticos.')).toBeVisible();
    await panel.getByRole('button', { name: 'Cerrar correcciones' }).press('Escape');
    await expect(panel).toHaveCount(0);
    await expect(java).toBeFocused();

    // Seed a CRLF draft through the real API. Keyboard input alone would
    // already be normalized by the browser before reaching CodeMirror.
    const url = '/api/v1/problems/116/draft';
    const existing = await request.get(url);
    expect(existing.ok()).toBe(true);
    const original = '/*😀*/\r\npublic class Otro {\r\n  Otro(){}\r\n  Otro make(){return new Otro();}\r\n}';
    const seeded = await request.put(url, {
      headers: { 'X-RetoLab': '1', 'X-RetoLab-Workspace': generation! },
      data: { language: 'JAVA', code: original, version: (await existing.json()).version },
    });
    expect(seeded.ok()).toBe(true);
    await page.reload();
    if (colorScheme === 'dark') await page.getByRole('tab', { name: 'Editor' }).click();
    await page.getByLabel('Lenguaje').selectOption('JAVA');
    await expect(java).toContainText('public class Otro');
    const downloadCode = async () => {
      const event = page.waitForEvent('download');
      await page.getByRole('button', { name: 'Descargar', exact: true }).click();
      return readFile(await (await event).path(), 'utf8');
    };
    expect(await downloadCode()).toBe(original);
    await java.press('Control+.');
    await expect(panel.locator('.editor-quickfix-preview li')).toHaveCount(4);
    await panel.getByRole('button', { name: /Aplicar: Renombrar clase/ }).click();
    const corrected = original.replaceAll('Otro', 'solution');
    expect(await downloadCode()).toBe(corrected);
    await java.press('Control+z');
    expect(await downloadCode()).toBe(original);
    await java.press('Control+Shift+z');
    expect(await downloadCode()).toBe(corrected);
  });
}
