import { expect, test } from '@playwright/test';
import type { Locator, Page } from '@playwright/test';
import { readPrepareRename, readRename, validateRenameName } from '../src/editorRefactoring';

test('el renombrado valida nombres y descarta rangos UTF-16 inválidos', { tag: '@sin-runner' }, () => {
  expect(validateRenameName('JAVA', 'total', 'count')).toBeUndefined();
  expect(validateRenameName('JAVA', 'té', 'count')).toBeUndefined();
  expect(validateRenameName('JAVA', 'class', 'count')).toMatch(/reservada/);
  expect(validateRenameName('JAVA', '1x', 'count')).toMatch(/identificador/);
  expect(validateRenameName('C', '$x', 'count')).toMatch(/identificador/);
  expect(validateRenameName('CPP', 'namespace', 'count')).toMatch(/reservada/);
  expect(validateRenameName('CPP', 'count', 'count')).toMatch(/coincide/);
  const code = '/*😀*/count';
  expect(readPrepareRename({ name: 'count', from: 6, to: 11, kind: 'field', editable: true }, code)?.name).toBe('count');
  expect(readPrepareRename({ name: 'count', from: 3, to: 11, kind: 'field', editable: true }, code)).toBeUndefined();
  expect(readRename({ name: 'total', edits: [{ from: 6, to: 11, insert: 'total' }] }, code, 'total'))
    .toMatchObject({ kind: 'ready' });
  expect(readRename({ name: 'total', edits: [{ from: 6, to: 11, insert: 'total' }, { from: 6, to: 11, insert: 'total' }] }, code, 'total'))
    .toEqual({ kind: 'unavailable' });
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

async function place(editor: Locator, source: string, token: string) {
  await editor.click();
  await editor.press('Control+Home');
  for (let i = 0; i < source.indexOf(token); i++) await editor.press('ArrowRight');
}

test('F2 previsualiza, aplica, deshace y rehace un renombrado Java', async ({ page }) => {
  test.setTimeout(90_000);
  await open(page);
  const editor = page.getByRole('textbox', { name: 'Código Java', exact: true });
  const source = 'class X { int count; int f(){ return count + this.count; } }';
  await editor.fill(source);
  await place(editor, source, 'count');
  await editor.press('F2');
  const dialog = page.getByRole('dialog', { name: /Renombrar campo/ });
  await expect(dialog).toBeVisible();
  await expect(dialog.getByLabel(/Nuevo nombre/)).toHaveValue('count');
  await dialog.getByLabel(/Nuevo nombre/).fill('total');
  await dialog.getByRole('button', { name: 'Previsualizar' }).click();
  await expect(dialog.getByRole('button', { name: 'Aplicar renombrado' })).toBeFocused();
  await expect(dialog.getByText(/3 ubicaciones/)).toBeVisible();
  await dialog.getByRole('button', { name: 'Aplicar renombrado' }).click();
  await expect(editor).toHaveText(source.replaceAll('count', 'total'));
  await editor.press('Control+z');
  await expect(editor).toHaveText(source);
  await editor.press('Control+y');
  await expect(editor).toHaveText(source.replaceAll('count', 'total'));
});

test('el menú contextual abre el renombrado y Escape lo cancela', async ({ page }) => {
  await open(page, 'dark');
  const editor = page.getByRole('textbox', { name: 'Código C', exact: true });
  await page.getByLabel('Lenguaje').selectOption('C');
  const cEditor = page.getByRole('textbox', { name: 'Código C', exact: true });
  const source = 'int count; int f(void){ return count; }';
  await cEditor.fill(source);
  await place(cEditor, source, 'count');
  await cEditor.press('Shift+F10');
  await page.getByRole('button', { name: 'Renombrar símbolo (F2)' }).click();
  const dialog = page.getByRole('dialog', { name: /Renombrar variable/ });
  await expect(dialog).toBeVisible();
  await dialog.press('Escape');
  await expect(dialog).toHaveCount(0);
  await expect(cEditor).toBeFocused();
  expect(editor).toBeTruthy();
});

test('una colisión se rechaza sin cambiar el código', async ({ page }) => {
  await open(page);
  const editor = page.getByRole('textbox', { name: 'Código Java', exact: true });
  const source = 'class X { int f(){ int a=1; int b=2; return a+b; } }';
  await editor.fill(source);
  await place(editor, source, 'a=');
  await editor.press('F2');
  const dialog = page.getByRole('dialog', { name: /Renombrar variable/ });
  await expect(dialog).toBeVisible();
  await dialog.getByLabel(/Nuevo nombre/).fill('1bad');
  await expect(dialog.getByRole('button', { name: 'Previsualizar' })).toBeDisabled();
  await dialog.getByLabel(/Nuevo nombre/).fill('b');
  await dialog.getByRole('button', { name: 'Previsualizar' }).click();
  await expect(dialog.getByRole('alert')).toBeVisible();
  await expect(editor).toHaveText(source);
});

test('una respuesta de renombrado obsoleta no se aplica', async ({ page }) => {
  await open(page);
  const editor = page.getByRole('textbox', { name: 'Código Java', exact: true });
  const source = 'class X { int count; int f(){ return count; } }';
  await editor.fill(source);
  await place(editor, source, 'count');
  let release!: () => void;
  const held = new Promise<void>(resolve => { release = resolve; });
  await page.route('**/editor/analyze', async route => {
    const body = route.request().postDataJSON() as { operation?: string };
    if (body.operation !== 'rename') return route.continue();
    await held;
    return route.fulfill({ json: {
      name: 'total', edits: [{ from: 6, to: 11, insert: 'total' }],
    }}).catch(() => undefined);
  });
  await editor.press('F2');
  const dialog = page.getByRole('dialog', { name: /Renombrar campo/ });
  await expect(dialog).toBeVisible();
  await dialog.getByLabel(/Nuevo nombre/).fill('total');
  const pending = page.waitForRequest(request => request.url().includes('/editor/analyze')
    && (request.postDataJSON() as { operation?: string }).operation === 'rename');
  await dialog.getByRole('button', { name: 'Previsualizar' }).click();
  await pending;
  await editor.fill('class Changed {}');
  release();
  await expect(dialog.getByRole('alert')).toContainText(/cambió/);
  await expect(editor).toHaveText('class Changed {}');
});

test('C y C++ renombran mediante el analizador real', async ({ page }) => {
  await open(page);
  await page.getByLabel('Lenguaje').selectOption('C');
  const cEditor = page.getByRole('textbox', { name: 'Código C', exact: true });
  const cSource = 'int run(int); int g(void){ return run(3); } int run(int x){ return x; }';
  await cEditor.fill(cSource);
  await place(cEditor, cSource, 'run');
  await cEditor.press('F2');
  let dialog = page.getByRole('dialog', { name: /Renombrar función/ });
  await dialog.getByLabel(/Nuevo nombre/).fill('go');
  await dialog.getByRole('button', { name: 'Previsualizar' }).click();
  await dialog.getByRole('button', { name: 'Aplicar renombrado' }).click();
  await expect(cEditor).toHaveText(cSource.replaceAll('run', 'go'));

  await page.getByLabel('Lenguaje').selectOption('CPP');
  const cppEditor = page.getByRole('textbox', { name: 'Código C++', exact: true });
  const cppSource = 'int run(int); int g(){ return run(3); } int run(int x){ return x; }';
  await cppEditor.fill(cppSource);
  await place(cppEditor, cppSource, 'run');
  await cppEditor.press('F2');
  dialog = page.getByRole('dialog', { name: /Renombrar función/ });
  await dialog.getByLabel(/Nuevo nombre/).fill('go');
  await dialog.getByRole('button', { name: 'Previsualizar' }).click();
  await dialog.getByRole('button', { name: 'Aplicar renombrado' }).click();
  await expect(cppEditor).toHaveText(cppSource.replaceAll('run', 'go'));
});

test('81 referencias se rechazan sin aplicación parcial', async ({ page }) => {
  await open(page);
  const editor = page.getByRole('textbox', { name: 'Código Java', exact: true });
  const source = `class X { void f(){ int v=0; ${'v++;'.repeat(80)} } }`;
  await editor.fill(source);
  await place(editor, source, 'v=');
  await editor.press('F2');
  const dialog = page.getByRole('dialog', { name: /Renombrar variable/ });
  await expect(dialog).toBeVisible();
  await dialog.getByLabel(/Nuevo nombre/).fill('total');
  await dialog.getByRole('button', { name: 'Previsualizar' }).click();
  await expect(dialog.getByRole('alert')).toBeVisible();
  await expect(editor).toHaveText(source);
});
