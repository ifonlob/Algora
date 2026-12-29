import {
  CHANGE_REPORTS,
  CONTENT_ACTIONS,
  MAX_BRIDGE_BODY_BYTES,
  POPUP_ACTIONS,
  isAllowedBridgeOrigin,
  isCanonicalRemoteId,
  isNonNegativeInt,
  isPlainObject,
  isSafeId,
  isValidLanguage,
  isValidLoopbackOrigin,
  isValidSha256Hex,
  isValidSourceCode,
  sha256Hex,
  utf8ByteLength,
  validateContentMessage,
  validatePopupMessage,
  validateSender,
  validateSwToContentMessage,
} from './protocol.js';

const PAIRING_KEY = 'session:pairing';
const PENDING_KEY = 'session:pending';
const TAB_KEY_PREFIX = 'session:tab:';

const BRIDGE_HEADER_NAME = 'X-RetoLab-Bridge';
const BRIDGE_HEADER_VALUE = '1';
const SESSION_IDLE_TTL_MS = 10 * 60 * 1000;
const DELIVERED_SUBMIT_GRACE_MS = 15_000;

const MAX_CLAIM_RESPONSE_BYTES = 512 * 1024;
const MAX_DEFAULT_RESPONSE_BYTES = 16 * 1024;
const SAFE_ERROR_CODE_RE = /^[A-Za-z0-9_.:-]{1,64}$/;

const HOST_PERM_LOOPBACK_RE = /^(http:\/\/127\.0\.0\.1:([1-9][0-9]{0,4}))\/\*$/;
const PROD_SEND_MATCH = 'https://aceptaelreto.com/problem/send.php*';
const PROD_SUB_MATCH = 'https://aceptaelreto.com/problem/submission.php*';
const CONTENT_LOOPBACK_SEND_RE = /^(http:\/\/127\.0\.0\.1:[1-9][0-9]{0,4})\/problem\/send\.php\*$/;
const CONTENT_LOOPBACK_SUB_RE = /^(http:\/\/127\.0\.0\.1:[1-9][0-9]{0,4})\/problem\/submission\.php\*$/;

const keyLocks = new Map();
let storageAccessPromise = null;
let storageAccessReady = false;

function tabStorageKey(tabId) {
  return `${TAB_KEY_PREFIX}${tabId}`;
}

function withKeyLock(key, task) {
  const prev = keyLocks.get(key) || Promise.resolve();
  const current = prev.then(() => task(), () => task());
  const cleanup = current.then(
    () => {
      if (keyLocks.get(key) === cleanup) {
        keyLocks.delete(key);
      }
    },
    () => {
      if (keyLocks.get(key) === cleanup) {
        keyLocks.delete(key);
      }
    },
  );
  keyLocks.set(key, cleanup);
  return current;
}

function resolveRuntimeConfig() {
  const manifest = chrome.runtime.getManifest();
  const hostPerms = Array.isArray(manifest.host_permissions) ? manifest.host_permissions : [];
  if (hostPerms.length !== 1) {
    return { ok: false, reason: 'INVALID_HOST_PERMISSIONS' };
  }
  const hostMatch = HOST_PERM_LOOPBACK_RE.exec(hostPerms[0]);
  if (!hostMatch || !isValidLoopbackOrigin(hostMatch[1])) {
    return { ok: false, reason: 'INVALID_BRIDGE_ORIGIN' };
  }
  const bridgeOrigin = hostMatch[1];

  let allowedJudgeOrigin = undefined;
  const scripts = Array.isArray(manifest.content_scripts) ? manifest.content_scripts : [];
  if (scripts.length !== 2) {
    return { ok: false, reason: 'INVALID_CONTENT_SCRIPTS' };
  }
  const sendMatches = scripts[0]?.matches;
  const subMatches = scripts[1]?.matches;
  if (
    !Array.isArray(sendMatches) ||
    sendMatches.length !== 1 ||
    !Array.isArray(subMatches) ||
    subMatches.length !== 1
  ) {
    return { ok: false, reason: 'INVALID_CONTENT_SCRIPT_MATCHES' };
  }
  const sendMatchUrl = sendMatches[0];
  const subMatchUrl = subMatches[0];
  if (typeof sendMatchUrl !== 'string' || typeof subMatchUrl !== 'string') {
    return { ok: false, reason: 'INVALID_CONTENT_SCRIPT_MATCHES' };
  }

  const isProdMatches = sendMatchUrl === PROD_SEND_MATCH && subMatchUrl === PROD_SUB_MATCH;
  if (!isProdMatches) {
    const sendLoop = CONTENT_LOOPBACK_SEND_RE.exec(sendMatchUrl);
    const subLoop = CONTENT_LOOPBACK_SUB_RE.exec(subMatchUrl);
    if (
      !sendLoop ||
      !subLoop ||
      sendLoop[1] !== subLoop[1] ||
      !isValidLoopbackOrigin(sendLoop[1])
    ) {
      return { ok: false, reason: 'INVALID_JUDGE_ORIGIN' };
    }
    allowedJudgeOrigin = sendLoop[1];
  }

  if (allowedJudgeOrigin === undefined && !isAllowedBridgeOrigin(bridgeOrigin)) {
    return { ok: false, reason: 'UNAPPROVED_BRIDGE_ORIGIN' };
  }

  return {
    ok: true,
    bridgeOrigin,
    allowedJudgeOrigin,
    extensionId: chrome.runtime.id,
    popupUrl: chrome.runtime.getURL('popup.html'),
  };
}

async function applyTrustedContexts() {
  if (
    typeof chrome.storage?.session?.setAccessLevel !== 'function' ||
    typeof chrome.storage?.local?.setAccessLevel !== 'function'
  ) {
    throw new Error('STORAGE_ACCESS_LEVEL_UNAVAILABLE');
  }
  await Promise.all([
    chrome.storage.session.setAccessLevel({ accessLevel: 'TRUSTED_CONTEXTS' }),
    chrome.storage.local.setAccessLevel({ accessLevel: 'TRUSTED_CONTEXTS' }),
  ]);
  storageAccessReady = true;
}

function ensureTrustedContexts() {
  if (storageAccessReady) {
    return Promise.resolve(true);
  }
  if (!storageAccessPromise) {
    storageAccessPromise = applyTrustedContexts()
      .then(() => true)
      .catch(() => {
        storageAccessReady = false;
        storageAccessPromise = null;
        return false;
      });
  }
  return storageAccessPromise;
}

// Fail-closed desde el arranque y ante instalación/inicio del navegador.
void ensureTrustedContexts();
chrome.runtime.onInstalled.addListener(() => {
  storageAccessReady = false;
  storageAccessPromise = null;
  void ensureTrustedContexts();
});
chrome.runtime.onStartup.addListener(() => {
  storageAccessReady = false;
  storageAccessPromise = null;
  void ensureTrustedContexts();
});
chrome.tabs.onRemoved.addListener((tabId) => {
  if (!isNonNegativeInt(tabId)) return;
  void (async () => {
    const ready = await ensureTrustedContexts();
    if (!ready) return;
    await withKeyLock(tabStorageKey(tabId), async () => {
      await chrome.storage.session.remove(tabStorageKey(tabId));
    });
  })();
});
// E-04: limpiar estado obsoleto al navegar fuera de send.php (sin añadir permiso "tabs"),
// preservando siempre CLAIMING y DELIVERED para no romper la correlación send.php -> submission.php (S8).
chrome.tabs?.onUpdated?.addListener?.((tabId, changeInfo) => {
  if (!isNonNegativeInt(tabId) || changeInfo?.status !== 'loading') return;
  void (async () => {
    const ready = await ensureTrustedContexts();
    if (!ready) return;
    await withKeyLock(tabStorageKey(tabId), async () => {
      const existing = await readTabState(tabId);
      if (!existing || existing.state === 'CLAIMING' || existing.state === 'DELIVERED') {
        return;
      }
      await chrome.storage.session.remove(tabStorageKey(tabId));
    });
  })();
});

