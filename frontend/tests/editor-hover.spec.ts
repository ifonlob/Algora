import { expect, test } from '@playwright/test';
import { cpp } from '@codemirror/lang-cpp';
import { java } from '@codemirror/lang-java';
import { EditorState, Text } from '@uiw/react-codemirror';
import { hoverTarget, readHover } from '../src/editorHover';

test('valida campos y límites UTF-16 de hover', { tag: '@sin-runner' }, () => {
  const doc = Text.of(['/*😀*/ precio']);
  const fixture = { name: 'precio', kind: 'field', engine: 'javac', declaration: 'int precio', from: 7, to: 13,
    origin: 'source', documentation: '<img src=x>' };
  expect(readHover([fixture], doc, 8)).toMatchObject(fixture);
  expect(readHover([{ ...fixture, from: 3 }], doc, 8)).toBeNull();
  expect(readHover([fixture], doc, 13)).toBeNull();
  expect(readHover([{ ...fixture, engine: 'otro' }], doc, 8)).toBeNull();
});

test('localiza identificadores Unicode y excluye literales y comentarios', { tag: '@sin-runner' }, () => {
  for (const [syntax, marked, expected] of [
    [java(), 'class A { /*😀*/ int ca¦fé; }', 'café'],
    [java(), 'class A { String s = "ca¦fé"; }', null],
    [java(), 'class A { /* ca¦fé */ int café; }', null],
    [cpp(), 'void f(){ const auto s = R"tag(ca¦fé)tag"; }', null],
    [cpp(), 'aut¦o number = 2L;', 'auto'],
    [cpp(), 'void f(){ int x = 1¦42; }', null],
  ] as const) {
    const [before, after] = marked.split('¦');
    const state = EditorState.create({ doc: before + after, extensions: syntax });
    const range = hoverTarget(state, before.length, 1);
    expect(range ? state.sliceDoc(range.from, range.to) : null, marked).toBe(expected);
  }
});
