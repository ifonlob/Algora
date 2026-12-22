import { expect, test } from '@playwright/test';
import type { Locator, Page } from '@playwright/test';
import { readJudgeFindings } from '../src/editorJudge';

test('las restricciones validan perfil, origen oficial y rangos UTF-16', { tag: '@sin-runner' }, () => {
  const code = '/*😀*/system';
  const base = {
    from: 6, to: 12, severity: 'error', category: 'incompatible', rule: 'JUDGE-C-PROCESS',
    source: 'aceptaelreto', profile: 'aceptaelreto-public-v1',
    url: 'https://aceptaelreto.com/doc/faq.php#restricciones', message: 'Prohibido.',
  };
  expect(readJudgeFindings([base], code)).toHaveLength(1);
  expect(readJudgeFindings([{ ...base, url: 'https://example.com/x' }], code)).toHaveLength(0);
  expect(readJudgeFindings([{ ...base, profile: 'otra' }], code)).toHaveLength(0);
  expect(readJudgeFindings([{ ...base, from: 3 }], code)).toHaveLength(0);
  expect(readJudgeFindings([{ ...base, category: 'recommendation' }], code)).toHaveLength(0);
  expect(readJudgeFindings('no es una lista', code)).toBeUndefined();
});

const generation = process.env.ALGORA_EDITOR_E2E_GENERATION;

async function open(page: Page, colorScheme: 'light' | 'dark' = 'light') {
  test.skip(!generation, 'Requiere la instancia de prueba con analizadores reales.');
  expect((await (await page.request.get('/api/v1/workspace')).json()).generation).toBe(generation);
  await page.emulateMedia({ colorScheme });
  await page.setViewportSize({ width: colorScheme === 'light' ? 1440 : 390, height: 900 });
  await page.goto('/#/ajustes');
  await page.getByLabel('Asistencia del editor').selectOption('full');
  await page.getByRole('checkbox', { name: /Sugerencias y diagnósticos automáticos/ }).uncheck();
  await page.goto('/#/reto/116');
  if (colorScheme === 'dark') await page.getByRole('tab', { name: 'Editor' }).click();
}

async function consult(page: Page): Promise<Locator> {
  await page.getByRole('button', { name: /^Juez/ }).click();
  return page.getByRole('region', { name: 'Restricciones del juez' });
}

test('Java: Thread se clasifica como incompatible con enlace oficial', async ({ page }) => {
  await open(page);
  const editor = page.getByRole('textbox', { name: 'Código Java', exact: true });
  const source = 'public class solution{public static void main(String[] args)throws Exception{Thread.sleep(1);}}';
  await editor.fill(source);
  const panel = await consult(page);
  await expect(panel.getByText('JUDGE-JAVA-THREAD').first()).toBeVisible();
  await expect(panel.getByText('Incompatible').first()).toBeVisible();
  const link = panel.getByRole('link', { name: 'Documentación oficial' }).first();
  await expect(link).toHaveAttribute('href', 'https://aceptaelreto.com/doc/faq.php#bibliotecas');
  await expect(editor).toHaveText(source);
  await panel.getByRole('button', { name: /Línea 1/ }).first().click();
  await expect(editor).toBeFocused();
  await expect.poll(async () => editor.evaluate(element =>
    element.ownerDocument.getSelection()?.toString())).toBe('Thread');
});

test('C++: system es incompatible y endl es recomendación', async ({ page }) => {
  await open(page, 'dark');
  await page.getByLabel('Lenguaje').selectOption('CPP');
  const editor = page.getByRole('textbox', { name: 'Código C++', exact: true });
  await editor.fill('#include <iostream>\n#include <cstdlib>\nint main(){std::system("x"); std::cout<<std::endl; return 0;}');
  const panel = await consult(page);
  await expect(panel.getByText(/Incompatibilidades: 1 · Recomendaciones: 1/)).toBeVisible();
  await expect(panel.getByText('JUDGE-C-PROCESS')).toBeVisible();
  await expect(panel.getByText('JUDGE-CPP-ENDL')).toBeVisible();
  await panel.getByRole('button', { name: 'Cerrar restricciones' }).click();
  await expect(panel).toHaveCount(0);
  await expect(editor).toBeFocused();
});

test('un programa válido no recibe restricciones del juez', async ({ page }) => {
  await open(page);
  await page.getByLabel('Lenguaje').selectOption('C');
  const editor = page.getByRole('textbox', { name: 'Código C', exact: true });
  await editor.fill('#include <stdio.h>\nint main(){puts("system Thread"); return 0;}');
  const panel = await consult(page);
  await expect(panel.getByText(/No se encontraron restricciones/)).toBeVisible();
});

test('salir del editor cancela la consulta pendiente del juez', async ({ page }) => {
  await open(page);
  let release!: () => void;
  const held = new Promise<void>(resolve => { release = resolve; });
  await page.route('**/editor/analyze', async route => {
    await held;
    await route.fulfill({ json: [] }).catch(() => undefined);
  });
  const started = page.waitForRequest(r => r.url().endsWith('/editor/analyze') && r.postDataJSON().operation === 'judge');
  await consult(page);
  const request = await started;
  const failed = page.waitForEvent('requestfailed', { predicate: r => r === request, timeout: 2500 });
  try {
    await page.evaluate(() => { location.hash = '#/catalogo'; });
    await failed;
  } finally {
    release();
  }
});

test('una respuesta obsoleta del juez no se muestra como resultado', async ({ page }) => {
  await open(page);
  const editor = page.getByRole('textbox', { name: 'Código Java', exact: true });
  await editor.fill('public class solution{public static void main(String[] args)throws Exception{Thread.sleep(1);}}');
  let release!: () => void;
  const held = new Promise<void>(resolve => { release = resolve; });
  await page.route('**/editor/analyze', async route => {
    const body = route.request().postDataJSON() as { operation?: string };
    if (body.operation !== 'judge') return route.continue();
    await held;
    return route.fulfill({ json: [] }).catch(() => undefined);
  });
  const panel = await consult(page);
  await expect(panel.getByText(/Comprobando/)).toBeVisible();
  await editor.fill('public class solution{public static void main(String[] args){}}');
  release();
  await expect(panel.getByText(/No se encontraron restricciones/)).toHaveCount(0);
  await expect(editor).toHaveText('public class solution{public static void main(String[] args){}}');
});
