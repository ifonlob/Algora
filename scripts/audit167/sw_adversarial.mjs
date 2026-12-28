// Auditoría diferencial independiente #167 (A2-02, sin red):
// 1. Reproduce las sondas originales (#154 matriz 23 casos, #163 UNLINK_UNCONFIRMED 6 casos,
//    concurrencia PAIR+UNLINK+FETCH_PENDING y 200 tardío de FETCH_PENDING).
// 2. Añade intercalaciones adversariales de FETCH_PENDING, PAIR, UNLINK, cambio de cuenta,
//    expiración, DELIVER_INTENT, SUBMISSION_CANDIDATE y respuestas tardías.
// 3. Comprueba aislamiento entre sesiones y ausencia de deadlocks.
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

async function loadSw({ initialSession = {}, fetchImpl, sendMessageImpl }) {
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
    tabs: {
      onRemoved: listener,
      async sendMessage(tabId, payload, opts) {
        if (sendMessageImpl) return sendMessageImpl(tabId, payload, opts);
        return { ok: true, entryId: 'entry-1', receipts: { UNCHANGED: 'r-u', CHANGED: 'r-c', UNKNOWN: 'r-k' } };
      },
    },
    runtime: { onInstalled: listener, onStartup: listener, onMessage: listener },
  };
  globalThis.fetch = async (url, init) => {
    requests++;
    return fetchImpl(String(url), init, requests);
  };
  const body =
    source +
    '\nexport { handlePair, handleUnlink, handleFetchPending, handleStatus, handleDeliverIntent, handleSendPageReady, handleSendChangeReport, handleSubmissionCandidate };\n//' +
    serial++;
  const sw = await import('data:text/javascript;base64,' + Buffer.from(body).toString('base64'));
  return { sw, store, localStore, getRequests: () => requests, getClears: () => clears };
}

function makePairing(token = 'tok-1', pairEpoch = 1, ttlMs = 60_000, bridgeOrigin = config.bridgeOrigin) {
  return {
    bridgeOrigin,
    bearerToken: token,
    pairEpoch,
    expiresAt: new Date(Date.now() + ttlMs).toISOString(),
  };
}

function makePendingPayload(id, problemId = 116, language = 'JAVA', version = 1) {
  return {
    id,
    problemId,
    language,
    codeSha256: 'a'.repeat(64),
    codeBytes: 12,
    state: 'PREPARED',
    version,
    expiresAt: new Date(Date.now() + 60_000).toISOString(),
  };
}

async function bounded(promise, ticks = 40) {
  return Promise.race([
    promise,
    (async () => {
      for (let i = 0; i < ticks; i++) await tick();
      return { __timedOut: true };
    })(),
  ]);
}

// ===========================================================================
// 1. Reproducción literal de las sondas originales #154 y #163
// ===========================================================================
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
    if (r?.__timedOut) pending154++;
    if (op === 'unlink' && status === 429 && r?.ok) unconfirmed429++;
    if (status === 204) assert.ok(r?.ok && r.serverRevoked === true && r.localCleared === true && getClears() >= 1);
  }
}
console.log(`AUDIT167_154_MATRIX unresolved=${pending154}/${total154} unlinkOkOn429=${unconfirmed429}`);
assert.equal(pending154, 0);
assert.equal(unconfirmed429, 0);

// Matriz extendida UNLINK_UNCONFIRMED (6 modos)
const unlinkFailModes = [
  { name: '429', fn: async () => new Response(JSON.stringify({ code: 'demasiadas_solicitudes' }), { status: 429 }) },
  { name: '409_reclamo', fn: async () => new Response(JSON.stringify({ code: 'reclamo_rechazado' }), { status: 409 }) },
  { name: '500', fn: async () => new Response(JSON.stringify({ code: 'error_interno' }), { status: 500 }) },
  { name: '503', fn: async () => new Response(JSON.stringify({ code: 'no_disponible' }), { status: 503 }) },
  { name: 'timeout', fn: async () => { const e = new Error('timeout'); e.name = 'TimeoutError'; throw e; } },
  { name: 'network', fn: async () => { throw new TypeError('Failed to fetch'); } },
];
for (const tc of unlinkFailModes) {
  const { sw, store, localStore, getRequests } = await loadSw({
    initialSession: { 'session:pairing': makePairing('tok-u', 3) },
    fetchImpl: tc.fn,
  });
  const res = await bounded(sw.handleUnlink(config));
  assert.equal(res.__timedOut, undefined);
  assert.equal(res.ok, false);
  assert.equal(res.serverRevoked, false);
  assert.equal(res.localCleared, true);
  assert.equal(res.error, 'UNLINK_UNCONFIRMED');
  assert.equal(getRequests(), 1);
  assert.equal(store.size, 0);
  assert.equal(localStore.size, 0);
}
console.log(`AUDIT167_UNLINK_UNCONFIRMED passed=${unlinkFailModes.length}/${unlinkFailModes.length}`);

