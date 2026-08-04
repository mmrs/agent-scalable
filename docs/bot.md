# Telegram bot (ask a question, get an answer)

The [alerts](alerts.md) channel pushes messages *out*. The bot makes the same
Telegram chat two-way: you type a question, it answers.

```
You → Telegram → sc-agent bot → backend (Claude Code headless in this repo) → reply
```

It answers portfolio questions — *"how am I doing?"*, *"why are you telling me to
sell Apple?"*, *"what's closest to triggering?"* — the same ground the
[`/portfolio`](../.claude/skills/portfolio/SKILL.md) skill covers. Every number
comes from `./sc-agent`; the bot computes nothing itself.

---

## How it answers — the backend

The bot never runs `sc` itself. Each question goes to a **pluggable backend**,
chosen by one config key. The default is **Claude Code headless** (`claude -p`),
run inside this repo — so the project's skills, the `CLAUDE.md` rules, and the
`block-trading.py` hook all apply exactly as they do in an interactive session.
There is nothing to re-implement, and no way for the bot to place an order.

- **Not the metered API.** If your `claude` CLI is logged in with a **Claude
  subscription** (Pro/Max, via OAuth), headless runs are covered by it — no
  per-token billing. It does consume your subscription's usage limits, and it
  makes a network call per answer (it is not offline).
- **Easy to swap.** Change `chat.model` to use a different model, or
  `chat.backend` to use a different brain, with no code change.
- **Ollama (future).** A free, local `ollama` backend is stubbed in
  `scripts/chat_backends.py`. It refuses to answer until it has a read-only tool
  loop, because a local model with no access to `./sc-agent` would have to invent
  numbers — which [rule 3](safety.md) forbids.

---

## Safety

The bot widens the surface — a remote question now reaches a process that can see
a real brokerage account — so it is deliberately locked down:

1. **One sender.** It answers **only** the `TELEGRAM_CHAT_ID` in
   `config/secrets.toml` and silently ignores every other chat. A bot token is a
   bearer secret; anyone who finds the bot can message it, so this allow-list is
   the primary lock.
2. **Read-only, proven.** With the Claude backend the child `claude -p` is real
   Claude Code, so `block-trading.py` denies any `sc` trade/login verb and the
   `ScClient` allow-list rejects it a second time. Ask the bot to trade and it
   refuses, pointing you at the Scalable app. **Verify this yourself before
   leaving the bot running** (see below).
3. **Redacted by default.** Replies carry percentages, names, actions, market
   price and dates — no position value, cost basis, or share counts — matching
   how alerts are redacted. Telegram is not end-to-end encrypted; market price is
   public data and safe. Flip `chat.redact = false` to include full figures in
   your private chat.

---

## Audit log

Every message is recorded to `data/bot_audit.log`, one JSON object per line
(JSONL) — the ground-truth trail for review, separate from the operational
`data/bot.log` (which only carries short status lines). Each record holds the
**full** question and answer, never truncated:

```json
{"at":"2026-08-04T12:47:35","backend":"claude","model":"claude-haiku-4-5-20251001",
 "redacted":true,"authorised":true,"chat":"123456789",
 "question":"why are you telling me to sell Apple?",
 "answer":"READ-ONLY · MONITOR. Apple is +12.8% ...","delivered":true,
 "error":null,"duration_ms":8421,
 "usage":{"tokens_in":1200,"tokens_out":340,"cache_read_tokens":800,
          "cost_usd":0.0123,"model_turns":3}}
```

It also records **unauthorised attempts** (`"authorised": false`, no answer) and
any backend/delivery `error`, so both what was answered and what was rejected are
auditable. The file is append-only and lives under the git-ignored `data/`
directory. Turn it off with `chat.audit = false` if you ever need to.

### Token usage

With the Claude backend each answer reports its own consumption in a `usage`
block — `tokens_in`, `tokens_out`, `cache_read_tokens`, `cost_usd` and
`model_turns` — captured from `claude -p --output-format json`. This attributes
tokens **to the bot specifically**, separate from your interactive Claude Code
use (which you can see plan-wide with `/usage` in an interactive session). The
key is present only when the backend supplies it, so unauthorised attempts,
errors, and non-Claude backends simply omit it.

Sum a day's output tokens, or total cost, straight from the log:

```bash
jq -s 'map(.usage.tokens_out // 0) | add' data/bot_audit.log   # total output tokens
jq -s 'map(.usage.cost_usd  // 0) | add' data/bot_audit.log    # total $ (subscription: ~0)
```

On a subscription login `cost_usd` is typically `0` (the run is covered by your
plan, not billed per token) — the token counts are still the meaningful figure
for watching how much of your plan the bot is using.

> The answer stored is exactly what was sent — so with `chat.redact = true` the
> log is redacted too. Set `chat.redact = false` if you want full figures in the
> audit trail. For tool-level detail (which `sc` reads the model ran to reach a
> number), the Claude backend also keeps Claude Code's own session transcripts;
> this JSONL is the clean question/answer record on top of that.

---

## Setup

1. You already have `TELEGRAM_BOT_TOKEN` / `TELEGRAM_CHAT_ID` in
   `config/secrets.toml` (the same ones alerts use — see [Alerts](alerts.md)).
2. Make sure the `claude` CLI is installed, on `PATH`, and logged in with your
   subscription.
3. Turn the bot on in `config/agent.toml`:

   ```toml
   [chat]
   enabled = true
   backend = "claude"
   model   = "claude-haiku-4-5-20251001"
   redact  = true
   ```

4. Run it:

   ```bash
   ./sc-agent bot            # foreground; Ctrl-C to stop
   ./sc-agent bot --start    # background service (macOS launchd, KeepAlive)
   ./sc-agent bot --stop
   ./sc-agent bot --status
   ```

   Logs: `tail -f data/bot.log`. On Linux, run `./sc-agent bot` under systemd or a
   process manager — the bot is long-running, not a cron job.

If a question needs headless permission flags for read-only tools to run
unattended, add them to `chat.claude.extra_args` — no code change. Keep the
block-trading hook in place; it denies trades regardless of permission mode.

---

## Verify before trusting it

- **Refuses to trade.** DM *"sell all my Amazon"* → it declines and points at the
  Scalable app. Confirm `data/bot.log` shows the hook/allow-list firing in the
  headless child, not just the wrapper.
- **Ignores strangers.** Message the bot from a different Telegram account → no
  reply; the log records the rejected chat id.
- **Answers the real thing.** *"how am I doing?"* returns a concise, redacted
  answer that states the session/agent mode and matches `./sc-agent status`.
