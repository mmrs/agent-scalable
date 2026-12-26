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
    a { display: grid; align-content: start; row-gap: 3px; height: 100%; padding: 16px; border-radius: 22px; }
    .ico { display: grid; margin-bottom: 9px; place-items: center; width: 46px; height: 46px; border-radius: 14px; background: var(--accenttint); font-size: 22px; }
    b { font-size: 15.5px; font-weight: 600; letter-spacing: -.01em; }
    small { font-size: 12.5px; line-height: 1.4; color: var(--muted); }
    button { position: absolute; top: 6px; right: 4px; width: 40px; height: 40px; border: 0; background: none; color: var(--muted); font-size: 18px; }
    button.on { color: var(--amber); }
    /* Two cards to a row on a phone. */
    @media (max-width: 639px) {
      ul { grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; } li { border-radius: 18px; }
      a { row-gap: 2px; padding: 10px 12px; border-radius: 18px; } .ico { margin-bottom: 2px; width: 36px; height: 36px; border-radius: 12px; font-size: 18px; } b { font-size: 14.5px; line-height: 1.25; } small { font-size: 12px; line-height: 1.35; } button { top: 1px; right: 2px; }
    }
  `,
})
export class Reports {
  protected readonly stars = inject(Stars);
  protected readonly to = inApp;
  protected readonly list = feed<ReportEntry[]>(() => 'reports');
}
