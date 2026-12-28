import {
  describeError,
  formatChangeReportLabel,
  formatLanguageLabel,
  formatObservedErrorNotice,
  formatRemainingSession,
  formatShortHash,
} from './src/popup_messages.js';

const pairBadge = document.getElementById('pair-badge');
const statusBanner = document.getElementById('status-banner');
const bridgeOriginEl = document.getElementById('bridge-origin');
const pairExpiryEl = document.getElementById('pair-expiry');
const pairForm = document.getElementById('pair-form');
const pairingCodeInput = document.getElementById('pairing-code');
const pairBtn = document.getElementById('pair-btn');
const pairedActions = document.getElementById('paired-actions');
const fetchBtn = document.getElementById('fetch-btn');
const unlinkBtn = document.getElementById('unlink-btn');
const tabStateText = document.getElementById('tab-state-text');
const reloadTabCallout = document.getElementById('reload-tab-callout');
const reloadTabHint = document.getElementById('reload-tab-hint');
const reloadTabBtn = document.getElementById('reload-tab-btn');
const fallbackNotice = document.getElementById('fallback-notice');
const observedErrorNotice = document.getElementById('observed-error-notice');
const observedErrorTitle = document.getElementById('observed-error-title');
const observedErrorDetail = document.getElementById('observed-error-detail');
const observedErrorRecovery = document.getElementById('observed-error-recovery');
const candidateNotice = document.getElementById('candidate-notice');
const intentPanel = document.getElementById('intent-panel');
const intentIdEl = document.getElementById('intent-id');
const intentProblemEl = document.getElementById('intent-problem');
const intentLangEl = document.getElementById('intent-lang');
const intentHashLabel = document.getElementById('intent-hash-label');
const intentHashEl = document.getElementById('intent-hash');
const mismatchNotice = document.getElementById('mismatch-notice');
const confirmDisclosure = document.getElementById('confirm-disclosure');
const deliverBtn = document.getElementById('deliver-btn');

const DEFAULT_RELOAD_HINT =
  'Si esta página de envío ya estaba abierta antes de vincular la extensión, recárgala para detectar el formulario.';

const expiryFormatter = new Intl.DateTimeFormat('es-ES', {
  day: '2-digit',
  month: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
});

let currentTabId = undefined;
let currentPending = null;
let currentTabReady = false;
let currentActiveProblemId = null;
let autoFetchedOnOpen = false;

function setBanner(text, tone = 'neutral') {
  statusBanner.textContent = text;
  statusBanner.classList.remove('is-ok', 'is-error');
  if (tone === 'ok') statusBanner.classList.add('is-ok');
  if (tone === 'error') statusBanner.classList.add('is-error');
}

function formatExpiryWithRemaining(iso) {
  if (!iso) return '—';
  const date = new Date(iso);
  if (!Number.isFinite(date.getTime())) return '—';
  const formatted = expiryFormatter.format(date);
  const remaining = formatRemainingSession(iso);
  return remaining ? `${formatted} (${remaining})` : formatted;
}

function updateDeliverButtonState() {
  const matchesProblem = Boolean(
    currentPending &&
      currentActiveProblemId &&
      currentPending.problemId === currentActiveProblemId,
  );
  if (currentPending && currentActiveProblemId && !matchesProblem) {
    mismatchNotice.textContent =
      `El intento pendiente es para el problema #${currentPending.problemId}, pero esta pestaña corresponde al #${currentActiveProblemId}. Cambia de pestaña para prepararlo.`;
    mismatchNotice.hidden = false;
  } else {
    mismatchNotice.hidden = true;
    mismatchNotice.textContent = '';
  }
  deliverBtn.disabled = !(
    matchesProblem &&
    currentTabReady &&
    Number.isInteger(currentTabId) &&
    confirmDisclosure.checked
  );
}

function renderObservedError(activeTab) {
  const notice = formatObservedErrorNotice(activeTab?.observedError, activeTab?.remoteId);
  if (!notice) {
    observedErrorNotice.hidden = true;
    observedErrorTitle.textContent = '';
    observedErrorDetail.textContent = '';
    observedErrorRecovery.textContent = '';
    return;
  }
  observedErrorTitle.textContent = notice.title;
  observedErrorDetail.textContent = notice.detail;
  observedErrorRecovery.textContent = notice.recovery;
  observedErrorNotice.hidden = false;
}

