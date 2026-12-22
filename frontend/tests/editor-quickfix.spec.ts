import { expect, test } from '@playwright/test';
import type { Page, Route } from '@playwright/test';
import { readCodeActions } from '../src/editorQuickFix';

const MOD = process.platform === 'darwin' ? 'Meta' : 'Control';

const diagnostic = { from: 29, to: 33, severity: 'error', source: 'clangd',
  code: 'undeclared_var_use_suggest', message: "Use of undeclared identifier 'cout'", related: [] };

test('las acciones validan rangos UTF-16, solapes y duplicados', { tag: '@sin-runner' }, () => {
  const code = '#include <iostream>\nint f(){ cout << 1; }';
  const action = { title: 'Apply fix', preferred: true, diagnostic,
    edits: [{ from: 29, to: 33, insert: 'std::cout' }] };
  const result = readCodeActions([action, action,
    { ...action, title: 'solapada', edits: [{ from: 29, to: 33, insert: 'x' }, { from: 31, to: 34, insert: 'y' }] },
    { ...action, title: 'fuera', edits: [{ from: 29, to: 99, insert: 'x' }] },
    { ...action, diagnostic: { ...diagnostic, from: -1 } },
  ], code);
  expect(result).toHaveLength(1);
  expect(result[0].edits[0]).toMatchObject({ from: 29, to: 33, insert: 'std::cout', expected: 'cout' });
  expect(() => readCodeActions({ actions: [] }, code)).toThrow('Respuesta de correcciones inválida');
});

async function setup(page: Page, analyze: (route: Route) => Promise<void>) {
  const storedCode = { JAVA: 'class A {}', C: 'int main(void) {}', CPP: 'int main() {}' };
  await page.route('**/api/v1/**', async route => {
    const request = route.request();
    const { pathname, searchParams } = new URL(request.url());
    const path = pathname.slice('/api/v1'.length);
    if (path === '/editor/analyze') return analyze(route);
    if (path === '/workspace') return route.fulfill({ json: {
      generation: 'editor-test', preferencesVersion: 'p1', skills: [],
      preferences: { goal: '', minutes: 30, concepts: [], intervals: [1, 3, 7], dismissed: [], allowAi: false },
    } });
    if (path === '/services') return route.fulfill({ json: {
      runner: { available: false, profiles: {}, message: null }, ai: { configured: false },
    } });
    if (path === '/dashboard') return route.fulfill({ json: { active: null } });
    if (path === '/imports/latest') return route.fulfill({ body: 'null', contentType: 'application/json' });
    if (path === '/catalog/coverage') return route.fulfill({ json: { volumes: [], concepts: [], discovered: 0, indexed: 0 } });
    if (path === '/problems/991') return route.fulfill({ json: {
      problem: { id: 991, title: 'Reto sintético', volume: 1, state: 'IMPORTED', concepts: [],
        scheme: 'GENERIC', starter: false, hasSample: false },
      drafts: Object.fromEntries(Object.entries(storedCode).map(([language, text]) =>
        [language, { language, code: text, version: 'v1', updatedAt: null }])),
      study: { version: null, work: 'ACTIVE', favorite: false, notes: '', inputScheme: null },
      tests: [],
    } });
    if (path === '/problems/991/draft') {
      const current = request.postDataJSON();
      const language = (searchParams.get('language') ?? current.language ?? 'CPP') as keyof typeof storedCode;
      storedCode[language] = current.code;
      return route.fulfill({ json: { language, code: current.code, version: 'v2', updatedAt: null } });
    }
    return route.fulfill({ json: [] });
  });
}

async function open(page: Page) {
  await page.goto('/#/ajustes');
  await page.getByLabel('Asistencia del editor').selectOption('full');
  await page.getByRole('checkbox', { name: /Sugerencias y diagnósticos automáticos/ }).check();
  await page.goto('/#/reto/991');
  await page.getByLabel('Lenguaje').selectOption('CPP');
  return page.getByRole('textbox', { name: 'Código C++', exact: true });
}

function coutAction(body: { code: string }) {
  const from = body.code.indexOf('cout');
  return [{ title: "Apply fix: change 'cout' to 'std::cout'", preferred: true,
    diagnostic: { ...diagnostic, from, to: from + 4 },
    edits: [{ from, to: from + 4, insert: 'std::cout' }] }];
}

test('diagnósticos ya vencidos toman el turno sin otro temporizador tras una corrección', {
  tag: '@sin-runner',
}, async ({ page }) => {
  let release!: () => void;
  const held = new Promise<void>(resolve => { release = resolve; });
  const order: string[] = [];
  await setup(page, async route => {
    const body = route.request().postDataJSON();
    if (body.code.includes('cout')) {
      order.push(body.operation);
      if (body.operation === 'codeaction') await held;
    }
    await route.fulfill({ json: body.operation === 'codeaction' ? coutAction(body) : [] });
  });
  await page.clock.install();
  const editor = await open(page);
  try {
    await editor.fill('#include <iostream>\nint f(){ cout << 1; }');
    await editor.press(`${MOD}+.`);
    await expect.poll(() => order).toEqual(['codeaction']);
    await page.clock.pauseAt(new Date(await page.evaluate(() => Date.now() + 1500)));
    expect(order).toEqual(['codeaction']);
    release();
    await expect.poll(() => order, { timeout: 2000 }).toEqual(['codeaction', 'diagnostics']);
    await expect(page.getByRole('status').filter({ hasText: '1 corrección disponible.' })).toBeVisible();
  } finally { release(); }
});

