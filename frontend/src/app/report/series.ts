import { Component, computed, input, linkedSignal } from '@angular/core';
import { recall, remember } from '../api';
import { Panels } from './panels';
import { Period, SeriesBlock, TableBlock, money } from './document';
import { Table } from './table';

/** Figures per period: the grouping, the range, the chart, and the periods as a table. */
@Component({
  selector: 'app-series',
  imports: [Panels, Table],
  template: `
    <h2>{{ series().title }}</h2>
    <section class="panel">
      @if (series().grains.length > 1) { <div class="chips" role="group" aria-label="Group by">@for (g of series().grains; track g.key) { <button type="button" [class.on]="g.key === grain().key" [attr.aria-pressed]="g.key === grain().key" (click)="pick(g.key)">{{ g.label }}</button> }</div> }
      @if (at(); as p) {
        <div class="read"><b>{{ name(p) }}{{ p.soft ? ' · rebuilt' : '' }}</b>
          <dl>@for (c of series().columns; track $index; let i = $index) { <div><dt>{{ c.label }}</dt><dd>{{ show(p, i) }}</dd></div> }</dl></div>
        <app-panels [panels]="series().panels" [periods]="shown()" [chosen]="p.key" (choose)="day.set($event)" />
      } @else { <p class="none">Nothing in this range.</p> }
      @if (whole().length > 2) {
        <div class="range"><label>From<select class="field" (change)="range($any($event.target).value, to())">@for (p of whole(); track p.key) { <option [value]="p.key" [selected]="p.key === (from() || whole()[0].key)">{{ name(p) }}</option> }</select></label>
          <label>To<select class="field" (change)="range(from(), $any($event.target).value)">@for (p of whole(); track p.key) { <option [value]="p.key" [selected]="p.key === (to() || whole().at(-1)!.key)">{{ name(p) }}</option> }</select></label>
          <button type="button" class="btn" [disabled]="!from() && !to()" (click)="range('', '')">All</button></div>
      }
    </section>
    @if (series().listed && shown().length) { <app-table [table]="table()" [size]="size()" [memory]="memory() + '.list'" /> }`,
  styles: `
    h2 { position: relative; margin: 30px 4px 12px; font-size: 18px; font-weight: 700; letter-spacing: -.02em; }
    .chips { margin-bottom: 16px; background: var(--bg); } .read > b { font-size: 14px; } dl { display: flex; flex-wrap: wrap; gap: 6px 20px; margin: 6px 0 12px; } dt { font-size: 12px; color: var(--muted); } dd { margin: 0; font-size: 14px; font-weight: 600; }
    .range { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 1fr) auto; gap: 10px; align-items: end; margin-top: 16px; } label { font-size: 12px; color: var(--muted); } select { display: block; width: 100%; margin-top: 4px; padding-left: 10px; letter-spacing: -.02em; } .none { padding: 50px 0; text-align: center; color: var(--muted); }
    @media (max-width: 860px) { h2 { margin: 22px 4px 9px; } .chips { margin-bottom: 12px; } dl { gap: 4px 14px; margin: 4px 0 10px; } dd { font-size: 13.5px; } .range { gap: 8px; margin-top: 12px; } }
  `,
})
export class Series {
  readonly series = input.required<SeriesBlock>();
  readonly size = input(25);
  /** Where the grouping and each grouping's range are remembered in the browser. */
  readonly memory = input('');
  protected readonly chosen = linkedSignal({ source: this.memory, computation: (key) => recall('report.grain.' + key, '') });
  protected readonly grain = computed(() => { const g = this.series().grains, find = (key: string) => g.find((x) => x.key === key); return find(this.chosen()) ?? find(this.series().initial) ?? g[0]; });
  protected readonly whole = computed(() => this.grain().periods);
  private readonly span = computed(() => `report.range.${this.memory()}.${this.grain().key}`);
  protected readonly from = linkedSignal({ source: this.span, computation: (key) => this.kept(key, 0) });
  protected readonly to = linkedSignal({ source: this.span, computation: (key) => this.kept(key, 1) });
  protected readonly shown = computed(() => {
    // Either way round, as two pickers are easily set in the other order.
    const [a, b] = this.from() && this.to() && this.from() > this.to() ? [this.to(), this.from()] : [this.from(), this.to()];
    return this.whole().filter((p) => (!a || p.key >= a) && (!b || p.key <= b));
  });
  protected readonly day = linkedSignal<string, string>({ source: () => this.grain().key, computation: () => '' });
  protected readonly at = computed(() => this.shown().find((p) => p.key === this.day()) ?? this.shown().at(-1) ?? null);
  protected readonly table = computed<TableBlock>(() => {
    const cells = (values: (number | null)[]) => this.series().columns.map((c, i) => {
      const v = values[i];
      return { text: c.count ? String(v) : money(v, ''), tone: this.signed(i) && v !== null ? (v < 0 ? 'down' as const : 'up' as const) : null, sub: null, order: v, hint: null };
    });
    return {
      kind: 'table', summary: null, isin: null, side: null, sort: 0, descending: true, subs: null, empty: '',
      columns: [{ label: this.grain().heading, text: true, optional: false, shown: true }, ...this.series().columns.map((c) => ({ label: c.label, text: false, optional: false, shown: true }))],
      rows: [...this.shown()].reverse().flatMap((p) => [p.values, ...(p.also ? [p.also] : [])].map((values, k) => ({
        isin: null, strong: false, cells: [{ text: this.name(p), tone: k ? 'muted' as const : null, sub: k ? 'all statuses' : null, order: null, hint: null }, ...cells(values)] }))),
    };
  });

  /** One end of the remembered range, or none where that period is no longer offered. */
  private kept(key: string, end: 0 | 1): string {
    const was = recall<string[]>(key, [])[end];
    return this.whole().some((p) => p.key === was) ? was : '';
  }
  protected pick(grain: string): void { this.chosen.set(grain); remember('report.grain.' + this.memory(), grain); }
  private signed(column: number): boolean { return this.series().panels.some((p) => p.plots.some((q) => q.column === column && q.colour === 'sign')); }
  protected name(p: Period): string { return p.label && p.label !== p.key ? `${p.key} · ${p.label}` : p.key; }
  protected show(p: Period, i: number): string { const v = p.values[i]; return this.series().columns[i].count ? String(v ?? '—') : money(v, this.series().sign); }
  protected range(from: string, to: string): void { this.from.set(from); this.to.set(to); remember(this.span(), [from, to]); }
}
