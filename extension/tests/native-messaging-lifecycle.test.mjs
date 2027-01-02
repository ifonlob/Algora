import test from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  NATIVE_HOST_NAME,
  NATIVE_PROTOCOL_VERSION,
  validateNativeHostMessage,
} from '../src/protocol.js';
import { challenge, profileStorage, seedProfile } from './profile-fixture.mjs';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const EXT_DIR = path.resolve(__dirname, '..');
const HOST_BIN = path.resolve(EXT_DIR, '..', 'desktop', 'tauri', 'target', 'release', 'algora-bridge-host');
const EXT_A = 'a'.repeat(32);
const EXT_B = 'b'.repeat(32);

function encodeFrame(obj) {
  const body = Buffer.from(JSON.stringify(obj), 'utf8');
  const head = Buffer.alloc(4);
  head.writeUInt32LE(body.length, 0);
  return Buffer.concat([head, body]);
}

function createFrameReader(stream) {
  let buffer = Buffer.alloc(0);
  const queue = [];
  const waiters = [];
  stream.on('data', (chunk) => {
    buffer = Buffer.concat([buffer, chunk]);
    while (buffer.length >= 4) {
      const len = buffer.readUInt32LE(0);
      if (buffer.length < 4 + len) break;
      const payload = JSON.parse(buffer.subarray(4, 4 + len).toString('utf8'));
      buffer = buffer.subarray(4 + len);
      if (waiters.length > 0) {
        waiters.shift().resolve(payload);
      } else {
        queue.push(payload);
      }
    }
  });
  stream.on('close', () => {
    while (waiters.length > 0) waiters.shift().resolve(null);
  });
  return {
    next(timeoutMs = 5000) {
      if (queue.length > 0) return Promise.resolve(queue.shift());
      return new Promise((resolve, reject) => {
        const timer = setTimeout(() => reject(new Error('timeout esperando frame nativo')), timeoutMs);
        waiters.push({
          resolve: (val) => { clearTimeout(timer); resolve(val); },
        });
      });
    },
  };
}

function createMockChrome({ nativeEnabled = true, bridgeOrigin = 'http://127.0.0.1:18741', fetchHandler }) {
  const sessionStore = new Map();
  const profile = profileStorage();
  const localStore = profile.local;
  const messageListeners = [];
  const installedListeners = [];
  const startupListeners = [];
  const nativePorts = [];
  const createdTabs = [];

  const mkStorage = (map) => ({
    async setAccessLevel(opts) {
      if (opts?.accessLevel !== 'TRUSTED_CONTEXTS') throw new Error('BAD_LEVEL');
    },
    async get(key) {
      if (key === null || key === undefined) return Object.fromEntries(map.entries());
      if (typeof key === 'string') return map.has(key) ? { [key]: map.get(key) } : {};
      const out = {};
      for (const k of key) if (map.has(k)) out[k] = map.get(k);
      return out;
    },
    async set(obj) {
      for (const [k, v] of Object.entries(obj)) map.set(k, v);
    },
    async remove(key) {
      if (Array.isArray(key)) key.forEach((k) => map.delete(k));
      else map.delete(key);
    },
    async clear() {
      map.clear();
    },
  });

  const connectNative = (name) => {
    assert.equal(name, NATIVE_HOST_NAME);
    const onMessage = [];
    const onDisconnect = [];
    const sent = [];
    const port = {
      name,
      sent,
      onMessage: { addListener: (fn) => onMessage.push(fn) },
      onDisconnect: { addListener: (fn) => onDisconnect.push(fn) },
      postMessage: (msg) => sent.push(msg),
      emitMessage: (msg) => onMessage.forEach((fn) => fn(msg)),
      emitDisconnect: () => onDisconnect.forEach((fn) => fn()),
      disconnect: () => onDisconnect.forEach((fn) => fn()),
    };
    nativePorts.push(port);
    return port;
  };

  return {
    sessionStore,
    localStore,
    profile,
    nativePorts,
    createdTabs,
    chrome: {
      storage: { session: mkStorage(sessionStore), local: mkStorage(localStore) },
      runtime: {
        id: EXT_A,
        getURL: (p) => `chrome-extension://${EXT_A}/${p}`,
        getManifest: () => ({
          permissions: nativeEnabled ? ['storage', 'nativeMessaging'] : ['storage'],
          host_permissions: [`${bridgeOrigin}/*`],
          content_scripts: [
            { matches: ['https://aceptaelreto.com/problem/send.php*'], js: ['src/content_send.js'], all_frames: false },
            { matches: ['https://aceptaelreto.com/problem/submission.php*'], js: ['src/content_submission.js'], all_frames: false },
            {
              matches: bridgeOrigin === 'http://127.0.0.1:8741'
                ? ['http://127.0.0.1:5173/*', `${bridgeOrigin}/*`]
                : [`${bridgeOrigin}/*`],
              js: ['src/content_algora.js'],
              all_frames: false,
            },
          ],
        }),
        connectNative: nativeEnabled ? connectNative : undefined,
        onInstalled: { addListener: (fn) => installedListeners.push(fn) },
        onStartup: { addListener: (fn) => startupListeners.push(fn) },
        onMessage: { addListener: (fn) => messageListeners.push(fn) },
      },
      tabs: {
        onUpdated: { addListener: () => {} },
        onRemoved: { addListener: () => {} },
        create: async (opts) => {
          createdTabs.push(opts);
          return { id: 99, url: opts.url };
        },
        sendMessage: async () => ({ ok: false }),
      },
    },
    emitInstalled: () => installedListeners.forEach((fn) => fn()),
    emitStartup: () => startupListeners.forEach((fn) => fn()),
    sendPopup: (msg) =>
      new Promise((resolve) => {
        messageListeners[0](msg, { id: EXT_A, url: `chrome-extension://${EXT_A}/popup.html` }, resolve);
      }),
    fetchImpl: fetchHandler,
  };
}

