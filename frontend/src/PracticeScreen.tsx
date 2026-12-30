import { Activity, lazy, Suspense, useEffect, useRef, useState, useSyncExternalStore } from 'react';
import type { CSSProperties, KeyboardEvent as ReactKeyboardEvent, RefObject } from 'react';
import { ArrowDownToLine, ArrowLeft, BookOpen, Braces, CodeXml, Copy, GitBranch, NotebookPen,
  Play, RotateCw, Save, Star, Terminal } from 'lucide-react';
import type { Display } from './App';
import { api, download, message, stored, useRemote, writeStored } from './api';
import { useImport } from './CatalogScreen';
import { useDraft } from './draft';
import { defaultLanguage, detectScheme, isLanguage, languageIds, languages, solutionTemplate } from './languages';
import { SessionFinish } from './LearningScreens';
import { JudgeActions } from './JudgeActions';
import { useSessionSwitch } from './SessionSwitch';
import { AddTest, History, isActive, Notebook, Results, TestText, TutorPanel } from './PracticePanels';
import type { Dashboard, Draft, ImportJob, Language, Official, ProblemDetail, Revision, Run, RunDetail, Scheme, Services,
  Session, Study, TestCase, Workspace } from './types';
import { Chip, CodeDiff, ConfirmDialog, Difficulty, External, LoadState, Notice, originName, schemeName, timestamp, workName } from './ui';

type MobilePane = 'read' | 'code' | 'results';
const CodeEditor = lazy(() => import('./CodeEditor'));
const breakpoint = window.matchMedia('(max-width: 680px)');
function subscribeMobile(change: () => void) {
  breakpoint.addEventListener('change', change);
  return () => breakpoint.removeEventListener('change', change);
}
function isMobile() { return breakpoint.matches; }

interface Props {
  id: number;
  workspace: Workspace;
  services?: Services;
  display: Display;
  review: boolean;
  initialRun: string | null;
  catalogHref: string;
  reloadServices: () => void;
}

export default function PracticeScreen(props: Props) {
  const detail = useRemote<ProblemDetail>(`/problems/${props.id}`);
  const imports = useImport();
  const job = imports.value;
  useEffect(() => {
    if (job?.state === 'DONE' || job?.state === 'PARTIAL') detail.reload();
  }, [job?.id, job?.state, detail.reload]);
  if (!detail.value) return <div className="practice-empty">
    <a className="inline-link" href={props.catalogHref}><ArrowLeft size={17}/> Catálogo</a>
    <LoadState error={detail.error} retry={detail.reload} text="Cargando reto…"/>
    {detail.error && <a className="button" href="#/ajustes">Importar desde el enlace oficial</a>}
  </div>;
  return <Workbench {...props} detail={detail.value} refresh={detail.reload} importJob={job} pollImport={imports.reload}/>;
}

function Workbench(props: Props & {
  detail: ProblemDetail; refresh: () => void; importJob?: ImportJob | null; pollImport: () => void;
}) {
  // La sesión se consulta antes de montar los borradores: en un repaso, el
  // respaldo solo puede leerse si se conoce su sessionId (fase C). Al cambiar
  // de sesión de repaso, la clave fuerza el remontaje de los hooks.
  const dashboard = useRemote<Dashboard>('/dashboard');
  const session = dashboard.value?.active?.problemId === props.id ? dashboard.value.active : null;
  const reviewSessionId = props.review && session?.review ? session.id : null;
  if (props.review && dashboard.loading && !session) return <div className="practice-empty">
    <a className="inline-link" href={props.catalogHref}><ArrowLeft size={17}/> Catálogo</a>
    <LoadState text="Comprobando la sesión de repaso…"/>
  </div>;
  return <WorkbenchInner key={props.review ? reviewSessionId ?? 'sin-sesion' : 'practica'} {...props}
    dashboard={dashboard} session={session} reviewSessionId={reviewSessionId}/>;
}

