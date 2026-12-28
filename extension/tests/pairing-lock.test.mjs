import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { setImmediate as tick } from 'node:timers/promises';

const SW_URL = new URL('../src/service_worker.js', import.meta.url);
const PROTOCOL_URL = new URL('../src/protocol.js', import.meta.url);
const CONFIG = { bridgeOrigin: 'http://127.0.0.1:8741' };
const LISTENER = { addListener() {} };

let serial = 0;

async function loadSw({
  initialSession = null,
  fetchImpl = async () => new Response(null, { status: 204 }),
} = {}) {
  const source = (await readFile(SW_URL, 'utf8')).replace(
    "'./protocol.js'",
    JSON.stringify(PROTOCOL_URL.href),
  );
  const store = new Map();
  if (initialSession) {
    for (const [key, value] of Object.entries(initialSession)) {
      store.set(key, structuredClone(value));
    }
  }
  const events = { clears: 0, sets: 0, removes: 0, requests: [] };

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

  globalThis.chrome = {
    storage: { local: area, session: area },
    tabs: { onRemoved: LISTENER },
    runtime: {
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
    `${source}\nexport { handlePair, handleUnlink, handleFetchPending, handleStatus };\n// instance-${serial++}`;
  const sw = await import(`data:text/javascript;base64,${Buffer.from(body).toString('base64')}`);
  return { sw, store, events };
}

function makePairing(token = 'tok-prev', pairEpoch = 1, ttlMs = 60_000) {
  return {
    ...CONFIG,
    bearerToken: token,
    pairEpoch,
    expiresAt: new Date(Date.now() + ttlMs).toISOString(),
  };
}

async function resolveOrTimeout(promise, ticks = 15) {
  return Promise.race([
    promise,
    (async () => {
      for (let i = 0; i < ticks; i += 1) {
        await tick();
      }
      return { __timedOut: true };
    })(),
  ]);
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
