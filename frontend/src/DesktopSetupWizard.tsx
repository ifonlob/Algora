import { useEffect, useId, useRef, useState } from 'react';
import { ArrowLeft, ArrowRight, CheckCircle2, Copy, ExternalLink, RefreshCw, ShieldCheck, X } from 'lucide-react';
import { api, message } from './api';
import { openExternalUrl } from './desktopRuntime';
import { tierLabel } from './judgeStatusModel';
import type { DesktopBrowserCatalog, DesktopBrowserInfo, JudgeBridgeStatus, SelectBrowserResult, Workspace } from './types';
import { Chip, Notice } from './ui';

const STEPS = [
  'Bienvenida',
  'Navegador',
  'Extensión',
  'Conexión',
  'Resumen',
] as const;

export function DesktopSetupWizard({
  open,
  workspace,
  catalog,
  bridge,
  onCatalogChange,
  onBridgeReload,
  onClose,
  returnFocusRef: externalReturnFocusRef,
}: {
  open: boolean;
  workspace: Workspace;
  catalog: DesktopBrowserCatalog | null;
  bridge: JudgeBridgeStatus | null;
  onCatalogChange: (next: DesktopBrowserCatalog) => void;
  onBridgeReload: () => void;
  onClose: () => void;
  returnFocusRef?: React.RefObject<HTMLElement | null>;
}) {
  const titleId = useId();
  const descId = useId();
  const dialogRef = useRef<HTMLDialogElement>(null);
  const headingRef = useRef<HTMLHeadingElement>(null);
  const returnFocusRef = useRef<HTMLElement | null>(null);
  const wasOpenRef = useRef(false);

  const [step, setStep] = useState(0);
  const [selectedId, setSelectedId] = useState<string>('');
  const [busy, setBusy] = useState(false);
  const [dismissFailed, setDismissFailed] = useState(false);
  const [notice, setNotice] = useState<{ text: string; error?: boolean } | null>(null);

  useEffect(() => {
    if (!catalog) return;
    if (catalog.selectedBrowserId) {
      const stillAvailable = catalog.browsers.some(b => b.id === catalog.selectedBrowserId && b.available);
      setSelectedId(stillAvailable ? catalog.selectedBrowserId : '');
    } else if (!selectedId) {
      const preferred = catalog.browsers.find(b => b.available && b.isDefault)
        ?? catalog.browsers.find(b => b.available && b.tier === 'CERTIFIED')
        ?? catalog.browsers.find(b => b.available);
      if (preferred) setSelectedId(preferred.id);
    }
  }, [catalog]);

  useEffect(() => {
    const el = dialogRef.current;
    if (open && !wasOpenRef.current) {
      wasOpenRef.current = true;
      setStep(0);
      setDismissFailed(false);
      setNotice(null);
      const active = document.activeElement;
      returnFocusRef.current = externalReturnFocusRef?.current
        ?? (active instanceof HTMLElement && active !== document.body ? active : null);
      if (el && !el.open) el.showModal();
      headingRef.current?.focus();
    } else if (!open && wasOpenRef.current) {
      wasOpenRef.current = false;
      if (el?.open) el.close();
      const target = returnFocusRef.current;
      returnFocusRef.current = null;
      requestAnimationFrame(() => {
        if (target && target.isConnected && target !== document.body) {
          target.focus();
        }
      });
    }
  }, [open, externalReturnFocusRef]);

  useEffect(() => {
    if (open) {
      headingRef.current?.focus();
    }
  }, [open, step]);

  if (!open) return null;

  const browsers = catalog?.browsers ?? [];
  const availableBrowsers = browsers.filter(b => b.available);
  const chosenBrowser: DesktopBrowserInfo | undefined = browsers.find(b => b.id === selectedId);

  async function saveWizard(completed: boolean, skipped: boolean) {
    setBusy(true);
    setNotice(null);
    try {
      const updated = await api<DesktopBrowserCatalog>('/desktop/wizard', {
        method: 'PUT',
        generation: workspace.generation,
        data: { completed, skipped },
      });
      setDismissFailed(false);
      onCatalogChange(updated);
      onClose();
    } catch (err) {
      if (skipped) {
        setDismissFailed(true);
        setNotice({
          text: `${message(err)} Puedes cerrar este asistente sin guardar esta preferencia.`,
          error: true,
        });
      } else {
        setNotice({ text: message(err), error: true });
      }
    } finally {
      setBusy(false);
    }
  }

  async function openExternalSafely(url: string) {
    const ok = await openExternalUrl(url);
    if (!ok) {
      setNotice({ text: `No se pudo abrir ${url} en el navegador externo.`, error: true });
    }
  }

  async function confirmBrowserSelection() {
    if (!selectedId) {
      setStep(2);
      return;
    }
    setBusy(true);
    setNotice(null);
    try {
      const result = await api<SelectBrowserResult>('/desktop/browser', {
        method: 'PUT',
        generation: workspace.generation,
        data: { browserId: selectedId },
      });
      onCatalogChange(result.catalog);
      onBridgeReload();
      if (result.revokedPreviousSession) {
        setNotice({ text: 'Navegador guardado. Se ha revocado la sesión previa del puente por seguridad.' });
      }
      setStep(2);
    } catch (err) {
      setNotice({ text: message(err), error: true });
    } finally {
      setBusy(false);
    }
  }

  async function copyExtensionsPage(page: string) {
    try {
      if (!navigator.clipboard?.writeText) {
        setNotice({ text: `Copia manualmente ${page} en la barra de direcciones de tu navegador.`, error: true });
        return;
      }
      await navigator.clipboard.writeText(page);
      setNotice({ text: `Dirección ${page} copiada al portapapeles.` });
    } catch {
      setNotice({ text: `Copia manualmente ${page} en la barra de direcciones de tu navegador.`, error: true });
    }
  }

  return (
    <dialog
      ref={dialogRef}
      className="practice-dialog wizard-dialog"
      aria-labelledby={titleId}
      aria-describedby={descId}
      aria-busy={busy}
      onCancel={event => {
        event.preventDefault();
        if (busy) return;
        if (dismissFailed) {
          onClose();
        } else {
          void saveWizard(false, true);
        }
      }}
    >
      <div className="wizard-header">
        <div>
          <p className="wizard-kicker">Configuración inicial · Paso {step + 1} de {STEPS.length}</p>
          <h2 id={titleId} ref={headingRef} tabIndex={-1}>{STEPS[step]}</h2>
        </div>
        <button
          type="button"
          className="icon-button"
          aria-label="Cerrar asistente y omitir por ahora"
          disabled={busy}
          onClick={() => {
            if (dismissFailed) {
              onClose();
            } else {
              void saveWizard(false, true);
            }
          }}
        >
          <X size={18} aria-hidden="true"/>
        </button>
      </div>

      <ol className="wizard-steps" aria-label="Progreso del asistente">
        {STEPS.map((label, idx) => (
          <li
            key={label}
            className={idx === step ? 'active' : idx < step ? 'done' : ''}
            aria-current={idx === step ? 'step' : undefined}
          >
            <span className="wizard-step-num" aria-hidden="true">{idx + 1}</span>
            <span>{label}</span>
          </li>
        ))}
      </ol>

      <div className="wizard-body">
        {step === 0 && (
          <div className="stack">
            <p id={descId}>
              <strong>Algora Desktop</strong> funciona como una aplicación independiente en tu equipo,
              separada de tu navegador personal. Puedes resolver problemas, compilar, depurar y repasar
              sin conexión ni navegador instalado.
            </p>
            <p className="muted">
              Si quieres conectar con <strong>¡Acepta el reto!</strong>, en los siguientes pasos elegirás tu navegador
              personal. Algora nunca pide ni lee tu contraseña, cookies ni historial.
            </p>
            <div className="notice">
              <ShieldCheck size={17} aria-hidden="true"/>
              <span>Puedes omitir este asistente en cualquier momento y retomarlo desde <strong>Ajustes</strong>.</span>
            </div>
          </div>
        )}

        {step === 1 && (
          <div className="stack">
            <p id={descId}>Elige el navegador personal en el que mantienes tu sesión de ¡Acepta el reto!.</p>
            {availableBrowsers.length === 0 ? (
              <Notice>
                No se ha detectado ningún navegador compatible en este equipo. Puedes continuar usando Algora sin
                conexión y configurar un navegador más adelante desde Ajustes.
              </Notice>
            ) : (
              <fieldset className="browser-fieldset">
                <legend className="sr-only">Navegadores detectados en este equipo</legend>
                <div className="browser-grid">
                  {browsers.map(browser => (
                    <label
                      key={browser.id}
                      className={`browser-card ${selectedId === browser.id ? 'selected' : ''} ${!browser.available ? 'unavailable' : ''}`}
                    >
                      <input
                        type="radio"
                        name="wizard-browser"
                        value={browser.id}
                        disabled={!browser.available || busy}
                        checked={selectedId === browser.id}
                        onChange={() => setSelectedId(browser.id)}
                      />
                      <div className="browser-card-body">
                        <strong>{browser.label}</strong>
                        <div className="actions wrap">
                          <Chip tone={browser.tier === 'CERTIFIED' ? 'ok' : browser.tier === 'COMPATIBLE' ? 'blue' : 'warn'}>
                            {tierLabel(browser.tier)}
                          </Chip>
                          {browser.isDefault && <Chip tone="neutral">Predeterminado</Chip>}
                          {!browser.available && <Chip tone="neutral">No instalado</Chip>}
                        </div>
                      </div>
                    </label>
                  ))}
                </div>
              </fieldset>
            )}
          </div>
        )}

        {step === 2 && (
          <div className="stack">
            <p id={descId}>
              Para preparar envíos y observar veredictos sin salir de Algora, instala la extensión opcional
              <strong> Algora Judge Bridge</strong> en{' '}
              <strong>{chosenBrowser ? chosenBrowser.label : 'tu navegador personal'}</strong>.
            </p>
            {chosenBrowser ? (
              <>
                <p className="muted">{chosenBrowser.installNote}</p>
                <div className="actions wrap">
                  <button
                    type="button"
                    className="button"
                    onClick={() => void copyExtensionsPage(chosenBrowser.extensionsPage)}
                  >
                    <Copy size={14} aria-hidden="true"/> Copiar {chosenBrowser.extensionsPage}
                  </button>
                  <button
                    type="button"
                    className="button"
                    onClick={() => void openExternalSafely(chosenBrowser.storeUrl)}
                  >
                    <ExternalLink size={14} aria-hidden="true"/> Abrir tienda oficial
                  </button>
                  <button
                    type="button"
                    className="button"
                    onClick={() => void openExternalSafely('https://aceptaelreto.com/')}
                  >
                    <ExternalLink size={14} aria-hidden="true"/> Abrir ¡Acepta el reto!
                  </button>
                </div>
              </>
            ) : (
              <p className="muted">
                No seleccionaste ningún navegador. El flujo manual <strong>D+</strong> seguirá disponible sin extensión.
              </p>
            )}
          </div>
        )}

        {step === 3 && (
          <div className="stack">
            <p id={descId}>Comprueba el estado actual del puente local. No se realiza ninguna petición al juez oficial.</p>
            <div className="actions wrap">
              <Chip tone={bridge?.enabled ? 'blue' : 'neutral'}>
                Puente MV3: {bridge?.enabled ? 'habilitado' : 'desactivado (G1)'}
              </Chip>
              <Chip tone={bridge?.paired ? 'ok' : 'neutral'}>
                {bridge?.paired ? 'Extensión vinculada' : 'Pendiente de vincular'}
              </Chip>
            </div>
            <p className="muted">
              {bridge?.paired
                ? 'La extensión ya está vinculada a esta instancia local.'
                : bridge?.enabled
                  ? 'Puedes vincular la extensión desde Ajustes → Extensión Algora Judge Bridge generando un código de 90 segundos.'
                  : 'El puente permanece desactivado hasta que exista autorización G1. El flujo manual D+ sigue siempre disponible.'}
            </p>
            <div>
              <button type="button" className="button" disabled={busy} onClick={onBridgeReload}>
                <RefreshCw size={14} aria-hidden="true"/> Comprobar conexión
              </button>
            </div>
          </div>
        )}

        {step === 4 && (
          <div className="stack">
            <div className="notice">
              <CheckCircle2 size={17} aria-hidden="true"/>
              <span id={descId}>Todo listo para empezar a practicar en Algora Desktop.</span>
            </div>
            <ul className="wizard-summary">
              <li>
                <strong>Navegador personal:</strong>{' '}
                {chosenBrowser ? `${chosenBrowser.label} (${tierLabel(chosenBrowser.tier)})` : 'Sin seleccionar (modo sin conexión / D+)'}
              </li>
              <li>
                <strong>Estado del puente:</strong>{' '}
                {bridge?.paired ? 'Extensión vinculada' : bridge?.enabled ? 'Listo para vincular en Ajustes' : 'Desactivado (D+ disponible)'}
              </li>
              <li>
                <strong>Privacidad:</strong> Tus credenciales y cookies permanecen únicamente en tu navegador.
              </li>
            </ul>
            <p className="muted">
              Puedes volver a abrir este asistente en cualquier momento desde <strong>Ajustes</strong>.
            </p>
          </div>
        )}

        {notice && <Notice error={notice.error}>{notice.text}</Notice>}
      </div>

      <div className="wizard-footer">
        <button
          type="button"
          className="button text-button"
          disabled={busy}
          onClick={() => {
            if (dismissFailed) {
              onClose();
            } else {
              void saveWizard(false, true);
            }
          }}
        >
          {dismissFailed ? 'Cerrar sin guardar' : 'Omitir por ahora'}
        </button>
        <div className="actions">
          {step > 0 && (
            <button type="button" className="button" disabled={busy} onClick={() => setStep(s => Math.max(0, s - 1))}>
              <ArrowLeft size={14} aria-hidden="true"/> Anterior
            </button>
          )}
          {step === 1 ? (
            <button type="button" className="button primary" disabled={busy} onClick={() => void confirmBrowserSelection()}>
              {selectedId ? 'Guardar y continuar' : 'Continuar sin navegador'} <ArrowRight size={14} aria-hidden="true"/>
            </button>
          ) : step < STEPS.length - 1 ? (
            <button type="button" className="button primary" disabled={busy} onClick={() => setStep(s => Math.min(STEPS.length - 1, s + 1))}>
              Siguiente <ArrowRight size={14} aria-hidden="true"/>
            </button>
          ) : (
            <button type="button" className="button primary" disabled={busy} onClick={() => void saveWizard(true, false)}>
              Empezar a usar Algora
            </button>
          )}
        </div>
      </div>
    </dialog>
  );
}
