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
    await editor.fill('public class solution{public static void main(String[] args)throws Exception{Thread.sleep(1);}}');
    await page.getByRole('button', { name: /^Juez/ }).click();
    const panel = page.getByRole('region', { name: 'Restricciones del juez' });
    await expect(panel.getByRole('heading', { name: 'Restricciones del juez' })).toBeFocused({ timeout: 15_000 });
    key('Tab');
    await expect(panel.getByRole('button', { name: 'Cerrar restricciones' })).toBeFocused();
    await expect(panel.getByText('JUDGE-JAVA-THREAD').first()).toBeVisible({ timeout: 15_000 });
    await page.waitForTimeout(1200);
    await panel.getByRole('button', { name: 'Cerrar restricciones' }).focus();
    key('Tab');
    await expect(panel.getByRole('button', { name: /Línea 1/ }).first()).toBeFocused();
    await page.waitForTimeout(1200);
    await page.screenshot({ path: `${process.env.ORCA_EVIDENCE}/orca-juez.png` });
    key('Escape');
    await expect(panel).toHaveCount(0);
    await expect(editor).toBeFocused();
    const log = await fs.readFile(process.env.ORCA_RAW_LOG, 'utf8');
    const speech = log.split('\n').filter(line => line.includes('SPEECH OUTPUT:'));
    const phrases = [/Restricciones del juez/, /Incompatibilidades/, /Línea 1, columna/];
    for (const phrase of phrases) {
      expect(speech.some(line => phrase.test(line)), `Orca debe anunciar: ${phrase}`).toBe(true);
    }
    await fs.writeFile(`${process.env.ORCA_EVIDENCE}/orca-juez-anuncios.log`,
      speech.filter(line => phrases.some(pattern => pattern.test(line)))
        .map(line => line.replace(/ \{.*/, '')).join('\n') + '\n');
    console.log('Orca anunció el panel del juez, la regla, el botón de ubicación y el cierre; Escape devolvió el foco al editor.');
  } finally {
    await browser.close();
  }
}

main().catch(error => { console.error(error); process.exitCode = 1; });
