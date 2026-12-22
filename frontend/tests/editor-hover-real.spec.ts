import { expect, test } from '@playwright/test';
import { pointAtSymbol } from './editor-pointer';

const generation = process.env.ALGORA_EDITOR_E2E_GENERATION;
test.skip(!generation, 'Requiere una instancia desechable con los analizadores locales.');

const cases = [
  { language: 'JAVA', label: 'Java', name: 'café', text: 'int café', doc: 'Valor de prueba.',
    code: 'class A {\n/** Valor de prueba. */ int café;\nint f(){return café;}\n}' },
  { language: 'C', label: 'C', name: 'printf', text: 'extern int printf', doc: 'Write formatted output',
    code: '#include <stdio.h>\nvoid f(){printf("hi");}' },
  { language: 'CPP', label: 'C++', name: 'size', text: 'size_type size()', doc: 'Returns the number of characters',
    code: '#include <string>\nvoid f(std::string s){s.size();}' },
] as const;

for (const colorScheme of ['light', 'dark'] as const) {
  test(`hover con motores reales y selección accesible · ${colorScheme}`, async ({ page, context, request }, info) => {
    const workspace = await request.get('/api/v1/workspace');
    expect(workspace.ok()).toBe(true);
    expect((await workspace.json()).generation, 'No escribir fuera del cuaderno desechable').toBe(generation);
    await context.grantPermissions(['clipboard-read', 'clipboard-write']);
    await page.emulateMedia({ colorScheme });
    await page.setViewportSize({ width: colorScheme === 'light' ? 1440 : 390, height: 900 });
    await page.goto('/#/ajustes');
    await page.getByLabel('Asistencia del editor').selectOption('full');
    await page.getByRole('checkbox', { name: /Sugerencias y diagnósticos automáticos/ }).check();
    await page.goto('/#/reto/116');
    if (colorScheme === 'dark') await page.getByRole('tab', { name: 'Editor' }).click();
    await expect(page.locator('html')).toHaveAttribute('data-theme', colorScheme);

    for (const item of cases) {
      await page.getByLabel('Lenguaje').selectOption(item.language);
      const editor = page.getByRole('textbox', { name: `Código ${item.label}`, exact: true });
      await editor.fill(item.code);
      const point = await pointAtSymbol(page, editor, item.name);
      const card = page.getByRole('region', { name: `Documentación de ${item.name}` });
      await expect(card).toContainText(item.text);
      await expect(card).toContainText(item.doc);
      expect(await card.locator('pre span').count()).toBeGreaterThan(0);
      const bounds = await card.boundingBox();
      expect(bounds).not.toBeNull();
      expect(bounds!.x + bounds!.width).toBeLessThanOrEqual(page.viewportSize()!.width);
      await page.screenshot({ path: info.outputPath(`hover-${item.language}-${colorScheme}.png`) });
      await page.mouse.move(8, point.y);
      await page.waitForTimeout(300);
      const fresh = await pointAtSymbol(page, editor, item.name);
      await page.mouse.click(fresh.x, fresh.y);
      await editor.press('Alt+Shift+h');
      await expect(card).toBeFocused();
      const copy = card.getByRole('button', { name: 'Copiar documentación del símbolo' });
      await page.keyboard.press('Tab');
      await expect(copy).toBeFocused();
      await page.keyboard.press('Enter');
      await expect(card.getByRole('status')).toHaveText('Copiado');
      expect(await page.evaluate(() => navigator.clipboard.readText())).toContain(item.text);
      await page.keyboard.press('Escape');
      await expect(card).toHaveCount(0);
      await expect(editor).toBeFocused();
    }

    await page.getByLabel('Lenguaje').selectOption('JAVA');
    const java = page.getByRole('textbox', { name: 'Código Java', exact: true });
    await java.fill('class A {\n/** Calcula una suma. */ int sum(int a,int b){return a+b;}\nvoid f(){sum(1,2);}\n}');
    const second = await pointAtSymbol(page, java, '2');
    await page.mouse.click(second.x, second.y);
    const signature = page.getByRole('group', { name: 'Ayuda de firma' });
    await expect(signature.locator('mark')).toHaveText('int b');
    await pointAtSymbol(page, java, 'sum');
    const hover = page.getByRole('region', { name: 'Documentación de sum' });
    await expect(hover).toContainText('Calcula una suma.');
    await expect(signature).toBeVisible();
    await java.press('Escape');
    await expect(hover).toHaveCount(0);
    await expect(signature).toBeVisible();
    await java.press('Escape');
    await expect(signature).toHaveCount(0);
  });
}
