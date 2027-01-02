// Identidad persistente por perfil de navegador.
// Solo se guarda en chrome.storage.local (TRUSTED_CONTEXTS) la identidad opaca
// y el bloqueo por desvinculación; las claves Ed25519 no exportables viven en
// IndexedDB de la extensión. Nunca tokens de sesión ni credenciales del operador.

const DB_NAME = 'algora-profile-v1';
const STORE_NAME = 'keys';
const RECORD_ID = 1;
export const PROFILE_IDENTITY_KEY = 'profile:v1';
export const PROFILE_LOCKED_KEY = 'profile:locked:v1';

const PROFILE_ID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

function storageLocal() {
  return globalThis.chrome?.storage?.local;
}

function indexedDb() {
  return globalThis.indexedDB;
}

export function base64UrlEncode(bytes) {
  let binary = '';
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replaceAll('+', '-').replaceAll('/', '_').replace(/=+$/, '');
}

function openDb() {
  const factory = indexedDb();
  if (!factory?.open) return Promise.reject(new Error('PROFILE_STORAGE_UNAVAILABLE'));
  return new Promise((resolve, reject) => {
    const request = factory.open(DB_NAME, 1);
    request.onupgradeneeded = () => {
      const db = request.result;
      if (!db.objectStoreNames.contains(STORE_NAME)) {
        db.createObjectStore(STORE_NAME, { keyPath: 'id' });
      }
    };
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(new Error('PROFILE_STORAGE_UNAVAILABLE'));
  });
}

function runTransaction(db, mode, operation) {
  return new Promise((resolve, reject) => {
    let tx;
    try {
      tx = db.transaction(STORE_NAME, mode);
    } catch {
      reject(new Error('PROFILE_STORAGE_UNAVAILABLE'));
      return;
    }
    let result;
    try {
      result = operation(tx.objectStore(STORE_NAME));
    } catch (error) {
      reject(error);
      return;
    }
    if (result && typeof result.then === 'function') {
      result.then((value) => { tx.__value = value; }).catch(reject);
    }
    tx.oncomplete = () => resolve(tx.__value);
    tx.onabort = () => reject(new Error('PROFILE_STORAGE_UNAVAILABLE'));
    tx.onerror = () => reject(new Error('PROFILE_STORAGE_UNAVAILABLE'));
  });
}

function requestResult(request) {
  if (request && typeof request.then === 'function') return request;
  if (request && 'result' in request && typeof request.onsuccess !== 'function') {
    return Promise.resolve(request.result);
  }
  return new Promise((resolve, reject) => {
    const previous = request.onsuccess;
    request.onsuccess = () => { previous?.(); resolve(request.result); };
    request.onerror = () => reject(new Error('PROFILE_STORAGE_UNAVAILABLE'));
  });
}

async function readRecords(db) {
  let records;
  await runTransaction(db, 'readonly', (store) => {
    records = store.getAll();
  });
  const list = await requestResult(records);
  return Array.isArray(list) ? list : [];
}

async function readRecord(db) {
  const list = await readRecords(db);
  return list.find((entry) => entry?.id === RECORD_ID) ?? null;
}

async function writeRecord(db, record) {
  await runTransaction(db, 'readwrite', (store) => {
    store.put(record);
  });
}

async function deleteRecord(db, id) {
  await runTransaction(db, 'readwrite', (store) => {
    store.delete(id);
  });
}

async function clearRecords(db) {
  await runTransaction(db, 'readwrite', (store) => {
    store.clear();
  });
}

function validIdentity(value) {
  return value && typeof value === 'object'
    && value.version === 1
    && typeof value.profileId === 'string'
    && PROFILE_ID_RE.test(value.profileId)
    && Object.keys(value).length === 2;
}

function validKeyPair(record, profileId) {
  if (!record || record.profileId !== profileId) return false;
  const pub = record.publicKey;
  const priv = record.privateKey;
  return pub?.type === 'public' && pub.algorithm?.name === 'Ed25519'
    && Array.isArray(pub.usages) && pub.usages.includes('verify')
    && priv?.type === 'private' && priv.algorithm?.name === 'Ed25519'
    && priv.extractable === false
    && Array.isArray(priv.usages) && priv.usages.includes('sign');
}

