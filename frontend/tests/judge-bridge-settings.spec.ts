import { expect, test } from '@playwright/test';
import type { Page } from '@playwright/test';

const generation = 'gen-settings-1';
const EXT_ID = 'abcdefghijklmnopabcdefghijklmnop';

async function mockBaseSettings(page: Page, options: {
  bridgeEnabled?: boolean;
  paired?: boolean;
  legacyPairing?: boolean;
  lookupEnabled?: boolean;
  pollScope?: { stopped: boolean; httpStatus: number | null; blockedUntil: string | null; reason: string | null };
  profile?: { configured: boolean; accountId: string | null; epoch: number; lookupEnabled: boolean; updatedAt: string | null };
}) {
  let profile = options.profile ?? {
    configured: false,
    accountId: null,
    epoch: 0,
    lookupEnabled: false,
    updatedAt: null,
  };
  let paired = !!options.paired;
  let extensionId: string | null = paired ? EXT_ID : null;
  let pendingChallengeId: string | null = null;

  await page.route('**/api/v1/**', async route => {
    const req = route.request();
    const url = new URL(req.url());
    const path = url.pathname.replace(/^\/api\/v1/, '');

    if (path === '/workspace') {
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          generation,
          preferencesVersion: 'pref-1',
          preferences: {
            goal: 'Práctica',
            minutes: 25,
            preferredLanguage: 'JAVA',
            allowAi: false,
          },
        }),
      });
    }
    if (path === '/services') {
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          runner: { available: false, profiles: {}, message: null },
          ai: { configured: false, provider: 'off', model: '', destination: null, local: false, version: '0', temporary: false, serverDestination: null },
          judge: {
            manual: true,
            lookup: !!options.lookupEnabled && !options.pollScope?.stopped,
            assist: !!options.bridgeEnabled,
            receipt: false,
            reviewRatingSupported: true,
            reason: options.bridgeEnabled ? null : 'El puente local de extensión está desactivado hasta autorización (G1).',
            pollScope: options.pollScope ?? { stopped: false, httpStatus: null, blockedUntil: null, reason: null },
          },
        }),
      });
    }
    if (path === '/imports/latest') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: 'null' });
    }
    if (path === '/judge/profile') {
      if (req.method() === 'GET') {
        return route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({ judge: 'ACEPTA_EL_RETO', ...profile }),
        });
      }
      if (req.method() === 'PUT') {
        const body = req.postDataJSON() as { accountId: string; lookupEnabled?: boolean };
        profile = {
          configured: true,
          accountId: body.accountId,
          epoch: profile.epoch + 1,
          lookupEnabled: !!options.lookupEnabled && !!body.lookupEnabled,
          updatedAt: '2026-12-24T12:00:00Z',
        };
        paired = false;
        extensionId = null;
        return route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({ judge: 'ACEPTA_EL_RETO', ...profile }),
        });
      }
      if (req.method() === 'DELETE') {
        profile = { configured: false, accountId: null, epoch: 0, lookupEnabled: false, updatedAt: null };
        paired = false;
        extensionId = null;
        return route.fulfill({ status: 204, body: '' });
      }
    }
    if (path === '/judge/bridge/pair') {
      if (req.method() === 'GET') {
        return route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            enabled: !!options.bridgeEnabled,
            paired,
            extensionId,
            pendingChallengeId: options.legacyPairing ? undefined : pendingChallengeId,
            expiresAt: paired ? '2026-12-24T13:00:00Z' : null,
            idleExpiresAt: paired ? '2026-12-24T12:10:00Z' : null,
            instanceId: '11111111-1111-1111-1111-111111111111',
            allowedExtensionIds: options.bridgeEnabled ? [EXT_ID] : [],
          }),
        });
      }
      if (req.method() === 'POST') {
        const body = req.postDataJSON() as { extensionId: string };
        expect(body.extensionId).toMatch(/^[a-p]{32}$/);
        pendingChallengeId = crypto.randomUUID();
        return route.fulfill({
          status: 201,
          contentType: 'application/json',
          body: JSON.stringify({
            code: 'PAIR-CODE-90S-DEMO',
            challengeId: options.legacyPairing ? undefined : pendingChallengeId,
            port: 8741,
            instanceId: '11111111-1111-1111-1111-111111111111',
            judgeEpoch: profile.epoch,
            expiresAt: new Date(Date.now() + 90_000).toISOString(),
          }),
        });
      }
      if (req.method() === 'DELETE') {
        pendingChallengeId = null;
        paired = false;
        extensionId = null;
        return route.fulfill({ status: 204, body: '' });
      }
    }
    return route.fulfill({ status: 200, contentType: 'application/json', body: 'null' });
  });
  return {
    consume() {
      pendingChallengeId = null;
      paired = true;
      extensionId = EXT_ID;
    },
    replace() {
      pendingChallengeId = crypto.randomUUID();
    },
  };
}

