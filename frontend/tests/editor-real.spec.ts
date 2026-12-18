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

const signatureCases = [
  { language: 'JAVA', name: 'Java', prefix: 'class A { void send(String text, int max){} void send(String text, long limit){} void f(){ send',
    first: '"😀,(",', active: /(?:int max|long limit)/, nameInSignature: 'send(', alternate: true },
  { language: 'C', name: 'C', prefix: '#include <stdio.h>\nvoid f(){ printf',
    first: '"%d,(",', active: /^\.\.\.$/, nameInSignature: 'printf(', alternate: false },
  { language: 'CPP', name: 'C++', prefix: 'namespace n { void send(int n,int max); void send(int n,long limit); } void f(){ n::send',
    first: '(1+2),', active: /(?:int max|long limit)/, nameInSignature: 'send(', alternate: true },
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

  test(`ayuda de firma real en Java, C y C++ · ${colorScheme}`, async ({ page, request }, testInfo) => {
    const workspace = await request.get('/api/v1/workspace');
    expect(workspace.ok()).toBe(true);
    expect((await workspace.json()).generation, 'No escribir fuera del cuaderno desechable').toBe(generation);
    await page.emulateMedia({ colorScheme });
    await page.setViewportSize({ width: colorScheme === 'light' ? 1440 : 390, height: 900 });
    await page.goto('/#/ajustes');
    await page.getByLabel('Asistencia del editor').selectOption('full');
    await page.getByRole('checkbox', { name: /Sugerencias y diagnósticos automáticos/ }).check();
    await page.getByRole('checkbox', { name: /Insertar argumentos editables/ }).check();
    await page.goto('/#/reto/116');
    if (colorScheme === 'dark') await page.getByRole('tab', { name: 'Editor' }).click();
    const help = page.getByRole('group', { name: 'Ayuda de firma' });
    const active = help.locator('mark');

    for (const item of signatureCases) {
      await page.getByLabel('Lenguaje').selectOption(item.language);
      const editor = page.getByRole('textbox', { name: `Código ${item.name}`, exact: true });
      await editor.fill(item.prefix);
      await page.keyboard.insertText('(');
      await expect(help).toContainText(item.nameInSignature);
      await expect(active).toBeVisible();
      await page.keyboard.insertText(item.first);
      await expect(active).toHaveText(item.active);
      if (item.alternate) {
        const parameter = await active.textContent();
        await editor.press('Alt+PageDown');
        await expect(active).not.toHaveText(parameter ?? '');
        await editor.press('Alt+PageUp');
        await expect(active).toHaveText(parameter ?? '');
      }
      const bounds = await help.boundingBox();
      expect(bounds).not.toBeNull();
      expect(bounds!.x + bounds!.width).toBeLessThanOrEqual(page.viewportSize()!.width);
      await page.screenshot({ path: testInfo.outputPath(`firma-${item.language}-${colorScheme}.png`) });
      await editor.press('Escape');
      await expect(help).toHaveCount(0);
      await editor.press('Control+Shift+Space');
      await expect(active).toHaveText(item.active);
      await page.keyboard.insertText('3)');
      await expect(help).toHaveCount(0);
    }

    await page.getByLabel('Lenguaje').selectOption('JAVA');
    const java = page.getByRole('textbox', { name: 'Código Java', exact: true });
    await java.fill('class A { /** Text for the document. */ String inner(String first, int limit){return first;} '
      + 'void outer(String text,int count){} void f(){ outer(inner("😀,(",');
    await expect(help).toContainText('inner(');
    await expect(active).toHaveText('int limit');
    await expect(help).toContainText('Text for the document.');
    await page.keyboard.insertText('1),');
    await expect(help).toContainText('outer(');
    await expect(active).toHaveText('int count');

    await java.fill('class A { void owned(int first,int second){} void f(){ ow');
    const proposal = page.getByRole('option', { name: /owned/ }).first();
    await java.press('Control+Space');
    await expect(proposal).toBeVisible();
    await proposal.click();
    await expect(active).toHaveText('int first');
    await expect.poll(() => page.evaluate(() => getSelection()?.toString())).toBe('first');
    await page.keyboard.insertText('7');
    await java.press('Tab');
    await expect(active).toHaveText('int second');
    await expect.poll(() => page.evaluate(() => getSelection()?.toString())).toBe('second');
    await java.press('Escape');
    await expect(help).toHaveCount(0);
    await expect(java).toContainText('owned(7, second)');
  });
}
