import { use, useMemo } from 'react';
import CodeMirror, { EditorState, EditorView } from '@uiw/react-codemirror';
import { languages } from './languages';
import type { Language } from './types';

type Syntax = ReturnType<typeof import('@codemirror/lang-java').java>;
let javaSyntax: Promise<Syntax> | undefined;
let nativeSyntax: Promise<Syntax> | undefined;

function syntaxFor(language: Language) {
  if (language === 'JAVA') return javaSyntax ??= import('@codemirror/lang-java').then(({ java }) => java());
  return nativeSyntax ??= import('@codemirror/lang-cpp').then(({ cpp }) => cpp());
}

const spanish = EditorState.phrases.of({
  Find: 'Buscar', Replace: 'Reemplazar', next: 'siguiente', previous: 'anterior', all: 'todo',
  'match case': 'mayúsculas', regexp: 'expresión regular', 'by word': 'palabra completa',
  replace: 'reemplazar', 'replace all': 'reemplazar todo', close: 'cerrar',
  'Go to line': 'Ir a la línea', go: 'ir', 'current match': 'coincidencia actual', 'on line': 'en la línea',
  'replaced match on line $': 'coincidencia reemplazada en la línea $', 'replaced $ matches': 'se reemplazaron $ coincidencias',
  'Control character': 'Carácter de control',
});

export default function CodeEditor({ language, code, theme, font, disabled, onChange }: {
  language: Language; code: string; theme: 'light' | 'dark'; font: number; disabled: boolean; onChange: (code: string) => void;
}) {
  const syntax = use(syntaxFor(language));
  const extensions = useMemo(() => [
    syntax,
    spanish,
    EditorView.contentAttributes.of({ 'aria-label': `Código ${languages[language].label}`, spellcheck: 'false' }),
    EditorView.lineWrapping,
    EditorView.theme({ '&': { fontSize: `${font}px` } }),
  ], [font, language, syntax]);
  return <CodeMirror
    value={code}
    theme={theme}
    height="100%"
    className="editor"
    readOnly={disabled}
    extensions={extensions}
    basicSetup={{ foldGutter: false, highlightActiveLine: true, lineNumbers: true, autocompletion: false }}
    onChange={onChange}
  />;
}
