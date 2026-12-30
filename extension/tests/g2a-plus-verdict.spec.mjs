import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import http from 'node:http';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const EXTENSION_DIR = path.resolve(__dirname, '..');
const REPO_ROOT = path.resolve(EXTENSION_DIR, '..');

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
      // Siguiente candidato
    }
  }
  throw new Error('No se encontró Playwright. Define ALGORA_PLAYWRIGHT_PATH o instala frontend.');
}

const require = createRequire(import.meta.url);
const { chromium } = require(resolvePlaywrightPath());

function getFreePort() {
  return new Promise((resolve, reject) => {
    const srv = net.createServer();
    srv.unref();
    srv.on('error', reject);
    srv.listen(0, '127.0.0.1', () => {
      const { port } = srv.address();
      srv.close((err) => (err ? reject(err) : resolve(port)));
    });
  });
}

function findBackendJar() {
  if (process.env.ALGORA_CI_JAR && fs.existsSync(process.env.ALGORA_CI_JAR)) {
    return process.env.ALGORA_CI_JAR;
  }
  const targetDir = path.join(REPO_ROOT, 'backend', 'target');
  const candidates = fs.existsSync(targetDir)
    ? fs.readdirSync(targetDir).filter((f) => /^retolab-.*\.jar$/.test(f) && !f.endsWith('.original'))
    : [];
  if (candidates.length === 0) {
    throw new Error('No se encontró backend/target/retolab-*.jar.');
  }
  return path.join(targetDir, candidates[0]);
}

function createDeterministicExtensionKey() {
  const { publicKey } = crypto.generateKeyPairSync('rsa', { modulusLength: 2048 });
  const spkiDer = publicKey.export({ type: 'spki', format: 'der' });
  const digest = crypto.createHash('sha256').update(spkiDer).digest('hex').slice(0, 32);
  const alphabet = 'abcdefghijklmnop';
  const extensionId = [...digest].map((ch) => alphabet[parseInt(ch, 16)]).join('');
  return { keyBase64: spkiDer.toString('base64'), extensionId };
}

function createLabExtensionCopy(bridgeOrigin, judgeOrigin, keyBase64) {
  const tempRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'algora-g2a-plus-ext-'));
  fs.cpSync(EXTENSION_DIR, tempRoot, {
    recursive: true,
    filter: (src) => !src.includes(`${path.sep}tests`),
  });
  const manifestPath = path.join(tempRoot, 'manifest.json');
  const manifest = JSON.parse(fs.readFileSync(manifestPath, 'utf8'));
  manifest.key = keyBase64;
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