let swLoadSeq = 0;
async function loadSw(env) {
  globalThis.chrome = env.chrome;
  globalThis.indexedDB = env.profile.db;
  if (env.profile.local.size === 0 && env.profile.db.records.length === 0) {
    await seedProfile(env.profile);
  }
  globalThis.fetch = env.fetchImpl ?? (async () => ({ ok: false, status: 503, text: async () => '' }));
  swLoadSeq += 1;
  await import(`../src/service_worker.js?nm=${swLoadSeq}`);
  await new Promise((r) => setTimeout(r, 20));
}

function makeMockFetch() {
  const calls = [];
  let autoPairStatus = 200;
  let autoPairToken = 'tok-1';
  let pendingResponse = null;
  const handler = async (url, init) => {
    const pathname = new URL(url).pathname;
    calls.push({ pathname, init });
    if (pathname === '/api/v1/judge-bridge/pair/challenge') {
      return challenge();
    }
    if (pathname === '/api/v1/judge-bridge/pair/auto') {
      if (autoPairStatus !== 200) {
        return new Response(JSON.stringify({ code: 'desvinculada_manualmente', detail: 'revoked' }), {
          status: autoPairStatus,
          headers: { 'content-type': 'application/json' },
        });
      }
      const now = Date.now();
      return new Response(
        JSON.stringify({
          token: autoPairToken,
          pairEpoch: 1,
          expiresAt: new Date(now + 30 * 60_000).toISOString(),
          idleExpiresAt: new Date(now + 10 * 60_000).toISOString(),
          verdictObserve: true,
          autoSubmit: true,
          backgroundTab: true,
          profileBound: true,
        }),
        { status: 200, headers: { 'content-type': 'application/json' } },
      );
    }
    if (pathname === '/api/v1/judge-bridge/pending') {
      return new Response(JSON.stringify(pendingResponse), {
        status: 200,
        headers: { 'content-type': 'application/json' },
      });
    }
    return new Response(JSON.stringify({}), { status: 200, headers: { 'content-type': 'application/json' } });
  };
  return {
    calls,
    handler,
    setAutoPairStatus: (s) => { autoPairStatus = s; },
    setAutoPairToken: (t) => { autoPairToken = t; },
    setPendingResponse: (p) => { pendingResponse = p; },
  };
}

