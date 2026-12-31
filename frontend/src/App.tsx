import { Component, lazy, Suspense, useEffect, useState, useSyncExternalStore } from 'react';
import type { PropsWithChildren } from 'react';
import { BookOpen, CalendarDays, ChartNoAxesColumn, House, LockKeyhole, Moon, Settings2, Sun } from 'lucide-react';
import { api, download, stored, useRemote, writeStored } from './api';
import { CatalogScreen, Home } from './CatalogScreen';
import { DesktopSetupWizard } from './DesktopSetupWizard';
import { isAutonomousDesktop } from './desktopRuntime';
import { Plan, Progress, Settings } from './LearningScreens';
import { browserDrafts } from './draft';
import { editorMode } from './editorAssistance';
import type { EditorMode } from './editorAssistance';
import { languages } from './languages';
import type { DesktopBrowserCatalog, JudgeBridgeStatus, Services, Workspace } from './types';
import { LoadState, timestamp } from './ui';

const Practice = lazy(() => import('./PracticeScreen'));
const navigation = [
  { path: '/', name: 'Inicio', icon: House },
  { path: '/catalogo', name: 'Catálogo', icon: BookOpen },
  { path: '/progreso', name: 'Progreso', icon: ChartNoAxesColumn },
  { path: '/plan', name: 'Plan de práctica', icon: CalendarDays },
  { path: '/ajustes', name: 'Ajustes', icon: Settings2 },
] as const;

export interface Display {
  theme: 'light' | 'dark';
  font: number;
  blind: boolean;
  editorMode: EditorMode;
  editorAutomatic: boolean;
  editorParameters: boolean;
}

function subscribe(change: () => void) {
  window.addEventListener('hashchange', change);
  return () => window.removeEventListener('hashchange', change);
}

function route() { return window.location.hash.slice(1) || '/'; }

class ViewBoundary extends Component<PropsWithChildren, { failed: boolean }> {
  state = { failed: false };
  static getDerivedStateFromError() { return { failed: true }; }
  render() {
    if (!this.state.failed) return this.props.children;
    return <><LoadState error="No se pudo cargar esta vista." retry={() => window.location.reload()}/><RecoverOffline/></>;
  }
}

