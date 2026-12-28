// Auditoría independiente #162 (sin red): repite matriz #154 (23 casos) y añade
// escenarios adversariales de concurrencia, 200 tardío en FETCH_PENDING y UNLINK_UNCONFIRMED.
import { readFile } from 'node:fs/promises';
import { setImmediate as tick } from 'node:timers/promises';
import assert from 'node:assert/strict';

const js = new URL('../../extension/src/service_worker.js', import.meta.url);
const source = (await readFile(js, 'utf8')).replace(
  "'./protocol.js'",
  JSON.stringify(new URL('./protocol.js', js).href),
);
const config = { bridgeOrigin: 'http://127.0.0.1:8741' };
const listener = { addListener() {} };
let serial = 0;

async function loadSw({ initialSession = {}, fetchImpl }) {
  const store = new Map(Object.entries(structuredClone(initialSession)));
  const localStore = new Map();
  let requests = 0;
  let clears = 0;
  const sessionArea = {
    async setAccessLevel() {},
    async clear() {
      clears++;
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
      for (const [k, v] of Object.entries(obj)) store.set(k, structuredClone(v));
    },
    async remove(key) {
      store.delete(key);
    },
  };
  const localArea = {
    async setAccessLevel() {},
    async clear() { localStore.clear(); },
    async get() { return Object.fromEntries(localStore.entries()); },
    async set(obj) { for (const [k, v] of Object.entries(obj)) localStore.set(k, structuredClone(v)); },
    async remove(key) { localStore.delete(key); },
  };
  globalThis.chrome = {
    storage: { local: localArea, session: sessionArea },
    tabs: { onRemoved: listener },
    runtime: { onInstalled: listener, onStartup: listener, onMessage: listener },
  };
  globalThis.fetch = async (url, init) => {
    requests++;
    return fetchImpl(String(url), init, requests);
  };
  const body =
    source +
    '\nexport { handlePair, handleUnlink, handleFetchPending, handleStatus, handleDeliverIntent };\n//' +
    serial++;
  const sw = await import('data:text/javascript;base64,' + Buffer.from(body).toString('base64'));
  return { sw, store, localStore, getRequests: () => requests, getClears: () => clears };
}

function makePairing(token = 'tok-1', pairEpoch = 1, ttlMs = 60_000) {
  return {
    ...config,
    bearerToken: token,
    pairEpoch,
    expiresAt: new Date(Date.now() + ttlMs).toISOString(),
  };
}

async function bounded(promise, ticks = 25) {
  return Promise.race([
    promise,
    (async () => {
      for (let i = 0; i < ticks; i++) await tick();
      return null;
    })(),
  ]);
}

// ---------------------------------------------------------------------------
// 1. Repetición literal de la sonda #154 pair.mjs (23 casos)
// ---------------------------------------------------------------------------
let pending154 = 0;
let unconfirmed429 = 0;
let total154 = 0;
for (const op of ['pair', 'unlink', 'pending']) {
  const matrix = [
    [401, 'no_autorizado'],
    [403, 'puente_desactivado'],
    [409, 'perfil_cambiado'],
    [409, 'espacio_cambiado'],
    [409, 'nonce_repetido'],
    [409, 'reclamo_rechazado'],
    [429, 'demasiadas_solicitudes'],
    ...(op === 'unlink' ? [[0, 'expired'], [204, 'ok']] : []),
  ];
  for (const [status, code] of matrix) {
    total154++;
    const { sw, localStore, getRequests, getClears } = await loadSw({
      initialSession: { 'session:pairing': makePairing('test', 1, status ? 60_000 : -1000) },
      fetchImpl: async () => new Response(status === 204 ? null : JSON.stringify({ code }), { status }),
    });
    const p =
      op === 'pair'
        ? sw.handlePair(config, { pairingCode: 'test' })
        : op === 'unlink'
          ? sw.handleUnlink(config)
          : sw.handleFetchPending(config);
    const r = await bounded(p);
    assert.equal(getRequests(), status ? 1 : 0);
    assert.equal(localStore.size, 0, 'storage.local debe permanecer vacío');
    if (!r) pending154++;
    if (op === 'unlink' && status === 429 && r?.ok) unconfirmed429++;
    if (status === 204) assert.ok(r?.ok && r.serverRevoked === true && r.localCleared === true && getClears() >= 1);
  }
}
console.log(`AUDIT_154_MATRIX unresolved=${pending154}/${total154} unlinkOkOn429=${unconfirmed429}`);
assert.equal(pending154, 0, 'Persisten promesas pendientes en matriz #154');
assert.equal(unconfirmed429, 0, 'Persiste falsa confirmación OK en UNLINK 429');

