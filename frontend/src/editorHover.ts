import { highlightingFor, language, syntaxTree } from '@codemirror/language';
import { showTooltip } from '@codemirror/view';
import type { Tooltip } from '@codemirror/view';
import { highlightTree } from '@lezer/highlight';
import { StateEffect, StateField, ViewPlugin } from '@uiw/react-codemirror';
import type { EditorState, EditorView, Text, ViewUpdate } from '@uiw/react-codemirror';
import { ApiError } from './api';

type Range = { from: number; to: number };
export type HoverSymbol = Range & {
  name: string;
  kind: string;
  declaration: string;
  engine: 'javac' | 'clangd';
  type?: string;
  returnType?: string;
  value?: string;
  documentation?: string;
  origin?: string;
  scope?: string;
};

function boundary(code: Text, pos: number) {
  return pos === 0 || pos === code.length || !/^[\uD800-\uDBFF][\uDC00-\uDFFF]$/.test(code.sliceString(pos - 1, pos + 1));
}

export function readHover(payload: unknown, doc: Text, offset: number): HoverSymbol | null {
  if (!Array.isArray(payload) || payload.length !== 1) return null;
  const entry: unknown = payload[0];
  if (!entry || typeof entry !== 'object') return null;
  const { from, to, name, kind, declaration, engine, ...extra } = entry as Record<string, unknown>;
  if (typeof from !== 'number' || typeof to !== 'number' || !Number.isInteger(from) || !Number.isInteger(to) ||
      from < 0 || from > offset || offset >= to || to > doc.length || !boundary(doc, from) || !boundary(doc, to) ||
      typeof name !== 'string' || name.length === 0 || name.length > 240 ||
      typeof kind !== 'string' || !/^[a-z-]{1,40}$/.test(kind) ||
      typeof declaration !== 'string' || declaration.length === 0 || declaration.length > 3200 ||
      (engine !== 'javac' && engine !== 'clangd')) return null;
  const optional = (key: string) => typeof extra[key] === 'string' ? extra[key].slice(0, 4800) : undefined;
  return { from, to, name, kind, declaration, engine, type: optional('type'), returnType: optional('returnType'),
    documentation: optional('documentation'), value: optional('value'), scope: optional('scope'), origin: optional('origin') };
}

const identifier = /^[\p{L}_$][\p{L}\p{N}\p{M}_$]*$/u;

export function hoverTarget(state: EditorState, pos: number, side: 1 | -1): Range | null {
  if (state.readOnly || state.doc.length > 65_536) return null;
  const leaf = syntaxTree(state).resolveInner(pos, side);
  for (let node: typeof leaf | null = leaf; node; node = node.parent) {
    if (/Comment|String|CharacterLiteral|CharLiteral/.test(node.name)) return null;
  }
  if (leaf.from <= pos && pos <= leaf.to && leaf.to - leaf.from <= 240 &&
      identifier.test(state.sliceDoc(leaf.from, leaf.to))) return { from: leaf.from, to: leaf.to };
  const word = state.wordAt(pos);
  const hovered = side < 0 ? pos - 1 : pos;
  return word && word.from <= hovered && hovered < word.to && word.to - word.from <= 240 &&
    identifier.test(state.sliceDoc(word.from, word.to)) ? { from: word.from, to: word.to } : null;
}

const showHover = StateEffect.define<Tooltip | null>();
const activeHover = StateField.define<Tooltip | null>({
  create: () => null,
  update(value, transaction) {
    for (const effect of transaction.effects) if (effect.is(showHover)) return effect.value;
    return transaction.docChanged || !transaction.startState.selection.eq(transaction.state.selection) ? null : value;
  },
  provide: field => showTooltip.from(field),
});

const categories: Record<string, string> = {
  class: 'Clase', interface: 'Interfaz', struct: 'Estructura', union: 'Unión', enum: 'Enumeración',
  'enum-constant': 'Constante de enumeración', enumerator: 'Constante de enumeración', field: 'Campo',
  method: 'Método', 'instance-method': 'Método', 'static-method': 'Método estático', constructor: 'Constructor',
  destructor: 'Destructor', function: 'Función', parameter: 'Parámetro', variable: 'Variable',
  'local-variable': 'Variable local', 'exception-parameter': 'Parámetro de excepción', macro: 'Macro',
  namespace: 'Espacio de nombres', 'namespace-alias': 'Alias de espacio de nombres', 'type-alias': 'Alias de tipo',
  'type-parameter': 'Parámetro de tipo', 'template-type-parameter': 'Parámetro de plantilla',
  'annotation-type': 'Anotación', 'resource-variable': 'Variable de recurso',
};

