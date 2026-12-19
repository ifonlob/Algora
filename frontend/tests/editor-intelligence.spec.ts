import { expect, test } from '@playwright/test';
import type { Page, Route } from '@playwright/test';
import { pointAtSymbol } from './editor-pointer';

const code = '// 🧪\npri';
const documentation = '<strong>Documentación sintética</strong>';
const completion = { label: 'printfSintetico', from: code.indexOf('pri'), to: code.length,
  insert: 'printfSintetico', detail: 'Prueba', type: 'function', info: documentation };

async function setup(page: Page, analyze: (route: Route) => Promise<void>) {
  const storedCode = { JAVA: code, C: 'int main(void) {}', CPP: 'int main() {}' };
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
      const language = (searchParams.get('language') ?? current.language ?? 'JAVA') as keyof typeof storedCode;
      storedCode[language] = current.code;
      return route.fulfill({ json: { language, code: current.code, version: 'v2', updatedAt: null } });
    }
    return route.fulfill({ json: [] });
  });
}

async function open(page: Page, mode: 'off' | 'basic' | 'standard' | 'full', automatic = false) {
  await page.goto('/#/ajustes');
  await page.getByLabel('Asistencia del editor').selectOption(mode);
  if (automatic) await page.getByRole('checkbox', { name: /Sugerencias y diagnósticos automáticos/ }).check();
  await page.goto('/#/reto/991');
  if ((page.viewportSize()?.width ?? 0) <= 680) await page.getByRole('tab', { name: 'Editor' }).click();
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  await editor.press('Control+End');
  return editor;
}

async function query(page: Page, operation: string) {
  await page.getByLabel('Asistencia del editor').selectOption(operation);
  await page.getByRole('button', { name: 'Consultar', exact: true }).press('Enter');
}

test('solicita y aplica una sugerencia con posiciones UTF-16 y documentación literal', { tag: '@sin-runner' }, async ({ page }) => {
  await setup(page, async route => {
    expect(route.request().method()).toBe('POST');
    expect(route.request().postDataJSON()).toEqual({ code, language: 'JAVA', operation: 'completion', offset: code.length });
    await route.fulfill({ json: [completion] });
  });
  const editor = await open(page, 'standard');
  await editor.press('Control+Space');
  await expect(page.getByRole('option', { name: /printfSintetico/ })).toBeVisible();
  await expect(page.getByText(documentation, { exact: true })).toBeVisible();
  await editor.press('Tab');
  await expect(editor).toContainText('printfSintetico');
  await editor.press('Control+z');
  await expect(editor).toHaveText(code, { useInnerText: true });
});

test('rechaza rangos superpuestos y exige revisar las ediciones adicionales antes de aplicarlas', { tag: '@sin-runner' }, async ({ page }) => {
  await setup(page, route => route.fulfill({ json: [
    { ...completion, label: 'Solapamiento inválido', additional: [{ from: completion.from + 1, to: completion.to, insert: 'no' }] },
    { ...completion, label: 'Parte de carácter inválida', additional: [{ from: code.indexOf('🧪') + 1, to: 5, insert: 'no' }] },
    { ...completion, additional: [{ from: 0, to: 0, insert: '// importación sintética\n' }] },
  ] }));
  const editor = await open(page, 'full');
  await editor.press('Control+Space');
  await expect(page.getByRole('option', { name: /printfSintetico/ })).toBeVisible();
  await expect(page.getByRole('option', { name: /inválid/ })).toHaveCount(0);
  await editor.press('Enter');
  const review = page.getByRole('heading', { name: 'Revisar sugerencia' });
  await expect(review).toBeFocused();
  await expect(editor).toHaveText(code, { useInnerText: true });
  await review.press('Escape');
  await expect(review).toHaveCount(0);
  await expect(editor).toBeFocused();
  await editor.press('Control+Space');
  await expect(page.getByRole('option', { name: /printfSintetico/ })).toBeVisible();
  await editor.press('Enter');
  await expect(review).toBeFocused();
  await page.getByRole('button', { name: 'Aplicar cambios' }).press('Enter');
  await expect(editor).toContainText('// importación sintética');
  await expect(editor).toContainText('printfSintetico');
  await editor.press('Control+z');
  await expect(editor).toHaveText(code, { useInnerText: true });
});

