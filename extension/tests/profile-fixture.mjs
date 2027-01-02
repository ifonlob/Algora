import { randomBytes } from 'node:crypto';

export const challenge = () => Response.json({ challenge: randomBytes(32).toString('base64url') });

// Doble del único almacén IDB. Clona CryptoKey reales y aplica escrituras al commit.
export function profileStorage() {
  const local = new Map();
  const db = {
    records: [],
    open() {
      const request = { result: db };
      queueMicrotask(() => request.onsuccess());
      return request;
    },
    close() {},
    transaction(name, mode) {
      let staged = structuredClone(db.records);
      const tx = {
        objectStore: () => ({
          getAll: () => ({ result: staged }),
          clear: () => { staged = []; },
          add: (value) => staged.push(structuredClone(value)),
        }),
      };
      queueMicrotask(() => {
        if (db.fail === mode) return tx.onabort();
        if (mode === 'readwrite') db.records = staged;
        tx.oncomplete();
      });
      return tx;
    },
  };
  return { db, local };
}

export async function seedProfile({ db, local }) {
  const profileId = crypto.randomUUID();
  const keys = await crypto.subtle.generateKey('Ed25519', false, ['sign', 'verify']);
  db.records = [{ id: 1, ...keys, profileId, pending: false }];
  local.set('profile:v1', { version: 1, profileId });
}
