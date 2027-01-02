import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { setImmediate as tick } from 'node:timers/promises';
import { challenge, profileStorage, seedProfile } from './profile-fixture.mjs';

const SW_URL = new URL('../src/service_worker.js', import.meta.url);
const PROTOCOL_URL = new URL('../src/protocol.js', import.meta.url);
const CONFIG = { bridgeOrigin: 'http://127.0.0.1:8741' };
const LISTENER = { addListener() {} };

let serial = 0;

async function loadSw({
  profile = profileStorage(),
  initialSession = null,
  fetchImpl = async () => new Response(null, { status: 204 }),
  sendMessageImpl = async () => ({
    ok: true,
    entryId: 'entry-1',
    receipts: { UNCHANGED: 'r-u', CHANGED: 'r-c', UNKNOWN: 'r-k' },
  }),
  createTabImpl = async () => ({ id: 99 }),
  removeTabImpl = async () => {},
} = {}) {
  const source = (await readFile(SW_URL, 'utf8')).replace(
    "'./protocol.js'",
    JSON.stringify(PROTOCOL_URL.href),
  ).replace("'./profile.js'", JSON.stringify(new URL('../src/profile.js', import.meta.url).href));
  const store = new Map();
  if (initialSession) {
    for (const [key, value] of Object.entries(initialSession)) {
      store.set(key, structuredClone(value));
    }
  }
  const events = { clears: 0, sets: 0, removes: 0, requests: [], onUpdatedListeners: [], onRemovedListeners: [] };

  const area = {
    async setAccessLevel() {},
    async clear() {
      events.clears += 1;
      store.clear();
    },
    async get(key) {
      if (key === null || key === undefined) {
        return Object.fromEntries([...store.entries()].map(([k, v]) => [k, structuredClone(v)]));
      }
      if (typeof key === 'string') {
        return store.has(key) ? { [key]: structuredClone(store.get(key)) } : {};
      }
      return {};
    },
    async set(obj) {
      events.sets += 1;
      for (const [k, v] of Object.entries(obj)) {
        store.set(k, structuredClone(v));
      }
    },
    async remove(key) {
      events.removes += 1;
      store.delete(key);
    },
  };

  globalThis.indexedDB = profile.db;
  globalThis.chrome = {
    storage: {
      local: {
        async setAccessLevel() {},
        async get(key) {
          return profile.local.has(key) ? { [key]: profile.local.get(key) } : {};
        },
        async set(obj) {
          for (const [k, v] of Object.entries(obj)) profile.local.set(k, v);
        },
        async remove(key) {
          for (const k of Array.isArray(key) ? key : [key]) profile.local.delete(k);
        },
        async clear() { profile.local.clear(); },
      },
      session: area,
    },
    tabs: {
      onRemoved: {
        addListener(fn) {
          events.onRemovedListeners.push(fn);
        },
      },
      onUpdated: {
        addListener(fn) {
          events.onUpdatedListeners.push(fn);
        },
      },
      async create(opts) {
        return createTabImpl(opts);
      },
      async remove(tabId) {
        return removeTabImpl(tabId);
      },
      async sendMessage(tabId, payload, opts) {
        return sendMessageImpl(tabId, payload, opts);
      },
    },
    runtime: {
      id: 'liokkefmgjlcllmdpdggpofhofifmbho',
      getURL: (p) => `chrome-extension://liokkefmgjlcllmdpdggpofhofifmbho/${p}`,
      getManifest: () => ({
        host_permissions: ['http://127.0.0.1:8741/*'],
        content_scripts: [
          { matches: ['https://aceptaelreto.com/problem/send.php*'] },
          { matches: ['https://aceptaelreto.com/problem/submission.php*'] },
          {
            matches: ['http://127.0.0.1:5173/*'],
            js: ['src/content_algora.js'],
            all_frames: false,
          },
        ],
      }),
      onInstalled: LISTENER,
      onStartup: LISTENER,
      onMessage: LISTENER,
    },
  };
  globalThis.fetch = async (url, init) => {
    events.requests.push({ url: String(url), headers: { ...(init?.headers || {}) }, body: init?.body });
    return fetchImpl(String(url), init);
  };

  const body =
    `${source}\nexport { handlePair, handleUnlink, handleFetchPending, handleStatus, handleDeliverIntent, handleSendPageReady, handleSubmissionCandidate, handleSubmissionVerdict, handleVerdictObserveStopped, handleAlgoraWake, handleAlgoraAutoPair, clearSessionState };\n// instance-${serial++}`;
  const sw = await import(`data:text/javascript;base64,${Buffer.from(body).toString('base64')}`);
  return { sw, store, events, profile };
}

function makePairing(token = 'tok-prev', pairEpoch = 1, ttlMs = 60_000) {
  return {
    ...CONFIG,
    bearerToken: token,
    profileBound: false,
    pairEpoch,
    expiresAt: new Date(Date.now() + ttlMs).toISOString(),
  };
}

async function resolveOrTimeout(promise, timeout = 3000) {
  // WebCrypto trabaja fuera del event loop; contar ticks no limita el tiempo real.
  let timer;
  try {
    return await Promise.race([promise, new Promise((resolve) => {
      timer = setTimeout(() => resolve({ __timedOut: true }), timeout);
    })]);
  } finally {
    clearTimeout(timer);
  }
}

const CASES = [
  [401, 'no_autorizado'],
  [403, 'puente_desactivado'],
  [409, 'perfil_cambiado'],
  [409, 'espacio_cambiado'],
  [409, 'nonce_repetido'],
  [409, 'reclamo_rechazado'],
  [429, 'demasiadas_solicitudes'],
];

test('matriz de 23 casos: cero auto-deadlocks en PAIR, UNLINK y FETCH_PENDING', async () => {
  for (const op of ['pair', 'unlink', 'pending']) {
    const cases = op === 'unlink' ? [...CASES, [0, 'expired'], [204, 'ok']] : CASES;
    for (const [status, code] of cases) {
      const ttlMs = status === 0 ? -1000 : 60_000;
      const { sw, store, events } = await loadSw({
        initialSession: { 'session:pairing': makePairing('tok-existing', 1, ttlMs) },
        fetchImpl: async () =>
          new Response(status === 204 ? null : JSON.stringify({ code }), { status }),
      });

      const promise =
        op === 'pair'
          ? sw.handlePair(CONFIG, { pairingCode: 'CODE-1234' })
          : op === 'unlink'
            ? sw.handleUnlink(CONFIG)
            : sw.handleFetchPending(CONFIG);

      const res = await resolveOrTimeout(promise);
      assert.equal(res?.__timedOut, undefined, `Auto-deadlock en ${op} status=${status} code=${code}`);
      assert.equal(events.requests.length, status === 0 ? 0 : 1, `${op} ${status} ${code} requests`);

      if (op === 'pair' && status === 401) {
        assert.equal(res.ok, false);
        assert.equal(res.error, 'INVALID_PAIRING_CODE');
        assert.equal(store.get('session:pairing')?.bearerToken, 'tok-existing',
          'PAIR 401 no debe borrar la sesión previa');
      } else if (op === 'pair' && (status === 403 || (status === 409 && code !== 'reclamo_rechazado'))) {
        assert.equal(res.ok, false);
        assert.equal(res.error, 'SESSION_CLEARED');
        assert.equal(store.has('session:pairing'), false);
      } else if (op === 'pair' && (code === 'reclamo_rechazado' || status === 429)) {
        assert.equal(res.ok, false);
        assert.equal(res.error, code);
        assert.equal(store.get('session:pairing')?.bearerToken, 'tok-existing');
      } else if (op === 'pending' && (status === 401 || status === 403 || (status === 409 && code !== 'reclamo_rechazado'))) {
        assert.equal(res.ok, false);
        assert.equal(res.error, 'SESSION_CLEARED');
        assert.equal(store.has('session:pairing'), false);
      } else if (op === 'pending' && (code === 'reclamo_rechazado' || status === 429)) {
        assert.equal(res.ok, false);
        assert.equal(res.error, code);
        assert.equal(store.get('session:pairing')?.bearerToken, 'tok-existing');
      }
      if (op === 'unlink' && status === 204) {
        assert.equal(res.ok, true);
        assert.equal(res.serverRevoked, true);
        assert.equal(res.localCleared, true);
        assert.equal(store.has('session:pairing'), false);
      } else if (op === 'unlink' && status === 0) {
        assert.equal(res.ok, true);
        assert.equal(res.serverRevoked, false);
        assert.equal(res.localCleared, true);
        assert.equal(store.has('session:pairing'), false);
      } else if (op === 'unlink' && (status === 401 || status === 403 || (status === 409 && code !== 'reclamo_rechazado'))) {
        assert.equal(res.ok, false);
        assert.equal(res.error, 'SESSION_CLEARED');
        assert.equal(res.serverRevoked, false);
        assert.equal(res.localCleared, true);
        assert.equal(store.has('session:pairing'), false);
      } else if (op === 'unlink' && (status === 429 || code === 'reclamo_rechazado')) {
        assert.equal(res.ok, false, `UNLINK no debe anunciar OK ante ${status} ${code}`);
        assert.equal(res.error, 'UNLINK_UNCONFIRMED');
        assert.equal(res.serverRevoked, false);
        assert.equal(res.localCleared, true);
        assert.equal(store.has('session:pairing'), false);
      }
    }
  }
});

test('UNLINK ante 500 o error de red no confirma revocación ni reintenta', async () => {
  for (const mode of ['500', 'timeout', 'network']) {
    const { sw, store, events } = await loadSw({
      initialSession: { 'session:pairing': makePairing('tok-live', 1) },
      fetchImpl: async () => {
        if (mode === '500') {
          return new Response(JSON.stringify({ code: 'error_interno' }), { status: 500 });
        }
        if (mode === 'timeout') {
          const err = new Error('timeout');
          err.name = 'TimeoutError';
          throw err;
        }
        throw new TypeError('network down');
      },
    });
    const res = await resolveOrTimeout(sw.handleUnlink(CONFIG));
    assert.equal(res?.__timedOut, undefined);
    assert.equal(events.requests.length, 1, `UNLINK ${mode} no debe reintentar`);
    assert.equal(res.ok, false);
    assert.equal(res.error, 'UNLINK_UNCONFIRMED');
    assert.equal(res.serverRevoked, false);
    assert.equal(res.localCleared, true);
    assert.equal(store.has('session:pairing'), false);
  }
});

test('nuevo PAIR válido inmediato tras cada fallo sin reiniciar el trabajador', async () => {
  for (const [status, code] of CASES) {
    let call = 0;
    const { sw, store } = await loadSw({
      initialSession: { 'session:pairing': makePairing('tok-old', 1) },
      fetchImpl: async () => {
        call += 1;
        if (call === 1) {
          return new Response(JSON.stringify({ code }), { status });
        }
        return new Response(
          JSON.stringify({
            token: 'tok-fresh',
            pairEpoch: 2,
            expiresAt: new Date(Date.now() + 60_000).toISOString(),
          }),
          { status: 200 },
        );
      },
    });

    const first = await resolveOrTimeout(sw.handlePair(CONFIG, { pairingCode: 'STALE' }));
    assert.equal(first?.__timedOut, undefined, `Primer PAIR bloqueado en ${status} ${code}`);
    assert.equal(first.ok, false);

    const second = await resolveOrTimeout(sw.handlePair(CONFIG, { pairingCode: 'FRESH' }));
    assert.equal(second?.__timedOut, undefined, `Segundo PAIR bloqueado tras ${status} ${code}`);
    assert.equal(second.ok, true);
    assert.equal(second.pairEpoch, 2);
    assert.equal(store.get('session:pairing')?.bearerToken, 'tok-fresh');
  }
});

test('respuesta 401 tardía de token A no borra una sesión nueva B', async () => {
  let releasePending;
  const pendingGate = new Promise((resolve) => {
    releasePending = resolve;
  });

  const { sw, store } = await loadSw({
    initialSession: { 'session:pairing': makePairing('tok-A', 1) },
    fetchImpl: async (url) => {
      if (url.endsWith('/pending')) {
        await pendingGate;
        return new Response(JSON.stringify({ code: 'no_autorizado' }), { status: 401 });
      }
      return new Response(
        JSON.stringify({
          token: 'tok-B',
          pairEpoch: 2,
          expiresAt: new Date(Date.now() + 60_000).toISOString(),
        }),
        { status: 200 },
      );
    },
  });

  const pendingPromise = sw.handleFetchPending(CONFIG);
  await tick();
  const pairRes = await sw.handlePair(CONFIG, { pairingCode: 'NEW-B' });
  assert.equal(pairRes.ok, true);
  assert.equal(store.get('session:pairing')?.bearerToken, 'tok-B');

  releasePending();
  const pendingRes = await pendingPromise;
  assert.equal(pendingRes.ok, false);
  assert.equal(pendingRes.error, 'SESSION_CLEARED');
  assert.equal(store.get('session:pairing')?.bearerToken, 'tok-B',
    'Un 401 tardío de tok-A jamás debe borrar tok-B');
});

test('A2-02: 200 tardío de FETCH_PENDING tras re-emparejar (cambio de pairEpoch/cuenta) no contamina la nueva sesión', async () => {
  let releaseOldPending;
  const oldPendingGate = new Promise((resolve) => {
    releaseOldPending = resolve;
  });

  const { sw, store } = await loadSw({
    initialSession: { 'session:pairing': makePairing('tok-A', 1) },
    fetchImpl: async (url) => {
      if (url.endsWith('/pending')) {
        await oldPendingGate;
        return new Response(
          JSON.stringify({
            id: '11111111-1111-4111-8111-111111111111',
            problemId: 116,
            language: 'JAVA',
            codeSha256: 'a'.repeat(64),
            codeBytes: 12,
            state: 'PREPARED',
            version: 1,
            expiresAt: new Date(Date.now() + 60_000).toISOString(),
          }),
          { status: 200 },
        );
      }
      return new Response(
        JSON.stringify({
          token: 'tok-B',
          pairEpoch: 2,
          expiresAt: new Date(Date.now() + 60_000).toISOString(),
        }),
        { status: 200 },
      );
    },
  });

  const oldPendingPromise = sw.handleFetchPending(CONFIG);
  await tick();
  const pairRes = await sw.handlePair(CONFIG, { pairingCode: 'ACCOUNT-B' });
  assert.equal(pairRes.ok, true);
  assert.equal(pairRes.pairEpoch, 2);

  releaseOldPending();
  const lateRes = await oldPendingPromise;
  assert.equal(lateRes.ok, false);
  assert.equal(lateRes.error, 'PAIR_EPOCH_MISMATCH');
  assert.equal(store.get('session:pending'), undefined,
    'Un 200 tardío de sesión A no debe escribir PENDING_KEY en sesión B');
  const statusB = await sw.handleStatus(CONFIG, {});
  assert.equal(statusB.paired, true);
  assert.equal(statusB.pairEpoch, 2);
  assert.equal(statusB.pendingIntent, null);
});

test('A2-02: 200 tardío (con intento o null) tras UNLINK o con sesión B ya poblada no contamina ni borra PENDING_KEY', async () => {
  // 1. Tras UNLINK, un 200 tardío no debe crear PENDING_KEY en una sesión borrada.
  {
    let releaseOld;
    const gate = new Promise((r) => { releaseOld = r; });
    const { sw, store } = await loadSw({
      initialSession: { 'session:pairing': makePairing('tok-A', 1) },
      fetchImpl: async (url) => {
        if (url.endsWith('/pending')) {
          await gate;
          return new Response(
            JSON.stringify({
              id: '22222222-2222-4222-8222-222222222222',
              problemId: 116,
              language: 'C',
              codeSha256: 'b'.repeat(64),
              codeBytes: 10,
              state: 'PREPARED',
              version: 1,
              expiresAt: new Date(Date.now() + 60_000).toISOString(),
            }),
            { status: 200 },
          );
        }
        return new Response(null, { status: 204 });
      },
    });
    const oldP = sw.handleFetchPending(CONFIG);
    await tick();
    const unlinkRes = await sw.handleUnlink(CONFIG);
    assert.equal(unlinkRes.ok, true);
    releaseOld();
    const lateRes = await oldP;
    assert.equal(lateRes.ok, false);
    assert.equal(lateRes.error, 'SESSION_CLEARED');
    assert.deepEqual([...store.keys()], ['session:manual_unlink'], 'Tras UNLINK solo debe quedar el bloqueo session:manual_unlink');
  }

  // 2. Un 200 null tardío de sesión A no debe borrar el pendingIntent legítimo ya cargado en sesión B.
  {
    let releaseOld;
    const gate = new Promise((r) => { releaseOld = r; });
    const { sw, store } = await loadSw({
      initialSession: { 'session:pairing': makePairing('tok-A', 1) },
      fetchImpl: async (url, init) => {
        if (url.endsWith('/pending') && init?.headers?.Authorization === 'Bearer tok-A') {
          await gate;
          return new Response('null', { status: 200 });
        }
        if (url.endsWith('/pending') && init?.headers?.Authorization === 'Bearer tok-B') {
          return new Response(
            JSON.stringify({
              id: '33333333-3333-4333-8333-333333333333',
              problemId: 200,
              language: 'CPP',
              codeSha256: 'c'.repeat(64),
              codeBytes: 20,
              state: 'PREPARED',
              version: 1,
              expiresAt: new Date(Date.now() + 60_000).toISOString(),
            }),
            { status: 200 },
          );
        }
        return new Response(
          JSON.stringify({
            token: 'tok-B',
            pairEpoch: 2,
            expiresAt: new Date(Date.now() + 60_000).toISOString(),
          }),
          { status: 200 },
        );
      },
    });
    const oldP = sw.handleFetchPending(CONFIG);
    await tick();
    assert.equal((await sw.handlePair(CONFIG, { pairingCode: 'NEW-B' })).ok, true);
    const freshB = await sw.handleFetchPending(CONFIG);
    assert.equal(freshB.ok, true);
    assert.equal(freshB.pendingIntent.intentId, '33333333-3333-4333-8333-333333333333');

    releaseOld();
    const lateA = await oldP;
    assert.equal(lateA.ok, false);
    assert.equal(lateA.error, 'PAIR_EPOCH_MISMATCH');
    assert.equal(store.get('session:pending')?.intentId, '33333333-3333-4333-8333-333333333333',
      'Un 200 null tardío de tok-A no debe borrar el pendingIntent de tok-B');
  }
});

