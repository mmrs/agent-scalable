---
name: market-report
description: Produce the daily market brief — indices (incl. SOX), the core mega-caps, "what's moving markets", watchlist news, sentiment, and the server's upcoming watchlist earnings — stored by the server for the console's Market brief page. Use for "market report", "markets brief", "daily stock report", "what's happening in the market today".
---

# Daily market report

A same-day markets brief. The split is fixed: **you research, the server stores.** The
server holds no market data and cannot search; `report_market` keeps exactly what
you pass it. There is no template to copy and no HTML to
write — that was the old system.

## Authoritative instructions

Fetch the server's own `daily_market_brief` instructions with the `playbook_get` tool
(name `daily_market_brief`; the MCP prompt of the same name carries the same text where
prompts are supported) and follow them. They are the contract for this workflow and are
maintained next to the tool they feed. The essentials they enforce:

- **Search the web for every figure — never answer from training knowledge.** A brief
  built from memory looks identical to a correct one and is silently stale. Load
  `WebSearch` via ToolSearch before researching.
- **Two things you must NOT research:** the holdings come from `portfolio_status`,
  and upcoming earnings are added to the brief by the server from its stored calendar —
  do not call `earnings_calendar` for this brief and do not pass any dates.
- **Omit what you could not find.** Empty lists read honestly; an invented figure does
  not announce itself.

## What to gather (all same-day)

1. **Indices** — S&P 500, Nasdaq Composite, Dow Jones, Philadelphia Semiconductor (SOX):
   level and day move.
2. **Core stocks** — the mega-caps, same figures.
3. **What's moving markets** — 2–4 story cards, each with a source link.
4. **Watchlist news** — material, non-routine items on held/watchlist names, each with a
   source. Start each headline with the company's name ("Shell: sells UK North Sea business"):
   the card shows nothing else that says whose news it is. Search every name, a few per query,
   not a sample; skip only what §3 already covers.
   Mark every item in §3 and §4 with `sentiment`: `POSITIVE`, `NEGATIVE` or `NEUTRAL`. It is what
   the news means for the company, or in §3 for stocks as a whole. Judge the news, not the
   article's tone or the day's price move; mixed or unclear is `NEUTRAL`.
5. **Sentiment** — one paragraph on the day's tone.

Research all five. What you name in the sentiment paragraph as moving the day belongs in §3 as a
card with its source, and a mega-cap move you found belongs in §2.

Decide whether the US session is open from the time you are given, never by assuming. A
scheduled run's prompt opens with the Berlin and New York time; in chat, take it from the
conversation's clock. The regular session is 09:30–16:00 New York time on weekdays. Inside it,
use intraday levels and moves and say the time they are as of. Outside it (before the open,
after the close, weekend or holiday), use the most recent close, set `asOfNote`
to a sentence naming that close (its date and time), and cover
news since that close. Never set `asOfNote` during the session.

## Build & deliver

Call `report_market` with what you found. It stores the brief; the console's Research page
shows it with the stored earnings dates beside it. Nothing is written to a file and nothing is sent.
Add a one-sentence summary. Do not email or post it anywhere.

## Rules

- **Cite every news claim** with a source link. No source → do not include it.
- **Never guess** a price.
- This is market context, not investment advice, and never a trade or a login.
