// Integración opcional con el shell autónomo de escritorio (Algora Desktop / Tauri 2).
// En navegador web convencional las funciones degradan al comportamiento estándar.

const ALLOWED_EXTERNAL_HOSTS = new Set([
  'aceptaelreto.com',
  'www.aceptaelreto.com',
  'github.com',
  'chromewebstore.google.com',
  'addons.mozilla.org',
]);

interface AlgoraDesktopBridge {
  readonly autonomous: boolean;
  readonly engine: string;
  readonly appId: string;
  readonly getRuntime?: () => Promise<{ autonomous: boolean; engine: string; appId: string; version: string }>;
  readonly openExternal?: (url: string) => Promise<void>;
}

declare global {
  interface Window {
    __ALGORA_DESKTOP__?: AlgoraDesktopBridge;
  }
}

export function isAutonomousDesktop(): boolean {
  return typeof window !== 'undefined'
    && window.__ALGORA_DESKTOP__?.autonomous === true
    && typeof window.__ALGORA_DESKTOP__?.openExternal === 'function';
}

export function isSafeExternalHttpsUrl(raw: string): boolean {
  if (!raw || raw.length > 2048 || /[\s\x00-\x1f\x7f]/.test(raw)) {
    return false;
  }
  try {
    const parsed = new URL(raw);
    if (parsed.protocol !== 'https:' || parsed.username !== '' || parsed.password !== '') {
      return false;
    }
    if (parsed.port !== '' && parsed.port !== '443') {
      return false;
    }
    const normalized = parsed.hostname.replace(/\.+$/, '').toLowerCase();
    return ALLOWED_EXTERNAL_HOSTS.has(normalized);
  } catch {
    return false;
  }
}

export async function openExternalUrl(raw: string): Promise<boolean> {
  if (!isSafeExternalHttpsUrl(raw)) {
    return false;
  }
  const bridge = typeof window !== 'undefined' ? window.__ALGORA_DESKTOP__ : undefined;
  if (bridge?.autonomous === true && typeof bridge.openExternal === 'function') {
    try {
      await bridge.openExternal(raw);
      return true;
    } catch {
      return false;
    }
  }
  if (typeof window !== 'undefined') {
    const opened = window.open(raw, '_blank', 'noopener,noreferrer');
    return opened !== null;
  }
  return false;
}