test('regresión #163: matriz extendida UNLINK_UNCONFIRMED y concurrencia PAIR+UNLINK+FETCH_PENDING sin bloqueos', async () => {
  const failModes = [
    async () => new Response(JSON.stringify({ code: 'demasiadas_solicitudes' }), { status: 429 }),
    async () => new Response(JSON.stringify({ code: 'reclamo_rechazado' }), { status: 409 }),
    async () => new Response(JSON.stringify({ code: 'error_interno' }), { status: 500 }),
    async () => new Response(JSON.stringify({ code: 'no_disponible' }), { status: 503 }),
    async () => {
      const e = new Error('timeout');
      e.name = 'TimeoutError';
      throw e;
    },
    async () => {
      throw new TypeError('Failed to fetch');
    },
  ];
  for (const fetchImpl of failModes) {
    const { sw, store, events } = await loadSw({
      initialSession: { 'session:pairing': makePairing('tok-u', 3) },
      fetchImpl,
    });
    const res = await resolveOrTimeout(sw.handleUnlink(CONFIG));
    assert.equal(res?.__timedOut, undefined);
    assert.equal(res.ok, false);
    assert.equal(res.serverRevoked, false);
    assert.equal(res.localCleared, true);
    assert.equal(res.error, 'UNLINK_UNCONFIRMED');
    assert.equal(events.requests.length, 1);
    assert.deepEqual([...store.keys()], ['session:manual_unlink']);
  }

  let releasePair;
  let releasePending;
  const pairGate = new Promise((r) => { releasePair = r; });
  const pendingGate = new Promise((r) => { releasePending = r; });
  const { sw } = await loadSw({
    initialSession: { 'session:pairing': makePairing('tok-A', 1) },
    fetchImpl: async (url) => {
      if (url.endsWith('/pending')) {
        await pendingGate;
        return new Response(JSON.stringify({ code: 'no_autorizado' }), { status: 401 });
      }
      if (url.endsWith('/pair/complete')) {
        await pairGate;
        return new Response(
          JSON.stringify({
            token: 'tok-B',
            pairEpoch: 2,
            expiresAt: new Date(Date.now() + 60_000).toISOString(),
          }),
          { status: 200 },
        );
      }
      return new Response(null, { status: 204 });
    },
  });
  const pPending = sw.handleFetchPending(CONFIG);
  const pPair = sw.handlePair(CONFIG, { pairingCode: 'CONC' });
  const pUnlink = sw.handleUnlink(CONFIG);
  releasePair();
  releasePending();
  const [r1, r2, r3] = await Promise.all([
    resolveOrTimeout(pPending),
    resolveOrTimeout(pPair),
    resolveOrTimeout(pUnlink),
  ]);
  assert.equal(r1?.__timedOut, undefined);
  assert.equal(r2?.__timedOut, undefined);
  assert.equal(r3?.__timedOut, undefined);
});

async function resolveWithinMs(promise, ms = 500) {
  let timer;
  try {
    return await Promise.race([
      promise,
      new Promise((resolve) => {
        timer = setTimeout(() => resolve({ __timedOut: true }), ms);
      }),
    ]);
  } finally {
    clearTimeout(timer);
  }
}

async function sha256HexLocal(text) {
  const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(text));
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, '0')).join('');
}

test('A3-01: respuesta tardía de /claim tras PAIR no borra PENDING_KEY ni contamina session:tab de sesión B', async () => {
  const intentA = '11111111-1111-4111-8111-111111111111';
  const intentB = '22222222-2222-4222-8222-222222222222';
  const code = 'class Main {}';
  const sha = await sha256HexLocal(code);

  const modes = [
    {
      name: '500',
      makeResp: async () => new Response(JSON.stringify({ code: 'error_interno' }), { status: 500 }),
    },
    {
      name: 'timeout',
      makeResp: async () => {
        const e = new Error('timeout');
        e.name = 'TimeoutError';
        throw e;
      },
    },
    {
      name: '200-valid',
      makeResp: async () =>
        new Response(
          JSON.stringify({
            id: intentA,
            problemId: 116,
            language: 'JAVA',
            version: 2,
            pairEpoch: 1,
            code,
            codeBytes: code.length,
            codeSha256: sha,
          }),
          { status: 200 },
        ),
    },
    {
      name: '200-invalid-payload',
      makeResp: async () => new Response(JSON.stringify({ id: intentA, pairEpoch: 1 }), { status: 200 }),
    },
    {
      name: '200-bad-digest',
      makeResp: async () =>
        new Response(
          JSON.stringify({
            id: intentA,
            problemId: 116,
            language: 'JAVA',
            version: 2,
            pairEpoch: 1,
            code,
            codeBytes: code.length,
            codeSha256: 'f'.repeat(64),
          }),
          { status: 200 },
        ),
    },
  ];

  for (const mode of modes) {
    let releaseClaim;
    const claimGate = new Promise((r) => { releaseClaim = r; });
    let sendCalls = 0;
    const { sw, store } = await loadSw({
      initialSession: {
        'session:pairing': makePairing('tok-A', 1),
        'session:pending': { intentId: intentA, problemId: '116', language: 'JAVA', version: 1 },
        'session:tab:10': {
          pairEpoch: 1,
          intentId: null,
          tabId: 10,
          documentId: 'doc-10',
          navigationEpoch: 1,
          problemId: '116',
          pageState: 'FORM_READY',
          state: 'FORM_READY',
        },
      },
      fetchImpl: async (url, init) => {
        if (url.includes('/claim')) {
          await claimGate;
          return mode.makeResp();
        }
        if (url.endsWith('/pair/complete')) {
          return new Response(
            JSON.stringify({
              token: 'tok-B',
              pairEpoch: 2,
              expiresAt: new Date(Date.now() + 60_000).toISOString(),
            }),
            { status: 200 },
          );
        }
        if (url.endsWith('/pending') && init?.headers?.Authorization === 'Bearer tok-B') {
          return new Response(
            JSON.stringify({
              id: intentB,
              problemId: 217,
              language: 'CPP',
              codeSha256: 'b'.repeat(64),
              codeBytes: 20,
              state: 'PREPARED',
              version: 1,
              expiresAt: new Date(Date.now() + 60_000).toISOString(),
            }),
            { status: 200 },
          );
        }
        return new Response(null, { status: 204 });
      },
      sendMessageImpl: async () => {
        sendCalls += 1;
        return { ok: true, entryId: 'e-late', receipts: { UNCHANGED: 'u', CHANGED: 'c', UNKNOWN: 'k' } };
      },
    });

    const deliverP = sw.handleDeliverIntent(CONFIG, { tabId: 10, intentId: intentA });
    await tick();
    assert.equal((await sw.handlePair(CONFIG, { pairingCode: 'PAIR-B' })).ok, true);
    assert.equal((await sw.handleFetchPending(CONFIG)).ok, true);
    assert.equal(store.get('session:pending')?.intentId, intentB);

    releaseClaim();
    const res = await resolveWithinMs(deliverP);
    assert.equal(res?.__timedOut, undefined, `mode=${mode.name} no debe bloquearse`);
    assert.equal(res.ok, false, `mode=${mode.name} debe fallar sin entregar`);
    assert.equal(res.error, 'PAIR_EPOCH_MISMATCH', `mode=${mode.name} debe devolver PAIR_EPOCH_MISMATCH`);
    assert.equal(sendCalls, 0, `mode=${mode.name} nunca debe invocar sendMessage tras cambio de sesión`);
    assert.equal(
      store.get('session:pending')?.intentId,
      intentB,
      `mode=${mode.name} no debe borrar PENDING_KEY de sesión B`,
    );
    assert.equal(
      store.get('session:tab:10'),
      undefined,
      `mode=${mode.name} no debe contaminar session:tab:10 con CLAIM_LOST de sesión A`,
    );
  }
});

test('A3-01: respuesta tardía de /claim o sendMessage tras UNLINK (204/429) no deja claves residuales', async () => {
  const intentA = '11111111-1111-4111-8111-111111111111';
  const code = 'class Main {}';
  const sha = await sha256HexLocal(code);

  // 1. /claim tardío (500 o 200) tras UNLINK 204 y UNLINK 429
  for (const [unlinkStatus, claimStatus] of [[204, 500], [429, 200]]) {
    let releaseClaim;
    const claimGate = new Promise((r) => { releaseClaim = r; });
    const { sw, store } = await loadSw({
      initialSession: {
        'session:pairing': makePairing('tok-A', 1),
        'session:pending': { intentId: intentA, problemId: '116', language: 'JAVA', version: 1 },
        'session:tab:10': {
          pairEpoch: 1,
          intentId: null,
          tabId: 10,
          documentId: 'doc-10',
          navigationEpoch: 1,
          problemId: '116',
          pageState: 'FORM_READY',
          state: 'FORM_READY',
        },
      },
      fetchImpl: async (url) => {
        if (url.includes('/claim')) {
          await claimGate;
          if (claimStatus === 500) {
            return new Response(JSON.stringify({ code: 'error_interno' }), { status: 500 });
          }
          return new Response(
            JSON.stringify({
              id: intentA,
              problemId: 116,
              language: 'JAVA',
              version: 2,
              pairEpoch: 1,
              code,
              codeBytes: code.length,
              codeSha256: sha,
            }),
            { status: 200 },
          );
        }
        return unlinkStatus === 204
          ? new Response(null, { status: 204 })
          : new Response(JSON.stringify({ code: 'demasiadas_solicitudes' }), { status: 429 });
      },
    });
    const deliverP = sw.handleDeliverIntent(CONFIG, { tabId: 10, intentId: intentA });
    await tick();
    await sw.handleUnlink(CONFIG);
    assert.deepEqual([...store.keys()], ['session:manual_unlink']);
    releaseClaim();
    const res = await resolveWithinMs(deliverP);
    assert.equal(res?.__timedOut, undefined);
    assert.equal(res.ok, false);
    assert.equal(res.error, 'SESSION_CLEARED');
    assert.deepEqual([...store.keys()], ['session:manual_unlink'], `UNLINK ${unlinkStatus} + claim ${claimStatus} no debe dejar claves residuales`);
  }

  // 2. UNLINK durante chrome.tabs.sendMessage en vuelo: no debe reescribir session:tab:10 al resolverse sendMessage
  {
    let releaseSend;
    const sendGate = new Promise((r) => { releaseSend = r; });
    const { sw, store } = await loadSw({
      initialSession: {
        'session:pairing': makePairing('tok-A', 1),
        'session:pending': { intentId: intentA, problemId: '116', language: 'JAVA', version: 1 },
        'session:tab:10': {
          pairEpoch: 1,
          intentId: null,
          tabId: 10,
          documentId: 'doc-10',
          navigationEpoch: 1,
          problemId: '116',
          pageState: 'FORM_READY',
          state: 'FORM_READY',
        },
      },
      fetchImpl: async (url) => {
        if (url.includes('/claim')) {
          return new Response(
            JSON.stringify({
              id: intentA,
              problemId: 116,
              language: 'JAVA',
              version: 2,
              pairEpoch: 1,
              code,
              codeBytes: code.length,
              codeSha256: sha,
            }),
            { status: 200 },
          );
        }
        return new Response(null, { status: 204 });
      },
      sendMessageImpl: async () => {
        await sendGate;
        return { ok: true, entryId: 'entry-1', receipts: { UNCHANGED: 'u', CHANGED: 'c', UNKNOWN: 'k' } };
      },
    });
    const deliverP = sw.handleDeliverIntent(CONFIG, { tabId: 10, intentId: intentA });
    await tick();
    await tick();
    await sw.handleUnlink(CONFIG);
    assert.deepEqual([...store.keys()], ['session:manual_unlink']);
    releaseSend();
    const res = await resolveWithinMs(deliverP);
    assert.equal(res?.__timedOut, undefined);
    assert.equal(res.ok, false);
    assert.equal(res.error, 'SESSION_CLEARED');
    assert.deepEqual([...store.keys()], ['session:manual_unlink'], 'sendMessage tardío tras UNLINK no debe reescribir session:tab:10');
  }
});

test('A3-01: estrés multi-operación con DELIVER_INTENT, PAIR, UNLINK y FETCH_PENDING sin deadlocks', async () => {
  let epoch = 1;
  const { sw } = await loadSw({
    initialSession: { 'session:pairing': makePairing('tok-1', 1) },
    fetchImpl: async (url) => {
      await tick();
      if (url.endsWith('/pair/complete')) {
        epoch += 1;
        return new Response(
          JSON.stringify({
            token: `tok-${epoch}`,
            pairEpoch: epoch,
            expiresAt: new Date(Date.now() + 60_000).toISOString(),
          }),
          { status: 200 },
        );
      }
      if (url.endsWith('/unlink')) {
        return new Response(null, { status: epoch % 2 === 0 ? 204 : 429 });
      }
      if (url.endsWith('/pending')) {
        return new Response(
          JSON.stringify({
            id: '99999999-9999-4999-8999-999999999999',
            problemId: 116,
            language: 'JAVA',
            codeSha256: 'a'.repeat(64),
            codeBytes: 12,
            state: 'PREPARED',
            version: 1,
            expiresAt: new Date(Date.now() + 60_000).toISOString(),
          }),
          { status: 200 },
        );
      }
      if (url.includes('/claim')) {
        return new Response(JSON.stringify({ code: 'error_interno' }), { status: 500 });
      }
      return new Response(JSON.stringify({ version: 2 }), { status: 200 });
    },
  });
  const ops = [];
  for (let i = 0; i < 8; i += 1) {
    const tabId = (i % 3) + 1;
    ops.push(
      sw.handleSendPageReady(
        { tabId, documentId: `doc-${i}`, parsedUrl: { remoteId: '116' } },
        { type: 'SEND_PAGE_READY', problemId: '116', pageState: 'FORM_READY', navigationEpoch: 1 },
      ),
      sw.handleFetchPending(CONFIG),
      sw.handleDeliverIntent(CONFIG, { tabId, intentId: '99999999-9999-4999-8999-999999999999' }),
      sw.handlePair(CONFIG, { pairingCode: `C-${i}` }),
      sw.handleUnlink(CONFIG),
      sw.handleSubmissionCandidate(
        CONFIG,
        { tabId, documentId: `sub-${i}`, parsedUrl: { remoteId: '70001' } },
        { type: 'SUBMISSION_CANDIDATE', remoteId: '70001', navigationEpoch: 1 },
      ),
    );
  }
  const results = await Promise.all(ops.map((p) => resolveOrTimeout(p)));
  const timedOut = results.filter((r) => r?.__timedOut).length;
  assert.equal(timedOut, 0, `Deadlock detectado: ${timedOut}/${results.length}`);
});

test('E-01: idleExpiresAt limita la sesión efectiva, expira localmente y se refresca tras petición autenticada', async () => {
  const absExpires = new Date(Date.now() + 30 * 60_000).toISOString();
  const shortIdle = new Date(Date.now() + 5_000).toISOString();
  const { sw, store } = await loadSw({
    fetchImpl: async (url) => {
      if (url.endsWith('/pair/complete')) {
        return new Response(
          JSON.stringify({
            token: 'tok-idle',
            pairEpoch: 3,
            expiresAt: absExpires,
            idleExpiresAt: shortIdle,
          }),
          { status: 200 },
        );
      }
      if (url.endsWith('/pending')) {
        return new Response('null', { status: 200 });
      }
      return new Response(null, { status: 204 });
    },
  });

  const pairRes = await sw.handlePair(CONFIG, { pairingCode: 'CODE-IDLE' });
  assert.equal(pairRes.ok, true);
  assert.equal(pairRes.expiresAt, shortIdle);

  const st1 = await sw.handleStatus(CONFIG, {});
  assert.equal(st1.paired, true);
  assert.equal(st1.expiresAt, shortIdle);

  // Tras llamada autenticada exitosa, idleExpiresAt avanza (topeado por expiresAt absoluto).
  const fetchRes = await sw.handleFetchPending(CONFIG);
  assert.equal(fetchRes.ok, true);
  const st2 = await sw.handleStatus(CONFIG, {});
  assert.equal(st2.paired, true);
  assert.ok(Date.parse(st2.idleExpiresAt) > Date.parse(shortIdle));
  assert.ok(Date.parse(st2.idleExpiresAt) <= Date.parse(absExpires));

  // Si idleExpiresAt ya venció aunque expiresAt absoluto siga vigente, la sesión se limpia localmente.
  const current = store.get('session:pairing');
  store.set('session:pairing', {
    ...current,
    idleExpiresAt: new Date(Date.now() - 1000).toISOString(),
  });
  const stExpired = await sw.handleStatus(CONFIG, {});
  assert.equal(stExpired.paired, false);
  assert.equal(store.has('session:pairing'), false);
});

test('E-02: readPending limpia localmente un intento cuyo expiresAt ya venció', async () => {
  const { sw, store } = await loadSw({
    initialSession: {
      'session:pairing': makePairing('tok-p', 1, 60_000),
      'session:pending': {
        intentId: '11111111-1111-4111-8111-111111111111',
        problemId: '116',
        language: 'JAVA',
        version: 1,
        expiresAt: new Date(Date.now() - 5000).toISOString(),
      },
    },
  });
  const st = await sw.handleStatus(CONFIG, {});
  assert.equal(st.paired, true);
  assert.equal(st.pendingIntent, null);
  assert.equal(store.has('session:pending'), false);
});

