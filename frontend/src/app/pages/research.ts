import { Component, computed, input } from '@angular/core';
import { RouterLink } from '@angular/router';
import { feed } from '../feed';
import { Page, Wait } from '../page';
import { inApp } from '../stars';

interface Run { label: string; time: string; by: string; path: string | null; reason: string | null; }

/** One brief's stored runs, newest first; a failed one shows why. */
@Component({
  selector: 'app-research',
  imports: [Page, Wait, RouterLink],
  template: `
    <app-page back="/reports" backTo="All reports" [heading]="market() ? 'Market brief' : 'Portfolio brief'" [about]="market() ? 'Indices, movers and news from each stored run.' : 'News on your holdings from each stored run, with that day’s price change.'">
      @if (runs.data(); as d) {
        @if (d.runs.length) {
          <div class="card">
            @for (r of d.runs; track $index; let i = $index) {
              @if (r.path) {
                <a [routerLink]="to(r.path)"><i class="ok"></i><span><b>{{ r.label }}</b><small>{{ r.time }} · {{ r.by }}</small></span>@if (i === d.latest) { <em>Latest</em> }<svg viewBox="0 0 24 24"><path d="M9 5l7 7-7 7"/></svg></a>
              } @else {
                <div class="row"><i class="bad"></i><span><b>{{ r.label }}</b><small>{{ r.time }} · {{ r.by }}</small>@if (r.reason) { <small class="why">{{ r.reason }}</small> }</span><em class="bad">Failed</em></div>
              }
            }
          </div>
          <p class="fine">Times are {{ d.zone }}.</p>
        } @else { <div class="blank">Nothing stored yet. The scheduled run stores one each weekday and it will appear here.</div> }
      } @else { <app-wait [feed]="runs" /> }
    </app-page>`,
  styles: `
    a, .row { display: flex; align-items: center; gap: 13px; padding: 13px 12px; border-radius: 17px; } a:hover { background: var(--accenttint); }
    i { flex: none; width: 9px; height: 9px; border-radius: 50%; } i.ok { background: var(--up); } i.bad { background: var(--down); }
    span { flex: 1; min-width: 0; } b { display: block; font-size: 15px; font-weight: 600; } small { display: block; margin-top: 2px; font-size: 12.5px; color: var(--muted); }
    .why { color: var(--down); overflow-wrap: anywhere; }
    em { flex: none; padding: 3px 10px; border-radius: 999px; background: var(--accenttint); color: var(--accent); font-size: 12px; font-style: normal; font-weight: 600; }
    em.bad { background: var(--downtint); color: var(--down); }
    svg { flex: none; width: 17px; height: 17px; fill: none; stroke: var(--muted); stroke-width: 2.2; stroke-linecap: round; stroke-linejoin: round; }
  `,
})
export class Research {
  readonly kind = input.required<string>();
  protected readonly market = computed(() => this.kind() === 'market');
  protected readonly to = inApp;
  protected readonly runs = feed<{ runs: Run[]; latest: number; zone: string }>(() => 'research/' + encodeURIComponent(this.kind()));
}
