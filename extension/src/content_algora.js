// Content script aislado (document_idle, all_frames: false) en la interfaz local de Algora.
// Actúa únicamente como señal de despertar (sin payload) hacia el service worker cuando el
// usuario pulsa «Enviar al juez» en Algora (G2-A++). El service worker jamás confía en datos
// de la página y consulta siempre el intento pendiente al backend autenticado.

(() => {
  'use strict';

  const LOOPBACK_ORIGIN_RE = /^http:\/\/127\.0\.0\.1:([1-9][0-9]{0,4})$/;
  const WAKE_EVENT_NAME = 'algora:judge-bridge-wake';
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

  let debounceTimer = null;

  document.addEventListener(WAKE_EVENT_NAME, () => {
    if (debounceTimer !== null) return;
    debounceTimer = setTimeout(() => {
      debounceTimer = null;
      try {
        void chrome.runtime.sendMessage({ type: 'ALGORA_WAKE' })?.catch?.(() => {});
      } catch {
        // Contexto invalidado tras recargar la extensión; ignorar hasta recargar la pestaña.
      }
    }, DEBOUNCE_MS);
  });
})();
