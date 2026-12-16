import { useEffect, useState } from 'react';
import { sessionHref, useSessionSwitch } from './SessionSwitch';
import { ArrowDownToLine, ArrowRight, BookOpen, CalendarClock, ChevronRight, CircleCheck, FolderOpen, RotateCw, Search, Star } from 'lucide-react';
import { api, message, stored, useRemote, writeStored } from './api';
import { Chip, Empty, LoadState, Notice, Pagination, ProblemLink, Title, levels, workName } from './ui';
import type { CatalogPage, Coverage, Dashboard, ImportJob, ProblemDetail, Session, Suggestion, Workspace } from './types';

function StudyIllustration() {
  return <svg className="study-art" viewBox="0 0 310 242" fill="none" aria-hidden="true">
    <defs><pattern id="grid" width="18" height="18" patternUnits="userSpaceOnUse"><path d="M18 0H0V18" stroke="#91b4ff" strokeOpacity=".22" /></pattern></defs>
    <path d="M0 0h310v242H0z" fill="url(#grid)" />
    <rect x="38" y="52" width="238" height="140" rx="8" fill="#2851b5" stroke="#a9c5ff" strokeWidth="1.5" />
    <path d="M38 81h238" stroke="#a9c5ff" strokeWidth="1.5" />
    <circle cx="55" cy="67" r="3" fill="#dbe7ff" /><circle cx="66" cy="67" r="3" fill="#91b4ff" /><circle cx="77" cy="67" r="3" fill="#91b4ff" />
    <path d="m105 109-19 18 19 18m37-36 19 18-19 18m-9-42-20 48" stroke="#e1ff9f" strokeWidth="3" strokeLinecap="round" strokeLinejoin="round" />
    <path d="M192 116h54m-54 15h40m-40 15h50m-156 23h106" stroke="#9ebdff" strokeWidth="2" strokeLinecap="round" />
    <rect x="222" y="164" width="49" height="49" rx="24.5" fill="#e1ff9f" />
    <path d="m237 188 6 6 12-13" stroke="#244296" strokeWidth="2.8" strokeLinecap="round" strokeLinejoin="round" />
  </svg>;
}

const fallbackFamilyNames: Record<string, string> = {
  REVIEW: 'Repaso', REINFORCE: 'Refuerzo', NEXT: 'Reto siguiente',
};

/** Texto honesto del respaldo del motor, sin nombres técnicos de excepción. */
function fallbackNoticeText(families: string[] | undefined): string | null {
  const normalized = (families ?? []).map(family => family.toUpperCase());
  if (!normalized.length) return null;
  const parts: string[] = [];
  if (normalized.includes('ALL')) {
    parts.push('El motor adaptativo no está disponible temporalmente; se muestra la recomendación convencional.');
  } else {
    const concrete = normalized.filter(family => family in fallbackFamilyNames);
    if (concrete.length) {
      parts.push(`Recomendación convencional para ${concrete.map(family => fallbackFamilyNames[family]).join(', ')}: `
        + 'el motor adaptativo no propuso una alternativa para esa familia.');
    }
  }
  if (normalized.includes('CAPTURA')) {
    parts.push('La sugerencia adaptativa se muestra, pero no quedó registrada para evaluación; '
      + 'practicarla desde aquí no la vinculará a esa evaluación.');
  }
  return parts.join(' ');
}

/** Motivo neutro por familia para el modo sin pistas: no nombra conceptos ni niveles. */
function blindReasonText(suggestion: Suggestion): string {
  switch (suggestion.family) {
    case 'REVIEW': return 'Un repaso recomendado para hoy. El motivo concreto está oculto mientras dure el modo sin pistas.';
    case 'REINFORCE': return 'Una práctica adicional recomendada para hoy. El motivo concreto está oculto mientras dure el modo sin pistas.';
    case 'NEXT': return 'Un reto siguiente recomendado para hoy. El motivo concreto está oculto mientras dure el modo sin pistas.';
    default: return 'Una recomendación para hoy. El motivo concreto está oculto mientras dure el modo sin pistas.';
  }
}

