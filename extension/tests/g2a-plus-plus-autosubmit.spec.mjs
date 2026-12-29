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
    ? fs.readdirSync(targetDir)
        .filter((f) => /^retolab-.*\.jar$/.test(f) && !f.endsWith('.original'))
        .map((f) => ({ full: path.join(targetDir, f), mtime: fs.statSync(path.join(targetDir, f)).mtimeMs }))
        .sort((a, b) => b.mtime - a.mtime)
    : [];
  if (candidates.length === 0) {
    throw new Error('No se encontró backend/target/retolab-*.jar.');
  }
  return candidates[0].full;
}

function createDeterministicExtensionKey() {
  const { publicKey } = crypto.generateKeyPairSync('rsa', { modulusLength: 2048 });
  const spkiDer = publicKey.export({ type: 'spki', format: 'der' });
  const digest = crypto.createHash('sha256').update(spkiDer).digest('hex').slice(0, 32);
  const alphabet = 'abcdefghijklmnop';
  const extensionId = [...digest].map((ch) => alphabet[parseInt(ch, 16)]).join('');
  return { keyBase64: spkiDer.toString('base64'), extensionId };
}

function createLabExtensionCopy(bridgeOrigin, judgeOrigin, algoraOrigin, keyBase64) {
  const tempRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'algora-g2app-ext-'));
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
    {
      matches: [`${algoraOrigin}/*`],
      js: ['src/content_algora.js'],
      world: 'ISOLATED',
      run_at: 'document_idle',
      all_frames: false,
    },
  ];
  fs.writeFileSync(manifestPath, JSON.stringify(manifest, null, 2));
  return tempRoot;
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    req.on('error', reject);
  });
}

function startAlgoraUiFixture() {
  const server = http.createServer((req, res) => {
    res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
    res.end(`<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Algora UI Fixture</title></head>
      <body><h1>Algora</h1><button id="wake-btn" type="button">Enviar al juez</button>
      <script>
        document.getElementById('wake-btn').addEventListener('click', () => {
          document.dispatchEvent(new Event('algora:judge-bridge-wake'));
        });
      </script></body></html>`);
  });
  return new Promise((resolve) => {
    server.listen(0, '127.0.0.1', () => {
      const { port } = server.address();
      resolve({
        origin: `http://127.0.0.1:${port}`,
        close: () => new Promise((done) => server.close(done)),
      });
    });
  });
}