// ---------------------------------------------------------------------------
// 2. Matriz extendida UNLINK_UNCONFIRMED (429, 409 reclamo_rechazado, 500, 503, timeout, red)
// ---------------------------------------------------------------------------
const unlinkFailModes = [
  { name: '429', fn: async () => new Response(JSON.stringify({ code: 'demasiadas_solicitudes' }), { status: 429 }) },
  { name: '409_reclamo', fn: async () => new Response(JSON.stringify({ code: 'reclamo_rechazado' }), { status: 409 }) },
  { name: '500', fn: async () => new Response(JSON.stringify({ code: 'error_interno' }), { status: 500 }) },
  { name: '503', fn: async () => new Response(JSON.stringify({ code: 'no_disponible' }), { status: 503 }) },
  {
    name: 'timeout',
    fn: async () => {
      const e = new Error('timeout');
      e.name = 'TimeoutError';
      throw e;
    },
  },
  {
    name: 'network',
    fn: async () => {
      throw new TypeError('Failed to fetch');
    },
  },
];
for (const tc of unlinkFailModes) {
  const { sw, store, getRequests } = await loadSw({
    initialSession: { 'session:pairing': makePairing('tok-u', 3) },
    fetchImpl: tc.fn,
  });
  const res = await bounded(sw.handleUnlink(config));
  assert.ok(res, `UNLINK ${tc.name} se bloqueó`);
  assert.equal(res.ok, false, `UNLINK ${tc.name} no debe devolver ok=true`);
  assert.equal(res.serverRevoked, false);
  assert.equal(res.localCleared, true);
  assert.equal(res.error, 'UNLINK_UNCONFIRMED');
  assert.equal(getRequests(), 1, `UNLINK ${tc.name} no debe reintentar`);
  assert.equal(store.size, 0, `UNLINK ${tc.name} debe limpiar session`);
}
console.log(`AUDIT_UNLINK_UNCONFIRMED_MATRIX passed=${unlinkFailModes.length}/${unlinkFailModes.length}`);

// ---------------------------------------------------------------------------
// 3. Concurrencia adversarial: PAIR + UNLINK + FETCH_PENDING simultáneos
// ---------------------------------------------------------------------------
{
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
  const pPending = sw.handleFetchPending(config);
  const pPair = sw.handlePair(config, { pairingCode: 'NEW-CODE' });
  const pUnlink = sw.handleUnlink(config);
  releasePair();
  releasePending();
  const [rPending, rPair, rUnlink] = await Promise.all([bounded(pPending), bounded(pPair), bounded(pUnlink)]);
  assert.ok(rPending && rPair && rUnlink, 'Concurrencia PAIR+UNLINK+PENDING dejó promesas sin resolver');
  console.log('AUDIT_CONCURRENT_SW_OPS ok=true', {
    pending: rPending.error || 'ok',
    pair: rPair.ok,
    unlink: rUnlink.ok,
  });
}

// ---------------------------------------------------------------------------
// 4. Escenario adversarial P3: respuesta 200 tardía en handleFetchPending tras cambio de sesión
// ---------------------------------------------------------------------------
{
  let releaseOldPending;
  const oldPendingGate = new Promise((r) => { releaseOldPending = r; });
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
      return new Response(null, { status: 204 });
    },
  });

  // Sesión A inicia FETCH_PENDING; antes de recibir respuesta, el usuario re-empareja a Sesión B.
  const oldPendingPromise = sw.handleFetchPending(config);
  await tick();
  const newPairRes = await sw.handlePair(config, { pairingCode: 'SESSION-B' });
  assert.equal(newPairRes.ok, true);
  assert.equal(newPairRes.pairEpoch, 2);
  assert.equal(store.get('session:pending'), undefined);

  // Ahora llega el 200 tardío de Sesión A.
  releaseOldPending();
  await oldPendingPromise;
  const statusAfter = await sw.handleStatus(config, {});
  const leakedToSessionB = statusAfter.paired === true &&
    statusAfter.pairEpoch === 2 &&
    statusAfter.pendingIntent?.intentId === '11111111-1111-4111-8111-111111111111';
  console.log(`AUDIT_LATE_200_FETCH_PENDING leakedToSessionB=${leakedToSessionB} pairEpoch=${statusAfter.pairEpoch} pendingId=${statusAfter.pendingIntent?.intentId ?? null}`);
}
