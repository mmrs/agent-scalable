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
keychain credential.

---

## Where data is stored

| What | Where | Leaves the machine? |
|---|---|---|
| Broker session / credentials | macOS Keychain or Linux keyring — managed entirely by `sc` | No |
| Holdings snapshot | `data/holdings_*.json` (git-ignored) | No |
| Lot ledger | `data/lots.json` (git-ignored) | No |
| Cooldown / alert state | `data/emitted_*.json` (git-ignored) | No |
| Logo cache | `data/logos/` (git-ignored) | No — fetched once from a CDN, then cached locally |
| Generated HTML reports | `output/` (git-ignored) | No |
| Bot audit log | `data/bot_audit.log` (git-ignored) | No — local only, includes full Q&A |
| Usage event log | `data/usage_events.log` (git-ignored) | No |
| `config/secrets.toml` | Project root (git-ignored) | No |

Nothing in `data/` or `output/` is committed to git. The `.gitignore` enforces
this; `config/secrets.toml` is also excluded.

---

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

### 2. Telegram bot replies → Telegram's servers

When the bot answers a question, the reply travels the same path:
your machine → `api.telegram.org` → your Telegram client.

With `chat.redact = true` (the default) the reply is redacted the same way as
alerts — percentages, names, actions, market prices only. Set
`chat.redact = false` to include full figures if you trust your Telegram chat's
privacy.

### 3. Bot questions → Claude API (Anthropic)

When the Telegram bot is enabled and uses the `claude` backend, each question
is answered by running `claude -p` headlessly. This makes a network call to
Anthropic's API. The prompt sent to Anthropic includes:

- Your question text (as you typed it in Telegram)
- The output of `./sc-agent` commands (holdings, signals, lot detail) that
  Claude runs to answer it — i.e. **full portfolio data**

Anthropic's [usage policy](https://www.anthropic.com/legal/usage-policy) and
[privacy policy](https://www.anthropic.com/legal/privacy) govern how that data
is handled. If full portfolio data transiting Anthropic is a concern, set
`chat.redact = true` — the system prompt then instructs Claude to keep replies
redacted — but note that the *input* to Claude (the `./sc-agent` tool calls)
still contains real figures regardless of that flag.

### 4. Logo fetches → a third-party CDN

`scripts/market/logos.py` fetches company logo images from a public CDN (Clearbit /
similar). Only the ticker symbol is sent in the URL. Logos are cached locally
after the first fetch and not re-fetched until the cache is cleared.

### 5. `sc` reads → Scalable Capital's servers

Every broker read (`sc broker holdings`, `sc broker transactions`, etc.) makes
a network call to Scalable Capital's API, authenticated via your local session.
This is the intended use of the `sc` CLI and is governed by Scalable Capital's
own terms of service and privacy policy.

---

## What never leaves your machine

- Your broker credentials (held in the OS keychain by `sc`)
- Position sizes, cost basis, and P/L amounts — unless the Telegram bot is
  enabled and `chat.redact = false`
- The bot audit log (`data/bot_audit.log`) — stored locally only, never uploaded
- Usage stats (`data/usage_events.log`, `data/usage_stats.json`) — local only
- Generated HTML reports (`output/`) — local only

---

## Redaction boundary in code

The redaction is enforced in `scripts/chat/alerts.py` by two separate rendering
methods on the `Alert` class:

- `local_text()` — full detail; used only for macOS banners, which never leave
  the machine
- `telegram_text()` — redacted; used for every outbound Telegram message

The bot's redaction instruction lives in `scripts/chat/chat_backends.py` as part of
the system prompt passed to `claude -p`.
