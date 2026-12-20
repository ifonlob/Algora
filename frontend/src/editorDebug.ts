import { Decoration, EditorView, gutter, GutterMarker } from '@codemirror/view';
import { RangeSet, StateEffect, StateField } from '@uiw/react-codemirror';
import { api, ApiError } from './api';

export type Variable = { name: string; type: string; value: string; children: Variable[] };
export type Frame = { name: string; line: number; locals: Variable[]; globals: Variable[] };
export type DebugState = {
  seq: number; state: keyof typeof states; reason: string;
  frames: Frame[]; stdout: string; stderr: string;
};
export const states = {
  STARTING: 'Preparando el entorno aislado…', RUNNING: 'En ejecución', PAUSING: 'Pausando…',
  PAUSED: 'En pausa', DONE: 'Finalizado', STOPPED: 'Detenido',
  RUNTIME_ERROR: 'Error de ejecución', COMPILE_ERROR: 'Error de compilación',
  TIME_LIMIT: 'Tiempo agotado', OUTPUT_LIMIT: 'Salida excesiva', EXPIRED: 'Sesión caducada',
  UNAVAILABLE: 'Depuración no disponible. Comprueba el motor y el aislamiento.',
};
export const reasons: Record<string, string> = {
  entry: 'Inicio', breakpoint: 'Punto de pausa', step: 'Paso', pause: 'Pausa manual',
  signal: 'Señal del programa', exception: 'Excepción sin capturar',
  condition: 'Condición no evaluable. Revisa los nombres y la comparación.',
};
export const debug = <T>(data: unknown) => api<T>('/debug', {
  method: 'POST', data, signal: AbortSignal.timeout(10000),
});

export function checkSnapshot(update: DebugState, lines: number) {
  function valid(items: Variable[], depth = 0): boolean {
    return Array.isArray(items) && (!items.length || depth <= 5) && items.every(item =>
      item && [item.name, item.type, item.value].every(v => typeof v === 'string') && valid(item.children, depth + 1));
  }
  if (!update || !Object.hasOwn(states, update.state) || !Number.isSafeInteger(update.seq) || update.seq < 1 ||
    typeof update.stdout !== 'string' || typeof update.stderr !== 'string' ||
    !Array.isArray(update.frames) || update.frames.length > 24 ||
    (update.state === 'PAUSED' ? !update.frames.length || !Object.hasOwn(reasons, update.reason) : update.frames.length) ||
    !update.frames.every(f => f && Number.isInteger(f.line) && f.line >= 1 && f.line <= lines &&
      typeof f.name === 'string' && valid(f.locals) && valid(f.globals))) {
    throw new ApiError('El depurador devolvió un estado incompleto. Vuelve a iniciar.', 503);
  }
}

export function retire(token: string) {
  return fetch('/api/v1/debug', {
    method: 'POST', keepalive: true, signal: AbortSignal.timeout(10000),
    headers: { 'X-RetoLab': '1', 'Content-Type': 'application/json' },
    body: JSON.stringify({ action: 'stop', token }),
  }).then(response => response.ok || response.status === 404).catch(() => false);
}

class Breakpoint extends GutterMarker {
  toDOM() {
    const dot = document.createElement('span');
    dot.className = 'cm-debug-point';
    dot.textContent = '●';
    return dot;
  }
}
const dot = new Breakpoint();
const marks = StateEffect.define<{ points: number[]; line?: number; selected?: number }>();
const positions = StateField.define({
  create: () => ({ dots: RangeSet.empty as RangeSet<GutterMarker>, lines: Decoration.none }),
  update(value, transaction) {
    if (transaction.docChanged) return { dots: RangeSet.empty, lines: Decoration.none };
    for (const effect of transaction.effects) {
      if (!effect.is(marks)) continue;
      const { points, line, selected } = effect.value;
      const doc = transaction.newDoc;
      const dots = RangeSet.of(points.filter(n => n <= doc.lines).map(n => dot.range(doc.line(n).from)), true);
      const ranges = [];
      if (line && line <= doc.lines)
        ranges.push(Decoration.line({ class: 'cm-debug-current' }).range(doc.line(line).from));
      if (selected && selected !== line && selected <= doc.lines)
        ranges.push(Decoration.line({ class: 'cm-debug-frame' }).range(doc.line(selected).from));
      const lines = Decoration.set(ranges, true);
      return { dots, lines };
    }
    return value;
  },
  provide: field => EditorView.decorations.from(field, value => value.lines),
});

export function debugGutter(toggle: (line: number) => void) {
  return [positions, gutter({
    class: 'cm-debug-gutter', markers: view => view.state.field(positions).dots,
    renderEmptyElements: true,
    domEventHandlers: {
      mousedown(view, line) {
        toggle(view.state.doc.lineAt(line.from).number);
        return true;
      },
    },
  })];
}

export function mark(view: EditorView, points: number[], line?: number, selected?: number) {
  if (!view.state.field(positions, false)) return;
  const effects: StateEffect<unknown>[] = [marks.of({ points, line, selected })];
  if (selected && selected <= view.state.doc.lines) {
    effects.push(EditorView.scrollIntoView(view.state.doc.line(selected).from, { y: 'center' }));
  }
  view.dispatch({ effects });
}
