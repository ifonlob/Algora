export const editorModes = {
  off: 'Desactivado',
  basic: 'Básico',
  standard: 'Estándar',
  full: 'Completo',
} as const;

export type EditorMode = keyof typeof editorModes;

export function editorMode(value: unknown): EditorMode {
  return typeof value === 'string' && Object.hasOwn(editorModes, value) ? value as EditorMode : 'basic';
}

export const editorOperations = {
  completion: 'Sugerencias',
  diagnostics: 'Diagnósticos',
  hover: 'Documentación',
  signature: 'Firma',
  definition: 'Definición',
  references: 'Referencias',
  codeaction: 'Correcciones',
} as const;

export type EditorOperation = keyof typeof editorOperations;