test('Ajustes muestra G1 desactivado, perfil vacío 200, alta/borrado y guía MV3', async ({ page }) => {
  await mockBaseSettings(page, { bridgeEnabled: false, lookupEnabled: false });
  await page.goto('/#/ajustes');

  const section = page.getByRole('region', { name: 'Juez oficial (¡Acepta el reto!)' });
  await expect(section).toBeVisible();
  await expect(section.getByText('Manual D+: disponible')).toBeVisible();
  await expect(section.getByText('Puente MV3: desactivado (G1)')).toBeVisible();
  await expect(section.getByText('Consulta WS: desactivada (G1)')).toBeVisible();

  // Perfil autodeclarado es opcional y aparece plegado cuando lookup=false y no hay perfil guardado.
  const profileSummary = section.getByText('Cuenta autodeclarada (opcional · solo consulta automática WS / G2-B)');
  await expect(profileSummary).toBeVisible();
  await expect(section.getByLabel('ID numérico de usuario')).toBeHidden();
  await profileSummary.click();
  await expect(section.getByText(/No inventes identificadores/i)).toBeVisible();

  await section.getByLabel('ID numérico de usuario').fill('4242');
  await section.getByRole('button', { name: 'Guardar perfil' }).click();
  await expect(section.getByText('#4242')).toBeVisible();

  await expect(section.getByRole('checkbox', { name: /Permitir consulta WS/ })).toBeDisabled();

  await section.getByText('Cómo instalar y emparejar la extensión en Chrome o Brave').click();
  await expect(section.getByText(/manifest\.portable\.json/)).toBeVisible();

  await section.getByRole('button', { name: 'Eliminar perfil' }).click();
  await expect(section.getByText('Perfil de Acepta el Reto eliminado.')).toBeVisible();
});

test('Ajustes muestra bloqueo persistente 403/429 sin botón de evasión', async ({ page }) => {
  await mockBaseSettings(page, {
    bridgeEnabled: false,
    lookupEnabled: true,
    pollScope: {
      stopped: true,
      httpStatus: 403,
      blockedUntil: null,
      reason: 'Operador bloqueó consultas',
    },
  });
  await page.goto('/#/ajustes');

  const section = page.getByRole('region', { name: 'Juez oficial (¡Acepta el reto!)' });
  await expect(section.getByText(/Consulta WS detenida \(HTTP 403\)/)).toBeVisible();
  await expect(section.getByText(/no se reanuda automáticamente desde la interfaz/i)).toBeVisible();
  await expect(section.getByRole('button', { name: /Reanudar|Desbloquear|Limpiar bloqueo/i })).toHaveCount(0);
});

