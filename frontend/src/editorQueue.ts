import { ApiError } from './apiError';

type Subscriber = {
  finish: (ok: boolean, value: unknown) => void;
};

type Turn = {
  key: string;
  background: boolean;
  run: (signal: AbortSignal) => Promise<unknown>;
  controller: AbortController;
  subscribers: Set<Subscriber>;
};

const busy = () => new ApiError('El análisis del editor está ocupado. Vuelve a intentarlo.', 429, 'ocupado');

/** One local transport per tab. Never retain a completed source or result. */
export class EditorQueue {
  private active?: Turn;
  private pending: Turn[] = [];
  private overtakes = 0;

  submit(key: string, background: boolean, signal: AbortSignal, run: Turn['run']): Promise<unknown> {
    if (signal.aborted) return Promise.reject(signal.reason);
    let turn = this.active?.key === key && !this.active.controller.signal.aborted
      ? this.active : this.pending.find(item => item.key === key);
    if (!turn) {
      if (this.pending.length >= 8) return Promise.reject(busy());
      turn = { key, background, run, controller: new AbortController(), subscribers: new Set() };
      this.pending.push(turn);
    }
    if (turn.subscribers.size >= 8) return Promise.reject(busy());
    const target = turn;
    return new Promise((resolve, reject) => {
      const cancel = () => {
        subscriber.finish(false, signal.reason);
        if (target.subscribers.size) return;
        if (target === this.active) target.controller.abort();
        else this.pending = this.pending.filter(item => item !== target);
      };
      const subscriber: Subscriber = {
        finish: (ok, value) => {
          signal.removeEventListener('abort', cancel);
          target.subscribers.delete(subscriber);
          if (ok) resolve(value);
          else reject(value);
        },
      };
      signal.addEventListener('abort', cancel, { once: true });
      target.subscribers.add(subscriber);
      this.pump();
    });
  }

  private pump() {
    if (this.active || !this.pending.length) return;
    const background = this.pending.findIndex(item => item.background);
    const interactive = this.pending.findIndex(item => !item.background);
    const prefer = interactive >= 0 && (background < 0 || this.overtakes < 3);
    this.overtakes = prefer && background >= 0 ? this.overtakes + 1 : 0;
    const [turn] = this.pending.splice(prefer ? interactive : background, 1);
    this.active = turn;
    void this.execute(turn);
  }

  private async execute(turn: Turn) {
    const timer = setTimeout(() => turn.controller.abort(), 10000);
    try {
      const result = await turn.run(turn.controller.signal);
      for (const listener of turn.subscribers) listener.finish(true, result);
    } catch (error) {
      for (const listener of turn.subscribers) listener.finish(false, error);
    } finally {
      clearTimeout(timer);
      this.active = undefined;
      this.pump();
    }
  }
}