function WorkbenchInner({ detail, refresh, importJob, pollImport, id, workspace, services, display, review, initialRun,
  catalogHref, reloadServices, dashboard, session, reviewSessionId }: Props & {
  detail: ProblemDetail; refresh: () => void; importJob?: ImportJob | null; pollImport: () => void;
  dashboard: ReturnType<typeof useRemote<Dashboard>>; session: Session | null; reviewSessionId: string | null;
}) {
  const problem = detail.problem;
  const switching = useSessionSwitch(workspace, dashboard.value?.active, dashboard.reload, dashboard.reload);
  const linkedSession = session?.review === review ? session.id : null;
  const previewReview = review && !reviewSessionId;
  const base = `/problems/${id}`;
  const [study, setStudy] = useState(detail.study);
  // Esquema efectivo: elección guardada en la ficha o detección conservadora
  // del enunciado (solo para la plantilla inicial y la opción automática; la
  // detección no se persiste sola). `detectScheme` ya prioriza la ficha y el
  // esquema revisado del problema sobre el texto.
  const detectedScheme = detectScheme(detail);
  const scheme = study.inputScheme ?? detectedScheme;
  const automaticScheme = scheme;
  const languageKey = `retolab:language:${workspace.generation}:${id}:${review ? 'repaso' : 'practica'}`;
  const [language, setLanguage] = useState<Language>(() => {
    const saved = stored<unknown>(languageKey, defaultLanguage);
    return isLanguage(saved) ? saved : defaultLanguage;
  });
  const javaDraft = useDraft(id, workspace.generation, detail.drafts.JAVA, solutionTemplate('JAVA', scheme), review, reviewSessionId);
  const cDraft = useDraft(id, workspace.generation, detail.drafts.C, solutionTemplate('C', scheme), review, reviewSessionId);
  const cppDraft = useDraft(id, workspace.generation, detail.drafts.CPP, solutionTemplate('CPP', scheme), review, reviewSessionId);
  const drafts = { JAVA: javaDraft, C: cDraft, CPP: cppDraft };
  const draft = drafts[language];
  const { label: languageLabel, file } = languages[language];
  const [reading, setReading] = useState<'statement' | 'notes' | 'history'>('statement');
  const [mobile, setMobile] = useState<MobilePane>(initialRun ? 'results' : 'read');
  const compact = useSyncExternalStore(subscribeMobile, isMobile);
  const [width, setWidth] = useState(43);
  const [height, setHeight] = useState(() => Math.max(255, Math.min(520, Math.round(window.innerHeight * .41))));
  const [selectedId, setSelectedId] = useState('');
  const [additional, setAdditional] = useState<TestCase[]>([]);
  const [runId, setRunId] = useState<string>();
  const [posting, setPosting] = useState(false);
  const [savingStudy, setSavingStudy] = useState(false);
  const [restoring, setRestoring] = useState(false);
  const [error, setError] = useState('');
  const [info, setInfo] = useState('');
  const [templates, setTemplates] = useState<Partial<Record<Language, { scheme: Scheme | ''; fast: boolean }>>>({});
  const { scheme: templateScheme, fast } = templates[language] ?? { scheme: '', fast: false };
  const effectiveTemplateScheme = templateScheme || automaticScheme;
  const [applying, setApplying] = useState(false);
  const [confirmState, setConfirmState] = useState<{ title: string; message: string; confirmLabel: string } | null>(null);
  const confirmResolverRef = useRef<((accepted: boolean) => void) | null>(null);
  const confirmTriggerRef = useRef<HTMLElement | null>(null);

  useEffect(() => () => {
    confirmResolverRef.current?.(false);
    confirmResolverRef.current = null;
  }, []);

  function requestConfirm(title: string, text: string, confirmLabel: string, trigger?: HTMLElement | null): Promise<boolean> {
    confirmResolverRef.current?.(false);
    confirmTriggerRef.current = trigger ?? (document.activeElement instanceof HTMLElement ? document.activeElement : null);
    return new Promise(resolve => {
      confirmResolverRef.current = resolve;
      setConfirmState({ title, message: text, confirmLabel });
    });
  }

  function settleConfirm(accepted: boolean) {
    const resolve = confirmResolverRef.current;
    confirmResolverRef.current = null;
    setConfirmState(null);
    resolve?.(accepted);
  }
  const templateDisabled = applying || restoring || savingStudy || draft.templateBlocked;
  const [testsPage, setTestsPage] = useState(1);
  const [moreTests, setMoreTests] = useState(detail.tests.length >= 30);
  const [testLoading, setTestLoading] = useState(false);
  const postingRef = useRef(false);
  const lastRequest = useRef<{ id: string; code: string; language: Language; tests: string[] } | null>(null);
  const latest = useRemote<Run[]>(!review ? `${base}/runs` : null);
  const recentOfficial = useRemote<Official[]>(`${base}/official`);
  const actualRunId = runId ?? initialRun ?? latest.value?.[0]?.id;
  const result = useRemote<RunDetail>(actualRunId ? `/runs/${actualRunId}` : null);
  const run = result.value?.run.problemId === id ? result.value : undefined;
  const runRevision = useRemote<Revision>(run ? `${base}/revisions/${run.run.revisionId}` : null);
  const importing = importJob?.state === 'QUEUED' || importJob?.state === 'RUNNING';
  const tests = [...new Map([...detail.tests, ...additional].map(test => [test.id, test])).values()];
  const selected = tests.find(test => test.id === selectedId) ?? tests[0];
  const hasPublic = tests.some(test => test.origin === 'PUBLIC');
  const running = !!run && isActive(run.run.state);
  const matchesEditor = runRevision.value?.language === language && runRevision.value.code === draft.code;
  const compilerUnavailable = !!services && !services.runner.profiles[language];
  const runCanStart = !previewReview && !compilerUnavailable && !posting && !running && !restoring && !applying
    && !(actualRunId && result.loading && !run);
  const passedPublic = run?.run.state === 'DONE' && run.cases.some(item => item.test.origin === 'PUBLIC')
    && run.cases.filter(item => item.test.origin === 'PUBLIC').every(item => item.result?.outcome === 'MATCH');
  const passedExtra = run?.run.state === 'DONE' && run.cases.some(item => item.test.origin === 'VALIDATED')
    && run.cases.filter(item => item.test.origin === 'VALIDATED').every(item => item.result?.outcome === 'MATCH');
  const hasErrors = run?.cases.some(item => item.result && !['MATCH', 'OBSERVED', 'SERVICE_ERROR'].includes(item.result.outcome));
  const official = recentOfficial.value?.[0];
  const work = !study.version && Object.values(drafts).some(item => item.state === 'saved') ? 'ACTIVE' : study.work;

  useEffect(() => {
    if (actualRunId && !result.loading && !result.error && running) {
      const timer = window.setTimeout(result.reload, 400);
      return () => clearTimeout(timer);
    }
  }, [actualRunId, result.loading, result.reload, result.error, running]);

  function showRun(id: string) {
    setRunId(id); setMobile('results');
  }

  function chooseLanguage(next: Language) {
    setLanguage(next);
    writeStored(languageKey, next);
  }

  async function execute(test: TestCase | null) {
    if (!runCanStart || postingRef.current) return;
    postingRef.current = true;
    setPosting(true); setError(''); setInfo('');
    const code = draft.value.current;
    const tests = test ? [test.id] : [];
    const previous = lastRequest.current;
    const request = previous && previous.code === code && previous.language === language
      && JSON.stringify(previous.tests) === JSON.stringify(tests)
      ? previous : { id: crypto.randomUUID(), code, tests, language };
    lastRequest.current = request;
    try {
      const job = await api<Run>(`${base}/runs`, { method: 'POST', generation: workspace.generation, data: request });
      lastRequest.current = null;
      showRun(job.id);
      latest.reload();
    } catch (issue) { setError(message(issue)); }
    finally { postingRef.current = false; setPosting(false); }
  }
  useEffect(() => {
    const handle = (event: KeyboardEvent) => {
      if ((event.ctrlKey || event.metaKey) && event.key === 'Enter' && hasPublic && !event.repeat) {
        event.preventDefault(); void execute(null);
      }
    };
    window.addEventListener('keydown', handle);
    return () => window.removeEventListener('keydown', handle);
  });

  async function cancel() {
    if (!run) return;
    try {
      await api(`/runs/${run.run.id}`, { method: 'DELETE', generation: workspace.generation });
      result.reload();
    } catch (issue) { setError(message(issue)); }
  }

  async function loadSource() {
    setError(''); setInfo('');
    try {
      await api('/imports', { method: 'POST', generation: workspace.generation,
        data: { mode: 'PROBLEM', url: problem.url, volume: null } });
      pollImport();
    } catch (issue) { setError(message(issue)); }
  }

  async function saveStudy(next: Study) {
    setSavingStudy(true);
    try {
      const saved = await api<Study>(`${base}/study`, { method: 'PUT', generation: workspace.generation, data: next });
      setStudy(saved);
      refresh();
    } finally { setSavingStudy(false); }
  }

  async function restore(revision: Revision) {
    const target = drafts[revision.language];
    setRestoring(true);
    try {
      if (target.state === 'error' || target.state === 'conflict') {
        await api(`${base}/revisions`, { method: 'POST', generation: workspace.generation,
          data: { name: 'Antes de restaurar', code: target.value.current, language: revision.language } });
      }
      const restored = await api<{ draft: Draft }>(`${base}/restorations`, { method: 'POST',
        generation: workspace.generation, data: { revisionId: revision.id, version: target.version } });
      target.install(restored.draft);
      chooseLanguage(revision.language);
      setMobile('code');
    } finally { setRestoring(false); }
  }

  async function applyTemplate(nextScheme: Scheme | '', nextFast: boolean, previousCode?: string, trigger?: HTMLElement | null) {
    if (templateDisabled) return;
    const recovering = previousCode !== undefined;
    const target = previousCode ?? solutionTemplate(language, nextScheme || automaticScheme, nextFast);
    const savePreference = !review && nextScheme && nextScheme !== templateScheme && nextScheme !== study.inputScheme;
    setApplying(true); setError(''); setInfo('');
    if (savePreference) setSavingStudy(true);
    try {
      const applied = await draft.replaceCode(target, !recovering, async (current, protect) => {
        if (protect && !(await requestConfirm(
          recovering ? 'Recuperar código anterior' : 'Sustituir código del editor',
          review
            ? 'Se sustituirá el contenido del editor de este lenguaje en este repaso; '
              + 'no se guardará una revisión en tu historial y tu código actual solo quedará '
              + 'en el respaldo local de esta sesión.'
            : 'Se sustituirá el contenido del editor de este lenguaje; '
              + 'antes se guardará una revisión con tu código actual.',
          recovering ? 'Recuperar código' : 'Aplicar plantilla',
          trigger,
        ))) return false;
        if (protect && !review) {
          await api(`${base}/revisions`, { method: 'POST', generation: workspace.generation,
            data: { name: 'Antes de aplicar plantilla', code: current, language } });
        }
        if (savePreference) {
          const saved = await api<Study>(`${base}/study`, { method: 'PUT', generation: workspace.generation,
            data: { ...study, inputScheme: nextScheme } });
          setStudy(saved);
        }
        return true;
      });
      if (!applied) return;
      setTemplates(items => ({ ...items, [language]: recovering ? undefined : { scheme: nextScheme, fast: nextFast } }));
      setInfo(recovering ? 'Código del repaso recuperado.' : 'Plantilla aplicada. Revisa el formato de entrada antes de resolver el caso.');
    } catch (issue) { setError(message(issue)); }
    finally { setApplying(false); if (savePreference) setSavingStudy(false); }
  }

  async function loadMoreTests() {
    setTestLoading(true);
    try {
      const next = await api<TestCase[]>(`${base}/tests?page=${testsPage}`);
      setAdditional(items => [...items, ...next]);
      setMoreTests(next.length === 30); setTestsPage(testsPage + 1);
    } catch (issue) { setError(message(issue)); }
    finally { setTestLoading(false); }
  }

  function chooseMobTab(event: ReactKeyboardEvent, pane: MobilePane) {
    const panes: MobilePane[] = ['read', 'code', 'results'];
    const offset = event.key === 'ArrowRight' ? 1 : event.key === 'ArrowLeft' ? -1 : 0;
    if (!offset && event.key !== 'Home' && event.key !== 'End') return;
    event.preventDefault();
    const next = event.key === 'Home' ? 'read' : event.key === 'End' ? 'results' : panes[(panes.indexOf(pane) + offset + 3) % 3];
    setMobile(next);
    document.getElementById(`tab-${next}`)?.focus();
  }

  return <div className="workbench" style={{ '--left': `${width}%`, '--editor-height': `${height}px` } as CSSProperties}>
    <header className="workbench-header" ref={observeHeader}>
      <a href={catalogHref} className="inline-link"><ArrowLeft size={16}/> Catálogo</a>
      <div className="workbench-title">
        <div><h1><span className="mono">#{id}</span> {problem.title}</h1>
          <div className="actions wrap challenge-meta">
            <Chip>{workName[work]}</Chip>
            <Chip tone={passedPublic || passedExtra ? 'ok' : hasErrors ? 'warn' : 'neutral'}>
              {passedExtra ? 'Pruebas adicionales superadas' : passedPublic ? 'Ejemplos superados' : hasErrors ? 'Con errores' :
                run ? 'Sin veredicto de prueba' : 'Sin ejecutar'}
              {run && !matchesEditor && (passedPublic || passedExtra || hasErrors) ? ' · revisión anterior' : ''}
            </Chip>
            {recentOfficial.error && !official ? <>
              <Chip tone="warn">Oficial: no disponible</Chip>
              <button className="button compact" type="button" onClick={recentOfficial.reload}>
                <RotateCw size={14}/> Reintentar oficial</button>
            </> : recentOfficial.loading && !official ? <Chip>Oficial: consultando…</Chip>
              : official ? <Chip tone={official.verdict === 'AC' ? 'ok' : 'neutral'}>
                {`Oficial: ${official.verdict} declarado · revisión ${official.revisionId.slice(0, 8)} · ${official.date}`}
              </Chip>
              : <Chip>Oficial: no registrado</Chip>}
          </div>
        </div>
        <div className="actions wrap practice-actions">
          <button className="icon-button" disabled={savingStudy || restoring}
            aria-label={study.favorite ? 'Quitar de favoritos' : 'Añadir a favoritos'} aria-pressed={study.favorite}
            onClick={() => void saveStudy({ ...study, favorite: !study.favorite }).catch(issue => setError(message(issue)))}>
            <Star size={19} fill={study.favorite ? 'currentColor' : 'none'}/></button>
          <button className="button primary run-action" disabled={!hasPublic || !runCanStart} onClick={() => void execute(null)}
            aria-keyshortcuts="Control+Enter Meta+Enter">
            <Play size={17}/>{posting ? 'Enviando…' : <>Ejecutar<span className="action-detail"> muestras</span></>} <kbd>Ctrl ↵</kbd>
          </button>
          <JudgeActions key={`${id}:${language}:${reviewSessionId ?? review}`} id={id} generation={workspace.generation}
            language={language} code={draft.code} sessionId={linkedSession} judgeStatus={services?.judge}
            review={review} disabled={dashboard.loading || !!dashboard.error || restoring || applying || (review && !reviewSessionId)}
            onOfficial={() => { recentOfficial.reload(); dashboard.reload(); }}
            onServicesChange={reloadServices}/>
        </div>
      </div>
    </header>
    {error && <Notice error>{error}</Notice>}
    {info && <Notice>{info}</Notice>}
    {compilerUnavailable && <Notice>El compilador de {languageLabel} no está disponible. Puedes seguir editando y guardando.</Notice>}
    {previewReview ? <Notice>Vista previa de repaso: el borrador anterior está oculto. Inicia o retoma el repaso para editar con respaldo local.</Notice>
      : review && <Notice>Repaso: el borrador anterior está oculto. Los cambios de este repaso se guardan en este navegador; las ejecuciones y los hitos quedan en tu historial. <a href={`#/reto/${id}`}>Recuperar borrador anterior</a>.</Notice>}
    {!session && dashboard.error && <div className="session-bar">
      <Notice error>No se pudo comprobar si hay una sesión abierta para cerrar. Reintenta la consulta.
        <button className="button compact" onClick={dashboard.reload}>
          <RotateCw size={15}/> Reintentar consulta de sesión</button></Notice>
    </div>}
    {switching.controls}
    {!linkedSession && dashboard.value && <div className="session-bar actions wrap">
      <span>{review ? 'Repaso sin iniciar' : 'Práctica libre'}</span>
      <button className="button compact" disabled={switching.busy}
        onClick={() => void switching.change({ problemId: id, review })}>Iniciar o retomar sesión</button>
    </div>}
    {session && <div className="session-bar">
      <span>{session.review ? 'Repaso abierto' : 'Sesión abierta'} · {session.minutes} min{session.goal && ` · ${session.goal}`}</span>
      {session.review === review ? <SessionFinish key={session.id} session={session} workspace={workspace}
        solution={() => ({ code: draft.value.current, language })} onFinish={() => {
          if (session.review) { javaDraft.discardLocalBackup(); cDraft.discardLocalBackup(); cppDraft.discardLocalBackup(); }
          dashboard.reload();
          void api<ProblemDetail>(base).then(next => { setStudy(next.study); refresh(); }, issue => setError(message(issue)));
        }}/> : <a className="inline-link" href={`#/reto/${id}${session.review ? '?repaso=1' : ''}`}>
        {session.review ? 'Volver al editor del repaso' : 'Volver al editor de la sesión'}
      </a>}
    </div>}
    <div className="mobile-tabs" role="tablist" aria-label="Panel del espacio de práctica">
      {([['read', 'Enunciado', BookOpen], ['code', 'Editor', CodeXml], ['results', 'Resultados', Terminal]] as const).map(([pane, label, Icon]) =>
        <button role="tab" id={`tab-${pane}`} aria-controls={`pane-${pane}`} aria-selected={mobile === pane} tabIndex={mobile === pane ? 0 : -1}
          key={pane} onClick={() => setMobile(pane)} onKeyDown={e => chooseMobTab(e, pane)}><Icon size={16}/>{label}</button>)}
    </div>
    <div className="workbench-grid" data-mobile={mobile}>
      <section id="pane-read" className="reading panel" role={compact ? 'tabpanel' : undefined}
        aria-labelledby={compact ? 'tab-read' : undefined} aria-label="Enunciado, notas e historial">
        <div className="read-tabs" aria-label="Sección del reto">
          <button className="text-button" aria-pressed={reading === 'statement'} onClick={() => setReading('statement')}><BookOpen size={16}/> {compact ? 'Texto' : 'Enunciado'}</button>
          <button className="text-button" disabled={previewReview} aria-pressed={reading === 'notes'} onClick={() => setReading('notes')}><NotebookPen size={16}/> Notas</button>
          <button className="text-button" disabled={previewReview} aria-pressed={reading === 'history'} onClick={() => setReading('history')}><GitBranch size={16}/> Historial</button>
        </div>
        <div className="reading-body">
          {reading === 'statement' && <Statement detail={detail} study={study} selected={selected} blind={display.blind}
            importing={importing} onImport={() => void loadSource()} />}
          <Activity mode={reading === 'notes' ? 'visible' : 'hidden'}>
            <Notebook study={study} onSave={saveStudy} detail={detail} blind={display.blind} savingStudy={savingStudy}/>
          </Activity>
          {reading === 'history' && <History id={id} workspace={workspace} language={language} onRestore={restore} onRun={showRun}
            draftCode={language => drafts[language].code} reviewMode={review}
            official={{ ...recentOfficial, reload: () => { recentOfficial.reload(); dashboard.reload(); } }} sessionId={linkedSession}
            canRestore={language => !restoring && !applying && !['pending', 'saving', 'changed'].includes(drafts[language].state)}/>}
        </div>
      </section>
      <Grip vertical value={width} min={29} max={61} onChange={setWidth}/>
      <div className="writing">
        <section id="pane-code" className="editor-panel panel" role={compact ? 'tabpanel' : undefined}
          aria-labelledby={compact ? 'tab-code' : undefined} aria-label={`Editor ${languageLabel}`}>
          <div className="editor-bar"><div className="actions wrap">
            <label className="editor-language">Lenguaje<select value={language} disabled={restoring || applying} onChange={event => {
              const next = event.target.value;
              if (isLanguage(next)) chooseLanguage(next);
            }}>{languageIds.map(id => <option value={id} key={id}>{languages[id].label}</option>)}</select></label>
            <Braces size={18} aria-hidden="true"/><strong className="mono">{file}</strong>
          </div>
            <div className="actions"><span className={`save-status save-${draft.state}`} role="status">{{
              clean: 'Plantilla inicial', pending: 'Cambios pendientes', saving: 'Guardando…', saved: 'Guardado',
              local: draft.backedUp ? 'Guardado en navegador' : 'Sin respaldo local',
              error: draft.backedUp ? 'Respaldo local' : 'Guardado fallido', conflict: 'Conflicto de borrador', changed: 'Espacio cambiado',
            }[draft.state]}</span>
            {!review && <button className="icon-button" aria-label="Guardar ahora" disabled={draft.state === 'saving' ||
               draft.state === 'conflict' || draft.state === 'changed' || restoring || applying}
              onClick={() => void draft.save()}><Save size={17}/></button>}</div>
          </div>
          {draft.failure && <Notice error>{draft.failure}{draft.state === 'error' && <button className="button compact" disabled={restoring || applying} onClick={() => void draft.save()}>Reintentar guardado</button>}</Notice>}
          {!draft.backedUp && !['saved', 'clean'].includes(draft.state) && <Notice error>
            El navegador no pudo almacenar el respaldo. Guarda o descarga el código antes de salir.
          </Notice>}
          {draft.state === 'conflict' && <div className="draft-conflict"><Notice error>
            Hay cambios en otra pestaña. Tu código sigue en el editor. Revisa la diferencia antes de escoger.
            {draft.server && <><CodeDiff before={draft.server.code ?? ''} after={draft.code}/>
              <div className="actions wrap"><button className="button" disabled={restoring || applying} onClick={() => draft.install(draft.server!)}>Cargar versión guardada</button>
                <button className="button" disabled={restoring || applying} onClick={draft.keepMine}>Guardar mi versión</button></div></>}
          </Notice></div>}
          {draft.recoveries.length > 0 && <details className="recovery"><summary>Respaldos de otras pestañas</summary>
            {draft.recoveries.map((item, index) => <button className="button compact" key={item.at + index}
              disabled={restoring || applying} onClick={() => draft.recover(item)}>Recuperar copia de {timestamp(new Date(item.at).toISOString())}</button>)}
          </details>}
          <div className="editor-area"><Suspense fallback={<LoadState text="Cargando editor…"/>}>
             <CodeEditor key={language} language={language} code={draft.code} theme={display.theme} font={display.font} sample={selected}
               mode={display.editorMode} automatic={display.editorAutomatic} parameters={display.editorParameters}
               active={!compact || mobile === 'code'}
               disabled={restoring || applying || previewReview} onChange={draft.edit}/>
          </Suspense></div>
          <div className="editor-foot actions wrap">
            <button className="button compact" onClick={() => download(file, draft.code)}><ArrowDownToLine size={16}/> Descargar</button>
            <button className="button compact" onClick={() => void navigator.clipboard.writeText(draft.code)
              .then(() => setInfo('Código copiado.'), () => setError(`No se pudo copiar. Puedes descargar ${file}.`))}><Copy size={16}/> Copiar</button>
            <details className="templates" aria-busy={applying}><summary>Plantillas</summary>
              <div className="stack">
                <p id="template-help" className="muted">Al elegir, se aplica la plantilla a {languageLabel}. {review
                  ? 'Solo en este repaso, sin cambiar tu ficha.'
                  : 'El esquema manual también se guarda en tu ficha. En Notas puedes cambiar la preferencia sin tocar el código.'}</p>
                {review && !reviewSessionId && <Notice error>Abre una sesión de repaso para poder respaldar el código antes de cambiar de plantilla.</Notice>}
                {/* Los bloqueos transitorios se validan en applyTemplate sin quitar el foco de teclado. */}
                <label>Esquema<select value={templateScheme} aria-disabled={templateDisabled} aria-describedby="template-help"
                  onChange={e => void applyTemplate(e.target.value as Scheme | '', fast, undefined, e.currentTarget)}>
                  <option value="">Automática · {schemeName[automaticScheme]}</option>
                  {Object.entries(schemeName).map(([key, name]) => <option value={key} key={key}>{name}</option>)}
                </select></label>
                {language === 'JAVA' && <label className="check"><input type="checkbox" checked={fast} aria-disabled={templateDisabled}
                  aria-describedby="template-help" onChange={e => void applyTemplate(templateScheme, e.target.checked, undefined, e.currentTarget)}/> Usar lector por tokens con BufferedReader</label>}
                <p className="muted">Automática: {schemeName[automaticScheme]}. {study.inputScheme
                  ? 'Es tu elección guardada en la ficha.'
                  : 'Se detecta del enunciado solo para elegir la plantilla inicial; no se guarda sola.'} La plantilla prepara la lectura.</p>
                <details><summary>Previsualizar plantilla</summary><pre className="code-diff" tabIndex={0} role="region" aria-label="Previsualización de la plantilla">{solutionTemplate(language, effectiveTemplateScheme, fast)}</pre></details>
                <button className="button" aria-disabled={templateDisabled} onClick={e => void applyTemplate(templateScheme, fast, undefined, e.currentTarget)}>Restablecer plantilla</button>
                {review && draft.reviewCopies.map((item, index) => <button key={item.at + index} className="button compact"
                  disabled={templateDisabled} onClick={e => void applyTemplate('', false, item.code, e.currentTarget)}>
                  Recuperar código anterior · {timestamp(new Date(item.at).toISOString())}
                </button>)}
              </div>
            </details>
          </div>
        </section>
        <Grip vertical={false} min={255} max={720} value={height} onChange={setHeight}/>
        <section id="pane-results" className="result-panel panel" role={compact ? 'tabpanel' : undefined}
          aria-labelledby={compact ? 'tab-results' : undefined} aria-label="Pruebas, resultados y tutor">
          <div className="test-toolbar">
            <label>Prueba<select value={selected?.id ?? ''} onChange={e => setSelectedId(e.target.value)}>
              {!selected && <option value="">Sin pruebas</option>}
              {tests.map(item => <option key={item.id} value={item.id}>{item.name}{item.origin !== 'PUBLIC' ? ` · ${originName[item.origin]}` : ''}</option>)}
            </select></label>
            <button className="button" disabled={!selected || !runCanStart ||
              (selected.origin === 'VALIDATED' && selected.validatedFor !== detail.sourceVersion)}
              onClick={() => void execute(selected!)}><Play size={16}/> Ejecutar seleccionada</button>
            {moreTests && <button className="button" disabled={testLoading} onClick={() => void loadMoreTests()}>Ver más pruebas</button>}
          </div>
          {selected?.origin === 'VALIDATED' && selected.validatedFor !== detail.sourceVersion &&
            <Notice>El enunciado cambió. Vuelve a verificar esta prueba y guárdala como una prueba nueva.</Notice>}
          <Results run={run} selected={selected} matchesEditor={matchesEditor} onCancel={() => void cancel()}
            failure={result.error} onRetry={result.reload}/>
          {!previewReview && <AddTest id={id} workspace={workspace} onAdd={test => { setAdditional(tests => [...tests, test]); setSelectedId(test.id); }}/>}
          {result.loading && !run && <LoadState text="Consultando ejecución…"/>}
          {!previewReview && <TutorPanel id={id} workspace={workspace} services={services} language={language} code={draft.code} run={run?.run}
            onApply={draft.edit} reviewMode={review} editorBusy={restoring || applying}
            reloadServices={reloadServices}/>}
        </section>
      </div>
    </div>
    <ConfirmDialog
      open={confirmState !== null}
      title={confirmState?.title ?? ''}
      message={confirmState?.message ?? ''}
      confirmLabel={confirmState?.confirmLabel ?? 'Confirmar'}
      returnFocusRef={confirmTriggerRef as RefObject<HTMLElement | null>}
      onCancel={() => settleConfirm(false)}
      onConfirm={() => settleConfirm(true)}
    />
  </div>;
}