function setControlBusy(el, busy) {
  el.disabled = busy;
  if (busy) {
    el.setAttribute('aria-busy', 'true');
  } else {
    el.removeAttribute('aria-busy');
  }
}

function renderTabState(activeTab, paired) {
  fallbackNotice.hidden = true;
  candidateNotice.hidden = true;
  reloadTabCallout.hidden = true;
  reloadTabHint.textContent = DEFAULT_RELOAD_HINT;
  reloadTabBtn.disabled = false;
  currentTabReady = false;
  currentActiveProblemId = activeTab?.problemId ?? null;
  renderObservedError(activeTab);

  if (!activeTab) {
    tabStateText.textContent = paired
      ? 'Sin página de envío detectada en esta pestaña.'
      : 'Sin página de envío detectada.';
    if (paired && Number.isInteger(currentTabId)) {
      reloadTabCallout.hidden = false;
    }
    return;
  }

  switch (activeTab.pageState) {
    case 'FORM_READY':
      if (activeTab.state === 'DELIVERED') {
        tabStateText.textContent = `Formulario preparado para el problema #${activeTab.problemId || '—'}. Revisa el código y pulsa Enviar manualmente.`;
      } else if (activeTab.state === 'CLAIMING') {
        tabStateText.textContent = `Preparando el formulario del problema #${activeTab.problemId || '—'}…`;
      } else if (activeTab.state === 'CLAIM_LOST') {
        tabStateText.textContent = `No se pudo completar la entrega en esta pestaña (problema #${activeTab.problemId || '—'}).`;
        fallbackNotice.hidden = false;
        if (Number.isInteger(currentTabId)) {
          reloadTabHint.textContent =
            'El intento no se reintentará automáticamente. Recarga la pestaña si quieres preparar uno nuevo o usa el flujo manual D+.';
          reloadTabCallout.hidden = false;
        }
      } else {
        currentTabReady = true;
        tabStateText.textContent = `Formulario listo para el problema #${activeTab.problemId || '—'}.`;
      }
      break;
    case 'LOGIN_REQUIRED':
      tabStateText.textContent = 'La página requiere iniciar sesión manualmente en el juez.';
      fallbackNotice.hidden = false;
      break;
    case 'CHALLENGE_DETECTED':
      tabStateText.textContent = 'Se detectó una verificación anti-bot en el sitio.';
      fallbackNotice.hidden = false;
      break;
    case 'UNKNOWN_FORM':
      tabStateText.textContent = 'No se reconoce de forma inequívoca el formulario de envío.';
      fallbackNotice.hidden = false;
      break;
    case 'SUBMISSION_CANDIDATE': {
      const remoteLabel = activeTab.remoteId ? `#${activeTab.remoteId}` : '—';
      tabStateText.textContent = `Página de envío detectada (${remoteLabel}).`;
      const parts = [activeTab.intentId
        ? `Candidato registrado: ${remoteLabel}.`
        : 'Sin vínculo con un envío observado. Si es tuyo, concilia el ID manualmente en Algora.'];
      const reportLabel = formatChangeReportLabel(activeTab.changeReport);
      if (reportLabel) {
        parts.push(`Diagnóstico local: ${reportLabel}.`);
      }
      parts.push('Esto no confirma el veredicto ni prueba qué código recibió el juez.');
      candidateNotice.textContent = parts.join(' ');
      candidateNotice.hidden = false;
      break;
    }
    default:
      tabStateText.textContent = 'Estado de pestaña desconocido.';
      fallbackNotice.hidden = false;
      break;
  }
}

