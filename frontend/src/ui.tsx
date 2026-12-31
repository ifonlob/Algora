import { AlertCircle, ArrowRight, BookOpen, Check, ChevronLeft, ChevronRight, ExternalLink, RotateCw } from 'lucide-react';
import { useEffect, useId, useRef } from 'react';
import type { PropsWithChildren, ReactNode } from 'react';
import { diffLines } from 'diff';
import { isAutonomousDesktop, openExternalUrl } from './desktopRuntime';
import type { Origin, Outcome, RunState, Scheme, Work } from './types';

export const levels = ['Sin clasificar', 'Iniciación', 'Básico', 'Intermedio', 'Intermedio alto', 'Avanzado'];

export function Difficulty({ level = 0 }: { level?: number }) {
  if (!level || !levels[level]) return <span className="muted">{levels[0]}</span>;
  return <span className="difficulty" data-level={level}>
    <svg aria-hidden="true" width="18" height="14" viewBox="0 0 18 14" fill="currentColor">
      {[1, 2, 3, 4, 5].map(step => <rect key={step} x={(step - 1) * 4} y={12 - step * 2}
        width="2" height={step * 2 + 1} rx=".6" opacity={step <= level ? 1 : .2}/>)}
    </svg>
    {levels[level]}
  </span>;
}

export const workName: Record<Work, string> = {
  NEW: 'Sin empezar', ACTIVE: 'En curso', PARKED: 'Aparcado', REVIEW: 'Pendiente de repaso',
};
export const schemeName: Record<Scheme, string> = {
  GENERIC: 'Sin determinar (neutra)', COUNT: 'Número de casos', SENTINEL: 'Centinela simple',
  SENTINEL_MULTI: 'Centinela doble (pareja)', EOF: 'Hasta fin de entrada (EOF)', SINGLE: 'Caso único',
};
export const originName: Record<Origin, string> = {
  PUBLIC: 'Muestra pública', PERSONAL: 'Personal', VALIDATED: 'Adicional validada', PROPOSED: 'Propuesta pendiente',
};
export const runName: Record<RunState, string> = {
  QUEUED: 'En cola', COMPILING: 'Compilando', RUNNING: 'Ejecutando', DONE: 'Finalizada', FAILED: 'Fallo del servicio',
  CANCELING: 'Cancelando', CANCELED: 'Cancelada',
};
export const outcomeName: Record<Outcome, string> = {
  MATCH: 'Coincide con la salida esperada', DIFFERENT: 'Salida diferente', OBSERVED: 'Observada · sin corrección',
  COMPILE_ERROR: 'Error de compilación', RUNTIME_ERROR: 'Error de ejecución', TIME_LIMIT: 'Límite de tiempo',
  MEMORY_LIMIT: 'Límite de memoria', OUTPUT_LIMIT: 'Límite de salida', SERVICE_ERROR: 'Fallo del ejecutor',
  INVALID_OUTPUT: 'Salida de texto no válida',
};

