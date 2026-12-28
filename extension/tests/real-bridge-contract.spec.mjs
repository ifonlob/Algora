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
      // Probar siguiente candidato portable.
    }
  }
  throw new Error('No se encontró Playwright. Instala frontend (npm ci) o define ALGORA_PLAYWRIGHT_PATH.');
}

const require = createRequire(import.meta.url);
const { chromium } = require(resolvePlaywrightPath());

function sha256Hex(text) {
  return crypto.createHash('sha256').update(text, 'utf8').digest('hex');
}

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
    throw new Error('No se encontró backend/target/retolab-*.jar. Ejecuta mvnw package o define ALGORA_CI_JAR.');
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
  const tempRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'algora-real-bridge-ext-'));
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

function readRequestBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    req.on('data', (chunk) => chunks.push(chunk));
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    req.on('error', reject);
  });
}

function startSimulatedJudge() {
  let nextRemoteId = 9007199254741001n;
  const submissions = [];
  const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://127.0.0.1');

    if (req.method === 'POST' && url.pathname === '/problem/submit') {
      const body = await readRequestBody(req);
      const params = new URLSearchParams(body);
      const remoteId = (nextRemoteId++).toString();
      submissions.push({
        remoteId,
        problemId: params.get('problemId'),
        language: params.get('language'),
        code: params.get('code'),
      });
      res.writeHead(303, { Location: `/problem/submission.php?id=${remoteId}` });
      res.end();
      return;
    }

    if (url.pathname === '/problem/send.php') {
      const id = url.searchParams.get('id') || '116';
      const html = `<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Enviar ${id}</title></head>
        <body>
          <h1>Enviar solución ${id}</h1>
          <form id="send-form" action="/problem/submit" method="POST">
            <input type="hidden" name="problemId" value="${id}">
            <select id="lang" name="language">
              <option value="c">C</option>
              <option value="cpp">C++</option>
              <option value="java">Java</option>
            </select>
            <textarea id="code" name="code"></textarea>
            <button id="submit-btn" type="submit">Enviar</button>
          </form>
        </body></html>`;
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
      res.end(html);
      return;
    }

    if (url.pathname === '/problem/submission.php') {
      const id = url.searchParams.get('id') || '1';
      const html = `<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Envío ${id}</title></head>
        <body>
          <h1>Envío ${id}</h1>
          <pre class="ce-private">ERROR_CE_PRIVADO_NO_RASPAR_${id}</pre>
        </body></html>`;
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
      res.end(html);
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
        submissions,
        close: () => new Promise((done) => server.close(done)),
      });
    });
  });
}

async function waitFor(predicate, { timeoutMs = 10000, intervalMs = 100, label = 'condition' } = {}) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (await predicate()) return;
    await new Promise((r) => setTimeout(r, intervalMs));
  }
  throw new Error(`Timeout esperando ${label}`);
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
  }, { label: 'target popup MV3 real' });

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

  const driver = {
    async evaluate(fn, arg) {
      const expression = arg === undefined
        ? `(${fn.toString()})()`
        : `(${fn.toString()})(${JSON.stringify(arg)})`;
      const id = nextId++;
      const promise = new Promise((resolve, reject) => pending.set(id, { resolve, reject }));
      await cdp.send('Target.sendMessageToTarget', {
        sessionId,
        message: JSON.stringify({
          id,
          method: 'Runtime.evaluate',
          params: { expression, awaitPromise: true, returnByValue: true },
        }),
      });
      const res = await promise;
      if (res.exceptionDetails) {
        throw new Error(res.exceptionDetails.text || 'Error evaluando popup');
      }
      return res.result?.value;
    },
    async close() {
      cdp.off('Target.receivedMessageFromTarget', onMessage);
      await cdp.send('Target.closeTarget', { targetId }).catch(() => {});
      await cdp.detach().catch(() => {});
    },
  };

  await waitFor(
    async () => driver.evaluate(() => document.body?.dataset?.popupReady === 'true'),
    { label: 'popup inicializado' },
  );
  return driver;
}