test('Ajustes muestra HTTP 429 acotado, sin plazo y expirado, y envía lookupEnabled=true cuando está activo', async ({ page }) => {
  const future = new Date(Date.now() + 10 * 60_000).toISOString();
  await mockBaseSettings(page, {
    bridgeEnabled: false,
    lookupEnabled: true,
    pollScope: {
      stopped: true,
      httpStatus: 429,
      blockedUntil: future,
      reason: 'Demasiadas consultas',
    },
  });
  await page.goto('/#/ajustes');
  let section = page.getByRole('region', { name: 'Juez oficial (¡Acepta el reto!)' });
  await expect(section.getByText(/Consulta WS detenida \(HTTP 429\)/)).toBeVisible();
  await expect(section.getByText(/Límite temporal activo hasta/)).toBeVisible();
  await section.getByText('Cuenta autodeclarada (opcional · solo consulta automática WS / G2-B)').click();
  await expect(section.getByRole('checkbox', { name: /Permitir consulta WS/ })).toBeDisabled();

  // HTTP 429 sin plazo
  const pageUnbounded = await page.context().newPage();
  await mockBaseSettings(pageUnbounded, {
    bridgeEnabled: false,
    lookupEnabled: true,
    pollScope: {
      stopped: true,
      httpStatus: 429,
      blockedUntil: null,
      reason: 'Sin cabecera Retry-After',
    },
  });
  await pageUnbounded.goto('/#/ajustes');
  section = pageUnbounded.getByRole('region', { name: 'Juez oficial (¡Acepta el reto!)' });
  await expect(section.getByText(/Consulta WS detenida \(HTTP 429\)/)).toBeVisible();
  await expect(section.getByText(/Límite temporal sin plazo/)).toBeVisible();
  await section.getByText('Cuenta autodeclarada (opcional · solo consulta automática WS / G2-B)').click();
  await expect(section.getByRole('checkbox', { name: /Permitir consulta WS/ })).toBeDisabled();
  await pageUnbounded.close();

  // HTTP 429 expirado -> lookup vuelve a habilitarse y PUT envía lookupEnabled: true
  const pageExpired = await page.context().newPage();
  let putBody: { accountId?: string; lookupEnabled?: boolean } | null = null;
  await mockBaseSettings(pageExpired, {
    bridgeEnabled: false,
    lookupEnabled: true,
    pollScope: {
      stopped: false,
      httpStatus: null,
      blockedUntil: null,
      reason: null,
    },
  });
  await pageExpired.route('**/api/v1/judge/profile', async route => {
    if (route.request().method() === 'PUT') {
      putBody = route.request().postDataJSON() as { accountId?: string; lookupEnabled?: boolean };
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          judge: 'ACEPTA_EL_RETO',
          configured: true,
          accountId: putBody.accountId ?? '4242',
          epoch: 1,
          lookupEnabled: !!putBody.lookupEnabled,
          updatedAt: '2026-12-24T12:00:00Z',
        }),
      });
    }
    return route.fallback();
  });
  await pageExpired.goto('/#/ajustes');
  section = pageExpired.getByRole('region', { name: 'Juez oficial (¡Acepta el reto!)' });
  await expect(section.getByText('Consulta WS: habilitada')).toBeVisible();
  const checkbox = section.getByRole('checkbox', { name: /Permitir consulta WS/ });
  await expect(checkbox).toBeEnabled();
  await section.getByLabel('ID numérico de usuario').fill('4242');
  await checkbox.check();
  await section.getByRole('button', { name: 'Guardar perfil' }).click();
  await expect.poll(() => putBody).toEqual({ accountId: '4242', lookupEnabled: true });
  await pageExpired.close();
});

