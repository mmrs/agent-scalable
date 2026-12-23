import { Component, ElementRef, computed, effect, inject, signal, untracked } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Answer, Api } from '../api';
import { Code, Note } from '../code';
import { feed } from '../feed';
import { Page, Wait } from '../page';
import { Ask, Held, Setting, SettingRow } from './setting';

interface Section { id: string; title: string; icon: string; description: string | null; parts: { title: string | null; rows: SettingRow[] }[]; changed: number; pending: number; live: number; }
interface SettingsData {
  groups: { title: string; icon: string; sections: Section[] }[]; total: number; live: number; pending: string[]; held: Held | null; refusal: string | null; lastSync: string | null;
  history: { at: string; key: string; from: string; to: string; source: string }[]; historyTotal: number; restartable: boolean; restartHeld: string | null; zone: string;
  chat: { choices: { name: string; model: string; answering: boolean }[]; held: string | null; until: string | null };
}

/** Every setting in its section; a change, and a restart, waits for a code sent to Telegram. */
@Component({
  selector: 'app-settings',
  imports: [Page, Wait, Code, Note, Setting, RouterLink],
  template: `
    <app-page heading="Settings" about="Every change is confirmed with a code sent to Telegram.">
      @if (settings.data(); as d) {
        @if (d.refusal) { <app-note [of]="{ said: '', error: 'A change in the database was refused, and the previous values are still in force. The next start will fail until it is fixed: ' + d.refusal }" /> }
        @if (d.held; as h) { @if (!about()) { <button type="button" class="waiting" (click)="show(h.key)"><b>A change waits for its code</b>{{ h.key }}</button> } }
        <label class="search"><svg viewBox="0 0 24 24"><circle cx="11" cy="11" r="7"/><path d="M20 20l-3.5-3.5"/></svg><input type="search" placeholder="Find a setting" aria-label="Find a setting" autocomplete="off" (input)="query.set($any($event.target).value)"></label>
        @for (g of blocks(); track g.title) {
          <h2 class="daycap">{{ g.title }}</h2>
          <div class="group">
            @for (s of g.sections; track s.id) {
              <section>
                <button type="button" class="name" [attr.aria-expanded]="isOpen(s.id)" (click)="toggle(s.id)"><span class="ico">{{ s.icon }}</span><b>{{ s.title }}</b>
                  @if (s.pending) { <em class="warn">{{ s.pending }} waiting</em> } @if (s.changed) { <em>{{ s.changed }} changed</em> }<i></i></button>
                @if (isOpen(s.id)) {
                  <div class="inside">@if (s.description) { <p class="quiet">{{ s.description }}</p> }
                    @for (p of s.parts; track p.title) { @if (p.title) { <h3>{{ p.title }}</h3> }
                      @for (r of p.rows; track r.key) { <app-setting [id]="'set-' + r.key" [row]="r" [held]="d.held?.key === r.key ? d.held : null" [answer]="about() === r.key ? answer() : null" [busy]="busy()" (ask)="ask(r.key, $event)" /> } }</div>
                }
              </section>
            }
          </div>
        } @empty { <div class="blank">No setting matches.</div> }

        @if (d.chat.choices.length > 1) {
          <section class="panel first"><h2>Who answers in Telegram</h2>
            <app-note [of]="chatAnswer()" />
            @if (d.chat.until) { <app-code [until]="d.chat.until" label="Switch" [busy]="busy()" (enter)="chat('settings/chat-provider/confirm', { code: $event })" (stop)="chat('settings/chat-provider/cancel')">Answer with {{ d.chat.held }}?</app-code> }
            @else {
              @for (c of d.chat.choices; track c.name) { <div class="who"><p><b>{{ c.name }}</b><small>{{ c.model }}</small></p>
                @if (c.answering) { <em>Answering</em> } @else { <button type="button" class="btn" [attr.aria-label]="'Switch to ' + c.name" [disabled]="busy()" (click)="chat('settings/chat-provider', { provider: c.name })">Switch</button> }</div> }
              <p class="quiet">The same choice as /use in the chat. The conversation starts fresh after a switch; the briefs keep their own provider.</p>
            }</section>
        }
        @if (d.restartable) {
          <section class="panel first" id="restart"><h2>Restart</h2>
            <app-note [of]="restartAnswer()" />
            @if (restarting()) { <div class="spin" aria-hidden="true"></div> }
            @else if (d.restartHeld) { <app-code [until]="d.restartHeld" label="Restart" [busy]="busy()" (enter)="restart('settings/restart/confirm', $event)" (stop)="restart('settings/restart/cancel')">Restart the agent?</app-code> }
            @else {
              <p class="quiet">@if (d.pending.length) { {{ d.pending.length }} saved {{ d.pending.length === 1 ? 'change applies' : 'changes apply' }} at the next start: {{ d.pending.join(', ') }}. } @else { Nothing waits for a start. }</p>
              @if (sure()) {
                <p class="quiet">A code goes to Telegram first. Then, for about a minute, nothing runs: no alerts, reports or chat, a report due then is skipped, and a broker sign-in still in progress is ended. The same version, the broker session, your sign-ins and all stored data stay.</p>
                <div class="btns"><button type="button" class="btn main" [disabled]="busy()" (click)="restart('settings/restart')">Send the code</button><button type="button" class="btn" (click)="sure.set(false)">Cancel</button></div>
              } @else { <button type="button" class="btn" [class.main]="d.pending.length" (click)="sure.set(true)">Restart the agent</button> }
            }</section>
        }
        <section class="panel"><h2>Recent changes</h2>
          @for (c of d.history; track $index) { <div class="change"><b>{{ c.key }}</b><p><s>{{ c.from || '(empty)' }}</s> → <strong>{{ c.to || '(empty)' }}</strong></p><small>{{ c.at }} · {{ c.source }}</small></div> } @empty { <p class="quiet">No changes recorded yet.</p> }
          @if (d.historyTotal > 0) { <a class="btn" routerLink="/activity" [queryParams]="{ filter: 'settings' }">All {{ d.historyTotal }} in Activity</a> }</section>
        <p class="fine">{{ d.total }} settings, {{ d.live }} of them applying at once. Last synced {{ d.lastSync ?? 'never' }}. Times are {{ d.zone }}.</p>
      } @else { <app-wait [feed]="settings" /> }
    </app-page>`,
  styles: `
    .search { position: relative; display: flex; align-items: center; gap: 10px; height: 46px; padding: 0 15px; border-radius: 15px; background: var(--card); border: 1px solid var(--line); color: var(--muted); } .search:focus-within { border-color: var(--accent); box-shadow: 0 0 0 3px var(--accenttint); }
    .search input { flex: 1; min-width: 0; height: 100%; border: 0; outline: 0; background: none; color: var(--ink); } svg { flex: none; width: 18px; height: 18px; fill: none; stroke: currentColor; stroke-width: 2; stroke-linecap: round; }
    .group { position: relative; border-radius: 22px; background: var(--card); border: 1px solid var(--line); box-shadow: var(--shadow); } .group section + section { border-top: 1px solid var(--line); }
    .name { display: flex; align-items: center; gap: 13px; width: 100%; padding: 13px 16px; border: 0; background: none; text-align: left; } .name b { flex: 1; font-size: 15px; font-weight: 600; } .ico { display: grid; place-items: center; width: 38px; height: 38px; border-radius: 12px; background: var(--accenttint); font-size: 18px; }
    .name i { width: 8px; height: 8px; margin: 0 4px; border: solid var(--muted); border-width: 0 2px 2px 0; transform: rotate(45deg); transition: transform .2s; } .name[aria-expanded='true'] i { transform: rotate(-135deg); }
    em { flex: none; padding: 2px 9px; border-radius: 99px; background: var(--accenttint); color: var(--accent); font-size: 12px; font-style: normal; font-weight: 600; } em.warn { background: color-mix(in srgb, var(--amber) 14%, transparent); color: var(--amber); }
    .inside { padding: 0 16px 6px; } h3 { margin: 14px 0 10px; font-size: 13px; font-weight: 600; color: var(--accent); }
    .waiting { position: relative; display: block; width: 100%; margin-bottom: 14px; padding: 13px 16px; border: 1px solid var(--accent); border-radius: 16px; background: var(--accenttint); text-align: left; font-size: 12.5px; overflow-wrap: anywhere; } .waiting b { display: block; font-size: 14px; }
    .who { display: flex; align-items: center; justify-content: space-between; gap: 14px; min-height: 56px; border-top: 1px solid var(--line); } h2 + app-note + .who { border: 0; } .who p { margin: 0; min-width: 0; } .who b { display: block; font-size: 14.5px; } .who small { overflow-wrap: anywhere; } .who + .quiet { margin: 10px 0 0; }
    .first { margin-top: 26px; } .change { padding: 11px 0; border-top: 1px solid var(--line); font-size: 13px; overflow-wrap: anywhere; } h2 + .change { border: 0; padding-top: 0; } .change b { font-weight: 600; } .change p { margin: 2px 0; } s, small { color: var(--muted); } strong { color: var(--up); font-weight: 600; } .change + .btn { margin-top: 6px; }
    .spin { width: 28px; height: 28px; border: 3px solid var(--line); border-top-color: var(--accent); border-radius: 50%; animation: spin 1s linear infinite; } @keyframes spin { to { transform: rotate(1turn); } }
    @media (max-width: 860px) { .name { padding: 10px 14px; } .first { margin-top: 18px; } }
  `,
})
export class Settings {
  private readonly api = inject(Api);
  private readonly box = inject<ElementRef<HTMLElement>>(ElementRef).nativeElement;
  protected readonly settings = feed<SettingsData>(() => 'settings');
  protected readonly query = signal('');
  private readonly open = signal(new Set<string>());
  /** The setting last acted on, and what the action answered. */
  protected readonly about = signal('');
  protected readonly answer = signal<Answer | null>(null);
  protected readonly chatAnswer = signal<Answer | null>(null);
  protected readonly restartAnswer = signal<Answer | null>(null);
  protected readonly restarting = signal(false);
  protected readonly sure = signal(false);
  protected readonly busy = signal(false);
  protected readonly shown = computed(() => {
    const words = this.query().trim().toLowerCase().split(/\s+/).filter(Boolean), groups = this.settings.data()?.groups ?? [];
    if (!words.length) { return groups; }
    const fits = (r: SettingRow) => { const text = `${r.key} ${r.label} ${r.description ?? ''}`.toLowerCase(); return words.every((w) => text.includes(w)); };
    return groups.map((g) => ({ ...g, sections: g.sections.map((s) => ({ ...s, parts: s.parts.map((p) => ({ ...p, rows: p.rows.filter(fits) })).filter((p) => p.rows.length) })).filter((s) => s.parts.length) })).filter((g) => g.sections.length);
  });