async function setupDatabase() {
  if (process.env.ALGORA_CI_JDBC_URL) {
    const dbUrl = new URL(process.env.ALGORA_CI_JDBC_URL.replace(/^jdbc:/, ''));
    const dbName = process.env.ALGORA_CI_PGDATABASE || dbUrl.pathname.replace(/^\//, '');
    const dbHost = dbUrl.hostname || '127.0.0.1';
    const dbPort = dbUrl.port || '5432';
    const dbUser = process.env.ALGORA_CI_DB_USER || 'algora_ci';
    const dbPassword = process.env.ALGORA_CI_DB_PASSWORD || 'ci-only';
    return {
      mode: 'ci',
      jdbcUrl: process.env.ALGORA_CI_JDBC_URL,
      dbUser,
      dbPassword,
      execSql(sql) {
        execFileSync('psql', ['-X', '-v', 'ON_ERROR_STOP=1', '-Atc', sql], {
          env: {
            ...process.env,
            PGHOST: dbHost,
            PGPORT: dbPort,
            PGDATABASE: dbName,
            PGUSER: dbUser,
            PGPASSWORD: dbPassword,
          },
          stdio: ['ignore', 'pipe', 'inherit'],
        });
      },
      async cleanup() {},
    };
  }

  const name = `algora-real-bridge-${crypto.randomBytes(4).toString('hex')}`;
  const dbUser = 'algora_test';
  const dbPassword = 'test-only-password';
  const dbName = 'algora_bridge';
  execFileSync('docker', [
    'run', '-d', '--rm', '--name', name,
    '--tmpfs', '/var/lib/postgresql/data',
    '-p', '127.0.0.1::5432',
    '-e', `POSTGRES_DB=${dbName}`,
    '-e', `POSTGRES_USER=${dbUser}`,
    '-e', `POSTGRES_PASSWORD=${dbPassword}`,
    'postgres:17-alpine',
  ], { stdio: 'inherit' });

  const portOutput = execFileSync('docker', ['port', name, '5432/tcp'], { encoding: 'utf8' }).trim();
  const hostPort = portOutput.split(':').pop();
  const jdbcUrl = `jdbc:postgresql://127.0.0.1:${hostPort}/${dbName}`;

  await waitFor(async () => {
    try {
      execFileSync('docker', ['exec', name, 'pg_isready', '-U', dbUser, '-d', dbName], { stdio: 'ignore' });
      return true;
    } catch {
      return false;
    }
  }, { timeoutMs: 30000, intervalMs: 300, label: 'postgres:17-alpine efímero' });

  return {
    mode: 'docker',
    jdbcUrl,
    dbUser,
    dbPassword,
    execSql(sql) {
      execFileSync('docker', [
        'exec', '-e', `PGPASSWORD=${dbPassword}`, name,
        'psql', '-X', '-U', dbUser, '-d', dbName, '-v', 'ON_ERROR_STOP=1', '-Atc', sql,
      ], { stdio: ['ignore', 'pipe', 'inherit'] });
    },
    async cleanup() {
      try {
        execFileSync('docker', ['rm', '-fv', name], { stdio: 'ignore' });
      } catch {
        // Contenedor ya eliminado.
      }
    },
  };
}

function createSyntheticG1Fixture(extensionId) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'algora-test-g1-'));
  const today = new Date().toISOString().slice(0, 10);
  const filePath = path.join(dir, 'synthetic-g1.json');
  const manifest = {
    schemaVersion: 1,
    gate: 'G1',
    status: 'ACTIVE',
    revoked: false,
    revokedAt: null,
    mode: 'G2_A_EXPERIMENTAL',
    operator: 'aceptaelreto.com',
    provenance: 'https://aceptaelreto.com/doc/contact.php',
    receivedDate: today,
    validUntil: today,
    manualSubmitOnly: true,
    lookupAllowed: false,
    scopes: ['form_autofill', 'passive_submission_id', 'local_private_storage', 'direct_ce_only'],
    browsers: ['chrome', 'chromium', 'brave'],
    languages: ['JAVA', 'C', 'CPP'],
    allowedExtensionIds: [extensionId],
  };
  fs.writeFileSync(filePath, `${JSON.stringify(manifest, null, 2)}\n`, { mode: 0o600 });
  return { dir, filePath };
}

