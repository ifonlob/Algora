import { useEffect, useRef, useState } from 'react';
import type { Text } from '@uiw/react-codemirror';
import { validateRenameName } from './editorRefactoring';
import type { PrepareRename, RenameEdit } from './editorRefactoring';
import type { Language } from './types';

const kindLabels: Record<string, string> = {
  variable: 'variable', parameter: 'parámetro', field: 'campo', method: 'método',
  function: 'función', class: 'tipo', typeParameter: 'parámetro de tipo', enumConstant: 'constante de enumeración',
  constructor: 'constructor', macro: 'macro', namespace: 'espacio de nombres', unknown: 'símbolo',
};

export default function EditorRename({ language, doc, preparation, preview, busy, error, onCancel, onPreview, onBack, onApply }: {
  language: Language; doc: Text; preparation: PrepareRename;
  preview?: { name: string; edits: RenameEdit[] }; busy: boolean; error?: string;
  onCancel: () => void; onPreview: (name: string) => void; onBack: () => void; onApply: () => void;
}) {
  const [name, setName] = useState(preparation.name);
  const input = useRef<HTMLInputElement>(null);
  const applyButton = useRef<HTMLButtonElement>(null);
  const heading = useRef<HTMLHeadingElement>(null);
  const validation = preview ? undefined : validateRenameName(language, name, preparation.name);

  useEffect(() => {
    if (preview) applyButton.current?.focus();
    else {
      input.current?.focus();
      input.current?.select();
    }
  }, [preview]);

  return <section className="editor-assistance-result editor-rename" role="dialog" aria-labelledby="editor-rename-title"
    onKeyDown={event => {
      if (event.key === 'Escape') {
        event.preventDefault();
        onCancel();
      }
    }}>
    <div className="actions wrap">
      <h3 id="editor-rename-title" ref={heading} tabIndex={-1}>Renombrar {kindLabels[preparation.kind]}</h3>
      <button type="button" className="button compact" onClick={onCancel}>Cancelar</button>
    </div>
    {preview ? <>
      <p role="status">Se renombrará <strong>{preparation.name}</strong> a <strong>{preview.name}</strong> en{' '}
        {preview.edits.length} {preview.edits.length === 1 ? 'ubicación' : 'ubicaciones'} de este archivo.</p>
      <ol>
        {preview.edits.map(edit => {
          const line = doc.lineAt(edit.from);
          return <li key={`${edit.from}:${edit.to}`}>
            <strong>Línea {line.number}, columna {edit.from - line.from + 1}</strong>{' '}
            <span><del>{doc.sliceString(edit.from, edit.to)}</del> → <ins>{preview.name}</ins></span>
          </li>;
        })}
      </ol>
      {error && <p role="alert">{error}</p>}
      <div className="actions wrap">
        <button type="button" className="button compact" disabled={busy} onClick={onBack}>Cambiar nombre</button>
        <button type="button" className="button primary compact" ref={applyButton} disabled={busy} onClick={onApply}>
          {busy ? 'Comprobando…' : 'Aplicar renombrado'}
        </button>
      </div>
    </> : <form onSubmit={event => {
        event.preventDefault();
        if (!busy && !validation) onPreview(name);
      }}>
      <label htmlFor="editor-rename-name">Nuevo nombre para «{preparation.name}»</label>
      <input id="editor-rename-name" ref={input} value={name} disabled={busy} autoComplete="off" spellCheck={false}
        aria-invalid={Boolean(validation || error)} aria-describedby="editor-rename-help editor-rename-error"
        onChange={event => setName(event.target.value)} />
      <p id="editor-rename-help" className="muted">
        Solo se muestra una vista previa. Nada cambia hasta que confirmes la aplicación.
      </p>
      {(validation || error) && <p id="editor-rename-error" role="alert">{validation || error}</p>}
      {busy && <p role="status">Consultando el análisis semántico…</p>}
      <div className="actions wrap">
        <button type="submit" className="button primary compact" disabled={busy || Boolean(validation)}>
          {busy ? 'Consultando…' : 'Previsualizar'}
        </button>
      </div>
    </form>}
  </section>;
}
