import { useEffect, useRef, useState } from 'react';
import {
  ArrowDownToLine, CheckCircle2, Copy, ExternalLink, Hash, Link2, Loader2, RefreshCw, SearchCheck, Send, ShieldAlert, XCircle,
} from 'lucide-react';
import { api, ApiError, download, message, stored, writeStored } from './api';
import { isAutonomousDesktop, openExternalUrl } from './desktopRuntime';
import { languages } from './languages';
import type {
  Dashboard, JudgeBridgeStatus, JudgeConfirmResult, JudgeIntent, JudgeIntentState, JudgeStatus,
  Language, Official, ReviewRating, Revision, Verdict,
} from './types';
import { Chip, dateInput, Notice } from './ui';

type Submission = {
  revisionId: string;
  sessionId: string | null;
  clientOperationId: string;
  date: string;
  language?: Language;
  codeSha256?: string;
  sendUrl?: string;
  intent?: JudgeIntent;
};

const REMOTE_ID_RE = /^[1-9][0-9]{0,15}$/;
const SEND_URL_PREFIX = 'https://aceptaelreto.com/problem/send.php?id=';
const SUBMISSION_URL_PREFIX = 'https://aceptaelreto.com/problem/submission.php?id=';
const VERDICTS: ReadonlyArray<Verdict> = ['AC', 'WA', 'PE', 'CE', 'RTE', 'TLE', 'MLE', 'RF', 'OTRO'];
const REVIEW_RATINGS: ReadonlyArray<{ value: ReviewRating; label: string }> = [
  { value: 'AGAIN', label: 'Otra vez · No pude recordar el enfoque' },
  { value: 'HARD', label: 'Difícil · Lo recordé con dificultad' },
  { value: 'GOOD', label: 'Bien · Lo recordé con algo de esfuerzo' },
  { value: 'EASY', label: 'Fácil · Lo recordé con facilidad' },
];
const INTENT_STATE_LABEL: Record<JudgeIntentState, string> = {
  PREPARED: 'Preparado',
  CLAIMED: 'En preparación',
  OBSERVED: 'Envío observado',
  CANDIDATE: 'Candidato vinculado',
  RECONCILE: 'Pendiente de conciliar',
  POLLING: 'Consultando estado',
  DECLARED: 'Declarado',
  CANCELED: 'Seguimiento cancelado',
  EXPIRED: 'Expirado',
  FAILED: 'Fallido',
};

function isTerminalState(state: JudgeIntentState): boolean {
  return state === 'DECLARED' || state === 'CANCELED' || state === 'EXPIRED' || state === 'FAILED';
}

function formatVerdictRaw(raw: string | null): string | null {
  if (!raw) return null;
  if (raw === 'OL') return 'OLE';
  if (raw === 'IR') return 'IE';
  if (raw === 'TL') return 'TLE';
  if (raw === 'ML') return 'MLE';
  return raw;
}

function isMetricVerdict(verdict: string | null): boolean {
  return verdict === 'AC' || verdict === 'PE' || verdict === 'WA';
}

const AUTO_SUBMIT_PRE_AUTH_PHASES = new Set([
  'AUTO_SUBMIT_PREPARED',
  'BG_TAB_OPENING',
  'FORM_RECOGNIZED',
  'INTEGRITY_VERIFIED',
]);
const AUTO_SUBMIT_POST_AUTH_PHASES = new Set([
  'AUTO_SUBMIT_AUTHORIZED',
  'AUTO_SUBMIT_DISPATCHED',
]);

function isPostAuthLocked(intent: JudgeIntent | null): boolean {
  return !!intent
    && intent.state === 'CLAIMED'
    && !!intent.observedPhase
    && AUTO_SUBMIT_POST_AUTH_PHASES.has(intent.observedPhase);
}

function isUncertainAutoSubmit(intent: JudgeIntent | null): boolean {
  return intent?.state === 'RECONCILE' && !!intent.observedPhase
    && (intent.observedPhase === 'AUTO_SUBMIT_UNCERTAIN' || AUTO_SUBMIT_POST_AUTH_PHASES.has(intent.observedPhase));
}

function isAutoSubmitActiveFlight(intent: JudgeIntent | null): boolean {
  if (!intent || intent.channel !== 'BRIDGE') return false;
  if (intent.state === 'PREPARED' && intent.observedPhase === 'AUTO_SUBMIT_PREPARED') return true;
  if (intent.state === 'CLAIMED' && !!intent.observedPhase
      && (AUTO_SUBMIT_PRE_AUTH_PHASES.has(intent.observedPhase)
          || AUTO_SUBMIT_POST_AUTH_PHASES.has(intent.observedPhase))) {
    return true;
  }
  return false;
}

function describeAutoSubmitPhase(intent: JudgeIntent): string | null {
  if (intent.state === 'PREPARED' && intent.observedPhase === 'AUTO_SUBMIT_PREPARED') {
    return 'Preparando envío…';
  }
  if (intent.state === 'CLAIMED') {
    switch (intent.observedPhase) {
      case 'AUTO_SUBMIT_PREPARED':
      case 'BG_TAB_OPENING':
        return 'Conectando con el juez en segundo plano…';
      case 'FORM_RECOGNIZED':
        return 'Formulario reconocido en ¡Acepta el reto!…';
      case 'INTEGRITY_VERIFIED':
        return 'Verificando solución e integridad SHA-256…';
      case 'AUTO_SUBMIT_AUTHORIZED':
      case 'AUTO_SUBMIT_DISPATCHED':
        return 'Enviando solución autorizada al juez…';
      default:
        return null;
    }
  }
  return null;
}

function isPageObservedPending(intent: JudgeIntent | null): boolean {
  return !!intent
    && intent.remoteEvidence === 'OBSERVED_ID'
    && intent.observedPhase === 'PAGE_VERDICT_PENDING'
    && intent.remoteVerdictRaw === 'IQ';
}

function isPageObservedVerdict(intent: JudgeIntent | null): boolean {
  return !!intent
    && intent.remoteEvidence === 'OBSERVED_ID'
    && intent.observedPhase === 'PAGE_VERDICT_OBSERVED'
    && !!intent.remoteVerdict;
}

function safeSendUrl(candidate: string | undefined, fallback: string): string {
  return candidate && candidate.startsWith(SEND_URL_PREFIX)
    && REMOTE_ID_RE.test(candidate.slice(SEND_URL_PREFIX.length))
    ? candidate
    : fallback;
}

function describeCloseStatus(closedSessionId: string | null, closeReason: string | null): string {
  if (closedSessionId || closeReason === 'CLOSED') {
    return 'La sesión actual se ha cerrado con la revisión enviada.';
  }
  switch (closeReason) {
    case 'PAUSED':
      return 'La sesión está pausada y NO se ha cerrado.';
    case 'ALREADY_CLOSED':
      return 'La sesión ya estaba cerrada y NO se ha modificado.';
    case 'CHRONOLOGY_INELIGIBLE':
      return 'La sesión no era elegible por cronología y NO se ha cerrado.';
    case 'NO_CODE':
      return 'La revisión enviada no tiene código utilizable y la sesión NO se ha cerrado.';
    case 'OTHER_PROBLEM':
      return 'La sesión pertenecía a otro reto y NO se ha cerrado.';
    case 'NOT_AC':
      return 'El veredicto no es AC; la sesión NO se ha cerrado.';
    case 'REPLAY':
      return 'Confirmación ya registrada anteriormente (sin cambios adicionales en sesiones).';
    case 'NO_SESSION':
      return 'No se atribuye a ninguna sesión.';
    default:
      return 'No se confirmó el cierre de la sesión.';
  }
}

function readTabPointer(key: string): string | null {
  try {
    return sessionStorage.getItem(key);
  } catch {
    return null;
  }
}

function writeTabPointer(key: string, value: string): boolean {
  try {
    sessionStorage.setItem(key, value);
    return true;
  } catch {
    return false;
  }
}

function removeTabPointer(key: string) {
  try {
    sessionStorage.removeItem(key);
  } catch {
    /* Sin sessionStorage, el estado en memoria sigue limpio. */
  }
}

function readLastPointer(key: string): string | null {
  try {
    return localStorage.getItem(key);
  } catch {
    return null;
  }
}

function removeIfMatches(key: string, opId: string) {
  try {
    if (localStorage.getItem(key) === opId) localStorage.removeItem(key);
  } catch {
    /* Sin almacenamiento, no hay puntero que limpiar. */
  }
}

