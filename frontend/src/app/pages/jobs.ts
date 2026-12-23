import { Component } from '@angular/core';
import { feed } from '../feed';
import { LivePill, Page, Wait } from '../page';

interface Run { at: string; ago: string; took: string; outcome: string; note: string; }
interface Job {
  name: string; schedule: string; next: string; nextIn: string; state: string; stateLabel: string; last: Run | null; runs: Run[];
  logs: { at: string; level: string; message: string }[]; dayRuns: number; dayWarned: number; dayFailed: number;
}
interface JobsData { jobs: Job[]; scheduled: number; failing: number; warning: number; running: number; now: string; zone: string; }

/** Every scheduled job: when it last ran, how it went and when it runs next. */
@Component({
  selector: 'app-jobs',
  imports: [Page, Wait, LivePill],
  template: `
    <app-page heading="Jobs"><app-live aside />
      @if (jobs.data(); as d) {
        <div class="tally"><div><b>{{ d.scheduled }}</b><span aria-hidden="true">⏱️</span> scheduled</div><div [class.run]="d.running"><b>{{ d.running }}</b><span aria-hidden="true">⏳</span> running</div>
          <div [class.warn]="d.warning"><b>{{ d.warning }}</b><span aria-hidden="true">⚠️</span> warned</div><div [class.error]="d.failing"><b>{{ d.failing }}</b><span aria-hidden="true">❌</span> failed</div></div>
        @if (!d.jobs.length) { <div class="blank">No job is scheduled in this process.</div> }
        @for (j of d.jobs; track j.name) {
          <details class="card">
            <summary>
              <div class="head"><div><b>{{ j.name }}</b><small [title]="j.schedule">{{ spoken(j.schedule) }}</small></div><em class="{{ j.state }}">{{ j.stateLabel }}</em></div>
              <div class="times"><div><small>Last run</small><b>{{ j.last?.ago ?? '–' }}</b>@if (j.last; as l) { <span>{{ l.at }}{{ l.took ? ' · ' + l.took : '' }}</span> }</div>
                <div><small>Next run</small><b>{{ j.nextIn }}</b><span>{{ j.next }}</span></div></div>
              @if (j.dayRuns) {
                <div class="day"><div class="bar"><i class="ok" [style.flex]="j.dayRuns - j.dayWarned - j.dayFailed"></i><i class="warn" [style.flex]="j.dayWarned"></i><i class="error" [style.flex]="j.dayFailed"></i></div>
                  <span>{{ j.dayRuns }} {{ j.dayRuns === 1 ? 'run' : 'runs' }} in 24 h</span><span title="Went well">✅ {{ j.dayRuns - j.dayWarned - j.dayFailed }}</span>@if (j.dayWarned) { <u class="warn" title="Warned">⚠️ {{ j.dayWarned }}</u> }@if (j.dayFailed) { <u class="error" title="Failed">❌ {{ j.dayFailed }}</u> }</div>
              }
              @if (j.last && j.last.note && j.last.outcome !== 'ok') { <p class="note {{ j.last.outcome }}">{{ j.last.note }}</p> }
            </summary>
            <div class="more">
              <h2>Recent runs</h2>
              @for (r of j.runs; track $index) { <div class="line"><i class="{{ r.outcome }}"></i><span>{{ r.at }}</span><small>{{ r.ago }}</small><b>{{ r.took }}</b></div> }
              @empty { <small>None recorded yet.</small> }
              <h2>Warnings and errors</h2>
              @for (l of j.logs; track $index) { <div class="log"><u class="{{ l.level === 'ERROR' ? 'error' : 'warn' }}">{{ l.level }}</u> <small>{{ l.at }}</small><p>{{ l.message }}</p></div> }
              @empty { <small>None in its recent runs.</small> }
            </div>
          </details>
        }
        <p class="fine">Tap a job for its last ten runs and the last day's warnings. Times are {{ d.zone }}, as of {{ d.now }}. Each scheduled report is listed after the schedule that runs it; one turned off shows as Off. Any other job turned off in its settings does not appear.</p>
      } @else { <app-wait [feed]="jobs" /> }
    </app-page>`,
  styles: `
    .tally { position: relative; display: grid; grid-template-columns: repeat(4, 1fr); margin-bottom: 14px; padding: 14px 4px; border-radius: 22px; background: var(--card); border: 1px solid var(--line); }
    .tally div { text-align: center; font-size: 12px; white-space: nowrap; color: var(--muted); } .tally span { font-size: 11px; } .tally div + div { border-left: 1px solid var(--line); }
    .tally b { display: block; font-size: 23px; letter-spacing: -.02em; color: var(--ink); } .tally .run b { color: var(--accent); } .tally .warn b { color: var(--amber); } .tally .error b { color: var(--down); }
    details { padding: 0; margin-bottom: 10px; } summary { list-style: none; cursor: pointer; padding: 15px 16px; border-radius: 22px; } summary::after { content: none; }
    .head { display: flex; justify-content: space-between; align-items: flex-start; gap: 10px; } .head > div { min-width: 0; } .head b { font-size: 15px; font-weight: 600; letter-spacing: -.01em; }
    small { font-size: 12.5px; color: var(--muted); } .head small { display: block; margin-top: 1px; overflow-wrap: anywhere; }
    em { flex: none; padding: 3px 10px; border-radius: 999px; font-size: 12px; font-style: normal; font-weight: 600; color: var(--ink2); background: var(--line); }
    em.ok { color: var(--up); background: var(--uptint); } em.warn { color: var(--amber); background: color-mix(in srgb, var(--amber) 14%, transparent); }
    em.error { color: var(--down); background: var(--downtint); } em.running { color: var(--accent); background: var(--accenttint); }
    .times { display: grid; grid-template-columns: 1fr 1fr; gap: 8px; margin-top: 11px; } .times > div { min-width: 0; padding: 9px 12px 10px; border: 1px solid var(--line); border-radius: 14px; background: var(--bg); } .times b { display: block; font-size: 15px; font-weight: 600; } .times span { font-size: 12px; color: var(--ink2); }
    .day { display: flex; flex-wrap: wrap; gap: 0 14px; margin-top: 12px; font-size: 12.5px; color: var(--ink2); } .bar { flex-basis: 100%; display: flex; gap: 2px; height: 5px; margin-bottom: 6px; } .bar i { border-radius: 99px; }
    u { text-decoration: none; font-weight: 600; } u.warn { color: var(--amber); } u.error { color: var(--down); }
    i.ok { background: var(--up); } i.warn { background: var(--amber); } i.error { background: var(--down); } i.running { background: var(--accent); }
    .note { margin: 12px 0 0; padding: 9px 12px; border-radius: 12px; font-size: 12.5px; overflow-wrap: anywhere; color: var(--ink2); background: color-mix(in srgb, var(--amber) 12%, transparent); } .note.error { background: var(--downtint); }
    .more { padding: 0 16px 16px; border-top: 1px solid var(--line); } .more h2 { margin: 16px 0 6px; font-size: 13px; font-weight: 600; color: var(--ink2); }
    .line { display: flex; align-items: center; gap: 10px; padding: 6px 0; font-size: 13px; } .line i { flex: none; width: 8px; height: 8px; border-radius: 50%; } .line b { margin-left: auto; font-weight: 600; }
    .log { padding: 7px 0; font-size: 12.5px; } .log p { margin: 2px 0 0; overflow-wrap: anywhere; color: var(--ink2); }
    @media (max-width: 860px) { .tally { margin-bottom: 10px; padding: 9px 4px; } .tally b { font-size: 20px; } summary { padding: 12px 13px; } details { margin-bottom: 8px; } .day { margin-top: 10px; } }
  `,
})
export class Jobs { protected readonly jobs = feed<JobsData>(() => 'jobs', true); protected readonly spoken = spoken; }

