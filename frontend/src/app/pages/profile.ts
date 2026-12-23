import { Component, inject, signal } from '@angular/core';
import { Answer, Api, Fields } from '../api';
import { Note } from '../code';
import { feed } from '../feed';
import { Page, Wait } from '../page';

interface Browser { id: string; device: string; since: string; lastDelivered: string; kinds: string[]; every: boolean; pausedUntil: string | null; }
interface ProfileData { address: string; signIns: { series: string; device: string; startedAt: string; lastUsedAt: string; current: boolean }[]; zone: string; pushKey: string; browsers: Browser[]; kinds: string[]; }
type Theme = 'auto' | 'light' | 'dark';

function storedTheme(): Theme { try { return (localStorage.getItem('theme') as Theme | null) ?? 'auto'; } catch { return 'auto'; } }
function bytes(base64url: string): Uint8Array<ArrayBuffer> {
  const raw = atob(base64url.replace(/-/g, '+').replace(/_/g, '/') + '='.repeat((4 - (base64url.length % 4)) % 4));
  return Uint8Array.from(raw, (c) => c.charCodeAt(0));
}

/** The signed-in devices, this browser's notifications and look, and signing out. */
@Component({
  selector: 'app-profile',
  imports: [Page, Wait, Note],
  template: `
    <app-page heading="Profile" [about]="profile.data()?.address ?? ''">
      @if (profile.data(); as d) {
        <app-note [of]="answer()" />
        <section class="panel"><h2>Appearance</h2>
          <div class="chips">@for (t of themes; track t.key) { <button type="button" [class.on]="theme() === t.key" [attr.aria-pressed]="theme() === t.key" (click)="wear(t.key)">{{ t.label }}</button> }</div>
          <p class="fine">For this device only. Auto follows the device's own light or dark setting.</p></section>

        <section class="panel"><h2>Notifications</h2>
          @if (!d.pushKey) { <p class="quiet">Off on this server: no VAPID key pair is configured.</p> }
          @else {
            <div class="mine"><div><b>{{ push() === 'on' ? 'On for this browser' : push() === 'off' ? 'Off for this browser' : push() === 'blocked' ? 'Blocked for this site' : push() === 'none' ? 'Not possible in this browser' : 'Checking this browser…' }}</b>
              <small>{{ push() === 'blocked' ? "Allow them in the browser's site settings, then reload." : push() === 'none' ? 'On an iPhone, open the console in Safari and add it to the Home Screen first.' : 'An alert names the kind and the holding, never an amount.' }}</small></div>
              @if (push() === 'on' || push() === 'off') { <button type="button" class="switch" role="switch" aria-label="Notifications in this browser" [class.on]="push() === 'on'" [attr.aria-checked]="push() === 'on'" [disabled]="busy()" (click)="push() === 'on' ? turnOff() : turnOn(d.pushKey)"><i></i></button> }</div>
            @for (b of d.browsers; track b.id) {
              <details><summary><span class="ico">{{ icon(b.device) }}</span><span class="what"><b>{{ b.device }}</b><small>{{ b.every ? 'Every kind Settings allows' : b.kinds.length ? b.kinds.join(', ') : 'No kind: gets no alerts' }}</small>
                  @if (b.id === own()) { <em>This browser</em> } @if (b.pausedUntil) { <em class="warn">Paused until {{ b.pausedUntil }}</em> }</span><i class="chev"></i></summary>
                <p class="quiet">Since {{ b.since }}. Last delivered {{ b.lastDelivered }}.</p>
                <form (submit)="$event.preventDefault(); kinds(b.id, $any($event.target))">
                  <div class="kinds">@for (k of d.kinds; track k) { <label><input type="checkbox" name="kind" [value]="k" [checked]="b.every || b.kinds.includes(k)"><span>{{ k }}</span></label> }</div>
                  <button type="submit" class="btn" [disabled]="busy()">Save kinds</button></form>
                <p class="fine tight">Within <code>agent.alerts.browser-kinds</code> in Settings: a kind off there reaches no browser.</p>
                <div class="btns"><button type="button" class="btn" [disabled]="busy()" (click)="act('push/test', { id: b.id })">Send a test</button>
                  @if (b.pausedUntil) { <button type="button" class="btn main" [disabled]="busy()" (click)="act('push/pause', { id: b.id, hours: '0' })">Resume</button> }
                  @else { <select class="field" aria-label="Pause" [disabled]="busy()" (change)="act('push/pause', { id: b.id, hours: $any($event.target).value })"><option value="">Pause for…</option><option value="1">1 hour</option><option value="8">8 hours</option><option value="24">1 day</option><option value="168">1 week</option></select> }
                  <button type="button" class="btn danger" [disabled]="busy()" (click)="act('push/remove', { id: b.id })">Remove</button></div>
              </details>
            }
            @if (d.browsers.length > 1) { <button type="button" class="btn all" [disabled]="busy()" (click)="act('push/test')">Send a test to all</button> }
          }</section>

        <section class="panel"><h2>Signed-in devices</h2>
          @for (s of d.signIns; track s.series) {
            <div class="device"><span class="ico">{{ icon(s.device) }}</span><span class="what"><b>{{ s.device }}</b><small>Last used {{ s.lastUsedAt }}</small><small>Since {{ s.startedAt }}</small></span>
              @if (s.current) { <em>This device</em> } @else { <button type="button" class="btn danger" [disabled]="busy()" (click)="act('profile/end', { series: s.series })">End</button> }</div>
          } @empty { <p class="quiet">No remembered sign-ins.</p> }
          <p class="fine">Sign-in is by a code, by email or Telegram; there is no password. Times are {{ d.zone }}.</p></section>

        <section class="panel"><h2>Sign out</h2><div class="btns"><button type="button" class="btn main" (click)="api.leave('logout')">Sign out</button><button type="button" class="btn danger" (click)="api.leave('profile/end-all')">Sign out everywhere</button></div>
          <p class="fine">Everywhere ends every device above, this one included.</p></section>
      } @else { <app-wait [feed]="profile" /> }
    </app-page>`,
  styles: `
    .chips { background: var(--bg); } .panel .fine { margin: 12px 0 0; } .panel .fine.tight { margin: 10px 0 14px; }
    .mine, .device, summary { display: flex; align-items: center; gap: 13px; } .mine > div, .what { flex: 1; min-width: 0; } b { display: block; font-size: 14.5px; font-weight: 600; } small { display: block; margin-top: 1px; font-size: 12.5px; color: var(--muted); }
    .switch { flex: none; width: 52px; height: 32px; padding: 3px; border: 0; border-radius: 99px; background: var(--line); transition: background .2s; } .switch i { display: block; width: 26px; height: 26px; border-radius: 50%; background: #fff; box-shadow: 0 1px 4px rgba(0, 0, 0, .3); transition: transform .2s; }
    .switch.on { background: var(--up); } .switch.on i { transform: translateX(20px); } .switch:disabled { opacity: .5; }
    .ico { display: grid; place-items: center; width: 42px; height: 42px; border-radius: 13px; background: var(--accenttint); font-size: 19px; }
    details, .device { padding: 13px 0; border-top: 1px solid var(--line); } .mine + details { margin-top: 15px; } h2 + .device { border: 0; padding-top: 0; }
    summary { list-style: none; cursor: pointer; } summary::after { content: none; } details > p { margin: 13px 0; }
    .chev { flex: none; width: 8px; height: 8px; margin-right: 6px; border: solid var(--muted); border-width: 0 2px 2px 0; transform: rotate(45deg); transition: transform .2s; } [open] .chev { transform: rotate(-135deg); }
    em { display: inline-block; margin-top: 4px; padding: 2px 9px; border-radius: 99px; background: var(--uptint); color: var(--up); font-size: 12px; font-style: normal; font-weight: 600; } em.warn { background: color-mix(in srgb, var(--amber) 14%, transparent); color: var(--amber); }
    .kinds { display: flex; flex-wrap: wrap; gap: 7px; margin-bottom: 12px; } .kinds input { position: absolute; opacity: 0; } .kinds span { display: block; padding: 7px 13px; border: 1px solid var(--line); border-radius: 99px; font-size: 12.5px; font-weight: 600; color: var(--muted); cursor: pointer; }
    .kinds :checked + span { background: var(--accenttint); border-color: var(--accent); color: var(--accent); } .kinds :focus-visible + span { outline: 2px solid var(--accent); } .all { margin-top: 6px; }
  `,
})
export class Profile {
  protected readonly api = inject(Api);
  protected readonly profile = feed<ProfileData>(() => 'profile');
  protected readonly answer = signal<Answer | null>(null);
  protected readonly busy = signal(false);
  protected readonly themes: { key: Theme; label: string }[] = [{ key: 'auto', label: 'Auto' }, { key: 'light', label: 'Light' }, { key: 'dark', label: 'Dark' }];
  protected readonly theme = signal(storedTheme());
  protected readonly push = signal<'' | 'on' | 'off' | 'blocked' | 'none'>('');
  /** This browser's row in the list, by the id the server gives it. */
  protected readonly own = signal('');

