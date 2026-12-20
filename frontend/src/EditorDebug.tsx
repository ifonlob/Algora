import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import type { RefObject } from 'react';
import type { EditorView } from '@codemirror/view';
import { ApiError, message } from './api';
import { checkSnapshot, debug, mark, reasons, retire, states } from './editorDebug';
import type { DebugState, Frame, Variable } from './editorDebug';
import type { Language, TestCase } from './types';

type Launch = DebugState & { token: string; capabilities: { engine: string } };
type Action = 'continue' | 'over' | 'into' | 'out' | 'pause';
type Session = { launch?: Promise<Launch>; token?: string; seq: number; request: number; previous: Frame[]; timer?: number };
type WatchResult = { snapshot: DebugState; frame: number; watches: string[]; values?: (string | null)[] };
type Points = Record<number, string>;

type Expansion = { path: string; expanded: Set<string>; expand: (id: string, open: boolean) => void };

function Variables({ items, before, path, expanded, expand }: Expansion & { items: Variable[]; before?: Variable[] }) {
  if (!items.length) return <p className="muted">Sin datos visibles.</p>;
  const cells = items.every(item => !item.children.length && /^\[\d+\]$/.test(item.name));
  return <ul className={cells ? 'debug-tree debug-cells' : 'debug-tree'}>{items.map((item, index) => {
    const id = `${path}/${index}:${item.name}`;
    const matches = before?.filter(v => v.name === item.name && v.type === item.type);
    const old = matches?.length === 1 ? matches[0] : undefined;
    const label = <><b>{item.name}</b> <span className="muted">{item.type}</span> = {item.value}
      {old && item.value !== old.value && <mark>antes: {old.value}</mark>}</>;
    return <li key={id}>{item.children.length
      ? <details open={expanded.has(id)} onToggle={e => {
        if (e.target === e.currentTarget) expand(id, e.currentTarget.open);
      }}><summary>{label}</summary>
        <Variables items={item.children} before={old?.children} path={id} expanded={expanded} expand={expand}/>
      </details>
      : label}</li>;
  })}</ul>;
}

