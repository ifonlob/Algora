import { useCallback, useEffect, useState } from 'react';

import { ApiError } from './apiError';
import { EditorQueue } from './editorQueue';
export { ApiError };

const editor = new EditorQueue();

export async function api<T>(path: string, options: {
  method?: string; data?: unknown; generation?: string; preferencesVersion?: string; signal?: AbortSignal;
} = {}): Promise<T> {
  const headers: Record<string, string> = { 'X-RetoLab': '1' };
  if (options.generation) headers['X-RetoLab-Workspace'] = options.generation;
  if (options.preferencesVersion) headers['X-RetoLab-Preferences-Version'] = options.preferencesVersion;
  if (options.data !== undefined) headers['Content-Type'] = 'application/json';
  const body = options.data === undefined ? undefined : JSON.stringify(options.data);
  const method = options.method ?? 'GET';
  const send = (signal?: AbortSignal) => request<T>(path, { method, headers, body, signal, cache: 'no-store' });
  if (path === '/editor/analyze' && method === 'POST' && options.signal && body) {
    const operation = (options.data as { operation?: string } | null)?.operation;
    return editor.submit(JSON.stringify(headers) + body, operation === 'diagnostics' || operation === 'hover',
      options.signal, send) as Promise<T>;
  }
  return send(options.signal);
}

async function request<T>(path: string, init: RequestInit): Promise<T> {
  const response = await fetch(`/api/v1${path}`, init);
  if (!response.ok) {
    const problem = await response.json().catch(() => null);
    throw new ApiError(problem?.detail ?? 'Algora no respondió. Comprueba la conexión y vuelve a intentarlo.',
      response.status, problem?.code);
  }
  const raw = await response.text();
  return raw ? JSON.parse(raw) as T : null as T;
}

export function message(error: unknown): string {
  return error instanceof ApiError ? error.message : 'No se pudo conectar con Algora. Vuelve a intentarlo.';
}

export function useRemote<T>(path: string | null) {
  const [request, setRequest] = useState(0);
  const [result, setResult] = useState<{ path: string; request: number; value?: T; error?: string }>();
  const reload = useCallback(() => setRequest(n => n + 1), []);
  useEffect(() => {
    if (!path) return;
    const controller = new AbortController();
    api<T>(path, { signal: controller.signal }).then(value => {
      if (!controller.signal.aborted) setResult({ path, request, value });
    }, error => {
        if (!controller.signal.aborted) setResult({ path, request, error: message(error) });
      });
    return () => controller.abort();
  }, [path, request]);
  return {
    value: result?.path === path ? result.value : undefined,
    error: result?.path === path ? result.error : undefined,
    loading: !!path && (result?.path !== path || result.request !== request),
    reload,
  };
}

export function stored<T>(key: string, fallback: T, area: Storage = localStorage): T {
  try {
    const value = area.getItem(key);
    return value == null ? fallback : JSON.parse(value) as T;
  } catch {
    return fallback;
  }
}

export function writeStored(key: string, value: unknown, area: Storage = localStorage): boolean {
  try {
    area.setItem(key, JSON.stringify(value));
    return true;
  } catch {
    return false;
  }
}

export function download(name: string, text: string, type = 'text/plain;charset=utf-8') {
  const url = URL.createObjectURL(new Blob([text], { type }));
  const link = document.createElement('a');
  link.href = url;
  link.download = name;
  link.click();
  window.setTimeout(() => URL.revokeObjectURL(url), 1000);
}
