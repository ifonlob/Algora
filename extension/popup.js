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
const fallbackNotice = document.getElementById('fallback-notice');
const candidateNotice = document.getElementById('candidate-notice');
const intentPanel = document.getElementById('intent-panel');
const intentIdEl = document.getElementById('intent-id');
const intentProblemEl = document.getElementById('intent-problem');
const intentLangEl = document.getElementById('intent-lang');
const intentTitleEl = document.getElementById('intent-title');
const confirmDisclosure = document.getElementById('confirm-disclosure');
const deliverBtn = document.getElementById('deliver-btn');

let currentTabId = undefined;
let currentPending = null;
let currentTabReady = false;
let currentActiveProblemId = null;

const ERROR_MESSAGES = {
  STORAGE_ACCESS_LEVEL_FAILED:
    'No se pudo proteger el almacenamiento de la extensión. Operación bloqueada.',
  BRIDGE_UNREACHABLE: 'No se pudo conectar con el puente local de Algora.',
  SESSION_CLEARED: 'La sesión caducó o fue rechazada por el puente. Se limpió la memoria local.',
  NOT_PAIRED: 'Primero vincula la extensión con un código de emparejamiento.',
  INVALID_PAIRING_CODE: 'El código de emparejamiento no es válido o ya se usó.',
  TAB_NOT_FORM_READY: 'La pestaña actual no tiene un formulario de envío listo.',
  PENDING_INTENT_MISMATCH:
    'El intento pendiente no coincide con el problema de esta pestaña. No se consumió el intento.',
  PAIR_EPOCH_MISMATCH:
    'La sesión del puente no coincide con la respuesta recibida. Entrega cancelada.',
  RESPONSE_TOO_LARGE:
    'La respuesta del puente superó el tamaño máximo permitido. Operación cancelada.',
  DISCLOSURE_REQUIRED: 'Debes confirmar que leíste el aviso antes de rellenar.',
  DOCUMENT_CHANGED_AFTER_CLAIM:
    'La página cambió durante la operación; el intento no se reintentará automáticamente.',
  DELIVERY_FAILED_CLAIM_NOT_RETRIED:
    'No se pudo entregar al formulario. El intento consumido no se reintentará.',
  DIGEST_MISMATCH: 'La integridad del código no coincide. Entrega cancelada.',
};

function setBanner(text, tone = 'neutral') {
  statusBanner.textContent = text;
  statusBanner.classList.remove('is-ok', 'is-error');
  if (tone === 'ok') statusBanner.classList.add('is-ok');
  if (tone === 'error') statusBanner.classList.add('is-error');
}

function formatExpiry(iso) {
  if (!iso) return '—';
  const date = new Date(iso);
  if (!Number.isFinite(date.getTime())) return '—';
  return date.toLocaleString('es-ES', {
    day: '2-digit',
    month: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
  });
}

function describeError(code) {
  return ERROR_MESSAGES[code] || `No se pudo completar la operación (${code || 'error'}).`;
}

function updateDeliverButtonState() {
  const matchesProblem = Boolean(
    currentPending &&
      currentActiveProblemId &&
      currentPending.problemId === currentActiveProblemId,
  );
  deliverBtn.disabled = !(
    matchesProblem &&
    currentTabReady &&
    Number.isInteger(currentTabId) &&
    confirmDisclosure.checked
  );
}

function renderTabState(activeTab) {
  fallbackNotice.hidden = true;
  candidateNotice.hidden = true;
  currentTabReady = false;
  currentActiveProblemId = activeTab?.problemId ?? null;

  if (!activeTab) {
    tabStateText.textContent =
      'Sin página de envío detectada en esta pestaña (si ya estaba abierta antes de vincular, recárgala).';
    return;
  }

  switch (activeTab.pageState) {
    case 'FORM_READY':
      currentTabReady = true;
      tabStateText.textContent = `Formulario listo para problema ${activeTab.problemId || '—'}.`;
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
      tabStateText.textContent = `Página de envío detectada (${activeTab.remoteId || '—'}).`;
      const parts = [`Candidato registrado: ${activeTab.remoteId || '—'}.`];
      if (activeTab.changeReport) {
        parts.push(`Diagnóstico local previo: ${activeTab.changeReport}.`);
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
    pairExpiryEl.textContent = formatExpiry(status.expiresAt);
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
    intentLangEl.textContent = currentPending.language;
    intentTitleEl.textContent = currentPending.title || '—';
  } else {
    intentPanel.hidden = true;
    confirmDisclosure.checked = false;
  }

  renderTabState(status.activeTab || null);
  updateDeliverButtonState();
}

async function resolveActiveTabId() {
  try {
    const tabs = await chrome.tabs.query({ active: true, currentWindow: true });
    if (Array.isArray(tabs) && Number.isInteger(tabs[0]?.id)) {
      currentTabId = tabs[0].id;
    }
  } catch {
    currentTabId = undefined;
  }
}

async function refreshStatus(bannerText, bannerTone) {
  await resolveActiveTabId();
  const payload = currentTabId !== undefined ? { type: 'STATUS', tabId: currentTabId } : { type: 'STATUS' };
  const result = await chrome.runtime.sendMessage(payload);
  if (!result?.ok) {
    setBanner(describeError(result?.error), 'error');
    return;
  }
  renderStatus(result);
  if (bannerText) {
    setBanner(bannerText, bannerTone || 'neutral');
  } else if (result.paired) {
    setBanner('Extensión vinculada al puente local.', 'ok');
  } else {
    setBanner('Sin vincular. Introduce el código de un uso generado en Algora.', 'neutral');
  }
}

pairForm.addEventListener('submit', async (event) => {
  event.preventDefault();
  const code = pairingCodeInput.value.trim();
  if (!code) {
    setBanner('Introduce un código de emparejamiento válido.', 'error');
    pairingCodeInput.focus();
    return;
  }
  pairBtn.disabled = true;
  try {
    const res = await chrome.runtime.sendMessage({ type: 'PAIR', pairingCode: code });
    if (!res?.ok) {
      setBanner(describeError(res?.error), 'error');
      return;
    }
    pairingCodeInput.value = '';
    await refreshStatus('Extensión vinculada correctamente.', 'ok');
  } finally {
    pairBtn.disabled = false;
  }
});

fetchBtn.addEventListener('click', async () => {
  fetchBtn.disabled = true;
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
    fetchBtn.disabled = false;
  }
});

unlinkBtn.addEventListener('click', async () => {
  unlinkBtn.disabled = true;
  try {
    const res = await chrome.runtime.sendMessage({ type: 'UNLINK' });
    if (!res?.ok) {
      setBanner(describeError(res?.error), 'error');
      return;
    }
    await refreshStatus('Extensión desvinculada y sesión local eliminada.', 'neutral');
  } finally {
    unlinkBtn.disabled = false;
  }
});

confirmDisclosure.addEventListener('change', updateDeliverButtonState);

deliverBtn.addEventListener('click', async () => {
  if (!currentPending || !Number.isInteger(currentTabId) || !confirmDisclosure.checked) {
    return;
  }
  deliverBtn.disabled = true;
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
    updateDeliverButtonState();
  }
});

void refreshStatus();
