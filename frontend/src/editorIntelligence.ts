import { acceptCompletion, autocompletion, closeCompletion, pickedCompletion, snippetCompletion } from '@codemirror/autocomplete';
import type { Completion, CompletionContext, CompletionResult } from '@codemirror/autocomplete';
import { linter, setDiagnostics } from '@codemirror/lint';
import type { Diagnostic } from '@codemirror/lint';
import { EditorSelection, EditorState, EditorView, keymap, Prec, StateEffect, StateField, ViewPlugin } from '@uiw/react-codemirror';
import type { Text, ViewUpdate } from '@uiw/react-codemirror';
import { api, ApiError } from './api';
import type { EditorMode, EditorOperation } from './editorAssistance';
import type { Language } from './types';

type Range = { from: number; to: number };
type Edit = Range & { insert: string; fields?: Range[] };
type SymbolInfo = { label: string; detail?: string; info?: string; activeParameter?: number };
type Snapshot = { doc: Text; offset: number };
type Proposal = Snapshot & { label: string; main: Edit; changes: Edit[] };

export type Assistance =
  | { kind: 'status'; message: string; pending?: true }
  | { kind: 'diagnostics'; diagnostics: Diagnostic[] }
  | { kind: 'documentation'; operation: 'hover' | 'signature'; entries: SymbolInfo[] }
  | { kind: 'locations'; operation: 'definition' | 'references'; locations: Range[] }
  | { kind: 'review'; proposal: Proposal };

const unavailable = 'El análisis del editor no está disponible. Puedes volver a solicitarlo.';
const busy = 'El análisis del editor está ocupado. Vuelve a intentarlo.';
const sourceLimit = 64 * 1024;
const sourceTooLarge = 'El análisis admite hasta 64 KiB de código. Puedes seguir editando o usar los fragmentos básicos.';
const encoder = new TextEncoder();
const navigationEvent = 'select.editor-assistance';

const snippets = {
  JAVA: snippetCompletion('System.out.println(${valor});', { label: 'println', detail: 'Imprimir una línea', type: 'text' }),
  C: snippetCompletion('printf("%d\\n", ${valor});', { label: 'printf', detail: 'Imprimir un entero', type: 'text' }),
  CPP: snippetCompletion('std::cout << ${valor} << \'\\n\';', { label: 'cout', detail: 'Imprimir una línea', type: 'text' }),
};
const loop = snippetCompletion('for (${inicio}; ${condición}; ${paso}) {\n\t${}\n}', {
  label: 'for', detail: 'Bucle', type: 'keyword',
});

function record(value: unknown): Record<string, unknown> | undefined {
  if (value && typeof value === 'object' && !Array.isArray(value)) return value as Record<string, unknown>;
}

function offsetAt(value: unknown, code: string): value is number {
  if (typeof value !== 'number' || !Number.isInteger(value) || value < 0 || value > code.length) return false;
  // No separar las dos unidades UTF-16 de un mismo carácter.
  return !(/[\uD800-\uDBFF]/.test(code.charAt(value - 1)) && /[\uDC00-\uDFFF]/.test(code.charAt(value)));
}

function rangeOf(item: Record<string, unknown>, code: string): Range | undefined {
  const { from, to } = item;
  if (offsetAt(from, code) && offsetAt(to, code) && from <= to) return { from, to };
}

function editOf(item: Record<string, unknown>, code: string): Edit | undefined {
  const range = rangeOf(item, code);
  if (range && typeof item.insert === 'string' && item.insert.length <= 20_000) {
    return { ...range, insert: item.insert.replace(/\r\n?/g, '\n') };
  }
}

type Placeholders = { ranges: Range[]; active: number };
const setPlaceholders = StateEffect.define<Placeholders | null>();
const placeholderState = StateField.define<Placeholders | null>({
  create: () => null,
  update(value, transaction) {
    for (const effect of transaction.effects) {
      if (effect.is(setPlaceholders)) return effect.value;
    }
    if (!value) return value;
    const ranges = value.ranges.map(range => ({
      from: transaction.changes.mapPos(range.from, -1),
      to: transaction.changes.mapPos(range.to, 1),
    }));
    const current = ranges[value.active];
    const selection = transaction.selection;
    if (!current) return null;
    if (selection) {
      const main = selection.ranges[selection.mainIndex];
      if (main.from <= current.to && main.to >= current.from) {
        ranges[value.active] = { from: Math.min(current.from, main.from), to: Math.max(current.to, main.to) };
      } else if (selection.ranges.some(range => range.from < current.from || range.to > current.to)) return null;
    }
    return { ranges, active: value.active };
  },
});
function movePlaceholder(view: EditorView, direction: 1 | -1): boolean {
  const active = view.state.field(placeholderState, false);
  if (!active) return false;
  const next = active.active + direction;
  if (next < 0 || next >= active.ranges.length) {
    view.dispatch({ effects: setPlaceholders.of(null) });
    return false;
  }
  const range = active.ranges[next];
  view.dispatch({
    selection: EditorSelection.range(range.from, range.to),
    effects: setPlaceholders.of({ ranges: active.ranges, active: next }),
    scrollIntoView: true,
  });
  view.focus();
  return true;
}

