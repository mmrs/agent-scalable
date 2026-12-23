# Earnings digest (who reports today/tomorrow, and how it moved)

One of the server's in-process schedules, alongside the
[monitor](scheduling.md). No model, no tokens — like the monitor, it is a handful of
read-only calls and a rule, not a conversation. Three times a day it checks your
held and watched tickers for two things Scalable's own alerts don't cover:

- **Does this ticker report earnings today (or tomorrow)?**
- **How did it move on the last trading day?**

and pushes a short card per name to the same channels the monitor uses (macOS
banner, Telegram).

```
snapshot (holdings + watchlist)
    │  ticker / finance-symbol per instrument
    ▼
FinanceClient (Finnhub — free tier, token-authenticated)
    │  earnings calendar
    ▼
EarningsScheduleService → EarningsDigestService → AlertDeliveryService → desktop banner / Telegram
```

The first slot of the day (07:30 as shipped) also sends one short block ahead of the cards: each
held or watched name whose 1- or 5-day reaction window closed at the last session, holdings first,
with the change since the close before its report. The figures come from the same measurement as
the console's Earnings reaction page, which holds 10, 20, 30 and 90 days as
well. A morning with nothing closed sends no block, and later slots never repeat it.

The same first slot also cards **yesterday's reporters**: each followed name dated on the last
trading day (Friday through Sunday, on a Monday) that already has its actual EPS comes as a
"Reported yesterday" card, or "Reported on Friday" when that was the day. The stored date can be a day late until the company has reported — on
02.12.2026 Snowflake stood at the 3rd after reporting on the 2nd, so no pass carded it — and this
is what still tells you. A name whose date merely passed, with no actual, stays quiet. A name the
evening slot already carded is carded again; nothing records what was sent.