async function clearSessionStateUnlocked() {
  await chrome.storage.session.clear();
}

async function clearSessionIfMatchingUnlocked(expectedToken) {
  if (expectedToken === undefined) {
    await clearSessionStateUnlocked();
    return true;
  }
  const data = await chrome.storage.session.get(PAIRING_KEY);
  const current = data[PAIRING_KEY];
  if (!isPlainObject(current) || current.bearerToken !== expectedToken) {
    return false;
  }
  await clearSessionStateUnlocked();
  return true;
}

async function clearSessionState(expectedToken) {
  return withKeyLock(PAIRING_KEY, () => clearSessionIfMatchingUnlocked(expectedToken));
}

function computeEffectiveExpiresAt(pairing) {
  if (!pairing) return null;
  const absMs = typeof pairing.expiresAt === 'string' ? Date.parse(pairing.expiresAt) : NaN;
  const idleMs = typeof pairing.idleExpiresAt === 'string' ? Date.parse(pairing.idleExpiresAt) : NaN;
  if (Number.isFinite(absMs) && Number.isFinite(idleMs)) {
    return absMs <= idleMs ? pairing.expiresAt : pairing.idleExpiresAt;
  }
  if (Number.isFinite(idleMs)) return pairing.idleExpiresAt;
  return Number.isFinite(absMs) ? pairing.expiresAt : null;
}

async function readPairingUnlocked() {
  const data = await chrome.storage.session.get(PAIRING_KEY);
  const pairing = data[PAIRING_KEY];
  if (!isPlainObject(pairing)) return null;
  if (typeof pairing.bearerToken !== 'string' || pairing.bearerToken.length === 0) {
    return null;
  }
  if (!isNonNegativeInt(pairing.pairEpoch)) return null;
  if (typeof pairing.bridgeOrigin !== 'string' || !isValidLoopbackOrigin(pairing.bridgeOrigin)) {
    return null;
  }
  const hasAbs = pairing.expiresAt !== undefined && pairing.expiresAt !== null;
  const hasIdle = pairing.idleExpiresAt !== undefined && pairing.idleExpiresAt !== null;
  const absMs = typeof pairing.expiresAt === 'string' ? Date.parse(pairing.expiresAt) : NaN;
  const idleMs = typeof pairing.idleExpiresAt === 'string' ? Date.parse(pairing.idleExpiresAt) : NaN;
  if ((hasAbs && !Number.isFinite(absMs)) || (hasIdle && !Number.isFinite(idleMs))) {
    await clearSessionIfMatchingUnlocked(pairing.bearerToken);
    return null;
  }
  const effectiveMs = hasAbs && hasIdle ? Math.min(absMs, idleMs) : hasAbs ? absMs : hasIdle ? idleMs : NaN;
  if (Number.isFinite(effectiveMs) && effectiveMs <= Date.now()) {
    await clearSessionIfMatchingUnlocked(pairing.bearerToken);
    return null;
  }
  return pairing;
}

async function touchPairingIdleUnlocked(expectedPairing) {
  const current = await readPairingUnlocked();
  if (
    !current ||
    current.bearerToken !== expectedPairing.bearerToken ||
    current.pairEpoch !== expectedPairing.pairEpoch
  ) {
    return false;
  }
  const nowMs = Date.now();
  const absMs = typeof current.expiresAt === 'string' ? Date.parse(current.expiresAt) : NaN;
  const nextIdleMs = Number.isFinite(absMs)
    ? Math.min(absMs, nowMs + SESSION_IDLE_TTL_MS)
    : nowMs + SESSION_IDLE_TTL_MS;
  await chrome.storage.session.set({
    [PAIRING_KEY]: { ...current, idleExpiresAt: new Date(nextIdleMs).toISOString() },
  });
  return true;
}

async function readPairing() {
  return withKeyLock(PAIRING_KEY, () => readPairingUnlocked());
}

async function readMatchingPairingUnlocked(config) {
  const pairing = await readPairingUnlocked();
  if (!pairing) {
    return { ok: false, error: 'NOT_PAIRED', pairing: null };
  }
  if (pairing.bridgeOrigin !== config.bridgeOrigin) {
    await clearSessionIfMatchingUnlocked(pairing.bearerToken);
    return { ok: false, error: 'BRIDGE_ORIGIN_MISMATCH', pairing: null };
  }
  return { ok: true, pairing };
}

async function readMatchingPairing(config) {
  return withKeyLock(PAIRING_KEY, () => readMatchingPairingUnlocked(config));
}

async function readPending() {
  const data = await chrome.storage.session.get(PENDING_KEY);
  const pending = data[PENDING_KEY];
  if (!isPlainObject(pending)) return null;
  if (typeof pending.expiresAt === 'string') {
    const expMs = Date.parse(pending.expiresAt);
    if (!Number.isFinite(expMs) || expMs <= Date.now()) {
      await chrome.storage.session.remove(PENDING_KEY);
      return null;
    }
  }
  return pending;
}

async function readTabState(tabId) {
  const key = tabStorageKey(tabId);
  const data = await chrome.storage.session.get(key);
  const state = data[key];
  return isPlainObject(state) ? state : null;
}

async function writeTabState(tabId, value) {
  const key = tabStorageKey(tabId);
  await chrome.storage.session.set({ [key]: value });
}

function generateNonce() {
  const bytes = new Uint8Array(24);
  crypto.getRandomValues(bytes);
  let binary = '';
  for (let i = 0; i < bytes.length; i += 1) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function normalizeCanonicalProblemId(raw) {
  if (typeof raw === 'number' && Number.isSafeInteger(raw) && raw > 0) {
    const asStr = String(raw);
    return isCanonicalRemoteId(asStr) ? asStr : null;
  }
  return isCanonicalRemoteId(raw) ? raw : null;
}

function buildObservedEventId(intentId, remoteId, navigationEpoch) {
  const base = `${intentId}:${remoteId}:${navigationEpoch}`;
  const cleaned = base.replace(/[^A-Za-z0-9._:-]/g, '_');
  return cleaned.slice(0, 80);
}

function buildVerdictEventId(intentId, remoteId, navigationEpoch, verdictRaw) {
  const base = `${intentId}:${remoteId}:${navigationEpoch}:v:${verdictRaw}`;
  const cleaned = base.replace(/[^A-Za-z0-9._:-]/g, '_');
  return cleaned.slice(0, 80);
}

function sanitizeErrorCode(rawError) {
  if (typeof rawError !== 'string') return 'BRIDGE_ERROR';
  const trimmed = rawError.trim().slice(0, 64);
  return SAFE_ERROR_CODE_RE.test(trimmed) ? trimmed : 'BRIDGE_ERROR';
}

async function readBoundedText(response, maxBytes) {
  const contentLengthHeader = response.headers?.get('content-length');
  if (contentLengthHeader !== null && contentLengthHeader !== undefined) {
    const declared = Number(contentLengthHeader);
    if (Number.isFinite(declared) && declared > maxBytes) {
      return { ok: false, error: 'RESPONSE_TOO_LARGE' };
    }
  }

  if (response.body && typeof response.body.getReader === 'function') {
    const reader = response.body.getReader();
    const chunks = [];
    let total = 0;
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > maxBytes) {
        await reader.cancel().catch(() => {});
        return { ok: false, error: 'RESPONSE_TOO_LARGE' };
      }
      chunks.push(value);
    }
    const merged = new Uint8Array(total);
    let offset = 0;
    for (const chunk of chunks) {
      merged.set(chunk, offset);
      offset += chunk.byteLength;
    }
    return { ok: true, text: new TextDecoder().decode(merged) };
  }

  const text = await response.text();
  if (utf8ByteLength(text) > maxBytes) {
    return { ok: false, error: 'RESPONSE_TOO_LARGE' };
  }
  return { ok: true, text };
}

