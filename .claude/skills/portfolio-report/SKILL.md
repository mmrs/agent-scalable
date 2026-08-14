---
name: portfolio-report
description: Build the enriched daily portfolio brief — the deterministic Scalable report plus recent news and earnings dates per holding. Use for "portfolio report", "portfolio brief with news", "generate my portfolio report", "what's the news on my holdings". For quick numbers only, the `build_portfolio_report` tool with no research is enough and needs no skill.
---

# Build the enriched portfolio brief

The numbers come from the server; you add only the two things it cannot: recent **news**
and **earnings dates**. Never compute or restate a figure — every euro and percentage is
already in the deterministic report, and the server renders it.

## Steps

1. **Get the holdings.** Call `get_portfolio_status`. Its `verdicts` list (each with
   `isin`, `name`, `ticker`, `researchSymbol`) — plus the `watchlist` — is your single
   source of truth for what to research. Search on `researchSymbol`, not `ticker`: the
   broker supplies no ticker for most of this account, and `researchSymbol` falls back
   through the configured instrument table. Do not research anything not held. If `monitoringCurrent` is false,
   tell the user before building anything: the figures are as old as the last cycle.

2. **Research, in batches.** Load `WebSearch` via ToolSearch first. For each holding:
   - **Recent material news** from roughly the last few days — earnings surprises,
     guidance changes, major contracts, regulatory/legal actions, M&A, executive
     departures, a clear-catalyst move. Skip routine analyst-rating noise. Send at most
     `agent.reports.max-news-per-instrument` items per holding; fewer is fine, none is
     fine. The server truncates beyond that ceiling rather than trusting the count, so
     extra research is wasted effort rather than a longer brief.
   - **Next earnings date.** Confirmed only — never guess. (The rendered brief carries
     next-report dates; there is no last-earnings column in this system.)
   Batch tickers per query to keep searches down. Every news item needs a source URL.

3. **Build.** Call `build_portfolio_report` with a `research` list:
   ```json
   [{"isin": "US0378331005",
     "news": [{"headline": "Beat Q3 estimates, guided higher",
               "source": "Reuters", "url": "https://…"}],
     "nextEarnings": "2026-10-29"}]
   ```
   Include only holdings you found something for; the rest render clean. A headline
   without a `url` is not reportable — the tool's own contract says so.

4. **Deliver.** The result carries `path`, and the file in `output/` is the deliverable —
   never a text rendering of it. Answering over Telegram, send it with `send_report`
   (`kind: "portfolio"`), which delivers the newest of that kind; otherwise share the
   path with `SendUserFile`. Add a one-sentence summary. Do not email or post it anywhere.

## Rules

- **Numbers only from the server.** You supply words and dates; if a figure is not in
  the report already, it does not go in.
- **Cite every news claim** with a source link. No source → do not include it.
- **Never guess an earnings date.** Unconfirmed → leave it out; the cell shows "—".
- **Web failure must not block the brief.** If searches fail, call the tool with no
  research — the brief renders and states the omission, which is honest. Tell the user
  plainly that news was skipped.
- These are mechanical threshold verdicts, not investment advice. Do not editorialise
  the SELL/BUY/HOLD into confidence.
