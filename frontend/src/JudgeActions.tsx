import { useRef, useState } from 'react';
import { ExternalLink } from 'lucide-react';
import { api, message, stored, writeStored } from './api';
import type { Language, Official, Revision } from './types';
import { dateInput, Notice } from './ui';

type Submission = {
  revisionId: string; sessionId: string | null; clientOperationId: string; date: string;
};

export function JudgeActions({ id, generation, language, code, sessionId, review, disabled, onOfficial }: {
  id: number; generation: string; language: Language; code: string; sessionId: string | null;
  review: boolean; disabled: boolean; onOfficial: () => void;
}) {
  const base = `/problems/${id}`;
  const storage = `algora:submission:${generation}:${id}:${language}:${review ? sessionId : 'practice'}`;
  const [last, setLast] = useState(() => stored<Submission | null>(storage, null));
  const [selected, setSelected] = useState<{ submission: Submission | null; code: string }>();
  const [reflection, setReflection] = useState('');
  const [autonomous, setAutonomous] = useState(false);
  const [scheduleReview, setScheduleReview] = useState(false);
  const [status, setStatus] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const dialog = useRef<HTMLDialogElement>(null);
  const write = { generation, method: 'POST' };
  const url = `https://aceptaelreto.com/problem/send.php?id=${id}`;

  async function snapshot(source: string) {
    const revision = await api<Revision>(`${base}/revisions`, { ...write,
      data: { language, code: source, name: 'Código preparado para el juez' } });
    const submission = { revisionId: revision.id, sessionId, clientOperationId: crypto.randomUUID(), date: dateInput() };
    setLast(submission);
    if (!writeStored(storage, submission)) setError('No se pudo recordar el envío al recargar. La revisión está en Historial.');
    return submission;
  }

  async function prepare() {
    setBusy(true); setError(''); setStatus('');
    // Reservar la pestaña con el gesto del usuario; no enviar código al juez.
    const tab = window.open('about:blank', '_blank');
    if (tab) tab.opener = null;
    try {
      const { revisionId } = await snapshot(code);
      if (tab && !tab.closed) tab.location.replace(url);
      setStatus(`Revisión ${revisionId.slice(0, 8)} preparada. Completa el envío manualmente en el juez.`);
    } catch (issue) { tab?.close(); setError(message(issue)); }
    finally { setBusy(false); }
  }

  async function choose(submission: Submission | null) {
    setBusy(true); setError(''); setStatus('');
    setReflection(''); setAutonomous(false); setScheduleReview(false);
    try {
      const revision = submission ? await api<Revision>(
        `${base}/revisions/${encodeURIComponent(submission.revisionId)}`) : null;
      if (submission && (!revision || revision.language !== language || revision.code == null)) {
        setError('No se pudo comprobar el código enviado. Comprueba la revisión en Historial.');
        return;
      }
      setSelected({ submission, code: revision?.code ?? code });
      if (!dialog.current?.open) dialog.current?.showModal();
    } catch (issue) { setError(message(issue)); }
    finally { setBusy(false); }
  }

  // La instantánea pudo prepararse sin sesión o en una anterior (#108): si el
  // código enviado es el que está ahora en el editor, la confirmación se
  // vincula a la sesión actual; en otro caso se conserva la sesión original.
  function linkedSessionId(submission: Submission | null, sentCode: string) {
    return sessionId && sentCode === code ? sessionId : submission?.sessionId ?? null;
  }

  async function confirm() {
    if (busy || !selected) return;
    setBusy(true); setError('');
    try {
      const submission = selected.submission ?? await snapshot(selected.code);
      setSelected({ ...selected, submission });
      const effectiveSessionId = linkedSessionId(submission, selected.code);
      const closesSession = !!sessionId && effectiveSessionId === sessionId;
      const result = await api<Official>(`${base}/official`, { ...write, data: {
        ...submission, sessionId: effectiveSessionId, verdict: 'AC',
        reference: 'Confirmación manual desde el editor',
        ...(closesSession ? { reflection, autonomous, scheduleReview } : {}),
      } });
      setLast(null);
      try { localStorage.removeItem(storage); } catch { /* Sin almacenamiento, el estado ya quedó limpio. */ }
      setStatus(`Aceptación del juez (AC) registrada para la revisión ${result.revisionId.slice(0, 8)}. ` +
        (closesSession
          ? 'La sesión actual se ha cerrado con la revisión enviada.'
          : 'No se atribuye a una nueva sesión.'));
      dialog.current?.close();
      setSelected(undefined);
      onOfficial();
    } catch (issue) { setError(message(issue)); }
    finally { setBusy(false); }
  }

  const willCloseSession = !!selected && !!sessionId
    && linkedSessionId(selected.submission, selected.code) === sessionId;

  return <>
    <button className="button" disabled={busy || disabled || !code.trim()} onClick={() => void prepare()}>
      <ExternalLink size={16}/> Enviar al juez</button>
    <button className="button" disabled={busy || disabled || (!last && !code.trim())}
      title="Registrar manualmente la aceptación del juez" onClick={() => void choose(last)}>Confirmar AC</button>
    {status && <Notice>{status} <a href={url} target="_blank" rel="noreferrer">Abrir juez</a></Notice>}
    {error && !dialog.current?.open && <Notice error>{error}</Notice>}
    <dialog ref={dialog} className="practice-dialog" aria-label="Declarar aceptación manual"
      onCancel={event => { if (busy) event.preventDefault(); else setSelected(undefined); }}>
      {selected && <>
        <h2>¿El juez aceptó esta revisión?</h2>
        <p>{selected.code === code ? 'Revisión actual' : 'Revisión anterior'} · {selected.submission?.revisionId.slice(0, 8) ?? 'Se guardará al confirmar'}
          {' · '}{language} · {selected.submission?.date ?? dateInput()}</p>
        <p>Declaración manual, sin verificación automática. Confirma solo si enviaste exactamente este código y recibiste AC.</p>
        <pre className="code-diff">{selected.code}</pre>
        {willCloseSession ? <>
          <p>Al registrar el AC se cerrará la sesión actual con esta revisión enviada.</p>
          <label>Reflexión (opcional)<textarea rows={3} maxLength={4000} value={reflection}
            onChange={event => setReflection(event.target.value)}
            placeholder="¿Qué aprendí, qué error corregí y qué quiero practicar?"/></label>
          <label className="check"><input type="checkbox" checked={autonomous}
            onChange={event => setAutonomous(event.target.checked)}/>
            Puedo volver a explicar y aplicar el enfoque por mi cuenta</label>
          <label className="check"><input type="checkbox" checked={scheduleReview}
            onChange={event => setScheduleReview(event.target.checked)}/> Programar el próximo repaso</label>
        </> : (selected.submission && selected.submission.sessionId !== sessionId) || !sessionId
          ? <p>Este envío no está vinculado a la sesión actual. El registro no reescribe sesiones cerradas.</p> : null}
        {error && <Notice error>{error}</Notice>}
        <div className="actions wrap">
          <button className="button primary" disabled={busy} onClick={() => void confirm()}>
            {!selected.submission || selected.submission.date === dateInput() ? 'Sí, registrar AC de hoy' : 'Sí, registrar AC de esa fecha'}</button>
          {code.trim() && selected.submission && (selected.code !== code || selected.submission.sessionId !== sessionId) &&
            <button className="button" disabled={busy} onClick={() => void choose(null)}>Usar código actual</button>}
          <button className="button" disabled={busy} onClick={() => {
            dialog.current?.close(); setSelected(undefined); setError('');
          }}>Cancelar</button>
        </div>
        <p>Para otra revisión o fecha, usa Historial → Resultado oficial.</p>
      </>}
    </dialog>
  </>;
}
