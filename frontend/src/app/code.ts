import { Component, ElementRef, afterNextRender, input, output, viewChild } from '@angular/core';
import { Answer } from './api';

/** What an action answered, until the next one. */
@Component({
  selector: 'app-note',
  template: `@if (of(); as a) { @if (a.error || a.said) { <p [class.bad]="a.error" [attr.role]="a.error ? 'alert' : 'status'">{{ a.error || a.said }}</p> } }`,
  styles: `
    p { position: relative; margin: 0 0 14px; padding: 12px 15px; border-radius: 14px; background: var(--uptint); color: var(--ink); font-size: 13.5px; overflow-wrap: anywhere; box-shadow: inset 3px 0 0 var(--up); }
    p.bad { background: var(--downtint); box-shadow: inset 3px 0 0 var(--down); }
  `,
})
export class Note { readonly of = input<Pick<Answer, 'said' | 'error'> | null>(null); }

/** Asks for the six digits sent to Telegram; nothing happens before they are entered. */
@Component({
  selector: 'app-code',
  template: `
    <form (submit)="$event.preventDefault(); enter.emit(digits.value)">
      <p><ng-content /> Enter the code from Telegram <small>(until {{ until() }})</small></p>
      <input #digits inputmode="numeric" autocomplete="one-time-code" pattern="[0-9]{6}" maxlength="6" required placeholder="••••••" aria-label="Code">
      <div class="btns"><button type="submit" class="btn main" [disabled]="busy()">{{ label() }}</button><button type="button" class="btn" [disabled]="busy()" (click)="stop.emit()">Cancel</button></div>
    </form>`,
  styles: `
    form { padding: 15px; border-radius: 16px; background: var(--accenttint); box-shadow: inset 0 0 0 1px var(--accent); }
    p { margin: 0 0 11px; font-size: 13.5px; } small { color: var(--ink2); }
    input { display: block; width: 100%; max-width: 240px; height: 50px; margin-bottom: 12px; padding: 0 14px; border: 1px solid var(--line); border-radius: 13px; background: var(--card);
      color: var(--ink); font-size: 23px !important; font-weight: 700; letter-spacing: .35em; }
    input:focus { outline: 0; border-color: var(--accent); }
  `,
})
export class Code {
  readonly until = input.required<string>();
  readonly label = input.required<string>();
  readonly busy = input(false);
  readonly enter = output<string>();
  readonly stop = output<void>();
  private readonly digits = viewChild.required<ElementRef<HTMLInputElement>>('digits');
  constructor() { afterNextRender(() => this.digits().nativeElement.focus({ preventScroll: true })); }
}
