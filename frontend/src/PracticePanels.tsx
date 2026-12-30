import { useEffect, useRef, useState } from 'react';
import { Archive, Bot, Check, Clock3, FlaskConical, GitCompare, Hash, Plus, RotateCcw, SearchCheck, Square, Terminal } from 'lucide-react';
import { api, ApiError, message, useRemote } from './api';
import { languages } from './languages';
import type {
  Attempt, Classification, JudgeLink, Language, Official, Origin, ProblemDetail, Revision, Run, RunDetail, Scheme, Services, Study,
  TestCase, TutorAction, TutorReview, Verdict, Workspace,
} from './types';
import { profileCompatibility } from './types';
import { Chip, CodeDiff, ConfirmDialog, Empty, LoadState, Notice, Pagination, dateInput, levels, originName, outcomeName,
  runName, schemeName, timestamp, workName } from './ui';

export function Notebook({ study, onSave, detail, blind, savingStudy }: {
  study: Study; onSave: (study: Study) => Promise<void>; detail: ProblemDetail; blind: boolean; savingStudy: boolean;
}) {
  const [edits, setEdits] = useState<Partial<Study>>({});
  const values = { ...study, ...edits };
  const classification = values.classification;
  const [status, setStatus] = useState<{ error: boolean; text: string }>();
  const pendingText = Object.keys(edits).length ? 'Cambios sin guardar.' : status?.text;
  function edit(change: Partial<Study>) {
    setEdits(previous => ({ ...previous, ...change }));
    setStatus(undefined);
  }
  function setClassification(next: Classification | null) { edit({ classification: next }); }
  async function submit() {
    if (savingStudy) return;
    setStatus(undefined);
    try {
      await onSave({ ...values, classification: blind ? study.classification : classification });
      setEdits(current => current === edits ? {} : current);
      setStatus({ error: false, text: 'Ficha personal guardada.' });
    } catch (issue) { setStatus({ error: true, text: message(issue) }); }
  }
  return <form className="stack notebook" onSubmit={e => { e.preventDefault(); void submit(); }}>
    <h2>Mis notas y estado</h2>
    <div className="form-grid">
      <label>Trabajo<select value={values.work} onChange={e => edit({ work: e.target.value as Study['work'] })}>
        {Object.entries(workName).map(([v, name]) => <option value={v} key={v}>{name}</option>)}
      </select></label>
      <label>Fecha de repaso<input type="date" value={values.reviewAt ?? ''} onChange={e => edit({ reviewAt: e.target.value || null })}/></label>
    </div>
    <label>Notas, razonamiento y errores<textarea rows={5} maxLength={12000} value={values.notes}
      placeholder="Anota lo que comprobaste y qué probarías después." onChange={e => edit({ notes: e.target.value })}/></label>
    <label>Dificultad para mí<select data-level={values.personalLevel ?? ''} value={values.personalLevel ?? ''} onChange={e => edit({
      personalLevel: e.target.value ? Number(e.target.value) : null,
    })}><option value="">Sin valoración personal</option>{levels.slice(1).map((level, index) => <option value={index + 1} key={level}>{level}</option>)}</select></label>
    <label>Esquema de entrada personal<select value={values.inputScheme ?? ''} onChange={e => edit({
      inputScheme: (e.target.value || null) as Scheme | null,
    })}><option value="">Usar sugerencia del catálogo</option>
      {Object.entries(schemeName).map(([v, name]) => <option value={v} key={v}>{name}</option>)}</select></label>
    <p className="muted">Guardar esta preferencia no sustituye tu código. Para cambiar el editor, elige el esquema en Plantillas.</p>
    <details><summary>Importar enunciado personal</summary>
      <p className="muted">Pega texto que puedas conservar para tu práctica. Puedes incluir entrada, salida y restricciones. Se guarda como texto.</p>
      <label>Enunciado privado<textarea rows={5} maxLength={24000} value={values.privateStatement}
        onChange={e => edit({ privateStatement: e.target.value })}/></label>
    </details>
    {!blind && <details><summary>Revisar clasificación didáctica</summary>
      <p className="muted">Los cambios se registran como revisión personal. El nivel general se conserva separado de tu valoración.</p>
      {classification ? <>
        <label>Nivel general<select data-level={classification.level} value={classification.level} onChange={e => setClassification({ ...classification, level: Number(e.target.value) })}>
          {levels.slice(1).map((level, index) => <option value={index + 1} key={level}>{level}</option>)}</select></label>
        <label>Conceptos (separados por comas)<input defaultValue={classification.concepts.join(', ')} maxLength={400}
          onChange={e => setClassification({ ...classification, concepts: tags(e.target.value) })}/></label>
        <label>Prerrequisitos (separados por comas)<input defaultValue={classification.prerequisites.join(', ')} maxLength={400}
          onChange={e => setClassification({ ...classification, prerequisites: tags(e.target.value) })}/></label>
        <label>Motivo<textarea required maxLength={400} rows={2} value={classification.reason}
          onChange={e => setClassification({ ...classification, reason: e.target.value })}/></label>
        <label>Confianza<select value={classification.confidence} onChange={e => setClassification({ ...classification,
          confidence: e.target.value as Classification['confidence'] })}><option>BAJA</option><option>MEDIA</option><option>ALTA</option></select></label>
        <button className="button" type="button" onClick={() => setClassification(null)}>Quitar revisión personal</button>
      </> : <button className="button" type="button" onClick={() => {
        const source = detail.problem.classification;
        setClassification({ level: source?.level ?? 1, concepts: (source?.concepts ?? detail.problem.concepts ?? []).slice(0, 12), prerequisites: source?.prerequisites ?? [],
          reason: source?.reason ?? '', confidence: source?.confidence ?? 'BAJA' });
      }}>Definir clasificación</button>}
    </details>}
    <button className="button primary" disabled={savingStudy}>Guardar ficha personal</button>
    {status?.error ? <Notice error>{status.text}</Notice> :
      pendingText && <p className="muted" role="status">{pendingText}</p>}
  </form>;
}