// Sonda original #163: 200 tardío de FETCH_PENDING tras PAIR a sesión B
{
  let releaseOld;
  const gate = new Promise((r) => { releaseOld = r; });
  const { sw, store } = await loadSw({
    initialSession: { 'session:pairing': makePairing('tok-A', 1) },
    fetchImpl: async (url) => {
      if (url.endsWith('/pending')) {
        await gate;
        return new Response(JSON.stringify(makePendingPayload('11111111-1111-4111-8111-111111111111')), { status: 200 });
      }
      if (url.endsWith('/pair/complete')) {
        return new Response(JSON.stringify({ token: 'tok-B', pairEpoch: 2, expiresAt: new Date(Date.now() + 60_000).toISOString() }), { status: 200 });
      }
      return new Response(null, { status: 204 });
    },
  });
  const oldP = sw.handleFetchPending(config);
  await tick();
  const pairB = await sw.handlePair(config, { pairingCode: 'SESSION-B' });
  assert.equal(pairB.ok, true);
  assert.equal(pairB.pairEpoch, 2);
  releaseOld();
  const lateRes = await bounded(oldP);
  const statusAfter = await sw.handleStatus(config, {});
  const leaked = statusAfter.pendingIntent?.intentId === '11111111-1111-4111-8111-111111111111';
  console.log(`AUDIT167_ORIG_LATE_200 leaked=${leaked} error=${lateRes.error} pairEpoch=${statusAfter.pairEpoch} pendingId=${statusAfter.pendingIntent?.intentId ?? null}`);
  assert.equal(leaked, false);
  assert.equal(lateRes.ok, false);
  assert.equal(lateRes.error, 'PAIR_EPOCH_MISMATCH');
  assert.equal(store.get('session:pending'), undefined);
}

// ===========================================================================
// 2. Nuevas intercalaciones adversariales de FETCH_PENDING, PAIR, UNLINK,
//    cambio de cuenta y respuestas tardías
// ===========================================================================

// 2A. Mismo pairEpoch=1 pero distinto bearerToken (p. ej. tras reset/cambio de cuenta/re-pair)
{
  let releaseOld;
  const gate = new Promise((r) => { releaseOld = r; });
  const { sw, store } = await loadSw({
    initialSession: { 'session:pairing': makePairing('tok-A', 1) },
    fetchImpl: async (url) => {
      if (url.endsWith('/pending')) {
        await gate;
        return new Response(JSON.stringify(makePendingPayload('aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa')), { status: 200 });
      }
      return new Response(JSON.stringify({ token: 'tok-B-same-epoch', pairEpoch: 1, expiresAt: new Date(Date.now() + 60_000).toISOString() }), { status: 200 });
    },
  });
  const oldP = sw.handleFetchPending(config);
  await tick();
  assert.equal((await sw.handlePair(config, { pairingCode: 'REPAIR-SAME-EPOCH' })).ok, true);
  releaseOld();
  const lateRes = await bounded(oldP);
  assert.equal(lateRes.ok, false);
  assert.equal(lateRes.error, 'PAIR_EPOCH_MISMATCH');
  assert.equal(store.get('session:pending'), undefined);
  console.log('AUDIT167_SAME_EPOCH_NEW_TOKEN_BLOCKED PASS');
}

// 2B. UNLINK falla con 429 (UNLINK_UNCONFIRMED) mientras FETCH_PENDING de sesión A está en vuelo -> 200 tardío no debe resucitar PENDING_KEY
{
  let releaseOld;
  const gate = new Promise((r) => { releaseOld = r; });
  const { sw, store } = await loadSw({
    initialSession: { 'session:pairing': makePairing('tok-A', 1) },
    fetchImpl: async (url) => {
      if (url.endsWith('/pending')) {
        await gate;
        return new Response(JSON.stringify(makePendingPayload('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb')), { status: 200 });
      }
      return new Response(JSON.stringify({ code: 'demasiadas_solicitudes' }), { status: 429 });
    },
  });
  const oldP = sw.handleFetchPending(config);
  await tick();
  const uRes = await sw.handleUnlink(config);
  assert.equal(uRes.error, 'UNLINK_UNCONFIRMED');
  assert.equal(store.size, 0);
  releaseOld();
  const lateRes = await bounded(oldP);
  assert.equal(lateRes.ok, false);
  assert.equal(lateRes.error, 'SESSION_CLEARED');
  assert.equal(store.size, 0);
  console.log('AUDIT167_UNLINK_429_LATE_200_ISOLATED PASS');
}