test('consulta diagnósticos y ubicaciones sin cambiar el código', { tag: '@sin-runner' }, async ({ page }) => {
  await setup(page, route => {
    const { operation } = route.request().postDataJSON();
    if (operation === 'diagnostics') return route.fulfill({ json: [
      { from: completion.from, to: completion.to, severity: 'warning', message: 'Advertencia de prueba' },
      { from: -1, to: 0, severity: 'error', message: 'Rango inválido' },
    ] });
    return route.fulfill({ json: [{ from: 0, to: 2 }] });
  });
  const editor = await open(page, 'full');
  const result = page.getByRole('region', { name: 'Resultado de asistencia' });
  await query(page, 'diagnostics');
  await expect(result.getByText('Advertencia de prueba', { exact: false })).toBeVisible();
  await expect(result.getByText('Rango inválido')).toHaveCount(0);
  await expect(editor.locator('.cm-lintRange-warning')).toHaveCount(1);
  for (const [operation, label] of [['definition', 'Definición'], ['references', 'Referencias']]) {
    await query(page, operation!);
    await expect(result.getByRole('heading', { name: label })).toBeVisible();
    await result.getByRole('button', { name: 'Línea 1, columna 1' }).press('Enter');
    await expect(editor).toBeFocused();
  }
  await expect(editor).toHaveText(code, { useInnerText: true });
});

test('hover reutiliza la respuesta por token, descarta una respuesta anterior y muestra texto literal', { tag: '@sin-runner' },
  async ({ page }) => {
    let release!: () => void;
    let releaseBeta!: () => void;
    const held = new Promise<void>(resolve => { release = resolve; });
    const heldBeta = new Promise<void>(resolve => { releaseBeta = resolve; });
    const longDocumentation = [documentation, ...Array(24).fill('Comentario sin formato.')].join('\n');
    let betaCalls = 0;
    await setup(page, async route => {
      const query = route.request().postDataJSON();
      if (query.operation !== 'hover') return route.fulfill({ json: [] });
      const name = /^[a-z]+/.exec(query.code.slice(query.offset))?.[0];
      if (name === 'alpha') await held;
      if (name === 'beta' && ++betaCalls === 1) await heldBeta;
      const declaration = query.code.includes('long beta') ? 'long beta' : `int ${name}`;
      await route.fulfill({ json: [{
        name, kind: 'field', declaration, from: query.offset, to: query.offset + (name?.length ?? 0),
        engine: 'javac', type: declaration.split(' ')[0], documentation: longDocumentation,
      }] });
    });
    try {
      const editor = await open(page, 'full', true);
      await editor.fill('class A { int alpha; int beta; }');
      const first = page.waitForRequest(request => request.url().endsWith('/editor/analyze') &&
        request.postDataJSON().operation === 'hover');
      await pointAtSymbol(page, editor, 'alpha');
      await first;
      const second = page.waitForRequest(request => request.url().endsWith('/editor/analyze') &&
        request.postDataJSON().operation === 'hover' &&
        request.postDataJSON().code.slice(request.postDataJSON().offset).startsWith('beta'));
      await pointAtSymbol(page, editor, 'beta');
      release();
      await second;
      await expect(page.getByRole('region', { name: 'Documentación de alpha' })).toHaveCount(0);
      releaseBeta();
      const card = page.getByRole('region', { name: 'Documentación de beta' });
      await expect(card).toContainText('int beta');
      await expect(card).toContainText(documentation);
      expect(await card.evaluate(node => getComputedStyle(node).userSelect === 'text' &&
        node.scrollHeight > node.clientHeight)).toBe(true);
      await expect(card.locator('strong')).toHaveCount(1);
      await expect(page.getByRole('region', { name: 'Documentación de alpha' })).toHaveCount(0);
      await page.mouse.move(2, 2);
      await expect(card).toHaveCount(0);
      const point = await pointAtSymbol(page, editor, 'beta');
      await expect(card).toBeVisible();
      expect(betaCalls).toBe(1);
      await page.mouse.click(point.x, point.y);
      await editor.press('Alt+Shift+h');
      await expect(card).toBeFocused();
      await page.keyboard.press('Escape');
      await expect(card).toHaveCount(0);
      await expect(editor).toBeFocused();
      await editor.fill('class A { int alpha; long beta; }');
      await page.mouse.move(2, 2);
      await pointAtSymbol(page, editor, 'beta');
      await expect(card).toContainText('long beta');
      expect(betaCalls).toBe(2);
    } finally {
      release();
      releaseBeta();
    }
  });