test('validateNativeHostMessage aplica esquema cerrado, versión 1 y vocabulario honesto', () => {
  assert.equal(validateNativeHostMessage({
    type: 'HELLO_ACK', protocolVersion: 1, requestId: 'r1', appOnline: true, bridgePort: 18741, extensionAuthorized: true,
  }).ok, true);
  assert.equal(validateNativeHostMessage({
    type: 'BRIDGE_READY', protocolVersion: 1, bridgePort: 18741,
  }).ok, true);
  assert.equal(validateNativeHostMessage({
    type: 'WAKE_PENDING', protocolVersion: 1, intentId: 'i1', problemId: 116,
  }).ok, true);
  assert.equal(validateNativeHostMessage({
    type: 'SESSION_REVOKED', protocolVersion: 1, reason: 'manual_revoke',
  }).ok, true);
  assert.equal(validateNativeHostMessage({
    type: 'SESSION_EXPIRED', protocolVersion: 1,
  }).ok, true);
  assert.equal(validateNativeHostMessage({
    type: 'ERROR', protocolVersion: 1, code: 'app_offline', message: 'Algora offline',
  }).ok, true);

  // Negativos
  assert.equal(validateNativeHostMessage(null).ok, false);
  assert.equal(validateNativeHostMessage({ type: 'BRIDGE_READY', protocolVersion: 2, bridgePort: 18741 }).ok, false);
  assert.equal(validateNativeHostMessage({ type: 'BRIDGE_READY', protocolVersion: 1, bridgePort: 18741, extra: 1 }).ok, false);
  assert.equal(validateNativeHostMessage({ type: 'BRIDGE_READY', protocolVersion: 1, bridgePort: 0 }).ok, false);
  assert.equal(validateNativeHostMessage({ type: 'WAKE_PENDING', protocolVersion: 1, intentId: 'i1', problemId: 0 }).ok, false);
  assert.equal(validateNativeHostMessage({ type: 'ERROR', protocolVersion: 1, code: 'x', message: 'PROBADO' }).ok, false);
  assert.equal(validateNativeHostMessage({ type: 'ERROR', protocolVersion: 1, code: 'x', message: 'probado en juez' }).ok, false);
  assert.equal(validateNativeHostMessage({ type: 'HELLO_ACK', protocolVersion: 1, requestId: 'r1', appOnline: true, bridgePort: null, extensionAuthorized: true }).ok, false);
  assert.equal(validateNativeHostMessage({ type: 'HELLO_ACK', protocolVersion: 1, requestId: 'r1', appOnline: false, bridgePort: 18741, extensionAuthorized: true }).ok, false);
  assert.equal(validateNativeHostMessage({ type: 'PONG', protocolVersion: 1, requestId: 'bad id with spaces' }).ok, false);
  assert.equal(validateNativeHostMessage({ type: 'EXEC_CMD', protocolVersion: 1 }).ok, false);
});

const ready = { type: 'BRIDGE_READY', protocolVersion: 1, bridgePort: 18741 };
const wake = { type: 'WAKE_PENDING', protocolVersion: 1, intentId: 'int-1', problemId: 116 };
const offline = { type: 'ERROR', protocolVersion: 1, code: 'app_offline', message: 'offline' };
const drainMessages = async () => {
  // WebCrypto e IndexedDB tardan más que un tick: esperar a que la actividad se estabilice.
  for (let i = 0; i < 12; i += 1) {
    await new Promise((resolve) => setTimeout(resolve, 10));
    await new Promise((resolve) => setImmediate(resolve));
  }
};

function helloAck(port, overrides = {}) {
  return {
    type: 'HELLO_ACK', protocolVersion: 1, requestId: port.sent[0].requestId,
    extensionAuthorized: true, appOnline: false, bridgePort: null, ...overrides,
  };
}

for (const [scenario, messages] of [
  ['antes de HELLO_ACK', () => []],
  ['READY sin HELLO_ACK', () => [ready]],
  ['HELLO_ACK no autorizado', (p) => [helloAck(p, { extensionAuthorized: false, appOnline: true, bridgePort: 18741 }), ready]],
  ['HELLO_ACK ajeno', (p) => [helloAck(p, { requestId: 'otro' }), ready]],
  ['HELLO_ACK en otro puerto seguido de READY', (p) => [helloAck(p, { appOnline: true, bridgePort: 19999 }), ready]],
  ['HELLO_ACK offline', (p) => [helloAck(p)]],
  ['READY en otro puerto', (p) => [helloAck(p), { ...ready, bridgePort: 19999 }]],
]) {
  test(`NM: WAKE_PENDING bloqueado ${scenario}`, async () => {
    const mock = makeMockFetch();
    const env = createMockChrome({ fetchHandler: mock.handler });
    await loadSw(env);
    const port = env.nativePorts[0];
    for (const msg of messages(port)) port.emitMessage(msg);
    port.emitMessage(wake);
    await drainMessages();
    assert.deepEqual(mock.calls.map((c) => c.pathname), []);
    assert.equal((await env.sendPopup({ type: 'STATUS' })).nativeHost.appOnline, false);
    assert.equal(env.sessionStore.size, 0);
    assert.equal(env.createdTabs.length, 0);
  });
}

