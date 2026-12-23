import { Component, DestroyRef, ElementRef, computed, inject, input, output, signal } from '@angular/core';
import { Panel, Period } from './document';

/** Panels sharing one time axis, each on a value axis of its own; a press or a drag chooses the period. */
@Component({
  selector: 'app-panels',
  template: `
    @for (p of drawn(); track $index) {
      @if (p.title) { <p class="title">{{ p.title }}</p> }
      @if (p.legend.length > 1) { <p class="legend">@for (l of p.legend; track l.label) { <span><i [class.dash]="l.style === 'dash'" [style.color]="l.colour"></i>{{ l.label }}</span> }</p> }
      <svg [attr.viewBox]="'0 0 ' + width() + ' ' + p.height" [style.height.px]="p.height" role="slider" tabindex="0" [attr.aria-label]="p.title ?? 'Period on the chart'"
        aria-valuemin="0" [attr.aria-valuemax]="periods().length - 1" [attr.aria-valuenow]="index()" [attr.aria-valuetext]="chosen()"
        (pointerdown)="press($event)" (pointermove)="move($event)" (pointerup)="held = false" (pointercancel)="cancel()" (keydown.arrowleft)="step($event, -1)" (keydown.arrowright)="step($event, 1)">
        @for (g of p.grid; track g.label) { <line class="grid" [class.zero]="g.zero" x1="0" [attr.x2]="right()" [attr.y1]="g.y" [attr.y2]="g.y"/><text [attr.x]="width()" [attr.y]="g.y + 4" text-anchor="end">{{ g.label }}</text> }
        @for (b of p.bars; track $index) { <rect [attr.x]="b.x" [attr.y]="b.y" [attr.width]="b.w" [attr.height]="b.h" rx="1.5" [attr.fill]="b.fill"/> }
        @for (l of p.lines; track $index) { <path [attr.d]="l.d" [attr.stroke]="l.colour" [attr.stroke-dasharray]="l.dash ? '6 5' : null"/> }
        <line class="guide" [attr.x1]="x(index())" [attr.x2]="x(index())" y1="4" [attr.y2]="p.height - 4"/>
        @for (d of dots($index); track $index) { <circle r="4.5" [attr.cx]="x(index())" [attr.cy]="d.y" [attr.fill]="d.colour"/> }
      </svg>
    }
    <div class="days" [style.width.px]="right()">@for (d of days(); track $index) { <span>{{ d }}</span> }</div>`,
  styles: `
    :host { display: block; } svg { display: block; width: 100%; touch-action: pan-y; cursor: crosshair; user-select: none; -webkit-user-select: none; -webkit-touch-callout: none; -webkit-tap-highlight-color: transparent; }
    text { fill: var(--muted); font-size: 11px; } .grid { stroke: var(--grid); } .zero { stroke: var(--muted); stroke-opacity: .6; } path { fill: none; stroke-width: 2.2; stroke-linejoin: round; stroke-linecap: round; } .guide { stroke: var(--ink2); stroke-dasharray: 3 3; } circle { stroke: var(--card); stroke-width: 2.5; }
    .title { margin: 12px 0 2px; font-size: 12.5px; font-weight: 600; color: var(--ink2); } .legend { display: flex; flex-wrap: wrap; gap: 4px 16px; margin: 4px 0; font-size: 12px; color: var(--ink2); } .legend i { display: inline-block; width: 14px; margin-right: 6px; border-top: 3px solid; vertical-align: middle; } .legend i.dash { border-top-style: dashed; }
    .days { display: flex; justify-content: space-between; margin-top: 4px; font-size: 11px; color: var(--muted); }
  `,
})
export class Panels {
  readonly panels = input.required<Panel[]>();
  readonly periods = input.required<Period[]>();
  readonly chosen = input('');
  readonly choose = output<string>();
  protected readonly width = signal(600);
  protected held = false;
  private earlier = '';
  protected readonly index = computed(() => Math.max(0, this.periods().findIndex((p) => p.key === this.chosen())));
  private readonly scales = computed(() => this.panels().map((panel) => {
    const values = this.periods().flatMap((p) => panel.plots.map((q) => p.values[q.column])).filter((v): v is number => v !== null);
    if (!panel.fit || !values.length) { values.push(0); }
    return ticks(Math.min(...values), Math.max(...values));
  }));
  protected readonly right = computed(() => this.width() - 12 - 7 * Math.max(...this.scales().flat().map((t) => t.label.length)));
  private readonly slot = computed(() => (this.right() - 8) / Math.max(1, this.periods().length));
  protected readonly days = computed(() => {
    const p = this.periods(), count = Math.min(p.length, this.width() < 520 ? 3 : 5);
    return Array.from({ length: count }, (_, k) => p[count === 1 ? 0 : Math.round(k * (p.length - 1) / (count - 1))].key);
  });
  protected readonly drawn = computed(() => this.panels().map((panel, i) => {
    const height = this.panels().length > 1 ? 170 : this.width() < 520 ? 230 : 300, y = this.y(i, height), grid = this.scales()[i];
    const columns = panel.plots.filter((q) => q.style === 'bar'), wide = Math.max(1, Math.min(this.slot() * .72, 34) / Math.max(1, columns.length));
    return {
      title: panel.title, height, legend: panel.plots.map((q) => ({ ...q, colour: colour(q.colour, 1) })),
      grid: grid.map((g) => ({ y: y(g.v), label: g.label, zero: g.v === 0 && grid[0].v < 0 })),
      bars: columns.flatMap((q, k) => this.periods().flatMap((p, at) => {
        const v = p.values[q.column];
        if (!v) { return []; }
        return [{ x: this.x(at) + (k - columns.length / 2) * wide, y: Math.min(y(0), y(v)), w: Math.max(1, wide - (wide > 4 ? 1 : 0)), h: Math.max(1, Math.abs(y(v) - y(0))), fill: colour(q.colour, v) }];
      })),
      lines: panel.plots.filter((q) => q.style !== 'bar').map((q) => {
        let d = '', pen = 'M';
        this.periods().forEach((p, at) => { const v = p.values[q.column]; if (v === null) { pen = 'M'; return; } d += `${pen}${this.x(at).toFixed(1)} ${y(v).toFixed(1)}`; pen = 'L'; });
        return { d, dash: q.style === 'dash', colour: colour(q.colour, 1) };
      }),
    };
  }));