test('E-03 y E-04: SEND_PAGE_READY preserva DELIVERED/CLAIMING y tabs.onUpdated limpia solo estados obsoletos', async () => {
  const { sw, store, events } = await loadSw({
    initialSession: {
      'session:pairing': makePairing('tok-nav', 1, 60_000),
      'session:tab:7': {
        tabId: 7,
        documentId: 'doc-ready',
        navigationEpoch: 1,
        problemId: '116',
        pageState: 'FORM_READY',
        state: 'FORM_READY',
      },
      'session:tab:8': {
        tabId: 8,
        documentId: 'doc-deliv',
        navigationEpoch: 1,
        problemId: '116',
        pageState: 'FORM_READY',
        state: 'DELIVERED',
        intentId: 'int-deliv',
      },
      'session:tab:9': {
        tabId: 9,
        documentId: 'doc-claim',
        navigationEpoch: 1,
        problemId: '116',
        pageState: 'FORM_READY',
        state: 'CLAIMING',
        intentId: 'int-claim',
      },
    },
  });
  assert.equal(events.onUpdatedListeners.length, 1);

  // SEND_PAGE_READY repetido sobre el mismo documento en DELIVERED o CLAIMING no lo sobrescribe.
  await sw.handleSendPageReady(
    { tabId: 8, documentId: 'doc-deliv', parsedUrl: { remoteId: '116' } },
    { type: 'SEND_PAGE_READY', problemId: '116', pageState: 'FORM_READY', navigationEpoch: 1 },
  );
  await sw.handleSendPageReady(
    { tabId: 9, documentId: 'doc-claim', parsedUrl: { remoteId: '116' } },
    { type: 'SEND_PAGE_READY', problemId: '116', pageState: 'FORM_READY', navigationEpoch: 1 },
  );
  assert.equal(store.get('session:tab:8').state, 'DELIVERED');
  assert.equal(store.get('session:tab:9').state, 'CLAIMING');

  // Al iniciar navegación (status='loading'), FORM_READY se limpia pero DELIVERED y CLAIMING se preservan.
  for (const tabId of [7, 8, 9]) {
    events.onUpdatedListeners[0](tabId, { status: 'loading' });
  }
  for (let i = 0; i < 10; i += 1) {
    await tick();
  }
  assert.equal(store.has('session:tab:7'), false, 'FORM_READY obsoleto debe limpiarse');
  assert.equal(store.get('session:tab:8').state, 'DELIVERED', 'DELIVERED debe preservarse para S8');
  assert.equal(store.get('session:tab:9').state, 'CLAIMING', 'CLAIMING debe preservarse');
});

test('STATUS limpia DELIVERED abandonado (sin submit) y preserva DELIVERED vivo o con submit reciente (S8)', async () => {
  // (a) Documento muerto sin submitObservedAt -> limpia session:tab:20 y devuelve activeTab=null
  const dead = await loadSw({
    initialSession: {
      'session:pairing': makePairing('tok-dead', 1, 60_000),
      'session:tab:20': {
        tabId: 20,
        documentId: 'doc-dead',
        navigationEpoch: 1,
        problemId: '116',
        pageState: 'FORM_READY',
        state: 'DELIVERED',
        intentId: 'int-dead',
      },
    },
    sendMessageImpl: async () => {
      throw new Error('No receiving end');
    },
  });
  const stDead = await dead.sw.handleStatus(CONFIG, { tabId: 20 });
  assert.equal(stDead.activeTab, null);
  assert.equal(dead.store.has('session:tab:20'), false);

  // (b) Documento vivo respondiendo PING_DOCUMENT -> preserva DELIVERED
  const alive = await loadSw({
    initialSession: {
      'session:pairing': makePairing('tok-alive', 1, 60_000),
      'session:tab:21': {
        tabId: 21,
        documentId: 'doc-alive',
        navigationEpoch: 2,
        problemId: '116',
        pageState: 'FORM_READY',
        state: 'DELIVERED',
        intentId: 'int-alive',
      },
    },
    sendMessageImpl: async (_tabId, payload) => {
      assert.equal(payload.type, 'PING_DOCUMENT');
      return { ok: true, alive: true, navigationEpoch: 2 };
    },
  });
  const stAlive = await alive.sw.handleStatus(CONFIG, { tabId: 21 });
  assert.equal(stAlive.activeTab?.state, 'DELIVERED');
  assert.equal(alive.store.has('session:tab:21'), true);

  // (c) Documento descargado tras submitObservedAt reciente (<15 s) -> preserva para S8
  const inFlight = await loadSw({
    initialSession: {
      'session:pairing': makePairing('tok-s8', 1, 60_000),
      'session:tab:22': {
        tabId: 22,
        documentId: 'doc-s8',
        navigationEpoch: 1,
        problemId: '116',
        pageState: 'FORM_READY',
        state: 'DELIVERED',
        intentId: 'int-s8',
        submitObservedAt: new Date().toISOString(),
      },
    },
    sendMessageImpl: async () => {
      throw new Error('Document unloaded during redirect');
    },
  });
  const stS8 = await inFlight.sw.handleStatus(CONFIG, { tabId: 22 });
  assert.equal(stS8.activeTab?.state, 'DELIVERED');
  assert.equal(inFlight.store.has('session:tab:22'), true);
});

test('G2-A+: observeVerdict se activa solo si pairing.verdictObserve===true y correlacionado, deduplica y se detiene ante revocación', async () => {
  const intentId = '22222222-2222-4222-8222-222222222222';

  // (a) Sin verdictObserve en pairing -> observeVerdict=false y SUBMISSION_VERDICT rechazado
  const disabled = await loadSw({
    initialSession: {
      'session:pairing': { ...makePairing('tok-a', 1, 60_000), verdictObserve: false },
      'session:tab:30': {
        pairEpoch: 1,
        intentId,
        intentVersion: 2,
        tabId: 30,
        documentId: 'doc-send-30',
        navigationEpoch: 1,
        problemId: '116',
        state: 'DELIVERED',
        changeReport: 'UNCHANGED',
        submitObservedAt: new Date().toISOString(),
      },
    },
    fetchImpl: async () => new Response(JSON.stringify({ state: 'CANDIDATE', version: 3 }), { status: 200 }),
  });
  const candOff = await disabled.sw.handleSubmissionCandidate(
    CONFIG,
    { tabId: 30, documentId: 'doc-sub-30', parsedUrl: { remoteId: '91001' } },
    { type: 'SUBMISSION_CANDIDATE', remoteId: '91001', navigationEpoch: 1 },
  );
  assert.equal(candOff.observeVerdict, false);
  const vOff = await disabled.sw.handleSubmissionVerdict(
    CONFIG,
    { tabId: 30, documentId: 'doc-sub-30', parsedUrl: { remoteId: '91001' } },
    { type: 'SUBMISSION_VERDICT', intentId, remoteId: '91001', navigationEpoch: 1, verdictRaw: 'AC' },
  );
  assert.equal(vOff.ok, false);
  assert.equal(vOff.error, 'VERDICT_OBSERVE_DISABLED');
  assert.equal(vOff.stopObserving, true);

  // (b) Con verdictObserve=true: IQ -> duplicado IQ -> AC -> regresión WA bloqueada
  let backendVer = 3;
  const active = await loadSw({
    initialSession: {
      'session:pairing': { ...makePairing('tok-b', 2, 60_000), verdictObserve: true },
      'session:tab:31': {
        pairEpoch: 2,
        intentId,
        intentVersion: 2,
        tabId: 31,
        documentId: 'doc-send-31',
        navigationEpoch: 1,
        problemId: '116',
        state: 'DELIVERED',
        changeReport: 'CHANGED',
        submitObservedAt: new Date().toISOString(),
      },
    },
    fetchImpl: async (url, init) => {
      const payload = JSON.parse(init.body);
      if (payload.verdictRaw) {
        backendVer += 1;
        return new Response(
          JSON.stringify({
            applied: true,
            duplicateEvent: false,
            state: payload.verdictRaw === 'IQ' ? 'CANDIDATE' : 'OBSERVED',
            version: backendVer,
          }),
          { status: 200 },
        );
      }
      return new Response(JSON.stringify({ state: 'CANDIDATE', version: 3 }), { status: 200 });
    },
  });
  const candOn = await active.sw.handleSubmissionCandidate(
    CONFIG,
    { tabId: 31, documentId: 'doc-sub-31', parsedUrl: { remoteId: '91002' } },
    { type: 'SUBMISSION_CANDIDATE', remoteId: '91002', navigationEpoch: 1 },
  );
  assert.equal(candOn.observeVerdict, true);
  assert.equal(candOn.intentId, intentId);

  const rMismatch = await active.sw.handleSubmissionVerdict(
    CONFIG,
    { tabId: 31, documentId: 'doc-sub-31', parsedUrl: { remoteId: '91002' } },
    { type: 'SUBMISSION_VERDICT', intentId, remoteId: '99999', navigationEpoch: 1, verdictRaw: 'AC' },
  );
  assert.equal(rMismatch.ok, false);
  assert.equal(rMismatch.error, 'REMOTE_ID_URL_MISMATCH');
  assert.equal(rMismatch.stopObserving, true);

  const rIq1 = await active.sw.handleSubmissionVerdict(
    CONFIG,
    { tabId: 31, documentId: 'doc-sub-31', parsedUrl: { remoteId: '91002' } },
    { type: 'SUBMISSION_VERDICT', intentId, remoteId: '91002', navigationEpoch: 1, verdictRaw: 'IQ' },
  );
  assert.equal(rIq1.ok, true);
  assert.equal(rIq1.stopObserving, false);

  const reqsBeforeDup = active.events.requests.length;
  const rIqDup = await active.sw.handleSubmissionVerdict(
    CONFIG,
    { tabId: 31, documentId: 'doc-sub-31', parsedUrl: { remoteId: '91002' } },
    { type: 'SUBMISSION_VERDICT', intentId, remoteId: '91002', navigationEpoch: 1, verdictRaw: 'IQ' },
  );
  assert.equal(rIqDup.ok, true);
  assert.equal(rIqDup.duplicate, true);
  assert.equal(active.events.requests.length, reqsBeforeDup, 'IQ duplicado no debe reenviar al backend');

  const rAc = await active.sw.handleSubmissionVerdict(
    CONFIG,
    { tabId: 31, documentId: 'doc-sub-31', parsedUrl: { remoteId: '91002' } },
    { type: 'SUBMISSION_VERDICT', intentId, remoteId: '91002', navigationEpoch: 1, verdictRaw: 'AC' },
  );
  assert.equal(rAc.ok, true);
  assert.equal(rAc.stopObserving, true);
  const sentBody = JSON.parse(active.events.requests.at(-1).body);
  assert.equal(sentBody.phase, 'PAGE_VERDICT_OBSERVED');
  assert.equal(sentBody.verdictRaw, 'AC');
  assert.equal(sentBody.change, 'CHANGED');

  const rAfterTerminal = await active.sw.handleSubmissionVerdict(
    CONFIG,
    { tabId: 31, documentId: 'doc-sub-31', parsedUrl: { remoteId: '91002' } },
    { type: 'SUBMISSION_VERDICT', intentId, remoteId: '91002', navigationEpoch: 1, verdictRaw: 'WA' },
  );
  assert.equal(rAfterTerminal.ok, false);
  assert.equal(rAfterTerminal.stopObserving, true);

  // (c) Reinicio de service worker durante IQ: conserva correlación en session storage y acepta AC posterior
  let sw2Ver = 4;
  const beforeRestart = await loadSw({
    initialSession: {
      'session:pairing': { ...makePairing('tok-r', 3, 60_000), verdictObserve: true },
      'session:tab:32': {
        pairEpoch: 3,
        intentId,
        intentVersion: 3,
        tabId: 32,
        documentId: 'doc-sub-32',
        navigationEpoch: 1,
        problemId: '116',
        state: 'SUBMISSION_CANDIDATE',
        changeReport: 'UNCHANGED',
        remoteId: '91003',
        verdictObserveActive: true,
        lastObservedVerdictRaw: null,
        verdictTerminal: false,
      },
    },
    fetchImpl: async (_url, init) => {
      const payload = JSON.parse(init.body);
      sw2Ver += 1;
      return new Response(
        JSON.stringify({
          applied: true,
          duplicateEvent: false,
          state: payload.verdictRaw === 'IQ' ? 'CANDIDATE' : 'OBSERVED',
          version: sw2Ver,
        }),
        { status: 200 },
      );
    },
  });
  const rRestartIq = await beforeRestart.sw.handleSubmissionVerdict(
    CONFIG,
    { tabId: 32, documentId: 'doc-sub-32', parsedUrl: { remoteId: '91003' } },
    { type: 'SUBMISSION_VERDICT', intentId, remoteId: '91003', navigationEpoch: 1, verdictRaw: 'IQ' },
  );
  assert.equal(rRestartIq.ok, true);
  assert.equal(rRestartIq.stopObserving, false);

  const snapshot = Object.fromEntries(beforeRestart.store.entries());
  const restarted = await loadSw({
    initialSession: snapshot,
    fetchImpl: async (_url, init) => {
      const payload = JSON.parse(init.body);
      sw2Ver += 1;
      return new Response(
        JSON.stringify({
          applied: true,
          duplicateEvent: false,
          state: payload.verdictRaw === 'IQ' ? 'CANDIDATE' : 'OBSERVED',
          version: sw2Ver,
        }),
        { status: 200 },
      );
    },
  });
  const rRestartAc = await restarted.sw.handleSubmissionVerdict(
    CONFIG,
    { tabId: 32, documentId: 'doc-sub-32', parsedUrl: { remoteId: '91003' } },
    { type: 'SUBMISSION_VERDICT', intentId, remoteId: '91003', navigationEpoch: 1, verdictRaw: 'AC' },
  );
  assert.equal(rRestartAc.ok, true);
  assert.equal(rRestartAc.stopObserving, true);
  assert.equal(restarted.events.requests.length, 1);
  assert.equal(JSON.parse(restarted.events.requests[0].body).verdictRaw, 'AC');
});