function startJudgeFixture() {
  let nextRemoteId = 9007199254742001n;
  let wsHits = 0;
  let submissionMode = 'pending_then_ac';
  const server = http.createServer((req, res) => {
    const url = new URL(req.url, 'http://127.0.0.1');
    if (url.pathname.startsWith('/ws/')) {
      wsHits += 1;
      res.writeHead(500);
      res.end('WS_FORBIDDEN');
      return;
    }
    if (req.method === 'POST' && url.pathname === '/problem/submit') {
      const remoteId = (nextRemoteId++).toString();
      res.writeHead(303, { Location: `/problem/submission.php?id=${remoteId}` });
      res.end();
      return;
    }
    if (url.pathname === '/problem/send.php') {
      const id = url.searchParams.get('id') || '116';
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
      res.end(`<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Enviar ${id}</title></head>
        <body>
          <form id="send-form" action="/problem/submit" method="POST">
            <input type="hidden" name="problemId" value="${id}">
            <select id="lang" name="language">
              <option value="C">C</option>
              <option value="CPP">C++</option>
              <option value="JAVA">Java</option>
            </select>
            <textarea id="code" name="code"></textarea>
            <button id="submit-btn" type="submit">Enviar</button>
          </form>
        </body></html>`);
      return;
    }
    if (url.pathname === '/problem/submission.php') {
      const id = url.searchParams.get('id') || '1';
      let bodyHtml = '';
      if (submissionMode === 'ambiguous') {
        bodyHtml = `
          <table><tr><th>Veredicto</th><td>AC</td></tr><tr><th>Resultado</th><td>WA</td></tr></table>
        `;
      } else if (submissionMode === 'id_mismatch') {
        bodyHtml = `
          <div data-submission-id="777777"><table><tr><th>Veredicto</th><td>AC</td></tr></table></div>
        `;
      } else if (submissionMode === 'ce') {
        bodyHtml = `
          <table><tr><th>Veredicto</th><td id="verdict">En cola</td></tr></table>
          <pre id="compiler-error">ERROR_CE_PRIVADO_NO_LEER_${id}</pre>
          <div class="source-code">AC WA</div>
        `;
      } else if (submissionMode === 'excluded_symmetric') {
        bodyHtml = `
          <div data-submission-id="${id}">
            <div id="compiler-output"><span data-verdict="AC">AC</span></div>
            <div id="compilation-details"><span class="submission-verdict">AC</span></div>
            <div id="private-info"><span id="verdict">AC</span></div>
            <div class="error-box"><span data-verdict="AC">AC</span></div>
            <div class="private-note"><span class="verdict-badge">AC</span></div>
            <div id="source-view"><span data-verdict="AC">AC</span></div>
            <div id="code-container"><span data-verdict="AC">AC</span></div>
            <div id="user-comment"><span data-verdict="AC">AC</span></div>
            <div class="error-box"><div class="form-group"><label class="col-md-3 control-label">Veredicto</label><div class="col-md-9"><p class="form-control-static">Accepted (AC)</p></div></div></div>
          </div>
        `;
      } else if (submissionMode === 'bootstrap_real_direct') {
        bodyHtml = `
          <div id="content"><div class="row"><div class="col-md-10"><div class="form-horizontal">
            <div class="form-group"><label class="col-md-3 control-label">Veredicto</label><div class="col-md-9"><p class="form-control-static">Accepted (AC)</p></div></div>
            <div class="form-group"><label class="col-md-3 control-label">Tiempo</label><div class="col-md-9"><p class="form-control-static">0.106 segs.</p></div></div>
          </div></div></div></div>
        `;
      } else if (submissionMode === 'bootstrap_real_pending') {
        bodyHtml = `
          <div id="content"><div class="row"><div class="col-md-10"><div class="form-horizontal">
            <div class="form-group"><label class="col-md-3 control-label">Veredicto</label><div class="col-md-9"><p id="bs-verdict" class="form-control-static">In Queue (IQ)</p></div></div>
            <div class="form-group"><label class="col-md-3 control-label">Tiempo</label><div class="col-md-9"><p class="form-control-static">0.106 segs.</p></div></div>
          </div></div></div></div>
        `;
      } else if (submissionMode === 'bootstrap_ambiguous') {
        bodyHtml = `
          <div id="content"><div class="row"><div class="col-md-10"><div class="form-horizontal">
            <div class="form-group"><label class="col-md-3 control-label">Veredicto</label><div class="col-md-9"><p class="form-control-static">Accepted (AC)</p></div></div>
            <div class="form-group"><label class="col-md-3 control-label">Resultado</label><div class="col-md-9"><p class="form-control-static">Wrong Answer (WA)</p></div></div>
          </div></div></div></div>
        `;
      } else if (submissionMode === 'bootstrap_clobbered_form') {
        bodyHtml = `
          <form class="form-group">
            <input name="closest">
            <label class="col-md-3 control-label">Veredicto</label>
            <div class="col-md-9"><p class="form-control-static">Accepted (AC)</p></div>
          </form>
        `;
      } else if (submissionMode === 'bootstrap_multi_static') {
        bodyHtml = `
          <div id="content"><div class="row"><div class="col-md-10"><div class="form-horizontal">
            <div class="form-group"><label class="col-md-3 control-label">Veredicto</label><div class="col-md-9"><p class="form-control-static">Accepted (AC)</p><p class="form-control-static">Accepted (AC)</p></div></div>
          </div></div></div></div>
        `;
      } else if (submissionMode.startsWith('bs_code_')) {
        const label = decodeURIComponent(submissionMode.slice('bs_code_'.length));
        bodyHtml = `
          <div id="content"><div class="row"><div class="col-md-10"><div class="form-horizontal">
            <div class="form-group"><label class="col-md-3 control-label">Veredicto</label><div class="col-md-9"><p class="form-control-static">${label}</p></div></div>
          </div></div></div></div>
          <pre>Accepted (AC)</pre>
          <code>Accepted (AC)</code>
          <div class="CodeMirror">Accepted (AC)</div>
          <textarea>Accepted (AC)</textarea>
          <div class="error-box">Accepted (AC)</div>
          <div id="compiler-info">Accepted (AC)</div>
          <div class="user-comment">Accepted (AC)</div>
          <div class="private-note">Accepted (AC)</div>
        `;
      } else {
        bodyHtml = `
          <div data-submission-id="${id}">
            <table><tr><th>Veredicto</th><td id="verdict">In Queue</td></tr></table>
            <pre class="source-code">WA CE</pre>
            <div class="compiler-error">Error de compilación falso</div>
          </div>
        `;
      }
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
      res.end(`<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Envío ${id}</title></head>
        <body><h1>Envío ${id}</h1>${bodyHtml}</body></html>`);
      return;
    }
    res.writeHead(404);
    res.end('not found');
  });

  return new Promise((resolve) => {
    server.listen(0, '127.0.0.1', () => {
      const { port } = server.address();
      resolve({
        origin: `http://127.0.0.1:${port}`,
        getWsHits: () => wsHits,
        setMode: (m) => { submissionMode = m; },
        close: () => new Promise((done) => server.close(done)),
      });
    });
  });
}

async function waitFor(fn, { timeoutMs = 10000, intervalMs = 100, label = 'condition' } = {}) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (await fn()) return;
    await new Promise((r) => setTimeout(r, intervalMs));
  }
  assert.fail(`Timeout esperando ${label}`);
}

