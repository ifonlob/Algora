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
    bearerToken: 'lab-bearer-token-do-not-leak',
    pairingCode: 'LAB-1234',
    paired: false,
    pendingIntent: null,
    intents: new Map(),
    claimedIds: new Set(),
    claimCountById: new Map(),
    candidates: [],
    requests: [],
    observedEvents: new Set(),
    nextStatusOverride: null,
    nextErrorBodyOverride: null,
  };

  const server = http.createServer(async (req, res) => {
    const rawBody = await readRequestBody(req);
    const url = new URL(req.url, 'http://127.0.0.1');
    const record = {
      method: req.method,
      pathname: url.pathname,
      headers: { ...req.headers },
      rawBody,
      body: rawBody ? JSON.parse(rawBody) : null,
    };
    state.requests.push(record);

    if (req.method !== 'POST') {
      return sendJson(res, 405, { error: 'METHOD_NOT_ALLOWED' });
    }
    if (req.headers['x-retolab-bridge'] !== '1') {
      return sendJson(res, 403, { error: 'MISSING_BRIDGE_HEADER' });
    }
    if (Buffer.byteLength(rawBody, 'utf8') > 4096) {
      return sendJson(res, 413, { error: 'BODY_TOO_LARGE' });
    }

    if (state.nextStatusOverride !== null) {
      const code = state.nextStatusOverride;
      const body = state.nextErrorBodyOverride || { error: 'FORCED_STATUS' };
      state.nextStatusOverride = null;
      state.nextErrorBodyOverride = null;
      return sendJson(res, code, body);
    }

    if (url.pathname === '/api/v1/judge-bridge/pair/complete') {
      if (record.body?.code !== state.pairingCode) {
        return sendJson(res, 403, { error: 'INVALID_PAIRING_CODE' });
      }
      state.paired = true;
      return sendJson(res, 200, {
        token: state.bearerToken,
        pairEpoch: state.pairEpoch,
        expiresAt: new Date(Date.now() + 60 * 60 * 1000).toISOString(),
        idleExpiresAt: new Date(Date.now() + 10 * 60 * 1000).toISOString(),
      });
    }

    // Todas las demás rutas exigen bearer y nonce
    if (req.headers.authorization !== `Bearer ${state.bearerToken}`) {
      return sendJson(res, 401, { error: 'UNAUTHORIZED' });
    }
    if (typeof record.body?.nonce !== 'string' || !/^[A-Za-z0-9_-]{8,64}$/.test(record.body.nonce)) {
      return sendJson(res, 400, { error: 'INVALID_NONCE' });
    }

    if (url.pathname === '/api/v1/judge-bridge/unlink') {
      state.paired = false;
      res.writeHead(204, { 'Cache-Control': 'no-store' });
      res.end();
      return;
    }

    if (url.pathname === '/api/v1/judge-bridge/pending') {
      return sendJson(res, 200, state.pendingIntent);
    }

    const claimMatch = /^\/api\/v1\/judge-bridge\/intents\/([^/]+)\/claim$/.exec(url.pathname);
    if (claimMatch) {
      const id = decodeURIComponent(claimMatch[1]);
      state.claimCountById.set(id, (state.claimCountById.get(id) || 0) + 1);
      if (state.claimedIds.has(id)) {
        return sendJson(res, 409, { error: 'ALREADY_CLAIMED' });
      }
      const intent = state.intents.get(id);
      if (!intent) {
        return sendJson(res, 404, { error: 'NOT_FOUND' });
      }
      if (record.body?.version !== intent.version) {
        return sendJson(res, 409, { error: 'VERSION_MISMATCH' });
      }
      state.claimedIds.add(id);
      intent.version += 1;
      if (state.pendingIntent?.id === id) {
        state.pendingIntent = null;
      }
      return sendJson(res, 200, {
        id: intent.id,
        problemId: Number(intent.problemId),
        revisionId: intent.revisionId || 'rev-1',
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
      const eventKey = `${id}:${record.body?.eventId || ''}`;
      if (state.observedEvents.has(eventKey)) {
        return sendJson(res, 200, {
          applied: false,
          duplicateEvent: true,
          state: record.body?.change === 'CHANGED' ? 'OBSERVED' : 'CANDIDATE',
          version: intent ? intent.version : record.body?.version,
          observedRemoteId: record.body?.remoteId ?? null,
          observedChange: record.body?.change ?? 'UNKNOWN',
          observedPhase: record.body?.phase ?? null,
        });
      }
      if (intent && record.body?.version !== intent.version) {
        return sendJson(res, 409, { code: 'reclamo_rechazado', error: 'VERSION_MISMATCH' });
      }
      state.observedEvents.add(eventKey);
      if (intent) intent.version += 1;
      state.candidates.push({ ...record.body, intentId: id });
      return sendJson(res, 200, {
        applied: true,
        duplicateEvent: false,
        state: record.body?.change === 'CHANGED' ? 'OBSERVED' : 'CANDIDATE',
        version: intent ? intent.version : (record.body?.version || 2) + 1,
        observedRemoteId: record.body?.remoteId ?? null,
        observedChange: record.body?.change ?? 'UNKNOWN',
        observedPhase: record.body?.phase ?? null,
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

function startMockJudge() {
  const submissions = [];
  const s8 = { delay: 0 };
  const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://127.0.0.1');

    if (req.method === 'POST' && url.pathname === '/bin/submitproblem.php') {
      const body = await readRequestBody(req);
      const params = new URLSearchParams(body);
      const problemId = params.get('id');
      const remoteId = params.get('expectedRemoteId') || '9007199254741616';
      submissions.push({
        endpoint: '/bin/submitproblem.php',
        problemId,
        language: params.get('language'),
        code: params.get('immediateCode'),
        comment: params.get('comment'),
        sentCode: params.get('sentCode'),
        remoteId,
      });
      res.writeHead(303, { Location: `/problem/submission.php?id=${remoteId}` });
      res.end();
      return;
    }

    if (req.method === 'POST' && url.pathname === '/problem/submit') {
      const body = await readRequestBody(req);
      const params = new URLSearchParams(body);
      if (params.get('problemId') === '508' && s8.delay) {
        await new Promise(resolve => setTimeout(resolve, s8.delay));
      }
      const remoteId = params.get('expectedRemoteId') || '9007199254740993';
      submissions.push({
        problemId: params.get('problemId'),
        language: params.get('language'),
        code: params.get('code'),
        remoteId,
      });
      res.writeHead(303, { Location: `/problem/submission.php?id=${remoteId}` });
      res.end();
      return;
    }

    if (url.pathname === '/problem/send.php') {
      const id = url.searchParams.get('id');
      let html = '';

      if (id === '116') {
        html = `<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Enviar 116</title></head>
          <body>
            <h1>Enviar solución 116</h1>
            <form id="send-form" action="/problem/submit" method="POST">
              <input type="hidden" name="problemId" value="116">
              <input type="hidden" name="csrf" value="CSRF-KEEP-ME">
              <input type="hidden" name="expectedRemoteId" value="9007199254740993">
              <label for="lang">Lenguaje</label>
              <select id="lang" name="language">
                <option value="c">C</option>
                <option value="cpp">C++</option>
                <option value="java">Java</option>
              </select>
              <label for="code">Código</label>
              <textarea id="code" name="code"></textarea>
              <button id="submit-btn" type="submit">Enviar</button>
            </form>
            <div id="storage-probe">pending</div>
          </body></html>`;
      } else if (id === '200') {
        // Caso adversarial: script de página muta formdata en el envío
        html = `<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Enviar 200</title></head>
          <body>
            <h1>Enviar solución 200</h1>
            <form id="send-form" action="/problem/submit" method="POST">
              <input type="hidden" name="problemId" value="200">
              <input type="hidden" name="expectedRemoteId" value="9007199254740994">
              <select id="lang" name="language">
                <option value="c">C</option>
                <option value="cpp">C++</option>
                <option value="java">Java</option>
              </select>
              <textarea id="code" name="code"></textarea>
              <button id="submit-btn" type="submit">Enviar</button>
            </form>
            <script>
              document.getElementById('send-form').addEventListener('formdata', (ev) => {
                ev.formData.set('code', 'CODE_B_MUTATED_BY_PAGE');
              });
            </script>
          </body></html>`;
      } else if (id === '301') {
        // Login requerido
        html = `<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Iniciar sesión</title></head>
          <body>
            <h1>Iniciar sesión</h1>
            <form action="/login" method="POST">
              <input type="text" name="user">
              <input type="password" name="password">
              <button type="submit">Entrar</button>
            </form>
          </body></html>`;
      } else if (id === '302') {
        // CAPTCHA simulado
        html = `<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Verificación</title></head>
          <body>
            <h1>Verifica que eres humano</h1>
            <div class="g-recaptcha" data-sitekey="fake-lab-sitekey"></div>
            <form action="/problem/submit" method="POST">
              <select name="language"><option value="java">Java</option></select>
              <textarea name="code"></textarea>
              <button type="submit">Enviar</button>
            </form>
          </body></html>`;
      } else if (id === '303') {
        // Formulario desconocido
        html = `<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Desconocido</title></head>
          <body>
            <h1>Formulario no reconocido</h1>
            <form action="/other" method="POST">
              <input type="text" name="note">
              <button type="submit">Guardar</button>
            </form>
          </body></html>`;
      } else if (id === '501') {
        // S1: dual textarea (code + comment) y etiquetas realistas de compilador
        html = `<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Enviar 501</title></head>
          <body>
            <form id="send-form" action="/problem/submit" method="POST">
              <input type="hidden" name="problemId" value="501">
              <input type="hidden" name="expectedRemoteId" value="9007199254741501">
              <select id="lang" name="language">
                <option value="1">C (gcc 11)</option>
                <option value="2">C++ (g++ -std=c++11)</option>
                <option value="3">Java (OpenJDK 1.7)</option>
              </select>
              <textarea id="code" name="code"></textarea>
              <textarea id="comment" name="comment">nota del usuario</textarea>
              <button id="submit-btn" type="submit">Enviar</button>
            </form>
          </body></html>`;
      } else if (id === '502') {
        // S2: dos textareas ambiguos sin distinción code/comment
        html = `<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Enviar 502</title></head>
          <body>
            <form action="/problem/submit" method="POST">
              <input type="hidden" name="problemId" value="502">
              <select name="language"><option value="java">Java</option></select>
              <textarea name="a"></textarea>
              <textarea name="b"></textarea>
              <button type="submit">Enviar</button>
            </form>
          </body></html>`;
      } else if (id === '503' || id === '504') {
        // S3/S4: textarea + input[type=file]
        const remoteId = id === '503' ? '9007199254741503' : '9007199254741504';
        html = `<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Enviar ${id}</title></head>
          <body>
            <form id="send-form" action="/problem/submit" method="POST">
              <input type="hidden" name="problemId" value="${id}">
              <input type="hidden" name="expectedRemoteId" value="${remoteId}">
              <select id="lang" name="language">
                <option value="c">C</option>
                <option value="cpp">C++</option>
                <option value="java">Java</option>
              </select>
              <input id="file-input" type="file" name="file">
              <textarea id="code" name="code"></textarea>
              <button id="submit-btn" type="submit">Enviar</button>
            </form>
          </body></html>`;
      } else if (id === '505') {
        // S5: página sin sesión basada solo en texto (sin input[type=password] ni form de login)
        html = `<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Enviar 505</title></head>
          <body>
            <h1>Enviar solución</h1>
            <p>Antes de enviar un problema debes hacer login.</p>
            <a href="/user/login.php">Ir al acceso</a>
          </body></html>`;
      } else if (id === '506') {
        // S6: selector ambiguo con dos opciones de C++
        html = `<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Enviar 506</title></head>
          <body>
            <form id="send-form" action="/problem/submit" method="POST">
              <input type="hidden" name="problemId" value="506">
              <select id="lang" name="language">
                <option value="cpp11">C++11</option>
                <option value="cpp17">C++17</option>
                <option value="java">Java</option>
              </select>
              <textarea id="code" name="code"></textarea>
              <button id="submit-btn" type="submit">Enviar</button>
            </form>
          </body></html>`;
      } else if (id === '507') {
        // S7: discrepancia de problemId en campo oculto
        html = `<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Enviar 507</title></head>
          <body>
            <form action="/problem/submit" method="POST">
              <input type="hidden" name="problem" value="999">
              <select name="language"><option value="java">Java</option></select>
              <textarea name="code"></textarea>
              <button type="submit">Enviar</button>
            </form>
          </body></html>`;
      } else if (id === '508') {
        // S8: formulario estándar para parada del SW entre DELIVER_INTENT y submit humano
        html = `<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Enviar 508</title></head>
          <body>
            <form id="send-form" action="/problem/submit" method="POST">
              <input type="hidden" name="problemId" value="508">
              <input type="hidden" name="expectedRemoteId" value="9007199254741508">
              <select id="lang" name="language">
                <option value="c">C</option>
                <option value="cpp">C++</option>
                <option value="java">Java</option>
              </select>
              <textarea id="code" name="code"></textarea>
              <button id="submit-btn" type="submit">Enviar</button>
            </form>
          </body></html>`;
      } else if (id === '616' || id === '617' || id === '618' || id === '619' || id === '620' || id === '621') {
        // Fixture anonimizado fiel del DOM real de send.php (3 formularios + radios sentCode + CodeMirror 3.18.1).
        const initialDoc = id === '616' ? '// previo\\n' : '';
        const remoteId = `9007199254741${id}`;
        const extraTextarea =
          id === '620' ? '<textarea id="extra" name="extra_field"></textarea>' : '';
        const cmBlock =
          id === '621'
            ? '<div class="CodeMirror cm-s-default" style="display: block;"><div><textarea style="display: block;"></textarea><textarea style="display: block;"></textarea></div></div>'
            : '<div class="CodeMirror cm-s-default" style="display: block;"><div><textarea style="display: block;"></textarea></div></div>';
        html = `<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Enviar ${id}</title></head>
          <body>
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
              <input type="radio" name="sentCode" id="inlineSentCode" value="inlineSentCode">
              <div class="col-lg-10">
                <textarea name="comment" id="comment" style="display: inline-block;" placeholder="Comentario de este envío para diferenciarlo de otros (opcional).">comentario previo</textarea>
              </div>
              <div class="col-lg-10">
                <textarea name="immediateCode" id="immediateCode" class="completeWidth" style="display: none;"></textarea>
                ${cmBlock}
              </div>
              ${extraTextarea}
              <button id="submit-btn" type="submit">Enviar</button>
            </form>
            <script>
              (() => {
                const backing = document.getElementById('immediateCode');
                const cmDiv = document.querySelector('.CodeMirror');
                const cmTa = cmDiv?.querySelector('textarea');
                const fileRadio = document.getElementById('sentCodeFile');
                const inlineRadio = document.getElementById('inlineSentCode');
                const form = document.getElementById('real-send-form');
                let doc = '${initialDoc}';
                let readOnly = !inlineRadio.checked;
                let selectedAll = false;
                let pendingPoll = null;
                function syncReadOnly() {
                  readOnly = !inlineRadio.checked;
                }
                fileRadio.addEventListener('change', syncReadOnly);
                inlineRadio.addEventListener('change', syncReadOnly);
                function ingestFromTextarea() {
                  if (readOnly || !cmTa) return;
                  let v = cmTa.value;
                  // Simulación fiel de CodeMirror 3.18.1: recorta 1 salto de línea final al pegar.
                  if (v.endsWith('\\n')) v = v.slice(0, -1);
                  if (selectedAll || doc.length === 0) {
                    doc = v;
                  } else {
                    doc = doc + v;
                  }
                  selectedAll = false;
                }
                if (cmTa) {
                  cmTa.addEventListener('keydown', (e) => {
                    if (e.ctrlKey && (e.key === 'a' || e.key === 'A')) {
                      setTimeout(() => {
                        cmTa.value = doc;
                        cmTa.selectionStart = 0;
                        cmTa.selectionEnd = doc.length;
                        selectedAll = true;
                      }, 10);
                    }
                  });
                  cmTa.addEventListener('paste', () => {
                    // CM 3.18.1 ignora ClipboardEvent.clipboardData sintético; espera fastPoll sobre cmTa.value.
                    clearTimeout(pendingPoll);
                    pendingPoll = setTimeout(ingestFromTextarea, 40);
                  });
                  cmTa.addEventListener('input', () => {
                    clearTimeout(pendingPoll);
                    pendingPoll = setTimeout(ingestFromTextarea, 40);
                  });
                }
                // Listener bubble de submit que vuelca el documento al textarea oculto antes de formdata.
                form.addEventListener('submit', () => {
                  backing.value = doc;
                }, false);
                window.__cmMock = {
                  getDoc: () => doc,
                  setDoc: (v) => { doc = v; },
                  isReadOnly: () => readOnly,
                };
              })();
            </script>
          </body></html>`;
      } else {
        html = `<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Enviar ${id}</title></head>
          <body>
            <form action="/problem/submit" method="POST">
              <input type="hidden" name="problemId" value="${id}">
              <select name="language">
                <option value="c">C</option>
                <option value="cpp">C++</option>
                <option value="java">Java</option>
              </select>
              <textarea name="code"></textarea>
              <button type="submit">Enviar</button>
            </form>
          </body></html>`;
      }

      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
      res.end(html);
      return;
    }

    if (url.pathname === '/statistics/submissions.php') {
      const id = url.searchParams.get('id') || '116';
      const html = `<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Envíos públicos</title></head>
        <body><h1>Listado público de envíos (${id})</h1><p>No es submission.php</p></body></html>`;
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
      res.end(html);
      return;
    }

    if (url.pathname === '/problem/submission.php') {
      const id = url.searchParams.get('id');
      const html = `<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Envío ${id}</title></head>
        <body>
          <h1>Envío ${id}</h1>
          <p class="verdict">AC (simulado - NO debe parsearse)</p>
          <pre class="ce-private">CE privada simulada - NO debe enviarse</pre>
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
        s8,
        close: () => new Promise((done) => server.close(done)),
      });
    });
  });
}

function createLabExtensionCopy(bridgeOrigin, judgeOrigin) {
  const tempRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'algora-bridge-ext-'));
  fs.cpSync(EXTENSION_DIR, tempRoot, {
    recursive: true,
    filter: (src) => !src.includes(`${path.sep}tests`),
  });

  // Sonda de laboratorio únicamente en la copia temporal para verificar TRUSTED_CONTEXTS
  // dentro del mundo ISOLATED real del content script (no modifica extension/src/).
  const probeScriptPath = path.join(tempRoot, 'lab_storage_probe.js');
  fs.writeFileSync(
    probeScriptPath,
    `(() => {
      async function probeArea(area) {
        try {
          if (!chrome.storage || !chrome.storage[area]) {
            return 'UNAVAILABLE';
          }
          await chrome.storage[area].get(null);
          return 'ALLOWED';
        } catch (err) {
          return 'BLOCKED:' + String(err);
        }
      }
      Promise.all([probeArea('session'), probeArea('local')]).then(([session, local]) => {
        document.documentElement.dataset.probeSession = session;
        document.documentElement.dataset.probeLocal = local;
      });
    })();`,
  );

  const manifestPath = path.join(tempRoot, 'manifest.json');
  // Solo tipos de evento y tiempos en la copia de laboratorio, sin cuerpos ni identificadores.
  const sw = path.join(tempRoot, 'src/service_worker.js');
  fs.appendFileSync(sw, `
    globalThis.labTrace = [['boot', Date.now()]];
    chrome.runtime.onMessage.addListener(({type, receipt}) => {
      labTrace.push([type, Date.now(), Boolean(receipt)]);
    });
    chrome.storage.onChanged.addListener((changes) => {
      for (const {newValue} of Object.values(changes)) {
        if (newValue?.state) labTrace.push(['stored:' + newValue.state, Date.now()]);
      }
    });
  `);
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
      js: ['src/content_send.js', 'lab_storage_probe.js'],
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

async function waitFor(predicate, { timeoutMs = 8000, intervalMs = 100, label = 'condition' } = {}) {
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
  }, { label: 'target del popup MV3 real' });

  const { sessionId } = await cdp.send('Target.attachToTarget', {
    targetId,
    flatten: false,
  });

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
      if (payload.error) {
        reject(new Error(payload.error.message || JSON.stringify(payload.error)));
      } else {
        resolve(payload.result);
      }
    }
  };
  cdp.on('Target.receivedMessageFromTarget', onMessage);

  async function evaluate(fn, arg) {
    const expression =
      arg === undefined
        ? `(${fn.toString()})()`
        : `(${fn.toString()})(${JSON.stringify(arg)})`;
    const id = nextId++;
    const resultPromise = new Promise((resolve, reject) => {
      pending.set(id, { resolve, reject });
    });
    await cdp.send('Target.sendMessageToTarget', {
      sessionId,
      message: JSON.stringify({
        id,
        method: 'Runtime.evaluate',
        params: {
          expression,
          awaitPromise: true,
          returnByValue: true,
        },
      }),
    });
    const res = await resultPromise;
    if (res.exceptionDetails) {
      throw new Error(res.exceptionDetails.text || 'Error en evaluación del popup');
    }
    return res.result?.value;
  }

  async function close() {
    cdp.off('Target.receivedMessageFromTarget', onMessage);
    await cdp.send('Target.closeTarget', { targetId }).catch(() => {});
    await cdp.detach().catch(() => {});
  }

  await waitFor(
    async () => evaluate(() => document.body?.dataset?.popupReady === 'true'),
    { label: 'popup inicializado' },
  );

  return { evaluate, close };
}

async function runSuiteForBrowser({ name, executablePath }) {
  console.log(
    `\n=== Ejecutando suite MV3 en ${name} (${executablePath || 'bundled chromium'}) ===`,
  );
  const bridge = await startMockBridge();
  const judge = await startMockJudge();
  const extDir = createLabExtensionCopy(bridge.origin, judge.origin);
  const userDataDir = fs.mkdtempSync(path.join(os.tmpdir(), 'algora-bridge-profile-'));

  let context;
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

    let [serviceWorker] = context.serviceWorkers();
    if (!serviceWorker) {
      serviceWorker = await context.waitForEvent('serviceworker', { timeout: 10000 });
    }
    const extensionId = new URL(serviceWorker.url()).host;
    const popupUrl = `chrome-extension://${extensionId}/popup.html`;

    // ------------------------------------------------------------
    // 1. Verificar TRUSTED_CONTEXTS: esperar a que el SW complete setAccessLevel (vía SEND_PAGE_READY)
    //    y confirmar que el content script ISOLATED NO puede leer ni storage.session ni storage.local
    // ------------------------------------------------------------
    const tab1 = await context.newPage();
    await tab1.goto(`${judge.origin}/problem/send.php?id=116`, { waitUntil: 'domcontentloaded' });
    await waitFor(async () => {
      const entry = await findTabEntryByProblem(serviceWorker, '116');
      return entry?.pageState === 'FORM_READY';
    }, { label: 'tab1 FORM_READY (setAccessLevel aplicado)' });

    // Recargar para asegurar que la sonda se ejecuta con TRUSTED_CONTEXTS ya aplicado
    await tab1.reload({ waitUntil: 'domcontentloaded' });
    await waitFor(async () => {
      const attrs = await tab1.evaluate(() => ({
        session: document.documentElement.dataset.probeSession,
        local: document.documentElement.dataset.probeLocal,
      }));
      return Boolean(attrs.session && attrs.local);
    }, { label: 'sonda TRUSTED_CONTEXTS en mundo ISOLATED' });

    const probeResult = await tab1.evaluate(() => ({
      session: document.documentElement.dataset.probeSession,
      local: document.documentElement.dataset.probeLocal,
    }));
    assert.notEqual(probeResult.session, 'ALLOWED', `content script pudo leer storage.session: ${probeResult.session}`);
    assert.notEqual(probeResult.local, 'ALLOWED', `content script pudo leer storage.local: ${probeResult.local}`);

    // Verificar también que popup.html abierto como pestaña normal (sender.tab definido) es rechazado
    const spoofPopupTab = await context.newPage();
    await spoofPopupTab.goto(popupUrl, { waitUntil: 'domcontentloaded' });
    const tabPopupRejection = await spoofPopupTab.evaluate(async () =>
      chrome.runtime.sendMessage({ type: 'STATUS' }),
    );
    assert.equal(tabPopupRejection.ok, false);
    assert.equal(tabPopupRejection.error, 'TAB_SENDER_FORBIDDEN');
    await spoofPopupTab.close();
    console.log(
      `[${name}] 1/5 OK: TRUSTED_CONTEXTS bloquea content script y TAB_SENDER_FORBIDDEN bloquea popup en pestaña`,
    );

    // ------------------------------------------------------------
    // 2. Pairing -> fetch pending -> entrega explícita desde popup REAL -> sin auto-submit -> envío humano -> candidato
    // ------------------------------------------------------------
    const code116 = 'public class Solution { public static void main(String[] a) {} }';
    bridge.state.intents.set('intent-116', {
      id: 'intent-116',
      problemId: '116',
      language: 'JAVA',
      version: 1,
      sourceCode: code116,
    });
    bridge.state.pendingIntent = {
      id: 'intent-116',
      problemId: 116,
      language: 'JAVA',
      codeSha256: sha256(code116),
      codeBytes: Buffer.byteLength(code116, 'utf8'),
      state: 'PREPARED',
      version: 1,
      expiresAt: new Date(Date.now() + 10 * 60 * 1000).toISOString(),
    };

    const popup1 = await attachPopupDriver(context, tab1, serviceWorker, extensionId);
    await waitFor(async () => {
      const originTxt = await popup1.evaluate(() => document.getElementById('bridge-origin')?.textContent);
      return originTxt === bridge.origin;
    }, { label: 'popup inicializado con bridgeOrigin' });

    // Emparejar usando el formulario real del popup
    await popup1.evaluate(() => {
      const input = document.getElementById('pairing-code');
      input.value = 'LAB-1234';
      input.dispatchEvent(new Event('input', { bubbles: true }));
      document.getElementById('pair-btn').dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
    });
    await waitFor(async () => {
      const badge = await popup1.evaluate(() => document.getElementById('pair-badge')?.textContent);
      return badge === 'Vinculada';
    }, { label: 'estado vinculada en popup real' });

    // Confirmar que ningún secreto fue a storage.local
    const localKeys = await serviceWorker.evaluate(async () => {
      const all = await chrome.storage.local.get(null);
      return Object.keys(all);
    });
    assert.deepEqual(localKeys, [], 'storage.local debe permanecer completamente vacío');

    // H-01: handlePair limpió session:tab:* previos; recargar tab1 para registrar SEND_PAGE_READY en la nueva sesión
    const staleAfterPair = await findTabEntryByProblem(serviceWorker, '116');
    assert.equal(staleAfterPair, null, 'handlePair debe limpiar session:tab:* de antes de emparejar');
    await popup1.close();
    await tab1.reload({ waitUntil: 'domcontentloaded' });
    await waitFor(async () => {
      const entry = await findTabEntryByProblem(serviceWorker, '116');
      return entry?.pageState === 'FORM_READY';
    }, { label: 'tab1 FORM_READY tras pairing' });

    const popup1After = await attachPopupDriver(context, tab1, serviceWorker, extensionId);
    await waitFor(async () => {
      const badge = await popup1After.evaluate(() => document.getElementById('pair-badge')?.textContent);
      return badge === 'Vinculada';
    }, { label: 'popup reabierto vinculado' });

    // Buscar intento pendiente y verificar que NO muestra el código fuente
    await popup1After.evaluate(() => {
      document.getElementById('fetch-btn').dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
    });
    await waitFor(async () => {
      const txt = await popup1After.evaluate(() => document.body.textContent || '');
      return txt.includes('intent-116') && txt.includes('116');
    }, { label: 'intento pendiente visible' });
    const popupText = await popup1After.evaluate(() => document.body.textContent || '');
    assert.equal(popupText.includes('public class Solution'), false, 'El popup no debe mostrar el código fuente');
    assert.match(popupText, /no prueba por sí solo/i);
    assert.match(popupText, /D\+/);

    // El botón Preparar debe estar deshabilitado antes de confirmar el aviso visible
    const disabledBefore = await popup1After.evaluate(() => document.getElementById('deliver-btn')?.disabled);
    assert.equal(disabledBefore, true, 'El botón debe estar deshabilitado antes de confirmar aviso');

    // Confirmar aviso y pulsar el botón humano real «Preparar formulario en esta pestaña»
    await popup1After.evaluate(() => {
      const cb = document.getElementById('confirm-disclosure');
      cb.checked = true;
      cb.dispatchEvent(new Event('change', { bubbles: true }));
    });
    await waitFor(async () => {
      return !(await popup1After.evaluate(() => document.getElementById('deliver-btn')?.disabled));
    }, { label: 'botón preparar habilitado tras aviso' });
    await popup1After.evaluate(() => {
      document.getElementById('deliver-btn').dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
    });

    await waitFor(async () => (await tab1.locator('#code').inputValue()) === code116, {
      label: 'textarea rellenada desde popup real',
    });

    // Verificar textarea rellena, select seleccionado, hidden CSRF intacto y SIN auto-submit
    assert.equal(await tab1.locator('#code').inputValue(), code116);
    assert.equal(await tab1.locator('#lang').inputValue(), 'java');
    assert.equal(await tab1.locator('input[name="csrf"]').inputValue(), 'CSRF-KEEP-ME');
    assert.equal(judge.submissions.length, 0, 'Nunca debe haber auto-submit');
    assert.equal(bridge.state.claimCountById.get('intent-116'), 1, 'El claim debe ejecutarse una sola vez');
    await popup1After.close();

    // Simular envío humano real
    await tab1.getByRole('button', { name: 'Enviar' }).click();
    await waitFor(async () => tab1.url().includes('/problem/submission.php?id=9007199254740993'), {
      label: 'navegación a submission.php',
    });
    await waitFor(async () => bridge.state.candidates.length >= 1, {
      label: 'SUBMISSION_CANDIDATE recibido en puente',
    });

    const firstCandidate = bridge.state.candidates[0];
    assert.equal(firstCandidate.remoteId, '9007199254740993');
    assert.equal(firstCandidate.change, 'UNCHANGED');
    assert.equal(firstCandidate.version, 2);
    assert.equal(typeof firstCandidate.eventId, 'string');
    assert.equal(JSON.stringify(firstCandidate).includes('PROBADO'), false);
    assert.equal(JSON.stringify(firstCandidate).includes('JUEZ_OFICIAL'), false);
    assert.equal(JSON.stringify(firstCandidate).includes('CE privada'), false);
    assert.equal(judge.submissions[0].code, code116);
    console.log(`[${name}] 2/5 OK: pairing limpia tabs previos, claim único, sin auto-submit y candidato exacto`);

    // ------------------------------------------------------------
    // 3. Caso adversarial: formdata mutado (A visible, juez recibe B)
    //    + H-02: mismatch pending.problemId !== tab.problemId bloquea claim sin consumirlo
    // ------------------------------------------------------------
    const codeA = 'int main() { /* CODE_A_INTENDED */ return 0; }';
    bridge.state.intents.set('intent-200', {
      id: 'intent-200',
      problemId: '200',
      language: 'CPP',
      version: 1,
      sourceCode: codeA,
    });
    bridge.state.intents.set('intent-999', {
      id: 'intent-999',
      problemId: '999',
      language: 'JAVA',
      version: 1,
      sourceCode: 'public class Wrong {}',
    });

    const tabAdv = await context.newPage();
    await tabAdv.goto(`${judge.origin}/problem/send.php?id=200`, { waitUntil: 'domcontentloaded' });
    await waitFor(async () => {
      const entry = await findTabEntryByProblem(serviceWorker, '200');
      return entry?.pageState === 'FORM_READY';
    }, { label: 'tabAdv FORM_READY' });

    const tabAdvEntry = await findTabEntryByProblem(serviceWorker, '200');
    const tabAdvId = tabAdvEntry.tabId;

    // Primero probar mismatch pending (999 vs tab 200)
    bridge.state.pendingIntent = {
      id: 'intent-999',
      problemId: 999,
      language: 'JAVA',
      state: 'PREPARED',
      version: 1,
    };
    const popupAdv = await attachPopupDriver(context, tabAdv, serviceWorker, extensionId);
    const fetchedWrong = await popupAdv.evaluate(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
    assert.equal(fetchedWrong.ok, true);
    const mismatchRes = await popupAdv.evaluate(async ({ intentId, tabId }) => {
      return chrome.runtime.sendMessage({
        type: 'DELIVER_INTENT',
        intentId,
        tabId,
        acknowledgeDisclosure: true,
      });
    }, { intentId: 'intent-999', tabId: tabAdvId });
    assert.equal(mismatchRes.ok, false);
    assert.equal(mismatchRes.error, 'PENDING_INTENT_MISMATCH');
    assert.equal(bridge.state.claimCountById.get('intent-999') || 0, 0, 'Mismatch no debe consumir claim');

    // Ahora cargar pending correcto para 200 y ejecutar el caso adversarial
    bridge.state.pendingIntent = {
      id: 'intent-200',
      problemId: 200,
      language: 'CPP',
      state: 'PREPARED',
      version: 1,
    };
    await popupAdv.evaluate(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
    const advDelivery = await popupAdv.evaluate(async ({ intentId, tabId }) => {
      return chrome.runtime.sendMessage({
        type: 'DELIVER_INTENT',
        intentId,
        tabId,
        acknowledgeDisclosure: true,
      });
    }, { intentId: 'intent-200', tabId: tabAdvId });
    await popupAdv.close();
    assert.equal(advDelivery.ok, true);
    assert.equal(await tabAdv.locator('#code').inputValue(), codeA);
    assert.equal(await tabAdv.locator('#lang').inputValue(), 'cpp');

    await tabAdv.getByRole('button', { name: 'Enviar' }).click();
    await waitFor(async () => bridge.state.candidates.length >= 2, {
      label: 'candidato adversarial recibido',
    });

    const advSubmission = judge.submissions.find((s) => s.problemId === '200');
    assert.equal(advSubmission.code, 'CODE_B_MUTATED_BY_PAGE');
    const advCandidate = bridge.state.candidates.find((c) => c.remoteId === '9007199254740994');
    assert.ok(advCandidate, 'Debe reportarse candidato adversarial');
    assert.equal(advCandidate.change, 'UNCHANGED'); // El textarea seguía A aunque formdata mutó a B
    assert.equal('verdict' in advCandidate, false);
    assert.equal(JSON.stringify(advCandidate).includes('PROBADO'), false);
    assert.equal(JSON.stringify(advCandidate).includes('JUEZ_OFICIAL'), false);
    console.log(`[${name}] 3/5 OK: adversarial formdata mutado no afirma PROBADO ni veredicto`);
    await tabAdv.close();
    await waitFor(async () => (await findTabEntryByProblem(serviceWorker, '200')) === null, {
      label: 'limpieza tabAdv tras close',
    });

    // 3b. QA-P2-2 + P2-3: editar textarea antes de enviar produce change=CHANGED; navegar sin submit NO llama /observed
    const codeMod = 'int main() { /* ORIG_A */ return 0; }';
    bridge.state.intents.set('intent-201', {
      id: 'intent-201', problemId: '200', language: 'CPP', version: 1, sourceCode: codeMod,
    });
    const tabMod = await context.newPage();
    await tabMod.goto(`${judge.origin}/problem/send.php?id=200`, { waitUntil: 'domcontentloaded' });
    await waitFor(async () => (await findTabEntryByProblem(serviceWorker, '200'))?.pageState === 'FORM_READY', { label: 'tabMod ready' });
    const entryMod = await findTabEntryByProblem(serviceWorker, '200');
    bridge.state.pendingIntent = { id: 'intent-201', problemId: 200, language: 'CPP', state: 'PREPARED', version: 1 };
    const popupMod = await attachPopupDriver(context, tabMod, serviceWorker, extensionId);
    await popupMod.evaluate(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
    await popupMod.evaluate(async ({ intentId, tabId }) => chrome.runtime.sendMessage({
      type: 'DELIVER_INTENT', intentId, tabId, acknowledgeDisclosure: true,
    }), { intentId: 'intent-201', tabId: entryMod.tabId });
    await popupMod.close();
    await tabMod.locator('#code').fill('int main() { /* EDITED_BY_USER */ return 1; }');
    const beforeModCount = bridge.state.candidates.length;
    await tabMod.getByRole('button', { name: 'Enviar' }).click();
    await waitFor(async () => bridge.state.candidates.length > beforeModCount, { label: 'candidato CHANGED recibido' });
    const modCandidate = bridge.state.candidates[bridge.state.candidates.length - 1];
    assert.equal(modCandidate.change, 'CHANGED', 'Editar textarea antes de enviar debe reportar CHANGED');
    await tabMod.close();
    await waitFor(async () => (await findTabEntryByProblem(serviceWorker, '200')) === null, {
      label: 'limpieza tabMod tras close',
    });

    // P2-3: navegación directa desde DELIVERED a submission.php SIN submit -> 0 llamadas a /observed
    bridge.state.intents.set('intent-202', {
      id: 'intent-202', problemId: '200', language: 'CPP', version: 1, sourceCode: codeMod,
    });
    const tabNoSub = await context.newPage();
    await tabNoSub.goto(`${judge.origin}/problem/send.php?id=200`, { waitUntil: 'domcontentloaded' });
    await waitFor(async () => (await findTabEntryByProblem(serviceWorker, '200'))?.pageState === 'FORM_READY', { label: 'tabNoSub ready' });
    const entryNoSub = await findTabEntryByProblem(serviceWorker, '200');
    bridge.state.pendingIntent = { id: 'intent-202', problemId: 200, language: 'CPP', state: 'PREPARED', version: 1 };
    const popupNoSub = await attachPopupDriver(context, tabNoSub, serviceWorker, extensionId);
    await popupNoSub.evaluate(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
    await popupNoSub.evaluate(async ({ intentId, tabId }) => chrome.runtime.sendMessage({
      type: 'DELIVER_INTENT', intentId, tabId, acknowledgeDisclosure: true,
    }), { intentId: 'intent-202', tabId: entryNoSub.tabId });
    await popupNoSub.close();
    const beforeNoSub = bridge.state.candidates.length;
    await tabNoSub.evaluate(() => {
      const form = document.querySelector('form');
      form.dispatchEvent(new SubmitEvent('submit', { bubbles: true }));
      form.addEventListener('submit', e => e.preventDefault(), { once: true });
    });
    await tabNoSub.getByRole('button', { name: 'Enviar' }).click();
    await tabNoSub.evaluate(() => {
      const key = `algora:s8:${navigation.currentEntry.id}`;
      if (sessionStorage.getItem(key)) throw Error('Referencia sin envío');
      sessionStorage.setItem(key, crypto.randomUUID());
    });
    await tabNoSub.goto(`${judge.origin}/problem/submission.php?id=9007199254740998`, { waitUntil: 'domcontentloaded' });
    await waitFor(async () => {
      const all = await serviceWorker.evaluate(async () => chrome.storage.session.get(null));
      return Object.values(all).some((v) => v && v.remoteId === '9007199254740998');
    }, { label: 'candidato sin submit guardado en local' });
    assert.equal(bridge.state.candidates.length, beforeNoSub, 'Navegar sin submit NO debe llamar /observed');
    const unlinked = await serviceWorker.evaluate(async key => (await chrome.storage.session.get(key))[key],
      `session:tab:${entryNoSub.tabId}`);
    assert.equal(unlinked.intentId, null);
    assert.equal(unlinked.submitObservedAt, null);
    assert.equal(bridge.state.requests.some(r => r.pathname.endsWith('/intent-202/observed')), false);
    await tabNoSub.close();

    // ------------------------------------------------------------
    // 4. Fallback D+ en login, CAPTCHA y formulario desconocido
    // ------------------------------------------------------------
    const cases = [
      { id: '301', expected: 'LOGIN_REQUIRED' },
      { id: '302', expected: 'CHALLENGE_DETECTED' },
      { id: '303', expected: 'UNKNOWN_FORM' },
    ];
    for (const tc of cases) {
      const p = await context.newPage();
      await p.goto(`${judge.origin}/problem/send.php?id=${tc.id}`, { waitUntil: 'domcontentloaded' });
      await waitFor(async () => {
        const entry = await findTabEntryByProblem(serviceWorker, tc.id);
        return entry?.pageState === tc.expected;
      }, { label: `clasificación ${tc.expected} en problema ${tc.id}` });
      await p.close();
    }
    console.log(`[${name}] 4/5 OK: clasificación LOGIN_REQUIRED, CHALLENGE_DETECTED y UNKNOWN_FORM`);

    // ------------------------------------------------------------
    // 4b. Contraste clean-room Sync v2.0 -> casos independientes S1–S9
    // ------------------------------------------------------------
    // S1 (501): dual textarea (code + comment) + etiqueta "C (gcc 11)"
    const code501 = 'int main(void) { /* S1_C_GCC */ return 0; }';
    bridge.state.intents.set('intent-501', {
      id: 'intent-501', problemId: '501', language: 'C', version: 1, sourceCode: code501,
    });
    const tab501 = await context.newPage();
    await tab501.goto(`${judge.origin}/problem/send.php?id=501`, { waitUntil: 'domcontentloaded' });
    await waitFor(async () => (await findTabEntryByProblem(serviceWorker, '501'))?.pageState === 'FORM_READY', {
      label: 'S1 501 FORM_READY',
    });
    const entry501 = await findTabEntryByProblem(serviceWorker, '501');
    bridge.state.pendingIntent = { id: 'intent-501', problemId: 501, language: 'C', state: 'PREPARED', version: 1 };
    const popup501 = await attachPopupDriver(context, tab501, serviceWorker, extensionId);
    await popup501.evaluate(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
    const res501 = await popup501.evaluate(async ({ intentId, tabId }) => chrome.runtime.sendMessage({
      type: 'DELIVER_INTENT', intentId, tabId, acknowledgeDisclosure: true,
    }), { intentId: 'intent-501', tabId: entry501.tabId });
    await popup501.close();
    assert.equal(res501.ok, true, `S1 fallo: ${JSON.stringify(res501)}`);
    assert.equal(await tab501.locator('#code').inputValue(), code501);
    assert.equal(await tab501.locator('#comment').inputValue(), 'nota del usuario', 'No debe tocar comentario');
    assert.equal(await tab501.locator('#lang').inputValue(), '1');
    const before501 = bridge.state.candidates.length;
    await tab501.getByRole('button', { name: 'Enviar' }).click();
    await waitFor(async () => bridge.state.candidates.length > before501, { label: 'S1 candidato recibido' });
    assert.equal(bridge.state.candidates[bridge.state.candidates.length - 1].change, 'UNCHANGED');
    await tab501.close();

    // S2 (502), S5 (505), S7 (507): clasificación estricta
    for (const tc of [
      { id: '502', expected: 'UNKNOWN_FORM' },
      { id: '505', expected: 'LOGIN_REQUIRED' },
      { id: '507', expected: 'UNKNOWN_FORM' },
    ]) {
      const p = await context.newPage();
      await p.goto(`${judge.origin}/problem/send.php?id=${tc.id}`, { waitUntil: 'domcontentloaded' });
      await waitFor(async () => (await findTabEntryByProblem(serviceWorker, tc.id))?.pageState === tc.expected, {
        label: `clasificación ${tc.expected} en ${tc.id}`,
      });
      await p.close();
    }

    // S3 (503): adjuntar archivo tras rellenar -> debe reportar CHANGED
    const code503 = 'public class solution { /* S3 */ }';
    bridge.state.intents.set('intent-503', {
      id: 'intent-503', problemId: '503', language: 'JAVA', version: 1, sourceCode: code503,
    });
    const tab503 = await context.newPage();
    await tab503.goto(`${judge.origin}/problem/send.php?id=503`, { waitUntil: 'domcontentloaded' });
    await waitFor(async () => (await findTabEntryByProblem(serviceWorker, '503'))?.pageState === 'FORM_READY', {
      label: 'S3 503 FORM_READY',
    });
    const entry503 = await findTabEntryByProblem(serviceWorker, '503');
    bridge.state.pendingIntent = { id: 'intent-503', problemId: 503, language: 'JAVA', state: 'PREPARED', version: 1 };
    const popup503 = await attachPopupDriver(context, tab503, serviceWorker, extensionId);
    await popup503.evaluate(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
    const res503 = await popup503.evaluate(async ({ intentId, tabId }) => chrome.runtime.sendMessage({
      type: 'DELIVER_INTENT', intentId, tabId, acknowledgeDisclosure: true,
    }), { intentId: 'intent-503', tabId: entry503.tabId });
    await popup503.close();
    assert.equal(res503.ok, true);
    await tab503.locator('#file-input').setInputFiles({
      name: 'solution.java', mimeType: 'text/plain', buffer: Buffer.from('class Other {}'),
    });
    const before503 = bridge.state.candidates.length;
    await tab503.getByRole('button', { name: 'Enviar' }).click();
    await waitFor(async () => bridge.state.candidates.length > before503, { label: 'S3 candidato recibido' });
    assert.equal(bridge.state.candidates[bridge.state.candidates.length - 1].change, 'CHANGED',
      'Adjuntar archivo tras rellenar debe reportar CHANGED');
    await tab503.close();

    // S4 (504): archivo ya adjunto antes de rellenar -> fail-closed FILE_INPUT_OCCUPIED
    const code504 = 'public class solution { /* S4 */ }';
    bridge.state.intents.set('intent-504', {
      id: 'intent-504', problemId: '504', language: 'JAVA', version: 1, sourceCode: code504,
    });
    const tab504 = await context.newPage();
    await tab504.goto(`${judge.origin}/problem/send.php?id=504`, { waitUntil: 'domcontentloaded' });
    await waitFor(async () => (await findTabEntryByProblem(serviceWorker, '504'))?.pageState === 'FORM_READY', {
      label: 'S4 504 FORM_READY',
    });
    await tab504.locator('#file-input').setInputFiles({
      name: 'existing.java', mimeType: 'text/plain', buffer: Buffer.from('class Existing {}'),
    });
    const entry504 = await findTabEntryByProblem(serviceWorker, '504');
    bridge.state.pendingIntent = { id: 'intent-504', problemId: 504, language: 'JAVA', state: 'PREPARED', version: 1 };
    const popup504 = await attachPopupDriver(context, tab504, serviceWorker, extensionId);
    await popup504.evaluate(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
    const res504 = await popup504.evaluate(async ({ intentId, tabId }) => chrome.runtime.sendMessage({
      type: 'DELIVER_INTENT', intentId, tabId, acknowledgeDisclosure: true,
    }), { intentId: 'intent-504', tabId: entry504.tabId });
    await popup504.close();
    assert.equal(res504.ok, false);
    assert.equal(res504.error, 'FILE_INPUT_OCCUPIED');
    assert.equal(await tab504.locator('#code').inputValue(), '');
    await tab504.close();

    // S6 (506): dos opciones C++ -> AMBIGUOUS_LANGUAGE_OPTION
    const code506 = 'int main() { /* S6 */ return 0; }';
    bridge.state.intents.set('intent-506', {
      id: 'intent-506', problemId: '506', language: 'CPP', version: 1, sourceCode: code506,
    });
    const tab506 = await context.newPage();
    await tab506.goto(`${judge.origin}/problem/send.php?id=506`, { waitUntil: 'domcontentloaded' });
    await waitFor(async () => (await findTabEntryByProblem(serviceWorker, '506'))?.pageState === 'FORM_READY', {
      label: 'S6 506 FORM_READY',
    });
    const entry506 = await findTabEntryByProblem(serviceWorker, '506');
    bridge.state.pendingIntent = { id: 'intent-506', problemId: 506, language: 'CPP', state: 'PREPARED', version: 1 };
    const popup506 = await attachPopupDriver(context, tab506, serviceWorker, extensionId);
    await popup506.evaluate(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
    const res506 = await popup506.evaluate(async ({ intentId, tabId }) => chrome.runtime.sendMessage({
      type: 'DELIVER_INTENT', intentId, tabId, acknowledgeDisclosure: true,
    }), { intentId: 'intent-506', tabId: entry506.tabId });
    await popup506.close();
    assert.equal(res506.ok, false);
    assert.equal(res506.error, 'AMBIGUOUS_LANGUAGE_OPTION');
    assert.equal(await tab506.locator('#code').inputValue(), '');
    await tab506.close();

    // S8: detener de verdad el trabajador en cada combinación, sin retrasar el clic.
    async function checkS8(intentId, delay, change) {
      judge.s8.delay = delay;
      const code508 = 'int main() { /* S8_SW_STOP */ return 0; }';
      bridge.state.intents.set(intentId, {
        id: intentId, problemId: '508', language: 'CPP', version: 1, sourceCode: code508,
      });
      const tab508 = await context.newPage();
      await tab508.goto(`${judge.origin}/problem/send.php?id=508`, { waitUntil: 'domcontentloaded' });
      await waitFor(async () => (await findTabEntryByProblem(serviceWorker, '508'))?.pageState === 'FORM_READY', {
        label: 'S8 508 FORM_READY',
      });
      const entry508 = await findTabEntryByProblem(serviceWorker, '508');
      bridge.state.pendingIntent = { id: intentId, problemId: 508, language: 'CPP', state: 'PREPARED', version: 1 };
      const popup508 = await attachPopupDriver(context, tab508, serviceWorker, extensionId);
      await popup508.evaluate(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
      const res508 = await popup508.evaluate(async ({ intentId, tabId }) => chrome.runtime.sendMessage({
        type: 'DELIVER_INTENT', intentId, tabId, acknowledgeDisclosure: true,
      }), { intentId, tabId: entry508.tabId });
      await popup508.close();
      assert.equal(res508.ok, true);
      if (change === 'CHANGED') await tab508.locator('#code').fill(`${code508} // edit`);
      const preCancel = judge.submissions.length;
      const preCandidate = bridge.state.candidates.length;
      await tab508.evaluate(() => {
        document.querySelector('form').addEventListener('submit', (e) => {
          e.preventDefault();
          document.body.dataset.cancelled = 'yes';
        }, { once: true });
      });
      await tab508.getByRole('button', { name: 'Enviar' }).click();
      assert.equal(await tab508.evaluate(() => document.body.dataset.cancelled), 'yes');
      assert.equal(judge.submissions.length, preCancel);
      assert.equal(bridge.state.candidates.length, preCandidate);
      assert.equal(await tab508.evaluate(() => Object.keys(sessionStorage).some((k) => k.startsWith('algora:s8:'))), false);

      // Otra pestaña hereda sessionStorage del origen, pero no la entrega del SW.
      const copied = context.waitForEvent('page');
      await tab508.evaluate(() => {
        sessionStorage.setItem(`algora:s8:${navigation.currentEntry.id}`, crypto.randomUUID());
        window.open('/problem/submission.php?id=90201', '_blank');
      });
      const other = await copied;
      await other.waitForLoadState('domcontentloaded');
      await waitFor(async () => serviceWorker.evaluate(async () => {
        const all = await chrome.storage.session.get(null);
        return Object.values(all).some((x) => x?.remoteId === '90201' && x.intentId === null);
      }), { label: 'S8 copia sin entrega' });
      assert.equal(bridge.state.candidates.length, preCandidate);
      assert.equal(judge.submissions.length, preCancel);
      await other.close();
      await tab508.bringToFront();

      const beforePosts = judge.submissions.length;

      const cdpS8 = await context.newCDPSession(tab508);
      await cdpS8.send('ServiceWorker.enable');
      const swStatusesS8 = [];
      const onSwS8 = (ev) => {
        for (const v of ev.versions || []) {
          if (v.scriptURL && v.scriptURL.includes(extensionId)) swStatusesS8.push(v.runningStatus);
        }
      };
      cdpS8.on('ServiceWorker.workerVersionUpdated', onSwS8);
      const { targetInfos: targetsS8 } = await cdpS8.send('Target.getTargets');
      const swTargetS8 = targetsS8.find((t) => t.type === 'service_worker' && t.url.includes(extensionId));
      assert.ok(swTargetS8, 'Debe existir SW antes de S8');
      await cdpS8.send('Target.closeTarget', { targetId: swTargetS8.targetId });
      await waitFor(async () => swStatusesS8.includes('stopped'), { label: 'S8 SW detenido' });
      const disturbed = change === 'REMOVED' || change === 'INVALID';
      if (disturbed) {
        await tab508.evaluate((mode) => {
          document.querySelector('form').addEventListener('formdata', () => {
            const key = `algora:s8:${navigation.currentEntry.id}`;
            if (!sessionStorage.getItem(key)) return;
            sessionStorage.setItem('test-touched', 'yes');
            if (mode === 'REMOVED') sessionStorage.removeItem(key);
            else sessionStorage.setItem(key, crypto.randomUUID());
          }, { once: true });
        }, change);
      }
      const before508 = bridge.state.candidates.length;
      await tab508.evaluate(() => window.addEventListener('submit', () => console.log('S8 submit', Date.now()), true));
      tab508.on('console', m => { if (m.text().startsWith('S8 submit ')) console.log(m.text()); });
      await tab508.getByRole('button', { name: 'Enviar' }).click();
      await tab508.waitForURL('**/submission.php?id=9007199254741508');
      await waitFor(async () => context.serviceWorkers()[0]?.evaluate(() =>
        globalThis.labTrace?.some(([type]) => type === 'SUBMISSION_CANDIDATE')), { label: 'S8 candidato local' });
      if (disturbed) {
        assert.equal(await tab508.evaluate(() => sessionStorage.getItem('test-touched')), 'yes');
        serviceWorker = context.serviceWorkers()[0];
        await waitFor(async () => serviceWorker.evaluate(async () => {
          const all = await chrome.storage.session.get(null);
          return Object.values(all).some((x) => x?.remoteId === '9007199254741508');
        }), { label: 'S8 candidato tras pérdida de referencia' });
        await tab508.reload();
        await waitFor(async () => !(await findTabEntryByProblem(serviceWorker, '508')), { label: 'S8 fin de entrega' });
        const reports = bridge.state.candidates.slice(preCandidate);
        assert.ok(reports.length <= 1);
        if (reports.length) {
          assert.equal(reports[0].intentId, intentId);
          assert.equal(reports[0].change, 'UNCHANGED');
        }
        assert.equal(judge.submissions.length, preCancel + 1);
        assert.equal(judge.submissions.at(-1).code, code508);
        console.log(`[${name}] S8 ${change} POST=1 observed=${reports.length}`);
        cdpS8.off('ServiceWorker.workerVersionUpdated', onSwS8);
        await cdpS8.detach().catch(() => {});
        await tab508.close();
        return;
      }
      await waitFor(async () => bridge.state.candidates.length > before508, {
        label: 'S8 SW despierta y reporta candidato',
      });
      const cand508 = bridge.state.candidates[bridge.state.candidates.length - 1];
      assert.equal(cand508.remoteId, '9007199254741508');
      assert.equal(cand508.change, change);
      assert.equal(cand508.intentId, intentId);
      assert.equal(cand508.version, 2);
      assert.equal(judge.submissions.length, beforePosts + 1);
      assert.equal(bridge.state.claimCountById.get(intentId), 1);
      assert.equal(await tab508.evaluate(() => Object.keys(sessionStorage).some(k => k.startsWith('algora:s8:'))), false);
      serviceWorker = context.serviceWorkers()[0];
      const result = await findTabEntryByProblem(serviceWorker, '508');
      assert.equal(result.tabId, entry508.tabId);
      assert.equal(result.pairEpoch, entry508.pairEpoch);
      assert.equal(result.receipts, undefined);
      assert.equal('receipt' in cand508, false);
      const trace = await serviceWorker.evaluate(() => globalThis.labTrace);
      assert.ok(trace.some(([type, , receipt]) => type === 'SUBMISSION_CANDIDATE' && receipt));
      const unload = await tab508.evaluate(() => {
        const timing = performance.getEntriesByType('navigation')[0];
        return timing.unloadEventEnd ? Math.round(performance.timeOrigin + timing.unloadEventEnd) : null;
      });
      console.log(`[${name}] S8 stopped → 303 ${delay}ms → ${change}`, { unload, trace });
      await tab508.reload();
      await waitFor(async () => !(await findTabEntryByProblem(serviceWorker, '508')), { label: 'S8 sin reutilización' });
      assert.equal(bridge.state.requests.filter(r => r.pathname.endsWith(`/${intentId}/observed`)).length, 1);
      // Nueva navegación GET con referencia ficticia y posterior vuelta a la página de resultado.
      await tab508.evaluate(() => sessionStorage.setItem(`algora:s8:${navigation.currentEntry.id}`, crypto.randomUUID()));
      await tab508.goto(`${judge.origin}/problem/submission.php?id=90202`);
      await waitFor(async () => serviceWorker.evaluate(async () => {
        const all = await chrome.storage.session.get(null);
        return Object.values(all).some((x) => x?.remoteId === '90202' && x.intentId === null);
      }), { label: 'S8 navegación posterior sin entrega' });
      await tab508.goBack();
      await tab508.waitForURL('**/submission.php?id=9007199254741508');
      await tab508.reload();
      assert.equal(judge.submissions.length, preCancel + 1);
      assert.equal(bridge.state.candidates.length, preCandidate + 1);
      assert.equal(bridge.state.requests.filter((r) => r.pathname.endsWith(`/${intentId}/observed`)).length, 1);
      console.log(`[${name}] S8 ${change} ${delay}ms cancel=0 clone=0 POST=1 observed=1 nav+reload=0`);
      cdpS8.off('ServiceWorker.workerVersionUpdated', onSwS8);
      await cdpS8.detach().catch(() => {});
      await tab508.close();
    }
    for (const delay of [0, 250]) {
      for (const change of ['UNCHANGED', 'CHANGED']) {
        await checkS8(`intent-508-${delay}-${change}`, delay, change);
      }
    }

    await checkS8('intent-508-loss', 0, 'REMOVED');
    await checkS8('intent-508-invalid', 0, 'INVALID');

    // Regresión #154 (#151): duplicación nativa de pestaña con chrome.tabs.duplicate y replay de referencia válida S8.
    async function checkNativeDuplicateAndReplay() {
      serviceWorker = context.serviceWorkers()[0] || serviceWorker;
      const problemId = '508';
      const intentId = 'intent-508-native-replay';
      const code508 = 'int main() { /* NATIVE-DUPLICATE */ return 0; }';
      judge.s8.delay = 0;
      bridge.state.intents.set(intentId, {
        id: intentId, problemId, language: 'CPP', version: 1, sourceCode: code508,
      });
      const tab = await context.newPage();
      await tab.goto(`${judge.origin}/problem/send.php?id=${problemId}`, { waitUntil: 'domcontentloaded' });
      await waitFor(async () => (await findTabEntryByProblem(serviceWorker, problemId))?.pageState === 'FORM_READY',
        { label: '508 native FORM_READY' });
      const entry = await findTabEntryByProblem(serviceWorker, problemId);
      const sendEntryId = await tab.evaluate(() => navigation.currentEntry.id);
      bridge.state.pendingIntent = { id: intentId, problemId: 508, language: 'CPP', state: 'PREPARED', version: 1 };
      const popup = await attachPopupDriver(context, tab, serviceWorker, extensionId);
      await popup.evaluate(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
      const deliveredResponse = await popup.evaluate(async ({ intentId, tabId }) => chrome.runtime.sendMessage({
        type: 'DELIVER_INTENT', intentId, tabId, acknowledgeDisclosure: true,
      }), { intentId, tabId: entry.tabId });
      await popup.close();
      assert.equal(deliveredResponse.ok, true);
      const delivered = await serviceWorker.evaluate(async (tabId) => {
        const all = await chrome.storage.session.get(null);
        return all[`session:tab:${tabId}`];
      }, entry.tabId);
      assert.equal(delivered.state, 'DELIVERED');
      const validReceipt = delivered.receipts.UNCHANGED;
      assert.match(validReceipt, /^[0-9a-f-]{36}$/);
      assert.equal(await tab.evaluate((id) => sessionStorage.getItem(`algora:s8:${id}`), sendEntryId), null);

      async function duplicateNative(tabId, label) {
        const pagePromise = context.waitForEvent('page', { timeout: 8000 });
        const duplicate = await serviceWorker.evaluate(async (id) => {
          const created = await chrome.tabs.duplicate(id);
          return { id: created.id, url: created.url };
        }, tabId);
        const page = await pagePromise;
        await page.waitForLoadState('domcontentloaded').catch(() => {});
        await waitFor(async () => page.url().includes('/problem/'), { label: `duplicada ${label}` });
        console.log(`[${name}] DUP ${label} tab=${duplicate.id} path=${new URL(page.url()).pathname}`);
        return page;
      }

      const beforePosts = judge.submissions.length;
      const beforeCandidates = bridge.state.candidates.length;
      const duplicateSend = await duplicateNative(entry.tabId, 'send-before-submit');
      await duplicateSend.waitForTimeout(500);
      assert.equal(judge.submissions.length, beforePosts);
      assert.equal(bridge.state.candidates.length, beforeCandidates);
      await duplicateSend.close();
      await tab.bringToFront();

      await tab.getByRole('button', { name: 'Enviar' }).click();
      await tab.waitForURL('**/submission.php?id=9007199254741508');
      await waitFor(async () => bridge.state.candidates.length > beforeCandidates,
        { label: '508 candidato correlacionado' });
      assert.equal(judge.submissions.length, beforePosts + 1);
      assert.equal(bridge.state.candidates.at(-1).intentId, intentId);
      assert.equal(bridge.state.candidates.at(-1).change, 'UNCHANGED');
      assert.equal(bridge.state.candidates.at(-1).receipt, undefined);

      const duplicateResult = await duplicateNative(entry.tabId, 'result-after-submit');
      await duplicateResult.waitForTimeout(500);
      assert.equal(judge.submissions.length, beforePosts + 1);
      assert.equal(bridge.state.candidates.length, beforeCandidates + 1);
      await duplicateResult.close();

      await tab.goBack();
      await tab.waitForURL('**/send.php?id=508');
      await tab.waitForTimeout(300);
      // Restaurar el receipt REAL en el mismo entryId (destructuración correcta de objeto).
      const replayEntryId = await tab.evaluate(({ receipt, fallback }) => {
        const current = navigation.currentEntry.id || fallback;
        sessionStorage.setItem(`algora:s8:${current}`, receipt);
        return current;
      }, { receipt: validReceipt, fallback: sendEntryId });
      await tab.evaluate(() => { location.href = '/problem/submission.php?id=90210'; });
      await tab.waitForURL('**/submission.php?id=90210');
      await waitFor(async () => serviceWorker.evaluate(async () => {
        const all = await chrome.storage.session.get(null);
        return Object.values(all).some((value) => value?.remoteId === '90210');
      }), { label: 'replay 90210 procesado sin correlación' });
      await tab.waitForTimeout(500);
      assert.equal(judge.submissions.length, beforePosts + 1);
      assert.equal(bridge.state.candidates.length, beforeCandidates + 1);
      assert.equal(bridge.state.candidates.filter((candidate) => candidate.intentId === intentId).length, 1);
      assert.equal(bridge.state.requests.filter((request) =>
        request.pathname.endsWith(`/${intentId}/observed`)).length, 1);
      assert.equal(bridge.state.candidates.some((candidate) => candidate.remoteId === '90210'), false);
      assert.equal(replayEntryId, sendEntryId, 'El replay debe probarse sobre la misma entryId de send.php');
      console.log(`[${name}] NATIVE duplicateSend=0 duplicateResult=0 POST=1 observed=1 replayEntry=${replayEntryId === sendEntryId} replay90210=0`);
      await tab.close();
    }
    await checkNativeDuplicateAndReplay();

    // S9 (/statistics/submissions.php?id=116): cero candidatos y cero /observed
    const beforeS9 = bridge.state.candidates.length;
    const tabS9 = await context.newPage();
    await tabS9.goto(`${judge.origin}/statistics/submissions.php?id=116`, { waitUntil: 'domcontentloaded' });
    await new Promise((r) => setTimeout(r, 300));
    const s9Session = await serviceWorker.evaluate(async () => chrome.storage.session.get(null));
    assert.equal(Object.values(s9Session).some((v) => v && v.remoteId === '116'), false,
      'S9 listado público no debe crear candidato');
    assert.equal(bridge.state.candidates.length, beforeS9, 'S9 no debe llamar /observed');
    await tabS9.close();
    console.log(`[${name}] 4b OK: casos clean-room S1–S9 verificados`);

    // ------------------------------------------------------------
    // 4c. Regresión piloto real G2-A (#179): send.php con 3 formularios, radios sentCode y CodeMirror 3.18.1
    // ------------------------------------------------------------
    // 616: reemplaza contenido previo, activa inlineSentCode, recorte de 1 \n final -> UNCHANGED
    const code616 = 'class Main {\n    public static void main(String[] args) {\n        System.out.println("Hola");\n    }\n}\n';
    bridge.state.intents.set('intent-616', {
      id: 'intent-616', problemId: '616', language: 'JAVA', version: 1, sourceCode: code616,
    });
    const tab616 = await context.newPage();
    await tab616.goto(`${judge.origin}/problem/send.php?id=616`, { waitUntil: 'domcontentloaded' });
    await waitFor(async () => (await findTabEntryByProblem(serviceWorker, '616'))?.pageState === 'FORM_READY', {
      label: 'CM3 616 FORM_READY',
    });
    const entry616 = await findTabEntryByProblem(serviceWorker, '616');
    bridge.state.pendingIntent = { id: 'intent-616', problemId: 616, language: 'JAVA', state: 'PREPARED', version: 1 };
    const popup616 = await attachPopupDriver(context, tab616, serviceWorker, extensionId);
    await popup616.evaluate(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
    const res616 = await popup616.evaluate(async ({ intentId, tabId }) => chrome.runtime.sendMessage({
      type: 'DELIVER_INTENT', intentId, tabId, acknowledgeDisclosure: true,
    }), { intentId: 'intent-616', tabId: entry616.tabId });
    await popup616.close();
    assert.equal(res616.ok, true, `CM3 616 fallo: ${JSON.stringify(res616)}`);
    assert.equal(await tab616.locator('#inlineSentCode').isChecked(), true, 'Debe activar inlineSentCode');
    assert.equal(await tab616.locator('#sentCodeFile').isChecked(), false, 'Debe desmarcar sentCodeFile');
    assert.equal(await tab616.locator('#language').inputValue(), 'JAVA');
    assert.equal(await tab616.locator('#comment').inputValue(), 'comentario previo', 'Nunca tocar #comment');
    assert.equal(await tab616.evaluate(() => window.__cmMock.isReadOnly()), false, 'CM3 debe quedar editable');
    assert.equal(await tab616.evaluate(() => window.__cmMock.getDoc()), code616.slice(0, -1), 'CM3 debe contener código exacto (sin 1 \\n final)');
    const beforeSub616 = judge.submissions.length;
    const beforeCand616 = bridge.state.candidates.length;
    await tab616.getByRole('button', { name: 'Enviar' }).click();
    await waitFor(async () => bridge.state.candidates.length > beforeCand616, { label: 'CM3 616 candidato recibido' });
    assert.equal(judge.submissions.length, beforeSub616 + 1, 'Solo envío humano');
    const sub616 = judge.submissions.at(-1);
    assert.equal(sub616.endpoint, '/bin/submitproblem.php');
    assert.equal(sub616.sentCode, 'inlineSentCode');
    assert.equal(sub616.language, 'JAVA');
    // HTML5 application/x-www-form-urlencoded serializa los saltos de línea de <textarea> como CRLF.
    assert.equal(sub616.code.replace(/\r\n/g, '\n'), code616.slice(0, -1));
    assert.equal(sub616.comment, 'comentario previo');
    assert.equal(bridge.state.candidates.at(-1).change, 'UNCHANGED', 'Recorte de 1 \\n final de CM3 debe ser UNCHANGED');
    await tab616.close();

    // 617: edición manual en CodeMirror 3 antes de enviar -> CHANGED
    const code617 = 'int main() { return 0; }\n';
    bridge.state.intents.set('intent-617', {
      id: 'intent-617', problemId: '617', language: 'C', version: 1, sourceCode: code617,
    });
    const tab617 = await context.newPage();
    await tab617.goto(`${judge.origin}/problem/send.php?id=617`, { waitUntil: 'domcontentloaded' });
    await waitFor(async () => (await findTabEntryByProblem(serviceWorker, '617'))?.pageState === 'FORM_READY', {
      label: 'CM3 617 FORM_READY',
    });
    const entry617 = await findTabEntryByProblem(serviceWorker, '617');
    bridge.state.pendingIntent = { id: 'intent-617', problemId: 617, language: 'C', state: 'PREPARED', version: 1 };
    const popup617 = await attachPopupDriver(context, tab617, serviceWorker, extensionId);
    await popup617.evaluate(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
    const res617 = await popup617.evaluate(async ({ intentId, tabId }) => chrome.runtime.sendMessage({
      type: 'DELIVER_INTENT', intentId, tabId, acknowledgeDisclosure: true,
    }), { intentId: 'intent-617', tabId: entry617.tabId });
    await popup617.close();
    assert.equal(res617.ok, true);
    await tab617.evaluate(() => window.__cmMock.setDoc('int main() { return 1; }'));
    const beforeCand617 = bridge.state.candidates.length;
    await tab617.getByRole('button', { name: 'Enviar' }).click();
    await waitFor(async () => bridge.state.candidates.length > beforeCand617, { label: 'CM3 617 candidato recibido' });
    assert.equal(bridge.state.candidates.at(-1).change, 'CHANGED', 'Editar CM3 debe reportar CHANGED');
    await tab617.close();

    // 618: archivo ya adjunto en #fileSent -> fail-closed FILE_INPUT_OCCUPIED
    const code618 = 'int main() { return 0; }';
    bridge.state.intents.set('intent-618', {
      id: 'intent-618', problemId: '618', language: 'CPP', version: 1, sourceCode: code618,
    });
    const tab618 = await context.newPage();
    await tab618.goto(`${judge.origin}/problem/send.php?id=618`, { waitUntil: 'domcontentloaded' });
    await waitFor(async () => (await findTabEntryByProblem(serviceWorker, '618'))?.pageState === 'FORM_READY', {
      label: 'CM3 618 FORM_READY',
    });
    await tab618.locator('#fileSent').setInputFiles({
      name: 'existing.cpp', mimeType: 'text/plain', buffer: Buffer.from('int main() {}'),
    });
    const entry618 = await findTabEntryByProblem(serviceWorker, '618');
    bridge.state.pendingIntent = { id: 'intent-618', problemId: 618, language: 'CPP', state: 'PREPARED', version: 1 };
    const popup618 = await attachPopupDriver(context, tab618, serviceWorker, extensionId);
    await popup618.evaluate(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
    const res618 = await popup618.evaluate(async ({ intentId, tabId }) => chrome.runtime.sendMessage({
      type: 'DELIVER_INTENT', intentId, tabId, acknowledgeDisclosure: true,
    }), { intentId: 'intent-618', tabId: entry618.tabId });
    await popup618.close();
    assert.equal(res618.ok, false);
    assert.equal(res618.error, 'FILE_INPUT_OCCUPIED');
    assert.equal(await tab618.locator('#sentCodeFile').isChecked(), true, 'No debe cambiar radio si falla');
    await tab618.close();

    // 619: cambiar radio de vuelta a sentCodeFile tras rellenar -> CHANGED
    const code619 = 'int main() { return 0; }';
    bridge.state.intents.set('intent-619', {
      id: 'intent-619', problemId: '619', language: 'CPP', version: 1, sourceCode: code619,
    });
    const tab619 = await context.newPage();
    await tab619.goto(`${judge.origin}/problem/send.php?id=619`, { waitUntil: 'domcontentloaded' });
    await waitFor(async () => (await findTabEntryByProblem(serviceWorker, '619'))?.pageState === 'FORM_READY', {
      label: 'CM3 619 FORM_READY',
    });
    const entry619 = await findTabEntryByProblem(serviceWorker, '619');
    bridge.state.pendingIntent = { id: 'intent-619', problemId: 619, language: 'CPP', state: 'PREPARED', version: 1 };
    const popup619 = await attachPopupDriver(context, tab619, serviceWorker, extensionId);
    await popup619.evaluate(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
    const res619 = await popup619.evaluate(async ({ intentId, tabId }) => chrome.runtime.sendMessage({
      type: 'DELIVER_INTENT', intentId, tabId, acknowledgeDisclosure: true,
    }), { intentId: 'intent-619', tabId: entry619.tabId });
    await popup619.close();
    assert.equal(res619.ok, true);
    await tab619.locator('#sentCodeFile').check();
    const beforeCand619 = bridge.state.candidates.length;
    await tab619.getByRole('button', { name: 'Enviar' }).click();
    await waitFor(async () => bridge.state.candidates.length > beforeCand619, { label: 'CM3 619 candidato recibido' });
    assert.equal(bridge.state.candidates.at(-1).change, 'CHANGED', 'Cambiar radio a sentCodeFile debe reportar CHANGED');
    await tab619.close();

    // 620 y 621: ambigüedades con CodeMirror deben fallar cerradas (UNKNOWN_FORM)
    for (const tc of [
      { id: '620', expected: 'UNKNOWN_FORM' },
      { id: '621', expected: 'UNKNOWN_FORM' },
    ]) {
      const p = await context.newPage();
      await p.goto(`${judge.origin}/problem/send.php?id=${tc.id}`, { waitUntil: 'domcontentloaded' });
      await waitFor(async () => (await findTabEntryByProblem(serviceWorker, tc.id))?.pageState === tc.expected, {
        label: `clasificación fail-closed ${tc.expected} en ${tc.id}`,
      });
      await p.close();
    }
    console.log(`[${name}] 4c OK: send.php real con CodeMirror 3.18.1 (616–621) verificado`);

    // ------------------------------------------------------------
    // 5. Aislamiento entre dos pestañas y rehidratación tras reinicio del SW
    // ------------------------------------------------------------
    const tabIsoA = await context.newPage();
    const tabIsoB = await context.newPage();
    await tabIsoA.goto(`${judge.origin}/problem/send.php?id=401`, { waitUntil: 'domcontentloaded' });
    await tabIsoB.goto(`${judge.origin}/problem/send.php?id=402`, { waitUntil: 'domcontentloaded' });

    // Verificar también candidato sin correlación: no debe enviar /observed al puente ni llevar intentId
    const beforeUncorrCount = bridge.state.candidates.length;
    const tabUncorr = await context.newPage();
    await tabUncorr.goto(`${judge.origin}/problem/submission.php?id=9007199254740995`, {
      waitUntil: 'domcontentloaded',
    });
    await waitFor(async () => {
      const all = await serviceWorker.evaluate(async () => chrome.storage.session.get(null));
      return Object.values(all).some((v) => v && v.remoteId === '9007199254740995');
    }, { label: 'candidato sin correlación guardado localmente sin enviar /observed' });
    assert.equal(bridge.state.candidates.length, beforeUncorrCount, 'Candidato sin DELIVERED no debe invocar /observed');
    const allSessionAfterUncorr = await serviceWorker.evaluate(async () => chrome.storage.session.get(null));
    const uncorrEntry = Object.values(allSessionAfterUncorr).find((v) => v && v.remoteId === '9007199254740995');
    assert.equal(uncorrEntry?.intentId ?? null, null, 'Candidato sin DELIVERED no debe llevar intentId');
    assert.equal(uncorrEntry?.problemId ?? null, null, 'Candidato sin DELIVERED no debe llevar problemId');
    assert.equal(uncorrEntry?.changeReport ?? null, null, 'Candidato sin DELIVERED no debe llevar changeReport');
    await tabUncorr.close();

    // H-05: cerrar pestaña debe limpiar session:tab:<tabId> vía chrome.tabs.onRemoved
    await waitFor(async () => {
      const a = await findTabEntryByProblem(serviceWorker, '401');
      const b = await findTabEntryByProblem(serviceWorker, '402');
      return Boolean(a && b && a.tabId !== b.tabId);
    }, { label: 'aislamiento tabIsoA/tabIsoB' });
    await tabIsoB.close();
    await waitFor(async () => (await findTabEntryByProblem(serviceWorker, '402')) === null, {
      label: 'chrome.tabs.onRemoved limpia session:tab:402',
    });

    // H-02: fallo ambiguo 500 en /claim marca CLAIM_LOST y bloquea reintento
    bridge.state.pendingIntent = {
      id: 'intent-401-500',
      problemId: 401,
      language: 'JAVA',
      state: 'PREPARED',
      version: 1,
    };
    const popup500 = await attachPopupDriver(context, tabIsoA, serviceWorker, extensionId);
    await popup500.evaluate(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
    const entry401 = await findTabEntryByProblem(serviceWorker, '401');
    bridge.state.nextStatusOverride = 500;
    const claim500 = await popup500.evaluate(async ({ intentId, tabId }) => {
      return chrome.runtime.sendMessage({
        type: 'DELIVER_INTENT',
        intentId,
        tabId,
        acknowledgeDisclosure: true,
      });
    }, { intentId: 'intent-401-500', tabId: entry401.tabId });
    assert.equal(claim500.ok, false);
    const after500Entry = await findTabEntryByProblem(serviceWorker, '401');
    assert.equal(after500Entry?.state, 'CLAIM_LOST', 'HTTP 500 ambiguo debe marcar CLAIM_LOST');
    await popup500.close();

    // Forzar parada del service worker vía CDP y verificar ciclo stopped -> running + rehidratación
    const cdp = await context.newCDPSession(tabIsoA);
    await cdp.send('ServiceWorker.enable');
    const swStatuses = [];
    const onSwUpdated = (event) => {
      for (const version of event.versions || []) {
        if (version.scriptURL && version.scriptURL.includes(extensionId)) {
          swStatuses.push(version.runningStatus);
        }
      }
    };
    cdp.on('ServiceWorker.workerVersionUpdated', onSwUpdated);

    const { targetInfos } = await cdp.send('Target.getTargets');
    const swTarget = targetInfos.find((t) => t.type === 'service_worker' && t.url.includes(extensionId));
    assert.ok(swTarget, 'Debe existir target de service_worker');
    await cdp.send('Target.closeTarget', { targetId: swTarget.targetId });
    await waitFor(async () => swStatuses.includes('stopped'), { label: 'service worker detenido' });

    // Despertar el SW detenido mediante recarga de tabIsoA (content_send emite SEND_PAGE_READY)
    await tabIsoA.reload({ waitUntil: 'domcontentloaded' });
    await waitFor(async () => {
      const idx = swStatuses.indexOf('stopped');
      return idx !== -1 && swStatuses.slice(idx + 1).includes('running');
    }, { label: 'service worker reiniciado en running' });
    cdp.off('ServiceWorker.workerVersionUpdated', onSwUpdated);
    await cdp.detach().catch(() => {});

    // Abrir el popup real sobre el SW reiniciado y comprobar estado rehidratado desde storage.session
    const restartedSw = context.serviceWorkers()[0];
    assert.ok(restartedSw, 'Debe haber un handle de service worker tras reiniciar');
    const popupRehyd = await attachPopupDriver(context, tabIsoA, restartedSw, extensionId);
    const rehydrated = await popupRehyd.evaluate(async () => chrome.runtime.sendMessage({ type: 'STATUS' }));
    assert.equal(rehydrated.ok, true);
    assert.equal(rehydrated.paired, true, 'El SW reiniciado debe rehidratar el estado de pairing desde storage.session');
    assert.equal(rehydrated.pairEpoch, 1);

    // P2-4: 409 reclamo_rechazado preserva pairing; 401, 403 y 409 espacio_cambiado limpian storage.session
    bridge.state.nextStatusOverride = 409;
    bridge.state.nextErrorBodyOverride = { code: 'reclamo_rechazado', detail: 'Intento ya reclamado' };
    const keptResp = await popupRehyd.evaluate(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
    assert.equal(keptResp.ok, false);
    assert.equal(keptResp.error, 'reclamo_rechazado');
    const afterKept = await popupRehyd.evaluate(async () => chrome.runtime.sendMessage({ type: 'STATUS' }));
    assert.equal(afterKept.paired, true, '409 reclamo_rechazado NO debe borrar pairing');

    for (const statusCode of [401, 403, 409]) {
      // Asegurar que existe un session:tab:* antes de emparejar de nuevo
      const preTabKeys = await restartedSw.evaluate(async () => {
        const all = await chrome.storage.session.get(null);
        return Object.keys(all).filter((k) => k.startsWith('session:tab:'));
      });
      if (statusCode === 401) {
        assert.ok(preTabKeys.length >= 1, 'Debe haber al menos una clave session:tab:* antes de 401');
      }
      bridge.state.nextStatusOverride = statusCode;
      if (statusCode === 409) {
        bridge.state.nextErrorBodyOverride = { code: 'espacio_cambiado', detail: 'Sesión obsoleta' };
      }
      const clearedResp = await popupRehyd.evaluate(async () => chrome.runtime.sendMessage({ type: 'FETCH_PENDING' }));
      assert.equal(clearedResp.ok, false);
      const afterClear = await popupRehyd.evaluate(async () => chrome.runtime.sendMessage({ type: 'STATUS' }));
      assert.equal(afterClear.paired, false, `${statusCode} debe limpiar storage.session`);

      if (statusCode !== 409) {
        // Re-vincular con nuevo pairEpoch y comprobar que limpia session:tab:* residuales
        bridge.state.pairEpoch += 1;
        await restartedSw.evaluate(async () => {
          await chrome.storage.session.set({ 'session:tab:99999': { problemId: '999', state: 'DELIVERED' } });
        });
        const repairRes = await popupRehyd.evaluate(async () =>
          chrome.runtime.sendMessage({ type: 'PAIR', pairingCode: 'LAB-1234' }),
        );
        assert.equal(repairRes.ok, true);
        const remainingTabKeys = await restartedSw.evaluate(async () => {
          const all = await chrome.storage.session.get(null);
          return Object.keys(all).filter((k) => k.startsWith('session:tab:'));
        });
        assert.deepEqual(remainingTabKeys, [], 'Re-pairing debe limpiar todas las claves session:tab:*');
      }
    }

    // Regresión #154 P1 (#150): PAIR 401 y 429 no bloquean el SW, conservan sesión previa y permiten re-emparejar sin reiniciar.
    bridge.state.pairEpoch += 1;
    const basePair = await popupRehyd.evaluate(async () =>
      chrome.runtime.sendMessage({ type: 'PAIR', pairingCode: 'LAB-1234' }),
    );
    assert.equal(basePair.ok, true);
    const baseEpoch = basePair.pairEpoch;

    bridge.state.nextStatusOverride = 429;
    bridge.state.nextErrorBodyOverride = { code: 'demasiadas_solicitudes' };
    const pair429 = await popupRehyd.evaluate(async () =>
      chrome.runtime.sendMessage({ type: 'PAIR', pairingCode: 'LAB-1234' }),
    );
    assert.equal(pair429.ok, false);
    assert.equal(pair429.error, 'demasiadas_solicitudes');
    const after429 = await popupRehyd.evaluate(async () => chrome.runtime.sendMessage({ type: 'STATUS' }));
    assert.equal(after429.paired, true, 'PAIR 429 debe conservar la sesión previa');
    assert.equal(after429.pairEpoch, baseEpoch);

    bridge.state.nextStatusOverride = 401;
    bridge.state.nextErrorBodyOverride = { code: 'no_autorizado' };
    const pair401 = await popupRehyd.evaluate(async () =>
      chrome.runtime.sendMessage({ type: 'PAIR', pairingCode: 'CADUCADO-401' }),
    );
    assert.equal(pair401.ok, false);
    assert.equal(pair401.error, 'INVALID_PAIRING_CODE');
    const after401 = await popupRehyd.evaluate(async () => chrome.runtime.sendMessage({ type: 'STATUS' }));
    assert.equal(after401.paired, true, 'PAIR 401 (código rechazado) debe conservar la sesión previa');
    assert.equal(after401.pairEpoch, baseEpoch);

    bridge.state.pairEpoch += 1;
    const pairRecovered = await popupRehyd.evaluate(async () =>
      chrome.runtime.sendMessage({ type: 'PAIR', pairingCode: 'LAB-1234' }),
    );
    assert.equal(pairRecovered.ok, true, 'Re-emparejar inmediatamente tras 429 y 401 debe funcionar sin reiniciar SW');
    assert.equal(pairRecovered.pairEpoch, baseEpoch + 1);
    await popupRehyd.close();

    console.log(
      `[${name}] 5/5 OK: aislamiento, onRemoved, CLAIM_LOST en 500, rehidratación SW, limpieza en 401/403/409 y re-pairing`,
    );
  } finally {
    await context?.close().catch(() => {});
    await bridge.close();
    await judge.close();
    fs.rmSync(extDir, { recursive: true, force: true });
    fs.rmSync(userDataDir, { recursive: true, force: true });
  }
}

async function main() {
  const requireBrave = process.env.ALGORA_REQUIRE_BRAVE === '1';
  const braveCandidates = [
    process.env.ALGORA_BRAVE_PATH,
    '/usr/bin/brave-browser',
    '/usr/bin/brave',
  ].filter(Boolean);
  const bravePath = braveCandidates.find((p) => fs.existsSync(p));
  const executed = [];
  const unavailable = [];

  await runSuiteForBrowser({ name: 'Playwright Chromium', executablePath: undefined });
  executed.push('Playwright Chromium');

  if (bravePath) {
    await runSuiteForBrowser({ name: 'Brave Browser', executablePath: bravePath });
    executed.push(`Brave Browser (${bravePath})`);
  } else {
    unavailable.push('Brave Browser (binario no instalado en este entorno)');
    if (requireBrave) {
      throw new Error('ALGORA_REQUIRE_BRAVE=1 y no se encontró Brave Browser.');
    }
  }

  console.log(`[SUMMARY] executed=${executed.join(', ')}; unavailable=${unavailable.join(', ') || 'none'}`);
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
