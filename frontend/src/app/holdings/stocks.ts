import { Location } from '@angular/common';
import { Directive, Injectable, computed, effect, inject, input, signal } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { NavigationEnd, Router } from '@angular/router';
import { filter } from 'rxjs';

/** The one instrument open over whatever page is shown; it is in the address as ?stock=, so Back closes it. */
@Injectable({ providedIn: 'root' })
export class Stocks {
  private readonly router = inject(Router);
  private readonly location = inject(Location);
  private readonly moved = toSignal(this.router.events.pipe(filter((e) => e instanceof NavigationEnd)));
  readonly isin = computed(() => { this.moved(); return this.router.parseUrl(this.router.url).queryParams['stock'] as string | undefined ?? ''; });
  /** The name it was opened by, for the heading until its own data arrives. */
  readonly name = signal('');
  /** Whether the page without it is the one before in this tab's history. */
  private pushed = false;

  constructor() { effect(() => { if (!this.isin()) { this.pushed = false; } }); }

  open(isin: string, name = ''): void {
    const over = !!this.isin();
    this.name.set(name);
    void this.go(isin, over).then((done) => { if (done && !over) { this.pushed = true; } });
  }
  /** This page's own address with the instrument open, for a tab of its own. */
  href(stock: string): string {
    this.moved();
    return this.location.prepareExternalUrl(this.router.serializeUrl(this.router.createUrlTree([], { queryParams: { stock }, queryParamsHandling: 'merge' })));
  }
  close(): void { if (this.pushed) { this.location.back(); } else { void this.go(null, true); } }
  private go(stock: string | null, replaceUrl: boolean): Promise<boolean> {
    return this.router.navigate([], { queryParams: { stock }, queryParamsHandling: 'merge', replaceUrl });
  }
}

/** A link on a stock's name: opens it over this page, or in a tab of its own when asked for one. */
@Directive({ selector: 'a[stock]', host: { '[attr.href]': 'stock() ? stocks.href(stock()) : null', '(click)': 'open($event)' } })
export class StockLink {
  protected readonly stocks = inject(Stocks);
  readonly stock = input.required<string>();
  readonly named = input('');
  protected open(e: MouseEvent): void {
    if (!this.stock() || e.ctrlKey || e.metaKey || e.shiftKey) { return; }
    e.preventDefault();
    this.stocks.open(this.stock(), this.named());
  }
}
