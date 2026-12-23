import { Component, DestroyRef, ElementRef, computed, inject, input, output, signal } from '@angular/core';
import { Bar } from '../api';

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

/** The bar a chosen moment stands for: itself, else that day's bar, or its next price where the line has since moved on. */
export function near(bars: Bar[], at: string | null): Bar | undefined {
  if (!at) { return undefined; }
  const day = bars.filter((b) => b[4] && b[0].slice(0, 10) === at.slice(0, 10));
  return day.find((b) => b[0] === at) ?? (at.length > 10 ? day.find((b) => b[0] > at) : undefined) ?? day.at(-1);
}

/** Daily closes, or a price each few minutes, as a line, drawn at the box's own pixel size; the axis labels are round steps, not data. */
@Component({
  selector: 'app-chart',
  template: `
    @if (plot(); as p) {
      <svg [attr.viewBox]="'0 0 ' + p.w + ' ' + p.h" [style.height.px]="p.h" role="slider" tabindex="0" aria-label="Day on the chart"
        [attr.aria-valuemin]="0" [attr.aria-valuemax]="p.points.length - 1" [attr.aria-valuenow]="index()" [attr.aria-valuetext]="p.points[index()].day"
        (pointerdown)="press($event)" (pointermove)="move($event)" (pointerup)="held = false" (pointercancel)="cancel()" (pointerleave)="leave($event)"
        (keydown.arrowleft)="step($event, -1)" (keydown.arrowright)="step($event, 1)">
        <defs><linearGradient id="fill" x1="0" x2="0" y1="0" y2="1"><stop offset="0" stop-color="var(--accent)" stop-opacity=".32"/><stop offset="1" stop-color="var(--accent)" stop-opacity="0"/></linearGradient></defs>
        @for (g of p.grid; track g.label) { <line class="grid" x1="0" [attr.x2]="p.right" [attr.y1]="g.y" [attr.y2]="g.y"/><text [attr.x]="p.w" [attr.y]="g.y + 4" text-anchor="end">{{ g.label }}</text> }
        @for (t of p.days; track t.x) { <text [attr.x]="t.x" [attr.y]="p.h - 5" [attr.text-anchor]="t.anchor">{{ t.label }}</text> }
        @for (r of p.marks; track r) { <line class="rep" [attr.x1]="r" [attr.x2]="r" y1="14" [attr.y2]="p.floor"/><circle class="repdot" r="3.5" [attr.cx]="r" cy="12"/> }
        <path class="area" [attr.d]="p.area"/><path class="stroke" [attr.d]="p.line"/>
        @if (mark(); as m) { <line class="guide" [attr.x1]="m.x" [attr.x2]="m.x" y1="8" [attr.y2]="p.floor"/><circle class="dot" r="5.5" [attr.cx]="m.x" [attr.cy]="m.y"/> }
      </svg>
      @if (p.marks.length) { <p><i></i>Report date</p> }
    } @else { <p class="none">No stored day in this period.</p> }`,
  styles: `
    :host { display: block; min-height: 220px; }
    svg { display: block; width: 100%; touch-action: pan-y; cursor: crosshair; user-select: none; -webkit-user-select: none; -webkit-touch-callout: none; -webkit-tap-highlight-color: transparent; }
    text { fill: var(--muted); font-size: 11px; }
    .grid { stroke: var(--grid); } .area { fill: url(#fill); }
    .stroke { fill: none; stroke: var(--accent); stroke-width: 2.4; stroke-linejoin: round; stroke-linecap: round; }
    .rep { stroke: var(--amber); stroke-dasharray: 2 4; } .repdot { fill: var(--amber); }
    .guide { stroke: var(--ink2); stroke-dasharray: 3 3; } .dot { fill: var(--accent); stroke: var(--card); stroke-width: 3; }
    p { margin: 6px 0 0; font-size: 12px; color: var(--muted); } p i { display: inline-block; width: 7px; height: 7px; margin-right: 6px; border-radius: 50%; background: var(--amber); }
    .none { padding: 90px 0; text-align: center; }
  `,
})
export class Chart {
  readonly bars = input.required<Bar[]>();
  readonly reports = input<ReadonlyMap<string, unknown>>(new Map());
  readonly chosen = input<string | null>(null);
  readonly hover = output<string | null>();
  readonly choose = output<string | null>();
  protected readonly at = signal(-1);
  private readonly width = signal(600);

