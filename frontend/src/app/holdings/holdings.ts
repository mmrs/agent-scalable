import { Component, inject } from '@angular/core';
import { Router } from '@angular/router';
import { Live } from '../live';
import { Logo } from '../logo';
import { LivePill } from '../page';
import { Roll } from '../roll';
import { StockLink, Stocks } from './stocks';
import { HoldingsStore, SortKey, View } from './store';

/** Every followed instrument with its last stored price. */
@Component({
  selector: 'app-holdings',
  imports: [StockLink, Logo, Roll, LivePill],
  template: `
    <main>
      <header class="top">
        <div class="line"><h1>Holdings</h1>
          <app-live [synced]="store.synced()" /></div>
        @if (store.breadth(); as b) { @if (b.up + b.down > 0) {
          <div class="breadth"><div class="bar"><i [style.flex]="b.up"></i><u [style.flex]="b.down"></u></div>
            <p><span class="up">{{ b.up }} in profit</span><span class="down">{{ b.down }} at a loss</span></p></div>
        } }
      </header>
      <div class="tools">
        <label class="search"><svg viewBox="0 0 24 24"><circle cx="11" cy="11" r="7"/><path d="M20 20l-3.5-3.5"/></svg>
          <input #box type="search" maxlength="60" placeholder="Name, symbol or ISIN" aria-label="Search" autocomplete="off"
            [value]="store.query()" (input)="store.query.set($any($event.target).value)">
          @if (store.query()) { <button type="button" aria-label="Clear the search" (click)="store.query.set(''); box.focus()"><svg viewBox="0 0 24 24"><path d="M6 6l12 12M18 6L6 18"/></svg></button> }</label>
        <div class="views" role="group" aria-label="Show">
          @for (v of views; track v.key) {
            <button type="button" [class.on]="store.view() === v.key" [attr.aria-pressed]="store.view() === v.key" (click)="store.view.set(v.key)">{{ v.label }}<small>{{ store.counts()[v.key] }}</small></button>
          }
        </div>
        <div class="sorts" role="group" aria-label="Sort by">
          @for (s of sorts; track s.key) {
            <button type="button" [class.on]="store.order().by === s.key" [attr.aria-pressed]="store.order().by === s.key" (click)="store.sort(s.key)">{{ s.label }}@if (store.order().by === s.key) { <b>{{ arrow(s.key) }}</b> }</button>
          }
        </div>
      </div>
      @if (store.failed()) {
        <div class="empty">The list could not be loaded.<button type="button" (click)="retry()">Try again</button></div>
      } @else if (store.all() === null) {
        <ul class="list" aria-busy="true">@for (n of [1, 2, 3, 4, 5, 6, 7]; track n) { <li class="ghost"><i></i><div><u></u><u></u></div></li> }</ul>
      } @else if (store.shown().length === 0) {
        <div class="empty">{{ store.all()!.length === 0 ? 'No prices stored yet.' : store.view() === 'STARRED' && !store.query() ? 'Nothing starred yet. Tap ☆ beside a name to keep it here.' : 'No instrument matches.' }}</div>
      } @else {
        <ul class="list">
          @for (i of store.shown(); track i.isin) {
            <li>
              <a [stock]="i.isin" [named]="i.name" [class.here]="stocks.isin() === i.isin">
                <app-logo [isin]="i.isin" [name]="i.name" />
                <span class="name"><b>{{ i.name }}</b><small>{{ i.symbol || i.isin }}@if (i.tagClass !== 'holding') { <em [class]="i.tagClass">{{ i.tag }}</em> }</small></span>
                <span class="fig">
                  @if (i.price) { <b><app-roll [value]="i.price" /></b> }
                  @if (i.gain) { <span class="gain"><span [class]="i.gainClass">{{ i.gain }}</span><span class="pct {{ i.gainClass }}"><app-roll [value]="i.gainPercent" /></span></span> }
                  @else if (i.price && i.priceDay !== 'Today') { <small>{{ i.priceDay }}</small> }
                </span>
              </a>
              <button type="button" class="star" [class.on]="store.starred().has(i.isin)" [attr.aria-pressed]="store.starred().has(i.isin)" [attr.aria-label]="'Star ' + i.name" (click)="store.star(i.isin)"><svg viewBox="0 0 24 24"><path d="M12 3.6l2.6 5.3 5.8.8-4.2 4.1 1 5.8-5.2-2.7-5.2 2.7 1-5.8-4.2-4.1 5.8-.8z"/></svg></button>
            </li>
          }
        </ul>
      }
    </main>`,
  styleUrl: './holdings.css',
})
export class Holdings {
  protected readonly store = inject(HoldingsStore);
  protected readonly stocks = inject(Stocks);
  protected readonly views: { key: View; label: string }[] = [
    { key: 'STARRED', label: '★' }, { key: '', label: 'All' }, { key: 'HOLDING', label: 'Holdings' }, { key: 'WATCH', label: 'Watchlist' }, { key: 'SOLD', label: 'Sold' }];
  protected readonly sorts: { key: SortKey; label: string }[] = [
    { key: 'name', label: 'Name' }, { key: 'gainpct', label: 'Gain %' }, { key: 'gain', label: 'Gain' }];

  constructor() {
    scrollTo(0, 0);
    // The earlier page's links, ?isin=…, open the same instrument here.
    const asked = new URLSearchParams(location.search).get('isin');
    if (asked) { inject(Router).navigate(['/holdings'], { queryParams: { stock: asked }, replaceUrl: true }); }
    this.retry();
    inject(Live).follow(() => this.store.load());
  }
  protected retry(): void { this.store.load().catch(() => {}); }
  /** Names what the top of the list is: A first or Z first, best first or worst first. */
  protected arrow(by: SortKey): string {
    const down = this.store.order().dir > 0;
    return by === 'name' ? (down ? 'A–Z' : 'Z–A') : down ? '↓' : '↑';
  }
}