const BRIDGE_TIMEOUT_MS = 10000;
const SESSION_INVALIDATING_409_CODES = new Set([
  'espacio_cambiado',
  'perfil_cambiado',
  'nonce_repetido',
]);

async function callBridge({
  bridgeOrigin,
  path,
  body,
  bearerToken,
  maxResponseBytes = MAX_DEFAULT_RESPONSE_BYTES,
}) {
  const serialized = JSON.stringify(body ?? {});
  if (utf8ByteLength(serialized) > MAX_BRIDGE_BODY_BYTES) {
    return { ok: false, status: 0, error: 'REQUEST_BODY_TOO_LARGE' };
  }

  const headers = {
    [BRIDGE_HEADER_NAME]: BRIDGE_HEADER_VALUE,
    'Content-Type': 'application/json',
  };
  if (bearerToken) {
    headers.Authorization = `Bearer ${bearerToken}`;
  }

  let response;
  try {
    response = await fetch(`${bridgeOrigin}${path}`, {
      method: 'POST',
      headers,
      body: serialized,
      credentials: 'omit',
      redirect: 'error',
      cache: 'no-store',
      signal: AbortSignal.timeout(BRIDGE_TIMEOUT_MS),
    });
  } catch (err) {
    if (err && (err.name === 'TimeoutError' || err.name === 'AbortError')) {
      return { ok: false, status: 0, error: 'BRIDGE_TIMEOUT' };
    }
    return { ok: false, status: 0, error: 'BRIDGE_UNREACHABLE' };
  }

  if (response.status === 401 || response.status === 403) {
    // 401 en /pair/complete significa código inválido o caducado; no revoca un token previo vigente.
    if (path === '/api/v1/judge-bridge/pair/complete' && !bearerToken && response.status === 401) {
      return {
        ok: false,
        status: 401,
        error: 'INVALID_PAIRING_CODE',
        sessionInvalidated: false,
      };
    }
    if (response.status === 403 && /\/observed$/.test(path)) {
      const bounded403 = await readBoundedText(response, maxResponseBytes);
      if (bounded403.ok) {
        try {
          const errData = JSON.parse(bounded403.text);
          if (errData?.code === 'observacion_veredicto_desactivada') {
            return {
              ok: false,
              status: 403,
              error: 'VERDICT_OBSERVE_DISABLED',
              sessionInvalidated: false,
            };
          }
        } catch {
          // Cuerpo ilegible o no JSON: mantener fallo cerrado e invalidar sesión.
        }
      }
    }
    return {
      ok: false,
      status: response.status,
      error: 'SESSION_CLEARED',
      sessionInvalidated: true,
    };
  }

  if (response.status === 204) {
    return { ok: true, status: 204, data: null };
  }

  const bounded = await readBoundedText(response, maxResponseBytes);
  if (!bounded.ok) {
    return { ok: false, status: response.status, error: bounded.error };
  }

  let data = null;
  try {
    data = JSON.parse(bounded.text);
  } catch {
    if (response.status === 409) {
      return { ok: false, status: 409, error: 'SESSION_CLEARED', sessionInvalidated: true };
    }
    return { ok: false, status: response.status, error: 'INVALID_BRIDGE_RESPONSE' };
  }

  if (response.status === 409) {
    const rawCode = typeof data?.code === 'string' ? data.code : data?.error;
    const sanitized = sanitizeErrorCode(rawCode);
    if (SESSION_INVALIDATING_409_CODES.has(rawCode) || rawCode === undefined) {
      return {
        ok: false,
        status: 409,
        error: 'SESSION_CLEARED',
        sessionInvalidated: true,
      };
    }
    return {
      ok: false,
      status: 409,
      error: sanitized,
      sessionInvalidated: false,
    };
  }

  if (!response.ok) {
    const rawCode = typeof data?.code === 'string' ? data.code : data?.error;
    return {
      ok: false,
      status: response.status,
      error: sanitizeErrorCode(rawCode),
      sessionInvalidated: false,
    };
  }

  return { ok: true, status: response.status, data };
}

function summarizePending(rawIntent) {
  if (rawIntent === null || rawIntent === undefined) return null;
  if (!isPlainObject(rawIntent)) return null;
  const intentId = isSafeId(rawIntent.id) ? rawIntent.id : null;
  const problemId = normalizeCanonicalProblemId(rawIntent.problemId);
  const version =
    typeof rawIntent.version === 'number' && Number.isSafeInteger(rawIntent.version) && rawIntent.version >= 1
      ? rawIntent.version
      : null;
  if (
    !intentId ||
    !problemId ||
    !version ||
    !isValidLanguage(rawIntent.language)
  ) {
    return null;
  }
  const summary = {
    intentId,
    problemId,
    language: rawIntent.language,
    version,
  };
  if (typeof rawIntent.codeSha256 === 'string' && isValidSha256Hex(rawIntent.codeSha256)) {
    summary.codeSha256 = rawIntent.codeSha256;
  }
  if (typeof rawIntent.expiresAt === 'string' && Number.isFinite(Date.parse(rawIntent.expiresAt))) {
    summary.expiresAt = rawIntent.expiresAt;
  }
  return summary;
}

function buildPublicTabSummary(tabState) {
  if (!tabState) return null;
  return {
    tabId: tabState.tabId,
    problemId: tabState.problemId ?? null,
    pageState: tabState.pageState ?? null,
    state: tabState.state ?? null,
    expectedLanguage: tabState.expectedLanguage ?? null,
    intentId: tabState.intentId ?? null,
    changeReport: tabState.changeReport ?? null,
    remoteId: tabState.remoteId ?? null,
    detectedLanguage: tabState.detectedLanguage ?? null,
    observedError: tabState.observedError ?? null,
  };
}

function isPastDeliveredSubmitGrace(tabState) {
  if (!tabState?.submitObservedAt) return true;
  const submittedMs = Date.parse(tabState.submitObservedAt);
  if (!Number.isFinite(submittedMs)) return true;
  return Date.now() - submittedMs > DELIVERED_SUBMIT_GRACE_MS;
}

