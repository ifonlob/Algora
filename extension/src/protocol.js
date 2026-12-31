// Contrato puro de validación para Algora Judge Bridge (sin dependencias de DOM ni chrome.*).

export const ALLOWED_BRIDGE_ORIGINS = Object.freeze([
  'http://127.0.0.1:8741',
  'http://127.0.0.1:18741',
]);

export const JUDGE_PROD_ORIGIN = 'https://aceptaelreto.com';
export const JUDGE_SEND_PATH = '/problem/send.php';
export const JUDGE_SUBMISSION_PATH = '/problem/submission.php';

export const ALLOWED_LANGUAGES = Object.freeze(['JAVA', 'C', 'CPP']);
export const MAX_CODE_UTF8_BYTES = 65536;
export const MAX_BRIDGE_BODY_BYTES = 4096;

export const PAGE_STATES = Object.freeze([
  'FORM_READY',
  'LOGIN_REQUIRED',
  'CHALLENGE_DETECTED',
  'UNKNOWN_FORM',
]);

export const CHANGE_REPORTS = Object.freeze(['UNCHANGED', 'CHANGED', 'UNKNOWN']);

export const POPUP_ACTIONS = Object.freeze([
  'STATUS',
  'PAIR',
  'UNLINK',
  'FETCH_PENDING',
  'DELIVER_INTENT',
]);

export const CONTENT_ACTIONS = Object.freeze([
  'SEND_PAGE_READY',
  'SEND_CHANGE_REPORT',
  'SUBMISSION_CANDIDATE',
  'SUBMISSION_VERDICT',
  'VERDICT_OBSERVE_STOPPED',
]);

export const VERDICT_STOP_REASONS = Object.freeze(['TIMEOUT', 'MISMATCH']);

export const ALGORA_ACTIONS = Object.freeze([
  'ALGORA_WAKE',
  'ALGORA_AUTO_PAIR',
]);

export const VERDICT_RAW_CODES = Object.freeze([
  'IQ',
  'AC',
  'PE',
  'WA',
  'CE',
  'RTE',
  'TL',
  'ML',
  'OL',
  'RF',
  'IR',
]);

export const VERDICT_LABELS = Object.freeze({
  'iq': 'IQ',
  'in queue': 'IQ',
  'en cola': 'IQ',
  'pendiente': 'IQ',
  'pending': 'IQ',
  'juzgando': 'IQ',
  'evaluando': 'IQ',
  'judging': 'IQ',
  'compilando': 'IQ',
  'compiling': 'IQ',
  'ejecutando': 'IQ',
  'running': 'IQ',
  'ac': 'AC',
  'accepted': 'AC',
  'aceptado': 'AC',
  'pe': 'PE',
  'presentation error': 'PE',
  'error de presentacion': 'PE',
  'wa': 'WA',
  'wrong answer': 'WA',
  'respuesta incorrecta': 'WA',
  'ce': 'CE',
  'compilation error': 'CE',
  'compile error': 'CE',
  'error de compilacion': 'CE',
  'rte': 'RTE',
  'runtime error': 'RTE',
  'run-time error': 'RTE',
  'run time error': 'RTE',
  'error en ejecucion': 'RTE',
  'error de ejecucion': 'RTE',
  'tl': 'TL',
  'tle': 'TL',
  'time limit': 'TL',
  'time limit exceeded': 'TL',
  'tiempo limite excedido': 'TL',
  'limite de tiempo excedido': 'TL',
  'ml': 'ML',
  'mle': 'ML',
  'memory limit': 'ML',
  'memory limit exceeded': 'ML',
  'memoria limite excedida': 'ML',
  'limite de memoria excedido': 'ML',
  'ol': 'OL',
  'ole': 'OL',
  'output limit': 'OL',
  'output limit exceeded': 'OL',
  'limite de salida excedido': 'OL',
  'rf': 'RF',
  'restricted function': 'RF',
  'funcion restringida': 'RF',
  'ir': 'IR',
  'ie': 'IR',
  'internal error': 'IR',
  'error interno': 'IR',
});

