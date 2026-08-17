# Tools

There is no command line any more. The agent exposes **eighteen MCP tools and one
prompt**, and you reach them by asking — in Claude, or over Telegram.

That is the substantive change, not a cosmetic one. A CLI subcommand is a string a
model assembles and a shell interprets; a tool is a typed call with named parameters
that either exists or does not. "Never place an order" stops being a rule about what
not to type and becomes the absence of anything to call.

Ten of the eighteen carry over a former `./sc-agent` subcommand. A test maps those
against the retired CLI and fails naming anything claimed but missing, so this list
cannot quietly shrink.

---

## Reading the portfolio

### `get_portfolio_status`

Every holding with its verdict — SELL, BUY or HOLD — against the configured
thresholds. Also the broker session mode, the watchlist, and any position that could
not be evaluated.

Two fields deserve attention because nothing else reports them:

- **`monitoringCurrent`** — whether the monitor has actually been running. A status
  that omits this reads as reassurance when the monitor has been dead for days. It is
  computed from the stored last-cycle timestamp, so it is answerable *while* the
  monitor is down, which is exactly when it matters. Weekends do not count as an
  outage; a missed trading day does.
- **`researchSymbol`** — the symbol to look an instrument up under. The broker supplies
  no ticker for most holdings on a typical account, so this falls back through the
  configured instrument table. Search on this rather than `ticker`, or you end up
  searching "Palantir Technologies" instead of PLTR.

Muted holdings appear with `muted: true` and `actionable: false`. Suppression is
reported alongside the action so a silenced rule never reads as one that did not fire.

### `explain_verdict`

The full arithmetic behind one holding: quantity, average cost, current price,
profit/loss absolute and percent, the sell and buy trigger prices, and how far it is
from the line that matters. Takes an ISIN, a ticker, or part of the name.

Not found is stated rather than answered with a guess about a different holding.

### `get_thresholds`

What the engine is currently applying, including per-instrument overrides. Answers a
question the CLI never had a command for: "what rules are actually in force right now."

---

## Reports

### `build_portfolio_report`

The daily brief: every holding with cost basis, price, P/L and verdict; a "what to look
at" section; the watchlist ordered by the day's move; and the day-change row. Takes
optional research — news items and earnings dates per instrument — which the server
renders but never fetches.

That split is deliberate. The server cannot search the web, so it cannot silently
invent a headline; whoever calls it does the research and the server renders exactly
what it was handed, capped at the configured number of items per instrument.

### `build_pnl_report`

Realized profit and loss from a FIFO ledger over your trade history, pairing each sale
against the oldest still-open lots. By instrument with proceeds and cost, and over time —
day, week, month or year — with a running total. The per-sale table was dropped: the
groupings reach a single day, and several hundred rows were most of the file on a phone.

Sales with no matching purchase in the available history are reported as unmatched and
**never given an invented cost basis** — a total that quietly excluded them would read
as complete when it is not.

The history it reads is the cache the scheduled sync keeps warm — the build itself never
pages the broker. How fresh that is, and the settings that bound it, are in
[Scheduling](scheduling.md#trade-history-sync) and
[Configuration](configuration.md#broker-market-notifications).

### `build_market_report`

Indices, mega-caps, what is moving markets, watchlist news, sentiment, upcoming
earnings. Same split as the brief: the caller researches, the server renders. See the
`daily_market_brief` prompt below, which tells a host exactly what to gather.

### `list_reports`

Every report written so far, newest first, by type.

### `send_report`

Sends an already-built report — the newest of a kind, or a given date's — to the
configured chat as an HTML file. It only sends what is already on disk; build first.

---

## Monitoring

### `run_monitor_cycle`

Forces a cycle now rather than waiting for the schedule. Returns what it evaluated and
what it announced. Cycles never overlap — a manual run waits for a scheduled one to
finish, because both read and write the same alert state.

### `get_background_status`

What the background work is doing: the scheduled monitor, the earnings digest, report
output, the chat poller, market data. Each says whether it is switched on, whether it has
what it needs, and why it is in that state.

The same reading is sent to the chat once when a prod deployment comes up — see
[Scheduling](scheduling.md). Tool and notice share one service deliberately, so a
start-up message cannot claim a component is fine while the tool calls it broken.

Deliberately read-only. There is no start or stop here: that would recreate the process
lifecycle the migration removed, and would let a model silence monitoring — a decision
for whoever runs the machine, through the supervisor.

### `get_usage_today`

The day's tally of outbound calls, by kind — plus the tokens and dollars the model
calls consumed. Broker reads dominate the count, which is why the number is worth
seeing. See [Usage stats](usage.md).

### `get_usage_total`

The same tally summed over every day still recorded, with the first and last day it
covers. The span is reported rather than assumed: `usage_events` expires on
`agent.usage.retention`, so this is the total since `firstDay` and not since
installation.

---

## Session and earnings

### `get_session_status`

The broker session mode, checked rather than assumed. `UNKNOWN` is a real answer — it
means `sc` did not report the scope — and is never softened into `READ-ONLY`.

### `end_broker_session`

Logs out. Present because logging out only ever *reduces* access; there is deliberately
no counterpart that logs in, and no tool anywhere in the server that could.

### `get_earnings_calendar`

Who reports today and tomorrow among your holdings. Confirmed dates only. This is the
on-demand half; the scheduled digest that pushes a card per reporter is described in
[Earnings](earnings.md).

### `send_earnings_digest`

Runs the earnings digest now and delivers it, rather than waiting for the scheduled
slot. Same pass, same cards, on demand.

### `send_sample_alert`

Sends one verdict alert built from a holding's real current reading, so the wiring —
Telegram token, chat id, desktop notifier — can be proven end to end without waiting
for a threshold to trip. It records no alert state, so it never suppresses a real
alert; a supplied previous reading makes the card partly synthetic, and that part is
marked as a sample.

---

## Changing what the agent knows

### `set_instrument_override`

The server's one write path: mute or unmute one holding or watched name, give it its
own sell or buy line, or correct the symbol its earnings are looked up under. Stored in
the database, so it applies on every machine, needs no restart, and takes effect on the
next monitor cycle. A `reason` is required — it is what a later brief cites when the
holding behaves differently. It cannot touch global thresholds or any safety setting;
those are edited by hand, deliberately.

---

## The prompt

### `daily_market_brief`

Not a tool — a prompt the server serves to its host, telling it exactly what to gather
for a market report and in what shape to hand it back. It lives next to the tool it
feeds so the instructions and the renderer cannot drift apart.

---

## What is deliberately absent

No tool places, cancels or modifies an order. No tool establishes a session. This is
enforced by absence rather than by a check: `SafetyPerimeterTest` enumerates every
declared tool — including ones behind an unsatisfied condition, which an earlier version
of the check could not see — and fails if a trading or login capability ever appears.
