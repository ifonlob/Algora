import { expect, test } from '@playwright/test';

const generation = process.env.ALGORA_EDITOR_E2E_GENERATION;
test.skip(!generation, 'Requiere una instancia desechable con los analizadores locales.');

const cases = [
  { language: 'JAVA', name: 'Java', expected: 'substring',
    source: 'class solution { Object f(java.util.List<String> a) { return a.get(0).sub|; } }' },
  { language: 'C', name: 'C', expected: 'cuenta',
    source: 'struct A { int cuenta; }; void f(struct A *p) { p->cu|; }' },
  { language: 'CPP', name: 'C++', expected: 'push_back',
    source: '#include <vector>\nvoid f(){ std::vector<int> v; v.pu|; }' },
] as const;

for (const colorScheme of ['light', 'dark'] as const) {
  test(`completado real en Java, C y C++ · ${colorScheme}`, async ({ page, request }, testInfo) => {
    const workspace = await request.get('/api/v1/workspace');
    expect(workspace.ok()).toBe(true);
    expect((await workspace.json()).generation, 'No escribir fuera del cuaderno desechable').toBe(generation);
    await page.emulateMedia({ colorScheme });
    await page.setViewportSize({ width: colorScheme === 'light' ? 1440 : 390, height: 900 });
    await page.goto('/#/ajustes');
    await page.getByLabel('Asistencia del editor').selectOption('full');
    await page.goto('/#/reto/116');
    if (colorScheme === 'dark') await page.getByRole('tab', { name: 'Editor' }).click();

    for (const { language, name, expected, source } of cases) {
      await page.getByLabel('Lenguaje').selectOption(language);
      const editor = page.getByRole('textbox', { name: `Código ${name}`, exact: true });
      const [before] = source.split('|');
      await editor.fill(before);
      const option = page.getByRole('option', { name: new RegExp(expected) }).first();
      for (let attempt = 0; attempt < 3; attempt++) {
        await editor.press('Control+Space');
        try { await expect(option).toBeVisible({ timeout: 8000 }); break; }
        catch { await page.keyboard.press('Escape'); if (attempt === 2) throw new Error(`Sin propuesta ${expected}`); }
      }
      await page.screenshot({ path: testInfo.outputPath(`${language}-${colorScheme}.png`) });
      await editor.press('Enter');
      await expect(editor).toContainText(expected);
    }
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(page.viewportSize()!.width);
  });
}