test('G2-A+ endurecimiento: M47 (verdictObserveActive=true con pairing apagado), 401/403, post-await stale y reintento único de versión', async () => {
  const intentId = '33333333-3333-4333-8333-333333333333';

  // (1) M47 explícito: tabState tiene verdictObserveActive=true pero pairing.verdictObserve=false -> 0 fetch y stopObserving=true
  const m47 = await loadSw({
    initialSession: {
      'session:pairing': { ...makePairing('tok-m47', 1, 60_000), verdictObserve: false },
      'session:tab:40': {
        pairEpoch: 1,
        intentId,
        intentVersion: 3,
        tabId: 40,
        documentId: 'doc-m47',
        navigationEpoch: 1,
        problemId: '116',
        state: 'SUBMISSION_CANDIDATE',
        changeReport: 'UNCHANGED',
        remoteId: '92001',
        verdictObserveActive: true,
        lastObservedVerdictRaw: null,
        verdictTerminal: false,
      },
    },
    fetchImpl: async () => {
      throw new Error('No debe invocarse fetch cuando pairing.verdictObserve !== true');
    },
  });
  const m47Res = await m47.sw.handleSubmissionVerdict(
    CONFIG,
    { tabId: 40, documentId: 'doc-m47', parsedUrl: { remoteId: '92001' } },
    { type: 'SUBMISSION_VERDICT', intentId, remoteId: '92001', navigationEpoch: 1, verdictRaw: 'AC' },
  );
  assert.equal(m47Res.ok, false);
  assert.equal(m47Res.error, 'VERDICT_OBSERVE_DISABLED');
  assert.equal(m47Res.stopObserving, true);
  assert.equal(m47.events.requests.length, 0);

  // (2) HTTP 401 en SUBMISSION_VERDICT limpia sesión y devuelve stopObserving=true
  const on401 = await loadSw({
    initialSession: {
      'session:pairing': { ...makePairing('tok-401', 2, 60_000), verdictObserve: true },
      'session:tab:41': {
        pairEpoch: 2,
        intentId,
        intentVersion: 3,
        tabId: 41,
        documentId: 'doc-401',
        navigationEpoch: 1,
        problemId: '116',
        state: 'SUBMISSION_CANDIDATE',
        changeReport: 'UNCHANGED',
        remoteId: '92002',
        verdictObserveActive: true,
        lastObservedVerdictRaw: null,
        verdictTerminal: false,
      },
    },
    fetchImpl: async () => new Response(JSON.stringify({ code: 'no_autorizado' }), { status: 401 }),
  });
  const r401 = await on401.sw.handleSubmissionVerdict(
    CONFIG,
    { tabId: 41, documentId: 'doc-401', parsedUrl: { remoteId: '92002' } },
    { type: 'SUBMISSION_VERDICT', intentId, remoteId: '92002', navigationEpoch: 1, verdictRaw: 'AC' },
  );
  assert.equal(r401.ok, false);
  assert.equal(r401.stopObserving, true);
  assert.equal(on401.store.has('session:pairing'), false, '401 debe limpiar la sesión emparejada');

  // (3) HTTP 403 observacion_veredicto_desactivada desactiva verdictObserveActive, detiene y conserva pairing G2-A
  const on403 = await loadSw({
    initialSession: {
      'session:pairing': { ...makePairing('tok-403', 3, 60_000), verdictObserve: true },
      'session:tab:42': {
        pairEpoch: 3,
        intentId,
        intentVersion: 3,
        tabId: 42,
        documentId: 'doc-403',
        navigationEpoch: 1,
        problemId: '116',
        state: 'SUBMISSION_CANDIDATE',
        changeReport: 'UNCHANGED',
        remoteId: '92003',
        verdictObserveActive: true,
        lastObservedVerdictRaw: null,
        verdictTerminal: false,
      },
    },
    fetchImpl: async () => new Response(JSON.stringify({ code: 'observacion_veredicto_desactivada' }), { status: 403 }),
  });
  const r403 = await on403.sw.handleSubmissionVerdict(
    CONFIG,
    { tabId: 42, documentId: 'doc-403', parsedUrl: { remoteId: '92003' } },
    { type: 'SUBMISSION_VERDICT', intentId, remoteId: '92003', navigationEpoch: 1, verdictRaw: 'AC' },
  );
  assert.equal(r403.ok, false);
  assert.equal(r403.status, 403);
  assert.equal(r403.stopObserving, true);
  assert.equal(on403.store.get('session:tab:42').verdictObserveActive, false);
  assert.equal(on403.store.has('session:pairing'), true, '403 de alcance G2-A+ debe conservar el emparejamiento G2-A');

  // (4) Post-await stale en SUBMISSION_CANDIDATE: cambio de documentId/navigationEpoch/pairEpoch durante fetch
  let releaseCandFetch;
  const candFetchReady = new Promise((r) => { releaseCandFetch = r; });
  const staleCand = await loadSw({
    initialSession: {
      'session:pairing': { ...makePairing('tok-sc', 4, 60_000), verdictObserve: true },
      'session:tab:43': {
        pairEpoch: 4,
        intentId,
        intentVersion: 2,
        tabId: 43,
        documentId: 'doc-send-43',
        navigationEpoch: 1,
        problemId: '116',
        state: 'DELIVERED',
        changeReport: 'UNCHANGED',
        submitObservedAt: new Date().toISOString(),
      },
    },
    fetchImpl: async () => {
      await candFetchReady;
      return new Response(JSON.stringify({ state: 'CANDIDATE', version: 3, observedRemoteId: '92004' }), { status: 200 });
    },
  });
  const candPromise = staleCand.sw.handleSubmissionCandidate(
    CONFIG,
    { tabId: 43, documentId: 'doc-sub-43', parsedUrl: { remoteId: '92004' } },
    { type: 'SUBMISSION_CANDIDATE', remoteId: '92004', navigationEpoch: 1 },
  );
  await tick();
  await tick();
  // Simular nueva navegación (documentId y navigationEpoch distintos) mientras /observed está en vuelo
  staleCand.store.set('session:tab:43', {
    pairEpoch: 4,
    intentId,
    intentVersion: 99,
    tabId: 43,
    documentId: 'doc-sub-43-new',
    navigationEpoch: 2,
    problemId: '116',
    state: 'SUBMISSION_CANDIDATE',
    changeReport: 'UNCHANGED',
    remoteId: '92004',
    verdictObserveActive: false,
  });
  releaseCandFetch();
  const staleCandRes = await candPromise;
  assert.equal(staleCandRes.observeVerdict, false, 'respuesta tardía tras cambio de documento no debe activar observación');
  assert.equal(staleCand.store.get('session:tab:43').intentVersion, 99, 'respuesta tardía no debe pisar el nuevo documento');
  assert.equal(staleCand.store.get('session:tab:43').verdictObserveActive, false);

  // (5) Post-await stale en SUBMISSION_VERDICT: cambio de navigationEpoch mientras /observed está en vuelo
  let releaseVerFetch;
  const verFetchReady = new Promise((r) => { releaseVerFetch = r; });
  const staleVer = await loadSw({
    initialSession: {
      'session:pairing': { ...makePairing('tok-sv', 5, 60_000), verdictObserve: true },
      'session:tab:44': {
        pairEpoch: 5,
        intentId,
        intentVersion: 4,
        tabId: 44,
        documentId: 'doc-sub-44',
        navigationEpoch: 1,
        problemId: '116',
        state: 'SUBMISSION_CANDIDATE',
        changeReport: 'UNCHANGED',
        remoteId: '92005',
        verdictObserveActive: true,
        lastObservedVerdictRaw: null,
        verdictTerminal: false,
      },
    },
    fetchImpl: async () => {
      await verFetchReady;
      return new Response(JSON.stringify({ applied: true, duplicateEvent: false, state: 'OBSERVED', version: 5, observedRemoteId: '92005' }), { status: 200 });
    },
  });
  const verPromise = staleVer.sw.handleSubmissionVerdict(
    CONFIG,
    { tabId: 44, documentId: 'doc-sub-44', parsedUrl: { remoteId: '92005' } },
    { type: 'SUBMISSION_VERDICT', intentId, remoteId: '92005', navigationEpoch: 1, verdictRaw: 'AC' },
  );
  await tick();
  await tick();
  staleVer.store.set('session:tab:44', {
    ...staleVer.store.get('session:tab:44'),
    documentId: 'doc-sub-44-v2',
    navigationEpoch: 2,
    intentVersion: 7,
    verdictTerminal: false,
  });
  releaseVerFetch();
  const staleVerRes = await verPromise;
  assert.equal(staleVerRes.ok, false);
  assert.equal(staleVerRes.error, 'SUBMISSION_CORRELATION_MISMATCH');
  assert.equal(staleVerRes.stopObserving, true);
  assert.equal(staleVer.store.get('session:tab:44').intentVersion, 7);
  assert.equal(staleVer.store.get('session:tab:44').verdictTerminal, false);

  // (6) Reintento único seguro ante carrera de versión en SW (y tope estricto de 1 reintento)
  const retryBodies = [];
  const retryOk = await loadSw({
    initialSession: {
      'session:pairing': { ...makePairing('tok-rt', 6, 60_000), verdictObserve: true },
      'session:tab:45': {
        pairEpoch: 6,
        intentId,
        intentVersion: 4,
        tabId: 45,
        documentId: 'doc-sub-45',
        navigationEpoch: 1,
        problemId: '116',
        state: 'SUBMISSION_CANDIDATE',
        changeReport: 'UNCHANGED',
        remoteId: '92006',
        verdictObserveActive: true,
        lastObservedVerdictRaw: null,
        verdictTerminal: false,
      },
    },
    fetchImpl: async (_url, init) => {
      const b = JSON.parse(init.body);
      retryBodies.push(b);
      if (retryBodies.length === 1) {
        return new Response(JSON.stringify({
          applied: false,
          duplicateEvent: false,
          state: 'CANDIDATE',
          version: 5,
          observedRemoteId: '92006',
          remoteVerdict: null,
        }), { status: 200 });
      }
      return new Response(JSON.stringify({
        applied: true,
        duplicateEvent: false,
        state: 'OBSERVED',
        version: 6,
        observedRemoteId: '92006',
        remoteVerdict: 'AC',
      }), { status: 200 });
    },
  });
  const rtRes = await retryOk.sw.handleSubmissionVerdict(
    CONFIG,
    { tabId: 45, documentId: 'doc-sub-45', parsedUrl: { remoteId: '92006' } },
    { type: 'SUBMISSION_VERDICT', intentId, remoteId: '92006', navigationEpoch: 1, verdictRaw: 'AC' },
  );
  assert.equal(rtRes.ok, true);
  assert.equal(rtRes.applied, true);
  assert.equal(rtRes.stopObserving, true);
  assert.equal(retryBodies.length, 2, 'debe reintentar exactamente una vez con la nueva versión');
  assert.equal(retryBodies[0].version, 4);
  assert.equal(retryBodies[1].version, 5);
  assert.notEqual(retryBodies[0].nonce, retryBodies[1].nonce, 'el reintento debe usar un nonce nuevo');
  assert.equal(retryOk.store.get('session:tab:45').verdictTerminal, true);
  assert.equal(retryOk.store.get('session:tab:45').intentVersion, 6);

  // Si el segundo intento tampoco aplica, se detiene sin bucle (exactamente 2 llamadas)
  let loopCalls = 0;
  const retryCap = await loadSw({
    initialSession: {
      'session:pairing': { ...makePairing('tok-rc', 7, 60_000), verdictObserve: true },
      'session:tab:46': {
        pairEpoch: 7,
        intentId,
        intentVersion: 4,
        tabId: 46,
        documentId: 'doc-sub-46',
        navigationEpoch: 1,
        problemId: '116',
        state: 'SUBMISSION_CANDIDATE',
        changeReport: 'UNCHANGED',
        remoteId: '92007',
        verdictObserveActive: true,
        lastObservedVerdictRaw: null,
        verdictTerminal: false,
      },
    },
    fetchImpl: async () => {
      loopCalls += 1;
      return new Response(JSON.stringify({
        applied: false,
        duplicateEvent: false,
        state: 'CANDIDATE',
        version: 4 + loopCalls,
        observedRemoteId: '92007',
        remoteVerdict: null,
      }), { status: 200 });
    },
  });
  const rcRes = await retryCap.sw.handleSubmissionVerdict(
    CONFIG,
    { tabId: 46, documentId: 'doc-sub-46', parsedUrl: { remoteId: '92007' } },
    { type: 'SUBMISSION_VERDICT', intentId, remoteId: '92007', navigationEpoch: 1, verdictRaw: 'AC' },
  );
  assert.equal(rcRes.ok, true);
  assert.equal(rcRes.applied, false);
  assert.equal(rcRes.stopObserving, true);
  assert.equal(loopCalls, 2, 'nunca debe reintentar más de una vez');
});

test('content_submission.js ignora respuestas tardías de SUBMISSION_VERDICT de un epoch anterior', async () => {
  const vm = await import('node:vm');
  const contentUrl = new URL('../src/content_submission.js', import.meta.url);
  const src = await readFile(contentUrl, 'utf8');

  const windowListeners = new Map();
  const sentMessages = [];
  const verdictDeferreds = [];
  const verdictNode = {
    isConnected: true,
    hidden: false,
    tagName: 'TD',
    innerText: 'In Queue',
    textContent: 'In Queue',
    getAttribute() { return null; },
    closest() { return null; },
    getClientRects() { return [{}]; },
  };
  let observerCb = null;
  let disconnectCount = 0;

  const sandbox = {
    URL,
    Set,
    Array,
    Object,
    String,
    Boolean,
    JSON,
    console,
    setTimeout(fn) {
      return { fn, cleared: false };
    },
    clearTimeout(t) {
      if (t) t.cleared = true;
    },
    MutationObserver: class {
      constructor(cb) { observerCb = cb; }
      observe() {}
      disconnect() { disconnectCount += 1; }
    },
    chrome: {
      runtime: {
        id: 'liokkefmgjlcllmdpdggpofhofifmbho',
        getManifest: () => ({ content_scripts: [{}, { matches: ['https://aceptaelreto.com/*'] }] }),
        onMessage: { addListener() {} },
        sendMessage(msg) {
          sentMessages.push(msg);
          if (msg.type === 'SUBMISSION_CANDIDATE') {
            return Promise.resolve({
              ok: true,
              observeVerdict: true,
              intentId: '44444444-4444-4444-8444-444444444444',
              remoteId: '93001',
            });
          }
          if (msg.type === 'SUBMISSION_VERDICT') {
            return new Promise((resolve) => {
              verdictDeferreds.push({ msg, resolve });
            });
          }
          return Promise.resolve({ ok: false });
        },
      },
    },
    window: {
      location: { href: 'https://aceptaelreto.com/problem/submission.php?id=93001' },
      getComputedStyle: () => ({ display: 'table-cell', visibility: 'visible', opacity: '1' }),
      addEventListener(type, fn) {
        windowListeners.set(type, fn);
      },
    },
    document: {
      body: {},
      querySelectorAll(sel) {
        if (sel.includes('#verdict')) return [verdictNode];
        return [];
      },
    },
  };

  vm.runInNewContext(src, sandbox, { filename: 'content_submission.js' });
  await tick();
  await tick();
  assert.equal(verdictDeferreds.length, 1, 'epoch 1 debe enviar IQ inicial');
  assert.equal(verdictDeferreds[0].msg.navigationEpoch, 1);

  // Simular BFCache pageshow -> epoch 2 inicia nuevo observador mientras IQ de epoch 1 sigue en vuelo
  windowListeners.get('pageshow')({ persisted: true });
  await tick();
  await tick();
  const disconnectsBeforeStale = disconnectCount;
  assert.equal(verdictDeferreds.length, 2, 'epoch 2 debe enviar su propio IQ sin quedar bloqueado por epoch 1');
  assert.equal(verdictDeferreds[1].msg.navigationEpoch, 2);

  // Respuesta tardía de epoch 1 con stopObserving=true NO debe detener el observador de epoch 2
  verdictDeferreds[0].resolve({ ok: false, stopObserving: true });
  await tick();
  await tick();
  assert.equal(disconnectCount, disconnectsBeforeStale, 'respuesta obsoleta de epoch 1 no debe desconectar epoch 2');

  // El observador de epoch 2 sigue activo y acepta respuesta válida terminal
  verdictDeferreds[1].resolve({ ok: true, stopObserving: false });
  await tick();
  assert.ok(observerCb, 'observerCb debe estar registrado');
});

test('G2-A++: handleAlgoraWake exige pairing.autoSubmit y revalida sesión antes de EXECUTE_AUTO_SUBMIT (P1-3)', async () => {
  const { createHash } = await import('node:crypto');
  const code = 'class Main {}';
  const sha = createHash('sha256').update(code, 'utf8').digest('hex');
  const intentId = '55555555-5555-4555-8555-555555555555';

  // 1) Sin pairing.autoSubmit === true, handleAlgoraWake ignora sin llamar a /pending
  let pendingCallsDisabled = 0;
  const disabledSw = await loadSw({
    initialSession: {
      'session:pairing': {
        ...makePairing('tok-no-auto', 1, 60_000),
        verdictObserve: true,
        backgroundTab: true,
        autoSubmit: false,
      },
    },
    fetchImpl: async () => {
      pendingCallsDisabled += 1;
      return new Response(JSON.stringify(null), { status: 200 });
    },
  });
  const disabledRes = await disabledSw.sw.handleAlgoraWake(CONFIG);
  assert.equal(disabledRes.ignored, true);
  assert.equal(disabledRes.reason, 'AUTO_SUBMIT_NOT_ENABLED');
  assert.equal(pendingCallsDisabled, 0, 'sin autoSubmit no debe consultar /pending');

  // 2) P1-3: si la sesión cambia/se revoca mientras /authorize-submit está en vuelo,
  // jamás debe enviarse EXECUTE_AUTO_SUBMIT y la pestaña secundaria debe cerrarse.
  const sentToTab = [];
  const closedTabs = [];
  let releaseAuth;
  const authGate = new Promise((r) => { releaseAuth = r; });
  let authStarted;
  const authStartedProm = new Promise((r) => { authStarted = r; });

  const raceSw = await loadSw({
    initialSession: {
      'session:pairing': {
        ...makePairing('tok-race-1', 1, 60_000),
        verdictObserve: true,
        backgroundTab: true,
        autoSubmit: true,
      },
    },
    createTabImpl: async () => {
      // Pre-poblar FORM_READY en pestaña 77 para avanzar directo a FILL + authorize-submit
      raceSw.store.set('session:tab:77', {
        tabId: 77,
        documentId: 'doc-77',
        navigationEpoch: 1,
        problemId: '116',
        pageState: 'FORM_READY',
        state: 'FORM_READY',
      });
      return { id: 77 };
    },
    removeTabImpl: async (tabId) => {
      closedTabs.push(tabId);
    },
    sendMessageImpl: async (_tabId, payload) => {
      sentToTab.push(payload.type);
      if (payload.type === 'FILL_INTENT') {
        return {
          ok: true,
          filled: true,
          hasUniqueSubmitControl: true,
          entryId: 'entry-77',
          receipts: { UNCHANGED: 'r1', CHANGED: 'r2', UNKNOWN: 'r3' },
        };
      }
      return { ok: true, submitted: true };
    },
    fetchImpl: async (url) => {
      if (url.endsWith('/pending')) {
        return new Response(JSON.stringify({
          id: intentId,
          problemId: 116,
          language: 'JAVA',
          version: 1,
          codeSha256: sha,
          autoSubmitAuthorized: true,
        }), { status: 200 });
      }
      if (url.endsWith('/claim')) {
        return new Response(JSON.stringify({
          id: intentId,
          problemId: 116,
          language: 'JAVA',
          version: 2,
          pairEpoch: 1,
          code,
          codeBytes: Buffer.byteLength(code, 'utf8'),
          codeSha256: sha,
          autoSubmitAuthorized: true,
        }), { status: 200 });
      }
      if (url.endsWith('/progress')) {
        return new Response(JSON.stringify({ applied: true, version: 3, state: 'CLAIMED' }), { status: 200 });
      }
      if (url.endsWith('/authorize-submit')) {
        authStarted();
        await authGate;
        return new Response(JSON.stringify({
          authorized: true,
          state: 'CLAIMED',
          version: 4,
          observedPhase: 'AUTO_SUBMIT_AUTHORIZED',
        }), { status: 200 });
      }
      return new Response(null, { status: 204 });
    },
  });

  const wakePromise = raceSw.sw.handleAlgoraWake(CONFIG);
  await authStartedProm;
  // Simular desvinculación/cambio de sesión mientras /authorize-submit está en vuelo
  raceSw.store.delete('session:pairing');
  releaseAuth();
  const raceRes = await wakePromise;
  assert.equal(raceRes.ok, false);
  assert.equal(raceRes.error, 'SESSION_CLEARED');
  assert.equal(sentToTab.includes('EXECUTE_AUTO_SUBMIT'), false, 'jamás debe enviar EXECUTE_AUTO_SUBMIT tras perder sesión');
  assert.equal(raceSw.events.requests.some(({ url }) => url.endsWith('/pre-submit-check')), false,
    'no se debe consultar al servidor con la sesión local ya perdida');
  assert.equal(closedTabs.includes(77), true, 'debe cerrar la pestaña secundaria gestionada');
});