function normalizeVerdictToken(text) {
  return text
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/\s+/g, ' ')
    .trim();
}

export function parseVisibleVerdictLabel(rawText) {
  if (typeof rawText !== 'string') return null;
  if (rawText.includes('\n') || rawText.includes('\r')) return null;
  const trimmed = rawText.trim();
  if (trimmed.length === 0 || trimmed.length > 80) return null;
  const direct = VERDICT_LABELS[normalizeVerdictToken(trimmed)];
  if (direct) return direct;
  const pairMatch = /^([A-Za-z]{2,3})\s*\(([^()]{1,64})\)$/.exec(trimmed);
  if (pairMatch) {
    const codeA = VERDICT_LABELS[normalizeVerdictToken(pairMatch[1])];
    const codeB = VERDICT_LABELS[normalizeVerdictToken(pairMatch[2])];
    if (codeA && codeB && codeA === codeB) return codeA;
  }
  const labelFirstMatch = /^([^()]{1,64})\s*\(([A-Za-z]{2,3})\)$/.exec(trimmed);
  if (labelFirstMatch) {
    const codeA = VERDICT_LABELS[normalizeVerdictToken(labelFirstMatch[1])];
    const codeB = VERDICT_LABELS[normalizeVerdictToken(labelFirstMatch[2])];
    if (codeA && codeB && codeA === codeB) return codeA;
  }
  return null;
}

const CANONICAL_REMOTE_ID_RE = /^[1-9][0-9]{0,15}$/;
const SHA256_HEX_RE = /^[0-9a-f]{64}$/;
const SAFE_ID_RE = /^[A-Za-z0-9._-]{1,128}$/;
const PAIRING_CODE_RE = /^[A-Za-z0-9._-]{4,128}$/;
const LOOPBACK_ORIGIN_RE = /^http:\/\/127\.0\.0\.1:([1-9][0-9]{0,4})$/;
const RAW_CANONICAL_QUERY_RE = /^\?id=[1-9][0-9]{0,15}$/;
const FORBIDDEN_EVIDENCE_RE = /\b(?:PROBADO|JUEZ_OFICIAL|VERIFIED_OFFICIAL)\b/i;

const textEncoder = new TextEncoder();

export function isPlainObject(value) {
  return (
    value !== null &&
    typeof value === 'object' &&
    !Array.isArray(value) &&
    (Object.getPrototypeOf(value) === Object.prototype ||
      Object.getPrototypeOf(value) === null)
  );
}

function hasExactAllowedKeys(obj, requiredKeys, optionalKeys = []) {
  const keys = Object.keys(obj);
  const allowed = new Set([...requiredKeys, ...optionalKeys]);
  for (const key of keys) {
    if (!allowed.has(key)) return false;
  }
  for (const key of requiredKeys) {
    if (!Object.prototype.hasOwnProperty.call(obj, key)) return false;
  }
  return true;
}

export function isValidLoopbackOrigin(origin) {
  if (typeof origin !== 'string') return false;
  const match = LOOPBACK_ORIGIN_RE.exec(origin);
  if (!match) return false;
  const port = Number(match[1]);
  return Number.isInteger(port) && port >= 1 && port <= 65535;
}

export function isAllowedBridgeOrigin(origin) {
  return typeof origin === 'string' && ALLOWED_BRIDGE_ORIGINS.includes(origin);
}

export function isCanonicalRemoteId(value) {
  return typeof value === 'string' && CANONICAL_REMOTE_ID_RE.test(value);
}

export function isSafeId(value) {
  return typeof value === 'string' && SAFE_ID_RE.test(value);
}

export function isValidPairingCode(value) {
  return typeof value === 'string' && PAIRING_CODE_RE.test(value);
}

export function isValidLanguage(value) {
  return typeof value === 'string' && ALLOWED_LANGUAGES.includes(value);
}

export function utf8ByteLength(text) {
  return textEncoder.encode(text).byteLength;
}