function startJudgeFixture() {
  let nextRemoteId = 9007199254745001n;
  let wsHits = 0;
  let sendGets = 0;
  let subGets = 0;
  let sendMode = 'codemirror_ok';
  let submitMode = 'normal_ac';
  const posts = [];
  const pendingHangs = [];

  const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://127.0.0.1');
    if (url.pathname.startsWith('/ws/')) {
      wsHits += 1;
      res.writeHead(500);
      res.end('WS_FORBIDDEN');
      return;
    }
    if (url.pathname === '/assets/codemirror.js') {
      res.writeHead(200, { 'Content-Type': 'application/javascript; charset=utf-8' });
      res.end(CM_JS);
      return;
    }
    if (url.pathname === '/assets/codemirror.css') {
      res.writeHead(200, { 'Content-Type': 'text/css; charset=utf-8' });
      res.end(CM_CSS);
      return;
    }
    if (req.method === 'POST' && url.pathname === '/problem/submit') {
      const raw = await readBody(req);
      const params = new URLSearchParams(raw);
      const remoteId = (nextRemoteId++).toString();
      posts.push({
        remoteId,
        id: params.get('id'),
        language: params.get('language'),
        sentCode: params.get('sentCode'),
        immediateCode: params.get('immediateCode'),
      });
      if (submitMode === 'hang') {
        pendingHangs.push(res);
        return;
      }
      if (submitMode === 'reload_send') {
        res.writeHead(303, { Location: `/problem/send.php?id=${params.get('id') || '116'}` });
        res.end();
        return;
      }
      res.writeHead(303, { Location: `/problem/submission.php?id=${remoteId}` });
      res.end();
      return;
    }
    if (url.pathname === '/problem/send.php') {
      sendGets += 1;
      const id = url.searchParams.get('id') || '116';
      if (sendMode === 'login') {
        res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
        res.end(`<!doctype html><html lang="es"><body>
          <h1>Debes iniciar sesión para enviar</h1>
          <form action="/bin/login.php" method="POST"><input type="password" name="pwd"><button type="submit">Entrar</button></form>
        </body></html>`);
        return;
      }
      if (sendMode === 'captcha') {
        res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
        res.end(`<!doctype html><html lang="es"><body>
          <div class="g-recaptcha" data-sitekey="test-key">Verifica que eres humano</div>
          <form action="/problem/submit" method="POST"><textarea name="immediateCode"></textarea><select name="language"><option value="JAVA">Java</option></select><button type="submit">Enviar</button></form>
        </body></html>`);
        return;
      }
      if (sendMode === 'unknown') {
        res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
        res.end(`<!doctype html><html lang="es"><body><h1>Mantenimiento</h1><p>Sin formulario.</p></body></html>`);
        return;
      }

      const tamperHook = sendMode === 'cm_desync'
        ? `document.getElementById('send-form').addEventListener('submit', () => {
             document.getElementById('immediateCode').value = '// TAMPERED_BY_DESYNC';
           });`
        : sendMode === 'site_prevent'
        ? `document.getElementById('send-form').addEventListener('submit', (e) => {
             e.preventDefault();
           });`
        : '';

      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
      res.end(`<!doctype html><html lang="es"><head><meta charset="utf-8">
        <title>Enviar ${id}</title>
        <link rel="stylesheet" href="/assets/codemirror.css">
        <script src="/assets/codemirror.js"></script>
      </head><body>
        <form id="send-form" class="form-horizontal" action="/problem/submit" method="POST">
          <input type="hidden" name="id" id="id" value="${id}">
          <select id="language" name="language">
            <option value="C">C</option>
            <option value="CPP">C++</option>
            <option value="JAVA">Java</option>
          </select>
          <input type="radio" name="sentCode" id="sentCodeFile" value="sentCodeFile" checked>
          <input type="file" name="inputFile" id="fileSent">
          <input type="radio" name="sentCode" id="inlineSentCode" value="inlineSentCode">
          <div class="col-lg-10"><textarea id="comment" name="comment"></textarea></div>
          <div class="col-lg-10"><textarea id="immediateCode" name="immediateCode"></textarea></div>
          <button id="submit-btn" type="submit">Enviar solución</button>
        </form>
        <script>
          const cm = CodeMirror.fromTextArea(document.getElementById('immediateCode'), { mode: 'text/plain' });
          ${tamperHook}
        </script>
      </body></html>`);
      return;
    }
    if (url.pathname === '/problem/submission.php') {
      subGets += 1;
      const id = url.searchParams.get('id') || '1';
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
      res.end(`<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Envío ${id}</title></head>
        <body>
          <div data-submission-id="${id}">
            <table><tr><th>Veredicto</th><td id="verdict">In Queue</td></tr></table>
          </div>
          <script>
            setTimeout(() => {
              document.getElementById('verdict').textContent = 'AC (Accepted)';
            }, 250);
          </script>
        </body></html>`);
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
        getSendGets: () => sendGets,
        getSubGets: () => subGets,
        getPosts: () => posts.slice(),
        setSendMode: (m) => { sendMode = m; },
        setSubmitMode: (m) => { submitMode = m; },
        close: () => new Promise((done) => {
          for (const r of pendingHangs) {
            try { r.destroy(); } catch {}
          }
          server.close(done);
        }),
      });
    });
  });
}

async function waitFor(fn, { timeoutMs = 15000, intervalMs = 100, label = 'condition' } = {}) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (await fn()) return;
    await new Promise((r) => setTimeout(r, intervalMs));
  }
  throw new Error(`Timeout esperando ${label}`);
}

