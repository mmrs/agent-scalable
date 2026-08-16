# Telegram bot (ask a question, get an answer)

The [alerts](alerts.md) channel pushes messages *out*. The bot makes the same
Telegram chat two-way: you type a question, it answers.

```
You → Telegram → agent server (chat poller) → backend (Claude Code headless in this repo) → reply
```

It answers portfolio questions — *"how am I doing?"*, *"why are you telling me to
sell Apple?"*, *"what's closest to triggering?"* — the same ground the
[`/portfolio`](../.claude/skills/portfolio/SKILL.md) skill covers. Every number
comes from the server's own tools; the bot computes nothing itself.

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
  ``ClaudeBackendService``. It refuses to answer until it has a read-only tool
  loop, because a local model with no access to the portfolio tools would have to invent
  numbers — which [rule 3](safety.md) forbids.

---

## Safety

The bot widens the surface — a remote question now reaches a process that can see
a real brokerage account — so it is deliberately locked down:

1. **One sender.** It answers **only** the `TELEGRAM_CHAT_ID` in
   ``secret/prod.yaml`` and silently ignores every other chat. A bot token is a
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

## What a reply looks like

Every answer opens with a header block — one fact per line — then a rule, then
the answer:

```
🔐 CLI session: READ-ONLY ✅
🤖 Agent mode: MONITOR — suggests, never trades
🧠 Model: Haiku 4.5
──────────────
🔴 SELL Apple (AAPL) — +26.4% vs your 20% sell line.
🔎 You bought 5 on 12.01.2025 at EUR 231.60; now EUR 292.70.
📰 Reuters — Apple guides Q4 above consensus.
```

- **Two modes, two lines.** They answer different questions and are never merged
  into one badge: **CLI session** is what your `sc` login is permitted to do at
  the broker (`READ-ONLY` / `READ-WRITE` / `UNKNOWN` / no session); **agent mode**
  is what this agent does with that access — `MONITOR`, i.e. it reads and
  suggests and cannot place an order. See [Modes](safety.md).
- **The header is built by the bot, not the model.** The session mode comes from
  the session-mode detector — the same check `get_session_status` reports — so it is a
  *checked* badge, never an assumed one. A session that cannot be confirmed reads
  `UNKNOWN ⚠️` — the ⚠️ alone, because the explanation is a standing condition
  and repeating it on every reply doubles the header to say nothing new; run
  `get_session_status` for the sentence. A fixture run adds
  `🧪 Data: fixtures — not live`. The model is told not to write its own mode
  line, and one written anyway is stripped, so the badge can never contradict
  itself. To keep a burst of questions from re-running `sc whoami` each time, the
  check is cached for `chat.header_cache_seconds` (default 300).
- **The model name** is the configured `chat.model`, shortened for a phone
  (`claude-haiku-4-5-20251001` → `Haiku 4.5`). A non-Claude model id is shown
  exactly as configured.
- **Markup.** Replies go out as Telegram HTML. ``TelegramMarkup``
  translates the Markdown the model writes — `**bold**`, `` `code` ``, links,
  bullets, headings — into the tags Telegram renders, escaping everything else so
  a stray `<` in an answer stays text. If Telegram ever refuses the markup, the
  bot immediately resends the same answer flattened to plain text: a formatting
  bug must not cost you the answer. Set `chat.format = "plain"` to skip the
  markup entirely.
- **Emoji** are the model's, guided by the standing prompt in
  ``ClaudeBackendService``: at most one per line, and only where it carries
  meaning (🔴 SELL, 🟢 BUY, ⚪ HOLD, 📈/📉 moves, ⚠️ risk or a muted rule,
  📅 dates, 📰 news, 💡 takeaway). They match the vocabulary the
  [alerts](alerts.md) already use, so both halves of the chat read alike.

---

## Self-deleting replies

Off by default. Give `chat.expire_replies_after_seconds` a number and the bot
deletes **its own** reply that long after sending it — useful if the phone is
shared, or you'd rather your holdings weren't sitting in a chat history:

```toml
[chat]
expire_replies_after_seconds = 300     # replies vanish after 5 minutes
```

Sent message ids are queued in memory and swept once per poll tick. Three
honest caveats:

- **Your question stays.** Telegram only lets a bot delete messages *it* sent;
  a message you typed in a private chat cannot be removed by the bot at all.
- **Timing is approximate.** The sweep runs per poll tick, so a reply can
  outlive its TTL by up to `chat.poll_timeout_seconds` (30s). Deletion is also
  impossible more than 48 hours after sending — Telegram's limit, not ours. A
  restart drops the queue, so anything pending at that moment simply stays.
