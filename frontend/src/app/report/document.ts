/** A report as the server lays it out; the figures arrive worked out and are only drawn here. */
export interface ReportDocument { title: string; dateline: string; blocks: Block[]; pageSize: number; foot: string; /** When the broker data behind it was last read; a stored brief has none. */ synced?: string; }
export type Tone = 'up' | 'down' | 'muted' | null;
export interface Line { text: string; tone: Tone; }
export type Block =
  | { kind: 'hero'; label: string; value: string; tone: Tone; lines: Line[] }
  | { kind: 'stats'; stats: { label: string; value: string | null; tone: Tone; lines: Line[] }[] }
  | { kind: 'note'; text: string; warn: boolean; summary: string | null; items: string[] }
  | { kind: 'heading'; text: string; side: string | null }
  | TableBlock | SeriesBlock
  | { kind: 'cards'; cards: { isin: string | null; title: string | null; value: string | null; change: string | null; tone: Tone; text: string | null; links: { text: string; href: string | null; sentiment: { text: string; tone: Tone } | null }[] }[] }
  | { kind: 'shares'; shares: { name: string; value: string; percent: number }[] }
  | { kind: 'signals'; groups: { action: string; text: string; signals: { isin: string; name: string; prices: string; rule: string; percent: string; tone: Tone }[] }[] }
  | { kind: 'cycles'; cycles: { at: string; meta: string; entries: { kind: string; tone: Tone; name: string; text: string }[] }[] };

export interface TableBlock {
  kind: 'table'; summary: string | null; isin: string | null; side: string | null; columns: Column[]; rows: Row[];
  sort: number; descending: boolean; subs: string | null; empty: string;
}
export interface Column { label: string; text: boolean; optional: boolean; shown: boolean; }
export interface Row { cells: Cell[]; isin: string | null; strong: boolean; }
export interface Cell { text: string; tone: Tone; sub: string | null; order: number | null; hint: string | null; }

export interface SeriesBlock {
  kind: 'series'; title: string; sign: string; columns: { label: string; count: boolean }[]; panels: Panel[];
  grains: Grain[]; initial: string; listed: boolean;
}
export interface Panel { title: string | null; fit: boolean; plots: Plot[]; }
export interface Plot { column: number; style: 'line' | 'dash' | 'bar'; colour: string; label: string; }
export interface Grain { key: string; label: string; heading: string; periods: Period[]; }
export interface Period { key: string; label: string | null; values: (number | null)[]; also: (number | null)[] | null; soft: boolean; }

/** Money as the reports write it: "-€1,234.50". */
export function money(value: number | null, sign: string): string {
  return value === null ? '—' : (value < 0 ? '-' : '') + sign + Math.abs(value).toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
}

/** "260 sale(s)" as a person writes it: "260 sales", "1 sale". Only the word changes, never the number. */
export function counted<T>(document: T): T {
  return JSON.parse(JSON.stringify(document).replace(/(\d[\d,.]*)((?: [a-z]+)*? [a-z]+)\(s\)/gi, (_, n: string, word: string) => n + word + (n === '1' ? '' : 's'))) as T;
}
