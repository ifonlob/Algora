import { lintGutter, linter, setDiagnostics, setDiagnosticsEffect } from '@codemirror/lint';
import type { Diagnostic } from '@codemirror/lint';
import { EditorState, Facet, ViewPlugin } from '@uiw/react-codemirror';
import type { EditorView, Text, Transaction, ViewUpdate } from '@uiw/react-codemirror';
import { ApiError } from './api';

type Range = { from: number; to: number };
type RelatedDiagnostic = { message: string; range?: Range };
export type EditorDiagnostic = Range & {
  severity: Diagnostic['severity'];
  message: string;
  source: 'javac' | 'clangd';
  code: string | null;
  context?: 'incomplete';
  related: RelatedDiagnostic[];
};
export type DiagnosticReport =
  | { kind: 'idle' | 'pending' }
  | { kind: 'unavailable'; message: string }
  | { kind: 'ready'; doc: Text; findings: EditorDiagnostic[] };

export const diagnosticNames = { error: 'Error', warning: 'Advertencia', info: 'Información', hint: 'Indicación' };
export function diagnosticSource(entry: EditorDiagnostic) {
  return [entry.source === 'javac' ? 'JavacTask' : 'clangd', entry.code].filter(Boolean).join(' · ');
}

function boundary(code: string, value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0 && value <= code.length &&
    !(/[\uD800-\uDBFF]/.test(code.charAt(value - 1)) && /[\uDC00-\uDFFF]/.test(code.charAt(value)));
}

function record(value: unknown): Record<string, unknown> | undefined {
  return value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : undefined;
}

function diagnosticRange(entry: Record<string, unknown>, code: string) {
  const { from, to } = entry;
  return boundary(code, from) && boundary(code, to) && from <= to ? { from, to } : undefined;
}

export function readDiagnostics(payload: unknown, code: string): EditorDiagnostic[] {
  if (!Array.isArray(payload) || payload.length > 80) throw new Error('Respuesta de diagnósticos inválida');
  const found: EditorDiagnostic[] = [];
  const seen = new Set<string>();
  for (const raw of payload) {
    const item = record(raw);
    if (!item) continue;
    const range = diagnosticRange(item, code);
    const { message, severity, source } = item;
    if (!range || typeof message !== 'string' || !message.trim() || message.length > 2400 ||
        (severity !== 'error' && severity !== 'warning' && severity !== 'info' && severity !== 'hint') ||
        (source !== 'javac' && source !== 'clangd')) continue;
    const id = typeof item.code === 'string' && item.code.length <= 160 ? item.code : null;
    const key = JSON.stringify([range.from, range.to, source, id, severity, message]);
    if (seen.has(key)) continue;
    seen.add(key);
    const related = Array.isArray(item.related) ? item.related.slice(0, 8).flatMap(value => {
      const note = record(value);
      if (typeof note?.message !== 'string' || !note.message.trim() || note.message.length > 1200) return [];
      return [{ message: note.message, range: diagnosticRange(note, code) }];
    }) : [];
    found.push({ ...range, message, severity, code: id, source, related,
      context: item.context === 'incomplete' ? 'incomplete' : undefined });
  }
  return found;
}

function lintDiagnostic(entry: EditorDiagnostic): Diagnostic {
  return {
    from: entry.from, to: entry.to, severity: entry.severity, source: diagnosticSource(entry),
    message: entry.message,
    renderMessage() {
      const body = document.createElement('div');
      body.className = 'cm-diagnostic-text';
      body.textContent = entry.message;
      if (entry.context) {
        const context = body.appendChild(document.createElement('small'));
        context.textContent = 'Código incompleto';
      }
      if (entry.related.length) {
        const notes = body.appendChild(document.createElement('ul'));
        for (const note of entry.related) notes.appendChild(document.createElement('li')).textContent = note.message;
      }
      return body;
    },
  };
}