  /** Neighbouring groups of one section share a card: a heading over each would only say its name twice. */
  protected readonly blocks = computed(() => this.shown().reduce<{ title: string; sections: Section[]; lone: boolean }[]>((all, g) => {
    const last = all.at(-1), lone = g.sections.length === 1;
    return lone && last?.lone ? [...all.slice(0, -1), { title: 'Other', sections: [...last.sections, ...g.sections], lone }] : [...all, { title: g.title, sections: g.sections, lone }];
  }, []));

  constructor() {
    // A link to one setting, as a waiting change's, opens its section.
    const asked = effect(() => {
      if (!this.settings.data()) { return; }
      asked.destroy();
      if (location.hash.startsWith('#set-')) { untracked(() => this.show(decodeURIComponent(location.hash.slice(5)))); }
    });
  }
  protected isOpen(id: string): boolean { return this.query().trim() !== '' || this.open().has(id); }
  protected toggle(id: string): void { this.open.update((o) => { const next = new Set(o); if (!next.delete(id)) { next.add(id); } return next; }); }
  protected show(key: string): void {
    const section = this.settings.data()?.groups.flatMap((g) => g.sections).find((s) => s.parts.some((p) => p.rows.some((r) => r.key === key)));
    if (!section) { return; }
    this.open.update((o) => new Set(o).add(section.id));
    setTimeout(() => this.box.querySelector('#' + CSS.escape('set-' + key))?.scrollIntoView({ block: 'center', behavior: 'smooth' }), 60);
  }
  protected async ask(key: string, { path, fields }: Ask): Promise<void> {
    this.busy.set(true);
    const done = await this.api.act(path, fields);
    await this.settings.refresh().catch(() => {});
    this.about.set(key);
    this.answer.set(done);
    this.busy.set(false);
  }
  protected async chat(path: string, fields: Record<string, string> = {}): Promise<void> {
    this.busy.set(true);
    this.chatAnswer.set(await this.api.act(path, fields));
    await this.settings.refresh().catch(() => {});
    this.busy.set(false);
  }
  protected async restart(path: string, code?: string): Promise<void> {
    this.busy.set(true);
    const done = await this.api.act(path, code ? { code } : {});
    this.restartAnswer.set(done);
    this.sure.set(false);
    this.busy.set(false);
    if (code && !done.error) { this.restarting.set(true); this.untilBack(false); return; }
    await this.settings.refresh().catch(() => {});
  }
  /** Down, then back: reloading before the old process has gone would only find it again. */
  private untilBack(down: boolean): void {
    setTimeout(async () => {
      const up = await fetch(this.api.console + 'manifest.webmanifest', { cache: 'no-store' }).then((r) => r.ok, () => false);
      if (up && down) { location.reload(); } else { this.untilBack(down || !up); }
    }, 2000);
  }
}
