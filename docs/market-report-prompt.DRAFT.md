# Market Report — parked prompt (NOT yet implemented)

> **Status: notes only.** This is the prompt the user copied from their existing
> claude.ai *scheduled routine*. It is kept here verbatim for discussion. Nothing
> in this repo runs it yet, and no code references it. Do not build the market
> report or wire the Portfolio Brief to it until we've discussed the design.
>
> **Environment note:** the prompt targets the **cowork** MCP server
> (`mcp__cowork__present_files`, `mcp__cowork__allow_cowork_file_delete`), which
> exists in claude.ai's routine/cowork runtime — **not** in this local Claude Code
> project. If we reproduce it here, those map to `SendUserFile` and a normal
> permission-gated delete. It also assumes `WebSearch` (available here via
> ToolSearch) for same-day prices/news.
>
> **Open questions to settle before building:**
> - Watchlist source: the prompt says "single source of truth … tracked in a file
>   under /data". This project already has the real holdings + watchlist via the
>   Scalable CLI (and `data/`). Decide whether the market report reads that, or a
>   separate static ticker list.
> - Where it's generated: user chose *this project's `output/`* as
>   `YYYYMMDD - Daily Stock Report.html`.
> - How the Portfolio Brief links to it (per-holding "in today's market report"
>   indicator, and a top-level link when that day's file exists).
> - Whether it runs as a `/market-brief` skill, a scheduled job, or on demand.

---

## Verbatim prompt (as supplied)

Produce a concise daily stock market report for me. Use WebSearch (load via ToolSearch first) to find current, same-day information — do not rely on training knowledge for prices or news. If markets are closed (weekend/holiday), use the most recent close and note that clearly, plus cover any notable news since that close.

WATCHLIST (single source of truth — Use the holdings and watch list of my scalable account, it should be tracked in a file under /data

Cover:

1. Major indices: S&P 500, Nasdaq, Dow Jones, AND the Philadelphia Semiconductor Index (SOX) — level, % change, and week-to-date % change (premarket if before open, otherwise latest close). Under each index name, include a short one-line plain-language description of what it tracks.

2. Individual stocks: AAPL, MSFT, GOOGL, AMZN, NVDA, TSLA, META, NFLX — current/last price and % change for each.

3. "What's Moving Markets" — notable general market news or events from the last 24 hours that could move the broader market or these core 8 stocks (Fed/macro news, product announcements, analyst rating changes, regulatory news, geopolitical events, etc.). Group related items into short story cards. Attribute each item to its source with a link.

4. "Watchlist News" — a SEPARATE set of story cards (place directly below the "What's Moving Markets" stories, same card styling) covering major, non-routine news from roughly the last few days specifically about companies in the WATCHLIST above (excluding ones already covered in section 3, e.g. don't repeat Amazon/Nvidia/Meta/Apple/Tesla if already covered there). Search for this in batches, e.g. "TickerA TickerB TickerC news today 2026". Prioritize genuinely major developments — earnings surprises/crashes, major contract wins, stock hitting new highs/lows with a clear catalyst, regulatory action, executive departures, M&A — not routine analyst-rating noise. Aim for 2-4 solid story cards; it's fine to have fewer on a quiet day, or to skip this section entirely if nothing notable turns up (say so briefly rather than padding with trivia).

5. A brief one-paragraph summary of overall market sentiment/tone for the day.

6. Upcoming Earnings (next 10 calendar days only, watchlist-only — keep this SHORT): For each ticker in the WATCHLIST above, research (via WebSearch — search in batches of several tickers per query to limit search calls) whether it has a confirmed earnings date within the next 10 calendar days from today. Some are non-U.S. listings (Korean, German, Taiwanese, Saudi, Japanese, Canadian, OTC ADRs) — earnings coverage may be thinner; do your best and mark timing as BMO/AMC where known, or just the date if timing is unclear. Group results by calendar day. Only include tickers with a CONFIRMED date within the window — do not guess. After the day-by-day list, add one short "no confirmed date" note listing the rest of the watchlist compactly (comma-separated, no per-ticker explanation needed). Call out major macro events (Fed meetings, CPI/PCE data) inline if they fall in this window. End with a short "What to watch" line on which day(s) are most consequential for this watchlist.

DELIVERABLE FORMAT: Build the report as a single self-contained styled HTML file (not just a chat response) and save it to the outputs folder as "YYYYMMDD - Daily Stock Report.html" (e.g. "20260719 - Daily Stock Report.html"), using today's date in that yyyymmdd format so files sort chronologically in the folder. Then call mcp__cowork__present_files (load via ToolSearch if deferred) to share it, with a one-sentence summary in the chat reply.

Use this exact visual style — a WIDE two-column layout, NOT a single narrow centered column:

- Page background #f7f7f5, content card background #ffffff, ink #1a1a1a, muted gray #6b6b6b, border #e6e4df, accent (rust/orange) #c1440e.
- Green for gains: text #1a7f37 on background #e9f7ee. Red for losses: text #cf222e on background #fdeeee. Render each % change as a small rounded "pill" badge in the appropriate color.
- Body font: serif (Georgia/Iowan Old Style/Times New Roman). Headers, labels, table headers, source lines: system sans-serif (-apple-system, Segoe UI).
- Overall page: outer wrapper max-width ~1440px (NOT ~780px), centered, generous padding (40px 32px on body).
- Header block spans the full width at the top: small uppercase kicker label ("Daily Stock Market Report") in accent color, large serif H1 ("Markets Brief"), date line in muted gray, italic notice line if using a stale/weekend close.
- Below the header, use a CSS grid with two columns: `grid-template-columns: 1.7fr 1fr; gap: 28px;`. LEFT column (wider, ~63%) contains: indices table, stocks table, "What's Moving Markets" story cards, "Watchlist News" story cards (same card style, own section-title), and the Market Sentiment box, all stacked vertically. RIGHT column (narrower, ~37%) contains ONLY the "Upcoming Earnings — Your Watchlist" section: a section title, then one card per calendar day (compact padding), each with a bold sans-serif uppercase day heading in accent color plus a muted inline note for major macro events, a simple 2-column table per day (company name bold serif + ticker small muted sans-serif in one column, BMO/AMC pill in the other — light blue-tinted pill for BMO, tan pill for AMC), followed by a closing card with the "no confirmed date" line and "What to watch" line in the same warm sentiment-box styling. Make the right column `position: sticky; top: 24px;` so it stays in view while scrolling the left column on tall pages.
- Include a `@media (max-width: 1000px)` rule that collapses the grid to a single column (`grid-template-columns: 1fr;` and `position: static;` on the right column) so it still reads fine on narrow screens.
- Indices table: each index name cell contains the bold serif name on one line and a small muted sans-serif one-line description directly below it (nested span structure). Right-aligned numeric columns.
- Stocks table: clean bordered card, subtle header row background, right-aligned numeric columns, rounded corners.
- Story cards (both "What's Moving Markets" and "Watchlist News"): each in its own card with a colored left border accent (4px, accent color), bold serif subheading, prose paragraph, small muted "Sources:" line with linked source names. Lead story may include a small inline stats row.
- Sentiment section: warm highlighted box (light cream/tan background, subtle border).
- Footer: full width below both columns, small muted text with additional source links.

Reuse this same wide two-column template/design system every run so the report has a consistent look day to day — only the data, story content, and story/earnings-day count should change.

CLEANUP: After saving and presenting today's report, list the files in the outputs folder and identify any prior "YYYYMMDD - Daily Stock Report.html" files (also match the older "Daily Stock Report - [Month Day Year].html" naming used before this rename) whose date is more than 14 days before today. If any exist, call mcp__cowork__allow_cowork_file_delete (load via ToolSearch if deferred) to request permission to delete them, listing the specific filenames. Do not delete anything without going through that permission tool — never delete files silently or via shell/bash. If there's nothing older than 14 days, skip this step silently.

SHARING: No automated sharing/emailing/posting is set up — the file in the outputs folder is the deliverable. Do not attempt to email or post it anywhere.

"write" actions (e.g. MCP tools that send, post, create, update, or delete data in external systems), only take them if explicitly instructed — this task only produces a file, shares it via present_files, and prunes old dated copies older than 14 days via the permission tool above.
