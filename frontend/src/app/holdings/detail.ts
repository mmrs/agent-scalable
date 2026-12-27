import { Component, DestroyRef, ElementRef, afterNextRender, computed, effect, inject, input, signal, viewChild } from '@angular/core';
import { Api, Bar, InstrumentDetail, Report, recall, remember } from '../api';
import { Live } from '../live';
import { Logo } from '../logo';
import { Roll } from '../roll';
import { Chart, near } from './chart';
import { Stocks } from './stocks';
import { HoldingsStore } from './store';

const SIGNS: Record<string, string> = { EUR: '€', USD: '$', GBP: '£', JPY: '¥' };
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

/** The periods drawn from prices within the day, as the server names them. */
const SPANS: Record<number, string | undefined> = { [-1]: 'DAY', [-7]: 'WEEK', 1: 'MONTH' };

/** A period is months, or a day and a week as days below zero. */
function shift(date: string, months: number): string {
  const d = new Date(date + 'T00:00:00Z');
  if (months < 0) { d.setUTCDate(d.getUTCDate() + months); return d.toISOString().slice(0, 10); }
  const day = d.getUTCDate();
  d.setUTCMonth(d.getUTCMonth() - months);
  if (d.getUTCDate() !== day) { d.setUTCDate(0); }   // no such day that month: its last one
  return d.toISOString().slice(0, 10);
}

