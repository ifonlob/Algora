import { useState } from 'react';
import type { FormEvent } from 'react';
import { ArrowRight, CalendarDays, Download, LockKeyhole, Play, RotateCcw, Target, Upload } from 'lucide-react';
import { api, ApiError, download, message, useRemote } from './api';
import { ImportCenter } from './CatalogScreen';
import { archiveLocalBackups, archivedLocalBackups, clearStoredBackups, collectLocalBackups } from './draft';
import type { LocalBackupItem } from './draft';
import { languageIds, languages } from './languages';
import type { Display } from './App';
import { profileCompatibility } from './types';
import type { Challenge, Coverage, Dashboard, HybridComparison, Language, Preferences, ReviewRating, Services, Session, Workspace } from './types';
import { Chip, Empty, LoadState, Notice, ProblemLink, Title, timestamp } from './ui';

type SettingsProps = { workspace: Workspace; onWorkspace: (workspace: Workspace) => void };

/** Resumen sin pistas derivado del dato real: no afirma evidencia si las habilidades no la muestran. */
function BlindSkillsSummary({ dashboard }: { dashboard: Dashboard }) {
  const hasEvidence = dashboard.skills.some(skill =>
    skill.practiced.length > 0 || skill.autonomous.length > 0 || skill.reviewed.length > 0);
  return <p>{hasEvidence
    ? 'Hay evidencia de práctica registrada en los últimos 60 días.'
    : 'Aún no hay evidencia de práctica registrada en los últimos 60 días.'}{' '}
    En el modo sin pistas no se identifican los conceptos ni sus niveles; desactívalo en Ajustes para ver este detalle.</p>;
}