export default function EditorDebug({ language, code, sample, view, points, toggle, condition, close }: {
  language: Language; code: string; sample?: TestCase; view: RefObject<EditorView | null>;
  points: Points; toggle: (line: number) => void; condition: (line: number, value: string) => void;
  close: () => void;
}) {
  const heading = useRef<HTMLHeadingElement>(null);
  const current = useRef<Session | null>(null);
  const retiring = useRef(Promise.resolve(true));
  const revision = useRef(0);
  const [snapshot, setSnapshot] = useState<DebugState>();
  const [engine, setEngine] = useState('');
  const [notice, setNotice] = useState('Elige la entrada e inicia el programa.');
  const [busy, setBusy] = useState(false);
  const [stopping, setStopping] = useState(false);
  const [used, setUsed] = useState<{ name: string; stdin: string }>();
  const [custom, setCustom] = useState(!sample);
  const [stdin, setStdin] = useState('');
  const [target, setTarget] = useState('1');
  const [frame, setFrame] = useState(0);
  const [expanded, setExpanded] = useState(new Set<string>());
  const [expression, setExpression] = useState('');
  const [watches, setWatches] = useState<string[]>([]);
  const [result, setResult] = useState<WatchResult>();
  const observed = result && result.snapshot === snapshot && result.frame === frame && result.watches === watches
    ? result : undefined;
  const [previous, setPrevious] = useState<Frame[]>([]);
  const selected = snapshot?.frames[frame];
  const scope = selected && `${snapshot.frames.length - frame}:${selected.name}`;
  const before = snapshot && previous[previous.length - snapshot.frames.length + frame];
  const paused = snapshot?.state === 'PAUSED';
  const running = snapshot?.state === 'RUNNING';
  const active = paused || running || snapshot?.state === 'PAUSING' || snapshot?.state === 'STARTING';
  const lines = code.split('\n').length;
  const ids = Object.keys(points).map(Number);

  function expand(id: string, open: boolean) {
    setExpanded(old => {
      if (old.has(id) === open) return old;
      const next = new Set(old);
      if (open) next.add(id);
      else next.delete(id);
      return next;
    });
  }

  function detach() {
    const session = current.current;
    revision.current++;
    current.current = null;
    window.clearTimeout(session?.timer);
    if (session?.token) retiring.current = retire(session.token);
    else if (session?.launch) retiring.current = session.launch.then(
      reply => reply?.token ? retire(reply.token) : false,
      error => error instanceof ApiError && [400, 429].includes(error.status),
    );
    return retiring.current;
  }

  function clearSession() {
    setSnapshot(undefined);
    setPrevious([]);
    setExpanded(new Set());
    setResult(undefined);
    setUsed(undefined);
    setEngine('');
    setBusy(false);
    setStopping(false);
  }

  useLayoutEffect(() => {
    heading.current?.focus();
    const leave = () => {
      void detach();
      clearSession();
      setNotice('La página se ha cerrado. Vuelve a iniciar la depuración.');
    };
    window.addEventListener('pagehide', leave);
    return () => { window.removeEventListener('pagehide', leave); };
  }, []);

  useLayoutEffect(() => {
    clearSession();
    setNotice('Elige la entrada e inicia el programa.');
    return () => { void detach(); };
  }, [code, language]);

  useEffect(() => {
    if (view.current) mark(view.current, Object.keys(points).map(Number), snapshot?.frames[0]?.line, selected?.line);
  }, [view, points, selected, snapshot]);

  useEffect(() => {
    const session = current.current;
    setResult(undefined);
    if (!session?.token || !paused || !snapshot || !watches.length) return;
    let valid = true;
    const seq = session.seq;
    function publish(values?: (string | null)[]) {
      if (valid && session && snapshot && current.current === session && session.seq === seq)
        setResult({ snapshot, frame, watches, values });
    }
    debug<{ seq: number; values: (string | null)[] }>({
      action: 'watch', token: session.token, seq, frame, expressions: watches,
    }).then(reply => {
      if (reply?.seq === seq && Array.isArray(reply.values) && reply.values.length === watches.length &&
          reply.values.every(v => v === null || typeof v === 'string')) publish(reply.values);
      else publish();
    }, () => publish());
    return () => { valid = false; };
  }, [frame, watches, paused, snapshot]);

  function display(session: Session, update: DebugState) {
    if (current.current !== session) return;
    checkSnapshot(update, lines);
    if (update.seq < session.seq) throw new ApiError('El depurador devolvió un estado anterior.', 503);
    if (update.seq > session.seq) {
      session.seq = update.seq;
      if (update.state === 'PAUSED') {
        setPrevious(session.previous);
        session.previous = update.frames;
      }
      setSnapshot(update);
      setFrame(0);
      setNotice('');
    }
    if (['STARTING', 'RUNNING', 'PAUSING', 'PAUSED'].includes(update.state)) {
      session.timer = window.setTimeout(() => void request(session, 'poll'), update.state === 'PAUSED' ? 3500 : 90);
    } else {
      setPrevious([]);
      setExpanded(new Set());
      setBusy(false);
      void detach();
    }
  }

  function fail(session: Session, error: unknown) {
    if (current.current !== session) return;
    void detach();
    clearSession();
    setNotice(message(error));
  }

  async function request(session: Session, action: Action | 'poll') {
    if (current.current !== session) return;
    window.clearTimeout(session.timer);
    const seq = ++session.request;
    if (action !== 'poll') setBusy(true);
    try {
      const update = await debug<DebugState>({ action, token: session.token,
        ...(action === 'poll' ? {} : { seq: session.seq }),
        ...(action === 'poll' || action === 'pause' ? {} : { breakpoints: points }),
      });
      if (session.request === seq) display(session, update);
    } catch (error) {
      if (session.request !== seq || current.current !== session) return;
      if (action !== 'poll' && error instanceof ApiError && [400, 409].includes(error.status)) {
        setNotice(error.message);
        session.timer = window.setTimeout(() => void request(session, 'poll'), 100);
      } else fail(session, error);
    } finally {
      if (current.current === session && session.request === seq) setBusy(false);
    }
  }

  async function start() {
    const cleanup = detach();
    const input = custom || !sample ? { name: 'Entrada personalizada', stdin } : { name: sample.name, stdin: sample.stdin };
    const session: Session = { seq: 0, request: 0, previous: [] };
    current.current = session;
    clearSession();
    setBusy(true);
    setUsed(input);
    setNotice(states.STARTING);
    try {
      const ok = await cleanup;
      if (current.current !== session) return;
      if (!ok) {
        retiring.current = Promise.resolve(true);
        throw new ApiError('No se confirmó la parada anterior. La sesión caduca sin conexión.', 503);
      }
      session.launch = debug<Launch>({ action: 'start', language, code, stdin: input.stdin, breakpoints: points });
      const result = await session.launch;
      if (current.current !== session) return;
      if (!/^[a-f0-9]{64}$/.test(result?.token)) throw new ApiError('Respuesta de inicio incompleta.', 503);
      session.token = result.token;
      session.launch = undefined;
      setEngine(result.capabilities.engine);
      setBusy(false);
      display(session, result);
    } catch (error) { fail(session, error); }
  }

  async function stop() {
    const done = detach();
    const id = revision.current;
    clearSession();
    setStopping(true);
    setNotice('Deteniendo…');
    const ok = await done;
    if (id !== revision.current) return;
    retiring.current = Promise.resolve(true);
    setStopping(false);
    setNotice(ok ? states.STOPPED : 'No se confirmó la parada. La sesión caduca sin conexión.');
  }

  function advance(action: Action) {
    if (current.current && !busy && (action === 'pause' ? running : paused)) void request(current.current, action);
  }

  return <section className="debug-panel" aria-label="Depuración" onKeyDown={event => {
    if (event.key === 'Escape') { event.preventDefault(); close(); }
  }}>
    <div className="actions wrap debug-controls">
      <h3 ref={heading} tabIndex={-1}>Depuración {engine}</h3>
      <button className="button compact primary" aria-disabled={busy || stopping}
        onClick={() => { if (!busy && !stopping) void start(); }}>
        {snapshot ? 'Reiniciar' : 'Iniciar'}</button>
      <button className="button compact" aria-disabled={!active && !busy} onClick={() => { if (active || busy) void stop(); }}>
        {snapshot?.state === 'STARTING' || (!snapshot && busy) ? 'Cancelar' : 'Detener'}</button>
      <button className="button compact" aria-disabled={busy || (!paused && !running)}
        onClick={() => advance(running ? 'pause' : 'continue')}>{running ? 'Pausar' : 'Continuar'}</button>
      <button className="button compact" aria-disabled={!paused || busy} onClick={() => advance('into')}>Entrar</button>
      <button className="button compact" aria-disabled={!paused || busy} onClick={() => advance('over')}>Paso por encima</button>
      <button className="button compact" aria-disabled={!paused || busy} onClick={() => advance('out')}>Salir de función</button>
      <button className="button compact" onClick={close}>Cerrar depuración</button>
    </div>
    <p role="status">{notice || (snapshot && `${states[snapshot.state]}${paused
      ? ` · ${reasons[snapshot.reason]} · Línea ${snapshot.frames[0].line} · ${snapshot.frames[0].name}` : ''}`)}</p>
    <div className="debug-body">
      {!!selected && <div className="debug-scopes">
        <div>
          <h4>Pila de llamadas · {snapshot?.frames.length}</h4>
          {snapshot?.frames.map((item, i) => <button key={i} className="button compact toggle"
            style={{ marginInlineStart: `${Math.min(5, i) * .45}rem` }} aria-pressed={i === frame}
            onClick={() => setFrame(i)}>#{i} {item.name} · L{item.line}</button>)}
        </div>
        <div>
          <h4>Locales y argumentos</h4>
          <Variables items={selected.locals} before={before?.name === selected.name ? before.locals : undefined}
            path={`${scope}:local`} expanded={expanded} expand={expand}/>
          {!!selected.globals.length && <><h4>Globales y estáticas</h4>
            <Variables items={selected.globals} before={before?.globals} path={`${scope}:global`}
              expanded={expanded} expand={expand}/></>}
        </div>
      </div>}
      {snapshot && (snapshot.stdout || snapshot.stderr || !active) && <div className="debug-scopes">
        <div><h4>Salida estándar</h4><pre aria-label="Salida estándar">{snapshot.stdout}</pre></div>
        <div><h4>Errores</h4><pre aria-label="Errores del programa">{snapshot.stderr}</pre></div>
      </div>}
      <form className="actions wrap" onSubmit={event => {
        event.preventDefault();
        if (expression.trim() && !watches.includes(expression.trim())) setWatches([...watches, expression.trim()]);
        setExpression('');
      }}>
        <input aria-label="Expresión a vigilar" placeholder="Ej.: a[i] + 1" maxLength={120} value={expression}
          onChange={event => setExpression(event.target.value)}/>
        <button className="button compact" disabled={!expression.trim() || watches.length >= 12}>Vigilar</button>
      </form>
      {watches.map((item, i) => <div key={item} className="actions wrap">
        <code>{item} = {!paused ? '—' : !observed ? '…' : !observed.values ? 'Consulta fallida' :
          observed.values[i] ?? 'No evaluable'}</code>
        <button className="text-button" aria-label={`Quitar vigilancia ${item}`}
          onClick={() => setWatches(watches.filter(w => w !== item))}>Quitar</button>
      </div>)}
      <form className="actions wrap" onSubmit={event => { event.preventDefault(); toggle(Number(target)); }}>
        <label>Línea de pausa <input type="number" required min={1} max={lines} value={target}
          onChange={event => setTarget(event.target.value)}/></label>
        <button className="button compact" disabled={Number(target) in points || ids.length >= 32}>Añadir punto</button>
      </form>
      {ids.map(n => <div className="actions wrap" key={n}>
        <span>L{n}</span>
        <input aria-label={`Condición en línea ${n}`} placeholder="Sin condición · ej.: i == 3"
          value={points[n]} maxLength={120} onChange={event => condition(n, event.target.value)}/>
        <button className="text-button" aria-label={`Quitar línea ${n}`} onClick={() => toggle(n)}>Quitar</button>
      </div>)}
      <p className="muted">Pulsa el margen del editor o añade una línea ejecutable. Los puntos se aplican al pulsar Continuar.
        Usa campos, índices, enteros y comparaciones sin llamadas. Editar el código detiene la sesión y borra los puntos.</p>
      {used && <div><h4>Entrada utilizada · {used.name}</h4>
        <pre aria-label="Entrada utilizada">{used.stdin || 'Sin datos'}</pre>
        <p className="muted">La selección siguiente se aplicará al reiniciar.</p></div>}
      <label>Entrada de depuración
        <select value={custom || !sample ? 'custom' : 'sample'} disabled={active || busy}
          onChange={event => setCustom(event.target.value === 'custom')}>
          {sample && <option value="sample">Prueba seleccionada: {sample.name}</option>}
          <option value="custom">Entrada personalizada</option>
        </select>
      </label>
      <textarea rows={3} aria-label="Datos de entrada" disabled={active || busy} readOnly={!custom && !!sample}
        value={custom || !sample ? stdin : sample.stdin} onChange={event => setStdin(event.target.value)}/>
      <p className="muted">Vista parcial: 24 llamadas, 16 elementos por estructura, 5 niveles.
        «Antes» compara la última pausa por nombre, tipo y posición en la pila; puede ser otra llamada.
        Perfil local de depuración;
        no se guarda como intento.</p>
    </div>
  </section>;
}
