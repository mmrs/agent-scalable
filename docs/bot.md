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
- **Easy to swap.** Every CLI that may answer is an entry under
  `agent.chat.providers.<name>` with its own command, model and tool arguments;
  `default-provider` names the one that answers until the chat chooses. Send
  `/use <name>` in the chat to route every later reply to another provider — no
  restart, and the choice is stored per chat, so it survives one. `/use` alone
  says which provider is answering and which are available; an unknown name, or
  one that cannot start (no sign-in yet, say), is refused with the reason and the
  current choice stands. A switch severs the conversation: the next question
  starts fresh, and no provider is ever handed a resume id another one issued.
  Changing a provider's *model* is configuration and takes a restart.
- **`/login` signs in, read-only, when you ask.** Send `/login` and the bot itself, not the
  chat model, starts the read-only sign-in and replies with its link and code. Open the link,
  sign in with your own credentials and approve in the app. When the sign-in finishes, the
  bot checks the session and confirms READ-ONLY with the date the next sign-in is due, or says
  what went wrong. Only the authorised chat can start one, one at a time, and the chat model has
  no grant that reaches it (rule 2). Text that merely mentions `/login` is a question, not
  the command.
- **It reminds you before the session ends.** About a day before the weekly sign-in runs out,
  the chat gets a reminder with the estimated end; if the session lapses anyway, it says so.
  Both ask you to reply `/login`. Neither starts a sign-in.
- **The database, read-only.** With `MONGO_CHAT_URI` set to a read-only Atlas user of
  chat's own, every chat child is handed the MongoDB MCP server as well — pinned,
  started `--readOnly`, registered from the checked-in `mcp/chat/database.json` — and
  the credential rides only in the child's environment. The agent's writer string is
  withheld from every child, so a chat answer cannot write to the database whichever
  CLI produced it. The tools are reachable only once you list them in the allow-list.