test('G2-A++: revalidación previa al envío (servidor) bloquea el dispatch aunque el pairing local siga presente', async () => {
  const { createHash } = await import('node:crypto');
  const code = 'class Main {}';
  const sha = createHash('sha256').update(code, 'utf8').digest('hex');
  const intentId = '66666666-6666-4666-8666-666666666666';
  const sentToTab = [];
  const closedTabs = [];
  let preSubmitCalled = 0;

  const sw = await loadSw({
    initialSession: {
      'session:pairing': {
        ...makePairing('tok-pre-submit', 1, 60_000),
        verdictObserve: true,
        backgroundTab: true,
        autoSubmit: true,
      },
    },
    createTabImpl: async () => {
      sw.store.set('session:tab:77', {
        tabId: 77, documentId: 'doc-77', navigationEpoch: 1, problemId: '116',
        pageState: 'FORM_READY', state: 'FORM_READY',
      });
      return { id: 77 };
    },
    removeTabImpl: async (tabId) => { closedTabs.push(tabId); },
    sendMessageImpl: async (_tabId, payload) => {
      sentToTab.push(payload.type);
      if (payload.type === 'FILL_INTENT') {
        return { ok: true, filled: true, hasUniqueSubmitControl: true, entryId: 'entry-77',
          receipts: { UNCHANGED: 'r1', CHANGED: 'r2', UNKNOWN: 'r3' } };
      }
      return { ok: true, submitted: true };
    },
    fetchImpl: async (url) => {
      if (url.endsWith('/pending')) {
        return new Response(JSON.stringify({ id: intentId, problemId: 116, language: 'JAVA',
          version: 1, codeSha256: sha, autoSubmitAuthorized: true }), { status: 200 });
      }
      if (url.endsWith('/claim')) {
        return new Response(JSON.stringify({ id: intentId, problemId: 116, language: 'JAVA',
          version: 2, pairEpoch: 1, code, codeBytes: Buffer.byteLength(code, 'utf8'),
          codeSha256: sha, autoSubmitAuthorized: true }), { status: 200 });
      }
      if (url.endsWith('/authorize-submit')) {
        return new Response(JSON.stringify({ authorized: true, state: 'CLAIMED', version: 4,
          observedPhase: 'AUTO_SUBMIT_AUTHORIZED' }), { status: 200 });
      }
      if (url.endsWith('/pre-submit-check')) {
        preSubmitCalled += 1;
        // Gate de servidor: pairing/época/sesión ya no vigentes aunque el store local tenga pairing.
        return new Response(JSON.stringify({ valid: false, state: 'CLAIMED', version: 5,
          observedPhase: 'AUTO_SUBMIT_AUTHORIZED' }), { status: 401 });
      }
      if (url.endsWith('/progress')) {
        return new Response(JSON.stringify({ applied: true, version: 6, state: 'RECONCILE' }), { status: 200 });
      }
      return new Response(null, { status: 204 });
    },
  });

  const res = await sw.sw.handleAlgoraWake(CONFIG);
  assert.equal(res.ok, false, 'revalidación de servidor fallida debe rechazar el envío');
  assert.equal(preSubmitCalled, 1, '/pre-submit-check debe consultarse justo antes del dispatch');
  assert.equal(sentToTab.includes('EXECUTE_AUTO_SUBMIT'), false, 'jamás debe enviar EXECUTE_AUTO_SUBMIT si el servidor no revalida');
  assert.equal(closedTabs.includes(77), true, 'debe cerrar la pestaña secundaria gestionada');
  assert.equal(sw.store.get('session:pairing'), undefined, 'sesión limpiada tras revalidación de servidor fallida');
});

for (const outcome of ['accepted', 'unlinked', 'expired', 'lost-body']) {
test(`G2-A++: resultado de revalidación del servidor: ${outcome}`, async () => {
  const { createHash } = await import('node:crypto');
  const code = 'class Main {}';
  const sha = createHash('sha256').update(code, 'utf8').digest('hex');
  const intentId = '77777777-7777-4777-8777-777777777777';
  const sentToTab = [];

  const sw = await loadSw({
    initialSession: {
      'session:pairing': {
        ...makePairing('tok-pre-ok', 1, 60_000),
        verdictObserve: true,
        backgroundTab: true,
        autoSubmit: true,
      },
    },
    createTabImpl: async () => {
      sw.store.set('session:tab:77', {
        tabId: 77, documentId: 'doc-77', navigationEpoch: 1, problemId: '116',
        pageState: 'FORM_READY', state: 'FORM_READY',
      });
      return { id: 77 };
    },
    sendMessageImpl: async (_tabId, payload) => {
      sentToTab.push(payload.type);
      if (payload.type === 'FILL_INTENT') {
        return { ok: true, filled: true, hasUniqueSubmitControl: true, entryId: 'entry-77',
          receipts: { UNCHANGED: 'r1', CHANGED: 'r2', UNKNOWN: 'r3' } };
      }
      return { ok: true, submitted: true };
    },
    fetchImpl: async (url) => {
      if (url.endsWith('/pending')) {
        return new Response(JSON.stringify({ id: intentId, problemId: 116, language: 'JAVA',
          version: 1, codeSha256: sha, autoSubmitAuthorized: true }), { status: 200 });
      }
      if (url.endsWith('/claim')) {
        return new Response(JSON.stringify({ id: intentId, problemId: 116, language: 'JAVA',
          version: 2, pairEpoch: 1, code, codeBytes: Buffer.byteLength(code, 'utf8'),
          codeSha256: sha, autoSubmitAuthorized: true }), { status: 200 });
      }
      if (url.endsWith('/authorize-submit')) {
        return new Response(JSON.stringify({ authorized: true, state: 'CLAIMED', version: 4,
          observedPhase: 'AUTO_SUBMIT_AUTHORIZED' }), { status: 200 });
      }
      if (url.endsWith('/pre-submit-check')) {
        if (outcome === 'unlinked') sw.store.delete('session:pairing');
        if (outcome === 'lost-body') {
          return new Response(new ReadableStream({
            start(controller) { controller.error(new Error('respuesta interrumpida')); },
          }));
        }
        return new Response(JSON.stringify({ valid: true, state: 'CLAIMED', version: 4,
          deadlineMs: outcome === 'expired' ? Date.now() - 1 : Date.now() + 5000,
          observedPhase: 'AUTO_SUBMIT_AUTHORIZED' }), { status: 200 });
      }
      if (url.endsWith('/progress')) {
        return new Response(JSON.stringify({ applied: true, version: 6, state: 'CLAIMED' }), { status: 200 });
      }
      return new Response(null, { status: 204 });
    },
  });

  const res = await sw.sw.handleAlgoraWake(CONFIG);
  const accepted = outcome === 'accepted';
  assert.equal(res.ok, accepted);
  assert.equal(sentToTab.filter((t) => t === 'EXECUTE_AUTO_SUBMIT').length, accepted ? 1 : 0);
  if (outcome === 'lost-body' || outcome === 'expired') {
    assert.equal(sw.store.get('session:auto-job').phase, 'AUTO_SUBMIT_UNCERTAIN');
    assert.ok(sw.events.requests.some(({ url, body }) =>
      url.endsWith('/progress') && JSON.parse(body).phase === 'AUTO_SUBMIT_UNCERTAIN'));
  }
});
}

test('G2-A++ (M72): content_send.js invoca event.preventDefault() ante desincronización y bloquea segundo disparo', async () => {
  const vm = await import('node:vm');
  const { createHash } = await import('node:crypto');
  const contentUrl = new URL('../src/content_send.js', import.meta.url);
  const src = await readFile(contentUrl, 'utf8');

  class FakeEvent {
    constructor(type, opts = {}) {
      this.type = type;
      this.bubbles = Boolean(opts.bubbles);
      this.cancelable = Boolean(opts.cancelable);
      this.defaultPrevented = false;
      this.isTrusted = false;
      this.eventPhase = 0;
    }
    preventDefault() {
      this.defaultPrevented = true;
    }
  }
  class FakeElement {
    constructor(tag) {
      this.tagName = tag;
      this.attrs = new Map();
      this.disabled = false;
      this.readOnly = false;
      this.listeners = [];
      this.children = [];
      this.classList = { contains: () => false };
    }
    hasAttribute(k) { return this.attrs.has(k); }
    getAttribute(k) { return this.attrs.has(k) ? this.attrs.get(k) : null; }
    addEventListener(type, fn, opts) {
      const capture = typeof opts === 'boolean' ? opts : Boolean(opts?.capture);
      const once = typeof opts === 'object' && Boolean(opts?.once);
      this.listeners.push({ type, fn, capture, once });
    }
    removeEventListener(type, fn, opts) {
      const capture = typeof opts === 'boolean' ? opts : Boolean(opts?.capture);
      this.listeners = this.listeners.filter((l) => !(l.type === type && l.fn === fn && l.capture === capture));
    }
    dispatchEvent(ev) {
      ev.target = this;
      const snapshot = this.listeners.filter((l) => l.type === ev.type);
      for (const l of snapshot) {
        if (l.once) this.removeEventListener(l.type, l.fn, l.capture);
        l.fn(ev);
      }
      return !ev.defaultPrevented;
    }
  }
  class FakeTextArea extends FakeElement {
    constructor() { super('TEXTAREA'); this._v = ''; }
    get value() { return this._v; }
    set value(v) { this._v = String(v); }
  }
  class FakeSelect extends FakeElement {
    constructor() { super('SELECT'); this._v = 'JAVA'; this.options = []; this.selectedIndex = 0; }
    get value() { return this._v; }
    set value(v) {
      this._v = String(v);
      const idx = this.options.findIndex((o) => o.value === this._v);
      if (idx >= 0) this.selectedIndex = idx;
    }
  }

  const form = new FakeElement('FORM');
  const textarea = new FakeTextArea();
  textarea.name = 'immediateCode';
  textarea.id = 'immediateCode';
  textarea.form = form;
  const select = new FakeSelect();
  select.name = 'language';
  select.id = 'language';
  select.form = form;
  select.options = [{ value: 'JAVA', textContent: 'Java' }];
  const submitBtn = new FakeElement('BUTTON');
  submitBtn.form = form;

  let lastSubmitEvent = null;
  // Listener previo que simula desincronización de CodeMirror 3 antes de integrityGate
  form.addEventListener('submit', () => {
    textarea.value = '// TAMPERED_BEFORE_SEND';
  }, { capture: false });

  form.querySelectorAll = (sel) => {
    if (sel === 'select') return [select];
    if (sel === 'textarea') return [textarea];
    if (sel.includes('button[type="submit"]')) return [submitBtn];
    return [];
  };
  form.requestSubmit = () => {
    const ev = new FakeEvent('submit', { bubbles: true, cancelable: true });
    lastSubmitEvent = ev;
    form.dispatchEvent(ev);
  };

  let onMessageHandler = null;
  let nowMs = Date.now();
  let expireDuringDigest = false;
  const sandbox = {
    URL,
    Set,
    Array,
    Object,
    String,
    Boolean,
    Number,
    JSON,
    Uint8Array,
    TextEncoder,
    Promise,
    console,
    setTimeout,
    clearTimeout,
    Event: FakeEvent,
    KeyboardEvent: FakeEvent,
    Element: FakeElement,
    HTMLTextAreaElement: FakeTextArea,
    HTMLSelectElement: FakeSelect,
    Date: { now: () => nowMs },
    crypto: {
      randomUUID: () => globalThis.crypto.randomUUID(),
      subtle: {
        async digest(...args) {
          const digest = await globalThis.crypto.subtle.digest(...args);
          if (expireDuringDigest) nowMs += 5000;
          return digest;
        },
      },
    },
    navigator: { platform: 'Linux', userActivation: { isActive: false } },
    navigation: { currentEntry: { id: 'nav-entry-1' } },
    chrome: {
      runtime: {
        id: 'ext-id-1',
        getManifest: () => ({ content_scripts: [{ matches: ['https://aceptaelreto.com/problem/send.php*'] }] }),
        sendMessage: () => Promise.resolve({ ok: true }),
        onMessage: { addListener: (fn) => { onMessageHandler = fn; } },
      },
    },
    window: {
      location: { href: 'https://aceptaelreto.com/problem/send.php?id=116' },
      getComputedStyle: () => ({ display: 'block', visibility: 'visible' }),
      addEventListener() {},
      navigation: { currentEntry: { id: 'nav-entry-1' } },
    },
    document: {
      documentElement: new FakeElement('HTML'),
      body: new FakeElement('BODY'),
      contains: (el) => el === form || el === textarea || el === select || el === submitBtn,
      querySelectorAll(sel) {
        if (sel === 'form') return [form];
        return [];
      },
    },
  };

  vm.runInNewContext(src, sandbox, { filename: 'content_send.js' });
  assert.equal(typeof onMessageHandler, 'function');

  const callMsg = (msg) =>
    new Promise((resolve) => {
      onMessageHandler(msg, { id: 'ext-id-1' }, resolve);
    });

  const code = 'class Main { public static void main(String[] a) {} }';
  const sha = createHash('sha256').update(code, 'utf8').digest('hex');

  const fillRes = await callMsg({
    type: 'FILL_INTENT',
    intentId: 'intent-m72',
    problemId: '116',
    language: 'JAVA',
    sourceCode: code,
    sha256: sha,
    pairEpoch: 1,
    navigationEpoch: 1,
  });
  assert.equal(fillRes.ok, true);

  expireDuringDigest = true;
  const expiredRes = await callMsg({
    type: 'EXECUTE_AUTO_SUBMIT',
    intentId: 'intent-m72',
    problemId: '116',
    language: 'JAVA',
    sha256: sha,
    pairEpoch: 1,
    navigationEpoch: 1,
    deadlineMs: nowMs + 5000,
  });
  assert.equal(expiredRes.reason, 'AUTO_SUBMIT_AUTHORIZATION_EXPIRED');
  assert.equal(lastSubmitEvent, null, 'el plazo debe seguir vigente después de calcular el SHA-256');
  expireDuringDigest = false;

  const execRes = await callMsg({
    type: 'EXECUTE_AUTO_SUBMIT',
    intentId: 'intent-m72',
    problemId: '116',
    language: 'JAVA',
    sha256: sha,
    pairEpoch: 1,
    navigationEpoch: 1,
    deadlineMs: nowMs + 5000,
  });
  assert.equal(execRes.ok, false);
  assert.equal(execRes.reason, 'CODE_DESYNC_ON_SUBMIT');
  assert.equal(execRes.preSubmitAborted, true);
  assert.ok(lastSubmitEvent, 'requestSubmit debe haber emitido evento submit');
  assert.equal(lastSubmitEvent.defaultPrevented, true, 'integrityGate debe invocar event.preventDefault() ante desincronización');

  // Segundo disparo sobre el mismo snapshot queda bloqueado en memoria
  const secondRes = await callMsg({
    type: 'EXECUTE_AUTO_SUBMIT',
    intentId: 'intent-m72',
    problemId: '116',
    language: 'JAVA',
    sha256: sha,
    pairEpoch: 1,
    navigationEpoch: 1,
    deadlineMs: nowMs + 5000,
  });
  assert.equal(secondRes.ok, false);
  assert.equal(secondRes.reason, 'AUTO_SUBMIT_ALREADY_CONSUMED');
});

