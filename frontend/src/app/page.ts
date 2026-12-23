import { Component, DestroyRef, computed, inject, input, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Feed } from './feed';
import { Live } from './live';

/** Says whether the page is keeping up with the server and, where it is told, how old the last broker read is. */
@Component({
  selector: 'app-live',
  host: { '[class.stacked]': 'stacked()' },
  template: `<span [class.lost]="!live.fresh() || late()" [title]="synced() ? 'When this was last read from the broker' : ''"><i></i><span role="status">{{ live.fresh() ? 'Live' : 'Connecting' }}</span>@if (ago(); as a) { <small><b>· </b>{{ a }}</small> }</span>`,
  styles: `
    :host > span { display: flex; align-items: center; gap: 7px; height: 34px; font-size: 12.5px; font-weight: 600; color: var(--ink2); white-space: nowrap; }
    i { width: 7px; height: 7px; border-radius: 50%; background: var(--up); animation: pulse 2s ease-in-out infinite; }
    small b { font-weight: 500; } small { margin-left: -2px; font-weight: 500; color: var(--muted); font-size: 12.5px; }
    /* On a phone, the age goes under the word, so a title with buttons beside it keeps its one line. */
    @media (max-width: 860px) {
      :host(.stacked) > span { display: grid; grid-template-columns: 1fr auto; align-content: center; gap: 0 6px; font-size: 12px; line-height: 1.3; }
      :host(.stacked) i { justify-self: end; align-self: center; } :host(.stacked) small { grid-column: 1 / -1; margin: 0; text-align: right; font-size: 11.5px; } :host(.stacked) small b { display: none; }
    }
    .lost i { background: var(--amber); }
    @keyframes pulse { 50% { opacity: .3; } }
  `,
})
export class LivePill {
  protected readonly live = inject(Live);
  /** When the broker was last read, as the server states it; empty shows none. */
  readonly synced = input('');
  /** Seconds after which that read is overdue; 0 where reads pause by themselves, as with a closed market. */
  readonly overdue = input(0);
  readonly stacked = input(false);
  private readonly now = signal(Date.now());
  private readonly age = computed(() => { const at = Date.parse(this.synced()); return isNaN(at) ? null : Math.max(0, Math.round((this.now() - at) / 1000)); });
  protected readonly late = computed(() => this.overdue() > 0 && (this.age() ?? 0) > this.overdue());
  protected readonly ago = computed(() => {
    const s = this.age();
    if (s === null) { return ''; }
    return (s < 60 ? s + ' s' : s < 3600 ? Math.floor(s / 60) + ' min' : s < 86400 ? Math.floor(s / 3600) + ' h' : Math.floor(s / 86400) + ' d') + ' ago';
  });

  constructor() {
    const clock = setInterval(() => this.now.set(Date.now()), 1000);
    inject(DestroyRef).onDestroy(() => clearInterval(clock));
  }
}

