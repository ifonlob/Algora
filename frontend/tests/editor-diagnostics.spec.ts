import { expect, test } from '@playwright/test';
import { readDiagnostics } from '../src/editorDiagnostics';

test('diagnósticos preservan rangos UTF-16, notas y severidad sin duplicar', { tag: '@sin-runner' }, () => {
  const code = '/*😀*/ value';
  const entry = { from: 7, to: 12, source: 'clangd', code: 'undeclared_var_use', severity: 'error',
    message: '<img src=x>', related: [{ from: 3, to: 4, message: 'Nota sin rango válido' }, { message: 'Otra' }] };
  const eof = { from: 12, to: 12, source: 'javac', code: 'compiler.err.premature.eof', severity: 'error',
    message: 'Fin prematuro', context: 'incomplete' };
  expect(readDiagnostics([entry, entry, { ...entry, from: 3 }, { ...entry, severity: 'critical' }, eof], code))
    .toMatchObject([
      { ...entry, related: [{ message: 'Nota sin rango válido', range: undefined }, { message: 'Otra' }] },
      eof,
    ]);
  expect(() => readDiagnostics({ diagnostics: [] }, code)).toThrow('Respuesta de diagnósticos inválida');
});
