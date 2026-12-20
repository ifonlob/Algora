import { EditorView } from '@uiw/react-codemirror';
import type { Text } from '@uiw/react-codemirror';
import type { Language } from './types';

export type RenameKind = 'variable' | 'parameter' | 'field' | 'method' | 'function' | 'class'
  | 'typeParameter' | 'enumConstant' | 'constructor' | 'macro' | 'namespace' | 'unknown';
export type PrepareRename = {
  name: string; from: number; to: number; kind: RenameKind; editable: boolean; reason?: string;
};
export type RenameEdit = { from: number; to: number; insert: string };
export type RenameOutcome =
  | { kind: 'ready'; name: string; edits: RenameEdit[] }
  | { kind: 'rejected'; reason: string }
  | { kind: 'stale' }
  | { kind: 'unavailable' };

const kinds = new Set<string>([
  'variable', 'parameter', 'field', 'method', 'function', 'class', 'typeParameter',
  'enumConstant', 'constructor', 'macro', 'namespace', 'unknown',
]);

function record(value: unknown): Record<string, unknown> | undefined {
  return value && typeof value === 'object' && !Array.isArray(value)
    ? value as Record<string, unknown> : undefined;
}

function offsetAt(value: unknown, code: string): value is number {
  if (typeof value !== 'number' || !Number.isInteger(value) || value < 0 || value > code.length) return false;
  if (value > 0 && value < code.length && code.charAt(value - 1) === '\r') return false;
  return !(/[\uD800-\uDBFF]/.test(code.charAt(value - 1)) && /[\uDC00-\uDFFF]/.test(code.charAt(value)))
    && !(value > 0 && /[\uD800-\uDBFF]/.test(code.charAt(value - 1)));
}

export function readPrepareRename(payload: unknown, code: string): PrepareRename | undefined {
  const item = record(payload);
  if (!item || typeof item.editable !== 'boolean') return undefined;
  const hasRange = item.name !== undefined || item.from !== undefined || item.to !== undefined;
  if (!hasRange) {
    return item.editable || typeof item.reason !== 'string' || !item.reason
      ? undefined : { name: '', from: 0, to: 0, kind: 'unknown', editable: false, reason: item.reason };
  }
  if (typeof item.name !== 'string' || !item.name || !offsetAt(item.from, code) || !offsetAt(item.to, code)
    || item.from >= item.to || code.slice(item.from, item.to) !== item.name
    || typeof item.kind !== 'string' || !kinds.has(item.kind)) return undefined;
  if (item.reason !== undefined && (typeof item.reason !== 'string' || !item.reason || item.reason.length > 240)) {
    return undefined;
  }
  return {
    name: item.name, from: item.from, to: item.to, kind: item.kind as RenameKind,
    editable: item.editable, reason: typeof item.reason === 'string' ? item.reason : undefined,
  };
}

export function readRename(payload: unknown, code: string, name: string): RenameOutcome {
  const item = record(payload);
  if (!item || item.name !== name || !Array.isArray(item.edits) || item.edits.length > 80) {
    return { kind: 'unavailable' };
  }
  if (item.edits.length === 0) {
    return typeof item.reason === 'string' && item.reason && item.reason.length <= 240
      ? { kind: 'rejected', reason: item.reason } : { kind: 'unavailable' };
  }
  if (item.reason !== undefined) return { kind: 'unavailable' };
  const edits: RenameEdit[] = [];
  let previousTo = -1;
  for (const raw of item.edits) {
    const edit = record(raw);
    if (!edit || edit.insert !== name || !offsetAt(edit.from, code) || !offsetAt(edit.to, code)
      || edit.from >= edit.to || edit.from <= previousTo || code.slice(edit.from, edit.to) === name) {
      return { kind: 'unavailable' };
    }
    edits.push({ from: edit.from, to: edit.to, insert: name });
    previousTo = edit.to;
  }
  return { kind: 'ready', name, edits };
}

const javaKeywords = new Set(`abstract assert boolean break byte case catch char class const continue default do
double else enum exports extends final finally float for goto if implements import instanceof int interface long
module native new open package permits private protected public record requires return sealed short static strictfp
super switch synchronized this throw throws to transient transitive try var void volatile while with yield true
false null _`.split(/\s+/));
const cKeywords = new Set(`auto break case char const continue default do double else enum extern float for goto if
inline int long register restrict return short signed sizeof static struct switch typedef union unsigned void
volatile while _Alignas _Alignof _Atomic _Bool _Complex _Generic _Imaginary _Noreturn _Static_assert _Thread_local`.split(/\s+/));
const cppKeywords = new Set([...cKeywords, `alignas alignof and and_eq asm bitand bitor bool catch char8_t char16_t
char32_t class compl concept consteval constexpr constinit const_cast co_await co_return co_yield decltype delete
dynamic_cast explicit export false friend mutable namespace new noexcept not not_eq nullptr operator or or_eq
private protected public reinterpret_cast requires static_assert static_cast template this thread_local throw true
try typeid typename using virtual wchar_t xor xor_eq`].join(' ').split(/\s+/));

export function validateRenameName(language: Language, name: string, current: string): string | undefined {
  const characters = [...name];
  if (!name) return 'Escribe un nombre.';
  if (characters.length > 64) return 'El nombre puede tener como máximo 64 caracteres.';
  const firstPattern = language === 'JAVA' ? /^[\p{L}_$]$/u : /^[\p{L}_]$/u;
  const restPattern = language === 'JAVA' ? /^[\p{L}\p{M}\p{N}_$]$/u : /^[\p{L}\p{M}\p{N}_]$/u;
  if (!firstPattern.test(characters[0]) || characters.slice(1).some(character => !restPattern.test(character))) {
    return language === 'JAVA'
      ? 'Usa un identificador Java válido: letras, dígitos, _ o $, sin empezar por un dígito.'
      : 'Usa un identificador válido: letras, dígitos o _, sin empezar por un dígito.';
  }
  const keywords = language === 'JAVA' ? javaKeywords : language === 'C' ? cKeywords : cppKeywords;
  if (keywords.has(name)) return 'Ese nombre es una palabra reservada.';
  if (name === current) return 'El nuevo nombre coincide con el actual.';
  return undefined;
}

export function applyRename(view: EditorView, doc: Text, edits: RenameEdit[]): boolean {
  if (view.state.readOnly || view.state.doc !== doc || !edits.length) return false;
  view.dispatch({
    changes: edits.map(edit => ({ from: edit.from, to: edit.to, insert: edit.insert })),
    userEvent: 'input.rename',
  });
  view.focus();
  return true;
}
