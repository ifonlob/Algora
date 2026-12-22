import { EditorSelection } from '@uiw/react-codemirror';
import { isolateHistory } from '@codemirror/commands';
import type { EditorView, Text } from '@uiw/react-codemirror';
import { diagnosticNames, diagnosticSource } from './editorDiagnostics';
import type { EditorDiagnostic } from './editorDiagnostics';

type Range = { from: number; to: number };
export type QuickFixEdit = Range & { insert: string; expected: string };
export type CodeAction = {
  title: string;
  preferred: boolean;
  diagnostic: EditorDiagnostic;
  edits: QuickFixEdit[];
};
export type QuickFixReport =
  | { kind: 'idle' | 'pending' }
  | { kind: 'unavailable'; message: string }
  | { kind: 'ready'; doc: Text; actions: CodeAction[] };

function boundary(code: string, value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0 && value <= code.length &&
    !(/[\uD800-\uDBFF]/.test(code.charAt(value - 1)) && /[\uDC00-\uDFFF]/.test(code.charAt(value)));
}

function record(value: unknown): Record<string, unknown> | undefined {
  return value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : undefined;
}

function readRange(entry: Record<string, unknown>, code: string): Range | undefined {
  const { from, to } = entry;
  return boundary(code, from) && boundary(code, to) && from <= to ? { from, to } : undefined;
}

function readDiagnostic(value: unknown, code: string): EditorDiagnostic | undefined {
  const item = record(value);
  if (!item) return undefined;
  const range = readRange(item, code);
  const { message, severity, source, code: identifier, context } = item;
  if (!range || typeof message !== 'string' || !message.trim() || message.length > 2400 ||
      (severity !== 'error' && severity !== 'warning' && severity !== 'info' && severity !== 'hint') ||
      (source !== 'javac' && source !== 'clangd')) return undefined;
  return {
    ...range, message, severity, source,
    code: typeof identifier === 'string' && identifier.length <= 160 ? identifier : null,
    context: context === 'incomplete' ? 'incomplete' : undefined,
    related: Array.isArray(item.related) ? item.related.slice(0, 8).flatMap(noteValue => {
      const note = record(noteValue);
      if (typeof note?.message !== 'string' || !note.message.trim() || note.message.length > 1200) return [];
      return [{ message: note.message, range: readRange(note, code) }];
    }) : [],
  };
}

export function readCodeActions(payload: unknown, code: string): CodeAction[] {
  if (!Array.isArray(payload) || payload.length > 80) throw new Error('Respuesta de correcciones inválida');
  const actions: CodeAction[] = [];
  const seen = new Set<string>();
  for (const raw of payload) {
    const item = record(raw);
    const title = item?.title;
    const diagnostic = item ? readDiagnostic(item.diagnostic, code) : undefined;
    if (!item || typeof title !== 'string' || !title.trim() || title.length > 200 || !diagnostic ||
        !Array.isArray(item.edits) || item.edits.length === 0 || item.edits.length > 8) continue;
    const edits: QuickFixEdit[] = [];
    let valid = true;
    for (const rawEdit of item.edits) {
      const entry = record(rawEdit);
      const range = entry ? readRange(entry, code) : undefined;
      const insert = entry?.insert;
      if (!range || typeof insert !== 'string' || insert.length > 512 ||
          /\r(?!\n)|\0|[\uD800-\uDFFF]/u.test(insert)) { valid = false; break; }
      edits.push({ ...range, insert: insert.replaceAll('\r\n', '\n'), expected: code.slice(range.from, range.to) });
    }
    if (!valid) continue;
    edits.sort((a, b) => a.from - b.from);
    if (edits.some((edit, index) => index > 0 && (edit.from < edits[index - 1].to || edit.from === edits[index - 1].from))) continue;
    const key = JSON.stringify([title, edits.map(edit => [edit.from, edit.to, edit.insert])]);
    if (seen.has(key)) continue;
    seen.add(key);
    actions.push({ title, preferred: item.preferred === true, diagnostic, edits });
  }
  return actions;
}

export function describeAction(action: CodeAction) {
  return `${action.title}. ${diagnosticNames[action.diagnostic.severity]}: ${action.diagnostic.message}. ${diagnosticSource(action.diagnostic)}`;
}

/**
 * Aplica la acción solo sobre la instantánea exacta para la que se propuso:
 * si el documento cambió o un rango ya no contiene el texto esperado, se
 * rechaza sin tocar el editor. La transacción es única y deshacible.
 */
export function applyCodeAction(view: EditorView, doc: Text, action: CodeAction): boolean {
  const { state } = view;
  if (state.readOnly || state.doc !== doc) return false;
  for (const edit of action.edits) {
    if (edit.from < 0 || edit.to < edit.from || edit.to > state.doc.length ||
        state.doc.sliceString(edit.from, edit.to) !== edit.expected) return false;
  }
  const first = action.edits[0];
  const changes = state.changes(action.edits.map(edit => ({ from: edit.from, to: edit.to, insert: edit.insert })));
  view.dispatch({
    changes,
    selection: EditorSelection.cursor(changes.mapPos(first.to, 1)),
    annotations: isolateHistory.of('full'),
    scrollIntoView: true,
    userEvent: 'input.quickfix',
  });
  view.focus();
  return true;
}
