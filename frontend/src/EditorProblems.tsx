import { useEffect, useId, useRef, useState } from 'react';
import { diagnosticNames, diagnosticSource } from './editorDiagnostics';
import type { DiagnosticReport, EditorDiagnostic } from './editorDiagnostics';

type Range = { from: number; to: number };
type Severity = EditorDiagnostic['severity'];
const severities: readonly Severity[] = ['error', 'warning', 'info', 'hint'];
const labels = { error: 'Errores', warning: 'Advertencias', info: 'Información', hint: 'Indicaciones' };

export default function EditorProblems({ report, locate, go, close, refresh, cancel, quickFix }: {
  report: DiagnosticReport; locate: (range: Range) => string; go: (range: Range) => void;
  close: () => void; refresh: () => void; cancel: () => void;
  quickFix?: (entry: EditorDiagnostic) => void;
}) {
  const [filter, setFilter] = useState<Severity | 'all'>('all');
  const panelId = useId();
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => { heading.current?.focus(); }, []);
  const findings = report.kind === 'ready' ? report.findings : [];
  const counts = { error: 0, warning: 0, info: 0, hint: 0 };
  for (const entry of findings) counts[entry.severity]++;
  const visible = filter === 'all' ? findings : findings.filter(entry => entry.severity === filter);
  return <section className="editor-assistance-result editor-problems" aria-label="Problemas"
    onKeyDown={event => {
      if (event.key === 'Escape') {
        event.preventDefault();
        close();
      }
    }}>
    <div className="actions wrap">
      <h3 ref={heading} tabIndex={-1}>Problemas</h3>
      <select aria-label="Filtrar por severidad" value={filter}
        onChange={event => setFilter(event.target.value as Severity | 'all')}>
        <option value="all">Todos ({findings.length})</option>
        {severities.map(severity => <option key={severity} value={severity}>
          {labels[severity]} ({counts[severity]})
        </option>)}
      </select>
      <button type="button" className="button compact" onClick={close}>Cerrar problemas</button>
    </div>
    <p className="muted" role="status">{report.kind === 'pending' ? 'Analizando el documento…'
      : report.kind === 'unavailable' ? report.message
      : report.kind === 'idle' ? 'Esta versión todavía no se ha analizado.'
      : !findings.length ? 'No se encontraron diagnósticos.'
      : severities.map(severity => `${labels[severity]}: ${counts[severity]}`).join(' · ')}</p>
    {report.kind === 'pending' &&
      <button type="button" className="button compact" onClick={cancel}>Cancelar análisis</button>}
    {(report.kind === 'idle' || report.kind === 'unavailable') &&
      <button type="button" className="button compact" onClick={refresh}>Consultar diagnósticos</button>}
    {findings.length > 0 && !visible.length && <p>No hay problemas con esta severidad.</p>}
    {visible.length > 0 && <ul className="editor-problem-list">
      {visible.map((entry, index) => <li key={`${entry.from}-${entry.to}-${entry.code}-${index}`}>
        <div className="actions wrap">
          <strong id={`${panelId}-severity-${index}`} data-severity={entry.severity}>
            {diagnosticNames[entry.severity]}
          </strong>
          {entry.context && <span className="muted">Código incompleto</span>}
          <span className="muted" id={`${panelId}-source-${index}`}>{diagnosticSource(entry)}</span>
          <button type="button" className="button compact"
            aria-describedby={`${panelId}-severity-${index} ${panelId}-message-${index} ${panelId}-source-${index}`}
            onClick={() => go(entry)}>{locate(entry)}</button>
          {quickFix && <button type="button" className="button compact"
            aria-describedby={`${panelId}-severity-${index} ${panelId}-message-${index} ${panelId}-source-${index}`}
            onClick={() => quickFix(entry)}>Correcciones</button>}
        </div>
        <p id={`${panelId}-message-${index}`}>{entry.message}</p>
        {entry.related.length > 0 && <ul className="editor-problem-related">
          {entry.related.map(({ message, range }, noteIndex) => <li key={noteIndex}>
            <p id={`${panelId}-note-${index}-${noteIndex}`}>{message}</p>
            {range && <button type="button" className="button compact"
              aria-describedby={`${panelId}-note-${index}-${noteIndex}`} onClick={() => go(range)}>
              {locate(range)}
            </button>}
          </li>)}
        </ul>}
      </li>)}
    </ul>}
  </section>;
}