// Un título largo o texto ampliado no debe tapar el foco al recorrer el editor.
function observeHeader(header: HTMLElement | null) {
  if (!header) return;
  const observer = new ResizeObserver(() => {
    header.toggleAttribute('data-pinnable', header.offsetHeight <= 132);
  });
  observer.observe(header);
  return () => observer.disconnect();
}

function Statement({ detail, study, selected, blind, importing, onImport }: {
  detail: ProblemDetail; study: Study; selected?: TestCase; blind: boolean; importing: boolean; onImport: () => void;
}) {
  const { problem, source, topicSource } = detail;
  const classification = problem.classification;
  const summary = detail.reading;
  const concepts = problem.concepts ?? classification?.concepts ?? [];
  const categories = [...new Set([...(topicSource?.categories.map(category => category.name) ?? []), ...(source?.categories ?? [])])];
  return <article className="statement">
    <div className="actions wrap"><Chip>Volumen {problem.volume}</Chip><Chip tone={problem.hasSample ? 'ok' : 'neutral'}>
      {problem.hasSample ? 'Muestra comprobada' : problem.state === 'IMPORTED' ? 'Ficha importada' : 'Pendiente de importar'}
    </Chip></div>
    <h2 className="visually-hidden">{problem.title}</h2>
    <External url={problem.url}>Leer el enunciado original</External>
    {study.privateStatement ? <><h3>Mi enunciado privado</h3><p className="preserve">{study.privateStatement}</p></> :
      summary?.summary ? <>
        <p>{summary.summary}</p>
        <h3>Entrada</h3><p>{summary.input}</p><h3>Salida</h3><p>{summary.output}</p>
      </> : <p>Consulta el original para leer el texto, las restricciones y el formato completo. Puedes guardar un enunciado personal en Notas.</p>}
    <h3>Límites oficiales</h3>
    <p>{source?.limits || 'Pendientes de consultar'}</p>
    {selected?.origin === 'PUBLIC' && <section className="statement-sample">
      <h3>Ejemplo oficial</h3>
      <div className="sample-grid"><TestText title="Entrada de ejemplo" text={selected.stdin}/><TestText title="Salida esperada" text={selected.expected}/></div>
    </section>}
    {!problem.hasSample && <Notice>Falta la muestra pública en el catálogo local. Puedes importarla o añadir una prueba personal.
      <button className="button compact" disabled={importing} onClick={onImport}>{importing ? 'Hay una importación en curso' : 'Cargar ficha y muestras'}</button>
    </Notice>}
    {!blind && <details className="statement-details"><summary>Dificultad y conceptos</summary>
      {classification ? <>
        <p><Difficulty level={classification.level}/>{problem.provisional && ' · Provisional'} · Confianza {classification.confidence.toLowerCase()} · {problem.classificationSource}</p>
        <p>{classification.reason}</p>
        <p><strong>Prerrequisitos:</strong> {classification.prerequisites.join(', ') || 'Sin especificar'}</p>
      </> : <p>Sin clasificar. Puedes revisar la estimación en Notas.</p>}
      <p><strong>Conceptos:</strong> {concepts.join(', ') || 'Sin datos suficientes'}</p>
      {problem.needsReview && <p>El contenido cambió desde la revisión anterior. Comprueba el esquema y la clasificación.</p>}
      <p><strong>Categorías oficiales:</strong> {categories.join(', ') || 'Desconocidas'}</p>
      {topicSource && <p className="muted">Consulta de categorías: {timestamp(topicSource.observedAt)}.{' '}
        <External url="https://aceptaelreto.com/problems/categories.php">Origen de las categorías</External></p>}
    </details>}
    <details className="statement-details"><summary>Fuente y cobertura</summary>
      <p>Autoría: {source?.author ?? 'desconocida'}.</p>
      <p>Consulta: {detail.checkedAt ? timestamp(detail.checkedAt) : 'pendiente'}.</p>
      {detail.sourceVersion && <p className="wrap-anywhere">Versión de fuente: <code>{detail.sourceVersion}</code></p>}
      {source?.sampleUrl?.startsWith('https://aceptaelreto.com/pub/problems/') && <External url={source.sampleUrl}>Descargar el ZIP oficial</External>}
      {problem.stats && <p>AC/envíos: {problem.stats.ac ?? '—'}/{problem.stats.totalSubs ?? '—'}.
        Usuarios con AC/usuarios que han intentado: {problem.stats.dacu ?? '—'}/{problem.stats.totalUsers ?? '—'}.
        Consulta: {timestamp(problem.stats.observedAt)}. Son señales públicas de la plataforma, con denominadores distintos.</p>}
    </details>
  </article>;
}