test('NM: un canal listo pierde disponibilidad ante errores, tramas inválidas o puerto distinto', async () => {
  const mock = makeMockFetch();
  const env = createMockChrome({ fetchHandler: mock.handler });
  await loadSw(env);
  const port = env.nativePorts[0];
  port.emitMessage(helloAck(port, { appOnline: true, bridgePort: 18741 }));
  await drainMessages();
  assert.deepEqual(mock.calls.map((c) => c.pathname), ['/api/v1/judge-bridge/pair/challenge', '/api/v1/judge-bridge/pair/auto']);
  for (const invalid of [
    offline, { ...ready, bridgePort: 19999 }, { ...ready, protocolVersion: 2 },
    { ...wake, extra: true }, { ...offline, code: 'invalid_message' },
    helloAck(port, { appOnline: true, bridgePort: 19999 }),
    helloAck(port, { extensionAuthorized: false }),
  ]) {
    port.emitMessage(invalid);
    port.emitMessage(wake);
    await drainMessages();
    const status = await env.sendPopup({ type: 'STATUS' });
    assert.equal(status.nativeHost.appOnline, false, JSON.stringify(invalid));
    assert.equal(status.paired, true, 'invalidar el canal no borra el emparejamiento');
    assert.equal(mock.calls.filter((c) => c.pathname.endsWith('/pending')).length, 0, 'ningún /pending en un canal invalidado');
    port.emitMessage(helloAck(port));
    port.emitMessage(ready);
    await drainMessages();
    assert.equal((await env.sendPopup({ type: 'STATUS' })).nativeHost.appOnline, true);
  }
});

test('NM: ignora callbacks tardíos y solo reanuda WAKE tras autorizar el nuevo puerto', async () => {
  const mock = makeMockFetch();
  const env = createMockChrome({ fetchHandler: mock.handler });
  await loadSw(env);
  const old = env.nativePorts[0];
  old.emitMessage(helloAck(old));
  old.emitMessage(ready);
  await drainMessages();
  old.emitMessage(wake);
  old.emitDisconnect();
  env.emitStartup();
  const current = env.nativePorts.at(-1);
  assert.notEqual(current, old);
  old.emitMessage(helloAck(old, { appOnline: true, bridgePort: 18741 }));
  old.emitMessage(ready);
  old.emitMessage(wake);
  current.emitMessage(wake);
  await drainMessages();
  assert.equal(mock.calls.length, 2, 'solo reto y auto-pair de la conexión autorizada, sin /pending de puertos tardíos');
  assert.equal((await env.sendPopup({ type: 'STATUS' })).nativeHost.appOnline, false);
  current.emitMessage(helloAck(current));
  current.emitMessage(ready);
  await drainMessages();
  old.emitMessage(offline);
  old.emitMessage({ type: 'SESSION_REVOKED', protocolVersion: 1, reason: 'manual_revoke' });
  old.emitDisconnect();
  old.emitMessage(wake);
  current.emitMessage(wake);
  await drainMessages();
  const status = await env.sendPopup({ type: 'STATUS' });
  assert.equal(status.nativeHost.appOnline, true);
  assert.equal(status.paired, true);
  assert.deepEqual(mock.calls.map((c) => c.pathname).filter((x) => !x.endsWith('/session/check')), ['/api/v1/judge-bridge/pair/challenge', '/api/v1/judge-bridge/pair/auto', '/api/v1/judge-bridge/pending']);
  assert.equal(env.createdTabs.length, 0);
});

test('NM: una respuesta de auto-pair tardía no habilita al puerto siguiente', async () => {
  const mock = makeMockFetch();
  const { promise, resolve } = Promise.withResolvers();
  const env = createMockChrome({ fetchHandler: async (url, init) => {
    const response = await mock.handler(url, init);
    await promise;
    return response;
  } });
  await loadSw(env);
  const old = env.nativePorts[0];
  old.emitMessage(helloAck(old));
  old.emitMessage(ready);
  await drainMessages();
  assert.equal(mock.calls.length, 1);
  old.emitDisconnect();
  env.emitStartup();
  resolve();
  await drainMessages();
  assert.equal((await env.sendPopup({ type: 'STATUS' })).paired, false);
  const current = env.nativePorts.at(-1);
  current.emitMessage(helloAck(current));
  current.emitMessage(ready);
  await drainMessages();
  assert.equal(mock.calls.filter((c) => c.pathname.endsWith('/pair/auto')).length, 1);
  assert.equal((await env.sendPopup({ type: 'STATUS' })).paired, true);
});