function appendHighlighted(view: EditorView, pre: HTMLElement, symbol: HoverSymbol) {
  const parser = view.state.facet(language)?.parser;
  const { declaration } = symbol;
  if (!parser) {
    pre.textContent = declaration;
    return;
  }
  const member = symbol.engine === 'javac' && !['class', 'interface', 'enum', 'annotation-type'].includes(symbol.kind);
  const prefix = member ? 'class __Hover { ' : '';
  const source = prefix + declaration + (member ? '; }' : '');
  const end = prefix.length + declaration.length;
  let written = prefix.length;
  highlightTree(parser.parse(source), { style: tags => highlightingFor(view.state, tags) ?? null }, (from, to, classes) => {
    const start = Math.max(from, written), stop = Math.min(end, to);
    if (start >= stop) return;
    pre.append(source.slice(written, start));
    const span = pre.appendChild(document.createElement('span'));
    span.className = classes;
    span.textContent = source.slice(start, stop);
    written = stop;
  }, prefix.length, end);
  pre.append(source.slice(written, end));
}

function renderHover(view: EditorView, symbol: HoverSymbol, manual: boolean, close: () => void) {
  const dom = document.createElement('section');
  dom.className = 'cm-symbol-hover';
  dom.setAttribute('aria-label', `Documentación de ${symbol.name}`);
  dom.tabIndex = 0;
  const heading = dom.appendChild(document.createElement('div'));
  heading.className = 'cm-symbol-heading';
  const title = heading.appendChild(document.createElement('strong'));
  title.textContent = `${categories[symbol.kind] ?? symbol.kind} · ${symbol.name}`;
  const copy = heading.appendChild(document.createElement('button'));
  copy.type = 'button';
  copy.textContent = 'Copiar';
  copy.setAttribute('aria-label', 'Copiar documentación del símbolo');
  const pre = dom.appendChild(document.createElement('pre'));
  appendHighlighted(view, pre, symbol);
  const origin = symbol.origin === 'source' ? 'Documento actual' :
    symbol.origin === 'java-api' ? 'API Java 7' : symbol.origin;
  const metadata = [
    symbol.type && `Tipo: ${symbol.type}`, symbol.returnType && `Retorno: ${symbol.returnType}`,
    symbol.value && `Valor: ${symbol.value}`, symbol.scope && `Ámbito: ${symbol.scope}`, origin && `Origen: ${origin}`,
  ].filter(Boolean);
  if (metadata.length) {
    const details = dom.appendChild(document.createElement('p'));
    details.className = 'cm-symbol-meta';
    details.textContent = metadata.join('\n');
  }
  if (symbol.documentation) {
    const docs = dom.appendChild(document.createElement('p'));
    docs.textContent = symbol.documentation;
  }
  const copied = dom.appendChild(document.createElement('span'));
  copied.setAttribute('role', 'status');
  copy.addEventListener('click', async () => {
    try {
      await navigator.clipboard.writeText([title.textContent, symbol.declaration, ...metadata, symbol.documentation]
        .filter(Boolean).join('\n'));
      copied.textContent = 'Copiado';
    } catch {
      copied.textContent = 'Selecciona el texto para copiarlo';
    }
  });
  dom.addEventListener('keydown', event => {
    if (event.key !== 'Escape') return;
    event.preventDefault();
    close();
    view.focus();
  });
  if (manual) {
    dom.addEventListener('focusout', event => {
      if (event.relatedTarget instanceof Node && dom.contains(event.relatedTarget)) return;
      queueMicrotask(() => { if (dom.isConnected && !dom.contains(document.activeElement)) close(); });
    });
  }
  return { dom, mount() { if (manual) dom.focus({ preventScroll: true }); } };
}