const DAYS: Record<string, string> = { '*': '', '?': '', 'MON-FRI': 'Mon to Fri', '1-5': 'Mon to Fri', 'SAT,SUN': 'at weekends', 'MON-SAT': 'Mon to Sat' };

/** "cron 0 30 16 * * MON-FRI" as "at 16:30, Mon to Fri"; a schedule it does not know stays as written. */
export function spoken(schedule: string): string {
  return schedule.replace(/(?:live \S+ = |cron )?((?:[\w*?/,-]+ ){5}[\w*?/,-]+)/g, (whole, cron: string) => {
    const [second, minute, hour, date, month, weekday] = cron.split(' '), days = DAYS[weekday];
    if (second !== '0' || !/^[*?]$/.test(date) || month !== '*' || days === undefined) { return whole; }
    const every = /^(?:\*|0)\/(\d+)$/.exec(minute), hours = /^(\d+)-(\d+)$/.exec(hour), number = /^\d+$/;
    const step = minute === '*' ? 'every minute' : every ? `every ${every[1]} min` : '';
    const when = number.test(minute) && /^\d+(,\d+)*$/.test(hour) ? 'at ' + hour.split(',').map((h) => h.padStart(2, '0') + ':' + minute.padStart(2, '0')).join(' and ')
      : hour === '*' && minute === '0' ? 'every hour' : hour === '*' ? step : step && hours ? `${step}, ${hours[1].padStart(2, '0')}:00 to ${hours[2].padStart(2, '0')}:59` : '';
    return when ? [when, days || (when.startsWith('at') ? 'every day' : '')].filter(Boolean).join(', ') : whole;
  });
}
