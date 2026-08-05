---
name: market-report
description: Produce the daily market brief — indices (incl. SOX), the core mega-caps, "what's moving markets", watchlist news, sentiment, and upcoming watchlist earnings — as a styled two-column HTML file in output/. Use for "market report", "markets brief", "daily stock report", "what's happening in the market today".
---

# Daily market report

A same-day markets brief, built from live web data, in a fixed two-column style. This is
web research — nothing here comes from the Scalable engine except *which tickers* the
watchlist contains. Prices and news must be current; do not rely on training knowledge.

## What the watchlist is

The WATCHLIST is the user's **Scalable holdings + watchlist**. Get it fresh:

```bash
./sc-agent report portfolio --no-open
```

Then read the newest `data/snapshots/*.json` — use its `holdings` and `watchlist`
arrays (each entry has `name`, `ticker`, `isin`). That combined ticker set drives the
"Watchlist news" and "Upcoming earnings" sections. If the CLI can't run (stale/expired
session), tell the user to `sc login --local-read-only` themselves and stop.

## Research (load `WebSearch` via ToolSearch first)

Get **current, same-day** figures. If markets are closed (weekend/holiday), use the most
recent close, say so in the header notice line, and cover news since that close.

1. **Indices** — S&P 500, Nasdaq Composite, Dow Jones, and the Philadelphia
   Semiconductor Index (SOX): level, day %, and week-to-date %. One plain-language
   one-liner under each name (already in the template).
2. **Core stocks** — AAPL, MSFT, GOOGL, AMZN, NVDA, TSLA, META, NFLX: last price + day %.
3. **What's moving markets** — notable last-24h general/market-moving items (Fed/macro,
   product, analyst, regulatory, geopolitical). Group into 2–4 story cards, each with a
   source link. The lead card may carry a small inline stats row.
4. **Watchlist news** — a *separate* set of cards for material, non-routine news on the
   WATCHLIST names (skip any already covered in §3). Earnings surprises, big contracts,
   new highs/lows with a clear catalyst, regulatory action, exec departures, M&A — not
   routine rating changes. Batch queries (e.g. `"SHOP SNDK ZS news today 2026"`). 2–4
   cards; fewer on a quiet day; omit the section entirely if nothing notable (say so).
5. **Sentiment** — one paragraph on the day's overall tone.
6. **Upcoming earnings (next 10 days, watchlist only)** — batch several tickers per
   query. Only **confirmed** dates within the window; never guess. Group by calendar
   day, mark BMO/AMC where known. After the day cards, one compact "no confirmed date"
   line listing the rest, and a "what to watch" line for the busiest day. Note any Fed
   meeting / CPI / PCE that falls in the window inline.

## Build & deliver

- Copy `.claude/skills/market-report/template.html` and **replace only the data** —
  keep the CSS and structure byte-for-byte so every run looks identical. Fill the header
  date line; drop the `.notice` line unless using a stale close.
- Save to `output/YYYYMMDD - Daily Stock Report.html` using **today's** date, so files
  sort chronologically.
- Share it by calling `SendUserFile` with that path and a one-sentence summary. There is
  **no** cowork/present_files tool in this project — the file in `output/` is the
  deliverable. Do not email or post it anywhere.
- **No auto-deletion.** Leave older reports in place.

## Rules

- **Cite every news claim** with a source link. No source → don't include it.
- **Never guess** a price or an earnings date. Unconfirmed earnings → the "no confirmed
  date" line, not the calendar.
- This is market context, not investment advice, and never a trade or a login.
