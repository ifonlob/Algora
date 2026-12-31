import { useEffect, useRef, useState } from 'react';
import { AlertTriangle, Clock, Copy, ExternalLink, Globe, Link2, RefreshCw, ShieldAlert, Trash2, Unlink, Wand2 } from 'lucide-react';
import { api, message, useRemote } from './api';
import { DesktopSetupWizard } from './DesktopSetupWizard';
import { isAutonomousDesktop, openExternalUrl } from './desktopRuntime';
import { deriveJudgeIntegrationStatus, tierLabel } from './judgeStatusModel';
import type {
  DesktopBrowserCatalog,
  JudgeBridgeStatus,
  JudgePairingIssued,
  JudgeProfile,
  JudgeStatus,
  SelectBrowserResult,
  Workspace,
} from './types';
import { Chip, Notice, timestamp } from './ui';

const ACCOUNT_ID_RE = /^[1-9][0-9]{0,15}$/;
const EXTENSION_ID_RE = /^[a-p]{32}$/;

type PendingPairing = JudgePairingIssued & {
  extensionId: string;
  previouslyPaired: boolean;
};

export function JudgeSettings({ workspace, judge, reloadServices, loading }: {
  workspace: Workspace;
  judge?: JudgeStatus;
  reloadServices: () => void;
  loading: boolean;
}) {
  const autonomousDesktop = isAutonomousDesktop();
  const profile = useRemote<JudgeProfile>('/judge/profile');
  const bridge = useRemote<JudgeBridgeStatus>('/judge/bridge/pair');
  const browserCatalog = useRemote<DesktopBrowserCatalog>(autonomousDesktop ? '/desktop/browsers' : null);

  const [accountInput, setAccountInput] = useState('');
  const [lookupInput, setLookupInput] = useState(false);
  const [extensionInput, setExtensionInput] = useState('');
  const [pairing, setPairing] = useState<PendingPairing | null>(null);
  const [pairingExpired, setPairingExpired] = useState(false);
  const [secondsLeft, setSecondsLeft] = useState(0);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<{ text: string; error?: boolean } | null>(null);
  const [wizardOpen, setWizardOpen] = useState(false);
  const [browserDraft, setBrowserDraft] = useState('');
  const [catalogOverride, setCatalogOverride] = useState<DesktopBrowserCatalog | null>(null);
  const pairingInputRef = useRef<HTMLInputElement>(null);
  const reopenWizardBtnRef = useRef<HTMLButtonElement>(null);

  const allowedExtensionIds = bridge.value && !Array.isArray(bridge.value) && Array.isArray(bridge.value.allowedExtensionIds)
    ? bridge.value.allowedExtensionIds
    : [];
  const allowedExtensionIdsKey = allowedExtensionIds.join(',');
  const profileValid = !!profile.value && !Array.isArray(profile.value);
  const bridgeValid = !!bridge.value && !Array.isArray(bridge.value);

  // El popup o el auto-emparejamiento pueden completar o revocar la sesión sin navegar en Algora.
  const reloadBridge = bridge.reload;
  const reloadBrowserCatalog = browserCatalog.reload;
  useEffect(() => {
    const refresh = () => {
      if (document.visibilityState === 'visible') {
        reloadBridge();
        if (autonomousDesktop) {
          reloadBrowserCatalog();
        }
      }
    };
    const onPaired = () => { reloadBridge(); };
    const onBrowserChanged = () => {
      reloadBrowserCatalog();
    };
    window.addEventListener('focus', refresh);
    document.addEventListener('visibilitychange', refresh);
    document.addEventListener('algora:judge-bridge-paired', onPaired);
    window.addEventListener('algora:desktop-browser-changed', onBrowserChanged);
    return () => {
      window.removeEventListener('focus', refresh);
      document.removeEventListener('visibilitychange', refresh);
      document.removeEventListener('algora:judge-bridge-paired', onPaired);
      window.removeEventListener('algora:desktop-browser-changed', onBrowserChanged);
    };
  }, [reloadBridge, reloadBrowserCatalog, autonomousDesktop]);

  useEffect(() => {
    if (browserCatalog.value && !browserCatalog.loading) {
      setCatalogOverride(null);
    }
  }, [browserCatalog.value, browserCatalog.loading]);

  useEffect(() => {
    const status = bridge.value;
    if (!pairing || busy || bridge.loading || !bridgeValid || !status) return;
    // Una sesión anterior puede seguir activa mientras se emite otro código.
    // En versiones sin referencia solo inferir el canje si antes no había sesión.
    const retired = pairing.challengeId
      ? status.pendingChallengeId !== pairing.challengeId
      : !pairing.previouslyPaired && status.paired && status.extensionId === pairing.extensionId;
    if (retired || status.enabled === false || (status.instanceId && status.instanceId !== pairing.instanceId)) {
      setPairing(null);
      setPairingExpired(false);
    }
  }, [pairing, busy, bridge.loading, bridgeValid, bridge.value]);

  useEffect(() => {
    if (!profileValid || !profile.value) return;
    setAccountInput(profile.value.accountId ?? '');
    setLookupInput(Boolean(profile.value.lookupEnabled));
  }, [profileValid, profile.value?.accountId, profile.value?.lookupEnabled]);

  useEffect(() => {
    if (!bridgeValid) return;
    if (!extensionInput && allowedExtensionIds.length === 1) {
      setExtensionInput(allowedExtensionIds[0]);
    }
  }, [bridgeValid, allowedExtensionIdsKey]);

  useEffect(() => {
    if (!pairing) {
      setSecondsLeft(0);
      return;
    }
    const update = () => {
      const remaining = Math.max(0, Math.ceil((Date.parse(pairing.expiresAt) - Date.now()) / 1000));
      setSecondsLeft(remaining);
      if (remaining === 0) {
        setPairing(null);
        setPairingExpired(true);
      }
    };
    update();
    const timer = window.setInterval(update, 1000);
    return () => window.clearInterval(timer);
  }, [pairing]);

  const scope = judge?.pollScope ?? null;
  const serverLookupActive = !!judge?.lookup;
  const bridgeEnabled = bridgeValid && !!bridge.value?.enabled;
  const activeCatalog = catalogOverride ?? (browserCatalog.value && !Array.isArray(browserCatalog.value) ? browserCatalog.value : null);
  const selectedBrowser = activeCatalog?.browsers.find(b => b.id === activeCatalog.selectedBrowserId) ?? null;
  const derivedStatus = deriveJudgeIntegrationStatus({
    serviceError: !!bridge.error,
    bridgeEnabled,
    paired: bridgeValid && !!bridge.value?.paired,
    manuallyRevoked: bridgeValid && !!bridge.value?.manuallyRevoked,
    pendingPairing: !!pairing,
    pairingExpired,
    verdictObserve: bridgeEnabled && !!judge?.verdictObserve && !!bridge.value?.verdictObserve,
    autoSubmit: bridgeEnabled && !!judge?.autoSubmit && !!bridge.value?.autoSubmit,
    backgroundTab: bridgeEnabled && !!judge?.backgroundTab && !!bridge.value?.backgroundTab,
    browsers: autonomousDesktop ? activeCatalog?.browsers : undefined,
    selectedBrowserId: autonomousDesktop ? activeCatalog?.selectedBrowserId : undefined,
    selectedMissing: autonomousDesktop ? activeCatalog?.selectedMissing : undefined,
  });
  const verdictObserveActive = bridgeEnabled && !!judge?.verdictObserve && !!bridge.value?.verdictObserve;
  const autoSubmitActive = verdictObserveActive && !!judge?.autoSubmit && !!judge?.backgroundTab
    && !!bridge.value?.autoSubmit && !!bridge.value?.backgroundTab;

  useEffect(() => {
    if (activeCatalog) {
      setBrowserDraft(activeCatalog.selectedBrowserId ?? '');
    }
  }, [activeCatalog?.selectedBrowserId]);
  const trimmedExtension = extensionInput.trim();
  const hasExtensionIdMismatch =
    EXTENSION_ID_RE.test(trimmedExtension) &&
    allowedExtensionIds.length > 0 &&
    !allowedExtensionIds.includes(trimmedExtension);
  const envCommand = hasExtensionIdMismatch
    ? `RETOLAB_JUDGE_BRIDGE_EXTENSION_IDS=${trimmedExtension}`
    : '';

  async function saveProfile(event: React.FormEvent) {
    event.preventDefault();
    const candidate = accountInput.trim();
    if (!ACCOUNT_ID_RE.test(candidate)) {
      setNotice({ text: 'Introduce un ID numérico de Acepta el Reto válido sin ceros iniciales.', error: true });
      return;
    }
    setBusy(true);
    setNotice(null);
    try {
      await api<JudgeProfile>('/judge/profile', {
        method: 'PUT',
        generation: workspace.generation,
        data: {
          accountId: candidate,
          lookupEnabled: serverLookupActive ? lookupInput : false,
        },
      });
      setPairing(null);
      setPairingExpired(false);
      profile.reload();
      bridge.reload();
      reloadServices();
      setNotice({
        text: 'Perfil de Acepta el Reto guardado. Por seguridad, cualquier intento pendiente y emparejamiento previo se han invalidado.',
      });
    } catch (issue) {
      setNotice({ text: message(issue), error: true });
    } finally {
      setBusy(false);
    }
  }

  async function removeProfile() {
    setBusy(true);
    setNotice(null);
    try {
      await api<void>('/judge/profile', { method: 'DELETE', generation: workspace.generation });
      setAccountInput('');
      setLookupInput(false);
      setPairing(null);
      setPairingExpired(false);
      profile.reload();
      bridge.reload();
      reloadServices();
      setNotice({ text: 'Perfil de Acepta el Reto eliminado. El modo manual D+ sigue disponible.' });
    } catch (issue) {
      setNotice({ text: message(issue), error: true });
    } finally {
      setBusy(false);
    }
  }

  async function startPairing(event: React.FormEvent) {
    event.preventDefault();
    const candidate = extensionInput.trim();
    if (!EXTENSION_ID_RE.test(candidate)) {
      setNotice({ text: 'El identificador de extensión MV3 debe tener exactamente 32 letras minúsculas entre «a» y «p».', error: true });
      return;
    }
    setBusy(true);
    setNotice(null);
    try {
      const issued = await api<JudgePairingIssued>('/judge/bridge/pair', {
        method: 'POST',
        generation: workspace.generation,
        data: { extensionId: candidate },
      });
      setPairing({ ...issued, extensionId: candidate, previouslyPaired: !!bridge.value?.paired });
      setPairingExpired(false);
      bridge.reload();
      setNotice(null);
    } catch (issue) {
      setNotice({ text: message(issue), error: true });
    } finally {
      setBusy(false);
    }
  }

  async function revokePairing() {
    setBusy(true);
    setNotice(null);
    try {
      await api<void>('/judge/bridge/pair', { method: 'DELETE', generation: workspace.generation });
      setPairing(null);
      setPairingExpired(false);
      bridge.reload();
      setNotice({ text: 'Extensión desvinculada. El token en memoria se ha revocado inmediatamente.' });
    } catch (issue) {
      setNotice({ text: message(issue), error: true });
    } finally {
      setBusy(false);
    }
  }

  async function copyText(value: string, successText: string, failText: string) {
    try {
      if (!navigator.clipboard?.writeText) {
        setNotice({ text: failText, error: true });
        return;
      }
      await navigator.clipboard.writeText(value);
      setNotice({ text: successText });
    } catch {
      setNotice({ text: failText, error: true });
    }
  }

  async function copyPairingCode() {
    if (!pairing) return;
    await copyText(
      pairing.code,
      'Código de emparejamiento copiado al portapapeles.',
      'No se pudo copiar automáticamente. Selecciona y copia el código manualmente.',
    );
  }

  async function copyEnvCommand() {
    if (!envCommand) return;
    await copyText(
      envCommand,
      'Comando de autorización copiado al portapapeles.',
      'No se pudo copiar automáticamente. Selecciona y copia el comando manualmente.',
    );
  }

  async function changeSelectedBrowser() {
    const nextId = browserDraft.trim() || null;
    if (activeCatalog && nextId === (activeCatalog.selectedBrowserId ?? null)) return;
    setBusy(true);
    setNotice(null);
    try {
      const result = await api<SelectBrowserResult>('/desktop/browser', {
        method: 'PUT',
        generation: workspace.generation,
        data: { browserId: nextId },
      });
      setCatalogOverride(result.catalog);
      setPairing(null);
      setPairingExpired(false);
      bridge.reload();
      browserCatalog.reload();
      setNotice({
        text: result.revokedPreviousSession
          ? 'Navegador actualizado. La sesión previa del puente se ha revocado por seguridad; vuelve a emparejar cuando quieras.'
          : 'Preferencia de navegador guardada.',
      });
    } catch (issue) {
      setNotice({ text: message(issue), error: true });
    } finally {
      setBusy(false);
    }
  }

  function focusPairingForm() {
    pairingInputRef.current?.focus();
    const reduceMotion = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
    pairingInputRef.current?.scrollIntoView({ behavior: reduceMotion ? 'auto' : 'smooth', block: 'center' });
  }

  async function openJudgeSite() {
    const ok = await openExternalUrl('https://aceptaelreto.com/');
    if (!ok) {
      setNotice({ text: 'No se pudo abrir https://aceptaelreto.com/ en el navegador externo.', error: true });
    }
  }

  function testBridgeConnection() {
    bridge.reload();
    reloadServices();
    if (autonomousDesktop) {
      setCatalogOverride(null);
      browserCatalog.reload();
    }
    setNotice({ text: 'Comprobando el estado local del puente y de los navegadores detectados.' });
  }

  async function openExtensionsHelper() {
    if (!selectedBrowser) {
      setNotice({ text: 'Selecciona primero un navegador instalado para consultar su página de extensiones.', error: true });
      return;
    }
    await copyText(
      selectedBrowser.extensionsPage,
      `Copiado ${selectedBrowser.extensionsPage}. Pégalo en la barra de direcciones de ${selectedBrowser.label}.`,
      `Abre ${selectedBrowser.label} y escribe manualmente ${selectedBrowser.extensionsPage} en la barra de direcciones.`,
    );
  }

  return <section aria-labelledby="judge-settings-heading">
    <h2 id="judge-settings-heading">Juez oficial (¡Acepta el reto!)</h2>
    <p>
      El flujo manual <strong>D+</strong> está siempre disponible sin cuenta vinculada, sin extensión y sin red.
      La extensión local <strong>Algora Judge Bridge</strong> y la consulta WS de solo lectura requieren las puertas
      de autorización <strong>G0</strong>, <strong>G1</strong> y <strong>G2</strong>.
    </p>
    <div className="actions wrap">
      <Chip tone="ok">Manual D+: disponible</Chip>
      <Chip tone={bridgeEnabled ? 'blue' : 'neutral'}>
        Puente MV3: {loading ? 'comprobando…' : bridgeEnabled ? 'habilitado' : 'desactivado (G1)'}
      </Chip>
      {bridgeEnabled && (
        <Chip tone={!loading && verdictObserveActive ? 'blue' : 'neutral'}>
          Veredicto en página (G2-A+): {loading ? 'comprobando…' : verdictObserveActive ? 'habilitado' : 'desactivado'}
        </Chip>
      )}
      {bridgeEnabled && (
        <Chip tone={!loading && autoSubmitActive ? 'blue' : 'neutral'}>
          Envío en 1 clic (G2-A++): {loading ? 'comprobando…' : autoSubmitActive ? 'habilitado' : 'desactivado'}
        </Chip>
      )}
      <Chip tone={serverLookupActive ? 'blue' : 'neutral'}>
        Consulta WS: {loading ? 'comprobando…' : serverLookupActive ? 'habilitada' : 'desactivada (G1)'}
      </Chip>
    </div>

    {judge?.reason && !scope?.stopped && <Notice>
      <ShieldAlert size={15} aria-hidden="true"/> {judge.reason}
    </Notice>}

    {scope?.stopped && <Notice error>
      <ShieldAlert size={15} aria-hidden="true"/>{' '}
      <strong>Consulta WS detenida (HTTP {scope.httpStatus ?? 'desconocido'}).</strong>{' '}
      {scope.httpStatus === 403
        ? 'La parada por HTTP 403 es permanente y no se reanuda automáticamente desde la interfaz.'
        : scope.blockedUntil
          ? `Límite temporal activo hasta ${timestamp(scope.blockedUntil)}.`
          : 'Límite temporal sin plazo (requiere revisión manual).'}
      {scope.reason ? ` Motivo: ${scope.reason}` : ''}{' '}
      El modo manual D+ sigue disponible. Consulta la guía de autorización y operación para el procedimiento de levantamiento autorizado.
    </Notice>}

    {autonomousDesktop && (
      <div className="browser-settings-card" role="group" aria-labelledby="desktop-browser-heading">
        <div className="browser-settings-header">
          <div>
            <h3 id="desktop-browser-heading"><Globe size={16} aria-hidden="true"/> Navegador personal para ¡Acepta el reto!</h3>
            <p className="muted">
              Algora Desktop no sustituye a tu navegador: mantiene tu sesión y tus cookies exclusivamente en el navegador que elijas.
            </p>
          </div>
          <Chip tone={derivedStatus.tone}>{derivedStatus.label}</Chip>
        </div>
        <p className="muted">{derivedStatus.summary}</p>
        <p className="muted"><strong>Estado de sesión en el juez:</strong> {derivedStatus.judgeAuthLabel}.</p>

        {activeCatalog?.selectedMissing && (
          <div className="notice notice-warn" role="status" aria-live="polite">
            <AlertTriangle size={16} aria-hidden="true"/>
            <div>
              <strong>Navegador seleccionado no disponible.</strong> Algora no ha cambiado automáticamente a otro navegador.
              Elige uno instalado abajo o continúa usando el flujo manual D+.
            </div>
          </div>
        )}

        {browserCatalog.error && (
          <Notice error>
            {browserCatalog.error}{' '}
            <button className="button compact" type="button" onClick={browserCatalog.reload}>Reintentar</button>
          </Notice>
        )}

        {activeCatalog && (
          <div className="stack">
            <div className="inline-form">
              <label>Navegador seleccionado
                <select
                  value={browserDraft}
                  disabled={busy}
                  onChange={event => setBrowserDraft(event.target.value)}
                >
                  <option value="">Ninguno (modo sin conexión / D+)</option>
                  {activeCatalog.browsers.map(browser => (
                    <option key={browser.id} value={browser.id} disabled={!browser.available}>
                      {browser.label} · {tierLabel(browser.tier)}{browser.isDefault ? ' · Predeterminado' : ''}{!browser.available ? ' · No instalado' : ''}
                    </option>
                  ))}
                </select>
              </label>
              <button
                className="button"
                type="button"
                disabled={busy || browserDraft === (activeCatalog.selectedBrowserId ?? '')}
                onClick={() => void changeSelectedBrowser()}
              >
                Cambiar navegador
              </button>
            </div>
            {(bridge.value?.paired || activeCatalog.selectedBrowserId) && browserDraft !== (activeCatalog.selectedBrowserId ?? '') && (
              <p className="muted">
                Cambiar o quitar el navegador revocará la sesión actual del puente por seguridad.
              </p>
            )}
            <div className="actions wrap">
              <button className="button compact" type="button" onClick={() => void openJudgeSite()}>
                <ExternalLink size={14} aria-hidden="true"/> Abrir navegador
              </button>
              <button className="button compact" type="button" onClick={() => void openExtensionsHelper()}>
                <Copy size={14} aria-hidden="true"/> Copiar página de extensiones
              </button>
              {bridgeEnabled && !bridge.value?.paired && (
                <button className="button compact" type="button" onClick={focusPairingForm}>
                  <Link2 size={14} aria-hidden="true"/> {derivedStatus.state === 'MANUALLY_REVOKED' || derivedStatus.state === 'SESSION_EXPIRED' ? 'Reconectar' : 'Emparejar'}
                </button>
              )}
              {bridgeEnabled && bridge.value?.paired && (
                <button className="button compact danger" type="button" disabled={busy} onClick={() => void revokePairing()}>
                  <Unlink size={14} aria-hidden="true"/> Desvincular
                </button>
              )}
              <button className="button compact" type="button" disabled={busy} onClick={testBridgeConnection}>
                <RefreshCw size={14} aria-hidden="true"/> Probar conexión
              </button>
              <button ref={reopenWizardBtnRef} className="button compact" type="button" onClick={() => setWizardOpen(true)}>
                <Wand2 size={14} aria-hidden="true"/> Volver a abrir asistente
              </button>
            </div>
          </div>
        )}
      </div>
    )}

    <h3>Extensión Algora Judge Bridge (Chrome, Chromium y Brave)</h3>
    {bridge.error ? <Notice error>{bridge.error} <button className="button compact" type="button" onClick={bridge.reload}>Reintentar</button></Notice>
      : bridgeValid && bridge.value && <>
        <div className="actions wrap">
          <Chip tone={bridge.value.paired ? 'ok' : 'neutral'}>
            {bridge.value.paired ? `Emparejada (${bridge.value.extensionId?.slice(0, 8)}…)` : 'No emparejada'}
          </Chip>
          {bridge.value.enabled && !bridge.value.paired && bridge.value.manuallyRevoked && (
            <Chip tone="warn">Desvinculada manualmente</Chip>
          )}
          {bridge.value.paired && bridge.value.expiresAt && (
            <span className="muted">Sesión hasta {timestamp(bridge.value.expiresAt)}</span>
          )}
        </div>
        {bridge.value.enabled ? <>
          <p className="muted">
            Para la asistencia al envío (<strong>G2-A</strong>, con <code>lookup=false</code>) <strong>no necesitas introducir un ID numérico</strong> de usuario.
            Desvincular o sustituir la extensión cancela cualquier intento <em>Bridge</em> pendiente de la sesión anterior.
          </p>
          <form className="stack" onSubmit={event => void startPairing(event)}>
            <label>ID de la extensión instalada (32 letras a–p)
              <input ref={pairingInputRef} className="mono" maxLength={32} autoComplete="off" spellCheck={false} translate="no"
                placeholder="Pega las 32 letras que aparecen en la tarjeta…"
                value={extensionInput} onChange={event => setExtensionInput(event.target.value)}/>
            </label>
            {allowedExtensionIds.length > 0 && (
              <p className="muted">
                IDs autorizados por el servidor: <span className="mono" translate="no">{allowedExtensionIds.join(', ')}</span>
              </p>
            )}
            {hasExtensionIdMismatch && (
              <div className="notice notice-warn" role="status" aria-live="polite">
                <AlertTriangle size={16} aria-hidden="true"/>
                <div>
                  <p>
                    Este ID no figura en la lista autorizada del servidor. Para permitirlo en este entorno,
                    reinicia Algora con:
                  </p>
                  <code className="mono code-command" translate="no">{envCommand}</code>
                  <button className="button compact" type="button" onClick={() => void copyEnvCommand()}>
                    <Copy size={14} aria-hidden="true"/> Copiar comando
                  </button>
                </div>
              </div>
            )}
            <div className="actions wrap">
              <button className="button" type="submit" disabled={busy || !extensionInput.trim()}>
                <Link2 size={14} aria-hidden="true"/> Generar código de emparejamiento
              </button>
              {bridge.value.paired && (
                <button className="button danger" type="button" disabled={busy} onClick={() => void revokePairing()}>
                  <Unlink size={14} aria-hidden="true"/> Desvincular extensión
                </button>
              )}
            </div>
          </form>
          {pairing && <div className="notice">
            <Clock size={16} aria-hidden="true"/>
            <div>
              <p role="status" aria-live="polite">
                Código de un solo uso emitido (puerto{' '}
                <span className="mono tabular" translate="no">{pairing.port}</span>):{' '}
                <code className="mono" translate="no">{pairing.code}</code>
              </p>
              <p className="muted" aria-live="off">
                Caduca en <strong className="tabular">{secondsLeft} s</strong>. Pégalo en el popup de Algora Judge Bridge antes de que expire.
              </p>
              <button className="button compact" type="button" onClick={() => void copyPairingCode()}>
                <Copy size={14} aria-hidden="true"/> Copiar código
              </button>
            </div>
          </div>}
          {!pairing && pairingExpired && (
            <div className="notice notice-warn" role="status" aria-live="polite">
              <Clock size={16} aria-hidden="true"/>
              <div>
                <strong>Código caducado.</strong> El código de 90 segundos ha expirado y ya no es válido.
                Pulsa «Generar código de emparejamiento» para emitir uno nuevo.
              </div>
            </div>
          )}
        </> : (
          <p className="muted">
            El puente local permanece apagado por defecto hasta completar las puertas <strong>G0</strong>, <strong>G1</strong> y <strong>G2</strong>.
            Para habilitarlo en un entorno autorizado, inicia Algora con <code>--retolab.judge.bridge-enabled=true</code> y
            <code> --retolab.judge.bridge-extension-ids=&lt;id&gt;</code>.
          </p>
        )}
      </>}

    <details>
      <summary>Cómo instalar y emparejar la extensión en Chrome o Brave</summary>
      <ol>
        <li>Abre <code>chrome://extensions</code> (Chrome) o <code>brave://extensions</code> (Brave) y activa el <strong>Modo de desarrollador</strong>.</li>
        <li>Pulsa <strong>Cargar descomprimida</strong> y selecciona la carpeta <code>extension/</code> del repositorio (perfil nativo <code>127.0.0.1:8741</code>; usa <code>manifest.portable.json</code> como <code>manifest.json</code> para la edición portátil en <code>127.0.0.1:18741</code>).</li>
        <li>Copia el ID de 32 letras asignado a <em>Algora Judge Bridge</em> y configúralo en <code>RETOLAB_JUDGE_BRIDGE_EXTENSION_IDS</code> (o <code>--retolab.judge.bridge-extension-ids</code>) cuando el entorno esté autorizado.</li>
        <li>En esta pantalla, genera un código de emparejamiento (90 s), abre el popup de la extensión, pega el código y confirma el emparejamiento (no hace falta configurar ningún ID numérico para <strong>G2-A</strong>).</li>
        <li>La extensión nunca lee contraseñas ni cookies ni consulta WS. En modo G2-A/G2-A+ prepara código y lenguaje para tu envío manual; cuando G2-A++ está autorizado bajo G1, ejecuta como máximo un único envío tras tu clic expreso en «Enviar al juez», observa el veredicto en página y cae a D+ ante login, CAPTCHA o incertidumbre.</li>
      </ol>
    </details>

    <details open={serverLookupActive || (profileValid && !!profile.value?.configured)}>
      <summary>Cuenta autodeclarada (opcional · solo consulta automática WS / G2-B)</summary>
      <p className="muted">
        <strong>No es necesaria</strong> para el flujo manual <strong>D+</strong> ni para la asistencia al envío <strong>G2-A</strong> (<code>lookup=false</code>).
        No inventes identificadores ni uses valores ficticios o de terceros. Solo se utilizará si en el futuro se acuerda con el operador un mecanismo de acreditación de titularidad (<strong>G2-B</strong> / <code>JudgeOwnership</code>).
        Algora no solicita ni guarda contraseñas ni cookies de ¡Acepta el reto!.
      </p>
      {profile.error ? <Notice error>{profile.error} <button className="button compact" type="button" onClick={profile.reload}>Reintentar</button></Notice>
        : <form className="stack" onSubmit={event => void saveProfile(event)}>
          <div className="form-grid">
            <label>ID numérico de usuario
              <input inputMode="numeric" placeholder="Ejemplo: 12345" maxLength={16}
                value={accountInput} onChange={event => setAccountInput(event.target.value)}/>
            </label>
            <label className="check">
              <input type="checkbox" checked={serverLookupActive ? lookupInput : false}
                disabled={!serverLookupActive || busy}
                onChange={event => setLookupInput(event.target.checked)}/>
              Permitir consulta WS de solo lectura para mis intentos conciliados
            </label>
          </div>
          <div className="actions wrap">
            <button className="button" type="submit" disabled={busy || !accountInput.trim()}>Guardar perfil</button>
            {profileValid && profile.value?.configured && (
              <button className="button danger" type="button" disabled={busy} onClick={() => void removeProfile()}>
                <Trash2 size={14} aria-hidden="true"/> Eliminar perfil
              </button>
            )}
          </div>
          {profileValid && profile.value?.configured && (
            <p className="muted">
              Perfil actual: <span className="mono">#{profile.value.accountId}</span> · época {profile.value.epoch}
              {profile.value.updatedAt ? ` · actualizado ${timestamp(profile.value.updatedAt)}` : ''}.
            </p>
          )}
        </form>}
    </details>

    {notice && <Notice error={notice.error}>{notice.text}</Notice>}
    {autonomousDesktop && (
      <DesktopSetupWizard
        open={wizardOpen}
        workspace={workspace}
        catalog={activeCatalog}
        bridge={bridgeValid ? bridge.value ?? null : null}
        onCatalogChange={next => {
          setCatalogOverride(next);
          browserCatalog.reload();
        }}
        onBridgeReload={() => {
          bridge.reload();
          reloadServices();
        }}
        onClose={() => setWizardOpen(false)}
        returnFocusRef={reopenWizardBtnRef}
      />
    )}
  </section>;
}
