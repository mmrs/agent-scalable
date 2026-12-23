import { Injectable } from '@angular/core';

/** One row of the list, every figure a string the server formatted. */
export interface Instrument {
  isin: string; name: string; symbol: string; tag: string; tagClass: 'holding' | 'watch' | 'sold';
  price: string; priceDay: string; gain: string; gainPercent: string; gainClass: '' | 'up' | 'down' | 'flat';
  gainSortValue: string; gainPercentSortValue: string;
}
export interface Listing { instruments: Instrument[]; synced: string; }
export interface Report { date: string; when: string; eps: string; status: string; }
export interface ReportDay { date: string; estimate: string; actual: string; currency: string; result: string; }
/** date, open, high, low, close, note; a price is empty where none is stored. */
export type Bar = [string, string, string, string, string, string];
export interface InstrumentDetail {
  name: string; isin: string; symbol: string; tag: string; tagClass: string; currency: string;
  bars: Bar[]; reportDays: ReportDay[]; reports: boolean; last: Report | null; next: Report | null;
}
/** What an action answers: what was done, or why it was not; both empty when a code is on its way. */
export interface Answer { said: string; error: string; }
export type Fields = Record<string, string> | [string, string][];
export interface Me { email: string; csrfName: string; csrf: string; }

/** The console's JSON API, under whatever path the console is published at. */
@Injectable({ providedIn: 'root' })
export class Api {
  /** ".../console/", from the base address the server wrote into the page. */
  readonly console = new URL('../', document.baseURI).href;

  get<T>(path: string): Promise<T> {
    // The header keeps sign-in from remembering this address and opening raw JSON after it.
    return fetch(this.console + 'api/' + path, {
      credentials: 'same-origin', cache: 'no-store', headers: { 'X-Requested-With': 'XMLHttpRequest' },
      signal: AbortSignal.timeout?.(15000),
    }).then((r) => {
      if (r.redirected && r.url.includes('/console/login')) {
        location.reload();
        return new Promise<T>(() => {});
      }
      if (!r.ok) { throw new Error('HTTP ' + r.status); }
      return r.json() as Promise<T>;
    });
  }

  /** A form post. The token is asked for each time: one kept from before a restart would be refused. */
  async send(path: string, fields: Fields = {}): Promise<Response> {
    const me = await this.get<Me>('me');
    const body = new URLSearchParams(fields);
    body.append(me.csrfName, me.csrf);
    return fetch(this.console + path, { method: 'POST', body, credentials: 'same-origin',
      headers: { 'X-Requested-With': 'XMLHttpRequest' }, signal: AbortSignal.timeout?.(45000) });
  }

  /** An action whose answer is JSON; anything else, a lost connection included, reads as its error. */
  async act<T extends { error: string } = Answer>(path: string, fields: Fields = {}): Promise<T> {
    try {
      const r = await this.send(path, fields);
      if (r.ok && r.headers.get('content-type')?.includes('json')) { return (await r.json()) as T; }
    } catch { /* told below */ }
    return { said: '', error: 'No answer came back, so it is not known whether that was done. Look before trying again.' } as unknown as T;
  }

  /** Signs out, here or everywhere, and shows the sign-in; a post that failed shows whichever is true. */
  async leave(path: string): Promise<void> {
    await this.send(path).catch(() => {});
    location.assign(this.console + 'login?signedout');
  }

  logo(isin: string): string { return this.console + 'holdings/logo?isin=' + encodeURIComponent(isin); }
}

/** This browser's own memory; where storage is off the page still works and forgets. */
export function recall<T>(key: string, fallback: T): T {
  try { const v = localStorage.getItem(key); return v === null ? fallback : (JSON.parse(v) as T); } catch { return fallback; }
}
export function remember(key: string, value: unknown): void {
  try { localStorage.setItem(key, JSON.stringify(value)); } catch { /* not kept */ }
}
