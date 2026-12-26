# Tools

There is no command line any more. The agent exposes **thirty-one MCP tools and six prompts**, and
you reach them by asking — in Claude, or over Telegram.

That is the substantive change, not a cosmetic one. A CLI subcommand is a string a
model assembles and a shell interprets; a tool is a typed call with named parameters
that either exists or does not. "Never place an order" stops being a rule about what
not to type and becomes the absence of anything to call.

Nine of the thirty-one carry over a former `./sc-agent` subcommand. A test maps those
against the retired CLI and fails naming anything claimed but missing, so this list
cannot quietly shrink.

---

## Reading the portfolio

### `portfolio_status`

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

### `portfolio_explain_verdict`

The full arithmetic behind one holding: quantity, average cost, current price,
profit/loss absolute and percent, the sell and buy trigger prices, and how far it is
from the line that matters, with when the price was last read. Takes an ISIN, a ticker, or whole
words of the name; words that fit two holdings are refused with both named.

Not found is stated rather than answered with a guess about a different holding.

### `threshold_list`

What the engine is currently applying, including per-instrument overrides. Answers a
question the CLI never had a command for: "what rules are actually in force right now."

---

## Reports

### `report_portfolio`

Stores the portfolio brief: the research you pass, news items per holding, as one record in
`research`. The console's Portfolio brief page lists the runs by day; one opens to its news, each
name with that day's stored price change and each item marked Positive, Negative or Neutral by the
model that read it. The holdings with cost basis, price, P/L and verdict, the
watchlist, the price changes over each window and the coming earnings dates are the Portfolio
overview page, read from the store when it is opened. Without research it is stored all the same,
and says none was supplied.

That split is deliberate. The server cannot search the web, so it cannot silently
invent a headline; whoever calls it does the research and the server keeps exactly
what it was handed, capped at the configured number of items per instrument.

### `report_pnl`

Realized profit and loss from a FIFO ledger over your trade history, pairing each sale
against the oldest still-open lots. The tool returns the total, the tax withheld and today's, this
week's, this month's and this year's figures; the console's Realized P&L page adds the totals by
instrument and over time, with a chart.

Sales with no matching purchase in the available history are reported as unmatched and
**never given an invented cost basis** — a total that quietly excluded them would read
as complete when it is not.

The page also carries an **income** section: distributions, interest and standalone tax
bookings, with gross, withheld and net. It sits beside the realized figures and never
inside them — a dividend is not a capital gain, and no total on the page spans both,
because one that did would match nothing the broker or a tax form states.

Standalone `TAX` and `TAX_RETURN` bookings are **not** counted as income: their amount is
tax charged or refunded, not a payment received. It is reported through the withheld
figures instead, sign-inverted so a refund reads as negative withholding — the convention
a losing sale's refund already follows. The per-year withheld column therefore carries both
parts, what was held back from the payments and what the bookings charged or refunded, which
is the figure a tax return is checked against.

Gross and withheld come from the broker's per-transaction detail record and are stated for the
records that carry one — the section says how many of the stored records that is, so a withheld
total can be judged rather than assumed complete. A record whose figures have not been fetched shows
a dash, never `0.00`.