function tags(input: string) { return [...new Set(input.split(',').map(value => value.trim()).filter(Boolean))].slice(0, 12); }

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

export function History({ id, workspace, language, draftCode, canRestore, onRestore, onRun, reviewMode, official,
  sessionId }: {
  id: number; workspace: Workspace; language: Language; draftCode: (language: Language) => string;
  canRestore: (language: Language) => boolean;
  onRestore: (revision: Revision) => Promise<void>; onRun: (id: string) => void; reviewMode: boolean;
  official: ReturnType<typeof useRemote<Official[]>>;
  sessionId?: string | null;
}) {
  const base = `/problems/${id}`;
  const [page, setPage] = useState(0);
  const [show, setShow] = useState(!reviewMode);
  const revisions = useRemote<Revision[]>(show ? `${base}/revisions?page=${page}` : null);
  const runs = useRemote<Run[]>(show ? `${base}/runs?page=${page}` : null);
  const officialLinks = useRemote<JudgeLink[]>(`${base}/official-links`);
  const linkByOfficial = new Map((officialLinks.value ?? []).map(link => [link.officialResultId, link]));
  const lastOfficialSig = useRef<string | undefined>(undefined);
  useEffect(() => {
    if (!official.value) return;
    const sig = official.value.map(item => item.id).join(',');
    if (lastOfficialSig.current !== undefined && lastOfficialSig.current !== sig) {
      officialLinks.reload();
    }
    lastOfficialSig.current = sig;
  }, [official.value, officialLinks.reload]);
  const [selection, select] = useState('');
  const revision = useRemote<Revision>(selection ? `${base}/revisions/${selection}` : null);
  const selected = revision.value;
  const [name, setName] = useState('');
  const [verdict, setVerdict] = useState<Verdict>('AC');
  const [date, setDate] = useState(dateInput);
  const [reference, setReference] = useState('');
  const [status, setStatus] = useState<{ error: boolean; text: string }>();
  const [working, setWorking] = useState(false);
  const [confirmQuickAc, setConfirmQuickAc] = useState(false);
  const [pendingRestore, setPendingRestore] = useState<Revision | null>(null);
  const restoreInFlight = useRef(false);
  const write = { method: 'POST', generation: workspace.generation };
  // Fase A (AUDITORIA-ASTRA): cada declaración lógica tiene su clientOperationId.
  // Si la respuesta se pierde se conserva para el reintento de la MISMA
  // declaración; una revisión distinta o una nueva declaración genera otro.
  const [quickOperation, setQuickOperation] = useState<{ key: string; clientOperationId: string } | null>(null);
  const [declareOperation, setDeclareOperation] = useState<{ key: string; clientOperationId: string } | null>(null);

  function operationFor(current: { key: string; clientOperationId: string } | null, key: string,
    store: (operation: { key: string; clientOperationId: string }) => void) {
    if (current?.key === key) return current.clientOperationId;
    const clientOperationId = crypto.randomUUID();
    store({ key, clientOperationId });
    return clientOperationId;
  }

  async function confirmQuickAcceptance() {
    if (!selection || working) return;
    const clientOperationId = operationFor(quickOperation, `${selection}:AC:${dateInput()}:Confirmación rápida desde el editor:${sessionId ?? ''}`,
      setQuickOperation);
    setWorking(true); setStatus(undefined);
    try {
      const saved = await api<{ official: Official; fresh: boolean; closedSessionId: string | null; closeReason: string }>(
        `${base}/official?includeClose=true`, { ...write, data: {
          revisionId: selection, verdict: 'AC', date: dateInput(),
          reference: 'Confirmación rápida desde el editor', clientOperationId,
          ...(sessionId ? { sessionId, reflection: '', autonomous: false, scheduleReview: false } : {}),
        } });
      official.reload(); officialLinks.reload(); setConfirmQuickAc(false); setQuickOperation(null);
      // Solo la transacción de declaración acredita el cierre. REPLAY no lo vuelve a ejecutar.
      let closure = sessionId ? 'No se pudo confirmar el cierre de la sesión.' : 'Sin sesión vinculada.';
      if (sessionId && saved.official?.sessionId === sessionId && saved.official.revisionId === selection) {
        if (saved.fresh && saved.closeReason === 'CLOSED' && saved.closedSessionId === sessionId) {
          closure = 'La sesión se ha cerrado con esta revisión.';
        } else if (saved.closeReason === 'PAUSED') closure = 'La sesión está suspendida.';
        else if (saved.closeReason === 'ALREADY_CLOSED') closure = 'La sesión ya había terminado.';
      }
      setStatus({ error: false, text: `AC declarado para la revisión ${selection.slice(0, 8)}. `
        + `${closure} La declaración por sí sola no garantiza aprendizaje automático.` });
    } catch (issue) { setStatus({ error: true, text: message(issue) }); }
    finally { setWorking(false); }
  }

  async function perform(action: () => Promise<unknown>, text: string) {
    setWorking(true); setStatus(undefined);
    try { await action(); setStatus({ error: false, text }); }
    catch (issue) { setStatus({ error: true, text: message(issue) }); }
    finally { setWorking(false); }
  }
  return <div className="stack history">
    <h2>Historial de trabajo</h2>
    {!show ? <Notice>Las revisiones previas están ocultas durante el repaso. <button className="button" onClick={() => setShow(true)}>Mostrar historial</button></Notice> : <>
      <form className="inline-form" onSubmit={e => { e.preventDefault(); void perform(async () => {
        const saved = await api<Revision>(`${base}/revisions`, { ...write, data: { code: draftCode(language), name, language } });
        setName(''); select(saved.id); setPage(0); revisions.reload();
      }, 'Revisión guardada.'); }}>
        <label>Nombre de la alternativa<input value={name} onChange={e => setName(e.target.value)} placeholder="Por ejemplo, lectura por tokens" maxLength={100} required/></label>
        <button className="button" disabled={working}><Plus size={16}/> Guardar revisión</button>
      </form>
      {!revisions.value ? <LoadState error={revisions.error} retry={revisions.reload}/> : <>
        {revisions.value.length === 0 ? <p className="muted">Se crea una revisión al ejecutar o guardar un hito.</p> :
          <label>Revisión para comparar<select value={selection} onChange={e => {
            select(e.target.value); setConfirmQuickAc(false); setQuickOperation(null); setDeclareOperation(null);
          }}>
            <option value="">Selecciona una revisión</option>{selection && !revisions.value.some(r => r.id === selection) && <option value={selection}>Revisión seleccionada</option>}
            {revisions.value.map(item => <option value={item.id} key={item.id}>{item.name} · {languages[item.language].label} · {timestamp(item.createdAt)}</option>)}
          </select></label>}
        <Pagination page={page} more={revisions.value.length === 30 || runs.value?.length === 30} onChange={setPage}/>
      </>}
      {selection && (selected?.code == null ? <LoadState error={revision.error} retry={revision.reload}/> :
        <div className="stack">
          <h3><GitCompare size={17}/> Revisión frente al borrador de {languages[selected.language].label}</h3>
          <CodeDiff before={selected.code} after={draftCode(selected.language)}/>
          {!reviewMode && <button className="button" disabled={working || !canRestore(selected.language)} onClick={() => {
            setPendingRestore(selected);
          }}><RotateCcw size={16}/> Restaurar esta revisión</button>}
        </div>)}
      <h3>Ejecuciones registradas</h3>
      {runs.error && <Notice error>{runs.error}</Notice>}
      <ul className="records">{runs.value?.map(run => <li key={run.id}><div>
        <p>{runName[run.state]} · {languages[run.language].label} · {timestamp(run.createdAt)}</p><small className="mono">{run.revisionId.slice(0, 8)}</small></div>
        <button className="button" onClick={() => onRun(run.id)}>Ver resultado</button></li>)}</ul>
    </>}
    <h3>Resultado oficial</h3>
    {official.error ? <LoadState error={official.error} retry={official.reload}/> :
      !official.value ? <p className="muted" role="status">Consultando resultados oficiales…</p> :
      !official.value.length ? <p className="muted">No hay un resultado oficial registrado.</p> :
      <ul className="records">{official.value.map(item => {
        const link = linkByOfficial.get(item.id);
        const rawLabel = link ? formatVerdictRaw(link.verdictRaw) : null;
        const effectiveVerdict = link?.verdict ?? item.verdict;
        const showRaw = !!rawLabel && (rawLabel !== item.verdict || link?.verdictRaw === 'OL' || link?.verdictRaw === 'IR' || link?.verdictRaw === 'TL' || link?.verdictRaw === 'ML');
        return <li key={item.id}>
          <div className="stack">
            <div className="actions wrap">
              <strong>{item.verdict} · Declarado por mí</strong>
              {link?.remoteEvidence === 'WS_CONTRASTED' && (
                <Chip tone="blue"><SearchCheck size={13} aria-hidden="true"/> Resultado consultado · código sin confirmar</Chip>
              )}
              {link?.remoteEvidence === 'OBSERVED_ID' && (
                <Chip tone="neutral"><Hash size={13} aria-hidden="true"/> Envío #{link.remoteId} observado · código sin confirmar</Chip>
              )}
              {link?.importedHistory && (
                <Chip tone="warn"><Archive size={13} aria-hidden="true"/> histórico importado</Chip>
              )}
            </div>
            <p>{item.date} · {item.reference}</p>
            {link && (
              <small className="muted actions wrap">
                <span className="mono">Envío #{link.remoteId}</span>
                {showRaw && <span>· {rawLabel}{link.verdictRaw && link.verdictRaw !== rawLabel ? ` (${link.verdictRaw})` : ''}</span>}
                {link.remoteEvidence === 'WS_CONTRASTED' && isMetricVerdict(effectiveVerdict) && link.executionMs != null && (
                  <span>· {link.executionMs} ms</span>
                )}
                {link.remoteEvidence === 'WS_CONTRASTED' && isMetricVerdict(effectiveVerdict) && link.memoryKib != null && (
                  <span>· {link.memoryKib} KiB</span>
                )}
                {link.remoteEvidence === 'WS_CONTRASTED' && effectiveVerdict === 'AC' && link.ranking != null && (
                  <span>· puesto #{link.ranking}</span>
                )}
              </small>
            )}
            <small className="mono">Revisión {item.revisionId.slice(0, 8)}</small>
          </div>
        </li>;
      })}</ul>}
    {officialLinks.error && <small className="muted" role="status">No se pudo consultar el detalle de vínculos con el juez.</small>}
    <div className="stack">
      <button className="button primary" type="button" disabled={!selection || working}
        onClick={() => setConfirmQuickAc(true)}>Confirmar aceptación del juez</button>
      {!selection && <p className="muted">Acción rápida: selecciona arriba la revisión exacta aceptada por el juez para registrar su AC con fecha de hoy.</p>}
      {confirmQuickAc && selection && <Notice>
        Vas a registrar el AC de la revisión seleccionada con fecha de hoy ({dateInput()}). Solo regístralo si el juez lo aceptó.
        {' '}<button className="button compact" type="button" disabled={working} onClick={() => void confirmQuickAcceptance()}>
          {working ? 'Registrando…' : 'Sí, registrar AC de hoy'}</button>{' '}
        <button className="button compact" type="button" disabled={working} onClick={() => setConfirmQuickAc(false)}>Cancelar</button>
      </Notice>}
    </div>
    {show && <details><summary>Registrar envío manualmente</summary>
      <form className="stack" onSubmit={e => { e.preventDefault(); void perform(async () => {
        const clientOperationId = operationFor(declareOperation, `${selection}:${verdict}:${date}:${reference}:${sessionId ?? ''}`,
          setDeclareOperation);
        await api(`${base}/official`, { ...write, data: { revisionId: selection, verdict, date, reference,
          clientOperationId, ...(sessionId ? { sessionId, reflection: '', autonomous: false, scheduleReview: false } : {}) } });
        setDeclareOperation(null);
        official.reload(); officialLinks.reload(); setReference('');
      }, 'Resultado oficial declarado.'); }}>
        <p className="muted">Selecciona arriba la revisión exacta que enviaste al juez.</p>
        <div className="form-grid">
          <label>Veredicto<select value={verdict} onChange={e => setVerdict(e.target.value as Verdict)}>
            {['AC', 'WA', 'PE', 'CE', 'RTE', 'TLE', 'MLE', 'RF', 'OTRO'].map(item => <option key={item}>{item}</option>)}
          </select></label>
          <label>Fecha del envío<input type="date" value={date} max={dateInput()} required onChange={e => setDate(e.target.value)}/></label>
        </div>
        <label>Referencia del envío<input required maxLength={250} value={reference} onChange={e => setReference(e.target.value)}/></label>
        <button className="button" disabled={!selection || working}>Registrar veredicto</button>
      </form>
    </details>}
    {status && <Notice error={status.error}>{status.text}</Notice>}
    <ConfirmDialog
      open={pendingRestore !== null}
      title="Restaurar revisión"
      message={pendingRestore
        ? `¿Restaurar este código en el borrador de ${languages[pendingRestore.language].label}? Se creará una revisión nueva.`
        : ''}
      confirmLabel="Restaurar"
      busy={working}
      onCancel={() => { if (!working && !restoreInFlight.current) setPendingRestore(null); }}
      onConfirm={async () => {
        const target = pendingRestore;
        if (!target || working || restoreInFlight.current) return;
        restoreInFlight.current = true;
        try {
          await perform(async () => {
            await onRestore(target);
            revisions.reload();
          }, 'Código restaurado en una revisión nueva.');
        } finally {
          setPendingRestore(null);
          restoreInFlight.current = false;
        }
      }}
    />
  </div>;
}

