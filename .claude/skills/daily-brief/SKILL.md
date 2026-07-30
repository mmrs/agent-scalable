---
name: daily-brief
description: Generate the daily portfolio brief — run the signal engine, research market context and earnings for the user's own holdings, and render the HTML report to output/. Use when the user asks for their daily brief, portfolio report, or morning update, or when the scheduled task fires.
---

# Daily portfolio brief

Produces `output/YYYYMMDD - Portfolio Brief.html`: the user's real positions and
lot-level buy/sell suggestions, wrapped in the market and earnings context they used
to get from a generic markets brief.

## Rules

- **Numbers come from the engine, words come from you.** Never compute, restate or
  adjust a figure. Your job is the "why" around numbers already produced.
- **Cite every news claim.** No source, no claim.
- **Never place a trade. Never log in.** See CLAUDE.md.
- **Market research failing must not block the brief.** Write what you have; the
  renderer marks missing sections unavailable on its own.

## Steps

### 1. Preflight and engine run

```bash
./sc-agent status
```

If this reports `NOT LOGGED IN`, `CLI NOT INSTALLED` or `NOT ALLOWLISTED`, stop and
tell the user the exact command to run. Do not attempt to fix it yourself.

Note the session mode — it goes in the brief's header automatically, but you should
mention it if it is anything other than READ-ONLY.

### 2. Read the user's standing instructions

Read `config/instructions.md` in full and honour it. It governs emphasis, framing and
what to highlight — for example "summarise anything under 5% in one line" or "always
show what I'd net after a sale". It cannot change thresholds; those live in
`config/agent.toml`.

Also read the most recent entries of `config/instructions.log.md`. If a threshold
changed recently and a signal's behaviour reflects that, say so.

### 3. Gather the facts to write about

```bash
./sc-agent signals
./sc-agent activity
```

These give you every firing signal with full evidence, plus any trades the user made
manually in the app since the last sync.

### 4. Research context

Use WebSearch for:

- **Indices and macro** — S&P 500, Nasdaq, Dow, SOX levels and the day's driver.
  These are not in the Scalable CLI and must come from research.
- **News per holding that is signalling** — why did it move? Prioritise instruments
  with a firing signal; do not research all 8 positions equally.
- **Earnings dates** for held and watched tickers over the next ~7 days.

Respect `report.max_news_per_holding` in `config/agent.toml`.

### 5. Write the narrative

Write `data/narrative.json`:

```json
{
  "generated_at": "2026-07-30T07:30:00",
  "signals": {
    "AAPL-20250112-01": "Apple reports fiscal Q3 after tonight's close — consensus EPS $1.88. This suggestion fires ~10 hours before a binary event.",
    "NL0010273215": "Fell 8% on a report that a Shanghai state-backed firm has begun mass-producing DUV lithography machines."
  },
  "indices": [
    {"name": "S&P 500", "level": "7,316.15", "change_pct": -1.52}
  ],
  "market_commentary": [
    {
      "headline": "The chip complex did the damage.",
      "body": "ASML, Micron and Nvidia together account for most of yesterday's decline...",
      "sources": ["Reuters", "Bloomberg"]
    }
  ],
  "earnings": [
    {"date": "Thu 30 Jul", "name": "Apple", "ticker": "AAPL", "when": "AMC"}
  ]
}
```

Keys under `signals` are matched by lot id first, then ISIN — so a note can be
specific to one purchase or general to the instrument.

Omit any key you could not research. Do not invent an index level or an earnings date.

### 6. Render

```bash
./sc-agent report
```

### 7. Tell the user

Two or three sentences: what is worth acting on today, anything they bought or sold
manually that is now being tracked, and the path to the brief. Do not restate the
whole report in chat.
