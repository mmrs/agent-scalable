import { Component, computed, input } from '@angular/core';
import { RouterLink } from '@angular/router';
import { feed } from '../feed';
import { keepFilters } from '../filters';
import { Page, Paged, Pager, Wait } from '../page';

interface Entry { time: string; icon: string; category: string; title: string; from: string; to: string; by: string; }
interface ActivityData extends Paged { days: { label: string; entries: Entry[] }[]; counts: Record<string, number>; filter: string; filters: { key: string; label: string }[]; zone: string; }

/** Every settings change, sign-in and change the agent made, newest first. */
@Component({
  selector: 'app-activity',
  imports: [Page, Wait, Pager, RouterLink],
  template: `
    <app-page heading="Activity" about="Every settings change, sign-in and change the agent made.">
      @if (activity.data(); as d) {
        <nav class="chips" aria-label="Filter">
          @for (f of d.filters; track f.key) { <a routerLink="." [queryParams]="f.key === 'all' ? {} : { filter: f.key }" [class.on]="f.key === d.filter" [attr.aria-current]="f.key === d.filter ? 'page' : null">{{ f.label }}<small>{{ d.counts[f.key] || 0 }}</small></a> }
        </nav>
        <div [class.busy]="activity.busy()">
          @for (day of d.days; track day.label) {
            <h2 class="daycap">{{ day.label }}</h2>
            <ol class="card">
              @for (e of day.entries; track $index) {
                <li><span class="ico {{ e.category }}" aria-hidden="true">{{ e.icon }}</span>
                  <div><b>{{ e.title }}</b>
                    @if (e.category === 'settings') { <p><s>{{ e.from || '(empty)' }}</s><span aria-label="to">→</span><strong>{{ e.to || '(empty)' }}</strong></p> }
                    <small>{{ e.by }}</small></div>
                  <time>{{ e.time }}</time></li>
              }
            </ol>
          } @empty { <div class="blank first">Nothing recorded here yet.</div> }
          <app-pager [of]="d" />
        </div>
        <p class="fine">Times are {{ d.zone }}.</p>
      } @else { <app-wait [feed]="activity" /> }
    </app-page>`,
  styles: `
    ol { list-style: none; margin: 0; } li { display: flex; align-items: flex-start; gap: 13px; padding: 12px 10px; } li + li { border-top: 1px solid var(--line); }
    .ico { flex: none; display: grid; place-items: center; width: 38px; height: 38px; border-radius: 12px; background: var(--accenttint); font-size: 17px; }
    .ico.security { background: var(--downtint); } .ico.agent, .ico.system { background: var(--uptint); }
    li div { flex: 1; min-width: 0; } b { display: block; font-size: 14px; font-weight: 600; line-height: 1.4; overflow-wrap: anywhere; }
    p { display: flex; flex-wrap: wrap; align-items: center; gap: 4px 8px; margin: 5px 0 1px; font-size: 13px; } p > * { min-width: 0; overflow-wrap: anywhere; }
    s { color: var(--muted); } strong { padding: 1px 8px; border-radius: 7px; background: var(--uptint); color: var(--up); font-weight: 600; }
    small, time { font-size: 12.5px; color: var(--muted); } time { flex: none; padding-top: 1px; } .first { margin-top: 14px; }
    .chips small { color: inherit; font-size: 11px; }
  `,
})
export class Activity {
  readonly filter = input<string>();
  readonly page = input<string>();
  private readonly query = computed(() => new URLSearchParams({ filter: this.filter() ?? 'all', page: this.page() ?? '0' }).toString());
  protected readonly activity = feed<ActivityData>(() => 'activity?' + this.query());

  constructor() { keepFilters('activity', () => ({ filter: this.filter() })); }
}
