---
name: portfolio-report
description: Build the enriched daily portfolio brief — the deterministic Scalable report plus recent news and earnings dates per holding. Use for "portfolio report", "portfolio brief with news", "generate my portfolio report", "what's the news on my holdings". For quick numbers only, `./sc-agent report portfolio` is enough and needs no skill.
---

# Build the enriched portfolio brief

The numbers come from the engine; you add only the two things Scalable cannot: recent
**news** and **earnings dates**. Never compute or restate a figure — every euro and
percentage is already in the deterministic report.

## Steps

1. **Base report + fresh snapshot.** Run:
   ```bash
   ./sc-agent report portfolio --no-open
   ```
   This writes today's numbers-only brief and a fresh snapshot to `data/snapshots/`.
   If it errors with a stale/expired session, stop and tell the user to run
   `sc login --local-read-only` themselves — never log in for them.

2. **Read the holdings.** Open the newest `data/snapshots/*.json`. Use its `holdings`
   list (each has `isin`, `name`, `ticker`). That list — plus `watchlist` — is your
   single source of truth for what to research. Do not research anything not held.

3. **Research, in batches.** Load `WebSearch` via ToolSearch first. For each holding,
   find:
   - **Recent material news** from roughly the last few days — earnings surprises,
     guidance changes, major contracts, regulatory/legal actions, M&A, executive
     departures, a clear-catalyst move. Skip routine analyst-rating noise. 0–3 items
     per holding; fewer is fine, none is fine.
   - **Last and next earnings (financial report) dates.** Confirmed dates only — never
     guess. Non-US/OTC listings may be thin; leave blank if unconfirmed.
   Batch tickers per query (e.g. `"AAPL MSFT NVDA earnings date 2026"`) to keep the
   number of searches down. Attribute every news item to a source with a URL.

4. **Write `data/narrative.json`** in exactly this shape (ISIN keys, ISO dates):
   ```json
   {
     "generated_at": "2026-08-01 09:15",
     "holdings": {
       "US0378331005": {
         "news": [
           {"headline": "Beat Q3 estimates, guided higher", "source": "Reuters",
            "url": "https://…"}
         ],
         "last_earnings": "2026-07-31",
         "next_earnings": "2026-10-29"
       }
     }
   }
   ```
   Include only holdings you found something for; omit the rest (they render clean).
   Keep headlines short and factual — no euro amounts or share counts are needed here.

5. **Re-render with the enrichment:**
   ```bash
   ./sc-agent report portfolio --with-news
   ```
   This reads `narrative.json`, adds the **Last/Next report** columns to the holdings
   table and a **News & what's changed** section, and opens the brief.

## Rules

- **Numbers only from the engine.** You supply words and dates; if a figure isn't in
  the report already, it doesn't go in.
- **Cite every news claim** with a source link. No source → don't include it.
- **Never guess an earnings date.** Unconfirmed → leave it out; the cell shows "—".
- **Web failure must not block the brief.** If searches fail, skip step 4 and just
  leave the user the base report from step 1 — say so plainly.
- These are mechanical threshold verdicts, not investment advice. Don't editorialise
  the SELL/BUY/HOLD into confidence.