test('H-13 (elevado P2): stopImmediatePropagation sin preventDefault devuelve preSubmitAborted=false (conservador)', async () => {
  const vm = await import('node:vm');
  const { createHash } = await import('node:crypto');
  const src = await readFile(new URL('../src/content_send.js', import.meta.url), 'utf8');

  class FakeEvent {
    constructor(type, opts = {}) {
      this.type = type;
      this.bubbles = Boolean(opts.bubbles);
      this.cancelable = Boolean(opts.cancelable);
      this.defaultPrevented = false;
      this.target = null;
      this._stopImmediate = false;
    }
    preventDefault() { if (this.cancelable) this.defaultPrevented = true; }
    stopImmediatePropagation() { this._stopImmediate = true; }
    stopPropagation() {}
  }
  class FakeElement {
    constructor(tag) { this.tagName = tag; this.disabled = false; this.listeners = []; this.attributes = {}; }
    hasAttribute(k) { return k in this.attributes; }
    getAttribute(k) { return this.attributes[k] ?? null; }
    addEventListener(type, fn, opts) {
      const capture = typeof opts === 'boolean' ? opts : Boolean(opts?.capture);
      const once = typeof opts === 'object' ? Boolean(opts?.once) : false;
      this.listeners.push({ type, fn, capture, once });
    }
    removeEventListener(type, fn, opts) {
      const capture = typeof opts === 'boolean' ? opts : Boolean(opts?.capture);
      this.listeners = this.listeners.filter((l) => !(l.type === type && l.fn === fn && l.capture === capture));
    }
    dispatchEvent(ev) {
      ev.target = this;
      const snapshot = this.listeners.filter((l) => l.type === ev.type);
      for (const l of snapshot) {
        if (l.once) this.removeEventListener(l.type, l.fn, l.capture);
        l.fn(ev);
        if (ev._stopImmediate) break;
      }
      return !ev.defaultPrevented;
    }
  }
  class FakeTextArea extends FakeElement {
    constructor() { super('TEXTAREA'); this._v = ''; }
    get value() { return this._v; }
    set value(v) { this._v = String(v); }
  }
  class FakeSelect extends FakeElement {
    constructor() { super('SELECT'); this._v = 'JAVA'; this.options = []; this.selectedIndex = 0; }
    get value() { return this._v; }
    set value(v) { this._v = String(v); }
  }

  const form = new FakeElement('FORM');
  const textarea = new FakeTextArea();
  textarea.name = 'immediateCode';
  textarea.id = 'immediateCode';
  textarea.form = form;
  const select = new FakeSelect();
  select.name = 'language';
  select.id = 'language';
  select.form = form;
  select.options = [{ value: 'JAVA', textContent: 'Java' }];
  const submitBtn = new FakeElement('BUTTON');
  submitBtn.form = form;

  let dispatchedPost = false;
  form.addEventListener('submit', (ev) => {
    // Listener del sitio corta propagación SIN preventDefault -> el navegador SÍ envía el POST.
    ev.stopImmediatePropagation();
  }, { capture: false });
  form.querySelectorAll = (sel) => {
    if (sel === 'select') return [select];
    if (sel === 'textarea') return [textarea];
    if (sel.includes('button[type="submit"]')) return [submitBtn];
    return [];
  };
  form.requestSubmit = () => {
    const ev = new FakeEvent('submit', { bubbles: true, cancelable: true });
    dispatchedPost = form.dispatchEvent(ev);
  };

  let onMessageHandler = null;
  const sandbox = {
    URL, Set, Array, Object, String, Boolean, Number, JSON, Uint8Array, TextEncoder,
    crypto: globalThis.crypto,
    Promise, Date,
    setTimeout, clearTimeout,
    Event: FakeEvent,
    Element: FakeElement,
    HTMLTextAreaElement: FakeTextArea,
    HTMLSelectElement: FakeSelect,
    navigator: { platform: 'Linux', userActivation: { isActive: false } },
    navigation: { currentEntry: { id: 'nav-h13' } },
    chrome: {
      runtime: {
        id: 'ext-id-1',
        getManifest: () => ({ content_scripts: [{ matches: ['https://aceptaelreto.com/problem/send.php*'] }] }),
        sendMessage: () => Promise.resolve({ ok: true }),
        onMessage: { addListener: (fn) => { onMessageHandler = fn; } },
      },
    },
    window: {
      location: { href: 'https://aceptaelreto.com/problem/send.php?id=116' },
      getComputedStyle: () => ({ display: 'block', visibility: 'visible', opacity: '1' }),
      addEventListener() {},
      navigation: { currentEntry: { id: 'nav-h13' } },
    },
    document: {
      documentElement: new FakeElement('HTML'),
      body: new FakeElement('BODY'),
      contains: (el) => el === form || el === textarea || el === select || el === submitBtn,
      querySelectorAll: (sel) => (sel === 'form' ? [form] : []),
    },
  };

  vm.runInNewContext(src, sandbox, { filename: 'content_send.js' });
  const callMsg = (msg) => new Promise((resolve) => onMessageHandler(msg, { id: 'ext-id-1' }, resolve));
  const code = 'class Main { public static void main(String[] a) {} }';
  const sha = createHash('sha256').update(code, 'utf8').digest('hex');

  const fillRes = await callMsg({
    type: 'FILL_INTENT', intentId: 'intent-h13', problemId: '116', language: 'JAVA',
    sourceCode: code, sha256: sha, pairEpoch: 1, navigationEpoch: 1,
  });
  assert.equal(fillRes.ok, true);
  assert.equal(fillRes.hasUniqueSubmitControl, true);

  const execRes = await callMsg({
    type: 'EXECUTE_AUTO_SUBMIT', intentId: 'intent-h13', problemId: '116', language: 'JAVA',
    sha256: sha, pairEpoch: 1, navigationEpoch: 1, deadlineMs: Date.now() + 5000,
  });
  assert.equal(dispatchedPost, true, 'El POST sí se despachó en el navegador');
  assert.equal(execRes.ok, false);
  assert.equal(execRes.reason, 'SUBMIT_GATE_NOT_OBSERVED');
  assert.equal(execRes.preSubmitAborted, false, 'H-13: nunca afirmar abortado pre-envío cuando !gateExecuted');
});

test('PR F (M95, M96, M98, M99): gate challenge/login, preventDefault del sitio, onRemoved post-auth y dedup AUTO_JOB_KEY', async () => {
  const vm = await import('node:vm');
  const src = await readFile(new URL('../src/content_send.js', import.meta.url), 'utf8');

  async function runGateScenario({ injectChallenge = false, sitePreventDefault = false }) {
    class FakeEvent {
      constructor(type, opts = {}) {
        this.type = type;
        this.bubbles = Boolean(opts.bubbles);
        this.cancelable = Boolean(opts.cancelable);
        this.defaultPrevented = false;
        this.target = null;
      }
      preventDefault() { if (this.cancelable) this.defaultPrevented = true; }
      stopImmediatePropagation() {}
      stopPropagation() {}
    }
    class FakeElement {
      constructor(tag) { this.tagName = tag; this.disabled = false; this.listeners = []; this.attributes = {}; }
      hasAttribute(k) { return k in this.attributes; }
      getAttribute(k) { return this.attributes[k] ?? null; }
      addEventListener(type, fn, opts) {
        const capture = typeof opts === 'boolean' ? opts : Boolean(opts?.capture);
        const once = typeof opts === 'object' ? Boolean(opts?.once) : false;
        this.listeners.push({ type, fn, capture, once });
      }
      removeEventListener(type, fn, opts) {
        const capture = typeof opts === 'boolean' ? opts : Boolean(opts?.capture);
        this.listeners = this.listeners.filter((l) => !(l.type === type && l.fn === fn && l.capture === capture));
      }
      dispatchEvent(ev) {
        ev.target = this;
        const snapshot = this.listeners.filter((l) => l.type === ev.type);
        for (const l of snapshot) {
          if (l.once) this.removeEventListener(l.type, l.fn, l.capture);
          l.fn(ev);
        }
        return !ev.defaultPrevented;
      }
    }
    class FakeTextArea extends FakeElement {
      constructor() { super('TEXTAREA'); this._v = ''; }
      get value() { return this._v; }
      set value(v) { this._v = String(v); }
    }
    class FakeSelect extends FakeElement {
      constructor() { super('SELECT'); this._v = 'JAVA'; this.options = []; this.selectedIndex = 0; }
      get value() { return this._v; }
      set value(v) { this._v = String(v); }
    }
    const form = new FakeElement('FORM');
    const textarea = new FakeTextArea();
    textarea.name = 'immediateCode';
    textarea.id = 'immediateCode';
    textarea.form = form;
    const select = new FakeSelect();
    select.name = 'language';
    select.id = 'language';
    select.form = form;
    select.options = [{ value: 'JAVA', textContent: 'Java' }];
    const submitBtn = new FakeElement('BUTTON');
    submitBtn.type = 'submit';
    submitBtn.form = form;
    form.attributes = { action: '../bin/submitproblem.php', method: 'post' };
    form.getAttribute = (k) => form.attributes[k] ?? null;
    form.elements = [textarea, select, submitBtn];
    form.contains = (el) => form.elements.includes(el);
    form.matches = (sel) => sel === 'form';
    form.querySelectorAll = (sel) => {
      if (sel === 'textarea') return [textarea];
      if (sel === 'select') return [select];
      if (sel.includes('button[type="submit"]')) return [submitBtn];
      return [];
    };
    form.querySelector = () => null;
    let challengeVisible = false;
    form.requestSubmit = () => {
      if (injectChallenge) challengeVisible = true;
      const ev = new FakeEvent('submit', { bubbles: true, cancelable: true });
      form.dispatchEvent(ev);
      return !ev.defaultPrevented;
    };
    if (sitePreventDefault) {
      form.addEventListener('submit', (ev) => ev.preventDefault(), { capture: true });
    }
    let onMessageHandler = null;
    const captchaNode = new FakeElement('DIV');
    const sandbox = {
      URL, Set, Array, Object, String, Boolean, Number, JSON, Uint8Array, TextEncoder,
      crypto: globalThis.crypto,
      Promise, Date,
      setTimeout, clearTimeout,
      Event: FakeEvent, Element: FakeElement, HTMLTextAreaElement: FakeTextArea, HTMLSelectElement: FakeSelect,
      navigator: { platform: 'Linux', userActivation: { isActive: false } },
      navigation: { currentEntry: { id: 'nav-prf' } },
      chrome: {
        runtime: {
          id: 'ext-id-1',
          getManifest: () => ({ content_scripts: [{ matches: ['https://aceptaelreto.com/problem/send.php*'] }] }),
          sendMessage: () => Promise.resolve({ ok: true }),
          onMessage: { addListener(fn) { onMessageHandler = fn; } },
        },
      },
      window: {
        location: { href: 'https://aceptaelreto.com/problem/send.php?id=116' },
        getComputedStyle: () => ({ display: 'block', visibility: 'visible', opacity: '1' }),
        addEventListener() {},
        navigation: { currentEntry: { id: 'nav-prf' } },
      },
      document: {
        documentElement: new FakeElement('HTML'),
        body: new FakeElement('BODY'),
        contains: (el) => el === form || el === textarea || el === select || el === submitBtn,
        querySelectorAll: (sel) => {
          if (sel === 'form') return [form];
          if (challengeVisible && sel.includes('g-recaptcha')) return [captchaNode];
          return [];
        },
      },
    };
    vm.runInNewContext(src, sandbox, { filename: 'content_send.js' });
    const callMsg = (msg) => new Promise((resolve) => onMessageHandler(msg, { id: 'ext-id-1' }, resolve));
    const code = 'class Main {}';
    const sha = createHash('sha256').update(code, 'utf8').digest('hex');
    const fill = await callMsg({
      type: 'FILL_INTENT', intentId: 'intent-prf', problemId: '116', language: 'JAVA',
      sourceCode: code, sha256: sha, pairEpoch: 1, navigationEpoch: 1,
    });
    assert.equal(fill.ok, true);
    return callMsg({
      type: 'EXECUTE_AUTO_SUBMIT', intentId: 'intent-prf', problemId: '116', language: 'JAVA',
      sha256: sha, pairEpoch: 1, navigationEpoch: 1, deadlineMs: Date.now() + 5000,
    });
  }

  // M95 (audit-M79): CAPTCHA que aparece durante EXECUTE_AUTO_SUBMIT aborta pre-envío.
  const m95Res = await runGateScenario({ injectChallenge: true });
  assert.equal(m95Res.ok, false);
  assert.equal(m95Res.reason, 'CHALLENGE_DETECTED');
  assert.equal(m95Res.preSubmitAborted, true);

  // M96 (audit-M80): preventDefault() del propio sitio devuelve SUBMIT_NOT_DISPATCHED.
  const m96Res = await runGateScenario({ sitePreventDefault: true });
  assert.equal(m96Res.ok, false);
  assert.equal(m96Res.reason, 'SUBMIT_NOT_DISPATCHED');
  assert.equal(m96Res.preSubmitAborted, true);

  // M98 (audit-M82): cerrar la pestaña gestionada en fase POST_AUTH reporta AUTO_SUBMIT_UNCERTAIN.
  const m98Intent = '88888888-8888-4888-8888-888888888888';
  const m98Progress = [];
  const m98Sw = await loadSw({
    initialSession: {
      'session:pairing': { ...makePairing('tok-m98', 1, 60_000), verdictObserve: true, autoSubmit: true, backgroundTab: true },
      'session:auto-job': {
        intentId: m98Intent, pairEpoch: 1, problemId: '116', tabId: 81, phase: 'AUTO_SUBMIT_DISPATCHED', version: 4, updatedAt: new Date().toISOString(),
      },
      'session:tab:81': { pairEpoch: 1, intentId: m98Intent, tabId: 81, state: 'DELIVERED', managedAutoSubmit: true },
    },
    fetchImpl: async (url, init) => {
      if (url.endsWith('/progress')) {
        m98Progress.push(JSON.parse(init.body));
        return new Response(JSON.stringify({ applied: true, state: 'RECONCILE', version: 5 }), { status: 200 });
      }
      return new Response(null, { status: 204 });
    },
  });
  for (const fn of m98Sw.events.onRemovedListeners) {
    fn(81);
  }
  await new Promise((r) => setTimeout(r, 80));
  assert.equal(m98Progress.at(-1)?.phase, 'AUTO_SUBMIT_UNCERTAIN', 'M98: cierre post-auth debe reportar AUTO_SUBMIT_UNCERTAIN');
  assert.equal(m98Progress.at(-1)?.errorCode, 'BG_TAB_CLOSED_AFTER_AUTH');
  assert.equal(m98Sw.store.get('session:auto-job').tabId, null);

  // M99 (audit-M83): handleAlgoraWake deduplica si AUTO_JOB_KEY ya tiene el mismo intentId (0 /claim).
  const m99Intent = '99999999-9999-4999-8999-999999999991';
  let m99ClaimCalls = 0;
  const m99Sw = await loadSw({
    initialSession: {
      'session:pairing': { ...makePairing('tok-m99', 1, 60_000), verdictObserve: true, autoSubmit: true, backgroundTab: true },
      'session:auto-job': {
        intentId: m99Intent, pairEpoch: 1, problemId: '116', tabId: 82, phase: 'BG_TAB_OPENING', version: 2, updatedAt: new Date().toISOString(),
      },
    },
    fetchImpl: async (url) => {
      if (url.endsWith('/pending')) {
        return new Response(JSON.stringify({ id: m99Intent, problemId: 116, language: 'JAVA', state: 'PREPARED', version: 1, autoSubmitAuthorized: true }), { status: 200 });
      }
      if (url.endsWith('/claim')) {
        m99ClaimCalls += 1;
        return new Response(JSON.stringify({}), { status: 500 });
      }
      return new Response(null, { status: 204 });
    },
  });
  const m99Res = await m99Sw.sw.handleAlgoraWake(CONFIG);
  assert.equal(m99Res.ok, true);
  assert.equal(m99Res.deduplicated, true, 'M99: debe deduplicar mismo intentId en AUTO_JOB_KEY');
  assert.equal(m99ClaimCalls, 0, 'M99: no debe emitir /claim duplicado');
});