export function isValidSourceCode(code) {
  if (typeof code !== 'string' || code.length === 0) return false;
  return utf8ByteLength(code) <= MAX_CODE_UTF8_BYTES;
}

export function isValidSha256Hex(value) {
  return typeof value === 'string' && SHA256_HEX_RE.test(value);
}

export function isNonNegativeInt(value) {
  return Number.isInteger(value) && value >= 0 && Number.isSafeInteger(value);
}

export async function sha256Hex(text) {
  const bytes = textEncoder.encode(text);
  const digest = await globalThis.crypto.subtle.digest('SHA-256', bytes);
  return Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, '0')).join('');
}

export function containsForbiddenEvidence(value, excludedKeys = new Set()) {
  if (typeof value === 'string') {
    return FORBIDDEN_EVIDENCE_RE.test(value);
  }
  if (Array.isArray(value)) {
    return value.some((item) => containsForbiddenEvidence(item, excludedKeys));
  }
  if (isPlainObject(value)) {
    for (const [key, entry] of Object.entries(value)) {
      if (FORBIDDEN_EVIDENCE_RE.test(key)) return true;
      if (excludedKeys.has(key)) continue;
      if (containsForbiddenEvidence(entry, excludedKeys)) return true;
    }
  }
  return false;
}

function parseJudgeUrl(rawUrl, expectedPath, allowedOrigin) {
  if (typeof rawUrl !== 'string' || rawUrl.length === 0 || rawUrl.length > 512) {
    return { ok: false, reason: 'INVALID_URL' };
  }
  if (/[\s\\\u0000-\u001f\u007f]/.test(rawUrl)) {
    return { ok: false, reason: 'UNSAFE_URL_CHARS' };
  }
  if (rawUrl.includes('#')) {
    return { ok: false, reason: 'FRAGMENT_NOT_ALLOWED' };
  }

  let parsed;
  try {
    parsed = new URL(rawUrl);
  } catch {
    return { ok: false, reason: 'URL_PARSE_ERROR' };
  }

  if (parsed.username !== '' || parsed.password !== '') {
    return { ok: false, reason: 'CREDENTIALS_NOT_ALLOWED' };
  }

  if (allowedOrigin === undefined || allowedOrigin === null) {
    if (parsed.protocol !== 'https:') {
      return { ok: false, reason: 'HTTPS_REQUIRED' };
    }
    if (parsed.hostname !== 'aceptaelreto.com') {
      return { ok: false, reason: 'INVALID_HOST' };
    }
    if (parsed.port !== '') {
      return { ok: false, reason: 'INVALID_PORT' };
    }
  } else {
    if (!isValidLoopbackOrigin(allowedOrigin)) {
      return { ok: false, reason: 'INVALID_ALLOWED_ORIGIN' };
    }
    if (parsed.origin !== allowedOrigin) {
      return { ok: false, reason: 'ORIGIN_MISMATCH' };
    }
  }

  if (parsed.pathname !== expectedPath) {
    return { ok: false, reason: 'INVALID_PATH' };
  }

  if (!RAW_CANONICAL_QUERY_RE.test(parsed.search)) {
    return { ok: false, reason: 'INVALID_QUERY' };
  }

  const keys = Array.from(parsed.searchParams.keys());
  if (keys.length !== 1 || keys[0] !== 'id') {
    return { ok: false, reason: 'INVALID_PARAMS' };
  }

  const remoteId = parsed.searchParams.get('id');
  if (!isCanonicalRemoteId(remoteId)) {
    return { ok: false, reason: 'INVALID_REMOTE_ID' };
  }

  return {
    ok: true,
    url: parsed.toString(),
    origin: parsed.origin,
    pathname: parsed.pathname,
    remoteId,
  };
}

export function parseJudgeSendUrl(rawUrl, allowedOrigin) {
  return parseJudgeUrl(rawUrl, JUDGE_SEND_PATH, allowedOrigin);
}

export function parseJudgeSubmissionUrl(rawUrl, allowedOrigin) {
  return parseJudgeUrl(rawUrl, JUDGE_SUBMISSION_PATH, allowedOrigin);
}

