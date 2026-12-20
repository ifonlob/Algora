import { useEffect, useRef } from 'react';
import type { DocumentSymbol, OutlineReport } from './editorNavigation';

type OutlineNode = { symbol: DocumentSymbol; children: OutlineNode[] };
type SymbolLink = (symbol: DocumentSymbol) => void;

function contains(parent: DocumentSymbol, child: DocumentSymbol) {
  return parent.start <= child.start && child.end <= parent.end &&
    (parent.start < child.start || child.end < parent.end);
}

function symbolTree(symbols: DocumentSymbol[]) {
  const roots: OutlineNode[] = [];
  const nodes = new Map<number, OutlineNode>();
  for (const symbol of symbols) nodes.set(symbol.from, { symbol, children: [] });
  for (const node of nodes.values()) {
    const parent = node.symbol.parent === undefined ? undefined : nodes.get(node.symbol.parent);
    if (parent && contains(parent.symbol, node.symbol)) parent.children.push(node);
    else roots.push(node);
  }
  return roots;
}

export function EditorBreadcrumbs({ symbols, offset, go }: {
  symbols: DocumentSymbol[]; offset: number; go: SymbolLink;
}) {
  const path: DocumentSymbol[] = [];
  let level = symbolTree(symbols);
  while (level.length) {
    const match = level.find(({ symbol }) => symbol.start <= offset && offset < symbol.end);
    if (!match) break;
    path.push(match.symbol);
    level = match.children;
  }
  if (!path.length) return null;
  return <nav aria-label="Ruta semántica" className="editor-breadcrumbs">
    <ol>{path.map(symbol => <li key={symbol.from}>
      <button type="button" className="button compact" onClick={() => go(symbol)}>{symbol.name}</button>
    </li>)}</ol>
  </nav>;
}

function SymbolList({ nodes, go, locate }: {
  nodes: OutlineNode[]; go: SymbolLink; locate: (symbol: DocumentSymbol) => string;
}) {
  return <ul>{nodes.map(({ symbol, children }) => (
    <li key={symbol.from}>
      <button type="button" className="button compact" onClick={() => go(symbol)}>
        {symbol.name} <span className="muted">· {locate(symbol)}</span>
      </button>
      {!!children.length && <SymbolList nodes={children} go={go} locate={locate} />}
    </li>
  ))}</ul>;
}

export default function EditorOutline({ report, go, refresh, close }: {
  report: OutlineReport; go: SymbolLink; refresh: () => void; close: () => void;
}) {
  const closeButton = useRef<HTMLButtonElement>(null);
  const opened = useRef(false);
  useEffect(() => {
    if (opened.current || report.kind === 'pending') return;
    const origin = document.activeElement;
    const frame = requestAnimationFrame(() => {
      opened.current = true;
      if (document.activeElement === origin) closeButton.current?.focus();
    });
    return () => cancelAnimationFrame(frame);
  }, [report.kind]);
  return <section className="editor-assistance-result editor-outline" aria-label="Estructura del documento"
    onKeyDown={event => {
      if (event.key === 'Escape') { event.preventDefault(); close(); }
    }}>
    <div className="actions wrap">
      <h3>Estructura del documento</h3>
      <button ref={closeButton} type="button" className="button compact" onClick={close}>Cerrar estructura</button>
    </div>
    {report.kind === 'pending' && <p role="status">Buscando símbolos del documento…</p>}
    {report.kind === 'ready' && report.symbols.length === 80 &&
      <p role="status">Se muestran los primeros 80 símbolos. Puede haber más.</p>}
    {report.kind === 'unavailable' && <p role="status">No se pudo consultar la estructura.</p>}
    {(report.kind === 'idle' || report.kind === 'unavailable') &&
      <button type="button" className="button compact" onClick={refresh}>Buscar símbolos</button>}
    {report.kind === 'ready' && (report.symbols.length ?
      <SymbolList nodes={symbolTree(report.symbols)} go={go} locate={symbol => `Línea ${report.doc.lineAt(symbol.from).number}`} /> :
      <p>No se encontraron símbolos en este archivo.</p>)}
  </section>;
}
