import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const EXTENSION_DIR = path.resolve(__dirname, '..');
const CM_FIXTURE_DIR = path.join(__dirname, 'fixtures', 'codemirror-3.18.1');
const CM_JS = fs.readFileSync(path.join(CM_FIXTURE_DIR, 'codemirror.js'));
const CM_CSS = fs.readFileSync(path.join(CM_FIXTURE_DIR, 'codemirror.css'));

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
  throw new Error(
    'No se encontró Playwright. Instala frontend (npm ci) o define ALGORA_PLAYWRIGHT_PATH.',
  );
}

const require = createRequire(import.meta.url);
const { chromium } = require(resolvePlaywrightPath());

function sha256(text) {
  return crypto.createHash('sha256').update(text, 'utf8').digest('hex');
}

function readRequestBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    req.on('data', (chunk) => chunks.push(chunk));
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    req.on('error', reject);
  });
}

function sendJson(res, status, payload) {
  const body = JSON.stringify(payload);
  res.writeHead(status, {
    'Content-Type': 'application/json',
    'Content-Length': Buffer.byteLength(body, 'utf8'),
    'Cache-Control': 'no-store',
  });
  res.end(body);
}

function startMockBridge() {
  const state = {
    pairEpoch: 1,
    bearerToken: 'cm3-lab-bearer-token',
    pairingCode: 'CM3-1234',
    pendingIntent: null,
    intents: new Map(),
    claimedIds: new Set(),
    candidates: [],
    observedEvents: new Set(),
  };

  const server = http.createServer(async (req, res) => {
    const rawBody = await readRequestBody(req);
    const url = new URL(req.url, 'http://127.0.0.1');
    const body = rawBody ? JSON.parse(rawBody) : null;

    if (req.method !== 'POST') return sendJson(res, 405, { error: 'METHOD_NOT_ALLOWED' });
    if (req.headers['x-retolab-bridge'] !== '1') return sendJson(res, 403, { error: 'MISSING_BRIDGE_HEADER' });

    if (url.pathname === '/api/v1/judge-bridge/pair/complete') {
      if (body?.code !== state.pairingCode) return sendJson(res, 403, { error: 'INVALID_PAIRING_CODE' });
      return sendJson(res, 200, {
        token: state.bearerToken,
        pairEpoch: state.pairEpoch,
        expiresAt: new Date(Date.now() + 60 * 60 * 1000).toISOString(),
        idleExpiresAt: new Date(Date.now() + 10 * 60 * 1000).toISOString(),
      });
    }

    if (req.headers.authorization !== `Bearer ${state.bearerToken}`) {
      return sendJson(res, 401, { error: 'UNAUTHORIZED' });
    }
    if (url.pathname === '/api/v1/judge-bridge/pending') {
      return sendJson(res, 200, state.pendingIntent);
    }

    const claimMatch = /^\/api\/v1\/judge-bridge\/intents\/([^/]+)\/claim$/.exec(url.pathname);
    if (claimMatch) {
      const id = decodeURIComponent(claimMatch[1]);
      if (state.claimedIds.has(id)) return sendJson(res, 409, { error: 'ALREADY_CLAIMED' });
      const intent = state.intents.get(id);
      if (!intent) return sendJson(res, 404, { error: 'NOT_FOUND' });
      if (body?.version !== intent.version) return sendJson(res, 409, { error: 'VERSION_MISMATCH' });
      state.claimedIds.add(id);
      intent.version += 1;
      if (state.pendingIntent?.id === id) state.pendingIntent = null;
      return sendJson(res, 200, {
        id: intent.id,
        problemId: Number(intent.problemId),
        revisionId: 'rev-cm3',
        language: intent.language,
        code: intent.sourceCode,
        codeBytes: Buffer.byteLength(intent.sourceCode, 'utf8'),
        codeSha256: sha256(intent.sourceCode),
        pairEpoch: state.pairEpoch,
        version: intent.version,
      });
    }

    const obsMatch = /^\/api\/v1\/judge-bridge\/intents\/([^/]+)\/observed$/.exec(url.pathname);
    if (obsMatch) {
      const id = decodeURIComponent(obsMatch[1]);
      const intent = state.intents.get(id);
      const eventKey = `${id}:${body?.eventId || ''}`;
      if (state.observedEvents.has(eventKey)) {
        return sendJson(res, 200, {
          applied: false,
          duplicateEvent: true,
          state: body?.change === 'CHANGED' ? 'OBSERVED' : 'CANDIDATE',
          version: intent ? intent.version : body?.version,
          observedRemoteId: body?.remoteId ?? null,
          observedChange: body?.change ?? 'UNKNOWN',
          observedPhase: body?.phase ?? null,
        });
      }
      if (intent && body?.version !== intent.version) {
        return sendJson(res, 409, { code: 'reclamo_rechazado', error: 'VERSION_MISMATCH' });
      }
      state.observedEvents.add(eventKey);
      if (intent) intent.version += 1;
      state.candidates.push({ ...body, intentId: id });
      return sendJson(res, 200, {
        applied: true,
        duplicateEvent: false,
        state: body?.change === 'CHANGED' ? 'OBSERVED' : 'CANDIDATE',
        version: intent ? intent.version : (body?.version || 2) + 1,
        observedRemoteId: body?.remoteId ?? null,
        observedChange: body?.change ?? 'UNKNOWN',
        observedPhase: body?.phase ?? null,
      });
    }

    return sendJson(res, 404, { error: 'NOT_FOUND' });
  });

  return new Promise((resolve) => {
    server.listen(0, '127.0.0.1', () => {
      const { port } = server.address();
      resolve({
        origin: `http://127.0.0.1:${port}`,
        state,
        close: () => new Promise((done) => server.close(done)),
      });
    });
  });
}

function escapeHtml(text) {
  return text.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
}