  protected readonly plot = computed(() => {
    const bars = this.bars().filter((b) => b[4]), w = this.width();
    if (!bars.length) { return null; }
    const h = w < 520 ? Math.round(w * .68) : 340, top = 22, floor = h - 26;
    const closes = bars.map((b) => Number(b[4])), grid = ticks(Math.min(...closes), Math.max(...closes));
    const min = grid[0].v, max = grid.at(-1)!.v, right = w - 12 - 7 * Math.max(...grid.map((g) => g.label.length));
    const x = (i: number) => (bars.length === 1 ? right / 2 : 6 + (right - 12) * i / (bars.length - 1));
    const y = (v: number) => top + (floor - top) * (1 - (v - min) / (max - min || 1));
    const points = closes.map((c, i) => ({ x: x(i), y: y(c), day: bars[i][0] }));
    const line = 'M' + points.map((p) => p.x.toFixed(1) + ' ' + p.y.toFixed(1)).join('L');
    const count = Math.min(w < 520 ? 4 : 6, bars.length);
    const picks = [...new Set(Array.from({ length: count }, (_, k) => (count === 1 ? 0 : Math.round(k * (bars.length - 1) / (count - 1)))))];
    const long = bars[0][0].length === 10 && bars.length > 200;
    // The first price of a short chart is from before its span, so it does not decide the labels.
    const clock = bars[0][0].length > 10 && new Set(bars.slice(1).map((b) => b[0].slice(0, 10))).size < 3;
    return { w, h, floor, right, points, line, area: `${line}L${points.at(-1)!.x} ${floor}L${points[0].x} ${floor}Z`,
      grid: grid.map((g) => ({ y: y(g.v), label: g.label })),
      days: picks.map((i, k) => ({ x: x(i), anchor: k === 0 ? 'start' : k === picks.length - 1 ? 'end' : 'middle',
        label: clock ? bars[i][0].slice(11) : long ? `${MONTHS[Number(bars[i][0].slice(5, 7)) - 1]} ${bars[i][0].slice(0, 4)}` : `${bars[i][0].slice(8, 10)} ${MONTHS[Number(bars[i][0].slice(5, 7)) - 1]}` })),
      marks: points.filter((p, i) => this.reports().has(p.day.slice(0, 10)) && p.day.slice(0, 10) !== points[i - 1]?.day.slice(0, 10)).map((p) => p.x) };
  });
  protected readonly mark = computed(() => {
    const points = this.plot()?.points ?? [];
    const chosen = near(this.bars(), this.chosen())?.[0];
    return points[this.at()] ?? points.find((p) => p.day === chosen) ?? null;
  });

  /** Where the marker stands; the newest day until one is chosen. */
  protected readonly index = computed(() => {
    const points = this.plot()?.points ?? [], m = this.mark();
    return m ? points.indexOf(m) : points.length - 1;
  });
  /** A finger is on the chart, and what was chosen before it came. */
  protected held = false;
  private earlier: string | null = null;

  constructor() {
    const box = inject<ElementRef<HTMLElement>>(ElementRef).nativeElement;
    const watch = new ResizeObserver(([e]) => { if (e.contentRect.width > 0) { this.width.set(Math.round(e.contentRect.width)); } });
    watch.observe(box);
    inject(DestroyRef).onDestroy(() => watch.disconnect());
  }

  private day(event: PointerEvent): string {
    const p = this.plot()!, rect = (event.currentTarget as Element).getBoundingClientRect();
    const px = (event.clientX - rect.left) / rect.width * p.w;
    return p.points.reduce((best, q) => (Math.abs(q.x - px) < Math.abs(best.x - px) ? q : best)).day;
  }
  /** A press chooses the day under it; a finger then drags the choice along, and it stays where it lifts. */
  protected press(event: PointerEvent): void {
    this.earlier = this.chosen();
    this.held = event.pointerType !== 'mouse';
    if (this.held) { (event.currentTarget as Element).setPointerCapture(event.pointerId); }
    this.choose.emit(this.day(event));
  }
  protected move(event: PointerEvent): void {
    const day = this.day(event);
    if (this.held) { this.choose.emit(day); return; }
    if (event.pointerType !== 'mouse') { return; }
    this.at.set(this.plot()!.points.findIndex((p) => p.day === day));
    this.hover.emit(day);
  }
  /** The press turned out to be a scroll. */
  protected cancel(): void { if (this.held) { this.held = false; this.choose.emit(this.earlier); } }
  protected leave(event: PointerEvent): void { if (event.pointerType === 'mouse') { this.at.set(-1); this.hover.emit(null); } }
  protected step(event: Event, by: number): void {
    event.preventDefault();
    const points = this.plot()!.points;
    this.choose.emit(points[Math.min(points.length - 1, Math.max(0, this.index() + by))].day);
  }
}

function ticks(lo: number, hi: number): { v: number; label: string }[] {
  const raw = (hi - lo || Math.abs(hi) || 1) / 4, power = 10 ** Math.floor(Math.log10(raw));
  const step = [1, 2, 2.5, 5, 10].map((m) => m * power).find((s) => s >= raw)!;
  const decimals = Math.max(0, -Math.floor(Math.log10(step)) + (step / power === 2.5 ? 1 : 0));
  const start = Math.floor(lo / step), end = Math.ceil(hi / step);
  return Array.from({ length: end - start + 1 }, (_, k) => ({ v: (start + k) * step, label: ((start + k) * step).toFixed(decimals) }));
}