export function App() {
  const [location, query = ''] = useSyncExternalStore(subscribe, route).split('?');
  const [display, setDisplay] = useState<Display>(() => {
    const defaults = {
      theme: window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light',
      font: 14, blind: false,
    } as const;
    const saved = stored<Partial<Display> | null>('retolab:display:v1', null);
    return { ...defaults, ...saved, editorMode: editorMode(saved?.editorMode),
      editorAutomatic: saved?.editorAutomatic === true, editorParameters: saved?.editorParameters === true };
  });
  const autonomousDesktop = isAutonomousDesktop();
  const workspaceRequest = useRemote<Workspace>('/workspace');
  const services = useRemote<Services>('/services');
  const [workspaceOverride, setWorkspace] = useState<Workspace>();
  const workspace = workspaceOverride ?? workspaceRequest.value;
  const [desktopCatalog, setDesktopCatalog] = useState<DesktopBrowserCatalog | null>(null);
  const [desktopBridge, setDesktopBridge] = useState<JudgeBridgeStatus | null>(null);
  const [wizardOpen, setWizardOpen] = useState(false);
  const [wizardChecked, setWizardChecked] = useState(false);

  useEffect(() => {
    if (!autonomousDesktop || !workspace || wizardChecked) return;
    let active = true;
    const controller = new AbortController();
    Promise.all([
      api<DesktopBrowserCatalog>('/desktop/browsers', { signal: controller.signal }),
      api<JudgeBridgeStatus>('/judge/bridge/pair', { signal: controller.signal }).catch(() => null),
    ]).then(([catalog, bridgeStatus]) => {
      if (!active) return;
      setDesktopCatalog(catalog);
      setDesktopBridge(bridgeStatus);
      setWizardChecked(true);
      if (!catalog.wizardCompleted && !catalog.wizardSkipped) {
        setWizardOpen(true);
      }
    }).catch(() => {
      if (active) setWizardChecked(true);
    });
    return () => {
      active = false;
      controller.abort();
    };
  }, [autonomousDesktop, workspace, wizardChecked]);
  const problem = /^\/reto\/(\d+)$/.exec(location);
  const section = problem ? '/catalogo' : location;
  const sectionName = problem ? 'Espacio de práctica' : navigation.find(item => item.path === section)?.name ?? 'Algora';
  const params = new URLSearchParams(query);
  const topic = params.get('tema') || null;
  const catalogHref = topic && !display.blind ? `#/catalogo?tema=${encodeURIComponent(topic)}` : '#/catalogo';

  useEffect(() => {
    document.documentElement.dataset.theme = display.theme;
    writeStored('retolab:display:v1', display);
  }, [display]);
  useEffect(() => {
    document.title = `${sectionName} · Algora`;
    window.scrollTo(0, 0);
  }, [location, sectionName]);

  return <div className={`app ${problem ? 'app-practice' : ''}`}>
    <a className="skip" href="#contenido" onClick={event => {
      event.preventDefault();
      document.getElementById('contenido')?.focus();
    }}>Saltar al contenido</a>
    <aside className="sidebar">
      <a className="brand" href="#/" aria-label="Algora, inicio">
        <span className="brand-mark" aria-hidden="true" />
        <span>Algora</span>
      </a>
      <nav className="main-nav" aria-label="Navegación principal">
        {navigation.map(({ path, name, icon: Icon }) => <a key={path}
          href={problem && path === '/catalogo' ? catalogHref : `#${path}`} aria-label={name}
          aria-current={section === path ? 'page' : undefined}>
          <Icon size={19} strokeWidth={1.8} /><span>{path === '/plan' ? <>Plan<span className="nav-long"> de práctica</span></> : name}</span>
        </a>)}
      </nav>
      <div className="private"><LockKeyhole size={17} /><div><strong>Espacio privado</strong><small>Solo en este equipo</small></div></div>
    </aside>
    <div className="app-content">
      <header className="topbar">
        <span>{problem ? sectionName : 'Cuaderno de práctica'}</span>
        <div className="top-actions">
          <button className="environment" onClick={services.reload} title="Volver a consultar el estado del ejecutor">
            <span className={`dot ${services.value?.runner.available ? 'online' : ''}`} />
            {services.loading ? 'Comprobando ejecutor…' : services.value?.runner.available ? 'Ejecutor disponible' : 'Ejecutor no disponible'}
          </button>
          <button className="icon-button" aria-label={display.theme === 'light' ? 'Cambiar a tema oscuro' : 'Cambiar a tema claro'}
            onClick={() => setDisplay(d => ({ ...d, theme: d.theme === 'light' ? 'dark' : 'light' }))}>
            {display.theme === 'light' ? <Moon size={18} /> : <Sun size={18} />}
          </button>
        </div>
      </header>
      <main id="contenido" tabIndex={-1} className={problem ? 'practice-main' : 'main'}>
        {!workspace ? <><LoadState error={workspaceRequest.error} retry={workspaceRequest.reload} text="Abriendo tu cuaderno…"/>
          {workspaceRequest.error && <RecoverOffline/>}</> :
          <ViewBoundary key={location}><Suspense fallback={<LoadState text="Abriendo el editor…"/>}>
            {problem && <Practice key={`${workspace.generation}:${problem[1]}:${params.get('repaso') ?? ''}`}
              id={Number(problem[1])} workspace={workspace} services={services.value} display={display}
              review={params.has('repaso')} initialRun={params.get('ejecucion')} catalogHref={catalogHref}
              reloadServices={services.reload} />}
            {location === '/' && <Home blind={display.blind} />}
            {location === '/catalogo' && <CatalogScreen key={topic} blind={display.blind} initialConcept={topic} />}
            {location === '/progreso' && <Progress workspace={workspace} onWorkspace={setWorkspace} blind={display.blind} />}
            {location === '/plan' && <Plan workspace={workspace} onWorkspace={setWorkspace} blind={display.blind} />}
            {location === '/ajustes' && <Settings workspace={workspace} services={services.value} display={display}
              onDisplay={setDisplay} onWorkspace={setWorkspace} reloadServices={services.reload}
              servicesLoading={services.loading} />}
            {!problem && !navigation.some(item => item.path === location) &&
              <LoadState error="No existe esta página. Puedes volver al inicio desde el menú."/>}
          </Suspense></ViewBoundary>}
      </main>
    </div>
    {autonomousDesktop && workspace && (
      <DesktopSetupWizard
        open={wizardOpen}
        workspace={workspace}
        catalog={desktopCatalog}
        bridge={desktopBridge}
        onCatalogChange={next => {
          setDesktopCatalog(next);
          window.dispatchEvent(new CustomEvent('algora:desktop-browser-changed'));
        }}
        onBridgeReload={() => {
          void api<JudgeBridgeStatus>('/judge/bridge/pair').then(setDesktopBridge).catch(() => {});
          services.reload();
        }}
        onClose={() => setWizardOpen(false)}
      />
    )}
  </div>;
}

function RecoverOffline() {
  const drafts = browserDrafts();
  if (!drafts.length) return null;
  return <section className="panel settings-panel"><h2>Respaldo de este navegador</h2>
    <p>Puedes descargar los cambios pendientes mientras se recupera la conexión.</p>
    <ul className="records">{drafts.map(item => <li key={item.key}>
      <div><strong>Reto #{item.problem} · {languages[item.language].label}{item.review ? ' · Repaso' : ''}</strong><p>{timestamp(new Date(item.at).toISOString())}</p></div>
      <button className="button" onClick={() => download(`reto-${item.problem}-${languages[item.language].file}`, item.code)}>Descargar código</button>
    </li>)}</ul>
  </section>;
}