function visible(text: string, invisibles: boolean) {
  return invisibles ? text.replaceAll(' ', '·').replaceAll('\t', '⇥\t').replaceAll('\r', '␍').replaceAll('\n', '↵\n') : text;
}

export function TestText({ title, text, invisibles = false }: { title: string; text: string | null; invisibles?: boolean }) {
  return <div className="test-text"><h4>{title}</h4>
    {text === null ? <p className="muted">Sin salida esperada</p> :
      <pre aria-label={title} tabIndex={0}>{text === '' ? <span className="muted">(vacía)</span> : visible(text, invisibles)}</pre>}
  </div>;
}

function character(value: string | null) {
  if (value === null) return 'fin de salida';
  return ({ ' ': 'espacio', '\t': 'tabulador', '\r': 'retorno de carro', '\n': 'salto de línea' })[value] ?? `«${value}»`;
}

export function Results({ run, selected, matchesEditor, onCancel, failure, onRetry }: {
  run?: RunDetail; selected?: TestCase; matchesEditor: boolean;
  onCancel: () => void; failure?: string; onRetry: () => void;
}) {
  const [invisibles, setInvisibles] = useState(false);
  const active = run && isActive(run.run.state);
  return <div className="results-content">
    <div className="results-overview">
      <div className="actions wrap"><Terminal size={18}/><strong>Resultados</strong>
        {run && <Chip tone={run.run.state === 'FAILED' ? 'danger' : 'neutral'}>{runName[run.run.state]}</Chip>}
        {active && <button className="button compact" disabled={run.run.state === 'CANCELING'} onClick={onCancel}><Square size={14}/> Cancelar</button>}
      </div>
      <label className="check"><input type="checkbox" checked={invisibles} onChange={e => setInvisibles(e.target.checked)}/> Mostrar invisibles</label>
    </div>
    {failure && <Notice error>{failure} <button className="button compact" onClick={onRetry}>Actualizar resultado</button></Notice>}
    {!run ? selected ? <div className="sample-grid">
      <TestText title="Entrada de ejemplo" text={selected.stdin} invisibles={invisibles}/>
      <TestText title="Salida esperada" text={selected.expected} invisibles={invisibles}/>
    </div> : <Empty title="Aún no hay un resultado">Carga la muestra oficial o añade una entrada personal para ejecutar tu código.</Empty> :
      <>
        <p className="result-meta" role="status">
           Revisión <span className="mono">{run.run.revisionId.slice(0, 8)}</span> · {languages[run.run.language].label}
          {!matchesEditor && ' · Los resultados corresponden al código ejecutado.'}
          {' · '}{run.cases.filter(a => a.result).length}/{run.cases.length} pruebas evaluadas
        </p>
        {run.run.failure && <Notice error>{run.run.failure}</Notice>}
        {run.cases.map(attempt => <AttemptView key={attempt.attemptId} attempt={attempt} invisibles={invisibles}/>)}
        {run.run.profile && <details className="execution-profile"><summary>Perfil y comparador de esta ejecución</summary>
          <p>{run.run.profile.compiler} · {profileCompatibility(run.run.profile.compiler)} · {run.run.profile.memoryMib} MiB · {run.run.profile.wallSeconds} s de pared por prueba · {run.run.profile.outputBytes / 1024} KiB de salida.</p>
          <p><code>{run.run.comparator}</code>: solo se normaliza CRLF a LF. Los espacios y el salto final cuentan. La comparación no admite tolerancias ni validadores de respuestas alternativas.</p>
        </details>}
      </>}
  </div>;
}