/** A page's frame: its title over the glow, a slot beside the title, the content below. */
@Component({
  selector: 'app-page',
  host: { '[class.wide]': 'wide()' },
  imports: [RouterLink],
  template: `
    <main>
      <header><div class="line">@if (back(); as b) { <a class="back" [routerLink]="b" [attr.aria-label]="backTo()"><svg viewBox="0 0 24 24"><path d="M15 5l-7 7 7 7"/></svg></a> }<h1>{{ heading() }}</h1><ng-content select="[aside]" /></div>
        <div class="under">@if (about()) { <p>{{ about() }}</p> }<ng-content select="[beside]" /></div></header>
      <ng-content />
    </main>`,
  styles: `
    :host { display: block; }
    main { position: relative; max-width: 820px; margin: 0 auto; padding: 0 18px 40px; }
    /* Figures and charts take the room a big screen has; text keeps its own measure. */
    :host(.wide) main { max-width: 1080px; }
    header { position: relative; padding: calc(26px + env(safe-area-inset-top)) 2px 20px; }
    .line { display: flex; align-items: center; justify-content: space-between; gap: 12px; min-height: 36px; }
    h1 { flex: 1; min-width: 0; margin: 0; font-size: 30px; font-weight: 700; letter-spacing: -.03em; line-height: 1.15; }
    .back { flex: none; display: grid; place-items: center; width: 40px; height: 40px; margin: 0 -6px 0 -10px; border-radius: 12px; color: var(--accent); } .back:hover { background: var(--accenttint); } .back svg { width: 23px; height: 23px; fill: none; stroke: currentColor; stroke-width: 2.2; stroke-linecap: round; stroke-linejoin: round; }
    .under { display: flex; align-items: center; justify-content: space-between; gap: 12px; } p { margin: 8px 0 0; max-width: 60ch; color: var(--ink2); font-size: 14px; }
    @media (max-width: 860px) { header { padding: calc(14px + env(safe-area-inset-top)) 2px 14px; } h1 { font-size: 26px; } p { margin-top: 4px; font-size: 13.5px; } main { padding-bottom: 20px; } }
    @media (max-width: 400px) { main { padding-inline: 12px; } }
  `,
})
export class Page {
  readonly heading = input.required<string>();
  readonly about = input('');
  /** Where the arrow before the title leads, and its name for a screen reader. */
  readonly back = input('');
  readonly wide = input(false);
  readonly backTo = input('Back');
  constructor() { scrollTo(0, 0); }
}

/** What stands in for a page's data until it arrives, or when it could not. */
@Component({
  selector: 'app-wait',
  template: `
    @if (feed().failed()) {
      <div class="blank">This could not be loaded.<button type="button" class="solid" (click)="feed().load()">Try again</button></div>
    } @else {
      <div class="card ghosts" aria-busy="true">@for (n of [1, 2, 3, 4, 5]; track n) { <div><i></i><span><u></u><u></u></span></div> }</div>
    }`,
  styles: `
    .ghosts > div { display: flex; align-items: center; gap: 13px; padding: 12px 8px; } span { flex: 1; }
    i, u { display: block; background: var(--line); border-radius: 13px; animation: fade 1.4s ease-in-out infinite; }
    i { width: 40px; height: 40px; } u { height: 11px; width: 45%; margin: 5px 0; } u + u { width: 22%; }
    @keyframes fade { 50% { opacity: .4; } }
  `,
})
export class Wait { readonly feed = input.required<Feed<unknown>>(); }

export interface Paged { page: number; pages: number; pageNumbers: number[]; total: number; shownFrom: number; shownTo: number; }

/** The page buttons under a long list; the page is in the address, beside its filters. */
@Component({
  selector: 'app-pager',
  imports: [RouterLink],
  template: `
    @if (of().pages > 1) {
      <nav aria-label="Pages" (click)="top()">
        @for (n of of().pageNumbers; track $index) {
          @if (n < 0) { <span>…</span> }
          @else { <a routerLink="." [queryParams]="{ page: n || null }" queryParamsHandling="merge" [class.on]="n === of().page" [attr.aria-current]="n === of().page ? 'page' : null">{{ n + 1 }}</a> }
        }
      </nav>
    }
    @if (of().total > 0) { <p>{{ of().shownFrom }}–{{ of().shownTo }} of {{ of().total }}</p> }`,
  styles: `
    nav { display: flex; justify-content: center; flex-wrap: wrap; gap: 6px; margin-top: 22px; }
    a, span { display: grid; place-items: center; min-width: 38px; height: 38px; padding: 0 6px; border-radius: 12px; font-size: 13.5px; font-weight: 600; color: var(--ink2); }
    a { background: var(--card); border: 1px solid var(--line); }
    a.on { background: var(--accent); border-color: var(--accent); color: var(--accent-ink); }
    p { margin: 12px 0 0; text-align: center; font-size: 12.5px; color: var(--muted); }
  `,
})
export class Pager {
  readonly of = input.required<Paged>();
  protected top(): void { scrollTo(0, 0); }
}