function renderStatus(status) {
  bridgeOriginEl.textContent = status.bridgeOrigin || '—';

  if (status.paired) {
    pairBadge.textContent = 'Vinculada';
    pairBadge.className = 'badge badge-ok';
    pairExpiryEl.textContent = formatExpiryWithRemaining(status.expiresAt);
    pairForm.hidden = true;
    pairedActions.hidden = false;
  } else {
    pairBadge.textContent = 'Sin vincular';
    pairBadge.className = 'badge badge-muted';
    pairExpiryEl.textContent = '—';
    pairForm.hidden = false;
    pairedActions.hidden = true;
  }

  currentPending = status.paired ? status.pendingIntent || null : null;
  if (currentPending) {
    intentPanel.hidden = false;
    intentIdEl.textContent = currentPending.intentId;
    intentProblemEl.textContent = currentPending.problemId;
    intentLangEl.textContent = formatLanguageLabel(currentPending.language);
    const shortHash = formatShortHash(currentPending.codeSha256);
    if (shortHash) {
      intentHashLabel.hidden = false;
      intentHashEl.hidden = false;
      intentHashEl.textContent = shortHash;
    } else {
      intentHashLabel.hidden = true;
      intentHashEl.hidden = true;
      intentHashEl.textContent = '—';
    }
  } else {
    intentPanel.hidden = true;
    confirmDisclosure.checked = false;
    intentHashLabel.hidden = true;
    intentHashEl.hidden = true;
    intentHashEl.textContent = '—';
  }

  renderTabState(status.activeTab || null, Boolean(status.paired));
  updateDeliverButtonState();
}

async function resolveActiveTabId() {
  try {
    const tabs = await chrome.tabs.query({ active: true, currentWindow: true });
    if (Array.isArray(tabs) && Number.isInteger(tabs[0]?.id)) {
      currentTabId = tabs[0].id;
    } else {
      currentTabId = undefined;
    }
  } catch {
    currentTabId = undefined;
  }
}

async function refreshStatus(bannerText, bannerTone, { allowAutoFetch = false } = {}) {
  await resolveActiveTabId();
  const payload = currentTabId !== undefined ? { type: 'STATUS', tabId: currentTabId } : { type: 'STATUS' };
  const result = await chrome.runtime.sendMessage(payload);
  if (!result?.ok) {
    setBanner(describeError(result?.error), 'error');
    return;
  }
  renderStatus(result);

  // E-02: solo consulta metadatos una vez al abrir el popup en FORM_READY cuando no hay intento
  // o cuando el intento en caché pertenece a otro problema; nunca autorrellena ni envía.
  const needsAutoFetch =
    allowAutoFetch &&
    !autoFetchedOnOpen &&
    result.paired &&
    result.activeTab?.pageState === 'FORM_READY' &&
    result.activeTab?.state !== 'DELIVERED' &&
    result.activeTab?.state !== 'CLAIMING' &&
    result.activeTab?.state !== 'CLAIM_LOST' &&
    (!result.pendingIntent ||
      (result.activeTab?.problemId &&
        result.pendingIntent.problemId !== result.activeTab.problemId));
  if (needsAutoFetch) {
    autoFetchedOnOpen = true;
    setControlBusy(fetchBtn, true);
    setBanner('Comprobando si hay un intento pendiente en Algora…', 'neutral');
    try {
      const fetched = await chrome.runtime.sendMessage({ type: 'FETCH_PENDING' });
      if (fetched?.ok && fetched.pendingIntent) {
        await refreshStatus('Intento pendiente encontrado (revisa los datos antes de preparar).', 'ok');
        return;
      }
      if (!fetched?.ok) {
        await refreshStatus(describeError(fetched?.error), 'error');
        return;
      }
      await refreshStatus('Extensión vinculada. No hay ningún intento pendiente ahora mismo.', 'neutral');
      return;
    } finally {
      setControlBusy(fetchBtn, false);
    }
  }

  if (bannerText) {
    setBanner(bannerText, bannerTone || 'neutral');
  } else if (result.paired) {
    setBanner('Extensión vinculada al puente local.', 'ok');
  } else {
    setBanner('Sin vincular. Introduce el código de un uso generado en Algora.', 'neutral');
  }
}

pairingCodeInput.addEventListener('input', () => {
  if (pairingCodeInput.hasAttribute('aria-invalid')) {
    pairingCodeInput.removeAttribute('aria-invalid');
  }
});

