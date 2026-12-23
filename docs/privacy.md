# Privacy — where data lives and how it travels

This page maps every piece of data the agent handles to where it is stored and
what leaves your machine, if anything.

---

## What the agent knows about you

The agent reads three things from your broker account:

- **Holdings** — instrument name, ISIN, ticker, quantity, current price, average
  cost, and total value
- **Transactions** — historical trades used to build the FIFO lot ledger
- **Watchlist** — instruments you are tracking but do not yet hold

All of this comes from the `sc` CLI on your local machine. The agent never
connects to Scalable Capital's API directly; `sc` manages the session and the
credential file behind it.

---

## Where data is stored

| What | Where | Leaves the machine? |
|---|---|---|
| Broker session / credentials | `~/.config/scalable-cli/session.json`, mode 0600 — managed entirely by `sc` | No |
| Alert state — per-ISIN readings | MongoDB | **Yes**, when the database is hosted — see below |
| Cycle clock | MongoDB | **Yes**, same |
| Usage tallies | MongoDB | **Yes**, same |
| Telegram queue position | MongoDB | **Yes**, same — a single integer |
| Portfolio snapshot — the latest holdings, watchlist, total and cash | MongoDB (`portfolio_snapshot`) | **Yes**, when the database is hosted — one document, replaced at each read |
| Session mode and ingest times — the mode, when each dataset was last read, why one failed | MongoDB (`session_state`, `ingest_state`) | **Yes**, same |
| Market and portfolio briefs — what the model found, and the model that found it; failed runs with their reason | MongoDB (`research`) | **Yes**, when the database is hosted — kept 365 days, then deleted by TTL |
| Alert journal — full readings | MongoDB (`alert_journal`) | **Yes**, when the database is hosted — kept 365 days, then deleted by TTL |
| Chat's database access | the chat child's environment, per answer | **Yes** — a read-only Atlas user of chat's own (`MONGO_CHAT_URI`); the agent's writer is withheld from every chat child |
| Chat transcript — full Q&A, and each scheduled brief's model run | MongoDB (`chat_audit`) | **Yes**, when the database is hosted — kept 90 days, then deleted by TTL |
| Trade history — settled transactions, with prices and amounts | MongoDB (`broker_transactions`) | **Yes**, when the database is hosted — no TTL; the ledger needs the full history |
| Income history — distributions, interest, tax bookings | MongoDB (`broker_transactions`) | **Yes**, when the database is hosted — no TTL; it is the record |
| Account value history — the broker's total and cash per day, as the monitor read it, an archived report once printed it, or a rebuild from trades and stored closes | MongoDB (`account_value_history`; the earlier `lifetime_pnl` was dropped by M038) | **Yes**, when the database is hosted — no TTL; a day the monitor did not keep can only come from an archived report or a rebuild |
| Price history — the observed daily bar per instrument | MongoDB (`price_history`) | **Yes**, when the database is hosted — no TTL; an unobserved day cannot be re-fetched |
| Minute and hourly prices — every followed instrument's price at each monitor cycle, and the last of each hour | MongoDB (`price_ticks`, `price_hours`) | **Yes**, when the database is hosted — kept 10 and 40 days, then deleted by TTL |
| Reminders — your own note, verbatim | MongoDB (`reminders`) | **Yes**, when the database is hosted — no TTL; it is deleted when you stop it |
| Instrument table — mutes, per-name lines, market-data symbols | MongoDB (`instruments`) | **Yes**, when the database is hosted — settings, not readings |
| Settings — every unprotected tunable, and each change's old and new value | MongoDB (`settings`, `settings_audit`) | **Yes**, when the database is hosted — no TTL; secrets and protected keys are never stored there |
| Console sign-ins — the address, a device name from the browser, start and last use, a hashed token | MongoDB (`console_sign_ins`) | **Yes**, when the database is hosted — deleted at the sign-in's end by TTL |
| Console activity — sign-ins and sign-outs by device name, a replayed token, codes running out, instrument overrides with the sentence that asked for them, reminders set or stopped with their text, production starts and stops; never the address or a code | MongoDB (`activity_events`) | **Yes**, when the database is hosted — no TTL |
| Browser subscriptions — each browser's push address, its message keys, a device name from the browser, when it subscribed and was last reached | MongoDB (`push_subscriptions`) | **Yes**, when the database is hosted — removed when you remove the browser or its push service reports it gone |
| Job runs — each scheduled job's start, length and outcome, with the warnings and errors it logged (their messages, which can name an instrument or a broker error) | MongoDB (`job_runs`) | **Yes**, when the database is hosted — deleted after `agent.jobs.keep-runs-for` by TTL |
| Console codes — sign-in and settings codes, as salted hashes only | MongoDB (`console_login_codes`, `console_setting_changes`) | **Yes**, when the database is hosted — deleted after five minutes by TTL, or once used |
| Logo cache | `output/logos/` (git-ignored) | Images stay local; the **ISIN** goes out once per instrument to fetch them — see §4 |
| Credentials | `secret/{dev,prod}.yaml` (git-ignored) | No |

