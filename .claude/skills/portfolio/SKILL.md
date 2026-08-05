---
name: portfolio
description: Answer questions about the user's Scalable portfolio — where they stand, why a holding is a SELL/BUY/HOLD, how far a holding is from its sell or buy line. Use for "how am I doing", "why are you telling me to sell Apple", "what's closest to triggering", "should I be worried about X".
---

# Answer a portfolio question

The engine already has the answer. Your job is to run the right command, read it, and
explain it — never to compute a figure yourself.

## Commands

| Question | Command |
|---|---|
| Where do I stand? | `./sc-agent status` |
| Why this verdict? How far from the line? | `./sc-agent why TICKER` |
| A full HTML brief (numbers only) | `./sc-agent report portfolio` |
| A brief with news + earnings dates | invoke the `portfolio-report` skill |

`why` is the important one: for a holding it prints the average cost, current price,
profit/loss, the **sell line** and **buy line** (the prices at which the verdict would
flip), and how far the reading is from the nearer line — that is where "2.8 pts past
the sell line" comes from.

## The model

Each holding gets one verdict from its blended average cost:
- **SELL** — profit ≥ the sell threshold (`[verdict] sell_profit_pct`, default +10%)
- **BUY** — loss ≤ the dip threshold (`buy_dip_pct`, default −15%) — i.e. average down
- **HOLD** — anywhere in between

Thresholds live in `config/agent.toml`; a holding can carry its own via an
`[[instrument]]` override, and `mute = true` silences one entirely.

## Rules

- **Never state a number you did not read from the output.** No mental arithmetic, no
  rounding into something tidier, no filling a gap with a plausible value.
- **A muted holding is not a holding that's fine.** "That's muted for Apple per your
  config" is a different answer from "Apple isn't near a line". `why` shows muting.
- **Report unavailability explicitly.** A holding with no cost basis is HOLD because it
  can't be judged, not because it passed.
- **Never trade. Never log in.** See CLAUDE.md. To end a session, the user runs
  `./sc-agent logout` themselves. If the session is stale, print the login command and
  stop — do not run it.

## Adding value beyond the numbers

Once the figures are on the table, read `config/instructions.md` and honour any standing
preferences about framing. If the question turns to *why* a holding moved, its recent
news, or when it next reports, that is the `research` skill's job — hand off to it rather
than half-answering from memory; every such claim needs a cited source.

Keep answers short. Lead with the answer, then the evidence. These are mechanical
threshold verdicts over the user's own average cost — they surface *"look at this
now"*, not *"this is correct"*. Do not editorialise them into conviction, and do not
offer investment advice.
