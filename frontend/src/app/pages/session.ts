import { Component, DestroyRef, inject, signal } from '@angular/core';
import { Answer, Api } from '../api';
import { Code, Note } from '../code';
import { feed } from '../feed';
import { Page, Wait } from '../page';

interface SessionData {
  current: { signedInAt: string; endsAt: string; reminderAt: string; remindedAt: string | null; ended: boolean; endedAt: string | null; mode: string; readOnly: boolean | null } | null;
  attempt: { id: string; at: string; summary: string; waiting: boolean } | null;
  signInAvailable: boolean; signInHeld: string | null; zone: string;
}
interface Started { message: string; link: string | null; error: string; }

/** The broker sign-in as last recorded, and the read-only sign-in, started behind a Telegram code. */
@Component({
  selector: 'app-session',
  imports: [Page, Wait, Code, Note],
  template: `
    <app-page heading="Broker session" about="The sign-in the agent reads your account with, as it last recorded it.">
      @if (session.data(); as d) {
        <app-note [of]="answer()" />
        @if (d.current; as c) {
          @if (c.readOnly === false && !c.ended) {
            <div class="warning"><b>This sign-in is not read-only</b>As one started from a terminal without <code>--local-read-only</code> is not. The agent still refuses every order, and its reads work as usual, but the CLI on this machine could trade with it. Start a read-only sign-in below to replace it.</div>
          }
          <section class="panel">
            <div class="state" [class.bad]="c.ended || c.endedAt || c.readOnly === false"><span>{{ c.ended || c.endedAt ? '🔒' : c.readOnly ? '🔐' : '⚠️' }}</span>
              <div><b>{{ c.endedAt ? 'Signed out' : c.ended ? 'Ended' : c.readOnly === null ? 'Not checked yet' : c.readOnly ? 'Read-only' : 'Not read-only' }}</b>
                <small>{{ c.endedAt ? 'noticed ' + c.endedAt : (c.ended ? 'ended about ' : 'ends about ') + c.endsAt }}</small></div></div>
            <dl><div><dt>First seen</dt><dd>{{ c.signedInAt }}</dd></div>
              @if (c.readOnly === false) { <div><dt>Declared mode</dt><dd>{{ c.mode || 'none' }}</dd></div> }
              <div><dt>Reminder</dt><dd>{{ c.remindedAt ? 'sent ' + c.remindedAt : 'due ' + c.reminderAt }}</dd></div>
              @if (d.attempt; as a) { <div><dt>Last attempt</dt><dd>{{ a.waiting ? 'started ' + a.at + ', waiting for you to finish it' : a.at + ' · ' + a.summary }}</dd></div> }</dl>
          </section>
        } @else {
          <section class="panel"><p class="quiet last">No sign-in recorded yet.</p>
            @if (d.attempt; as a) { <dl><div><dt>Last attempt</dt><dd>{{ a.waiting ? 'started ' + a.at + ', waiting for you to finish it' : a.at + ' · ' + a.summary }}</dd></div></dl> }</section>
        }
        @if (d.signInAvailable) {
          <section class="panel"><h2>Sign in again</h2>
            @if (started(); as s) {
              <p class="quiet">Open the link, sign in and approve in the Scalable app. The outcome, with the mode checked, arrives in Telegram, and this page updates by itself once the new sign-in is recorded.</p>
              @if (s.link) { <a class="btn main" [href]="s.link" target="_blank" rel="noopener noreferrer">Open the sign-in</a> }
              <pre>@if (s.link) {<ng-container>{{ s.message.split(s.link)[0] }}</ng-container><a [href]="s.link" target="_blank" rel="noopener noreferrer">{{ s.link }}</a>{{ rest(s.message, s.link) }}} @else {<ng-container>{{ s.message }}</ng-container>}</pre>
            } @else if (d.signInHeld) {
              <app-code [until]="d.signInHeld" label="Start" [busy]="busy()" (enter)="confirm($event)" (stop)="act('session/sign-in/cancel')">Start a read-only sign-in?</app-code>
            } @else {
              <p class="quiet">Starts the same read-only sign-in as /login in Telegram. You finish it in your own browser with your own credentials; it can only read.</p>
              <button type="button" class="btn" [class.main]="!d.current || d.current.ended || d.current.readOnly === false" [disabled]="busy()" (click)="act('session/sign-in')">Start a read-only sign-in</button>
            }
          </section>
        } @else { <p class="fine">The broker sign-in is not set up on this server.</p> }
        <p class="fine">The end is estimated from when the agent first saw this sign-in; the broker reports no end date. Access is what the sign-in declared, as the agent last read it on this machine; viewing this page asks the broker nothing. Times are {{ d.zone }}.</p>
      } @else { <app-wait [feed]="session" /> }
    </app-page>`,
  styles: `
    .state { display: flex; align-items: center; gap: 15px; padding-bottom: 16px; } .state > span { display: grid; place-items: center; width: 52px; height: 52px; border-radius: 17px; background: var(--uptint); font-size: 24px; } .state.bad > span { background: var(--downtint); }
    .state b { display: block; font-size: 20px; letter-spacing: -.02em; } .state small { color: var(--ink2); font-size: 13px; } .state.bad b { color: var(--down); }
    dl { margin: 0; } dl div { display: flex; justify-content: space-between; gap: 18px; padding: 11px 0; border-top: 1px solid var(--line); font-size: 13.5px; } dt { flex: none; color: var(--ink2); } dd { margin: 0; text-align: right; font-weight: 600; overflow-wrap: anywhere; }
    .warning { position: relative; margin-bottom: 14px; padding: 15px 17px; border-radius: 18px; background: var(--downtint); font-size: 13.5px; } .warning b { display: block; margin-bottom: 4px; color: var(--down); font-size: 14.5px; }
    pre { margin: 14px 0 0; padding: 13px; border-radius: 13px; background: var(--bg); font-size: 12.5px; white-space: pre-wrap; overflow-wrap: anywhere; } pre a { color: var(--accent); text-decoration: underline; text-underline-offset: 3px; } .last { margin: 0; }
  `,
})
export class Session {
  private readonly api = inject(Api);
  protected readonly session = feed<SessionData>(() => 'session');
  protected readonly answer = signal<Answer | null>(null);
  protected readonly started = signal<Started | null>(null);
  protected readonly busy = signal(false);

  constructor() {
    // While a sign-in waits to be finished, look for its end; a sign-in it recorded then shows here.
    const watch = setInterval(() => {
      if (document.visibilityState !== 'visible' || this.busy() || !(this.started() || this.session.data()?.attempt?.waiting)) { return; }
      const before = this.session.data()?.attempt?.id;
      this.session.refresh().then(() => {
        const now = this.session.data()?.attempt;
        if (now && !now.waiting && now.id !== before) { this.started.set(null); }
      }).catch(() => {});
    }, 5000);
    inject(DestroyRef).onDestroy(() => clearInterval(watch));
  }
  /** What the message says after its link. */
  protected rest(message: string, link: string): string { return message.slice(message.indexOf(link) + link.length); }
  protected async act(path: string): Promise<void> {
    this.busy.set(true);
    this.answer.set(await this.api.act(path));
    await this.session.refresh().catch(() => {});
    this.busy.set(false);
  }
  protected async confirm(code: string): Promise<void> {
    this.busy.set(true);
    const done = await this.api.act<Started>('session/sign-in/confirm', { code });
    this.answer.set({ said: '', error: done.error });
    if (!done.error) { this.started.set(done); }
    await this.session.refresh().catch(() => {});
    this.busy.set(false);
  }
}
