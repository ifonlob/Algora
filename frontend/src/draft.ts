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

export function useDraft(id: number, generation: string, initial: Draft, template: string, review: boolean,
  reviewSessionId?: string | null) {
  const { language } = initial;
  // El prefijo original de Java sigue encontrando los respaldos anteriores al cambio de nombre.
  const namespace = language === 'JAVA' ? '' : `${language}:`;
  // Fase C (AUDITORIA-ASTRA): el respaldo de repaso se aísla por sesión. Sin sesión
  // conocida no se lee ningún respaldo (ni el de esta pestaña recargada) y no se
  // persiste ninguno recuperable: el editor empieza en la plantilla.
  const knowsReviewSession = !review || !!reviewSessionId;
  const modeSegment = review ? `repaso:${reviewSessionId ?? 'sin-sesion'}` : 'practica';
  const prefix = `retolab:draft:${generation}:${id}:${namespace}${modeSegment}:`;
  const key = prefix + tabId;
  const [backup] = useState(() => knowsReviewSession ? stored<Recovery | null>(key, null)
    ?? (previousTabId ? stored<Recovery | null>(prefix + previousTabId, null) : null) : null);
  const [recoveries] = useState(() => knowsReviewSession
    ? otherRecoveries(prefix, key).filter(item => item.code !== initial.code) : []);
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
    if (!knowsReviewSession) { if (active.current) setBackedUp(false); return; }
    const success = writeStored(key, { version: base.current, code: source, at: Date.now() });
    if (active.current) setBackedUp(success);
  }, [key, knowsReviewSession]);

  // Al cerrar con éxito un repaso se descarta su respaldo (todas las pestañas de
  // ESTA sesión y este lenguaje); nunca se mezcla con el siguiente repaso.
  const discardLocalBackup = useCallback(() => {
    try {
      for (const item of Object.keys(localStorage)) if (item.startsWith(prefix)) clear(item);
    } catch { /* El almacenamiento puede estar desactivado. */ }
    clear(key);
  }, [key, prefix]);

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
    discardLocalBackup, version: base.current };
}

export interface LocalBackupItem {
  key: string;
  problem: number | null;
  language: Language | null;
  mode: 'practica' | 'repaso' | null;
  sessionId: string | null;
  generation: string | null;
  code: string | null;
  version: string | null;
  languagePreference: string | null;
  at: number | null;
}

const draftKeyPattern = /^retolab:draft:([^:]+):(\d+):(?:(C|CPP):)?(practica|repaso)(?::([^:]+))?:/;
const languageKeyPattern = /^retolab:language:([^:]+):(\d+):(practica|repaso)$/;

/** Respaldos locales vivos (borradores y preferencias de lenguaje), sin archivar. */
export function collectLocalBackups(): LocalBackupItem[] {
  try {
    return Object.keys(localStorage).flatMap((key): LocalBackupItem[] => {
      const draft = draftKeyPattern.exec(key);
      if (draft) {
        const item = stored<Recovery | null>(key, null);
        return [{
          key, generation: draft[1] ?? null, problem: Number(draft[2]), language: (draft[3] ?? 'JAVA') as Language,
          mode: draft[4] as LocalBackupItem['mode'],
          sessionId: draft[4] === 'repaso' ? draft[5] ?? null : null,
          code: item && typeof item.code === 'string' ? item.code : null,
          version: item?.version ?? null, languagePreference: null,
          at: item && Number.isFinite(item.at) ? item.at : null,
        }];
      }
      const language = languageKeyPattern.exec(key);
      if (language) {
        const preference = stored<unknown>(key, null);
        return [{
          key, generation: language[1] ?? null, problem: Number(language[2]), language: null,
          mode: language[3] as LocalBackupItem['mode'], sessionId: null, code: null, version: null,
          languagePreference: typeof preference === 'string' ? preference : null, at: null,
        }];
      }
      return [];
    });
  } catch { return []; }
}

/**
 * Fase D (AUDITORIA-ASTRA): mueve los respaldos recogidos bajo
 * `retolab:archive:` para que no se carguen en la nueva generación, sin
 * borrarlos. Solo debe llamarse tras un restore con éxito.
 */
export function archiveLocalBackups(items: LocalBackupItem[]): LocalBackupItem[] {
  const archivedAt = Date.now();
  const moved: LocalBackupItem[] = [];
  for (const item of items) {
    try {
      const archiveKey = `retolab:archive:${archivedAt}:${item.key}`;
      localStorage.setItem(archiveKey, JSON.stringify({ ...item, archivedAt }));
      localStorage.removeItem(item.key);
      moved.push(item);
    } catch { /* Si no se puede archivar, la clave original se conserva. */ }
  }
  return moved;
}

export function archivedLocalBackups(): LocalBackupItem[] {
  try {
    return Object.keys(localStorage)
      .filter(key => key.startsWith('retolab:archive:'))
      .flatMap(key => {
        const item = stored<(LocalBackupItem & { archivedAt?: number }) | null>(key, null);
        return item && typeof item.key === 'string' ? [item] : [];
      })
      .sort((a, b) => (a.at ?? 0) - (b.at ?? 0));
  } catch { return []; }
}

/** Limpieza local completa, reservada al borrado explícito de datos personales. */
export function clearStoredBackups() {
  try {
    for (const key of Object.keys(localStorage)) {
      if (key.startsWith('retolab:draft:') || key.startsWith('retolab:language:') || key.startsWith('retolab:archive:')) {
        localStorage.removeItem(key);
      }
    }
  } catch { /* El navegador puede impedir el acceso al almacenamiento. */ }
}

export function browserDrafts() {
  try {
    return collectLocalBackups().flatMap(item => item.code !== null && item.at !== null && item.language
      ? [{ version: item.version, code: item.code, at: item.at, key: item.key, problem: item.problem ?? 0,
          language: item.language, review: item.mode === 'repaso' }] : [])
      .sort((a, b) => b.at - a.at);
  } catch { return []; }
}