function startBackend({ jarPath, apiPort, db, extensionId, withG1Fixture = true }) {
  const logs = [];
  const g1Fixture = withG1Fixture ? createSyntheticG1Fixture(extensionId) : null;
  const args = [
    '-jar', jarPath,
    `--server.port=${apiPort}`,
    '--server.address=127.0.0.1',
    '--retolab.judge.bridge-enabled=true',
    `--retolab.judge.bridge-extension-ids=${extensionId}`,
    '--retolab.judge.lookup-enabled=false',
    '--retolab.load-samples=false',
  ];
  if (g1Fixture) {
    args.push(`--retolab.judge.bridge-g1-auth-file=${g1Fixture.filePath}`);
  }
  const child = spawn('java', args, {
    env: {
      ...process.env,
      RETOLAB_JDBC_URL: db.jdbcUrl,
      RETOLAB_DB_USER: db.dbUser,
      RETOLAB_DB_PASSWORD: db.dbPassword,
      RETOLAB_API_PORT: String(apiPort),
      RETOLAB_AI_URL: 'http://127.0.0.1:1',
      RETOLAB_AI_KEY: '',
      RETOLAB_AI_MODEL: '',
      RETOLAB_RUNNER_PORT: '18742',
      RETOLAB_RUNNER_TOKEN: 'fixture-no-runner',
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  child.stdout.on('data', (chunk) => logs.push(chunk.toString('utf8')));
  child.stderr.on('data', (chunk) => logs.push(chunk.toString('utf8')));

  return {
    child,
    logs,
    async waitReady(origin) {
      await waitFor(async () => {
        if (child.exitCode !== null) {
          throw new Error(`Backend terminó inesperadamente (${child.exitCode}):\n${logs.join('').slice(-2000)}`);
        }
        try {
          const res = await fetch(`${origin}/api/v1/problems/116`);
          return res.ok;
        } catch {
          return false;
        }
      }, { timeoutMs: 45000, intervalMs: 300, label: 'Spring Boot JAR listo' });
    },
    async stop() {
      try {
        if (child.exitCode === null) {
          child.kill('SIGTERM');
          await new Promise((resolve) => {
            const timer = setTimeout(() => {
              child.kill('SIGKILL');
              resolve();
            }, 5000);
            child.once('exit', () => {
              clearTimeout(timer);
              resolve();
            });
          });
        }
      } finally {
        if (g1Fixture) {
          fs.rmSync(g1Fixture.dir, { recursive: true, force: true });
        }
      }
    },
  };
}

async function apiJson(origin, apiPath, { method = 'GET', workspace, body } = {}) {
  const headers = {};
  if (method !== 'GET' && method !== 'HEAD') {
    headers['X-RetoLab'] = '1';
    if (workspace) headers['X-RetoLab-Workspace'] = workspace;
    headers['Content-Type'] = 'application/json';
  }
  const res = await fetch(`${origin}/api/v1${apiPath}`, {
    method,
    headers,
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });
  const text = await res.text();
  let json = null;
  if (text) {
    try {
      json = JSON.parse(text);
    } catch {
      json = text;
    }
  }
  return { status: res.status, json, text };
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
  }, String(problemId));
}

async function runBrowserContract({ name, executablePath, bridgeOrigin, judgeOrigin, extensionId, keyBase64 }) {
  console.log(`\n=== Contrato real Spring Boot + PG17 + MV3 en ${name} ===`);
  const extDir = createLabExtensionCopy(bridgeOrigin, judgeOrigin, keyBase64);
  const userDataDir = fs.mkdtempSync(path.join(os.tmpdir(), 'algora-real-bridge-profile-'));
  const judge = await startSimulatedJudge();
  const actualJudgeOrigin = judge.origin;
  fs.rmSync(extDir, { recursive: true, force: true });
  const finalExtDir = createLabExtensionCopy(bridgeOrigin, actualJudgeOrigin, keyBase64);

  let context;
  try {
    const svcRes = await apiJson(bridgeOrigin, '/services');
    assert.equal(svcRes.status, 200);
    assert.equal(svcRes.json.judge.manual, true);
    assert.equal(svcRes.json.judge.assist, true);
    assert.equal(svcRes.json.judge.lookup, false);

    const wsRes = await apiJson(bridgeOrigin, '/workspace');
    assert.equal(wsRes.status, 200);
    let workspace = wsRes.json.generation;

    // G2-A sin perfil declarado: GET /judge/profile devuelve configured=false, accountId=null, epoch=0.
    const profRes = await apiJson(bridgeOrigin, '/judge/profile');
    assert.equal(profRes.status, 200);
    assert.equal(profRes.json.configured, false);
    assert.equal(profRes.json.accountId, null);
    assert.equal(profRes.json.epoch, 0);
    assert.equal(profRes.json.lookupEnabled, false);

    const pairIssue = await apiJson(bridgeOrigin, '/judge/bridge/pair', {
      method: 'POST', workspace, body: { extensionId },
    });
    assert.equal(pairIssue.status, 201);
    const pairCode = pairIssue.json.code;
    const pending = await apiJson(bridgeOrigin, '/judge/bridge/pair');
    assert.equal(pending.status, 200);
    assert.match(pairIssue.json.challengeId, /^[0-9a-f-]{36}$/);
    assert.equal(pending.json.pendingChallengeId, pairIssue.json.challengeId);
    assert.ok(!JSON.stringify(pending.json).includes(pairCode), 'El estado no debe revelar el código');

    context = await chromium.launchPersistentContext(userDataDir, {
      executablePath,
      headless: false,
      args: [
        '--headless=new',
        '--no-first-run',
        '--no-default-browser-check',
        '--disable-gpu',
        `--disable-extensions-except=${finalExtDir}`,
        `--load-extension=${finalExtDir}`,
      ],
    });
    let [serviceWorker] = context.serviceWorkers();
    if (!serviceWorker) {
      serviceWorker = await context.waitForEvent('serviceworker', { timeout: 10000 });
    }
    assert.equal(new URL(serviceWorker.url()).host, extensionId, 'Extension ID determinista debe coincidir');

    const page = await context.newPage();
    await page.goto(`${actualJudgeOrigin}/problem/send.php?id=116`, { waitUntil: 'domcontentloaded' });
    await waitFor(async () => (await findTabEntryByProblem(serviceWorker, 116))?.pageState === 'FORM_READY', {
      label: 'send.php 116 FORM_READY',
    });

    // 1. Emparejamiento real desde popup confiable
    const pairPopup = await attachPopupDriver(context, page, serviceWorker, extensionId);
    await pairPopup.evaluate((code) => {
      const input = document.querySelector('#pairing-code');
      input.value = code;
      input.dispatchEvent(new Event('input', { bubbles: true }));
      document.querySelector('#pair-btn').click();
    }, pairCode);
    await waitFor(() => pairPopup.evaluate(() =>
      document.querySelector('#pair-badge').textContent === 'Vinculada' &&
      document.querySelector('#pairing-code').value === '' &&
      document.querySelector('#pair-form').hidden
    ), { label: 'popup vinculado y código borrado' });
    const pairRes = await pairPopup.evaluate(() => chrome.runtime.sendMessage({ type: 'STATUS' }));
    await pairPopup.close();
    assert.equal(pairRes.ok, true);
    assert.equal(pairRes.paired, true);
    const paired = await apiJson(bridgeOrigin, '/judge/bridge/pair');
    assert.equal(paired.status, 200);
    assert.equal(paired.json.paired, true);
    assert.equal(paired.json.pendingChallengeId, null);
    assert.equal(paired.json.extensionId, extensionId);

    // 2. Flujo completo JAVA, C (CE privada no raspada) y C++
    const cases = [
      { language: 'JAVA', code: 'public class solution { public static void main(String[] a) {} }', verdict: 'AC' },
      { language: 'C', code: '#include <stdio.h>\nint main(void) { return 0; }', verdict: 'CE' },
      { language: 'CPP', code: '#include <iostream>\nint main() { return 0; }', verdict: 'WA' },
    ];
    for (const tc of cases) {
      await page.goto(`${actualJudgeOrigin}/problem/send.php?id=116`, { waitUntil: 'domcontentloaded' });
      await waitFor(async () => (await findTabEntryByProblem(serviceWorker, 116))?.pageState === 'FORM_READY', {
        label: `FORM_READY para ${tc.language}`,
      });
      const prep = await apiJson(bridgeOrigin, '/problems/116/judge-submissions', {
        method: 'POST',
        workspace,
        body: {
          clientOperationId: crypto.randomUUID(),
          code: tc.code,
          language: tc.language,
          sessionId: null,
          channel: 'BRIDGE',
        },
      });
      assert.equal(prep.status, 201, `Prepare ${tc.language} falló: ${prep.text}`);
      assert.equal(prep.json.expectedAccount, null, 'G2-A sin perfil debe guardar expectedAccount=null');
      assert.equal(prep.json.codeSha256, sha256Hex(tc.code));

      const popup = await attachPopupDriver(context, page, serviceWorker, extensionId);
      const fetched = await popup.evaluate(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
      assert.equal(fetched.ok, true);
      assert.equal(fetched.pendingIntent?.intentId, prep.json.id);

      const entry = await findTabEntryByProblem(serviceWorker, 116);
      const delivered = await popup.evaluate(async ({ intentId, tabId }) => chrome.runtime.sendMessage({
        type: 'DELIVER_INTENT', intentId, tabId, acknowledgeDisclosure: true,
      }), { intentId: prep.json.id, tabId: entry.tabId });
      await popup.close();
      assert.equal(delivered.ok, true, `DELIVER ${tc.language} falló: ${JSON.stringify(delivered)}`);
      assert.equal(await page.locator('#code').inputValue(), tc.code);
      assert.equal(await page.locator('#lang').inputValue(), tc.language.toLowerCase());

      // Verificar cero autoenvío antes del clic humano
      const subsBefore = judge.submissions.length;
      await new Promise((r) => setTimeout(r, 250));
      assert.equal(judge.submissions.length, subsBefore, 'No debe haber autoenvío');

      // Clic humano en Enviar
      await page.getByRole('button', { name: 'Enviar' }).click();
      await waitFor(async () => {
        const check = await apiJson(bridgeOrigin, `/judge-submissions/${prep.json.id}`);
        return check.json?.state === 'CANDIDATE';
      }, { label: `backend CANDIDATE para ${tc.language}` });

      const observed = await apiJson(bridgeOrigin, `/judge-submissions/${prep.json.id}`);
      assert.equal(observed.json.observedChange, 'UNCHANGED');
      assert.equal(observed.json.remoteEvidence, 'OBSERVED_ID');
      assert.equal(observed.json.remoteErrorMessage, null, 'Nunca debe raspar CE privado');
      assert.ok(observed.json.observedRemoteId, 'Debe guardar observedRemoteId');

      // Confirmación manual explícita (attested: true)
      const confirmed = await apiJson(bridgeOrigin, `/judge-submissions/${prep.json.id}/confirm`, {
        method: 'POST',
        workspace,
        body: {
          version: observed.json.version,
          clientOperationId: crypto.randomUUID(),
          attested: true,
          remoteId: observed.json.observedRemoteId,
          verdict: tc.verdict,
          date: new Date().toISOString().slice(0, 10),
          reference: `Contrato real ${tc.language}`,
          sessionId: null,
        },
      });
      assert.equal(confirmed.status, 200, `Confirm ${tc.language} falló: ${confirmed.text}`);
      assert.equal(confirmed.json.official.verdict, tc.verdict);
      assert.equal(confirmed.json.judgeLink.binding, 'DECLARADO');
      assert.equal(confirmed.json.judgeLink.accountId, null, 'G2-A sin perfil debe guardar judge_link.account_id=null');
      assert.equal(confirmed.json.judgeLink.remoteEvidence, 'OBSERVED_ID');
    }

    // 3. Caso CHANGED: editar textarea antes del envío humano
    const changedCode = 'int main() { /* ORIG */ return 0; }';
    await page.goto(`${actualJudgeOrigin}/problem/send.php?id=116`, { waitUntil: 'domcontentloaded' });
    await waitFor(async () => (await findTabEntryByProblem(serviceWorker, 116))?.pageState === 'FORM_READY', {
      label: 'FORM_READY CHANGED',
    });
    const prepChanged = await apiJson(bridgeOrigin, '/problems/116/judge-submissions', {
      method: 'POST', workspace,
      body: { clientOperationId: crypto.randomUUID(), code: changedCode, language: 'CPP', sessionId: null, channel: 'BRIDGE' },
    });
    const popupChanged = await attachPopupDriver(context, page, serviceWorker, extensionId);
    await popupChanged.evaluate(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
    const entryChanged = await findTabEntryByProblem(serviceWorker, 116);
    await popupChanged.evaluate(async ({ intentId, tabId }) => chrome.runtime.sendMessage({
      type: 'DELIVER_INTENT', intentId, tabId, acknowledgeDisclosure: true,
    }), { intentId: prepChanged.json.id, tabId: entryChanged.tabId });
    await popupChanged.close();
    await page.locator('#code').fill('int main() { /* EDITED */ return 1; }');
    await page.getByRole('button', { name: 'Enviar' }).click();
    await waitFor(async () => (await apiJson(bridgeOrigin, `/judge-submissions/${prepChanged.json.id}`)).json?.state === 'OBSERVED', {
      label: 'backend OBSERVED CHANGED',
    });
    const obsChanged = await apiJson(bridgeOrigin, `/judge-submissions/${prepChanged.json.id}`);
    assert.equal(obsChanged.json.observedChange, 'CHANGED');
    await apiJson(bridgeOrigin, `/judge-submissions/${prepChanged.json.id}`, { method: 'DELETE', workspace });

    // 4. P2-3: navegación sin submit NO llama /observed (intent sigue CLAIMED sin remoteId)
    //    + P2-4: reintento claim devuelve 409 sin filtrar código y conserva pairing
    //    + BORRAR con CLAIMED activo devuelve 409
    await page.goto(`${actualJudgeOrigin}/problem/send.php?id=116`, { waitUntil: 'domcontentloaded' });
    await waitFor(async () => (await findTabEntryByProblem(serviceWorker, 116))?.pageState === 'FORM_READY', {
      label: 'FORM_READY P2-3/P2-4',
    });
    const noSubCode = 'public class secret { /* NO_LEAK_TOKEN */ }';
    const prepNoSub = await apiJson(bridgeOrigin, '/problems/116/judge-submissions', {
      method: 'POST', workspace,
      body: { clientOperationId: crypto.randomUUID(), code: noSubCode, language: 'JAVA', sessionId: null, channel: 'BRIDGE' },
    });
    const popupNoSub = await attachPopupDriver(context, page, serviceWorker, extensionId);
    await popupNoSub.evaluate(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
    const entryNoSub = await findTabEntryByProblem(serviceWorker, 116);
    const delivNoSub = await popupNoSub.evaluate(async ({ intentId, tabId }) => chrome.runtime.sendMessage({
      type: 'DELIVER_INTENT', intentId, tabId, acknowledgeDisclosure: true,
    }), { intentId: prepNoSub.json.id, tabId: entryNoSub.tabId });
    await popupNoSub.close();
    assert.equal(delivNoSub.ok, true);

    await page.goto(`${actualJudgeOrigin}/problem/submission.php?id=9007199254749999`, { waitUntil: 'domcontentloaded' });
    await new Promise((r) => setTimeout(r, 400));
    const afterNoSub = await apiJson(bridgeOrigin, `/judge-submissions/${prepNoSub.json.id}`);
    assert.equal(afterNoSub.json.state, 'CLAIMED');
    assert.equal(afterNoSub.json.observedRemoteId, null);

    // Reintento claim directo desde el contexto del SW (headers genuinos de extensión)
    const retryClaim = await serviceWorker.evaluate(async ({ origin, intentId, version }) => {
      const stored = await chrome.storage.session.get('session:pairing');
      const token = stored['session:pairing']?.bearerToken;
      const res = await fetch(`${origin}/api/v1/judge-bridge/intents/${intentId}/claim`, {
        method: 'POST',
        headers: {
          'X-RetoLab-Bridge': '1',
          'Content-Type': 'application/json',
          Authorization: `Bearer ${token}`,
        },
        body: JSON.stringify({ nonce: crypto.randomUUID(), version }),
      });
      return { status: res.status, text: await res.text(), token };
    }, { origin: bridgeOrigin, intentId: prepNoSub.json.id, version: prepNoSub.json.version });
    assert.equal(retryClaim.status, 409, `Reintento claim debe devolver 409, devolvió ${retryClaim.status}`);
    assert.equal(retryClaim.text.includes('NO_LEAK_TOKEN'), false, '409 no debe filtrar código');

    const popup = await attachPopupDriver(context, page, serviceWorker, extensionId);
    const statusAfterRetry = await popup.evaluate(async () => chrome.runtime.sendMessage({ type: 'STATUS' }));
    assert.equal(statusAfterRetry.paired, true, 'Rechazo 409 reclamo_rechazado debe preservar pairing');

    // BORRAR bloqueado con intento CLAIMED activo
    const delBlocked = await apiJson(bridgeOrigin, '/personal-data/deletion', {
      method: 'POST', workspace, body: { confirmation: 'BORRAR' },
    });
    assert.equal(delBlocked.status, 409, 'BORRAR debe devolver 409 mientras haya un intento CLAIMED');

    // Cancelar intento -> Backup v6 sin secretos -> UNLINK (204 -> 401) -> BORRAR (200)
    const canceled = await apiJson(bridgeOrigin, `/judge-submissions/${prepNoSub.json.id}`, {
      method: 'DELETE', workspace,
    });
    assert.equal(canceled.status, 200);

    const backup = await apiJson(bridgeOrigin, '/backup');
    assert.equal(backup.status, 200);
    assert.equal(backup.json.formatVersion ?? backup.json.version, 6);
    assert.equal(backup.text.includes(retryClaim.token), false, 'Backup no debe incluir bearer token');

    // Verificar aislamiento de sesiones: PREPARED creado en S1 debe cancelarse en UNLINK y no aparecer en S2.
    const stalePrep = await apiJson(bridgeOrigin, '/problems/116/judge-submissions', {
      method: 'POST',
      workspace,
      body: {
        clientOperationId: crypto.randomUUID(),
        code: 'class StaleSessionIntent {}',
        language: 'JAVA',
        sessionId: null,
        channel: 'BRIDGE',
      },
    });
    assert.equal(stalePrep.status, 201);
    assert.equal(stalePrep.json.state, 'PREPARED');

    // UNLINK real desde popup -> 204, intento PREPARED de S1 -> CANCELED y bearer revocado (401)
    const unlinked = await popup.evaluate(async () => chrome.runtime.sendMessage({ type: 'UNLINK' }));
    assert.equal(unlinked.ok, true, `UNLINK falló: ${JSON.stringify(unlinked)}`);
    const afterUnlinkStatus = await popup.evaluate(async () => chrome.runtime.sendMessage({ type: 'STATUS' }));
    assert.equal(afterUnlinkStatus.paired, false);
    const staleAfterUnlink = await apiJson(bridgeOrigin, `/judge-submissions/${stalePrep.json.id}`);
    assert.equal(staleAfterUnlink.json.state, 'CANCELED', 'UNLINK debe cancelar intentos BRIDGE PREPARED de la sesión');

    // S2 emparejado tras UNLINK no ve intentos previos y con perfil vacío conserva pairEpoch=0.
    const pairIssue2 = await apiJson(bridgeOrigin, '/judge/bridge/pair', {
      method: 'POST', workspace, body: { extensionId },
    });
    assert.equal(pairIssue2.status, 201);
    const s2Pair = await popup.evaluate(async (code) => chrome.runtime.sendMessage({ type: 'PAIR', pairingCode: code }),
      pairIssue2.json.code);
    assert.equal(s2Pair.ok, true);
    assert.equal(s2Pair.pairEpoch, 0);
    const s2Pend = await popup.evaluate(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
    assert.equal(s2Pend.ok, true);
    assert.equal(s2Pend.pendingIntent, null);
    await popup.evaluate(async () => chrome.runtime.sendMessage({ type: 'UNLINK' }));

    // Sin sesión emparejada, prepare(BRIDGE) devuelve 409 puente_no_emparejado.
    const noSessionPrep = await apiJson(bridgeOrigin, '/problems/116/judge-submissions', {
      method: 'POST',
      workspace,
      body: {
        clientOperationId: crypto.randomUUID(),
        code: 'class BlockedWithoutSession {}',
        language: 'JAVA',
        sessionId: null,
        channel: 'BRIDGE',
      },
    });
    assert.equal(noSessionPrep.status, 409);
    assert.equal(noSessionPrep.json.code, 'puente_no_emparejado');

    const revokedProbe = await serviceWorker.evaluate(async ({ origin, token }) => {
      const res = await fetch(`${origin}/api/v1/judge-bridge/pending`, {
        method: 'POST',
        headers: {
          'X-RetoLab-Bridge': '1',
          'Content-Type': 'application/json',
          Authorization: `Bearer ${token}`,
        },
        body: JSON.stringify({ nonce: crypto.randomUUID() }),
      });
      return res.status;
    }, { origin: bridgeOrigin, token: retryClaim.token });
    assert.equal(revokedProbe, 401, 'Bearer revocado tras UNLINK debe devolver 401');

    const delOk = await apiJson(bridgeOrigin, '/personal-data/deletion', {
      method: 'POST', workspace, body: { confirmation: 'BORRAR' },
    });
    assert.equal(delOk.status, 200, `BORRAR falló tras cancelar intento: ${delOk.text}`);
    workspace = delOk.json.generation;
    assert.ok(workspace);

    await popup.close();
    console.log(`[${name}] OK: contrato real Spring Boot + PG17 + MV3 (JAVA/C/CPP, CE no raspado, CHANGED, P2-3, P2-4, BORRAR, Backup v6, UNLINK 204->401)`);
  } finally {
    await context?.close().catch(() => {});
    await judge.close();
    fs.rmSync(finalExtDir, { recursive: true, force: true });
    fs.rmSync(userDataDir, { recursive: true, force: true });
  }
}

async function main() {
  const jarPath = findBackendJar();
  const { keyBase64, extensionId } = createDeterministicExtensionKey();
  const apiPort = await getFreePort();
  const bridgeOrigin = `http://127.0.0.1:${apiPort}`;
  const db = await setupDatabase();
  let backend = startBackend({ jarPath, apiPort, db, extensionId });

  try {
    await backend.waitReady(bridgeOrigin);

    await runBrowserContract({
      name: 'Playwright Chromium',
      executablePath: undefined,
      bridgeOrigin,
      judgeOrigin: 'http://127.0.0.1:1',
      extensionId,
      keyBase64,
    });

    const bravePath = [process.env.ALGORA_BRAVE_PATH, '/usr/bin/brave-browser', '/usr/bin/brave']
      .filter(Boolean)
      .find((p) => fs.existsSync(p));
    if (bravePath) {
      await runBrowserContract({
        name: 'Brave Browser',
        executablePath: bravePath,
        bridgeOrigin,
        judgeOrigin: 'http://127.0.0.1:1',
        extensionId,
        keyBase64,
      });
    } else if (process.env.ALGORA_REQUIRE_BRAVE === '1') {
      throw new Error('ALGORA_REQUIRE_BRAVE=1 y no se encontró Brave Browser.');
    } else {
      console.log('[INFO] Brave no instalado en este entorno; contrato real verificado en Playwright Chromium.');
    }

    // Persistencia de parada HTTP 403 en judge_poll_scope tras reinicio completo de la JVM
    db.execSql(
      "INSERT INTO judge_poll_scope (judge, stopped, http_status, blocked_until, reason) " +
      "VALUES ('ACEPTA_EL_RETO', true, 403, NULL, 'Parada 403 persistida contrato real') " +
      "ON CONFLICT (judge) DO UPDATE SET stopped = true, http_status = 403, blocked_until = NULL, reason = EXCLUDED.reason",
    );
    await backend.stop();
    backend = startBackend({ jarPath, apiPort, db, extensionId });
    await backend.waitReady(bridgeOrigin);

    const svcAfterRestart = await apiJson(bridgeOrigin, '/services');
    assert.equal(svcAfterRestart.status, 200);
    assert.equal(svcAfterRestart.json.judge.pollScope.stopped, true);
    assert.equal(svcAfterRestart.json.judge.pollScope.httpStatus, 403);
    assert.equal(svcAfterRestart.json.judge.pollScope.blockedUntil, null);
    console.log('[OK] Parada HTTP 403 persiste tras reinicio JVM y se expone en /api/v1/services (solo lectura)');

    // Cierre P2-1 end-to-end contra JAR real: bridge-enabled=true sin bridge-g1-auth-file => fail-closed.
    await backend.stop();
    backend = startBackend({ jarPath, apiPort, db, extensionId, withG1Fixture: false });
    await backend.waitReady(bridgeOrigin);
    const svcNoG1 = await apiJson(bridgeOrigin, '/services');
    assert.equal(svcNoG1.status, 200);
    assert.equal(svcNoG1.json.judge.assist, false);
    assert.equal(svcNoG1.json.judge.lookup, false);
    const wsNoG1 = await apiJson(bridgeOrigin, '/workspace');
    assert.equal(wsNoG1.status, 200);
    const pairNoG1 = await apiJson(bridgeOrigin, '/judge/bridge/pair', {
      method: 'POST', workspace: wsNoG1.json.generation, body: { extensionId },
    });
    assert.equal(pairNoG1.status, 403);
    console.log('[OK] JAR real fail-closed con bridge-enabled=true sin manifiesto G1 (P2-1 cerrado)');
  } finally {
    await backend.stop();
    await db.cleanup();
  }
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