export function Home({ blind = false }: { blind?: boolean }) {
  const data = useRemote<Dashboard>('/learning/experiment/dashboard/main');
  const workspace = useRemote<Workspace>('/workspace');
  const coverage = useRemote<Coverage>('/catalog/coverage');
  const importStatus = useImport();
  useEffect(() => {
    if (importStatus.value?.state === 'DONE' || importStatus.value?.state === 'PARTIAL') {
      data.reload();
      coverage.reload();
    }
  }, [importStatus.value?.id, importStatus.value?.state, data.reload, coverage.reload]);
  const dashboard = data.value;
  const sessions = useSessionSwitch(workspace.value, dashboard?.active, data.reload);
  const resume = dashboard?.resume;
  const [linkError, setLinkError] = useState('');
  const [failedSuggestion, setFailedSuggestion] = useState<Suggestion | null>(null);
  const [openingProblemId, setOpeningProblemId] = useState<number | null>(null);
  async function openSuggestion(suggestion: Suggestion) {
    if (!suggestion.problemId || openingProblemId !== null) return;
    setOpeningProblemId(suggestion.problemId);
    setLinkError('');
    setFailedSuggestion(null);
    try {
      if (dashboard?.decisionId) {
        if (!suggestion.family) {
          setFailedSuggestion(suggestion);
          setLinkError('La recomendación mostrada no indica su familia; no se ha abierto el reto. Recarga el inicio e inténtalo de nuevo.');
          return;
        }
        if (!workspace.value) {
          setFailedSuggestion(suggestion);
          setLinkError('Tu cuaderno aún no está disponible para vincular la práctica; no se ha abierto el reto. Recarga el inicio e inténtalo de nuevo.');
          return;
        }
        const generation = workspace.value.generation;
        await sessions.change({
          problemId: suggestion.problemId, review: suggestion.family === 'REVIEW',
          create: query => api<Session>(`/learning/experiment/decisions/${dashboard.decisionId}/choice${query}`, {
            method: 'PUT', generation,
            data: { family: suggestion.family, source: suggestion.policyVersion === 'hibrido-v2' ? 'HYBRID' : 'BASELINE',
              problemId: suggestion.problemId },
          }),
        });
        return;
      }
      await sessions.change({ problemId: suggestion.problemId, review: suggestion.family === 'REVIEW' });
    } catch (issue) {
      setFailedSuggestion(suggestion);
      setLinkError(`No se pudo vincular tu práctica con la recomendación mostrada y sigues en Inicio. ${message(issue)}`);
    } finally {
      setOpeningProblemId(null);
    }
  }

  return <>
    <Title title="Tu espacio de práctica" action={<a className="button" href="#/catalogo"><BookOpen size={17}/> Explorar catálogo</a>}>
      Resuelve retos en Java, C o C++, comprueba tus ejemplos y retoma cada intento donde lo dejaste.
    </Title>
    {sessions.controls}
    {dashboard?.active && <div className="session-bar"><a className="inline-link" href={sessionHref(dashboard.active)}>
      Continuar o finalizar #{dashboard.active.problemId}</a></div>}
    {sessions.suspendedList}
    <div className="home-top">
      <section className="continue">
        <div className="continue-copy">
          <div className="continue-icon"><FolderOpen size={22}/></div>
          <h2>{resume ? 'Continúa practicando' : 'Empieza por un reto'}</h2>
          {resume ? <p><span className="mono">#{resume.id}</span> · {resume.title}</p> :
            <p>Abre el reto <span className="mono">#595</span>, lee la muestra y prueba tu primera solución.</p>}
          <a className="button continue-button" href={`#/reto/${resume?.id ?? 595}`}>
            {resume ? 'Abrir mi borrador' : 'Abrir ¿En qué volumen?'} <ArrowRight size={17}/>
          </a>
        </div>
        <StudyIllustration />
      </section>
      <section className="panel review-card">
        <div className="section-heading"><span className="section-icon"><CalendarClock size={20}/></span><h2>Repasos pendientes</h2></div>
        {!dashboard ? <LoadState error={data.error} retry={data.reload} /> : dashboard.reviews.length ? <ul className="simple-list">
          {dashboard.reviews.slice(0, 3).map(item => <li key={item.id}><button className="text-button" disabled={!workspace.value || sessions.busy}
            onClick={() => void sessions.change({ problemId: item.id, review: true })}>
            <span><span className="mono muted">#{item.id}</span> {item.title}</span><ChevronRight size={16}/>
          </button></li>)}
        </ul> : <div className="review-empty"><CircleCheck size={18}/><div><strong>Estás al día</strong><p>Programa un repaso después de una sesión y aparecerá aquí cuando toque.</p></div></div>}
        <a className="inline-link" href="#/plan">Ver plan de práctica <ArrowRight size={16}/></a>
      </section>
    </div>
    <div className="home-bottom">
      <section className="panel recommendations">
        <div className="panel-head"><div><h2>Tres formas de avanzar</h2><p>Elige según lo que quieras trabajar hoy.</p>
          {linkError && <Notice error>{linkError}
            {failedSuggestion && <button className="button" disabled={openingProblemId !== null}
              onClick={() => {
                const current = dashboard?.suggestions.find(s => s.problemId === failedSuggestion.problemId &&
                  s.family === failedSuggestion.family && s.policyVersion === failedSuggestion.policyVersion);
                if (current) void openSuggestion(current);
                else {
                  setFailedSuggestion(null);
                  setLinkError('Las recomendaciones cambiaron. Elige un reto de la lista actual.');
                }
              }}><RotateCw size={15}/> Reintentar vinculación</button>}
            <button className="button" onClick={() => { setLinkError(''); setFailedSuggestion(null); data.reload(); workspace.reload(); }}>
              <RotateCw size={15}/> Recargar inicio</button></Notice>}
        </div></div>
        {fallbackNoticeText(dashboard?.fallbackFamilies) && <p className="muted">{fallbackNoticeText(dashboard?.fallbackFamilies)}</p>}
        {!dashboard ? <LoadState error={data.error} retry={data.reload}/> :
          dashboard.suggestions.length === 0 ? <Empty title="Aún sin recomendaciones"
            action={<a className="button" href="#/catalogo"><BookOpen size={16}/> Explorar catálogo</a>}>
            Todavía no hay evidencia suficiente para recomendar un reto. Explora el catálogo y practica
            cualquier reto: tus próximas recomendaciones se construirán a partir de esa práctica.
          </Empty> :
          <ul className="recommendation-list">{dashboard.suggestions.map((suggestion, index) => <li key={suggestion.kind}>
            <span className="recommendation-number">0{index + 1}</span>
            <div className="recommendation-copy">
              <p className="recommendation-kind">{suggestion.kind}</p>
              <h3>{suggestion.title ?? 'Datos insuficientes'}</h3>
              <p>{blind ? blindReasonText(suggestion) : suggestion.reason}</p>
              {!blind && suggestion.policyVersion && <p className="mono muted">{suggestion.policyVersion}</p>}
              {suggestion.evidence.length > 0 && <p className="mono evidence">Evidencia: {suggestion.evidence.length} intento(s) reciente(s)</p>}
            </div>
            {suggestion.problemId && <button className="icon-button" disabled={sessions.busy || data.loading || !workspace.value || openingProblemId !== null} aria-label={`Practicar ${suggestion.title}`} onClick={() => void openSuggestion(suggestion)}><ArrowRight size={19}/></button>}
          </li>)}</ul>}
      </section>
      <section className="panel week">
        <div className="panel-head"><div><h2>Tu semana</h2><p>Actividad de los últimos 7 días</p></div></div>
        {dashboard && <dl className="metrics">
          <div><dt>Ejecuciones</dt><dd>{dashboard.week.executions}</dd></div>
          <div><dt>Consultas</dt><dd>{dashboard.week.hints}</dd></div>
          <div><dt>Reflexiones</dt><dd>{dashboard.week.reflections}</dd></div>
          <div><dt>Repasos</dt><dd>{dashboard.week.reviews}</dd></div>
        </dl>}
        <div className="week-footer">
          <p>La actividad ayuda a orientar tu práctica. El progreso se apoya en evidencias de varios intentos.</p>
          <a className="inline-link" href="#/progreso">Ver mi progreso <ArrowRight size={16}/></a>
        </div>
      </section>
    </div>
    {coverage.value && <p className="catalog-footnote">
      <BookOpen size={17} /> {coverage.value.discovered} retos descubiertos · {coverage.value.withSamples} con muestras públicas cargadas
    </p>}
  </>;
}

const CATALOG_KEY = 'retolab:catalog:v1';
const defaults = { q: '', volume: '', concept: '', level: '', work: '', favorite: false, review: false, page: 0 };

export function CatalogScreen({ blind, initialConcept }: { blind: boolean; initialConcept: string | null }) {
  const storageKey = initialConcept ? `${CATALOG_KEY}:tema:${initialConcept}` : CATALOG_KEY;
  const [filters, setFilters] = useState(() => {
    const { due, ...saved } = stored<Partial<typeof defaults> & { due?: boolean }>(storageKey, {}, sessionStorage);
    return { ...defaults, concept: initialConcept ?? '', ...saved, review: saved.review ?? due ?? false };
  });
  const concept = blind ? '' : filters.concept;
  const level = blind ? '' : filters.level;
  const args = new URLSearchParams({
    q: filters.q, favorite: String(filters.favorite), review: String(filters.review), page: String(filters.page),
  });
  if (filters.volume) args.set('volume', filters.volume);
  if (filters.work) args.set('work', filters.work);
  if (concept) args.set('concept', concept);
  if (level) args.set('level', level);
  const page = useRemote<CatalogPage>(`/catalog?${args}`);
  const workspace = useRemote<Workspace>('/workspace');
  const dash = useRemote<Dashboard>('/dashboard');
  const switching = useSessionSwitch(workspace.value, dash.value?.active, dash.reload);
  const coverage = useRemote<Coverage>('/catalog/coverage');
  const imports = useImport();
  const active = imports.value?.state === 'QUEUED' || imports.value?.state === 'RUNNING';
  const indexing = active && imports.value?.mode === 'CATALOG';
  const concepts = coverage.value?.concepts ?? [];
  const availableLevels = coverage.value?.levels;
  const filtered = Boolean(filters.q.trim() || filters.volume || concept || level || filters.work || filters.favorite || filters.review);
  const returnTopic = initialConcept && !blind ? `?tema=${encodeURIComponent(initialConcept)}` : '';

  function filter(change: Partial<typeof filters>) {
    const updated = { ...filters, page: 0, ...change };
    setFilters(updated);
    writeStored(storageKey, updated, sessionStorage);
  }
  useEffect(() => {
    if (imports.value?.state === 'DONE' || imports.value?.state === 'PARTIAL') {
      page.reload();
      coverage.reload();
    }
  }, [imports.value?.id, imports.value?.state, page.reload, coverage.reload]);

  return <>
    <Title title="Catálogo de retos" action={<a className="button" href="#/ajustes"><ArrowDownToLine size={17}/> Importar contenido</a>}>
      Busca en todo el catálogo por identificador, título, volumen, concepto o nivel.
    </Title>
    {switching.controls}
    {workspace.value && dash.value && switching.suspendedList}
    {initialConcept && concept && <Notice>Ruta por tema: <strong>{concept}</strong>. Esta selección ya da una orientación conceptual.</Notice>}
    {indexing ? <Notice>Actualizando los volúmenes y sus categorías oficiales. Puedes seguir usando el catálogo disponible.</Notice>
      : active && <Notice>Importando contenido público · {imports.value?.processed ?? 0} fichas procesadas. Puedes practicar con las muestras ya disponibles.</Notice>}
    {coverage.value && <dl className="coverage-strip" aria-label="Cobertura de todo el catálogo">
      <div><dt>Descubiertos</dt><dd>{coverage.value.discovered}</dd></div>
      <div><dt>Fichas importadas</dt><dd>{coverage.value.imported}</dd></div>
      <div><dt>Con muestras</dt><dd>{coverage.value.withSamples}</dd></div>
      <div><dt>Con nivel</dt><dd>{coverage.value.classified}</dd></div>
    </dl>}
    <section className="panel catalog-panel" aria-label="Lista de retos">
      <div className="catalog-filters">
        <label className="search"><Search size={20}/><input aria-label="Buscar por ID o título" placeholder="Buscar ID o título…" maxLength={150}
          value={filters.q} onChange={event => filter({ q: event.target.value })}/></label>
        <div className="filter-row">
          <select aria-label="Volumen" value={filters.volume} onChange={e => filter({ volume: e.target.value })}>
            <option value="">Todos los volúmenes</option>{coverage.value?.volumes.map(v => <option value={v} key={v}>Volumen {v}</option>)}
          </select>
          {!blind && <><select aria-label="Concepto" value={filters.concept} onChange={e => filter({ concept: e.target.value })}>
            <option value="">Todos los conceptos</option>
            {concept && !concepts.includes(concept) && <option value={concept}>{concept}{coverage.value?.concepts && ' · sin retos con esta etiqueta'}</option>}
            {concepts.map(label => <option key={label}>{label}</option>)}
          </select>
          <select aria-label="Dificultad" value={filters.level} onChange={e => filter({ level: e.target.value })}>
            <option value="">Cualquier nivel</option>
            {levels.map((name, index) => {
              const missing = availableLevels && (index === 0
                ? coverage.value?.classified === coverage.value?.discovered : !availableLevels.includes(index));
              return <option value={index} key={name} disabled={missing && level !== String(index)}>
                {name}{missing ? ' · sin retos' : ''}
              </option>;
            })}
          </select></>}
          <select aria-label="Estado del trabajo" value={filters.work} onChange={e => filter({ work: e.target.value })}>
            <option value="">Cualquier estado</option>{Object.entries(workName).map(([v, name]) => <option value={v} key={v}>{name}</option>)}
          </select>
          <button className="button toggle" aria-pressed={filters.favorite} onClick={() => filter({ favorite: !filters.favorite })}><Star size={16}/> Favoritos</button>
          <button className="button toggle" aria-pressed={filters.review} onClick={() => filter({ review: !filters.review })}><CalendarClock size={16}/> Para repasar</button>
          {filtered && <button className="button text-button" onClick={() => filter(defaults)}>Limpiar filtros</button>}
        </div>
        {!blind && coverage.value && <p className="muted filter-help">
          Conceptos en {coverage.value.withConcepts ?? coverage.value.classified} de {coverage.value.discovered} retos.
          {' '}{coverage.value.reviewed ?? coverage.value.classified} niveles revisados
          {coverage.value.classified > (coverage.value.reviewed ?? coverage.value.classified)
            ? ` y ${coverage.value.classified - coverage.value.reviewed} provisionales.` : '.'}
          {coverage.value.indexed < coverage.value.discovered && <> <a href="#/ajustes">Actualizar categorías</a>.</>}
        </p>}
        {filters.review && <p className="muted filter-help">Incluye retos con fecha de repaso y retos marcados como pendientes de repaso.</p>}
      </div>
      {page.error || !page.value ? <LoadState error={page.error} retry={page.reload} text="Buscando retos…"/> : page.value.items.length === 0 ?
        <Empty title={filters.page > 0 ? 'No hay más retos en esta página' : 'No hay retos para esta búsqueda'}>
          {filtered ? 'Prueba a quitar un filtro o usa Limpiar filtros.' : 'Puedes cargar una ficha desde su enlace original.'}
        </Empty> :
        <div className="table-scroll" aria-busy={page.loading}>
          <p className="muted catalog-results" role="status">{page.value.items.length} {page.value.items.length === 1 ? 'reto' : 'retos'} en esta página</p>
          <table className="catalog-table">
            <thead><tr><th scope="col">Reto</th><th scope="col">Volumen</th>{!blind && <th scope="col">Nivel estimado</th>}
              <th scope="col">Contenido</th><th scope="col">Trabajo</th></tr></thead>
            <tbody>{page.value.items.map(p => <tr key={p.id}>
              <th scope="row"><a className="problem-title" href={`#/reto/${p.id}${returnTopic}`}><span className="mono">#{p.id}</span>{p.title}{p.favorite && <Star size={15} aria-label="Favorito"/>}</a>
                 {!blind && (p.concepts ?? p.classification?.concepts)?.length ?
                   <small>{concept || (p.concepts ?? p.classification?.concepts ?? []).slice(0, 2).join(' · ')}</small> : null}</th>
              <td>{p.volume}</td>{!blind && <td>
                {levels[p.classification?.level ?? 0]}{p.provisional && <small className="muted">Provisional</small>}
              </td>}
              <td>{p.hasSample ? <Chip tone="ok">Muestra comprobada</Chip> :
                <Chip>{p.state === 'IMPORTED' ? 'Ficha importada' : 'Descubierto'}</Chip>}</td>
              <td>{p.reviewDue ? 'Repaso vencido' : workName[p.work]}</td>
            </tr>)}</tbody>
          </table>
        </div>}
      <Pagination page={filters.page} more={page.value?.more ?? false} onChange={value => filter({ page: value })}/>
    </section>
  </>;
}

export function useImport() {
  const remote = useRemote<ImportJob | null>('/imports/latest');
  const active = remote.value?.state === 'QUEUED' || remote.value?.state === 'RUNNING';
  useEffect(() => {
    if (active && !remote.loading) {
      const timer = window.setTimeout(remote.reload, 1000);
      return () => clearTimeout(timer);
    }
  }, [active, remote.loading, remote.reload]);
  return remote;
}

export function ImportCenter({ workspace }: { workspace: Workspace }) {
  const imports = useImport();
  const coverage = useRemote<Coverage>('/catalog/coverage');
  const [url, setUrl] = useState('');
  const [volume, setVolume] = useState('');
  const [error, setError] = useState('');
  const [pending, setPending] = useState(false);
  const job = imports.value;
  const active = pending || job?.state === 'QUEUED' || job?.state === 'RUNNING';
  useEffect(() => { if (job?.state === 'DONE' || job?.state === 'PARTIAL') coverage.reload(); }, [job?.id, job?.state, coverage.reload]);

  async function start(mode: ImportJob['mode']) {
    setPending(true);
    setError('');
    try {
      await api('/imports', { method: 'POST', generation: workspace.generation,
        data: { mode, url: mode === 'PROBLEM' ? url : null, volume: mode === 'VOLUME' ? Number(volume) : null } });
      imports.reload();
    } catch (issue) { setError(message(issue)); }
    finally { setPending(false); }
  }

  return <section className="panel settings-panel" id="importacion">
    <h2>Importación desde ¡Acepta el reto!</h2>
    <p>Actualiza todos los volúmenes y sus categorías para filtrar el catálogo completo. Las muestras se descargan para tu práctica privada al completar fichas o volúmenes.</p>
    <div className="actions wrap">
      <button className="button" disabled={active} onClick={() => void start('STARTER')}>Completar selección inicial</button>
      <button className="button" disabled={active} onClick={() => void start('CATALOG')}>Actualizar todos los volúmenes y conceptos</button>
    </div>
    <form className="inline-form" onSubmit={e => { e.preventDefault(); void start('PROBLEM'); }}>
      <label>Enlace oficial<input value={url} onChange={e => setUrl(e.target.value)} placeholder="https://aceptaelreto.com/problem/statement.php?id=595" type="url" required maxLength={200}/></label>
      <button className="button" disabled={active}>Importar ficha</button>
    </form>
    <form className="inline-form" onSubmit={e => { e.preventDefault(); void start('VOLUME'); }}>
      <label>Volumen<select value={volume} required onChange={e => setVolume(e.target.value)}><option value="">Selecciona un volumen</option>
        {coverage.value?.volumes.map(v => <option key={v} value={v}>{v}</option>)}</select></label>
      <button className="button" disabled={active}>Completar volumen</button>
    </form>
    {error && <Notice error>{error}</Notice>}
    {job && <Notice error={job.state === 'FAILED'}>
      {({ QUEUED: 'En cola', RUNNING: 'En marcha', DONE: 'Finalizada', PARTIAL: 'Parcial', FAILED: 'No completada' })[job.state]}
      {' · '}{job.processed} fichas procesadas.
      {job.mode === 'PROBLEM' && job.target && job.state === 'DONE' && <> <ProblemLink id={job.target}/></>}
      {job.errors.length > 0 && <details><summary>Ver incidencias ({job.errors.length})</summary><ul>{job.errors.map((e, i) => <li key={i}>{e}</li>)}</ul></details>}
    </Notice>}
    <PersonalImport workspace={workspace}/>
  </section>;
}

function PersonalImport({ workspace }: { workspace: Workspace }) {
  const [values, setValues] = useState({ url: '', title: '', statement: '' });
  const [error, setError] = useState('');
  const [pending, setPending] = useState(false);
  async function create() {
    setPending(true); setError('');
    try {
      const detail = await api<ProblemDetail>('/personal-problems', {
        method: 'POST', generation: workspace.generation, data: values,
      });
      window.location.hash = `/reto/${detail.problem.id}`;
    } catch (issue) { setError(message(issue)); }
    finally { setPending(false); }
  }
  return <details><summary>Crear una ficha personal sin descargar contenido</summary>
    <p>Indica la URL del reto y pega solo texto que puedas conservar. Si ya está en el catálogo, añádelo desde sus Notas.</p>
    <form className="stack" onSubmit={event => { event.preventDefault(); void create(); }}>
      <label>Enlace original<input required type="url" maxLength={200} value={values.url}
        onChange={event => setValues({ ...values, url: event.target.value })}/></label>
      <label>Título<input required maxLength={300} value={values.title} onChange={event => setValues({ ...values, title: event.target.value })}/></label>
      <label>Enunciado personal<textarea rows={4} required maxLength={24000} value={values.statement}
        onChange={event => setValues({ ...values, statement: event.target.value })}/></label>
      <button className="button" disabled={pending}>Crear ficha personal</button>
      {error && <Notice error>{error}</Notice>}
    </form>
  </details>;
}