function callTemplate(main: Edit, code: string, value: unknown) {
  if (!Array.isArray(value) || value.length > 12 || !/^[\p{L}\p{N}_$]+$/u.test(main.insert)
      || !value.every(name => typeof name === 'string' && /^[a-zA-Z_$][a-zA-Z_0-9$]{0,63}$/.test(name))) return;
  let following = main.to;
  for (;;) {
    while (following < code.length && /\s/.test(code.charAt(following))) following++;
    if (code.startsWith('/*', following)) {
      const end = code.indexOf('*/', following + 2);
      if (end < 0) return;
      following = end + 2;
    } else if (code.startsWith('//', following)) {
      const end = code.indexOf('\n', following);
      if (end < 0) return;
      following = end + 1;
    } else break;
  }
  if ('(<['.includes(code.charAt(following)) && following < code.length) return;
  const fields: Range[] = [];
  let offset = main.insert.length + 1;
  const parts = value.map(name => {
    const text = name as string;
    fields.push({ from: offset, to: offset + text.length });
    offset += text.length + 2;
    return text;
  });
  main.insert = `${main.insert}(${parts.join(', ')})`;
  main.fields = fields;
}

function completionEdits(item: Record<string, unknown>, code: string) {
  const main = editOf(item, code);
  if (!main) return;
  const changes = [main];
  if (item.additional != null) {
    if (!Array.isArray(item.additional) || item.additional.length > 30) return;
    for (const raw of item.additional) {
      const additional = record(raw);
      const edit = additional && editOf(additional, code);
      if (!edit) return;
      changes.push(edit);
    }
  }
  changes.sort((a, b) => a.from - b.from || a.to - b.to);
  const overlaps = changes.some((edit, index) => {
    const previous = changes[index - 1];
    return previous && (previous.to > edit.from || previous.from === edit.from);
  });
  if (!overlaps) return { main, changes };
}

function symbolInfo(item: Record<string, unknown>): SymbolInfo | undefined {
  if (typeof item.label !== 'string' || !item.label) return;
  return {
    label: item.label,
    detail: typeof item.detail === 'string' ? item.detail : undefined,
    info: typeof item.info === 'string' ? item.info : undefined,
    activeParameter: typeof item.activeParameter === 'number' && Number.isSafeInteger(item.activeParameter) &&
      item.activeParameter >= 0 ? item.activeParameter : undefined,
  };
}

function diagnosticOf(item: Record<string, unknown>, code: string): Diagnostic | undefined {
  const range = rangeOf(item, code);
  const { message, severity } = item;
  if (range && typeof message === 'string' && (severity === 'error' || severity === 'warning' ||
    severity === 'info' || severity === 'hint')) return { ...range, message, severity };
}

async function analyze(language: Language, code: string, offset: number, operation: EditorOperation, signal: AbortSignal) {
  const payload = await api<unknown>('/editor/analyze', { method: 'POST', data: { language, code, offset, operation }, signal });
  if (!Array.isArray(payload)) throw new Error('Respuesta de análisis inválida');
  return payload.slice(0, 200).flatMap(value => {
    const item = record(value);
    return item ? [item] : [];
  });
}

function exceedsSourceLimit(code: string) {
  return code.length > sourceLimit || encoder.encode(code).length > sourceLimit;
}

/** Dentro de un comentario o una cadena no deben ofrecerse ni fragmentos. */
export function insideTextLiteral(code: string, offset: number): boolean {
  let state: 'code' | 'line' | 'block' | 'string' | 'char' = 'code';
  for (let i = 0; i < offset; i++) {
    const ch = code.charAt(i), next = code.charAt(i + 1);
    if (state === 'code') {
      if (ch === '/' && next === '/') { state = 'line'; i++; }
      else if (ch === '/' && next === '*') { state = 'block'; i++; }
      else if (ch === '"') state = 'string';
      else if (ch === "'") state = 'char';
    } else if (state === 'line') { if (ch === '\n') state = 'code'; }
    else if (state === 'block') { if (ch === '*' && next === '/') { state = 'code'; i++; } }
    else if (ch === '\\') i++;
    else if ((state === 'string' && ch === '"') || (state === 'char' && ch === "'") || ch === '\n') state = 'code';
  }
  return state !== 'code';
}