export function validatePopupMessage(msg) {
  if (!isPlainObject(msg) || typeof msg.type !== 'string') {
    return { ok: false, reason: 'INVALID_MESSAGE' };
  }
  if (containsForbiddenEvidence(msg)) {
    return { ok: false, reason: 'FORBIDDEN_EVIDENCE_TERM' };
  }

  switch (msg.type) {
    case 'STATUS':
      if (!hasExactAllowedKeys(msg, ['type'], ['tabId'])) {
        return { ok: false, reason: 'INVALID_KEYS' };
      }
      if (msg.tabId !== undefined && !isNonNegativeInt(msg.tabId)) {
        return { ok: false, reason: 'INVALID_TAB_ID' };
      }
      return { ok: true, value: msg };

    case 'PAIR':
      if (!hasExactAllowedKeys(msg, ['type', 'pairingCode'])) {
        return { ok: false, reason: 'INVALID_KEYS' };
      }
      if (!isValidPairingCode(msg.pairingCode)) {
        return { ok: false, reason: 'INVALID_PAIRING_CODE' };
      }
      return { ok: true, value: msg };

    case 'UNLINK':
    case 'FETCH_PENDING':
      if (!hasExactAllowedKeys(msg, ['type'])) {
        return { ok: false, reason: 'INVALID_KEYS' };
      }
      return { ok: true, value: msg };

    case 'DELIVER_INTENT':
      if (
        !hasExactAllowedKeys(msg, [
          'type',
          'intentId',
          'tabId',
          'acknowledgeDisclosure',
        ])
      ) {
        return { ok: false, reason: 'INVALID_KEYS' };
      }
      if (!isSafeId(msg.intentId)) {
        return { ok: false, reason: 'INVALID_INTENT_ID' };
      }
      if (!isNonNegativeInt(msg.tabId)) {
        return { ok: false, reason: 'INVALID_TAB_ID' };
      }
      if (msg.acknowledgeDisclosure !== true) {
        return { ok: false, reason: 'DISCLOSURE_REQUIRED' };
      }
      return { ok: true, value: msg };

    default:
      return { ok: false, reason: 'UNKNOWN_POPUP_ACTION' };
  }
}

