# Limitations

Some of these are things the agent was never built to do. Others are figures it
reports accurately that still do not mean what they look like.

---

## Broker dependency

**Only works with Scalable Capital via the official `sc` CLI.** The agent has no
abstraction layer for other brokers. Adapting it to another platform would require
reimplementing `ScClient` and `NormaliserService` for that broker's
API shape.

The `sc` CLI is not available on Windows natively. macOS and Linux are the
supported platforms; Windows users can run the agent under WSL (Windows
Subsystem for Linux), which is the recommended path.

A broker session **lasts seven days**, then ends, and nothing reports that end in advance. The
agent estimates it from when it first saw the sign-in, so the reminder is late by however long
the agent was down when you signed in. The end itself is not estimated: the "session ended"
notice follows the CLI removing the session. Signing in again is yours, through `/login` in the
chat, `broker_sign_in_read_only` in Claude Code, or the CLI yourself.

The session that `sc login` creates is **machine-bound**. You cannot run
the agent in a cloud environment or on a remote server against a local account —
the broker rejects authentication from unrecognised machines.

---

## Average cost is the broker's figure

The verdict is computed from the blended average cost that Scalable Capital's
`holdings` API reports. This number:

- Reflects the broker's own cost-basis calculation, which may use different
  rounding or lot-matching conventions than you expect
- Is not independently verified by this agent
- May differ from German tax cost basis (Anschaffungskosten) in specific edge
  cases involving corporate actions, rights issues, or transfers

If the broker's average cost is wrong, the verdict will be wrong. Use `portfolio_explain_verdict`
to see the exact numbers being used.

---

## Verdict model is simple thresholds

The verdicts are purely mechanical:

```
profit ≥ agent.verdict.sell-profit-pct  → SELL
loss   ≤ agent.verdict.buy-dip-pct      → BUY
otherwise                               → HOLD
```

The agent does not consider:
- Fundamental valuation (P/E, EV/EBITDA, growth rates)
- Technical indicators (RSI, moving averages, volume)
- Sector exposure or portfolio concentration
- Tax implications of selling (Vorabpauschale, Verlustverrechnungstopf)
- Macro or market conditions
- Your investment horizon or risk tolerance

A SELL verdict means the holding has risen past your configured threshold. It does
not mean you should sell.

---

## Realized P/L is not a tax statement

`report_pnl` computes FIFO realized gains from the broker's
transaction history. This figure:

- Knows nothing of stock splits or other corporate actions: only buys and sells are matched, so
  after a split the figures for that name can be wrong, with part of a sale shown as unmatched
- Is not your taxable gain under German law (Abgeltungsteuer applies different
  rules: Vorabpauschale, Teilfreistellung for funds, the loss segregation pots)
- Realized figures are settled cash — already net of tax withheld at source. Each sale's
  withholding is stored from the broker's detail record, so the report also states the
  before-withholding gross and per-name/period tax, with the coverage it rests on.
- Dividend and interest withholding IS tracked (since 08.2026), with the broker's own
  gross and withheld per record — but the composed total still ran … under the
  app's 2026 counters on the real account, in one coherent block that is most likely an
  execution-date-versus-tax-booking-date difference. Reconcile components, not one total
- May differ from the annual tax statement (`Jahreskontoauszug`) your broker provides

Use the pnl report to understand your trading activity; use your broker's official
tax documents for any tax filing.

---

## The price history is observed, not the exchange's

Since the price-history change the agent **does** keep a daily price bar — open, high, low
and close — for every held and watched instrument, in the `price_history` collection. It
costs no broker call: the monitor's holdings and watchlist reads already carry every price,
and the bar is folded from those.

What that means, precisely:

- The **close** is the last price observed inside that day's market session, not the
  exchange's official print. Market hours end at 23:00 Berlin, after the US close, so it is
  a genuine post-close price — but it is the agent's observation of one.
- The **high and low are sampled** at the monitor's cadence. A move that both begins and
  ends between two cycles leaves no trace. These are never the exchange's true daily range,
  and the brief labels them observed.
- **The 24h, 1W and 1M charts** draw the price at each cycle, kept ten days in `price_ticks`; a week is
  thinned to one price every five minutes, and a month to one an hour, kept forty days in `price_hours`. Until a week or a month is
  covered, its chart draws the daily closes; 24h draws from the first price kept.
- **Backfill is shallow.** `portfolio_backfill_prices` seeds closes from the broker's chart
  history (daily granularity reaches six months back at most, close only — no range), and
  observation fills forward from there. One-year change therefore takes months to become
  available — and **2026
  year-to-date is never available**, because it needs a 31.12.2025 close that no amount of
  running forward can produce. Every unavailable window states its reason rather than
  rendering blank.
