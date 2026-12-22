import { useEffect, useId, useRef, useState } from 'react';
import { diagnosticNames, diagnosticSource } from './editorDiagnostics';
import type { CodeAction, QuickFixReport } from './editorQuickFix';
import { describeAction } from './editorQuickFix';

type Range = { from: number; to: number };

export default function EditorQuickFixes({ report, locate, apply, close, refresh, cancel }: {
  report: QuickFixReport;
  locate: (range: Range) => string;
  apply: (action: CodeAction) => boolean;
  close: () => void;
  refresh: () => void;
  cancel: () => void;
}) {
  const [rejected, setRejected] = useState(false);
  const heading = useRef<HTMLHeadingElement>(null);
  const panelId = useId();
  useEffect(() => { heading.current?.focus(); }, []);
  const actions = report.kind === 'ready' ? report.actions : [];
  return <section className="editor-assistance-result editor-quickfixes"
    aria-label="Correcciones"
    onKeyDown={event => {
      if (event.key === 'Escape') {
        event.preventDefault();
        close();
      }
    }}>
    <div className="actions wrap">
      <h3 ref={heading} tabIndex={-1}>Correcciones</h3>
      <button type="button" className="button compact" onClick={close}>Cerrar correcciones</button>
    </div>
    <p className="muted" role="status">{report.kind === 'pending' ? 'Buscando correcciones seguras…'
      : report.kind === 'unavailable' ? report.message
      : report.kind === 'idle' ? 'Todavía no se han buscado correcciones.'
      : actions.length === 1 ? '1 corrección disponible. Revisa el cambio antes de aplicarlo.'
      : actions.length ? `${actions.length} correcciones disponibles. Revisa los cambios antes de aplicarlos.`
      : 'No hay correcciones seguras para estos diagnósticos.'}</p>
    {rejected && <p role="alert">El código cambió desde que se propuso la corrección. Solicítala de nuevo.</p>}
    {report.kind === 'pending' &&
      <button type="button" className="button compact" onClick={cancel}>Cancelar búsqueda</button>}
    {(report.kind === 'idle' || report.kind === 'unavailable') &&
      <button type="button" className="button compact" onClick={refresh}>Buscar correcciones</button>}
    {actions.length > 0 && <ul className="editor-quickfix-list">
      {actions.map((action, index) => <li key={index}>
        <p className="muted">
          <strong data-severity={action.diagnostic.severity}>{diagnosticNames[action.diagnostic.severity]}</strong>
          {' · '}{locate(action.diagnostic)} · {diagnosticSource(action.diagnostic)}
        </p>
        <p>{action.diagnostic.message}</p>
        <div className="actions wrap">
          <strong id={`${panelId}-title-${index}`}>{action.title}</strong>
          {action.preferred && <span className="muted">Recomendada</span>}
          <button type="button" className="button compact"
            aria-describedby={`${panelId}-title-${index}`}
            onClick={() => {
              if (apply(action)) setRejected(false);
              else setRejected(true);
            }}>Aplicar: {action.title}</button>
        </div>
        <ul className="editor-quickfix-preview">
          {action.edits.map((edit, editIndex) => <li key={editIndex}>
            <span className="muted">{locate(edit)}</span>
            <pre aria-label="Antes">{edit.expected || '(sin texto)'}</pre>
            <pre aria-label="Después">{edit.insert || '(eliminar)'}</pre>
          </li>)}
        </ul>
        <span className="visually-hidden" id={`${panelId}-desc-${index}`}>{describeAction(action)}</span>
      </li>)}
    </ul>}
  </section>;
}
