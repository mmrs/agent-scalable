---
name: portfolio-report
description: Build the enriched daily portfolio brief — the deterministic Scalable report, its stored earnings dates, plus recent news per holding. Use for "portfolio report", "portfolio brief with news", "generate my portfolio report", "what's the news on my holdings". For quick numbers only, the `report_portfolio` tool with no research is enough and needs no skill.
---

# Build the enriched portfolio brief

The numbers come from the server; you add only the one thing it cannot: recent **news**.
Earnings dates for holdings and the watchlist come from the server's own calendar, so do not
spend searches on them. Never compute or restate a figure — every euro and percentage is
already in the deterministic report, and the server renders it.

## Steps

1. **Get the holdings.** Call `portfolio_status`. Its `verdicts` list (each with
   `isin`, `name`, `ticker`, `researchSymbol`) — plus the `watchlist` — is your single
   source of truth for what to research. Search on `researchSymbol`, not `ticker`: the
   broker supplies no ticker for most of this account, and `researchSymbol` falls back
   through the configured instrument table. Do not research anything not held. If `monitoringCurrent` is false,
   tell the user before building anything: the figures are as old as the last cycle.

2. **Research every holding.** Load `WebSearch` via ToolSearch first. Every held
   `researchSymbol` is searched — none is skipped for looking quiet, and how many searches
   to run is not yours to trim: a run that searched four names out of twenty-three and
   found nothing has not researched the portfolio.
   - **Batch three or four symbols per query**, so the whole portfolio is a handful of
     searches rather than one per name.
   - **Put the date in the query** — "Seagate Micron news November 9 2026", not "stock
     news this week". Undated queries come back with articles months old.
   - **Recent means the last seven days.** Earnings surprises, guidance changes, major
     contracts, regulatory/legal actions, M&A, executive departures, a clear-catalyst move.
     Skip routine analyst-rating noise, and anything older.
   - **A batch that comes back stale is searched again**, once, per symbol and dated, before
     any of its names is written off as quiet.
   - Send at most `agent.reports.max-news-per-instrument` items per holding. The server
     truncates beyond that ceiling, so extra research is wasted effort rather than a longer
     brief.
   - **Next earnings date** — optional, and only for a holding you happen to see a
     confirmed date for. The brief lists the stored calendar's dates on its own; a date you
     send is used only where the calendar has none. Never guess.
   Every news item needs a source URL.

3. **Check coverage, then build.** Before calling the tool, list the held symbols you have
   not yet searched; if any remain, search them first. A holding that was searched and had
   nothing recent is fine — it renders clean. Then call `report_portfolio` with a
   `research` list:
   ```json
   [{"isin": "US0378331005",
     "news": [{"headline": "Beat Q3 estimates, guided higher",
               "source": "Reuters", "url": "https://…"}],
     "nextEarnings": "2026-10-29"}]
   ```
   Include only holdings you found something for. A headline without a `url` is not
   reportable — the tool's own contract says so. An empty list is for searches that
   failed, never for searches that were not run.

4. **Deliver.** The result carries `path`, and the file in `output/reports/` is the deliverable —
   never a text rendering of it. Answering over Telegram, send it with `report_send`
   (`kind: "portfolio"`), which delivers the newest of that kind; otherwise share the
   path with `SendUserFile`. Add a one-sentence summary that says how many holdings were
   searched and how many had news. Do not email or post it anywhere.

## Rules

- **Numbers only from the server.** You supply words and dates; if a figure is not in
  the report already, it does not go in.
- **Cite every news claim** with a source link. No source → do not include it.
- **Never guess an earnings date.** Unconfirmed → leave it out.
- **Web failure must not block the brief.** If searches fail, call the tool with no
  research — the brief renders, says news was omitted, and still lists the earnings
  dates. Tell the user plainly that news was skipped.
- These are mechanical threshold verdicts, not investment advice. Do not editorialise
  the SELL/BUY/HOLD into confidence.
