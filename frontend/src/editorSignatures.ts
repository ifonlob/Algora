import { syntaxTree } from '@codemirror/language';
import { showTooltip } from '@codemirror/view';
import { StateEffect, StateField } from '@uiw/react-codemirror';
import type { EditorState, EditorView, ViewUpdate } from '@uiw/react-codemirror';

type Parameter = {
  from: number;
  to: number;
  name?: string;
  type?: string;
  documentation?: string;
  variadic?: boolean;
};
type Signature = {
  label: string;
  name?: string;
  detail?: string;
  returnType?: string;
  documentation?: string;
  parameters: Parameter[];
  activeParameter?: number;
};
export type SignatureHelp = {
  signatures: Signature[];
  activeSignature?: number;
  activeParameter?: number;
};

function object(value: unknown): Record<string, unknown> | undefined {
  return value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : undefined;
}

function index(value: unknown, length: number): number | undefined {
  if (typeof value === 'number' && Number.isInteger(value) && value >= 0 && value < length) return value;
}

function isBoundary(label: string, offset: number) {
  return !(/[\uD800-\uDBFF]/.test(label.charAt(offset - 1)) && /[\uDC00-\uDFFF]/.test(label.charAt(offset)));
}

export function readSignatureHelp(payload: unknown): SignatureHelp {
  const raw = object(payload);
  if (!raw || !Array.isArray(raw.signatures) || raw.signatures.length > 12) throw new Error('Firmas inválidas');
  const signatures = raw.signatures.map((value): Signature => {
    const entry = object(value);
    if (!entry || typeof entry.label !== 'string' || !entry.label || entry.label.length > 900 ||
        !Array.isArray(entry.parameters)) throw new Error('Firma inválida');
    const label = entry.label;
    let end = 0;
    const parameters = entry.parameters.map((value): Parameter => {
      const parameter = object(value);
      const from = index(parameter?.from, label.length);
      const to = index(parameter?.to, label.length + 1);
      if (from === undefined || to === undefined || from < end || to <= from ||
          !isBoundary(label, from) || !isBoundary(label, to)) throw new Error('Rango de parámetro inválido');
      end = to;
      return {
        from, to,
        name: typeof parameter?.name === 'string' ? parameter.name : undefined,
        type: typeof parameter?.type === 'string' ? parameter.type : undefined,
        documentation: typeof parameter?.documentation === 'string' ? parameter.documentation : undefined,
        variadic: parameter?.variadic === true,
      };
    });
    return {
      label, parameters,
      name: typeof entry.name === 'string' ? entry.name : undefined,
      detail: typeof entry.detail === 'string' ? entry.detail : undefined,
      returnType: typeof entry.returnType === 'string' ? entry.returnType : undefined,
      documentation: typeof entry.documentation === 'string' ? entry.documentation : undefined,
      activeParameter: index(entry.activeParameter, parameters.length),
    };
  });
  const activeSignature = index(raw.activeSignature, signatures.length) ?? (signatures.length ? 0 : undefined);
  const active = activeSignature === undefined ? undefined : signatures[activeSignature];
  return { signatures, activeSignature, activeParameter: active &&
    (index(raw.activeParameter, active.parameters.length) ?? active.activeParameter) };
}

const calls = new Set([
  'MethodInvocation', 'ObjectCreationExpression', 'ExplicitConstructorInvocation',
  'CallExpression', 'NewExpression', 'InitDeclarator',
]);

/** The parser gates requests; only the semantic engine identifies the callable and arguments. */
export function signatureAnchor(state: EditorState): number | undefined {
  const { main, ranges } = state.selection;
  if (ranges.length !== 1 || state.readOnly || state.doc.length > 65_536) return;
  let probe = main.head;
  // Error recovery can put trailing trivia outside an incomplete argument list.
  if (probe > 0 && /\s/.test(state.sliceDoc(probe - 1, probe))) {
    probe = state.sliceDoc(0, probe).trimEnd().length;
  }
  const leaf = syntaxTree(state).resolveInner(probe, -1);
  for (let node: typeof leaf | null = leaf; node; node = node.parent) {
    const open = node.firstChild;
    if (open?.name !== '(' || open.from >= main.from) continue;
    const last = node.lastChild;
    if (last?.name === ')' && main.to > last.from) continue;
    if (node.name === 'ArgumentList' && calls.has(node.parent?.name ?? '')) return open.from;
    // The C++ grammar can interpret `foo(` or `Type x(` as a declaration
    // until the first argument arrives. Only send speculative queries for an
    // incomplete declarator; clangd still has to resolve the signature.
    if ((last?.name !== ')' || node.parent?.lastChild?.type.isError) &&
        (node.name === 'ParenthesizedDeclarator' || node.name === 'ParameterList') &&
        state.sliceDoc(open.to, probe).trim() === '') return open.from;
  }
}