test('NM: descarta la respuesta tardía de /pending tras perder y recuperar disponibilidad', async () => {
  const mock = makeMockFetch();
  const { promise, resolve } = Promise.withResolvers();
  const env = createMockChrome({ fetchHandler: async (url, init) => {
    const response = await mock.handler(url, init);
    if (new URL(url).pathname.endsWith('/pending')) await promise;
    return response;
  } });
  mock.setPendingResponse({ id: 'int-1', problemId: 116, language: 'JAVA', version: 1, autoSubmitAuthorized: true });
  await loadSw(env);
  const port = env.nativePorts[0];
  port.emitMessage(helloAck(port));
  port.emitMessage(ready);
  await drainMessages();
  port.emitMessage(wake);
  await drainMessages();
  assert.equal(mock.calls.at(-1).pathname, '/api/v1/judge-bridge/pending');
  port.emitMessage(offline);
  port.emitMessage(ready);
  resolve();
  await drainMessages();
  assert.equal(mock.calls.filter((c) => c.pathname.endsWith('/claim')).length, 0, 'no reclamar un intento de la conexión anterior');
  assert.equal(mock.calls.filter((c) => c.pathname.endsWith('/pending')).length, 1);
  assert.equal(env.createdTabs.length, 0);
  assert.equal(env.sessionStore.has('session:auto-job'), false);
});

test('NM: un claim que llega tras desconectar no abre ninguna pestaña', { timeout: 3000 }, async () => {
  const mock = makeMockFetch();
  const intent = { id: 'int-1', problemId: 116, language: 'JAVA', version: 1, autoSubmitAuthorized: true };
  mock.setPendingResponse(intent);
  const { promise, resolve } = Promise.withResolvers();
  const env = createMockChrome({ fetchHandler: async (url, init) => {
    if (!new URL(url).pathname.endsWith('/claim')) return mock.handler(url, init);
    await promise;
    const code = 'class Main {}';
    return Response.json({
      ...intent, version: 2, pairEpoch: 1, code, codeBytes: code.length,
      codeSha256: crypto.createHash('sha256').update(code).digest('hex'),
    });
  } });
  const finished = Promise.withResolvers();
  const session = env.chrome.storage.session;
  const set = session.set;
  session.set = async (data) => {
    await set(data);
    if (data['session:auto-job']?.phase === 'INTERVENTION_REQUIRED') finished.resolve('interrupted');
  };
  env.chrome.tabs.create = async () => {
    finished.resolve('opened');
    throw new Error('No se esperaba ninguna pestaña');
  };
  await loadSw(env);
  const port = env.nativePorts[0];
  port.emitMessage(helloAck(port));
  port.emitMessage(ready);
  await drainMessages();
  port.emitMessage(wake);
  await drainMessages();
  assert.equal(env.sessionStore.get('session:auto-job')?.phase, 'STARTING');
  port.emitDisconnect();
  resolve();
  assert.equal(await finished.promise, 'interrupted');
});

