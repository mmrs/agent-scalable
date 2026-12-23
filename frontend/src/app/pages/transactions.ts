import { NgTemplateOutlet } from '@angular/common';
import { Component, DestroyRef, computed, inject, input, signal } from '@angular/core';
import { Router } from '@angular/router';
import { feed } from '../feed';
import { keepFilters } from '../filters';
import { StockLink } from '../holdings/stocks';
import { LivePill, Page, Paged, Pager, Wait } from '../page';

interface Row {
  time: string; icon: string; kind: string; name: string; isin: string; quantity: string; price: string; amount: string; credit: boolean;
  tax: string; taxParts: string; fee: string; gross: string; status: string | null; cancelled: boolean;
  gain: string; gainPercent: string; gainBeforeTax: string; gainUp: boolean; gainNote: string;
}
interface TransactionsData extends Paged { days: { label: string; rows: Row[] }[]; kinds: { value: string; label: string }[]; filtered: boolean; zone: string; synced: string; }

/** Every stored buy, sell, deposit, dividend, interest and tax; the filters live in the address, and the last ones are remembered. */
@Component({
  selector: 'app-transactions',
  imports: [LivePill, Page, Wait, Pager, StockLink, NgTemplateOutlet],
  template: `
    <app-page heading="Transactions">
      <app-live aside [synced]="transactions.data()?.synced ?? ''" [overdue]="1200" />
      <div class="tools">
        <label class="search"><svg viewBox="0 0 24 24"><circle cx="11" cy="11" r="7"/><path d="M20 20l-3.5-3.5"/></svg>
          <input type="search" maxlength="60" placeholder="Name or ISIN" aria-label="Name or ISIN" autocomplete="off" [value]="q() ?? ''" (input)="search($any($event.target).value)"></label>
        <button type="button" class="more-filters" [class.on]="open() || narrowed()" aria-controls="fields" [attr.aria-expanded]="open()" (click)="open.set(!open())"><svg viewBox="0 0 24 24"><path d="M4 7h16M7 12h10M10 17h4"/></svg>Filters{{ narrowed() ? ' · ' + narrowed() : '' }}</button>
        <div class="chips" role="group" aria-label="Money">
          @for (f of flows; track f.key) { <button type="button" [class.on]="(flow() ?? '') === f.key" [attr.aria-pressed]="(flow() ?? '') === f.key" (click)="ask({ flow: f.key })">{{ f.label }}</button> }
        </div>
        <div class="fields" id="fields" [class.open]="open()">
          <label>Type<select (change)="ask({ kind: $any($event.target).value })"><option value="">All types</option>@for (k of transactions.data()?.kinds ?? []; track k.value) { <option [value]="k.value" [selected]="k.value === kind()">{{ k.label }}</option> }</select></label>
          <label>From<input type="date" [value]="from() ?? ''" (change)="ask({ from: $any($event.target).value })">@if (!from()) { <span class="any">Any day</span> }</label>
          <label>To<input type="date" [value]="to() ?? ''" (change)="ask({ to: $any($event.target).value })">@if (!to()) { <span class="any">Any day</span> }</label>
        </div>
      </div>
      @if (transactions.data(); as d) {
        <div [class.busy]="transactions.busy()">
          @if (d.filtered) { <p class="found">{{ d.total }} found<button type="button" (click)="clear()">Clear filters</button></p> }
          @for (day of d.days; track day.label) {
            <h2 class="daycap">{{ day.label }}</h2>
            <ol class="card">
              @for (r of day.rows; track r.time + r.kind + r.isin + r.quantity + r.amount) {
                <li [class.void]="r.cancelled">
                  <span class="ico" [class.in]="r.credit" aria-hidden="true">{{ r.icon }}</span>
                  <div class="what"><b>@if (r.isin) { <a [stock]="r.isin" [named]="r.name">{{ r.name || r.kind }}</a> } @else { {{ r.name || r.kind }} }</b><small>{{ r.kind }}{{ r.quantity ? ' · ' + r.quantity + ' units' : '' }}{{ r.price ? ' at ' + r.price : '' }}@if (r.isin) { <span class="isin"> · {{ r.isin }}</span> }</small>
                    @if (r.cancelled) { <em>Cancelled</em> } @else if (r.status && r.status.toLowerCase() !== 'settled') { <em>{{ r.status.toLowerCase() }}</em> }</div>
                  <div class="sum"><b [class.up]="r.credit">{{ r.amount }}</b><small>{{ r.time }}</small></div>
                  @if (r.gain || r.tax || r.fee || r.gross) {
                    <ng-template #line>
                      @if (r.gain) { <span title="Settled proceeds less what the oldest matching purchases cost (FIFO), after the tax withheld; fees not included.">Gain <b [class]="r.gainUp ? 'up' : 'down'">{{ r.gain }}{{ r.gainPercent ? ' (' + r.gainPercent + ')' : '' }}</b></span> }
                      @if (r.tax) { <span>Tax <b>{{ r.tax }}</b></span> }@if (r.fee && !r.gain) { <span>Fee <b>{{ r.fee }}</b></span> }
                    </ng-template>
                    @if (r.gainBeforeTax || r.gross || r.taxParts || (r.gain && r.fee)) {
                      <details class="more"><summary><ng-container [ngTemplateOutlet]="line" /></summary>
                        <p>@if (r.gain && r.fee) { <span>Fee <b>{{ r.fee }}</b></span> }@if (r.gainBeforeTax) { <span>Before tax <b>{{ r.gainBeforeTax }}</b></span> }@if (r.gross) { <span>Gross <b>{{ r.gross }}</b></span> }@if (r.taxParts) { <span>{{ r.taxParts }}</span> }</p></details>
                    } @else { <p class="more"><ng-container [ngTemplateOutlet]="line" /></p> }
                  }
                  @if (r.gainNote) { <p class="note">{{ r.gainNote }}</p> }
                </li>
              }
            </ol>
          } @empty { <div class="blank">{{ d.filtered ? 'No transaction matches these filters.' : 'No transactions stored yet.' }}</div> }
          <app-pager [of]="d" />
        </div>
        <p class="fine">Times are {{ d.zone }}. Figures are as stored from the broker, except a sale's gain: its proceeds less the oldest matching purchases (FIFO), after tax and before order fees, and, where the stored purchases cover only some of the units, the gain of those units alone.</p>
      } @else { <app-wait [feed]="transactions" /> }
    </app-page>`,
  styles: `
    .tools { position: relative; display: grid; gap: 12px; }
    .search { display: flex; align-items: center; gap: 10px; height: 46px; padding: 0 15px; border-radius: 15px; background: var(--card); border: 1px solid var(--line); color: var(--muted); }
    .search:focus-within { border-color: var(--accent); box-shadow: 0 0 0 3px var(--accenttint); } .search input { flex: 1; min-width: 0; height: 100%; border: 0; outline: 0; background: none; color: var(--ink); }
    svg { flex: none; width: 18px; height: 18px; fill: none; stroke: currentColor; stroke-width: 2; stroke-linecap: round; }
    .fields { display: grid; grid-template-columns: 1.2fr 1fr 1fr; gap: 10px; } .fields label { position: relative; min-width: 0; font-size: 12px; color: var(--muted); }
    .fields select, .fields input { display: block; width: 100%; min-width: 0; height: 42px; margin-top: 4px; padding: 0 12px; border: 1px solid var(--line); border-radius: 13px; background-color: var(--card); color: var(--ink); font-size: 14px; appearance: none; -webkit-appearance: none; }
    .fields select { padding-right: 32px; }
    .found { display: flex; justify-content: space-between; margin: 16px 6px 0; font-size: 13px; color: var(--ink2); } .found button { padding: 0; border: 0; background: none; color: var(--accent); font-weight: 600; }
    ol { list-style: none; margin: 0; } li { display: grid; grid-template-columns: auto minmax(0, 1fr) auto; gap: 0 13px; align-items: center; padding: 12px 10px; } li + li { border-top: 1px solid var(--line); }
    .ico { display: grid; place-items: center; width: 40px; height: 40px; border-radius: 13px; background: var(--accenttint); font-size: 18px; } .ico.in { background: var(--uptint); }
    li b a:hover { color: var(--accent); } li b { display: block; font-size: 15px; font-weight: 600; letter-spacing: -.01em; line-height: 1.3; overflow-wrap: anywhere; } small { display: block; margin-top: 1px; font-size: 12.5px; color: var(--muted); }
    .sum { text-align: right; } .sum b { white-space: nowrap; } .void b { text-decoration: line-through; color: var(--muted); }
    em { display: inline-block; margin-top: 4px; padding: 1px 8px; border-radius: 7px; background: color-mix(in srgb, var(--amber) 14%, transparent); color: var(--amber); font-size: 12px; font-style: normal; font-weight: 600; }
    /* One line under the name; the rest of a sale's figures open from it. */
    .more { grid-column: 2 / -1; margin: 4px 0 0; font-size: 12.5px; color: var(--muted); } .more b { display: inline; font-size: inherit; color: var(--ink); } .more b.up { color: var(--up); } .more b.down { color: var(--down); }
    p.more, .more p, summary { display: flex; flex-wrap: wrap; gap: 1px 12px; } .more p { margin: 3px 0 0; } summary { cursor: pointer; list-style: none; } summary::-webkit-details-marker { display: none; }
    summary { align-items: center; } summary::after { width: 6px; height: 6px; margin-left: 0; }
    .note { grid-column: 2 / -1; margin: 7px 0 0; font-size: 12.5px; color: var(--amber); } .blank, app-wait { display: block; margin-top: 16px; }
    .more-filters { display: none; }
    /* The type and the days wait behind a button on a phone; it says how many are set. */
    @media (max-width: 520px) {
      .tools { grid-template-columns: minmax(0, 1fr) auto; gap: 8px; } .chips, .fields { grid-column: 1 / -1; } .fields:not(.open) { display: none; }
      .more-filters { display: flex; align-items: center; gap: 7px; padding: 0 13px; border: 1px solid var(--line); border-radius: 15px; background: var(--card); color: var(--ink2); font-size: 13.5px; font-weight: 600; } .more-filters.on { color: var(--accent); border-color: var(--accent); }
      li { gap: 0 11px; padding: 10px 8px; } summary { padding: 3px 0; }
    }
    @media (max-width: 520px) { .fields { grid-template-columns: 1fr 1fr; } .fields label:first-child { grid-column: 1 / -1; } .isin { display: none; } }
  `,
})
export class Transactions {
  private readonly router = inject(Router);
  readonly kind = input<string>();
  readonly flow = input<string>();
  readonly q = input<string>();
  readonly from = input<string>();
  readonly to = input<string>();
  readonly page = input<string>();
  /** The type and day fields on a phone; elsewhere they always show. */
  protected readonly open = signal(false);
  protected readonly narrowed = computed(() => [this.kind(), this.from(), this.to()].filter(Boolean).length);
  protected readonly flows = [{ key: '', label: 'In and out' }, { key: 'credit', label: 'Money in' }, { key: 'debit', label: 'Money out' }];
  private readonly query = computed(() => {
    const asked = { kind: this.kind(), flow: this.flow(), q: this.q(), from: this.from(), to: this.to(), page: this.page() };
    return new URLSearchParams(Object.entries(asked).filter((e): e is [string, string] => !!e[1])).toString();
  });
  protected readonly transactions = feed<TransactionsData>(() => 'transactions?' + this.query(), true);
  private typing = 0;

  constructor() {
    // Not the search: a name typed once is seldom the one wanted next.
    keepFilters('transactions', () => ({ kind: this.kind(), flow: this.flow(), from: this.from(), to: this.to() }));
    inject(DestroyRef).onDestroy(() => clearTimeout(this.typing));
  }
  /** A changed filter starts again from the first page. */
  protected ask(change: Record<string, string>): void {
    const queryParams = Object.fromEntries(Object.entries({ ...change, page: '' }).map(([k, v]) => [k, v || null]));
    void this.router.navigate(['/transactions'], { queryParams, queryParamsHandling: 'merge', replaceUrl: true });
  }
  protected search(text: string): void {
    clearTimeout(this.typing);
    this.typing = window.setTimeout(() => this.ask({ q: text.trim() }), 300);
  }
  protected clear(): void { clearTimeout(this.typing); void this.router.navigate(['/transactions'], { replaceUrl: true }); }
}