export function validateContentMessage(msg) {
  if (!isPlainObject(msg) || typeof msg.type !== 'string') {
    return { ok: false, reason: 'INVALID_MESSAGE' };
  }
  if (containsForbiddenEvidence(msg)) {
    return { ok: false, reason: 'FORBIDDEN_EVIDENCE_TERM' };
  }

  switch (msg.type) {
    case 'SEND_PAGE_READY':
      if (
        !hasExactAllowedKeys(
          msg,
          ['type', 'problemId', 'pageState', 'navigationEpoch'],
          ['detectedLanguage'],
        )
      ) {
        return { ok: false, reason: 'INVALID_KEYS' };
      }
      if (!isCanonicalRemoteId(msg.problemId)) {
        return { ok: false, reason: 'INVALID_PROBLEM_ID' };
      }
      if (!PAGE_STATES.includes(msg.pageState)) {
        return { ok: false, reason: 'INVALID_PAGE_STATE' };
      }
      if (!isNonNegativeInt(msg.navigationEpoch)) {
        return { ok: false, reason: 'INVALID_NAVIGATION_EPOCH' };
      }
      if (
        msg.detectedLanguage !== undefined &&
        msg.detectedLanguage !== null &&
        !isValidLanguage(msg.detectedLanguage)
      ) {
        return { ok: false, reason: 'INVALID_LANGUAGE' };
      }
      return { ok: true, value: msg };

    case 'SEND_CHANGE_REPORT':
      if (
        !hasExactAllowedKeys(
          msg,
          ['type', 'problemId', 'navigationEpoch', 'report'],
          ['intentId'],
        )
      ) {
        return { ok: false, reason: 'INVALID_KEYS' };
      }
      if (!isCanonicalRemoteId(msg.problemId)) {
        return { ok: false, reason: 'INVALID_PROBLEM_ID' };
      }
      if (!isNonNegativeInt(msg.navigationEpoch)) {
        return { ok: false, reason: 'INVALID_NAVIGATION_EPOCH' };
      }
      if (!CHANGE_REPORTS.includes(msg.report)) {
        return { ok: false, reason: 'INVALID_CHANGE_REPORT' };
      }
      if (msg.intentId !== undefined && !isSafeId(msg.intentId)) {
        return { ok: false, reason: 'INVALID_INTENT_ID' };
      }
      return { ok: true, value: msg };

    case 'SUBMISSION_CANDIDATE':
      if (!hasExactAllowedKeys(msg, ['type', 'remoteId', 'navigationEpoch'], ['receipt', 'entryId'])) {
        return { ok: false, reason: 'INVALID_KEYS' };
      }
      if ('receipt' in msg || 'entryId' in msg) {
        if (![msg.receipt, msg.entryId].every(v => typeof v === 'string' && /^[0-9a-f-]{36}$/.test(v))) {
          return { ok: false, reason: 'INVALID_RECEIPT' };
        }
      }
      if (!isCanonicalRemoteId(msg.remoteId)) {
        return { ok: false, reason: 'INVALID_REMOTE_ID' };
      }
      if (!isNonNegativeInt(msg.navigationEpoch)) {
        return { ok: false, reason: 'INVALID_NAVIGATION_EPOCH' };
      }
      return { ok: true, value: msg };

    case 'SUBMISSION_VERDICT':
      if (!hasExactAllowedKeys(msg, ['type', 'intentId', 'remoteId', 'navigationEpoch', 'verdictRaw'])) {
        return { ok: false, reason: 'INVALID_KEYS' };
      }
      if (!isSafeId(msg.intentId)) {
        return { ok: false, reason: 'INVALID_INTENT_ID' };
      }
      if (!isCanonicalRemoteId(msg.remoteId)) {
        return { ok: false, reason: 'INVALID_REMOTE_ID' };
      }
      if (!isNonNegativeInt(msg.navigationEpoch)) {
        return { ok: false, reason: 'INVALID_NAVIGATION_EPOCH' };
      }
      if (typeof msg.verdictRaw !== 'string' || !VERDICT_RAW_CODES.includes(msg.verdictRaw)) {
        return { ok: false, reason: 'INVALID_VERDICT_RAW' };
      }
      return { ok: true, value: msg };

    case 'VERDICT_OBSERVE_STOPPED':
      if (!hasExactAllowedKeys(msg, ['type', 'intentId', 'remoteId', 'navigationEpoch', 'reason'])) {
        return { ok: false, reason: 'INVALID_KEYS' };
      }
      if (!isSafeId(msg.intentId)) {
        return { ok: false, reason: 'INVALID_INTENT_ID' };
      }
      if (!isCanonicalRemoteId(msg.remoteId)) {
        return { ok: false, reason: 'INVALID_REMOTE_ID' };
      }
      if (!isNonNegativeInt(msg.navigationEpoch)) {
        return { ok: false, reason: 'INVALID_NAVIGATION_EPOCH' };
      }
      if (typeof msg.reason !== 'string' || !VERDICT_STOP_REASONS.includes(msg.reason)) {
        return { ok: false, reason: 'INVALID_STOP_REASON' };
      }
      return { ok: true, value: msg };

    default:
      return { ok: false, reason: 'UNKNOWN_CONTENT_ACTION' };
  }
}

export function validateAlgoraMessage(msg) {
  if (!isPlainObject(msg) || !ALGORA_ACTIONS.includes(msg.type)) {
    return { ok: false, reason: 'INVALID_MESSAGE' };
  }
  if (!hasExactAllowedKeys(msg, ['type'])) {
    return { ok: false, reason: 'INVALID_KEYS' };
  }
  return { ok: true, value: msg };
}