test('19 escenarios de ciclo de vida y reconexión MV3 con Native Messaging', async () => {
  // 1-4: Permiso desactivado (perfil nativo 8741) no conecta nativeMessaging y conserva STATUS/D+.
  const mock1 = makeMockFetch();
  const envDisabled = createMockChrome({ nativeEnabled: false, bridgeOrigin: 'http://127.0.0.1:8741', fetchHandler: mock1.handler });
  await loadSw(envDisabled);
  const stDisabled = await envDisabled.sendPopup({ type: 'STATUS' });
  assert.equal(stDisabled.ok, true);
  assert.equal(stDisabled.nativeHost.enabled, false);
  assert.equal(stDisabled.nativeHost.connected, false);
  assert.equal(envDisabled.nativePorts.length, 0);

  // 5-19: Perfil Desktop (18741) con nativeMessaging habilitado.
  const mock2 = makeMockFetch();
  const env = createMockChrome({ nativeEnabled: true, bridgeOrigin: 'http://127.0.0.1:18741', fetchHandler: mock2.handler });
  await loadSw(env);

  // 5: Arranca y envía HELLO con protocolVersion=1 y extensionId.
  assert.equal(env.nativePorts.length, 1);
  const port1 = env.nativePorts[0];
  assert.equal(port1.sent[0].type, 'HELLO');
  assert.equal(port1.sent[0].protocolVersion, NATIVE_PROTOCOL_VERSION);
  assert.equal(port1.sent[0].extensionId, EXT_A);

  // 6: Algora offline al inicio (HELLO_ACK appOnline:false) -> no auto-pair ni fallo.
  port1.emitMessage(helloAck(port1));
  await new Promise((r) => setTimeout(r, 90));
  assert.equal(mock2.calls.length, 0);
  let st = await env.sendPopup({ type: 'STATUS' });
  assert.equal(st.nativeHost.appOnline, false);
  assert.equal(st.paired, false);

  // 6b: BRIDGE_READY con puerto inesperado -> rechazado fail-closed sin marcar online ni emparejar.
  port1.emitMessage({ type: 'BRIDGE_READY', protocolVersion: 1, bridgePort: 19999 });
  await new Promise((r) => setTimeout(r, 110));
  assert.equal(mock2.calls.length, 0, 'BRIDGE_READY con puerto distinto no debe activar auto-pair');
  st = await env.sendPopup({ type: 'STATUS' });
  assert.equal(st.nativeHost.appOnline, false);
  assert.equal(st.paired, false);

  // 7: Algora arranca después (BRIDGE_READY) -> auto-pair inmediato, cero pestañas extra.
  port1.emitMessage({ type: 'BRIDGE_READY', protocolVersion: 1, bridgePort: 18741 });
  await new Promise((r) => setTimeout(r, 140));
  assert.equal(env.createdTabs.length, 0);
  st = await env.sendPopup({ type: 'STATUS' });
  assert.equal(st.nativeHost.appOnline, true);
  assert.equal(st.paired, true);
  assert.ok([...env.localStore.keys()].every((k) => ['profile:v1', 'profile:locked:v1'].includes(k)), 'storage.local solo contiene la identidad de perfil permitida');
  assert.ok(![...env.localStore.values()].some((v) => typeof v === 'string' && v.includes('tok-')), 'cero tokens de sesión en chrome.storage.local');

  // 8: WAKE_PENDING dispara handleAlgoraWake inmediatamente (consulta /pending).
  const beforeCalls = mock2.calls.filter((c) => c.pathname === '/api/v1/judge-bridge/pending').length;
  port1.emitMessage({ type: 'WAKE_PENDING', protocolVersion: 1, intentId: 'intent-1', problemId: 116 });
  await new Promise((r) => setTimeout(r, 140));
  const afterCalls = mock2.calls.filter((c) => c.pathname === '/api/v1/judge-bridge/pending').length;
  assert.equal(afterCalls, beforeCalls + 1);

  // 9-10: Mensaje malformado o versión incorrecta ignorados fail-closed sin tocar sesión.
  port1.emitMessage({ type: 'UNKNOWN', protocolVersion: 1 });
  port1.emitMessage({ type: 'SESSION_REVOKED', protocolVersion: 99, reason: 'manual_revoke' });
  await new Promise((r) => setTimeout(r, 90));
  assert.equal((await env.sendPopup({ type: 'STATUS' })).paired, true);

  // 11: ERROR app_offline marca offline sin borrar sesión temporal ni romper popup.
  port1.emitMessage({ type: 'ERROR', protocolVersion: 1, code: 'app_offline', message: 'offline' });
  await new Promise((r) => setTimeout(r, 90));
  st = await env.sendPopup({ type: 'STATUS' });
  assert.equal(st.nativeHost.appOnline, false);
  assert.equal(st.paired, true);

  // 12: SESSION_EXPIRED limpia sesión pero NO bloquea futuro auto-pair.
  port1.emitMessage({ type: 'SESSION_EXPIRED', protocolVersion: 1 });
  await new Promise((r) => setTimeout(r, 110));
  assert.equal((await env.sendPopup({ type: 'STATUS' })).paired, false);
  mock2.setAutoPairToken('tok-2');
  port1.emitMessage({ type: 'BRIDGE_READY', protocolVersion: 1, bridgePort: 18741 });
  await new Promise((r) => setTimeout(r, 140));
  assert.equal((await env.sendPopup({ type: 'STATUS' })).paired, true);

  // 13-14: SESSION_REVOKED (manual_revoke) limpia sesión Y bloquea auto-pair en siguiente BRIDGE_READY.
  port1.emitMessage({ type: 'SESSION_REVOKED', protocolVersion: 1, reason: 'manual_revoke' });
  await new Promise((r) => setTimeout(r, 110));
  assert.equal((await env.sendPopup({ type: 'STATUS' })).paired, false);
  const autoCountBefore = mock2.calls.filter((c) => c.pathname === '/api/v1/judge-bridge/pair/auto').length;
  port1.emitMessage({ type: 'BRIDGE_READY', protocolVersion: 1, bridgePort: 18741 });
  await new Promise((r) => setTimeout(r, 140));
  const autoCountAfter = mock2.calls.filter((c) => c.pathname === '/api/v1/judge-bridge/pair/auto').length;
  assert.equal(autoCountAfter, autoCountBefore, 'manual_revoke debe bloquear auto-pair');

  // 15-16: onDisconnect + onStartup/STATUS reconecta con nuevo puerto sin perder localStore limpio.
  port1.emitDisconnect();
  env.emitStartup();
  await new Promise((r) => setTimeout(r, 110));
  assert.ok(env.nativePorts.length >= 2);
  assert.ok([...env.localStore.keys()].every((k) => ['profile:v1', 'profile:locked:v1'].includes(k)), 'localStore solo con claves de perfil permitidas');

  // 17: SESSION_REVOKED por g1_invalidated limpia sesión inmediatamente.
  const port2 = env.nativePorts[env.nativePorts.length - 1];
  port2.emitMessage(helloAck(port2));
  // Revinculación manual expresa (equivalente a un nuevo alta con código):
  // nueva identidad y desbloqueo; borrar solo la marca de sesión ya no basta.
  await seedProfile(env.profile);
  env.localStore.delete('profile:locked:v1');
  env.sessionStore.delete('session:manual_unlink');
  mock2.setAutoPairToken('tok-3');
  port2.emitMessage({ type: 'BRIDGE_READY', protocolVersion: 1, bridgePort: 18741 });
  await new Promise((r) => setTimeout(r, 140));
  assert.equal((await env.sendPopup({ type: 'STATUS' })).paired, true);
  port2.emitMessage({ type: 'SESSION_REVOKED', protocolVersion: 1, reason: 'g1_invalidated' });
  await new Promise((r) => setTimeout(r, 110));
  assert.equal((await env.sendPopup({ type: 'STATUS' })).paired, false);

  // 18: Backend responde 403 desvinculada_manualmente en auto-pair -> bloquea reintentos.
  mock2.setAutoPairStatus(403);
  port2.emitMessage({ type: 'BRIDGE_READY', protocolVersion: 1, bridgePort: 18741 });
  await new Promise((r) => setTimeout(r, 140));
  assert.equal(env.sessionStore.get('session:manual_unlink'), true);

  // 19: onInstalled reinicia contadores y reconecta si se había desconectado.
  port2.emitDisconnect();
  env.emitInstalled();
  await new Promise((r) => setTimeout(r, 110));
  assert.ok(env.nativePorts.length >= 3);

  // 20: BRIDGE_READY / HELLO_ACK con puerto distinto al bridgeOrigin se rechaza fail-closed.
  const port3 = env.nativePorts[env.nativePorts.length - 1];
  port3.emitMessage(helloAck(port3));
  env.sessionStore.delete('session:manual_unlink');
  mock2.setAutoPairStatus(200);
  const beforeMismatch = mock2.calls.filter((c) => c.pathname === '/api/v1/judge-bridge/pair/auto').length;
  port3.emitMessage({ type: 'BRIDGE_READY', protocolVersion: 1, bridgePort: 8741 });
  port3.emitMessage({
    type: 'HELLO_ACK', protocolVersion: 1, requestId: 'bad-port', appOnline: true, bridgePort: 8741, extensionAuthorized: true,
  });
  await new Promise((r) => setTimeout(r, 140));
  assert.equal(mock2.calls.filter((c) => c.pathname === '/api/v1/judge-bridge/pair/auto').length, beforeMismatch);
});