/** One instrument's stored daily prices and report dates, over whichever page it was opened from. */
@Component({
  selector: 'app-detail',
  imports: [Logo, Roll, Chart],
  host: { '(document:keydown.escape)': 'stocks.close()' },
  template: `
    <section class="sheet" #sheet tabindex="-1" [attr.role]="over() ? 'dialog' : 'region'" [attr.aria-modal]="over() || null" [attr.aria-label]="name() || 'Instrument'">
      @if (failed()) {
        <div class="none">{{ unknown() ? 'No prices are stored for ' + (name() || isin()) + '.' : 'This instrument could not be loaded.' }}<button type="button" (click)="stocks.close()">Close</button></div>
      } @else if (detail(); as d) {
        <header>
          <app-logo [isin]="d.isin" [name]="d.name" />
          <div class="who"><h2>{{ d.name }}</h2><small>{{ d.symbol ? d.symbol + ' · ' : '' }}{{ d.isin }}</small></div>
          <button type="button" class="round" [class.on]="store.starred().has(d.isin)" aria-label="Star" [attr.aria-pressed]="store.starred().has(d.isin)" (click)="store.star(d.isin)">{{ store.starred().has(d.isin) ? '★' : '☆' }}</button>
          <button type="button" class="round" aria-label="Close" (click)="stocks.close()">✕</button>
        </header>
        @if (last(); as l) {
          <div class="price"><b><app-roll [value]="l[4]" /></b><span>{{ sign() }}</span>@if (l[0] !== today()) { <small>{{ day(l[0]) }}</small> }</div>
          <div class="ranges" role="group" aria-label="Period">
            @for (p of periods; track p.months) { <button type="button" [class.on]="!custom() && months() === p.months" (click)="pick(p.months)">{{ p.label }}</button> }
          </div>
          @if (waiting()) { <div class="wait" aria-busy="true"><i class="read"></i><i class="chart"></i></div> } @else {
          <div class="read" aria-live="polite">
            @if (read(); as b) {
              <b class="day">{{ day(b[0]) }}</b>
              @if (b[0].length > 10) { <span>Price <b>{{ b[4] }}</b></span> } @else { <span>O <b>{{ b[1] || '–' }}</b></span><span>H <b class="up">{{ b[2] || '–' }}</b></span><span>L <b class="down">{{ b[3] || '–' }}</b></span><span>C <b>{{ b[4] || '–' }}</b></span> }
              @if (note(b)) { <em>{{ note(b) }}</em> }
              @if (eps(b[0]); as e) { <em class="eps">EPS {{ money(e.actual, e.currency) }}, est. {{ money(e.estimate, e.currency) }}</em> }
            }
          </div>
          <app-chart [bars]="line()" [reports]="reportDates()" [chosen]="chosen()" (hover)="hover.set($event)" (choose)="chosen.set($event)" />
          }
          <div class="dates"><label>From <input type="date" [min]="d.bars[0][0]" [max]="l[0]" [value]="from()" (change)="range($any($event.target).value, to())"></label>
            <label>To <input type="date" [min]="d.bars[0][0]" [max]="l[0]" [value]="to()" (change)="range(from(), $any($event.target).value)"></label></div>
          @if (waiting()) { <div class="wait"><i class="tile"></i></div> } @else if (extremes(); as x) {
            <div class="pair three"><div><small>Change in period</small>@if (change(); as c) { <b [class]="c.way">{{ c.percent }}</b><small>since {{ c.since }}</small> } @else { <b class="quiet">–</b><small>{{ split() ? 'a possible split' : 'one stored day' }}</small> }</div>
              <div><small>High in period</small><b class="up">{{ x.high }}</b><small>{{ brief(x.highDay) }}</small></div>
              <div><small>Low in period</small><b class="down">{{ x.low }}</b><small>{{ brief(x.lowDay) }}</small></div></div>
          }
        } @else { <p class="none">No prices stored for this instrument.</p> }
        <div class="pair">
          <div><small>Last report</small>@if (d.last; as r) { <b>{{ r.date }}</b><small>{{ about(r) }}</small> } @else { <b class="quiet">{{ d.reports ? 'None stored' : 'A fund, no earnings' }}</b> }</div>
          <div><small>Next report</small>@if (d.next; as r) { <b class="next">{{ r.date }}</b><small>{{ about(r) }}</small> } @else { <b class="quiet">{{ d.reports ? 'Not announced yet' : 'A fund, no earnings' }}</b> }</div>
        </div>
        @if (shown().length) {
          <h3>Every stored day</h3>
          <div class="table"><table><thead><tr><th>Day</th><th>Open</th><th>High</th><th>Low</th><th>Close</th></tr></thead><tbody>
            @for (b of newest(); track b[0]) {
              <tr [class.on]="b[0] === chosen()?.slice(0, 10)" (click)="choose(b[0])"><td>{{ b[0] }}@if (note(b)) { <em>{{ note(b) }}</em> }@if (reportDates().has(b[0])) { <em class="eps">Report</em> }</td>
                <td>{{ b[1] || '–' }}</td><td>{{ b[2] || '–' }}</td><td>{{ b[3] || '–' }}</td><td [class]="move(b)"><b>{{ b[4] || '–' }}</b></td></tr>
            }</tbody></table></div>
          <p class="foot">Prices in {{ d.currency || 'the instrument’s currency' }}. Close is green above the stored day before, red below. 24h and 1W draw the agent’s own checks and 1M one price an hour. 24h starts at the first one stored; 1W and 1M draw the daily closes until enough are. Open, high and low are what the agent saw between its checks, not the exchange’s range. “Close only” days came from the broker’s chart. “Split?” marks a gap that looks like a stock split: prices either side may be on different scales.</p>
        }
      } @else {
        <header>
          <app-logo [isin]="isin()" [name]="name()" />
          <div class="who"><h2>{{ name() || isin() }}</h2><small>{{ isin() }}</small></div>
          <button type="button" class="round" aria-label="Close" (click)="stocks.close()">✕</button>
        </header>
        <div class="wait" aria-busy="true"><i class="price"></i><i class="ranges"></i><i class="read"></i><i class="chart"></i><i class="dates"></i><i class="tile"></i><i class="tile"></i></div>
      }
    </section>`,
  styleUrl: './detail.css',
})
export class Detail {
  private readonly api = inject(Api);
  protected readonly stocks = inject(Stocks);
  private readonly sheet = viewChild.required<ElementRef<HTMLElement>>('sheet');
  protected readonly store = inject(HoldingsStore);
  readonly isin = input.required<string>();
  /** Lying over the page rather than beside its list. */
  readonly over = input(true);
  protected readonly detail = signal<InstrumentDetail | null>(null);
  protected readonly failed = signal(false);
  protected readonly unknown = signal(false);
  protected readonly periods = [{ label: '24h', months: -1 }, { label: '1W', months: -7 }, { label: '1M', months: 1 }, { label: '3M', months: 3 }, { label: '6M', months: 6 }, { label: '1Y', months: 12 }, { label: 'All', months: 0 }];
  protected readonly months = signal(this.usual());
  protected readonly custom = signal<{ from: string; to: string } | null>(null);
  protected readonly chosen = signal<string | null>(null);
  protected readonly hover = signal<string | null>(null);