  constructor() { this.look().catch(() => this.push.set('none')); }

  protected icon(device: string): string { return /iPhone|Android/.test(device) ? '📱' : '💻'; }
  protected wear(theme: Theme): void {
    try { if (theme === 'auto') { localStorage.removeItem('theme'); } else { localStorage.setItem('theme', theme); } } catch { /* until the next visit */ }
    if (theme === 'auto') { document.documentElement.removeAttribute('data-theme'); } else { document.documentElement.setAttribute('data-theme', theme); }
    this.theme.set(theme);
  }
  protected async act(path: string, fields: Fields = {}): Promise<void> {
    this.busy.set(true);
    this.answer.set(await this.api.act(path, fields));
    await this.profile.refresh().catch(() => {});
    this.busy.set(false);
    scrollTo({ top: 0, behavior: 'smooth' });
  }
  protected kinds(id: string, form: HTMLFormElement): void {
    const chosen = new FormData(form).getAll('kind').map((k): [string, string] => ['kind', String(k)]);
    void this.act('push/kinds', [['id', id], ...chosen]);
  }

  private async subscription(): Promise<PushSubscription | null> {
    return (await (await navigator.serviceWorker.getRegistration(this.api.console))?.pushManager.getSubscription()) ?? null;
  }
  private async look(): Promise<void> {
    if (!('serviceWorker' in navigator) || !('PushManager' in window) || !('Notification' in window)) { this.push.set('none'); return; }
    const sub = await this.subscription();
    this.push.set(Notification.permission === 'denied' ? 'blocked' : sub ? 'on' : 'off');
    // The server keys a row by the first 16 bytes of the endpoint's SHA-256.
    const digest = sub ? new Uint8Array(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(sub.endpoint))) : null;
    this.own.set(digest ? Array.from(digest.slice(0, 16), (b) => b.toString(16).padStart(2, '0')).join('') : '');
  }
  protected async turnOn(key: string): Promise<void> {
    this.busy.set(true);
    try {
      if ((await Notification.requestPermission()) === 'granted') {
        const reg = await navigator.serviceWorker.register(this.api.console + 'sw.js', { scope: this.api.console });
        await navigator.serviceWorker.ready;
        const sub = (await reg.pushManager.getSubscription()) ?? (await reg.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: bytes(key) }));
        const { endpoint = '', keys = {} } = sub.toJSON();
        const app = matchMedia('(display-mode: standalone)').matches || (navigator as { standalone?: boolean }).standalone === true;
        const saved = await this.api.send('push/subscribe', { endpoint, p256dh: keys['p256dh'], auth: keys['auth'], app: String(app) }).catch(() => null);
        if (saved?.status !== 204) {
          await sub.unsubscribe();
          throw new Error(saved ? 'the server answered HTTP ' + saved.status : 'the server did not answer');
        }
        this.answer.set({ said: 'Notifications are on for this browser.', error: '' });
      }
    } catch (e) { this.answer.set({ said: '', error: 'Notifications could not be turned on: ' + (e as Error).message }); }
    await this.settle();
  }
  protected async turnOff(): Promise<void> {
    this.busy.set(true);
    try {
      const sub = await this.subscription();
      if (sub) { await this.api.send('push/unsubscribe', { endpoint: sub.endpoint }); await sub.unsubscribe(); }
      this.answer.set({ said: 'Notifications are off for this browser.', error: '' });
    } catch (e) { this.answer.set({ said: '', error: 'Notifications could not be turned off: ' + (e as Error).message }); }
    await this.settle();
  }
  private async settle(): Promise<void> {
    await this.look().catch(() => {});
    await this.profile.refresh().catch(() => {});
    this.busy.set(false);
  }
}