function Grip({ vertical, value, min, max, onChange }: {
  vertical: boolean; value: number; min: number; max: number; onChange: (value: number) => void;
}) {
  const start = useRef(0);
  const original = useRef(0);
  const width = useRef(1);
  const set = (next: number) => onChange(Math.round(Math.min(max, Math.max(min, next))));
  return <div className={`grip ${vertical ? 'grip-vertical' : 'grip-horizontal'}`} role="separator" aria-orientation={vertical ? 'vertical' : 'horizontal'}
    aria-label={vertical ? 'Anchura del enunciado' : 'Altura del editor'} tabIndex={0} aria-valuemin={min} aria-valuemax={max} aria-valuenow={value}
    onPointerDown={event => {
      event.currentTarget.setPointerCapture(event.pointerId);
      start.current = vertical ? event.clientX : event.clientY;
      width.current = event.currentTarget.parentElement?.clientWidth || 1;
      original.current = value;
    }}
    onPointerMove={event => {
      if (!event.currentTarget.hasPointerCapture(event.pointerId)) return;
      const distance = (vertical ? event.clientX : event.clientY) - start.current;
      set(original.current + (vertical ? 100 * distance / width.current : distance));
    }}
    onKeyDown={event => {
      const change = (vertical ? { ArrowLeft: -2, ArrowRight: 2 } : { ArrowUp: -16, ArrowDown: 16 }) as Record<string, number>;
      if (!(event.key in change)) return;
      event.preventDefault(); set(value + change[event.key]);
    }}><span/></div>;
}