async function handleStatus(config, msg) {
  const pairCheck = await readMatchingPairing(config);
  const pairing = pairCheck.ok ? pairCheck.pairing : null;
  const pending = pairing ? await withKeyLock(PENDING_KEY, () => readPending()) : null;
  let tabState = msg.tabId !== undefined ? await readTabState(msg.tabId) : null;

  // Sin permiso "tabs", detectar abandono de una pestaña DELIVERED sondeando el documento exacto,
  // respetando una ventana de gracia de 15 s tras submitObservedAt para no comprometer S8.
  if (
    msg.tabId !== undefined &&
    tabState?.state === 'DELIVERED' &&
    typeof tabState.documentId === 'string' &&
    tabState.documentId.length > 0 &&
    isPastDeliveredSubmitGrace(tabState)
  ) {
    let alive = false;
    try {
      const ping = await chrome.tabs.sendMessage(
        msg.tabId,
        { type: 'PING_DOCUMENT' },
        { frameId: 0, documentId: tabState.documentId },
      );
      alive =
        ping?.ok === true &&
        ping?.alive === true &&
        ping?.navigationEpoch === tabState.navigationEpoch;
    } catch {
      alive = false;
    }
    if (!alive) {
      const staleDocId = tabState.documentId;
      tabState = await withKeyLock(tabStorageKey(msg.tabId), async () => {
        const latest = await readTabState(msg.tabId);
        if (
          latest &&
          latest.documentId === staleDocId &&
          latest.state === 'DELIVERED' &&
          isPastDeliveredSubmitGrace(latest)
        ) {
          await chrome.storage.session.remove(tabStorageKey(msg.tabId));
          return null;
        }
        return latest;
      });
    }
  }

  return {
    ok: true,
    bridgeOrigin: config.bridgeOrigin,
    paired: Boolean(pairing),
    pairEpoch: pairing?.pairEpoch ?? null,
    verdictObserve: Boolean(pairing?.verdictObserve),
    expiresAt: computeEffectiveExpiresAt(pairing),
    idleExpiresAt: pairing?.idleExpiresAt ?? null,
    pendingIntent: pending,
    activeTab: buildPublicTabSummary(tabState),
  };
}

async function handlePair(config, msg) {
  return withKeyLock(PAIRING_KEY, async () => {
    const result = await callBridge({
      bridgeOrigin: config.bridgeOrigin,
      path: '/api/v1/judge-bridge/pair/complete',
      body: { code: msg.pairingCode },
    });
    if (!result.ok) {
      if (result.sessionInvalidated) {
        await clearSessionStateUnlocked();
      }
      return { ok: false, status: result.status, error: result.error };
    }

    const { token, pairEpoch, expiresAt, idleExpiresAt, verdictObserve } = result.data || {};
    const absMs = typeof expiresAt === 'string' ? Date.parse(expiresAt) : NaN;
    const hasIdle = idleExpiresAt !== undefined && idleExpiresAt !== null;
    const idleMs = typeof idleExpiresAt === 'string' ? Date.parse(idleExpiresAt) : NaN;
    if (
      typeof token !== 'string' ||
      token.length === 0 ||
      !isNonNegativeInt(pairEpoch) ||
      !Number.isFinite(absMs) ||
      absMs <= Date.now() ||
      (hasIdle && (!Number.isFinite(idleMs) || idleMs <= Date.now()))
    ) {
      await clearSessionStateUnlocked();
      return { ok: false, error: 'INVALID_PAIR_PAYLOAD' };
    }

    // Limpiar cualquier correlación previa (session:tab:*, session:pending, session:pairing) antes de guardar.
    await clearSessionStateUnlocked();

    const normalizedIdle = hasIdle
      ? new Date(Math.min(absMs, idleMs)).toISOString()
      : undefined;
    const pairing = {
      bearerToken: token,
      pairEpoch,
      bridgeOrigin: config.bridgeOrigin,
      verdictObserve: verdictObserve === true,
      expiresAt,
      ...(normalizedIdle ? { idleExpiresAt: normalizedIdle } : {}),
      pairedAt: new Date().toISOString(),
    };
    await chrome.storage.session.set({ [PAIRING_KEY]: pairing });

    return {
      ok: true,
      bridgeOrigin: config.bridgeOrigin,
      paired: true,
      pairEpoch,
      verdictObserve: verdictObserve === true,
      expiresAt: computeEffectiveExpiresAt(pairing),
      idleExpiresAt: normalizedIdle ?? null,
    };
  });
}

async function handleUnlink(config) {
  return withKeyLock(PAIRING_KEY, async () => {
    const { pairing } = await readMatchingPairingUnlocked(config);
    if (!pairing) {
      await clearSessionStateUnlocked();
      return {
        ok: true,
        paired: false,
        serverRevoked: false,
        localCleared: true,
        bridgeOrigin: config.bridgeOrigin,
      };
    }

    const result = await callBridge({
      bridgeOrigin: config.bridgeOrigin,
      path: '/api/v1/judge-bridge/unlink',
      body: { nonce: generateNonce() },
      bearerToken: pairing.bearerToken,
    });
    await clearSessionStateUnlocked();

    if (result.ok && result.status === 204) {
      return {
        ok: true,
        paired: false,
        serverRevoked: true,
        localCleared: true,
        status: 204,
        bridgeOrigin: config.bridgeOrigin,
      };
    }
    if (result.sessionInvalidated) {
      return {
        ok: false,
        paired: false,
        serverRevoked: false,
        localCleared: true,
        status: result.status,
        error: 'SESSION_CLEARED',
        bridgeOrigin: config.bridgeOrigin,
      };
    }
    return {
      ok: false,
      paired: false,
      serverRevoked: false,
      localCleared: true,
      status: result.status ?? 0,
      error: 'UNLINK_UNCONFIRMED',
      remoteError: result.error,
      bridgeOrigin: config.bridgeOrigin,
    };
  });
}

async function handleFetchPending(config) {
  const pairCheck = await readMatchingPairing(config);
  if (!pairCheck.ok) {
    return { ok: false, error: pairCheck.error };
  }
  const { pairing } = pairCheck;

  const result = await callBridge({
    bridgeOrigin: config.bridgeOrigin,
    path: '/api/v1/judge-bridge/pending',
    body: { nonce: generateNonce() },
    bearerToken: pairing.bearerToken,
  });
  if (!result.ok) {
    if (result.sessionInvalidated) {
      await clearSessionState(pairing.bearerToken);
    }
    return { ok: false, status: result.status, error: result.error };
  }

  const summary = summarizePending(result.data);
  const committed = await withKeyLock(PAIRING_KEY, async () => {
    const current = await readPairingUnlocked();
    if (!current || current.bridgeOrigin !== config.bridgeOrigin) {
      return { ok: false, error: 'SESSION_CLEARED' };
    }
    if (
      current.bearerToken !== pairing.bearerToken ||
      current.pairEpoch !== pairing.pairEpoch
    ) {
      return { ok: false, error: 'PAIR_EPOCH_MISMATCH' };
    }
    await touchPairingIdleUnlocked(pairing);
    await withKeyLock(PENDING_KEY, async () => {
      if (summary) {
        await chrome.storage.session.set({ [PENDING_KEY]: summary });
      } else {
        await chrome.storage.session.remove(PENDING_KEY);
      }
    });
    return { ok: true, pendingIntent: summary };
  });

  return committed;
}