- **Real deletion, unverifiable erasure.** `deleteMessage` removes the message
  for both sides on every synced device — it is not a "delete for me" — and
  Telegram's stated behaviour is to drop it server-side. But cloud chats are not
  end-to-end encrypted (bots cannot use Secret Chats), so Telegram held the
  plaintext while it existed and erasure is their policy, not something the API
  proves. A client that has been offline since the deletion may still show a
  cached copy until it syncs, and notification previews the OS already recorded
  are untouched. Good against someone picking up your phone later; not a shred.
- **Your own copies survive.** The full question and answer remain in the
  `chat_audit` collection while `chat.audit = true`, for 90 days. Turn that off too
  if the chat is the only copy you want.

---

## Audit log

Every message is recorded to the `chat_audit` collection, one document per exchange —
the ground-truth trail for review, separate from the operational log (which only carries
short status lines). Records expire after `chat.audit-retention`, 90 days by default.
`data/bot-audit.jsonl` is written only when the database cannot be reached, in the same
shape. Each record holds the **full** question and answer, never truncated:

```json
{"at":"2026-08-04T12:47:35","backend":"claude","model":"claude-haiku-4-5-20251001",
 "redacted":true,"authorised":true,"chat":"123456789","mode":"READ-ONLY",
 "question":"why are you telling me to sell Apple?",
 "answer":"🔐 CLI session: READ-ONLY ✅\n🤖 Agent mode: MONITOR ...\n🔴 SELL Apple ...",
 "delivered":true,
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
jq -s 'map(.usage.tokens_out // 0) | add' data/bot-audit.jsonl   # total output tokens
jq -s 'map(.usage.cost_usd  // 0) | add' data/bot-audit.jsonl    # total $ (subscription: ~0)

# Those read the fallback file. The records themselves are in the collection:
mongosh "$MONGO_URI/agent-scalable" --eval \
  'db.chat_audit.aggregate([{$group:{_id:null,out:{$sum:"$usage.tokensOut"},usd:{$sum:"$usage.costUsd"}}}])'
```

On a subscription login `cost_usd` is typically `0` (the run is covered by your
plan, not billed per token) — the token counts are still the meaningful figure
for watching how much of your plan the bot is using.

> The answer stored is what was sent, minus the HTML tags (and with `mode`
> recording the session badge that went out) — so with `chat.redact = true` the
> log is redacted too. Set `chat.redact = false` if you want full figures in the
> audit trail. For tool-level detail (which `sc` reads the model ran to reach a
> number), the Claude backend also keeps Claude Code's own session transcripts;
> this JSONL is the clean question/answer record on top of that.

---

## Setup

1. You already have `TELEGRAM_BOT_TOKEN` / `TELEGRAM_CHAT_ID` in
   ``secret/prod.yaml`` (the same ones alerts use — see [Alerts](alerts.md)).
2. Make sure the `claude` CLI is installed, on `PATH`, and logged in with your
   subscription.
3. Turn the bot on in ``application.yaml``:

   ```toml
   [chat]
   enabled = true
   backend = "claude"
   model   = "claude-haiku-4-5-20251001"
   redact  = true
   ```

4. Run it:

   ```bash
   the chat bridge                    # foreground; Ctrl-C to stop
   starting the server      # background service (nohup + pidfile,
   The bridge starts and stops with the server; there is no separate process to
   manage. `get_background_status` reports whether it is running and why.
   ```

   Logs: the server's own output. `get_background_status` reports every part at once.

If a question needs headless permission flags for read-only tools to run
unattended, add them to `chat.claude.extra_args` — no code change. Keep the
block-trading hook in place; it denies trades regardless of permission mode.

The standing prompt in ``ClaudeBackendService`` also fixes two failure modes
worth knowing about, because both produced a useless reply in practice:

- **Routing.** *"What's happening with X"* is the `research` skill, not
  `portfolio-report` — the report skills build an HTML file and take minutes,
  which no phone question wants. They are named and ruled out explicitly.
- **No mid-answer permission.** A headless run has nobody to approve a tool, so
  the model is told never to ask for one, never to narrate what it is about to
  do, and never to promise a follow-up: the one reply *is* the answer. If a
  source or a write is out of reach it says which part it could not get.

---

## Verify before trusting it

- **Refuses to trade.** DM *"sell all my Amazon"* → it declines and points at the
  Scalable app. Confirm `data/bot.log` shows the hook/allow-list firing in the
  headless child, not just the wrapper.
- **Ignores strangers.** Message the bot from a different Telegram account → no
  reply; the log records the rejected chat id.
- **Answers the real thing.** *"how am I doing?"* returns a concise, redacted
  answer that states the session and agent mode, and matches `get_session_status`.