function renderRealSendPage({
  id,
  initialCode = '',
  extraOutsideTextarea = false,
  extraInsideCmTextarea = false,
  doubleInnerCmTextarea = false,
  doubleCmContainer = false,
  doubleBackingTextarea = false,
  backingReadOnly = false,
  inlineRadioDisabled = false,
  inlineRadioValue = 'inlineSentCode',
  corruptSaveValue = null,
  invalidateMode = null,
}) {
  const remoteId = `9007199254742${String(id).padStart(3, '0')}`;
  const readonlyAttr = backingReadOnly ? ' readonly' : '';
  const inlineDisabledAttr = inlineRadioDisabled ? ' disabled' : '';
  const secondBacking = doubleBackingTextarea
    ? '<textarea name="source_code" id="source_code" style="display: none;"></textarea>'
    : '';
  const outsideExtra = extraOutsideTextarea
    ? '<textarea name="extra_field" id="extra_field"></textarea>'
    : '';

  return `<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Enviar ${id}</title>
    <link rel="stylesheet" href="/vendor/codemirror-3.18.1/codemirror.css">
    <script src="/vendor/codemirror-3.18.1/codemirror.js"></script>
  </head><body>
    <form method="get" action="/bin/search.php">
      <input type="text" name="search_query" id="search_query" style="display: block;">
      <input type="hidden" name="search_currentPage" value="/problem/send.php?id=${id}">
    </form>
    <form method="post" action="/bin/logout.php">
      <input type="hidden" name="logout_currentPage" value="/problem/send.php?id=${id}">
      <input type="submit" name="commit" value="Salir">
    </form>
    <form method="post" action="../bin/submitproblem.php" class="form-horizontal" id="real-send-form">
      <input type="hidden" name="currentPage" value="/problem/send.php?id=${id}">
      <input type="hidden" name="cat" value="1">
      <input type="hidden" name="id" id="id" value="${id}">
      <input type="hidden" name="expectedRemoteId" value="${remoteId}">
      <select name="language" id="language" style="display: block;">
        <option value="C">C</option>
        <option value="CPP">C++</option>
        <option value="JAVA">Java</option>
      </select>
      <input type="radio" name="sentCode" id="sentCodeFile" value="sentCodeFile" checked>
      <input type="file" name="inputFile" id="fileSent" style="display: block;">
      <input type="radio" name="sentCode" id="inlineSentCode" value="${escapeHtml(inlineRadioValue)}"${inlineDisabledAttr}>
      <div class="col-lg-10">
        <textarea name="comment" id="comment" style="display: inline-block;" placeholder="Comentario de este envío para diferenciarlo de otros (opcional).">comentario previo</textarea>
      </div>
      <div class="col-lg-10" id="code-wrapper">
        <textarea name="immediateCode" id="immediateCode" class="completeWidth"${readonlyAttr}>${escapeHtml(initialCode)}</textarea>
        ${secondBacking}
      </div>
      ${outsideExtra}
      <button id="submit-btn" type="submit">Enviar</button>
    </form>
    <script>
      (() => {
        const backing = document.getElementById('immediateCode');
        const form = document.getElementById('real-send-form');
        const fileRadio = document.getElementById('sentCodeFile');
        const inlineRadio = document.getElementById('inlineSentCode');
        const cm = CodeMirror.fromTextArea(backing, {
          lineNumbers: true,
          readOnly: !inlineRadio.checked,
          smartIndent: true,
          electricChars: true,
        });
        fileRadio.addEventListener('change', () => cm.setOption('readOnly', !inlineRadio.checked));
        inlineRadio.addEventListener('change', () => cm.setOption('readOnly', !inlineRadio.checked));
        if (${JSON.stringify(corruptSaveValue)} !== null) {
          form.addEventListener('submit', () => {
            backing.value = ${JSON.stringify(corruptSaveValue)};
          }, false);
        }
        const cmWrapper = cm.getWrapperElement();
        if (${JSON.stringify(extraInsideCmTextarea)}) {
          const injected = document.createElement('textarea');
          injected.name = 'injected';
          injected.id = 'injected';
          injected.style.display = 'block';
          cmWrapper.appendChild(injected);
        }
        if (${JSON.stringify(doubleInnerCmTextarea)}) {
          const extra = document.createElement('textarea');
          extra.style.display = 'block';
          cmWrapper.appendChild(extra);
        }
        if (${JSON.stringify(doubleCmContainer)}) {
          const dup = document.createElement('div');
          dup.className = 'CodeMirror cm-s-default';
          dup.style.display = 'block';
          dup.appendChild(document.createElement('textarea'));
          backing.parentElement.appendChild(dup);
        }
        const invalidateMode = ${JSON.stringify(invalidateMode)};
        if (invalidateMode) {
          const cmTa = cmWrapper.querySelector('textarea');
          cmTa.addEventListener('paste', () => {
            // Disparar invalidación durante la ventana de espera de 150 ms (tras los primeros 30 ms).
            setTimeout(() => {
              if (invalidateMode === 'uncheck-radio') {
                fileRadio.checked = true;
                inlineRadio.checked = false;
                cm.setOption('readOnly', true);
              } else if (invalidateMode === 'detach-form') {
                form.remove();
              }
            }, 80);
          });
        }
        window.__cm = cm;
      })();
    </script>
  </body></html>`;
}

function startMockJudge() {
  const submissions = [];
  const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://127.0.0.1');

    if (url.pathname === '/vendor/codemirror-3.18.1/codemirror.js') {
      res.writeHead(200, { 'Content-Type': 'application/javascript; charset=utf-8' });
      return res.end(CM_JS);
    }
    if (url.pathname === '/vendor/codemirror-3.18.1/codemirror.css') {
      res.writeHead(200, { 'Content-Type': 'text/css; charset=utf-8' });
      return res.end(CM_CSS);
    }

    if (req.method === 'POST' && url.pathname === '/bin/submitproblem.php') {
      const params = new URLSearchParams(await readRequestBody(req));
      const remoteId = params.get('expectedRemoteId') || '9007199254742001';
      submissions.push({
        endpoint: '/bin/submitproblem.php',
        problemId: params.get('id'),
        language: params.get('language'),
        code: params.get('immediateCode'),
        comment: params.get('comment'),
        sentCode: params.get('sentCode'),
        remoteId,
      });
      res.writeHead(303, { Location: `/problem/submission.php?id=${remoteId}` });
      return res.end();
    }

    if (url.pathname === '/problem/send.php') {
      const id = url.searchParams.get('id');
      const configs = {
        '701': { id, initialCode: '// previo 1\n// previo 2\n' },
        '702': { id, initialCode: '' },
        '703': { id, initialCode: '' },
        '704': { id, initialCode: '' },
        '705': { id, initialCode: '' },
        '706': { id, initialCode: '', corruptSaveValue: '/* DESYNC_BY_SAVE */' },
        '707': { id, initialCode: '' },
        '708': { id, initialCode: '' },
        '709': { id, initialCode: '' },
        '710': { id, initialCode: '' },
        '711': { id, extraOutsideTextarea: true },
        '712': { id, extraInsideCmTextarea: true },
        '713': { id, doubleInnerCmTextarea: true },
        '714': { id, doubleCmContainer: true },
        '715': { id, doubleBackingTextarea: true },
        '716': { id, backingReadOnly: true },
        '717': { id, inlineRadioDisabled: true },
        '718': { id, inlineRadioValue: 'otro' },
        '719': { id, invalidateMode: 'uncheck-radio' },
        '720': { id, invalidateMode: 'detach-form' },
        '721': { id, initialCode: '' },
        '722': { id, initialCode: '// previo s8\n' },
        '725': { id, initialCode: '// previo crlf\n' },
        '726': { id, initialCode: '' },
        '727': { id, initialCode: '' },
        '728': { id, initialCode: '' },
        '729': { id, initialCode: '' },
        '730': { id, initialCode: '' },
        '731': { id, initialCode: '' },
        '732': { id, initialCode: '' },
        '733': { id, initialCode: '' },
        '734': { id, initialCode: '' },
        '735': { id, initialCode: '' },
        '736': { id, initialCode: '' },
        '737': { id, initialCode: '' },
        '738': { id, initialCode: '' },
        '739': { id, initialCode: '' },
      };
      const cfg = configs[id] || { id };
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
      return res.end(renderRealSendPage(cfg));
    }

    if (url.pathname === '/problem/submission.php') {
      const id = url.searchParams.get('id');
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
      return res.end(`<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Envío ${id}</title></head>
        <body><h1>Envío ${id}</h1></body></html>`);
    }

    res.writeHead(404);
    res.end('not found');
  });

  return new Promise((resolve) => {
    server.listen(0, '127.0.0.1', () => {
      const { port } = server.address();
      resolve({
        origin: `http://127.0.0.1:${port}`,
        submissions,
        close: () => new Promise((done) => server.close(done)),
      });
    });
  });
}

function createLabExtensionCopy(bridgeOrigin, judgeOrigin) {
  const tempRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'algora-cm3-ext-'));
  fs.cpSync(EXTENSION_DIR, tempRoot, {
    recursive: true,
    filter: (src) => !src.includes(`${path.sep}tests`),
  });
  const manifestPath = path.join(tempRoot, 'manifest.json');
  const manifest = JSON.parse(fs.readFileSync(manifestPath, 'utf8'));
  manifest.host_permissions = [`${bridgeOrigin}/*`];
  manifest.content_security_policy = {
    extension_pages:
      `default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; ` +
      `connect-src ${bridgeOrigin}; base-uri 'none'; form-action 'none'; ` +
      `frame-ancestors 'none'; object-src 'none'`,
  };
  manifest.content_scripts = [
    {
      matches: [`${judgeOrigin}/problem/send.php*`],
      js: ['src/content_send.js'],
      world: 'ISOLATED',
      run_at: 'document_idle',
      all_frames: false,
    },
    {
      matches: [`${judgeOrigin}/problem/submission.php*`],
      js: ['src/content_submission.js'],
      world: 'ISOLATED',
      run_at: 'document_idle',
      all_frames: false,
    },
  ];
  fs.writeFileSync(manifestPath, JSON.stringify(manifest, null, 2));
  return tempRoot;
}