async function withActivePairingLock(config, pairing, task) {
  return withKeyLock(PAIRING_KEY, async () => {
    const current = await readPairingUnlocked();
    if (!current || current.bridgeOrigin !== config.bridgeOrigin) {
      return { ok: false, error: 'SESSION_CLEARED' };
    }
    if (current.bearerToken !== pairing.bearerToken || current.pairEpoch !== pairing.pairEpoch) {
      return { ok: false, error: 'PAIR_EPOCH_MISMATCH' };
    }
    return task();
  });
}

async function removePendingIfMatching(intentId) {
  await withKeyLock(PENDING_KEY, async () => {
    const currentPending = await readPending();
    if (currentPending?.intentId === intentId) {
      await chrome.storage.session.remove(PENDING_KEY);
    }
  });
}

async function handleDeliverIntent(config, msg) {
  const pairCheck = await readMatchingPairing(config);
  if (!pairCheck.ok) {
    return { ok: false, error: pairCheck.error };
  }
  const { pairing } = pairCheck;

  return withKeyLock(tabStorageKey(msg.tabId), async () => {
    const tabState = await readTabState(msg.tabId);
    if (!tabState || tabState.pageState !== 'FORM_READY') {
      return { ok: false, error: 'TAB_NOT_FORM_READY' };
    }
    if (typeof tabState.documentId !== 'string' || tabState.documentId.length === 0) {
      return { ok: false, error: 'MISSING_DOCUMENT_ID' };
    }
    if (tabState.state === 'CLAIMING' || tabState.state === 'DELIVERED' || tabState.state === 'CLAIM_LOST') {
      return { ok: false, error: 'INTENT_ALREADY_HANDLED_FOR_TAB' };
    }

    const expectedDocumentId = tabState.documentId;
    const expectedNavEpoch = tabState.navigationEpoch;
    const expectedProblemId = tabState.problemId;

    // Validar sesión vigente e intento pendiente bajo orden global tabStorageKey -> PAIRING_KEY -> PENDING_KEY.
    const preClaim = await withActivePairingLock(config, pairing, async () => {
      const pending = await withKeyLock(PENDING_KEY, () => readPending());
      if (
        !pending ||
        pending.intentId !== msg.intentId ||
        pending.problemId !== expectedProblemId
      ) {
        return { ok: false, error: 'PENDING_INTENT_MISMATCH' };
      }

      // Registrar bloqueo antes del único claim para impedir reintentos duplicados.
      await writeTabState(msg.tabId, {
        ...tabState,
        pairEpoch: pairing.pairEpoch,
        intentId: msg.intentId,
        state: 'CLAIMING',
        updatedAt: new Date().toISOString(),
      });
      return { ok: true, pendingVersion: pending.version };
    });
    if (!preClaim.ok) {
      return preClaim;
    }

    const claimResult = await callBridge({
      bridgeOrigin: config.bridgeOrigin,
      path: `/api/v1/judge-bridge/intents/${encodeURIComponent(msg.intentId)}/claim`,
      body: { nonce: generateNonce(), version: preClaim.pendingVersion },
      bearerToken: pairing.bearerToken,
      maxResponseBytes: MAX_CLAIM_RESPONSE_BYTES,
    });

    if (!claimResult.ok) {
      if (claimResult.sessionInvalidated) {
        await clearSessionState(pairing.bearerToken);
        return { ok: false, status: claimResult.status, error: claimResult.error };
      }
      if (claimResult.error === 'SESSION_CLEARED') {
        return { ok: false, status: claimResult.status, error: claimResult.error };
      }
      const isAmbiguous =
        claimResult.status === 0 ||
        claimResult.status >= 500 ||
        claimResult.error === 'INVALID_BRIDGE_RESPONSE' ||
        claimResult.error === 'RESPONSE_TOO_LARGE';
      return withActivePairingLock(config, pairing, async () => {
        await writeTabState(msg.tabId, {
          ...tabState,
          pairEpoch: pairing.pairEpoch,
          intentId: isAmbiguous ? msg.intentId : null,
          state: isAmbiguous ? 'CLAIM_LOST' : 'CLAIM_FAILED',
          updatedAt: new Date().toISOString(),
        });
        if (isAmbiguous) {
          await removePendingIfMatching(msg.intentId);
        }
        return { ok: false, status: claimResult.status, error: claimResult.error };
      });
    }

    const claimed = claimResult.data;
    const claimedProblemId = normalizeCanonicalProblemId(claimed?.problemId);
    const hasValidClaimedEpoch =
      isNonNegativeInt(claimed?.pairEpoch) && claimed.pairEpoch === pairing.pairEpoch;
    const hasValidClaimedVersion =
      typeof claimed?.version === 'number' &&
      Number.isSafeInteger(claimed.version) &&
      claimed.version >= 1;
    const hasValidCodeBytes =
      typeof claimed?.code === 'string' &&
      isNonNegativeInt(claimed.codeBytes) &&
      utf8ByteLength(claimed.code) === claimed.codeBytes;
    const payloadStructurallyValid =
      isPlainObject(claimed) &&
      hasValidClaimedEpoch &&
      hasValidClaimedVersion &&
      claimed.id === msg.intentId &&
      Boolean(claimedProblemId) &&
      claimedProblemId === expectedProblemId &&
      isValidLanguage(claimed.language) &&
      isValidSourceCode(claimed.code) &&
      hasValidCodeBytes &&
      isValidSha256Hex(claimed.codeSha256);
    const computedDigest = payloadStructurallyValid ? await sha256Hex(claimed.code) : null;

    // A3-01: revalidar PAIRING_KEY antes de cualquier mutación de session:tab:* o PENDING_KEY.
    const commitStage = await withActivePairingLock(config, pairing, async () => {
      if (!(await touchPairingIdleUnlocked(pairing))) {
        return { ok: false, error: 'SESSION_CLEARED' };
      }
      if (!payloadStructurallyValid) {
        await writeTabState(msg.tabId, {
          ...tabState,
          pairEpoch: pairing.pairEpoch,
          intentId: msg.intentId,
          state: 'CLAIM_LOST',
          updatedAt: new Date().toISOString(),
        });
        await removePendingIfMatching(msg.intentId);
        return {
          ok: false,
          error: hasValidClaimedEpoch ? 'INVALID_CLAIMED_INTENT' : 'PAIR_EPOCH_MISMATCH',
        };
      }

      if (computedDigest !== claimed.codeSha256) {
        await writeTabState(msg.tabId, {
          ...tabState,
          pairEpoch: pairing.pairEpoch,
          intentId: msg.intentId,
          state: 'CLAIM_LOST',
          updatedAt: new Date().toISOString(),
        });
        await removePendingIfMatching(msg.intentId);
        return { ok: false, error: 'DIGEST_MISMATCH' };
      }

      // Revalidar que la pestaña/documento siguen activos tras el claim; no reintentar nunca.
      const latestTabState = await readTabState(msg.tabId);
      if (
        !latestTabState ||
        latestTabState.documentId !== expectedDocumentId ||
        latestTabState.navigationEpoch !== expectedNavEpoch ||
        latestTabState.pageState !== 'FORM_READY'
      ) {
        await writeTabState(msg.tabId, {
          ...(latestTabState || tabState),
          pairEpoch: pairing.pairEpoch,
          intentId: msg.intentId,
          state: 'CLAIM_LOST',
          updatedAt: new Date().toISOString(),
        });
        await removePendingIfMatching(msg.intentId);
        return { ok: false, error: 'DOCUMENT_CHANGED_AFTER_CLAIM' };
      }

      const deliveredCorrelation = {
        pairEpoch: pairing.pairEpoch,
        intentId: claimed.id,
        intentVersion: claimed.version,
        tabId: msg.tabId,
        documentId: expectedDocumentId,
        navigationEpoch: expectedNavEpoch,
        problemId: claimedProblemId,
        expectedLanguage: claimed.language,
        pageState: 'FORM_READY',
        state: 'DELIVERED',
        detectedLanguage: tabState.detectedLanguage ?? null,
        changeReport: null,
        submitObservedAt: null,
        observedError: null,
        remoteId: null,
        updatedAt: new Date().toISOString(),
      };

      const fillPayload = {
        type: 'FILL_INTENT',
        intentId: claimed.id,
        problemId: claimedProblemId,
        language: claimed.language,
        sourceCode: claimed.code,
        sha256: claimed.codeSha256,
        pairEpoch: pairing.pairEpoch,
        navigationEpoch: expectedNavEpoch,
      };
      const payloadCheck = validateSwToContentMessage(fillPayload);
      if (!payloadCheck.ok) {
        await writeTabState(msg.tabId, { ...deliveredCorrelation, state: 'CLAIM_LOST' });
        await removePendingIfMatching(msg.intentId);
        return { ok: false, error: payloadCheck.reason };
      }

      // Persistir correlación ANTES de entregar código al content script.
      await writeTabState(msg.tabId, deliveredCorrelation);
      await removePendingIfMatching(msg.intentId);
      return { ok: true, deliveredCorrelation, fillPayload };
    });

    if (!commitStage.ok) {
      return commitStage;
    }

    const { deliveredCorrelation, fillPayload } = commitStage;

    let tabResponse;
    try {
      tabResponse = await chrome.tabs.sendMessage(msg.tabId, fillPayload, {
        frameId: 0,
        documentId: expectedDocumentId,
      });
    } catch {
      return withActivePairingLock(config, pairing, async () => {
        await writeTabState(msg.tabId, {
          ...deliveredCorrelation,
          state: 'CLAIM_LOST',
          updatedAt: new Date().toISOString(),
        });
        return { ok: false, error: 'DELIVERY_FAILED_CLAIM_NOT_RETRIED' };
      });
    }

    if (!tabResponse?.ok) {
      return withActivePairingLock(config, pairing, async () => {
        await writeTabState(msg.tabId, {
          ...deliveredCorrelation,
          state: 'CLAIM_LOST',
          updatedAt: new Date().toISOString(),
        });
        return {
          ok: false,
          error: typeof tabResponse?.reason === 'string' ? tabResponse.reason : 'FILL_REJECTED',
        };
      });
    }

    // Revalidar sesión antes de persistir entryId/receipts de S8 (el bloqueo por pestaña serializa frente a submit).
    return withActivePairingLock(config, pairing, async () => {
      await writeTabState(msg.tabId, {
        ...deliveredCorrelation,
        entryId: tabResponse.entryId,
        receipts: tabResponse.receipts,
      });
      return {
        ok: true,
        delivered: true,
        intentId: claimed.id,
        problemId: claimedProblemId,
        language: claimed.language,
        tabId: msg.tabId,
      };
    });
  });
}

