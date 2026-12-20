import { acceptCompletion, autocompletion, closeCompletion, pickedCompletion, snippetCompletion } from '@codemirror/autocomplete';
import type { Completion, CompletionContext, CompletionResult } from '@codemirror/autocomplete';
import { nextDiagnostic } from '@codemirror/lint';
import { EditorSelection, EditorView, keymap, Prec, StateEffect, StateField, ViewPlugin } from '@uiw/react-codemirror';
import type { Text, ViewUpdate } from '@uiw/react-codemirror';
import { api, ApiError } from './api';
import type { EditorMode, EditorOperation, NavigationOperation } from './editorAssistance';
import {
  navigate, navigationEvent, navigationHistory, navigationMarks, readNavigation, readOutline,
  setNavigationMarks, traverseHistory,
} from './editorNavigation';
import type { OutlineReport } from './editorNavigation';
import { editorDiagnostics, readDiagnostics } from './editorDiagnostics';
import type { DiagnosticReport } from './editorDiagnostics';
import { editorHover } from './editorHover';
import { readCodeActions } from './editorQuickFix';
import { readPrepareRename, readRename } from './editorRefactoring';
import type { PrepareRename, RenameOutcome } from './editorRefactoring';
import { readJudgeFindings } from './editorJudge';
import type { JudgeReport } from './editorJudge';
import type { QuickFixReport } from './editorQuickFix';
import { dismissSignature, moveSignature, readSignatureHelp, setSignature, signatureAnchor, signatureState } from './editorSignatures';
import type { Language } from './types';

type Range = { from: number; to: number };
type Edit = Range & { insert: string; fields?: Range[] };
type SymbolInfo = { label: string; detail?: string; info?: string };
type Snapshot = { doc: Text; offset: number };
type Proposal = Snapshot & { label: string; main: Edit; changes: Edit[] };

export type Assistance =
  | { kind: 'status'; message: string; pending?: true }
  | { kind: 'locations'; operation: NavigationOperation; locations: Range[]; doc: Text }
  | { kind: 'review'; proposal: Proposal };

const unavailable = 'El análisis del editor no está disponible. Puedes volver a solicitarlo.';
const busy = 'El análisis del editor está ocupado. Vuelve a intentarlo.';
const sourceLimit = 64 * 1024;
const sourceTooLarge = 'El análisis admite hasta 64 KiB de código. Puedes seguir editando o usar los fragmentos básicos.';
const encoder = new TextEncoder();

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
  };
}

function analyzePayload(language: Language, code: string, offset: number,
  operation: EditorOperation | 'rename', signal: AbortSignal, name?: string) {
  return api<unknown>('/editor/analyze', {
    method: 'POST', data: name === undefined ? { language, code, offset, operation }
      : { language, code, offset, operation, name }, signal,
  });
}

async function navigationPayload(language: Language, code: string, offset: number,
  operation: NavigationOperation | 'documentSymbol' | 'prepareRename' | 'rename' | 'judge', signal: AbortSignal, name?: string) {
  for (const delay of [150, 300, 600, 900, 1200]) {
    signal.throwIfAborted();
    try {
      return await analyzePayload(language, code, offset, operation, signal, name);
    } catch (error) {
      if (!(error instanceof ApiError) || error.status !== 429 || signal.aborted) throw error;
    }
    // Aborting a client request may leave the editor's server-side turn busy.
    await new Promise<void>(resolve => {
      const resume = () => {
        window.clearTimeout(timer);
        signal.removeEventListener('abort', resume);
        resolve();
      };
      const timer = window.setTimeout(resume, delay);
      signal.addEventListener('abort', resume, { once: true });
    });
  }
  signal.throwIfAborted();
  return analyzePayload(language, code, offset, operation, signal, name);
}