export async function loadProfile() {
  const local = storageLocal();
  if (!local?.get) throw new Error('PROFILE_STORAGE_UNAVAILABLE');
  let storedIdentity = null;
  let locked = false;
  const identityData = await local.get(PROFILE_IDENTITY_KEY);
  if (validIdentity(identityData?.[PROFILE_IDENTITY_KEY])) {
    storedIdentity = identityData[PROFILE_IDENTITY_KEY].profileId;
  } else if (identityData && PROFILE_IDENTITY_KEY in identityData) {
    return { profileId: null, publicKey: null, privateKey: null, pending: false, locked: false, corrupt: true };
  }
  const lockData = await local.get(PROFILE_LOCKED_KEY);
  locked = lockData?.[PROFILE_LOCKED_KEY] === true;

  const db = await openDb();
  let records = [];
  try {
    records = await readRecords(db);
  } finally {
    db.close();
  }
  const record = records.find((entry) => entry?.id === RECORD_ID) ?? null;
  const pendingRecord = records.find((entry) => entry?.id === 2) ?? null;
  if (!storedIdentity) {
    return { profileId: null, publicKey: null, privateKey: null, pending: false, locked, corrupt: Boolean(record) };
  }
  if (!validKeyPair(record, storedIdentity)) {
    return { profileId: null, publicKey: null, privateKey: null, pending: false, locked, corrupt: true };
  }
  // Solo usa una clave candidata pendiente (id=2) si ya quedó marcada como
  // confirmed:true tras recibir HTTP 200 del servidor; una clave staged antes
  // del envío HTTP jamás sustituye a la vigente (id=1).
  const signer =
    pendingRecord?.confirmed === true && validKeyPair(pendingRecord, storedIdentity)
      ? pendingRecord
      : record;
  return {
    profileId: storedIdentity,
    publicKey: signer.publicKey,
    privateKey: signer.privateKey,
    pending: Boolean(pendingRecord),
    locked,
    corrupt: false,
  };
}

export async function createProfile() {
  const local = storageLocal();
  if (!local?.set || !indexedDb()?.open) throw new Error('PROFILE_STORAGE_UNAVAILABLE');
  const profileId = globalThis.crypto.randomUUID();
  const keys = await globalThis.crypto.subtle.generateKey('Ed25519', false, ['sign', 'verify']);
  const db = await openDb();
  try {
    await clearRecords(db);
    await writeRecord(db, {
      id: RECORD_ID, profileId, pending: false,
      publicKey: keys.publicKey, privateKey: keys.privateKey,
    });
  } finally {
    db.close();
  }
  await local.set({ [PROFILE_IDENTITY_KEY]: { version: 1, profileId } });
  return { profileId, publicKey: keys.publicKey, privateKey: keys.privateKey, pending: false, locked: false, corrupt: false };
}

export async function rotateProfile(current) {
  if (!current?.profileId || !current.privateKey) throw new Error('PROFILE_UNAVAILABLE');
  const keys = await globalThis.crypto.subtle.generateKey('Ed25519', false, ['sign', 'verify']);
  const db = await openDb();
  try {
    // La clave vigente (id=1) no se toca hasta que el servidor confirme la rotación;
    // la candidata vive en el registro id=2 con confirmed:false hasta recibir el 200.
    await writeRecord(db, {
      id: 2, profileId: current.profileId, pending: true, confirmed: false,
      publicKey: keys.publicKey, privateKey: keys.privateKey,
    });
  } finally {
    db.close();
  }
  return {
    profileId: current.profileId,
    oldPrivateKey: current.privateKey,
    newPublicKey: keys.publicKey,
    newPrivateKey: keys.privateKey,
  };
}

export async function clearPendingProfile() {
  if (!indexedDb()?.open) return;
  const db = await openDb();
  try {
    await deleteRecord(db, 2);
  } finally {
    db.close();
  }
}

export async function confirmProfileRotation(profileId) {
  const db = await openDb();
  try {
    const records = await readRecords(db);
    const pending = records.find((entry) => entry?.id === 2) ?? null;
    if (!pending || pending.profileId !== profileId) throw new Error('PROFILE_UNAVAILABLE');
    // Marcar confirmed:true antes de colapsar id=1 para tolerar interrupción tras el 200.
    await writeRecord(db, {
      id: 2, profileId, pending: true, confirmed: true,
      publicKey: pending.publicKey, privateKey: pending.privateKey,
    });
    await writeRecord(db, {
      id: RECORD_ID, profileId, pending: false,
      publicKey: pending.publicKey, privateKey: pending.privateKey,
    });
    await deleteRecord(db, 2);
  } finally {
    db.close();
  }
}

export async function clearProfileKeys() {
  const local = storageLocal();
  if (indexedDb()?.open) {
    const db = await openDb();
    try {
      await clearRecords(db);
    } finally {
      db.close();
    }
  }
  if (local?.remove) {
    await local.remove(PROFILE_IDENTITY_KEY);
  }
}

export async function setProfileLocked(locked) {
  const local = storageLocal();
  if (!local?.set) throw new Error('PROFILE_STORAGE_UNAVAILABLE');
  if (locked) {
    await local.set({ [PROFILE_LOCKED_KEY]: true });
  } else if (local.remove) {
    await local.remove(PROFILE_LOCKED_KEY);
  }
}

export async function exportPublicKey(publicKey) {
  const raw = await globalThis.crypto.subtle.exportKey('raw', publicKey);
  return base64UrlEncode(new Uint8Array(raw));
}

export async function signProfileMessage(privateKey, message) {
  const signature = await globalThis.crypto.subtle.sign(
    'Ed25519', privateKey, new TextEncoder().encode(message));
  return base64UrlEncode(new Uint8Array(signature));
}
