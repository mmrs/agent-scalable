# Usage stats (calls, tokens and cost per day)

The agent makes three kinds of outbound call. This counts them per day, so the
cost of running it is visible rather than inferred — and for model calls it also
records what they consumed.

| Kind | What it is | Where it's counted |
|---|---|---|
| `CLI` | a `sc` broker read | `ScClient.run` — the one place that shells out to `sc` |
| `API` | a model run that answered, or failed after reporting billing; carries token counts and cost | `ClaudeBackendService.run` |
| `HTTP` | an outbound HTTP request | `TelegramClient`, `FinanceClient`, `LogoCache` |

Counting happens at the chokepoint, not at the call site: a new caller cannot
forget to report itself. Each call is one document in the `usage_events`
collection, tagged with the **feature** that made it — `live` or `fixture` for a
broker read, `chat` for a model answer, `research` for a scheduled brief, `telegram` or `market` for HTTP — so a
tally can be attributed rather than only totalled.

Recording is best effort and never throws. Telemetry that can fail a real call is
worse than no telemetry: it would turn a full disk into a missed alert.

---

## What a model call carries

An `API` event carries the figures the CLI reported for that run, alongside the
fact that it happened:

| Field | Meaning |
|---|---|
| `tokensIn` / `tokensOut` | the answer's input and output tokens |
| `cacheReadTokens` / `cacheWriteTokens` | prompt cache reads and writes |
| `thinkingTokens` | reasoning tokens, where the CLI reports them — Claude Code does not, `agy` does |
| `costUsd` | what the run cost, to six decimal places |
| *(absent)* | a run that reported no price at all; the rollups count these as `unpricedModelCalls` |

Six places because a single answer costs fractions of a cent; rounding to cents
would report a day of real spend as zero. On a Claude **subscription** login the
CLI reports `0` (runs are covered by the plan rather than billed per token), so
the token counts are the meaningful figure there. For account-wide usage across
every Claude Code session, use `/usage` in an interactive `claude` session.

A call whose envelope carries no accounting is still counted, with no figures —
an unpriced answer must be distinguishable from no answer at all. The rollups say how
many model calls named no price, because some CLIs never do (`agy` reports tokens only):
a `costUsd` of zero beside a non-zero `unpricedModelCalls` is unknown spend, not free spend.

---

## See the rollup

Ask for `usage_today`:

```json
{
  "day": "2026-08-09",
  "brokerCalls": 42, "modelCalls": 7, "httpCalls": 15, "total": 64,
  "tokensIn": 9600, "tokensOut": 2540,
  "cacheReadTokens": 1200, "cacheWriteTokens": 300, "thinkingTokens": 0,
  "costUsd": 0.0125, "unpricedModelCalls": 0
}
```

The figures are summed on read rather than kept as a running total. The events
are already there, and a counter would answer only the question it was
incremented for — this way the same log can be re-sliced by feature, by model or
by hour afterwards.

`usage_total` is the same rollup over every day held, and reports the span it
covers rather than claiming to be a lifetime figure:

```json
{
  "firstDay": "2026-05-12", "lastDay": "2026-08-09",
  "brokerCalls": 3800, "modelCalls": 590, "httpCalls": 1350, "total": 5740,
  "tokensIn": 864000, "tokensOut": 228600,
  "cacheReadTokens": 108000, "cacheWriteTokens": 27000, "thinkingTokens": 0,
  "costUsd": 1.125, "unpricedModelCalls": 0
}
```

`firstDay` is the oldest day *kept*, not the day the agent was installed — see the
retention window below. An empty `firstDay` beside a zero total means nothing has
been recorded at all, which is a different answer from a quiet day.

---

## Where it lives

`usage_events` grows without bound, so it carries a TTL — `agent.usage.retention`, 90 days by
default. Four more collections are bounded the same way: `chat_audit` (`agent.chat.audit-retention`,
the same window, so a question and what it cost fall out of the database together) and
`alert_journal` (`agent.reports.journal-retention`), `price_ticks` (`agent.prices.tick-retention`,
10 days) and `price_hours` (`agent.prices.hour-retention`, 40 days). Alert state, cycle state and the lot ledger
never expire, because expiry there would re-fire sent alerts or destroy cost basis — and the
histories (`broker_transactions`, `price_history`, `account_value_history`) grow deliberately: they
are the record.

There is no database-less mode to fall back to: the agent requires MongoDB and
stops at startup without one, so a tally always covers every run rather than
sometimes meaning "since the last restart".

---

## Relationship to the bot audit log

Two records, on purpose:

- **`usage_events`** — one terse document per *call*, across the whole agent, for
  counting. No question or answer text.
- **the chat audit log** — the bridge's full question/answer trail (see
  [Telegram bot → Audit log](bot.md#audit-log)). Richer, chat-only.

A model answer's token counts appear in both: as an `API` event here, and inside
the matching audit record's usage block there. They travel together from one
parse of the CLI's JSON envelope, so the two cannot drift apart.