function signatureReply(name: string, activeParameter = 0) {
  const from = name.length + 1;
  return {
    activeSignature: 0, activeParameter,
    signatures: [{
      label: `${name}(int a, int b) : void`, documentation, activeParameter,
      parameters: [{ from, to: from + 5 }, { from: from + 7, to: from + 12 }],
    }, {
      label: `${name}(long a) : void`, activeParameter: 0, parameters: [{ from, to: from + 6 }],
    }],
  };
}

test('descarta firmas de snapshots anteriores y mantiene Escape durante la edición', { tag: '@sin-runner' }, async ({ page }) => {
  let release!: () => void;
  let releaseCurrent!: () => void;
  let releaseCompletion!: () => void;
  const held = new Promise<void>(resolve => { release = resolve; });
  const heldCurrent = new Promise<void>(resolve => { releaseCurrent = resolve; });
  const heldCompletion = new Promise<void>(resolve => { releaseCompletion = resolve; });
  await setup(page, async route => {
    const input = route.request().postDataJSON();
    if (input.operation === 'completion') {
      await heldCompletion;
      return route.fulfill({ json: [] }).catch(() => undefined);
    }
    if (input.operation !== 'signature') return route.fulfill({ json: [] });
    const before = input.code.slice(0, input.offset).trimEnd();
    if (before.endsWith('outer(')) {
      await held;
      return route.fulfill({ json: signatureReply('obsoleta') });
    }
    if (before.endsWith('inner(1,')) await heldCurrent;
    return route.fulfill({ json: signatureReply(before.includes('inner(') && !before.endsWith(')') ? 'inner' : 'outer',
      Number(before.endsWith(','))) });
  });
  const editor = await open(page, 'full', true);
  const help = page.getByRole('group', { name: 'Ayuda de firma' });
  try {
    const first = page.waitForRequest(request => request.url().endsWith('/editor/analyze')
      && request.postDataJSON().operation === 'signature' && request.postDataJSON().code.trimEnd().endsWith('outer('));
    await editor.fill('class A { void f(){ outer(');
    await first;
    const next = page.waitForRequest(request => request.url().endsWith('/editor/analyze')
      && request.postDataJSON().operation === 'signature' && request.postDataJSON().code.includes('inner(1,'));
    await page.keyboard.insertText('inner(1,');
    release();
    await next;
    await expect(help).toHaveCount(0);
    releaseCurrent();
    await expect(help).toContainText('inner(');
    await expect(help.locator('mark')).toHaveText('int b');
    await expect(page.getByText('obsoleta', { exact: false })).toHaveCount(0);
    await expect(help.getByText(documentation, { exact: true })).toBeVisible();
    await editor.press('Alt+PageDown');
    await expect(help.locator('mark')).toHaveText('long a');
    await help.getByRole('button', { name: 'Sobrecarga anterior' }).click();
    await expect(help.locator('mark')).toHaveText('int b');
    const completionRequest = page.waitForRequest(request => request.url().endsWith('/editor/analyze')
      && request.postDataJSON().operation === 'completion');
    await editor.press('Control+Space');
    await completionRequest;
    await editor.press('Escape');
    await expect(help).toHaveCount(0);
    releaseCompletion();
    await page.keyboard.insertText('2');
    await expect(help).toHaveCount(0);
    await query(page, 'signature');
    await expect(help).toContainText('inner(');
    await page.keyboard.insertText(')');
    await expect(help).toContainText('outer(');
    await page.keyboard.insertText(')');
    await expect(help).toHaveCount(0);
  } finally {
    release();
    releaseCurrent();
    releaseCompletion();
  }
});