async function handleSendPageReady(senderInfo, msg) {
  if (senderInfo.parsedUrl.remoteId !== msg.problemId) {
    return { ok: false, error: 'PROBLEM_ID_URL_MISMATCH' };
  }

  return withKeyLock(tabStorageKey(senderInfo.tabId), async () => {
    const existing = await readTabState(senderInfo.tabId);
    // E-03: preservar idempotentemente una entrega activa o fallida en el mismo documento.
    if (
      existing &&
      existing.documentId === senderInfo.documentId &&
      existing.navigationEpoch === msg.navigationEpoch &&
      (existing.state === 'CLAIMING' || existing.state === 'DELIVERED' || existing.state === 'CLAIM_LOST')
    ) {
      return { ok: true, pageState: existing.pageState };
    }
    const pairing = await readPairing();
    const record = {
      pairEpoch: pairing?.pairEpoch ?? null,
      intentId: null,
      tabId: senderInfo.tabId,
      documentId: senderInfo.documentId,
      navigationEpoch: msg.navigationEpoch,
      problemId: msg.problemId,
      expectedLanguage: null,
      pageState: msg.pageState,
      state: msg.pageState,
      detectedLanguage: msg.detectedLanguage ?? null,
      changeReport: null,
      remoteId: null,
      updatedAt: new Date().toISOString(),
    };
    await writeTabState(senderInfo.tabId, record);
    return { ok: true, pageState: msg.pageState };
  });
}

async function handleSendChangeReport(senderInfo, msg) {
  if (senderInfo.parsedUrl.remoteId !== msg.problemId) {
    return { ok: false, error: 'PROBLEM_ID_URL_MISMATCH' };
  }

  return withKeyLock(tabStorageKey(senderInfo.tabId), async () => {
    const existing = await readTabState(senderInfo.tabId);
    if (
      !existing ||
      existing.documentId !== senderInfo.documentId ||
      existing.problemId !== msg.problemId ||
      existing.navigationEpoch !== msg.navigationEpoch ||
      existing.state !== 'DELIVERED' ||
      existing.intentId !== msg.intentId
    ) {
      return { ok: false, error: 'DOCUMENT_CORRELATION_NOT_FOUND' };
    }
    const updated = {
      ...existing,
      changeReport: msg.report,
      submitObservedAt: new Date().toISOString(),
      updatedAt: new Date().toISOString(),
    };
    await writeTabState(senderInfo.tabId, updated);
    return { ok: true, report: msg.report };
  });
}