export function Progress({ workspace, onWorkspace, blind }: SettingsProps & { blind: boolean }) {
  const data = useRemote<Dashboard>('/learning/experiment/dashboard/main');
  const [error, setError] = useState('');
  const dashboard = data.value;
  async function dismiss(category: string) {
    try {
      const updated = await api<Workspace>('/workspace/preferences', { method: 'PUT', generation: workspace.generation,
        preferencesVersion: workspace.preferencesVersion,
        data: { ...workspace.preferences, dismissed: [...new Set([...workspace.preferences.dismissed, category])] } });
      onWorkspace(updated);
      data.reload();
    } catch (issue) { setError(message(issue)); }
  }
  return <>
    <Title title="Progreso">Qué has practicado, qué puedes explicar y qué conviene comprobar en un repaso.</Title>
    {!dashboard ? <LoadState error={data.error} retry={data.reload}/> : <>
      <section className="panel settings-panel">
        <h2>Resumen semanal</h2>
        <p>En 7 días: {dashboard.week.executions} ejecuciones solicitadas, {dashboard.week.hints} consultas respondidas, {dashboard.week.reflections} reflexiones y {dashboard.week.reviews} repasos cerrados.</p>
        <p>En {dashboard.week.corrections} reto(s), una revisión nueva superó una prueba que había fallado antes.</p>
        <p>{dashboard.observations.length ? 'Estas señales se basan en diagnósticos repetidos. Verifica los intentos antes de atribuir una causa.'
          : 'Aún no hay un patrón de fallos repetidos entre las revisiones recientes.'}</p>
        <a href="#/plan" className="inline-link">Elegir el próximo paso <ArrowRight size={16}/></a>
      </section>
      <section className="panel settings-panel">
        <h2>Habilidades</h2>
        {blind ? <BlindSkillsSummary dashboard={dashboard}/> : <>
        <p>Se consideran los últimos 60 días. Los niveles más altos requieren varias prácticas, reflexiones y un repaso posterior.</p>
        <div className="table-scroll"><table><thead><tr><th scope="col">Habilidad</th><th scope="col">Evidencia observada</th><th scope="col">Retos practicados</th></tr></thead>
          <tbody>{dashboard.skills.map(skill => <tr key={skill.name}><th scope="row">{skill.name}</th><td>{skill.level}</td>
            <td>{skill.practiced.length ? <div className="actions wrap">{skill.practiced.map(id => <ProblemLink key={id} id={id}>#{id}</ProblemLink>)}</div> : '—'}</td></tr>)}</tbody>
        </table></div>
        <details><summary>Cómo se construyen los niveles</summary>
          <p>Una ejecución con resultado del estudiante permite observar práctica. La aplicación autónoma requiere dos retos distintos con una muestra pública o prueba adicional validada superada durante la sesión, junto con reflexión y autonomía declarada. La consolidación exige además evidencia en un repaso de uno de esos retos. El uso de pistas no resta progreso.</p>
        </details>
        </>}
      </section>
      <section className="panel settings-panel">
        <h2>Observaciones recientes</h2>
        {error && <Notice error>{error}</Notice>}
        {!dashboard.observations.length ? <Empty title="Evidencia insuficiente">Las observaciones aparecen con fallos en dos revisiones distintas en 30 días. Los fallos del servicio quedan fuera.</Empty> :
          <ul className="records">{dashboard.observations.map(item => <li key={item.category}>
            <div><strong>{item.label}</strong><p>{item.frequency} revisiones · {item.confidence}</p>
              <div className="actions wrap">{item.attempts.map(attempt => <a className="inline-link" key={attempt.runId}
                href={`#/reto/${attempt.problemId}?ejecucion=${attempt.runId}`}>#{attempt.problemId} · {timestamp(attempt.at)}</a>)}</div>
            </div><button className="button" onClick={() => void dismiss(item.category)}>Descartar</button>
          </li>)}</ul>}
      </section>
      {!blind && <AdaptiveComparison key={workspace.generation} generation={workspace.generation}/>}
    </>}
  </>;
}

const familyLabels = { REVIEW: 'Repaso', REINFORCE: 'Refuerzo', NEXT: 'Reto siguiente' };
const factorLabels: Record<string, string> = {
  necesidad: 'Necesidad estimada (BKT)', adecuacion: 'Adecuación de dificultad (Elo)',
  repaso: 'Urgencia de repaso', novedad: 'Novedad', objetivo: 'Objetivo personal',
  grafo_prerrequisitos: 'Evidencia en prerrequisitos directos',
};

function AdaptiveComparison({ generation }: { generation: string }) {
  const [open, setOpen] = useState(false);
  const remote = useRemote<HybridComparison>(open ? '/learning/hybrid/shadow' : null);
  const [capture, setCapture] = useState<{ id: string; report: HybridComparison }>();
  const [captureId, setCaptureId] = useState<string>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const report = capture?.report ?? remote.value;
  const reloading = remote.loading;
  async function saveComparison() {
    if (reloading) return;
    const id = captureId ?? crypto.randomUUID();
    setCaptureId(id);
    setBusy(true); setError('');
    try {
      setCapture(await api(`/learning/experiment/decisions/${id}`, { method: 'PUT', generation, data: {} }));
    } catch (issue) { setError(message(issue)); }
    finally { setBusy(false); }
  }
  async function choose(family: string, source: 'BASELINE' | 'HYBRID', problemId: number) {
    if (!capture || reloading) return;
    setBusy(true); setError('');
    try {
      const session = await api<Session>(`/learning/experiment/decisions/${capture.id}/choice`, {
        method: 'PUT', generation, data: { family, source, problemId },
      });
      window.location.hash = `/reto/${session.problemId}${session.review || family === 'REVIEW' ? '?repaso=1' : ''}`;
    } catch (issue) { setError(message(issue)); }
    finally { setBusy(false); }
  }
  return <section className="panel settings-panel">
    <h2>Comparación experimental</h2>
    <p>Consulta aquí el motor configurado en tu plan y su referencia convencional. Comparar no cambia el progreso ni las fechas de repaso.</p>
    <button className="button" type="button" aria-expanded={open} onClick={() => setOpen(value => !value)}>
      {open ? 'Ocultar comparación' : 'Consultar comparación'}
    </button>
    {open && (!report
      ? <LoadState error={remote.loading ? undefined : remote.error} retry={remote.reload}/>
      : <>
        <p>Política {report.policyVersion} · estimaciones sin calibrar · {timestamp(report.computedAt)}</p>
        {reloading && <p role="status">Actualizando la comparativa; las acciones dependientes del informe anterior quedan deshabilitadas hasta recibir el informe nuevo.</p>}
        {!capture ? <button className="button" type="button" disabled={busy || reloading} onClick={() => void saveComparison()}>
          Guardar comparativa para evaluación
        </button> : <p>Comparativa guardada. Si eliges practicar desde aquí, la sesión quedará vinculada a la evaluación local.</p>}
        {error && <Notice error>{error}</Notice>}
        {report.families.map(family => <section key={family.family}>
          <h3>{familyLabels[family.family]}</h3>
          <p>Vigente: {family.v2Suggestion?.title ?? 'Sin sugerencia'}</p>
          {capture && family.v2Suggestion?.problemId != null && <button className="button" type="button" disabled={busy || reloading}
            onClick={() => void choose(family.family, 'BASELINE', family.v2Suggestion!.problemId!)}>Practicar sugerencia vigente</button>}
          {!family.hybrid.length ? <p>Sin candidatos experimentales.</p> : <ol>
            {family.hybrid.map(candidate => <li key={candidate.problemId}>
              <details>
                <summary>#{candidate.problemId} · {candidate.title}</summary>
                <p>{candidate.score === null ? 'Sin señales para personalizar.' :
                  'El orden combina las señales disponibles y favorece la variedad de conceptos.'}</p>
                <ul>{candidate.factors.filter(factor => factor.present && factor.value !== null).map(factor =>
                  <li key={factor.name}>{factorLabels[factor.name] ?? factor.name}: {factor.value?.toLocaleString('es', {
                    maximumFractionDigits: 2,
                  })} de 1</li>)}</ul>
                {capture ? <button className="button" type="button" disabled={busy || reloading}
                  onClick={() => void choose(family.family, 'HYBRID', candidate.problemId)}>Practicar reto #{candidate.problemId}</button>
                  : <ProblemLink id={candidate.problemId} review={family.family === 'REVIEW'}>Abrir reto #{candidate.problemId}</ProblemLink>}
              </details>
            </li>)}
          </ol>}
          {family.truncated && <p>Se muestran {family.hybrid.length} de {family.totalCandidates} candidatos.</p>}
        </section>)}
      </>)}
  </section>;
}

export function Plan({ workspace, onWorkspace, blind }: SettingsProps & { blind: boolean }) {
  const dashboard = useRemote<Dashboard>('/learning/experiment/dashboard/main');
  const sessions = useRemote<Session[]>('/sessions');
  const coverage = useRemote<Coverage>('/catalog/coverage');
  const [problemId, setProblemId] = useState('');
  const [review, setReview] = useState(false);
  const [error, setError] = useState('');
  const [working, setWorking] = useState(false);
  const [reviewError, setReviewError] = useState('');
  const [startingReviewId, setStartingReviewId] = useState<number | null>(null);
  const active = dashboard.value?.active;
  const closedSessions = sessions.value?.filter(s => s.finishedAt) ?? [];

  async function startReview(item: Challenge) {
    const current = dashboard.value;
    if (!current || startingReviewId !== null) return;
    const suggestion = current.suggestions.find(candidate =>
      candidate.family === 'REVIEW' && candidate.problemId === item.id);
    setStartingReviewId(item.id);
    setReviewError('');
    try {
      if (current.decisionId && suggestion) {
        const session = await api<Session>(`/learning/experiment/decisions/${current.decisionId}/choice`, {
          method: 'PUT', generation: workspace.generation,
          data: { family: 'REVIEW', source: suggestion.policyVersion === 'hibrido-v2' ? 'HYBRID' : 'BASELINE',
            problemId: item.id },
        });
        window.location.hash = `/reto/${session.problemId}?repaso=1`;
        return;
      }
      const session = await api<Session>('/sessions', { method: 'POST', generation: workspace.generation, data: {
        problemId: item.id, goal: workspace.preferences.goal, minutes: workspace.preferences.minutes, review: true,
      } });
      window.location.hash = `/reto/${session.problemId}?repaso=1`;
    } catch (issue) {
      setReviewError(`No se pudo iniciar el repaso de #${item.id} y sigues en el Plan. ${message(issue)}`);
    } finally {
      setStartingReviewId(null);
    }
  }

  async function start() {
    setWorking(true); setError('');
    try {
      const session = await api<Session>('/sessions', { method: 'POST', generation: workspace.generation, data: {
        problemId: Number(problemId), goal: workspace.preferences.goal, minutes: workspace.preferences.minutes, review,
      } });
      window.location.hash = `/reto/${session.problemId}${session.review ? '?repaso=1' : ''}`;
    } catch (issue) { setError(message(issue)); }
    finally { setWorking(false); }
  }

  return <>
    <Title title="Plan de práctica">Define un objetivo alcanzable y vuelve a comprobar lo que recuerdas.</Title>
    <div className="two-col">
      <section className="panel settings-panel">
        <div className="section-heading"><span className="section-icon"><Target size={19}/></span><h2>Objetivo y tiempo</h2></div>
        <PreferenceForm key={workspace.generation} workspace={workspace} onWorkspace={onWorkspace} blind={blind}/>
      </section>
      <section className="panel settings-panel">
        <div className="section-heading"><span className="section-icon"><CalendarDays size={19}/></span><h2>Sesión de práctica</h2></div>
        {active ? <>
          <p><strong>Sesión abierta: #{active.problemId}</strong> · {active.minutes} min{active.review ? ' · Repaso' : ''}</p>
          {active.goal && <p>{active.goal}</p>}
          <a className="button primary" href={`#/reto/${active.problemId}${active.review ? '?repaso=1' : ''}`}>
            {active.review ? 'Volver al editor del repaso' : 'Volver al reto'} <ArrowRight size={17}/>
          </a>
          {active.review ? <p className="muted">Cierra el repaso desde su editor para registrar el código que practicaste.</p> :
            <SessionFinish key={active.id} session={active} workspace={workspace} onFinish={() => { dashboard.reload(); sessions.reload(); }}/>}
        </> : <form className="stack" onSubmit={event => { event.preventDefault(); void start(); }}>
          <p>Reserva {workspace.preferences.minutes} minutos. Puedes elegir cualquier reto de tu catálogo.</p>
          <label>ID del reto<input type="number" min={100} max={999999} required value={problemId} placeholder="595" onChange={e => setProblemId(e.target.value)}/></label>
          <label className="check"><input type="checkbox" checked={review} onChange={e => setReview(e.target.checked)}/> Empezar como repaso, con el código anterior oculto</label>
          <button className="button primary" disabled={working}><Play size={16}/> Iniciar sesión</button>
          {error && <Notice error>{error}</Notice>}
        </form>}
      </section>
    </div>
    <section className="panel settings-panel">
      <h2>Rutas por tema</h2>
      {blind ? <p>En el modo sin pistas no se muestran las rutas por tema. Puedes explorar cualquier reto desde el
        catálogo; desactiva el modo sin pistas en Ajustes para ver las rutas por tema.</p> : <>
      <p>El tema aporta orientación conceptual. Las rutas usan las categorías oficiales y las etiquetas revisadas.</p>
      {!coverage.value ? <LoadState error={coverage.error} retry={coverage.reload}/> : (coverage.value.concepts ?? []).length ? (
        <div className="topic-links">{coverage.value.concepts.map(concept => <a className="button" key={concept}
          href={`#/catalogo?tema=${encodeURIComponent(concept)}`}>{concept} <ArrowRight size={14}/></a>)}</div>
      ) : <p>Aún no hay retos con conceptos revisados.</p>}
      </>}
    </section>
    <section className="panel settings-panel">
      <h2>Repasos pendientes</h2>
      {reviewError && <Notice error>{reviewError}</Notice>}
      {!dashboard.value ? <LoadState error={dashboard.error} retry={dashboard.reload}/> :
        dashboard.value.reviews.length ? <><ul className="simple-list">{dashboard.value.reviews.slice(0, 12).map(item =>
          <li key={item.id}><button type="button" className="text-button review-start"
            disabled={startingReviewId !== null} aria-label={`Iniciar repaso del reto ${item.id}: ${item.title}`}
            onClick={() => void startReview(item)}>
            <span>#{item.id} · {item.title}{startingReviewId === item.id ? ' · Iniciando…' : ''}</span><RotateCcw size={16}/>
          </button></li>)}</ul>
          {dashboard.value.reviews.length > 12 && <p className="muted">Y {dashboard.value.reviews.length - 12} más vencidos: encuéntralos en el catálogo.</p>}</> :
          <Empty title="No hay repasos vencidos">Marca un reto para repasar o programa la fecha al terminar una sesión.</Empty>}
    </section>
    <section className="panel settings-panel">
      <h2>Sesiones recientes</h2>
      {!sessions.value ? <LoadState error={sessions.error} retry={sessions.reload}/> :
        closedSessions.length ? <ul className="records">{closedSessions.map(s =>
          <li key={s.id}><div><ProblemLink id={s.problemId} review={s.review}>#{s.problemId} · {s.review ? 'Repaso' : 'Práctica'}</ProblemLink>
            <p>{timestamp(s.finishedAt!)} · {s.minutes} minutos previstos</p>{s.reflection && <p className="preserve">{s.reflection}</p>}</div></li>)}</ul>
          : <p>Aún no hay sesiones cerradas.</p>}
    </section>
  </>;
}

const reviewRatings: ReadonlyArray<{ value: ReviewRating; label: string }> = [
  { value: 'AGAIN', label: 'No pude recordar el enfoque' },
  { value: 'HARD', label: 'Lo recordé con dificultad' },
  { value: 'GOOD', label: 'Lo recordé con algo de esfuerzo' },
  { value: 'EASY', label: 'Lo recordé con facilidad' },
];

export function SessionFinish({ session, workspace, solution, onFinish }: {
  session: Session; workspace: Workspace; solution?: () => { code: string; language: Language }; onFinish: () => void;
}) {
  const [reflection, setReflection] = useState('');
  const [autonomous, setAutonomous] = useState(false);
  const [schedule, setSchedule] = useState(true);
  const [rating, setRating] = useState<ReviewRating | ''>('');
  const [error, setError] = useState('');
  const [sending, setSending] = useState(false);
  async function finish() {
    setSending(true); setError('');
    try {
      await api(`/sessions/${session.id}`, { method: 'PUT', generation: workspace.generation,
         data: { reflection, autonomous, scheduleReview: schedule, ...solution?.(),
           ...(session.review && rating ? { reviewRating: rating } : {}) } });
      onFinish();
    } catch (issue) { setError(message(issue)); }
    finally { setSending(false); }
  }
  return <details className="session-finish"><summary>Terminar sesión y reflexionar</summary>
    <form className="stack" onSubmit={e => { e.preventDefault(); void finish(); }}>
      <label>Reflexión (opcional)<textarea rows={3} maxLength={4000} value={reflection} onChange={e => setReflection(e.target.value)}
        placeholder="¿Qué aprendí, qué error corregí y qué quiero practicar?"/></label>
      <label className="check"><input type="checkbox" checked={autonomous} onChange={e => setAutonomous(e.target.checked)}/> Puedo volver a explicar y aplicar el enfoque por mi cuenta</label>
      <label className="check"><input type="checkbox" checked={schedule} onChange={e => setSchedule(e.target.checked)}/> Programar el próximo repaso</label>
      {session.review && <label>Antes de ver el código anterior o recibir una pista que revelara la idea, ¿qué lograste recordar por tu cuenta del planteamiento? (opcional)
        <select value={rating} onChange={e => setRating(reviewRatings.find(option => option.value === e.target.value)?.value ?? '')}>
          <option value="">Sin valorar</option>
          {reviewRatings.map(option => <option key={option.value} value={option.value}>{option.label}</option>)}
        </select>
        <span className="muted">Esta valoración alimenta una estimación experimental y no cambia tu calendario por sí sola.</span>
      </label>}
      <button className="button primary" disabled={sending}>Cerrar sesión</button>
      {error && <Notice error>{error}</Notice>}
    </form>
  </details>;
}

function PreferenceForm({ workspace, onWorkspace, blind }: SettingsProps & { blind?: boolean }) {
  const prefs = workspace.preferences;
  const [version, setVersion] = useState(workspace.preferencesVersion);
  const [values, setValues] = useState<Preferences>(prefs);
  const [intervals, setIntervals] = useState(prefs.intervals.join(', '));
  const [status, setStatus] = useState<{ text: string; error: boolean }>();
  const [saving, setSaving] = useState(false);
  async function save() {
    setSaving(true); setStatus(undefined);
    try {
      const next = await api<Workspace>('/workspace/preferences', { method: 'PUT', generation: workspace.generation, data: {
        ...workspace.preferences, goal: values.goal, concepts: values.concepts, minutes: values.minutes,
        recommender: values.recommender ?? 'hibrido-v2',
        intervals: intervals.split(',').map(value => Number(value.trim())),
      }, preferencesVersion: version });
      setVersion(next.preferencesVersion);
      onWorkspace(next);
      setStatus({ text: 'Plan guardado.', error: false });
    } catch (issue) { setStatus({ text: message(issue), error: true }); }
    finally { setSaving(false); }
  }
  return <form className="stack" onSubmit={e => { e.preventDefault(); void save(); }}>
    <label>Objetivo<input value={values.goal} maxLength={250} onChange={e => setValues({ ...values, goal: e.target.value })} placeholder="Por ejemplo, manejar la entrada hasta EOF"/></label>
    <div className="form-grid">
      <label>Minutos por sesión<input type="number" required min={5} max={180} value={values.minutes || ''} onChange={e => setValues({ ...values, minutes: Number(e.target.value) })}/></label>
      <label>Intervalos de repaso (días)<input required pattern="[0-9, ]+" value={intervals} onChange={e => setIntervals(e.target.value)}/></label>
    </div>
    {blind ? <p className="muted">Tus conceptos guardados no se muestran mientras dure el modo sin pistas.</p> :
    <fieldset><legend>Conceptos que quiero practicar</legend><div className="checks">
      {workspace.skills.map(skill => <label className="check" key={skill}><input type="checkbox" checked={values.concepts.includes(skill)}
        disabled={values.concepts.length >= 10 && !values.concepts.includes(skill)} onChange={e => setValues({
          ...values, concepts: e.target.checked ? [...values.concepts, skill] : values.concepts.filter(item => item !== skill),
        })}/>{skill}</label>)}
    </div></fieldset>}
    <label>Recomendador principal
      <select value={values.recommender ?? 'hibrido-v2'} onChange={e => setValues({ ...values, recommender: e.target.value })}>
        <option value="hibrido-v2">Motor adaptativo (híbrido experimental)</option>
        <option value="recomendaciones-v2">Convencional por reglas</option>
      </select>
      <span className="muted">El híbrido es la opción predeterminada; el convencional queda como referencia y respaldo. Sus estimaciones están sin calibrar y puede sugerir con señales incompletas.</span>
    </label>
    <button className="button primary" disabled={saving}>Guardar plan</button>
    {status && <Notice error={status.error}>{status.text}</Notice>}
  </form>;
}

function TutorSettings({ workspace, onWorkspace, ai, reloadServices, loading }: SettingsProps & {
  ai?: Services['ai']; reloadServices: () => void; loading: boolean;
}) {
  const [source, setSource] = useState<'NVIDIA' | 'SERVER'>('NVIDIA');
  const [aiStatus, setAiStatus] = useState<{ text: string; error: boolean }>();
  const [pending, setPending] = useState(false);
  const destination = source === 'NVIDIA' ? 'https://integrate.api.nvidia.com/v1' : ai?.serverDestination;

  async function updateAi(allowAi: boolean) {
    setPending(true); setAiStatus(undefined);
    try {
      const updated = await api<Workspace>('/workspace/preferences', { method: 'PUT', generation: workspace.generation,
        preferencesVersion: workspace.preferencesVersion,
        data: { ...workspace.preferences, allowAi } });
      onWorkspace(updated);
      setAiStatus({ text: 'Preferencia de IA guardada.', error: false });
    } catch (issue) { setAiStatus({ text: message(issue), error: true }); }
    finally { setPending(false); }
  }

  async function changeProvider(values?: FormData) {
    if (!ai) return;
    setPending(true); setAiStatus(undefined);
    try {
      if (values) {
        await api<Services['ai']>('/tutor/provider', { method: 'PUT', generation: workspace.generation,
          data: { source, version: ai.version, model: values.get('model'), apiKey: values.get('apiKey') } });
      } else {
        await api<Services['ai']>(`/tutor/provider?version=${encodeURIComponent(ai.version)}`,
          { method: 'DELETE', generation: workspace.generation });
      }
      reloadServices();
      setAiStatus({ text: values ? 'Proveedor temporal guardado.' : 'Proveedor temporal retirado.', error: false });
    } catch (issue) {
      if (issue instanceof ApiError && issue.code === 'proveedor_cambiado') reloadServices();
      setAiStatus({ text: message(issue), error: true });
    } finally { setPending(false); }
  }

  function submitProvider(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = event.currentTarget;
    const values = new FormData(form);
    form.reset();
    void changeProvider(values);
  }

  return <section className="panel settings-panel" aria-labelledby="tutor-settings">
    <h2 id="tutor-settings">Tutor y privacidad</h2>
    <p>Las dos primeras ayudas se generan localmente. Los niveles avanzados pueden enviar el código y, si adjuntas una ejecución, partes de las pruebas y diagnósticos al proveedor indicado.</p>
    <p className="wrap-anywhere">{ai?.configured ? <>Configurado: <strong>{ai.destination}</strong> · {ai.model}
      {ai.temporary ? ' (temporal)' : ' (servidor)'}.</> : 'No hay proveedor activo.'}</p>
    <form className="stack" onSubmit={submitProvider} autoComplete="off">
      <p className="muted">La configuración temporal se conserva hasta que la quites o reinicies Algora. Guardar la clave no inicia consultas.</p>
      <div className="form-grid">
        <label>Proveedor<select value={source} disabled={pending} onChange={e => setSource(e.target.value === 'SERVER' ? 'SERVER' : 'NVIDIA')}>
          <option value="NVIDIA">NVIDIA API Catalog</option>
          <option value="SERVER" disabled={!ai?.serverDestination}>Proveedor configurado en el servidor</option>
        </select></label>
        <label>Identificador del modelo<input name="model" required maxLength={200} disabled={pending} spellCheck={false}/></label>
      </div>
      <label>Clave API<input name="apiKey" type="password" autoComplete="off" required maxLength={2048} disabled={pending}/></label>
      {destination && <p className="muted wrap-anywhere">Destino de la clave: <code>{destination}</code></p>}
      <div className="actions wrap">
        <button className="button primary" disabled={!ai || !destination || pending || loading}>Guardar proveedor temporal</button>
        {ai?.temporary && <button className="button" type="button" disabled={pending || loading}
          onClick={() => void changeProvider()}>Quitar proveedor temporal</button>}
        {!ai && !loading && <button className="button" type="button" onClick={reloadServices}>Volver a consultar la configuración</button>}
      </div>
    </form>
    <label className="check"><input type="checkbox" disabled={pending || loading || (!ai?.configured && !workspace.preferences.allowAi)}
      checked={workspace.preferences.allowAi} onChange={e => void updateAi(e.target.checked)}/>
      Permitir solicitudes al proveedor después de confirmarlas</label>
    <p className="muted">La conservación de los datos enviados depende del proveedor. Cada consulta exige tu confirmación.</p>
    {aiStatus && <Notice error={aiStatus.error}>{aiStatus.text}</Notice>}
  </section>;
}

export function Settings({ workspace, services, display, onDisplay, onWorkspace, reloadServices, servicesLoading }: SettingsProps & {
  services?: Services; display: Display; onDisplay: (display: Display) => void;
  reloadServices: () => void; servicesLoading: boolean;
}) {
  const [status, setStatus] = useState<{ text: string; error: boolean }>();
  const [pending, setPending] = useState(false);
  const [file, setFile] = useState<File>();
  const [confirmation, setConfirmation] = useState('');
  const [archived, setArchived] = useState<LocalBackupItem[]>(() => archivedLocalBackups());
  const [restoreArchive, setRestoreArchive] = useState<LocalBackupItem[]>([]);

  function downloadArchive(items: LocalBackupItem[]) {
    download('algora-respaldos-locales.json', JSON.stringify({
      formato: 'algora-respaldos-locales-v1', exportadoEn: new Date().toISOString(), respaldos: items,
    }, null, 2), 'application/json;charset=utf-8');
  }

  async function transfer(operation: 'restore' | 'delete') {
    setPending(true); setStatus(undefined);
    try {
      if (operation === 'restore' && (!file || file.size > 32 * 1024 * 1024)) {
        setStatus({ text: 'Selecciona una copia JSON de Algora de hasta 32 MiB.', error: true });
        return;
      }
      const data: unknown = operation === 'restore' ? JSON.parse(await file!.text()) : { confirmation };
      // Fase D (AUDITORIA-ASTRA): los respaldos locales se recogen antes, pero
      // solo se archivan (nunca se borran) si la restauración tiene éxito.
      // Si falla, no se archiva ni se borra nada.
      const snapshot = operation === 'restore' ? collectLocalBackups() : [];
      const updated = await api<Workspace>(operation === 'restore' ? '/backup' : '/personal-data/deletion',
        { method: 'POST', generation: workspace.generation, data });
      let restoredText = 'Copia restaurada.';
      if (operation === 'restore') {
        const moved = archiveLocalBackups(snapshot);
        setRestoreArchive(moved);
        setArchived(archivedLocalBackups());
        if (moved.length) {
          restoredText = `Copia restaurada. ${moved.length} respaldo(s) local(es) anterior(es) se archivaron sin borrarse; `
            + 'puedes descargarlos desde el aviso de esta pantalla o desde Ajustes.';
        }
        if (moved.length < snapshot.length) {
          restoredText += ' Algunos respaldos no pudieron archivarse y se conservan en este navegador.';
        }
      } else {
        clearStoredBackups();
        setRestoreArchive([]); setArchived([]);
      }
      onWorkspace(updated);
      setConfirmation(''); setFile(undefined);
      setStatus({ text: operation === 'restore' ? restoredText : 'Datos personales borrados.', error: false });
    } catch (issue) {
      setStatus({ text: issue instanceof SyntaxError ? 'El archivo no contiene un JSON válido.' : message(issue), error: true });
    } finally { setPending(false); }
  }
  return <>
    <Title title="Ajustes">Adapta la práctica y controla dónde se conservan tus datos.</Title>
    <div className="two-col">
      <section className="panel settings-panel">
        <h2>Lectura y editor</h2>
        <div className="form-grid">
          <label>Tema<select value={display.theme} onChange={e => onDisplay({ ...display, theme: e.target.value as Display['theme'] })}>
            <option value="light">Claro</option><option value="dark">Oscuro</option>
          </select></label>
          <label>Fuente del editor<select value={display.font} onChange={e => onDisplay({ ...display, font: Number(e.target.value) })}>
            {[12, 14, 16, 18, 20].map(size => <option key={size} value={size}>{size} px</option>)}
          </select></label>
        </div>
        <label className="check"><input type="checkbox" checked={display.blind} onChange={e => onDisplay({ ...display, blind: e.target.checked })}/> Modo sin pistas: ocultar conceptos y niveles</label>
      </section>
      <section className="panel settings-panel">
        <h2>Compiladores locales</h2>
        {services?.runner.message && <Notice>{services.runner.message}</Notice>}
        <ul className="records">{languageIds.map(id => {
          const profile = services?.runner.profiles[id];
          return <li key={id}><div><strong>{languages[id].label}{id === 'JAVA' && ' · Predeterminado'}</strong>
            <p><code>{languages[id].file}</code>{profile && <> · {profile.compiler} · {profileCompatibility(profile.compiler)}</>}</p></div>
            <Chip tone={profile ? 'ok' : 'neutral'}>{!services ? 'Por comprobar' : profile ? 'Disponible' : 'No disponible'}</Chip>
          </li>;
        })}</ul>
        <p>Java usa la clase <code>solution</code> sin paquete; C y C++ usan <code>main</code>. Los límites y la arquitectura locales pueden diferir de los del juez.</p>
      </section>
    </div>
    <ImportCenter workspace={workspace}/>
    <TutorSettings workspace={workspace} onWorkspace={onWorkspace} ai={services?.ai}
      reloadServices={reloadServices} loading={servicesLoading}/>
    <section className="panel settings-panel">
      <div className="section-heading"><span className="section-icon"><LockKeyhole size={19}/></span><h2>Copias y datos personales</h2></div>
      <p>La copia contiene código, pruebas, revisiones y progreso con sus relaciones. Guárdala de forma privada.</p>
      <a className="button" href="/api/v1/backup" download><Download size={17}/> Descargar copia de Algora</a>
      <form className="inline-form" onSubmit={e => { e.preventDefault(); void transfer('restore'); }}>
        <label>Restaurar una copia<input type="file" accept=".json,application/json" onChange={e => setFile(e.target.files?.[0])}/></label>
        <button disabled={pending || !file} className="button"><Upload size={17}/> Restaurar</button>
      </form>
      <p className="muted">Solo admite un espacio sin datos personales. La restauración carga el catálogo de la copia y vuelve a desactivar los envíos a IA.</p>
      <details><summary>Borrar mis datos personales</summary>
        <p>Se eliminarán borradores, notas, historial, pruebas personales, consultas y progreso. Las copias ya descargadas quedan en tu poder.</p>
        <form className="inline-form" onSubmit={e => { e.preventDefault(); void transfer('delete'); }}>
          <label>Escribe BORRAR para confirmar<input value={confirmation} maxLength={12} onChange={e => setConfirmation(e.target.value)}/></label>
          <button className="button danger" disabled={pending || confirmation !== 'BORRAR'}>Borrar datos personales</button>
        </form>
      </details>
      {restoreArchive.length > 0 && <Notice>
        Tus respaldos locales anteriores a la restauración se conservaron archivados ({restoreArchive.length}).
        {' '}<button className="button compact" type="button" onClick={() => downloadArchive(restoreArchive)}>
          <Download size={16}/> Descargar respaldos locales archivados</button>
      </Notice>}
      {restoreArchive.length === 0 && archived.length > 0 && <p>
        <button className="button compact" type="button" onClick={() => downloadArchive(archived)}>
          <Download size={16}/> Descargar respaldos locales archivados ({archived.length})</button>
      </p>}
      {status && <Notice error={status.error}>{status.text}</Notice>}
    </section>
  </>;
}