export function validateSwToContentMessage(msg) {
  if (!isPlainObject(msg) || typeof msg.type !== 'string') {
    return { ok: false, reason: 'INVALID_MESSAGE' };
  }
  if (msg.type === 'EXECUTE_AUTO_SUBMIT') {
    if (
      !hasExactAllowedKeys(msg, [
        'type',
        'intentId',
        'problemId',
        'language',
        'sha256',
        'pairEpoch',
        'navigationEpoch',
        'deadlineMs',
      ])
    ) {
      return { ok: false, reason: 'INVALID_KEYS' };
    }
    if (!isSafeId(msg.intentId)) {
      return { ok: false, reason: 'INVALID_INTENT_ID' };
    }
    if (!isCanonicalRemoteId(msg.problemId)) {
      return { ok: false, reason: 'INVALID_PROBLEM_ID' };
    }
    if (!isValidLanguage(msg.language)) {
      return { ok: false, reason: 'INVALID_LANGUAGE' };
    }
    if (!isValidSha256Hex(msg.sha256)) {
      return { ok: false, reason: 'INVALID_SHA256' };
    }
    if (!isNonNegativeInt(msg.pairEpoch)) {
      return { ok: false, reason: 'INVALID_PAIR_EPOCH' };
    }
    if (!isNonNegativeInt(msg.navigationEpoch)) {
      return { ok: false, reason: 'INVALID_NAVIGATION_EPOCH' };
    }
    if (!Number.isSafeInteger(msg.deadlineMs) || msg.deadlineMs <= 0) {
      return { ok: false, reason: 'INVALID_SUBMIT_DEADLINE' };
    }
    if (containsForbiddenEvidence(msg)) {
      return { ok: false, reason: 'FORBIDDEN_EVIDENCE_TERM' };
    }
    return { ok: true, value: msg };
  }
  if (msg.type !== 'FILL_INTENT') {
    return { ok: false, reason: 'INVALID_MESSAGE' };
  }
  if (
    !hasExactAllowedKeys(msg, [
      'type',
      'intentId',
      'problemId',
      'language',
      'sourceCode',
      'sha256',
      'pairEpoch',
      'navigationEpoch',
    ])
  ) {
    return { ok: false, reason: 'INVALID_KEYS' };
  }
  if (!isSafeId(msg.intentId)) {
    return { ok: false, reason: 'INVALID_INTENT_ID' };
  }
  if (!isCanonicalRemoteId(msg.problemId)) {
    return { ok: false, reason: 'INVALID_PROBLEM_ID' };
  }
  if (!isValidLanguage(msg.language)) {
    return { ok: false, reason: 'INVALID_LANGUAGE' };
  }
  if (!isValidSourceCode(msg.sourceCode)) {
    return { ok: false, reason: 'INVALID_SOURCE_CODE' };
  }
  if (!isValidSha256Hex(msg.sha256)) {
    return { ok: false, reason: 'INVALID_SHA256' };
  }
  if (!isNonNegativeInt(msg.pairEpoch)) {
    return { ok: false, reason: 'INVALID_PAIR_EPOCH' };
  }
  if (!isNonNegativeInt(msg.navigationEpoch)) {
    return { ok: false, reason: 'INVALID_NAVIGATION_EPOCH' };
  }
  if (containsForbiddenEvidence(msg, new Set(['sourceCode']))) {
    return { ok: false, reason: 'FORBIDDEN_EVIDENCE_TERM' };
  }
  return { ok: true, value: msg };
}