async function analyze(language: Language, code: string, offset: number, operation: EditorOperation, signal: AbortSignal) {
  const payload = await analyzePayload(language, code, offset, operation, signal);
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
  show: (result?: Assistance) => void, report: (result: DiagnosticReport) => void, openProblems: () => void,
  quickfixReport: (result: QuickFixReport) => void, openQuickFixes: () => void,
  outlineReport: (result: OutlineReport) => void, openNavigationMenu: () => void,
  openRename: (prepared: { doc: Text; offset: number; preparation: PrepareRename }) => void,
  judgeReport: (result: JudgeReport) => void, openJudge: () => void) {
  const enabled = mode !== 'off';
  const semantic = mode === 'standard' || mode === 'full';
  let suspendedUntil = 0;
  let pendingCompletions = 0;
  let completionRequest: Promise<unknown> | undefined;
  const deferAutomatic = (error: unknown) => {
    // Dar margen al servicio tras un fallo; las consultas explícitas siguen disponibles.
    suspendedUntil = Date.now() + (error instanceof ApiError && error.status === 503 ? 10_000 : 5_000);
  };

  const requests = ViewPlugin.fromClass(class {
    private interactive?: AbortController;
    navigationRunning?: Promise<unknown>;
    private outline?: Extract<OutlineReport, { kind: 'ready' }>;
    private queryingOutline = false;
    private signatureTimer?: number;
    private signatureController?: AbortController;
    signatureRunning?: Promise<void>;
    private signatureVersion = 0;
    private dismissedOpen?: number;
    private manualOpen?: number;
    private quickFixController?: AbortController;
    quickFixRunning?: Promise<void>;
    private quickFixDoc?: Text;
    private judgeController?: AbortController;
    judgeRunning?: Promise<void>;
    private judgeDoc?: Text;

    constructor(readonly view: EditorView) {}

    update(update: ViewUpdate) {
      if (update.docChanged) {
        this.outline = undefined;
        outlineReport({ kind: 'idle' });
      }
      if (update.docChanged && this.quickFixDoc) {
        this.quickFixDoc = undefined;
        this.cancelCodeActions();
      }
      if (update.docChanged && this.judgeDoc) {
        this.judgeDoc = undefined;
        this.cancelJudge();
      }
      if (update.docChanged || !update.startState.selection.eq(update.state.selection)) {
        if (update.docChanged || !this.queryingOutline) this.interactive?.abort();
        if (update.docChanged || !this.queryingOutline &&
            !update.transactions.some(transaction => transaction.isUserEvent(navigationEvent))) show();
        if (mode === 'full') {
          this.signatureVersion++;
          window.clearTimeout(this.signatureTimer);
          this.signatureTimer = undefined;
          const open = signatureAnchor(update.state);
          this.manualOpen = this.manualOpen !== undefined && update.changes.mapPos(this.manualOpen, 1) === open
            ? open : undefined;
          if (this.dismissedOpen !== undefined && update.changes.mapPos(this.dismissedOpen, 1) === open) {
            this.dismissedOpen = open;
          } else {
            this.dismissedOpen = undefined;
            if (open !== undefined && (automatic || this.manualOpen === open)) this.scheduleSignature(open, false);
          }
        }
      }
      if (update.transactions.some(transaction => transaction.effects.some(effect => effect.is(dismissSignature)))) {
        this.dismissedOpen = signatureAnchor(update.state);
        this.signatureVersion++;
        window.clearTimeout(this.signatureTimer);
        this.signatureTimer = undefined;
        show();
      }
    }

    destroy() {
      this.interactive?.abort();
      this.signatureController?.abort();
      this.quickFixController?.abort();
      this.judgeController?.abort();
      window.clearTimeout(this.signatureTimer);
    }

    busyForDiagnostics(): boolean {
      return !!(pendingCompletions || this.signatureRunning || this.signatureTimer || this.interactive
        || this.quickFixRunning || this.judgeRunning || hover.running(this.view));
    }

    async queryCodeActions() {
      if (this.view.state.readOnly || !semantic) return;
      openQuickFixes();
      if (this.quickFixRunning) return;
      const { doc } = this.view.state;
      const code = doc.toString();
      if (exceedsSourceLimit(code)) {
        quickfixReport({ kind: 'unavailable', message: sourceTooLarge });
        return;
      }
      const controller = new AbortController();
      this.quickFixController = controller;
      this.quickFixDoc = doc;
      quickfixReport({ kind: 'pending' });
      const navigation = this.navigationRunning;
      this.quickFixRunning = (async () => {
        try {
          await hover.running(this.view);
          await diagnostics.running(this.view);
          await this.signatureRunning;
          await completionRequest?.catch(() => undefined);
          await navigation;
          if (controller.signal.aborted || this.view.state.doc !== doc) {
            if (this.quickFixController === controller) quickfixReport({ kind: 'idle' });
            return;
          }
          const payload = await analyzePayload(language, code, 0, 'codeaction', controller.signal);
          const actions = readCodeActions(payload, code);
          if (controller.signal.aborted || this.view.state.doc !== doc) {
            if (this.quickFixController === controller) quickfixReport({ kind: 'idle' });
            return;
          }
          quickfixReport({ kind: 'ready', doc, actions });
        } catch (error) {
          if (controller.signal.aborted || this.view.state.doc !== doc) return;
          quickfixReport({ kind: 'unavailable', message: error instanceof ApiError && error.status === 429
            ? 'El analizador está ocupado. Vuelve a consultar.'
            : 'No se pudieron buscar correcciones para esta versión.' });
        } finally {
          if (this.quickFixController === controller) {
            this.quickFixController = undefined;
            this.quickFixRunning = undefined;
          }
        }
      })();
      await this.quickFixRunning;
    }

    cancelCodeActions() {
      this.quickFixController?.abort();
      quickfixReport({ kind: 'idle' });
    }

    async queryJudge() {
      if (this.view.state.readOnly || !semantic) return;
      openJudge();
      if (this.judgeRunning) return;
      const { doc } = this.view.state;
      const code = doc.toString();
      if (exceedsSourceLimit(code)) {
        judgeReport({ kind: 'unavailable', message: sourceTooLarge });
        return;
      }
      const controller = new AbortController();
      this.judgeController = controller;
      this.judgeDoc = doc;
      judgeReport({ kind: 'pending' });
      const navigation = this.navigationRunning;
      this.judgeRunning = (async () => {
        try {
          await hover.running(this.view);
          await diagnostics.running(this.view);
          await this.signatureRunning;
          await completionRequest?.catch(() => undefined);
          await navigation;
          await this.quickFixRunning;
          if (controller.signal.aborted || this.view.state.doc !== doc) {
            if (this.judgeController === controller) judgeReport({ kind: 'idle' });
            return;
          }
          const payload = await navigationPayload(language, code, 0, 'judge', controller.signal);
          if (controller.signal.aborted || this.view.state.doc !== doc) return;
          const findings = readJudgeFindings(payload, code);
          judgeReport(findings === undefined
            ? { kind: 'unavailable', message: 'No se pudieron comprobar las restricciones del juez.' }
            : { kind: 'ready', doc, findings });
        } catch (error) {
          if (controller.signal.aborted || this.view.state.doc !== doc) return;
          judgeReport({ kind: 'unavailable', message: error instanceof ApiError && error.status === 429
            ? 'El analizador está ocupado. Vuelve a consultar.'
            : 'No se pudieron comprobar las restricciones del juez.' });
        } finally {
          if (this.judgeController === controller) {
            this.judgeController = undefined;
            this.judgeRunning = undefined;
          }
        }
      })();
      await this.judgeRunning;
    }

    cancelJudge() {
      this.judgeController?.abort();
      judgeReport({ kind: 'idle' });
    }

    async query(operation: Exclude<EditorOperation, 'completion'>, jump: boolean = false) {
      if (this.view.state.readOnly || !semantic ||
          (mode !== 'full' && operation !== 'diagnostics' && operation !== 'codeaction')) return;
      if (operation === 'diagnostics') {
        openProblems();
        diagnostics.start(this.view);
        return;
      }
      if (operation === 'codeaction') {
        await this.queryCodeActions();
        return;
      }
      if (operation === 'judge') {
        await this.queryJudge();
        return;
      }
      if (operation === 'hover') {
        closeCompletion(this.view);
        hover.activate(this.view);
        return;
      }
      if (operation === 'signature') {
        hover.close(this.view);
        closeCompletion(this.view);
        this.interactive?.abort();
        this.signatureVersion++;
        this.dismissedOpen = undefined;
        const open = signatureAnchor(this.view.state);
        this.manualOpen = open;
        if (open === undefined) {
          show({ kind: 'status', message: 'Coloca el cursor dentro de una llamada.' });
        } else {
          show({ kind: 'status', message: 'Consultando el análisis del editor…', pending: true });
          this.scheduleSignature(open, true, 0);
        }
        return;
      }
      if (operation === 'prepareRename') {
        await this.queryPrepareRename();
        return;
      }
      await this.queryNavigation(operation, jump);
    }

    private async queryPrepareRename() {
      const { doc, selection } = this.view.state;
      const snapshot = { doc, offset: selection.main.head };
      const code = doc.toString();
      if (exceedsSourceLimit(code)) {
        show({ kind: 'status', message: sourceTooLarge });
        return;
      }
      const controller = new AbortController();
      closeCompletion(this.view);
      this.interactive?.abort();
      const previous = this.navigationRunning;
      const fixes = this.quickFixRunning;
      const completion = completionRequest;
      this.interactive = controller;
      show({ kind: 'status', message: 'Preparando el renombrado…', pending: true });
      this.navigationRunning = (async () => {
        try {
          await previous;
          await fixes;
          await completion?.catch(() => undefined);
          await this.signatureRunning;
          await hover.running(this.view);
          await diagnostics.running(this.view);
          if (controller.signal.aborted) return;
          const payload = await navigationPayload(language, code, snapshot.offset, 'prepareRename', controller.signal);
          if (controller.signal.aborted || this.view.state.doc !== doc || !matches(this.view, snapshot)) return;
          suspendedUntil = 0;
          const preparation = readPrepareRename(payload, code);
          if (!preparation) {
            show({ kind: 'status', message: 'No se encontró un símbolo renombrable en el cursor.' });
          } else if (!preparation.editable) {
            show({ kind: 'status', message: preparation.reason ?? 'Este símbolo no admite renombrado seguro.' });
          } else {
            show();
            openRename({ doc, offset: snapshot.offset, preparation });
          }
        } catch (error) {
          if (controller.signal.aborted || this.view.state.doc !== doc) return;
          show({ kind: 'status', message: error instanceof ApiError && error.status === 429 ? busy : unavailable });
        } finally {
          if (this.interactive === controller) {
            this.interactive = undefined;
            this.navigationRunning = undefined;
          }
        }
      })();
      await this.navigationRunning;
    }

    async queryRename(doc: Text, offset: number, name: string): Promise<RenameOutcome> {
      if (this.view.state.doc !== doc) return { kind: 'stale' };
      const code = doc.toString();
      if (exceedsSourceLimit(code)) return { kind: 'rejected', reason: sourceTooLarge };
      const controller = new AbortController();
      const previous = this.navigationRunning;
      const fixes = this.quickFixRunning;
      const completion = completionRequest;
      this.interactive?.abort();
      this.interactive = controller;
      this.navigationRunning = (async () => {
        try {
          await previous;
          await fixes;
          await completion?.catch(() => undefined);
          await this.signatureRunning;
          await hover.running(this.view);
          await diagnostics.running(this.view);
          if (controller.signal.aborted || this.view.state.doc !== doc) return { kind: 'stale' } as RenameOutcome;
          const payload = await navigationPayload(language, code, offset, 'rename', controller.signal, name);
          if (controller.signal.aborted || this.view.state.doc !== doc) return { kind: 'stale' } as RenameOutcome;
          return readRename(payload, code, name);
        } catch (error) {
          if (controller.signal.aborted || this.view.state.doc !== doc) return { kind: 'stale' } as RenameOutcome;
          return error instanceof ApiError && error.status === 429
            ? { kind: 'rejected', reason: busy } : { kind: 'unavailable' };
        } finally {
          if (this.interactive === controller) {
            this.interactive = undefined;
            this.navigationRunning = undefined;
          }
        }
      })();
      return this.navigationRunning as Promise<RenameOutcome>;
    }

    cancelRename() {
      this.interactive?.abort();
    }

    private async queryNavigation(operation: NavigationOperation | 'documentSymbol', jump: boolean) {
      const { doc, selection } = this.view.state;
      const snapshot = { doc, offset: selection.main.head };
      const code = doc.toString();
      const outline = operation === 'documentSymbol';
      if (outline && this.outline?.doc === doc) {
        outlineReport(this.outline);
        return;
      }
      if (exceedsSourceLimit(code)) {
        if (outline) outlineReport({ kind: 'unavailable' });
        else show({ kind: 'status', message: sourceTooLarge });
        return;
      }
      const controller = new AbortController();
      closeCompletion(this.view);
      this.interactive?.abort();
      const previous = this.navigationRunning;
      const fixes = this.quickFixRunning;
      const completion = completionRequest;
      this.interactive = controller;
      if (this.queryingOutline && !outline) outlineReport({ kind: 'idle' });
      this.queryingOutline = outline;
      if (outline) outlineReport({ kind: 'pending' });
      else show({ kind: 'status', message: 'Consultando el análisis del editor…', pending: true });
      this.navigationRunning = (async () => {
        try {
          await previous;
          await fixes;
          await completion?.catch(() => undefined);
          await this.signatureRunning;
          await hover.running(this.view);
          await diagnostics.running(this.view);
          if (controller.signal.aborted) return;
          const payload = await navigationPayload(language, code, outline ? 0 : snapshot.offset, operation, controller.signal);
          if (controller.signal.aborted || this.view.state.doc !== doc || !outline && !matches(this.view, snapshot)) return;
          suspendedUntil = 0;
          if (outline) {
            this.outline = { kind: 'ready', doc, symbols: readOutline(payload, code) };
            outlineReport(this.outline);
          } else {
            const locations = readNavigation(payload, code);
            if (operation === 'references' || operation === 'documentHighlight') {
              this.view.dispatch({ effects: setNavigationMarks.of(locations) });
            }
            if (jump && locations.length === 1) {
              navigate(this.view, doc, locations[0]);
              show();
            } else {
              show({ kind: 'locations', operation, locations, doc });
            }
          }
        } catch (error) {
          if (controller.signal.aborted) return;
          deferAutomatic(error);
          if (outline) outlineReport({ kind: 'unavailable' });
          else show({ kind: 'status', message: error instanceof ApiError && error.status === 429 ? busy : unavailable });
        } finally {
          if (this.interactive === controller) {
            this.interactive = undefined;
            this.navigationRunning = undefined;
            this.queryingOutline = false;
          }
        }
      })();
      await this.navigationRunning;
    }

    private scheduleSignature(open: number, explicit: boolean, delay = 180, retries = 0) {
      window.clearTimeout(this.signatureTimer);
      this.signatureTimer = window.setTimeout(() => {
        this.signatureTimer = undefined;
        if ((!explicit && (!this.view.hasFocus || Date.now() < suspendedUntil)) ||
            signatureAnchor(this.view.state) !== open || this.dismissedOpen === open) return;
        if (this.signatureRunning || pendingCompletions || this.interactive || this.quickFixRunning
            || diagnostics.running(this.view) || hover.running(this.view)) {
          this.scheduleSignature(open, explicit, 120, retries);
          return;
        }
        this.signatureRunning = this.requestSignature(open, explicit, retries).finally(() => {
          this.signatureRunning = undefined;
        });
      }, delay);
    }

    private async requestSignature(open: number, explicit: boolean, retries: number) {
      const { doc, selection } = this.view.state;
      const snapshot = { doc, offset: selection.main.head };
      const code = doc.toString();
      if (exceedsSourceLimit(code)) {
        if (explicit) show({ kind: 'status', message: sourceTooLarge });
        return;
      }
      const version = this.signatureVersion;
      const controller = new AbortController();
      this.signatureController = controller;
      const current = () => !controller.signal.aborted && version === this.signatureVersion && matches(this.view, snapshot);
      try {
        const payload = await analyzePayload(language, code, snapshot.offset, 'signature', controller.signal);
        if (!current()) return;
        const help = readSignatureHelp(payload);
        const previous = this.view.state.field(signatureState);
        const previousLabel = previous?.help.signatures[previous.selected].label;
        const chosen = previous && previous.selected !== previous.help.activeSignature
          ? help.signatures.findIndex(signature => signature.label === previousLabel) : -1;
        this.view.dispatch({ effects: setSignature.of(help.activeSignature === undefined ? undefined : {
          open, help, selected: chosen === -1 ? help.activeSignature : chosen,
        }) });
        if (explicit) show(help.signatures.length ? undefined :
          { kind: 'status', message: 'No hay firmas disponibles en esta llamada.' });
      } catch (error) {
        if (!current()) return;
        if (error instanceof ApiError && error.status === 429 && retries < 5) {
          this.scheduleSignature(open, explicit, 200 * (retries + 1), retries + 1);
        } else {
          if (!(error instanceof ApiError && error.status === 429)) deferAutomatic(error);
          if (explicit) show({ kind: 'status', message: error instanceof ApiError && error.status === 429 ? busy : unavailable });
        }
      } finally {
        this.signatureController = undefined;
      }
    }

    closeSignature() {
      const visible = this.view.state.field(signatureState, false);
      const open = visible?.open ?? signatureAnchor(this.view.state);
      if (open === undefined || this.dismissedOpen === open ||
          (!visible && !this.signatureRunning && this.signatureTimer === undefined)) return false;
      this.view.dispatch({ effects: dismissSignature.of(undefined) });
      return true;
    }

    busyForHover(): boolean {
      return !!(pendingCompletions || this.interactive || diagnostics.running(this.view) || this.signatureRunning
        || this.signatureTimer || this.quickFixRunning);
    }

    dismiss() {
      this.interactive?.abort();
      if (this.queryingOutline) outlineReport({ kind: 'idle' });
      show();
    }
  });

  const hover = editorHover(automatic, view => view.plugin(requests)?.busyForHover() ?? false,
    (code, offset, signal) => {
      if (exceedsSourceLimit(code)) return Promise.reject(new Error(sourceTooLarge));
      return analyzePayload(language, code, offset, 'hover', signal);
    },
    (message, pending) => show(message ? { kind: 'status', message, pending } : undefined));

  const diagnostics = editorDiagnostics(automatic, view => view.plugin(requests)?.busyForDiagnostics() ?? false,
    async (code, signal) => {
      if (exceedsSourceLimit(code)) throw new RangeError(sourceTooLarge);
      return readDiagnostics(await analyzePayload(language, code, 0, 'diagnostics', signal), code);
    }, report);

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
      await view.plugin(requests)?.signatureRunning;
      await hover.running(view);
      await diagnostics.running(view);
      await view.plugin(requests)?.quickFixRunning;
      await view.plugin(requests)?.navigationRunning;
      if (context.aborted || controller.signal.aborted || !matches(view, snapshot)) return null;
      const request = analyze(language, code, pos, 'completion', controller.signal);
      completionRequest = request;
      const items = await request.finally(() => {
        if (completionRequest === request) completionRequest = undefined;
      });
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
      ...(mode === 'full' ? [
        signatureState,
        navigationHistory,
        navigationMarks,
        ...hover.extensions,
        EditorView.domEventHandlers({
          mousedown(event, view) {
            if (event.button !== 0 || !(event.ctrlKey || event.metaKey) || view.state.readOnly) return false;
            const position = view.posAtCoords({ x: event.clientX, y: event.clientY });
            if (position === null) return false;
            view.dispatch({ selection: EditorSelection.cursor(position) });
            void view.plugin(requests)?.query('definition', true);
            return true;
          },
          contextmenu(event, view) {
            if (view.state.readOnly || event.shiftKey) return false;
            const position = view.posAtCoords({ x: event.clientX, y: event.clientY });
            if (position !== null) view.dispatch({ selection: EditorSelection.cursor(position) });
            openNavigationMenu();
            return true;
          },
        }),
        Prec.high(keymap.of([
          { key: 'F2', run(view) { void view.plugin(requests)?.query('prepareRename'); return true; } },
          { key: 'F12', run(view) { void view.plugin(requests)?.query('definition', true); return true; } },
          { key: 'Shift-F12', run(view) { void view.plugin(requests)?.query('references'); return true; } },
          { key: 'Shift-F10', run() { openNavigationMenu(); return true; } },
          { key: 'Alt-ArrowLeft', run: view => traverseHistory(view, 'back') },
          { key: 'Alt-ArrowRight', run: view => traverseHistory(view, 'forward') },
        ])),
        // Autocomplete also binds Escape at the highest precedence, even
        // while a request is pending and no dropdown has appeared yet.
        Prec.highest(keymap.of([{ key: 'Escape', run(view) {
          if (!hover.close(view) && !view.plugin(requests)?.closeSignature()) return false;
          closeCompletion(view);
          return true;
        } }])),
      ] : []),
      autocompletion({
        override: [complete], activateOnTyping: automatic, activateOnTypingDelay: 300,
        interactionDelay: automatic ? 75 : 0, maxRenderedOptions: 20,
      }),
      Prec.high(keymap.of([
        { key: 'Tab', run: view => movePlaceholder(view, 1) || acceptCompletion(view) },
        { key: 'Shift-Tab', run: view => movePlaceholder(view, -1) },
        { key: 'Alt-PageUp', run: view => moveSignature(view, -1) },
        { key: 'Alt-PageDown', run: view => moveSignature(view, 1) },
        { key: 'Alt-Shift-h', run(view) {
          if (mode !== 'full' || view.state.readOnly) return false;
          void view.plugin(requests)?.query('hover');
          return true;
        } },
        { key: 'Ctrl-Shift-Space', run(view) {
          if (mode !== 'full' || view.state.readOnly) return false;
          void view.plugin(requests)?.query('signature');
          return true;
        } },
      ])),
      ...(semantic ? [
        ...diagnostics.extensions,
        Prec.high(keymap.of([{ key: 'Alt-Shift-d', run(view) {
          if (view.state.readOnly) return false;
          void view.plugin(requests)?.query('diagnostics');
          return true;
        } }, { key: 'Mod-.', run(view) {
          if (view.state.readOnly) return false;
          void view.plugin(requests)?.query('codeaction');
          return true;
        } }, { key: 'F8', run: nextDiagnostic }])),
      ] : []),
    ] : [],
    query: (view: EditorView, operation: Exclude<EditorOperation, 'completion'>, jump?: boolean) =>
      view.plugin(requests)?.query(operation, jump),
    rename: (view: EditorView, doc: Text, offset: number, name: string) =>
      view.plugin(requests)?.queryRename(doc, offset, name) ?? Promise.resolve({ kind: 'unavailable' } as RenameOutcome),
    cancelRename: (view: EditorView) => view.plugin(requests)?.cancelRename(),
    cancelDiagnostics: (view: EditorView) => diagnostics.cancel(view),
    cancelQuickFixes: (view: EditorView) => view.plugin(requests)?.cancelCodeActions(),
    cancelJudge: (view: EditorView) => view.plugin(requests)?.cancelJudge(),
    dismiss: (view: EditorView) => {
      hover.close(view);
      view.plugin(requests)?.closeSignature();
      view.plugin(requests)?.dismiss();
    },
  };
}