export function JudgeActions({ id, generation, language, code, sessionId, review, disabled, judgeStatus, onOfficial, onServicesChange }: {
  id: number; generation: string; language: Language; code: string; sessionId: string | null;
  review: boolean; disabled: boolean; judgeStatus?: JudgeStatus; onOfficial: () => void;
  onServicesChange?: () => void;
}) {
  const base = `/problems/${id}`;
  const scope = review ? sessionId ?? 'review' : 'practice';
  const opPrefix = `algora:judge-op:${generation}:${id}:${language}:${scope}:`;
  const tabPointerKey = `algora:judge-tab:${generation}:${id}:${language}:${scope}`;
  const lastPointerKey = `algora:judge-last:${generation}:${id}:${language}:${scope}`;
  const legacyKey = `algora:submission:${generation}:${id}:${language}:${scope}`;

  const loadInitialSubmission = (): Submission | null => {
    const tabOp = readTabPointer(tabPointerKey);
    if (tabOp) {
      const fromTab = stored<Submission | null>(opPrefix + tabOp, null);
      if (fromTab) return fromTab;
    }
    const lastOp = readLastPointer(lastPointerKey);
    if (lastOp) {
      const fromLast = stored<Submission | null>(opPrefix + lastOp, null);
      if (fromLast) return fromLast;
    }
    return stored<Submission | null>(legacyKey, null);
  };

  const [last, setLast] = useState<Submission | null>(loadInitialSubmission);
  const lastSnapshotRef = useRef<{ revisionId: string; code: string } | null>(null);
  const [selected, setSelected] = useState<{ submission: Submission | null; code: string }>();
  const [verdict, setVerdict] = useState<Verdict>('AC');
  const [date, setDate] = useState(dateInput);
  const [reference, setReference] = useState('Confirmación manual desde el editor');
  const [remoteInput, setRemoteInput] = useState('');
  const [remoteError, setRemoteError] = useState('');
  const [attested, setAttested] = useState(false);
  const [reflection, setReflection] = useState('');
  const [autonomous, setAutonomous] = useState(false);
  const [scheduleReview, setScheduleReview] = useState(false);
  const [reviewRating, setReviewRating] = useState<ReviewRating | ''>('');
  const [status, setStatus] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const [bridgePaired, setBridgePaired] = useState(false);
  const [bridgeAutoReady, setBridgeAutoReady] = useState(false);
  const [wakeSlowHint, setWakeSlowHint] = useState(false);
  const [wakeAttempt, setWakeAttempt] = useState(0);
  const [blockingRecovery, setBlockingRecovery] = useState<JudgeIntent | null>(null);
  const sendingRef = useRef(false);
  const prepareBusyRef = useRef(false);
  const chooseBusyRef = useRef(false);
  const reconcileBusyRef = useRef(false);
  const notSentBtnRef = useRef<HTMLButtonElement>(null);
  const noSubCancelBtnRef = useRef<HTMLButtonElement>(null);
  const noSubFocusPendingRef = useRef<'open' | 'cancel' | null>(null);
  const [confirmingNoSubmission, setConfirmingNoSubmission] = useState(false);
  const bridgeSeqRef = useRef(0);
  const suggestedVerdictRef = useRef<string | null>(null);
  const userEditedVerdictRef = useRef(false);
  const dialog = useRef<HTMLDialogElement>(null);
  const dialogReturnFocusRef = useRef<HTMLElement | null>(null);
  const shouldRestoreFocusRef = useRef(false);
  const confirmTriggerRef = useRef<HTMLButtonElement>(null);
  const sendTriggerRef = useRef<HTMLButtonElement>(null);
  const pendingPrepareRef = useRef<{ key: string; clientOperationId: string } | null>(null);
  const confirmOpRef = useRef<{ key: string; clientOperationId: string } | null>(null);
  const write = { generation, method: 'POST' };
  const defaultUrl = `${SEND_URL_PREFIX}${id}`;

  function closeDialogAndRestoreFocus() {
    if (dialog.current?.open) {
      dialog.current.close();
    }
    shouldRestoreFocusRef.current = true;
  }

  useEffect(() => {
    if (!selected && dialog.current?.open) {
      closeDialogAndRestoreFocus();
    }
    if (!selected && !busy && shouldRestoreFocusRef.current) {
      shouldRestoreFocusRef.current = false;
      const target = dialogReturnFocusRef.current;
      dialogReturnFocusRef.current = null;
      for (const el of [target, confirmTriggerRef.current, sendTriggerRef.current]) {
        if (
          el
          && el !== document.body
          && el.isConnected
          && el.matches('button, a[href], input, select, textarea, [tabindex]')
          && !(el as HTMLButtonElement).disabled
        ) {
          el.focus();
          break;
        }
      }
    }
  }, [selected, busy]);

  function refreshBridgeStatus() {
    if (!judgeStatus?.assist) {
      setBridgePaired(false);
      setBridgeAutoReady(false);
      return;
    }
    const seq = ++bridgeSeqRef.current;
    void api<JudgeBridgeStatus>('/judge/bridge/pair')
      .then(info => {
        if (bridgeSeqRef.current !== seq) return;
        const paired = !!info.enabled && !!info.paired;
        setBridgePaired(paired);
        setBridgeAutoReady(paired && !!info.autoSubmit && !!info.backgroundTab && !!info.verdictObserve);
      })
      .catch(() => {
        if (bridgeSeqRef.current !== seq) return;
        setBridgePaired(false);
        setBridgeAutoReady(false);
      });
  }

  useEffect(() => {
    if (!judgeStatus?.assist) {
      setBridgePaired(false);
      setBridgeAutoReady(false);
      return;
    }
    const requestAutoPair = () => {
      document.dispatchEvent(new Event('algora:judge-bridge-auto-pair'));
    };
    refreshBridgeStatus();
    requestAutoPair();
    const onFocus = () => {
      if (document.visibilityState === 'visible') {
        refreshBridgeStatus();
        requestAutoPair();
      }
    };
    const onPaired = () => { refreshBridgeStatus(); };
    window.addEventListener('focus', onFocus);
    document.addEventListener('visibilitychange', onFocus);
    document.addEventListener('algora:judge-bridge-paired', onPaired);
    return () => {
      bridgeSeqRef.current += 1;
      window.removeEventListener('focus', onFocus);
      document.removeEventListener('visibilitychange', onFocus);
      document.removeEventListener('algora:judge-bridge-paired', onPaired);
    };
  }, [judgeStatus?.assist, judgeStatus?.autoSubmit, judgeStatus?.backgroundTab, judgeStatus?.verdictObserve, generation]);

  const autoSubmitEnabled = Boolean(
    judgeStatus?.assist
    && judgeStatus?.verdictObserve
    && judgeStatus?.autoSubmit
    && judgeStatus?.backgroundTab
    && bridgePaired
    && bridgeAutoReady,
  );

  const polledIntentId = last?.intent?.id ?? null;
  const polledIntentState = last?.intent?.state ?? null;
  const polledObservedPhase = last?.intent?.observedPhase ?? null;
  useEffect(() => {
    setBlockingRecovery(null);
    if (autoSubmitEnabled) return;
    let active = true;
    void api<JudgeIntent[]>(`${base}/judge-submissions?blockingAutoSubmit=true`)
      .then(([blocking]) => {
        if (active && blocking && (isPostAuthLocked(blocking) || isUncertainAutoSubmit(blocking))) {
          setBlockingRecovery(blocking);
        }
      })
      .catch(() => { /* Un backend anterior puede no ofrecer esta recuperación. */ });
    return () => { active = false; };
  }, [autoSubmitEnabled, base, generation, polledIntentId, polledIntentState]);
  const scopeStopNotifiedRef = useRef<string | null>(null);
  const lastPolledVersionRef = useRef<string | null>(null);
  const canPollVerdictObserve = Boolean(judgeStatus?.verdictObserve)
    && last?.intent?.channel === 'BRIDGE'
    && (polledIntentState === 'CANDIDATE'
      || (polledIntentState === 'OBSERVED' && !isPageObservedVerdict(last?.intent ?? null)
        && last?.intent?.remoteEvidence !== 'WS_CONTRASTED'));
  const fastAutoPolling = isAutoSubmitActiveFlight(last?.intent ?? null)
    || (canPollVerdictObserve && last?.intent?.channel === 'BRIDGE' && autoSubmitEnabled);

  useEffect(() => {
    if (polledIntentState === 'PREPARED' && polledObservedPhase === 'AUTO_SUBMIT_PREPARED') {
      const timer = window.setTimeout(() => setWakeSlowHint(true), 8000);
      return () => window.clearTimeout(timer);
    }
    setWakeSlowHint(false);
    return undefined;
  }, [polledIntentId, polledIntentState, polledObservedPhase, wakeAttempt]);

  useEffect(() => {
    if (!polledIntentId || !polledIntentState) return;
    const isBridgePreCandidate = (polledIntentState === 'PREPARED' || polledIntentState === 'CLAIMED')
      && last?.intent?.channel === 'BRIDGE';
    if (!isBridgePreCandidate && polledIntentState !== 'POLLING' && !canPollVerdictObserve) return;
    let active = true;
    let inFlight = false;
    const pollIntervalMs = fastAutoPolling ? 1000 : 2500;
    const timer = window.setInterval(() => {
      if (inFlight) return;
      inFlight = true;
      void api<JudgeIntent>(`/judge-submissions/${encodeURIComponent(polledIntentId)}`)
        .then(fresh => {
          if (!active) return;
          const versionKey = `${fresh.id}:${fresh.version}`;
          if (lastPolledVersionRef.current !== versionKey && fresh.state !== 'PREPARED') {
            lastPolledVersionRef.current = versionKey;
            setStatus('');
          }
          setLast(prev => {
            if (!prev || prev.intent?.id !== fresh.id || (prev.intent?.version ?? -1) >= fresh.version) return prev;
            const nextSub: Submission = { ...prev, intent: fresh };
            persistOperation(nextSub);
            return nextSub;
          });
          setSelected(prev => {
            if (!prev?.submission?.intent || prev.submission.intent.id !== fresh.id) return prev;
            if (prev.submission.intent.version >= fresh.version) return prev;
            return { ...prev, submission: { ...prev.submission, intent: fresh } };
          });
          if (fresh.observedRemoteId) {
            setRemoteInput(prev => prev || fresh.observedRemoteId || '');
          }
          const hasSuggestedVerdict =
            (fresh.remoteEvidence === 'WS_CONTRASTED' || isPageObservedVerdict(fresh))
            && !!fresh.remoteVerdict;
          if (hasSuggestedVerdict
              && !userEditedVerdictRef.current
              && suggestedVerdictRef.current !== `${fresh.id}:${fresh.version}`) {
            suggestedVerdictRef.current = `${fresh.id}:${fresh.version}`;
            setVerdict(fresh.remoteVerdict!);
          }
          if ((fresh.remoteErrorCode === 'http_403' || fresh.remoteErrorCode === 'http_429')
              && scopeStopNotifiedRef.current !== `${fresh.id}:${fresh.version}`) {
            scopeStopNotifiedRef.current = `${fresh.id}:${fresh.version}`;
            onServicesChange?.();
          }
        })
        .catch(() => { /* Ignorar errores transitorios de sondeo local. */ })
        .finally(() => { inFlight = false; });
    }, pollIntervalMs);
    return () => { active = false; window.clearInterval(timer); };
  }, [polledIntentId, polledIntentState, last?.intent?.channel, canPollVerdictObserve, fastAutoPolling, onServicesChange]);

  function persistOperation(submission: Submission): boolean {
    const okOp = writeStored(opPrefix + submission.clientOperationId, submission);
    writeTabPointer(tabPointerKey, submission.clientOperationId);
    try {
      localStorage.setItem(lastPointerKey, submission.clientOperationId);
    } catch {
      return false;
    }
    return okOp;
  }

  function clearOperation(submission: Submission) {
    try {
      localStorage.removeItem(opPrefix + submission.clientOperationId);
    } catch {
      /* Sin almacenamiento, el estado ya quedó limpio. */
    }
    if (readTabPointer(tabPointerKey) === submission.clientOperationId) {
      removeTabPointer(tabPointerKey);
    }
    removeIfMatches(lastPointerKey, submission.clientOperationId);
    try {
      const legacy = stored<Submission | null>(legacyKey, null);
      if (legacy?.clientOperationId === submission.clientOperationId) localStorage.removeItem(legacyKey);
    } catch {
      /* Ignorar errores de almacenamiento. */
    }
  }

  function prepareOperationId(source: string): string {
    const key = `${id}:${language}:${sessionId ?? ''}:${source}`;
    if (pendingPrepareRef.current?.key === key) {
      return pendingPrepareRef.current.clientOperationId;
    }
    const clientOperationId = crypto.randomUUID();
    pendingPrepareRef.current = { key, clientOperationId };
    return clientOperationId;
  }

  function confirmOperationId(fingerprint: string): string {
    if (confirmOpRef.current?.key === fingerprint) {
      return confirmOpRef.current.clientOperationId;
    }
    const clientOperationId = crypto.randomUUID();
    confirmOpRef.current = { key: fingerprint, clientOperationId };
    return clientOperationId;
  }

  async function resolveSnapshotCode(submission: Submission): Promise<string | null> {
    const snapshot = lastSnapshotRef.current;
    if (snapshot?.revisionId === submission.revisionId) return snapshot.code;
    const rev = await api<Revision>(`${base}/revisions/${encodeURIComponent(submission.revisionId)}`);
    if (!rev || rev.id !== submission.revisionId || rev.code == null) return null;
    lastSnapshotRef.current = { revisionId: rev.id, code: rev.code };
    return rev.code;
  }

  async function handleDownloadSnapshot() {
    if (!last || busy) return;
    setError('');
    try {
      const source = await resolveSnapshotCode(last);
      if (source == null) {
        setError('No se pudo recuperar el código de esa revisión. Comprueba Historial.');
        return;
      }
      const targetLang = last.intent?.language ?? last.language ?? language;
      download(languages[targetLang].file, source);
    } catch (issue) {
      setError(message(issue));
    }
  }

  async function handleCopySnapshot() {
    if (!last || busy) return;
    setError('');
    const targetLang = last.intent?.language ?? last.language ?? language;
    try {
      const source = await resolveSnapshotCode(last);
      if (source == null) {
        setError('No se pudo recuperar el código de esa revisión. Comprueba Historial.');
        return;
      }
      if (!navigator.clipboard?.writeText) {
        setError(`No se pudo copiar al portapapeles. Descarga ${languages[targetLang].file}.`);
        return;
      }
      await navigator.clipboard.writeText(source);
      setStatus(`Código de la revisión ${last.revisionId.slice(0, 8)} copiado al portapapeles. El juez no certifica qué código recibió.`);
    } catch {
      setError(`No se pudo copiar al portapapeles. Descarga ${languages[targetLang].file}.`);
    }
  }

  function dispatchBridgeWake() {
    // Señal pura sin payload ni window.postMessage; el service worker consulta el backend autenticado.
    document.dispatchEvent(new Event('algora:judge-bridge-wake'));
  }

  function submissionFromIntent(intent: JudgeIntent): Submission {
    return {
      revisionId: intent.revisionId,
      sessionId: intent.sessionId,
      clientOperationId: intent.clientOperationId,
      date: dateInput(),
      language: intent.language,
      codeSha256: intent.codeSha256,
      sendUrl: safeSendUrl(intent.sendUrl, defaultUrl),
      intent,
    };
  }

  useEffect(() => {
    const mode = noSubFocusPendingRef.current;
    if (!mode) return;
    noSubFocusPendingRef.current = null;
    if (mode === 'open') noSubCancelBtnRef.current?.focus();
    if (mode === 'cancel') notSentBtnRef.current?.focus();
  }, [confirmingNoSubmission]);

  async function sendOneClick() {
    if (sendingRef.current || prepareBusyRef.current || !autoSubmitEnabled || busy || disabled || !code.trim()
        || isAutoSubmitActiveFlight(last?.intent ?? null) || isUncertainAutoSubmit(last?.intent ?? null)) return;
    sendingRef.current = true;
    setBusy(true); setError(''); setStatus(''); setWakeSlowHint(false);
    const source = code;
    const clientOperationId = prepareOperationId(`AUTO:${source}`);
    const track = (intent: JudgeIntent, snapshot: string | null) => {
      const submission = submissionFromIntent(intent);
      lastPolledVersionRef.current = `${intent.id}:${intent.version}`;
      setLast(submission);
      lastSnapshotRef.current = snapshot === null ? null : { revisionId: submission.revisionId, code: snapshot };
      return persistOperation(submission);
    };
    try {
      const intent = await api<JudgeIntent>(`${base}/judge-submissions`, {
        ...write,
        data: {
          clientOperationId,
          code: source,
          language,
          sessionId: sessionId ?? null,
          channel: 'BRIDGE',
          autoSubmit: true,
        },
      });
      pendingPrepareRef.current = null;
      if (!track(intent, source)) {
        setError('No se pudo recordar el envío al recargar. La revisión está en Historial.');
      }
      dispatchBridgeWake();
    } catch (issue) {
      setError(message(issue));
      if (issue instanceof ApiError && issue.status === 409 && issue.code === 'envio_auto_en_curso') {
        try {
          const [blocking] = await api<JudgeIntent[]>(`${base}/judge-submissions?blockingAutoSubmit=true`);
          if (blocking) track(blocking, null);
        } catch {
          /* Conservar el conflicto original si no se puede recuperar el intento. */
        }
      }
      if (issue instanceof ApiError && (issue.status === 403 || issue.status === 409)) {
        refreshBridgeStatus();
        onServicesChange?.();
      }
    } finally {
      sendingRef.current = false;
      setBusy(false);
    }
  }

  async function refreshIntentAfterConflict(submission: Submission) {
    if (!submission.intent) return;
    try {
      const latest = await api<JudgeIntent>(`/judge-submissions/${encodeURIComponent(submission.intent.id)}`);
      const updatedSubmission: Submission = { ...submission, intent: latest };
      setLast(prev => (prev?.intent?.id === latest.id && (prev.intent?.version ?? -1) < latest.version ? updatedSubmission : prev));
      setSelected(prev => (prev?.submission?.intent?.id === latest.id && prev.submission.intent.version < latest.version
        ? { ...prev, submission: updatedSubmission } : prev));
      persistOperation(updatedSubmission);
    } catch {
      /* Conservar el error original de conflicto. */
    }
  }

  async function cancelLiveIntent(submission: Submission) {
    const intent = submission.intent;
    if (!intent || busy || isTerminalState(intent.state) || isPostAuthLocked(intent)) return;
    setBusy(true); setError('');
    try {
      const canceled = await api<JudgeIntent>(`/judge-submissions/${encodeURIComponent(intent.id)}`, {
        generation,
        method: 'DELETE',
      });
      clearOperation(submission);
      setLast(null);
      lastSnapshotRef.current = null;
      setWakeSlowHint(false);
      setStatus(`Seguimiento cancelado (${INTENT_STATE_LABEL[canceled.state]}). No se realizó ningún envío ni se borró la revisión ${intent.revisionId.slice(0, 8)}.`);
    } catch (issue) {
      if (issue instanceof ApiError && issue.status === 409) {
        await refreshIntentAfterConflict(submission);
      }
      setError(message(issue));
    } finally {
      setBusy(false);
    }
  }

  async function prepare(channel: 'D_PLUS' | 'BRIDGE' = 'D_PLUS') {
    if (prepareBusyRef.current || sendingRef.current) return;
    prepareBusyRef.current = true;
    setBusy(true); setError(''); setStatus('');
    const source = code;
    const clientOperationId = prepareOperationId(`${channel}:${source}`);
    // En el shell autónomo (Tauri 2) no abrimos pestañas dentro de Algora; delegamos al navegador externo.
    const autonomous = isAutonomousDesktop();
    const tab = autonomous ? null : window.open('about:blank', '_blank');
    if (tab) tab.opener = null;
    try {
      let submission: Submission;
      try {
        const intent = await api<JudgeIntent>(`${base}/judge-submissions`, {
          ...write,
          data: {
            clientOperationId,
            code: source,
            language,
            sessionId: sessionId ?? null,
            channel,
          },
        });
        submission = {
          revisionId: intent.revisionId,
          sessionId: intent.sessionId,
          clientOperationId: intent.clientOperationId,
          date: dateInput(),
          language: intent.language,
          codeSha256: intent.codeSha256,
          sendUrl: safeSendUrl(intent.sendUrl, defaultUrl),
          intent,
        };
      } catch (issue) {
        // Fallback limpio solo si el backend aún no expone el contrato J-03.
        if (channel === 'D_PLUS' && issue instanceof ApiError && (issue.status === 404 || issue.status === 405)) {
          const revision = await api<Revision>(`${base}/revisions`, {
            ...write,
            data: { language, code: source, name: 'Código preparado para el juez' },
          });
          submission = {
            revisionId: revision.id,
            sessionId,
            clientOperationId,
            date: dateInput(),
            language,
            sendUrl: defaultUrl,
          };
        } else {
          throw issue;
        }
      }
      pendingPrepareRef.current = null;
      lastPolledVersionRef.current = submission.intent ? `${submission.intent.id}:${submission.intent.version}` : null;
      setLast(submission);
      lastSnapshotRef.current = { revisionId: submission.revisionId, code: source };
      if (!persistOperation(submission)) {
        setError('No se pudo recordar el envío al recargar. La revisión está en Historial.');
      }
      const targetUrl = safeSendUrl(submission.sendUrl, defaultUrl);
      let externalOpenFailed = false;
      if (autonomous) {
        externalOpenFailed = !(await openExternalUrl(targetUrl));
      } else if (tab && !tab.closed) {
        tab.location.replace(targetUrl);
      }
      const shaLabel = submission.codeSha256 ? ` · SHA-256 ${submission.codeSha256.slice(0, 12)}` : '';
      const channelHint = externalOpenFailed
        ? 'No se pudo abrir automáticamente el navegador externo; usa el enlace «Abrir juez».'
        : channel === 'BRIDGE'
          ? 'Abre el popup de Algora Judge Bridge en esa pestaña para autorrellenar el formulario y pulsa Enviar manualmente.'
          : 'Completa el envío manualmente en Acepta el Reto.';
      setStatus(`Revisión ${submission.revisionId.slice(0, 8)}${shaLabel} preparada (${languages[language].label}). ${channelHint} El juez no certifica qué código recibió.`);
      if (externalOpenFailed) {
        setError('No se pudo abrir el navegador externo configurado. Comprueba tus ajustes o abre el enlace manualmente.');
      }
    } catch (issue) {
      tab?.close();
      setError(message(issue));
    } finally {
      prepareBusyRef.current = false;
      setBusy(false);
    }
  }

  async function choose(submission: Submission | null) {
    if (chooseBusyRef.current) return;
    chooseBusyRef.current = true;
    setConfirmingNoSubmission(false);
    if (!dialog.current?.open) {
      const active = document.activeElement;
      dialogReturnFocusRef.current = active instanceof HTMLElement
        && active !== document.body
        && !dialog.current?.contains(active)
        ? active
        : null;
    }
    setBusy(true); setError(''); setStatus('');
    setVerdict('AC');
    userEditedVerdictRef.current = false;
    setDate(submission?.date ?? dateInput());
    setReference('Confirmación manual desde el editor');
    setRemoteError('');
    setAttested(false);
    setReflection('');
    setAutonomous(false);
    setScheduleReview(false);
    setReviewRating('');
    confirmOpRef.current = null;
    try {
      let current = submission;
      if (current?.intent) {
        try {
          const refreshed = await api<JudgeIntent>(`/judge-submissions/${encodeURIComponent(current.intent.id)}`);
          current = {
            ...current,
            intent: refreshed,
            revisionId: refreshed.revisionId,
            language: refreshed.language,
            codeSha256: refreshed.codeSha256,
            sendUrl: safeSendUrl(refreshed.sendUrl, defaultUrl),
          };
          setLast(current);
          persistOperation(current);
        } catch (issue) {
          if (issue instanceof ApiError && issue.status === 404) {
            setError('No se encontró ese intento en el servidor. Puedes registrar el resultado manualmente.');
          }
          // En errores transitorios se conserva la instantánea local congelada.
        }
      }
      const revision = current ? await api<Revision>(
        `${base}/revisions/${encodeURIComponent(current.revisionId)}`) : null;
      if (current && (!revision || revision.language !== (current.intent?.language ?? current.language ?? language)
          || revision.code == null)) {
        setError('No se pudo comprobar el código enviado. Comprueba la revisión en Historial.');
        return;
      }
      setRemoteInput(current?.intent?.observedRemoteId ?? '');
      if ((current?.intent?.remoteEvidence === 'WS_CONTRASTED' || isPageObservedVerdict(current?.intent ?? null))
          && current?.intent?.remoteVerdict) {
        suggestedVerdictRef.current = `${current.intent.id}:${current.intent.version}`;
        setVerdict(current.intent.remoteVerdict);
      }
      setSelected({ submission: current, code: revision?.code ?? code });
      if (!dialog.current?.open) {
        dialog.current?.showModal();
      }
    } catch (issue) {
      setError(message(issue));
    } finally {
      chooseBusyRef.current = false;
      setBusy(false);
    }
  }

  async function reconcileRemoteId(noSubmission = false) {
    const intent = selected?.submission?.intent;
    if (!intent || busy || reconcileBusyRef.current || isTerminalState(intent.state)) return;
    const candidate = remoteInput.trim();
    if (!noSubmission && !REMOTE_ID_RE.test(candidate)) {
      setRemoteError('Introduce un identificador numérico válido sin ceros iniciales (ejemplo: 7654321).');
      return;
    }
    reconcileBusyRef.current = true;
    setBusy(true); setRemoteError(''); setError('');
    try {
      const updated = await api<JudgeIntent>(`/judge-submissions/${encodeURIComponent(intent.id)}/reconcile`, {
        ...write,
        data: { version: intent.version, ...(noSubmission ? { noSubmission: true } : { remoteId: candidate }) },
      });
      const updatedSubmission: Submission = {
        ...selected.submission!,
        intent: updated,
        codeSha256: updated.codeSha256,
      };
      confirmOpRef.current = null;
      if (noSubmission) {
        clearOperation(selected.submission!);
        setLast(null);
        lastSnapshotRef.current = null;
        setWakeSlowHint(false);
        setSelected(undefined);
        closeDialogAndRestoreFocus();
        setStatus('Conciliación cerrada: confirmaste que el envío no figura en el historial del juez.');
      } else {
        setLast(updatedSubmission);
        setSelected({ ...selected, submission: updatedSubmission });
        persistOperation(updatedSubmission);
      }
    } catch (issue) {
      if (issue instanceof ApiError && issue.status === 409) {
        try {
          const latest = await api<JudgeIntent>(`/judge-submissions/${encodeURIComponent(intent.id)}`);
          const updatedSubmission: Submission = { ...selected.submission!, intent: latest };
          setLast(updatedSubmission);
          setSelected({ ...selected, submission: updatedSubmission });
          persistOperation(updatedSubmission);
        } catch {
          /* Conservar el error original de conflicto. */
        }
      }
      setError(message(issue));
    } finally {
      reconcileBusyRef.current = false;
      setBusy(false);
    }
  }

  async function cancelIntent() {
    const submission = selected?.submission;
    const intent = submission?.intent;
    if (!submission || !intent || busy || isTerminalState(intent.state) || isPostAuthLocked(intent)) return;
    setBusy(true); setError('');
    try {
      const canceled = await api<JudgeIntent>(`/judge-submissions/${encodeURIComponent(intent.id)}`, {
        generation,
        method: 'DELETE',
      });
      clearOperation(submission);
      setLast(null);
      lastSnapshotRef.current = null;
      setSelected(undefined);
      closeDialogAndRestoreFocus();
      setStatus(`Seguimiento cancelado (${INTENT_STATE_LABEL[canceled.state]}). No se borró el envío en Acepta el Reto ni la revisión ${intent.revisionId.slice(0, 8)}.`);
    } catch (issue) {
      if (issue instanceof ApiError && issue.status === 409) {
        await refreshIntentAfterConflict(submission);
      }
      setError(message(issue));
    } finally {
      setBusy(false);
    }
  }

  // La instantánea pudo prepararse sin sesión o en una anterior (#108): si el
  // código enviado es el que está ahora en el editor, la confirmación se
  // vincula a la sesión actual; en otro caso se conserva la sesión original.
  function linkedSessionId(submission: Submission | null, sentCode: string) {
    return sessionId && sentCode === code ? sessionId : submission?.sessionId ?? null;
  }

  async function verifyManualCloseStatus(expectedSessionId: string | null, expectedClose: boolean): Promise<string> {
    if (!expectedClose || !expectedSessionId) return 'No se atribuye a una nueva sesión.';
    try {
      const dashboard = await api<Dashboard>('/dashboard');
      if (dashboard.active?.id === expectedSessionId) {
        return dashboard.active.pausedAt
          ? 'La sesión está pausada y NO se ha cerrado.'
          : 'La sesión sigue abierta.';
      }
      return 'La sesión actual se ha cerrado con la revisión enviada.';
    } catch {
      return 'No se pudo comprobar si la sesión se cerró. Recarga la página para verificarlo.';
    }
  }

  async function confirm() {
    if (busy || !selected) return;
    const activeIntent = selected.submission?.intent;
    const trimmedRemote = remoteInput.trim();
    if (activeIntent) {
      if (!attested) {
        setError('Debes confirmar que revisaste el veredicto en Acepta el Reto.');
        return;
      }
      if (trimmedRemote && !REMOTE_ID_RE.test(trimmedRemote)) {
        setRemoteError('Introduce un identificador numérico válido sin ceros iniciales o déjalo vacío.');
        return;
      }
    }
    setBusy(true); setError(''); setRemoteError('');
    try {
      if (activeIntent && selected.submission) {
        if (isTerminalState(activeIntent.state)) {
          setError(`Este intento ya está en estado terminal (${INTENT_STATE_LABEL[activeIntent.state]}).`);
          return;
        }
        const effectiveSessionId = linkedSessionId(selected.submission, selected.code);
        const closesSession = !!sessionId && effectiveSessionId === sessionId && verdict === 'AC';
        const effectiveRef = reference.trim() || 'Confirmación manual desde el editor';
        const effectiveRating = closesSession && review && reviewRating ? reviewRating : undefined;
        const effectiveRemoteId = trimmedRemote || activeIntent.observedRemoteId || null;
        const fingerprint = JSON.stringify([
          activeIntent.id, activeIntent.version, effectiveRemoteId, verdict, date, effectiveRef,
          effectiveSessionId, closesSession, reflection, autonomous, scheduleReview, effectiveRating ?? '',
        ]);
        const clientOperationId = confirmOperationId(fingerprint);
        const result = await api<JudgeConfirmResult>(`/judge-submissions/${encodeURIComponent(activeIntent.id)}/confirm`, {
          ...write,
          data: {
            version: activeIntent.version,
            clientOperationId,
            attested: true,
            remoteId: effectiveRemoteId,
            verdict,
            date,
            reference: effectiveRef,
            sessionId: effectiveSessionId,
            ...(verdict === 'AC' && closesSession ? {
              close: true,
              reflection,
              autonomous,
              scheduleReview,
              ...(effectiveRating ? { reviewRating: effectiveRating } : {}),
            } : {}),
          },
        });
        clearOperation(selected.submission);
        confirmOpRef.current = null;
        setLast(null);
        lastSnapshotRef.current = null;
        const closeText = describeCloseStatus(result.closedSessionId, result.closeReason);
        const remoteText = result.judgeLink ? ` Envío #${result.judgeLink.remoteId} vinculado (código sin confirmar).` : '';
        const verdictText = result.official.verdict === 'AC'
          ? `Aceptación del juez (AC) registrada para la revisión ${result.official.revisionId.slice(0, 8)}.`
          : `Veredicto ${result.official.verdict} declarado para la revisión ${result.official.revisionId.slice(0, 8)}.`;
        setStatus(`${verdictText}${remoteText} ${closeText}`);
        setSelected(undefined);
        closeDialogAndRestoreFocus();
        onOfficial();
        return;
      }

      // Flujo manual heredado (cuando aún no hay intento preparado o backend sin J-03).
      let submission = selected.submission;
      if (!submission) {
        const revision = await api<Revision>(`${base}/revisions`, {
          ...write,
          data: { language, code: selected.code, name: 'Código preparado para el juez' },
        });
        submission = { revisionId: revision.id, sessionId, clientOperationId: crypto.randomUUID(), date: dateInput(), language };
        setSelected({ ...selected, submission });
      }
      const effectiveSessionId = linkedSessionId(submission, selected.code);
      const closesSession = !!sessionId && effectiveSessionId === sessionId && verdict === 'AC';
      const effectiveRating = closesSession && review && reviewRating ? reviewRating : undefined;
      const result = await api<Official>(`${base}/official`, {
        ...write,
        data: {
          revisionId: submission.revisionId,
          sessionId: effectiveSessionId,
          clientOperationId: submission.clientOperationId,
          date: submission.date,
          verdict,
          reference: reference.trim() || 'Confirmación manual desde el editor',
          ...(closesSession ? {
            reflection,
            autonomous,
            scheduleReview,
            ...(effectiveRating ? { reviewRating: effectiveRating } : {}),
          } : {}),
        },
      });
      const closeText = await verifyManualCloseStatus(effectiveSessionId, closesSession);
      clearOperation(submission);
      setLast(null);
      lastSnapshotRef.current = null;
      setStatus(`Aceptación del juez (${result.verdict}) registrada para la revisión ${result.revisionId.slice(0, 8)}. ${closeText}`);
      setSelected(undefined);
      closeDialogAndRestoreFocus();
      onOfficial();
    } catch (issue) {
      setError(message(issue));
    } finally {
      setBusy(false);
    }
  }

  const activeIntent = selected?.submission?.intent ?? null;
  const intentTerminal = !!activeIntent && isTerminalState(activeIntent.state);
  const willCloseSession = !!selected && !!sessionId
    && linkedSessionId(selected.submission, selected.code) === sessionId
    && verdict === 'AC';
  const lastTargetUrl = safeSendUrl(last?.sendUrl, defaultUrl);
  const lastFile = languages[last?.intent?.language ?? last?.language ?? language].file;
  const lastIntent = last?.intent ?? null;
  const lastRawVerdictLabel = lastIntent ? formatVerdictRaw(lastIntent.remoteVerdictRaw) : null;
  const lastSubmissionUrl = lastIntent?.observedRemoteId && REMOTE_ID_RE.test(lastIntent.observedRemoteId)
    ? `${SUBMISSION_URL_PREFIX}${lastIntent.observedRemoteId}`
    : null;
  const rawVerdictLabel = activeIntent ? formatVerdictRaw(activeIntent.remoteVerdictRaw) : null;
  const activeSubmissionUrl = activeIntent?.observedRemoteId && REMOTE_ID_RE.test(activeIntent.observedRemoteId)
    ? `${SUBMISSION_URL_PREFIX}${activeIntent.observedRemoteId}`
    : null;
  const confirmDisabled = busy || (!!activeIntent && (!attested || intentTerminal));
  const autoFlight = isAutoSubmitActiveFlight(lastIntent);
  const autoPhaseLabel = lastIntent ? describeAutoSubmitPhase(lastIntent) : null;
  const lastPostAuthLocked = isPostAuthLocked(lastIntent);
  const lastInterventionRequired = lastIntent?.state === 'RECONCILE' && lastIntent.observedPhase === 'INTERVENTION_REQUIRED';
  const lastAutoUncertain = isUncertainAutoSubmit(lastIntent);
  const showInlineCancel = !!last && !!lastIntent && !isTerminalState(lastIntent.state) && !lastPostAuthLocked
    && (autoFlight || lastInterventionRequired);

  return <>
    {autoSubmitEnabled ? <>
      <button ref={sendTriggerRef} className="button primary" disabled={busy || disabled || !code.trim() || autoFlight || lastAutoUncertain}
        onClick={() => void sendOneClick()}>
        {autoFlight ? <Loader2 size={16} className="spin-icon" aria-hidden="true"/> : <Send size={16} aria-hidden="true"/>}{' '}
        {autoFlight ? 'Enviando al juez…' : 'Enviar al juez'}
      </button>
      <button className="button" disabled={busy || disabled || !code.trim() || autoFlight} onClick={() => void prepare('D_PLUS')}>
        <ExternalLink size={16} aria-hidden="true"/> Envío manual (D+)</button>
    </> : <>
      <button ref={sendTriggerRef} className="button" disabled={busy || disabled || !code.trim()} onClick={() => void prepare('D_PLUS')}>
        <ExternalLink size={16} aria-hidden="true"/> Enviar al juez</button>
      {bridgePaired && (
        <button className="button" disabled={busy || disabled || !code.trim()} onClick={() => void prepare('BRIDGE')}>
          <Link2 size={16} aria-hidden="true"/> Preparar con extensión</button>
      )}
    </>}
    <button ref={confirmTriggerRef} className="button" disabled={busy || disabled || (!last && !code.trim())}
      title="Registrar manualmente la aceptación del juez" onClick={() => void choose(last)}>Confirmar AC</button>
    {!autoSubmitEnabled && blockingRecovery && blockingRecovery.id !== lastIntent?.id && (
      <button className="button compact" type="button" disabled={busy}
        onClick={() => void choose(submissionFromIntent(blockingRecovery))}>
        Conciliar envío anterior
      </button>
    )}
    {status && <Notice>{status}</Notice>}
    {last && <Notice error={lastIntent?.state === 'RECONCILE' && (!!lastIntent.remoteErrorMessage || lastAutoUncertain || lastInterventionRequired)}>
        <div className="judge-live-banner">
          <p>
            {autoPhaseLabel && <><Loader2 size={14} className="spin-icon" aria-hidden="true"/> <strong>{autoPhaseLabel}</strong>{' · '}</>}
            Revisión <span className="mono">{last.revisionId.slice(0, 8)}</span>
            {last.codeSha256 ? <> · <span className="mono">SHA-256 {last.codeSha256.slice(0, 12)}</span></> : null}
            {lastIntent && !autoPhaseLabel && <> · <strong>{INTENT_STATE_LABEL[lastIntent.state]}</strong></>}
            {lastIntent?.state === 'POLLING' && (
              <> · {lastIntent.remoteVerdictRaw === 'IQ' ? 'En cola de evaluación (IQ)' : 'Consultando veredicto oficial'} ({lastIntent.pollCount}/8)</>
            )}
            {lastIntent?.state === 'CANDIDATE' && lastIntent.observedRemoteId && !isPageObservedPending(lastIntent) && (
              <> · <Loader2 size={13} className="spin-icon" aria-hidden="true"/> Envío #{lastIntent.observedRemoteId} detectado · esperando veredicto (sin consulta WS)</>
            )}
            {isPageObservedPending(lastIntent) && lastIntent?.observedRemoteId && (
              <> · <Loader2 size={13} className="spin-icon" aria-hidden="true"/> Envío #{lastIntent.observedRemoteId} · En cola en la página (IQ) · observación pasiva sin consulta WS</>
            )}
          </p>
          {lastPostAuthLocked && (
            <p className="muted">Algora no reintentará este envío. Si no aparece el resultado, revisa el historial del juez y vincula el ID en Algora cuando caduque el intento.</p>
          )}
          {wakeSlowHint && lastIntent?.state === 'PREPARED' && lastIntent.observedPhase === 'AUTO_SUBMIT_PREPARED' && (
            <p className="muted">
              La extensión aún no ha recogido el envío. Comprueba que <em>Algora Judge Bridge</em> está activa y emparejada; si acabas de instalarla o reinstalarla, pulsa «Cancelar seguimiento» y recarga esta ventana (Ctrl+R) una vez, o usa el envío manual (D+).
            </p>
          )}
        </div>
        {isPageObservedVerdict(lastIntent) && lastIntent?.remoteVerdict && (
          <div className="actions wrap">
            <Chip tone="neutral">
              <Hash size={13} aria-hidden="true"/> {lastRawVerdictLabel ?? lastIntent.remoteVerdict} · Veredicto observado en la página (sin verificación WS ni criptográfica)
            </Chip>
            {lastIntent.observedRemoteId && <span className="mono">Envío #{lastIntent.observedRemoteId}</span>}
            <button className="button compact primary" type="button" disabled={busy} onClick={() => void choose(last)}>
              Confirmar resultado
            </button>
            {lastIntent.remoteVerdict === 'CE' && lastSubmissionUrl && (
              <a className="inline-link" href={lastSubmissionUrl} target="_blank" rel="noopener noreferrer"
                onClick={event => { if (isAutonomousDesktop()) { event.preventDefault(); void openExternalUrl(lastSubmissionUrl); } }}>
                Ver error de compilación en Acepta el Reto <ExternalLink size={13} aria-hidden="true"/></a>
            )}
          </div>
        )}
        {lastIntent?.remoteEvidence === 'WS_CONTRASTED' && lastIntent.remoteVerdict && (
          <div className="actions wrap">
            <Chip tone={lastIntent.remoteVerdict === 'AC' ? 'ok' : 'blue'}>
              <SearchCheck size={13} aria-hidden="true"/> {lastRawVerdictLabel ?? lastIntent.remoteVerdict} · Resultado consultado (código sin confirmar)
            </Chip>
            {lastIntent.observedRemoteId && <span className="mono">Envío #{lastIntent.observedRemoteId}</span>}
            {isMetricVerdict(lastIntent.remoteVerdict) && lastIntent.remoteExecutionMs != null && (
              <span>{lastIntent.remoteExecutionMs} ms</span>
            )}
            {isMetricVerdict(lastIntent.remoteVerdict) && lastIntent.remoteMemoryKib != null && (
              <span>{lastIntent.remoteMemoryKib} KiB</span>
            )}
            {lastIntent.remoteVerdict === 'AC' && lastIntent.remoteRanking != null && (
              <span>Puesto #{lastIntent.remoteRanking}</span>
            )}
            {lastIntent.remoteVerdict === 'CE' && lastSubmissionUrl && (
              <a className="inline-link" href={lastSubmissionUrl} target="_blank" rel="noopener noreferrer"
                onClick={event => { if (isAutonomousDesktop()) { event.preventDefault(); void openExternalUrl(lastSubmissionUrl); } }}>
                Ver error de compilación en Acepta el Reto <ExternalLink size={13} aria-hidden="true"/></a>
            )}
          </div>
        )}
        {lastInterventionRequired && (
          <p>
            <strong>Intervención requerida (no se realizó ningún envío):</strong>{' '}
            {lastIntent.remoteErrorMessage || 'Inicia sesión o completa la verificación manualmente en ¡Acepta el reto!.'}
          </p>
        )}
        {lastAutoUncertain && (
          <p>
            <strong>Resultado incierto tras autorizar el envío (sin reintento automático):</strong>{' '}
            {lastIntent?.remoteErrorMessage || 'Comprueba tu historial en ¡Acepta el reto! antes de volver a enviar.'}
          </p>
        )}
        {lastIntent?.state === 'RECONCILE' && !lastInterventionRequired && !lastAutoUncertain && lastIntent.remoteErrorMessage && (
          <p>{lastIntent.remoteErrorMessage}</p>
        )}
        {lastIntent?.state !== 'POLLING'
          && !autoFlight
          && !lastInterventionRequired
          && !lastAutoUncertain
          && lastIntent?.remoteEvidence !== 'WS_CONTRASTED'
          && !isPageObservedVerdict(lastIntent) && (
          <p className="muted">El juez no certifica qué código recibió; confirma manualmente cuando revises el veredicto.</p>
        )}
      <div className="actions wrap">
        {wakeSlowHint && lastIntent?.state === 'PREPARED' && lastIntent.observedPhase === 'AUTO_SUBMIT_PREPARED' && (
          <button className="button compact" type="button" disabled={busy} onClick={() => {
            setWakeSlowHint(false);
            setWakeAttempt(a => a + 1);
            dispatchBridgeWake();
          }}>
            <RefreshCw size={14} aria-hidden="true"/> Reintentar despertar extensión</button>
        )}
        {showInlineCancel && (
          <button className="button compact danger" type="button" disabled={busy} onClick={() => void cancelLiveIntent(last)}>
            <XCircle size={14} aria-hidden="true"/> Cancelar seguimiento</button>
        )}
        {last && (lastAutoUncertain || lastPostAuthLocked) && (
          <button className="button compact" type="button" disabled={busy} onClick={() => void choose(last)}>
            Conciliar envío
          </button>
        )}
        {last && <>
          <button className="button compact" type="button" disabled={busy} onClick={() => void handleDownloadSnapshot()}>
            <ArrowDownToLine size={14} aria-hidden="true"/> Descargar {lastFile}</button>
          <button className="button compact" type="button" disabled={busy} onClick={() => void handleCopySnapshot()}>
            <Copy size={14} aria-hidden="true"/> Copiar código</button>
        </>}
        <a className="inline-link" href={lastSubmissionUrl ?? lastTargetUrl} target="_blank" rel="noopener noreferrer"
          onClick={event => {
            if (isAutonomousDesktop()) {
              event.preventDefault();
              void openExternalUrl(lastSubmissionUrl ?? lastTargetUrl);
            }
          }}>
          {lastSubmissionUrl ? 'Ver envío oficial' : lastInterventionRequired ? 'Abrir en ¡Acepta el reto!' : 'Abrir juez'} <ExternalLink size={14} aria-hidden="true"/></a>
      </div>
    </Notice>}
    {error && !dialog.current?.open && <Notice error>{error}</Notice>}
    <dialog ref={dialog} className="practice-dialog" aria-label="Declarar veredicto del juez"
      onCancel={event => {
        event.preventDefault();
        if (!busy) {
          setConfirmingNoSubmission(false);
          setSelected(undefined);
          setError('');
          setRemoteError('');
          closeDialogAndRestoreFocus();
        }
      }}>
      {selected && <>
        <h2>{activeIntent ? 'Confirmar veredicto del juez' : '¿El juez aceptó esta revisión?'}</h2>
        <div className="actions wrap">
          <Chip tone="neutral">
            {activeIntent
              ? activeIntent.channel === 'BRIDGE'
                ? 'Declarado por mí · Canal Bridge'
                : 'Declarado por mí · Canal D+'
              : 'Declaración manual'}
          </Chip>
          {activeIntent && <Chip tone={activeIntent.state === 'DECLARED' ? 'ok' : activeIntent.state === 'CANCELED' || activeIntent.state === 'FAILED' ? 'danger' : 'blue'}>
            {activeIntent.state === 'DECLARED' && <CheckCircle2 size={13} aria-hidden="true"/>}
            {(activeIntent.state === 'CANCELED' || activeIntent.state === 'FAILED') && <XCircle size={13} aria-hidden="true"/>}
            {INTENT_STATE_LABEL[activeIntent.state]}
          </Chip>}
        </div>
        <p>
          {selected.code === code ? 'Revisión actual' : 'Revisión anterior'} ·{' '}
          <span className="mono">{selected.submission?.revisionId.slice(0, 8) ?? 'Se guardará al confirmar'}</span>
          {activeIntent?.codeSha256 && <> · <span className="mono">SHA-256 {activeIntent.codeSha256.slice(0, 12)}</span></>}
          {' · '}{languages[activeIntent?.language ?? language].label} · {date}
        </p>
        <Notice>
          <ShieldAlert size={15} aria-hidden="true"/>{' '}
          <strong>Declaración manual, sin verificación automática.</strong>{' '}
          El juez no certifica qué código recibió; confirma únicamente si enviaste exactamente esta revisión.
        </Notice>
        {activeIntent?.observedChange === 'CHANGED' && (
          <Notice error>
            <ShieldAlert size={15} aria-hidden="true"/>{' '}
            <strong>Se detectó un cambio en el formulario antes del envío.</strong>{' '}
            Comprueba qué código recibiste realmente en Acepta el Reto antes de confirmar esta revisión.
          </Notice>
        )}
        {activeIntent?.state === 'POLLING' && (
          <Notice>
            <SearchCheck size={15} aria-hidden="true"/>{' '}
            <strong>{activeIntent.remoteVerdictRaw === 'IQ' ? 'En cola de evaluación (IQ)' : 'Consultando veredicto oficial'}</strong>{' '}
            ({activeIntent.pollCount}/8 consultas). Esta ventana se actualiza automáticamente sin recargar la página.
          </Notice>
        )}
        {activeIntent?.remoteErrorMessage && (
          <Notice error>
            <ShieldAlert size={15} aria-hidden="true"/>{' '}
            <strong>Aviso de consulta al juez:</strong> {activeIntent.remoteErrorMessage}
          </Notice>
        )}
        {activeIntent?.observedRemoteId && (
          <div className="actions wrap">
            {activeIntent.remoteEvidence === 'WS_CONTRASTED' ? <>
              <Chip tone="blue"><SearchCheck size={13} aria-hidden="true"/> Resultado consultado · código sin confirmar</Chip>
              <span className="mono">Envío #{activeIntent.observedRemoteId}</span>
              {rawVerdictLabel && <span>Veredicto remoto: <strong>{rawVerdictLabel}</strong></span>}
              {isMetricVerdict(activeIntent.remoteVerdict) && activeIntent.remoteExecutionMs != null && (
                <span>{activeIntent.remoteExecutionMs} ms</span>
              )}
              {isMetricVerdict(activeIntent.remoteVerdict) && activeIntent.remoteMemoryKib != null && (
                <span>{activeIntent.remoteMemoryKib} KiB</span>
              )}
              {activeIntent.remoteVerdict === 'AC' && activeIntent.remoteRanking != null && (
                <span>Puesto #{activeIntent.remoteRanking}</span>
              )}
            </> : isPageObservedVerdict(activeIntent) ? <>
              <Chip tone="neutral">
                <Hash size={13} aria-hidden="true"/> Veredicto observado en la página · sin verificación WS ni criptográfica
              </Chip>
              <span className="mono">Envío #{activeIntent.observedRemoteId}</span>
              {rawVerdictLabel && <span>Veredicto observado: <strong>{rawVerdictLabel}</strong></span>}
            </> : isPageObservedPending(activeIntent) ? <>
              <Chip tone="neutral"><Hash size={13} aria-hidden="true"/> En cola en la página (IQ) · observación pasiva sin consulta WS</Chip>
              <span className="mono">Envío #{activeIntent.observedRemoteId}</span>
            </> : <>
              <Chip tone="neutral"><Hash size={13} aria-hidden="true"/> Envío #{activeIntent.observedRemoteId} observado · código sin confirmar</Chip>
            </>}
            {activeSubmissionUrl && (
              <a className="inline-link" href={activeSubmissionUrl}
                target="_blank" rel="noopener noreferrer"
                onClick={event => {
                  if (isAutonomousDesktop()) {
                    event.preventDefault();
                    void openExternalUrl(activeSubmissionUrl);
                  }
                }}>
                {activeIntent.remoteVerdict === 'CE' ? 'Ver error de compilación en Acepta el Reto' : 'Ver envío oficial'} <ExternalLink size={13} aria-hidden="true"/></a>
            )}
          </div>
        )}
        <pre className="code-diff" tabIndex={0} role="region" aria-label="Código preparado para enviar al juez">{selected.code}</pre>
        {activeIntent && !intentTerminal && (
          <div className="stack">
            <label htmlFor={`remote-id-${activeIntent.id}`}>ID de envío en Acepta el Reto (opcional)
              <input id={`remote-id-${activeIntent.id}`} inputMode="numeric" placeholder="Ejemplo: 7654321"
                value={remoteInput} aria-invalid={!!remoteError}
                aria-describedby={remoteError ? `remote-err-${activeIntent.id}` : undefined}
                onChange={event => { setRemoteInput(event.target.value); setRemoteError(''); }}/>
            </label>
            {remoteError && <Notice error><span id={`remote-err-${activeIntent.id}`}>{remoteError}</span></Notice>}
            <button className="button compact" type="button" disabled={busy || !remoteInput.trim()}
              onClick={() => void reconcileRemoteId()}>
              <Link2 size={14} aria-hidden="true"/> Vincular ID de envío</button>
            {!activeIntent.observedRemoteId && (isPostAuthLocked(activeIntent) || isUncertainAutoSubmit(activeIntent)) && (
              confirmingNoSubmission ? (
                <div className="actions wrap" role="group" aria-label="Confirmar que no figura ningún envío">
                  <span className="muted">¿Has comprobado en el historial de ¡Acepta el reto! que este envío no figura?</span>
                  <button className="button compact danger" type="button" disabled={busy}
                    onClick={() => { noSubFocusPendingRef.current = null; setConfirmingNoSubmission(false); void reconcileRemoteId(true); }}>
                    Confirmar que no se envió
                  </button>
                  <button ref={noSubCancelBtnRef} className="button compact" type="button" disabled={busy}
                    onClick={() => {
                      noSubFocusPendingRef.current = 'cancel';
                      setConfirmingNoSubmission(false);
                    }}>
                    Volver
                  </button>
                </div>
              ) : (
                <button ref={notSentBtnRef} className="button compact" type="button" disabled={busy}
                  onClick={() => { noSubFocusPendingRef.current = 'open'; setConfirmingNoSubmission(true); }}>
                  He comprobado que no se envió
                </button>
              )
            )}
          </div>
        )}
        {activeIntent && (
          <div className="form-grid">
            <label>Veredicto
              <select value={verdict} onChange={event => {
                userEditedVerdictRef.current = true;
                setVerdict(event.target.value as Verdict);
              }}>
                {VERDICTS.map(item => <option key={item} value={item}>{item}</option>)}
              </select>
            </label>
            <label>Fecha del envío
              <input type="date" max={dateInput()} value={date} onChange={event => setDate(event.target.value)}/>
            </label>
          </div>
        )}
        {activeIntent && (
          <label>Referencia
            <input maxLength={250} value={reference} onChange={event => setReference(event.target.value)}/>
          </label>
        )}
        {willCloseSession ? <>
          <p>Al registrar el AC se intentará cerrar la sesión actual con esta revisión enviada.</p>
          <label>Reflexión (opcional)<textarea rows={3} maxLength={4000} value={reflection}
            onChange={event => setReflection(event.target.value)}
            placeholder="¿Qué aprendí, qué error corregí y qué quiero practicar?"/></label>
          <label className="check"><input type="checkbox" checked={autonomous}
            onChange={event => setAutonomous(event.target.checked)}/>
            Puedo volver a explicar y aplicar el enfoque por mi cuenta</label>
          <label className="check"><input type="checkbox" checked={scheduleReview}
            onChange={event => setScheduleReview(event.target.checked)}/> Programar el próximo repaso</label>
          {review && (
            <label>Valoración de recuerdo (opcional)
              <select value={reviewRating} onChange={event => {
                const value = event.target.value;
                setReviewRating(REVIEW_RATINGS.find(opt => opt.value === value)?.value ?? '');
              }}>
                <option value="">Sin valorar</option>
                {REVIEW_RATINGS.map(opt => <option key={opt.value} value={opt.value}>{opt.label}</option>)}
              </select>
              <span className="muted">No se preselecciona ni se deduce. Solo se registra si la eliges.</span>
            </label>
          )}
        </> : (selected.submission && selected.submission.sessionId !== sessionId) || !sessionId
          ? <p>Este envío no está vinculado a la sesión actual. El registro no reescribe sesiones cerradas.</p>
          : verdict !== 'AC' ? <p>Al declarar un veredicto distinto de AC, la sesión actual no se cerrará.</p> : null}
        {activeIntent && !intentTerminal && (
          <label className="check"><input type="checkbox" checked={attested}
            onChange={event => setAttested(event.target.checked)}/>
            Confirmo que revisé el veredicto en Acepta el Reto y que corresponde a este envío.</label>
        )}
        {error && <Notice error>{error}</Notice>}
        <div className="actions wrap">
          <button className="button primary" disabled={confirmDisabled} onClick={() => void confirm()}>
            {verdict !== 'AC'
              ? `Confirmar ${verdict}`
              : !selected.submission || date === dateInput()
                ? 'Sí, registrar AC de hoy'
                : 'Sí, registrar AC de esa fecha'}</button>
          {code.trim() && selected.submission && (selected.code !== code || selected.submission.sessionId !== sessionId) &&
            <button className="button" disabled={busy} onClick={() => void choose(null)}>Usar código actual</button>}
          {activeIntent && !intentTerminal && !isPostAuthLocked(activeIntent) && (
            <button className="button danger" disabled={busy} onClick={() => void cancelIntent()}>
              <XCircle size={14} aria-hidden="true"/> Cancelar seguimiento</button>
          )}
          <button className="button" disabled={busy} onClick={() => {
            setConfirmingNoSubmission(false);
            setSelected(undefined); setError(''); setRemoteError(''); closeDialogAndRestoreFocus();
          }}>Cancelar</button>
        </div>
        {activeIntent && !intentTerminal && !isPostAuthLocked(activeIntent) && (
          <p className="muted">Cancelar seguimiento solo detiene el registro local en Algora; no borra el envío en Acepta el Reto ni la revisión guardada.</p>
        )}
        {activeIntent && isPostAuthLocked(activeIntent) && (
          <p className="muted">Envío autorizado en curso: no se permite cancelar silenciosamente ni reintentar automáticamente.</p>
        )}
        <p>Para otra revisión o fecha, usa Historial → Resultado oficial.</p>
      </>}
    </dialog>
  </>;
}