function AttemptView({ attempt, invisibles }: { attempt: Attempt; invisibles: boolean }) {
  const result = attempt.result;
  const engine = result?.engine;
  const diff = result?.difference;
  const expected = attempt.test.origin === 'PROPOSED' ? null : attempt.test.expected;
  return <section className="test-attempt">
    <div className="actions wrap"><FlaskConical size={17}/><h3>{attempt.test.name}</h3>
      <Chip tone={result?.outcome === 'MATCH' ? 'ok' : result && result.outcome !== 'OBSERVED' ? 'warn' : 'neutral'}>
        {result ? outcomeName[result.outcome] : 'Sin evaluar'}
      </Chip>
      {engine?.wallMs != null && <small className="muted"><Clock3 size={13}/> {engine.wallMs} ms de pared{engine.peakKiB != null ? ` · ${engine.peakKiB} KiB de la caja` : ''}</small>}
    </div>
    {diff && <Notice error>Primera discrepancia: línea {diff.line}, columna {diff.column}. Se esperaba {character(diff.expectedChar)} y apareció {character(diff.actualChar)}.
      <div className="sample-grid mismatch"><TestText title="Línea esperada" text={diff.expectedLine} invisibles={invisibles}/>
        <TestText title="Línea obtenida" text={diff.actualLine} invisibles={invisibles}/></div>
    </Notice>}
    {engine?.stderr && <TestText title={result?.outcome === 'COMPILE_ERROR' ? 'Diagnóstico del compilador' : 'Salida de error (stderr)'} text={engine.stderr}/>}
    {result?.outcome === 'RUNTIME_ERROR' && !engine?.stderr && <p className="muted">El proceso terminó sin un diagnóstico de causa. Código de salida: {engine?.exitCode ?? 'desconocido'}.</p>}
    {engine && <div className="sample-grid">
      <TestText title="Salida obtenida" text={engine.stdout} invisibles={invisibles}/>
      <TestText title="Salida esperada" text={expected} invisibles={invisibles}/>
    </div>}
    <details><summary>Entrada y procedencia</summary>
      <p>{originName[attempt.test.origin]} · <span className="mono">{attempt.test.id.slice(0, 8)}</span>{attempt.test.validation && ` · ${attempt.test.validation}`}</p>
      <TestText title="Entrada ejecutada" text={attempt.test.stdin} invisibles={invisibles}/>
    </details>
  </section>;
}

