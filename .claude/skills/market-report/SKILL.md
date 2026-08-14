---
name: market-report
description: Produce the daily market brief — indices (incl. SOX), the core mega-caps, "what's moving markets", watchlist news, sentiment, and upcoming watchlist earnings — rendered by the server into output/. Use for "market report", "markets brief", "daily stock report", "what's happening in the market today".
---

# Daily market report

A same-day markets brief. The split is fixed: **you research, the server renders.** The
server holds no market data and cannot search; `build_market_report` renders exactly what
you pass it, byte-stable styling included. There is no template to copy and no HTML to
write — that was the old system.

## Authoritative instructions

Fetch the server's own `daily_market_brief` prompt (MCP `prompts/list` →
`prompts/get`) and follow it. It is the contract for this workflow and is maintained
next to the tool it feeds. The essentials it enforces:

- **Search the web for every figure — never answer from training knowledge.** A brief
  built from memory looks identical to a correct one and is silently stale. Load
  `WebSearch` via ToolSearch before researching.
- **Two things you must NOT research:** the holdings come from `get_portfolio_status`
  and the earnings calendar from `get_earnings_calendar` — those are the server's own
  answers.
- **Omit what you could not find.** Empty lists render honestly; an invented figure does
  not announce itself.

## What to gather (all same-day)

1. **Indices** — S&P 500, Nasdaq Composite, Dow Jones, Philadelphia Semiconductor (SOX):
   level and day move.
2. **Core stocks** — the mega-caps, same figures.
3. **What's moving markets** — 2–4 story cards, each with a source link.
4. **Watchlist news** — material, non-routine items on held/watchlist names, each with a
   source; skip anything already covered in §3.
5. **Sentiment** — one paragraph on the day's tone.
6. **Upcoming earnings** — confirmed dates flagged `confirmed=true`; unconfirmed ones
   carried with `confirmed=false`, never guessed into the calendar.

If markets are closed (weekend/holiday), use the most recent close, set
`marketsClosed`, and cover news since that close.

## Build & deliver

Call `build_market_report` with what you found. The result carries `path`, and the file
in `output/` is the deliverable — never a text rendering of it. Answering over Telegram,
send it with `send_report` (`kind: "market"`), which delivers the newest of that kind;
otherwise share the path with `SendUserFile`. Add a one-sentence summary. Do not email or
post it anywhere. No auto-deletion — older reports stay.

## Rules

- **Cite every news claim** with a source link. No source → do not include it.
- **Never guess** a price or an earnings date.
- This is market context, not investment advice, and never a trade or a login.
