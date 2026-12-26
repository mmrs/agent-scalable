import { DestroyRef, Injectable, computed, effect, inject, signal, untracked } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { NavigationEnd, Router } from '@angular/router';
import { filter } from 'rxjs';
import { Api } from './api';

/**
 * How often a page asks, in seconds: Jobs counts down to the next run and Health draws a graph, so both
 * always every second. A page that is told of new data asks only while its line is down.
 */
const EVERY: Record<string, number> = { jobs: 1, health: 1, holdings: 5, transactions: 5 };
const USUAL = 30;

/** The pages told when something new is stored, and by which datasets; the clock is only their fallback. */
const PUSHED: Record<string, string[]> = {
  holdings: ['snapshot', 'transactions'], transactions: ['transactions'],
  'reports/portfolio': ['snapshot'], 'reports/projection': ['snapshot', 'transactions'], 'reports/pnl': ['transactions'], 'reports/volume': ['transactions'],
  'reports/cash-flow': ['transactions'], 'reports/earnings-reaction': ['snapshot'],
};
/** A line this quiet is lost, whatever the browser thinks: the server beats every 20 s. How long a line may be gone before the page says so. */
const SILENT = 50_000, GRACE = 5_000, AGAIN = 10_000;

/** Keeps the page in sight fresh: told where the server can tell, on a clock where it cannot. */
@Injectable({ providedIn: 'root' })
export class Live {
  private readonly router = inject(Router);
  private readonly moved = toSignal(this.router.events.pipe(filter((e) => e instanceof NavigationEnd)));
  /** "jobs", "holdings", "reports/projection". */
  private readonly page = computed(() => { this.moved(); return this.router.url.split(/[?#]/)[0].slice(1); });
  private readonly every = computed(() => EVERY[this.page()] ?? (this.page().startsWith('reports/') ? USUAL : 5));
  private left = 5;
  private readonly tasks = new Map<() => Promise<unknown>, boolean>();
  private readonly api = inject(Api);
  /** Whether the page has what the server has: its line is up, or its last timed read was answered. */
  readonly fresh = computed(() => this.pushed() ? this.up() : !this.missed());
  private readonly missed = signal(false);
  private readonly pushed = computed(() => this.page() in PUSHED);
  private readonly up = signal(false);
  private line: EventSource | null = null;
  private heard = 0; private lost = 0; private soon = 0; private again = 0;

  constructor() {
    effect(() => { this.page(); this.missed.set(false); this.left = untracked(this.every); });
    effect(() => { this.pushed(); untracked(() => this.listen()); });
    setInterval(() => {
      if (this.line && Date.now() - this.heard > SILENT) { this.hangUp(); this.listen(); }
      if (this.pushed() && this.up()) { return; }
      if (document.visibilityState !== 'visible') { return; }
      if (this.left <= 1) { this.now(); } else { this.left--; }
    }, 1000);
    document.addEventListener('visibilitychange', () => {
      this.listen();
      if (document.visibilityState === 'visible') { this.now(); }
    });
  }

  /** Runs the task on every tick until the calling component is gone; a slow one is never doubled. */
  follow(task: () => Promise<unknown>): void {
    this.tasks.set(task, false);
    inject(DestroyRef).onDestroy(() => this.tasks.delete(task));
  }

  /** Opens the line while a page that listens is in sight, and closes it otherwise. */
  private listen(): void {
    if (!this.pushed() || document.visibilityState !== 'visible') { this.hangUp(); return; }
    if (this.line) { return; }
    clearTimeout(this.again);
    const line = this.line = new EventSource(this.api.console + 'api/events');
    this.heard = Date.now();
    const alive = () => { this.heard = Date.now(); clearTimeout(this.lost); this.lost = 0; this.up.set(true); };
    // Whatever was stored while no line was open is read as it opens.
    line.addEventListener('hello', () => { alive(); this.read(); });
    line.addEventListener('beat', alive);
    for (const name of ['snapshot', 'transactions']) {
      line.addEventListener(name, () => { alive(); if (PUSHED[this.page()]?.includes(name)) { this.read(); } });
    }
    line.onerror = () => {
      if (!this.lost) { this.lost = window.setTimeout(() => this.up.set(false), GRACE); }
      // The browser tries a dropped line again itself, but gives up on one that was refused.
      if (line.readyState === EventSource.CLOSED && this.line === line) {
        this.line = null;
        this.again = window.setTimeout(() => this.listen(), AGAIN);
      }
    };
  }
  private hangUp(): void {
    this.line?.close(); this.line = null; this.up.set(false);
    clearTimeout(this.lost); clearTimeout(this.again); clearTimeout(this.soon); this.lost = 0;
  }
  /** One read for names that arrive together. */
  private read(): void { clearTimeout(this.soon); this.soon = window.setTimeout(() => this.now(), 400); }

  private now(): void {
    this.left = this.every();
    for (const [task, busy] of this.tasks) {
      if (busy) { continue; }
      this.tasks.set(task, true);
      // A miss keeps what is shown; the next tick tries again.
      task().then(() => this.missed.set(false), () => this.missed.set(true)).then(() => { if (this.tasks.has(task)) { this.tasks.set(task, false); } });
    }
  }
}