export function isActive(state: Run['state']) {
  return state === 'QUEUED' || state === 'RUNNING' || state === 'COMPILING' || state === 'CANCELING';
}

export function AddTest({ id, workspace, onAdd }: { id: number; workspace: Workspace; onAdd: (test: TestCase) => void }) {
  const [origin, setOrigin] = useState<Origin>('PERSONAL');
  const [name, setName] = useState('');
  const [stdin, setStdin] = useState('');
  const [expected, setExpected] = useState('');
  const [hasOutput, setHasOutput] = useState(false);
  const [validation, setValidation] = useState('');
  const [status, setStatus] = useState<{ text: string; error: boolean }>();
  const [pending, setPending] = useState(false);
  async function add() {
    setPending(true); setStatus(undefined);
    try {
      const test = await api<TestCase>(`/problems/${id}/tests`, { method: 'POST', generation: workspace.generation,
        data: { origin, name, stdin, expected: hasOutput || origin === 'VALIDATED' ? expected : null, validation: validation || null } });
      setName(''); setStdin(''); setExpected(''); setValidation('');
      onAdd(test);
      setStatus({ text: 'Prueba guardada.', error: false });
    } catch (issue) { setStatus({ text: message(issue), error: true }); }
    finally { setPending(false); }
  }
  return <details className="add-test"><summary><Plus size={16}/> Añadir prueba</summary>
    <form className="stack" onSubmit={e => { e.preventDefault(); void add(); }}>
      <div className="form-grid">
        <label>Origen<select value={origin} onChange={e => setOrigin(e.target.value as Origin)}>
          {(['PERSONAL', 'VALIDATED', 'PROPOSED'] as const).map(item => <option value={item} key={item}>{originName[item]}</option>)}
        </select></label>
        <label>Nombre<input required value={name} maxLength={100} onChange={e => setName(e.target.value)}/></label>
      </div>
      <label>Entrada estándar<textarea className="mono" rows={3} value={stdin} maxLength={65536} onChange={e => setStdin(e.target.value)}/></label>
      {origin !== 'VALIDATED' && <label className="check"><input type="checkbox" checked={hasOutput} onChange={e => setHasOutput(e.target.checked)}/> Tengo una salida esperada</label>}
      {(hasOutput || origin === 'VALIDATED') && <label>Salida esperada<textarea className="mono" rows={3} value={expected} maxLength={65536}
        onChange={e => setExpected(e.target.value)}/></label>}
      {origin === 'VALIDATED' && <label>Método de validación independiente<textarea rows={2} required value={validation}
        maxLength={2000} onChange={e => setValidation(e.target.value)} placeholder="Describe cómo contrastaste la salida sin tu solución."/></label>}
      {origin === 'PROPOSED' && <p className="muted">Puedes observar la ejecución; la propuesta pendiente no juzga corrección.</p>}
      <button className="button primary" disabled={pending}>Guardar prueba</button>
      {status && <Notice error={status.error}>{status.text}</Notice>}
    </form>
  </details>;
}

