const { chromium, expect } = require('../../frontend/node_modules/@playwright/test');
const { execFileSync } = require('node:child_process');
const fs = require('node:fs/promises');

function key(chord) {
  execFileSync('xdotool', ['key', '--clearmodifiers', chord]);
}

async function main() {
  const browser = await chromium.launch({
    headless: false, args: ['--force-renderer-accessibility', '--ozone-platform=x11', '--disable-features=Translate'],
  });
  try {
    const page = await browser.newPage({ viewport: { width: 1300, height: 900 } });
    const base = process.env.RETOLAB_E2E_URL;
    const workspace = await page.request.get(`${base}/api/v1/workspace`);
    expect((await workspace.json()).generation).toBe(process.env.ALGORA_EDITOR_E2E_GENERATION);
    await page.goto(`${base}/#/ajustes`);
    await page.getByLabel('Asistencia del editor').selectOption('full');
    await page.getByRole('checkbox', { name: /Sugerencias y diagnósticos automáticos/ }).setChecked(false);
    await page.goto(`${base}/#/reto/116`);
    await page.getByLabel('Lenguaje').selectOption('JAVA');
    const editor = page.getByRole('textbox', { name: 'Código Java', exact: true });
    await editor.fill('class Outer {\n int target(){return 1;}\n int use(){return target();}\n}');
    await editor.press('Control+Home');
    await editor.press('ArrowDown');
    await editor.press('ArrowDown');
    await editor.press('End');
    for (let i = 0; i < 7; i++) await editor.press('ArrowLeft');
    key('shift+F12');
    const results = page.getByRole('region', { name: 'Resultado de asistencia' });
    await expect(results.getByRole('heading', { name: 'Referencias' })).toBeFocused({ timeout: 12_000 });
    await page.waitForTimeout(1400);
    key('Tab');
    await expect(results.getByRole('button', { name: 'Cerrar' })).toBeFocused();
    await page.waitForTimeout(1200);
    key('Tab');
    await expect(results.getByRole('button', { name: /Línea 2, columna/ })).toBeFocused();
    await page.waitForTimeout(1400);
    key('Return');
    await expect(editor).toBeFocused();
    expect(await editor.evaluate(element => element.ownerDocument.getSelection()?.toString())).toBe('target');
    key('shift+F12');
    await expect(results.getByRole('heading')).toBeFocused();
    key('Escape');
    await expect(results).toHaveCount(0);
    await expect(editor).toBeFocused();
    await page.waitForTimeout(1000);
    key('shift+F10');
    const menu = page.getByRole('region', { name: 'Menú de navegación' });
    await expect(menu.getByRole('button', { name: 'Definición', exact: true })).toBeFocused();
    await page.waitForTimeout(1400);
    await expect(menu.getByRole('button', { name: 'Definición', exact: true })).toBeFocused();
    key('Escape');
    await expect(menu).toHaveCount(0);
    await expect(editor).toBeFocused();
    const structure = page.getByRole('button', { name: 'Estructura', exact: true });
    key('ctrl+m');
    for (let attempt = 0; attempt < 8; attempt++) {
      if (await structure.evaluate(button => button === document.activeElement)) break;
      key('shift+Tab');
      await page.waitForTimeout(200);
    }
    await expect(structure).toBeFocused();
    await page.waitForTimeout(1000);
    key('Return');
    const outline = page.getByRole('region', { name: 'Estructura del documento' });
    await expect(outline.getByRole('button', { name: 'Outer · Línea 1' })).toBeVisible();
    await expect(outline.getByRole('button', { name: 'Cerrar estructura' })).toBeFocused();
    await page.waitForTimeout(1200);
    key('Tab');
    await expect(outline.getByRole('button', { name: 'Outer · Línea 1' })).toBeFocused();
    await page.waitForTimeout(1500);
    await page.screenshot({ path: `${process.env.ORCA_EVIDENCE}/orca-navegacion.png` });
    key('Return');
    await expect(editor).toBeFocused();
    await expect(page.getByRole('navigation', { name: 'Ruta semántica' }).getByRole('button', { name: 'Outer' })).toBeVisible();
    const log = await fs.readFile(process.env.ORCA_RAW_LOG, 'utf8');
    const speech = log.split('\n').filter(line => line.includes('SPEECH OUTPUT:'));
    const phrases = [/Referencias heading/, /Línea 2, columna/, /Definición/,
      /Estructura del documento landmark/, /Cerrar estructura/, /Outer.*Línea 1/];
    for (const phrase of phrases) {
      expect(speech.some(line => phrase.test(line)), `Orca debe anunciar: ${phrase}`).toBe(true);
    }
    await fs.writeFile(`${process.env.ORCA_EVIDENCE}/orca-anuncios.log`,
      speech.filter(line => phrases.some(pattern => pattern.test(line))).map(line => line.replace(/ \{.*/, '')).join('\n') + '\n');
    console.log('Orca anunció referencias, su ubicación, menú y estructura; Enter navegó al texto exacto.');
  } finally {
    await browser.close();
  }
}

main().catch(error => { console.error(error); process.exitCode = 1; });
