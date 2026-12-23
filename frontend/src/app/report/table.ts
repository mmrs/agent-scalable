import { NgTemplateOutlet } from '@angular/common';
import { Component, computed, inject, input, linkedSignal, untracked } from '@angular/core';
import { recall, remember } from '../api';
import { StockLink, Stocks } from '../holdings/stocks';
import { Logo } from '../logo';
import { screen } from '../screen';
import { Row, TableBlock } from './document';

/** What a reader chose of a table, by the columns' names, as their places may move. */
interface Choice { columns?: Record<string, boolean>; subs?: boolean; sorted?: { label: string; descending: boolean }; }

/** A report's table: sorted by any heading, paged when long, its first column held while the rest scrolls. */
@Component({
  selector: 'app-table',
  imports: [Logo, NgTemplateOutlet, StockLink],
  template: `
    @if (table().summary) {
      <details><summary>@if (table().isin; as isin) { <app-logo [isin]="isin" [name]="table().summary!" /> }<b>{{ table().summary }}</b>@if (table().side) { <small>{{ table().side }}</small> }</summary><ng-container [ngTemplateOutlet]="body" /></details>
    } @else { <ng-container [ngTemplateOutlet]="body" /> }
    <ng-template #body>
      @if (optional().length || table().subs) {
        <div class="chips picks" role="group" aria-label="Columns">
          @for (c of optional(); track c.at) { <button type="button" [class.on]="shown().has(c.at)" [attr.aria-pressed]="shown().has(c.at)" (click)="toggle(c.at)">{{ c.label }}</button> }
          @if (table().subs) { <button type="button" [class.on]="subs()" [attr.aria-pressed]="subs()" (click)="more()">{{ table().subs }}</button> }
        </div>
      }
      @if (table().rows.length) {
        <div class="card scroll"><table [class.few]="columns().length < 3">
          <thead><tr>@for (c of columns(); track c.at) { <th scope="col" [class.text]="c.text" [attr.aria-sort]="order().by === c.at ? (order().descending ? 'descending' : 'ascending') : null"><button type="button" (click)="sort(c.at)">{{ c.label }}<i>{{ order().by !== c.at ? '' : order().descending ? '↓' : '↑' }}</i></button></th> }</tr></thead>
          <tbody>@for (r of rows(); track $index) {
            <tr [class.strong]="r.strong" [class.link]="r.isin" (click)="open(r, $event)">@for (c of columns(); track c.at) {
              <td [class.text]="c.text" [title]="r.cells[c.at].hint ?? ''"><div>@if (c.at === 0 && r.isin) { <app-logo [isin]="r.isin" [name]="r.cells[0].text" /> }<span [class]="r.cells[c.at].tone" [class.day]="day.test(r.cells[c.at].text)">@if (c.at === 0 && r.isin) { <a [stock]="r.isin" [named]="r.cells[0].text">{{ r.cells[0].text }}</a> } @else { {{ r.cells[c.at].text }} }@if (r.cells[c.at].sub && (subs() || !table().subs)) { <small>{{ r.cells[c.at].sub }}</small> }</span></div></td> }</tr> }
          </tbody></table></div>
        @if (pages() > 1) { <nav aria-label="Rows"><button type="button" class="btn" [disabled]="page() === 0" (click)="page.set(page() - 1)">‹</button><span>{{ page() * size() + 1 }}–{{ lastShown() }} of {{ table().rows.length }}</span><button type="button" class="btn" [disabled]="page() >= pages() - 1" (click)="page.set(page() + 1)">›</button></nav> }
      } @else { <p class="none">{{ table().empty }}</p> }
    </ng-template>`,
  styles: `
    :host { display: block; position: relative; margin: 10px 0 14px; }
    .scroll { padding: 4px 0; overflow-x: auto; scrollbar-width: thin; scrollbar-color: var(--line) transparent; } table { width: 100%; border-collapse: collapse; font-size: 13.5px; }
    th { padding: 0; border-bottom: 1px solid var(--line); text-align: right; } th button { padding: 10px 12px; border: 0; background: none; color: var(--muted); font-size: 12px; font-weight: 600; white-space: nowrap; } th.text { text-align: left; } th i { display: inline-block; width: 11px; font-style: normal; color: var(--accent); } th:first-child button { padding-left: 0; } th:not(.text) i { margin-right: -11px; }
    td { padding: 10px 12px; text-align: right; white-space: nowrap; font-weight: 500; } td.text { text-align: left; } tr + tr td { border-top: 1px solid var(--line); }
    td > div { display: flex; align-items: center; gap: 10px; justify-content: flex-end; } td.text > div { justify-content: flex-start; } td small { display: block; margin-top: 1px; font-size: 12px; font-weight: 400; color: var(--muted); }
    td.text span { max-width: 340px; white-space: normal; overflow-wrap: break-word; } td.text .day { white-space: nowrap; } td.text:not(:first-child) span { min-width: 90px; }
    th:first-child, td:first-child { position: sticky; left: 0; z-index: 1; background: var(--card); padding-left: 16px; } td:first-child { font-weight: 600; } td:first-child span { min-width: 74px; } td app-logo { width: 30px; height: 30px; border-radius: 10px; font-size: 13px; }
    .link { cursor: pointer; } .link:hover td { background: color-mix(in srgb, var(--accent) 7%, var(--card)); } .strong td { font-weight: 700; } .muted { color: var(--muted); }
    .picks { display: inline-flex; max-width: 100%; margin-bottom: 10px; } .none { margin: 8px 4px; font-size: 13.5px; color: var(--ink2); }
    nav { display: flex; justify-content: center; align-items: center; gap: 14px; margin-top: 12px; font-size: 13px; color: var(--ink2); } nav .btn { width: 40px; padding: 0; font-size: 18px; }
    details { padding: 0; border: 1px solid var(--line); border-radius: 18px; background: var(--card); } summary { display: flex; align-items: center; gap: 11px; padding: 12px 15px; cursor: pointer; list-style: none; font-size: 14px; } summary::-webkit-details-marker { display: none; } summary::after { margin-left: auto; }
    summary app-logo { width: 32px; height: 32px; border-radius: 10px; font-size: 14px; } summary b { font-weight: 600; } summary small { color: var(--muted); font-size: 12px; } details .card { border-width: 1px 0 0; border-radius: 0 0 18px 18px; box-shadow: none; } details .none { padding: 0 12px 12px; }
    @media (max-width: 520px) { td.text:first-child span { min-width: 104px; max-width: 150px; } .few td.text:first-child span { max-width: 58vw; } td.text span { max-width: 210px; } td.text:last-child:not(:first-child) span { min-width: 170px; } td:first-child, th:first-child { padding-left: 12px; } summary { flex-wrap: wrap; } summary small { flex-basis: 100%; order: 2; } }
  `,
})
export class Table {
  private readonly stocks = inject(Stocks);
  /** A date is read whole, so it never breaks at a hyphen. */
  protected readonly day = /^\d{4}-\d\d/;
  readonly table = input.required<TableBlock>();
  readonly size = input(25);
  /** Where the chosen columns and the order are remembered in the browser; nowhere when empty. */
  readonly memory = input('');
  private readonly choice = linkedSignal({ source: this.memory, computation: (key): Choice => key ? recall('report.table.' + key, {}) : {} });
  private readonly all = computed(() => this.table().columns.map((c, at) => ({ ...c, at })));
  protected readonly optional = computed(() => this.all().filter((c) => c.optional));
  protected readonly shown = linkedSignal({ source: () => this.memory() + this.optional().map((c) => c.label + c.shown).join(), computation: () => { const { columns = {} } = untracked(this.choice); return new Set(this.optional().filter((c) => columns[c.label] ?? c.shown).map((c) => c.at)); } });
  private readonly narrow = screen('(max-width: 640px)');
  protected readonly columns = computed(() => {
    const all = this.all().filter((c) => !c.optional || this.shown().has(c.at));
    if (!this.narrow() || all.length < 4) { return all; }
    // On a phone only the first few are in sight: what the table is ranked by leads, then a verdict beside its rank or the figures beside a date; long text goes last.
    const { sort, rows } = this.table(), place = (c: { at: number; text: boolean }) => c.at === 0 ? 0 : c.at === sort ? 1 : !c.text ? (sort > 0 ? 3 : 2) : rows.some((r) => r.cells[c.at].text.length > 16) ? 4 : sort > 0 ? 2 : 3;
    return [...all].sort((a, b) => place(a) - place(b));
  });
  protected readonly subs = computed(() => !this.table().subs || !!this.choice().subs);
  protected readonly order = linkedSignal({ source: () => this.memory() + this.table().sort + this.table().descending, computation: () => {
    const { sorted } = untracked(this.choice), at = sorted ? untracked(this.table).columns.findIndex((c) => c.label === sorted.label) : -1, t = untracked(this.table);
    return at < 0 ? { by: t.sort, descending: t.descending } : { by: at, descending: sorted!.descending };
  } });
  protected readonly page = linkedSignal({ source: () => [this.order(), this.table().rows.length], computation: () => 0 });
  protected readonly pages = computed(() => Math.ceil(this.table().rows.length / this.size()));
  protected readonly lastShown = computed(() => Math.min(this.table().rows.length, (this.page() + 1) * this.size()));
  private readonly sorted = computed(() => {
    const { by, descending } = this.order(), t = this.table();
    // As it came: the server's own order breaks ties and stands where nothing is chosen.
    if (by < 0 || (by === t.sort && descending === t.descending)) { return t.rows; }
    const text = t.columns[by].text, turn = descending ? -1 : 1;
    return [...t.rows].sort((a, b) => {
      const x = a.cells[by], y = b.cells[by];
      if (text && x.order === null) { return turn * x.text.localeCompare(y.text, 'en', { sensitivity: 'base' }); }
      // A figure nobody stated goes last, whichever way the rest run.
      if (x.order === null || y.order === null) { return Number(x.order === null) - Number(y.order === null); }
      return turn * (x.order - y.order);
    });
  });
  protected readonly rows = computed(() => this.sorted().slice(this.page() * this.size(), (this.page() + 1) * this.size()));

  protected toggle(at: number): void {
    this.shown.update((s) => { const next = new Set(s); if (!next.delete(at)) { next.add(at); } return next; });
    this.keep({ columns: { ...this.choice().columns, [this.table().columns[at].label]: this.shown().has(at) } });
  }
  protected more(): void { this.keep({ subs: !this.subs() }); }
  private keep(part: Choice): void { this.choice.update((c) => ({ ...c, ...part })); if (this.memory()) { remember('report.table.' + this.memory(), this.choice()); } }
  protected sort(at: number): void {
    this.order.update((o) => ({ by: at, descending: o.by === at ? !o.descending : !this.table().columns[at].text }));
    this.keep({ sorted: { label: this.table().columns[at].label, descending: this.order().descending } });
  }
  /** The whole row opens it too; the name is the link a keyboard finds. */
  protected open(row: Row, e: Event): void { if (row.isin && !(e.target as Element).closest('a')) { this.stocks.open(row.isin, row.cells[0].text); } }
}
