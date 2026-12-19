import { expect, test } from '@playwright/test';
import { pointAtSymbol } from './editor-pointer';

const generation = process.env.ALGORA_EDITOR_E2E_GENERATION;
test.skip(!generation, 'Requiere una instancia desechable con los analizadores locales.');

const cases = [
  { language: 'JAVA', label: 'Java', source: 'JavacTask', code: 'compiler.err.cant.resolve.location',
    invalid: 'class A {\n/* 😀 */ int f(){return árbol;}\n}', valid: 'class A { int f(){return 1;} }', token: 'árbol' },
  { language: 'C', label: 'C', source: 'clangd', code: '-Wint-conversion',
    invalid: 'int f(void){\n/* 😀 */ int *p = 1;\nreturn 4 / 0;\n}', valid: 'int f(void){return 1;}', token: 'p' },
  { language: 'CPP', label: 'C++', source: 'clangd', code: 'access',
    invalid: 'struct A{private:int secret;};\nint f(A a){return a.secret;}',
    valid: 'struct A{public:int secret;};\nint f(A a){return a.secret;}', token: 'secret' },
] as const;

for (const colorScheme of ['light', 'dark'] as const) {
  test(`diagnósticos en vivo con los tres motores · ${colorScheme}`, async ({ page, request }, info) => {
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
    const problems = page.getByRole('region', { name: 'Problemas', exact: true });

    for (const item of cases) {
      await page.getByLabel('Lenguaje').selectOption(item.language);
      const editor = page.getByRole('textbox', { name: `Código ${item.label}`, exact: true });
      await editor.fill(item.invalid);
      await expect(editor.locator('.cm-lintRange-error')).toHaveText(item.token);
      const marker = page.locator('.cm-lint-marker-error').first();
      await expect(marker).toBeVisible();
      await marker.hover();
      const lintTooltip = page.locator('.cm-tooltip-lint');
      await expect(lintTooltip).toContainText(item.source);
      await expect(lintTooltip).toContainText(item.code);
      await editor.press('Alt+Shift+d');
      await expect(problems.getByRole('heading', { name: 'Problemas' })).toBeFocused();
      await expect(problems).toContainText(item.code);
      await expect(problems.getByRole('status')).toContainText('Errores: 1');
      if (item.language === 'C') {
        await expect(editor.locator('.cm-lintRange-warning')).toHaveText('/');
        const filter = problems.getByRole('combobox', { name: 'Filtrar por severidad' });
        await filter.selectOption('warning');
        await expect(problems).toContainText('-Wdivision-by-zero');
        await expect(problems).not.toContainText(item.code);
        await expect(problems.getByRole('button', { name: /^Línea / })).toHaveAccessibleDescription(
          /Advertencia.*division by zero.*clangd/i);
        await filter.selectOption('all');
      }
      if (item.language === 'CPP') {
        await expect(problems).toContainText('declared private here');
        await expect(problems.locator('.editor-problem-related').getByRole('button', { name: /^Línea 1/ }))
          .toHaveAccessibleDescription(/declared private here/);
      }
      await page.screenshot({ path: info.outputPath(`diagnosticos-${item.language}-${colorScheme}.png`) });
      await problems.getByRole('button', { name: /^Línea / }).first().click();
      await expect(editor).toBeFocused();
      await expect.poll(() => page.evaluate(() => getSelection()?.toString())).toBe(item.token);
      await editor.fill(item.valid);
      await expect(editor.locator('.cm-lintRange')).toHaveCount(0);
      await expect(problems.getByText('No se encontraron diagnósticos.')).toBeVisible();
      await problems.getByRole('button', { name: 'Cerrar problemas' }).press('Escape');
      await expect(problems).toHaveCount(0);
    }

    const cpp = page.getByRole('textbox', { name: 'Código C++', exact: true });
    await cpp.fill('#include <memory>\nvoid f(){ auto p=std::make_unique<int>(1); auto q = int > 2; }');
    await expect(cpp.locator('.cm-lintRange-error')).toHaveText(['make_unique', '>']);
    await cpp.press('Alt+Shift+d');
    await expect(problems.getByText('clangd · expected_lparen_after_type', { exact: true })).toHaveCount(1);
    await expect(problems).toContainText('clangd · no_member');
    await problems.getByRole('button', { name: 'Cerrar problemas' }).press('Escape');

    await page.getByLabel('Lenguaje').selectOption('JAVA');
    const java = page.getByRole('textbox', { name: 'Código Java', exact: true });
    await java.fill('class A {\n/** Suma de dos valores. */ int sum(int a,int b){return a+b;}\n'
      + 'void f(){sum(1,2); int n = missing;}\n}');
    await expect(java.locator('.cm-lintRange-error')).toHaveText('missing');
    const second = await pointAtSymbol(page, java, '2');
    await page.mouse.click(second.x, second.y);
    const signature = page.getByRole('group', { name: 'Ayuda de firma' });
    await expect(signature.locator('mark')).toHaveText('int b');
    await pointAtSymbol(page, java, 'sum');
    const hover = page.getByRole('region', { name: 'Documentación de sum' });
    await expect(hover).toContainText('Suma de dos valores.');
    await expect(java.locator('.cm-lintRange-error')).toHaveText('missing');
    await expect(signature).toBeVisible();

    // Contención con el autocompletado: se abre sobre el mismo documento con
    // un error pendiente y, al cerrarlo, los diagnósticos ocupan el cupo.
    await java.fill('class A {\nvoid f(){ int n = missing; Object s = "abc".sub');
    const option = page.getByRole('option', { name: /substring/ }).first();
    for (let attempt = 0; attempt < 3; attempt++) {
      await java.press('Control+Space');
      try { await expect(option).toBeVisible({ timeout: 8000 }); break; }
      catch { await page.keyboard.press('Escape'); if (attempt === 2) throw new Error('Sin propuesta substring'); }
    }
    await page.keyboard.press('Escape');
    await expect(java.locator('.cm-lintRange-error')).toHaveText(['missing', '"abc".sub']);
  });
}
