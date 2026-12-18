import { use, useEffect, useMemo, useRef, useState } from 'react';
import CodeMirror, { EditorState, EditorView } from '@uiw/react-codemirror';
import { closeCompletion, startCompletion } from '@codemirror/autocomplete';
import { editorOperations } from './editorAssistance';
import type { EditorMode, EditorOperation } from './editorAssistance';
import { applyProposal, editorIntelligence, jumpToRange } from './editorIntelligence';
import type { Assistance } from './editorIntelligence';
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
  'Completions': 'Sugerencias', 'Diagnostics': 'Diagnósticos', 'No diagnostics': 'Sin diagnósticos',
});

const standardOperations = ['completion', 'diagnostics'] as const;
const severityNames = { error: 'Error', warning: 'Advertencia', info: 'Información', hint: 'Indicación' };

export default function CodeEditor({ language, code, theme, font, disabled, mode, automatic, parameters, active, onChange }: {
  language: Language; code: string; theme: 'light' | 'dark'; font: number; disabled: boolean; onChange: (code: string) => void;
  mode: EditorMode; automatic: boolean; parameters: boolean; active: boolean;
}) {
  const syntax = use(syntaxFor(language));
  const [operation, setOperation] = useState<EditorOperation>('completion');
  const [assistance, showAssistance] = useState<Assistance>();
  const editor = useRef<EditorView>(null);
  const review = useRef<HTMLHeadingElement>(null);
  const effectiveMode = active && !disabled ? mode : 'off';
  const availableOperations = effectiveMode === 'full' ? Object.keys(editorOperations) as EditorOperation[] : standardOperations;
  const action = availableOperations.some(key => key === operation) ? operation : 'completion';
  const intelligence = useMemo(() => editorIntelligence(language, effectiveMode, automatic, parameters, showAssistance),
    [language, effectiveMode, automatic, parameters]);
  const extensions = useMemo(() => [
    syntax,
    spanish,
    EditorView.contentAttributes.of({
      'aria-label': `Código ${languages[language].label}`, spellcheck: 'false',
      ...(effectiveMode !== 'off' ? { 'aria-keyshortcuts': 'Control+Space' } : {}),
    }),
    EditorView.lineWrapping,
    EditorView.theme({ '&': { fontSize: `${font}px` } }),
    ...intelligence.extensions,
  ], [font, language, syntax, effectiveMode, intelligence]);
  useEffect(() => { showAssistance(undefined); }, [intelligence]);
  useEffect(() => {
    if (assistance?.kind === 'review') review.current?.focus();
  }, [assistance]);

  function invoke() {
    const view = editor.current;
    if (!view) return;
    if (action === 'completion' || effectiveMode === 'basic') {
      view.focus();
      startCompletion(view);
    } else {
      void intelligence.query(view, action);
    }
  }

  function dismiss() {
    const view = editor.current;
    if (!view) return;
    closeCompletion(view);
    intelligence.dismiss(view);
    view.focus();
  }

  function locationButton(from: number, to: number) {
    const line = editor.current?.state.doc.lineAt(from);
    return <button type="button" className="button compact" onClick={() => {
      const view = editor.current;
      if (view) jumpToRange(view, { from, to });
    }}>Línea {line?.number}, columna {line ? from - line.from + 1 : 1}</button>;
  }

  return <div className="editor-with-assistance">
    {effectiveMode !== 'off' && <>
      <div className="editor-assistance-bar actions wrap">
        {effectiveMode === 'basic' ?
          <button type="button" className="button compact" title="Ctrl+Espacio" onClick={invoke}>Sugerencias</button> :
          <>
            <select aria-label="Asistencia del editor" value={action} onChange={event => setOperation(event.target.value as EditorOperation)}>
              {availableOperations.map(key => <option key={key} value={key}>{editorOperations[key]}</option>)}
            </select>
            <button type="button" className="button compact" onClick={invoke}>Consultar</button>
          </>}
        <span className="muted" role="status">{assistance?.kind === 'status' ? assistance.message : (
          assistance?.kind === 'diagnostics' ? `${assistance.diagnostics.length} diagnósticos` :
          assistance?.kind === 'locations' ? `${assistance.locations.length} ubicaciones` :
          assistance?.kind === 'documentation' ? `${assistance.entries.length} resultados` : ''
        )}</span>
        {assistance?.kind === 'status' && assistance.pending &&
          <button type="button" className="button compact" onClick={dismiss}>Cancelar consulta</button>}
      </div>
      {assistance && assistance.kind !== 'status' && <section className="editor-assistance-result" aria-label="Resultado de asistencia" tabIndex={0}
        onKeyDown={event => {
          if (event.key === 'Escape') {
            event.preventDefault();
            dismiss();
          }
        }}>
        <div className="actions wrap">
          <h3 ref={review} tabIndex={assistance.kind === 'review' ? -1 : undefined}>{assistance.kind === 'review'
            ? 'Revisar sugerencia' : assistance.kind === 'diagnostics' ? 'Diagnósticos' : editorOperations[assistance.operation]}</h3>
          <button type="button" className="button compact" onClick={dismiss}>{assistance.kind === 'review' ? 'Descartar' : 'Cerrar'}</button>
        </div>
        {assistance.kind === 'review' && <>
          <p>Revisa todos los cambios de <strong>{assistance.proposal.label}</strong> antes de aplicarlos.</p>
          <ul>{assistance.proposal.changes.map(edit => {
            const doc = assistance.proposal.doc;
            const line = doc.lineAt(edit.from);
            return <li key={edit.from}>
              <strong>Línea {line.number}, columna {edit.from - line.from + 1}</strong>
              <p>Antes</p><pre>{doc.sliceString(edit.from, edit.to) || '(sin texto)'}</pre>
              <p>Después</p><pre>{edit.insert || '(eliminar)'}</pre>
            </li>;
          })}</ul>
          <button type="button" className="button compact" onClick={() => {
            const view = editor.current;
            if (view && applyProposal(view, assistance.proposal)) showAssistance(undefined);
            else showAssistance({ kind: 'status', message: 'El código cambió. Solicita otra sugerencia.' });
          }}>Aplicar cambios</button>
        </>}
        {assistance.kind === 'diagnostics' && (assistance.diagnostics.length ?
          <ul>{assistance.diagnostics.map(({ from, to, severity, message }, index) =>
            <li key={index}><p><strong>{severityNames[severity]}:</strong> {message}</p>{locationButton(from, to)}</li>)}</ul> :
          <p>No se encontraron diagnósticos.</p>)}
        {assistance.kind === 'documentation' && (assistance.entries.length ?
          <ul>{assistance.entries.map(({ label, detail, info, activeParameter }, index) => <li key={index}>
            <strong><code>{label}</code></strong>
            {detail && <p>{detail}</p>}{info && <p>{info}</p>}
            {assistance.operation === 'signature' && activeParameter !== undefined && <p>Parámetro activo: {activeParameter + 1}</p>}
          </li>)}</ul> : <p>No hay información en la posición actual.</p>)}
        {assistance.kind === 'locations' && (assistance.locations.length ?
          <ul>{assistance.locations.map(({ from, to }, index) => <li key={index}>{locationButton(from, to)}</li>)}</ul> :
          <p>No se encontraron ubicaciones en este archivo.</p>)}
      </section>}
    </>}
    <CodeMirror
      value={code}
      theme={theme}
      height="100%"
      className="editor"
      readOnly={disabled}
      extensions={extensions}
      basicSetup={{ foldGutter: false, highlightActiveLine: true, lineNumbers: true, autocompletion: false }}
      onCreateEditor={view => { editor.current = view; }}
      onChange={onChange}
    />
  </div>;
}
