import assert from 'node:assert/strict';
import fs from 'node:fs';
import http from 'node:http';
import path from 'node:path';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const EXTENSION_DIR = path.resolve(__dirname, '..');

function resolvePlaywrightPath() {
  const candidates = [
    process.env.ALGORA_PLAYWRIGHT_PATH,
    path.resolve(EXTENSION_DIR, '../frontend/node_modules/playwright'),
    'playwright',
  ].filter(Boolean);
  for (const candidate of candidates) {
    try {
      return require.resolve(candidate);
    } catch {
      // Probar siguiente candidato portable.
    }
  }
  throw new Error('No se encontró Playwright.');
}

const require = createRequire(import.meta.url);
const { chromium } = require(resolvePlaywrightPath());

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8',
};

function startExtensionServer() {
  const server = http.createServer((req, res) => {
    const rawPath = decodeURIComponent((req.url || '/').split('?')[0]);
    if (rawPath === '/favicon.ico') {
      res.writeHead(204);
      res.end();
      return;
    }
    const clean = path
      .normalize(rawPath)
      .replace(/^(\.\.(\/|\\|$))+/, '');
    const filePath = path.join(EXTENSION_DIR, clean === '/' ? 'popup.html' : clean);
    if (!fs.existsSync(filePath) || fs.statSync(filePath).isDirectory()) {
      res.writeHead(404);
      res.end('Not found');
      return;
    }
    const ext = path.extname(filePath);
    res.writeHead(200, { 'Content-Type': MIME[ext] || 'application/octet-stream' });
    fs.createReadStream(filePath).pipe(res);
  });
  return new Promise((resolve) => {
    server.listen(0, '127.0.0.1', () => {
      resolve({ server, url: `http://127.0.0.1:${server.address().port}/popup.html` });
    });
  });
}

function detectBrowsers() {
  const list = [{ name: 'chromium', options: { headless: true } }];
  const braveCandidates = [
    '/usr/bin/brave-browser',
    '/usr/bin/brave',
  ];
  for (const bravePath of braveCandidates) {
    if (fs.existsSync(bravePath)) {
      list.push({ name: 'brave', options: { headless: true, executablePath: bravePath } });
      break;
    }
  }
  return list;
}

async function openPopup(browser, url, config, colorScheme = 'light') {
  const context = await browser.newContext({
    viewport: { width: 360, height: 640 },
    colorScheme,
  });
  const page = await context.newPage();
  const consoleErrors = [];
  const pageErrors = [];
  page.on('console', (msg) => {
    if (msg.type() === 'error') consoleErrors.push(msg.text());
  });
  page.on('pageerror', (err) => pageErrors.push(String(err)));

  await page.addInitScript((initial) => {
    const state = {
      status: initial.status,
      fetchPendingResponse: initial.fetchPendingResponse ?? { ok: true, pendingIntent: null },
      pairResponse: initial.pairResponse ?? { ok: true },
      unlinkResponse: initial.unlinkResponse ?? null,
      reloadThrows: Boolean(initial.reloadThrows),
      messages: [],
      reloadedTabIds: [],
    };
    window.__popupTest = state;
    window.chrome = {
      tabs: {
        query: async () => (initial.tabId === null ? [] : [{ id: initial.tabId ?? 42 }]),
        reload: async (id) => {
          state.reloadedTabIds.push(id);
          if (state.reloadThrows) {
            throw new Error('Reload denied without tabs permission');
          }
        },
      },
      runtime: {
        sendMessage: async (msg) => {
          state.messages.push(msg);
          if (msg?.type === 'STATUS') return state.status;
          if (msg?.type === 'FETCH_PENDING') {
            if (state.fetchPendingResponse?.ok && state.fetchPendingResponse.pendingIntent) {
              state.status = {
                ...state.status,
                pendingIntent: state.fetchPendingResponse.pendingIntent,
              };
            } else if (state.fetchPendingResponse?.error === 'SESSION_CLEARED') {
              state.status = {
                ...state.status,
                paired: false,
                pairEpoch: null,
                expiresAt: null,
                pendingIntent: null,
              };
            }
            return state.fetchPendingResponse;
          }
          if (msg?.type === 'PAIR') return state.pairResponse;
          if (msg?.type === 'UNLINK') {
            if (state.unlinkResponse) {
              if (state.unlinkResponse.localCleared) {
                state.status = {
                  ...state.status,
                  paired: false,
                  pairEpoch: null,
                  expiresAt: null,
                  pendingIntent: null,
                };
              }
              return state.unlinkResponse;
            }
            return { ok: true, paired: false, serverRevoked: true, localCleared: true };
          }
          return { ok: true };
        },
      },
    };
  }, config);

  await page.goto(url);
  await page.waitForSelector('body[data-popup-ready="true"]');
  return { context, page, consoleErrors, pageErrors };
}

