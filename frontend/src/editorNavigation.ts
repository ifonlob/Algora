import { EditorSelection, EditorView, StateEffect, StateField } from '@uiw/react-codemirror';
import type { Text } from '@uiw/react-codemirror';
import { Decoration } from '@codemirror/view';

export type NavigationRange = { from: number; to: number };
export type NavigationMark = NavigationRange & { kind: 'text' | 'read' | 'write' };
export type DocumentSymbol = NavigationRange & { start: number; end: number; name: string; kind: number; parent?: number };
export type OutlineReport = { kind: 'idle' | 'pending' | 'unavailable' } |
  { kind: 'ready'; doc: Text; symbols: DocumentSymbol[] };

function boundary(code: string, value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0 && value <= code.length &&
    !(code[value - 1] === '\r' && code[value] === '\n') &&
    !(/[\uD800-\uDBFF]/.test(code.charAt(value - 1)) && /[\uDC00-\uDFFF]/.test(code.charAt(value)));
}

function spans(payload: unknown, code: string) {
  if (!Array.isArray(payload) || payload.length > 80) return [];
  const found = new Map<string, Record<string, unknown> & NavigationRange>();
  for (const entry of payload) {
    if (!entry || typeof entry !== 'object') continue;
    const { from, to } = entry;
    if (boundary(code, from) && boundary(code, to) && from < to) {
      found.set(`${from}:${to}`, { ...entry, from, to });
    }
  }
  return [...found.values()].sort((a, b) => a.from - b.from || a.to - b.to);
}

export function readNavigation(payload: unknown, code: string): NavigationMark[] {
  return spans(payload, code).map(({ from, to, kind }) => ({
    from, to, kind: kind === 'read' || kind === 'write' ? kind : 'text',
  }));
}

export function readOutline(payload: unknown, code: string): DocumentSymbol[] {
  return spans(payload, code).flatMap(({ from, to, start, end, name, kind, parent }) =>
    boundary(code, start) && boundary(code, end) && start <= from && to <= end &&
      typeof name === 'string' && name.trim() && name.length <= 240 &&
      typeof kind === 'number' && Number.isInteger(kind) && kind >= 1 && kind <= 26
      ? [{ from, to, start, end, name, kind, parent: boundary(code, parent) && parent !== from ? parent : undefined }] : []);
}

export const navigationEvent = 'select.editor-assistance';
export const setNavigationMarks = StateEffect.define<NavigationMark[]>();
type History = { back: NavigationRange[]; forward: NavigationRange[] };
const setHistory = StateEffect.define<History>();
const emptyHistory: History = { back: [], forward: [] };
export const navigationHistory = StateField.define({
  create: () => emptyHistory,
  update(value, transaction) {
    if (transaction.docChanged) return emptyHistory;
    return transaction.effects.find(effect => effect.is(setHistory))?.value ?? value;
  },
});

export const navigationMarks = StateField.define({
  create: () => Decoration.none,
  update(value, transaction) {
    const mark = transaction.effects.find(effect => effect.is(setNavigationMarks));
    if (mark) return Decoration.set(mark.value.map(({ from, to, kind }) =>
      Decoration.mark({ class: `editor-navigation-mark ${kind}` }).range(from, to)), true);
    if (transaction.docChanged || (transaction.selection && !transaction.isUserEvent(navigationEvent))) {
      return Decoration.none;
    }
    return value;
  },
  provide: field => EditorView.decorations.from(field),
});

export function navigate(view: EditorView, doc: Text, destination: NavigationRange) {
  if (view.state.doc !== doc) return false;
  const history = view.state.field(navigationHistory);
  const origin = view.state.selection.main;
  if (origin.from !== destination.from || origin.to !== destination.to) {
    view.dispatch({
      selection: EditorSelection.range(destination.from, destination.to),
      scrollIntoView: true, userEvent: navigationEvent,
      effects: setHistory.of({ back: [...history.back.slice(-49), origin], forward: [] }),
    });
  }
  view.focus();
  return true;
}

export function traverseHistory(view: EditorView, direction: 'back' | 'forward') {
  const history = view.state.field(navigationHistory);
  const opposite = direction === 'back' ? 'forward' : 'back';
  const destination = history[direction].at(-1);
  if (!destination) return false;
  view.dispatch({
    selection: EditorSelection.range(destination.from, destination.to),
    scrollIntoView: true, userEvent: navigationEvent,
    effects: setHistory.of({
      ...history, [direction]: history[direction].slice(0, -1),
      [opposite]: [...history[opposite], view.state.selection.main],
    }),
  });
  view.focus();
  return true;
}