test('Ajustes permite generar código de emparejamiento y desvincular cuando bridge está habilitado', async ({ page }) => {
  await mockBaseSettings(page, { bridgeEnabled: true, paired: true, lookupEnabled: false });
  await page.setViewportSize({ width: 360, height: 800 });
  await page.goto('/#/ajustes');

  const section = page.getByRole('region', { name: 'Juez oficial (¡Acepta el reto!)' });
  await expect(section.getByText('Puente MV3: habilitado')).toBeVisible();
  await expect(section.getByLabel(/ID de la extensión instalada/)).toHaveValue(EXT_ID);
  await section.getByRole('button', { name: 'Generar código de emparejamiento' }).click();
  await expect(section.getByText('PAIR-CODE-90S-DEMO')).toBeVisible();

  const overflow = await page.evaluate(() => document.documentElement.scrollWidth > window.innerWidth + 1);
  expect(overflow).toBe(false);

  await section.getByRole('button', { name: 'Desvincular extensión' }).click();
  await expect(section.getByText('No emparejada')).toBeVisible();
});

async function generatePairing(page: Page) {
  const generate = page.getByRole('button', { name: 'Generar código de emparejamiento' });
  await expect(generate).toBeEnabled();
  const refreshed = page.waitForResponse(r =>
    r.url().endsWith('/judge/bridge/pair') && r.request().method() === 'GET');
  await generate.click();
  await refreshed;
  await expect(page.getByText('PAIR-CODE-90S-DEMO')).toBeVisible();
}

test('QA retorno a Ajustes tras consumir el código en MV3', async ({ page }) => {
  await page.clock.install();
  const bridge = await mockBaseSettings(page, { bridgeEnabled: true });
  await page.goto('/#/ajustes');
  await generatePairing(page);
  bridge.consume();
  await page.evaluate(() => window.dispatchEvent(new Event('focus')));
  await expect(page.getByText(/Emparejada \(/)).toBeVisible({ timeout: 5000 });
  await expect(page.getByText('PAIR-CODE-90S-DEMO')).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Copiar código' })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Desvincular extensión' })).toBeVisible();
  await page.clock.fastForward(92_000);
  await expect(page.getByText(/Código caducado/i)).toHaveCount(0);
});

test('una sesión anterior no consume la nueva emisión y otra pestaña puede sustituirla', async ({ page }) => {
  const bridge = await mockBaseSettings(page, { bridgeEnabled: true, paired: true });
  await page.goto('/#/ajustes');
  await generatePairing(page);
  const refresh = page.waitForResponse(r => r.url().endsWith('/judge/bridge/pair') && r.request().method() === 'GET');
  await page.evaluate(() => window.dispatchEvent(new Event('focus')));
  await refresh;
  await expect(page.getByText('PAIR-CODE-90S-DEMO')).toBeVisible();
  bridge.replace();
  await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange')));
  await expect(page.getByText('PAIR-CODE-90S-DEMO')).toHaveCount(0);
  await expect(page.getByText(/Emparejada \(/)).toBeVisible();
});

test('Ajustes reconoce un primer vínculo con servidor anterior sin challengeId', async ({ page }) => {
  const bridge = await mockBaseSettings(page, { bridgeEnabled: true, legacyPairing: true });
  await page.goto('/#/ajustes');
  await generatePairing(page);
  bridge.consume();
  await page.evaluate(() => window.dispatchEvent(new Event('focus')));
  await expect(page.getByText(/Emparejada \(/)).toBeVisible();
  await expect(page.getByText('PAIR-CODE-90S-DEMO')).toHaveCount(0);
});

test('Ajustes advierte cuando el ID no está autorizado y permite copiar el comando', async ({ page }) => {
  await mockBaseSettings(page, { bridgeEnabled: true, paired: false, lookupEnabled: false });
  await page.goto('/#/ajustes');

  const section = page.getByRole('region', { name: 'Juez oficial (¡Acepta el reto!)' });
  const otherId = 'ponmlkjihgfedcbaponmlkjihgfedcba';
  await section.getByLabel(/ID de la extensión instalada/).fill(otherId);

  await expect(section.getByText(/no figura en la lista autorizada/i)).toBeVisible();
  await expect(section.getByText(`RETOLAB_JUDGE_BRIDGE_EXTENSION_IDS=${otherId}`)).toBeVisible();
  await page.evaluate(() => {
    Object.defineProperty(navigator, 'clipboard', { value: undefined, configurable: true });
  });
  await section.getByRole('button', { name: 'Copiar comando' }).click();
  await expect(section.getByText(/Selecciona y copia el comando manualmente/i)).toBeVisible();
});

test('Ajustes muestra aviso de código caducado cuando expiran los 90 segundos', async ({ page }) => {
  await page.clock.install();
  await mockBaseSettings(page, { bridgeEnabled: true, paired: false, lookupEnabled: false });
  await page.goto('/#/ajustes');

  const section = page.getByRole('region', { name: 'Juez oficial (¡Acepta el reto!)' });
  await section.getByRole('button', { name: 'Generar código de emparejamiento' }).click();
  await expect(section.getByText('PAIR-CODE-90S-DEMO')).toBeVisible();

  await page.clock.runFor(92_000);
  await expect(section.getByText(/Código caducado/i)).toBeVisible();

  const browserNow = await page.evaluate(() => Date.now());
  await page.route('**/api/v1/judge/bridge/pair', async route => {
    if (route.request().method() === 'POST') {
      return route.fulfill({
        status: 201,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 'PAIR-CODE-90S-RENEWED',
          port: 8741,
          instanceId: '11111111-1111-1111-1111-111111111111',
          judgeEpoch: 0,
          expiresAt: new Date(browserNow + 90_000).toISOString(),
        }),
      });
    }
    return route.fallback();
  });
  await section.getByRole('button', { name: 'Generar código de emparejamiento' }).click();
  await expect(section.getByText('PAIR-CODE-90S-RENEWED')).toBeVisible();
  await expect(section.getByText(/Código caducado/i)).toHaveCount(0);
});

