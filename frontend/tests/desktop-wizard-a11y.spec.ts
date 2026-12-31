import { expect, test } from '@playwright/test';
import type { Page } from '@playwright/test';

const generation = 'gen-desktop-ux-1';
const EXT_ID = 'abcdefghijklmnopabcdefghijklmnop';

interface MockOptions {
  autonomous?: boolean;
  wizardCompleted?: boolean;
  wizardSkipped?: boolean;
  selectedBrowserId?: string | null;
  selectedMissing?: boolean;
  paired?: boolean;
  manuallyRevoked?: boolean;
  bridgeEnabled?: boolean;
}

async function setupMocks(page: Page, opts: MockOptions = {}) {
  const state = {
    wizardCompleted: opts.wizardCompleted ?? false,
    wizardSkipped: opts.wizardSkipped ?? false,
    selectedBrowserId: opts.selectedBrowserId ?? null,
    selectedMissing: opts.selectedMissing ?? false,
    paired: opts.paired ?? false,
    manuallyRevoked: opts.manuallyRevoked ?? false,
    bridgeEnabled: opts.bridgeEnabled ?? true,
    openedUrls: [] as string[],
    browserPuts: [] as Array<{ browserId: string | null }>,
    wizardPuts: [] as Array<{ completed: boolean; skipped: boolean }>,
  };

  if (opts.autonomous !== false) {
    await page.addInitScript(() => {
      const opened: string[] = [];
      (window as unknown as Record<string, unknown>).__OPENED_URLS__ = opened;
      (window as unknown as Record<string, unknown>).__ALGORA_DESKTOP__ = {
        autonomous: true,
        engine: 'tauri2',
        appId: 'algora',
        openExternal: async (url: string) => {
          opened.push(url);
        },
      };
    });
  }

  const browsers = [
    {
      id: 'brave', label: 'Brave', family: 'CHROMIUM', tier: 'CERTIFIED',
      available: !state.selectedMissing || state.selectedBrowserId !== 'brave',
      executable: '/usr/bin/brave-browser', isDefault: true, supportsExtension: true,
      extensionsPage: 'brave://extensions', storeUrl: 'https://chromewebstore.google.com/',
      installNote: 'Carga Algora Judge Bridge desde brave://extensions.',
    },
    {
      id: 'chrome', label: 'Google Chrome', family: 'CHROMIUM', tier: 'CERTIFIED',
      available: true, executable: '/usr/bin/google-chrome', isDefault: false, supportsExtension: true,
      extensionsPage: 'chrome://extensions', storeUrl: 'https://chromewebstore.google.com/',
      installNote: 'Carga Algora Judge Bridge desde chrome://extensions.',
    },
    {
      id: 'firefox', label: 'Firefox', family: 'GECKO', tier: 'EXPERIMENTAL',
      available: false, executable: null, isDefault: false, supportsExtension: true,
      extensionsPage: 'about:debugging#/runtime/this-firefox', storeUrl: 'https://addons.mozilla.org/',
      installNote: 'Soporte experimental Gecko.',
    },
  ];

  const catalogPayload = () => ({
    browsers,
    selectedBrowserId: state.selectedBrowserId,
    selectedExecutable: state.selectedMissing || !state.selectedBrowserId ? null : `/usr/bin/${state.selectedBrowserId}`,
    selectedMissing: state.selectedMissing,
    defaultBrowserId: 'brave',
    wizardCompleted: state.wizardCompleted,
    wizardSkipped: state.wizardSkipped,
    updatedAt: '2026-12-31T12:00:00Z',
  });

  await page.route('**/api/v1/**', async route => {
    const req = route.request();
    const path = new URL(req.url()).pathname.replace(/^\/api\/v1/, '');
    const fulfill = (body: unknown, status = 200) =>
      route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });

    if (path === '/workspace') {
      return fulfill({
        generation,
        preferencesVersion: 'pref-1',
        preferences: { goal: '', minutes: 30, concepts: [], intervals: [1, 3, 7], allowAi: false, dismissed: [] },
        skills: [],
      });
    }
    if (path === '/services') {
      return fulfill({
        runner: { available: false, profiles: {}, message: null },
        ai: { configured: false, provider: '', model: '', destination: null, local: true, version: '0', temporary: false, serverDestination: null },
        judge: {
          manual: true, lookup: false, assist: state.bridgeEnabled, receipt: false,
          verdictObserve: state.bridgeEnabled, autoSubmit: state.bridgeEnabled, backgroundTab: state.bridgeEnabled,
          reviewRatingSupported: true, reason: null,
          pollScope: { stopped: false, httpStatus: null, blockedUntil: null, reason: null },
        },
      });
    }
    if (path === '/dashboard') {
      return fulfill({
        resume: null, reviews: [], suggestions: [], skills: [], observations: [], active: null,
        week: { executions: 0, hints: 0, reflections: 0, reviews: 0, corrections: 0 },
      });
    }
    if (path === '/imports/latest') return fulfill(null);
    if (path === '/catalog/coverage') {
      return fulfill({
        discovered: 0, imported: 0, withSamples: 0, indexed: 0, withConcepts: 0,
        classified: 0, reviewed: 0, volumes: [], concepts: [], levels: [],
      });
    }
    if (path === '/judge/profile') {
      return fulfill({ configured: false, judge: 'ACEPTA_EL_RETO', accountId: null, epoch: 0, lookupEnabled: false, updatedAt: null });
    }
    if (path === '/judge/bridge/pair' && req.method() === 'GET') {
      return fulfill({
        enabled: state.bridgeEnabled,
        paired: state.paired,
        manuallyRevoked: state.manuallyRevoked,
        verdictObserve: state.bridgeEnabled,
        autoSubmit: state.bridgeEnabled,
        backgroundTab: state.bridgeEnabled,
        extensionId: state.paired ? EXT_ID : null,
        expiresAt: state.paired ? '2026-12-31T13:00:00Z' : null,
        idleExpiresAt: state.paired ? '2026-12-31T12:10:00Z' : null,
        instanceId: '11111111-1111-1111-1111-111111111111',
        allowedExtensionIds: state.bridgeEnabled ? [EXT_ID] : [],
      });
    }
    if (path === '/judge/bridge/pair' && req.method() === 'DELETE') {
      state.paired = false;
      state.manuallyRevoked = true;
      return route.fulfill({ status: 204, body: '' });
    }
    if (path === '/desktop/browsers' && req.method() === 'GET') {
      return fulfill(catalogPayload());
    }
    if (path === '/desktop/browser' && req.method() === 'PUT') {
      const body = req.postDataJSON() as { browserId: string | null };
      state.browserPuts.push(body);
      const revoked = state.selectedBrowserId !== null && state.selectedBrowserId !== body.browserId || state.paired;
      state.selectedBrowserId = body.browserId;
      state.selectedMissing = false;
      if (revoked) {
        state.paired = false;
        state.manuallyRevoked = true;
      }
      return fulfill({ catalog: catalogPayload(), revokedPreviousSession: revoked });
    }
    if (path === '/desktop/wizard' && req.method() === 'PUT') {
      const body = req.postDataJSON() as { completed: boolean; skipped: boolean };
      state.wizardPuts.push(body);
      state.wizardCompleted = body.completed;
      state.wizardSkipped = body.skipped && !body.completed;
      return fulfill(catalogPayload());
    }
    return fulfill({});
  });

  return state;
}