function matches(view: EditorView, { doc, offset }: Snapshot) {
  const { state } = view;
  return state.doc === doc && state.selection.main.head === offset;
}

export function applyProposal(view: EditorView, proposal: Proposal, completion?: Completion) {
  const { state } = view;
  if (state.readOnly || !matches(view, proposal) || !state.selection.main.empty || state.selection.ranges.length !== 1) return false;
  const changes = state.changes(proposal.changes);
  const base = changes.mapPos(proposal.main.from, -1);
  const fields = proposal.main.fields?.map(field => ({ from: base + field.from, to: base + field.to }));
  view.dispatch({
    changes,
    selection: fields?.length
      ? EditorSelection.range(fields[0].from, fields[0].to)
      : { anchor: base + proposal.main.insert.length },
    annotations: completion && pickedCompletion.of(completion),
    effects: fields?.length ? setPlaceholders.of({ ranges: fields, active: 0 }) : undefined,
    scrollIntoView: true,
    userEvent: 'input.complete',
  });
  view.focus();
  return true;
}

export function jumpToRange(view: EditorView, range: Range) {
  view.dispatch({ selection: { anchor: range.from, head: range.to }, scrollIntoView: true, userEvent: navigationEvent });
  view.focus();
}

export function editorIntelligence(language: Language, mode: EditorMode, automatic: boolean, parameters: boolean,
  show: (result?: Assistance) => void) {
  const enabled = mode !== 'off';
  const semantic = mode === 'standard' || mode === 'full';
  let suspendedUntil = 0;
  let pendingCompletions = 0;
  const deferAutomatic = (error: unknown) => {
    // Dar margen al servicio tras un fallo; las consultas explícitas siguen disponibles.
    suspendedUntil = Date.now() + (error instanceof ApiError && error.status === 503 ? 10_000 : 5_000);
  };

  const requests = ViewPlugin.fromClass(class {
    private interactive?: AbortController;
    private diagnostics?: AbortController;
    private timer?: number;

    constructor(readonly view: EditorView) {}

    update(update: ViewUpdate) {
      if (update.docChanged || !update.startState.selection.eq(update.state.selection)) {
        this.interactive?.abort();
        if (update.docChanged || !update.transactions.some(transaction => transaction.isUserEvent(navigationEvent))) show();
      }
      if (update.docChanged) {
        this.diagnostics?.abort();
        this.scheduleDiagnostics();
      }
    }

    destroy() {
      this.interactive?.abort();
      this.diagnostics?.abort();
      window.clearTimeout(this.timer);
    }

    private scheduleDiagnostics() {
      window.clearTimeout(this.timer);
      if (!semantic || !automatic) return;
      this.timer = window.setTimeout(() => {
        if (pendingCompletions || (this.interactive && !this.interactive.signal.aborted)) {
          this.scheduleDiagnostics();
          return;
        }
        if (Date.now() >= suspendedUntil && this.view.state.doc.length) void this.query('diagnostics', false);
      }, 750);
    }

    async query(operation: Exclude<EditorOperation, 'completion'>, explicit = true) {
      if (this.view.state.readOnly || !semantic || (mode !== 'full' && operation !== 'diagnostics')) return;
      const { doc, selection } = this.view.state;
      const snapshot = { doc, offset: selection.main.head };
      const code = doc.toString();
      if (exceedsSourceLimit(code)) {
        if (explicit) show({ kind: 'status', message: sourceTooLarge });
        return;
      }
      const controller = new AbortController();
      if (explicit) {
        closeCompletion(this.view);
        this.interactive?.abort();
        this.interactive = controller;
        show({ kind: 'status', message: 'Consultando el análisis del editor…', pending: true });
      }
      if (operation === 'diagnostics') {
        window.clearTimeout(this.timer);
        this.diagnostics?.abort();
        this.diagnostics = controller;
      }
      try {
        const items = await analyze(language, code, explicit ? snapshot.offset : 0, operation, controller.signal);
        if (controller.signal.aborted || this.view.state.doc !== doc || (explicit && !matches(this.view, snapshot))) return;
        suspendedUntil = 0;
        if (operation === 'diagnostics') {
          const diagnostics = items.map(item => diagnosticOf(item, code)).filter(value => value !== undefined);
          this.view.dispatch(setDiagnostics(this.view.state, diagnostics));
          if (explicit) show({ kind: 'diagnostics', diagnostics });
        } else if (operation === 'hover' || operation === 'signature') {
          const entries = items.map(symbolInfo).filter(value => value !== undefined);
          show({ kind: 'documentation', operation, entries });
        } else {
          const locations = items.map(item => rangeOf(item, code)).filter(value => value !== undefined);
          show({ kind: 'locations', operation, locations });
        }
      } catch (error) {
        if (controller.signal.aborted) return;
        deferAutomatic(error);
        if (explicit) show({ kind: 'status', message: error instanceof ApiError && error.status === 429 ? busy : unavailable });
      } finally {
        if (this.interactive === controller) this.interactive = undefined;
      }
    }

    dismiss() {
      this.interactive?.abort();
      show();
    }
  });

  async function complete(context: CompletionContext): Promise<CompletionResult | null> {
    const { state, pos, explicit, view } = context;
    if (!view || state.readOnly || state.selection.ranges.length !== 1 || !state.selection.main.empty) return null;
    if (insideTextLiteral(state.doc.toString(), pos)) return null;
    const token = context.matchBefore(/[\p{L}\p{N}_$]+/u);
    const word = state.wordAt(pos);
    const from = token?.from ?? pos;
    const to = word?.to ?? pos;
    const memberAccess = /(?:\.|->|::)$/.test(state.sliceDoc(Math.max(0, pos - 2), pos));
    const fallback = explicit || token ? { from, to, options: [loop, snippets[language]] } : null;
    if (!semantic || (!explicit && (!automatic || (!token && !memberAccess) || Date.now() < suspendedUntil))) return fallback;
    view.plugin(requests)?.dismiss();
    const controller = new AbortController();
    context.addEventListener('abort', () => controller.abort(), { onDocChange: true });
    const snapshot = { doc: state.doc, offset: pos };
    const code = snapshot.doc.toString();
    if (exceedsSourceLimit(code)) {
      if (explicit) show({ kind: 'status', message: sourceTooLarge });
      return fallback;
    }
    pendingCompletions++;
    try {
      const items = await analyze(language, code, pos, 'completion', controller.signal);
      if (context.aborted || controller.signal.aborted || !matches(view, snapshot)) return null;
      suspendedUntil = 0;
      const options = items.flatMap((item): Completion[] => {
        const entry = symbolInfo(item);
        const edits = completionEdits(item, code);
        if (!entry || !edits) return [];
        const proposal = { ...snapshot, ...edits, label: entry.label };
        const simple = edits.changes.length === 1 && edits.main.from >= (word?.from ?? from) &&
          edits.main.to <= to && edits.main.from <= pos && edits.main.to >= pos && !edits.main.insert.includes('\n');
        if (simple && mode === 'full' && parameters && language === 'JAVA') {
          callTemplate(edits.main, code, item.parameters);
        }
        const detail = typeof item.origin === 'string' && item.origin
          ? [entry.detail, item.origin].filter(Boolean).join(' · ') : entry.detail;
        return [{
          label: entry.label, detail, type: typeof item.type === 'string' ? item.type : undefined,
          info: entry.info,
          apply(editor, completion) {
            if (!matches(editor, proposal) || editor.state.readOnly || !editor.state.selection.main.empty) return;
            if (simple) applyProposal(editor, proposal, completion);
            else {
              closeCompletion(editor);
              show({ kind: 'review', proposal });
            }
          },
        }];
      });
      return options.length ? { from, options, filter: false } : fallback;
    } catch (error) {
      if (context.aborted || controller.signal.aborted || !matches(view, snapshot)) return null;
      deferAutomatic(error);
      show({ kind: 'status', message: error instanceof ApiError && error.status === 429
        ? busy : 'Análisis no disponible. Puedes usar los fragmentos básicos y volver a intentarlo.' });
      return fallback;
    } finally {
      pendingCompletions--;
    }
  }

  return {
    extensions: enabled ? [
      placeholderState,
      requests,
      autocompletion({
        override: [complete], activateOnTyping: automatic, activateOnTypingDelay: 300,
        interactionDelay: automatic ? 75 : 0, maxRenderedOptions: 20,
      }),
      Prec.high(keymap.of([
        { key: 'Tab', run: view => movePlaceholder(view, 1) || acceptCompletion(view) },
        { key: 'Shift-Tab', run: view => movePlaceholder(view, -1) },
        { key: 'Ctrl-Shift-Space', run(view) {
          if (mode !== 'full' || view.state.readOnly) return false;
          void view.plugin(requests)?.query('signature');
          return true;
        } },
      ])),
      ...(semantic ? [
        linter(null),
        EditorState.transactionExtender.of(transaction => transaction.docChanged
          ? { effects: setDiagnostics(transaction.startState, []).effects } : null),
      ] : []),
    ] : [],
    query: (view: EditorView, operation: Exclude<EditorOperation, 'completion'>) => view.plugin(requests)?.query(operation),
    dismiss: (view: EditorView) => view.plugin(requests)?.dismiss(),
  };
}