test('una respuesta de un lenguaje anterior no reemplaza la firma visible', { tag: '@sin-runner' }, async ({ page }) => {
  let release!: () => void;
  const held = new Promise<void>(resolve => { release = resolve; });
  await setup(page, async route => {
    const input = route.request().postDataJSON();
    if (input.operation !== 'signature') return route.fulfill({ json: [] });
    if (input.language === 'JAVA') {
      await held;
      return route.fulfill({ json: signatureReply('javaObsoleta') }).catch(() => undefined);
    }
    return route.fulfill({ json: signatureReply('nativa') });
  });
  try {
    const editor = await open(page, 'full');
    const first = page.waitForRequest(request => request.url().endsWith('/editor/analyze')
      && request.postDataJSON().operation === 'signature');
    await editor.fill('class A { void f(){ old(1,');
    await editor.press('Control+Shift+Space');
    await first;
    await page.getByLabel('Lenguaje').selectOption('C');
    const native = page.getByRole('textbox', { name: 'Código C', exact: true });
    await native.fill('void f(){ more(1,');
    await native.press('Control+Shift+Space');
    const help = page.getByRole('group', { name: 'Ayuda de firma' });
    await expect(help).toContainText('nativa(');
    release();
    await expect(help).toContainText('nativa(');
    await expect(page.getByText('javaObsoleta', { exact: false })).toHaveCount(0);
  } finally { release(); }
});

test('ignora resultados obsoletos al editar y vuelve a analizar con la opción automática', { tag: '@sin-runner' }, async ({ page }) => {
  let release!: () => void;
  const held = new Promise<void>(resolve => { release = resolve; });
  await setup(page, async route => {
    const input = route.request().postDataJSON();
    if (input.operation === 'hover') {
      await held;
      await route.fulfill({ json: [{
        name: 'pri', kind: 'field', declaration: 'Resultado obsoleto', engine: 'javac',
        from: completion.from, to: completion.to,
      }] }).catch(() => undefined);
      return;
    }
    await route.fulfill({ json: [] });
  });
  const editor = await open(page, 'full', true);
  try {
    const hover = page.waitForRequest(request => request.url().endsWith('/editor/analyze')
      && request.postDataJSON().operation === 'hover');
    await query(page, 'hover');
    await hover;
    const diagnostics = page.waitForResponse(response => response.url().endsWith('/editor/analyze')
      && response.request().postDataJSON().operation === 'diagnostics'
      && response.request().postDataJSON().code === `${code}n`);
    await editor.press('End');
    await page.keyboard.insertText('n');
    release();
    await diagnostics;
    await expect(page.getByText('Resultado obsoleto')).toHaveCount(0);
  } finally { release(); }
});

test('conserva los fragmentos ante 503 y permite desactivar y recuperar la asistencia en Ajustes', { tag: '@sin-runner' }, async ({ page }) => {
  let requests = 0;
  await setup(page, route => {
    requests++;
    return route.fulfill({ status: 503, json: { detail: 'Motor no disponible' } });
  });
  const editor = await open(page, 'standard');
  await editor.press('Control+Space');
  await expect(page.getByText(/Análisis no disponible/)).toBeVisible();
  await expect(page.getByRole('option', { name: /println/ })).toBeVisible();
  await editor.press('Escape');
  await open(page, 'off');
  await editor.press('Control+Space');
  await expect(page.getByRole('option', { name: /println/ })).toHaveCount(0);
  await open(page, 'basic');
  await editor.press('Control+Space');
  await expect(page.getByRole('option', { name: /println/ })).toBeVisible();
  expect(requests).toBe(1);
});

test('no sugiere dentro de comentarios ni de cadenas', { tag: '@sin-runner' }, async ({ page }) => {
  let requests = 0;
  await setup(page, async route => {
    if (route.request().postDataJSON().operation === 'completion') requests++;
    await route.fulfill({ json: [completion] });
  });
  const editor = await open(page, 'standard', true);
  await editor.fill('class solution { /* s.su */ String t = "s.su"; }');
  await editor.press('Control+Home');
  for (let i = 0; i < 25; i++) await editor.press('ArrowRight');
  await editor.press('Control+Space');
  await page.waitForTimeout(400);
  await expect(page.getByRole('option', { name: /printfSintetico/ })).toHaveCount(0);
  expect(requests).toBe(0);
});