test('Ajustes prioriza la extensión sobre el perfil opcional y permite emparejar con judgeEpoch=0', async ({ page }) => {
  await mockBaseSettings(page, { bridgeEnabled: true, paired: false, lookupEnabled: false });
  await page.goto('/#/ajustes');

  const section = page.getByRole('region', { name: 'Juez oficial (¡Acepta el reto!)' });
  const extHeading = section.getByRole('heading', { name: /Extensión Algora Judge Bridge/i });
  const profileSummary = section.getByText('Cuenta autodeclarada (opcional · solo consulta automática WS / G2-B)');
  await expect(extHeading).toBeVisible();
  await expect(profileSummary).toBeVisible();
  await expect(section.getByText(/no necesitas introducir un ID numérico/i)).toBeVisible();
  const extBox = await extHeading.boundingBox();
  const profileBox = await profileSummary.boundingBox();
  expect(extBox && profileBox && extBox.y < profileBox.y).toBe(true);
  await expect(section.getByLabel('ID numérico de usuario')).toBeHidden();

  await section.getByRole('button', { name: 'Generar código de emparejamiento' }).click();
  await expect(section.getByText('PAIR-CODE-90S-DEMO')).toBeVisible();
});

test('Ajustes mantiene diseño sin desbordamiento en temas claro y oscuro (360px y 1280px)', async ({ page }) => {
  await mockBaseSettings(page, { bridgeEnabled: true, paired: false, lookupEnabled: false });
  for (const theme of ['light', 'dark']) {
    for (const width of [360, 1280]) {
      await page.setViewportSize({ width, height: 800 });
      await page.goto('/#/ajustes');
      await page.evaluate((t) => {
        document.documentElement.dataset.theme = t;
      }, theme);
      const section = page.getByRole('region', { name: 'Juez oficial (¡Acepta el reto!)' });
      await expect(section).toBeVisible();
      const overflow = await page.evaluate(
        () => document.documentElement.scrollWidth > window.innerWidth + 1,
      );
      expect(overflow, `Overflow en theme=${theme} width=${width}`).toBe(false);
    }
  }
});