test('P1-2 y P3-15: SESSION_REVOKED se serializa con PAIRING_KEY y postMessage fallido limpia nativePort', async () => {
  let releaseAutoPair;
  const gate = new Promise((resolve) => { releaseAutoPair = resolve; });
  const env = createMockChrome({
    nativeEnabled: true,
    bridgeOrigin: 'http://127.0.0.1:18741',
    fetchHandler: async (url) => {
      if (new URL(url).pathname === '/api/v1/judge-bridge/pair/auto') {
        await gate;
        const now = Date.now();
        return new Response(JSON.stringify({
          token: 'tok-race',
          pairEpoch: 1,
          expiresAt: new Date(now + 30 * 60_000).toISOString(),
          idleExpiresAt: new Date(now + 10 * 60_000).toISOString(),
          verdictObserve: true, autoSubmit: true, backgroundTab: true,
        }), { status: 200, headers: { 'content-type': 'application/json' } });
      }
      return new Response('{}', { status: 200, headers: { 'content-type': 'application/json' } });
    },
  });
  await loadSw(env);
  const port = env.nativePorts[0];
  port.emitMessage(helloAck(port));
  port.emitMessage({ type: 'BRIDGE_READY', protocolVersion: 1, bridgePort: 18741 });
  await new Promise((r) => setTimeout(r, 15));
  // Mientras /pair/auto está en vuelo, llega SESSION_REVOKED(manual_revoke).
  port.emitMessage({ type: 'SESSION_REVOKED', protocolVersion: 1, reason: 'manual_revoke' });
  await new Promise((r) => setTimeout(r, 15));
  releaseAutoPair();
  await new Promise((r) => setTimeout(r, 50));
  // Serializado por PAIRING_KEY: la revocación se aplica DESPUÉS de pair/auto y prevalece.
  assert.equal((await env.sendPopup({ type: 'STATUS' })).paired, false);
  assert.equal(env.sessionStore.get('session:manual_unlink'), true);

  // postMessage lanzando excepción limpia nativePort (connected: false)
  const envThrow = createMockChrome({ nativeEnabled: true, bridgeOrigin: 'http://127.0.0.1:18741' });
  const origConnect = envThrow.chrome.runtime.connectNative;
  envThrow.chrome.runtime.connectNative = (name) => {
    const p = origConnect(name);
    p.postMessage = () => { throw new Error('port closed'); };
    return p;
  };
  await loadSw(envThrow);
  const stThrow = await envThrow.sendPopup({ type: 'STATUS' });
  assert.equal(stThrow.nativeHost.connected, false);
});

