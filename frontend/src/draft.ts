import { useCallback, useEffect, useRef, useState } from 'react';
import { api, ApiError, message, stored, writeStored } from './api';
import type { Draft, Language } from './types';

type Recovery = { version: string | null; code: string; at: number };
type SaveState = 'clean' | 'pending' | 'saving' | 'saved' | 'local' | 'error' | 'conflict' | 'changed';

const tabKey = 'retolab:draft-tab';
const previousTabId = stored(tabKey, '', sessionStorage);
const tabId = crypto.randomUUID();
writeStored(tabKey, tabId, sessionStorage);

function clear(key: string) {
  try { localStorage.removeItem(key); } catch { /* El almacenamiento puede estar desactivado. */ }
}

function otherRecoveries(prefix: string, key: string): Recovery[] {
  try {
    return Object.keys(localStorage).filter(item => item.startsWith(prefix) && item !== key)
      .map(item => stored<Recovery | null>(item, null)).filter((item): item is Recovery => !!item && typeof item.code === 'string')
      .sort((a, b) => b.at - a.at);
  } catch { return []; }
}

export function useDraft(id: number, generation: string, initial: Draft, template: string, review: boolean) {
  const { language } = initial;
  // El prefijo original de Java sigue encontrando los respaldos anteriores al cambio de nombre.
  const namespace = language === 'JAVA' ? '' : `${language}:`;
  const prefix = `retolab:draft:${generation}:${id}:${namespace}${review ? 'repaso' : 'practica'}:`;
  const key = prefix + tabId;
  const [backup] = useState(() => stored<Recovery | null>(key, null)
    ?? (previousTabId ? stored<Recovery | null>(prefix + previousTabId, null) : null));
  const [recoveries] = useState(() => otherRecoveries(prefix, key).filter(item => item.code !== initial.code));
  const [code, setCode] = useState(backup?.code ?? (review ? null : initial.code) ?? template);
  const initialConflict = !review && backup && backup.version !== initial.version && backup.code !== initial.code;
  const [state, setState] = useState<SaveState>(initialConflict ? 'conflict' :
    backup && backup.code !== initial.code ? review ? 'local' : 'pending' : initial.code === null || review ? 'clean' : 'saved');
  const [server, setServer] = useState<Draft | null>(initialConflict ? initial : null);
  const [failure, setFailure] = useState('');
  const [backedUp, setBackedUp] = useState(true);
  const value = useRef(code);
  const base = useRef(initialConflict ? backup.version : initial.version);
  const lastSaved = useRef(review ? null : initial.code);
  const inFlight = useRef(false);
  const copiedRecovery = useRef(false);
  const active = useRef(true);
  const path = `/problems/${id}/draft`;
  const readPath = language === 'JAVA' ? path : `${path}?language=${language}`;

  const persist = useCallback((source: string) => {
    const success = writeStored(key, { version: base.current, code: source, at: Date.now() });
    if (active.current) setBackedUp(success);
  }, [key]);

  useEffect(() => {
    active.current = true;
    return () => { active.current = false; };
  }, []);

  useEffect(() => {
    if (!copiedRecovery.current && backup && (review || backup.code !== initial.code)) persist(value.current);
    copiedRecovery.current = true;
  }, [backup, initial.code, persist, review]);

  const save = useCallback(async () => {
    if (review || inFlight.current || state === 'conflict' || state === 'changed') return;
    if (lastSaved.current === value.current) {
      clear(key); setState('saved'); return;
    }
    const snapshot = value.current;
    inFlight.current = true;
    setState('saving');
    try {
      const saved = await api<Draft>(path, { method: 'PUT', generation, data: { version: base.current, code: snapshot, language } });
      base.current = saved.version;
      lastSaved.current = saved.code;
      if (value.current === snapshot) {
        for (const candidate of [key, prefix + previousTabId]) {
          if (stored<Recovery | null>(candidate, null)?.code === snapshot) clear(candidate);
        }
      } else {
        persist(value.current);
      }
      if (active.current) {
        setState(value.current === snapshot ? 'saved' : 'pending');
        setFailure('');
      }
    } catch (issue) {
      if (active.current) {
        if (issue instanceof ApiError && issue.code === 'borrador_en_conflicto') {
          setState('conflict');
          try { setServer(await api<Draft>(readPath)); } catch (secondary) { setFailure(message(secondary)); }
        } else {
          setState(issue instanceof ApiError && issue.code === 'espacio_cambiado' ? 'changed' : 'error');
          setFailure(message(issue));
        }
      }
    } finally { inFlight.current = false; }
  }, [generation, key, language, path, persist, prefix, readPath, review, state]);

  useEffect(() => {
    if (state !== 'pending') return;
    const timer = window.setTimeout(() => void save(), 650);
    return () => window.clearTimeout(timer);
  }, [code, save, state]);

  function edit(next: string) {
    value.current = next;
    setCode(next);
    persist(next);
    if (review) setState('local');
    else if (!inFlight.current && state !== 'conflict' && state !== 'changed') setState('pending');
  }

  function install(draft: Draft) {
    base.current = draft.version;
    lastSaved.current = draft.code;
    value.current = draft.code ?? template;
    setCode(value.current);
    setServer(null);
    setFailure('');
    clear(key);
    setState(draft.code === null ? 'clean' : 'saved');
  }

  function keepMine() {
    if (!server) return;
    base.current = server.version;
    lastSaved.current = server.code;
    setServer(null);
    persist(value.current);
    setState('pending');
  }

  function recover(item: Recovery) {
    if (inFlight.current) return;
    edit(item.code);
    if (!review && item.version !== base.current && item.code !== lastSaved.current) {
      setServer({ version: base.current, code: lastSaved.current, updatedAt: null, language });
      setState('conflict');
    }
  }

  return { code, value, state, server, failure, backedUp, recoveries, edit, save, install, keepMine, recover,
    version: base.current };
}

export function browserDrafts() {
  try {
    return Object.keys(localStorage).flatMap(key => {
      const match = /^retolab:draft:[^:]+:(\d+):(?:(C|CPP):)?(repaso|practica):/.exec(key);
      if (!match) return [];
      const item = stored<Recovery | null>(key, null);
      return item && typeof item.code === 'string' && Number.isFinite(item.at)
        ? [{ ...item, key, problem: Number(match[1]), language: (match[2] ?? 'JAVA') as Language, review: match[3] === 'repaso' }] : [];
    }).sort((a, b) => b.at - a.at);
  } catch { return []; }
}