The calendar now stores when in the day each report lands (`bmo`, `dmh`, `amc` from the
provider's `hour` field, or unknown). That decides which session counts as day 1.

Once the calendar holds a report's actual EPS, the sweep asks the provider's per-symbol endpoint
(`/stock/earnings`) once for that stock's quarters and merges them into `earnings_history`. The
reaction report marks an estimate or actual as not comparable when it is more than
`eps-mismatch-ratio` times the largest actual of the earlier quarters. It never marks a fall, and
a report with fewer than `eps-check-min-quarters` earlier quarters held reads as not checked.

A date the provider moves is withdrawn by the next full sweep. A date already passed, with no
actual, is withdrawn when the sweep returns a date from today on within
`agent.earnings.calendar.moved-within`: two reports cannot fall that close, while silence alone
proves nothing, since the provider forgets past dates on its own and is only asked about the
settle-back window. No estimate is compared; a revision of the consensus would defeat it.

A passed date the calendar never gave an actual — common for ADRs and foreign listings — is filled
from the instrument's quarters when one ended within `report-lag` before it and no other reported
date already claims that quarter. The quarters are asked for once a day per symbol while such a
date is within `backfill-within`. A row still without an actual is marked
"not published · date unconfirmed" on the reaction report, and is still measured.

---

## Where each number comes from

**The price move is not fetched from Finnhub.** It's read straight from the same
broker snapshot the monitor already takes — `Holding.dayChangePercent()` /
`WatchItem.dayChangePercent()`, computed from the broker's own `price` and
`previousClose`. That's the account's own figure, already trusted everywhere else in
this project, and free (no extra HTTP call). Finnhub is used for exactly one
thing: the earnings calendar, which the broker doesn't have at all. If the broker
snapshot is missing a `previousClose` for some ticker — which on this account is
the usual case — the digest falls back to one quote lookup for it. Never invented,
never guessed: a move that stays unknown is carded as
"last-close move unavailable", which is a different claim from a move of zero.

## Symbol resolution

The finance API needs a ticker symbol, and identifies instruments differently than
Scalable does — in fact `sc broker holdings`/`watchlist` don't return a ticker
field at all, so **every** instrument the bot checks needs a symbol mapping. The
mappings live in the `instruments` MongoDB collection (seeded by migration 002
from its own inline list — a migration's data is frozen — and edited per name
through the `instrument_override` tool), and they largely
maintain themselves: when a snapshot
first sees an ISIN the table does not cover, discovery asks Finnhub's ISIN search
for the symbol — an exact identity lookup, never a name guess — and stores the
row already mapped. A startup backfill does the same once for names recorded
before the resolver existed.

An instrument the lookup cannot resolve is skipped — not guessed at. It stays
unmapped (typically private companies, GDRs, or listings Finnhub's free tier
doesn't serve), is named in the log at discovery time, and is retried on the
next start.

Finnhub's free tier only serves US-exchange-listed symbols (quote and earnings
calls 403 on a primary Frankfurt/Tokyo/Hong Kong/etc. listing) — for a non-US
company, the override has to be that company's US OTC or NYSE/Nasdaq ADR ticker
(e.g. Toyota → `TOYOF`, Alibaba → `BABA`), which is a *different specific
instrument* from the one actually held, sharing the same parent company and
earnings date but not necessarily an identical last-day price move.

---

## Setup

```yaml
agent:
  earnings:
    enabled: true            # false removes the schedule; nothing else changes
    times: ["07:30", "15:15", "22:45"]   # Berlin local — heads-up, pre-US-open, post-US-close
    days: ["MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY"]
    tomorrow-from: "23:45"   # at/after this a run checks TOMORROW. See "Horizon" below.
    cron: "0 * * * * *"      # when the schedule looks for a due slot: every minute
    move-alert-pct: 0.0      # only card a move whose |%| reaches this (0 = every reporter);
                             # when no reporter reaches it, one line says so instead
    watchlist: true          # include watchlist names, not just held ones
    include-portfolio-pnl: true   # append the holding's unrealized %; held names only
```

The times are read in the exchange's zone (`agent.market-hours.zone`), not the
machine's, so a travelling laptop does not move when the digest fires.

Requires a free `FINNHUB_API_KEY` in ``secret/prod.yaml`` — sign up at
[finnhub.io/register](https://finnhub.io/register) (no card needed).

Delivery goes through `AlertDeliveryService`, the same seam the monitor's alerts use, so
a card reaches both channels: the desktop banner and the configured Telegram chat.
The destination is checked rather than trusted — a card goes to the configured
chat or nowhere.

There is nothing to start or stop. The schedule runs in-process (see
[Scheduling](scheduling.md)); `agent.earnings.enabled: false` removes it. The same
question can also be asked on demand with `earnings_calendar`, which answers
for held instruments only and sends nothing.

## Horizon: today vs. tomorrow

Which calendar day a run evaluates is decided by the clock, not by which of the
configured `times` fired it: a run at or after `agent.earnings.tomorrow-from` evaluates
**tomorrow's** earnings calendar; a run before it evaluates **today's**. Keeping
the two independent means the boundary stays correct however the times are later
edited.

**With the shipped configuration, every run evaluates today.** The three times
(07:30, 15:15, 22:45) all fall before the 23:45 boundary — deliberately, since
they track the US session: a heads-up before Europe opens, one before the US
open, and one after the US close when most reporters have actually reported.
That last one is 22:45 rather than 22:15 (≈16:45 ET, not 16:15) so it clears the
16:30 ET slot most after-close reporters use — an earlier run cards them as ⏳
pending, since `reported` follows Finnhub's `epsActual` and nothing else. The
"tomorrow" path stays available for a time set after 23:45; nothing currently
uses it. The card's own text always says which ("Reports today" / "Reports
tomorrow"), so a run's horizon is never ambiguous.

## Weekdays only

`agent.earnings.days` (default Monday–Friday) is checked before anything else, so
a slot landing on a Saturday or Sunday never fires — companies report on trading
days. List all seven to go back to running daily.

This interacts with the horizon above: because no shipped run crosses the 23:45
boundary, weekday-only scheduling loses nothing. If you ever move a time past
23:45 to get advance notice, add `SUNDAY` to `days` — otherwise Monday's reporters
would have no night-before run to announce them.

## No dedup — every run fires independently

Unlike the monitor's interval polling, the digest's schedule *is* its trigger — it
only runs at the configured `times` on the configured `days`, so there is no
market-hours skip logic inside it. It also does **not** track same-calendar-date
repetition: each scheduled run re-checks every candidate fresh and fires again on
whatever's true right now (⏳ pending vs ✅ reported, from the provider's own
`reported` flag), with no memory of what a previous run already alerted. A
ticker reporting today can show up in more than one run's alerts — duplicates
across the day's runs are accepted, not suppressed.

## Privacy

Earnings dates and last-day price moves are public market data — there is nothing
to redact here the way SELL/BUY alerts redact euro amounts and share counts. The
boundary is satisfied by construction rather than by redaction: an `EarningsHit`
carries prices and percentages and has no share count or position value on it to
omit, which is why the card needs no redacted twin the way a verdict alert does.

---

## Verify before trusting it

- **Running the server with `agent.broker.fixtures` set** does a full offline pass against
  `tests/fixtures/finance/` — no network call, safe to run anytime.
- **A held ticker with a `finance_symbol` override and a same-day earnings
  fixture** is the fastest way to see a real card end-to-end without waiting for
  an actual earnings date.
- **Finnhub's free tier is US-exchange-only and rate-limited.** A failed or
  403'd lookup for one ticker is logged and skipped — it never crashes the pass
  or blocks the rest of the digest. Requests are paced
  (`agent.market.min-request-interval`, default 1.1s) so a full pass stays under
  the per-minute cap instead of losing tail-end tickers to silent 429s.
