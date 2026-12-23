import { Component, ElementRef, computed, effect, inject, signal } from '@angular/core';
import { NgTemplateOutlet } from '@angular/common';
import { toSignal } from '@angular/core/rxjs-interop';
import { NavigationEnd, Router, RouterLink, RouterOutlet } from '@angular/router';
import { filter, map } from 'rxjs';
import { Api, Me } from './api';
import { Detail } from './holdings/detail';
import { Stocks } from './holdings/stocks';
import { Mark } from './mark';
import { screen } from './screen';
import { Stars, inApp } from './stars';

interface Place { icon: string; label: string; path: string; }

/** The frame: a menu that opens over the page and closes by itself, from ☰ on a wide screen and from the tab bar's More on a phone. */
@Component({
  selector: 'app-root',
  imports: [RouterOutlet, RouterLink, NgTemplateOutlet, Mark, Detail],
  host: { '[class.beside]': 'beside()', '(document:keydown.escape)': 'more.set(false)' },
  template: `
    <button type="button" class="fold" [class.open]="more()" aria-controls="side" [attr.aria-expanded]="more()" [attr.aria-label]="more() ? 'Close the menu' : 'Open the menu'"
      (click)="more.set(!more())"><svg viewBox="0 0 24 24"><path d="M4 6h16M4 12h16M4 18h16"/></svg></button>
    <aside class="side" id="side" [class.open]="more()">
      <div class="brand"><app-mark /><div><b>Scalable Portfolio</b><small>Read-only monitor</small></div></div>
      @for (p of main; track p.path) { <ng-container [ngTemplateOutlet]="item" [ngTemplateOutletContext]="{ $implicit: p }" />
        @if (p.path === 'reports') { @for (s of stars.all(); track s.href) { <a class="item star" [routerLink]="to(s.href)" [class.on]="url() === to(s.href)" (click)="more.set(false)"><span>{{ s.icon }}</span>{{ s.title }}</a> } } }
      <div class="cap">System</div>
      @for (p of system; track p.path) { <ng-container [ngTemplateOutlet]="item" [ngTemplateOutletContext]="{ $implicit: p }" /> }
      <ng-template #item let-p>
        <a class="item" [routerLink]="'/' + p.path" [class.on]="here() === p.path" [attr.aria-current]="here() === p.path ? 'page' : null" (click)="more.set(false)"><span>{{ p.icon }}</span>{{ p.label }}</a>
      </ng-template>
      <div class="end">
        @if (me(); as m) {
          <a class="who" routerLink="/profile" (click)="more.set(false)"><i>{{ m.email.charAt(0).toUpperCase() }}</i><span>{{ m.email }}</span></a>
<button type="button" (click)="api.leave('logout')">Sign out</button>
        }
        <p>Mechanical threshold rules, not investment advice.</p>
      </div>
    </aside>
    @if (more()) { <div class="shade" (click)="more.set(false)"></div> }
    <div class="stage" [inert]="more() || (!!stocks.isin() && !beside())"><router-outlet /></div>
    @if (stocks.isin(); as isin) { @if (!beside()) { <div class="shade over" (click)="stocks.close()"></div> }<app-detail [isin]="isin" [over]="!beside()" [inert]="more()" /> }
    <nav class="tabs" aria-label="Main">
      <a routerLink="/holdings" [class.on]="here() === 'holdings'" (click)="more.set(false)"><svg viewBox="0 0 24 24"><path d="M4 17l5-5 4 3 7-8M15 7h5v5"/></svg>Holdings</a>
      <a routerLink="/reports" [class.on]="here() === 'reports'" (click)="more.set(false)"><svg viewBox="0 0 24 24"><path d="M5 20V10M12 20V4M19 20v-7"/></svg>Reports</a>
      <a routerLink="/transactions" [class.on]="here() === 'transactions'" (click)="more.set(false)"><svg viewBox="0 0 24 24"><path d="M7 4v14M7 18l-3-3M7 18l3-3M17 20V6M17 6l-3 3M17 6l3 3"/></svg>Trades</a>
      <a routerLink="/calendar" [class.on]="here() === 'calendar'" (click)="more.set(false)"><svg viewBox="0 0 24 24"><path d="M5 6h14v14H5zM5 10h14M9 3v4M15 3v4"/></svg>Calendar</a>
      <button type="button" (click)="more.set(!more())" [attr.aria-expanded]="more()"><svg viewBox="0 0 24 24"><path d="M5 7h14M5 12h14M5 17h14"/></svg>More</button>
    </nav>`,
  styles: `
    :host { display: block; min-height: 100dvh; --side: 60px; }
    .side { position: fixed; inset: 0 auto 0 0; z-index: 50; width: 244px; padding: 20px 12px 14px; display: flex; flex-direction: column;
      gap: 2px; overflow-y: auto; overscroll-behavior: contain; background: var(--card); border-right: 1px solid var(--line);
      transform: translateX(-102%); visibility: hidden; transition: transform .24s cubic-bezier(.2, .8, .2, 1), visibility .24s; } .side.open { transform: none; visibility: visible; box-shadow: var(--shadow); }
    .side > * { flex-shrink: 0; }
    .brand { display: flex; align-items: center; gap: 11px; padding: 0 8px 18px; }
    .brand app-mark { width: 36px; height: 36px; }
    .brand b { display: block; font-size: 14.5px; letter-spacing: -.01em; } .brand small { color: var(--muted); font-size: 12px; }
    .item { display: flex; align-items: center; gap: 12px; padding: 10px 12px; border-radius: 12px; font-size: 14px; font-weight: 500; color: var(--ink2);
      transition: background .15s, color .15s; }
    .item span { width: 20px; text-align: center; }
    .item:hover { background: var(--accenttint); color: var(--ink); }
    .item.on { background: var(--accenttint); color: var(--accent); font-weight: 600; }
    .item.star { padding: 8px 12px 8px 24px; font-size: 13.5px; }
    .cap { padding: 16px 12px 6px; font-size: 11.5px; font-weight: 600; color: var(--muted); }
    .end { margin-top: auto; padding: 14px 8px 0; }
    .who { display: flex; align-items: center; gap: 10px; font-size: 12.5px; color: var(--ink2); min-width: 0; }
    .who i { flex: none; display: grid; place-items: center; width: 30px; height: 30px; border-radius: 50%; background: var(--accent);
      color: var(--accent-ink); font-style: normal; font-weight: 700; }
    .who span { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
    .end button { width: 100%; margin-top: 12px; padding: 9px; border: 1px solid var(--line); border-radius: 11px; background: none; color: var(--down); font-size: 13px; font-weight: 600; }
    .end p { margin: 12px 0 0; font-size: 11px; color: var(--muted); }
    .stage { position: relative; margin-left: var(--side); overflow-x: clip; }
    /* A glow behind the title instead of a boxed banner. */
    .stage::before { content: ''; position: absolute; inset: 0 0 auto; height: 260px; background: var(--glow); pointer-events: none;
      mask-image: linear-gradient(#000, transparent); -webkit-mask-image: linear-gradient(#000, transparent); }
    .tabs { display: none; }
    .shade { position: fixed; inset: 0; z-index: 46; background: rgba(5, 7, 12, .55); backdrop-filter: blur(3px); } .shade.over { z-index: 49; background: rgba(5, 7, 12, .45); backdrop-filter: none; }
    /* Beside its own list where there is room, so one name after another can be looked at. */
    @media (min-width: 1180px) {
      :host(.beside) { --sheet: min(calc((100% - var(--side)) * 7 / 12), calc(100% - var(--side) - 400px)); }
      :host(.beside) .stage { margin-right: var(--sheet); } :host(.beside) app-detail { width: var(--sheet); box-shadow: none; } 
    }
    /* The page has the whole width once its column clears the button by itself. */
    @media (min-width: 1220px) { :host(:not(.beside)) { --side: 0px; } }
    .fold { display: none; }
    @media (min-width: 861px) {
      /* The button stays put while a short window scrolls the menu under it. */
      .brand { position: sticky; top: -20px; z-index: 1; margin-top: -20px; padding-top: 20px; background: var(--card); }
      .fold { position: fixed; top: 21px; left: 13px; z-index: 41; display: grid; place-items: center; width: 34px; height: 34px; padding: 0; border: 0; border-radius: 10px;
        background: none; color: var(--ink2); transition: left .24s cubic-bezier(.2, .8, .2, 1), background .15s; }
      .fold.open { left: 202px; z-index: 51; } .fold:hover { background: var(--accenttint); color: var(--ink); }
      .fold svg { width: 20px; height: 20px; fill: none; stroke: currentColor; stroke-width: 2; stroke-linecap: round; }
    }
    @media (max-width: 860px) {
      :host { --tabs: calc(68px + env(safe-area-inset-bottom)); }
      .stage { margin: 0; padding-bottom: var(--tabs); }
      /* From the left: a panel parked past the right edge widens the page on a phone. */
      /* Over the tab bar, so the menu's end is never behind it. */
      .side { width: min(290px, 84vw); padding-top: calc(20px + env(safe-area-inset-top)); padding-bottom: calc(18px + env(safe-area-inset-bottom));
        border: 0; }
      .shade.over { z-index: 43; }
      .tabs { position: fixed; inset: auto 0 0 0; z-index: 45; display: grid; grid-template-columns: repeat(5, 1fr); padding: 6px 6px calc(6px + env(safe-area-inset-bottom));
        background: var(--glass); backdrop-filter: saturate(1.6) blur(18px); -webkit-backdrop-filter: saturate(1.6) blur(18px); border-top: 1px solid var(--line); }
      .tabs a, .tabs button { display: flex; flex-direction: column; align-items: center; gap: 3px; padding: 5px 0 3px; border: 0; background: none;
        color: var(--muted); font-size: 11px; font-weight: 600; }
      .tabs svg { width: 23px; height: 23px; fill: none; stroke: currentColor; stroke-width: 2; stroke-linecap: round; stroke-linejoin: round; }
      .tabs .on, .tabs [aria-expanded='true'] { color: var(--accent); }
    }
  `,
})
export class App {
  protected readonly api = inject(Api);
  protected readonly more = signal(false);
  protected readonly me = signal<Me | null>(null);
  protected readonly stocks = inject(Stocks);
  protected readonly stars = inject(Stars);
  protected readonly to = inApp;
  private readonly router = inject(Router);
  protected readonly url = toSignal(this.router.events.pipe(filter((e) => e instanceof NavigationEnd), map((e) => e.urlAfterRedirects.split('?')[0])), { initialValue: '' });
  /** The menu entry this page belongs to; a brief is one of the reports. */
  protected readonly here = computed(() => { const top = this.url().split('/')[1]; return top === 'research' ? 'reports' : top; });
  protected readonly main: Place[] = [
    { icon: '📈', label: 'Holdings', path: 'holdings' }, { icon: '📄', label: 'Reports', path: 'reports' },
    { icon: '💸', label: 'Transactions', path: 'transactions' }, { icon: '📅', label: 'Calendar', path: 'calendar' }];
  protected readonly system: Place[] = [
    { icon: '⚙️', label: 'Settings', path: 'settings' }, { icon: '🩺', label: 'Health', path: 'health' },
    { icon: '🔑', label: 'Session', path: 'session' }, { icon: '⏱️', label: 'Jobs', path: 'jobs' },
    { icon: '📜', label: 'Activity', path: 'activity' }, { icon: '👤', label: 'Profile', path: 'profile' }];

  private readonly roomy = screen('(min-width: 1180px)');
  /** The detail stands next to the holdings it was opened from, both usable; anywhere else it lies over the page. */
  protected readonly beside = computed(() => !!this.stocks.isin() && this.here() === 'holdings' && this.roomy());
  constructor() {
    const box = inject<ElementRef<HTMLElement>>(ElementRef).nativeElement;
    let from: HTMLElement | null = null;
    // The keyboard goes into the menu with it, and back to what opened it.
    effect(() => {
      if (this.more()) {
        from = document.activeElement as HTMLElement | null;
        setTimeout(() => (box.querySelector<HTMLElement>('.side .item.on') ?? box.querySelector<HTMLElement>('.side .item'))?.focus({ preventScroll: true }), 60);
      } else if (from) { from.focus({ preventScroll: true }); from = null; }
    });
    this.api.get<Me>('me').then((m) => this.me.set(m)).catch(() => {});
  }
}
