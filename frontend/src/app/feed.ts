import { effect, inject, signal, untracked } from '@angular/core';
import { Api } from './api';
import { Live } from './live';

/** One API address and what it last answered; read again whenever the address changes. */
export class Feed<T> {
  readonly data = signal<T | null>(null);
  readonly failed = signal(false);
  /** A read the reader asked for is on its way; a timed one never shows. */
  readonly busy = signal(false);
  private turn = 0;

  constructor(private readonly api: Api, private readonly path: () => string) {}

  async load(): Promise<void> {
    const turn = ++this.turn;
    this.busy.set(true);
    this.failed.set(false);
    try {
      const got = await this.api.get<T>(this.path());
      if (turn === this.turn) { this.data.set(got); }
    } catch {
      // Not left on screen: it would be the answer to the address before this one.
      if (turn === this.turn) { this.data.set(null); this.failed.set(true); }
    } finally {
      if (turn === this.turn) { this.busy.set(false); }
    }
  }

  /** A timed read: a miss keeps what is shown, and a read the reader asked for wins over it. */
  async refresh(): Promise<void> {
    if (this.busy()) { return; }
    const turn = this.turn;
    const got = await this.api.get<T>(this.path());
    if (turn === this.turn) { this.data.set(got); this.failed.set(false); }
  }
}

/** For a component's field: loads at once and on every change of address, and on the clock where asked. */
export function feed<T>(path: () => string, live = false): Feed<T> {
  const made = new Feed<T>(inject(Api), path);
  effect(() => { path(); untracked(() => void made.load()); });
  if (live) { inject(Live).follow(() => made.refresh()); }
  return made;
}