async function handleSubmissionCandidate(config, senderInfo, msg) {
  if (senderInfo.parsedUrl.remoteId !== msg.remoteId) {
    return { ok: false, error: 'REMOTE_ID_URL_MISMATCH' };
  }

  const pairCheck = await readMatchingPairing(config);
  const pairing = pairCheck.ok ? pairCheck.pairing : null;

  const candidateRecord = await withKeyLock(tabStorageKey(senderInfo.tabId), async () => {
    const prev = await readTabState(senderInfo.tabId);
    // La página puede manipular el transporte, pero desconoce las otras referencias.
    // Solo la entrega de esta pestaña y esta entrada puede interpretar la referencia.
    if (prev?.state === 'DELIVERED' && !prev.submitObservedAt && msg.receipt &&
        msg.entryId === prev.entryId && msg.navigationEpoch === 1) {
      const report = CHANGE_REPORTS.find(kind => prev.receipts?.[kind] === msg.receipt);
      if (report) {
        prev.changeReport = report;
        prev.submitObservedAt = new Date().toISOString();
      }
    }
    // P2-3: exigir envío humano observado (submit) antes de correlacionar y reportar /observed.
    const isCorrelated =
      Boolean(pairing) &&
      Boolean(prev) &&
      prev.pairEpoch === pairing.pairEpoch &&
      prev.state === 'DELIVERED' &&
      typeof prev.intentId === 'string' &&
      prev.intentId.length > 0 &&
      typeof prev.submitObservedAt === 'string' &&
      prev.submitObservedAt.length > 0 &&
      prev.changeReport !== null &&
      prev.changeReport !== undefined;

    const record = {
      pairEpoch: pairing?.pairEpoch ?? null,
      intentId: isCorrelated ? prev.intentId : null,
      intentVersion: isCorrelated ? (prev.intentVersion ?? null) : null,
      tabId: senderInfo.tabId,
      documentId: senderInfo.documentId,
      navigationEpoch: msg.navigationEpoch,
      problemId: isCorrelated ? (prev.problemId ?? null) : null,
      expectedLanguage: isCorrelated ? (prev.expectedLanguage ?? null) : null,
      pageState: 'SUBMISSION_CANDIDATE',
      state: 'SUBMISSION_CANDIDATE',
      changeReport: isCorrelated ? prev.changeReport : null,
      submitObservedAt: isCorrelated ? prev.submitObservedAt : null,
      observedError: null,
      remoteId: msg.remoteId,
      updatedAt: new Date().toISOString(),
    };
    await writeTabState(senderInfo.tabId, record);
    return { record, isCorrelated };
  });

  // Solo reportar /observed cuando la pestaña tiene una correlación DELIVERED real con submit observado.
  let observeVerdict = false;
  let observedIntentId = null;
  if (pairing && candidateRecord.isCorrelated && candidateRecord.record.intentVersion) {
    const rec = candidateRecord.record;
    const obsResult = await callBridge({
      bridgeOrigin: config.bridgeOrigin,
      path: `/api/v1/judge-bridge/intents/${encodeURIComponent(rec.intentId)}/observed`,
      body: {
        nonce: generateNonce(),
        eventId: buildObservedEventId(rec.intentId, msg.remoteId, msg.navigationEpoch),
        version: rec.intentVersion,
        remoteId: msg.remoteId,
        change: rec.changeReport,
        phase: 'SUBMISSION_PAGE',
      },
      bearerToken: pairing.bearerToken,
    });
    if (obsResult.sessionInvalidated) {
      await clearSessionState(pairing.bearerToken);
    } else if (obsResult.ok && typeof obsResult.data?.version === 'number') {
      await withKeyLock(PAIRING_KEY, () => touchPairingIdleUnlocked(pairing));
      const remoteMatches =
        obsResult.data.observedRemoteId == null || obsResult.data.observedRemoteId === msg.remoteId;
      const canObserve =
        remoteMatches &&
        pairing.verdictObserve === true &&
        (obsResult.data.state === 'CANDIDATE' || obsResult.data.state === 'OBSERVED');
      const updated = await withKeyLock(tabStorageKey(senderInfo.tabId), async () => {
        const current = await readTabState(senderInfo.tabId);
        if (
          current &&
          current.state === 'SUBMISSION_CANDIDATE' &&
          current.intentId === rec.intentId &&
          current.remoteId === msg.remoteId &&
          current.documentId === senderInfo.documentId &&
          current.navigationEpoch === msg.navigationEpoch &&
          current.pairEpoch === pairing.pairEpoch &&
          remoteMatches
        ) {
          await writeTabState(senderInfo.tabId, {
            ...current,
            intentVersion: obsResult.data.version,
            observedError: null,
            verdictObserveActive: canObserve,
            lastObservedVerdictRaw: null,
            verdictTerminal: false,
          });
          return true;
        }
        return false;
      });
      if (updated && canObserve) {
        observeVerdict = true;
        observedIntentId = rec.intentId;
      }
    } else if (!obsResult.ok && obsResult.error !== 'SESSION_CLEARED') {
      await withKeyLock(tabStorageKey(senderInfo.tabId), async () => {
        const current = await readTabState(senderInfo.tabId);
        if (
          current &&
          current.state === 'SUBMISSION_CANDIDATE' &&
          current.intentId === rec.intentId &&
          current.remoteId === msg.remoteId &&
          current.documentId === senderInfo.documentId &&
          current.navigationEpoch === msg.navigationEpoch &&
          current.pairEpoch === pairing.pairEpoch
        ) {
          await writeTabState(senderInfo.tabId, {
            ...current,
            observedError: sanitizeErrorCode(obsResult.error),
            verdictObserveActive: false,
          });
        }
      });
    }
  }

  return {
    ok: true,
    state: 'SUBMISSION_CANDIDATE',
    remoteId: msg.remoteId,
    observeVerdict,
    ...(observeVerdict && observedIntentId ? { intentId: observedIntentId } : {}),
  };
}