pairForm.addEventListener('submit', async (event) => {
  event.preventDefault();
  const code = pairingCodeInput.value.trim();
  if (!code) {
    pairingCodeInput.setAttribute('aria-invalid', 'true');
    setBanner('Introduce un código de emparejamiento válido generado en Algora.', 'error');
    pairingCodeInput.focus();
    return;
  }
  setControlBusy(pairBtn, true);
  setBanner('Vinculando extensión con Algora…', 'neutral');
  try {
    const res = await chrome.runtime.sendMessage({ type: 'PAIR', pairingCode: code });
    if (!res?.ok) {
      pairingCodeInput.setAttribute('aria-invalid', 'true');
      setBanner(describeError(res?.error), 'error');
      return;
    }
    pairingCodeInput.removeAttribute('aria-invalid');
    pairingCodeInput.value = '';
    autoFetchedOnOpen = false;
    await refreshStatus(
      'Extensión vinculada. Si ya tenías abierta la página de envío, recárgala para continuar.',
      'ok',
    );
  } finally {
    setControlBusy(pairBtn, false);
  }
});

fetchBtn.addEventListener('click', async () => {
  setControlBusy(fetchBtn, true);
  setBanner('Buscando intento pendiente en Algora…', 'neutral');
  try {
    const res = await chrome.runtime.sendMessage({ type: 'FETCH_PENDING' });
    if (!res?.ok) {
      await refreshStatus(describeError(res?.error), 'error');
      return;
    }
    if (res.pendingIntent) {
      await refreshStatus('Intento pendiente cargado (sin mostrar el código).', 'ok');
    } else {
      await refreshStatus('No hay ningún intento pendiente en el puente local.', 'neutral');
    }
  } finally {
    setControlBusy(fetchBtn, false);
  }
});

unlinkBtn.addEventListener('click', async () => {
  setControlBusy(unlinkBtn, true);
  setBanner('Desvinculando extensión…', 'neutral');
  try {
    const res = await chrome.runtime.sendMessage({ type: 'UNLINK' });
    autoFetchedOnOpen = false;
    if (!res?.ok) {
      if (res?.localCleared) {
        await refreshStatus(describeError(res?.error || 'UNLINK_UNCONFIRMED'), 'error');
      } else {
        setBanner(describeError(res?.error), 'error');
      }
      return;
    }
    if (res.serverRevoked) {
      await refreshStatus('Extensión desvinculada: revocación confirmada por Algora y sesión local eliminada.', 'neutral');
    } else {
      await refreshStatus(
        'Sesión local eliminada. No había sesión activa en este navegador; comprueba el estado en Ajustes → Juez oficial.',
        'neutral',
      );
    }
  } finally {
    setControlBusy(unlinkBtn, false);
  }
});

reloadTabBtn.addEventListener('click', async () => {
  if (!Number.isInteger(currentTabId)) {
    reloadTabHint.textContent =
      'Recarga manualmente la pestaña del juez con F5 (o Ctrl+R) y vuelve a abrir la extensión.';
    return;
  }
  reloadTabBtn.disabled = true;
  try {
    await chrome.tabs.reload(currentTabId);
    setBanner('Pestaña recargada. Vuelve a abrir la extensión cuando cargue el formulario.', 'ok');
  } catch {
    reloadTabHint.textContent =
      'No se pudo recargar automáticamente desde la extensión. Recarga la pestaña con F5 (o Ctrl+R) y vuelve a abrirla.';
    setBanner('Recarga manualmente la pestaña del juez (F5 / Ctrl+R).', 'neutral');
    reloadTabBtn.disabled = false;
  }
});

confirmDisclosure.addEventListener('change', updateDeliverButtonState);

deliverBtn.addEventListener('click', async () => {
  if (!currentPending || !Number.isInteger(currentTabId) || !confirmDisclosure.checked) {
    return;
  }
  setControlBusy(deliverBtn, true);
  setBanner('Preparando el formulario en esta pestaña…', 'neutral');
  try {
    const res = await chrome.runtime.sendMessage({
      type: 'DELIVER_INTENT',
      intentId: currentPending.intentId,
      tabId: currentTabId,
      acknowledgeDisclosure: true,
    });
    if (!res?.ok) {
      await refreshStatus(describeError(res?.error), 'error');
      return;
    }
    confirmDisclosure.checked = false;
    await refreshStatus(
      'Formulario preparado. Revísalo y pulsa Enviar manualmente cuando decidas.',
      'ok',
    );
  } finally {
    deliverBtn.removeAttribute('aria-busy');
    updateDeliverButtonState();
  }
});

void refreshStatus(undefined, undefined, { allowAutoFetch: true }).finally(() => {
  document.body.dataset.popupReady = 'true';
});