test('navega por argumentos editables y respeta una llamada existente', { tag: '@sin-runner' }, async ({ page }) => {
  await setup(page, async route => {
    const body = route.request().postDataJSON();
    const from = body.code.lastIndexOf('pri');
    await route.fulfill({ json: [{ ...completion, from, to: from + 3, parameters: ['primero', 'segundo'] }] });
  });
  await page.goto('/#/ajustes');
  await page.getByLabel('Asistencia del editor').selectOption('full');
  await page.getByRole('checkbox', { name: /Insertar argumentos editables/ }).check();
  await page.goto('/#/reto/991');
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  await editor.press('Control+End');
  await editor.press('Control+Space');
  await expect(page.getByRole('option', { name: /printfSintetico/ })).toBeVisible();
  await editor.press('Enter');
  await expect(editor).toContainText('printfSintetico(primero, segundo)');
  await page.keyboard.press('Tab');
  await expect.poll(() => page.evaluate(() => getSelection()?.toString())).toBe('segundo');
  await editor.press('Shift+Tab');
  await expect.poll(() => page.evaluate(() => getSelection()?.toString())).toBe('primero');
  await editor.pressSequentially('uno');
  await expect(editor).toContainText('printfSintetico(uno, segundo)');
  await page.keyboard.press('Tab');
  await expect.poll(() => page.evaluate(() => getSelection()?.toString())).toBe('segundo');
  await editor.press('Control+z');
  await editor.press('Control+z');
  await expect(editor).not.toContainText('printfSintetico');
  await editor.press('Control+y');
  await editor.press('Control+y');
  await expect(editor).toContainText('printfSintetico(uno, segundo)');
  await page.keyboard.press('Tab');
  await expect.poll(() => editor.innerText()).toContain('\n  printfSintetico(uno, segundo)');

  await editor.fill('pri /* comentario */ (1, 2)');
  await editor.press('Control+Home');
  await editor.press('ArrowRight');
  await editor.press('ArrowRight');
  await editor.press('ArrowRight');
  await editor.press('Control+Space');
  await expect(page.getByRole('option', { name: /printfSintetico/ })).toBeVisible();
  await editor.press('Enter');
  await expect(editor).toHaveText('printfSintetico /* comentario */ (1, 2)');
});

test('Escape cancela los placeholders y Tab vuelve a indentar', { tag: '@sin-runner' }, async ({ page }) => {
  await setup(page, async route => {
    await route.fulfill({ json: [{ ...completion, parameters: ['primero', 'segundo'] }] });
  });
  await page.goto('/#/ajustes');
  await page.getByLabel('Asistencia del editor').selectOption('full');
  await page.getByRole('checkbox', { name: /Insertar argumentos editables/ }).check();
  await page.goto('/#/reto/991');
  const editor = page.getByRole('textbox', { name: 'Código Java' });
  await editor.press('Control+End');
  await editor.press('Control+Space');
  await expect(page.getByRole('option', { name: /printfSintetico/ })).toBeVisible();
  await editor.press('Enter');
  await expect.poll(() => page.evaluate(() => getSelection()?.toString())).toBe('primero');
  await editor.press('Escape');
  await expect.poll(() => page.evaluate(() => getSelection()?.toString())).toBe('');
  await editor.press('Control+Home');
  await editor.press('Tab');
  await expect.poll(() => editor.evaluate(element => /^\s+\/\//.test(element.textContent ?? ''))).toBe(true);
});

test('mantiene el editor accesible en móvil y usa el analizador del lenguaje seleccionado', { tag: '@sin-runner' }, async ({ page }) => {
  await page.setViewportSize({ width: 360, height: 800 });
  await page.emulateMedia({ colorScheme: 'dark' });
  await setup(page, async route => {
    expect(route.request().postDataJSON()).toEqual({ code: 'int main() {}', language: 'CPP', operation: 'diagnostics', offset: 13 });
    await route.fulfill({ json: [] });
  });
  await open(page, 'standard');
  await page.getByLabel('Lenguaje').selectOption('CPP');
  const editor = page.getByRole('textbox', { name: 'Código C++', exact: true });
  await editor.press('Control+End');
  await query(page, 'diagnostics');
  await expect(page.getByText('No se encontraron diagnósticos.')).toBeVisible();
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark');
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(360);
});