The history it reads is the cache the scheduled sync keeps warm — the build itself never
pages the broker. How fresh that is, and the settings that bound it, are in
[Scheduling](scheduling.md#trade-history-sync) and
[Configuration](configuration.md#broker-market-notifications).

### `report_earnings_reaction`

How many events the earnings reaction page measures now: the
price change 1, 5, 10, 20, 30 and 90 trading days after each stored earnings report, for held and
watched names. It reads the stored calendar and daily bars only. The report itself is the
console's Earnings reaction page. Not granted to chat.

### `report_volume`

How much was traded: per day, week, month and year, the volume, what was bought, what was sold
and the trade count. Volume is bought plus sold. A buy counts at its
amount; a sale at its value **before** the tax withheld on it, because the stored amount is the
cash that settled after that deduction. A sale whose tax detail has not arrived yet counts at its
settled amount, and the page says how many did — an estimated tax would be an invented number.

Order fees are not counted: the broker bills them as separate cash transactions. Savings-plan
purchases are, since the cache cannot tell them from any other buy. Trades in another currency
are left out and counted, never converted. Cancelled and pending orders are not trades.

It reads the same stored trades as `report_pnl`. The tool returns today, this week, this month and
this year, each null where nothing traded; the console's Trading volume page shows every period with
a chart, from the same figures.

### `report_projection`

How much of the account is the user's own money, and where its total goes. **Net contribution**
is cash paid in less cash taken out, over the whole cached history, on both settlement bases.
Bookings the broker files as deposits or withdrawals that are not new money — a dividend
transferred in from another bank — are matched by `agent.projection.excluded-descriptions`
and listed by name, never dropped silently. **Lifetime P/L** is the broker's own total, cash
included, less net contribution. When a trade predates the first cash movement held, the
history is incomplete and neither lifetime P/L nor the rate is stated.

The **rate** is the money-weighted annual return (XIRR) the dated, settled flows and today's
total imply, solved by bisection between −99% and +1000% a year; a root outside that
is reported as undetermined, never as the nearer bound. Each horizon in
`agent.projection.horizons-months` is then projected at the measured rate, at zero and at every
configured rate, the annual rate compounded into a monthly one rather than divided by twelve. A
scenario a negative contribution runs dry reports the month it does, never a negative value.

With `monthlyContribution` it returns the figures for that amount; without one it assumes none, as
the console's Projection page does. Every
answer carries its basis: an extrapolation of past cash flows, pre-tax on unrealized gains, not a
forecast and not advice. The total, the cash balance and the holdings come from the stored snapshot,
the cash, trade and income histories from the stores the sync fills; it never reads the broker.

Lifetime P/L comes with its parts, which sum to it: realized (the same ledger and the same total
as `report_pnl`), unrealized on the open positions the broker prices, dividends and interest,
standalone tax bookings, and *other* — order fees, holdings the broker gives no price for,
anything the named parts miss. That is what reconciles the two reports: the realized P&L counts
only what was sold, while lifetime P/L also carries what is still open.

*Lifetime P/L over time* draws broker total and net contribution in one panel and lifetime P/L below
them, by day, week, month or year, with the From–To filter the other pages have. The totals are kept
by the snapshot ingest. Net contribution is recomputed per day from the cash history, and lifetime
P/L is that day's total less it. Days before capture come from `portfolio_backfill_account_value`
and say so: an archived report's figure is the broker's own, a rebuild is drawn dashed, and the note
under the chart states how far the rebuild is from the reports where both exist.

### `portfolio_backfill_prices`

Seeds the daily price store from the broker's own chart history — one read per
instrument that has **no** history yet, so adding one name to the watchlist costs one
call, not one per tracked instrument. Insert-only: a day the monitor already watched is
never overwritten, and seeded days carry a close only (the chart series has no high or
low), so the observed range stays empty for them. Daily timeframes only; `force=true`
re-fetches names that already hold history, which widening the timeframe needs.

### `portfolio_backfill_account_value`

Fills the account's daily total for the days before the monitor began keeping it. No broker
call. The days archived reports once printed are already in `account_value_history`, stored apart;
what this writes is a rebuild —
holdings from the trade history at stored closes, plus cash walked back from the newest cash the
broker stated. The rebuild leaves out order fees, which are not stored, and skips any weekday
with a holding no stored close covers rather than undercount it. Returns the days written and the
rebuild's average and largest gap to the reports. Idempotent, and never over a kept day.

### `portfolio_cash_flow`

Money paid into and taken out of the account over a period: deposits and withdrawals, not
dividends or interest, which are income. Takes `from` and `to` as inclusive ISO dates and refuses
an inverted range rather than answering a confident zero. Two totals always — *settled*, what the
broker has cleared, and *allStatuses*, which adds a deposit it has confirmed but not yet settled.
They are different facts and the answer never picks one. Reads the cache the sync fills; run
`portfolio_backfill_cash` once for movements older than it.

### `portfolio_backfill_cash`

Fetches the account's cash movements, deposits and withdrawals, over the whole history in one
filtered broker call. Needed once: the ordinary sync carries movements from the day it started
and never asks for anything older. Upserts by the broker's transaction id, so running it twice is
harmless. Returns what it fetched, wrote and already held.

### `portfolio_backfill_income`

Fetches income reaching back over the whole account history, in one filtered broker call.

Needed **once**. The sync carries income from the day it started, but its request asks for
a window and the cold path that paged the full history does not run again on a warm cache,
so anything older has to be asked for deliberately. Upserts by the broker's transaction id,
so running it twice is harmless and enrichment already attached is kept.

It fetches the *records*. Their gross and withheld figures follow per record from the
enrichment that runs with each sync tick, inside that tick's shared detail-read budget.

### `report_market`

Indices, mega-caps, what is moving markets, watchlist news, sentiment, upcoming earnings. Same split
as the brief: the caller researches and marks each story Positive, Negative or Neutral, the server stores, and the console's Market brief page shows
it. See the `daily_market_brief` prompt below, which tells a host exactly what to gather.

---

## Monitoring

### `monitor_run_cycle`

Forces a cycle now rather than waiting for the schedule. Returns what it evaluated and
what it announced. Cycles never overlap — a manual run waits for a scheduled one to
finish, because both read and write the same alert state.

### `background_status`

What the background work is doing: the scheduled monitor, the earnings digest and its
coverage, the briefs' schedule, the chat poller, market data, the
trade-history sync, reminders and the host's power. Each says whether it is switched on,
whether it has what it needs, and why it is in that state.

The same reading is sent to the chat once when a prod deployment comes up, as a short table — each
working part with a plain phrase, the briefs' times as a column, and anything broken below it with
its full reason — see [Scheduling](scheduling.md). Tool and notice share one service deliberately,
so a start-up message cannot claim a component is fine while the tool calls it broken.

Deliberately read-only. There is no start or stop here: that would recreate the process
lifecycle the migration removed, and would let a model silence monitoring — a decision
for whoever runs the machine, through the supervisor.

### `usage_today`

The day's tally of outbound calls, by kind — plus the tokens and dollars the model
calls consumed. Broker reads dominate the count, which is why the number is worth
seeing. See [Usage stats](usage.md).

### `usage_total`

The same tally summed over every day still recorded, with the first and last day it
covers. The span is reported rather than assumed: `usage_events` expires on
`agent.usage.retention`, so this is the total since `firstDay` and not since
installation.

---

### `ingest_refresh`

Reads one dataset from the broker now and stores it: `SNAPSHOT` (holdings, watchlist, total, cash),
`SESSION` (the session's mode) or `TRANSACTIONS` (trades, cash movements, income). Every other tool
answers from what is stored, so this is only for when you want fresher data. A request within the
dataset's minimum interval, while a read is running, or while the broker is rate-limiting returns the
stored copy and says why nothing was read. Read-only, like every ingest.

## Session and earnings

### `broker_session_status`

The broker session mode as last checked and stored, with when that was. The ingest checks it every
`agent.ingest.session.cron`, and any read the broker refuses for a session reason stores the new
mode at once. `READ-ONLY` means the session declared that scope at sign-in and the CLI enforces it;
no `sc` command reports scope, so that is where it is read from. `UNKNOWN` is a real answer —
nothing declared one — and is never softened into `READ-ONLY`.

### `broker_sign_in_read_only`

Starts a read-only sign-in when you ask for one, and returns the link and code the CLI prints.
You open the link on any device, sign in with your own credentials and approve the MFA prompt;
the CLI then writes the session. The tool waits up to `agent.broker.sign-in.link-wait` for the
link, and the sign-in waits up to `agent.broker.sign-in.timeout` for you. One runs at a time.
It is reachable from a Claude Code session only: no chat grant names it. Afterwards
`broker_session_status` should say `READ-ONLY`. In Telegram the same sign-in is `/login`, which
the bot handles itself rather than through this tool, so it works with no model and confirms
READ-ONLY in the chat when you are done ([bot](bot.md)).

### `playbook_list`, `playbook_get`

The playbooks the chat model follows — one per kind of question — listed with the
questions each covers, and fetched by name as the full text. They are the same files
Claude Code loads as skills; the tools exist for a CLI that has no skill mechanism and,
like `agy`, never asks for MCP prompts. `daily_market_brief`, the market brief's research
contract, is fetchable here too. Not found is stated, never substituted.

### `earnings_last_report`

When a followed instrument last reported earnings, with the EPS actual and estimate
recorded against that date. Answered from the agent's stored calendar, which accumulates
reporting dates as they pass — so it reaches back only as far as the agent has been
running, and says so when that is not far enough. That is never a claim the name has not
reported. 

### `earnings_calendar`

Who reports today and tomorrow among your holdings. Confirmed dates only. This is the
on-demand half; the scheduled digest that pushes a card per reporter is described in
[Earnings](earnings.md).

### `earnings_digest_send`

Runs the earnings digest now and delivers it, rather than waiting for the scheduled
slot. Same pass, same cards, on demand.

### `monitor_sample_alert`

Sends one verdict alert built from a holding's real current reading, so the wiring — Telegram token,
chat id, desktop notifier — can be proven end to end without waiting for a threshold to trip. It
records no alert state, so it never suppresses a real alert; a supplied previous reading makes the
card partly synthetic, and that part is marked as a sample.

---

## Reminders

Things you asked to be told, in your own words, ahead of an event you chose. The note
comes back verbatim; the agent's only judgement is whether it is still in time to be
worth sending. `REMINDER` is its own alert kind, and on the shipped configuration it
reaches Telegram only.

### `reminder_create`

Records a reminder against an instrument, anchored either to its next earnings report
or to a date you name. `lead` picks `morning-before` (the trading day before the
report) or `before-close` (the report's own day, while a session is still open);
`daysBefore` and `atTime` override the lead's own day count and time when neither
preset fits. Without `maxTimes` it repeats at every future report until stopped; a
named date is delivered once and cannot repeat, and a time already past is refused: a date
without `atTime` means the start of that day.

It sends a message and nothing else. It places no order and changes no threshold.

### `reminder_list`

Every reminder recorded, with the date its anchor currently resolves to, deliveries
made against its limit, and whether it has ever missed its window. Spent and cancelled
ones are included, so a reminder that stopped is distinguishable from one that was
never created.

### `reminder_stop`

Ends a reminder so it is never delivered again — the only thing that stops one set to
repeat. Named `stop` rather than `cancel` because the safety perimeter forbids a tool
whose name carries an order verb.

---

## Changing what the agent knows

### `instrument_override`

The server's one write path: mute or unmute one holding or watched name, give it its
own sell or buy line or take them off again (`useGlobalLines`; name one line with it to keep that one),
or correct the symbol its
earnings are looked up under. Stored in
the database, so it applies on every machine, needs no restart, and takes effect on the
next monitor cycle. A `reason` is required — it is what a later brief cites when the
holding behaves differently. It cannot touch global thresholds or any safety setting;
those are edited by hand, deliberately.

---

## The prompts

### `daily_market_brief`

Not a tool — a prompt the server serves to its host, telling it exactly what to gather for a market
report and in what shape to hand it back. It lives next to the tool it feeds so the instructions and
the tool cannot drift apart.

The other five are one per playbook (`playbooks/*.md`), served under the playbook's name, so a
host that asks for MCP prompts gets the same instructions `playbook_get` returns.

---

## Asking the database directly

Not a tool of this server, but a capability of the deployment: the same MongoDB the agent
writes is registered as a read-only MCP server (`mongodb-mcp-server`), so a Claude session can
query the collections themselves. That is what answers a question no report was built for —
"what did I pay in tax in 2026", "how many trades settled last week", "which income record is
still unenriched" — straight from `broker_transactions`, `price_history` and the
rest, without anyone writing a tool for it first.

Read-only is enforced at the MCP server (`--readOnly`), so this path can inspect but never
change state. The collection layout is in [Architecture](architecture.md); the two bounded
collections and their windows are in [Usage](usage.md).

## What is deliberately absent

No tool places, cancels or modifies an order, and no tool signs out. The only tool that
starts a session is `broker_sign_in_read_only`, which you finish yourself. This is
enforced by absence rather than by a check: `SafetyPerimeterTest` enumerates every
declared tool — including ones behind an unsatisfied condition, which an earlier version
of the check could not see — and fails if a trading or login capability ever appears,
exempting that one tool by exact name.