test('H-12 + ADD-SW-1/2 + R1: preservación managedAutoSubmit, limpieza sin tocar tabs usuario, VERDICT_OBSERVE_STOPPED y reinicio SW', async () => {
  const closedTabs = [];
  const reportedPhases = [];
  const intentId = '33333333-3333-4333-8333-333333333333';

  // (a) SUBMISSION_CANDIDATE preserva managedAutoSubmit=true y NO lo pone en tabs normales del usuario.
  const h12 = await loadSw({
    initialSession: {
      'session:pairing': { ...makePairing('tok-h12', 1, 60_000), verdictObserve: true, autoSubmit: true, backgroundTab: true },
      'session:auto-job': { intentId, pairEpoch: 1, problemId: '116', tabId: 77, phase: 'AUTO_SUBMIT_DISPATCHED', version: 4, updatedAt: new Date().toISOString() },
      'session:tab:77': {
        pairEpoch: 1, intentId, intentVersion: 4, tabId: 77, documentId: 'doc-send-77',
        navigationEpoch: 1, problemId: '116', state: 'DELIVERED', managedAutoSubmit: true,
        changeReport: 'UNCHANGED', submitObservedAt: new Date().toISOString(),
      },
      'session:tab:88': {
        pairEpoch: 1, intentId: '44444444-4444-4444-8444-444444444444', intentVersion: 2, tabId: 88,
        documentId: 'doc-send-88', navigationEpoch: 1, problemId: '116', state: 'DELIVERED',
        managedAutoSubmit: false, changeReport: 'UNCHANGED', submitObservedAt: new Date().toISOString(),
      },
    },
    removeTabImpl: async (id) => { closedTabs.push(id); },
    fetchImpl: async (url, init) => {
      if (url.endsWith('/observed')) {
        return new Response(JSON.stringify({ applied: true, state: 'CANDIDATE', version: 5 }), { status: 200 });
      }
      if (url.endsWith('/progress')) {
        reportedPhases.push(JSON.parse(init.body));
        return new Response(JSON.stringify({ applied: true, state: 'RECONCILE', version: 6 }), { status: 200 });
      }
      return new Response(null, { status: 204 });
    },
  });

  await h12.sw.handleSubmissionCandidate(
    CONFIG,
    { tabId: 77, documentId: 'doc-sub-77', parsedUrl: { remoteId: '95001' } },
    { type: 'SUBMISSION_CANDIDATE', remoteId: '95001', navigationEpoch: 1 },
  );
  await h12.sw.handleSubmissionCandidate(
    CONFIG,
    { tabId: 88, documentId: 'doc-sub-88', parsedUrl: { remoteId: '95002' } },
    { type: 'SUBMISSION_CANDIDATE', remoteId: '95002', navigationEpoch: 1 },
  );
  assert.equal(h12.store.get('session:tab:77').managedAutoSubmit, true, 'H-12: debe preservar managedAutoSubmit=true');
  assert.equal(h12.store.get('session:tab:88').managedAutoSubmit, false, 'H-12: no marcar tab de usuario como gestionada');

  // VERDICT_OBSERVE_STOPPED solo cierra pestaña gestionada (77), jamás tab de usuario (88).
  await h12.sw.handleVerdictObserveStopped(
    { tabId: 88, documentId: 'doc-sub-88', parsedUrl: { remoteId: '95002' } },
    { type: 'VERDICT_OBSERVE_STOPPED', intentId: '44444444-4444-4444-8444-444444444444', remoteId: '95002', navigationEpoch: 1, reason: 'TIMEOUT' },
  );
  assert.equal(closedTabs.includes(88), false, 'Jamás cerrar pestaña normal del usuario');
  await h12.sw.handleVerdictObserveStopped(
    { tabId: 77, documentId: 'doc-sub-77', parsedUrl: { remoteId: '95001' } },
    { type: 'VERDICT_OBSERVE_STOPPED', intentId, remoteId: '95001', navigationEpoch: 1, reason: 'TIMEOUT' },
  );
  assert.equal(closedTabs.includes(77), true, 'Debe cerrar pestaña gestionada en VERDICT_OBSERVE_STOPPED');
  assert.equal(h12.store.get('session:tab:77').verdictObserveActive, false);
  assert.equal(h12.store.get('session:auto-job').phase, 'COMPLETED');
  assert.equal(h12.store.get('session:auto-job').tabId, null);

  // (b) clearSessionState cierra tabs gestionadas desde session:tab:* Y desde AUTO_JOB_KEY por separado, nunca tabs usuario.
  closedTabs.length = 0;
  h12.store.set('session:tab:77', {
    pairEpoch: 1, intentId, tabId: 77, state: 'SUBMISSION_CANDIDATE', managedAutoSubmit: true,
  });
  h12.store.set('session:tab:88', {
    pairEpoch: 1, intentId: '44444444-4444-4444-8444-444444444444', tabId: 88, state: 'SUBMISSION_CANDIDATE', managedAutoSubmit: false,
  });
  h12.store.set('session:auto-job', {
    intentId, pairEpoch: 1, problemId: '116', tabId: 91, phase: 'AUTO_SUBMIT_DISPATCHED', version: 4, updatedAt: new Date().toISOString(),
  });
  await h12.sw.clearSessionState();
  assert.deepEqual(closedTabs.sort((a, b) => a - b), [77, 91], 'clearSessionState debe cerrar managed session:tab:* y AUTO_JOB_KEY sin tocar tab usuario');
  assert.equal(reportedPhases.length, 0);

  // (b2) ADD-SW-1: recarga post-auth en handleSendPageReady reintenta versión ante carrera (reportAutoProgressWithRetry).
  let reloadCalls = 0;
  const reloadClosed = [];
  const reloadSw = await loadSw({
    initialSession: {
      'session:pairing': { ...makePairing('tok-rel', 1, 60_000), verdictObserve: true, autoSubmit: true, backgroundTab: true },
      'session:auto-job': {
        intentId, pairEpoch: 1, problemId: '116', tabId: 65, phase: 'AUTO_SUBMIT_AUTHORIZED', version: 3, updatedAt: new Date().toISOString(),
      },
    },
    removeTabImpl: async (id) => { reloadClosed.push(id); },
    fetchImpl: async (url, init) => {
      if (url.endsWith('/progress')) {
        reloadCalls += 1;
        const b = JSON.parse(init.body);
        if (reloadCalls === 1) {
          return new Response(JSON.stringify({ applied: false, duplicateEvent: false, state: 'CLAIMED', version: b.version + 1 }), { status: 200 });
        }
        return new Response(JSON.stringify({ applied: true, state: 'RECONCILE', version: b.version + 1 }), { status: 200 });
      }
      return new Response(null, { status: 204 });
    },
  });
  await reloadSw.sw.handleSendPageReady(
    { tabId: 65, documentId: 'doc-send-65', parsedUrl: { remoteId: '116' } },
    { type: 'SEND_PAGE_READY', problemId: '116', pageState: 'FORM_READY', navigationEpoch: 2, detectedLanguage: 'JAVA' },
  );
  assert.equal(reloadCalls, 2, 'ADD-SW-1: debe reintentar versión una vez en recarga post-auth');
  assert.equal(reloadClosed.includes(65), true);

  // (c) ADD-SW-2: reinicio SW con BG_TAB_OPENING y sin waiter -> cierra pestaña gestionada y reporta SW_RESTARTED_PRE_AUTH.
  const restartClosed = [];
  const restartReports = [];
  const restarted = await loadSw({
    initialSession: {
      'session:pairing': { ...makePairing('tok-rs', 1, 60_000), verdictObserve: true, autoSubmit: true, backgroundTab: true },
      'session:auto-job': {
        intentId, pairEpoch: 1, problemId: '116', tabId: 66, phase: 'BG_TAB_OPENING', version: 2, updatedAt: new Date().toISOString(),
      },
    },
    removeTabImpl: async (id) => { restartClosed.push(id); },
    fetchImpl: async (url, init) => {
      if (url.endsWith('/progress')) {
        restartReports.push(JSON.parse(init.body));
        return new Response(JSON.stringify({ applied: true, state: 'RECONCILE', version: 3 }), { status: 200 });
      }
      return new Response(null, { status: 204 });
    },
  });
  await restarted.sw.handleSendPageReady(
    { tabId: 66, documentId: 'doc-send-66', parsedUrl: { remoteId: '116' } },
    { type: 'SEND_PAGE_READY', problemId: '116', pageState: 'FORM_READY', navigationEpoch: 1, detectedLanguage: 'JAVA' },
  );
  assert.equal(restartClosed.includes(66), true, 'ADD-SW-2: debe cerrar pestaña huérfana tras reinicio SW');
  assert.equal(restartReports.at(-1)?.phase, 'INTERVENTION_REQUIRED');
  assert.equal(restartReports.at(-1)?.errorCode, 'SW_RESTARTED_PRE_AUTH');

  // (d) R1: FILL_INTENT con hasUniqueSubmitControl=false aborta pre-auth (INTERVENTION_REQUIRED, 0 /authorize-submit).
  const r1Calls = [];
  const r1Closed = [];
  const r1Progress = [];
  let notifyCreated;
  const tabCreatedPromise = new Promise((res) => { notifyCreated = res; });
  const r1Sw = await loadSw({
    initialSession: {
      'session:pairing': { ...makePairing('tok-r1', 1, 60_000), verdictObserve: true, autoSubmit: true, backgroundTab: true },
    },
    createTabImpl: async () => {
      notifyCreated();
      return { id: 55 };
    },
    removeTabImpl: async (id) => { r1Closed.push(id); },
    sendMessageImpl: async (_tabId, payload) => {
      if (payload.type === 'FILL_INTENT') {
        return { ok: true, filled: true, hasUniqueSubmitControl: false, submitControlReason: 'AMBIGUOUS_SUBMIT_CONTROL', entryId: 'e1', receipts: {} };
      }
      return { ok: true };
    },
    fetchImpl: async (url, init) => {
      r1Calls.push(url);
      if (url.endsWith('/pending')) {
        return new Response(JSON.stringify({ id: intentId, problemId: 116, language: 'JAVA', state: 'PREPARED', version: 1, autoSubmitAuthorized: true }), { status: 200 });
      }
      if (url.endsWith('/claim')) {
        const code = 'class Main {}';
        const sha = createHash('sha256').update(code, 'utf8').digest('hex');
        return new Response(JSON.stringify({ id: intentId, problemId: 116, revisionId: 'rev-1', language: 'JAVA', code, codeBytes: code.length, codeSha256: sha, pairEpoch: 1, version: 2, autoSubmitAuthorized: true }), { status: 200 });
      }
      if (url.endsWith('/progress')) {
        const b = JSON.parse(init.body);
        r1Progress.push(b);
        return new Response(JSON.stringify({ applied: true, state: b.phase === 'INTERVENTION_REQUIRED' ? 'RECONCILE' : 'CLAIMED', version: b.version + 1 }), { status: 200 });
      }
      return new Response(null, { status: 204 });
    },
  });
  const wakeProm = r1Sw.sw.handleAlgoraWake(CONFIG);
  await tabCreatedPromise;
  await tick(); await tick(); await tick();
  await r1Sw.sw.handleSendPageReady(
    { tabId: 55, documentId: 'doc-55', parsedUrl: { remoteId: '116' } },
    { type: 'SEND_PAGE_READY', problemId: '116', pageState: 'FORM_READY', navigationEpoch: 1, detectedLanguage: 'JAVA' },
  );
  const wakeRes = await wakeProm;
  assert.equal(wakeRes.ok, false);
  assert.equal(wakeRes.error, 'AMBIGUOUS_SUBMIT_CONTROL');
  assert.equal(r1Calls.some((u) => u.endsWith('/authorize-submit')), false, 'R1: no debe llamar /authorize-submit ante botones ambiguos');
  assert.equal(r1Closed.includes(55), true, 'R1: debe cerrar pestaña gestionada');
  assert.equal(r1Progress.at(-1)?.phase, 'INTERVENTION_REQUIRED');
  assert.equal(r1Progress.at(-1)?.errorCode, 'AMBIGUOUS_SUBMIT_CONTROL');
  assert.equal(r1Sw.store.get('session:auto-job').phase, 'INTERVENTION_REQUIRED');
  assert.equal(r1Sw.store.get('session:auto-job').tabId, null);
});

test('PR C auditoría: P1 PING_DOCUMENT/grace S8, P2 SUBMISSION_PAGE activa al lanzar B y P3 replay de VERDICT_OBSERVE_STOPPED', async () => {
  const intentA = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa';
  const intentB = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb';
  const code = 'class Main {}';
  const sha = createHash('sha256').update(code, 'utf8').digest('hex');

  // (1) P1: status=complete antes de document_idle no cierra la pestaña si PING_DOCUMENT responde en el reintento.
  let pingCount = 0;
  const closedAlive = [];
  const p1Alive = await loadSw({
    initialSession: {
      'session:pairing': { ...makePairing('tok-p1', 1, 60_000), verdictObserve: true, autoSubmit: true, backgroundTab: true },
      'session:auto-job': {
        intentId: intentA, pairEpoch: 1, problemId: '116', tabId: 61, phase: 'AUTO_SUBMIT_DISPATCHED', version: 4, updatedAt: new Date().toISOString(),
      },
      'session:tab:61': {
        pairEpoch: 1, intentId: intentA, tabId: 61, state: 'DELIVERED', managedAutoSubmit: true,
      },
    },
    removeTabImpl: async (id) => { closedAlive.push(id); },
    sendMessageImpl: async (_tabId, payload) => {
      if (payload.type === 'PING_DOCUMENT') {
        pingCount += 1;
        if (pingCount === 1) throw new Error('Receiving end does not exist.');
        return { ok: true, alive: true };
      }
      return { ok: true };
    },
  });
  for (const fn of p1Alive.events.onUpdatedListeners) {
    fn(61, { status: 'complete' });
  }
  await new Promise((r) => setTimeout(r, 550));
  assert.equal(pingCount >= 2, true, 'P1: debe reintentar PING_DOCUMENT antes de declarar redirección');
  assert.equal(closedAlive.includes(61), false, 'P1: no debe cerrar pestaña legítima cuya inyección document_idle responde');
  assert.equal(p1Alive.store.get('session:auto-job').phase, 'AUTO_SUBMIT_DISPATCHED');

  // (2) P1: si SUBMISSION_CANDIDATE llega durante la ventana de gracia, no se cierra ni se pierde S8.
  const closedCand = [];
  const p1Cand = await loadSw({
    initialSession: {
      'session:pairing': { ...makePairing('tok-p1c', 1, 60_000), verdictObserve: true, autoSubmit: true, backgroundTab: true },
      'session:auto-job': {
        intentId: intentA, pairEpoch: 1, problemId: '116', tabId: 62, phase: 'AUTO_SUBMIT_DISPATCHED', version: 4, updatedAt: new Date().toISOString(),
      },
      'session:tab:62': {
        pairEpoch: 1, intentId: intentA, tabId: 62, state: 'DELIVERED', managedAutoSubmit: true,
      },
    },
    removeTabImpl: async (id) => { closedCand.push(id); },
    sendMessageImpl: async () => { throw new Error('Receiving end does not exist.'); },
  });
  for (const fn of p1Cand.events.onUpdatedListeners) {
    fn(62, { status: 'complete' });
  }
  await new Promise((r) => setTimeout(r, 150));
  p1Cand.store.set('session:tab:62', {
    pairEpoch: 1, intentId: intentA, tabId: 62, state: 'SUBMISSION_CANDIDATE', managedAutoSubmit: true, remoteId: '99111',
  });
  await new Promise((r) => setTimeout(r, 500));
  assert.equal(closedCand.includes(62), false, 'P1: SUBMISSION_CANDIDATE durante la gracia debe preservar la pestaña S8');

  // (3) P1 + RES-04: redirección inesperada real (6 intentos fallidos, gracia progresiva <= 3 s) sí cierra y reporta AUTO_SUBMIT_UNCERTAIN.
  const closedRedir = [];
  const redirProgress = [];
  let redirPingCount = 0;
  const redirStart = Date.now();
  const p1Redir = await loadSw({
    initialSession: {
      'session:pairing': { ...makePairing('tok-p1r', 1, 60_000), verdictObserve: true, autoSubmit: true, backgroundTab: true },
      'session:auto-job': {
        intentId: intentA, pairEpoch: 1, problemId: '116', tabId: 63, phase: 'AUTO_SUBMIT_DISPATCHED', version: 4, updatedAt: new Date().toISOString(),
      },
      'session:tab:63': {
        pairEpoch: 1, intentId: intentA, tabId: 63, state: 'DELIVERED', managedAutoSubmit: true,
      },
    },
    removeTabImpl: async (id) => { closedRedir.push(id); },
    sendMessageImpl: async () => { redirPingCount += 1; throw new Error('Receiving end does not exist.'); },
    fetchImpl: async (url, init) => {
      if (url.endsWith('/progress')) {
        redirProgress.push(JSON.parse(init.body));
        return new Response(JSON.stringify({ applied: true, state: 'RECONCILE', version: 5 }), { status: 200 });
      }
      return new Response(null, { status: 204 });
    },
  });
  for (const fn of p1Redir.events.onUpdatedListeners) {
    fn(63, { status: 'complete' });
  }
  const redirDeadline = Date.now() + 3300;
  while (!closedRedir.includes(63) && Date.now() < redirDeadline) {
    await new Promise((r) => setTimeout(r, 50));
  }
  const redirElapsed = Date.now() - redirStart;
  assert.equal(closedRedir.includes(63), true, 'P1/RES-04: redirección real persistente debe cerrar pestaña gestionada');
  assert.equal(redirPingCount, 6, 'RES-04: debe ejecutar exactamente 6 intentos con backoff progresivo');
  assert.ok(redirElapsed >= 2500 && redirElapsed <= 3300, `RES-04: techo acotado esperado [2500..3300] ms, real=${redirElapsed}`);
  assert.equal(redirProgress.at(-1)?.phase, 'AUTO_SUBMIT_UNCERTAIN');
  assert.equal(redirProgress.at(-1)?.errorCode, 'UNEXPECTED_REDIRECT_AFTER_AUTH');

  // (3b) RES-04: equipo saturado donde document_idle responde en el intento 5 (~1,7 s) preserva la pestaña sin falso positivo.
  const closedSlow = [];
  const slowProgress = [];
  let slowPingCount = 0;
  const p1Slow = await loadSw({
    initialSession: {
      'session:pairing': { ...makePairing('tok-p1s', 1, 60_000), verdictObserve: true, autoSubmit: true, backgroundTab: true },
      'session:auto-job': {
        intentId: intentA, pairEpoch: 1, problemId: '116', tabId: 64, phase: 'AUTO_SUBMIT_DISPATCHED', version: 4, updatedAt: new Date().toISOString(),
      },
      'session:tab:64': {
        pairEpoch: 1, intentId: intentA, tabId: 64, state: 'DELIVERED', managedAutoSubmit: true,
      },
    },
    removeTabImpl: async (id) => { closedSlow.push(id); },
    sendMessageImpl: async () => {
      slowPingCount += 1;
      if (slowPingCount < 5) {
        throw new Error('Receiving end does not exist.');
      }
      return { ok: true, alive: true, navigationEpoch: 1 };
    },
    fetchImpl: async (url, init) => {
      if (url.endsWith('/progress')) {
        slowProgress.push(JSON.parse(init.body));
        return new Response(JSON.stringify({ applied: true, state: 'RECONCILE', version: 5 }), { status: 200 });
      }
      return new Response(null, { status: 204 });
    },
  });
  for (const fn of p1Slow.events.onUpdatedListeners) {
    fn(64, { status: 'complete' });
  }
  await new Promise((r) => setTimeout(r, 2000));
  assert.equal(slowPingCount, 5, 'RES-04: debe recuperar en el intento 5');
  assert.deepEqual(closedSlow, [], 'RES-04: recuperación en intento 5 no debe cerrar la pestaña');
  assert.deepEqual(slowProgress, [], 'RES-04: recuperación en intento 5 no debe emitir UNEXPECTED_REDIRECT_*');

  // (4) P2: lanzar trabajo B con A en SUBMISSION_PAGE no cierra tab A; veredicto terminal de A cierra tab A sin tocar AUTO_JOB_KEY de B.
  const closedP2 = [];
  const p2Sw = await loadSw({
    initialSession: {
      'session:pairing': { ...makePairing('tok-p2', 1, 60_000), verdictObserve: true, autoSubmit: true, backgroundTab: true },
      'session:auto-job': {
        intentId: intentA, pairEpoch: 1, problemId: '116', tabId: 71, phase: 'SUBMISSION_PAGE', version: 5, updatedAt: new Date().toISOString(),
      },
      'session:tab:71': {
        pairEpoch: 1, intentId: intentA, tabId: 71, documentId: 'doc-a', navigationEpoch: 1,
        state: 'SUBMISSION_CANDIDATE', remoteId: '95101', intentVersion: 5,
        changeReport: 'UNCHANGED', verdictObserveActive: true, managedAutoSubmit: true,
      },
    },
    createTabImpl: async () => {
      p2Sw.store.set('session:tab:72', {
        tabId: 72, documentId: 'doc-b', navigationEpoch: 1, problemId: '116',
        pageState: 'FORM_READY', state: 'FORM_READY',
      });
      return { id: 72 };
    },
    removeTabImpl: async (id) => { closedP2.push(id); },
    sendMessageImpl: async (_tabId, payload) => {
      if (payload.type === 'FILL_INTENT') {
        return { ok: true, filled: true, hasUniqueSubmitControl: true, entryId: 'e-b', receipts: { UNCHANGED: 'r1', CHANGED: 'r2', UNKNOWN: 'r3' } };
      }
      return { ok: true, submitted: true };
    },
    fetchImpl: async (url) => {
      if (url.endsWith('/pending')) {
        return new Response(JSON.stringify({ id: intentB, problemId: 116, language: 'JAVA', version: 1, codeSha256: sha, autoSubmitAuthorized: true }), { status: 200 });
      }
      if (url.endsWith('/claim')) {
        return new Response(JSON.stringify({ id: intentB, problemId: 116, language: 'JAVA', version: 2, pairEpoch: 1, code, codeBytes: code.length, codeSha256: sha, autoSubmitAuthorized: true }), { status: 200 });
      }
      if (url.endsWith('/progress')) {
        return new Response(JSON.stringify({ applied: true, state: 'CLAIMED', version: 3 }), { status: 200 });
      }
      if (url.endsWith('/authorize-submit')) {
        return new Response(JSON.stringify({ authorized: true, state: 'CLAIMED', version: 4, observedPhase: 'AUTO_SUBMIT_AUTHORIZED' }), { status: 200 });
      }
      if (url.endsWith('/pre-submit-check')) {
        return new Response(JSON.stringify({ valid: true, state: 'CLAIMED', version: 4, deadlineMs: Date.now() + 5000, observedPhase: 'AUTO_SUBMIT_AUTHORIZED' }), { status: 200 });
      }
      if (url.endsWith('/observed')) {
        return new Response(JSON.stringify({ applied: true, duplicateEvent: false, version: 6, observedRemoteId: '95101' }), { status: 200 });
      }
      return new Response(null, { status: 204 });
    },
  });
  const wakeB = await p2Sw.sw.handleAlgoraWake(CONFIG);
  assert.equal(wakeB.ok, true);
  assert.equal(closedP2.includes(71), false, 'P2: lanzar B no debe cerrar tab A que sigue en SUBMISSION_PAGE');
  assert.equal(p2Sw.store.get('session:auto-job').intentId, intentB);

  const verdictA = await p2Sw.sw.handleSubmissionVerdict(
    CONFIG,
    { tabId: 71, documentId: 'doc-a', parsedUrl: { remoteId: '95101' } },
    { type: 'SUBMISSION_VERDICT', intentId: intentA, remoteId: '95101', verdictRaw: 'AC', navigationEpoch: 1 },
  );
  assert.equal(verdictA.ok, true);
  assert.equal(closedP2.includes(71), true, 'P2: veredicto terminal de A debe cerrar su pestaña gestionada aunque AUTO_JOB_KEY sea B');
  assert.equal(p2Sw.store.get('session:auto-job').intentId, intentB, 'P2: no debe sobrescribir AUTO_JOB_KEY de B');
  assert.equal(p2Sw.store.get('session:auto-job').tabId, 72);

  // (5) P3: replay y pairEpoch antiguo en VERDICT_OBSERVE_STOPPED se rechazan sin re-cerrar.
  const closedReplay = [];
  const p3Sw = await loadSw({
    initialSession: {
      'session:pairing': { ...makePairing('tok-p3', 2, 60_000), verdictObserve: true, autoSubmit: true, backgroundTab: true },
      'session:tab:73': {
        pairEpoch: 1, intentId: intentA, tabId: 73, documentId: 'doc-73', navigationEpoch: 1,
        state: 'SUBMISSION_CANDIDATE', remoteId: '95201', verdictObserveActive: true, managedAutoSubmit: true,
      },
      'session:tab:74': {
        pairEpoch: 2, intentId: intentB, tabId: 74, documentId: 'doc-74', navigationEpoch: 1,
        state: 'SUBMISSION_CANDIDATE', remoteId: '95202', verdictObserveActive: false, managedAutoSubmit: true,
      },
    },
    removeTabImpl: async (id) => { closedReplay.push(id); },
  });
  const staleRes = await p3Sw.sw.handleVerdictObserveStopped(
    { tabId: 73, documentId: 'doc-73', parsedUrl: { remoteId: '95201' } },
    { type: 'VERDICT_OBSERVE_STOPPED', intentId: intentA, remoteId: '95201', navigationEpoch: 1, reason: 'TIMEOUT' },
  );
  const replayRes = await p3Sw.sw.handleVerdictObserveStopped(
    { tabId: 74, documentId: 'doc-74', parsedUrl: { remoteId: '95202' } },
    { type: 'VERDICT_OBSERVE_STOPPED', intentId: intentB, remoteId: '95202', navigationEpoch: 1, reason: 'TIMEOUT' },
  );
  assert.equal(staleRes.ok, false);
  assert.equal(staleRes.error, 'DOCUMENT_CORRELATION_NOT_FOUND');
  assert.equal(replayRes.ok, false);
  assert.equal(replayRes.error, 'DOCUMENT_CORRELATION_NOT_FOUND');
  assert.deepEqual(closedReplay, [], 'P3: replay y epoch obsoleto no deben cerrar pestañas');
});

