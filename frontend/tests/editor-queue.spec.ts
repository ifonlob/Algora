import { expect, test } from '@playwright/test';
import { EditorQueue } from '../src/editorQueue';

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>(done => { resolve = done; });
  return { promise, resolve };
}

test('agrupa solo consultas idénticas en vuelo y cancela por consumidor @sin-runner', async () => {
  const queue = new EditorQueue();
  const first = new AbortController();
  const second = new AbortController();
  const gate = deferred<string>();
  const calls: AbortSignal[] = [];
  const run = (signal: AbortSignal) => {
    calls.push(signal);
    return gate.promise;
  };
  const a = queue.submit('same', false, first.signal, run);
  const b = queue.submit('same', false, second.signal, run);
  first.abort();
  await expect(a).rejects.toMatchObject({ name: 'AbortError' });
  expect(calls).toHaveLength(1);
  expect(calls[0].aborted).toBe(false);
  gate.resolve('ok');
  expect(await b).toBe('ok');
  await queue.submit('same', false, second.signal, run);
  expect(calls).toHaveLength(2);
});

test('turno único: prioridad sin inanición, cancelación pendiente y recuperación @sin-runner', async () => {
  const queue = new EditorQueue();
  const gate = deferred<void>();
  const order: string[] = [];
  const cancel = new AbortController();
  const request = (key: string, background = false, signal = new AbortController().signal) =>
    queue.submit(key, background, signal, async () => {
      order.push(key);
      if (key === 'active') await gate.promise;
      if (key === 'error') throw Error('unavailable');
    });
  const active = request('active');
  const pending = request('removed', false, cancel.signal);
  const batch = [request('diagnostics', true), ...['a', 'b', 'c', 'd'].map(key => request(key))];
  cancel.abort();
  await expect(pending).rejects.toMatchObject({ name: 'AbortError' });
  expect(order).toEqual(['active']);
  gate.resolve();
  await Promise.all([active, ...batch]);
  expect(order).toEqual(['active', 'a', 'b', 'c', 'diagnostics', 'd']);
  await expect(request('error')).rejects.toThrow('unavailable');
  await request('next');
  expect(order.at(-1)).toBe('next');
});

test('limita la espera, señala saturación y aborta el último consumidor @sin-runner', async () => {
  const queue = new EditorQueue();
  const controller = new AbortController();
  const run = (signal: AbortSignal) => new Promise<void>((_, reject) => {
    signal.addEventListener('abort', () => reject(signal.reason), { once: true });
  });
  const batch = Array.from({ length: 9 }, (_, i) => queue.submit(String(i), false, controller.signal, run));
  await expect(queue.submit('full', false, controller.signal, run)).rejects.toMatchObject({ status: 429 });
  controller.abort();
  expect((await Promise.allSettled(batch)).every(r => r.status === 'rejected')).toBe(true);
  expect(await queue.submit('new', false, new AbortController().signal, async () => 1)).toBe(1);
});
