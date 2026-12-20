import { use, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import CodeMirror, { EditorState, EditorView } from '@uiw/react-codemirror';
import type { Text, ViewUpdate } from '@uiw/react-codemirror';
import { closeCompletion, startCompletion } from '@codemirror/autocomplete';
import { editorOperations } from './editorAssistance';
import type { EditorMode, EditorOperation } from './editorAssistance';
import { applyProposal, editorIntelligence, jumpToRange } from './editorIntelligence';
import type { Assistance } from './editorIntelligence';
import type { DiagnosticReport } from './editorDiagnostics';
import EditorOutline, { EditorBreadcrumbs } from './EditorOutline';
import EditorRename from './EditorRename';
import EditorJudge from './EditorJudge';
import EditorDebug from './EditorDebug';
import { debugGutter } from './editorDebug';
import type { JudgeReport } from './editorJudge';
import { applyRename } from './editorRefactoring';
import type { PrepareRename, RenameEdit } from './editorRefactoring';
import { navigate, navigationHistory, setNavigationMarks, traverseHistory } from './editorNavigation';
import type { NavigationRange, OutlineReport } from './editorNavigation';
import EditorProblems from './EditorProblems';
import EditorQuickFixes from './EditorQuickFixes';
import { applyCodeAction } from './editorQuickFix';
import type { QuickFixReport } from './editorQuickFix';
import { languages } from './languages';
import type { Language, TestCase } from './types';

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

const standardOperations = ['completion', 'diagnostics', 'codeaction'] as const;
const contextOperations = ['definition', 'declaration', 'typeDefinition', 'references', 'documentHighlight'] as const;

type RenameSession = {
  doc: Text; offset: number; preparation: PrepareRename; busy: boolean; error?: string;
  preview?: { name: string; edits: RenameEdit[] };
};

export default function CodeEditor({ language, code, theme, font, disabled, mode, automatic, parameters, active, onChange, sample }: {
  language: Language; code: string; theme: 'light' | 'dark'; font: number; disabled: boolean; onChange: (code: string) => void;
  mode: EditorMode; automatic: boolean; parameters: boolean; active: boolean; sample?: TestCase;
}) {
  const syntax = use(syntaxFor(language));
  const [operation, setOperation] = useState<EditorOperation>('completion');
  const [assistance, showAssistance] = useState<Assistance>();
  const [problemsOpen, setProblemsOpen] = useState(false);
  const [diagnostics, setDiagnostics] = useState<DiagnosticReport>({ kind: 'idle' });
  const [quickFixesOpen, setQuickFixesOpen] = useState(false);
  const [quickFixReport, setQuickFixReport] = useState<QuickFixReport>({ kind: 'idle' });
  const [outlineOpen, setOutlineOpen] = useState(false);
  const [outline, setOutline] = useState<OutlineReport>({ kind: 'idle' });
  const [navigationMenuOpen, setNavigationMenuOpen] = useState(false);
  const [renameSession, setRenameSession] = useState<RenameSession>();
  const [judgeOpen, setJudgeOpen] = useState(false);
  const [judgeState, setJudgeState] = useState<JudgeReport>({ kind: 'idle' });
  const [position, setPosition] = useState(0);
  const [history, setHistory] = useState({ back: false, forward: false });
  const editor = useRef<EditorView>(null);
  const [debugOpen, setDebugOpen] = useState(false);
  const [points, setPoints] = useState<Record<number, string>>({});
  const togglePoint = useCallback((line: number) => setPoints(previous => {
    const next = { ...previous };
    if (line in next) delete next[line];
    else if (Object.keys(next).length < 32) next[line] = '';
    return next;
  }), []);
  useEffect(() => { setPoints({}); }, [code]);
  function closeDebug() {
    setDebugOpen(false);
    editor.current?.focus();
  }
  const showDebug = debugOpen && !disabled && active;
  const debugButton = !disabled && active && <button type="button" className="button compact toggle"
    aria-expanded={showDebug} onClick={() => showDebug ? closeDebug() : setDebugOpen(true)}>Depurar</button>;
  const review = useRef<HTMLHeadingElement>(null);
  const firstNavigationCommand = useRef<HTMLButtonElement>(null);
  const outlineToggle = useRef<HTMLButtonElement>(null);
  const effectiveMode = active && !disabled ? mode : 'off';
  // CodeMirror stores one logical unit per line break. Preserve the draft's
  // CRLF convention at the storage boundary, without sending stale offsets.
  const crlf = code.includes('\r\n') && !code.replaceAll('\r\n', '').includes('\n');
  const semantic = effectiveMode === 'standard' || effectiveMode === 'full';
  const availableOperations = effectiveMode === 'full' ? Object.keys(editorOperations) as EditorOperation[] : standardOperations;
  const action = availableOperations.some(key => key === operation) ? operation : 'completion';
  const intelligence = useMemo(() => editorIntelligence(language, effectiveMode, automatic, parameters, showAssistance,
    setDiagnostics, () => setProblemsOpen(true), setQuickFixReport, () => setQuickFixesOpen(true),
    setOutline, () => setNavigationMenuOpen(true),
    prepared => setRenameSession({ ...prepared, busy: false }),
    setJudgeState, () => setJudgeOpen(true)),
    [language, effectiveMode, automatic, parameters]);
  const extensions = useMemo(() => [
    syntax,
    spanish,
    EditorView.contentAttributes.of({
      'aria-label': `Código ${languages[language].label}`, spellcheck: 'false',
      ...(effectiveMode !== 'off' ? { 'aria-keyshortcuts': effectiveMode === 'full'
        ? 'Control+Space Control+Shift+Space Alt+PageUp Alt+PageDown Alt+Shift+H Alt+Shift+D Control+. F8 F2 F12 Shift+F12 Shift+F10 Alt+ArrowLeft Alt+ArrowRight'
        : semantic ? 'Control+Space Alt+Shift+D Control+. F8' : 'Control+Space' } : {}),
    }),
    EditorView.lineWrapping,
    EditorView.theme({ '&': { fontSize: `${font}px` } }),
    ...(showDebug ? debugGutter(togglePoint) : []),
    ...intelligence.extensions,
  ], [font, language, syntax, effectiveMode, semantic, intelligence, showDebug, togglePoint]);
  useEffect(() => {
    showAssistance(undefined);
    setDiagnostics({ kind: 'idle' });
    setQuickFixReport({ kind: 'idle' });
    setQuickFixesOpen(false);
    setOutlineOpen(false);
    setOutline({ kind: 'idle' });
    setNavigationMenuOpen(false);
    setRenameSession(undefined);
    setJudgeOpen(false);
    setJudgeState({ kind: 'idle' });
    setHistory({ back: false, forward: false });
  }, [intelligence]);
  useEffect(() => {
    if (assistance?.kind === 'review' || assistance?.kind === 'locations') review.current?.focus();
  }, [assistance]);
  useEffect(() => {
    if (!navigationMenuOpen) return;
    // Let CodeMirror finish the keyboard/pointer event before moving focus out.
    const frame = requestAnimationFrame(() => firstNavigationCommand.current?.focus());
    return () => cancelAnimationFrame(frame);
  }, [navigationMenuOpen]);
  const editorUpdated = useCallback((update: ViewUpdate) => {
    if (effectiveMode !== 'full') return;
    if (update.selectionSet || update.docChanged) setPosition(update.state.selection.main.head);
    const next = update.state.field(navigationHistory, false);
    if (next && next !== update.startState.field(navigationHistory, false)) {
      setHistory({ back: !!next.back.length, forward: !!next.forward.length });
    }
  }, [effectiveMode]);
  const sourceChanged = useCallback((value: string) => {
    onChange(crlf ? value.replaceAll('\n', '\r\n') : value);
  }, [crlf, onChange]);

  function invoke() {
    const view = editor.current;
    if (!view) return;
    if (action === 'signature' || action === 'hover') view.focus();
    if (action === 'completion' || effectiveMode === 'basic') {
      view.focus();
      startCompletion(view);
    } else if (action === 'documentSymbol') {
      openOutline();
    } else {
      void intelligence.query(view, action);
    }
  }

  function dismiss() {
    const view = editor.current;
    if (!view) return;
    closeCompletion(view);
    intelligence.dismiss(view);
    if (effectiveMode === 'full') view.dispatch({ effects: setNavigationMarks.of([]) });
    view.focus();
  }

  function locationButton(assistance: Extract<Assistance, { kind: 'locations' }>, { from, to }: NavigationRange) {
    const line = assistance.doc.lineAt(from);
    return <button type="button" className="button compact" onClick={() => {
      const view = editor.current;
      if (view) navigate(view, assistance.doc, { from, to });
    }}>Línea {line.number}, columna {from - line.from + 1}</button>;
  }

  function openOutline() {
    setOutlineOpen(true);
    const view = editor.current;
    if (view) void intelligence.query(view, 'documentSymbol');
  }

  function closeOutline() {
    setOutlineOpen(false);
    if (outline.kind === 'pending' && editor.current) intelligence.dismiss(editor.current);
    outlineToggle.current?.focus();
  }

  function locateSymbol(symbol: NavigationRange) {
    const view = editor.current;
    if (view && outline.kind === 'ready') navigate(view, outline.doc, symbol);
  }

  function consultProblems() {
    const view = editor.current;
    if (view) void intelligence.query(view, 'diagnostics');
  }

  function closeProblems() {
    setProblemsOpen(false);
    editor.current?.focus();
  }

  function consultQuickFixes() {
    const view = editor.current;
    if (view) void intelligence.query(view, 'codeaction');
  }

  function closeQuickFixes() {
    setQuickFixesOpen(false);
    if (editor.current && quickFixReport.kind === 'pending') intelligence.cancelQuickFixes(editor.current);
    editor.current?.focus();
  }

  function consultJudge() {
    const view = editor.current;
    if (view) void intelligence.query(view, 'judge');
  }

  function closeJudge() {
    setJudgeOpen(false);
    if (editor.current && judgeState.kind === 'pending') intelligence.cancelJudge(editor.current);
    editor.current?.focus();
  }

  async function previewRename(name: string) {
    const view = editor.current;
    if (!view || !renameSession || renameSession.busy) return;
    const session = renameSession;
    setRenameSession({ ...session, busy: true, error: undefined, preview: undefined });
    const outcome = await intelligence.rename(view, session.doc, session.offset, name);
    if (outcome.kind === 'ready') {
      setRenameSession({ ...session, busy: false, error: undefined, preview: outcome });
    } else if (outcome.kind === 'stale') {
      setRenameSession({ ...session, busy: false, preview: undefined, error: 'El código cambió. Solicita otra vez el renombrado.' });
    } else if (outcome.kind === 'rejected') {
      setRenameSession({ ...session, busy: false, preview: undefined, error: outcome.reason });
    } else {
      setRenameSession({ ...session, busy: false, preview: undefined, error: 'El servicio de renombrado no está disponible.' });
    }
  }

  function cancelRename() {
    if (editor.current) intelligence.cancelRename(editor.current);
    setRenameSession(undefined);
    editor.current?.focus();
  }

  function applyPreparedRename() {
    const view = editor.current;
    if (!view || !renameSession?.preview) return;
    if (applyRename(view, renameSession.doc, renameSession.preview.edits)) {
      setRenameSession(undefined);
      showAssistance(undefined);
    } else {
      setRenameSession({ ...renameSession, busy: false, error: 'El código cambió. Solicita otra vez el renombrado.' });
    }
  }

  return <div className="editor-with-assistance">
    {effectiveMode === 'off' && debugButton && <div className="editor-assistance-bar actions">{debugButton}</div>}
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
        {semantic && <button type="button" className="button compact" aria-expanded={problemsOpen}
          title="Alt+Mayús+D" onClick={() => {
            if (problemsOpen) closeProblems();
            else if (diagnostics.kind === 'ready' || diagnostics.kind === 'pending') setProblemsOpen(true);
            else consultProblems();
          }}>Problemas{diagnostics.kind === 'ready' ? ` (${diagnostics.findings.length})` : ''}</button>}
        {semantic && <button type="button" className="button compact" aria-expanded={quickFixesOpen}
          title="Ctrl+." onClick={() => {
            if (quickFixesOpen) closeQuickFixes();
            else if (quickFixReport.kind === 'ready' || quickFixReport.kind === 'pending') setQuickFixesOpen(true);
            else consultQuickFixes();
          }}>Correcciones{quickFixReport.kind === 'ready' ? ` (${quickFixReport.actions.length})` : ''}</button>}
        {semantic && <button type="button" className="button compact" aria-expanded={judgeOpen}
          onClick={() => {
            if (judgeOpen) closeJudge();
            else if (judgeState.kind === 'ready' || judgeState.kind === 'pending') setJudgeOpen(true);
            else consultJudge();
          }}>Juez{judgeState.kind === 'ready' ? ` (${judgeState.findings.length})` : ''}</button>}
        {effectiveMode === 'full' && <>
          <button type="button" className="button compact" ref={outlineToggle} aria-expanded={outlineOpen}
            onClick={outlineOpen ? closeOutline : openOutline}>Estructura</button>
          <button type="button" className="button compact" aria-expanded={navigationMenuOpen}
            onClick={() => setNavigationMenuOpen(!navigationMenuOpen)}>Navegación</button>
          <button type="button" className="button compact" disabled={!history.back}
            onClick={() => { if (editor.current) traverseHistory(editor.current, 'back'); }}>Atrás</button>
          <button type="button" className="button compact" disabled={!history.forward}
            onClick={() => { if (editor.current) traverseHistory(editor.current, 'forward'); }}>Adelante</button>
        </>}
        {debugButton}
        <span className="muted" role="status">{assistance?.kind === 'status' ? assistance.message : (
          assistance?.kind === 'locations' ? `${assistance.locations.length} ubicaciones` : ''
        )}</span>
        {assistance?.kind === 'status' && assistance.pending &&
          <button type="button" className="button compact" onClick={dismiss}>Cancelar consulta</button>}
      </div>
      {effectiveMode === 'full' && navigationMenuOpen && <section className="editor-assistance-result actions wrap"
        aria-label="Menú de navegación" onKeyDown={event => {
          if (event.key === 'Escape') {
            event.preventDefault();
            setNavigationMenuOpen(false);
            editor.current?.focus();
          }
        }}>
        {contextOperations.map((operation, index) => <button key={operation} type="button" className="button compact"
          ref={index === 0 ? firstNavigationCommand : undefined} onClick={() => {
            const view = editor.current;
            setNavigationMenuOpen(false);
            if (view) {
              view.focus();
              void intelligence.query(view, operation, operation !== 'references' && operation !== 'documentHighlight');
            }
          }}>{editorOperations[operation]}</button>)}
        <button type="button" className="button compact" onClick={() => {
          const view = editor.current;
          setNavigationMenuOpen(false);
          if (view) {
            view.focus();
            void intelligence.query(view, 'prepareRename');
          }
        }}>Renombrar símbolo (F2)</button>
      </section>}
      {effectiveMode === 'full' && outlineOpen && <EditorOutline report={outline} go={locateSymbol}
        refresh={openOutline} close={closeOutline} />}
      {effectiveMode === 'full' && outline.kind === 'ready' && <EditorBreadcrumbs symbols={outline.symbols}
        offset={position} go={locateSymbol} />}
      {effectiveMode === 'full' && renameSession && <EditorRename key={`${renameSession.preparation.from}:${renameSession.preparation.to}`}
        language={language} doc={renameSession.doc} preparation={renameSession.preparation}
        preview={renameSession.preview} busy={renameSession.busy} error={renameSession.error}
        onCancel={cancelRename} onPreview={name => void previewRename(name)}
        onBack={() => setRenameSession(session => session ? { ...session, preview: undefined, error: undefined } : session)}
        onApply={applyPreparedRename} />}
      {semantic && problemsOpen && <EditorProblems report={diagnostics} refresh={consultProblems} close={closeProblems}
        quickFix={() => consultQuickFixes()}
        cancel={() => { if (editor.current) intelligence.cancelDiagnostics(editor.current); }}
        locate={({ from }) => {
          if (diagnostics.kind !== 'ready') return 'Ir al problema';
          const line = diagnostics.doc.lineAt(from);
          return `Línea ${line.number}, columna ${from - line.from + 1}`;
        }}
        go={range => {
          const view = editor.current;
          if (view && diagnostics.kind === 'ready' && view.state.doc === diagnostics.doc) {
            jumpToRange(view, range);
          }
        }} />}
      {semantic && quickFixesOpen && <EditorQuickFixes report={quickFixReport} refresh={consultQuickFixes}
        close={closeQuickFixes}
        cancel={() => { if (editor.current) intelligence.cancelQuickFixes(editor.current); }}
        locate={({ from }) => {
          if (quickFixReport.kind !== 'ready') return 'Ir al cambio';
          const line = quickFixReport.doc.lineAt(from);
          return `Línea ${line.number}, columna ${from - line.from + 1}`;
        }}
        apply={action => {
          const view = editor.current;
          if (!view || quickFixReport.kind !== 'ready') return false;
          const applied = applyCodeAction(view, quickFixReport.doc, action);
          if (applied) setQuickFixesOpen(false);
          return applied;
        }} />}
      {semantic && judgeOpen && <EditorJudge report={judgeState} refresh={consultJudge} close={closeJudge}
        cancel={() => { if (editor.current) intelligence.cancelJudge(editor.current); }}
        locate={({ from }) => {
          if (judgeState.kind !== 'ready') return 'Ir al hallazgo';
          const line = judgeState.doc.lineAt(from);
          return `Línea ${line.number}, columna ${from - line.from + 1}`;
        }}
        go={range => {
          const view = editor.current;
          if (view && judgeState.kind === 'ready' && view.state.doc === judgeState.doc) {
            jumpToRange(view, range);
          }
        }} />}
      {assistance && assistance.kind !== 'status' && <section className="editor-assistance-result" aria-label="Resultado de asistencia" tabIndex={0}
        onKeyDown={event => {
          if (event.key === 'Escape') {
            event.preventDefault();
            dismiss();
          }
        }}>
        <div className="actions wrap">
          <h3 ref={review} tabIndex={-1}>{assistance.kind === 'review'
            ? 'Revisar sugerencia' : editorOperations[assistance.operation]}</h3>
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
        {assistance.kind === 'locations' && (assistance.locations.length ?
          <ul>{assistance.locations.map(location => <li key={`${location.from}:${location.to}`}>
            {locationButton(assistance, location)}
          </li>)}</ul> :
          <p>No se encontraron ubicaciones en este archivo.
            {(assistance.operation === 'references' || assistance.operation === 'documentHighlight') &&
              ' Si hay más de 80 referencias, se omite el conjunto completo.'}</p>)}
      </section>}
    </>}
    <CodeMirror
      value={code.replaceAll('\r\n', '\n')}
      theme={theme}
      height="100%"
      className="editor"
      readOnly={disabled}
      extensions={extensions}
      basicSetup={{ foldGutter: false, highlightActiveLine: true, lineNumbers: true, autocompletion: false, lintKeymap: false }}
      onCreateEditor={view => { editor.current = view; }}
      onUpdate={editorUpdated}
      onChange={sourceChanged}
    />
    {showDebug && <EditorDebug language={language} code={code} sample={sample} view={editor} points={points}
      toggle={togglePoint} condition={(line, value) => setPoints(prev => ({ ...prev, [line]: value }))}
      close={closeDebug}/>}
  </div>;
}