export function editorHover(automatic: boolean, busy: (view: EditorView) => boolean,
  request: (code: string, offset: number, signal: AbortSignal) => Promise<unknown>,
  notice: (message?: string, pending?: true) => void) {
  const plugin = ViewPlugin.fromClass(class {
    private timer?: number;
    private hideTimer?: number;
    private target?: Range;
    private manual = false;
    private dismissed?: number;
    private controller?: AbortController;
    private cache = new Map<number, HoverSymbol | null>();
    running?: Promise<void>;

    constructor(readonly view: EditorView) {
      if (automatic) {
        view.dom.addEventListener('mousemove', this.move);
        view.dom.addEventListener('mouseleave', this.leave);
      }
    }

    update(update: ViewUpdate) {
      if (update.docChanged) this.cache.clear();
      if (update.docChanged || !update.startState.selection.eq(update.state.selection)) {
        this.target = undefined;
        this.manual = false;
        this.dismissed = undefined;
        window.clearTimeout(this.timer);
        this.timer = undefined;
      }
    }

    destroy() {
      this.view.dom.removeEventListener('mousemove', this.move);
      this.view.dom.removeEventListener('mouseleave', this.leave);
      window.clearTimeout(this.timer);
      window.clearTimeout(this.hideTimer);
      this.controller?.abort();
    }

    private move = (event: MouseEvent) => {
      if (!(event.target instanceof Element) || this.manual || event.buttons) return;
      if (event.target.closest('.cm-symbol-hover')) {
        window.clearTimeout(this.hideTimer);
        return;
      }
      if (!this.view.contentDOM.contains(event.target) || event.target.closest('.cm-tooltip')) {
        this.leave();
        return;
      }
      const { state } = this.view;
      const pos = this.view.posAtCoords(event);
      const coords = pos === null ? null : this.view.coordsAtPos(pos);
      const range = pos === null || !coords || event.clientY < coords.top || event.clientY > coords.bottom ||
        Math.abs(event.clientX - coords.left) > this.view.defaultCharacterWidth
        ? null : hoverTarget(state, pos, event.clientX < coords.left ? -1 : 1);
      if (!range) {
        this.leave();
        return;
      }
      window.clearTimeout(this.hideTimer);
      if (range.from === this.dismissed || range.from === this.target?.from) return;
      this.dismissed = undefined;
      this.start(range, false);
    };

    private leave = () => {
      if (this.manual) return;
      window.clearTimeout(this.hideTimer);
      if (!this.view.state.field(activeHover, false)) {
        this.close();
        this.dismissed = undefined;
        return;
      }
      // Allow the pointer to cross the gap from the token to the selectable card.
      this.hideTimer = window.setTimeout(() => {
        this.close();
        this.dismissed = undefined;
      }, 160);
    };

    activate() {
      const { state } = this.view;
      const pos = state.selection.main.head;
      const range = hoverTarget(state, pos, 1) ?? hoverTarget(state, pos, -1);
      if (!range) {
        this.close();
        notice('Coloca el cursor sobre un símbolo.');
        return;
      }
      this.dismissed = undefined;
      this.start(range, true);
    }

    close() {
      const shown = this.view.state.field(activeHover, false);
      if (!shown && !this.target) return false;
      const active = !!(shown || this.timer !== undefined || this.running || this.manual);
      this.dismissed = this.target?.from ?? shown?.pos;
      this.target = undefined;
      if (this.manual) notice();
      this.manual = false;
      window.clearTimeout(this.timer);
      this.timer = undefined;
      if (shown) this.view.dispatch({ effects: showHover.of(null) });
      return active;
    }

    private start(range: Range, manual: boolean) {
      this.close();
      window.clearTimeout(this.hideTimer);
      this.target = range;
      this.manual = manual;
      if (manual) notice('Consultando el análisis del editor…', true);
      this.schedule(range, manual ? 0 : 350);
    }

    private schedule(range: Range, delay: number, retries = 0) {
      this.timer = window.setTimeout(() => {
        this.timer = undefined;
        if (range !== this.target) return;
        if (this.running || busy(this.view)) {
          this.schedule(range, 130, retries);
          return;
        }
        const cached = this.cache.get(range.from);
        if (cached !== undefined) {
          this.present(cached);
          return;
        }
        this.running = this.load(range, retries).finally(() => { this.running = undefined; });
      }, delay);
    }

    private async load(range: Range, retries: number) {
      const { doc } = this.view.state;
      const controller = new AbortController();
      this.controller = controller;
      try {
        const payload = await request(doc.toString(), range.from, controller.signal);
        if (controller.signal.aborted || this.view.state.doc !== doc) return;
        const symbol = readHover(payload, doc, range.from);
        if (this.cache.size === 48) this.cache.delete(this.cache.keys().next().value!);
        this.cache.set(range.from, symbol);
        if (range === this.target) this.present(symbol);
      } catch (error) {
        if (controller.signal.aborted || this.view.state.doc !== doc || range !== this.target) return;
        if (error instanceof ApiError && error.status === 429 && retries < 5) {
          this.schedule(range, 200 * (retries + 1), retries + 1);
        } else {
          if (this.manual) notice(error instanceof ApiError && error.status === 429
            ? 'El análisis del editor está ocupado. Vuelve a intentarlo.'
            : 'El análisis del editor no está disponible.');
          this.manual = false;
          this.target = undefined;
        }
      } finally {
        this.controller = undefined;
      }
    }

    private present(symbol: HoverSymbol | null) {
      const manual = this.manual;
      if (manual) notice(symbol ? undefined : 'No hay documentación para este símbolo.');
      if (!symbol) {
        this.manual = false;
        return;
      }
      this.view.dispatch({ effects: showHover.of({
        pos: symbol.from, end: symbol.to, above: false, arrow: true,
        create: view => renderHover(view, symbol, manual, () => this.close()),
      }) });
    }
  });

  return {
    extensions: [activeHover, plugin],
    activate: (view: EditorView) => view.plugin(plugin)?.activate(),
    close: (view: EditorView) => view.plugin(plugin)?.close() ?? false,
    running: (view: EditorView) => view.plugin(plugin)?.running,
  };
}
