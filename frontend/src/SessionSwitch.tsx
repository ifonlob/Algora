import { useEffect, useRef, useState } from 'react';
import { api, message, useRemote } from './api';
import type { Session, Workspace } from './types';
import { Notice } from './ui';

export function sessionHref(session: Session) {
  return `#/reto/${session.problemId}${session.review ? '?repaso=1' : ''}`;
}

type Target = { problemId: number; review: boolean; resumeId?: string; create?: (query: string) => Promise<Session> };

// Una sesión retomada conserva la decisión que la originó. No se vuelve a
// atribuir a la oferta de hoy, aunque coincidan reto y modalidad.
export function useSessionSwitch(workspace: Workspace | undefined, active: Session | null | undefined,
  refresh: () => void, opened?: () => void) {
  const paused = useRemote<Session[]>('/sessions/paused');
  const [pending, setPending] = useState<{ previous: Session; target: Target }>();
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const lock = useRef(false);
  const dialog = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    if (pending) dialog.current?.showModal();
  }, [pending]);

  async function change(target: Target, previous?: Session) {
    // undefined: aún no se ha leído el dashboard; solo null acredita que no hay activa.
    if (lock.current || !workspace || active === undefined) return;
    setError('');
    if (!previous && active) {
      if (active.problemId === target.problemId && active.review === target.review &&
          (!target.resumeId || target.resumeId === active.id)) {
        window.location.hash = sessionHref(active);
        opened?.();
      } else setPending({ previous: active, target });
      return;
    }
    lock.current = true;
    setBusy(true);
    const { generation, preferences } = workspace;
    const query = previous ? `?previous=${encodeURIComponent(previous.id)}` : '';
    const origin = window.location.href;
    try {
      const list = await api<Session[]>('/sessions/paused');
      if (origin !== window.location.href) return;
      const suspended = target.resumeId ? list.find(s => s.id === target.resumeId)
        : list.find(s => s.problemId === target.problemId && s.review === target.review);
      if (target.resumeId && !suspended) {
        paused.reload(); refresh();
        setError('Esta sesión ya no está suspendida. Comprueba si se retomó o terminó en otra pestaña.');
        return;
      }
      const session = suspended ? await api<Session>(`/sessions/${suspended.id}/resume${query}`, { method: 'PUT', generation }) : target.create
        ? await target.create(query)
        : await api<Session>(`/sessions${query}`, { method: 'POST', generation, data: {
          problemId: target.problemId, review: target.review, goal: preferences.goal, minutes: preferences.minutes,
        } });
      if (origin !== window.location.href) return;
      window.location.hash = sessionHref(session);
      opened?.();
    } catch (issue) {
      // Puede haberse perdido la respuesta después del commit.
      paused.reload();
      refresh();
      if (previous || !target.create) setError(`${message(issue)} Comprueba la sesión activa o retoma una suspendida desde Plan.`);
      else throw issue;
    } finally {
      setPending(undefined);
      lock.current = false;
      setBusy(false);
    }
  }

  const controls = <>
    {error && <Notice error>{error}</Notice>}
    {pending && <dialog ref={dialog} className="practice-dialog" aria-label="Cambiar de práctica"
      onCancel={event => { if (busy) event.preventDefault(); else setPending(undefined); }}>
      <h2>¿Cambiar al reto #{pending.target.problemId}?</h2>
      <p>Tienes {pending.previous.review ? 'un repaso' : 'una sesión'} en #{pending.previous.problemId}.
        Puedes continuar o terminar allí, o suspender sin valorar el intento ni perder tu borrador.</p>
      <div className="actions wrap">
        <button className="button primary" disabled={busy}
          onClick={() => void change(pending.target, pending.previous)}>Suspender y cambiar</button>
        <a className="button" href={busy ? undefined : sessionHref(pending.previous)} aria-disabled={busy}
          onClick={() => !busy && setPending(undefined)}>Continuar o finalizar #{pending.previous.problemId}</a>
        <button className="button" disabled={busy} onClick={() => setPending(undefined)}>Cancelar</button>
      </div>
    </dialog>}
  </>;

  const suspendedList = paused.error ? <Notice error>{paused.error}
    <button className="button compact" onClick={paused.reload}>Reintentar sesiones suspendidas</button></Notice>
    : paused.value?.length ? <div className="session-bar actions wrap">
      <strong>Sesiones suspendidas</strong>
      {paused.value.map(s => <button key={s.id} className="button compact" disabled={busy || !workspace || active === undefined}
        onClick={() => void change({ problemId: s.problemId, review: s.review, resumeId: s.id })}>
        Retomar #{s.problemId}{s.review ? ' · Repaso' : ''}</button>)}
    </div> : null;
  return { change, controls, suspendedList, busy };
}