export function validateSender({
  sender,
  messageType,
  extensionId,
  popupUrl,
  allowedJudgeOrigin,
  allowedAlgoraOrigins,
}) {
  if (!isPlainObject(sender)) {
    return { ok: false, reason: 'INVALID_SENDER' };
  }
  if (typeof extensionId !== 'string' || extensionId.length === 0) {
    return { ok: false, reason: 'MISSING_EXTENSION_ID' };
  }
  if (sender.id !== extensionId) {
    return { ok: false, reason: 'EXTENSION_ID_MISMATCH' };
  }

  if (POPUP_ACTIONS.includes(messageType)) {
    if (sender.tab !== undefined) {
      return { ok: false, reason: 'TAB_SENDER_FORBIDDEN' };
    }
    if (typeof popupUrl !== 'string' || sender.url !== popupUrl) {
      return { ok: false, reason: 'POPUP_URL_MISMATCH' };
    }
    return { ok: true, source: 'POPUP' };
  }

  if (CONTENT_ACTIONS.includes(messageType)) {
    if (!sender.tab || !isNonNegativeInt(sender.tab.id)) {
      return { ok: false, reason: 'INVALID_SENDER_TAB' };
    }
    if (sender.frameId !== 0) {
      return { ok: false, reason: 'SUBFRAME_FORBIDDEN' };
    }
    if (typeof sender.documentId !== 'string' || sender.documentId.length === 0) {
      return { ok: false, reason: 'MISSING_DOCUMENT_ID' };
    }
    const parsedUrl =
      messageType === 'SUBMISSION_CANDIDATE' ||
      messageType === 'SUBMISSION_VERDICT' ||
      messageType === 'VERDICT_OBSERVE_STOPPED'
        ? parseJudgeSubmissionUrl(sender.url, allowedJudgeOrigin)
        : parseJudgeSendUrl(sender.url, allowedJudgeOrigin);

    if (!parsedUrl.ok) {
      return { ok: false, reason: `INVALID_SENDER_URL:${parsedUrl.reason}` };
    }
    return {
      ok: true,
      source: 'CONTENT',
      tabId: sender.tab.id,
      documentId: sender.documentId,
      parsedUrl,
    };
  }

  if (ALGORA_ACTIONS.includes(messageType)) {
    if (!sender.tab || !isNonNegativeInt(sender.tab.id)) {
      return { ok: false, reason: 'INVALID_SENDER_TAB' };
    }
    if (sender.frameId !== 0) {
      return { ok: false, reason: 'SUBFRAME_FORBIDDEN' };
    }
    if (typeof sender.documentId !== 'string' || sender.documentId.length === 0) {
      return { ok: false, reason: 'MISSING_DOCUMENT_ID' };
    }
    if (
      typeof sender.url !== 'string' ||
      sender.url.length === 0 ||
      sender.url.length > 512 ||
      /[\s\\\u0000-\u001f\u007f]/.test(sender.url)
    ) {
      return { ok: false, reason: 'INVALID_ALGORA_URL' };
    }
    let parsed;
    try {
      parsed = new URL(sender.url);
    } catch {
      return { ok: false, reason: 'INVALID_ALGORA_URL' };
    }
    if (parsed.username !== '' || parsed.password !== '') {
      return { ok: false, reason: 'CREDENTIALS_NOT_ALLOWED' };
    }
    if (
      !isValidLoopbackOrigin(parsed.origin) ||
      !Array.isArray(allowedAlgoraOrigins) ||
      !allowedAlgoraOrigins.includes(parsed.origin)
    ) {
      return { ok: false, reason: 'ALGORA_ORIGIN_MISMATCH' };
    }
    return {
      ok: true,
      source: 'ALGORA',
      tabId: sender.tab.id,
      documentId: sender.documentId,
      origin: parsed.origin,
    };
  }

  return { ok: false, reason: 'UNKNOWN_MESSAGE_TYPE' };
}

export const NATIVE_HOST_NAME = 'es.algora.judge_bridge';
export const NATIVE_PROTOCOL_VERSION = 1;
export const NATIVE_HOST_TYPES = Object.freeze([
  'HELLO_ACK',
  'BRIDGE_READY',
  'WAKE_PENDING',
  'SESSION_REVOKED',
  'SESSION_EXPIRED',
  'PONG',
  'ERROR',
]);

