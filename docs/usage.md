# Usage stats (cli / api / http calls per day)

The agent makes three kinds of outbound call. This feature counts them, per day,
so you can see how much work each part of the agent is doing — and, for the
Claude bot, how many tokens it spent.

| Kind | What it is | Where it's counted |
|---|---|---|
| `cli` | a `sc` broker read | [`ScClient.run`](../scripts/broker/sc_client.py) — the one place that shells out to `sc` |
| `api` | a Claude LLM answer (carries token counts + cost) | [`ClaudeBackend.answer`](../scripts/chat/chat_backends.py) |
| `http` | an outbound HTTP request (Telegram, logo CDN) | [`telegram_api`](../scripts/chat/telegram_api.py), [`logos`](../scripts/market/logos.py) |

Each call is appended as one JSON line to `data/usage_events.log`, tagged with
the **feature** that made it — the `sc-agent` subcommand running at the time
(`status`, `why`, `report`, `monitor`, `earnings`, `chat`, `bot`). That tag is what lets the
rollup break usage down per feature as well as in total.

> **Alerts** are pushed during a `monitor` run, so their Telegram sends count
> under the `monitor` feature (the event `name` is `sendMessage`). The bot's own
> replies and polls count under `bot` (`sendMessage` / `getUpdates`).

Recording only happens inside a real `sc-agent` invocation, and only when
`[usage] track = true`. It is best-effort: a logging failure never interrupts a
broker read, an alert, or a bot reply.

---

## See the rollup

```bash
./sc-agent stats
```

```
  2026-08-04
    total     cli 42  api 7  http 15    9,600↓ 2,540↑ tok   $0.0000
    bot       api 7  http 12            9,600↓ 2,540↑ tok
    monitor   cli 18  http 3
    status    cli 24

  wrote /…/data/usage_stats.json
```

The top `total` line is the grand total across every feature for that day; each
following line is one feature. The command also writes the same data to
`data/usage_stats.json`:

```json
{
  "generated_at": "2026-08-04T13:45:15",
  "days": {
    "2026-08-04": {
      "totals":    {"cli": 42, "api": 7, "http": 15, "tokens_in": 9600, "tokens_out": 2540, "cost_usd": 0.0},
      "by_feature": {
        "bot":     {"cli": 0, "api": 7, "http": 12, "tokens_in": 9600, "tokens_out": 2540, "cost_usd": 0.0},
        "monitor": {"cli": 18, "api": 0, "http": 3,  "tokens_in": 0, "tokens_out": 0, "cost_usd": 0.0},
        "status":  {"cli": 24, "api": 0, "http": 0,  "tokens_in": 0, "tokens_out": 0, "cost_usd": 0.0}
      }
    }
  }
}
```

Or query the raw event log directly with `jq`:

```bash
jq -s 'map(select(.kind=="cli")) | length' data/usage_events.log   # total sc reads
jq -s 'map(.tokens_out // 0) | add'         data/usage_events.log   # total output tokens
```

---

## Relationship to the bot audit log

Two different records, on purpose:

- **`data/usage_events.log`** — one terse line per *call*, across the whole
  agent, for counting. No question or answer text.
- **`data/bot_audit.log`** — the bot's full question/answer trail (see
  [Telegram bot → Audit log](bot.md#audit-log)). Richer, bot-only.

The bot's Claude token counts appear in both: as an `api` event here, and inside
the matching audit record's `usage` block there.

---

## Turn it off

```toml
[usage]
track = false
```

Nothing is recorded, and `./sc-agent stats` simply reports no usage. On a Claude
**subscription** login `cost_usd` is typically `0` (runs are covered by your plan,
not billed per token) — the token counts are the meaningful figure. For
account-wide usage across all your Claude Code sessions, use `/usage` in an
interactive `claude` session.
