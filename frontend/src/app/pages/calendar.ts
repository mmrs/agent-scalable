import { Component, ElementRef, computed, inject, input, signal, viewChild } from '@angular/core';
import { Router } from '@angular/router';
import { Answer, Api } from '../api';
import { Clear } from '../clear';
import { Note } from '../code';
import { feed } from '../feed';
import { StockLink } from '../holdings/stocks';
import { Logo } from '../logo';
import { Page, Wait } from '../page';

interface Cell { date: string; number: number; inMonth: boolean; today: boolean; reports: number; held: number; reminders: number; }
interface Row { isin: string; name: string; symbol: string; tag: string; tagClass: string; when: string; estimate: string; actual: string; currency: string; result: string; status: string; }
interface Reminder { id: string; text: string; name: string; when: string; state: string; stoppable: boolean; }
interface CalendarData {
  month: string; label: string; previous: string; next: string; thisMonth: string; canPrevious: boolean; canNext: boolean;
  weeks: Cell[][]; days: { date: string; rows: Row[]; notes: Reminder[] }[]; selected: string; reportsInMonth: number; daysInMonth: number;
}

/** Earnings dates and reminders by day; the month and the day are in the address. */
@Component({
  selector: 'app-calendar',
  imports: [Clear, Page, Wait, Logo, Note, StockLink],
  template: `
    <app-page heading="Calendar"><button aside type="button" class="btn" (click)="compose()">＋ Reminder</button>
      @if (calendar.data(); as d) {
        <section class="month" [class.busy]="calendar.busy()">
          <div class="bar"><h2>{{ d.label }}</h2>
            @if (d.month !== d.thisMonth) { <button type="button" class="btn" (click)="go(d.thisMonth)">Today</button> }
            <button type="button" class="btn arrow" aria-label="Previous month" [disabled]="!d.canPrevious" (click)="go(d.previous)">‹</button>
            <button type="button" class="btn arrow" aria-label="Next month" [disabled]="!d.canNext" (click)="go(d.next)">›</button></div>
          <div class="grid">
            @for (w of names; track w) { <small>{{ w }}</small> }
            @for (week of d.weeks; track $index) { @for (c of week; track c.date) {
              <button type="button" [class.out]="!c.inMonth" [class.today]="c.today" [class.on]="c.date === chosen()" [attr.aria-pressed]="c.date === chosen()"
                [attr.aria-label]="long(c.date) + ', ' + c.reports + ' reports, ' + c.reminders + ' reminders'" (click)="go(c.date.slice(0, 7), c.date)">{{ c.number }}
                <span>@if (c.held) { <i class="held"></i> }@if (c.reports > c.held) { <i class="watch"></i> }@if (c.reminders) { <i class="note"></i> }</span></button>
            } }
          </div>
          <p class="key"><span><i class="held"></i>Holding</span><span><i class="watch"></i>Watched</span><span><i class="note"></i>Reminder</span></p>
        </section>
        <h2 class="daycap">{{ long(chosen()) }}</h2>
        <app-note [of]="answer()" />
        @if (day(); as on) {
          <ul class="card">
            @for (r of on.rows; track $index) {
              <li><a [stock]="r.isin" [named]="r.name"><app-logo [isin]="r.isin" [name]="r.name" />
                <span class="what"><b>{{ r.name }}</b><small>{{ r.symbol }}{{ r.when ? ' · ' + r.when : '' }}</small>
                  @if (r.estimate || r.actual) { <small>{{ r.estimate ? 'EPS estimate ' + r.estimate : '' }}{{ r.estimate && r.actual ? ' · ' : '' }}@if (r.actual) { actual <b class="{{ r.result }}">{{ r.actual }}</b> } {{ r.currency }}</small> }</span>
                <span class="tags">@if (r.tag) { <em class="{{ r.tagClass }}">{{ r.tag }}</em> }<small>{{ r.status }}</small></span></a></li>
            }
            @for (n of on.notes; track n.id) {
              <li class="mine"><span class="bell">🔔</span><span class="what"><b>{{ n.text }}</b><small>{{ n.state }} · {{ n.when }}{{ n.name ? ' · ' + n.name : '' }}</small></span>
                @if (n.stoppable) { <button type="button" class="btn danger" [disabled]="busy()" (click)="stop(n.id)">Stop</button> }</li>
            }
          </ul>
        } @else { <div class="blank">No held or watched name reports on this day, and there is no reminder.</div> }
        <p class="fine">{{ d.reportsInMonth }} {{ d.reportsInMonth === 1 ? 'report' : 'reports' }} on {{ d.daysInMonth }} {{ d.daysInMonth === 1 ? 'day' : 'days' }} in {{ d.label }}.</p>
      } @else { <app-wait [feed]="calendar" /> }
    </app-page>
    <dialog #sheet (click)="$event.target === sheet ? sheet.close() : null">
      <form (submit)="$event.preventDefault(); add(date.value, time.value, text.value)">
        <h2>Add a reminder</h2>
        <app-clear><input #text class="field" maxlength="300" required placeholder="Remind me…" aria-label="Text"></app-clear>
        <div><input #date class="field" type="date" required [value]="chosen()" aria-label="Day"><input #time class="field" type="time" required value="09:00" aria-label="Time"></div>
        <div class="btns"><button type="submit" class="btn main" [disabled]="busy()">Add</button><button type="button" class="btn" (click)="sheet.close()">Cancel</button></div>
      </form>
    </dialog>`,
  styles: `
    .month { position: relative; padding: 16px 14px 12px; border-radius: 22px; background: var(--card); border: 1px solid var(--line); box-shadow: var(--shadow); }
    .bar { display: flex; align-items: center; gap: 8px; padding: 0 4px 12px; } .bar h2 { flex: 1; margin: 0; font-size: 18px; letter-spacing: -.02em; } .arrow { width: 40px; padding: 0; font-size: 19px; }
    .grid { display: grid; grid-template-columns: repeat(7, 1fr); gap: 3px; } .grid > small { padding: 4px 0 6px; text-align: center; font-size: 11.5px; font-weight: 600; color: var(--muted); }
    .grid button { display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 4px; height: 52px; padding: 0; border: 0; border-radius: 14px; background: none; font-size: 15px; font-weight: 600; transition: background .15s; }
    .grid button:hover { background: var(--accenttint); } .grid .out { color: var(--muted); font-weight: 400; } .grid .today { color: var(--accent); box-shadow: inset 0 0 0 1.5px var(--accent); }
    .grid .on, .grid .on:hover { background: var(--accent); color: var(--accent-ink); }
    .grid span { display: flex; gap: 3px; height: 6px; } i { width: 6px; height: 6px; border-radius: 50%; } i.held { background: var(--up); } i.watch { background: var(--violet); } i.note { background: var(--amber); }
    .on i { box-shadow: 0 0 0 1.5px var(--accent-ink); }
    .key { display: flex; justify-content: center; gap: 18px; margin: 12px 0 0; font-size: 12px; color: var(--muted); } .key i { display: inline-block; margin-right: 6px; }
    ul { list-style: none; margin: 0; } li + li { border-top: 1px solid var(--line); } li a, .mine { display: flex; align-items: center; gap: 13px; padding: 12px 10px; border-radius: 16px; } li a[href]:hover { background: var(--accenttint); }
    .what { flex: 1; min-width: 0; } .what > b { display: block; font-size: 15px; font-weight: 600; line-height: 1.3; overflow-wrap: anywhere; } small { font-size: 12.5px; color: var(--muted); } .what small { display: block; margin-top: 1px; }
    .tags { flex: none; display: grid; justify-items: end; gap: 4px; } em { padding: 2px 9px; border-radius: 99px; background: var(--line); font-size: 12px; font-style: normal; font-weight: 600; color: var(--ink2); }
    em.holding { background: var(--uptint); color: var(--up); } em.watch { background: var(--accenttint); color: var(--accent); }
    .bell { display: grid; place-items: center; width: 42px; height: 42px; border-radius: 13px; background: color-mix(in srgb, var(--amber) 14%, transparent); font-size: 18px; }
    dialog { width: min(420px, calc(100vw - 28px)); padding: 0; border: 1px solid var(--line); border-radius: 24px; background: var(--card); color: var(--ink); box-shadow: var(--shadow); } dialog::backdrop { background: rgba(5, 7, 12, .6); backdrop-filter: blur(3px); }
    form { display: grid; gap: 12px; padding: 22px; } form h2 { margin: 0 0 4px; font-size: 18px; } form > div:not(.btns) { display: grid; grid-template-columns: minmax(0, 1.4fr) minmax(0, 1fr); gap: 10px; } form .field { width: 100%; }
    @media (max-width: 860px) { .month { padding: 10px 10px 11px; } .bar { padding-bottom: 6px; } .grid button { height: 46px; } .key { margin-top: 8px; } li a, .mine { padding: 10px 8px; } }
  `,
})
export class Calendar {
  private readonly api = inject(Api);
  private readonly router = inject(Router);
  private readonly sheet = viewChild.required<ElementRef<HTMLDialogElement>>('sheet');
  private readonly text = viewChild.required<ElementRef<HTMLInputElement>>('text');
  /** From the address. */
  readonly month = input<string>();
  readonly on = input<string>(undefined, { alias: 'day' });
  protected readonly names = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];
  protected readonly calendar = feed<CalendarData>(() => 'calendar?month=' + encodeURIComponent(this.month() ?? ''));
  protected readonly answer = signal<Answer | null>(null);
  protected readonly busy = signal(false);
  protected readonly chosen = computed(() => {
    const d = this.calendar.data(), asked = this.on() ?? '';
    return !d ? '' : asked.startsWith(d.month) && d.weeks.some((w) => w.some((c) => c.date === asked)) ? asked : d.selected;
  });
  protected readonly day = computed(() => this.calendar.data()?.days.find((x) => x.date === this.chosen() && x.rows.length + x.notes.length > 0));

  protected go(month: string, day?: string): void {
    this.answer.set(null);
    void this.router.navigate(['/calendar'], { queryParams: { month, day }, replaceUrl: true });
  }
  protected long(date: string): string {
    return date && new Date(date + 'T00:00:00Z').toLocaleDateString('en-GB', { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric', timeZone: 'UTC' });
  }
  protected compose(): void { this.sheet().nativeElement.showModal(); this.text().nativeElement.focus(); }
  protected async add(date: string, time: string, text: string): Promise<void> {
    const done = await this.act('calendar/reminder', { date, time, text });
    this.sheet().nativeElement.close();
    if (!done.error) { this.text().nativeElement.value = ''; this.go(date.slice(0, 7), date); this.answer.set(done); }
  }
  protected stop(id: string): void { void this.act('calendar/reminder/stop', { id }); }
  private async act(path: string, fields: Record<string, string>): Promise<Answer> {
    this.busy.set(true);
    const done = await this.api.act(path, fields);
    await this.calendar.refresh().catch(() => {});
    this.answer.set(done);
    this.busy.set(false);
    return done;
  }
}