export function validateNativeHostMessage(raw) {
  if (!isPlainObject(raw)) {
    return { ok: false, reason: 'INVALID_NATIVE_MESSAGE' };
  }
  if (raw.protocolVersion !== NATIVE_PROTOCOL_VERSION) {
    return { ok: false, reason: 'UNSUPPORTED_NATIVE_VERSION' };
  }
  if (!NATIVE_HOST_TYPES.includes(raw.type)) {
    return { ok: false, reason: 'UNKNOWN_NATIVE_TYPE' };
  }
  const hasOnly = (allowed) => Object.keys(raw).every((key) => allowed.includes(key));
  switch (raw.type) {
    case 'HELLO_ACK': {
      if (!hasOnly(['type', 'protocolVersion', 'requestId', 'appOnline', 'bridgePort', 'extensionAuthorized'])) {
        return { ok: false, reason: 'UNKNOWN_KEYS' };
      }
      if (!isSafeId(raw.requestId) || typeof raw.appOnline !== 'boolean' || typeof raw.extensionAuthorized !== 'boolean') {
        return { ok: false, reason: 'INVALID_HELLO_ACK' };
      }
      if (raw.appOnline === true) {
        if (!isNonNegativeInt(raw.bridgePort) || raw.bridgePort < 1 || raw.bridgePort > 65535) {
          return { ok: false, reason: 'INVALID_BRIDGE_PORT' };
        }
      } else if (raw.bridgePort !== null) {
        return { ok: false, reason: 'INVALID_BRIDGE_PORT' };
      }
      return { ok: true, value: raw };
    }
    case 'BRIDGE_READY': {
      if (!hasOnly(['type', 'protocolVersion', 'bridgePort'])) {
        return { ok: false, reason: 'UNKNOWN_KEYS' };
      }
      if (!isNonNegativeInt(raw.bridgePort) || raw.bridgePort < 1 || raw.bridgePort > 65535) {
        return { ok: false, reason: 'INVALID_BRIDGE_PORT' };
      }
      return { ok: true, value: raw };
    }
    case 'WAKE_PENDING': {
      if (!hasOnly(['type', 'protocolVersion', 'intentId', 'problemId'])) {
        return { ok: false, reason: 'UNKNOWN_KEYS' };
      }
      if (!isSafeId(raw.intentId) || !isNonNegativeInt(raw.problemId) || raw.problemId < 1) {
        return { ok: false, reason: 'INVALID_WAKE_PENDING' };
      }
      return { ok: true, value: raw };
    }
    case 'SESSION_REVOKED': {
      if (!hasOnly(['type', 'protocolVersion', 'reason'])) {
        return { ok: false, reason: 'UNKNOWN_KEYS' };
      }
      if (!isSafeId(raw.reason)) {
        return { ok: false, reason: 'INVALID_REVOCATION_REASON' };
      }
      return { ok: true, value: raw };
    }
    case 'SESSION_EXPIRED': {
      if (!hasOnly(['type', 'protocolVersion'])) {
        return { ok: false, reason: 'UNKNOWN_KEYS' };
      }
      return { ok: true, value: raw };
    }
    case 'PONG': {
      if (!hasOnly(['type', 'protocolVersion', 'requestId'])) {
        return { ok: false, reason: 'UNKNOWN_KEYS' };
      }
      if (typeof raw.requestId !== 'string' || (raw.requestId !== '' && !isSafeId(raw.requestId))) {
        return { ok: false, reason: 'INVALID_PONG' };
      }
      return { ok: true, value: raw };
    }
    case 'ERROR': {
      if (!hasOnly(['type', 'protocolVersion', 'requestId', 'code', 'message'])) {
        return { ok: false, reason: 'UNKNOWN_KEYS' };
      }
      if (!isSafeId(raw.code) || typeof raw.message !== 'string' || raw.message.length > 300) {
        return { ok: false, reason: 'INVALID_NATIVE_ERROR' };
      }
      if (raw.requestId !== undefined && raw.requestId !== null && !isSafeId(raw.requestId)) {
        return { ok: false, reason: 'INVALID_NATIVE_ERROR' };
      }
      if (/\b(?:PROBADO|JUEZ_OFICIAL)\b/i.test(raw.message)) {
        return { ok: false, reason: 'FORBIDDEN_EPISTEMIC_TERM' };
      }
      return { ok: true, value: raw };
    }
    default:
      return { ok: false, reason: 'UNKNOWN_NATIVE_TYPE' };
  }
}