test('binario real algora-bridge-host: offline -> online (BRIDGE_READY) -> WAKE_PENDING -> SESSION_REVOKED -> drop -> EOF', {
  skip: !fs.existsSync(HOST_BIN),
}, async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'algora-nm-e2e-'));
  fs.chmodSync(dir, 0o700);
  const sockPath = path.join(dir, 'bridge.sock');
  const tokenPath = path.join(dir, 'bridge-control.token');
  const token = crypto.randomBytes(32).toString('hex');
  fs.writeFileSync(tokenPath, token, { mode: 0o600 });

  const child = spawn(HOST_BIN, [`chrome-extension://${EXT_A}/`, '--socket', sockPath], {
    env: { ...process.env, ALGORA_BRIDGE_FAST_POLL: '1' },
    stdio: ['pipe', 'pipe', 'pipe'],
  });
  const reader = createFrameReader(child.stdout);

  try {
    // 1. HELLO con extensión ajena -> extension_mismatch
    child.stdin.write(encodeFrame({
      type: 'HELLO', protocolVersion: 1, requestId: 'bad-ext', extensionId: EXT_B,
    }));
    const mismatch = await reader.next();
    assert.equal(mismatch.type, 'ERROR');
    assert.equal(mismatch.code, 'extension_mismatch');

    // 2. HELLO válido mientras Algora está offline -> appOnline:false
    child.stdin.write(encodeFrame({
      type: 'HELLO', protocolVersion: 1, requestId: 'h1', extensionId: EXT_A,
    }));
    const ack = await reader.next();
    assert.equal(ack.type, 'HELLO_ACK');
    assert.equal(ack.appOnline, false);
    assert.equal(ack.extensionAuthorized, true);

    // 3. Arranca servidor Unix simulando backend Java
    const server = net.createServer((conn) => {
      conn.once('data', (chunk) => {
        const auth = JSON.parse(chunk.toString('utf8').trim());
        assert.equal(auth.type, 'AUTH');
        assert.equal(auth.token, token);
        assert.equal(auth.extensionId, EXT_A);
        conn.write(JSON.stringify({ type: 'BRIDGE_READY', protocolVersion: 1, bridgePort: 18741 }) + '\n');
        setTimeout(() => {
          conn.write(JSON.stringify({ type: 'WAKE_PENDING', protocolVersion: 1, intentId: 'int-42', problemId: 116 }) + '\n');
        }, 40);
        setTimeout(() => {
          conn.write(JSON.stringify({ type: 'SESSION_REVOKED', protocolVersion: 1, reason: 'manual_revoke' }) + '\n');
        }, 80);
        setTimeout(() => conn.end(), 120);
      });
    });
    await new Promise((resolve) => server.listen(sockPath, resolve));
    fs.chmodSync(sockPath, 0o600);

    const ready = await reader.next();
    assert.equal(ready.type, 'BRIDGE_READY');
    assert.equal(ready.bridgePort, 18741);

    const wake = await reader.next();
    assert.equal(wake.type, 'WAKE_PENDING');
    assert.equal(wake.intentId, 'int-42');
    assert.equal(wake.problemId, 116);

    const revoked = await reader.next();
    assert.equal(revoked.type, 'SESSION_REVOKED');
    assert.equal(revoked.reason, 'manual_revoke');

    const offline = await reader.next();
    assert.equal(offline.type, 'ERROR');
    assert.equal(offline.code, 'app_offline');

    server.close();
    child.stdin.end();
    const exitCode = await new Promise((resolve) => child.once('exit', resolve));
    assert.equal(exitCode, 0);
  } finally {
    if (!child.killed) child.kill();
    fs.rmSync(dir, { recursive: true, force: true });
  }
});