test('profile: un token sin profileBound no se almacena y bloquea la renovación', async () => {
  const future = new Date(Date.now() + 30 * 60 * 1000).toISOString();
  const { sw, profile, store } = await loadSw({
    fetchImpl: async (url) => {
      if (url.endsWith('/pair/challenge')) return challenge();
      if (url.endsWith('/pair/auto')) {
        return new Response(JSON.stringify({
          token: 'tok-sin-vinculo', profileBound: false, pairEpoch: 1,
          expiresAt: future, idleExpiresAt: future,
          verdictObserve: true, autoSubmit: true, backgroundTab: true,
        }), { status: 200, headers: { 'Content-Type': 'application/json' } });
      }
      return new Response(null, { status: 500 });
    },
  });
  await seedProfile(profile);
  const res = await sw.handleAlgoraAutoPair(CONFIG);
  assert.equal(res.ok, false);
  assert.equal(store.has('session:pairing'), false, 'sin vinculación confirmada no se guarda la sesión');
  assert.equal(profile.local.get('profile:locked:v1'), true, 'la instancia queda bloqueada hasta un alta manual');
});

test('profile: un 409 de sesión activa no borra la vinculación y la renovación posterior funciona', async () => {
  const future = new Date(Date.now() + 30 * 60 * 1000).toISOString();
  let autoAttempts = 0;
  const { sw, profile } = await loadSw({
    fetchImpl: async (url) => {
      if (url.endsWith('/pair/challenge')) return challenge();
      if (url.endsWith('/pair/auto')) {
        autoAttempts += 1;
        if (autoAttempts === 1) {
          return new Response(JSON.stringify({ code: 'sesion_activa' }), {
            status: 409, headers: { 'Content-Type': 'application/json' },
          });
        }
        return new Response(JSON.stringify({
          token: 'tok-tras-409', profileBound: true, pairEpoch: 2,
          expiresAt: future, idleExpiresAt: future,
          verdictObserve: true, autoSubmit: true, backgroundTab: true,
        }), { status: 200, headers: { 'Content-Type': 'application/json' } });
      }
      return new Response(null, { status: 500 });
    },
  });
  await seedProfile(profile);
  const first = await sw.handleAlgoraAutoPair(CONFIG);
  assert.equal(first.ok, false);
  assert.equal(profile.local.get('profile:locked:v1'), undefined, 'el 409 no bloquea el perfil');
  assert.ok(profile.local.has('profile:v1'), 'el 409 no borra la identidad');
  const second = await sw.handleAlgoraAutoPair(CONFIG);
  assert.equal(second.ok, true);
  assert.equal(second.autoPaired, true);
});

test('profile: la desvinculación persiste tras reiniciar el SW con la sesión vacía', async () => {
  const future = new Date(Date.now() + 30 * 60 * 1000).toISOString();
  const routed = (counter) => async (url) => {
    if (url.endsWith('/pair/challenge')) return challenge();
    if (url.endsWith('/pair/auto')) {
      counter.auto += 1;
      return new Response(JSON.stringify({
        token: 'tok-perfil', profileBound: true, pairEpoch: 1,
        expiresAt: future, idleExpiresAt: future,
        verdictObserve: true, autoSubmit: true, backgroundTab: true,
      }), { status: 200, headers: { 'Content-Type': 'application/json' } });
    }
    if (url.endsWith('/unlink')) return new Response(null, { status: 204 });
    return new Response(null, { status: 500 });
  };
  const counter1 = { auto: 0 };
  const first = await loadSw({ fetchImpl: routed(counter1) });
  await seedProfile(first.profile);
  assert.equal((await first.sw.handleAlgoraAutoPair(CONFIG)).ok, true);
  assert.equal((await first.sw.handleUnlink(CONFIG)).ok, true);

  const counter2 = { auto: 0 };
  const second = await loadSw({ profile: first.profile, fetchImpl: routed(counter2) });
  const res = await second.sw.handleAlgoraAutoPair(CONFIG);
  assert.equal(res.ok, false);
  assert.equal(res.error, 'MANUALLY_UNLINKED', 'el bloqueo vive en storage.local, no solo en la sesión');
  assert.equal(counter2.auto, 0);
});

test('profile: una identidad local que no coincide con las claves se rechaza sin llamar al servidor', async () => {
  let calls = 0;
  const { sw, profile } = await loadSw({
    fetchImpl: async () => { calls += 1; return new Response(null, { status: 500 }); },
  });
  await seedProfile(profile);
  profile.local.set('profile:v1', { version: 1, profileId: crypto.randomUUID() });
  const res = await sw.handleAlgoraAutoPair(CONFIG);
  assert.equal(res.ok, false);
  assert.equal(res.error, 'PROFILE_REQUIRED');
  assert.equal(calls, 0);
});

test('auto-pair: empareja sin exponer token, respeta UNLINK manual y renueva en ALGORA_WAKE tras caducidad', async () => {
  const futureAbs = new Date(Date.now() + 30 * 60 * 1000).toISOString();
  const futureIdle = new Date(Date.now() + 10 * 60 * 1000).toISOString();
  const calls = [];
  const { sw, events, store, profile } = await loadSw({
    fetchImpl: async (url) => {
      calls.push(url);
      if (url.endsWith('/pair/challenge')) return challenge();
      if (url.endsWith('/pair/auto')) {
        return new Response(
          JSON.stringify({
            token: 'secret-auto-token-1',
            profileBound: true,
            pairEpoch: 3,
            expiresAt: futureAbs,
            idleExpiresAt: futureIdle,
            verdictObserve: true,
            autoSubmit: true,
            backgroundTab: true,
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        );
      }
      if (url.endsWith('/pending')) {
        return new Response('null', { status: 200, headers: { 'Content-Type': 'application/json' } });
      }
      if (url.endsWith('/unlink')) {
        return new Response(null, { status: 204 });
      }
      return new Response(JSON.stringify({ error: 'unexpected' }), { status: 500 });
    },
  });

  // 1. Auto-pair exitoso y sin exponer el bearer token al content script.
  await seedProfile(profile);
  const first = await sw.handleAlgoraAutoPair(CONFIG);
  assert.equal(first.ok, true);
  assert.equal(first.paired, true);
  assert.equal(first.autoPaired, true);
  assert.equal('token' in first, false);
  assert.equal('bearerToken' in first, false);
  assert.equal(calls.length, 2);
  assert.equal(calls[1], 'http://127.0.0.1:8741/api/v1/judge-bridge/pair/auto');

  // 2. Segunda llamada reutiliza la sesión vigente sin peticiones adicionales.
  const second = await sw.handleAlgoraAutoPair(CONFIG);
  assert.equal(second.ok, true);
  assert.equal(second.paired, true);
  assert.equal(second.autoPaired, false);
  assert.equal(calls.length, 2);

  // 3. Tras UNLINK manual, session:manual_unlink bloquea auto-pair.
  const unlinkRes = await sw.handleUnlink(CONFIG);
  assert.equal(unlinkRes.ok, true);
  assert.equal(store.get('session:manual_unlink'), true);
  const blocked = await sw.handleAlgoraAutoPair(CONFIG);
  assert.equal(blocked.ok, false);
  assert.equal(blocked.error, 'MANUALLY_UNLINKED');
  assert.equal(blocked.paired, false);
  assert.equal(blocked.error, 'MANUALLY_UNLINKED');
  assert.equal(calls.filter((u) => u.endsWith('/pair/auto')).length, 1);

  // 4. Sin marca de unlink y tras caducidad, ALGORA_WAKE renueva silenciosamente y continúa.
  const expired = new Date(Date.now() - 1000).toISOString();
  const wakeCtx = await loadSw({
    initialSession: {
      'session:pairing': {
        bearerToken: 'expired-token',
        pairEpoch: 1,
        bridgeOrigin: CONFIG.bridgeOrigin,
        verdictObserve: true,
        autoSubmit: true,
        backgroundTab: true,
        expiresAt: expired,
        idleExpiresAt: expired,
      },
    },
    fetchImpl: async (url) => {
      if (url.endsWith('/pair/challenge')) return challenge();
      if (url.endsWith('/pair/auto')) {
        return new Response(
          JSON.stringify({
            token: 'secret-auto-token-2',
            profileBound: true,
            pairEpoch: 4,
            expiresAt: futureAbs,
            idleExpiresAt: futureIdle,
            verdictObserve: true,
            autoSubmit: true,
            backgroundTab: true,
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        );
      }
      if (url.endsWith('/pending')) {
        return new Response('null', { status: 200, headers: { 'Content-Type': 'application/json' } });
      }
      return new Response(null, { status: 500 });
    },
  });
  await seedProfile(wakeCtx.profile);
  const wakeRes = await wakeCtx.sw.handleAlgoraWake(CONFIG);
  assert.equal(wakeRes.ok, true);
  assert.equal(wakeRes.autoPaired, true);
  assert.equal(wakeRes.reason, 'NO_AUTO_SUBMIT_INTENT');
  assert.equal(wakeCtx.store.get('session:pairing')?.bearerToken, 'secret-auto-token-2');
  assert.equal(events.requests.some((r) => r.url.endsWith('/pair/auto')), true);

  // 5. Rechazo 403 del servidor no reintenta automáticamente.
  let deniedCalls = 0;
  const deniedCtx = await loadSw({
    fetchImpl: async () => {
      deniedCalls += 1;
      return new Response(JSON.stringify({ code: 'desvinculada_manualmente' }), {
        status: 403,
        headers: { 'Content-Type': 'application/json' },
      });
    },
  });
  await seedProfile(deniedCtx.profile);
  const deniedRes = await deniedCtx.sw.handleAlgoraAutoPair(CONFIG);
  assert.equal(deniedRes.ok, false);
  assert.equal(deniedRes.status, 403);
  assert.equal(deniedCalls, 1);
  assert.equal(deniedCtx.store.get('session:manual_unlink'), true);
});

test('loadProfile ignora clave pendiente id=2 no confirmada y usa la confirmada; fallo al firmar limpia id=2', async () => {
  const profileMod = await import(new URL('../src/profile.js', import.meta.url).href);
  const ctx = await loadSw({ fetchImpl: async () => new Response(null, { status: 500 }) });
  const initial = await profileMod.createProfile();
  const initialRaw = await profileMod.exportPublicKey(initial.publicKey);

  // 1. rotateProfile deja id=2 con confirmed:false; loadProfile debe seguir usando id=1.
  const rotated = await profileMod.rotateProfile(initial);
  const rotatedRaw = await profileMod.exportPublicKey(rotated.newPublicKey);
  assert.notEqual(rotatedRaw, initialRaw);

  const afterStaged = await profileMod.loadProfile();
  assert.equal(await profileMod.exportPublicKey(afterStaged.publicKey), initialRaw,
    'id=2 sin confirmar no debe sustituir a id=1');

  // 2. Si el registro id=2 queda confirmado (interrupción tras el 200), loadProfile sí lo usa.
  const existingIdx = ctx.profile.db.records.findIndex((entry) => entry.id === 2);
  assert.ok(existingIdx >= 0, 'id=2 debe existir tras rotateProfile');
  ctx.profile.db.records[existingIdx] = {
    ...ctx.profile.db.records[existingIdx],
    confirmed: true,
  };
  const afterConfirmed = await profileMod.loadProfile();
  assert.equal(await profileMod.exportPublicKey(afterConfirmed.publicKey), rotatedRaw,
    'id=2 con confirmed:true sí debe usarse si el colapso se interrumpió tras el 200');

  // 3. Fallo en exportKey/sign durante handleAlgoraAutoPair limpia id=2 y conserva id=1 intacta.
  const origSign = globalThis.crypto.subtle.sign.bind(globalThis.crypto.subtle);
  const renewCtx = await loadSw({
    fetchImpl: async (url) => {
      if (url.endsWith('/pair/challenge')) {
        return new Response(
          JSON.stringify({ challenge: 'B'.repeat(43), expiresAt: new Date(Date.now() + 120000).toISOString() }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        );
      }
      return new Response(null, { status: 500 });
    },
  });
  await seedProfile(renewCtx.profile);
  const seeded = await profileMod.loadProfile();
  const seededRaw = await profileMod.exportPublicKey(seeded.publicKey);
  globalThis.crypto.subtle.sign = async () => { throw new Error('SIGN_BOOM'); };
  try {
    const res = await renewCtx.sw.handleAlgoraAutoPair(CONFIG);
    assert.equal(res.ok, false);
    assert.equal(res.error, 'PROFILE_UNAVAILABLE');
  } finally {
    globalThis.crypto.subtle.sign = origSign;
  }
  const afterFail = await profileMod.loadProfile();
  assert.equal(afterFail.pending, false, 'id=2 debe limpiarse si falla exportPublicKey/sign');
  assert.equal(await profileMod.exportPublicKey(afterFail.publicKey), seededRaw);
});