async function runSuiteForBrowser(browserEntry, url) {
  const browser = await chromium.launch(browserEntry.options);
  try {
    // 1. Auto-fetch exactamente una vez en FORM_READY emparejado sin intento (sin autorrelleno ni autoenvío)
    {
      const pending = {
        intentId: 'int-auto-1',
        problemId: '116',
        language: 'CPP',
        version: 1,
        codeSha256: 'a3b4c5d6e7f8091a2b3c4d5e6f708192a3b4c5d6e7f8091a2b3c4d5e6f708192',
      };
      const { context, page, consoleErrors, pageErrors } = await openPopup(browser, url, {
        status: {
          ok: true,
          bridgeOrigin: 'http://127.0.0.1:18741',
          paired: true,
          pairEpoch: 2,
          expiresAt: new Date(Date.now() + 30 * 60_000).toISOString(),
          pendingIntent: null,
          activeTab: { tabId: 42, problemId: '116', pageState: 'FORM_READY', state: 'IDLE' },
        },
        fetchPendingResponse: { ok: true, pendingIntent: pending },
      });
      await page.getByText('int-auto-1').waitFor({ state: 'visible' });
      const calls = await page.evaluate(() => window.__popupTest.messages.map((m) => m.type));
      assert.equal(calls.filter((t) => t === 'FETCH_PENDING').length, 1, 'Debe ejecutar FETCH_PENDING una sola vez');
      assert.equal(calls.includes('DELIVER_INTENT'), false, 'Nunca debe autorrellenar ni entregar automáticamente');
      assert.equal(await page.getByRole('checkbox').isChecked(), false, 'El aviso no debe marcarse solo');
      assert.equal(
        await page.getByRole('button', { name: 'Preparar formulario en esta pestaña' }).isDisabled(),
        true,
        'El botón de preparación debe permanecer deshabilitado',
      );
      // Formato limpio: sin fila Título vacía, lenguaje C++ y huella corta 12 hex
      assert.equal(await page.getByText('Título', { exact: true }).count(), 0);
      assert.equal(await page.getByText('C++', { exact: true }).isVisible(), true);
      assert.equal(await page.getByText('a3b4c5d6e7f8', { exact: true }).isVisible(), true);
      assert.deepEqual(consoleErrors, []);
      assert.deepEqual(pageErrors, []);
      await context.close();
    }

    // 2. Recuperación cuando send.php ya estaba abierto antes de emparejar (botón + fallback si reload falla)
    {
      const { context, page, consoleErrors, pageErrors } = await openPopup(browser, url, {
        status: {
          ok: true,
          bridgeOrigin: 'http://127.0.0.1:18741',
          paired: true,
          pairEpoch: 1,
          expiresAt: new Date(Date.now() + 30 * 60_000).toISOString(),
          pendingIntent: null,
          activeTab: null,
        },
      });
      const calls = await page.evaluate(() => window.__popupTest.messages.map((m) => m.type));
      assert.equal(calls.includes('FETCH_PENDING'), false, 'Sin activeTab FORM_READY no debe buscar automáticamente');
      const reloadBtn = page.getByRole('button', { name: 'Recargar esta pestaña' });
      await reloadBtn.waitFor({ state: 'visible' });
      await reloadBtn.click();
      const reloaded = await page.evaluate(() => window.__popupTest.reloadedTabIds);
      assert.deepEqual(reloaded, [42]);
      assert.deepEqual(consoleErrors, []);
      assert.deepEqual(pageErrors, []);
      await context.close();
    }

    {
      const { context, page } = await openPopup(browser, url, {
        reloadThrows: true,
        status: {
          ok: true,
          bridgeOrigin: 'http://127.0.0.1:18741',
          paired: true,
          pairEpoch: 1,
          expiresAt: new Date(Date.now() + 30 * 60_000).toISOString(),
          pendingIntent: null,
          activeTab: null,
        },
      });
      await page.getByRole('button', { name: 'Recargar esta pestaña' }).click();
      await page.getByRole('status').filter({ hasText: /F5|Ctrl\+R/i }).waitFor({ state: 'visible' });
      await page.locator('#reload-tab-hint').filter({ hasText: /F5|Ctrl\+R/i }).waitFor({ state: 'visible' });
      await context.close();
    }

    // 3. observedError visible (role="alert") + ID remoto + recuperación manual
    {
      const { context, page } = await openPopup(browser, url, {
        status: {
          ok: true,
          bridgeOrigin: 'http://127.0.0.1:18741',
          paired: true,
          pairEpoch: 3,
          expiresAt: new Date(Date.now() + 30 * 60_000).toISOString(),
          pendingIntent: null,
          activeTab: {
            tabId: 42,
            problemId: '116',
            pageState: 'SUBMISSION_CANDIDATE',
            state: 'CANDIDATE',
            remoteId: '987654',
            changeReport: 'UNCHANGED',
            observedError: 'reclamo_rechazado',
          },
        },
      });
      const alert = page.getByRole('alert');
      await alert.waitFor({ state: 'visible' });
      const text = await alert.textContent();
      assert.match(text, /987654/);
      assert.match(text, /Confirmar AC/);
      assert.match(text, /D\+/);
      assert.equal(text.includes('reclamo_rechazado'), false);
      await context.close();
    }

    // 4. Desajuste de problema entre intento pendiente y pestaña actual + aviso inline
    {
      const { context, page } = await openPopup(browser, url, {
        status: {
          ok: true,
          bridgeOrigin: 'http://127.0.0.1:18741',
          paired: true,
          pairEpoch: 2,
          expiresAt: new Date(Date.now() + 30 * 60_000).toISOString(),
          pendingIntent: {
            intentId: 'int-mismatch-1',
            problemId: '200',
            language: 'JAVA',
            version: 1,
          },
          activeTab: { tabId: 42, problemId: '116', pageState: 'FORM_READY', state: 'IDLE' },
        },
      });
      await page.getByText(/El intento pendiente es para el problema #200/).waitFor({ state: 'visible' });
      await page.getByRole('checkbox').check();
      assert.equal(
        await page.getByRole('button', { name: 'Preparar formulario en esta pestaña' }).isDisabled(),
        true,
      );
      await context.close();
    }

    // 5. Errores traducidos (FILE_INPUT_OCCUPIED) + aria-invalid en emparejamiento vacío
    {
      const { context, page } = await openPopup(browser, url, {
        status: {
          ok: true,
          bridgeOrigin: 'http://127.0.0.1:18741',
          paired: false,
          pairEpoch: null,
          expiresAt: null,
          pendingIntent: null,
          activeTab: null,
        },
      });
      await page.getByRole('button', { name: 'Vincular' }).click();
      assert.equal(await page.getByRole('textbox').getAttribute('aria-invalid'), 'true');
      await context.close();
    }

    // 5b. INVALID_PAIRING_CODE traducido sin código crudo y marcado aria-invalid
    {
      const { context, page } = await openPopup(browser, url, {
        pairResponse: { ok: false, error: 'INVALID_PAIRING_CODE' },
        status: {
          ok: true,
          bridgeOrigin: 'http://127.0.0.1:18741',
          paired: false,
          pairEpoch: null,
          expiresAt: null,
          pendingIntent: null,
          activeTab: null,
        },
      });
      await page.getByRole('textbox').fill('CODIGO-EXPIRADO');
      await page.getByRole('button', { name: 'Vincular' }).click();
      await page.getByRole('status').filter({ hasText: /90 s/ }).waitFor({ state: 'visible' });
      const banner = await page.getByRole('status').textContent();
      assert.equal(banner.includes('INVALID_PAIRING_CODE'), false);
      assert.equal(await page.getByRole('textbox').getAttribute('aria-invalid'), 'true');
      await context.close();
    }

    // 5c. Auto-fetch con SESSION_CLEARED refresca el estado visual a «Sin vincular»
    {
      const { context, page } = await openPopup(browser, url, {
        status: {
          ok: true,
          bridgeOrigin: 'http://127.0.0.1:18741',
          paired: true,
          pairEpoch: 2,
          expiresAt: new Date(Date.now() + 30 * 60_000).toISOString(),
          pendingIntent: null,
          activeTab: { tabId: 42, problemId: '116', pageState: 'FORM_READY', state: 'IDLE' },
        },
        fetchPendingResponse: { ok: false, error: 'SESSION_CLEARED' },
      });
      const banner = await page.getByRole('status').textContent();
      assert.match(banner, /sesión caducó/i);
      assert.equal(banner.includes('SESSION_CLEARED'), false);
      assert.equal(await page.locator('#pair-badge').textContent(), 'Sin vincular');
      assert.equal(await page.getByRole('button', { name: 'Vincular' }).isVisible(), true);
      const statusCalls = await page.evaluate(
        () => window.__popupTest.messages.filter((m) => m.type === 'STATUS').length,
      );
      assert.equal(statusCalls, 2, 'Debe refrescar STATUS tras fallo del auto-fetch');
      await context.close();
    }

    // 5d. observedError sin remoteId sigue mostrando causa traducida y recuperación manual
    {
      const { context, page } = await openPopup(browser, url, {
        status: {
          ok: true,
          bridgeOrigin: 'http://127.0.0.1:18741',
          paired: true,
          pairEpoch: 3,
          expiresAt: new Date(Date.now() + 30 * 60_000).toISOString(),
          pendingIntent: null,
          activeTab: {
            tabId: 42,
            problemId: '116',
            pageState: 'SUBMISSION_CANDIDATE',
            state: 'CANDIDATE',
            remoteId: null,
            changeReport: 'UNKNOWN',
            observedError: 'integridad_codigo',
          },
        },
      });
      const alertText = await page.getByRole('alert').textContent();
      assert.equal(alertText.includes('integridad_codigo'), false);
      assert.equal(alertText.includes('#'), false);
      assert.match(alertText, /Confirmar AC/);
      await context.close();
    }

    {
      const { context, page } = await openPopup(browser, url, {
        status: {
          ok: true,
          bridgeOrigin: 'http://127.0.0.1:18741',
          paired: true,
          pairEpoch: 2,
          expiresAt: new Date(Date.now() + 30 * 60_000).toISOString(),
          pendingIntent: {
            intentId: 'int-err-1',
            problemId: '116',
            language: 'C',
            version: 1,
          },
          activeTab: { tabId: 42, problemId: '116', pageState: 'FORM_READY', state: 'IDLE' },
        },
        fetchPendingResponse: { ok: false, error: 'FILE_INPUT_OCCUPIED' },
      });
      await page.getByRole('button', { name: 'Buscar intento pendiente' }).click();
      const banner = await page.getByRole('status').textContent();
      assert.match(banner, /archivo/i);
      assert.equal(banner.includes('FILE_INPUT_OCCUPIED'), false);
      await context.close();
    }

    // 5d. UNLINK con 429 / UNLINK_UNCONFIRMED limpia vista local sin anunciar revocación confirmada
    {
      const { context, page } = await openPopup(browser, url, {
        status: {
          ok: true,
          bridgeOrigin: 'http://127.0.0.1:18741',
          paired: true,
          pairEpoch: 2,
          expiresAt: new Date(Date.now() + 30 * 60_000).toISOString(),
          pendingIntent: null,
          activeTab: null,
        },
        unlinkResponse: {
          ok: false,
          paired: false,
          serverRevoked: false,
          localCleared: true,
          status: 429,
          error: 'UNLINK_UNCONFIRMED',
        },
      });
      await page.getByRole('button', { name: 'Desvincular' }).click();
      await page.getByText(/Sin vincular/i).first().waitFor({ state: 'visible' });
      const banner = await page.getByRole('status').textContent();
      assert.match(banner, /no confirmó|no se pudo confirmar/i);
      assert.match(banner, /Ajustes/i);
      assert.equal(banner.includes('UNLINK_UNCONFIRMED'), false);
      assert.equal(await page.getByRole('textbox').isVisible(), true);
      await context.close();
    }

    // 5e. Auto-fetch al cambiar de problema (#595 en caché -> pestaña #116 en FORM_READY)
    {
      const { context, page } = await openPopup(browser, url, {
        status: {
          ok: true,
          bridgeOrigin: 'http://127.0.0.1:18741',
          paired: true,
          pairEpoch: 2,
          expiresAt: new Date(Date.now() + 10 * 60_000).toISOString(),
          pendingIntent: {
            intentId: 'int-old-595',
            problemId: '595',
            language: 'JAVA',
            version: 1,
          },
          activeTab: {
            tabId: 42,
            problemId: '116',
            pageState: 'FORM_READY',
            state: 'FORM_READY',
          },
        },
        fetchPendingResponse: {
          ok: true,
          pendingIntent: {
            intentId: 'int-new-116',
            problemId: '116',
            language: 'C',
            version: 1,
          },
        },
      });
      await page.getByText('int-new-116').waitFor({ state: 'visible' });
      const fetchCalls = await page.evaluate(
        () => window.__popupTest.messages.filter((m) => m.type === 'FETCH_PENDING').length,
      );
      assert.equal(fetchCalls, 1, 'Debe refrescar el intento pendiente una vez al cambiar de reto');
      await context.close();
    }

    // 5f. Estados DELIVERED y CLAIM_LOST bloquean reentrega duplicada y muestran aviso claro
    {
      const delivered = await openPopup(browser, url, {
        status: {
          ok: true,
          bridgeOrigin: 'http://127.0.0.1:18741',
          paired: true,
          pairEpoch: 2,
          expiresAt: new Date(Date.now() + 10 * 60_000).toISOString(),
          pendingIntent: {
            intentId: 'int-deliv-116',
            problemId: '116',
            language: 'JAVA',
            version: 1,
          },
          activeTab: {
            tabId: 42,
            problemId: '116',
            pageState: 'FORM_READY',
            state: 'DELIVERED',
          },
        },
      });
      assert.match(await delivered.page.locator('#tab-state-text').textContent(), /Formulario preparado.*Enviar manualmente/i);
      assert.equal(await delivered.page.locator('#deliver-btn').isDisabled(), true);
      await delivered.context.close();

      const lost = await openPopup(browser, url, {
        status: {
          ok: true,
          bridgeOrigin: 'http://127.0.0.1:18741',
          paired: true,
          pairEpoch: 2,
          expiresAt: new Date(Date.now() + 10 * 60_000).toISOString(),
          pendingIntent: {
            intentId: 'int-lost-116',
            problemId: '116',
            language: 'JAVA',
            version: 1,
          },
          activeTab: {
            tabId: 42,
            problemId: '116',
            pageState: 'FORM_READY',
            state: 'CLAIM_LOST',
          },
        },
      });
      assert.match(await lost.page.locator('#tab-state-text').textContent(), /No se pudo completar la entrega/i);
      assert.equal(await lost.page.locator('#reload-tab-callout').isVisible(), true);
      assert.equal(await lost.page.locator('#deliver-btn').isDisabled(), true);
      await lost.context.close();
    }

    // 6. Sin desbordamiento horizontal a 360px en claro y oscuro
    for (const scheme of ['light', 'dark']) {
      const { context, page, consoleErrors, pageErrors } = await openPopup(
        browser,
        url,
        {
          status: {
            ok: true,
            bridgeOrigin: 'http://127.0.0.1:18741',
            paired: true,
            pairEpoch: 3,
            expiresAt: new Date(Date.now() + 30 * 60_000).toISOString(),
            pendingIntent: {
              intentId: 'int-overflow-check-123456',
              problemId: '116',
              language: 'CPP',
              version: 2,
              codeSha256: 'a3b4c5d6e7f8091a2b3c4d5e6f708192a3b4c5d6e7f8091a2b3c4d5e6f708192',
            },
            activeTab: {
              tabId: 42,
              problemId: '116',
              pageState: 'SUBMISSION_CANDIDATE',
              state: 'CANDIDATE',
              remoteId: '987654',
              changeReport: 'UNCHANGED',
              observedError: 'reclamo_rechazado',
            },
          },
        },
        scheme,
      );
      const overflow = await page.evaluate(
        () => document.documentElement.scrollWidth > window.innerWidth + 1,
      );
      assert.equal(overflow, false, `Desbordamiento horizontal en ${browserEntry.name} (${scheme})`);
      assert.deepEqual(consoleErrors, []);
      assert.deepEqual(pageErrors, []);
      await context.close();
    }

    console.log(`[popup-ui OK] ${browserEntry.name}`);
  } finally {
    await browser.close();
  }
}

const serverInfo = await startExtensionServer();
try {
  for (const browserEntry of detectBrowsers()) {
    await runSuiteForBrowser(browserEntry, serverInfo.url);
  }
} finally {
  serverInfo.server.close();
}