test('asistente inicial se abre solo en modo autónomo, recorre 5 pasos y guarda navegador', async ({ page }) => {
  const state = await setupMocks(page, { autonomous: true });
  await page.goto('/#/');

  const dlg = page.getByRole('dialog');
  await expect(dlg).toBeVisible();
  await expect(dlg.getByRole('heading', { name: 'Bienvenida' })).toBeVisible();

  await dlg.getByRole('button', { name: 'Siguiente' }).click();
  await expect(dlg.getByRole('heading', { name: 'Navegador' })).toBeVisible();
  await expect(dlg.getByRole('radio', { name: /Firefox/ })).toBeDisabled();
  await dlg.getByRole('radio', { name: /Brave/ }).check();
  await dlg.getByRole('button', { name: 'Guardar y continuar' }).click();

  await expect(dlg.getByRole('heading', { name: 'Extensión' })).toBeVisible();
  await dlg.getByRole('button', { name: /Abrir ¡Acepta el reto!/ }).click();
  const opened = await page.evaluate(() => (window as unknown as { __OPENED_URLS__: string[] }).__OPENED_URLS__);
  expect(opened).toEqual(['https://aceptaelreto.com/']);

  await dlg.getByRole('button', { name: 'Siguiente' }).click();
  await expect(dlg.getByRole('heading', { name: 'Conexión' })).toBeVisible();
  await dlg.getByRole('button', { name: 'Siguiente' }).click();
  await expect(dlg.getByRole('heading', { name: 'Resumen' })).toBeVisible();
  await dlg.getByRole('button', { name: 'Empezar a usar Algora' }).click();

  await expect(dlg).toHaveCount(0);
  expect(state.browserPuts).toEqual([{ browserId: 'brave' }]);
  expect(state.wizardPuts).toEqual([{ completed: true, skipped: false }]);
});

