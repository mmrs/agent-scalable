import { Component } from '@angular/core';
import { feed } from '../feed';
import { LivePill, Page, Wait } from '../page';

interface Check { label: string; value: string; state: string; percent: number | null; }
interface HealthData { sections: { icon: string; title: string; state: string; checks: Check[] }[]; overall: 'ok' | 'warn' | 'error'; now: string; zone: string; }

/** The server, its host and database, the settings sync, the jobs and the power, each with its state. */
@Component({
  selector: 'app-health',
  imports: [Page, Wait, LivePill],
  template: `
    <app-page heading="Health"><app-live aside />
      @if (health.data(); as d) {
        <div class="overall {{ d.overall }}"><i></i><div><b>{{ says[d.overall] }}</b><small>As of {{ d.now }}</small></div></div>
        <div class="grid">
          @for (s of d.sections; track s.title) {
            <section class="card">
              <h2><span>{{ s.icon }}</span>{{ s.title }}<i class="{{ s.state }}"></i></h2>
              @for (c of s.checks; track $index) {
                <div class="check {{ c.state }}"><span>{{ c.label }}</span><b>{{ c.value }}</b>
                  @if (c.percent !== null) { <div class="meter"><i [style.width.%]="c.percent"></i></div> }</div>
              }
            </section>
          }
        </div>
        <p class="fine">Times are {{ d.zone }}. The broker session is not checked here: the console never calls the broker.</p>
      } @else { <app-wait [feed]="health" /> }
    </app-page>`,
  styles: `
    .overall { position: relative; display: flex; align-items: center; gap: 16px; padding: 18px; margin-bottom: 14px; border-radius: 22px; border: 1px solid var(--line); background: var(--card); --state: var(--up); --tint: var(--uptint); }
    .overall.warn { --state: var(--amber); --tint: color-mix(in srgb, var(--amber) 14%, transparent); } .overall.error { --state: var(--down); --tint: var(--downtint); }
    .overall > i { flex: none; width: 14px; height: 14px; margin: 8px; border-radius: 50%; background: var(--state); box-shadow: 0 0 0 8px var(--tint); }
    .overall b { display: block; font-size: 18px; letter-spacing: -.02em; } .overall small { color: var(--muted); font-size: 12.5px; }
    .grid { columns: 2 330px; column-gap: 14px; }
    section { break-inside: avoid; margin-bottom: 14px; padding: 15px 16px 10px; }
    h2 { display: flex; align-items: center; gap: 9px; margin: 0 0 6px; font-size: 15px; font-weight: 600; letter-spacing: -.01em; }
    h2 i { width: 9px; height: 9px; margin-left: auto; border-radius: 50%; background: var(--up); } h2 i.warn { background: var(--amber); } h2 i.error { background: var(--down); } h2 i.info { background: var(--muted); }
    .check { display: flex; flex-wrap: wrap; justify-content: space-between; gap: 2px 14px; padding: 9px 0; border-top: 1px solid var(--line); font-size: 13.5px; }
    .check span { color: var(--ink2); } .check b { flex: 1 1 auto; text-align: right; font-weight: 600; min-width: 0; overflow-wrap: anywhere; }
    .check.warn b { color: var(--amber); } .check.error b { color: var(--down); }
    .meter { flex-basis: 100%; height: 6px; margin-top: 5px; border-radius: 99px; background: var(--line); overflow: hidden; }
    .meter i { display: block; height: 100%; border-radius: 99px; background: var(--up); transition: width .6s cubic-bezier(.2, .8, .2, 1); }
    .warn .meter i { background: var(--amber); } .error .meter i { background: var(--down); } .info .meter i { background: var(--accent); }
    @media (max-width: 860px) { .overall { padding: 11px 14px; margin-bottom: 10px; } section { margin-bottom: 10px; padding: 12px 14px 6px; } .check { padding: 8px 0; } }
  `,
})
export class Health {
  protected readonly says = { ok: 'All good', warn: 'Something needs a look', error: 'Something is wrong' };
  protected readonly health = feed<HealthData>(() => 'health', true);
}