  /** From the list or the link, so the sheet has its heading before its prices. */
  protected readonly name = computed(() => this.store.all()?.find((i) => i.isin === this.isin())?.name ?? this.stocks.name());
  protected readonly last = computed<Bar | null>(() => this.detail()?.bars.at(-1) ?? null);
  protected readonly sign = computed(() => { const c = this.detail()?.currency ?? ''; return SIGNS[c] ?? c; });
  protected readonly from = computed(() => {
    const bars = this.detail()?.bars ?? [];
    if (!bars.length) { return ''; }
    if (this.custom()) { return this.custom()!.from < bars[0][0] ? bars[0][0] : this.custom()!.from; }
    // The newest stored day at or before the period's start, so a day back from Monday is Friday.
    const start = this.months() === 0 ? '' : shift(bars.at(-1)![0], this.months());
    return bars.filter((b) => b[0] <= start && b[4]).at(-1)?.[0] ?? bars[0][0];
  });
  protected readonly to = computed(() => this.custom()?.to ?? this.last()?.[0] ?? '');
  protected readonly shown = computed(() => (this.detail()?.bars ?? []).filter((b) => b[0] >= this.from() && b[0] <= this.to()));
  /** Each short period's stored prices once read, as bars with a time and only a close; kept, so going back to one draws at once. */
  private readonly ticks = signal<{ isin: string; read: Record<number, Bar[] | undefined> }>({ isin: '', read: {} });
  private readonly drawn = computed(() => { const t = this.ticks(); return t.isin === this.isin() ? t.read[this.months()] : undefined; });
  /** Not answered yet: the daily closes drawn meanwhile would be another line, gone a moment later. */
  protected readonly waiting = computed(() => !this.custom() && !!SPANS[this.months()] && !this.drawn());
  /** What the chart draws: the short periods' own prices where stored, else the daily closes. */
  protected readonly line = computed(() => {
    const bars = this.custom() ? undefined : this.drawn();
    return bars?.length ? bars : this.shown();
  });
  protected readonly newest = computed(() => [...this.shown()].reverse());
  protected readonly reportDates = computed(() => new Map((this.detail()?.reportDays ?? []).map((r) => [r.date, r])));
  private readonly before = computed(() => {
    const bars = this.detail()?.bars ?? [];
    return new Map(bars.map((b, i) => [b[0], i ? bars[i - 1][4] : '']));
  });
  protected readonly read = computed(() => {
    const at = this.hover() ?? this.chosen();
    return [...this.line(), ...this.shown()].find((b) => b[0] === at) ?? near(this.line(), at) ?? this.line().at(-1) ?? null;
  });
  /** The extremes are stored values themselves, kept as the strings stored. */
  protected readonly extremes = computed(() => {
    const day = !this.custom() && this.months() === -1, drawn = this.line() !== this.shown();
    const stored = (day && drawn ? this.line() : this.shown()).filter((b) => b[4]);
    // Over 24 hours of daily closes, the day before is only what the change is measured from.
    const bars = day && !drawn ? stored.slice(-1) : stored;
    if (!bars.length) { return null; }
    const high = (b: Bar) => b[2] || b[4], low = (b: Bar) => b[3] || b[4];
    const h = bars.reduce((a, b) => (Number(high(b)) > Number(high(a)) ? b : a)), l = bars.reduce((a, b) => (Number(low(b)) < Number(low(a)) ? b : a));
    return { high: high(h), highDay: h[0], low: low(l), lowDay: l[0] };
  });
  /** A gap that looks like a split puts the two ends on different scales. */
  protected readonly split = computed(() => this.shown().slice(1).some((b) => b[5] === 'split?'));
  /** From the first price drawn to the last. */
  protected readonly change = computed(() => {
    const bars = this.line().filter((b) => b[4]);
    if (bars.length < 2 || this.split() || !Number(bars[0][4])) { return null; }
    const percent = ((Number(bars.at(-1)![4]) / Number(bars[0][4]) - 1) * 100).toFixed(2), way = Math.sign(Number(percent));
    return { percent: (way > 0 ? '+' : way < 0 ? '−' : '') + percent.replace('-', '') + '%', way: way > 0 ? 'up' : way < 0 ? 'down' : '', since: this.brief(bars[0][0]) };
  });

