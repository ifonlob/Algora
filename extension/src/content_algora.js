// Content script aislado (document_idle, all_frames: false) en la interfaz local de Algora.
// Actúa únicamente como señal de despertar (sin payload) hacia el service worker cuando el
// usuario pulsa «Enviar al juez» en Algora (G2-A++). El service worker jamás confía en datos
// de la página y consulta siempre el intento pendiente al backend autenticado.

(() => {
  'use strict';

  const LOOPBACK_ORIGIN_RE = /^http:\/\/127\.0\.0\.1:([1-9][0-9]{0,4})$/;
  const WAKE_EVENT_NAME = 'algora:judge-bridge-wake';
  const AUTO_PAIR_EVENT_NAME = 'algora:judge-bridge-auto-pair';
  const PAIRED_EVENT_NAME = 'algora:judge-bridge-paired';
  const DEBOUNCE_MS = 50;

  function isValidLoopbackOrigin(origin) {
    if (typeof origin !== 'string') return false;
    const match = LOOPBACK_ORIGIN_RE.exec(origin);
    if (!match) return false;
    const port = Number(match[1]);
    return Number.isInteger(port) && port >= 1 && port <= 65535;
  }

  if (!isValidLoopbackOrigin(window.location.origin)) {
    return;
  }

  function notifyPairedIfNeeded(res) {
    if (res && res.ok === true && res.paired === true) {
      document.dispatchEvent(new Event(PAIRED_EVENT_NAME));
    }
  }

  function sendAutoPairSignal() {
    try {
      const pending = chrome.runtime.sendMessage({ type: 'ALGORA_AUTO_PAIR' });
      if (pending && typeof pending.then === 'function') {
        void pending.then(notifyPairedIfNeeded, () => {});
      }
    } catch {
      // Contexto invalidado tras recargar la extensión; ignorar hasta recargar la pestaña.
    }
  }

  let wakeDebounceTimer = null;
  let autoPairDebounceTimer = null;

  document.addEventListener(WAKE_EVENT_NAME, () => {
    if (wakeDebounceTimer !== null) return;
    wakeDebounceTimer = setTimeout(() => {
      wakeDebounceTimer = null;
      try {
        const pending = chrome.runtime.sendMessage({ type: 'ALGORA_WAKE' });
        if (pending && typeof pending.then === 'function') {
          void pending.then((res) => {
            if (res && res.autoPaired === true) {
              document.dispatchEvent(new Event(PAIRED_EVENT_NAME));
            }
          }, () => {});
        }
      } catch {
        // Contexto invalidado tras recargar la extensión; ignorar hasta recargar la pestaña.
      }
    }, DEBOUNCE_MS);
  });

  document.addEventListener(AUTO_PAIR_EVENT_NAME, () => {
    if (autoPairDebounceTimer !== null) return;
    autoPairDebounceTimer = setTimeout(() => {
      autoPairDebounceTimer = null;
      sendAutoPairSignal();
    }, DEBOUNCE_MS);
  });

  sendAutoPairSignal();
})();