- A day-over-day gap large enough to look like a corporate action **suppresses** every
  window spanning it, with the reason named. That is deliberate: prices either side of a
  split are on different scales, and a withheld figure beats a confident wrong one.
- A retained figure from before this change: a running high/low per instrument since
  tracking began, in `extreme_state`, used only for the 🔺/🔻 marker on alerts.

The store is not pruned. It grows by roughly 22,000 rows a year on this account — about
5 MB — and nothing ages it out. The rows are irreplaceable: nothing can re-fetch a day the
agent did not observe, so any retention added later must exceed the longest window the
report offers.

---

## The account value before capture is partly rebuilt

The projection's *Lifetime P/L over time* has the broker's own total only from the day the monitor
began keeping it, and for the days an archived Portfolio Brief or Projection printed one, read from
it while report files existed. Everything else is rebuilt — holdings from the trade history at
stored closes, cash walked back from the broker's own — and is drawn dashed. Three limits follow:

- **Order fees are not in the rebuild**, because they are not stored. Against the reports it
  was off by about … on average and … at most when first run, on 25.11.2026.
- **It starts where every holding has a stored close**: 23.02.2026 on this account. Earlier
  days are left empty rather than priced with a holding missing.

---

## Market hours are time-based

The monitor skips cycles outside `agent.market-hours`. This is a simple clock check in
the Berlin timezone. It does not:

- Know about public holidays (the agent still runs on German public holidays if they
  fall on a weekday)
- Detect early market closes or halts
- Distinguish pre-market from regular session

---

## Stored data has an age

Pages, chat and briefs show what was last stored, never a fresh broker read. During market hours the
holdings are at most one `agent.ingest.snapshot.cron` gap old and trades one
`agent.ingest.transactions.cron` gap; outside them the last snapshot stands until the next session.
Each page states when its data was read. A broker that refuses for rate pauses every read for
`agent.monitor.rate-limit-cool-off`, and the age grows meanwhile.

---

## Alerts are best-effort

- **macOS banners** can be suppressed by Do Not Disturb, notification settings, or
  Focus mode. The agent has no way to confirm delivery.
- **Telegram** delivery depends on Telegram's infrastructure. The agent logs an error
  if the API call fails, but cannot retry delivery once it has moved on.
- **Deduplication is not best-effort.** Repeat alerts are suppressed by `alert_state` in
  MongoDB, which survives a restart — `AlertStateSurvivesRestartTest` holds that line, and
  the collection deliberately carries no TTL because expiring it would re-fire alerts you
  have already seen. A state that is genuinely empty re-seeds silently rather than
  re-announcing every open position.

---

## No multi-currency support

All monetary values are reported in the single `agent.currency` configured in
the `settings` collection. Holdings denominated in a different currency are shown in
whatever currency the broker returns — no conversion is performed.

---

## Windows: the JVM runs, the broker CLI is the constraint

The scheduling objection is gone — the monitor is a `@Scheduled` task inside the JVM, so
there is no `cron` or POSIX process model to depend on. The repository ships a
systemd unit for Linux; Windows would need its own.

What remains is the `sc` CLI itself, which has no native Windows build. So the agent runs
under **WSL** on Windows, and that is a broker constraint rather than an agent one. Native
Windows is untested.

## The session badge reports a declaration, not a broker grant

`sc` reports the *scope* of a session in no command's output. The badge instead reads the scope
the session recorded at sign-in, so `READ-ONLY` means the CLI was told to refuse writes and does
— the token behind it is unchanged. Where nothing declares a scope, the badge reads
`UNKNOWN` rather than guessing, because a badge claiming a guarantee nobody verified
is worse than no badge.

This is a limitation of what can be *known*, not of what is enforced: orders are blocked by
the command allow-list regardless of what the badge says.

## Day change is usually unavailable

The brief has a day-change row and it usually reads as a dash. The broker stopped supplying
a previous close on this account after 31 July 2026 — of 818 recorded snapshots, the 28
carrying a value all fall on two days in July.

The field is carried through the whole pipeline so the figure appears if it returns. Until
then the row is honest about knowing nothing, which is why it shows a dash rather than 0.00%.

## The chat brain is a subprocess

Telegram answers come from a CLI the bridge runs headless. With the default `claude` backend
that is `claude -p` inside this repository, so the project's skills, rules and hooks apply.
Either way chat depends on that CLI being installed, on PATH, and signed in — and an answer
takes as long as a model takes.

It also means Telegram's one-poller-per-token rule applies: if two machines hold the same
bot token, the second gets a 409 and answers nothing while appearing healthy.