test('asistente no aparece en modo web convencional', async ({ page }) => {
  await setupMocks(page, { autonomous: false, wizardCompleted: false, wizardSkipped: false });
  await page.goto('/#/');
  await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
  await expect(page.getByRole('dialog')).toHaveCount(0);
});

test('asistente se omite con Escape y se reabre desde Ajustes con retorno de foco', async ({ page }) => {
  const state = await setupMocks(page, { autonomous: true, wizardCompleted: false, wizardSkipped: false });
  await page.goto('/#/ajustes');

  const dlg = page.getByRole('dialog');
  await expect(dlg).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(dlg).toHaveCount(0);
  expect(state.wizardPuts).toEqual([{ completed: false, skipped: true }]);

  const reopen = page.getByRole('button', { name: 'Volver a abrir asistente' });
  await expect(reopen).toBeVisible();
  await reopen.click();
  await expect(dlg).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(dlg).toHaveCount(0);
  await expect(reopen).toBeFocused();
});

test('error en /desktop/wizard no atrapa el foco ni impide cerrar el asistente', async ({ page }) => {
  await setupMocks(page, { autonomous: true, wizardCompleted: false, wizardSkipped: false });
  await page.route('**/api/v1/desktop/wizard', route =>
    route.fulfill({ status: 500, contentType: 'application/json', body: JSON.stringify({ detail: 'Error simulado.' }) }));
  await page.goto('/#/');

  const dlg = page.getByRole('dialog');
  await expect(dlg).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(dlg).toBeVisible();
  await expect(dlg.getByText(/Error simulado/i)).toBeVisible();
  await dlg.getByRole('button', { name: 'Cerrar sin guardar' }).click();
  await expect(dlg).toHaveCount(0);
});

test('tarjeta de navegador muestra selectedMissing, revocación al cambiar y sin desbordamiento en claro/oscuro', async ({ page }) => {
  await setupMocks(page, {
    autonomous: true,
    wizardCompleted: true,
    selectedBrowserId: 'brave',
    selectedMissing: true,
    paired: true,
  });

  await page.setViewportSize({ width: 1280, height: 800 });
  await page.goto('/#/ajustes');

  const card = page.getByRole('group', { name: /Navegador personal para ¡Acepta el reto!/ });
  await expect(card).toBeVisible();
  await expect(card.getByText(/Navegador seleccionado no disponible/)).toBeVisible();
  await expect(card.getByText(/no comprobada/i)).toBeVisible();

  await card.getByRole('combobox', { name: 'Navegador seleccionado' }).selectOption('chrome');
  await expect(card.getByText(/revocará la sesión actual/i)).toBeVisible();
  await card.getByRole('button', { name: 'Cambiar navegador' }).click();
  await expect(page.getByText(/sesión previa del puente se ha revocado/i)).toBeVisible();
  await expect(card.getByText('Desvinculada manualmente')).toBeVisible();

  for (const theme of ['light', 'dark'] as const) {
    await page.evaluate(t => { document.documentElement.dataset.theme = t; }, theme);
    for (const width of [360, 1280]) {
      await page.setViewportSize({ width, height: 800 });
      const overflow = await page.evaluate(() => document.documentElement.scrollWidth > window.innerWidth + 1);
      expect(overflow, `desbordamiento horizontal en tema ${theme} a ${width}px`).toBe(false);
    }
  }
});
