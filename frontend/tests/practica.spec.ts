import { expect, test } from '@playwright/test';

const solution = `import java.util.Scanner;
public class solution {
    public static void main(String[] args) {
        Scanner in = new Scanner(System.in);
        int casos = in.nextInt();
        for (int i = 0; i < casos; i++) {
            System.out.println(in.nextInt() / 100);
        }
    }
}`;

test('catalogar, ejecutar Java, solicitar una pista y reabrir el borrador', async ({ page, context }) => {
  await page.goto('/#/catalogo');
  await page.getByRole('textbox', { name: 'Buscar por ID o título' }).fill('595');
  await page.getByRole('link', { name: /#595.*En qué volumen/ }).click();
  await expect(page.getByRole('heading', { level: 1 })).toContainText('¿En qué volumen?');
  const reading = page.getByRole('region', { name: 'Enunciado, notas e historial' });
  await expect(reading.getByLabel('Entrada de ejemplo')).toContainText('306');
  await expect(reading.getByLabel('Salida esperada')).toContainText('3');
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  await editor.press('Control+f');
  await expect(page.getByRole('textbox', { name: 'Buscar', exact: true })).toBeVisible();
  await page.keyboard.press('Escape');
  await editor.fill(solution);
  await expect(page.getByText('Guardado', { exact: true })).toBeVisible();
  const started = page.waitForResponse(response => response.url().endsWith('/problems/595/runs')
    && response.request().method() === 'POST' && response.status() === 202);
  await page.getByRole('button', { name: /Ejecutar muestras/ }).click();
  const run = await (await started).json();
  await expect(page.getByText(new RegExp(`Revisión ${run.revisionId.slice(0, 8)}`))).toBeVisible();
  await expect(page.getByText('Coincide con la salida esperada', { exact: true })).toBeVisible();
  await expect(page.getByText('Oficial: no registrado', { exact: true })).toBeVisible();
  await page.getByText('Tutor de práctica', { exact: true }).click();
  await page.getByRole('button', { name: 'Dame una pista', exact: true }).click();
  await expect(page.getByText(/guía por reglas · Nivel 1/)).toBeVisible();
  await expect(page.getByText(/¿qué dato abres primero/)).toBeVisible();
  await expect(page.getByRole('button', { name: 'Aplicar al editor' })).toHaveCount(0);

  await page.close();
  const reopened = await context.newPage();
  await reopened.goto('/#/reto/595');
  await expect(reopened.getByRole('textbox', { name: 'Código Java' })).toContainText('System.out.println(in.nextInt() / 100);');
  await expect(reopened.getByText('Coincide con la salida esperada', { exact: true })).toBeVisible();
});

test('tabs y foco de teclado en práctica móvil', { tag: '@sin-runner' }, async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto('/#/reto/116');
  const reading = page.getByRole('tab', { name: 'Enunciado' });
  const editor = page.getByRole('tab', { name: 'Editor' });
  await expect(reading).toHaveAttribute('aria-selected', 'true');
  await reading.focus();
  await page.keyboard.press('ArrowRight');
  await expect(editor).toBeFocused();
  await expect(editor).toHaveAttribute('aria-selected', 'true');
  await expect(page.getByRole('textbox', { name: 'Código Java' })).toBeVisible();
  await page.keyboard.press('ArrowRight');
  await expect(page.getByRole('tab', { name: 'Resultados' })).toBeFocused();
  await expect(page.getByRole('textbox', { name: 'Código Java' })).toBeHidden();
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
});

test('el editor conserva acceso por teclado al cambiar entre pestañas y paneles', { tag: '@sin-runner' }, async ({ page }) => {
  await page.setViewportSize({ width: 680, height: 800 });
  await page.goto('/#/reto/116');
  await page.getByRole('tab', { name: 'Editor' }).click();
  const code = page.getByRole('textbox', { name: 'Código Java' });
  await expect(code).toBeVisible();
  await page.setViewportSize({ width: 681, height: 800 });
  // El contenido de CodeMirror puede ser más alto que la vista desplazable.
  const panel = page.getByRole('region', { name: 'Editor Java' });
  for (const [name, key] of [['Anchura del enunciado', 'ArrowRight'], ['Altura del editor', 'ArrowUp']]) {
    const handle = page.getByRole('separator', { name });
    await handle.focus();
    const before = await panel.boundingBox();
    await page.keyboard.press(key);
    await expect(handle).toBeFocused();
    const dimension = key === 'ArrowRight' ? 'width' : 'height';
    await expect.poll(async () => (await panel.boundingBox())?.[dimension]).toBeLessThan(before![dimension]);
  }
  await code.focus();
  await page.keyboard.press('Escape');
  await page.keyboard.press('Tab');
  await expect(page.getByRole('button', { name: 'Descargar', exact: true })).toBeFocused();
  await page.setViewportSize({ width: 360, height: 800 });
  await page.keyboard.press('Control+Home');
  await expect(page.getByRole('tab', { name: 'Editor' })).toHaveAttribute('aria-selected', 'true');
  for (const name of [/Ejecutar muestras/, /Enviar al juez/, /Confirmar AC/]) {
    await expect(page.getByRole('button', { name })).toBeInViewport({ ratio: 1 });
  }
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(360);
});

test('respalda y recupera una edición cuando el guardado queda sin conexión', { tag: '@sin-runner' }, async ({ page }) => {
  await page.goto('/#/reto/149');
  await page.route('**/api/v1/problems/149/draft', route =>
    route.request().method() === 'PUT' ? route.abort('failed') : route.continue());
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  const code = `public class solution { // cambio conservado en el navegador ${Date.now()}\n}`;
  await editor.fill(code);
  await expect(page.getByText('Respaldo local', { exact: true })).toBeVisible();
  await page.unroute('**/api/v1/problems/149/draft');
  await page.reload();
  await expect(editor).toContainText('cambio conservado en el navegador');
  await expect(page.getByText('Guardado', { exact: true })).toBeVisible();
});

test('carga plantillas, ejecuta C y C++ y recupera cada borrador por separado', async ({ page }) => {
  await page.goto('/#/reto/595');
  await expect(page).toHaveTitle('Espacio de práctica · Algora');
  const language = page.getByRole('combobox', { name: 'Lenguaje' });
  await expect(language).toHaveValue('JAVA');
  const java = page.getByRole('textbox', { name: 'Código Java' });
  const javaCode = await java.textContent();

  await language.selectOption('C');
  const c = page.getByRole('textbox', { name: 'Código C', exact: true });
  await expect(c).toContainText('#include <stdio.h>');
  await expect(c).toContainText('scanf("%d", &casos)');
  await c.fill(`#include <stdio.h>
int main(void) {
    int casos, id;
    if (scanf("%d", &casos) != 1) return 1;
    while (casos-- > 0 && scanf("%d", &id) == 1) printf("%d\\n", id / 100);
    return 0;
}`);

  // El autoguardado del primer lenguaje debe sobrevivir a un cambio inmediato.
  await language.selectOption('CPP');
  const cpp = page.getByRole('textbox', { name: 'Código C++', exact: true });
  await expect(cpp).toContainText('#include <iostream>');
  await expect(cpp).toContainText('std::cin >> casos');
  await cpp.fill('#include <iostream>\nint main() { std::cout << ; }');
  const execute = page.getByRole('button', { name: /Ejecutar muestras/ });
  await execute.click();
  await expect(page.getByLabel('Diagnóstico del compilador')).toContainText('solution.cpp');

  await cpp.fill(`#include <iostream>
int main() {
    int casos, id;
    if (!(std::cin >> casos)) return 1;
    while (casos-- > 0 && (std::cin >> id)) std::cout << id / 100 << '\\n';
}`);
  await execute.click();
  await expect(page.getByText('Coincide con la salida esperada', { exact: true })).toBeVisible();
  await expect(page.getByText('Guardado', { exact: true })).toBeVisible();
  const download = page.waitForEvent('download');
  await page.getByRole('button', { name: 'Descargar', exact: true }).click();
  expect((await download).suggestedFilename()).toBe('solution.cpp');

  await page.reload();
  await expect(language).toHaveValue('CPP');
  await expect(cpp).toContainText('std::cout << id / 100');
  await language.selectOption('C');
  await expect(c).toContainText('printf("%d\\n", id / 100)');
  await expect(page.getByText(/Los resultados corresponden al código ejecutado/)).toBeVisible();
  const started = page.waitForResponse(response => response.url().endsWith('/problems/595/runs')
    && response.request().method() === 'POST' && response.status() === 202);
  await execute.click();
  const cRun = await (await started).json();
  expect(cRun.language).toBe('C');
  await expect(page.getByText(new RegExp(`Revisión ${cRun.revisionId.slice(0, 8)} · C(?:\\s|$)`))).toBeVisible();
  await expect(page.getByText('Coincide con la salida esperada', { exact: true })).toBeVisible();
  await language.selectOption('JAVA');
  await expect(java).toHaveText(javaCode ?? '');
});