function writeSyntheticG1Manifest(dir, extensionId, includeVerdictScope) {
  const today = new Date().toISOString().slice(0, 10);
  const until = new Date(Date.now() + 30 * 86400_000).toISOString().slice(0, 10);
  const scopes = includeVerdictScope
    ? ['form_autofill', 'passive_submission_id', 'local_private_storage', 'direct_ce_only', 'passive_submission_verdict']
    : ['form_autofill', 'passive_submission_id', 'local_private_storage', 'direct_ce_only'];
  const filePath = path.join(dir, 'g1-auth-fixture.json');
  fs.writeFileSync(filePath, JSON.stringify({
    schemaVersion: 1,
    gate: 'G1',
    status: 'ACTIVE',
    revoked: false,
    revokedAt: null,
    mode: 'G2_A_EXPERIMENTAL',
    operator: 'aceptaelreto.com',
    provenance: 'https://aceptaelreto.com/doc/contact.php',
    receivedDate: today,
    validUntil: until,
    manualSubmitOnly: true,
    lookupAllowed: false,
    scopes,
    browsers: ['chrome', 'chromium', 'brave'],
    languages: ['JAVA', 'C', 'CPP'],
    allowedExtensionIds: [extensionId],
  }, null, 2));
  return filePath;
}

async function apiJson(base, urlPath, { method = 'GET', body, headers = {} } = {}) {
  const res = await fetch(`${base}${urlPath}`, {
    method,
    headers: { 'Content-Type': 'application/json', ...headers },
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });
  const text = await res.text();
  return { status: res.status, data: text ? JSON.parse(text) : null };
}

async function attachPopupDriver(context, anchorPage, serviceWorker, extensionId) {
  await anchorPage.bringToFront();
  await serviceWorker.evaluate(async () => { await chrome.action.openPopup(); });
  const popupUrl = `chrome-extension://${extensionId}/popup.html`;
  const cdp = await context.newCDPSession(anchorPage);
  let targetId = null;
  await waitFor(async () => {
    const { targetInfos } = await cdp.send('Target.getTargets');
    const found = targetInfos.find((t) => t.type === 'page' && t.url === popupUrl);
    if (found) { targetId = found.targetId; return true; }
    return false;
  }, { label: 'popup MV3' });
  const { sessionId } = await cdp.send('Target.attachToTarget', { targetId, flatten: false });
  let nextId = 1;
  const pending = new Map();
  const onMsg = (ev) => {
    if (ev.sessionId !== sessionId) return;
    const p = JSON.parse(ev.message);
    if (p.id && pending.has(p.id)) {
      const { resolve, reject } = pending.get(p.id);
      pending.delete(p.id);
      if (p.error) reject(new Error(p.error.message || 'CDP error'));
      else resolve(p.result);
    }
  };
  cdp.on('Target.receivedMessageFromTarget', onMsg);
  return {
    async eval(fn, arg) {
      const id = nextId++;
      const expr = arg === undefined ? `(${fn.toString()})()` : `(${fn.toString()})(${JSON.stringify(arg)})`;
      const prom = new Promise((resolve, reject) => pending.set(id, { resolve, reject }));
      await cdp.send('Target.sendMessageToTarget', {
        sessionId,
        message: JSON.stringify({ id, method: 'Runtime.evaluate', params: { expression: expr, awaitPromise: true, returnByValue: true } }),
      });
      const r = await prom;
      if (r.exceptionDetails) throw new Error(r.exceptionDetails.text || 'Eval error');
      return r.result?.value;
    },
    async close() {
      cdp.off('Target.receivedMessageFromTarget', onMsg);
      await cdp.detach().catch(() => {});
    },
  };
}

