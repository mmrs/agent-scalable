import { Component, computed, effect, inject, input } from '@angular/core';
import { Title } from '@angular/platform-browser';
import { Router, RouterLink } from '@angular/router';
import { feed } from '../feed';
import { Live } from '../live';
import { StockLink } from '../holdings/stocks';
import { Logo } from '../logo';
import { LivePill, Page, Wait } from '../page';
import { Series } from '../report/series';
import { Table } from '../report/table';
import { Roll } from '../roll';
import { ReportDocument, counted } from '../report/document';
import { Stars } from '../stars';
import { ReportEntry } from './reports';

/** One report or stored brief: the server's document, drawn block by block. */
@Component({
  selector: 'app-report',
  imports: [Roll, Page, Wait, LivePill, Series, Table, Logo, StockLink, RouterLink],
  template: `
    <app-page [heading]="heading()" [about]="about()" [wide]="true" [back]="back()" [backTo]="kind() ? 'All runs' : 'All reports'">
      @if (live()) { <app-live aside [stacked]="true" [synced]="report.data()?.synced ?? ''" [overdue]="overdue()" /> }
      @if (entry(); as e) { <button aside type="button" class="starred" [class.on]="stars.has(e.path)" [attr.aria-pressed]="stars.has(e.path)" aria-label="Star this report" (click)="stars.toggle(e.path, e.icon, e.title)">{{ stars.has(e.path) ? '★' : '☆' }}</button> }
      @if (page() === 'alerts') { <label class="day">Day<input type="date" [value]="day() || today()" [max]="today()" (change)="on($any($event.target))"></label> }
      @if (shown(); as d) {
        @for (b of d.blocks; track $index) {
          @switch (b.kind) {
            @case ('hero') { <section class="hero"><p>{{ b.label }}</p><strong [class]="b.tone">@if (figure.test(b.value)) { <app-roll [value]="b.value" [arrow]="true" /> } @else { {{ b.value }} }</strong>@for (l of b.lines; track $index) { <small [class]="l.tone">{{ l.text }}</small> }</section> }
            @case ('stats') { <div class="stats">@for (s of b.stats; track s.label) { <section><p>{{ s.label }}</p>@if (s.value) { <b [class]="s.tone">@if (figure.test(s.value)) { <app-roll [value]="s.value" [arrow]="true" /> } @else { {{ s.value }} }</b> }@for (l of s.lines; track $index) { <small [class]="l.tone">{{ l.text }}</small> }</section> }</div> }
            @case ('heading') { <h2>{{ b.text }}@if (b.side) { <small>{{ b.side }}</small> }</h2> }
            @case ('note') {
              @if (b.summary) { <details class="note" [class.warn]="b.warn"><summary>{{ b.summary }}</summary><p>{{ b.text }}</p><ul>@for (i of b.items; track $index) { <li>{{ i }}</li> }</ul></details> }
              @else if (!b.warn && (b.items.length > 3 || b.text.length > 280)) {
                <div class="note">@if (b.text ? '' : b.items[0]; as first) { <p>{{ first }}</p> }<details><summary>{{ b.text ? 'How to read this' : 'What this assumes' }}</summary>@if (b.text) { <p>{{ b.text }}</p> }<ul>@for (i of b.text ? b.items : b.items.slice(1); track $index) { <li>{{ i }}</li> }</ul></details></div>
              } @else { <div class="note" [class.warn]="b.warn">@if (b.text) { <p>{{ b.text }}</p> }@if (b.items.length) { <ul>@for (i of b.items; track $index) { <li>{{ i }}</li> }</ul> }</div> }
            }
            @case ('table') { <app-table [table]="b" [size]="size(d)" [memory]="memory(d, $index)" /> }
            @case ('series') { <app-series [series]="b" [size]="size(d)" [memory]="memory(d, $index)" /> }
            @case ('cards') { <div class="cards" [class.small]="!!b.cards[0]?.value">@for (c of b.cards; track $index) { <article>
              @if (c.title) { <h3>@if (c.isin) { <a class="name" [stock]="c.isin" [named]="c.title"><app-logo [isin]="c.isin" [name]="c.title" /><span>{{ c.title }}</span></a> } @else { <span>{{ c.title }}</span> }@if (c.change && !c.value) { <em [class]="c.tone">{{ c.change }}</em> }</h3> }
              @if (c.value) { <b>{{ c.value }}</b>@if (c.change) { <em [class]="c.tone">{{ c.change }}</em> } }@if (c.text) { <p>{{ c.text }}</p> }
              @for (l of c.links; track $index) { @if (l.href) { <a [href]="l.href" target="_blank" rel="noopener noreferrer">@if (l.sentiment; as s) { <i class="mood" [class]="s.tone">{{ s.text }}</i> }{{ l.text }} ↗</a> } @else { <small>@if (l.sentiment; as s) { <i class="mood" [class]="s.tone">{{ s.text }}</i> }{{ l.text }}</small> } }</article> }</div> }
            @case ('shares') { <section class="panel shares"><div>@for (s of b.shares; track $index; let i = $index) { <i [style.width.%]="s.percent" [style.background]="shade(i)" [title]="s.name"></i> }</div>
              <ul>@for (s of b.shares; track $index; let i = $index) { <li><i [style.background]="shade(i)"></i><span>{{ s.name }}</span><b>{{ s.value }}</b></li> }</ul></section> }
            @case ('signals') { @for (g of b.groups; track g.action) { <section class="panel signals"><header><em [class]="g.action === 'SELL' ? 'down' : 'up'">{{ g.action }}</em>{{ g.text }}</header>
              @for (s of g.signals; track s.isin) { <a [stock]="s.isin" [named]="s.name"><app-logo [isin]="s.isin" [name]="s.name" /><span><b>{{ s.name }}</b><small>{{ s.prices }}</small><small>{{ s.rule }}</small></span><strong [class]="s.tone">{{ s.percent }}</strong></a> }</section> } }
            @case ('cycles') { @for (c of b.cycles; track $index) { <section class="panel cycle"><header><b>{{ c.at }}</b><small>{{ c.meta }}</small></header>
              @for (e of c.entries; track $index) { <div><em [class]="e.tone">{{ e.kind }}</em><b>{{ e.name }}</b><p>{{ e.text }}</p></div> }</section> } }
          }
        }
        @if (kind() === 'portfolio') { <a class="now" routerLink="/reports/portfolio">Portfolio overview: your holdings as they stand now →</a> }
        <p class="fine">{{ d.foot }}</p>
      } @else { <app-wait [feed]="report" /> }
    </app-page>`,
  styles: `
    :host { display: block; position: relative; }
    .starred { flex: none; display: grid; place-items: center; width: 40px; height: 40px; padding: 0; border: 0; border-radius: 12px; background: none; } .starred:hover { background: var(--accenttint); } .starred { margin-right: -8px; font-size: 20px; color: var(--muted); } .starred.on { color: var(--amber); }
    h2 { position: relative; margin: 30px 4px 12px; font-size: 18px; font-weight: 700; letter-spacing: -.02em; } h2 small { margin-left: 9px; font-size: 13px; font-weight: 500; letter-spacing: 0; color: var(--muted); }
    .muted { color: var(--muted); } .now { display: block; margin: 18px 4px 0; font-size: 13.5px; font-weight: 600; color: var(--accent); }
    .day { position: relative; display: flex; align-items: center; gap: 10px; margin: 0 4px 14px; font-size: 13px; color: var(--ink2); } .day input { padding: 9px 12px; border: 1px solid var(--line); border-radius: 12px; background: var(--card); color: var(--ink); font: inherit; font-size: 16px; }
    .hero, .stats section, .cards article { position: relative; border: 1px solid var(--line); background: var(--card); box-shadow: var(--shadow); }
    .hero { margin-bottom: 14px; padding: 20px; border-radius: 24px; } .hero p, .stats p { margin: 0; color: var(--ink2); font-size: 13px; } .hero strong { display: block; margin: 3px 0 8px; font-size: 36px; line-height: 1.15; letter-spacing: -.035em; } .hero small { display: block; margin-top: 5px; font-size: 13px; } .hero small:not(.up, .down) { color: var(--muted); }
    .stats { display: grid; grid-template-columns: repeat(auto-fit, minmax(150px, 1fr)); gap: 10px; margin-bottom: 14px; } .stats section { min-width: 0; padding: 14px; border-radius: 18px; } .stats b { display: block; margin: 2px 0 4px; font-size: 19px; letter-spacing: -.025em; overflow-wrap: anywhere; }
    .stats small { display: block; font-size: 12px; line-height: 1.5; } .stats small:not(.up, .down) { color: var(--muted); }
    .note { position: relative; margin: 14px 4px; font-size: 13px; line-height: 1.55; color: var(--ink2); overflow-wrap: anywhere; } .note p, .note ul { max-width: 72ch; } .note p { margin: 0; } .note details { margin-top: 6px; } .note ul { margin: 6px 0 0; padding-left: 18px; } .note li + li { margin-top: 5px; } .note summary { padding: 4px 0; cursor: pointer; font-weight: 600; } .note summary + p { margin-top: 9px; }
    .note.warn { margin: 14px 0; padding: 12px 15px; border-radius: 14px; background: color-mix(in srgb, var(--amber) 12%, transparent); color: var(--ink); }
    .cards { display: grid; grid-template-columns: repeat(auto-fill, minmax(260px, 1fr)); gap: 10px; } .cards.small { grid-template-columns: repeat(auto-fit, minmax(200px, 1fr)); }
    @media (max-width: 1000px) { .cards.small:has(> article:nth-child(4):last-child) { grid-template-columns: 1fr 1fr; } }
    .cards:not(.small) article:only-child { grid-column: 1 / -1; } article p { max-width: 72ch; } article { min-width: 0; padding: 15px; border-radius: 18px; overflow-wrap: anywhere; }
    h3 { display: flex; align-items: center; gap: 10px; margin: 0 0 6px; font-size: 14.5px; font-weight: 600; line-height: 1.35; } h3 .name { display: flex; align-items: center; gap: 10px; } .name:hover { color: var(--accent); } h3 app-logo { transform: scale(.8); margin: -4px; } .small h3 { font-size: 13px; font-weight: 500; color: var(--ink2); } article > b { display: block; font-size: 18px; letter-spacing: -.02em; } article em { font-size: 13.5px; font-style: normal; font-weight: 600; } h3 .name { min-width: 0; } h3 em { flex: none; margin-left: auto; }
    article p { margin: 4px 0 0; font-size: 13.5px; color: var(--ink2); line-height: 1.55; } article > a, article > small { display: block; margin-top: 9px; font-size: 13px; line-height: 1.4; color: var(--accent); } article > a + a { padding-top: 9px; border-top: 1px solid var(--line); }
    .mood { display: inline-block; margin-right: 7px; padding: 1px 8px; border-radius: 99px; background: var(--line); font-size: 11px; font-style: normal; font-weight: 700; line-height: 1.5; } .mood.up { background: var(--uptint); } .mood.down { background: var(--downtint); }
    .shares > div { display: flex; gap: 2px; height: 14px; border-radius: 99px; overflow: hidden; } .shares ul { display: grid; grid-template-columns: repeat(auto-fit, minmax(210px, 1fr)); gap: 0 24px; list-style: none; margin: 12px 0 0; padding: 0; } .shares li { display: flex; align-items: center; gap: 9px; padding: 5px 0; font-size: 13px; } .shares li i { flex: none; width: 10px; height: 10px; border-radius: 4px; } .shares span { flex: 1; min-width: 0; } .shares b { font-weight: 600; }
    header { display: flex; align-items: center; gap: 9px; margin-bottom: 8px; font-size: 13px; color: var(--ink2); } header em, .cycle em { flex: none; padding: 2px 9px; border-radius: 99px; background: var(--line); font-size: 11.5px; font-style: normal; font-weight: 700; } em.up { background: var(--uptint); } em.down { background: var(--downtint); } article em.up, article em.down { background: none; }
    .signals a { display: flex; align-items: center; gap: 13px; margin: 0 -10px; padding: 11px 10px; border-radius: 15px; } .signals a:hover { background: var(--accenttint); } .signals span { flex: 1; min-width: 0; } .signals b { display: block; font-size: 14.5px; font-weight: 600; } .signals small { display: block; font-size: 12.5px; color: var(--muted); } .signals strong { font-size: 15px; }
    .cycle header b { font-size: 16px; color: var(--ink); } .cycle header small { color: var(--muted); } .cycle > div { padding: 11px 0; border-top: 1px solid var(--line); } .cycle > div b { margin-left: 9px; font-size: 14px; font-weight: 600; } .cycle > div p { margin: 5px 0 0; font-size: 13.5px; color: var(--ink2); overflow-wrap: anywhere; }
    @media (max-width: 860px) {
      h2 { margin: 22px 4px 9px; } .hero { margin-bottom: 8px; padding: 14px 16px; border-radius: 20px; } .hero strong { margin: 1px 0 4px; font-size: 32px; } .hero small { margin-top: 3px; }
      .stats { gap: 8px; margin-bottom: 10px; } .stats section { padding: 11px 13px; border-radius: 16px; } .note { margin: 10px 4px; } .note.warn { margin: 10px 0; padding: 10px 13px; }
      .cards { gap: 8px; } article { padding: 12px 14px; } article > a { margin-top: 4px; padding: 6px 0; } article > a + a { padding-top: 9px; }
    }
    @media (max-width: 360px) { .stats b { font-size: 16px; } }
    /* Two abreast: the odd one out takes the row instead of leaving a hole beside it. */
    @media (max-width: 520px) {
      .stats { grid-template-columns: 1fr 1fr; } .stats section:last-child:nth-child(odd) { grid-column: 1 / -1; } .stats section:last-child:nth-child(odd):not(:has(small)) { display: flex; align-items: baseline; justify-content: space-between; } .stats section:last-child:nth-child(odd):not(:has(small)) b { margin: 0; }
      .cards.small { display: block; border: 1px solid var(--line); border-radius: 18px; background: var(--card); } .small article { display: grid; grid-template-columns: minmax(0, 1fr) auto minmax(56px, auto); align-items: baseline; gap: 0 12px; padding: 11px 14px; border: 0; border-radius: 0; background: none; box-shadow: none; }
      .small article + article { border-top: 1px solid var(--line); } .small h3 { margin: 0; } .small article > b { font-size: 15.5px; } .small article em { text-align: right; } .small article p, .small article > a, .small article > small { grid-column: 1 / -1; margin-top: 1px; font-size: 12.5px; }
    }
  `,
})
export class Report {
  protected readonly stars = inject(Stars);
  /** From the address: a report's page, with the alert journal's day, or a brief's kind and day. */
  readonly page = input<string>();
  readonly kind = input<string>();
  readonly day = input<string>();
  protected readonly path = computed(() => (this.kind() ? ['research', this.kind()!, this.day()!] : ['reports', this.page()!]).map(encodeURIComponent).join('/')
    + (this.page() === 'alerts' && this.day() ? '?day=' + encodeURIComponent(this.day()!) : ''));
  private readonly router = inject(Router);
  /** As a date field writes it: 2026-12-23. */
  protected today(): string { return new Date().toLocaleDateString('sv'); }
  /** Always the day itself: left out for today, a page open since yesterday would not reload. */
  protected on(field: HTMLInputElement): void { field.value ||= this.today(); void this.router.navigate([], { queryParams: { day: field.value }, replaceUrl: true }); }
  protected readonly report = feed<ReportDocument>(() => this.path());
  private readonly list = feed<ReportEntry[]>(() => 'reports');
  protected readonly shown = computed(() => { const d = this.report.data(); return d && counted(d); });
  /** "Market brief · 21 Dec 2026": the day goes under the title, which then fits on one line. */
  private readonly title = computed(() => (this.shown()?.title ?? this.entry()?.title ?? '').split(' · '));
  /** Names a block by the report and its heading: its place moves whenever a note comes or goes. */
  protected memory(d: ReportDocument, at: number): string {
    const b = d.blocks[at], heading = d.blocks.slice(0, at).reverse().find((x) => x.kind === 'heading');
    const own = b.kind === 'series' ? b.title : [heading?.kind === 'heading' ? heading.text : '', ...(b.kind === 'table' ? b.columns.filter((c) => !c.optional).map((c) => c.label) : [])].join(',');
    return (this.kind() ?? this.page()) + '/' + own;
  }
  /** Realized P&L lists everything on one page, as asked; the others turn pages. */
  protected size(d: ReportDocument): number { return this.page() === 'pnl' ? Number.MAX_SAFE_INTEGER : d.pageSize; }
  protected readonly heading = computed(() => this.title()[0]);
  protected readonly about = computed(() => {
    const line = this.shown()?.dateline ?? '';
    return [...(/\d\d\.\d\d\.\d{4}/.test(line) ? [] : this.title().slice(1)), line].filter(Boolean).join(' · ');
  });
  /** Every report but the alerts' own is told when what it is built from is stored. */
  protected readonly live = computed(() => !!this.page() && this.page() !== 'alerts');
  /** Transactions are read around the clock; prices rest with the market, so their age is no fault. */
  protected readonly overdue = computed(() => ['pnl', 'volume', 'cash-flow'].includes(this.page() ?? '') ? 1200 : 0);
  protected readonly back = computed(() => this.kind() ? '/research/' + this.kind() : '/reports');
  protected readonly entry = computed(() => {
    const path = this.kind() ? '/console/research/' + this.kind() : '/console/reports/' + this.page();
    return this.list.data()?.find((r) => r.path === path);
  });

  constructor() {
    const title = inject(Title), live = inject(Live);
    effect(() => { const name = this.report.data()?.title ?? this.entry()?.title; if (name) { title.setTitle(name); } });
    live.follow(() => (this.live() ? this.report.refresh() : Promise.resolve()));
  }
  /** Money, a count or a percent, whose digits can turn; anything worded is plain text. */
  protected readonly figure = /^[+−-]?[€$£¥]?\d[\d,.]*%?$/;
  protected shade(at: number): string { return ['var(--accent)', 'var(--violet)', 'var(--teal)', 'var(--amber)', 'var(--up)', 'var(--down)', 'var(--muted)', 'var(--ink2)'][at % 8]; }
}