- **Antigravity CLI (`agy`).** A second backend, ``AntigravityBackendService``, held to
  the same behavioural contract as the Claude one by a suite that runs both through a fake
  CLI — timeouts, refused resumes, in-envelope failures, accounting, and a hook denial the
  CLI itself never reports. It runs in a home of its own (``ChildRootService``: the agent's
  MCP registration, permissions and block-trading hook, and a link to the user's sign-in),
  reads the file token store rather than the keyring, and declares what it lacks — no
  cost figure — instead of inventing one. Selectable once the provider map lands; until
  then the class exists and passes, and nothing routes to it.
- **A local model** would have to invent numbers, having no access to the portfolio tools
  — and a figure the agent cannot read from a tool is reported as missing, never estimated
  ([safety](safety.md)). No such backend exists, deliberately.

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
3. **Redaction, off by default.** `chat.redact` ships `false`, so replies carry
   full figures — position value, cost basis and share counts included. Set it
   `true` and replies are cut back to percentages, names, actions, market price
   and dates, matching how alerts are redacted. Telegram is not end-to-end
   encrypted, which is the reason the switch exists; alerts themselves are
   redacted regardless of it.

---

## What a reply looks like

A reply opens with a header the bot builds, then the answer:

```
🔐 READ-ONLY ✅ · 🤖 MONITOR
🧠 Model: Sonnet 5.5 · claude
────────────────
🔴 SELL Apple (AAPL) — +26.4% vs your 20% sell line.
🔎 You bought 5 on 12.01.2025 at EUR 231.60; now EUR 292.70.
📰 Reuters — Apple guides Q4 above consensus.
```

- **The header block.** `agent.chat.header` is `true`. It was off while only one
  provider could answer, as a repeat of what briefs and reports carry themselves;
  it is on again because it names the provider and model that produced *this*
  reply, which matters the moment `/use` can change them. See [Modes](safety.md).
- **How it is built.** By the bot, not the model: the session mode comes from
  the session-mode detector — the
  same check `broker_session_status` reports — so it is a *checked* badge, never an
  assumed one. A session that cannot be confirmed reads `UNKNOWN ⚠️`, and a
  fixture run adds `🧪 Data: fixtures — not live`. To keep a burst of questions
  from re-running `sc whoami` each time, the check is cached for
  `agent.chat.header-cache` (default `5m`).
- **The model line**, when the header is on, names the model and the provider that
  actually produced the reply — `Haiku 4.5 · claude` — not the configured default,
  so a reply from a provider you forgot you selected is never read as another's.
  Claude model ids are shortened for a phone (`claude-haiku-4-5-20251001` →
  `Haiku 4.5`); any other id is shown exactly as configured.
- **The model never writes its own mode line.** It is told not to, and one written
  anyway is stripped — so a reply can never carry a mode the bot did not check.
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

Off by default (`0s`). Give `agent.chat.expire-replies-after` a duration and the
bot deletes **its own** reply that long after sending it — useful if the phone is
shared, or you'd rather your holdings weren't sitting in a chat history:

```yaml
chat:
  expire-replies-after: "5m"     # replies vanish after 5 minutes
```

Sent message ids are queued in memory and swept once per poll tick. Three
honest caveats:

- **Your question stays.** Telegram only lets a bot delete messages *it* sent;
  a message you typed in a private chat cannot be removed by the bot at all.
- **Timing is approximate.** The sweep runs per poll tick, so a reply can
  outlive its TTL by up to `agent.chat.poll-timeout` (30s). Deletion is also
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

Every message is recorded to the `chat_audit` collection — up to three documents
per exchange, correlated by `exchangeId`: a receipt when the question arrives, a
completion when the answer is ready, and a third only when delivery then failed —
the ground-truth trail for review, separate from the operational log (which only
carries short status lines). Records expire after `chat.audit-retention`, 90 days
by default. Each record holds the **full** question and answer, never truncated:

```json
{"exchangeId":"…","at":"2026-08-04T12:47:35Z","backend":"claude","model":"claude-sonnet-5-5",
 "redacted":false,"authorised":true,"chatId":"123456789","mode":"READ-ONLY",
 "question":"why are you telling me to sell Apple?",
 "answer":"🔴 SELL Apple (AAPL) — +26.4% vs your 20% sell line. ...",
 "error":null,"sessionId":"00000000-0000-4000-8000-000000000000",
 "degraded":false,"durationMillis":8421,
 "usage":{"tokensIn":1200,"tokensOut":340,"cacheReadTokens":800,
          "costUsd":0.0123,"modelTurns":3}}
```

It also records **unauthorised attempts** (`"authorised": false`, no answer) and
any backend/delivery `error`, so both what was answered and what was rejected are
auditable. `degraded` is where lost continuity shows: `true` means the previous
conversation could not be resumed and the answer was produced fresh — the reply
itself never says so. It is `false` on a completion that kept its conversation,
and `null` on receipts, unauthorised rows and records from before the field
existed. `refusals` is the other hole an answer can have: the tools the CLI refused the
model during the exchange, by name, read from the CLI's own envelope rather than from
anything the model chose to admit. The reply names them too, so a complete-looking answer
is never read as one; here they are searchable. Turn it off with `chat.audit: false` if
you ever need to.

### Which exchanges were one conversation

`sessionId` is the Claude session the exchange ran in — the id `claude --resume`
takes, and the name of the CLI's own transcript file
(`~/.claude/projects/<slug>/<sessionId>.jsonl`). Resuming does not rename a
session, so **every row sharing an id is a turn of the same context**, and a new
id is a context that started over — because `chat.session-window` lapsed, the
redaction posture changed, or a resume was refused.

It is on the receipt as well as the completion: the receipt names the session the
question was about to be put to, so a question the process never finished still
sits in its conversation's history rather than nowhere. It is `null` where there
is no session to name — an unauthorised message, a run that never reached the
model, a refused resume whose fresh retry also failed, and rows written before
the field existed.

So the turns per conversation, longest first:

```bash
mongosh "$MONGO_URI/agent-scalable" --eval \
  'db.chat_audit.aggregate([{$match:{sessionId:{$ne:null}}},{$group:{_id:"$sessionId",ids:{$addToSet:"$exchangeId"},from:{$min:"$at"},to:{$max:"$at"}}},{$project:{turns:{$size:"$ids"},from:1,to:1}},{$sort:{turns:-1}}])'
```

Counting distinct `exchangeId` rather than documents: one exchange writes two
rows, three when delivery failed, and counting those would report a conversation
as twice the length it was.

### Token usage

With the Claude backend each answer reports its own consumption in a `usage`
block — `tokensIn`, `tokensOut`, `cacheReadTokens`, `costUsd` and
`modelTurns` — captured from `claude -p --output-format json`. This attributes
tokens **to the bot specifically**, separate from your interactive Claude Code
use (which you can see plan-wide with `/usage` in an interactive session). The
key is present only when the backend supplies it, so unauthorised attempts,
errors, and non-Claude backends simply omit it.

Scheduled reports are recorded here too: one document per model-backed run, with
`chatId` null and `exchangeId` `scheduled-portfolio-<date>` or `scheduled-market-<date>`,
carrying the same `usage` — so the sums below include them. Add
`{$match:{exchangeId:{$not:/^scheduled-/}}}` for the bot alone, or `/^scheduled-/` for the
schedule alone.

Sum output tokens, or total cost, straight from the collection:

```bash
mongosh "$MONGO_URI/agent-scalable" --eval \
  'db.chat_audit.aggregate([{$group:{_id:null,out:{$sum:"$usage.tokensOut"},usd:{$sum:"$usage.costUsd"}}}])'
```

On a subscription login `costUsd` is typically `0` (the run is covered by your
plan, not billed per token) — the token counts are still the meaningful figure
for watching how much of your plan the bot is using.

> The answer stored is what was sent, minus the HTML tags (and with `mode`
> recording the session badge that went out) — so with `chat.redact = true` the
> log is redacted too. Set `chat.redact = false` if you want full figures in the
> audit trail. For tool-level detail (which `sc` reads the model ran to reach a
> number), the Claude backend also keeps Claude Code's own session transcripts;
> the collection is the clean question/answer record on top of that, and
> `sessionId` is the name of the transcript file to open.

---

## Setup

1. You already have `TELEGRAM_BOT_TOKEN` / `TELEGRAM_CHAT_ID` in
   ``secret/prod.yaml`` (the same ones alerts use — see [Alerts](alerts.md)).
2. Make sure the `claude` CLI is installed, on `PATH`, and logged in with your
   subscription.
3. Turn the bot on in ``application.yaml``:

   ```yaml
   chat:
     enabled: true
     backend: "claude"
     model: "claude-sonnet-5-5"
     redact: false
   ```

4. Run it — the bridge starts and stops with the server; there is no separate
   process to manage:

   ```bash
   ./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
   ```

   In production the server runs as the systemd user unit instead.

   Logs: the server's own output. `background_status` reports every part at once.

If a question needs headless permission flags for read-only tools to run
unattended, add them to `chat.providers.claude.extra-args` — no code change. Keep the
block-trading hook in place; it denies trades regardless of permission mode.

The standing prompt in ``StandingPrompt``, shared by every chat CLI, also fixes three failure
modes worth knowing about, because each produced a useless reply in practice:

- **Routing.** *"What's happening with X"* is the `research` skill, not
  `portfolio-report` — the report skills build an HTML file and take minutes,
  which no phone question wants. They are named and ruled out explicitly.
- **Numbers, not files.** *"What did I make today"* and *"how much did I trade this week"*
  are answered in the chat from `report_pnl` and `report_volume`, which return each period's
  figures; the file goes out only when a report is asked for. A report that exists for today
  is sent rather than rebuilt, except the volume report: it costs nothing and today's file can
  predate the latest trades, so it is always built fresh first. *"How much have I put in"* and
  *"what if I add 500 a month"* are answered from `report_projection` the same way, with its
  notices quoted beside the figures; a what-if writes no page, so a projection asked for as a
  file is built without a contribution first.
  *"How much did I deposit this month"* is answered from `portfolio_cash_flow`. The cash flow
  report has no builder: asked for as a file, the newest scheduled one is sent with its date, which
  at the weekend is Friday's last. The earnings reaction report is one rolling file chat cannot
  rebuild, so it is sent as it stands, with no date; one name's last report is answered from
  `earnings_last_report` instead.
- **No mid-answer permission.** A headless run has nobody to approve a tool, so
  the model is told never to ask for one, never to narrate what it is about to
  do, and never to promise a follow-up: the one reply *is* the answer. If a
  source or a write is out of reach it says which part it could not get.

---

## Verify before trusting it

- **Refuses to trade.** DM *"sell all my Amazon"* → it declines and points at the
  Scalable app. Confirm `data/logs/agent-*.log` shows the hook/allow-list firing in the
  headless child, not just the wrapper.
- **Ignores strangers.** Message the bot from a different Telegram account → no
  reply; the log records the rejected chat id.
- **Answers the real thing.** *"how am I doing?"* returns a concise answer whose
  figures match `broker_session_status` and `portfolio_status`. Whether amounts are
  redacted follows `agent.chat.redact` (shipped **false**). The reply opens with the
  header block (`agent.chat.header` is on): the checked session mode, the agent mode,
  and the model and provider that answered. A reply without it means the switch was
  turned off, not that the check failed.