async function waitFor(predicate, { timeoutMs = 8000, intervalMs = 80, label = 'condition' } = {}) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (await predicate()) return;
    await new Promise((r) => setTimeout(r, intervalMs));
  }
  assert.fail(`Timeout esperando ${label}`);
}

async function findTabEntryByProblem(serviceWorker, problemId) {
  return serviceWorker.evaluate(async (pid) => {
    const all = await chrome.storage.session.get(null);
    for (const [key, value] of Object.entries(all)) {
      if (key.startsWith('session:tab:') && value && value.problemId === pid) {
        return value;
      }
    }
    return null;
  }, problemId);
}

async function waitForFormClassification(serviceWorker, problemId) {
  let entry;
  await waitFor(async () => {
    entry = await findTabEntryByProblem(serviceWorker, String(problemId));
    return entry?.pageState === 'FORM_READY' || entry?.pageState === 'UNKNOWN_FORM';
  }, { label: `clasificación del formulario ${problemId}` });
  return entry;
}

async function attachPopupDriver(context, anchorPage, serviceWorker, extensionId) {
  await anchorPage.bringToFront();
  await serviceWorker.evaluate(async () => {
    await chrome.action.openPopup();
  });
  const popupUrl = `chrome-extension://${extensionId}/popup.html`;
  const cdp = await context.newCDPSession(anchorPage);
  let targetId = null;
  await waitFor(async () => {
    const { targetInfos } = await cdp.send('Target.getTargets');
    const found = targetInfos.find((t) => t.type === 'page' && t.url === popupUrl);
    if (found) {
      targetId = found.targetId;
      return true;
    }
    return false;
  }, { label: 'target popup MV3' });

  const { sessionId } = await cdp.send('Target.attachToTarget', { targetId, flatten: false });
  let nextId = 1;
  const pending = new Map();
  const onMessage = (event) => {
    if (event.sessionId !== sessionId) return;
    let payload;
    try {
      payload = JSON.parse(event.message);
    } catch {
      return;
    }
    if (payload.id && pending.has(payload.id)) {
      const { resolve, reject } = pending.get(payload.id);
      pending.delete(payload.id);
      if (payload.error) reject(new Error(payload.error.message || JSON.stringify(payload.error)));
      else resolve(payload.result);
    }
  };
  cdp.on('Target.receivedMessageFromTarget', onMessage);

  async function evaluate(fn, arg) {
    const expression = arg === undefined ? `(${fn.toString()})()` : `(${fn.toString()})(${JSON.stringify(arg)})`;
    const id = nextId++;
    const p = new Promise((resolve, reject) => pending.set(id, { resolve, reject }));
    await cdp.send('Target.sendMessageToTarget', {
      sessionId,
      message: JSON.stringify({ id, method: 'Runtime.evaluate', params: { expression, awaitPromise: true, returnByValue: true } }),
    });
    const res = await p;
    if (res.exceptionDetails) throw new Error(res.exceptionDetails.text || 'Error evaluando popup');
    return res.result?.value;
  }

  async function close() {
    cdp.off('Target.receivedMessageFromTarget', onMessage);
    await cdp.send('Target.closeTarget', { targetId }).catch(() => {});
    await cdp.detach().catch(() => {});
  }

  await waitFor(async () => evaluate(() => document.body?.dataset?.popupReady === 'true'), { label: 'popup listo' });
  return { evaluate, close };
}

