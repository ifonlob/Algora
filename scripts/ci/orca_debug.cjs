const { chromium, expect } = require('../../frontend/node_modules/@playwright/test');
const { execFileSync } = require('node:child_process');
const fs = require('node:fs/promises');

async function main() {
  const browser = await chromium.launch({ headless: false, args: [
    '--force-renderer-accessibility', '--ozone-platform=x11', '--disable-features=Translate',
  ] });
  try {
    const page = await browser.newPage({ viewport: { width: 1400, height: 900 } });
    const base = process.env.RETOLAB_E2E_URL;
    expect((await (await page.request.get(`${base}/api/v1/workspace`)).json()).generation)
      .toBe(process.env.ALGORA_EDITOR_E2E_GENERATION);
    await page.goto(`${base}/#/reto/116`);
    await page.getByLabel('Lenguaje').selectOption('C');
    const editor = page.getByRole('textbox', { name: 'Código C', exact: true });
    await editor.fill('int main(){\n int i=2;\n i++;\n return 0;\n}');
    const key = chord => execFileSync('xdotool', ['key', '--clearmodifiers', '--delay', '450', chord]);
    const panel = page.getByRole('region', { name: 'Depuración' });
    const button = name => page.getByRole('button', { name, exact: true });
    const speech = async () => (await fs.readFile(process.env.ORCA_RAW_LOG, 'utf8'))
      .split('\n').filter(line => line.includes('SPEECH OUTPUT:')).map(line => line.replace(/ \{.*/, ''));
    const hears = async text => expect.poll(async () => (await speech()).join('\n'), { timeout: 8000 }).toMatch(text);
    await hears(/Código C entry/);
    await button('Depurar').focus();
    await expect(button('Depurar')).toBeFocused();
    key('Return');
    await expect(panel.getByRole('heading', { name: 'Depuración', exact: true })).toBeFocused();
    key('Tab');
    await expect(button('Iniciar')).toBeFocused();
    key('Return');
    await expect(panel.getByRole('status')).toContainText('Línea 2');
    await expect(button('Reiniciar')).toBeFocused();
    // Let Orca finish the polite live-region announcement before Tab interrupts speech.
    await page.waitForTimeout(1200);
    for (const name of ['Detener', 'Continuar', 'Entrar', 'Paso por encima']) {
      key('Tab');
      await expect(button(name)).toBeFocused();
    }
    key('Return');
    await expect(panel.getByRole('status')).toContainText('Línea 3');
    await page.waitForTimeout(1200);
    await expect(panel.getByText('i', { exact: true })).toBeVisible();
    await page.screenshot({ path: `${process.env.ORCA_EVIDENCE}/orca-debug.png` });
    key('Escape');
    await expect(editor).toBeFocused();
    await expect(panel).toHaveCount(0);
    for (const phrase of [/Depuración/, /Iniciar/, /Línea 2/, /Paso por encima/, /Línea 3/]) await hears(phrase);
    await fs.writeFile(`${process.env.ORCA_EVIDENCE}/orca-debug.log`, (await speech()).join('\n') + '\n');
    console.log('Orca anunció Iniciar, Línea 2, Paso por encima y Línea 3. Escape devolvió el foco al editor.');
  } finally { await browser.close(); }
}
main().catch(error => { console.error(error); process.exitCode = 1; });
