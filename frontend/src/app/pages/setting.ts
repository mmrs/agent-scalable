import { Component, computed, input, linkedSignal, output } from '@angular/core';
import { Answer } from '../api';
import { Clear } from '../clear';
import { Code, Note } from '../code';

export interface Widget { kind: string; options: string[]; selected: string[]; amount: string; unit: string; step: string; places: number; items: string[]; itemKind: string; }
export interface SettingRow {
  key: string; label: string; summary: string; description: string | null; value: string; fallback: string; changed: boolean; live: boolean;
  pending: boolean; running: string | null; heldBy: string | null; widget: Widget;
}
export interface Held { key: string; value: string; until: string; }
/** A post the page makes for a row. */
export interface Ask { path: string; fields: [string, string][]; }

const UNITS: Record<string, string> = { ms: 'milliseconds', s: 'seconds', m: 'minutes', h: 'hours', d: 'days' };

/** One setting: what it means, the control its value needs, and the code a change of it waits for. */
@Component({
  selector: 'app-setting',
  imports: [Clear, Code, Note],
  template: `
    @let r = row(); @let w = r.widget;
    <div class="head"><div><b>{{ r.label }}</b><code>{{ r.key }}</code></div>
      @if (w.kind === 'bool' && !r.heldBy) { <button type="button" class="switch" role="switch" [attr.aria-label]="r.label" [class.on]="values()[0] === 'true'" [attr.aria-checked]="values()[0] === 'true'" (click)="values.set([values()[0] === 'true' ? 'false' : 'true'])"><i></i></button> }</div>
    @if (r.description) { <p class="about" [class.open]="more()">{{ more() ? r.description : r.summary }}@if (r.summary !== r.description) { <button type="button" (click)="more.set(!more())">{{ more() ? 'less' : 'more' }}</button> }</p> }
    @if (r.pending) { <p class="wait">Saved as <b>{{ r.value }}</b>; the agent still runs <b>{{ r.running }}</b> until it next starts.</p> }
    @if (r.heldBy) { <p class="wait">Locked by {{ r.heldBy }}, which wins over the database. The database holds {{ r.value }}, but the app does not use it.</p> }
    <app-note [of]="answer()" />
    @if (held(); as h) { <app-code [until]="h.until" label="Apply" [busy]="busy()" (enter)="ask.emit({ path: 'settings/confirm', fields: [['code', $event]] })" (stop)="undo(); ask.emit({ path: 'settings/cancel', fields: [] })">Change to <b>{{ h.value || '(empty)' }}</b>?</app-code> }
    @else if (!r.heldBy) {
      <form (submit)="$event.preventDefault(); save()">
        @switch (w.kind) {
          @case ('bool') {}
          @case ('choice') { <select class="field" [attr.aria-label]="r.label" (change)="put(0, $any($event.target).value)">@for (o of w.options; track o) { <option [value]="o" [selected]="o === values()[0]">{{ o || '(chat default)' }}</option> }</select> }
          @case ('choices') { <div class="kinds">@for (o of w.options; track o) { <button type="button" [class.on]="values().includes(o)" [attr.aria-pressed]="values().includes(o)" (click)="flip(o)">{{ o }}</button> }</div> }
          @case ('list') {
            <div class="items">@for (v of values(); track $index) { <div>
              @if (number(w.itemKind)) { <ng-container><button type="button" class="btn step" aria-label="Less" (click)="bump($index, -1)">−</button><input class="field num" type="number" step="any" inputmode="decimal" aria-label="Entry" [value]="v" (input)="put($index, $any($event.target).value)"><button type="button" class="btn step" aria-label="More" (click)="bump($index, 1)">+</button></ng-container> }
              @else { <input class="field grow" [type]="w.itemKind" aria-label="Entry" [value]="v" (input)="put($index, $any($event.target).value)"> }
              <button type="button" class="btn step danger" aria-label="Remove this entry" (click)="drop($index)">✕</button></div> }
              @empty { <small>Empty.</small> }
              <button type="button" class="btn" (click)="values.set([...values(), ''])">＋ Add</button></div>
          }
          @case ('time') { <input class="field" type="time" [attr.aria-label]="r.label" [value]="values()[0]" (input)="put(0, $any($event.target).value)"> }
          @case ('text') { <app-clear><input class="field grow" type="text" placeholder=" " [attr.aria-label]="r.label" [value]="values()[0]" (input)="put(0, $any($event.target).value)"></app-clear> }
          @default {
            <button type="button" class="btn step" aria-label="Less" (click)="bump(0, -1)">−</button><input class="field num" type="number" step="any" inputmode="decimal" [attr.aria-label]="r.label" [value]="values()[0]" (input)="put(0, $any($event.target).value)"><button type="button" class="btn step" aria-label="More" (click)="bump(0, 1)">+</button>
            @if (w.kind === 'duration') { <select class="field" aria-label="Unit" (change)="unit.set($any($event.target).value)">@for (u of w.options; track u) { <option [value]="u" [selected]="u === unit()">{{ units[u] }}</option> }</select> }
          }
        }
        @if (dirty()) { <div class="btns act"><button type="submit" class="btn main" [disabled]="busy()">Save</button><button type="button" class="btn" (click)="undo()">Undo</button></div> }
      </form>
    }
    <p class="foot"><span [class.live]="r.live">{{ r.live ? 'Applies at once' : 'Applies at the next start' }}</span>
      @if (r.changed && !r.heldBy) { <span>Default: {{ r.fallback || '(empty)' }}</span>@if (!held()) { <button type="button" [disabled]="busy()" (click)="ask.emit({ path: 'settings/reset', fields: [['key', r.key]] })">Reset</button> } }</p>`,
  styles: `
    :host { display: block; padding: 17px 2px; border-top: 1px solid var(--line); scroll-margin: 90px; }
    .head { display: flex; align-items: center; gap: 14px; } .head div { flex: 1; min-width: 0; } .head b { display: block; font-size: 14.5px; font-weight: 600; } code { font-size: 11.5px; color: var(--muted); overflow-wrap: anywhere; }
    .about { margin: 7px 0 0; font-size: 13px; line-height: 1.5; color: var(--ink2); } .about.open { white-space: pre-line; } .about button, .foot button { margin-left: 6px; padding: 0; border: 0; background: none; color: var(--accent); font-size: inherit; font-weight: 600; }
    .wait { margin: 10px 0 0; padding: 10px 13px; border-radius: 12px; background: color-mix(in srgb, var(--amber) 12%, transparent); font-size: 13px; overflow-wrap: anywhere; } app-note, app-code { display: block; margin-top: 12px; }
    app-note:empty { display: none; }
    form { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; margin-top: 12px; } form:empty { display: none; } .act { flex-basis: 100%; margin-top: 4px; }
    .step { width: 42px; padding: 0; font-size: 17px; } .num { width: 104px; text-align: center; appearance: textfield; -moz-appearance: textfield; } .num::-webkit-inner-spin-button { display: none; } .grow { flex: 1; min-width: 160px; }
    .kinds { display: flex; flex-wrap: wrap; gap: 7px; } .kinds button { padding: 7px 13px; border: 1px solid var(--line); border-radius: 99px; background: none; font-size: 12.5px; font-weight: 600; color: var(--muted); } .kinds .on { background: var(--accenttint); border-color: var(--accent); color: var(--accent); }
    .items { flex: 1; display: grid; justify-items: start; gap: 8px; } .items > div { display: flex; gap: 8px; width: 100%; } small { color: var(--muted); }
    .foot { display: flex; flex-wrap: wrap; gap: 4px 14px; margin: 11px 0 0; font-size: 12px; color: var(--muted); } .foot .live { color: var(--up); } .foot button { margin: 0; }
    .switch { flex: none; width: 52px; height: 32px; padding: 3px; border: 0; border-radius: 99px; background: var(--line); transition: background .2s; } .switch i { display: block; width: 26px; height: 26px; border-radius: 50%; background: #fff; box-shadow: 0 1px 4px rgba(0, 0, 0, .3); transition: transform .2s; }
    .switch.on { background: var(--up); } .switch.on i { transform: translateX(20px); }
  `,
})
export class Setting {
  readonly row = input.required<SettingRow>();
  readonly held = input<Held | null>(null);
  readonly answer = input<Answer | null>(null);
  readonly busy = input(false);
  readonly ask = output<Ask>();
  protected readonly units = UNITS;
  protected readonly more = linkedSignal(() => { this.key(); return false; });
  private readonly key = computed(() => this.row().key);
  /** The stored value as fields, compared as text so a refresh of the page keeps what is being typed. */
  private readonly stored = computed(() => {
    const w = this.row().widget;
    return JSON.stringify(w.kind === 'list' ? w.items : w.kind === 'choices' ? w.options.filter((o) => w.selected.includes(o))
      : w.kind === 'bool' || w.kind === 'choice' ? w.selected.slice(0, 1) : [w.kind === 'text' ? this.row().value : w.amount]);
  });
  private readonly storedUnit = computed(() => this.row().widget.unit);
  protected readonly values = linkedSignal<string[]>(() => JSON.parse(this.stored()));
  protected readonly unit = linkedSignal(() => this.storedUnit());
  protected readonly dirty = computed(() => JSON.stringify(this.values()) !== this.stored() || this.unit() !== this.storedUnit());

  protected number(kind: string): boolean { return kind === 'int' || kind === 'decimal'; }
  protected put(at: number, value: string): void { this.values.update((all) => all.map((v, i) => (i === at ? value : v))); }
  protected drop(at: number): void { this.values.update((all) => all.filter((_, i) => i !== at)); }
  protected flip(option: string): void {
    const on = this.values();
    this.values.set(this.row().widget.options.filter((o) => (o === option ? !on.includes(o) : on.includes(o))));
  }
  protected bump(at: number, by: number): void {
    const w = this.row().widget, next = (parseFloat(this.values()[at]) || 0) + by * (parseFloat(w.step) || 1);
    this.put(at, (w.kind === 'duration' ? Math.max(0, next) : next).toFixed(w.places));
  }
  protected undo(): void { this.values.set(JSON.parse(this.stored())); this.unit.set(this.storedUnit()); }
  protected save(): void {
    const fields: [string, string][] = [['key', this.key()]];
    if (this.row().widget.kind === 'duration') { fields.push(['amount', this.values()[0]], ['unit', this.unit()]); }
    else { fields.push(...this.values().map((v): [string, string] => ['value', v])); }
    this.ask.emit({ path: 'settings/propose', fields });
  }
}