// 2C. Cambio de cuenta: respuesta tardía 409 perfil_cambiado / 409 espacio_cambiado / 401 / 403 de sesión A NO debe borrar sesión B ya emparejada
for (const [status, code] of [[409, 'perfil_cambiado'], [409, 'espacio_cambiado'], [401, 'no_autorizado'], [403, 'puente_desactivado']]) {
  let releaseOld;
  const gate = new Promise((r) => { releaseOld = r; });
  const { sw, store } = await loadSw({
    initialSession: { 'session:pairing': makePairing('tok-A', 1) },
    fetchImpl: async (url, init) => {
      if (url.endsWith('/pending') && init?.headers?.Authorization === 'Bearer tok-A') {
        await gate;
        return new Response(JSON.stringify({ code }), { status });
      }
      if (url.endsWith('/pending') && init?.headers?.Authorization === 'Bearer tok-B') {
        return new Response(JSON.stringify(makePendingPayload('cccccccc-cccc-4ccc-8ccc-cccccccccccc', 217, 'CPP')), { status: 200 });
      }
      return new Response(JSON.stringify({ token: 'tok-B', pairEpoch: 2, expiresAt: new Date(Date.now() + 60_000).toISOString() }), { status: 200 });
    },
  });
  const oldP = sw.handleFetchPending(config);
  await tick();
  assert.equal((await sw.handlePair(config, { pairingCode: 'ACC-B' })).ok, true);
  assert.equal((await sw.handleFetchPending(config)).ok, true);
  releaseOld();
  const lateErr = await bounded(oldP);
  assert.equal(lateErr.ok, false);
  assert.equal(lateErr.error, 'SESSION_CLEARED');
  assert.equal(store.get('session:pairing')?.bearerToken, 'tok-B', `Sesión B borrada por ${status}/${code} tardío`);
  assert.equal(store.get('session:pending')?.intentId, 'cccccccc-cccc-4ccc-8ccc-cccccccccccc');
}
console.log('AUDIT167_ACCOUNT_CHANGE_LATE_INVALIDATION_ISOLATED PASS (4/4)');

// 2D. Expiración local de PAIRING_KEY mientras FETCH_PENDING está en vuelo -> 200 tardío debe descartarse
{
  let releaseOld;
  const gate = new Promise((r) => { releaseOld = r; });
  const { sw, store } = await loadSw({
    initialSession: { 'session:pairing': makePairing('tok-exp', 1, 80) },
    fetchImpl: async () => {
      await gate;
      return new Response(JSON.stringify(makePendingPayload('dddddddd-dddd-4ddd-8ddd-dddddddddddd')), { status: 200 });
    },
  });
  const oldP = sw.handleFetchPending(config);
  await new Promise((r) => setTimeout(r, 120));
  releaseOld();
  const lateRes = await bounded(oldP);
  assert.equal(lateRes.ok, false);
  assert.equal(lateRes.error, 'SESSION_CLEARED');
  assert.equal(store.size, 0);
  console.log('AUDIT167_EXPIRED_PAIRING_INFLIGHT_FETCH_PENDING PASS');
}

