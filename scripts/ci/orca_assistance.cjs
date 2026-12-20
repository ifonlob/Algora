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
    await page.getByRole('checkbox', { name: /Sugerencias y diagnósticos automáticos/ }).setChecked(true);
    await page.goto(`${base}/#/reto/116`);
    await page.getByLabel('Lenguaje').selectOption('JAVA');
    const editor = page.getByRole('textbox', { name: 'Código Java', exact: true });
    // Let Orca switch between focus and browse mode before the next keystroke.
    const pause = () => page.waitForTimeout(1700);

    await editor.fill('class A { int f(){ int value=1; return valu; } }');
    await expect(editor.locator('.cm-lintRange-error').first()).toContainText('valu', { timeout: 12000 });
    key('alt+shift+d');
    await pause();
    key('Escape');
    await expect(editor).toBeFocused();
    await page.waitForTimeout(1200);
    key('ctrl+period');
    await pause();
    await page.getByRole('button', { name: /Aplicar: .*Cambiar/ }).focus();
    await pause();
    key('Return');
    await expect(editor).toContainText('return value;');
    await page.waitForTimeout(1200);

    await editor.fill('class A { /** Calcula la suma. */ int sum(int x){return x;} void f(){sum(1);} }');
    await editor.press('Control+End');
    for (let i = 0; i < 9; i++) await editor.press('ArrowLeft');
    key('alt+shift+h');
    await pause();
    key('Tab');
    await pause();
    key('Escape');
    await expect(editor).toBeFocused();
    await page.waitForTimeout(1200);

    await editor.fill('class A { void send(String text, int max){} void f(){ send');
    await page.keyboard.insertText('(');
    const active = page.getByRole('group', { name: 'Ayuda de firma' }).locator('mark');
    await expect(active).toContainText('String text');
    await pause();
    await page.keyboard.insertText('"abc",');
    await expect(active).toHaveText('int max');
    await page.waitForTimeout(1200);
    key('Escape');
    await editor.fill('class A { String f(){return "abc".sub');
    key('ctrl+space');
    await expect(page.getByRole('option', { name: /substring/ }).first()).toBeVisible();
    await pause();
    key('Down');
    await pause();
    key('Escape');
    await expect(editor).toBeFocused();
    await pause();
    const log = await fs.readFile(process.env.ORCA_RAW_LOG, 'utf8');
    const speech = log.split('\n').filter(line => line.includes('SPEECH OUTPUT:'));
    const phrases = [/Problemas heading/, /Correcciones heading/, /1 corrección disponible/,
      /Aplicar: Cambiar.*value/, /Documentación de sum/, /Copiar documentación del símbolo/,
      /Parámetro activo: .*String text|send\(.*String text, int max/, /Sugerencias List/,
      /substring\(int arg0\)/, /substring\(int arg0, int arg1\)/];
    for (const phrase of phrases) {
      expect(speech.some(line => phrase.test(line)), `Orca debe anunciar ${phrase}`).toBe(true);
    }
    const announcements = speech.filter(line => phrases.some(pattern => pattern.test(line)))
      .map(line => line.replace(/ \{.*/, ''));
    await fs.writeFile(`${process.env.ORCA_EVIDENCE}/orca-asistencia.log`, announcements.join('\n') + '\n');
    console.log('Orca anunció problemas, corrección, documentación, firma y ambas propuestas.');
  } finally {
    await browser.close();
  }
}

main().catch(error => { console.error(error); process.exitCode = 1; });
