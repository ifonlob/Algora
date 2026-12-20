import type { Text } from '@uiw/react-codemirror';

export type JudgeFinding = {
  from: number; to: number; severity: 'error' | 'warning';
  category: 'incompatible' | 'recommendation'; rule: string; message: string; url: string;
};
export type JudgeReport =
  | { kind: 'idle' | 'pending' }
  | { kind: 'unavailable'; message: string }
  | { kind: 'ready'; doc: Text; findings: JudgeFinding[] };

const profile = 'aceptaelreto-public-v1';

function record(value: unknown): Record<string, unknown> | undefined {
  return value && typeof value === 'object' && !Array.isArray(value)
    ? value as Record<string, unknown> : undefined;
}

function boundary(code: string, value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0 && value <= code.length
    && !(value > 0 && value < code.length && code.charAt(value - 1) === '\r')
    && !(/[\uD800-\uDBFF]/.test(code.charAt(value - 1)) && /[\uDC00-\uDFFF]/.test(code.charAt(value)))
    && !(value > 0 && /[\uD800-\uDBFF]/.test(code.charAt(value - 1)));
}

export function readJudgeFindings(payload: unknown, code: string): JudgeFinding[] | undefined {
  if (!Array.isArray(payload) || payload.length > 80) return undefined;
  const found: JudgeFinding[] = [];
  const seen = new Set<string>();
  for (const raw of payload) {
    const item = record(raw);
    if (!item || item.source !== 'aceptaelreto' || item.profile !== profile
      || !boundary(code, item.from) || !boundary(code, item.to) || item.from > item.to
      || (item.severity !== 'error' && item.severity !== 'warning')
      || (item.severity === 'error' && item.category !== 'incompatible')
      || (item.severity === 'warning' && item.category !== 'recommendation')
      || typeof item.rule !== 'string' || !/^JUDGE-(JAVA|C|CPP)-[A-Z-]+$/.test(item.rule)
      || typeof item.message !== 'string' || !item.message.trim() || item.message.length > 500
      || typeof item.url !== 'string' || item.url.length > 200 || /[\s\u0000-\u001F]/.test(item.url)
      || !item.url.startsWith('https://aceptaelreto.com/')) continue;
    const key = `${item.from}:${item.to}:${item.rule}`;
    if (seen.has(key)) continue;
    seen.add(key);
    found.push({
      from: item.from, to: item.to, severity: item.severity as JudgeFinding['severity'],
      category: item.category as JudgeFinding['category'],
      rule: item.rule, message: item.message, url: item.url,
    });
  }
  return found.sort((a, b) => a.from - b.from || a.to - b.to);
}
