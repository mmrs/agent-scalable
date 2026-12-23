import { Injectable, effect, inject, signal } from '@angular/core';
import { Api, recall, remember } from './api';

export interface Star { href: string; icon: string; title: string; }

/** A page's address in the app, from its address under the console: /console/reports/pnl is /reports/pnl. */
export function inApp(path: string): string { return '/' + (path.split('/console/')[1] ?? ''); }

/** Starred reports, as the pages not yet in the app read them too: full addresses in this browser's storage. */
@Injectable({ providedIn: 'root' })
export class Stars {
  private readonly api = inject(Api);
  readonly all = signal(recall<Star[]>('reports.starred', []).filter((s) => s.href?.includes('/console/')));

  constructor() { effect(() => remember('reports.starred', this.all())); }

  has(path: string): boolean { return this.all().some((s) => inApp(s.href) === inApp(path)); }
  toggle(path: string, icon: string, title: string): void {
    const href = new URL(inApp(path).slice(1), this.api.console).pathname;
    this.all.update((all) => this.has(path) ? all.filter((s) => inApp(s.href) !== inApp(path)) : [...all, { href, icon, title }]);
  }
}