export function timestamp(date: string) {
  return new Intl.DateTimeFormat('es-ES', { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(date));
}

export function dateInput() {
  const now = new Date();
  const local = new Date(now.getTime() - now.getTimezoneOffset() * 60000);
  return local.toISOString().slice(0, 10);
}

export function Notice({ children, error = false }: PropsWithChildren<{ error?: boolean }>) {
  return <div className={`notice ${error ? 'notice-error' : ''}`} role={error ? 'alert' : 'status'}>
    {error ? <AlertCircle size={17} aria-hidden="true" /> : <BookOpen size={17} aria-hidden="true" />}
    <div>{children}</div>
  </div>;
}

export function LoadState({ error, retry, text = 'Cargando…' }: { error?: string; retry?: () => void; text?: string }) {
  if (error) return <Notice error>{error} {retry && <button className="button text-button" onClick={retry}><RotateCw size={15} aria-hidden="true" /> Reintentar</button>}</Notice>;
  return <div className="loading" role="status">{text}</div>;
}

export function Chip({ children, tone = 'neutral' }: PropsWithChildren<{ tone?: 'neutral' | 'ok' | 'warn' | 'danger' | 'blue' }>) {
  return <span className={`chip ${tone}`}>{tone === 'ok' && <Check size={13} aria-hidden="true" />}{children}</span>;
}

export function External({ url, children }: PropsWithChildren<{ url: string }>) {
  return <a className="inline-link" href={url} target="_blank" rel="noreferrer"
    onClick={event => {
      if (isAutonomousDesktop()) {
        event.preventDefault();
        void openExternalUrl(url);
      }
    }}>{children}<ExternalLink size={14} aria-hidden="true" /></a>;
}

export function Title({ title, children, action }: PropsWithChildren<{ title: string; action?: ReactNode }>) {
  return <header className="page-title"><div><h1>{title}</h1>{children && <p>{children}</p>}</div>{action}</header>;
}

export function Empty({ title, children, action }: PropsWithChildren<{ title: string; action?: ReactNode }>) {
  return <div className="empty"><BookOpen size={24} aria-hidden="true" /><div><h3>{title}</h3>{children && <p>{children}</p>}{action}</div></div>;
}

export function Pagination({ page, more, onChange }: { page: number; more: boolean; onChange: (page: number) => void }) {
  if (page === 0 && !more) return null;
  return <nav className="pagination" aria-label="Paginación">
    <button className="button" disabled={page === 0} onClick={() => onChange(page - 1)}><ChevronLeft size={16} aria-hidden="true" /> Anterior</button>
    <span>Página {page + 1}</span>
    <button className="button" disabled={!more} onClick={() => onChange(page + 1)}>Siguiente <ChevronRight size={16} aria-hidden="true" /></button>
  </nav>;
}

export function CodeDiff({ before, after }: { before: string; after: string }) {
  const diff = diffLines(before, after, { timeout: 160 });
  if (!diff) return <Notice>Hay demasiados cambios para calcular el diff de forma interactiva.</Notice>;
  if (before === after) return <p className="muted">El contenido es idéntico.</p>;
  return <pre className="code-diff" tabIndex={0} role="region" aria-label="Diferencias de código">{diff.map((part, i) => <span key={i}
    className={part.added ? 'added' : part.removed ? 'removed' : ''}>
    {part.value.replace(/^(?!$)/gm, part.added ? '+ ' : part.removed ? '− ' : '  ')}
  </span>)}</pre>;
}

export function ProblemLink({ id, children, review = false }: PropsWithChildren<{ id: number; review?: boolean }>) {
  return <a className="inline-link" href={`#/reto/${id}${review ? '?repaso=1' : ''}`}>{children ?? `Reto #${id}`} <ArrowRight size={15} aria-hidden="true" /></a>;
}

function focusReturnTarget(target: HTMLElement | null) {
  if (!target || target === document.body || !target.isConnected) return;
  if (!target.matches('button, a[href], input, select, textarea, [tabindex]')) return;
  if ((target as HTMLButtonElement).disabled) return;
  target.focus();
}

export function ConfirmDialog({
  open,
  title,
  message,
  confirmLabel,
  cancelLabel = 'Cancelar',
  busy = false,
  returnFocusRef: externalReturnFocusRef,
  onConfirm,
  onCancel,
}: {
  open: boolean;
  title: string;
  message: string;
  confirmLabel: string;
  cancelLabel?: string;
  busy?: boolean;
  returnFocusRef?: React.RefObject<HTMLElement | null>;
  onConfirm: () => void;
  onCancel: () => void;
}) {
  const titleId = useId();
  const descId = useId();
  const dialogRef = useRef<HTMLDialogElement>(null);
  const cancelBtnRef = useRef<HTMLButtonElement>(null);
  const returnFocusRef = useRef<HTMLElement | null>(null);
  const wasOpenRef = useRef(false);

  useEffect(() => {
    const el = dialogRef.current;
    if (open && !wasOpenRef.current) {
      wasOpenRef.current = true;
      const active = document.activeElement;
      returnFocusRef.current =
        externalReturnFocusRef?.current
        ?? (active instanceof HTMLElement && active !== document.body ? active : null);
      if (el && !el.open) el.showModal();
      cancelBtnRef.current?.focus();
    } else if (!open && wasOpenRef.current) {
      wasOpenRef.current = false;
      if (el?.open) el.close();
      const target = returnFocusRef.current;
      returnFocusRef.current = null;
      requestAnimationFrame(() => {
        if (target && (target as HTMLButtonElement).disabled) {
          requestAnimationFrame(() => focusReturnTarget(target));
        } else {
          focusReturnTarget(target);
        }
      });
    }
  }, [open, externalReturnFocusRef]);

  if (!open) return null;
  return (
    <dialog
      ref={dialogRef}
      className="practice-dialog"
      aria-labelledby={titleId}
      aria-describedby={descId}
      aria-busy={busy}
      onCancel={event => {
        event.preventDefault();
        if (!busy) onCancel();
      }}
    >
      <h2 id={titleId}>{title}</h2>
      <p id={descId}>{message}</p>
      <div className="actions wrap">
        <button ref={cancelBtnRef} className="button" type="button" disabled={busy} onClick={onCancel}>
          {cancelLabel}
        </button>
        <button className="button primary" type="button" disabled={busy} onClick={onConfirm}>
          {confirmLabel}
        </button>
      </div>
    </dialog>
  );
}