  constructor() {
    const box = inject<ElementRef<HTMLElement>>(ElementRef).nativeElement;
    const watch = new ResizeObserver(([e]) => { if (e.contentRect.width > 0) { this.width.set(Math.round(e.contentRect.width)); } });
    watch.observe(box);
    inject(DestroyRef).onDestroy(() => watch.disconnect());
  }
  protected x(at: number): number { return 4 + this.slot() * (at + .5); }
  private y(panel: number, height: number): (v: number) => number {
    const grid = this.scales()[panel], min = grid[0].v, max = grid.at(-1)!.v;
    return (v) => 10 + (height - 20) * (1 - (v - min) / (max - min || 1));
  }
  protected dots(panel: number): { y: number; colour: string }[] {
    const p = this.periods()[this.index()], y = this.y(panel, this.drawn()[panel].height);
    return this.panels()[panel].plots.filter((q) => q.style !== 'bar' && p?.values[q.column] != null).map((q) => ({ y: y(p.values[q.column]!), colour: colour(q.colour, 1) }));
  }
  private under(event: PointerEvent): string {
    const rect = (event.currentTarget as Element).getBoundingClientRect(), px = (event.clientX - rect.left) / rect.width * this.width();
    return this.periods()[Math.min(this.periods().length - 1, Math.max(0, Math.floor((px - 4) / this.slot())))].key;
  }
  /** As on the price chart: a finger drags the choice along, a mouse only has to pass over. */
  protected press(event: PointerEvent): void {
    this.earlier = this.chosen();
    this.held = event.pointerType !== 'mouse';
    if (this.held) { (event.currentTarget as Element).setPointerCapture(event.pointerId); }
    this.choose.emit(this.under(event));
  }
  protected move(event: PointerEvent): void { if (this.held || event.pointerType === 'mouse') { this.choose.emit(this.under(event)); } }
  protected cancel(): void { if (this.held) { this.held = false; this.choose.emit(this.earlier); } }
  protected step(event: Event, by: number): void {
    event.preventDefault();
    this.choose.emit(this.periods()[Math.min(this.periods().length - 1, Math.max(0, this.index() + by))].key);
  }
}

function colour(name: string, value: number): string { return `var(--${name === 'sign' ? (value < 0 ? 'down' : 'up') : name})`; }

function ticks(lo: number, hi: number): { v: number; label: string }[] {
  const raw = (hi - lo || Math.abs(hi) || 1) / 4, power = 10 ** Math.floor(Math.log10(raw));
  const step = [1, 2, 2.5, 5, 10].map((m) => m * power).find((s) => s >= raw)!;
  const start = Math.floor(lo / step), end = Math.ceil(hi / step);
  const short = new Intl.NumberFormat('en-US', { notation: 'compact', maximumFractionDigits: 2 });
  return Array.from({ length: Math.max(1, end - start) + 1 }, (_, k) => ({ v: (start + k) * step, label: short.format((start + k) * step) }));
}