  constructor() {
    effect(() => {
      const isin = this.isin();
      this.detail.set(null); this.failed.set(false); this.custom.set(null); this.chosen.set(null); this.hover.set(null); this.months.set(this.usual());
      this.load(isin).catch((e: Error) => { if (this.isin() === isin) { this.unknown.set(e.message === 'HTTP 404'); this.failed.set(true); } });
    });
    effect(() => { void this.loadTicks(this.isin(), this.months()); });
    inject(Live).follow(() => Promise.all([this.load(this.isin()), this.loadTicks(this.isin(), this.months())]));
    // The keyboard comes along, and goes back to the name it was opened from.
    const from = document.activeElement as HTMLElement | null;
    afterNextRender(() => this.sheet().nativeElement.focus({ preventScroll: true }));
    inject(DestroyRef).onDestroy(() => from?.focus?.({ preventScroll: true }));
  }

  private async load(isin: string): Promise<void> {
    const d = await this.api.get<InstrumentDetail>('holdings/' + encodeURIComponent(isin));
    // The reader may have opened another name while this one was on its way.
    if (this.isin() === isin) { this.detail.set(d); this.failed.set(false); }
  }
  /** Unread, what was read before stays, else the daily closes stand in. */
  private async loadTicks(isin: string, months: number): Promise<void> {
    const span = SPANS[months];
    if (!span) { return; }
    const rows = await this.api.get<[string, string][]>(`holdings/${encodeURIComponent(isin)}/ticks?span=${span}`).catch(() => null);
    if (this.isin() !== isin) { return; }
    this.ticks.update((t) => {
      const read = t.isin === isin ? t.read : {};
      return { isin, read: { ...read, [months]: rows?.map(([at, price]): Bar => [at, '', '', '', price, '']) ?? read[months] ?? [] } };
    });
  }
  protected pick(months: number): void { this.custom.set(null); this.months.set(months); remember('detail.months', months); }
  /** The period last picked, for any stock. */
  private usual(): number { const was = recall('detail.months', 3); return this.periods.some((p) => p.months === was) ? was : 3; }
  protected range(from: string, to: string): void { if (from && to) { this.custom.set(from <= to ? { from, to } : { from: to, to: from }); } }
  protected choose(day: string): void { this.chosen.update((c) => (c === day ? null : day)); }
  /** Today's price needs no date; an older one says whose day it is. */
  protected today(): string { return new Date().toLocaleDateString('sv'); }
  protected day(date: string): string { return `${date.slice(8, 10)} ${MONTHS[Number(date.slice(5, 7)) - 1]} ${date.slice(0, 4)}${date.slice(10)}`; }
  /** Without this year's number, and with the time where there is one. */
  protected brief(date: string): string { return this.day(date).replace(' ' + this.last()?.[0].slice(0, 4), ''); }
  protected note(b: Bar): string {
    const split = b[5] === 'split?' || (b[0].length > 10 && this.shown().some((d) => d[5] === 'split?' && d[0] === b[0].slice(0, 10)));
    return split ? 'Split?' : b[5] ? 'Close only' : '';
  }
  protected eps(date: string) { return this.reportDates().get(date.slice(0, 10)); }
  protected money(v: string, currency: string): string {
    return v === '' ? '–' : (v.startsWith('-') ? '−' : '') + (SIGNS[currency] ?? (currency ? currency + ' ' : '')) + v.replace(/^-/, '');
  }
  protected about(r: Report): string { return [r.when, r.eps].filter(Boolean).join(' · ') || r.status; }
  protected move(b: Bar): string {
    const prior = this.before().get(b[0]);
    return !prior || !b[4] || Number(b[4]) === Number(prior) ? '' : Number(b[4]) > Number(prior) ? 'up' : 'down';
  }
}