const tutorActions: Record<TutorAction, string> = {
  HINT: 'Dame una pista', ERROR: 'Explícame este error', REVIEW: 'Revisa mi enfoque', EDGE: 'Busca conmigo un caso límite',
  COMPARE: 'Compara alternativas', NEXT: 'Qué debería practicar después', SOLUTION: 'Pedir la solución completa',
};
const help = ['Pregunta breve', 'Caso pequeño', 'Concepto o enfoque', 'Pseudocódigo o cambio localizado', 'Solución completa'];

export function TutorPanel({ id, workspace, services, language, code, run, onApply, reviewMode, editorBusy, reloadServices }: {
  id: number; workspace: Workspace; services?: Services; language: Language; code: string; run?: Run;
  onApply: (code: string) => void; reviewMode: boolean; editorBusy: boolean; reloadServices: () => void;
}) {
  const [opened, setOpened] = useState(false);
  const [action, setAction] = useState<TutorAction>('HINT');
  const [level, setLevel] = useState(1);
  const [instructions, setInstructions] = useState('');
  const [reveal, setReveal] = useState(false);
  const [attach, setAttach] = useState(false);
  const [reviewId, setReviewId] = useState<string>();
  const [error, setError] = useState('');
  const [pending, setPending] = useState(false);
  const history = useRemote<TutorReview[]>(opened && !reviewMode ? `/problems/${id}/tutor` : null);
  const response = useRemote<TutorReview>(reviewId ? `/tutor/${reviewId}` : null);
  const revision = useRemote<Revision>(response.value?.answer?.proposedCode
    ? `/problems/${id}/revisions/${response.value.revisionId}` : null);
  const matchesRevision = revision.value?.language === language && revision.value.code === code;
  const queued = response.value?.state === 'QUEUED' || response.value?.state === 'RUNNING';
  const remote = level >= 3 && action !== 'NEXT';
  const canSend = !!services?.ai.configured && workspace.preferences.allowAi;
  const attachment = attach ? run : undefined;
  const missingAttachment = attach && !attachment;
  const target = {
    providerVersion: services?.ai.version, instructions,
    code: attachment ? null : code, language: attachment?.language ?? language,
    revisionId: attachment?.revisionId ?? null, runId: attachment?.id ?? null,
  };
  const [confirmation, setConfirmation] = useState<typeof target>();
  const consent = !!confirmation && !!target.providerVersion && confirmation.providerVersion === target.providerVersion
    && confirmation.code === target.code && confirmation.language === target.language
    && confirmation.revisionId === target.revisionId && confirmation.runId === target.runId
    && confirmation.instructions === target.instructions;
  const ready = !pending && !queued && !missingAttachment && (!remote || (canSend && consent)) && (level < 5 || reveal);

  useEffect(() => {
    if (reviewId && !response.loading && !response.error && (queued || !response.value)) {
      const timer = window.setTimeout(response.reload, 450);
      return () => clearTimeout(timer);
    }
  }, [queued, response.loading, response.reload, response.error, response.value, reviewId]);
  async function ask() {
    if (!ready) return;
    setPending(true); setError('');
    try {
      const reply = await api<TutorReview>(`/problems/${id}/tutor`, { method: 'POST', generation: workspace.generation,
        data: { ...target, action, level, send: remote && consent,
          providerVersion: remote ? target.providerVersion : undefined, revealSolution: reveal } });
      setReviewId(reply.id); history.reload();
    } catch (issue) {
      if (issue instanceof ApiError && (issue.code === 'proveedor_cambiado' || issue.code === 'ia_desactivada')) reloadServices();
      setError(message(issue));
    } finally { setPending(false); setConfirmation(undefined); setReveal(false); }
  }

  return <details className="tutor" onToggle={e => setOpened(e.currentTarget.open)}>
    <summary><Bot size={19}/><strong>Tutor de práctica</strong><span>Ayuda a tu ritmo</span></summary>
    <div className="tutor-body">
      <form className="stack" onSubmit={e => { e.preventDefault(); void ask(); }}>
        <div className="form-grid">
          <label>Acción<select value={action} onChange={e => {
            const next = e.target.value as TutorAction;
            setAction(next); setLevel(next === 'SOLUTION' ? 5 : next === 'NEXT' ? 1 : Math.min(level, 4));
            setConfirmation(undefined); setReveal(false);
          }}>{Object.entries(tutorActions).map(([key, text]) => <option value={key} key={key}>{text}</option>)}</select></label>
          <label>Nivel de ayuda<select value={level} onChange={e => {
            const next = Number(e.target.value);
            setLevel(next);
            if (next === 5) setAction('SOLUTION');
            else if (action === 'SOLUTION' || action === 'NEXT') setAction('HINT');
            setConfirmation(undefined); setReveal(false);
          }}>{help.map((value, i) => <option key={value} value={i + 1}>{i + 1} · {value}</option>)}</select></label>
        </div>
        <label>Preferencias para esta consulta<input value={instructions} maxLength={1500} placeholder="Por ejemplo, sin sort; mantén mi bucle"
          onChange={e => setInstructions(e.target.value)}/></label>
        {(run || attach) && <label className="check"><input type="checkbox" checked={attach} onChange={e => {
          setAttach(e.target.checked); setConfirmation(undefined);
        }}/>
          {run ? <>Analizar la revisión ejecutada {run.revisionId.slice(0, 8)} ({languages[run.language].label}) con sus diagnósticos</>
            : 'No se ha cargado la ejecución adjunta. Desmarca esta opción para analizar el editor.'}
        </label>}
        {remote && (!canSend ? <Notice>Para este nivel configura y habilita el proveedor en <a href="#/ajustes">Ajustes</a>. Las pistas iniciales funcionan sin IA.</Notice> : <>
          <label className="check"><input type="checkbox" checked={consent} disabled={missingAttachment}
            onChange={e => setConfirmation(e.target.checked ? target : undefined)}/>
            Confirmo enviar el código, el contexto público disponible del reto y las preferencias de esta consulta a {services?.ai.destination}.
            {attachment && ' Incluye hasta dos entradas y extractos de los diagnósticos de la ejecución adjunta.'}
          </label>
          <p className="muted">Las notas y el enunciado privado se quedan en tu cuaderno.</p>
        </>)}
        {level === 5 && <label className="check"><input type="checkbox" checked={reveal} onChange={e => setReveal(e.target.checked)}/> Quiero ver la solución completa</label>}
        <div className="actions wrap"><button className="button primary" disabled={!ready}>{pending ? 'Solicitando…' : tutorActions[action]}</button>
          {queued && <button className="button" type="button" onClick={async () => {
            try { await api(`/tutor/${reviewId}`, { method: 'DELETE', generation: workspace.generation }); response.reload(); }
            catch (issue) { setError(message(issue)); }
          }}>Cancelar consulta</button>}</div>
      </form>
      {error && <Notice error>{error}</Notice>}
      {history.value && history.value.length > 0 && <label>Consultas guardadas<select value={reviewId ?? ''} onChange={e => setReviewId(e.target.value || undefined)}>
        <option value="">Elige una consulta</option>{history.value.map(item => <option value={item.id} key={item.id}>
          {tutorActions[item.action]} · {timestamp(item.createdAt)}</option>)}
      </select></label>}
      {reviewId && (!response.value || response.error) && <LoadState error={response.error} retry={response.reload} text="Consultando tutor…"/>}
      {queued && <p role="status">Preparando la orientación…</p>}
      {response.value?.state === 'CANCELED' && <p role="status">Consulta cancelada.</p>}
      {response.value?.failure && <Notice error>{response.value.failure}</Notice>}
      {response.value?.answer && <section className="tutor-answer">
        <Chip tone="blue">{response.value.model} · Nivel {response.value.level}</Chip>
        <p className="muted">Revisión <code>{response.value.revisionId.slice(0, 8)}</code> · {response.value.promptVersion}</p>
        <p className="preserve"><strong>Observación. </strong>{response.value.answer.observation}</p>
        {response.value.answer.hypothesis && <p className="preserve"><strong>Hipótesis. </strong>{response.value.answer.hypothesis}</p>}
        <p className="preserve"><strong>Siguiente paso. </strong>{response.value.answer.nextStep}</p>
        {response.value.answer.proposedCode && revision.value?.code != null && <div className="stack">
          <h3>Propuesta revisable</h3>
          <CodeDiff before={revision.value.code} after={response.value.answer.proposedCode}/>
          <button className="button" disabled={!matchesRevision || editorBusy} onClick={() => onApply(response.value!.answer!.proposedCode!)}><Check size={16}/> Aplicar al editor</button>
          {!matchesRevision && <p className="muted">Para aplicar la propuesta, el editor debe coincidir con la revisión de {languages[revision.value.language].label} analizada.</p>}
        </div>}
      </section>}
    </div>
  </details>;
}