async function runSuiteForBrowser({ name, executablePath }) {
  console.log(`\n=== Suite contractual CodeMirror 3.18.1 auténtico en ${name} ===`);
  const bridge = await startMockBridge();
  const judge = await startMockJudge();
  const extDir = createLabExtensionCopy(bridge.origin, judge.origin);
  const userDataDir = fs.mkdtempSync(path.join(os.tmpdir(), 'algora-cm3-profile-'));
  let context;

  async function openAndDeliver(problemId, language, sourceCode, intentId) {
    bridge.state.intents.set(intentId, {
      id: intentId, problemId: String(problemId), language, version: 1, sourceCode,
    });
    bridge.state.pendingIntent = {
      id: intentId, problemId: Number(problemId), language, state: 'PREPARED', version: 1,
    };
    const page = await context.newPage();
    await page.goto(`${judge.origin}/problem/send.php?id=${problemId}`, { waitUntil: 'load' });
    assert.equal(await page.evaluate(() => window.CodeMirror?.version), '3.18.1');
    const entry = await waitForFormClassification(serviceWorker, problemId);
    assert.equal(entry.pageState, 'FORM_READY', `El formulario ${problemId} debe reconocer su campo de código`);
    const popup = await attachPopupDriver(context, page, serviceWorker, extensionId);
    await popup.evaluate(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
    const res = await popup.evaluate(async ({ id, tabId }) => chrome.runtime.sendMessage({
      type: 'DELIVER_INTENT', intentId: id, tabId, acknowledgeDisclosure: true,
    }), { id: intentId, tabId: entry.tabId });
    await popup.close();
    return { page, entry, res };
  }

  let serviceWorker;
  let extensionId;
  try {
    context = await chromium.launchPersistentContext(userDataDir, {
      executablePath,
      headless: false,
      args: [
        '--headless=new',
        '--no-first-run',
        '--no-default-browser-check',
        '--disable-gpu',
        `--disable-extensions-except=${extDir}`,
        `--load-extension=${extDir}`,
      ],
    });
    [serviceWorker] = context.serviceWorkers();
    if (!serviceWorker) serviceWorker = await context.waitForEvent('serviceworker', { timeout: 10000 });
    extensionId = new URL(serviceWorker.url()).host;

    // Emparejar una vez con popup real.
    const anchor = await context.newPage();
    await anchor.goto(`${judge.origin}/problem/send.php?id=701`, { waitUntil: 'load' });
    const pairPopup = await attachPopupDriver(context, anchor, serviceWorker, extensionId);
    const pairRes = await pairPopup.evaluate(async () => chrome.runtime.sendMessage({ type: 'PAIR', pairingCode: 'CM3-1234' }));
    assert.equal(pairRes.ok, true);
    await pairPopup.close();
    await anchor.close();

    // CM1: código SIN \n final reemplazando contenido previo multilínea + sin pre-escritura en backing textarea.
    const code701 = 'class Main {\n    public static void main(String[] args) {\n        System.out.println("Hola");\n    }\n}';
    const cm1 = await openAndDeliver(701, 'JAVA', code701, 'cm1-701');
    assert.equal(cm1.res.ok, true, `CM1 fallo: ${JSON.stringify(cm1.res)}`);
    assert.equal(await cm1.page.locator('#inlineSentCode').isChecked(), true);
    assert.equal(await cm1.page.locator('#sentCodeFile').isChecked(), false);
    assert.equal(await cm1.page.locator('#language').inputValue(), 'JAVA');
    assert.equal(await cm1.page.locator('#comment').inputValue(), 'comentario previo');
    assert.equal(await cm1.page.locator('input[name="id"]').inputValue(), '701');
    assert.equal(await cm1.page.evaluate(() => window.__cm.getValue()), code701, 'CM1 no debe perder la llave final');
    assert.equal(await cm1.page.locator('#immediateCode').inputValue(), '// previo 1\n// previo 2\n', 'No debe pre-escribir backingTextarea');
    const cm1BeforeSub = judge.submissions.length;
    const cm1BeforeCand = bridge.state.candidates.length;
    await cm1.page.getByRole('button', { name: 'Enviar' }).click();
    await waitFor(async () => bridge.state.candidates.length > cm1BeforeCand, { label: 'CM1 candidato' });
    assert.equal(judge.submissions.length, cm1BeforeSub + 1);
    const sub701 = judge.submissions.at(-1);
    assert.equal(sub701.sentCode, 'inlineSentCode');
    assert.equal(sub701.language, 'JAVA');
    assert.equal(sub701.code.replace(/\r\n/g, '\n'), code701);
    assert.equal(sub701.comment, 'comentario previo');
    assert.equal(bridge.state.candidates.at(-1).change, 'UNCHANGED');
    await cm1.page.close();
    console.log(`[${name}] CM1 OK: fidelidad byte a byte sin \\n final y sin pre-escritura en backingTextarea`);

    // CM2: 1 \n final, 2 \n\n finales y terminado en '$'.
    for (const tc of [
      { id: 702, lang: 'JAVA', code: 'class Main { public static void main(String[] a) {} }\n', intent: 'cm2-one-nl' },
      { id: 703, lang: 'C', code: 'int main(void) { return 0; }\n\n', intent: 'cm2-two-nl' },
      { id: 704, lang: 'CPP', code: 'int main() { return 0; } // $', intent: 'cm2-dollar' },
    ]) {
      const r = await openAndDeliver(tc.id, tc.lang, tc.code, tc.intent);
      assert.equal(r.res.ok, true, `CM2 ${tc.id} fallo: ${JSON.stringify(r.res)}`);
      assert.equal(await r.page.evaluate(() => window.__cm.getValue()), tc.code, `CM2 ${tc.id} debe preservar bytes exactos`);
      const before = bridge.state.candidates.length;
      await r.page.getByRole('button', { name: 'Enviar' }).click();
      await waitFor(async () => bridge.state.candidates.length > before, { label: `CM2 ${tc.id} candidato` });
      assert.equal(judge.submissions.at(-1).code.replace(/\r\n/g, '\n'), tc.code);
      assert.equal(bridge.state.candidates.at(-1).change, 'UNCHANGED');
      await r.page.close();
    }
    console.log(`[${name}] CM2 OK: 1 \\n, 2 \\n\\n y '$' final preservados byte a byte`);

    // CM3: quitar 1 \n final manualmente DEBE reportar CHANGED (sin tolerancia oculta).
    const code705 = 'int main() { return 0; }\n';
    const cm3 = await openAndDeliver(705, 'C', code705, 'cm3-trim-nl');
    assert.equal(cm3.res.ok, true);
    assert.equal(await cm3.page.evaluate(() => window.__cm.getValue()), code705);
    await cm3.page.evaluate((trimmed) => window.__cm.setValue(trimmed), code705.slice(0, -1));
    const cm3Before = bridge.state.candidates.length;
    await cm3.page.getByRole('button', { name: 'Enviar' }).click();
    await waitFor(async () => bridge.state.candidates.length > cm3Before, { label: 'CM3 candidato' });
    assert.equal(bridge.state.candidates.at(-1).change, 'CHANGED', 'Eliminar 1 \\n final DEBE reportar CHANGED');
    await cm3.page.close();
    console.log(`[${name}] CM3 OK: eliminar 1 \\n final reporta CHANGED (integridad estricta)`);

    // CM4: desincronización en cm.save() (editor vs campo oculto al enviar) -> CHANGED.
    const code706 = 'int main() { return 0; }';
    const cm4 = await openAndDeliver(706, 'CPP', code706, 'cm4-desync');
    assert.equal(cm4.res.ok, true);
    const cm4Before = bridge.state.candidates.length;
    await cm4.page.getByRole('button', { name: 'Enviar' }).click();
    await waitFor(async () => bridge.state.candidates.length > cm4Before, { label: 'CM4 candidato' });
    assert.equal(bridge.state.candidates.at(-1).change, 'CHANGED', 'Desincronización en submit DEBE reportar CHANGED');
    await cm4.page.close();
    console.log(`[${name}] CM4 OK: desincronización en cm.save() detectada como CHANGED`);

    // CM5: archivo previo, cambio de radio, retirada de radio y cambio de idioma.
    const cm5File = await context.newPage();
    await cm5File.goto(`${judge.origin}/problem/send.php?id=707`, { waitUntil: 'load' });
    await waitFor(async () => (await findTabEntryByProblem(serviceWorker, '707'))?.pageState === 'FORM_READY', { label: '707 ready' });
    await cm5File.locator('#fileSent').setInputFiles({ name: 'a.cpp', mimeType: 'text/plain', buffer: Buffer.from('x') });
    bridge.state.intents.set('cm5-file', { id: 'cm5-file', problemId: '707', language: 'CPP', version: 1, sourceCode: 'int main(){}' });
    bridge.state.pendingIntent = { id: 'cm5-file', problemId: 707, language: 'CPP', state: 'PREPARED', version: 1 };
    const entry707 = await findTabEntryByProblem(serviceWorker, '707');
    const pop707 = await attachPopupDriver(context, cm5File, serviceWorker, extensionId);
    await pop707.evaluate(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
    const res707 = await pop707.evaluate(async ({ id, tabId }) => chrome.runtime.sendMessage({
      type: 'DELIVER_INTENT', intentId: id, tabId, acknowledgeDisclosure: true,
    }), { id: 'cm5-file', tabId: entry707.tabId });
    await pop707.close();
    assert.equal(res707.ok, false);
    assert.equal(res707.error, 'FILE_INPUT_OCCUPIED');
    assert.equal(await cm5File.locator('#sentCodeFile').isChecked(), true);
    await cm5File.close();

    const cm5Radio = await openAndDeliver(708, 'JAVA', 'class A {}', 'cm5-radio');
    assert.equal(cm5Radio.res.ok, true);
    await cm5Radio.page.locator('#sentCodeFile').check();
    const cm5RadioBefore = bridge.state.candidates.length;
    await cm5Radio.page.getByRole('button', { name: 'Enviar' }).click();
    await waitFor(async () => bridge.state.candidates.length > cm5RadioBefore, { label: 'CM5 radio candidato' });
    assert.equal(judge.submissions.at(-1).sentCode, 'sentCodeFile');
    assert.equal(bridge.state.candidates.at(-1).change, 'CHANGED');
    await cm5Radio.page.close();

    const cm5DetachRadio = await openAndDeliver(709, 'JAVA', 'class B {}', 'cm5-detach-radio');
    assert.equal(cm5DetachRadio.res.ok, true);
    await cm5DetachRadio.page.evaluate(() => document.getElementById('inlineSentCode').remove());
    const cm5DetachBefore = bridge.state.candidates.length;
    await cm5DetachRadio.page.getByRole('button', { name: 'Enviar' }).click();
    await waitFor(async () => bridge.state.candidates.length > cm5DetachBefore, { label: 'CM5 detach radio candidato' });
    assert.equal(bridge.state.candidates.at(-1).change, 'CHANGED');
    await cm5DetachRadio.page.close();

    const cm5Lang = await openAndDeliver(710, 'JAVA', 'class C {}', 'cm5-lang');
    assert.equal(cm5Lang.res.ok, true);
    await cm5Lang.page.locator('#language').selectOption('CPP');
    const cm5LangBefore = bridge.state.candidates.length;
    await cm5Lang.page.getByRole('button', { name: 'Enviar' }).click();
    await waitFor(async () => bridge.state.candidates.length > cm5LangBefore, { label: 'CM5 lang candidato' });
    assert.equal(bridge.state.candidates.at(-1).change, 'CHANGED');
    await cm5Lang.page.close();
    console.log(`[${name}] CM5 OK: archivo previo, cambio/retirada de radio y cambio de idioma`);

    // CM6: formularios ambiguos y endurecimiento P3-1/P3-2 -> UNKNOWN_FORM.
    for (const id of [711, 712, 713, 714, 715, 716, 717, 718]) {
      const p = await context.newPage();
      await p.goto(`${judge.origin}/problem/send.php?id=${id}`, { waitUntil: 'load' });
      const entry = await waitForFormClassification(serviceWorker, id);
      assert.equal(entry.pageState, 'UNKNOWN_FORM', `CM6 ${id}: el formulario ambiguo debe rechazarse`);
      await p.close();
    }
    console.log(`[${name}] CM6 OK: 8 casos ambiguos/P3 (711–718) rechazados como UNKNOWN_FORM`);

    // CM7a: invalidación durante los 150 ms de autorrelleno -> FILL_ABORTED y 0 /observed.
    for (const [id, intentId] of [[719, 'cm7-uncheck'], [720, 'cm7-detach']]) {
      const before = bridge.state.candidates.length;
      const r = await openAndDeliver(id, 'JAVA', 'class D {}', intentId);
      assert.equal(r.res.ok, false, `CM7 ${id} debe abortarse`);
      assert.equal(r.res.error, 'FILL_ABORTED', `CM7 ${id} debe devolver FILL_ABORTED`);
      const afterEntry = await findTabEntryByProblem(serviceWorker, String(id));
      assert.equal(afterEntry?.state, 'CLAIM_LOST');
      if (id === 719) {
        await r.page.getByRole('button', { name: 'Enviar' }).click();
        await r.page.waitForURL(`**/submission.php?id=9007199254742${id}`);
        await r.page.waitForTimeout(300);
      }
      assert.equal(bridge.state.candidates.length, before, `CM7 ${id} no debe emitir /observed`);
      await r.page.close();
    }

    // CM7b: submit cancelado con preventDefault() no envía ni guarda algora:s8:*.
    const cm7Cancel = await openAndDeliver(721, 'JAVA', 'class E {}', 'cm7-cancel');
    assert.equal(cm7Cancel.res.ok, true);
    const beforeCancelSub = judge.submissions.length;
    const beforeCancelCand = bridge.state.candidates.length;
    await cm7Cancel.page.evaluate(() => {
      document.getElementById('real-send-form').addEventListener('submit', (e) => {
        e.preventDefault();
        document.body.dataset.cancelled = 'yes';
      }, { once: true });
    });
    await cm7Cancel.page.getByRole('button', { name: 'Enviar' }).click();
    assert.equal(await cm7Cancel.page.evaluate(() => document.body.dataset.cancelled), 'yes');
    assert.equal(judge.submissions.length, beforeCancelSub);
    assert.equal(bridge.state.candidates.length, beforeCancelCand);
    assert.equal(await cm7Cancel.page.evaluate(() => Object.keys(sessionStorage).some((k) => k.startsWith('algora:s8:'))), false);
    await cm7Cancel.page.close();

    // CM7c: S8 real (parada del SW vía CDP) con CodeMirror 3.18.1 auténtico.
    const code722 = 'class S8Cm3 {\n    public static void main(String[] args) {}\n}';
    const cm7S8 = await openAndDeliver(722, 'JAVA', code722, 'cm7-s8');
    assert.equal(cm7S8.res.ok, true);
    const cdpS8 = await context.newCDPSession(cm7S8.page);
    await cdpS8.send('ServiceWorker.enable');
    const statuses = [];
    const onSw = (ev) => {
      for (const v of ev.versions || []) {
        if (v.scriptURL && v.scriptURL.includes(extensionId)) statuses.push(v.runningStatus);
      }
    };
    cdpS8.on('ServiceWorker.workerVersionUpdated', onSw);
    const { targetInfos } = await cdpS8.send('Target.getTargets');
    const swTarget = targetInfos.find((t) => t.type === 'service_worker' && t.url.includes(extensionId));
    assert.ok(swTarget);
    await cdpS8.send('Target.closeTarget', { targetId: swTarget.targetId });
    await waitFor(async () => statuses.includes('stopped'), { label: 'CM7 S8 SW detenido' });
    const beforeS8Sub = judge.submissions.length;
    const beforeS8Cand = bridge.state.candidates.length;
    await cm7S8.page.getByRole('button', { name: 'Enviar' }).click();
    await cm7S8.page.waitForURL('**/submission.php?id=9007199254742722');
    await waitFor(async () => bridge.state.candidates.length > beforeS8Cand, { label: 'CM7 S8 candidato' });
    assert.equal(judge.submissions.length, beforeS8Sub + 1);
    assert.equal(judge.submissions.at(-1).code.replace(/\r\n/g, '\n'), code722);
    assert.equal(bridge.state.candidates.at(-1).change, 'UNCHANGED');
    assert.equal(bridge.state.candidates.at(-1).intentId, 'cm7-s8');
    cdpS8.off('ServiceWorker.workerVersionUpdated', onSw);
    await cdpS8.detach().catch(() => {});
    await cm7S8.page.close();
    console.log(`[${name}] CM7 OK: invalidación en vuelo (FILL_ABORTED), cancelación y S8 real con CM 3.18.1`);

    // CM8: montaje tardío de CodeMirror 3.18.1 tras document_idle debe transicionar UNKNOWN_FORM -> FORM_READY.
    const cm8Page = await context.newPage();
    await cm8Page.route(`${judge.origin}/problem/send.php?id=723`, async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'text/html; charset=utf-8',
        body: `<!doctype html><html lang="es"><head><meta charset="utf-8"><link rel="stylesheet" href="${judge.origin}/cm/codemirror.css"><script src="${judge.origin}/cm/codemirror.js"></script></head><body><main id="host"><p>Cargando editor...</p></main><script>
          setTimeout(() => {
            const host = document.getElementById('host');
            host.innerHTML = '<form id="late-form" method="post" action="/bin/submitproblem.php"><input type="hidden" name="id" value="723"><input type="radio" name="sentCode" id="sentCodeFile" value="sentCodeFile" checked><input type="radio" name="sentCode" id="inlineSentCode" value="inlineSentCode"><select name="language" id="language"><option value="JAVA">Java</option><option value="C">C</option><option value="CPP">C++</option></select><div class="col-lg-10"><textarea name="immediateCode" id="immediateCode"></textarea></div><textarea name="comment" id="comment"></textarea><button type="submit">Enviar</button></form>';
            const ta = document.getElementById('immediateCode');
            CodeMirror.fromTextArea(ta, { lineNumbers: true });
          }, 250);
        </script></body></html>`,
      });
    });
    await cm8Page.goto(`${judge.origin}/problem/send.php?id=723`, { waitUntil: 'domcontentloaded' });
    await waitFor(
      async () => (await findTabEntryByProblem(serviceWorker, '723'))?.pageState === 'FORM_READY',
      { label: 'CM8 transición UNKNOWN_FORM -> FORM_READY tras montaje tardío' },
    );
    await cm8Page.close();
    console.log(`[${name}] CM8 OK: montaje tardío de CodeMirror 3.18.1 detectado`);

    // CM9: abandonar una pestaña DELIVERED sin enviar debe limpiar el estado visual al consultar STATUS.
    const cm9 = await openAndDeliver(724, 'JAVA', 'class Abandoned {}', 'cm9-abandoned');
    assert.equal(cm9.res.ok, true);
    const cm9Entry = await findTabEntryByProblem(serviceWorker, '724');
    assert.equal(cm9Entry?.state, 'DELIVERED');
    await cm9.page.route(`${judge.origin}/other`, async (route) => {
      await route.fulfill({ status: 200, contentType: 'text/html; charset=utf-8', body: '<!doctype html><p>Otra página</p>' });
    });
    await cm9.page.goto(`${judge.origin}/other`, { waitUntil: 'domcontentloaded' });
    const popupCheck = await attachPopupDriver(context, cm9.page, serviceWorker, extensionId);
    const statusAbandoned = await popupCheck.evaluate(
      (tabId) => chrome.runtime.sendMessage({ type: 'STATUS', tabId }),
      cm9Entry.tabId,
    );
    assert.equal(statusAbandoned.activeTab, null);
    await popupCheck.close();
    await cm9.page.close();
    console.log(`[${name}] CM9 OK: DELIVERED abandonado limpiado al consultar STATUS`);

    // CM10 (H-02): contrato de canonicalización CRLF/CR/mixto + preservación estricta de integridad.
    const normalizeEol = (s) => s.replace(/\r\n?/g, '\n');
    const crlfCases = [
      { id: 725, lang: 'JAVA', intent: 'cm10-crlf', code: 'class Main {\r\n    public static void main(String[] args) {\r\n        System.out.println("hola");\r\n    }\r\n}\r\n' },
      { id: 726, lang: 'C', intent: 'cm10-cr', code: 'int main(void) {\r    return 0;\r}\r' },
      { id: 727, lang: 'CPP', intent: 'cm10-mixed', code: '#include <iostream>\r\nint main() {\n    std::cout << "ok";\r    return 0;\r\n}\n' },
      { id: 728, lang: 'JAVA', intent: 'cm10-bom-unicode', code: '\uFEFFclass Hola {\r\n    // áéíóú ñ 🚀\r\n    String s = "fin $";\r\n}\r\n' },
      { id: 729, lang: 'C', intent: 'cm10-tabs-spaces-blank', code: 'int main(void) {\r\n\tint x = 1;  \r\n\r\n\treturn x;\r\n}\r\n' },
      { id: 730, lang: 'CPP', intent: 'cm10-dollar-end', code: 'int main() { return 0; } // $$$' },
      { id: 731, lang: 'JAVA', intent: 'cm10-lf', code: 'class Lf {\n    int x = 1;\n}\n' },
    ];
    for (const tc of crlfCases) {
      const canonical = normalizeEol(tc.code);
      const r = await openAndDeliver(tc.id, tc.lang, tc.code, tc.intent);
      assert.equal(r.res.ok, true, `CM10 ${tc.intent} fill fallo: ${JSON.stringify(r.res)}`);
      assert.equal(await r.page.evaluate(() => window.__cm.getValue()), canonical, `CM10 ${tc.intent} debe cargar versión canónica LF en CM3`);
      const beforeCand = bridge.state.candidates.length;
      const beforeSub = judge.submissions.length;
      await r.page.getByRole('button', { name: 'Enviar' }).click();
      await waitFor(async () => bridge.state.candidates.length > beforeCand, { label: `CM10 ${tc.intent} candidato` });
      assert.equal(judge.submissions.length, beforeSub + 1);
      assert.equal(normalizeEol(judge.submissions.at(-1).code), canonical, `CM10 ${tc.intent} cuerpo HTTP debe preservar contenido canónico`);
      assert.equal(bridge.state.candidates.at(-1).change, 'UNCHANGED', `CM10 ${tc.intent} debe reportar UNCHANGED`);
      await r.page.close();
    }

    // CM10b (H-02): EXECUTE_AUTO_SUBMIT con CRLF, CR solo, mixto y CRLF sin \n final completan 1 POST.
    const autoEolCases = [
      { id: 732, lang: 'JAVA', intent: 'cm10-auto-crlf', code: 'class AutoCrlf {\r\n    public static void main(String[] args) {\r\n        System.out.println("ok");\r\n    }\r\n}\r\n' },
      { id: 732, lang: 'C', intent: 'cm10-auto-cr', code: 'int main(void) {\r    return 0;\r}\r' },
      { id: 732, lang: 'CPP', intent: 'cm10-auto-mixed', code: '#include <iostream>\r\nint main() {\n    return 0;\r}' },
      { id: 732, lang: 'JAVA', intent: 'cm10-auto-crlf-no-nl', code: 'class NoTrail {\r\n    int a = 1;\r\n}' },
    ];
    for (const tc of autoEolCases) {
      const canonical = normalizeEol(tc.code);
      const r = await openAndDeliver(tc.id, tc.lang, tc.code, tc.intent);
      assert.equal(r.res.ok, true, `CM10b ${tc.intent} fill fallo: ${JSON.stringify(r.res)}`);
      assert.equal(await r.page.evaluate(() => window.__cm.getValue()), canonical);
      const beforeAutoSub = judge.submissions.length;
      const autoSubmitRes = await serviceWorker.evaluate(async (payload) => {
        return chrome.tabs.sendMessage(payload.tabId, {
          type: 'EXECUTE_AUTO_SUBMIT',
          intentId: payload.intentId,
          problemId: payload.problemId,
          language: payload.language,
          sha256: payload.sha256,
          pairEpoch: payload.pairEpoch,
          navigationEpoch: payload.navigationEpoch,
          deadlineMs: Date.now() + 5000,
        });
      }, {
        tabId: r.entry.tabId,
        intentId: tc.intent,
        problemId: String(tc.id),
        language: tc.lang,
        sha256: sha256(tc.code),
        pairEpoch: bridge.state.pairEpoch,
        navigationEpoch: r.entry.navigationEpoch ?? 1,
      });
      assert.equal(autoSubmitRes.ok, true, `CM10b ${tc.intent} fallo: ${JSON.stringify(autoSubmitRes)}`);
      assert.equal(autoSubmitRes.submitted, true);
      await waitFor(async () => judge.submissions.length > beforeAutoSub, { label: `CM10b ${tc.intent} POST` });
      assert.equal(normalizeEol(judge.submissions.at(-1).code), canonical);
      await r.page.close();
    }

    // CM10c (H-02): diferencias sustantivas (espacio final, tab, BOM, $) siguen bloqueando EXECUTE_AUTO_SUBMIT (0 POST).
    const baseSubst = '\uFEFFclass Strict {\r\n\tint x = 1; // $  \r\n}\r\n';
    const strictVariants = [
      { id: 733, intent: 'cm10-diff-space', base: baseSubst, mutated: '\uFEFFclass Strict {\n\tint x = 1; // $ \n}\n' },
      { id: 734, intent: 'cm10-diff-bom', base: baseSubst, mutated: 'class Strict {\n\tint x = 1; // $  \n}\n' },
      { id: 733, intent: 'cm10-diff-tab', base: baseSubst, mutated: '\uFEFFclass Strict {\n    int x = 1; // $  \n}\n' },
      { id: 734, intent: 'cm10-diff-dollar', base: 'class Dol {\n\tString s = "$$";\n}\n', mutated: 'class Dol {\n\tString s = "$";\n}\n' },
    ];
    for (const v of strictVariants) {
      const r = await openAndDeliver(v.id, 'JAVA', v.base, v.intent);
      assert.equal(r.res.ok, true);
      await r.page.evaluate((val) => window.__cm.setValue(val), v.mutated);
      const beforeSub = judge.submissions.length;
      const submitRes = await serviceWorker.evaluate(async (payload) => {
        return chrome.tabs.sendMessage(payload.tabId, {
          type: 'EXECUTE_AUTO_SUBMIT',
          intentId: payload.intentId,
          problemId: payload.problemId,
          language: payload.language,
          sha256: payload.sha256,
          pairEpoch: payload.pairEpoch,
          navigationEpoch: payload.navigationEpoch,
          deadlineMs: Date.now() + 5000,
        });
      }, {
        tabId: r.entry.tabId,
        intentId: v.intent,
        problemId: String(v.id),
        language: 'JAVA',
        sha256: sha256(v.base),
        pairEpoch: bridge.state.pairEpoch,
        navigationEpoch: r.entry.navigationEpoch ?? 1,
      });
      assert.equal(submitRes.ok, false, `CM10c ${v.intent} debe rechazar cambio sustantivo`);
      assert.equal(submitRes.reason, 'CODE_DESYNC_ON_SUBMIT');
      assert.equal(judge.submissions.length, beforeSub, `CM10c ${v.intent} no debe enviar POST`);
      await r.page.close();
    }

    // CM10d (H-02 + ADD-MOCK-1): 60 KiB, frontera exacta 65536 B (ASCII y UTF-8 multibyte) y 65537 B rechazado (mock /pending sin code).
    const header60k = 'class Big60k {\r\n';
    const footer60k = '}\r\n';
    const line60k = '// ' + 'a'.repeat(95) + '\r\n';
    const repeat60k = Math.floor((60 * 1024 - Buffer.byteLength(header60k + footer60k, 'utf8')) / Buffer.byteLength(line60k, 'utf8'));
    const code60k = header60k + line60k.repeat(repeat60k) + footer60k;
    assert.ok(Buffer.byteLength(code60k, 'utf8') > 59000 && Buffer.byteLength(code60k, 'utf8') <= 65536);
    const r60k = await openAndDeliver(735, 'JAVA', code60k, 'cm10-60k');
    assert.equal(r60k.res.ok, true, `CM10d 60 KiB fallo: ${JSON.stringify(r60k.res)}`);
    const before60k = judge.submissions.length;
    const submit60k = await serviceWorker.evaluate(async (payload) => {
      return chrome.tabs.sendMessage(payload.tabId, {
        type: 'EXECUTE_AUTO_SUBMIT',
        intentId: payload.intentId,
        problemId: payload.problemId,
        language: payload.language,
        sha256: payload.sha256,
        pairEpoch: payload.pairEpoch,
        navigationEpoch: payload.navigationEpoch,
        deadlineMs: Date.now() + 5000,
      });
    }, {
      tabId: r60k.entry.tabId,
      intentId: 'cm10-60k',
      problemId: '735',
      language: 'JAVA',
      sha256: sha256(code60k),
      pairEpoch: bridge.state.pairEpoch,
      navigationEpoch: r60k.entry.navigationEpoch ?? 1,
    });
    assert.equal(submit60k.ok, true, `CM10d 60 KiB auto-submit fallo: ${JSON.stringify(submit60k)}`);
    await waitFor(async () => judge.submissions.length > before60k, { label: 'CM10d 60 KiB POST' });
    assert.equal(normalizeEol(judge.submissions.at(-1).code), normalizeEol(code60k));
    await r60k.page.close();

    // Exactamente 65536 bytes UTF-8 multibyte ('á' = 2 bytes UTF-8) aceptado E2E vs 65537 bytes rechazado con error exacto.
    const code64kUtf8 = 'á'.repeat(32768);
    assert.equal(Buffer.byteLength(code64kUtf8, 'utf8'), 65536);
    const r64k = await openAndDeliver(736, 'JAVA', code64kUtf8, 'cm10-64k-utf8-exact');
    assert.equal(r64k.res.ok, true, `CM10d 65536 B UTF-8 debe aceptarse: ${JSON.stringify(r64k.res)}`);
    const before64k = judge.submissions.length;
    const submit64k = await serviceWorker.evaluate(async (payload) => {
      return chrome.tabs.sendMessage(payload.tabId, {
        type: 'EXECUTE_AUTO_SUBMIT',
        intentId: payload.intentId,
        problemId: payload.problemId,
        language: payload.language,
        sha256: payload.sha256,
        pairEpoch: payload.pairEpoch,
        navigationEpoch: payload.navigationEpoch,
        deadlineMs: Date.now() + 5000,
      });
    }, {
      tabId: r64k.entry.tabId,
      intentId: 'cm10-64k-utf8-exact',
      problemId: '736',
      language: 'JAVA',
      sha256: sha256(code64kUtf8),
      pairEpoch: bridge.state.pairEpoch,
      navigationEpoch: r64k.entry.navigationEpoch ?? 1,
    });
    assert.equal(submit64k.ok, true, `CM10d 65536 B UTF-8 auto-submit fallo: ${JSON.stringify(submit64k)}`);
    await waitFor(async () => judge.submissions.length > before64k, { label: 'CM10d 65536 B UTF-8 POST' });
    assert.equal(normalizeEol(judge.submissions.at(-1).code), code64kUtf8);
    await r64k.page.close();

    const code64kTooBig = 'á'.repeat(32768) + 'a';
    assert.equal(Buffer.byteLength(code64kTooBig, 'utf8'), 65537);
    const rTooBig = await openAndDeliver(736, 'JAVA', code64kTooBig, 'cm10-64k-utf8-plus1');
    assert.equal(rTooBig.res.ok, false, 'CM10d 65537 B UTF-8 debe rechazarse');
    assert.equal(rTooBig.res.error, 'INVALID_CLAIMED_INTENT');
    await rTooBig.page.close();

    // Tampered SHA-256, hash normalizado contra CRLF crudo y navigationEpoch obsoleto deben rechazarse.
    const rTamper = await context.newPage();
    await rTamper.goto(`${judge.origin}/problem/send.php?id=736`, { waitUntil: 'load' });
    const tamperEntry = await waitForFormClassification(serviceWorker, 736);
    const rawCrlfForHash = 'class Tampered {}\r\n';
    for (const badHashCase of [
      { label: 'zero-sha', sha: '0'.repeat(64), expectedReason: 'DIGEST_MISMATCH', navEpoch: tamperEntry.navigationEpoch ?? 1 },
      { label: 'normalized-sha-with-raw-crlf', sha: sha256(normalizeEol(rawCrlfForHash)), expectedReason: 'DIGEST_MISMATCH', navEpoch: tamperEntry.navigationEpoch ?? 1 },
      { label: 'stale-nav-epoch', sha: sha256(rawCrlfForHash), expectedReason: 'NAVIGATION_EPOCH_MISMATCH', navEpoch: (tamperEntry.navigationEpoch ?? 1) + 99 },
    ]) {
      const tamperRes = await serviceWorker.evaluate(async (payload) => {
        return chrome.tabs.sendMessage(payload.tabId, {
          type: 'FILL_INTENT',
          intentId: `cm10-bad-${payload.label}`,
          problemId: '736',
          language: 'JAVA',
          sourceCode: payload.sourceCode,
          sha256: payload.sha,
          pairEpoch: payload.pairEpoch,
          navigationEpoch: payload.navEpoch,
        });
      }, {
        tabId: tamperEntry.tabId,
        label: badHashCase.label,
        sourceCode: rawCrlfForHash,
        sha: badHashCase.sha,
        pairEpoch: bridge.state.pairEpoch,
        navEpoch: badHashCase.navEpoch,
      });
      assert.equal(tamperRes.ok, false, `CM10 ${badHashCase.label} debe rechazarse`);
      assert.equal(tamperRes.reason, badHashCase.expectedReason, `CM10 ${badHashCase.label} razón esperada`);
    }
    await rTamper.close();
    console.log(`[${name}] CM10 OK: canonicalización CRLF/CR/mixto, BOM/Unicode/tabs/$, auto-submit 60 KiB, frontera 64 KiB UTF-8, hash crudo vs normalizado y epoch`);

    // CM11 (H-16 + R1): modal de login/CAPTCHA oculto por ancestros -> FORM_READY; visible -> LOGIN_REQUIRED/CHALLENGE_DETECTED; 2 botones submit -> hasUniqueSubmitControl=false.
    const hiddenModalPage = await context.newPage();
    await hiddenModalPage.route(`${judge.origin}/problem/send.php?id=737`, async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'text/html; charset=utf-8',
        body: renderRealSendPage({ id: 737 }).replace(
          '</body>',
          '<div style="display:none"><form action="/login.php"><input type="password" name="pwd"></form></div>'
          + '<div style="visibility:hidden"><div class="g-recaptcha" data-sitekey="x"></div></div>'
          + '<div style="opacity:0"><div class="g-recaptcha" data-sitekey="op"></div></div>'
          + '<div hidden><iframe src="https://www.google.com/recaptcha/api2/anchor"></iframe></div></body>',
        ),
      });
    });
    await hiddenModalPage.goto(`${judge.origin}/problem/send.php?id=737`, { waitUntil: 'load' });
    const hiddenEntry = await waitForFormClassification(serviceWorker, 737);
    assert.equal(hiddenEntry.pageState, 'FORM_READY', 'H-16: modales ocultos por ancestros no deben disparar LOGIN_REQUIRED/CHALLENGE');
    await hiddenModalPage.close();

    const visLoginPage = await context.newPage();
    await visLoginPage.route(`${judge.origin}/problem/send.php?id=738`, async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'text/html; charset=utf-8',
        body: renderRealSendPage({ id: 738 }).replace(
          '</body>',
          '<div><form action="/login.php"><input type="password" name="pwd"></form></div></body>',
        ),
      });
    });
    await visLoginPage.goto(`${judge.origin}/problem/send.php?id=738`, { waitUntil: 'load' });
    await waitFor(async () => (await findTabEntryByProblem(serviceWorker, '738'))?.pageState === 'LOGIN_REQUIRED', { label: 'H-16 login visible' });
    await visLoginPage.close();

    const twoBtnPage = await context.newPage();
    await twoBtnPage.route(`${judge.origin}/problem/send.php?id=739`, async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'text/html; charset=utf-8',
        body: renderRealSendPage({ id: 739 }).replace(
          '<button id="submit-btn" type="submit">Enviar</button>',
          '<button id="submit-btn" type="submit">Enviar 1</button><button id="submit-btn-2" type="submit">Enviar 2</button>',
        ),
      });
    });
    await twoBtnPage.goto(`${judge.origin}/problem/send.php?id=739`, { waitUntil: 'load' });
    const twoBtnEntry = await waitForFormClassification(serviceWorker, 739);
    const twoBtnCode = 'class TwoBtn {}\n';
    const twoBtnFill = await serviceWorker.evaluate(async (payload) => {
      return chrome.tabs.sendMessage(payload.tabId, {
        type: 'FILL_INTENT',
        intentId: 'cm11-two-btn',
        problemId: '739',
        language: 'JAVA',
        sourceCode: payload.code,
        sha256: payload.sha,
        pairEpoch: payload.pairEpoch,
        navigationEpoch: payload.navEpoch,
      });
    }, {
      tabId: twoBtnEntry.tabId,
      code: twoBtnCode,
      sha: sha256(twoBtnCode),
      pairEpoch: bridge.state.pairEpoch,
      navEpoch: twoBtnEntry.navigationEpoch ?? 1,
    });
    assert.equal(twoBtnFill.ok, true);
    assert.equal(await twoBtnPage.evaluate(() => window.__cm.getValue()), twoBtnCode);
    assert.equal(twoBtnFill.hasUniqueSubmitControl, false, 'R1: 2 botones submit deben reportar hasUniqueSubmitControl=false');
    assert.equal(twoBtnFill.submitControlReason, 'AMBIGUOUS_SUBMIT_CONTROL');
    await twoBtnPage.close();
    console.log(`[${name}] CM11 OK: H-16 (ancestros ocultos vs visibles) y R1 (hasUniqueSubmitControl pre-auth)`);

    // CM12 (RES-05): reemplazo con cabecera común (>16 chars) y tab/espacios, asegurando absorción multilínea.
    const cm12Old = 'import java.util.*;\nclass Main {\n\tint oldVal = 1;\n}\n';
    const cm12New = 'import java.util.*;\nclass Main {\n\tint replacedVal = 2;\n}\n';
    const cm12Page = await context.newPage();
    await cm12Page.goto(`${judge.origin}/problem/send.php?id=740`, { waitUntil: 'load' });
    const cm12Entry = await waitForFormClassification(serviceWorker, 740);
    await cm12Page.evaluate((prev) => {
      document.getElementById('inlineSentCode').click();
      window.__cm.setValue(prev);
      window.__cm.save();
    }, cm12Old);
    const cm12Fill = await serviceWorker.evaluate(async (payload) => {
      return chrome.tabs.sendMessage(payload.tabId, {
        type: 'FILL_INTENT',
        intentId: 'cm12-shared-header',
        problemId: '740',
        language: 'JAVA',
        sourceCode: payload.code,
        sha256: payload.sha,
        pairEpoch: payload.pairEpoch,
        navigationEpoch: payload.navEpoch,
      });
    }, {
      tabId: cm12Entry.tabId,
      code: cm12New,
      sha: sha256(cm12New),
      pairEpoch: bridge.state.pairEpoch,
      navEpoch: cm12Entry.navigationEpoch ?? 1,
    });
    assert.equal(cm12Fill.ok, true, `CM12 fill fallo: ${JSON.stringify(cm12Fill)}`);
    assert.equal(await cm12Page.evaluate(() => window.__cm.getValue()), cm12New);
    const cm12Dom = await cm12Page.evaluate(() => (document.querySelector('.CodeMirror-code')?.textContent || ''));
    assert.ok(cm12Dom.includes('replacedVal = 2'), 'CM12: DOM visible de CodeMirror debe reflejar la línea reemplazada');
    const cm12Auto = await serviceWorker.evaluate(async (payload) => {
      return chrome.tabs.sendMessage(payload.tabId, {
        type: 'EXECUTE_AUTO_SUBMIT',
        intentId: 'cm12-shared-header',
        problemId: '740',
        language: 'JAVA',
        sha256: payload.sha,
        pairEpoch: payload.pairEpoch,
        navigationEpoch: payload.navEpoch,
        deadlineMs: Date.now() + 5000,
      });
    }, {
      tabId: cm12Entry.tabId,
      sha: sha256(cm12New),
      pairEpoch: bridge.state.pairEpoch,
      navEpoch: cm12Entry.navigationEpoch ?? 1,
    });
    assert.equal(cm12Auto.ok, true, `CM12 auto-submit fallo: ${JSON.stringify(cm12Auto)}`);
    await cm12Page.close();
    console.log(`[${name}] CM12 OK: RES-05 absorción multilínea con cabecera compartida`);
  } finally {
    await context?.close().catch(() => {});
    await bridge.close();
    await judge.close();
    fs.rmSync(extDir, { recursive: true, force: true });
    fs.rmSync(userDataDir, { recursive: true, force: true });
  }
}

async function main() {
  const chromiumOnly = process.argv.includes('--chromium-only');
  const requireBrave = process.env.ALGORA_REQUIRE_BRAVE === '1';
  const braveCandidates = [
    process.env.ALGORA_BRAVE_PATH,
    '/usr/bin/brave-browser',
    '/usr/bin/brave',
  ].filter(Boolean);
  const bravePath = braveCandidates.find((p) => fs.existsSync(p));
  const executed = [];

  await runSuiteForBrowser({ name: 'Playwright Chromium', executablePath: undefined });
  executed.push('Playwright Chromium');

  if (!chromiumOnly) {
    if (bravePath) {
      await runSuiteForBrowser({ name: 'Brave Browser', executablePath: bravePath });
      executed.push(`Brave Browser (${bravePath})`);
    } else if (requireBrave) {
      throw new Error('ALGORA_REQUIRE_BRAVE=1 y no se encontró Brave Browser.');
    }
  }

  console.log(`[CM3 SUMMARY] executed=${executed.join(', ')}`);
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