const diagnosticContext = Facet.define<object, object | undefined>({ combine: values => values[0] });
const idle: DiagnosticReport = { kind: 'idle' };
const pending: DiagnosticReport = { kind: 'pending' };

export function editorDiagnostics(automatic: boolean, busy: (view: EditorView) => boolean,
  request: (code: string, signal: AbortSignal) => Promise<EditorDiagnostic[]>,
  report: (value: DiagnosticReport) => void) {
  const context = {};
  const plugin = ViewPlugin.fromClass(class {
    private timer?: number;
    private controller?: AbortController;
    private lastEdit = 0;
    private analyzed?: Text;
    private requested?: Text;
    running?: Promise<void>;

    constructor(readonly view: EditorView) {
      if (automatic && view.state.doc.length) this.schedule(650);
    }

    update(update: ViewUpdate) {
      if (!update.docChanged) return;
      this.analyzed = undefined;
      window.clearTimeout(this.timer);
      this.timer = undefined;
      if (!automatic || !update.state.doc.length) {
        report(idle);
        return;
      }
      const now = Date.now();
      const delay = now - this.lastEdit < 220 ? 850 : 500;
      this.lastEdit = now;
      report(pending);
      this.schedule(delay);
    }

    destroy() {
      window.clearTimeout(this.timer);
      this.controller?.abort();
    }

    start() {
      const { doc } = this.view.state;
      if (this.analyzed === doc || (this.requested === doc && !this.controller?.signal.aborted)) return;
      report(pending);
      this.schedule(0);
    }

    cancel() {
      window.clearTimeout(this.timer);
      this.timer = undefined;
      this.controller?.abort();
      if (!this.analyzed) report(idle);
    }

    private schedule(delay: number, retries = 0) {
      window.clearTimeout(this.timer);
      this.timer = window.setTimeout(() => {
        this.timer = undefined;
        if (this.running || busy(this.view)) {
          this.schedule(130, retries);
          return;
        }
        this.running = this.load(retries).finally(() => { this.running = undefined; });
      }, delay);
    }

    private async load(retries: number) {
      const { doc } = this.view.state;
      const controller = new AbortController();
      this.controller = controller;
      this.requested = doc;
      report(pending);
      try {
        const findings = doc.length ? await request(doc.toString(), controller.signal) : [];
        if (controller.signal.aborted || this.view.state.doc !== doc) return;
        this.view.dispatch(setDiagnostics(this.view.state, findings.map(lintDiagnostic)));
        this.analyzed = doc;
        report({ kind: 'ready', doc, findings });
      } catch (error) {
        if (controller.signal.aborted || this.view.state.doc !== doc) return;
        const occupied = error instanceof ApiError && error.status === 429;
        if (occupied && retries < 5) {
          this.schedule(200 * (retries + 1), retries + 1);
        } else {
          report({ kind: 'unavailable', message: occupied
            ? 'El analizador está ocupado. Vuelve a consultar.'
            : error instanceof RangeError ? error.message
              : 'No se pudo analizar esta versión. Los diagnósticos no están disponibles.' });
        }
      } finally {
        this.requested = undefined;
        this.controller = undefined;
      }
    }
  });

  const invalidates = (transaction: Transaction) => transaction.docChanged || transaction.reconfigured &&
      transaction.startState.facet(diagnosticContext) !== transaction.state.facet(diagnosticContext);
  return {
    extensions: [
      diagnosticContext.of(context), plugin, linter(null, { hideOn: transaction => invalidates(transaction) }),
      lintGutter({ hoverTime: 300 }),
      EditorState.transactionExtender.of(transaction => invalidates(transaction)
        ? { effects: setDiagnosticsEffect.of([]) } : null),
    ],
    start: (view: EditorView) => view.plugin(plugin)?.start(),
    cancel: (view: EditorView) => view.plugin(plugin)?.cancel(),
    running: (view: EditorView) => view.plugin(plugin)?.running,
  };
}
