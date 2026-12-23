import { Component, inject } from '@angular/core';
import { RouterLink } from '@angular/router';
import { feed } from '../feed';
import { Page, Wait } from '../page';
import { Stars, inApp } from '../stars';

export interface ReportEntry { icon: string; title: string; about: string; path: string; }

/** Every report and brief, each a card that opens it. */
@Component({
  selector: 'app-reports',
  imports: [Page, Wait, RouterLink],
  template: `
    <app-page heading="Reports" about="Each is built from the stored data when you open it.">
      @if (list.data(); as all) {
        <ul>
          @for (r of all; track r.path) {
            <li><a [routerLink]="to(r.path)"><span class="ico">{{ r.icon }}</span><b>{{ r.title }}</b><small>{{ r.about }}</small></a>
              <button type="button" [class.on]="stars.has(r.path)" [attr.aria-pressed]="stars.has(r.path)" [attr.aria-label]="'Star ' + r.title" (click)="stars.toggle(r.path, r.icon, r.title)">{{ stars.has(r.path) ? '★' : '☆' }}</button></li>
          }
        </ul>
        <p class="fine">A starred report is a shortcut in the menu.</p>
      } @else { <app-wait [feed]="list" /> }
    </app-page>`,
  styles: `
    ul { position: relative; list-style: none; margin: 0; padding: 0; display: grid; grid-template-columns: repeat(auto-fill, minmax(min(100%, 230px), 1fr)); gap: 12px; }
    li { position: relative; border-radius: 22px; background: var(--card); border: 1px solid var(--line); box-shadow: var(--shadow); transition: border-color .15s, transform .15s; }
    li:hover { border-color: var(--accent); } li:active { transform: scale(.985); }
    a { display: grid; grid-template-columns: auto 1fr; column-gap: 14px; align-items: center; height: 100%; padding: 16px 44px 16px 16px; border-radius: 22px; }
    .ico { grid-row: span 2; display: grid; place-items: center; width: 46px; height: 46px; border-radius: 14px; background: var(--accenttint); font-size: 22px; }
    b { align-self: end; font-size: 15.5px; font-weight: 600; letter-spacing: -.01em; }
    small { align-self: start; margin-top: 2px; font-size: 12.5px; line-height: 1.4; color: var(--muted); }
    button { position: absolute; top: 6px; right: 4px; width: 40px; height: 40px; border: 0; background: none; color: var(--muted); font-size: 18px; }
    button.on { color: var(--amber); }
    /* One list on a phone, so every report is in sight at once. */
    @media (max-width: 639px) {
      ul { display: block; border: 1px solid var(--line); border-radius: 20px; background: var(--card); box-shadow: var(--shadow); } li { border: 0; border-radius: 0; background: none; box-shadow: none; } li + li { border-top: 1px solid var(--line); } li:active { transform: none; }
      a { column-gap: 12px; padding: 10px 46px 10px 12px; } .ico { width: 40px; height: 40px; border-radius: 13px; font-size: 19px; } small { margin-top: 0; } button { top: 50%; translate: 0 -50%; }
    }
    @media (min-width: 640px) { a { grid-template-columns: 1fr; align-content: start; row-gap: 3px; } .ico { grid-row: auto; margin-bottom: 9px; } }
  `,
})
export class Reports {
  protected readonly stars = inject(Stars);
  protected readonly to = inApp;
  protected readonly list = feed<ReportEntry[]>(() => 'reports');
}
