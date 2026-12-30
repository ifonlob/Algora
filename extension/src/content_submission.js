// Content script aislado (document_idle, all_frames: false) para /problem/submission.php.
// Reporta el remoteId canónico como SUBMISSION_CANDIDATE.
// Solo observa pasivamente la etiqueta visible del veredicto si el service worker confirma
// expresamente observeVerdict === true para el intento correlacionado (G2-A+ bajo G1 ampliada).
// Jamás lee código fuente, errores de compilación (CE), cookies, credenciales ni perfiles privados.

(() => {
  'use strict';

  const SUBMISSION_PATH = '/problem/submission.php';
  const CANONICAL_ID_RE = /^[1-9][0-9]{0,15}$/;
  const RAW_QUERY_RE = /^\?id=[1-9][0-9]{0,15}$/;
  const LOOPBACK_SUB_MATCH_RE = /^(http:\/\/127\.0\.0\.1:[1-9][0-9]{0,4})\/problem\/submission\.php\*$/;
  const VERDICT_OBSERVE_MAX_MS = 5 * 60 * 1000;
  const VERDICT_DEBOUNCE_MS = 50;
  const VERDICT_LABEL_RE = /^(?:veredicto|resultado|estado|verdict|result|status)\s*:?$/i;
  const EXCLUDED_SELECTOR = [
    'pre',
    'code',
    '.CodeMirror',
    'textarea',
    'script',
    'style',
    'noscript',
    'nav',
    'header',
    'footer',
    'aside',
    '[id*="error" i]',
    '[class*="error" i]',
    '[id*="compiler" i]',
    '[class*="compiler" i]',
    '[id*="compilation" i]',
    '[class*="compilation" i]',
    '[id*="source" i]',
    '[class*="source" i]',
    '[id*="code" i]',
    '[class*="code" i]',
    '[id*="comment" i]',
    '[class*="comment" i]',
    '[id*="user" i]',
    '[class*="user" i]',
    '[id*="private" i]',
    '[class*="private" i]',
  ].join(',');
  const EXPLICIT_VERDICT_SELECTOR = [
    '#verdict',
    '#submission-verdict',
    '#result',
    '[data-verdict]',
    '[data-submission-verdict]',
    '.submission-verdict',
    '.verdict-badge',
  ].join(',');
  const VERDICT_LABELS = Object.freeze({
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

  function getAllowedTestOrigin() {
    try {
      const manifest = chrome.runtime.getManifest();
      const secondMatch = manifest.content_scripts?.[1]?.matches?.[0];
      if (typeof secondMatch !== 'string') return null;
      const match = LOOPBACK_SUB_MATCH_RE.exec(secondMatch);
      return match ? match[1] : null;
    } catch {
      return null;
    }
  }

  function parseAllowedSubmissionUrl(rawUrl) {
    if (typeof rawUrl !== 'string' || rawUrl.includes('#') || /[\s\\\u0000-\u001f\u007f]/.test(rawUrl)) {
      return null;
    }
    let parsed;
    try {
      parsed = new URL(rawUrl);
    } catch {
      return null;
    }
    if (parsed.username !== '' || parsed.password !== '') return null;
    if (parsed.pathname !== SUBMISSION_PATH) return null;
    if (!RAW_QUERY_RE.test(parsed.search)) return null;

    const testOrigin = getAllowedTestOrigin();
    if (testOrigin) {
      if (parsed.origin !== testOrigin) return null;
    } else {
      if (parsed.protocol !== 'https:' || parsed.hostname !== 'aceptaelreto.com' || parsed.port !== '') {
        return null;
      }
    }

    const keys = Array.from(parsed.searchParams.keys());
    if (keys.length !== 1 || keys[0] !== 'id') return null;
    const id = parsed.searchParams.get('id');
    if (!CANONICAL_ID_RE.test(id || '')) return null;
    return id;
  }

  function normalizeToken(text) {
    return text
      .normalize('NFD')
      .replace(/[\u0300-\u036f]/g, '')
      .toLowerCase()
      .replace(/\s+/g, ' ')
      .trim();
  }

  function parseVisibleVerdictLabel(rawText) {
    if (typeof rawText !== 'string' || rawText.includes('\n') || rawText.includes('\r')) {
      return null;
    }
    const trimmed = rawText.trim();
    if (trimmed.length === 0 || trimmed.length > 80) return null;
    const direct = VERDICT_LABELS[normalizeToken(trimmed)];
    if (direct) return direct;
    const pairMatch = /^([A-Za-z]{2,3})\s*\(([^()]{1,64})\)$/.exec(trimmed);
    if (pairMatch) {
      const codeA = VERDICT_LABELS[normalizeToken(pairMatch[1])];
      const codeB = VERDICT_LABELS[normalizeToken(pairMatch[2])];
      if (codeA && codeB && codeA === codeB) return codeA;
    }
    const labelFirstMatch = /^([^()]{1,64})\s*\(([A-Za-z]{2,3})\)$/.exec(trimmed);
    if (labelFirstMatch) {
      const codeA = VERDICT_LABELS[normalizeToken(labelFirstMatch[1])];
      const codeB = VERDICT_LABELS[normalizeToken(labelFirstMatch[2])];
      if (codeA && codeB && codeA === codeB) return codeA;
    }
    return null;
  }

  function isExcludedNode(el) {
    if (!el || typeof el.closest !== 'function') return true;
    return Boolean(el.closest(EXCLUDED_SELECTOR));
  }

  function isVisibleElement(el) {
    if (!el || !el.isConnected) return false;
    if (el.hidden || el.getAttribute('aria-hidden') === 'true') return false;
    try {
      const style = window.getComputedStyle(el);
      if (!style || style.display === 'none' || style.visibility === 'hidden' || style.opacity === '0') {
        return false;
      }
    } catch {
      return false;
    }
    if (typeof el.getClientRects === 'function' && el.getClientRects().length === 0) {
      return false;
    }
    return true;
  }

  function extractVisibleVerdict(expectedRemoteId) {
    const idNodes = document.querySelectorAll('[data-submission-id]');
    for (const node of idNodes) {
      if (isExcludedNode(node)) continue;
      const rawId = node.getAttribute('data-submission-id');
      if (typeof rawId === 'string' && rawId.trim().length > 0 && rawId.trim() !== expectedRemoteId) {
        return { kind: 'MISMATCH' };
      }
    }

    const found = new Set();
    let sawConflict = false;

    const addFromElement = (el) => {
      if (!el || isExcludedNode(el) || !isVisibleElement(el)) return;
      const attrVal = el.getAttribute('data-verdict') ?? el.getAttribute('data-submission-verdict');
      const parsedAttr = attrVal !== null ? parseVisibleVerdictLabel(attrVal) : null;
      const textVal = typeof el.innerText === 'string' ? el.innerText : el.textContent;
      const parsedText = parseVisibleVerdictLabel(textVal || '');
      if (parsedAttr && parsedText && parsedAttr !== parsedText) {
        sawConflict = true;
        return;
      }
      if (parsedAttr) found.add(parsedAttr);
      else if (parsedText) found.add(parsedText);
    };

    const explicitNodes = document.querySelectorAll(EXPLICIT_VERDICT_SELECTOR);
    for (const node of explicitNodes) {
      addFromElement(node);
    }

    const rows = document.querySelectorAll('tr');
    for (const row of rows) {
      if (isExcludedNode(row) || !isVisibleElement(row)) continue;
      const cells = row.querySelectorAll(':scope > th, :scope > td');
      if (cells.length >= 2) {
        const labelText = (cells[0].textContent || '').trim();
        if (VERDICT_LABEL_RE.test(labelText)) {
          addFromElement(cells[1]);
        }
      }
    }

    const terms = document.querySelectorAll('dt');
    for (const dt of terms) {
      if (isExcludedNode(dt) || !isVisibleElement(dt)) continue;
      const labelText = (dt.textContent || '').trim();
      if (VERDICT_LABEL_RE.test(labelText)) {
        const dd = dt.nextElementSibling;
        if (dd && dd.tagName === 'DD') {
          addFromElement(dd);
        }
      }
    }

    const groups = document.querySelectorAll('.form-group');
    for (const group of groups) {
      if (isExcludedNode(group) || !isVisibleElement(group)) continue;
      const labels = group.querySelectorAll(':scope > label');
      if (labels.length !== 1) continue;
      const label = labels[0];
      if (isExcludedNode(label) || !isVisibleElement(label)) continue;
      const labelText = (label.textContent || '').trim();
      if (!VERDICT_LABEL_RE.test(labelText)) continue;
      const valueContainer = label.nextElementSibling;
      if (!valueContainer || isExcludedNode(valueContainer) || !isVisibleElement(valueContainer)) continue;
      const staticNodes = valueContainer.querySelectorAll(':scope > .form-control-static');
      if (staticNodes.length === 1) {
        addFromElement(staticNodes[0]);
      } else if (staticNodes.length > 1) {
        sawConflict = true;
      } else {
        addFromElement(valueContainer);
      }
    }

    if (sawConflict || found.size > 1) {
      return { kind: 'AMBIGUOUS' };
    }
    if (found.size === 1) {
      return { kind: 'VERDICT', verdictRaw: Array.from(found)[0] };
    }
    return { kind: 'NONE' };
  }

  const remoteId = parseAllowedSubmissionUrl(window.location.href);
  if (!remoteId) {
    return;
  }

  let navigationEpoch = 1;
  let notified = false;
  let activeObserver = null;
  let debounceTimer = null;
  let maxTimer = null;
  let observing = false;
  let activeIntentId = null;
  let activeEpoch = 0;
  let lastSentVerdictRaw = null;
  let sentTerminal = false;
  let sendingVerdict = false;
  let pendingScan = false;

  function stopVerdictObserver() {
    observing = false;
    activeIntentId = null;
    if (activeObserver) {
      activeObserver.disconnect();
      activeObserver = null;
    }
    if (debounceTimer !== null) {
      clearTimeout(debounceTimer);
      debounceTimer = null;
    }
    if (maxTimer !== null) {
      clearTimeout(maxTimer);
      maxTimer = null;
    }
  }

  function sendObservedVerdict(verdictRaw) {
    if (!observing || sendingVerdict || sentTerminal) return;
    if (parseAllowedSubmissionUrl(window.location.href) !== remoteId) {
      stopVerdictObserver();
      return;
    }
    if (lastSentVerdictRaw === verdictRaw) return;
    if (lastSentVerdictRaw && lastSentVerdictRaw !== 'IQ' && verdictRaw === 'IQ') return;

    const intentId = activeIntentId;
    const epoch = activeEpoch;
    const isTerminal = verdictRaw !== 'IQ';
    sendingVerdict = true;
    lastSentVerdictRaw = verdictRaw;

    void chrome.runtime.sendMessage({
      type: 'SUBMISSION_VERDICT',
      intentId,
      remoteId,
      navigationEpoch: epoch,
      verdictRaw,
    }).then((resp) => {
      if (epoch !== activeEpoch) return;
      sendingVerdict = false;
      if (resp?.ok === true && isTerminal) {
        sentTerminal = true;
        stopVerdictObserver();
        return;
      }
      if (resp?.stopObserving === true) {
        stopVerdictObserver();
        return;
      }
      if (!resp?.ok && lastSentVerdictRaw === verdictRaw) {
        lastSentVerdictRaw = null;
      }
      if (pendingScan && observing) {
        pendingScan = false;
        scheduleScan();
      }
    }).catch(() => {
      if (epoch !== activeEpoch) return;
      sendingVerdict = false;
      if (lastSentVerdictRaw === verdictRaw) {
        lastSentVerdictRaw = null;
      }
    });
  }

  function notifyObserveStopped(reason) {
    if (!observing || sentTerminal || !activeIntentId) return;
    if (reason !== 'TIMEOUT' && reason !== 'MISMATCH') return;
    void chrome.runtime.sendMessage({
      type: 'VERDICT_OBSERVE_STOPPED',
      intentId: activeIntentId,
      remoteId,
      navigationEpoch: activeEpoch,
      reason,
    }).catch(() => {});
  }

  function scanOnce() {
    if (!observing || sentTerminal) return;
    if (parseAllowedSubmissionUrl(window.location.href) !== remoteId) {
      stopVerdictObserver();
      return;
    }
    if (sendingVerdict) {
      pendingScan = true;
      return;
    }
    const result = extractVisibleVerdict(remoteId);
    if (result.kind === 'MISMATCH') {
      notifyObserveStopped('MISMATCH');
      stopVerdictObserver();
      return;
    }
    if (result.kind === 'VERDICT') {
      sendObservedVerdict(result.verdictRaw);
    }
  }

  function scheduleScan() {
    if (!observing || debounceTimer !== null) return;
    debounceTimer = setTimeout(() => {
      debounceTimer = null;
      scanOnce();
    }, VERDICT_DEBOUNCE_MS);
  }

  function startVerdictObserver(intentId, epoch) {
    stopVerdictObserver();
    if (!document.body || parseAllowedSubmissionUrl(window.location.href) !== remoteId) {
      return;
    }
    observing = true;
    activeIntentId = intentId;
    activeEpoch = epoch;
    lastSentVerdictRaw = null;
    sentTerminal = false;
    sendingVerdict = false;
    pendingScan = false;

    activeObserver = new MutationObserver(() => {
      scheduleScan();
    });
    activeObserver.observe(document.body, {
      childList: true,
      subtree: true,
      characterData: true,
      attributes: true,
      attributeFilter: ['data-verdict', 'data-submission-verdict', 'data-submission-id', 'hidden', 'class', 'style'],
    });
    maxTimer = setTimeout(() => {
      notifyObserveStopped('TIMEOUT');
      stopVerdictObserver();
    }, VERDICT_OBSERVE_MAX_MS);

    scanOnce();
  }

  function reportCandidate() {
    if (notified) return;
    notified = true;
    const epoch = navigationEpoch;
    const entryId = window.navigation?.activation?.from?.id;
    let receipt;
    if (entryId && epoch === 1) {
      try {
        const key = `algora:s8:${entryId}`;
        receipt = sessionStorage.getItem(key);
        if (/^[0-9a-f-]{36}$/.test(receipt)) sessionStorage.removeItem(key);
        else receipt = null;
      } catch { /* Sin transporte auxiliar. */ }
    }
    void chrome.runtime.sendMessage({
      type: 'SUBMISSION_CANDIDATE',
      ...(receipt ? { receipt, entryId } : {}),
      remoteId,
      navigationEpoch: epoch,
    }).then((resp) => {
      if (
        resp?.ok === true &&
        resp?.observeVerdict === true &&
        typeof resp?.intentId === 'string' &&
        resp?.remoteId === remoteId &&
        epoch === navigationEpoch
      ) {
        startVerdictObserver(resp.intentId, epoch);
      }
    }).catch(() => {});
  }

  window.addEventListener('pagehide', stopVerdictObserver);
  window.addEventListener('beforeunload', stopVerdictObserver);
  window.addEventListener('popstate', stopVerdictObserver);
  window.addEventListener('hashchange', stopVerdictObserver);

  window.addEventListener('pageshow', (event) => {
    if (event.persisted) {
      stopVerdictObserver();
      navigationEpoch += 1;
      notified = false;
      reportCandidate();
    }
  });

  chrome.runtime.onMessage.addListener((msg, sender, sendResponse) => {
    if (!sender || sender.id !== chrome.runtime.id || sender.tab !== undefined) {
      return false;
    }
    if (!msg || typeof msg !== 'object' || msg.type !== 'PING_DOCUMENT') {
      return false;
    }
    const keys = Object.keys(msg);
    if (keys.length === 1 && keys[0] === 'type') {
      sendResponse({ ok: true, alive: true, navigationEpoch });
      return false;
    }
    sendResponse({ ok: false, reason: 'INVALID_PING_KEYS' });
    return false;
  });

  reportCandidate();
})();
