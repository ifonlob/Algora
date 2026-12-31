import { useEffect, useId, useRef } from 'react';
import { isAutonomousDesktop, openExternalUrl } from './desktopRuntime';
import type { JudgeReport } from './editorJudge';

type Range = { from: number; to: number };

export default function EditorJudge({ report, locate, go, close, refresh, cancel }: {
  report: JudgeReport; locate: (range: Range) => string; go: (range: Range) => void;
  close: () => void; refresh: () => void; cancel: () => void;
}) {
  const heading = useRef<HTMLHeadingElement>(null);
  const panelId = useId();
  useEffect(() => { heading.current?.focus(); }, []);
  useEffect(() => {
    if (report.kind !== 'ready') return;
    const active = document.activeElement;
    if (!active || active === document.body || active === heading.current) heading.current?.focus();
  }, [report.kind]);
  const findings = report.kind === 'ready' ? report.findings : [];
  const incompatible = findings.filter(finding => finding.category === 'incompatible').length;
  const recommendations = findings.length - incompatible;
  return <section className="editor-assistance-result editor-judge" aria-label="Restricciones del juez"
    onKeyDown={event => {
      if (event.key === 'Escape') {
        event.preventDefault();
        close();
      }
    }}>
    <div className="actions wrap">
      <h3 ref={heading} tabIndex={-1}>Restricciones del juez</h3>
      <button type="button" className="button compact" onClick={close}>Cerrar restricciones</button>
    </div>
    <p className="muted" role="status">{report.kind === 'pending' ? 'Comprobando las restricciones del juez…'
      : report.kind === 'unavailable' ? report.message
      : report.kind === 'idle' ? 'Esta versión todavía no se ha comprobado.'
      : !findings.length ? 'No se encontraron restricciones del juez en esta versión.'
      : `Incompatibilidades: ${incompatible} · Recomendaciones: ${recommendations}`}</p>
    {report.kind === 'ready' && findings.length > 0 &&
      <p className="muted">Sin corrección automática: estos hallazgos explican la regla, pero no cambian el código.</p>}
    {report.kind === 'pending' &&
      <button type="button" className="button compact" onClick={cancel}>Cancelar comprobación</button>}
    {(report.kind === 'idle' || report.kind === 'unavailable') &&
      <button type="button" className="button compact" onClick={refresh}>Consultar restricciones</button>}
    {findings.length > 0 && <ul className="editor-problem-list">
      {findings.map((finding, index) => <li key={`${finding.from}-${finding.to}-${finding.rule}-${index}`}>
        <div className="actions wrap">
          <strong>{finding.category === 'incompatible' ? 'Incompatible' : 'Recomendación'}</strong>
          <span className="muted">{finding.rule}</span>
          <button type="button" className="button compact"
            aria-describedby={`${panelId}-message-${index}`} onClick={() => go(finding)}>
            {locate(finding)}
          </button>
          <a href={finding.url} target="_blank" rel="noreferrer"
            onClick={event => {
              if (isAutonomousDesktop()) {
                event.preventDefault();
                void openExternalUrl(finding.url);
              }
            }}>Documentación oficial</a>
        </div>
        <p id={`${panelId}-message-${index}`}>{finding.message}</p>
      </li>)}
    </ul>}
    <p className="muted">
      Catálogo local <span className="mono">aceptaelreto-public-v1</span> según la documentación pública;
      no garantiza el veredicto exacto del servidor.
    </p>
  </section>;
}