async function handleSubmissionVerdict(config, senderInfo, msg) {
  if (senderInfo.parsedUrl.remoteId !== msg.remoteId) {
    return { ok: false, error: 'REMOTE_ID_URL_MISMATCH', stopObserving: true };
  }

  const pairCheck = await readMatchingPairing(config);
  if (!pairCheck.ok || !pairCheck.pairing) {
    return { ok: false, error: pairCheck.error || 'NOT_PAIRED', stopObserving: true };
  }
  const pairing = pairCheck.pairing;
  if (pairing.verdictObserve !== true) {
    return { ok: false, error: 'VERDICT_OBSERVE_DISABLED', stopObserving: true };
  }

  const isTerminal = msg.verdictRaw !== 'IQ';
  const phase = isTerminal ? 'PAGE_VERDICT_OBSERVED' : 'PAGE_VERDICT_PENDING';
  const matchesCorrelation = (state) => (
    state &&
    state.state === 'SUBMISSION_CANDIDATE' &&
    state.pairEpoch === pairing.pairEpoch &&
    state.documentId === senderInfo.documentId &&
    state.navigationEpoch === msg.navigationEpoch &&
    state.intentId === msg.intentId &&
    state.remoteId === msg.remoteId
  );

  // Fase 1: validar y capturar snapshot bajo tabStorageKey sin retener el lock durante fetch.
  const preCheck = await withKeyLock(tabStorageKey(senderInfo.tabId), async () => {
    const tabState = await readTabState(senderInfo.tabId);
    if (
      !matchesCorrelation(tabState) ||
      tabState.verdictObserveActive !== true ||
      typeof tabState.intentVersion !== 'number' ||
      !CHANGE_REPORTS.includes(tabState.changeReport)
    ) {
      return { proceed: false, response: { ok: false, error: 'SUBMISSION_CORRELATION_MISMATCH', stopObserving: true } };
    }
    if (tabState.verdictTerminal === true) {
      return { proceed: false, response: { ok: true, duplicate: true, stopObserving: true } };
    }
    if (tabState.lastObservedVerdictRaw === msg.verdictRaw) {
      return { proceed: false, response: { ok: true, duplicate: true, stopObserving: false } };
    }
    return {
      proceed: true,
      snapshot: {
        intentId: tabState.intentId,
        intentVersion: tabState.intentVersion,
        changeReport: tabState.changeReport,
      },
    };
  });

  if (!preCheck.proceed) {
    return preCheck.response;
  }
  const { snapshot } = preCheck;
  const eventId = buildVerdictEventId(snapshot.intentId, msg.remoteId, msg.navigationEpoch, msg.verdictRaw);
  const sendVerdictCall = (version) => callBridge({
    bridgeOrigin: config.bridgeOrigin,
    path: `/api/v1/judge-bridge/intents/${encodeURIComponent(snapshot.intentId)}/observed`,
    body: {
      nonce: generateNonce(),
      eventId,
      version,
      remoteId: msg.remoteId,
      change: snapshot.changeReport,
      phase,
      verdictRaw: msg.verdictRaw,
    },
    bearerToken: pairing.bearerToken,
  });

  // Fase 2: llamada de red fuera de locks (+ un único reintento seguro ante carrera de versión).
  let obsResult = await sendVerdictCall(snapshot.intentVersion);

  const canRetryVersion =
    obsResult.ok &&
    obsResult.data?.applied !== true &&
    obsResult.data?.duplicateEvent !== true &&
    typeof obsResult.data?.version === 'number' &&
    obsResult.data.version > snapshot.intentVersion &&
    (obsResult.data.state === 'CANDIDATE' || obsResult.data.state === 'OBSERVED') &&
    obsResult.data.remoteVerdict == null &&
    (obsResult.data.observedRemoteId == null || obsResult.data.observedRemoteId === msg.remoteId);

  if (canRetryVersion) {
    const retryPair = await readMatchingPairing(config);
    const retryTabOk = await withKeyLock(tabStorageKey(senderInfo.tabId), async () => {
      const cur = await readTabState(senderInfo.tabId);
      return Boolean(
        matchesCorrelation(cur) &&
        cur.verdictObserveActive === true &&
        cur.verdictTerminal !== true,
      );
    });
    if (
      retryPair.ok &&
      retryPair.pairing &&
      retryPair.pairing.pairEpoch === pairing.pairEpoch &&
      retryPair.pairing.verdictObserve === true &&
      retryTabOk
    ) {
      obsResult = await sendVerdictCall(obsResult.data.version);
    }
  }

  // Nunca anidar PAIRING_KEY dentro de tabStorageKey (prevención de deadlocks).
  if (obsResult.sessionInvalidated) {
    await clearSessionState(pairing.bearerToken);
    await withKeyLock(tabStorageKey(senderInfo.tabId), async () => {
      const current = await readTabState(senderInfo.tabId);
      if (matchesCorrelation(current)) {
        await writeTabState(senderInfo.tabId, {
          ...current,
          verdictObserveActive: false,
          observedError: sanitizeErrorCode(obsResult.error),
        });
      }
    });
    return { ok: false, error: 'SESSION_CLEARED', stopObserving: true };
  }

  // Fase 3: revalidar correlación exacta bajo tabStorageKey antes de persistir el resultado.
  let touchIdle = false;
  const outcome = await withKeyLock(tabStorageKey(senderInfo.tabId), async () => {
    const current = await readTabState(senderInfo.tabId);
    if (!matchesCorrelation(current)) {
      return { ok: false, error: 'SUBMISSION_CORRELATION_MISMATCH', stopObserving: true };
    }

    if (obsResult.ok) {
      const remoteMatches =
        obsResult.data?.observedRemoteId == null || obsResult.data.observedRemoteId === msg.remoteId;
      if (!remoteMatches) {
        await writeTabState(senderInfo.tabId, {
          ...current,
          verdictObserveActive: false,
          observedError: 'REMOTE_ID_URL_MISMATCH',
        });
        return { ok: false, error: 'REMOTE_ID_URL_MISMATCH', stopObserving: true };
      }
      touchIdle = true;
      const applied = obsResult.data?.applied === true;
      const duplicate = obsResult.data?.duplicateEvent === true;
      const nextVersion = typeof obsResult.data?.version === 'number'
        ? obsResult.data.version
        : current.intentVersion;
      const shouldStop = isTerminal || (!applied && !duplicate);
      await writeTabState(senderInfo.tabId, {
        ...current,
        intentVersion: nextVersion,
        lastObservedVerdictRaw: applied || duplicate ? msg.verdictRaw : current.lastObservedVerdictRaw,
        verdictTerminal: applied && isTerminal ? true : current.verdictTerminal === true,
        verdictObserveActive: !shouldStop,
        observedError: null,
      });
      return { ok: true, applied, duplicate, stopObserving: shouldStop };
    }

    const fatal =
      obsResult.status === 401 ||
      obsResult.status === 403 ||
      obsResult.status === 409;
    await writeTabState(senderInfo.tabId, {
      ...current,
      verdictObserveActive: fatal ? false : current.verdictObserveActive,
      observedError: sanitizeErrorCode(obsResult.error),
    });
    return {
      ok: false,
      status: obsResult.status,
      error: sanitizeErrorCode(obsResult.error),
      stopObserving: fatal,
    };
  });

  if (touchIdle) {
    await withKeyLock(PAIRING_KEY, () => touchPairingIdleUnlocked(pairing));
  }

  return outcome;
}

async function dispatchMessage(msg, sender) {
  const trustedReady = await ensureTrustedContexts();
  if (!trustedReady) {
    return { ok: false, error: 'STORAGE_ACCESS_LEVEL_FAILED' };
  }

  const config = resolveRuntimeConfig();
  if (!config.ok) {
    return { ok: false, error: config.reason };
  }

  if (!isPlainObject(msg) || typeof msg.type !== 'string') {
    return { ok: false, error: 'INVALID_MESSAGE' };
  }

  const senderCheck = validateSender({
    sender,
    messageType: msg.type,
    extensionId: config.extensionId,
    popupUrl: config.popupUrl,
    allowedJudgeOrigin: config.allowedJudgeOrigin,
  });
  if (!senderCheck.ok) {
    return { ok: false, error: senderCheck.reason };
  }

  if (POPUP_ACTIONS.includes(msg.type)) {
    const validated = validatePopupMessage(msg);
    if (!validated.ok) return { ok: false, error: validated.reason };
    switch (validated.value.type) {
      case 'STATUS':
        return handleStatus(config, validated.value);
      case 'PAIR':
        return handlePair(config, validated.value);
      case 'UNLINK':
        return handleUnlink(config);
      case 'FETCH_PENDING':
        return handleFetchPending(config);
      case 'DELIVER_INTENT':
        return handleDeliverIntent(config, validated.value);
      default:
        return { ok: false, error: 'UNKNOWN_POPUP_ACTION' };
    }
  }

  if (CONTENT_ACTIONS.includes(msg.type)) {
    const validated = validateContentMessage(msg);
    if (!validated.ok) return { ok: false, error: validated.reason };
    switch (validated.value.type) {
      case 'SEND_PAGE_READY':
        return handleSendPageReady(senderCheck, validated.value);
      case 'SEND_CHANGE_REPORT':
        return handleSendChangeReport(senderCheck, validated.value);
      case 'SUBMISSION_CANDIDATE':
        return handleSubmissionCandidate(config, senderCheck, validated.value);
      case 'SUBMISSION_VERDICT':
        return handleSubmissionVerdict(config, senderCheck, validated.value);
      default:
        return { ok: false, error: 'UNKNOWN_CONTENT_ACTION' };
    }
  }

  return { ok: false, error: 'UNKNOWN_MESSAGE_TYPE' };
}

chrome.runtime.onMessage.addListener((msg, sender, sendResponse) => {
  dispatchMessage(msg, sender)
    .then((result) => sendResponse(result))
    .catch(() => sendResponse({ ok: false, error: 'INTERNAL_ERROR' }));
  return true;
});