async function runSuite({ verdictObserveFlag, includeScope, label, expectVerdictObserved }) {
  const jar = findBackendJar();
  const dbName = `algora-g2ap-${crypto.randomBytes(4).toString('hex')}`;
  const dbPort = await getFreePort();
  const apiPort = await getFreePort();
  const apiBase = `http://127.0.0.1:${apiPort}/api/v1`;
  const bridgeOrigin = `http://127.0.0.1:${apiPort}`;
  const g1Dir = fs.mkdtempSync(path.join(os.tmpdir(), 'algora-g2ap-g1-'));
  const judge = await startJudgeFixture();
  const { keyBase64, extensionId } = createDeterministicExtensionKey();
  const extDir = createLabExtensionCopy(bridgeOrigin, judge.origin, keyBase64);
  const g1File = writeSyntheticG1Manifest(g1Dir, extensionId, includeScope);
  const profileDir = fs.mkdtempSync(path.join(os.tmpdir(), 'algora-g2ap-prof-'));
  let proc = null;
  let context = null;

  try {
    execFileSync('docker', [
      'run', '-d', '--rm', '--name', dbName,
      '-e', 'POSTGRES_DB=algora', '-e', 'POSTGRES_USER=algora', '-e', 'POSTGRES_PASSWORD=algora',
      '-p', `127.0.0.1:${dbPort}:5432`, 'postgres:17-alpine',
    ], { stdio: 'ignore' });
    await waitFor(() => {
      try { execFileSync('docker', ['exec', dbName, 'pg_isready', '-U', 'algora', '-d', 'algora'], { stdio: 'ignore' }); return true; }
      catch { return false; }
    }, { timeoutMs: 30000, label: 'pg_isready' });

    const logs = [];
    proc = spawn('java', [
      '-jar', jar,
      `--server.address=127.0.0.1`,
      `--server.port=${apiPort}`,
      '--retolab.judge.lookup-enabled=false',
      '--retolab.judge.receipt.enabled=false',
      '--retolab.judge.bridge-enabled=true',
      `--retolab.judge.bridge-extension-ids=${extensionId}`,
      `--retolab.judge.bridge-g1-auth-file=${g1File}`,
      `--retolab.judge.bridge-verdict-observe-enabled=${verdictObserveFlag}`,
    ], {
      env: {
        ...process.env,
        RETOLAB_JDBC_URL: `jdbc:postgresql://127.0.0.1:${dbPort}/algora`,
        RETOLAB_DB_USER: 'algora',
        RETOLAB_DB_PASSWORD: 'algora',
        RETOLAB_API_PORT: String(apiPort),
        RETOLAB_LOAD_SAMPLES: 'false',
        RETOLAB_WEB_ORIGIN: 'http://127.0.0.1:5173',
        RETOLAB_AI_URL: 'http://127.0.0.1:1',
        RETOLAB_AI_KEY: '',
        RETOLAB_AI_MODEL: '',
        RETOLAB_RUNNER_PORT: '18742',
        RETOLAB_RUNNER_TOKEN: 'fixture-no-runner',
      },
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    proc.stdout.on('data', (c) => logs.push(c.toString('utf8')));
    proc.stderr.on('data', (c) => logs.push(c.toString('utf8')));

    await waitFor(async () => {
      if (proc.exitCode !== null) {
        throw new Error(`Spring Boot terminó (${proc.exitCode}):\n${logs.join('').slice(-2000)}`);
      }
      try { return (await apiJson(apiBase, '/services')).status === 200; }
      catch { return false; }
    }, { timeoutMs: 45000, label: 'Spring Boot /services' });

    const svcs = (await apiJson(apiBase, '/services')).data;
    assert.equal(svcs.judge.lookup, false);
    assert.equal(svcs.judge.receipt, false);
    assert.equal(svcs.judge.assist, true);
    assert.equal(svcs.judge.verdictObserve, expectVerdictObserved);

    const fp = crypto.createHash('sha256').update('p116-fixture').digest('hex');
    execFileSync('docker', [
      'exec', dbName, 'psql', '-v', 'ON_ERROR_STOP=1', '-U', 'algora', '-d', 'algora',
      '-c', `INSERT INTO problem(id,title,personal_only,reviewed_source,pedagogy) VALUES (116,'Hola',false,'${fp}','{"level":1,"concepts":["Bucles"]}'::jsonb) ON CONFLICT (id) DO NOTHING;`,
      '-c', `INSERT INTO problem_source(problem_id,fingerprint,current,metadata) VALUES (116,'${fp}',true,'{}'::jsonb) ON CONFLICT DO NOTHING;`,
    ], { stdio: 'inherit' });

    const ws = (await apiJson(apiBase, '/workspace')).data.generation;
    const wsHdr = { 'X-RetoLab': '1', 'X-RetoLab-Workspace': ws };

    context = await chromium.launchPersistentContext(profileDir, {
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
    let sw = context.serviceWorkers()[0];
    if (!sw) sw = await context.waitForEvent('serviceworker');

    const pairResp = await apiJson(apiBase, '/judge/bridge/pair', {
      method: 'POST', headers: wsHdr, body: { extensionId },
    });
    assert.equal(pairResp.status, 201, `startPairing falló: ${JSON.stringify(pairResp)}`);
    const pairIssue = pairResp.data;
    const seedPage = await context.newPage();
    await seedPage.goto(`${judge.origin}/problem/send.php?id=116`, { waitUntil: 'domcontentloaded' });
    const initPopup = await attachPopupDriver(context, seedPage, sw, extensionId);
    const pairRes = await initPopup.eval(async (code) => {
      return chrome.runtime.sendMessage({ type: 'PAIR', pairingCode: code });
    }, pairIssue.code);
    assert.equal(pairRes?.ok, true, `PAIR falló: ${JSON.stringify(pairRes)}`);
    await initPopup.close();

    const prepareAndSubmit = async (mode, sourceCode) => {
      judge.setMode(mode);
      const prepResp = await apiJson(apiBase, '/problems/116/judge-submissions', {
        method: 'POST',
        headers: wsHdr,
        body: { clientOperationId: crypto.randomUUID(), code: sourceCode, language: 'JAVA', channel: 'BRIDGE' },
      });
      assert.equal(prepResp.status, 201, `prepare falló: ${JSON.stringify(prepResp)}`);
      const prep = prepResp.data;
      const tab = await context.newPage();
      await tab.goto(`${judge.origin}/problem/send.php?id=116`, { waitUntil: 'domcontentloaded' });
      const popup = await attachPopupDriver(context, tab, sw, extensionId);
      const fetched = await popup.eval(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
      assert.equal(fetched?.ok, true, `FETCH_PENDING falló: ${JSON.stringify(fetched)}`);
      const delivered = await popup.eval(async (intentId) => {
        const [active] = await chrome.tabs.query({ active: true, currentWindow: true });
        return chrome.runtime.sendMessage({
          type: 'DELIVER_INTENT', intentId, tabId: active.id, acknowledgeDisclosure: true,
        });
      }, prep.id);
      assert.equal(delivered?.ok, true, `DELIVER_INTENT falló: ${JSON.stringify(delivered)}`);
      await popup.close();
      await tab.bringToFront();
      await tab.click('#submit-btn');
      await tab.waitForURL('**/problem/submission.php?id=*');
      await waitFor(async () => {
        const cur = (await apiJson(apiBase, `/judge-submissions/${prep.id}`)).data;
        return cur.observedRemoteId !== null;
      }, { label: 'CANDIDATE observado' });
      return { intentId: prep.id, tab };
    };

    if (!expectVerdictObserved) {
      const { intentId, tab } = await prepareAndSubmit('pending_then_ac', 'class Main { /* off */ }\n');
      await tab.evaluate(() => { document.getElementById('verdict').textContent = 'Accepted'; });
      await new Promise((r) => setTimeout(r, 400));
      const cur = (await apiJson(apiBase, `/judge-submissions/${intentId}`)).data;
      assert.equal(cur.remoteVerdictRaw, null);
      assert.equal(cur.remoteVerdict, null);
      assert.equal(cur.remoteEvidence, 'OBSERVED_ID');
      console.log(`[OK] ${label}: G2-A+ desactivado -> 0 veredictos capturados, 0 WS`);
      return;
    }

    // 1) IQ -> AC (con texto señuelo WA/CE en .source-code y .compiler-error)
    const c1 = await prepareAndSubmit('pending_then_ac', 'class Main { /* ac */ }\n');
    await waitFor(async () => (await apiJson(apiBase, `/judge-submissions/${c1.intentId}`)).data.remoteVerdictRaw === 'IQ', { label: 'IQ' });
    await c1.tab.evaluate(() => { document.getElementById('verdict').textContent = 'AC (Aceptado)'; });
    await waitFor(async () => (await apiJson(apiBase, `/judge-submissions/${c1.intentId}`)).data.remoteVerdict === 'AC', { label: 'AC' });
    const acData = (await apiJson(apiBase, `/judge-submissions/${c1.intentId}`)).data;
    assert.equal(acData.remoteEvidence, 'OBSERVED_ID');
    assert.equal(acData.observedPhase, 'PAGE_VERDICT_OBSERVED');
    assert.equal(acData.remoteExecutionMs, null);
    assert.equal(acData.remoteMemoryKib, null);
    assert.equal(acData.remoteRanking, null);

    // 2) IQ -> WA
    const cWa = await prepareAndSubmit('pending_then_ac', 'class Main { /* wa */ }\n');
    await waitFor(async () => (await apiJson(apiBase, `/judge-submissions/${cWa.intentId}`)).data.remoteVerdictRaw === 'IQ', { label: 'IQ wa' });
    await cWa.tab.evaluate(() => { document.getElementById('verdict').textContent = 'Wrong Answer'; });
    await waitFor(async () => (await apiJson(apiBase, `/judge-submissions/${cWa.intentId}`)).data.remoteVerdict === 'WA', { label: 'WA' });
    const waData = (await apiJson(apiBase, `/judge-submissions/${cWa.intentId}`)).data;
    assert.equal(waData.remoteEvidence, 'OBSERVED_ID');
    assert.equal(waData.remoteExecutionMs, null);

    // 3) IQ -> CE (sin leer el bloque privado #compiler-error)
    const c2 = await prepareAndSubmit('ce', 'class Main { /* ce */ }\n');
    await waitFor(async () => (await apiJson(apiBase, `/judge-submissions/${c2.intentId}`)).data.remoteVerdictRaw === 'IQ', { label: 'IQ ce' });
    await c2.tab.evaluate(() => { document.getElementById('verdict').textContent = 'Error de compilación'; });
    await waitFor(async () => (await apiJson(apiBase, `/judge-submissions/${c2.intentId}`)).data.remoteVerdict === 'CE', { label: 'CE' });
    const ceData = (await apiJson(apiBase, `/judge-submissions/${c2.intentId}`)).data;
    assert.equal(ceData.remoteEvidence, 'OBSERVED_ID');
    assert.ok(!JSON.stringify(ceData).includes('ERROR_CE_PRIVADO'));

    // 4) DOM ambiguo (AC y WA simultáneos) -> no envía veredicto
    const c3 = await prepareAndSubmit('ambiguous', 'class Main { /* amb */ }\n');
    await new Promise((r) => setTimeout(r, 400));
    const ambData = (await apiJson(apiBase, `/judge-submissions/${c3.intentId}`)).data;
    assert.equal(ambData.remoteVerdictRaw, null);
    assert.equal(ambData.remoteVerdict, null);

    // 5) Discrepancia data-submission-id -> no envía veredicto
    const c4 = await prepareAndSubmit('id_mismatch', 'class Main { /* mm */ }\n');
    await new Promise((r) => setTimeout(r, 400));
    const mmData = (await apiJson(apiBase, `/judge-submissions/${c4.intentId}`)).data;
    assert.equal(mmData.remoteVerdictRaw, null);

    // 6) Navegación manual no correlacionada -> no envía nada
    judge.setMode('pending_then_ac');
    const manualTab = await context.newPage();
    await manualTab.goto(`${judge.origin}/problem/submission.php?id=99999999`, { waitUntil: 'domcontentloaded' });
    await manualTab.evaluate(() => { document.getElementById('verdict').textContent = 'AC'; });
    await new Promise((r) => setTimeout(r, 300));
    assert.equal(judge.getWsHits(), 0);

    // 7) Revocación (unlink) durante IQ detiene la observación
    const c6 = await prepareAndSubmit('pending_then_ac', 'class Main { /* rev */ }\n');
    await waitFor(async () => (await apiJson(apiBase, `/judge-submissions/${c6.intentId}`)).data.remoteVerdictRaw === 'IQ', { label: 'IQ rev' });
    await apiJson(apiBase, '/judge/bridge/pair', { method: 'DELETE', headers: wsHdr });
    await c6.tab.evaluate(() => { document.getElementById('verdict').textContent = 'WA'; });
    await new Promise((r) => setTimeout(r, 400));
    const revData = (await apiJson(apiBase, `/judge-submissions/${c6.intentId}`)).data;
    assert.equal(revData.remoteVerdictRaw, 'IQ');
    assert.equal(revData.remoteVerdict, null);

    console.log(`[OK] ${label}: IQ->AC, IQ->WA, IQ->CE (sin leer error privado), ambiguo, mismatch, manual, revocación y 0 WS`);
  } finally {
    await context?.close().catch(() => {});
    if (proc) { proc.kill('SIGTERM'); await new Promise((r) => setTimeout(r, 500)); }
    await judge.close().catch(() => {});
    try { execFileSync('docker', ['rm', '-fv', dbName], { stdio: 'ignore' }); } catch {}
    fs.rmSync(extDir, { recursive: true, force: true });
    fs.rmSync(g1Dir, { recursive: true, force: true });
    fs.rmSync(profileDir, { recursive: true, force: true });
  }
}

async function runDomOnly() {
  const judge = await startJudgeFixture();
  const observedEvents = [];
  let seq = 0;
  const mockIntents = new Map();

  const readBody = (req) => new Promise((resolve) => {
    const chunks = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
  });

  const bridgeSrv = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://127.0.0.1');
    const origin = req.headers.origin;
    if (origin && origin.startsWith('chrome-extension://')) {
      res.setHeader('Access-Control-Allow-Origin', origin);
      res.setHeader('Vary', 'Origin');
      res.setHeader('Access-Control-Allow-Headers', 'Authorization, Content-Type, X-RetoLab-Bridge');
      res.setHeader('Access-Control-Allow-Methods', 'POST, OPTIONS');
    }
    if (req.method === 'OPTIONS') { res.writeHead(204); res.end(); return; }
    const raw = await readBody(req);
    const body = raw ? JSON.parse(raw) : {};
    const send = (code, data) => {
      res.writeHead(code, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify(data));
    };
    if (url.pathname === '/api/v1/judge-bridge/pair/complete') {
      return send(200, {
        token: 'tok-dom-only', pairEpoch: 1, verdictObserve: true,
        expiresAt: new Date(Date.now() + 600_000).toISOString(),
        idleExpiresAt: new Date(Date.now() + 300_000).toISOString(),
      });
    }
    if (url.pathname === '/api/v1/judge-bridge/pending') {
      const next = [...mockIntents.values()].find((i) => i.state === 'PREPARED');
      return send(200, next ?? null);
    }
    const claimMatch = /^\/api\/v1\/judge-bridge\/intents\/([^/]+)\/claim$/.exec(url.pathname);
    if (claimMatch) {
      const it = mockIntents.get(claimMatch[1]);
      it.state = 'CLAIMED';
      it.version += 1;
      const code = it.code;
      const sha = crypto.createHash('sha256').update(code, 'utf8').digest('hex');
      return send(200, {
        id: it.id, problemId: 116, revisionId: it.revisionId, language: 'JAVA',
        code, codeBytes: Buffer.byteLength(code, 'utf8'), codeSha256: sha, pairEpoch: 1, version: it.version,
      });
    }
    const obsMatch = /^\/api\/v1\/judge-bridge\/intents\/([^/]+)\/observed$/.exec(url.pathname);
    if (obsMatch) {
      const it = mockIntents.get(obsMatch[1]);
      it.version += 1;
      it.state = body.verdictRaw && body.verdictRaw !== 'IQ' ? 'OBSERVED' : 'CANDIDATE';
      observedEvents.push({ intentId: it.id, ...body });
      return send(200, {
        applied: true, duplicateEvent: false, state: it.state, version: it.version,
        observedRemoteId: body.remoteId, observedChange: body.change, observedPhase: body.phase,
        remoteVerdictRaw: body.verdictRaw ?? null,
        remoteVerdict: body.verdictRaw && body.verdictRaw !== 'IQ' ? body.verdictRaw : null,
      });
    }
    return send(404, { error: 'not_found' });
  });

  await new Promise((r) => bridgeSrv.listen(0, '127.0.0.1', r));
  const bridgeOrigin = `http://127.0.0.1:${bridgeSrv.address().port}`;
  const { keyBase64, extensionId } = createDeterministicExtensionKey();
  const extDir = createLabExtensionCopy(bridgeOrigin, judge.origin, keyBase64);
  const profileDir = fs.mkdtempSync(path.join(os.tmpdir(), 'algora-g2ap-dom-'));
  let context = null;

  try {
    context = await chromium.launchPersistentContext(profileDir, {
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
    let sw = context.serviceWorkers()[0];
    if (!sw) sw = await context.waitForEvent('serviceworker');
    const seed = await context.newPage();
    await seed.goto(`${judge.origin}/problem/send.php?id=116`, { waitUntil: 'domcontentloaded' });
    const initPopup = await attachPopupDriver(context, seed, sw, extensionId);
    const pairRes = await initPopup.eval(async () => chrome.runtime.sendMessage({ type: 'PAIR', pairingCode: 'PAIR-DOM' }));
    assert.equal(pairRes.ok, true);
    await initPopup.close();

    const submitCase = async (mode) => {
      judge.setMode(mode);
      seq += 1;
      const id = `80000000-0000-4000-8000-${String(seq).padStart(12, '0')}`;
      const code = `class Main { /* dom-${seq} */ }\n`;
      mockIntents.set(id, {
        id, problemId: 116, revisionId: `90000000-0000-4000-8000-${String(seq).padStart(12, '0')}`,
        language: 'JAVA', code, codeSha256: crypto.createHash('sha256').update(code, 'utf8').digest('hex'),
        codeBytes: Buffer.byteLength(code, 'utf8'), state: 'PREPARED', version: 1,
        expiresAt: new Date(Date.now() + 600_000).toISOString(),
      });
      const tab = await context.newPage();
      await tab.goto(`${judge.origin}/problem/send.php?id=116`, { waitUntil: 'domcontentloaded' });
      const popup = await attachPopupDriver(context, tab, sw, extensionId);
      await popup.eval(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
      await popup.eval(async (intentId) => {
        const [active] = await chrome.tabs.query({ active: true, currentWindow: true });
        return chrome.runtime.sendMessage({ type: 'DELIVER_INTENT', intentId, tabId: active.id, acknowledgeDisclosure: true });
      }, id);
      await popup.close();
      await tab.bringToFront();
      await tab.click('#submit-btn');
      await tab.waitForURL('**/problem/submission.php?id=*');
      await waitFor(() => observedEvents.some((e) => e.intentId === id && e.phase === 'SUBMISSION_PAGE'), { label: 'SUBMISSION_PAGE' });
      return { id, tab };
    };

    const ac = await submitCase('pending_then_ac');
    await waitFor(() => observedEvents.some((e) => e.intentId === ac.id && e.verdictRaw === 'IQ'), { label: 'dom IQ' });
    await ac.tab.evaluate(() => { document.getElementById('verdict').textContent = 'AC (Aceptado)'; });
    await waitFor(() => observedEvents.some((e) => e.intentId === ac.id && e.verdictRaw === 'AC'), { label: 'dom AC' });

    const ce = await submitCase('ce');
    await waitFor(() => observedEvents.some((e) => e.intentId === ce.id && e.verdictRaw === 'IQ'), { label: 'dom CE IQ' });
    await ce.tab.evaluate(() => { document.getElementById('verdict').textContent = 'Error de compilación'; });
    await waitFor(() => observedEvents.some((e) => e.intentId === ce.id && e.verdictRaw === 'CE'), { label: 'dom CE' });
    assert.ok(!JSON.stringify(observedEvents).includes('ERROR_CE_PRIVADO'));

    const amb = await submitCase('ambiguous');
    await new Promise((r) => setTimeout(r, 400));
    assert.deepEqual(
      observedEvents.filter((e) => e.intentId === amb.id && e.verdictRaw),
      [],
      'DOM ambiguo (AC + WA) no debe enviar veredicto',
    );

    const mm = await submitCase('id_mismatch');
    await new Promise((r) => setTimeout(r, 400));
    assert.deepEqual(
      observedEvents.filter((e) => e.intentId === mm.id && e.verdictRaw),
      [],
      'data-submission-id distinto no debe enviar veredicto',
    );

    const ex = await submitCase('excluded_symmetric');
    await new Promise((r) => setTimeout(r, 400));
    assert.deepEqual(
      observedEvents.filter((e) => e.intentId === ex.id && e.verdictRaw),
      [],
      'nodos excluidos simétricamente por id/class no deben enviar veredicto',
    );

    const bsDirect = await submitCase('bootstrap_real_direct');
    await waitFor(() => observedEvents.some((e) => e.intentId === bsDirect.id && e.verdictRaw === 'AC'), { label: 'bootstrap direct AC' });

    const bsPending = await submitCase('bootstrap_real_pending');
    await waitFor(() => observedEvents.some((e) => e.intentId === bsPending.id && e.verdictRaw === 'IQ'), { label: 'bootstrap pending IQ' });
    await bsPending.tab.evaluate(() => { document.getElementById('bs-verdict').textContent = 'Accepted (AC)'; });
    await waitFor(() => observedEvents.some((e) => e.intentId === bsPending.id && e.verdictRaw === 'AC'), { label: 'bootstrap pending->AC' });

    const bsAmb = await submitCase('bootstrap_ambiguous');
    await new Promise((r) => setTimeout(r, 400));
    assert.deepEqual(
      observedEvents.filter((e) => e.intentId === bsAmb.id && e.verdictRaw),
      [],
      'DOM Bootstrap ambiguo (Accepted (AC) + Wrong Answer (WA)) no debe enviar veredicto',
    );

    // M100 (audit-M84): DOM clobbering <form class="form-group"><input name="closest"> debe ignorarse.
    const bsClobbered = await submitCase('bootstrap_clobbered_form');
    await new Promise((r) => setTimeout(r, 400));
    assert.deepEqual(
      observedEvents.filter((e) => e.intentId === bsClobbered.id && e.verdictRaw),
      [],
      'M100: form con input name=closest (clobbering de element.closest) debe ignorarse',
    );
    await bsClobbered.tab.close();

    // M102 (audit-M86): múltiples .form-control-static en el mismo .form-group deben tratarse como ambiguos.
    const bsMultiStatic = await submitCase('bootstrap_multi_static');
    await new Promise((r) => setTimeout(r, 400));
    assert.deepEqual(
      observedEvents.filter((e) => e.intentId === bsMultiStatic.id && e.verdictRaw),
      [],
      'M102: dos p.form-control-static incluso con igual veredicto deben rechazarse como ambiguos',
    );
    await bsMultiStatic.tab.close();

    // R3: los 11 códigos de veredicto oficiales en Bootstrap 3 (con nodos excluidos contaminados con "Accepted (AC)").
    const allEleven = [
      ['In Queue (IQ)', 'IQ'],
      ['Accepted (AC)', 'AC'],
      ['Presentation Error (PE)', 'PE'],
      ['Wrong Answer (WA)', 'WA'],
      ['Compilation Error (CE)', 'CE'],
      ['Run-Time Error (RTE)', 'RTE'],
      ['Time Limit Exceeded (TL)', 'TL'],
      ['Memory Limit Exceeded (ML)', 'ML'],
      ['Output Limit Exceeded (OL)', 'OL'],
      ['Restricted Function (RF)', 'RF'],
      ['Internal Error (IR)', 'IR'],
    ];
    for (const [label, expectedCode] of allEleven) {
      const c = await submitCase(`bs_code_${encodeURIComponent(label)}`);
      await waitFor(() => observedEvents.some((e) => e.intentId === c.id && e.verdictRaw === expectedCode), { label: `R3 ${expectedCode}` });
      await new Promise((r) => setTimeout(r, 150));
      const emitted = observedEvents.filter((e) => e.intentId === c.id && e.verdictRaw);
      assert.deepEqual(
        emitted.map((e) => e.verdictRaw),
        [expectedCode],
        `R3 ${expectedCode}: no debe emitirse ningún veredicto espurio desde nodos excluidos`,
      );
      const expectedPhase = expectedCode === 'IQ' ? 'PAGE_VERDICT_PENDING' : 'PAGE_VERDICT_OBSERVED';
      assert.equal(emitted[0].phase, expectedPhase, `R3 ${expectedCode}: phase esperada ${expectedPhase}`);
      await c.tab.close();
    }

    // RES-03: validación estricta de claves y respuesta navigationEpoch en PING_DOCUMENT de content_submission.js.
    const pingCase = await submitCase('bootstrap_real_direct');
    const pingTabInfo = await sw.evaluate(async (expectedIntentId) => {
      const all = await chrome.storage.session.get(null);
      const entry = Object.entries(all).find(
        ([k, v]) => k.startsWith('session:tab:') && v && v.intentId === expectedIntentId && Number.isInteger(v.tabId),
      );
      if (!entry) return { ok: false, error: 'NO_SUB_TAB' };
      const tabId = entry[1].tabId;
      const valid = await chrome.tabs.sendMessage(tabId, { type: 'PING_DOCUMENT' }, { frameId: 0 });
      const extra = await chrome.tabs.sendMessage(tabId, { type: 'PING_DOCUMENT', extra: 1 }, { frameId: 0 });
      return { ok: true, valid, extra };
    }, pingCase.id);
    await pingCase.tab.close();
    assert.equal(pingTabInfo.ok, true, 'RES-03: debe localizar pestaña submission.php por session:tab:*');
    assert.deepEqual(pingTabInfo.valid, { ok: true, alive: true, navigationEpoch: 1 }, 'RES-03: PING_DOCUMENT válido debe devolver navigationEpoch');
    assert.deepEqual(pingTabInfo.extra, { ok: false, reason: 'INVALID_PING_KEYS' }, 'RES-03: claves extra deben rechazarse con INVALID_PING_KEYS');

    assert.equal(judge.getWsHits(), 0);
    console.log('[OK] G2-A+ --dom-only: IQ->AC, IQ->CE (sin CE privado), Bootstrap 11/11 códigos (R3), PING_DOCUMENT estricto (RES-03), ambiguo rechazado, mismatch rechazado, exclusión simétrica y 0 WS');
  } finally {
    await context?.close().catch(() => {});
    await new Promise((r) => bridgeSrv.close(r));
    await judge.close().catch(() => {});
    fs.rmSync(extDir, { recursive: true, force: true });
    fs.rmSync(profileDir, { recursive: true, force: true });
  }
}

if (process.argv.includes('--dom-only')) {
  await runDomOnly();
} else {
  await runSuite({ verdictObserveFlag: false, includeScope: true, label: 'flag=false', expectVerdictObserved: false });
  await runSuite({ verdictObserveFlag: true, includeScope: false, label: 'sin-scope-G1', expectVerdictObserved: false });
  await runSuite({ verdictObserveFlag: true, includeScope: true, label: 'G2-A+-activo', expectVerdictObserved: true });
}
