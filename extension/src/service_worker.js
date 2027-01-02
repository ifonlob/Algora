import {
  ALGORA_ACTIONS,
  CHANGE_REPORTS,
  CONTENT_ACTIONS,
  JUDGE_PROD_ORIGIN,
  MAX_BRIDGE_BODY_BYTES,
  NATIVE_HOST_NAME,
  NATIVE_PROTOCOL_VERSION,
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
  parseJudgeSendUrl,
  sha256Hex,
  utf8ByteLength,
  validateAlgoraMessage,
  validateContentMessage,
  validateNativeHostMessage,
  validatePopupMessage,
  validateSender,
  validateSwToContentMessage,
} from './protocol.js';
import {
  clearProfileKeys,
  confirmProfileRotation,
  createProfile,
  exportPublicKey,
  loadProfile,
  clearPendingProfile,
  rotateProfile,
  setProfileLocked,
  signProfileMessage,
} from './profile.js';

const PAIRING_KEY = 'session:pairing';
const PENDING_KEY = 'session:pending';
const AUTO_JOB_KEY = 'session:auto-job';
const MANUAL_UNLINK_KEY = 'session:manual_unlink';
const TAB_KEY_PREFIX = 'session:tab:';

const BRIDGE_HEADER_NAME = 'X-RetoLab-Bridge';
const BRIDGE_HEADER_VALUE = '1';
const SESSION_IDLE_TTL_MS = 10 * 60 * 1000;
const DELIVERED_SUBMIT_GRACE_MS = 15_000;
const BG_TAB_READY_TIMEOUT_MS = 15_000;
const BG_TAB_LATE_MOUNT_WAIT_MS = 4_500;
const AUTO_JOB_STALE_TTL_MS = 60_000;
const EMPTY_WAKE_COOLDOWN_MS = 1_500;
const ALGORA_UI_DEV_ORIGIN = 'http://127.0.0.1:5173';

const MAX_CLAIM_RESPONSE_BYTES = 512 * 1024;
const MAX_DEFAULT_RESPONSE_BYTES = 16 * 1024;
const SAFE_ERROR_CODE_RE = /^[A-Za-z0-9_.:-]{1,64}$/;

const HOST_PERM_LOOPBACK_RE = /^(http:\/\/127\.0\.0\.1:([1-9][0-9]{0,4}))\/\*$/;
const PROD_SEND_MATCH = 'https://aceptaelreto.com/problem/send.php*';
const PROD_SUB_MATCH = 'https://aceptaelreto.com/problem/submission.php*';
const CONTENT_LOOPBACK_SEND_RE = /^(http:\/\/127\.0\.0\.1:[1-9][0-9]{0,4})\/problem\/send\.php\*$/;
const CONTENT_LOOPBACK_SUB_RE = /^(http:\/\/127\.0\.0\.1:[1-9][0-9]{0,4})\/problem\/submission\.php\*$/;
const CONTENT_LOOPBACK_ALGORA_RE = /^(http:\/\/127\.0\.0\.1:([1-9][0-9]{0,4}))\/\*$/;

const PRE_AUTH_AUTO_JOB_PHASES = new Set([
  'STARTING',
  'BG_TAB_OPENING',
  'FORM_RECOGNIZED',
  'INTEGRITY_VERIFIED',
]);
const POST_AUTH_AUTO_JOB_PHASES = new Set([
  'AUTO_SUBMIT_AUTHORIZED',
  'AUTO_SUBMIT_DISPATCHED',
]);

