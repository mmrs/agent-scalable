import { Injectable, computed, effect, inject, signal } from '@angular/core';
import { Api, Instrument, Listing, recall, remember } from '../api';

export type View = '' | 'STARRED' | 'HOLDING' | 'WATCH' | 'SOLD';
export type SortKey = 'name' | 'gainpct' | 'gain';
interface Order { by: SortKey; dir: 1 | -1; }

/** The list and how this reader last looked at it; the keys are the ones the earlier page used. */
@Injectable({ providedIn: 'root' })
export class HoldingsStore {
  private readonly api = inject(Api);
  readonly all = signal<Instrument[] | null>(null);
  readonly synced = signal('');
  readonly failed = signal(false);
  readonly starred = signal(new Set(recall<string[]>('holdings.starred', [])));
  readonly view = signal<View>(recall<View>('holdings.view', this.starred().size ? 'STARRED' : ''));
  readonly order = signal<Order>(recall<Order>('holdings.order', { by: 'name', dir: 1 }));
  readonly query = signal('');

  readonly counts = computed(() => {
    const all = this.all() ?? [];
    const of = (tag: string) => all.filter((i) => i.tagClass === tag).length;
    return { '': all.length, STARRED: all.filter((i) => this.starred().has(i.isin)).length,
      HOLDING: of('holding'), WATCH: of('watch'), SOLD: of('sold') } as Record<View, number>;
  });
  /** How many open positions stand above and below cost, counted from the server's own classes. */
  readonly breadth = computed(() => {
    const open = (this.all() ?? []).filter((i) => i.tagClass === 'holding' && i.gainClass !== '');
    return { up: open.filter((i) => i.gainClass === 'up').length, down: open.filter((i) => i.gainClass === 'down').length };
  });
  readonly shown = computed(() => {
    const words = this.query().trim().toLowerCase().split(/\s+/).filter(Boolean);
    const view = this.view(), { by, dir } = this.order();
    const rows = (this.all() ?? []).filter((i) => {
      if (view === 'STARRED' ? !this.starred().has(i.isin) : view !== '' && i.tagClass.toUpperCase() !== view) { return false; }
      const text = `${i.name} ${i.isin} ${i.symbol}`.toLowerCase();
      return words.every((w) => text.includes(w));
    });
    const key = (i: Instrument) => by === 'gain' ? i.gainSortValue : i.gainPercentSortValue;
    return rows.sort((a, b) => {
      const named = a.name.localeCompare(b.name);
      if (by === 'name') { return dir * named; }
      // A row with no figure goes last whichever way, so a watched name never leads a gain sort.
      if (!key(a) || !key(b)) { return key(a) ? -1 : key(b) ? 1 : named; }
      return dir * (Number(key(b)) - Number(key(a))) || named;
    });
  });

  constructor() {
    effect(() => remember('holdings.starred', [...this.starred()]));
    effect(() => remember('holdings.view', this.view()));
    effect(() => remember('holdings.order', this.order()));
  }

  async load(): Promise<void> {
    try {
      const got = await this.api.get<Listing>('holdings');
      this.all.set(got.instruments); this.synced.set(got.synced);
      this.failed.set(false);
    } catch (e) {
      if (this.all() === null) { this.failed.set(true); }
      throw e;
    }
  }
  sort(by: SortKey): void { this.order.update((o) => ({ by, dir: o.by === by ? (-o.dir as 1 | -1) : 1 })); }
  star(isin: string): void {
    this.starred.update((s) => { const next = new Set(s); if (!next.delete(isin)) { next.add(isin); } return next; });
  }
}