// 2E. handlePair con 401 (código erróneo) vs 403 (puente desactivado) en paralelo con FETCH_PENDING
{
  // 401 en /pair/complete no invalida sesión A
  let releasePending;
  const pGate = new Promise((r) => { releasePending = r; });
  const { sw, store } = await loadSw({
    initialSession: { 'session:pairing': makePairing('tok-A', 1) },
    fetchImpl: async (url) => {
      if (url.endsWith('/pending')) {
        await pGate;
        return new Response(JSON.stringify(makePendingPayload('eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee')), { status: 200 });
      }
      return new Response(JSON.stringify({ code: 'codigo_invalido' }), { status: 401 });
    },
  });
  const pPend = sw.handleFetchPending(config);
  await tick();
  const badPair = await sw.handlePair(config, { pairingCode: 'WRONG' });
  assert.equal(badPair.ok, false);
  assert.equal(badPair.error, 'INVALID_PAIRING_CODE');
  releasePending();
  const pRes = await bounded(pPend);
  assert.equal(pRes.ok, true);
  assert.equal(store.get('session:pending')?.intentId, 'eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee');
  console.log('AUDIT167_PAIR_401_PRESERVES_SESSION_A PASS');
}
{
  // 403 en /pair/complete invalida sesión A -> 200 tardío de FETCH_PENDING debe ser rechazado
  let releasePending;
  const pGate = new Promise((r) => { releasePending = r; });
  const { sw, store } = await loadSw({
    initialSession: { 'session:pairing': makePairing('tok-A', 1) },
    fetchImpl: async (url) => {
      if (url.endsWith('/pending')) {
        await pGate;
        return new Response(JSON.stringify(makePendingPayload('ffffffff-ffff-4fff-8fff-ffffffffffff')), { status: 200 });
      }
      return new Response(JSON.stringify({ code: 'puente_desactivado' }), { status: 403 });
    },
  });
  const pPend = sw.handleFetchPending(config);
  await tick();
  const disabledPair = await sw.handlePair(config, { pairingCode: 'DISABLED' });
  assert.equal(disabledPair.ok, false);
  assert.equal(disabledPair.error, 'SESSION_CLEARED');
  releasePending();
  const pRes = await bounded(pPend);
  assert.equal(pRes.ok, false);
  assert.equal(pRes.error, 'SESSION_CLEARED');
  assert.equal(store.size, 0);
  console.log('AUDIT167_PAIR_403_REJECTS_LATE_PENDING PASS');
}

// ===========================================================================
// 3. Sonda adversarial NUEVA: DELIVER_INTENT en vuelo + PAIR/UNLINK + FETCH_PENDING B
//    Comprueba si /claim tardío (200 o 500) de sesión A contamina o borra estado de sesión B
// ===========================================================================
async function probeDeliverIntentRace(claimMode) {
  let releaseClaim;
  const claimGate = new Promise((r) => { releaseClaim = r; });
  const intentA = '11111111-1111-4111-8111-111111111111';
  const intentB = '22222222-2222-4222-8222-222222222222';
  const code = 'class Main {}';
  const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(code));
  const sha = [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, '0')).join('');

  const { sw, store } = await loadSw({
    initialSession: {
      'session:pairing': makePairing('tok-A', 1),
      'session:pending': { intentId: intentA, problemId: '116', language: 'JAVA', version: 1 },
      'session:tab:10': {
        pairEpoch: 1, intentId: null, tabId: 10, documentId: 'doc-10', navigationEpoch: 1,
        problemId: '116', pageState: 'FORM_READY', state: 'FORM_READY',
      },
    },
    fetchImpl: async (url, init) => {
      if (url.includes('/claim')) {
        await claimGate;
        if (claimMode === '500') {
          return new Response(JSON.stringify({ code: 'error_interno' }), { status: 500 });
        }
        if (claimMode === '200') {
          return new Response(JSON.stringify({
            id: intentA, problemId: 116, language: 'JAVA', version: 2, pairEpoch: 1,
            code, codeBytes: code.length, codeSha256: sha,
          }), { status: 200 });
        }
        return new Response(JSON.stringify({ code: 'no_autorizado' }), { status: 401 });
      }
      if (url.endsWith('/pair/complete')) {
        return new Response(JSON.stringify({ token: 'tok-B', pairEpoch: 2, expiresAt: new Date(Date.now() + 60_000).toISOString() }), { status: 200 });
      }
      if (url.endsWith('/pending') && init?.headers?.Authorization === 'Bearer tok-B') {
        return new Response(JSON.stringify(makePendingPayload(intentB, 217, 'CPP')), { status: 200 });
      }
      return new Response(null, { status: 204 });
    },
  });

  const deliverP = sw.handleDeliverIntent(config, { tabId: 10, intentId: intentA });
  await tick();
  // Mientras /claim de A está en vuelo, usuario cambia a sesión B y obtiene intento pendiente B
  assert.equal((await sw.handlePair(config, { pairingCode: 'NEW-B' })).ok, true);
  assert.equal((await sw.handleFetchPending(config)).ok, true);
  assert.equal(store.get('session:pending')?.intentId, intentB);

  releaseClaim();
  const deliverRes = await bounded(deliverP);
  assert.equal(deliverRes.__timedOut, undefined, `DELIVER_INTENT (${claimMode}) bloqueado`);
  const pendingAfter = store.get('session:pending')?.intentId ?? null;
  const tabAfter = store.get('session:tab:10') ?? null;
  const wipedSessionBPending = pendingAfter !== intentB;
  const leakedStaleTab = tabAfter !== null && tabAfter.intentId === intentA;
  console.log(
    `AUDIT167_DELIVER_RACE mode=${claimMode} deliverErr=${deliverRes.error} ` +
    `wipedSessionBPending=${wipedSessionBPending} leakedStaleTab=${leakedStaleTab} ` +
    `tabState=${tabAfter?.state ?? null} tabPairEpoch=${tabAfter?.pairEpoch ?? null}`,
  );
  return { wipedSessionBPending, leakedStaleTab };
}