test('Ctrl+. abre la vista previa, aplica atómicamente y se deshace', { tag: '@sin-runner' }, async ({ page }) => {
  await setup(page, async route => {
    const body = route.request().postDataJSON();
    if (body.operation === 'codeaction') return route.fulfill({ json: coutAction(body) });
    if (body.operation === 'diagnostics') {
      const from = body.code.indexOf('cout');
      return route.fulfill({ json: from >= 0 ? [{ ...diagnostic, from, to: from + 4 }] : [] });
    }
    return route.fulfill({ json: [] });
  });
  const editor = await open(page);
  await editor.fill('#include <iostream>\nint f(){ cout << 1; }');
  await expect(editor.locator('.cm-lintRange-error')).toHaveText('cout');
  await editor.press(`${MOD}+.`);
  const panel = page.getByRole('region', { name: 'Correcciones', exact: true });
  await expect(panel.getByRole('heading', { name: 'Correcciones' })).toBeFocused();
  await expect(panel.getByText('std::cout', { exact: true })).toBeVisible();
  await panel.getByRole('button', { name: /Aplicar:/ }).click();
  await expect(editor).toContainText('std::cout');
  await expect(panel).toHaveCount(0);
  await expect(editor).toBeFocused();
  await editor.press(`${MOD}+z`);
  await expect(editor).toContainText('cout <<');
  await expect(editor.locator('.cm-lintRange-error')).toHaveText('cout');
});

test('una respuesta obsoleta se descarta y un 503 se muestra como fallo', { tag: '@sin-runner' }, async ({ page }) => {
  let release!: () => void;
  const held = new Promise<void>(resolve => { release = resolve; });
  let unavailable = true;
  await setup(page, async route => {
    const body = route.request().postDataJSON();
    if (body.operation === 'codeaction') {
      if (body.code.includes('viejo')) { await held; return route.fulfill({ json: coutAction(body) }); }
      if (unavailable) return route.fulfill({ status: 503, json: {} });
      return route.fulfill({ json: [] });
    }
    return route.fulfill({ json: [] });
  });
  try {
    const editor = await open(page);
    await editor.fill('#include <iostream>\nint f(){ cout viejo << 1; }');
    await editor.press(`${MOD}+.`);
    const panel = page.getByRole('region', { name: 'Correcciones', exact: true });
    await expect(panel.getByRole('status')).toBeVisible();
    await editor.fill('#include <iostream>\nint f(){ cout << 1; }');
    await panel.getByRole('button', { name: 'Cerrar correcciones' }).click();
    await editor.press(`${MOD}+.`);
    await expect(panel.getByText(/No se pudieron buscar correcciones/)).toBeVisible();
    unavailable = false;
    await panel.getByRole('button', { name: 'Buscar correcciones' }).click();
    await expect(panel.getByText('No hay correcciones seguras para estos diagnósticos.')).toBeVisible();
    release();
    await expect(panel.getByText(/Apply fix/)).toHaveCount(0);
  } finally { release(); }
});

test('una corrección espera al completado activo y no reutiliza la vista previa al editar', {
  tag: '@sin-runner',
}, async ({ page }) => {
  let release!: () => void;
  const held = new Promise<void>(resolve => { release = resolve; });
  const requested: string[] = [];
  await setup(page, async route => {
    const body = route.request().postDataJSON();
    if (body.operation === 'completion') {
      requested.push('completion');
      await held;
    }
    if (body.operation === 'codeaction') {
      requested.push('codeaction');
      return route.fulfill({ json: coutAction(body) });
    }
    return route.fulfill({ json: [] });
  });
  try {
    const editor = await open(page);
    await editor.fill('#include <iostream>\nint f(){ cout << 1; }');
    const completion = page.waitForRequest(request => request.url().endsWith('/editor/analyze') &&
      request.postDataJSON().operation === 'completion');
    await editor.press('Control+Space');
    await completion;
    await editor.press(`${MOD}+.`);
    const panel = page.getByRole('region', { name: 'Correcciones', exact: true });
    await expect(panel.getByText('Buscando correcciones seguras…')).toBeVisible();
    expect(requested).toEqual(['completion']);
    release();
    await expect(panel.getByRole('button', { name: /Aplicar:/ })).toBeVisible();
    expect(requested).toEqual(['completion', 'codeaction']);
    await editor.fill('#include <iostream>\nint f(){ return 7; }');
    await expect(panel.getByRole('button', { name: /Aplicar:/ })).toHaveCount(0);
    await expect(panel.getByRole('button', { name: 'Buscar correcciones' })).toBeVisible();
    await expect(editor).toContainText('return 7;');
  } finally { release(); }
});