type Presentation = { open: number; help: SignatureHelp; selected: number };
export const setSignature = StateEffect.define<Presentation | undefined>();
export const dismissSignature = StateEffect.define<void>();
export const signatureState = StateField.define<Presentation | undefined>({
  create: () => undefined,
  update(value, transaction) {
    for (const effect of transaction.effects) {
      if (effect.is(setSignature)) return effect.value;
      if (effect.is(dismissSignature)) return;
    }
    if (!value) return;
    if (!transaction.docChanged && transaction.startState.selection.eq(transaction.state.selection)) return value;
    const open = transaction.changes.mapPos(value.open, 1);
    return signatureAnchor(transaction.state) === open ? { ...value, open } : undefined;
  },
  provide: field => showTooltip.computeN([field, 'selection'], state => {
    if (!state.field(field)) return [];
    return [{ pos: state.selection.main.head, above: true, arrow: true, create: signatureTooltip }];
  }),
});

export function moveSignature(view: EditorView, direction: 1 | -1) {
  const value = view.state.field(signatureState, false);
  if (!value || value.help.signatures.length < 2) return false;
  const count = value.help.signatures.length;
  view.dispatch({ effects: setSignature.of({ ...value, selected: (value.selected + direction + count) % count }) });
  return true;
}

function signatureTooltip(view: EditorView) {
  const dom = document.createElement('div');
  dom.className = 'cm-signature-help';
  dom.setAttribute('role', 'group');
  dom.setAttribute('aria-label', 'Ayuda de firma');
  const controls = dom.appendChild(document.createElement('div'));
  controls.className = 'cm-signature-controls';
  const count = controls.appendChild(document.createElement('span'));
  for (const direction of [-1, 1] as const) {
    const button = controls.appendChild(document.createElement('button'));
    button.type = 'button';
    button.textContent = direction < 0 ? '‹' : '›';
    button.setAttribute('aria-label', direction < 0 ? 'Sobrecarga anterior' : 'Sobrecarga siguiente');
    button.setAttribute('aria-keyshortcuts', direction < 0 ? 'Alt+PageUp' : 'Alt+PageDown');
    button.addEventListener('mousedown', event => event.preventDefault());
    button.addEventListener('click', () => moveSignature(view, direction));
  }
  const content = dom.appendChild(document.createElement('div'));
  content.setAttribute('role', 'status');
  const label = content.appendChild(document.createElement('code'));
  const detail = content.appendChild(document.createElement('p'));
  detail.className = 'cm-signature-detail';
  const documentation = content.appendChild(document.createElement('p'));
  documentation.className = 'cm-signature-doc';
  let last: Signature | undefined;
  let lastParameter: Parameter | undefined;

  function render(state: EditorState) {
    const value = state.field(signatureState, false);
    if (!value) return;
    const { help, selected } = value;
    const signature = help.signatures[selected];
    const active = selected === help.activeSignature ? help.activeParameter : signature.activeParameter;
    const parameter = active === undefined ? undefined : signature.parameters[active];
    const position = `${selected + 1} / ${help.signatures.length}`;
    if (count.textContent !== position) count.textContent = position;
    controls.hidden = help.signatures.length < 2;
    if (last?.label !== signature.label || last?.detail !== signature.detail ||
        last?.documentation !== signature.documentation || lastParameter?.from !== parameter?.from ||
        lastParameter?.to !== parameter?.to || lastParameter?.documentation !== parameter?.documentation) {
      const { label: declaration } = signature;
      if (parameter) {
        const mark = document.createElement('mark');
        mark.className = 'cm-signature-active';
        mark.textContent = declaration.slice(parameter.from, parameter.to);
        mark.setAttribute('aria-label', `Parámetro activo: ${mark.textContent}`);
        label.replaceChildren(declaration.slice(0, parameter.from), mark, declaration.slice(parameter.to));
      } else {
        label.textContent = declaration;
      }
      detail.textContent = signature.detail ?? '';
      detail.hidden = !detail.textContent;
      documentation.textContent = [signature.documentation, parameter?.documentation].filter(Boolean).join('\n');
      documentation.hidden = !documentation.textContent;
    }
    last = signature;
    lastParameter = parameter;
  }
  render(view.state);
  dom.addEventListener('keydown', event => {
    if (event.key === 'Escape') {
      event.preventDefault();
      view.focus();
      view.dispatch({ effects: dismissSignature.of(undefined) });
    }
    if (event.altKey && (event.key === 'PageUp' || event.key === 'PageDown') &&
        moveSignature(view, event.key === 'PageUp' ? -1 : 1)) event.preventDefault();
  });
  return { dom, update: (update: ViewUpdate) => render(update.state) };
}
