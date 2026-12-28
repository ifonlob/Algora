// Content script aislado (document_idle, all_frames: false) para /problem/submission.php.
// Solo reporta el remoteId canónico como SUBMISSION_CANDIDATE; jamás parsea veredicto ni CE.

(() => {
  'use strict';

  const SUBMISSION_PATH = '/problem/submission.php';
  const CANONICAL_ID_RE = /^[1-9][0-9]{0,15}$/;
  const RAW_QUERY_RE = /^\?id=[1-9][0-9]{0,15}$/;
  const LOOPBACK_SUB_MATCH_RE = /^(http:\/\/127\.0\.0\.1:[1-9][0-9]{0,4})\/problem\/submission\.php\*$/;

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
    const remoteId = parsed.searchParams.get('id');
    if (!CANONICAL_ID_RE.test(remoteId || '')) return null;
    return remoteId;
  }

  const remoteId = parseAllowedSubmissionUrl(window.location.href);
  if (!remoteId) {
    return;
  }

  let navigationEpoch = 1;
  let notified = false;

  function reportCandidate() {
    if (notified) return;
    notified = true;
    const entryId = window.navigation?.activation?.from?.id;
    let receipt;
    if (entryId && navigationEpoch === 1) {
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
      navigationEpoch,
    }).catch(() => {});
  }

  window.addEventListener('pageshow', (event) => {
    if (event.persisted) {
      navigationEpoch += 1;
      notified = false;
      reportCandidate();
    }
  });

  reportCandidate();
})();
