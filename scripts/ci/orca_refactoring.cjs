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
    const source = 'class X { int count; int f(){ return count; } }';
    await editor.fill(source);
    await editor.press('Control+Home');
    for (let i = 0; i < source.indexOf('count'); i++) await editor.press('ArrowRight');
    key('F2');
    const dialog = page.getByRole('dialog', { name: /Renombrar campo/ });
    await expect(dialog).toBeVisible({ timeout: 12_000 });
    await expect(dialog.getByLabel(/Nuevo nombre/)).toBeFocused();
    await expect(dialog.getByLabel(/Nuevo nombre/)).toHaveValue('count');
    await page.waitForTimeout(1400);
    key('ctrl+a');
    execFileSync('xdotool', ['type', '--clearmodifiers', 'total']);
    await expect(dialog.getByLabel(/Nuevo nombre/)).toHaveValue('total');
    key('Tab');
    await expect(dialog.getByRole('button', { name: 'Previsualizar' })).toBeFocused();
    await page.waitForTimeout(1200);
    key('Return');
    await expect(dialog.getByRole('button', { name: 'Aplicar renombrado' })).toBeFocused({ timeout: 15_000 });
    await expect(dialog.getByText(/2 ubicaciones/)).toBeVisible();
    await page.waitForTimeout(1400);
    await page.screenshot({ path: `${process.env.ORCA_EVIDENCE}/orca-renombrado.png` });
    key('Return');
    await expect(editor).toBeFocused();
    expect(await editor.evaluate(element => element.textContent)).toContain('total');
    expect(await editor.evaluate(element => element.textContent)).not.toContain('count');
    const log = await fs.readFile(process.env.ORCA_RAW_LOG, 'utf8');
    const speech = log.split('\n').filter(line => line.includes('SPEECH OUTPUT:'));
    const phrases = [/Renombrar campo/, /Nuevo nombre para/, /Previsualizar/, /Aplicar renombrado/, /ubicaciones/];
    for (const phrase of phrases) {
      expect(speech.some(line => phrase.test(line)), `Orca debe anunciar: ${phrase}`).toBe(true);
    }
    await fs.writeFile(`${process.env.ORCA_EVIDENCE}/orca-renombrado-anuncios.log`,
      speech.filter(line => phrases.some(pattern => pattern.test(line)))
        .map(line => line.replace(/ \{.*/, '')).join('\n') + '\n');
    console.log('Orca anunció el diálogo de renombrado, la entrada, los botones y la vista previa; Enter aplicó el cambio.');
  } finally {
    await browser.close();
  }
}

main().catch(error => { console.error(error); process.exitCode = 1; });
