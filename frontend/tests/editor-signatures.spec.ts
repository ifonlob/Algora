import { expect, test } from '@playwright/test';
import { cpp } from '@codemirror/lang-cpp';
import { java } from '@codemirror/lang-java';
import { EditorState } from '@uiw/react-codemirror';
import { readSignatureHelp, signatureAnchor } from '../src/editorSignatures';

test('conserva selección y rangos UTF-16 de las firmas', { tag: '@sin-runner' }, () => {
  const first = { label: 'f()', parameters: [] };
  const second = { label: 'f(😀 valor, int n) : void', parameters: [
    { from: 2, to: 10, name: 'valor', type: '😀' }, { from: 12, to: 17, type: 'int' },
  ], activeParameter: 1, returnType: 'void' };
  const result = readSignatureHelp({ signatures: [first, second], activeSignature: 1, activeParameter: 1 });
  expect(result.activeSignature).toBe(1);
  expect(result.activeParameter).toBe(1);
  expect(result.signatures[1].returnType).toBe('void');
  expect(result.signatures[1].label.slice(2, 10)).toBe('😀 valor');
  expect(() => readSignatureHelp({ signatures: [{ ...second, parameters: [{ from: 3, to: 10 }] }] }))
    .toThrow('Rango de parámetro inválido');
  expect(() => readSignatureHelp({ signatures: [{ ...second, parameters: [{ from: 2, to: 10 }, { from: 8, to: 12 }] }] }))
    .toThrow('Rango de parámetro inválido');
  expect(readSignatureHelp({ signatures: [first], activeParameter: 50 }).activeParameter).toBeUndefined();
});

test('ancla la llamada interna y descarta literales, declaraciones y llamadas cerradas', { tag: '@sin-runner' }, () => {
  const cases = [
    [java(), 'class A{ void f(){ outer("a,(😀", inner(¦2)); } }', 'inner('],
    [java(), 'class A{ void f(){ outer(A.<String,Integer>pair(), /*,)*/ ¦); } }', 'outer('],
    [java(), 'class A{ A(){this(¦2);} A(int i){} }', 'this('],
    [java(), 'class A{ void f(){ outer(2)¦; } }', null],
    [java(), 'class A{ void f(int n,¦ int m){} }', null],
    [cpp(), 'void f(){ ns::outer(¦ }', 'outer('],
    [cpp(), '#include <stdio.h>\nvoid f(){ printf(¦)', 'printf('],
    [cpp(), 'void f(){ X x(¦ }', 'x('],
    [cpp(), 'void f(){ (*cb)(¦ }', '(*cb)('],
    [cpp(), 'void f(){ outer(inner<int,long>(), ¦2); }', 'outer('],
    [cpp(), 'void f(){ const auto s = R"tag(inner(¦a,b))tag"; }', null],
    [cpp(), 'void f(){ /* inner(¦2) */ }', null],
    [cpp(), 'void f(){ if (¦2) {} }', null],
    [cpp(), 'void f(¦);', null],
  ] as const;
  for (const [syntax, source, selector] of cases) {
    const [before, after] = source.split('¦');
    const state = EditorState.create({
      doc: before + after, selection: { anchor: before.length }, extensions: syntax,
    });
    const anchor = selector === null ? undefined : source.indexOf(selector) + selector.length - 1;
    expect(signatureAnchor(state), source).toBe(anchor);
  }
});