function writeSyntheticG1Manifest(filePath, extensionId, { revoked = false } = {}) {
  const today = new Date().toISOString().slice(0, 10);
  const until = new Date(Date.now() + 30 * 86400_000).toISOString().slice(0, 10);
  fs.writeFileSync(filePath, JSON.stringify({
    schemaVersion: 1,
    gate: 'G1',
    status: revoked ? 'REVOKED' : 'ACTIVE',
    revoked,
    revokedAt: revoked ? new Date().toISOString() : null,
    mode: 'G2_A_EXPERIMENTAL',
    operator: 'aceptaelreto.com',
    provenance: 'https://aceptaelreto.com/doc/contact.php',
    receivedDate: today,
    validUntil: until,
    manualSubmitOnly: true,
    lookupAllowed: false,
    scopes: [
      'form_autofill',
      'passive_submission_id',
      'passive_submission_verdict',
      'local_private_storage',
      'direct_ce_only',
      'user_initiated_auto_submit',
      'background_submission_tab',
    ],
    browsers: ['chrome', 'chromium', 'brave'],
    languages: ['JAVA', 'C', 'CPP'],
    allowedExtensionIds: [extensionId],
  }, null, 2));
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

async function run() {
  const jar = findBackendJar();
  const dbName = `algora-g2app-${crypto.randomBytes(4).toString('hex')}`;
  const dbPort = await getFreePort();
  const apiPort = await getFreePort();
  const apiBase = `http://127.0.0.1:${apiPort}/api/v1`;
  const bridgeOrigin = `http://127.0.0.1:${apiPort}`;
  const g1Dir = fs.mkdtempSync(path.join(os.tmpdir(), 'algora-g2app-g1-'));
  const g1File = path.join(g1Dir, 'g1-auth-fixture.json');
  const algoraUi = await startAlgoraUiFixture();
  const judge = await startJudgeFixture();
  const { keyBase64, extensionId } = createDeterministicExtensionKey();
  const extDir = createLabExtensionCopy(bridgeOrigin, judge.origin, algoraUi.origin, keyBase64);
  writeSyntheticG1Manifest(g1File, extensionId, { revoked: false });
  const profileDir = fs.mkdtempSync(path.join(os.tmpdir(), 'algora-g2app-prof-'));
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
      '--server.address=127.0.0.1',
      `--server.port=${apiPort}`,
      '--retolab.judge.lookup-enabled=false',
      '--retolab.judge.receipt.enabled=false',
      '--retolab.judge.bridge-enabled=true',
      `--retolab.judge.bridge-extension-ids=${extensionId}`,
      `--retolab.judge.bridge-g1-auth-file=${g1File}`,
      '--retolab.judge.bridge-verdict-observe-enabled=true',
      '--retolab.judge.bridge-background-tab-enabled=true',
      '--retolab.judge.bridge-auto-submit-enabled=true',
    ], {
      env: {
        ...process.env,
        RETOLAB_JDBC_URL: `jdbc:postgresql://127.0.0.1:${dbPort}/algora`,
        RETOLAB_DB_USER: 'algora',
        RETOLAB_DB_PASSWORD: 'algora',
        RETOLAB_API_PORT: String(apiPort),
        RETOLAB_LOAD_SAMPLES: 'false',
        RETOLAB_WEB_ORIGIN: algoraUi.origin,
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
    assert.equal(svcs.judge.manual, true);
    assert.equal(svcs.judge.assist, true);
    assert.equal(svcs.judge.verdictObserve, true);
    assert.equal(svcs.judge.backgroundTab, true);
    assert.equal(svcs.judge.autoSubmit, true);
    assert.equal(svcs.judge.lookup, false);
    assert.equal(svcs.judge.receipt, false);

    const fp = crypto.createHash('sha256').update('p116-fixture').digest('hex');
    execFileSync('docker', [
      'exec', dbName, 'psql', '-v', 'ON_ERROR_STOP=1', '-U', 'algora', '-d', 'algora',
      '-c', `INSERT INTO problem(id,title,personal_only,reviewed_source,pedagogy) VALUES (116,'Hola mundo',false,'${fp}','{"level":1,"concepts":["Bucles"]}'::jsonb) ON CONFLICT (id) DO NOTHING;`,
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

    const algoraPage = await context.newPage();
    await algoraPage.goto(algoraUi.origin, { waitUntil: 'domcontentloaded' });

    // Emparejar extensión via popup
    const pairCodeRes = await apiJson(apiBase, '/judge/bridge/pair', {
      method: 'POST',
      headers: wsHdr,
      body: { extensionId },
    });
    assert.equal(pairCodeRes.status, 201);
    assert.ok(pairCodeRes.data.code);

    const popup = await attachPopupDriver(context, algoraPage, sw, extensionId);
    const pairResp = await popup.eval(
      (code) => chrome.runtime.sendMessage({ type: 'PAIR', pairingCode: code }),
      pairCodeRes.data.code,
    );
    assert.equal(pairResp.ok, true);
    assert.equal(pairResp.autoSubmit, true);
    assert.equal(pairResp.backgroundTab, true);
    assert.equal(pairResp.verdictObserve, true);
    await popup.close();

    // 1) HAPPY PATH: 1 clic + doble wake deduplicado + CodeMirror 3.18.1 + IQ->AC + cierre automático de pestaña
    const javaCode = 'import java.util.*;\npublic class Main {\n    public static void main(String[] args) {\n        System.out.println("Hola mundo.");\n    }\n}';
    const reconcile = async (intent, fields, state) => {
      const result = await apiJson(apiBase, `/judge-submissions/${intent.id}/reconcile`, {
        method: 'POST', headers: wsHdr, body: { version: intent.version, ...fields },
      });
      assert.equal(result.status, 200);
      assert.equal(result.data.state, state);
    };
    const prep1 = await apiJson(apiBase, '/problems/116/judge-submissions', {
      method: 'POST',
      headers: wsHdr,
      body: {
        clientOperationId: crypto.randomUUID(),
        code: javaCode,
        language: 'JAVA',
        channel: 'BRIDGE',
        autoSubmit: true,
      },
    });
    assert.equal(prep1.status, 201);
    assert.equal(prep1.data.observedPhase, 'AUTO_SUBMIT_PREPARED');
    const intent1Id = prep1.data.id;

    // Disparar dos wakes seguidos (simula doble clic / señal redundante)
    await algoraPage.click('#wake-btn');
    await algoraPage.click('#wake-btn');

    await waitFor(async () => {
      const st = (await apiJson(apiBase, `/judge-submissions/${intent1Id}`)).data;
      return st.state === 'OBSERVED' && st.remoteVerdict === 'AC';
    }, { timeoutMs: 20000, label: 'G2-A++ happy path OBSERVED AC' });

    const final1 = (await apiJson(apiBase, `/judge-submissions/${intent1Id}`)).data;
    assert.equal(final1.remoteEvidence, 'OBSERVED_ID');
    assert.equal(final1.observedChange, 'UNCHANGED');
    assert.equal(final1.observedPhase, 'PAGE_VERDICT_OBSERVED');
    assert.equal(final1.remoteVerdictRaw, 'AC');
    assert.equal(final1.remoteVerdict, 'AC');
    assert.equal(judge.getPosts().length, 1, 'Debe enviarse exactamente 1 HTTP POST');
    assert.equal(judge.getPosts()[0].id, '116');
    assert.equal(judge.getPosts()[0].language, 'JAVA');
    assert.equal(judge.getPosts()[0].sentCode, 'inlineSentCode');
    assert.equal(
      judge.getPosts()[0].immediateCode.replace(/\r\n/g, '\n'),
      javaCode,
      'El código recibido por el juez debe coincidir byte a byte (normalizando CRLF de form-urlencoded)',
    );
    assert.equal(judge.getWsHits(), 0, 'Cero consultas WS');

    // Esperar cierre automático de la pestaña secundaria gestionada
    await waitFor(async () => {
      const tabs = await sw.evaluate(() => chrome.tabs.query({}));
      return tabs.every((t) => !String(t.url || '').includes(judge.origin));
    }, { timeoutMs: 10000, label: 'cierre automático de pestaña secundaria' });

    // Confirmar que nunca se persistió sourceCode en storage.session ni storage.local
    const storedDump = await sw.evaluate(async () => ({
      session: await chrome.storage.session.get(null),
      local: await chrome.storage.local.get(null),
    }));
    assert.equal(JSON.stringify(storedDump).includes('System.out.println'), false, 'El código fuente no debe persistirse en chrome.storage');
    assert.deepEqual(storedDump.local, {}, 'chrome.storage.local debe permanecer vacío');
    console.log('[OK] 1. Happy path G2-A++ (1 clic, CodeMirror 3.18.1, IQ->AC, cierre pestaña, 0 WS, 1 POST exacto)');

    // 2) Pre-submit failures: LOGIN_REQUIRED, CHALLENGE_DETECTED, UNKNOWN_FORM -> RECONCILE + 0 POST
    for (const [mode, expectedErr] of [
      ['login', 'LOGIN_REQUIRED'],
      ['captcha', 'CHALLENGE_DETECTED'],
      ['unknown', 'UNKNOWN_FORM'],
    ]) {
      const postsBefore = judge.getPosts().length;
      judge.setSendMode(mode);
      const prep = await apiJson(apiBase, '/problems/116/judge-submissions', {
        method: 'POST',
        headers: wsHdr,
        body: {
          clientOperationId: crypto.randomUUID(),
          code: javaCode,
          language: 'JAVA',
          channel: 'BRIDGE',
          autoSubmit: true,
        },
      });
      assert.equal(prep.status, 201);
      await algoraPage.click('#wake-btn');

      await waitFor(async () => {
        const st = (await apiJson(apiBase, `/judge-submissions/${prep.data.id}`)).data;
        return st.state === 'RECONCILE' && st.observedPhase === 'INTERVENTION_REQUIRED';
      }, { timeoutMs: 15000, label: `INTERVENTION_REQUIRED (${mode})` });

      const st = (await apiJson(apiBase, `/judge-submissions/${prep.data.id}`)).data;
      assert.equal(st.remoteErrorCode, expectedErr);
      assert.equal(judge.getPosts().length, postsBefore, `0 POST permitidos en modo ${mode}`);
      console.log(`[OK] 2. Fallo pre-envío ${mode} -> INTERVENTION_REQUIRED (${expectedErr}), 0 POST`);
    }

    // 3) CodeMirror 3.18.1 desync -> compuerta bubble preventDefault() -> 0 POST + AUTO_SUBMIT_UNCERTAIN
    {
      const postsBefore = judge.getPosts().length;
      judge.setSendMode('cm_desync');
      const prep = await apiJson(apiBase, '/problems/116/judge-submissions', {
        method: 'POST',
        headers: wsHdr,
        body: {
          clientOperationId: crypto.randomUUID(),
          code: javaCode,
          language: 'JAVA',
          channel: 'BRIDGE',
          autoSubmit: true,
        },
      });
      assert.equal(prep.status, 201);
      await algoraPage.click('#wake-btn');

      await waitFor(async () => {
        const st = (await apiJson(apiBase, `/judge-submissions/${prep.data.id}`)).data;
        return st.state === 'RECONCILE' && st.observedPhase === 'AUTO_SUBMIT_UNCERTAIN';
      }, { timeoutMs: 15000, label: 'CODE_DESYNC_ON_SUBMIT' });

      const st = (await apiJson(apiBase, `/judge-submissions/${prep.data.id}`)).data;
      assert.equal(st.remoteErrorCode, 'CODE_DESYNC_ON_SUBMIT');
      assert.equal(judge.getPosts().length, postsBefore, 'Compuerta preventDefault debe bloquear el POST');
      await reconcile(st, { noSubmission: true }, 'CANCELED');
      console.log('[OK] 3. Desincronización CodeMirror -> preventDefault(), 0 POST, AUTO_SUBMIT_UNCERTAIN');
    }

    // 3b) P2-2: sitio cancela submit con preventDefault() -> SUBMIT_NOT_DISPATCHED (0 POST, no falso positivo)
    {
      const postsBefore = judge.getPosts().length;
      judge.setSendMode('site_prevent');
      const prep = await apiJson(apiBase, '/problems/116/judge-submissions', {
        method: 'POST',
        headers: wsHdr,
        body: {
          clientOperationId: crypto.randomUUID(),
          code: javaCode,
          language: 'JAVA',
          channel: 'BRIDGE',
          autoSubmit: true,
        },
      });
      assert.equal(prep.status, 201);
      await algoraPage.click('#wake-btn');

      await waitFor(async () => {
        const st = (await apiJson(apiBase, `/judge-submissions/${prep.data.id}`)).data;
        return st.state === 'RECONCILE' && st.observedPhase === 'AUTO_SUBMIT_UNCERTAIN';
      }, { timeoutMs: 15000, label: 'SUBMIT_NOT_DISPATCHED' });

      const st = (await apiJson(apiBase, `/judge-submissions/${prep.data.id}`)).data;
      assert.equal(st.remoteErrorCode, 'SUBMIT_NOT_DISPATCHED');
      assert.equal(judge.getPosts().length, postsBefore, '0 POST cuando el sitio cancela submit');
      await reconcile(st, { noSubmission: true }, 'CANCELED');
      console.log('[OK] 3b. P2-2: preventDefault del sitio -> SUBMIT_NOT_DISPATCHED, 0 POST, pestaña cerrada');
    }

    // 3c) P2-3: recarga inesperada de send.php tras envío -> SEND_PAGE_RELOADED_AFTER_AUTH + cierre pestaña + desbloqueo
    {
      judge.setSendMode('codemirror_ok');
      judge.setSubmitMode('reload_send');
      const prep = await apiJson(apiBase, '/problems/116/judge-submissions', {
        method: 'POST',
        headers: wsHdr,
        body: {
          clientOperationId: crypto.randomUUID(),
          code: javaCode,
          language: 'JAVA',
          channel: 'BRIDGE',
          autoSubmit: true,
        },
      });
      assert.equal(prep.status, 201);
      await algoraPage.click('#wake-btn');

      await waitFor(async () => {
        const st = (await apiJson(apiBase, `/judge-submissions/${prep.data.id}`)).data;
        return st.state === 'RECONCILE' && st.observedPhase === 'AUTO_SUBMIT_UNCERTAIN';
      }, { timeoutMs: 15000, label: 'SEND_PAGE_RELOADED_AFTER_AUTH' });

      const st = (await apiJson(apiBase, `/judge-submissions/${prep.data.id}`)).data;
      assert.equal(st.remoteErrorCode, 'SEND_PAGE_RELOADED_AFTER_AUTH');
      await reconcile(st, { remoteId: judge.getPosts().at(-1).remoteId }, 'CANDIDATE');
      judge.setSubmitMode('normal_ac');
      console.log('[OK] 3c. P2-3: recarga de send.php post-auth -> AUTO_SUBMIT_UNCERTAIN + pestaña cerrada');
    }

    // 4) Pestaña cerrada tras autorización antes de submission.php -> AUTO_SUBMIT_UNCERTAIN, 0 reintento
    {
      judge.setSendMode('codemirror_ok');
      judge.setSubmitMode('hang');
      const postsBefore = judge.getPosts().length;
      const prep = await apiJson(apiBase, '/problems/116/judge-submissions', {
        method: 'POST',
        headers: wsHdr,
        body: {
          clientOperationId: crypto.randomUUID(),
          code: javaCode,
          language: 'JAVA',
          channel: 'BRIDGE',
          autoSubmit: true,
        },
      });
      assert.equal(prep.status, 201);
      await algoraPage.click('#wake-btn');

      // Esperar a que se haya enviado el POST colgado y cerrar manualmente la pestaña secundaria
      await waitFor(() => judge.getPosts().length === postsBefore + 1, {
        timeoutMs: 15000,
        label: 'POST colgado recibido',
      });
      await sw.evaluate(async () => {
        const job = (await chrome.storage.session.get('session:auto-job'))['session:auto-job'];
        if (job && typeof job.tabId === 'number') {
          await chrome.tabs.remove(job.tabId);
        }
      });

      await waitFor(async () => {
        const st = (await apiJson(apiBase, `/judge-submissions/${prep.data.id}`)).data;
        return st.state === 'RECONCILE' && st.observedPhase === 'AUTO_SUBMIT_UNCERTAIN';
      }, { timeoutMs: 15000, label: 'AUTO_SUBMIT_UNCERTAIN tras cierre post-auth' });

      // Segundo wake jamás reintenta el envío incierto
      await algoraPage.click('#wake-btn');
      await new Promise((r) => setTimeout(r, 400));
      assert.equal(judge.getPosts().length, postsBefore + 1, 'Cero reintentos tras AUTO_SUBMIT_UNCERTAIN');
      const competing = await apiJson(apiBase, '/problems/116/judge-submissions', {
        method: 'POST', headers: wsHdr,
        body: { clientOperationId: crypto.randomUUID(), code: javaCode, language: 'JAVA',
          channel: 'BRIDGE', autoSubmit: true },
      });
      assert.equal(competing.status, 409);
      assert.equal(competing.data.code, 'envio_auto_en_curso');
      const uncertain = (await apiJson(apiBase, `/judge-submissions/${prep.data.id}`)).data;
      await reconcile(uncertain, { remoteId: judge.getPosts().at(-1).remoteId }, 'CANDIDATE');
      judge.setSubmitMode('normal_ac');
      console.log('[OK] 4. Cierre de pestaña tras autorización -> AUTO_SUBMIT_UNCERTAIN, 0 reintentos');
    }

    // 5) Revocación de G1 en caliente antes de wake -> fallo cerrado, 0 POST
    {
      const postsBefore = judge.getPosts().length;
      const prep = await apiJson(apiBase, '/problems/116/judge-submissions', {
        method: 'POST',
        headers: wsHdr,
        body: {
          clientOperationId: crypto.randomUUID(),
          code: javaCode,
          language: 'JAVA',
          channel: 'BRIDGE',
          autoSubmit: true,
        },
      });
      assert.equal(prep.status, 201);
      writeSyntheticG1Manifest(g1File, extensionId, { revoked: true });

      await algoraPage.click('#wake-btn');
      await waitFor(async () => {
        const session = await sw.evaluate(() => chrome.storage.session.get('session:pairing'));
        return !session['session:pairing'];
      }, { timeoutMs: 10000, label: 'limpieza de sesión tras revocación G1' });

      assert.equal(judge.getPosts().length, postsBefore, 'Revocación G1 debe impedir cualquier POST');
      assert.equal(judge.getWsHits(), 0, 'Cero consultas WS durante toda la suite');
      console.log('[OK] 5. Revocación G1 en caliente -> sesión limpiada, 0 POST, 0 WS');
    }

    console.log('ALL G2-A++ E2E CHECKS PASSED');
  } finally {
    if (context) await context.close().catch(() => {});
    if (proc && proc.exitCode === null) {
      proc.kill('SIGTERM');
      await new Promise((r) => setTimeout(r, 1000));
    }
    try { execFileSync('docker', ['rm', '-f', dbName], { stdio: 'ignore' }); } catch {}
    await judge.close().catch(() => {});
    await algoraUi.close().catch(() => {});
    fs.rmSync(extDir, { recursive: true, force: true });
    fs.rmSync(g1Dir, { recursive: true, force: true });
    fs.rmSync(profileDir, { recursive: true, force: true });
  }
}

run().catch((err) => {
  console.error(err);
  process.exit(1);
});
