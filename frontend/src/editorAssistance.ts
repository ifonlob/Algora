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
  declaration: 'Declaración',
  typeDefinition: 'Definición del tipo',
  references: 'Referencias',
  documentHighlight: 'Resaltar referencias',
  documentSymbol: 'Símbolos del documento',
  prepareRename: 'Renombrar símbolo',
  codeaction: 'Correcciones',
  judge: 'Restricciones del juez',
} as const;

export type EditorOperation = keyof typeof editorOperations;
export type NavigationOperation = 'definition' | 'declaration' | 'typeDefinition' | 'references' | 'documentHighlight';