const keyLocks = new Map();
const pendingTabReadyWaiters = new Map();
let lastEmptyWakeMs = 0;
let consecutiveEmptyWakes = 0;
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
  if (scripts.length !== 2 && scripts.length !== 3) {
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

  const allowedAlgoraOrigins = [];
  if (scripts.length === 3) {
    const algoraScript = scripts[2];
    const algoraMatches = algoraScript?.matches;
    const algoraJs = algoraScript?.js;
    if (
      !Array.isArray(algoraJs) ||
      algoraJs.length !== 1 ||
      algoraJs[0] !== 'src/content_algora.js' ||
      algoraScript?.all_frames !== false ||
      !Array.isArray(algoraMatches) ||
      algoraMatches.length < 1 ||
      algoraMatches.length > 4
    ) {
      return { ok: false, reason: 'INVALID_ALGORA_CONTENT_SCRIPT' };
    }
    for (const pattern of algoraMatches) {
      if (typeof pattern !== 'string') {
        return { ok: false, reason: 'INVALID_ALGORA_CONTENT_SCRIPT' };
      }
      const match = CONTENT_LOOPBACK_ALGORA_RE.exec(pattern);
      if (!match || !isValidLoopbackOrigin(match[1])) {
        return { ok: false, reason: 'INVALID_ALGORA_ORIGIN' };
      }
      if (
        allowedJudgeOrigin === undefined &&
        match[1] !== ALGORA_UI_DEV_ORIGIN &&
        match[1] !== bridgeOrigin
      ) {
        return { ok: false, reason: 'UNAPPROVED_ALGORA_ORIGIN' };
      }
      if (!allowedAlgoraOrigins.includes(match[1])) {
        allowedAlgoraOrigins.push(match[1]);
      }
    }
  }

  return {
    ok: true,
    bridgeOrigin,
    allowedJudgeOrigin,
    allowedAlgoraOrigins,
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

const NATIVE_RECONNECT_BACKOFFS_MS = Object.freeze([1000, 2000, 5000, 15000]);
const NATIVE_MAX_RECONNECT_ATTEMPTS = 5;
let nativeConnection = null;
let nativeReconnectAttempts = 0;
let nativeReconnectTimer = null;

function isNativeMessagingEnabled() {
  try {
    const manifest = chrome.runtime.getManifest?.();
    const perms = Array.isArray(manifest?.permissions) ? manifest.permissions : [];
    return perms.includes('nativeMessaging') && typeof chrome.runtime?.connectNative === 'function';
  } catch {
    return false;
  }
}

function getNativeHostStatus() {
  return {
    enabled: isNativeMessagingEnabled(),
    connected: nativeConnection !== null,
    appOnline: Boolean(nativeConnection?.ready),
  };
}

// Bloqueo local fail-closed: primero se impide toda renovación y luego se retiran
// la identidad y las claves. La sesión temporal sigue solo en chrome.storage.session.
async function wipeProfileBinding() {
  try { await setProfileLocked(true); } catch { /* el bloqueo en sesión también se aplica */ }
  try { await clearProfileKeys(); } catch { /* sin claves utilizables si el almacén falla */ }
}

// Las acciones de content_algora no dependen de Native Messaging. Las del host
// solo valen mientras siga vigente la misma confirmación de disponibilidad.
function staleNativeBridge(bridge) {
  return bridge !== undefined && nativeConnection?.ready !== bridge;
}

function scheduleNativeReconnect() {
  if (!isNativeMessagingEnabled() || nativeReconnectTimer !== null) return;
  if (nativeReconnectAttempts >= NATIVE_MAX_RECONNECT_ATTEMPTS) return;
  const delay = NATIVE_RECONNECT_BACKOFFS_MS[
    Math.min(nativeReconnectAttempts, NATIVE_RECONNECT_BACKOFFS_MS.length - 1)
  ];
  nativeReconnectAttempts += 1;
  nativeReconnectTimer = setTimeout(() => {
    nativeReconnectTimer = null;
    ensureNativePort();
  }, delay);
}

async function handleNativeHostMessage(connection, raw) {
  if (nativeConnection !== connection) return;
  const checked = validateNativeHostMessage(raw);
  const config = resolveRuntimeConfig();
  if (!checked.ok || !config.ok) {
    connection.ready = null;
    if (raw?.type === 'HELLO_ACK') connection.authorized = false;
    return { ok: false, error: checked.reason ?? config.reason };
  }

  const msg = checked.value;
  const expectedBridgePort = Number(new URL(config.bridgeOrigin).port);
  switch (msg.type) {
    case 'HELLO_ACK':
    case 'BRIDGE_READY': {
      // HELLO autoriza este puerto nativo incluso si la aplicación arranca después.
      const previous = connection.ready;
      connection.ready = null;
      if (msg.type === 'HELLO_ACK') {
        connection.authorized = msg.requestId === connection.requestId && msg.extensionAuthorized
          && (!msg.appOnline || msg.bridgePort === expectedBridgePort);
        if (!msg.appOnline) return;
      }
      if (!connection.authorized) return;
      if (msg.bridgePort !== expectedBridgePort) {
        return { ok: false, error: 'BRIDGE_PORT_MISMATCH' };
      }
      // Una notificación repetida no invalida el trabajo en curso. Tras perder
      // disponibilidad, ni siquiera el mismo Port puede reutilizar la generación.
      const bridge = previous ?? { bridgePort: msg.bridgePort };
      connection.ready = bridge;
      nativeReconnectAttempts = 0;
      if (await ensureTrustedContexts() && !staleNativeBridge(bridge)) {
        await tryAutoPair(config, bridge);
      }
      return;
    }
    case 'WAKE_PENDING': {
      const bridge = connection.ready;
      if (!bridge || bridge.bridgePort !== expectedBridgePort) return;
      if (!(await ensureTrustedContexts()) || staleNativeBridge(bridge)) return;
      return handleAlgoraWake(config, bridge);
    }
    case 'SESSION_REVOKED': {
      if (!(await ensureTrustedContexts())) {
        return { ok: false, error: 'STORAGE_ACCESS_LEVEL_UNAVAILABLE' };
      }
      await withKeyLock(PAIRING_KEY, async () => {
        await clearSessionStateUnlocked({ preserveManualUnlink: true });
        if (msg.reason === 'manual_revoke' || msg.reason === 'extension_unlink') {
          await chrome.storage.session.set({ [MANUAL_UNLINK_KEY]: true });
          await wipeProfileBinding();
        }
      });
      return { ok: true, type: 'SESSION_REVOKED', reason: msg.reason };
    }
    case 'SESSION_EXPIRED': {
      if (!(await ensureTrustedContexts())) {
        return { ok: false, error: 'STORAGE_ACCESS_LEVEL_UNAVAILABLE' };
      }
      await withKeyLock(PAIRING_KEY, async () => {
        await clearSessionStateUnlocked({ preserveManualUnlink: true });
      });
      return { ok: true, type: 'SESSION_EXPIRED' };
    }
    case 'ERROR': {
      connection.ready = null;
      if (msg.code !== 'app_offline') connection.authorized = false;
      return { ok: false, error: msg.code };
    }
    case 'PONG':
      return { ok: true, type: 'PONG' };
    default:
      return { ok: false, error: 'UNKNOWN_NATIVE_TYPE' };
  }
}

function ensureNativePort() {
  if (!isNativeMessagingEnabled()) return null;
  if (nativeConnection) return nativeConnection.port;
  let port;
  try {
    port = chrome.runtime.connectNative(NATIVE_HOST_NAME);
  } catch {
    scheduleNativeReconnect();
    return null;
  }
  const connection = { port, requestId: null, authorized: false, ready: null };
  nativeConnection = connection;
  if (port.onMessage?.addListener) {
    port.onMessage.addListener((raw) => {
      void handleNativeHostMessage(connection, raw);
    });
  }
  if (port.onDisconnect?.addListener) {
    port.onDisconnect.addListener(() => {
      if (nativeConnection !== connection) return;
      nativeConnection = null;
      scheduleNativeReconnect();
    });
  }
  try {
    const extId = chrome.runtime?.id;
    if (typeof extId === 'string' && /^[a-p]{32}$/.test(extId)) {
      connection.requestId = typeof crypto?.randomUUID === 'function'
        ? crypto.randomUUID()
        : `hello-${Date.now()}`;
      port.postMessage({
        type: 'HELLO',
        protocolVersion: NATIVE_PROTOCOL_VERSION,
        requestId: connection.requestId,
        extensionId: extId,
      });
    }
  } catch {
    if (nativeConnection === connection) nativeConnection = null;
    try {
      port.disconnect?.();
    } catch {
      // Best effort cleanup.
    }
    scheduleNativeReconnect();
    return null;
  }
  return port;
}

// Fail-closed desde el arranque y ante instalación/inicio del navegador.
void ensureTrustedContexts();
void ensureNativePort();
chrome.runtime.onInstalled.addListener(() => {
  storageAccessReady = false;
  storageAccessPromise = null;
  nativeReconnectAttempts = 0;
  void ensureTrustedContexts();
  void ensureNativePort();
});
chrome.runtime.onStartup.addListener(() => {
  storageAccessReady = false;
  storageAccessPromise = null;
  nativeReconnectAttempts = 0;
  void ensureTrustedContexts();
  void ensureNativePort();
});
const recentlyRemovedTabs = new Map();
const activeAutoJobsInMemory = new Set();

function markTabRecentlyRemoved(tabId) {
  const now = Date.now();
  recentlyRemovedTabs.set(tabId, now);
  for (const [id, ts] of recentlyRemovedTabs.entries()) {
    if (now - ts > 30_000) recentlyRemovedTabs.delete(id);
  }
}

function consumeRecentlyRemoved(tabId) {
  const ts = recentlyRemovedTabs.get(tabId);
  if (ts === undefined) return false;
  recentlyRemovedTabs.delete(tabId);
  return Date.now() - ts <= 30_000;
}

chrome.tabs.onRemoved.addListener((tabId) => {
  if (!isNonNegativeInt(tabId)) return;
  markTabRecentlyRemoved(tabId);
  resolveTabReadyWaiter(tabId, { closed: true });
  void (async () => {
    const ready = await ensureTrustedContexts();
    if (!ready) return;
    await handleManagedAutoTabRemoved(tabId);
    await withKeyLock(tabStorageKey(tabId), async () => {
      await chrome.storage.session.remove(tabStorageKey(tabId));
    });
  })();
});
// E-04: limpiar estado obsoleto al navegar fuera de send.php (sin añadir permiso "tabs"),
// preservando siempre CLAIMING y DELIVERED para no romper la correlación send.php -> submission.php (S8).
chrome.tabs?.onUpdated?.addListener?.((tabId, changeInfo) => {
  if (!isNonNegativeInt(tabId)) return;
  if (changeInfo?.status === 'loading') {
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
    return;
  }
  if (changeInfo?.status === 'complete') {
    void handleManagedTabLoadComplete(tabId);
  }
});

async function handleManagedTabLoadComplete(tabId) {
  const ready = await ensureTrustedContexts();
  if (!ready) return;
  const job = await readAutoJob();
  if (
    !job ||
    job.tabId !== tabId ||
    !(POST_AUTH_AUTO_JOB_PHASES.has(job.phase) || job.phase === 'BG_TAB_OPENING')
  ) {
    return;
  }
  const initialTabState = await readTabState(tabId);
  if (initialTabState?.state === 'SUBMISSION_CANDIDATE' && initialTabState.intentId === job.intentId) {
    return;
  }
  // RES-04: gracia progresiva acotada (6 intentos: 0, 150, 450, 950, 1700, 2700 ms; techo < 3 s)
  // para tolerar equipos saturados / document_idle tardío conservando cierre fail-closed.
  const MANAGED_TAB_PING_RETRY_DELAYS_MS = [150, 300, 500, 750, 1000];
  for (let attempt = 0; attempt <= MANAGED_TAB_PING_RETRY_DELAYS_MS.length; attempt += 1) {
    const curJob = await readAutoJob();
    if (!curJob || curJob.intentId !== job.intentId || curJob.tabId !== tabId || curJob.phase !== job.phase) {
      return;
    }
    const curTabState = await readTabState(tabId);
    if (curTabState?.state === 'SUBMISSION_CANDIDATE' && curTabState.intentId === job.intentId) {
      return;
    }
    try {
      const ping = await chrome.tabs.sendMessage(tabId, { type: 'PING_DOCUMENT' }, { frameId: 0 });
      if (ping?.ok === true && ping?.alive === true) {
        return;
      }
    } catch {
      // Puede estar esperando document_idle o haber redirigido fuera del juez.
    }
    if (attempt < MANAGED_TAB_PING_RETRY_DELAYS_MS.length) {
      await new Promise((r) => setTimeout(r, MANAGED_TAB_PING_RETRY_DELAYS_MS[attempt]));
    }
  }
  const latestState = await readTabState(tabId);
  if (latestState?.state === 'SUBMISSION_CANDIDATE' && latestState.intentId === job.intentId) {
    return;
  }
  const wasPostAuth = POST_AUTH_AUTO_JOB_PHASES.has(job.phase);
  const terminalPhase = wasPostAuth ? 'AUTO_SUBMIT_UNCERTAIN' : 'INTERVENTION_REQUIRED';
  const claimedToClose = await withKeyLock(AUTO_JOB_KEY, async () => {
    const cur = await readAutoJob();
    if (!cur || cur.intentId !== job.intentId || cur.tabId !== tabId) return null;
    if (cur.phase !== job.phase) return null;
    await writeAutoJob({ ...cur, phase: terminalPhase, tabId: null, updatedAt: new Date().toISOString() });
    return cur;
  });
  if (!claimedToClose) return;
  closeManagedTabQuietly(tabId);
  const cfg = resolveRuntimeConfig();
  if (!cfg.ok) return;
  const pairNow = await readMatchingPairing(cfg);
  if (!pairNow.ok || !pairNow.pairing || pairNow.pairing.pairEpoch !== claimedToClose.pairEpoch) return;
  await reportAutoProgressWithRetry({
    config: cfg,
    pairing: pairNow.pairing,
    intentId: claimedToClose.intentId,
    version: claimedToClose.version,
    phase: terminalPhase,
    eventSuffix: wasPostAuth ? 'unexpected-redirect-post-auth' : 'unexpected-redirect-pre-auth',
    errorCode: wasPostAuth ? 'UNEXPECTED_REDIRECT_AFTER_AUTH' : 'UNEXPECTED_REDIRECT_PRE_AUTH',
    errorMessage: wasPostAuth
      ? 'La pestaña del juez redirigió a una página inesperada tras autorizar el envío. Comprueba tu historial antes de volver a enviar.'
      : 'La pestaña del juez redirigió a una página inesperada antes de enviar. No se realizó ningún envío.',
  }).catch(() => {});
}

async function readAutoJob() {
  const data = await chrome.storage.session.get(AUTO_JOB_KEY);
  const job = data[AUTO_JOB_KEY];
  return isPlainObject(job) ? job : null;
}

async function writeAutoJob(value) {
  await chrome.storage.session.set({ [AUTO_JOB_KEY]: value });
}

function buildAutoEventId(intentId, suffix) {
  const base = `${intentId}:auto:${suffix}`;
  return base.replace(/[^A-Za-z0-9._:-]/g, '_').slice(0, 80);
}

function closeManagedTabQuietly(tabId) {
  if (!isNonNegativeInt(tabId) || typeof chrome.tabs?.remove !== 'function') return;
  void Promise.resolve(chrome.tabs.remove(tabId)).catch(() => {});
}

function resolveTabReadyWaiter(tabId, result) {
  const entry = pendingTabReadyWaiters.get(tabId);
  if (!entry) return;
  if (entry.timer !== null) clearTimeout(entry.timer);
  pendingTabReadyWaiters.delete(tabId);
  entry.resolve(result);
}

function notifyTabReadyWaiter(tabId, payload) {
  const entry = pendingTabReadyWaiters.get(tabId);
  if (!entry) return;
  if (payload.pageState === 'UNKNOWN_FORM') {
    if (!entry.lateMountArmed) {
      entry.lateMountArmed = true;
      entry.lastPayload = payload;
      if (entry.timer !== null) clearTimeout(entry.timer);
      entry.timer = setTimeout(() => {
        pendingTabReadyWaiters.delete(tabId);
        entry.resolve(entry.lastPayload || { pageState: 'UNKNOWN_FORM' });
      }, BG_TAB_LATE_MOUNT_WAIT_MS);
    }
    return;
  }
  resolveTabReadyWaiter(tabId, payload);
}

async function waitForTabReady(tabId, expectedProblemId) {
  const existing = await readTabState(tabId);
  const hasExistingUnknown =
    existing &&
    existing.problemId === expectedProblemId &&
    existing.pageState === 'UNKNOWN_FORM';
  if (
    existing &&
    existing.problemId === expectedProblemId &&
    existing.pageState &&
    existing.pageState !== 'UNKNOWN_FORM'
  ) {
    return {
      pageState: existing.pageState,
      documentId: existing.documentId,
      navigationEpoch: existing.navigationEpoch,
      detectedLanguage: existing.detectedLanguage ?? null,
    };
  }
  return new Promise((resolve) => {
    const prev = pendingTabReadyWaiters.get(tabId);
    if (prev) {
      if (prev.timer !== null) clearTimeout(prev.timer);
      pendingTabReadyWaiters.delete(tabId);
      prev.resolve({ superseded: true });
    }
    const initialUnknownPayload = hasExistingUnknown
      ? {
          pageState: 'UNKNOWN_FORM',
          documentId: existing.documentId,
          navigationEpoch: existing.navigationEpoch,
          detectedLanguage: existing.detectedLanguage ?? null,
        }
      : null;
    const entry = {
      resolve,
      lateMountArmed: Boolean(hasExistingUnknown),
      lastPayload: initialUnknownPayload,
      timer: null,
    };
    entry.timer = setTimeout(() => {
      pendingTabReadyWaiters.delete(tabId);
      resolve(entry.lastPayload || { timeout: true });
    }, hasExistingUnknown ? BG_TAB_LATE_MOUNT_WAIT_MS : BG_TAB_READY_TIMEOUT_MS);
    pendingTabReadyWaiters.set(tabId, entry);
  });
}

async function clearSessionStateUnlocked({ preserveManualUnlink = true } = {}) {
  const all = await chrome.storage.session.get(null);
  const keepManualUnlink = preserveManualUnlink && all?.[MANUAL_UNLINK_KEY] === true;
  const tabIdsToClose = new Set();
  const existingJob = all?.[AUTO_JOB_KEY];
  if (isPlainObject(existingJob) && isNonNegativeInt(existingJob.tabId)) {
    tabIdsToClose.add(existingJob.tabId);
  }
  for (const [key, value] of Object.entries(all || {})) {
    if (
      key.startsWith('session:tab:') &&
      isPlainObject(value) &&
      value.managedAutoSubmit === true &&
      isNonNegativeInt(value.tabId)
    ) {
      tabIdsToClose.add(value.tabId);
    }
  }
  for (const tabId of tabIdsToClose) {
    closeManagedTabQuietly(tabId);
  }
  await chrome.storage.session.clear();
  if (keepManualUnlink) {
    await chrome.storage.session.set({ [MANUAL_UNLINK_KEY]: true });
  }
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
    if (response.status === 403 && (path === '/api/v1/judge-bridge/pair/auto' || path === '/api/v1/judge-bridge/pair/challenge')) {
      const bounded403 = await readBoundedText(response, maxResponseBytes).catch(
        () => ({ ok: false, error: 'BRIDGE_RESPONSE_LOST' }),
      );
      if (bounded403.ok) {
        try {
          const errData = JSON.parse(bounded403.text);
          if (errData?.code === 'desvinculada_manualmente') {
            return {
              ok: false,
              status: 403,
              error: 'desvinculada_manualmente',
              sessionInvalidated: false,
            };
          }
        } catch {
          // Cuerpo ilegible o no JSON: fallo cerrado.
        }
      }
      return {
        ok: false,
        status: 403,
        error: 'AUTO_PAIR_DENIED',
        sessionInvalidated: false,
      };
    }
    if (response.status === 403 && /\/observed$/.test(path)) {
      const bounded403 = await readBoundedText(response, maxResponseBytes).catch(
        () => ({ ok: false, error: 'BRIDGE_RESPONSE_LOST' }),
      );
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

  const bounded = await readBoundedText(response, maxResponseBytes).catch(
    () => ({ ok: false, error: 'BRIDGE_RESPONSE_LOST' }),
  );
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
    autoSubmitAuthorized: rawIntent.autoSubmitAuthorized === true,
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
    autoSubmit: Boolean(pairing?.autoSubmit),
    backgroundTab: Boolean(pairing?.backgroundTab),
    expiresAt: computeEffectiveExpiresAt(pairing),
    idleExpiresAt: pairing?.idleExpiresAt ?? null,
    pendingIntent: pending,
    activeTab: buildPublicTabSummary(tabState),
    nativeHost: getNativeHostStatus(),
  };
}

async function handlePair(config, msg) {
  return withKeyLock(PAIRING_KEY, async () => {
    if (!(await ensureTrustedContexts())) {
      return { ok: false, error: 'STORAGE_ACCESS_LEVEL_UNAVAILABLE' };
    }
    // El alta manual es el único camino que crea identidad: sin código no hay perfil.
    let profile = null;
    let profilePublicKey = null;
    let profileSignature = null;
    try {
      profile = await loadProfile();
      if (!profile.profileId) {
        profile = await createProfile();
      }
      const bridgePort = Number(new URL(config.bridgeOrigin).port);
      profilePublicKey = await exportPublicKey(profile.publicKey);
      profileSignature = await signProfileMessage(profile.privateKey, [
        'algora-profile-v1', 'enroll', chrome.runtime.id, String(bridgePort),
        profile.profileId, msg.pairingCode, profilePublicKey,
      ].join('\n'));
    } catch {
      return { ok: false, error: 'PROFILE_UNAVAILABLE' };
    }
    const result = await callBridge({
      bridgeOrigin: config.bridgeOrigin,
      path: '/api/v1/judge-bridge/pair/complete',
      body: {
        code: msg.pairingCode,
        profileId: profile.profileId,
        publicKey: profilePublicKey,
        signature: profileSignature,
      },
    });
    if (!result.ok) {
      if (result.sessionInvalidated) {
        await clearSessionStateUnlocked();
      }
      return { ok: false, status: result.status, error: result.error };
    }

    const { token, pairEpoch, expiresAt, idleExpiresAt, verdictObserve, autoSubmit, backgroundTab, profileBound } =
      result.data || {};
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
    const boundToProfile = profileBound === true;

    // Limpiar cualquier correlación previa (session:tab:*, session:pending, session:pairing) antes de guardar.
    await clearSessionStateUnlocked({ preserveManualUnlink: false });

    const normalizedIdle = hasIdle
      ? new Date(Math.min(absMs, idleMs)).toISOString()
      : undefined;
    const pairing = {
      bearerToken: token,
      pairEpoch,
      bridgeOrigin: config.bridgeOrigin,
      verdictObserve: verdictObserve === true,
      autoSubmit: autoSubmit === true,
      backgroundTab: backgroundTab === true,
      profileBound: boundToProfile,
      expiresAt,
      ...(normalizedIdle ? { idleExpiresAt: normalizedIdle } : {}),
      pairedAt: new Date().toISOString(),
    };
    await chrome.storage.session.set({ [PAIRING_KEY]: pairing });
    if (boundToProfile) {
      // Solo una vinculación confirmada por el servidor levanta el bloqueo local.
      try { await setProfileLocked(false); } catch { /* la sesión manual sigue siendo válida */ }
    }

    return {
      ok: true,
      bridgeOrigin: config.bridgeOrigin,
      paired: true,
      pairEpoch,
      verdictObserve: verdictObserve === true,
      autoSubmit: autoSubmit === true,
      backgroundTab: backgroundTab === true,
      expiresAt: computeEffectiveExpiresAt(pairing),
      idleExpiresAt: normalizedIdle ?? null,
    };
  });
}

async function handleUnlink(config) {
  return withKeyLock(PAIRING_KEY, async () => {
    const { pairing } = await readMatchingPairingUnlocked(config);
    // Primero el bloqueo local persistente y la retirada de claves: aunque el
    // servidor esté detenido, esta instancia ya no puede renovar nunca.
    await wipeProfileBinding();
    if (!pairing) {
      await clearSessionStateUnlocked({ preserveManualUnlink: false });
      await chrome.storage.session.set({ [MANUAL_UNLINK_KEY]: true });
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
    await clearSessionStateUnlocked({ preserveManualUnlink: false });
    await chrome.storage.session.set({ [MANUAL_UNLINK_KEY]: true });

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

async function reportAutoProgress({
  config,
  pairing,
  intentId,
  version,
  phase,
  eventSuffix,
  errorCode = null,
  errorMessage = null,
}) {
  const res = await callBridge({
    bridgeOrigin: config.bridgeOrigin,
    path: `/api/v1/judge-bridge/intents/${encodeURIComponent(intentId)}/progress`,
    body: {
      nonce: generateNonce(),
      eventId: buildAutoEventId(intentId, eventSuffix),
      version,
      phase,
      errorCode,
      errorMessage,
    },
    bearerToken: pairing.bearerToken,
  });
  if (res.sessionInvalidated) {
    await clearSessionState(pairing.bearerToken);
  }
  const nextVersion =
    res.ok && typeof res.data?.version === 'number' ? res.data.version : version;
  return { ...res, version: nextVersion };
}

async function reportAutoProgressWithRetry(report) {
  const first = await reportAutoProgress(report);
  if (first.ok && first.data?.applied !== true && first.data?.duplicateEvent !== true
      && first.data?.state === 'CLAIMED' && first.version > report.version) {
    return reportAutoProgress({ ...report, version: first.version });
  }
  return first;
}

async function handleManagedAutoTabRemoved(tabId) {
  const transition = await withKeyLock(AUTO_JOB_KEY, async () => {
    const job = await readAutoJob();
    if (!job || job.tabId !== tabId) return null;
    if (POST_AUTH_AUTO_JOB_PHASES.has(job.phase)) {
      await writeAutoJob({
        ...job,
        phase: 'AUTO_SUBMIT_UNCERTAIN',
        tabId: null,
        updatedAt: new Date().toISOString(),
      });
      return { kind: 'UNCERTAIN', job };
    }
    if (PRE_AUTH_AUTO_JOB_PHASES.has(job.phase)) {
      await writeAutoJob({
        ...job,
        phase: 'INTERVENTION_REQUIRED',
        tabId: null,
        updatedAt: new Date().toISOString(),
      });
      return { kind: 'INTERVENTION', job };
    }
    if (job.phase === 'SUBMISSION_PAGE') {
      await writeAutoJob({
        ...job,
        phase: 'COMPLETED',
        tabId: null,
        updatedAt: new Date().toISOString(),
      });
    }
    return null;
  });
  if (!transition) return;

  const config = resolveRuntimeConfig();
  if (!config.ok) return;
  const pairCheck = await readMatchingPairing(config);
  if (!pairCheck.ok || !pairCheck.pairing || pairCheck.pairing.pairEpoch !== transition.job.pairEpoch) {
    return;
  }
  const reportWithVersionRetry = (phase, eventSuffix, errorCode, errorMessage) =>
    reportAutoProgressWithRetry({
      config,
      pairing: pairCheck.pairing,
      intentId: transition.job.intentId,
      version: transition.job.version,
      phase,
      eventSuffix,
      errorCode,
      errorMessage,
    });

  if (transition.kind === 'UNCERTAIN') {
    await reportWithVersionRetry(
      'AUTO_SUBMIT_UNCERTAIN',
      'tab-closed-post-auth',
      'BG_TAB_CLOSED_AFTER_AUTH',
      'La pestaña secundaria se cerró tras autorizar el envío. Comprueba tu historial en ¡Acepta el reto! antes de volver a enviar.',
    );
  } else if (transition.kind === 'INTERVENTION') {
    await reportWithVersionRetry(
      'INTERVENTION_REQUIRED',
      'tab-closed-pre-auth',
      'BG_TAB_CLOSED',
      'La pestaña secundaria del juez se cerró antes de completar la verificación. No se realizó ningún envío.',
    );
  }
}

function interventionMessageForPageState(reason) {
  switch (reason) {
    case 'LOGIN_REQUIRED':
      return 'Inicia sesión manualmente en ¡Acepta el reto! en tu navegador y vuelve a intentarlo desde Algora.';
    case 'CHALLENGE_DETECTED':
      return 'El juez muestra una verificación anti-bot o CAPTCHA. Completa el envío manualmente en ¡Acepta el reto!.';
    case 'UNKNOWN_FORM':
      return 'No se reconoció de forma inequívoca el formulario oficial de envío. Usa el flujo manual en Algora.';
    case 'FILE_INPUT_OCCUPIED':
      return 'El formulario ya tiene un archivo adjunto; el envío automático se canceló por seguridad.';
    case 'BG_TAB_TIMEOUT':
      return 'La pestaña secundaria del juez tardó demasiado en responder. No se realizó ningún envío.';
    case 'BG_TAB_CLOSED':
      return 'La pestaña secundaria del juez se cerró antes de completar la verificación. No se realizó ningún envío.';
    case 'AMBIGUOUS_SUBMIT_CONTROL':
      return 'Se detectaron varios botones de envío en el formulario del juez; el envío automático se canceló por seguridad.';
    case 'SUBMIT_CONTROL_NOT_FOUND':
      return 'No se encontró un botón de envío inequívoco en el formulario del juez; usa el flujo manual en Algora.';
    default:
      return 'No se pudo verificar de forma segura el formulario del juez. No se realizó ningún envío.';
  }
}

async function tryAutoPair(config, bridge) {
  return withKeyLock(PAIRING_KEY, async () => {
    if (!(await ensureTrustedContexts())) {
      return { ok: false, paired: false, autoPaired: false, error: 'STORAGE_ACCESS_LEVEL_UNAVAILABLE', pairing: null };
    }
    let profile = null;
    try {
      profile = await loadProfile();
    } catch {
      return { ok: false, paired: false, autoPaired: false, error: 'PROFILE_UNAVAILABLE', pairing: null };
    }
    const flagData = await chrome.storage.session.get(MANUAL_UNLINK_KEY);
    if (profile.locked || flagData?.[MANUAL_UNLINK_KEY] === true) {
      if (!profile.locked) {
        try { await setProfileLocked(true); } catch { /* ya hay bloqueo en sesión */ }
      }
      try { await chrome.storage.session.set({ [MANUAL_UNLINK_KEY]: true }); } catch { /* el bloqueo local manda */ }
      return { ok: false, paired: false, autoPaired: false, error: 'MANUALLY_UNLINKED', pairing: null };
    }
    const existing = await readMatchingPairingUnlocked(config);
    if (existing.ok && existing.pairing) {
      if (bridge === undefined) {
        return { ok: true, paired: true, autoPaired: false, pairing: existing.pairing };
      }
      // Canal nativo vivo tras un reinicio: comprobar la sesión antes de rotar
      // claves. Solo una invalidación clara autoriza la renovación.
      if (staleNativeBridge(bridge)) return { ok: false, error: 'STALE_NATIVE_CONNECTION' };
      const check = await callBridge({
        bridgeOrigin: config.bridgeOrigin,
        path: '/api/v1/judge-bridge/session/check',
        body: { nonce: generateNonce() },
        bearerToken: existing.pairing.bearerToken,
      });
      if (staleNativeBridge(bridge)) return { ok: false, error: 'STALE_NATIVE_CONNECTION' };
      if (check.ok) {
        return { ok: true, paired: true, autoPaired: false, pairing: existing.pairing };
      }
      if (!check.sessionInvalidated) {
        return { ok: false, paired: false, autoPaired: false, status: check.status, error: check.error, pairing: null };
      }
      await clearSessionStateUnlocked({ preserveManualUnlink: false });
    }

    if (!profile.profileId || !profile.privateKey) {
      return { ok: false, paired: false, autoPaired: false, error: 'PROFILE_REQUIRED', pairing: null };
    }
    if (staleNativeBridge(bridge)) return { ok: false, error: 'STALE_NATIVE_CONNECTION' };
    const bridgePort = Number(new URL(config.bridgeOrigin).port);
    const challengeResult = await callBridge({
      bridgeOrigin: config.bridgeOrigin,
      path: '/api/v1/judge-bridge/pair/challenge',
      body: { profileId: profile.profileId },
    });
    if (staleNativeBridge(bridge)) return { ok: false, error: 'STALE_NATIVE_CONNECTION' };
    if (!challengeResult.ok) {
      if (challengeResult.error === 'desvinculada_manualmente') {
        await chrome.storage.session.set({ [MANUAL_UNLINK_KEY]: true });
        await wipeProfileBinding();
      } else if (challengeResult.status === 401) {
        await wipeProfileBinding();
      }
      return { ok: false, paired: false, autoPaired: false, status: challengeResult.status, error: challengeResult.error, pairing: null };
    }
    const challenge = challengeResult.data?.challenge;
    if (typeof challenge !== 'string' || !/^[A-Za-z0-9_-]{43}$/.test(challenge)) {
      return { ok: false, paired: false, autoPaired: false, error: 'INVALID_PROFILE_CHALLENGE', pairing: null };
    }

    let rotation;
    try {
      rotation = await rotateProfile(profile);
    } catch {
      return { ok: false, paired: false, autoPaired: false, error: 'PROFILE_UNAVAILABLE', pairing: null };
    }
    let newPublicKey;
    let signature;
    try {
      newPublicKey = await exportPublicKey(rotation.newPublicKey);
      signature = await signProfileMessage(profile.privateKey, [
        'algora-profile-v1', 'renew', chrome.runtime.id, String(bridgePort),
        profile.profileId, challenge, newPublicKey,
      ].join('\n'));
    } catch {
      try { await clearPendingProfile(); } catch { /* la vigente sigue intacta */ }
      return { ok: false, paired: false, autoPaired: false, error: 'PROFILE_UNAVAILABLE', pairing: null };
    }
    const result = await callBridge({
      bridgeOrigin: config.bridgeOrigin,
      path: '/api/v1/judge-bridge/pair/auto',
      body: {
        profileId: profile.profileId,
        nonce: challenge,
        publicKey: newPublicKey,
        signature,
      },
    });
    if (result.ok && result.data?.profileBound === true) {
      try { await confirmProfileRotation(profile.profileId); } catch { /* pendiente: aún puede probar */ }
    }
    if (staleNativeBridge(bridge)) return { ok: false, error: 'STALE_NATIVE_CONNECTION' };
    if (!result.ok) {
      if (result.error === 'desvinculada_manualmente') {
        await chrome.storage.session.set({ [MANUAL_UNLINK_KEY]: true });
        await wipeProfileBinding();
      } else if (result.status === 401) {
        // Prueba rechazada: la clave registrada ya no corresponde a esta
        // instancia. Solo un alta manual puede revincular.
        await wipeProfileBinding();
      } else {
        // 409 (sesión activa), 429 o fallo transitorio: el servidor no rotó
        // la clave registrada. La vigente nunca se sobrescribió; solo se
        // descarta la candidata pendiente para poder reintentar.
        try { await clearPendingProfile(); } catch { /* la vigente sigue intacta */ }
      }
      return { ok: false, paired: false, autoPaired: false, status: result.status, error: result.error, pairing: null };
    }
    if (result.data?.profileBound !== true) {
      await wipeProfileBinding();
      return { ok: false, paired: false, autoPaired: false, error: 'PROFILE_NOT_BOUND', pairing: null };
    }

    const { token, pairEpoch, expiresAt, idleExpiresAt, verdictObserve, autoSubmit, backgroundTab } =
      result.data || {};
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
      await wipeProfileBinding();
      return { ok: false, paired: false, autoPaired: false, error: 'INVALID_PAIR_PAYLOAD', pairing: null };
    }

    await clearSessionStateUnlocked({ preserveManualUnlink: false });
    if (staleNativeBridge(bridge)) return { ok: false, error: 'STALE_NATIVE_CONNECTION' };
    const normalizedIdle = hasIdle
      ? new Date(Math.min(absMs, idleMs)).toISOString()
      : undefined;
    const pairing = {
      bearerToken: token,
      pairEpoch,
      bridgeOrigin: config.bridgeOrigin,
      verdictObserve: verdictObserve === true,
      autoSubmit: autoSubmit === true,
      backgroundTab: backgroundTab === true,
      profileBound: true,
      expiresAt,
      ...(normalizedIdle ? { idleExpiresAt: normalizedIdle } : {}),
      pairedAt: new Date().toISOString(),
    };
    await chrome.storage.session.set({ [PAIRING_KEY]: pairing });
    return { ok: true, paired: true, autoPaired: true, pairing };
  });
}

async function handleAlgoraAutoPair(config) {
  const result = await tryAutoPair(config);
  return {
    ok: result.ok === true,
    paired: result.paired === true,
    autoPaired: result.autoPaired === true,
    ...(result.error ? { error: sanitizeErrorCode(result.error) } : {}),
    ...(result.status !== undefined ? { status: result.status } : {}),
  };
}

async function handleAlgoraWake(config, bridge) {
  let autoPaired = false;
  let pairCheck = await readMatchingPairing(config);
  if (!pairCheck.ok || !pairCheck.pairing) {
    const autoResult = await tryAutoPair(config, bridge);
    if (!autoResult.ok || !autoResult.pairing) {
      return { ok: true, ignored: true, reason: autoResult.error || pairCheck.error || 'NOT_PAIRED' };
    }
    autoPaired = autoResult.autoPaired === true;
    pairCheck = { ok: true, pairing: autoResult.pairing };
  }
  if (staleNativeBridge(bridge)) return { ok: false, error: 'STALE_NATIVE_CONNECTION' };
  const outcome = await handleAlgoraWakeWithPairing(config, pairCheck.pairing, bridge);
  return autoPaired && outcome && typeof outcome === 'object' ? { ...outcome, autoPaired: true } : outcome;
}

async function handleAlgoraWakeWithPairing(config, pairing, bridge) {
  if (pairing.autoSubmit !== true || pairing.backgroundTab !== true || pairing.verdictObserve !== true) {
    return { ok: true, ignored: true, reason: 'AUTO_SUBMIT_NOT_ENABLED' };
  }

  if (consecutiveEmptyWakes >= 3 && Date.now() - lastEmptyWakeMs < EMPTY_WAKE_COOLDOWN_MS) {
    return { ok: true, ignored: true, reason: 'WAKE_COOLDOWN' };
  }

  const pendingResult = await callBridge({
    bridgeOrigin: config.bridgeOrigin,
    path: '/api/v1/judge-bridge/pending',
    body: { nonce: generateNonce() },
    bearerToken: pairing.bearerToken,
  });
  if (staleNativeBridge(bridge)) return { ok: false, error: 'STALE_NATIVE_CONNECTION' };
  if (!pendingResult.ok) {
    if (pendingResult.sessionInvalidated) {
      await clearSessionState(pairing.bearerToken);
    }
    return { ok: false, status: pendingResult.status, error: pendingResult.error };
  }

  const summary = summarizePending(pendingResult.data);
  if (!summary || summary.autoSubmitAuthorized !== true) {
    consecutiveEmptyWakes += 1;
    lastEmptyWakeMs = Date.now();
    return { ok: true, ignored: true, reason: 'NO_AUTO_SUBMIT_INTENT' };
  }
  consecutiveEmptyWakes = 0;
  lastEmptyWakeMs = 0;

  // Adquirir bloqueo exclusivo de trabajo G2-A++ (deduplicación, TTL de estancamiento y revalidación de sesión).
  // Orden global de locks: AUTO_JOB_KEY -> PAIRING_KEY (sin ciclos).
  let staleJobToReport = null;
  const acquired = await withKeyLock(AUTO_JOB_KEY, async () => {
    const activePairCheck = await readMatchingPairing(config);
    if (
      !activePairCheck.ok ||
      !activePairCheck.pairing ||
      activePairCheck.pairing.bearerToken !== pairing.bearerToken ||
      activePairCheck.pairing.pairEpoch !== pairing.pairEpoch ||
      activePairCheck.pairing.autoSubmit !== true ||
      activePairCheck.pairing.backgroundTab !== true
    ) {
      return { ok: false, error: 'SESSION_CLEARED' };
    }
    const existing = await readAutoJob();
    if (staleNativeBridge(bridge)) return { ok: false, error: 'STALE_NATIVE_CONNECTION' };
    if (existing && existing.intentId === summary.intentId) {
      return { ok: false, deduplicated: true };
    }
    if (
      existing &&
      (PRE_AUTH_AUTO_JOB_PHASES.has(existing.phase) || POST_AUTH_AUTO_JOB_PHASES.has(existing.phase))
    ) {
      const updatedMs = typeof existing.updatedAt === 'string' ? Date.parse(existing.updatedAt) : NaN;
      const isStale = !Number.isFinite(updatedMs) || Date.now() - updatedMs > AUTO_JOB_STALE_TTL_MS;
      if (!isStale) {
        return { ok: false, error: 'AUTO_JOB_IN_PROGRESS' };
      }
      if (isNonNegativeInt(existing.tabId)) {
        closeManagedTabQuietly(existing.tabId);
      }
      staleJobToReport = existing;
    } else if (
      existing &&
      existing.phase !== 'SUBMISSION_PAGE' &&
      isNonNegativeInt(existing.tabId)
    ) {
      closeManagedTabQuietly(existing.tabId);
    }
    const nowIso = new Date().toISOString();
    await writeAutoJob({
      intentId: summary.intentId,
      pairEpoch: pairing.pairEpoch,
      problemId: summary.problemId,
      language: summary.language,
      tabId: null,
      phase: 'STARTING',
      version: summary.version,
      authorizedAt: null,
      startedAt: nowIso,
      updatedAt: nowIso,
    });
    return { ok: true };
  });
  if (staleJobToReport && staleJobToReport.pairEpoch === pairing.pairEpoch) {
    const wasPostAuth = POST_AUTH_AUTO_JOB_PHASES.has(staleJobToReport.phase);
    const phase = wasPostAuth ? 'AUTO_SUBMIT_UNCERTAIN' : 'INTERVENTION_REQUIRED';
    const errorCode = wasPostAuth ? 'AUTO_SUBMIT_STALE_TIMEOUT' : 'AUTO_JOB_STALE_TIMEOUT';
    const errorMessage = wasPostAuth
      ? 'No se recibió confirmación del juez tras autorizar el envío. Comprueba tu historial antes de reintentar.'
      : 'La operación anterior se interrumpió antes de enviar. No se realizó ningún envío.';
    await reportAutoProgressWithRetry({
      config,
      pairing,
      intentId: staleJobToReport.intentId,
      version: staleJobToReport.version,
      phase,
      eventSuffix: 'stale-job-timeout',
      errorCode,
      errorMessage,
    }).catch(() => {});
  }
  if (!acquired.ok) {
    if (acquired.deduplicated) {
      return { ok: true, deduplicated: true, intentId: summary.intentId };
    }
    return { ok: false, error: acquired.error };
  }

  activeAutoJobsInMemory.add(summary.intentId);
  try {
  const markJobTerminal = async (phase) => {
    await withKeyLock(AUTO_JOB_KEY, async () => {
      const cur = await readAutoJob();
      if (cur && cur.intentId === summary.intentId && cur.pairEpoch === pairing.pairEpoch) {
        await writeAutoJob({
          ...cur,
          phase,
          tabId: null,
          updatedAt: new Date().toISOString(),
        });
      }
    });
  };

  let openedTabId = null;
  const abortPreAuth = async (version, reason, { report = true } = {}) => {
    if (openedTabId !== null) {
      closeManagedTabQuietly(openedTabId);
      openedTabId = null;
    }
    await markJobTerminal('INTERVENTION_REQUIRED');
    if (report && typeof version === 'number') {
      await reportAutoProgress({
        config,
        pairing,
        intentId: summary.intentId,
        version,
        phase: 'INTERVENTION_REQUIRED',
        eventSuffix: `abort-${reason}`,
        errorCode: sanitizeErrorCode(reason),
        errorMessage: interventionMessageForPageState(reason),
      });
    }
    return { ok: false, error: sanitizeErrorCode(reason) };
  };

  // Reclamar el intento una sola vez; el código fuente permanece solo en RAM transitoria.
  if (staleNativeBridge(bridge)) return abortPreAuth(null, 'STALE_NATIVE_CONNECTION', { report: false });
  const claimResult = await callBridge({
    bridgeOrigin: config.bridgeOrigin,
    path: `/api/v1/judge-bridge/intents/${encodeURIComponent(summary.intentId)}/claim`,
    body: { nonce: generateNonce(), version: summary.version },
    bearerToken: pairing.bearerToken,
    maxResponseBytes: MAX_CLAIM_RESPONSE_BYTES,
  });
  if (staleNativeBridge(bridge)) return abortPreAuth(null, 'STALE_NATIVE_CONNECTION', { report: false });
  if (!claimResult.ok) {
    await markJobTerminal('CLAIM_FAILED');
    if (claimResult.sessionInvalidated) {
      await clearSessionState(pairing.bearerToken);
    }
    return { ok: false, status: claimResult.status, error: claimResult.error };
  }

  const claimed = claimResult.data;
  const claimedProblemId = normalizeCanonicalProblemId(claimed?.problemId);
  const validClaim =
    isPlainObject(claimed) &&
    claimed.id === summary.intentId &&
    claimed.autoSubmitAuthorized === true &&
    isNonNegativeInt(claimed.pairEpoch) &&
    claimed.pairEpoch === pairing.pairEpoch &&
    typeof claimed.version === 'number' &&
    Number.isSafeInteger(claimed.version) &&
    claimed.version >= 1 &&
    claimedProblemId === summary.problemId &&
    isValidLanguage(claimed.language) &&
    claimed.language === summary.language &&
    isValidSourceCode(claimed.code) &&
    isNonNegativeInt(claimed.codeBytes) &&
    utf8ByteLength(claimed.code) === claimed.codeBytes &&
    isValidSha256Hex(claimed.codeSha256);

  if (!validClaim) {
    return abortPreAuth(claimed?.version ?? null, 'INVALID_CLAIMED_INTENT', { report: false });
  }
  const computedDigest = await sha256Hex(claimed.code);
  if (computedDigest !== claimed.codeSha256) {
    return abortPreAuth(claimed.version, 'DIGEST_MISMATCH');
  }

  let currentVersion = claimed.version;
  await removePendingIfMatching(claimed.id);

  // Revalidar sesión antes de abrir la pestaña secundaria.
  const recheckPair1 = await readMatchingPairing(config);
  if (
    !recheckPair1.ok ||
    !recheckPair1.pairing ||
    recheckPair1.pairing.bearerToken !== pairing.bearerToken ||
    recheckPair1.pairing.pairEpoch !== pairing.pairEpoch ||
    recheckPair1.pairing.autoSubmit !== true ||
    recheckPair1.pairing.backgroundTab !== true
  ) {
    await markJobTerminal('SESSION_CLEARED');
    return { ok: false, error: 'SESSION_CLEARED' };
  }
  await withKeyLock(PAIRING_KEY, () => touchPairingIdleUnlocked(pairing));

  const judgeOrigin = config.allowedJudgeOrigin ?? JUDGE_PROD_ORIGIN;
  const sendUrl = `${judgeOrigin}/problem/send.php?id=${encodeURIComponent(claimedProblemId)}`;
  if (!parseJudgeSendUrl(sendUrl, config.allowedJudgeOrigin).ok) {
    return abortPreAuth(currentVersion, 'INVALID_SEND_URL');
  }

  let createdTab;
  try {
    if (staleNativeBridge(bridge)) return abortPreAuth(null, 'STALE_NATIVE_CONNECTION', { report: false });
    createdTab = await chrome.tabs.create({ url: sendUrl, active: false });
  } catch {
    return abortPreAuth(currentVersion, 'BG_TAB_CREATE_FAILED');
  }
  if (!isNonNegativeInt(createdTab?.id)) {
    return abortPreAuth(currentVersion, 'BG_TAB_CREATE_FAILED');
  }
  openedTabId = createdTab.id;
  if (consumeRecentlyRemoved(openedTabId)) {
    openedTabId = null;
    return abortPreAuth(currentVersion, 'BG_TAB_CLOSED', { report: true });
  }

  await withKeyLock(AUTO_JOB_KEY, async () => {
    const cur = await readAutoJob();
    if (cur && cur.intentId === claimed.id) {
      await writeAutoJob({
        ...cur,
        tabId: openedTabId,
        phase: 'BG_TAB_OPENING',
        version: currentVersion,
        updatedAt: new Date().toISOString(),
      });
    }
  });

  const openProg = await reportAutoProgress({
    config,
    pairing,
    intentId: claimed.id,
    version: currentVersion,
    phase: 'BG_TAB_OPENING',
    eventSuffix: 'bg-tab-opening',
  });
  if (openProg.sessionInvalidated) {
    closeManagedTabQuietly(openedTabId);
    return { ok: false, error: 'SESSION_CLEARED' };
  }
  currentVersion = openProg.version;

  // P2-1 y P3-4: persistir currentVersion antes de waitForTabReady y comprobar si la pestaña ya se cerró.
  const tabStillOpen = await withKeyLock(AUTO_JOB_KEY, async () => {
    const cur = await readAutoJob();
    if (!cur || cur.intentId !== claimed.id || cur.tabId !== openedTabId) {
      return false;
    }
    await writeAutoJob({
      ...cur,
      version: currentVersion,
      updatedAt: new Date().toISOString(),
    });
    return true;
  });
  if (!tabStillOpen) {
    return abortPreAuth(currentVersion, 'BG_TAB_CLOSED', { report: false });
  }

  // Esperar a que el content script en la pestaña secundaria clasifique el formulario.
  const readyState = await waitForTabReady(openedTabId, claimedProblemId);
  if (readyState.closed) {
    return abortPreAuth(currentVersion, 'BG_TAB_CLOSED', { report: false });
  }
  if (readyState.timeout || readyState.superseded) {
    return abortPreAuth(currentVersion, 'BG_TAB_TIMEOUT');
  }
  if (readyState.pageState !== 'FORM_READY') {
    return abortPreAuth(currentVersion, readyState.pageState || 'UNKNOWN_FORM');
  }

  const expectedDocumentId = readyState.documentId;
  const expectedNavEpoch = readyState.navigationEpoch;
  if (typeof expectedDocumentId !== 'string' || expectedDocumentId.length === 0) {
    return abortPreAuth(currentVersion, 'MISSING_DOCUMENT_ID');
  }

  const formProg = await reportAutoProgress({
    config,
    pairing,
    intentId: claimed.id,
    version: currentVersion,
    phase: 'FORM_RECOGNIZED',
    eventSuffix: 'form-recognized',
  });
  if (formProg.sessionInvalidated) {
    closeManagedTabQuietly(openedTabId);
    return { ok: false, error: 'SESSION_CLEARED' };
  }
  currentVersion = formProg.version;

  await withKeyLock(AUTO_JOB_KEY, async () => {
    const cur = await readAutoJob();
    if (cur && cur.intentId === claimed.id) {
      await writeAutoJob({
        ...cur,
        phase: 'FORM_RECOGNIZED',
        version: currentVersion,
        updatedAt: new Date().toISOString(),
      });
    }
  });

  // Persistir correlación DELIVERED antes de rellenar la pestaña (invariante S8).
  const deliveredCorrelation = {
    pairEpoch: pairing.pairEpoch,
    intentId: claimed.id,
    intentVersion: currentVersion,
    tabId: openedTabId,
    documentId: expectedDocumentId,
    navigationEpoch: expectedNavEpoch,
    problemId: claimedProblemId,
    expectedLanguage: claimed.language,
    pageState: 'FORM_READY',
    state: 'DELIVERED',
    managedAutoSubmit: true,
    detectedLanguage: readyState.detectedLanguage ?? null,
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
  const fillCheck = validateSwToContentMessage(fillPayload);
  if (!fillCheck.ok) {
    return abortPreAuth(currentVersion, fillCheck.reason);
  }

  const preparedTab = await withKeyLock(tabStorageKey(openedTabId), async () => {
    const currentTab = await readTabState(openedTabId);
    if (
      !currentTab ||
      currentTab.documentId !== expectedDocumentId ||
      currentTab.navigationEpoch !== expectedNavEpoch ||
      currentTab.pageState !== 'FORM_READY'
    ) {
      return false;
    }
    await writeTabState(openedTabId, deliveredCorrelation);
    return true;
  });
  if (!preparedTab) {
    return abortPreAuth(currentVersion, 'DOCUMENT_CHANGED_BEFORE_FILL');
  }

  const fillResponse = await (async () => {
    try {
      return await chrome.tabs.sendMessage(openedTabId, fillPayload, {
        frameId: 0,
        documentId: expectedDocumentId,
      });
    } catch {
      return null;
    }
  })();
  if (fillResponse === null) {
    return abortPreAuth(currentVersion, 'FILL_COMMUNICATION_FAILED');
  }
  if (!fillResponse?.ok) {
    return abortPreAuth(
      currentVersion,
      typeof fillResponse?.reason === 'string' ? fillResponse.reason : 'FILL_REJECTED',
    );
  }
  // R1: validar unicidad del botón submit antes de solicitar /authorize-submit.
  if (fillResponse.hasUniqueSubmitControl !== true) {
    return abortPreAuth(
      currentVersion,
      typeof fillResponse.submitControlReason === 'string'
        ? fillResponse.submitControlReason
        : 'AMBIGUOUS_SUBMIT_CONTROL',
    );
  }

  await withKeyLock(tabStorageKey(openedTabId), async () => {
    const cur = await readTabState(openedTabId);
    if (cur && cur.documentId === expectedDocumentId && cur.intentId === claimed.id) {
      await writeTabState(openedTabId, {
        ...cur,
        entryId: fillResponse.entryId,
        receipts: fillResponse.receipts,
      });
    }
  });

  const intProg = await reportAutoProgress({
    config,
    pairing,
    intentId: claimed.id,
    version: currentVersion,
    phase: 'INTEGRITY_VERIFIED',
    eventSuffix: 'integrity-verified',
  });
  if (intProg.sessionInvalidated) {
    closeManagedTabQuietly(openedTabId);
    return { ok: false, error: 'SESSION_CLEARED' };
  }
  currentVersion = intProg.version;

  await withKeyLock(AUTO_JOB_KEY, async () => {
    const cur = await readAutoJob();
    if (cur && cur.intentId === claimed.id) {
      await writeAutoJob({
        ...cur,
        phase: 'INTEGRITY_VERIFIED',
        version: currentVersion,
        updatedAt: new Date().toISOString(),
      });
    }
  });

  // Revalidar sesión + correlación exacta inmediatamente antes de solicitar /authorize-submit.
  const recheckPair2 = await readMatchingPairing(config);
  if (
    !recheckPair2.ok ||
    !recheckPair2.pairing ||
    recheckPair2.pairing.bearerToken !== pairing.bearerToken ||
    recheckPair2.pairing.pairEpoch !== pairing.pairEpoch ||
    recheckPair2.pairing.autoSubmit !== true ||
    recheckPair2.pairing.backgroundTab !== true
  ) {
    closeManagedTabQuietly(openedTabId);
    await markJobTerminal('SESSION_CLEARED');
    return { ok: false, error: 'SESSION_CLEARED' };
  }
  const stillSameTab = await withKeyLock(tabStorageKey(openedTabId), async () => {
    const cur = await readTabState(openedTabId);
    return Boolean(
      cur &&
      cur.state === 'DELIVERED' &&
      cur.intentId === claimed.id &&
      cur.documentId === expectedDocumentId &&
      cur.navigationEpoch === expectedNavEpoch &&
      cur.pairEpoch === pairing.pairEpoch,
    );
  });
  if (!stillSameTab) {
    return abortPreAuth(currentVersion, 'DOCUMENT_CHANGED_BEFORE_AUTH');
  }

  // Autorización atómica de UN SOLO USO en backend antes de ejecutar el envío.
  const authRes = await callBridge({
    bridgeOrigin: config.bridgeOrigin,
    path: `/api/v1/judge-bridge/intents/${encodeURIComponent(claimed.id)}/authorize-submit`,
    body: {
      nonce: generateNonce(),
      version: currentVersion,
      problemId: Number(claimedProblemId),
      language: claimed.language,
      codeSha256: claimed.codeSha256,
    },
    bearerToken: pairing.bearerToken,
  });
  if (!authRes.ok || authRes.data?.authorized !== true) {
    if (authRes.sessionInvalidated) {
      closeManagedTabQuietly(openedTabId);
      await clearSessionState(pairing.bearerToken);
      return { ok: false, status: authRes.status, error: 'SESSION_CLEARED' };
    }
    const skipReport =
      authRes.error === 'ambito_detenido' || authRes.error === 'envio_expirado';
    return abortPreAuth(currentVersion, authRes.error || 'AUTO_SUBMIT_NOT_AUTHORIZED', {
      report: !skipReport,
    });
  }

  currentVersion =
    typeof authRes.data.version === 'number' ? authRes.data.version : currentVersion;

  // PUNTO DE NO RETORNO: persistir AUTO_SUBMIT_AUTHORIZED y nueva versión ANTES de disparar requestSubmit.
  // A partir de aquí jamás se reintenta el envío automáticamente.
  await withKeyLock(AUTO_JOB_KEY, async () => {
    const cur = await readAutoJob();
    if (cur && cur.intentId === claimed.id) {
      await writeAutoJob({
        ...cur,
        phase: 'AUTO_SUBMIT_AUTHORIZED',
        version: currentVersion,
        authorizedAt: new Date().toISOString(),
        updatedAt: new Date().toISOString(),
      });
    }
  });
  await withKeyLock(tabStorageKey(openedTabId), async () => {
    const cur = await readTabState(openedTabId);
    if (cur && cur.documentId === expectedDocumentId && cur.intentId === claimed.id) {
      await writeTabState(openedTabId, { ...cur, intentVersion: currentVersion });
    }
  });

  // P1-3: revalidar sesión activa y vigencia de AUTO_JOB_KEY inmediatamente antes de enviar EXECUTE_AUTO_SUBMIT.
  const checkLocalExecution = () => withKeyLock(AUTO_JOB_KEY, async () => {
    const pairNow = await readMatchingPairing(config);
    if (
      !pairNow.ok ||
      !pairNow.pairing ||
      pairNow.pairing.bearerToken !== pairing.bearerToken ||
      pairNow.pairing.pairEpoch !== pairing.pairEpoch ||
      pairNow.pairing.autoSubmit !== true ||
      pairNow.pairing.backgroundTab !== true
    ) {
      return false;
    }
    const cur = await readAutoJob();
    return Boolean(
      cur &&
      cur.intentId === claimed.id &&
      cur.pairEpoch === pairing.pairEpoch &&
      cur.phase === 'AUTO_SUBMIT_AUTHORIZED' &&
      cur.tabId === openedTabId,
    );
  });
  const preExecValid = await checkLocalExecution();
  if (!preExecValid) {
    closeManagedTabQuietly(openedTabId);
    return { ok: false, error: 'SESSION_CLEARED' };
  }

  // Revalidación en servidor inmediatamente antes del dispatch: una revocación
  // (unlink/desvinculación), cambio de época o parada 403/429 posterior a
  // /authorize-submit se detecta aquí, antes de enviar nada al juez.
  const preSubmitRes = await callBridge({
    bridgeOrigin: config.bridgeOrigin,
    path: `/api/v1/judge-bridge/intents/${encodeURIComponent(claimed.id)}/pre-submit-check`,
    body: {
      nonce: generateNonce(),
      version: currentVersion,
    },
    bearerToken: pairing.bearerToken,
  });
  const execPayload = {
    type: 'EXECUTE_AUTO_SUBMIT',
    intentId: claimed.id,
    problemId: claimedProblemId,
    language: claimed.language,
    sha256: claimed.codeSha256,
    pairEpoch: pairing.pairEpoch,
    navigationEpoch: expectedNavEpoch,
    deadlineMs: preSubmitRes.data?.deadlineMs,
  };
  const execCheck = validateSwToContentMessage(execPayload);
  const localExecutionValid = preSubmitRes.ok && execCheck.ok && await checkLocalExecution();
  if (!preSubmitRes.ok || preSubmitRes.data?.valid !== true
      || preSubmitRes.data.version !== currentVersion
      || preSubmitRes.data.state !== 'CLAIMED'
      || preSubmitRes.data.observedPhase !== 'AUTO_SUBMIT_AUTHORIZED'
      || !localExecutionValid || Date.now() >= execPayload.deadlineMs) {
    closeManagedTabQuietly(openedTabId);
    if (preSubmitRes.sessionInvalidated) {
      await markJobTerminal('SESSION_CLEARED');
      await clearSessionState(pairing.bearerToken);
      return { ok: false, error: 'SESSION_CLEARED' };
    }
    await markJobTerminal('AUTO_SUBMIT_UNCERTAIN');
    await reportAutoProgressWithRetry({
      config,
      pairing,
      intentId: claimed.id,
      version: currentVersion,
      phase: 'AUTO_SUBMIT_UNCERTAIN',
      eventSuffix: 'pre-submit-revalidation-failed',
      errorCode: 'PRE_SUBMIT_REVALIDATION_FAILED',
      errorMessage: 'La revalidación previa al envío en Algora no confirmó la autorización vigente. No se realizó ningún envío; comprueba el emparejamiento antes de reintentar.',
    });
    return { ok: false, error: 'PRE_SUBMIT_REVALIDATION_FAILED' };
  }
  let execResponse;
  try {
    execResponse = await chrome.tabs.sendMessage(openedTabId, execPayload, {
      frameId: 0,
      documentId: expectedDocumentId,
    });
  } catch {
    closeManagedTabQuietly(openedTabId);
    await markJobTerminal('AUTO_SUBMIT_UNCERTAIN');
    await reportAutoProgress({
      config,
      pairing,
      intentId: claimed.id,
      version: currentVersion,
      phase: 'AUTO_SUBMIT_UNCERTAIN',
      eventSuffix: 'exec-comm-error',
      errorCode: 'AUTO_SUBMIT_COMMUNICATION_ERROR',
      errorMessage:
        'Se perdió la comunicación con la pestaña del juez tras autorizar el envío. Comprueba si se registró en ¡Acepta el reto! antes de reintentar.',
    });
    return { ok: false, error: 'AUTO_SUBMIT_COMMUNICATION_ERROR' };
  }

  if (!execResponse?.ok) {
    const errCode = sanitizeErrorCode(execResponse?.reason || 'AUTO_SUBMIT_REJECTED');
    closeManagedTabQuietly(openedTabId);
    await markJobTerminal('AUTO_SUBMIT_UNCERTAIN');
    await reportAutoProgress({
      config,
      pairing,
      intentId: claimed.id,
      version: currentVersion,
      phase: 'AUTO_SUBMIT_UNCERTAIN',
      eventSuffix: `exec-failed-${errCode}`,
      errorCode: errCode,
      errorMessage: execResponse?.preSubmitAborted
        ? 'La verificación previa al envío detectó una discrepancia y detuvo el formulario sin enviar. Revisa y prepara un nuevo intento.'
        : 'No se pudo confirmar si el formulario se envió al juez. Comprueba tu historial en ¡Acepta el reto! antes de volver a enviar.',
    });
    return { ok: false, error: errCode };
  }

  await withKeyLock(AUTO_JOB_KEY, async () => {
    const cur = await readAutoJob();
    if (cur && cur.intentId === claimed.id && cur.phase === 'AUTO_SUBMIT_AUTHORIZED') {
      await writeAutoJob({
        ...cur,
        phase: 'AUTO_SUBMIT_DISPATCHED',
        updatedAt: new Date().toISOString(),
      });
    }
  });

  const dispProg = await reportAutoProgress({
    config,
    pairing,
    intentId: claimed.id,
    version: currentVersion,
    phase: 'AUTO_SUBMIT_DISPATCHED',
    eventSuffix: 'dispatched',
  });
  if (dispProg.ok && dispProg.data?.applied === true && typeof dispProg.data?.version === 'number') {
    const dispVersion = dispProg.data.version;
    await withKeyLock(AUTO_JOB_KEY, async () => {
      const cur = await readAutoJob();
      if (cur && cur.intentId === claimed.id && cur.phase === 'AUTO_SUBMIT_DISPATCHED') {
        await writeAutoJob({ ...cur, version: dispVersion, updatedAt: new Date().toISOString() });
      }
    });
    await withKeyLock(tabStorageKey(openedTabId), async () => {
      const cur = await readTabState(openedTabId);
      if (
        cur &&
        cur.state === 'DELIVERED' &&
        cur.documentId === expectedDocumentId &&
        cur.intentId === claimed.id
      ) {
        await writeTabState(openedTabId, { ...cur, intentVersion: dispVersion });
      }
    });
  }

  return {
    ok: true,
    dispatched: true,
    intentId: claimed.id,
    tabId: openedTabId,
  };
  } finally {
    activeAutoJobsInMemory.delete(summary.intentId);
  }
}

async function handleSendPageReady(senderInfo, msg) {
  if (senderInfo.parsedUrl.remoteId !== msg.problemId) {
    return { ok: false, error: 'PROBLEM_ID_URL_MISMATCH' };
  }

  const result = await withKeyLock(tabStorageKey(senderInfo.tabId), async () => {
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

  if (result.ok) {
    // P2-3: si send.php se recarga en una pestaña gestionada ya en fase POST_AUTH (error del juez),
    // pasar inmediatamente a AUTO_SUBMIT_UNCERTAIN sin reintentar y cerrar la pestaña secundaria.
    const postAuthReload = await withKeyLock(AUTO_JOB_KEY, async () => {
      const curJob = await readAutoJob();
      if (
        curJob &&
        curJob.tabId === senderInfo.tabId &&
        POST_AUTH_AUTO_JOB_PHASES.has(curJob.phase)
      ) {
        await writeAutoJob({
          ...curJob,
          phase: 'AUTO_SUBMIT_UNCERTAIN',
          tabId: null,
          updatedAt: new Date().toISOString(),
        });
        return curJob;
      }
      return null;
    });
    if (postAuthReload) {
      closeManagedTabQuietly(senderInfo.tabId);
      const cfg = resolveRuntimeConfig();
      if (cfg.ok) {
        const pairNow = await readMatchingPairing(cfg);
        if (pairNow.ok && pairNow.pairing && pairNow.pairing.pairEpoch === postAuthReload.pairEpoch) {
          await reportAutoProgressWithRetry({
            config: cfg,
            pairing: pairNow.pairing,
            intentId: postAuthReload.intentId,
            version: postAuthReload.version,
            phase: 'AUTO_SUBMIT_UNCERTAIN',
            eventSuffix: 'send-page-reloaded-post-auth',
            errorCode: 'SEND_PAGE_RELOADED_AFTER_AUTH',
            errorMessage:
              'El juez recargó el formulario tras autorizar el envío. Comprueba tu historial en ¡Acepta el reto! antes de volver a enviar.',
          }).catch(() => {});
        }
      }
      return result;
    }
    // ADD-SW-2: si el SW se suspendió y reinició perdiendo pendingTabReadyWaiters en RAM
    // mientras AUTO_JOB_KEY seguía en fase pre-auth (BG_TAB_OPENING, FORM_RECOGNIZED o INTEGRITY_VERIFIED),
    // cerrar la pestaña gestionada y reportar.
    if (!pendingTabReadyWaiters.has(senderInfo.tabId)) {
      const orphanedPreAuth = await withKeyLock(AUTO_JOB_KEY, async () => {
        const curJob = await readAutoJob();
        if (
          curJob &&
          curJob.tabId === senderInfo.tabId &&
          !activeAutoJobsInMemory.has(curJob.intentId) &&
          (curJob.phase === 'BG_TAB_OPENING' || curJob.phase === 'FORM_RECOGNIZED' || curJob.phase === 'INTEGRITY_VERIFIED')
        ) {
          await writeAutoJob({
            ...curJob,
            phase: 'INTERVENTION_REQUIRED',
            tabId: null,
            updatedAt: new Date().toISOString(),
          });
          return curJob;
        }
        return null;
      });
      if (orphanedPreAuth) {
        closeManagedTabQuietly(senderInfo.tabId);
        const cfg = resolveRuntimeConfig();
        if (cfg.ok) {
          const pairNow = await readMatchingPairing(cfg);
          if (pairNow.ok && pairNow.pairing && pairNow.pairing.pairEpoch === orphanedPreAuth.pairEpoch) {
            await reportAutoProgressWithRetry({
              config: cfg,
              pairing: pairNow.pairing,
              intentId: orphanedPreAuth.intentId,
              version: orphanedPreAuth.version,
              phase: 'INTERVENTION_REQUIRED',
              eventSuffix: 'sw-restarted-pre-auth',
              errorCode: 'SW_RESTARTED_PRE_AUTH',
              errorMessage:
                'La extensión se reinició antes de completar la preparación. No se realizó ningún envío.',
            }).catch(() => {});
          }
        }
        return result;
      }
    }
    notifyTabReadyWaiter(senderInfo.tabId, {
      pageState: msg.pageState,
      documentId: senderInfo.documentId,
      navigationEpoch: msg.navigationEpoch,
      detectedLanguage: msg.detectedLanguage ?? null,
    });
  }
  return result;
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
      managedAutoSubmit: isCorrelated && prev.managedAutoSubmit === true,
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
    const sendCandidateCall = (version) => callBridge({
      bridgeOrigin: config.bridgeOrigin,
      path: `/api/v1/judge-bridge/intents/${encodeURIComponent(rec.intentId)}/observed`,
      body: {
        nonce: generateNonce(),
        eventId: buildObservedEventId(rec.intentId, msg.remoteId, msg.navigationEpoch),
        version,
        remoteId: msg.remoteId,
        change: rec.changeReport,
        phase: 'SUBMISSION_PAGE',
      },
      bearerToken: pairing.bearerToken,
    });

    let obsResult = await sendCandidateCall(rec.intentVersion);
    // Reintento único de versión si AUTO_SUBMIT_DISPATCHED actualizó la versión concurrentemente.
    if (
      obsResult.ok &&
      obsResult.data?.applied !== true &&
      obsResult.data?.duplicateEvent !== true &&
      typeof obsResult.data?.version === 'number' &&
      obsResult.data.version > rec.intentVersion &&
      obsResult.data.state === 'CLAIMED'
    ) {
      const retryPair = await readMatchingPairing(config);
      if (retryPair.ok && retryPair.pairing?.pairEpoch === pairing.pairEpoch) {
        obsResult = await sendCandidateCall(obsResult.data.version);
      }
    }
    if (obsResult.sessionInvalidated) {
      await clearSessionState(pairing.bearerToken);
    } else if (obsResult.ok && typeof obsResult.data?.version === 'number') {
      await withKeyLock(PAIRING_KEY, () => touchPairingIdleUnlocked(pairing));
      await withKeyLock(AUTO_JOB_KEY, async () => {
        const curJob = await readAutoJob();
        if (curJob && curJob.intentId === rec.intentId && curJob.tabId === senderInfo.tabId) {
          await writeAutoJob({
            ...curJob,
            phase: 'SUBMISSION_PAGE',
            version: obsResult.data.version,
            updatedAt: new Date().toISOString(),
          });
        }
      });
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

  // P3-5: si la pestaña secundaria gestionada llega a submission.php pero no procede observar
  // el veredicto (error o verdictObserve=false), cerrarla para evitar pestañas huérfanas.
  if (!observeVerdict) {
    const orphanTabId = await withKeyLock(AUTO_JOB_KEY, async () => {
      const curJob = await readAutoJob();
      if (curJob && curJob.tabId === senderInfo.tabId) {
        await writeAutoJob({
          ...curJob,
          phase: 'COMPLETED',
          tabId: null,
          updatedAt: new Date().toISOString(),
        });
        return senderInfo.tabId;
      }
      return null;
    });
    if (orphanTabId !== null) {
      closeManagedTabQuietly(orphanTabId);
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
  let managedAutoSubmitToClose = false;
  const outcome = await withKeyLock(tabStorageKey(senderInfo.tabId), async () => {
    const current = await readTabState(senderInfo.tabId);
    if (!matchesCorrelation(current)) {
      return { ok: false, error: 'SUBMISSION_CORRELATION_MISMATCH', stopObserving: true };
    }
    managedAutoSubmitToClose = current.managedAutoSubmit === true;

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

  // En G2-A++, cerrar automáticamente la pestaña secundaria al llegar a un veredicto terminal
  // o detenerse la observación de forma definitiva (incluso si AUTO_JOB_KEY ya pasó a otro envío).
  if (outcome.stopObserving === true && managedAutoSubmitToClose) {
    await withKeyLock(AUTO_JOB_KEY, async () => {
      const curJob = await readAutoJob();
      if (curJob && curJob.intentId === msg.intentId && curJob.tabId === senderInfo.tabId) {
        await writeAutoJob({
          ...curJob,
          phase: 'COMPLETED',
          tabId: null,
          updatedAt: new Date().toISOString(),
        });
      }
    });
    closeManagedTabQuietly(senderInfo.tabId);
  }

  return outcome;
}

async function handleVerdictObserveStopped(senderInfo, msg) {
  if (senderInfo.parsedUrl.remoteId !== msg.remoteId) {
    return { ok: false, error: 'REMOTE_ID_URL_MISMATCH' };
  }
  const config = resolveRuntimeConfig();
  if (!config.ok) {
    return { ok: false, error: config.reason };
  }
  const pairCheck = await readMatchingPairing(config);
  if (!pairCheck.ok || !pairCheck.pairing) {
    return { ok: false, error: pairCheck.error || 'NOT_PAIRED' };
  }
  const { pairing } = pairCheck;
  const tabState = await withKeyLock(tabStorageKey(senderInfo.tabId), async () => {
    const cur = await readTabState(senderInfo.tabId);
    if (
      !cur ||
      cur.state !== 'SUBMISSION_CANDIDATE' ||
      cur.pairEpoch !== pairing.pairEpoch ||
      cur.verdictObserveActive !== true ||
      cur.intentId !== msg.intentId ||
      cur.remoteId !== msg.remoteId ||
      cur.documentId !== senderInfo.documentId ||
      cur.navigationEpoch !== msg.navigationEpoch
    ) {
      return null;
    }
    await writeTabState(senderInfo.tabId, {
      ...cur,
      verdictObserveActive: false,
      updatedAt: new Date().toISOString(),
    });
    return cur;
  });
  if (!tabState) {
    return { ok: false, error: 'DOCUMENT_CORRELATION_NOT_FOUND' };
  }
  // H-12: cerrar exclusivamente si la pestaña pertenece a un autoenvío gestionado por Algora.
  if (tabState.managedAutoSubmit !== true) {
    return { ok: true, closed: false };
  }
  const closeTabId = await withKeyLock(AUTO_JOB_KEY, async () => {
    const curJob = await readAutoJob();
    if (curJob && curJob.intentId === msg.intentId && curJob.tabId === senderInfo.tabId) {
      await writeAutoJob({
        ...curJob,
        phase: 'COMPLETED',
        tabId: null,
        updatedAt: new Date().toISOString(),
      });
    }
    return senderInfo.tabId;
  });
  closeManagedTabQuietly(closeTabId);
  return { ok: true, closed: true };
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
    allowedAlgoraOrigins: config.allowedAlgoraOrigins,
  });
  if (!senderCheck.ok) {
    return { ok: false, error: senderCheck.reason };
  }

  if (ALGORA_ACTIONS.includes(msg.type)) {
    const validated = validateAlgoraMessage(msg);
    if (!validated.ok) return { ok: false, error: validated.reason };
    if (validated.value.type === 'ALGORA_AUTO_PAIR') {
      return handleAlgoraAutoPair(config);
    }
    return handleAlgoraWake(config);
  }

  if (POPUP_ACTIONS.includes(msg.type)) {
    const validated = validatePopupMessage(msg);
    if (!validated.ok) return { ok: false, error: validated.reason };
    switch (validated.value.type) {
      case 'STATUS':
        ensureNativePort();
        return handleStatus(config, validated.value);
      case 'PAIR':
        nativeReconnectAttempts = 0;
        ensureNativePort();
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
      case 'VERDICT_OBSERVE_STOPPED':
        return handleVerdictObserveStopped(senderCheck, validated.value);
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
