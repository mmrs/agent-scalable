import { Component, computed, inject, input, linkedSignal } from '@angular/core';
import { Api } from './api';

/** An instrument's logo, or its first letter where none is stored. */
@Component({
  selector: 'app-logo',
  template: `<span>{{ letter() }}</span>@if (shown()) {<img [src]="src()" alt="" loading="lazy" (error)="shown.set(false)">}`,
  styles: `
    :host { position: relative; flex: none; display: grid; place-items: center; width: 42px; height: 42px; border-radius: 13px;
      background: var(--accenttint); color: var(--accent); font-weight: 700; font-size: 16px; overflow: hidden;
      box-shadow: 0 0 0 1px var(--line); }
    img { position: absolute; inset: 0; width: 100%; height: 100%; object-fit: contain; background: #fff; padding: 4px; }
  `,
})
export class Logo {
  private readonly api = inject(Api);
  readonly isin = input.required<string>();
  readonly name = input('');
  protected readonly letter = computed(() => this.name().charAt(0).toUpperCase());
  protected readonly src = computed(() => this.api.logo(this.isin()));
  protected readonly shown = linkedSignal(() => this.src() !== '');
}
