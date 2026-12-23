import { Component, computed, effect, input, signal } from '@angular/core';

/** A written figure as a number, for comparing two of them only. */
function amount(text: string): number { return Number(text.replace(/[^0-9.]/g, '')) * (/[−-]/.test(text) ? -1 : 1); }

/** A figure whose digits turn like an odometer when it changes; anything else in it is plain text. */
@Component({
  selector: 'app-roll',
  template: `<span class="sr">{{ value() }}</span><span aria-hidden="true">@for (c of chars(); track c.key) {@if (c.digit >= 0) {<span
    class="w"><span class="s" [style.transform]="'translateY(' + -c.digit * 10 + '%)'">@for (d of digits; track d) {<i>{{ d }}</i>}</span></span>} @else {<span
    class="t">{{ c.text }}</span>}}</span>@if (went(); as w) {<span class="went {{ w }}" aria-hidden="true">{{ w === 'up' ? '▲' : '▼' }}</span>}`,
  styles: `
    :host { display: inline-block; white-space: pre; line-height: 1.25; }
    .sr { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); }
    .w { display: inline-block; height: 1.25em; overflow: hidden; vertical-align: top; }
    .t { display: inline-block; height: 1.25em; vertical-align: top; }
    .s { display: block; transition: transform .7s cubic-bezier(.2, .8, .2, 1); }
    .went { display: inline-block; margin-left: .35em; font-size: .55em; vertical-align: .55em; }
    @media (prefers-reduced-motion: reduce) { .s { transition: none; } }
    i { display: block; height: 1.25em; font-style: normal; text-align: center; }
  `,
})
export class Roll {
  readonly value = input.required<string>();
  /** Marks which way the figure went, for half a minute after it moved. */
  readonly arrow = input(false);
  protected readonly went = signal<'up' | 'down' | null>(null);
  private before = '';
  protected readonly digits = [0, 1, 2, 3, 4, 5, 6, 7, 8, 9];
  // Keyed from the right, so units stay units when the figure gains a digit.
  protected readonly chars = computed(() => {
    const all = Array.from(this.value());
    return all.map((text, i) => {
      const digit = /[0-9]/.test(text) ? Number(text) : -1;
      return { key: all.length - i + (digit < 0 ? text : ''), text, digit };
    });
  });

  constructor() {
    effect((clean) => {
      const now = this.value(), was = this.before;
      this.before = now;
      if (!this.arrow() || !was || amount(now) === amount(was)) { return; }
      this.went.set(amount(now) > amount(was) ? 'up' : 'down');
      const later = setTimeout(() => this.went.set(null), 30_000);
      clean(() => clearTimeout(later));
    });
  }
}