Nothing in `output/` or `secret/` is committed. `.gitignore` enforces it, and a
build-failing test keeps credential shapes out of every tracked configuration file.

### Why most of those rows leave the machine

Every `MongoDB` row above goes to a hosted database, deliberately and with the owner's agreement, for
two reasons. The everyday one is that this state must **survive a restart**: the
server is redeployed, and alert state that lived in the process would mean every
open position announcing itself again on the next boot — a burst of alerts caused by
a deployment rather than by the market. The occasional one is machine portability:
the agent is meant to move between machines — a Mac and a Linux box — without
losing what it already said.

| What | Where it goes | Why it has to |
|---|---|---|
| Alert state — per-ISIN readings | MongoDB Atlas | The record of what has already been announced. Lose it and every open position alerts again from a fresh baseline. |
| Cycle clock | MongoDB Atlas | What "monitoring is current" is measured against. |
| Usage tallies | MongoDB Atlas | Counts of outbound calls per day. |
| Telegram queue position | MongoDB Atlas | A single integer: how far the bot has read. Losing it replays a day of questions. |
| Alert journal — full readings | MongoDB Atlas | What explains an alert months later. Kept 365 days, then deleted by TTL. |
| Chat transcript — full Q&A | MongoDB Atlas | The record of what was asked and answered. Kept 90 days, then deleted by TTL. |
| Trade history — settled transactions | MongoDB Atlas | What the FIFO ledger pairs a sale against. Kept indefinitely: a purchase from four years ago still names a realized gain today. |
| Income history | MongoDB Atlas | Distributions, interest and the tax withheld against them. Kept indefinitely, for the same reason. |
| Price history | MongoDB Atlas | The observed daily bar behind every window figure. Kept indefinitely — nothing can re-fetch a day the agent did not watch. |
| Reminders, instrument table | MongoDB Atlas | What you asked to be told, and the per-name settings the engine applies. Yours to delete. |

**What that means in plain terms.** Atlas holds **the current holdings, per-instrument
profit-and-loss readings keyed by ISIN, the settled trade history behind them, the income paid on
them and the observed daily prices** — everything about what is held, what it cost, and how it has
moved. It is a managed database with authentication and TLS, reached over a credentialed connection
string, and the agent is the only client. That is a real change from "nothing leaves the machine",
and it is the price of the portability.

**What deliberately does not move**, though it easily could have:

- **The broker credential.** It stays in `sc`'s own config directory at mode 0600, managed
  by `sc`. One class opens that file — `SessionFileModeService`, for the single word naming
  the session's scope — and takes nothing else out of it: the tokens beside it are never
  returned, logged or reported, and a test pins it as the only reader in the codebase.

The chat transcript is **not** on that list. The full text of every question and
answer lives in the hosted `chat_audit` collection, expiring after 90 days — the
fullest text the agent stores, and worth stating out loud because it is the
easiest row to assume stayed local.

**This supersedes the project's earlier local-only commitment**, which was right for a
single machine and wrong for two. The trade was made with the consequence above
understood, not overlooked.

## What leaves your machine

### 1. Telegram alerts → Telegram's servers

When an alert fires and Telegram is enabled, one message is sent to
`api.telegram.org` over HTTPS. The message text is **redacted before it is
sent** — the formatter deliberately omits position value, cost basis, and share
counts because Telegram is a third-party relay and messages transit their
servers unencrypted at rest.

**What is sent:** instrument name (shortened), action (`SELL` / `BUY`), current
market price, P/L percentage, and the configured threshold.

**What is never sent:** euro position value, cost basis, number of shares, or
any figure that reveals the size of your position.

**One pushed message does carry a euro amount:** the P/L notice after the close, which says what the
day's sales realized. `agent.pnl-notice.amounts: false` leaves the figures out of it.

### 1a. Browser notifications → the browser's push service

When an alert fires and a browser has turned notifications on, one message goes to that
browser's push service — Google's for Chrome, Mozilla's for Firefox, Microsoft's for Edge,
Apple's for Safari — which hands it to the browser. It is **encrypted to the browser**
(RFC 8291): the service relays ciphertext it cannot read, and sees only the browser's push
address, the time and the size.

**What is sent:** the alert's title — the kind and the holding's name and ticker.