await probeDeliverIntentRace('401');
await probeDeliverIntentRace('500');
await probeDeliverIntentRace('200');

// También DELIVER_INTENT + UNLINK (204) con /claim tardío 500
{
  let releaseClaim;
  const claimGate = new Promise((r) => { releaseClaim = r; });
  const intentA = '11111111-1111-4111-8111-111111111111';
  const { sw, store } = await loadSw({
    initialSession: {
      'session:pairing': makePairing('tok-A', 1),
      'session:pending': { intentId: intentA, problemId: '116', language: 'JAVA', version: 1 },
      'session:tab:10': {
        pairEpoch: 1, intentId: null, tabId: 10, documentId: 'doc-10', navigationEpoch: 1,
        problemId: '116', pageState: 'FORM_READY', state: 'FORM_READY',
      },
    },
    fetchImpl: async (url) => {
      if (url.includes('/claim')) {
        await claimGate;
        return new Response(JSON.stringify({ code: 'error_interno' }), { status: 500 });
      }
      return new Response(null, { status: 204 });
    },
  });
  const deliverP = sw.handleDeliverIntent(config, { tabId: 10, intentId: intentA });
  await tick();
  const uRes = await sw.handleUnlink(config);
  assert.equal(uRes.ok, true);
  assert.equal(store.size, 0);
  releaseClaim();
  await bounded(deliverP);
  console.log(`AUDIT167_DELIVER_UNLINK_RESIDUAL storeSize=${store.size} keys=${JSON.stringify([...store.keys()])}`);
}

// ===========================================================================
// 4. Estrés multi-operación para comprobar ausencia total de deadlocks
//    (DAG de bloqueos: tabStorageKey -> PAIRING_KEY -> PENDING_KEY)
// ===========================================================================
{
  let pairCount = 1;
  const { sw, localStore } = await loadSw({
    initialSession: { 'session:pairing': makePairing('tok-1', 1) },
    fetchImpl: async (url) => {
      await tick();
      if (url.endsWith('/pair/complete')) {
        const n = ++pairCount;
        return new Response(JSON.stringify({
          token: `tok-${n}`, pairEpoch: n, expiresAt: new Date(Date.now() + 60_000).toISOString(),
        }), { status: 200 });
      }
      if (url.endsWith('/unlink')) {
        return new Response(null, { status: pairCount % 2 === 0 ? 204 : 429 });
      }
      if (url.endsWith('/pending')) {
        return new Response(JSON.stringify(makePendingPayload('99999999-9999-4999-8999-999999999999')), { status: 200 });
      }
      if (url.includes('/claim')) {
        return new Response(JSON.stringify({ code: 'no_autorizado' }), { status: 401 });
      }
      return new Response(JSON.stringify({ version: 3 }), { status: 200 });
    },
  });

  const ops = [];
  for (let round = 0; round < 10; round++) {
    const tabId = (round % 3) + 1;
    ops.push(
      sw.handleSendPageReady(
        { tabId, documentId: `doc-${round}`, parsedUrl: { remoteId: '116' } },
        { type: 'SEND_PAGE_READY', problemId: '116', pageState: 'FORM_READY', navigationEpoch: 1 },
      ),
      sw.handleFetchPending(config),
      sw.handleDeliverIntent(config, { tabId, intentId: '99999999-9999-4999-8999-999999999999' }),
      sw.handlePair(config, { pairingCode: `CODE-${round}` }),
      sw.handleStatus(config, { tabId }),
      sw.handleSubmissionCandidate(
        config,
        { tabId, documentId: `sub-${round}`, parsedUrl: { remoteId: '50001' } },
        { type: 'SUBMISSION_CANDIDATE', remoteId: '50001', navigationEpoch: 1 },
      ),
      sw.handleUnlink(config),
    );
  }
  const results = await Promise.all(ops.map((p) => bounded(p, 200)));
  const timedOut = results.filter((r) => r?.__timedOut).length;
  assert.equal(timedOut, 0, `Deadlock detectado: ${timedOut}/${results.length} promesas colgadas`);
  assert.equal(localStore.size, 0, 'storage.local debe permanecer siempre vacío');
  console.log(`AUDIT167_DEADLOCK_STRESS resolved=${results.length}/${results.length} timedOut=0 localStore=0 PASS`);
}
