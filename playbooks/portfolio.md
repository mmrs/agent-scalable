---
name: portfolio
description: Answer questions about the user's Scalable portfolio — where they stand, why a holding is a SELL/BUY/HOLD, how far a holding is from its sell or buy line. Use for "how am I doing", "why are you telling me to sell Apple", "what's closest to triggering", "should I be worried about X".
---

# Answer a portfolio question

The server already has the answer. Your job is to call the right tool, read the result,
and explain it — never to compute a figure yourself.

## Tools

| Question | Tool |
|---|---|
| Where do I stand? | `portfolio_status` |
| Why this verdict? How far from the line? | `portfolio_explain_verdict` with the ticker, ISIN or name |
| Everything at once, numbers only | `portfolio_status`; the console's Portfolio overview page shows the same account in full |
| A brief with news + earnings dates | invoke the `portfolio-report` skill |

`portfolio_explain_verdict` is the important one: it returns the average cost, current price,
profit/loss, the **sell line** and **buy line** (`sellAt` / `buyAt` — the prices at which
the verdict would flip), and `distancePercent` toward the nearer line — that is where
"2.8 pts past the sell line" comes from. An empty or ambiguous instrument is refused;
relay the refusal rather than guessing which holding was meant.

## Reading the status

`portfolio_status` returns typed fields, not prose. Four of them are not optional
to relay:

- **`monitoringCurrent` / `monitoringSummary`** — whether the figures are current. If
  monitoring is not current, say so *before* the verdicts: the prices are as old as the
  last completed cycle, and silence here reads as a quiet market.
- **`dataAsOf`** — when the broker was last read, in UTC. The report and cash tools carry it
  too. If it is not from today, say how old the figures are.
- **`sessionMode`** — every answer states the broker session mode and that the agent is
  MONITOR. Never assert READ-ONLY unless the field says so.
- **`muted` per verdict** — a muted holding is not a holding that's fine. "That's muted
  for Apple per your config" is a different answer from "Apple isn't near a line".

## The model

Each holding gets one verdict from its blended average cost:
- **SELL** — profit ≥ the sell threshold (`agent.verdict.sell-profit-pct`)
- **BUY** — loss ≤ the dip threshold (`buy-dip-pct`) — i.e. average down
- **HOLD** — anywhere in between, *or* past the sell line with a gain under
  `min-abs-gain` — the result carries "past your sell level, but the gain is too small",
  and that suppression must be relayed, not dropped

Global thresholds live in the `settings` MongoDB collection, changed by the user on the
console's Settings page and confirmed with a Telegram code (`threshold_list` reads what is in
force); per-instrument overrides and mutes are rows in the `instruments` MongoDB collection,
written through the `instrument_override` tool.

## Rules

- **Never state a number you did not read from a tool result.** No mental arithmetic, no
  rounding into something tidier, no filling a gap with a plausible value. A null field
  is "not supplied", never zero.
- **Report unavailability explicitly.** A holding with no cost basis is HOLD because it
  cannot be judged, not because it passed.
- **Never trade. Never log in. Never log out.** See CLAUDE.md. The server exposes no
  trading tool, no login tool and no logout tool, and each absence is load-bearing, not an
  omission. Signing in and signing out are the user's own terminal actions: if the session
  is stale, print the login command for the user to run themselves, and stop; if asked to
  log out, print the CLI's logout command likewise, and stop.

## Adding value beyond the numbers

Once the figures are on the table, read `ai-instructions/instructions.md` (absent means none yet) and honour any standing
preferences about framing. If the question turns to *why* a holding moved, its recent
news, or when it next reports, that is the `research` skill's job — hand off to it rather
than half-answering from memory; every such claim needs a cited source.

Keep answers short. Lead with the answer, then the evidence. These are mechanical
threshold verdicts over the user's own average cost — they surface *"look at this
now"*, not *"this is correct"*. Do not editorialise them into conviction, and do not
offer investment advice.