**What is never sent:** a price, a percentage, a euro amount or a share count. The text
lands on the browser's lock screen, so it carries less than Telegram does.

### 2. Telegram bot replies → Telegram's servers

When the bot answers a question, the reply travels the same path:
your machine → `api.telegram.org` → your Telegram client.

With `chat.redact: true` the reply is redacted the same way as
alerts — percentages, names, actions, market prices only. The default is
`false`, which includes full figures.

### 3. Bot questions → Claude API (Anthropic)

When the Telegram bot is enabled and uses the `claude` backend, each question
is answered by running `claude -p` headlessly. This makes a network call to
Anthropic's API. The prompt sent to Anthropic includes:

- Your question text (as you typed it in Telegram)
- The output of the agent's own tools (holdings, verdicts, lot detail) that
  Claude runs to answer it — i.e. **full portfolio data**

Anthropic's [usage policy](https://www.anthropic.com/legal/usage-policy) and
[privacy policy](https://www.anthropic.com/legal/privacy) govern how that data
is handled. If full portfolio data transiting Anthropic is a concern, set
`chat.redact = true` — the system prompt then instructs Claude to keep replies
redacted — but note that the *input* to Claude (the tool results it reads)
still contains real figures regardless of that flag.

**Scheduled briefs send names, unasked.** With `agent.research` on, the portfolio brief and the
market brief (both 16:30 and 22:15 on weekdays) run a headless model without any question being
typed, on the provider `agent.research.model-provider` names: Google for `antigravity`, Anthropic
for `claude`. The prompt carries the ISIN, name and symbol of each holding, and for the market brief
of each watched name; no share count, cost or value is in it, and the run's prompt names no
portfolio tool. `agent.research.portfolio.enabled: false` and `agent.research.market.enabled: false`
stop them.

### 4. Logo fetches → a third-party CDN

`LogoCache` fetches company logo images from the CDN named in
`agent.reports.logo-url-template` — currently `https://assets.parqet.com/logos/isin/{isin}`.
The address is set in `application.yaml`; the `agent.reports.logos-enabled` switch lives in the
`settings` collection with the other report settings.

**The ISIN is what is sent**, one request per instrument the first time a page or brief lists it. An
ISIN identifies a specific security, so each request tells that CDN one thing you hold. Logos are
cached in `output/logos/` afterwards and not re-fetched until the cache is cleared, which means the
disclosure happens once per instrument rather than per report — but it does happen. Set
`agent.reports.logos-enabled: false` to stop it entirely; the pages show a letter in place of each
logo.

### 5. `sc` reads → Scalable Capital's servers

Every broker read (`sc broker holdings`, `sc broker transactions`, etc.) makes
a network call to Scalable Capital's API, authenticated via your local session.
This is the intended use of the `sc` CLI and is governed by Scalable Capital's
own terms of service and privacy policy.

### 6. Earnings dates → Finnhub

The earnings calendar asks `finnhub.io` for each held and watched name's report dates and past
quarters. **The ticker symbol is what is sent**, with your API key; no share count, cost or value.
Without a key nothing is asked.

### 7. The console → your browser, and what carries it

- **Tailscale Funnel**, where it is on, relays the console's address to this machine. The connection
  is encrypted from your browser to the machine, so the relay cannot read it.
- **Gmail**, where a sender is configured, carries the sign-in code to the one address allowed.
- **Google Fonts** serves the console's typeface. It sees your browser's address, never a page's
  contents.

---

## What never leaves your machine

- Your broker credentials (held by `sc` in `~/.config/scalable-cli/`, mode 0600)
- Server logs (`output/logs/`) — local only

Position sizes, cost basis and P/L amounts are the exception worth naming rather than
listing here: they are **not** confined to the machine. They reach the hosted database
as the snapshot, alert state and trade history (the table above), and they reach Telegram and
Anthropic only if the bot is enabled with `chat.redact = false`. What never crosses to
Telegram in an *alert* is the amount and the share count, whatever `chat.redact` says; the P/L
notice after the close is not an alert, and carries the day's amount unless told not to.

---

## Redaction boundary in code

Two texts for two audiences, and the split is the mechanism rather than a
convention. The full one is drawn on your own screen; the reduced one crosses a
third party.

Two classes, and a test that asserts the boundary in **both** directions:

- `LocalAlertTextService` — full detail, including the share count and the amount. Drawn on
  your own screen, never sent anywhere.
- `AlertTextService` — redacted. Used for every alert sent to Telegram.

Both directions matter. A later refactor that "unified" them would either leak amounts
to the relay or hide them from the person the alert is for, and both would pass every
other test in the suite.

The bot's redaction instruction lives in `StandingPrompt`, appended to the standing prompt every
backend passes to its CLI.
