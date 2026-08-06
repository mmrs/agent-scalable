# Earnings digest (who reports today/tomorrow, and how it moved)

A third bot, alongside [pnl](scheduling.md) (the P&L monitor) and
[telegram](bot.md) (the chat bot). No LLM, no tokens — like the monitor, it is a
handful of read-only calls and a verdict, not a conversation. Twice a day it
checks your held and watched tickers for two things Scalable's own alerts don't
cover:

- **Does this ticker report earnings today (or tomorrow)?**
- **How did it move on the last trading day?**

and pushes a short card per name to the same channels the monitor uses (macOS
banner, Telegram).

```
snapshot (holdings + watchlist)
    │  ticker / finance_symbol per instrument
    ▼
finance.py (Finnhub — free tier, token-authenticated)
    │  earnings calendar
    ▼
earnings.py → alerts.dispatch() → macOS / Telegram
```

---

## Where each number comes from

**The price move is not fetched from Finnhub.** It's read straight from the same
broker snapshot the monitor already takes — `Holding.day_change_pct` /
`WatchItem.day_change_pct`, computed from the broker's own `price` and
`prev_close`. That's the account's own figure, already trusted everywhere else in
this project, and free (no extra HTTP call). Finnhub is used for exactly one
thing: the earnings calendar, which the broker doesn't have at all. If the broker
snapshot is missing a `prev_close` for some ticker, the bot falls back to one
quote lookup per such ticker — never invented, never guessed.

## Symbol resolution

The finance API needs a ticker symbol, and identifies instruments differently than
Scalable does — in fact `sc broker holdings`/`watchlist` don't return a ticker
field at all, so **every** instrument the bot checks needs an explicit override.
By default the broker's own `ticker` field is used if present; when it isn't (the
normal case), override per instrument:

```toml
[[instrument]]
isin           = "CA82509L1076"
name           = "Shopify"
finance_symbol = "SHOP"
```

An instrument with neither a broker ticker nor an override is skipped — not
guessed at. The shipped config carries overrides for most real holdings and
watchlist names, resolved and quote-verified against Finnhub (never guessed);
see the comment block above the `[[instrument]]` entries in `config/agent.toml`
for exactly which ISINs were left unmapped and why (private companies, unnamed
instruments, listings Finnhub's free tier doesn't serve, or genuinely ambiguous
share classes).

Finnhub's free tier only serves US-exchange-listed symbols (quote and earnings
calls 403 on a primary Frankfurt/Tokyo/Hong Kong/etc. listing) — for a non-US
company, the override has to be that company's US OTC or NYSE/Nasdaq ADR ticker
(e.g. Toyota → `TOYOF`, Alibaba → `BABA`), which is a *different specific
instrument* from the one actually held, sharing the same parent company and
earnings date but not necessarily an identical last-day price move.

---

## Setup

```toml
[earnings]
enabled          = true                  # flip to false to turn it off
times            = ["07:30", "15:15", "22:45"]  # Berlin local — heads-up, pre-US-open, post-US-close
days             = ["mon", "tue", "wed", "thu", "fri"]   # cron day-of-week; weekends never fire
tomorrow_from    = "23:45"                # Berlin local — a run at/after this checks TOMORROW's
                                          # calendar; before it, today's. See "Horizon" below.
timeout_seconds  = 8                     # per Finnhub HTTP request
move_alert_pct   = 0.0                   # only card a move whose |%| ≥ this (0 = every reporter)
watchlist        = true                  # include watchlist names, not just held ones
```

Requires a free `FINNHUB_API_KEY` in `config/secrets.toml` — sign up at
[finnhub.io/register](https://finnhub.io/register) (no card needed).

Delivery reuses the [alerts](alerts.md) channel seam — this bot only builds the
`earnings` alert kind and fires it through the same `alerts.dispatch()` the
monitor uses. Turn it on or off **per channel** by adding or removing `"earnings"`
from `alerts.<channel>.kinds`, exactly like `"sell"` / `"buy"`:

```toml
[alerts.telegram]
kinds = ["sell", "buy", "earnings"]
```

Then run it:

```bash
./sc-agent earnings                  # one pass, right now
./sc-agent bot calendar start        # turn on the scheduled digest (fires at earnings.times)
./sc-agent bot calendar stop
./sc-agent bot calendar status       # is it scheduled? show the last log lines
```

Logs: `tail -f data/earnings.log`. See [Scheduling](scheduling.md) for how the
`times` schedule is installed as cron entries.

## Horizon: today vs. tomorrow

Which calendar day a run evaluates is decided by the clock, not by which of the
configured `times` fired it: a run at or after `earnings.tomorrow_from` evaluates
**tomorrow's** earnings calendar; a run before it evaluates **today's**. Keeping
the two independent means the boundary stays correct however the times are later
edited.

**With the shipped configuration, every run evaluates today.** The three times
(07:30, 15:15, 22:45) all fall before the 23:45 boundary — deliberately, since
they track the US session: a heads-up before Europe opens, one before the US
open, and one after the US close when most reporters have actually reported.
That last one is 22:45 rather than 22:15 (≈16:45 ET, not 16:15) so it clears the
16:30 ET slot most after-close reporters use — an earlier run cards them as ⏳
pending, since `is_reported` follows Finnhub's `epsActual` and nothing else. The
"tomorrow" path stays available for a time set after 23:45; nothing currently
uses it. The card's own text always says which ("Reports today" / "Reports
tomorrow"), so a run's horizon is never ambiguous.

## Weekdays only

`earnings.days` (default `mon`–`fri`) becomes the cron day-of-week field, so a
scheduled run that would land on a Saturday or Sunday never fires — companies
report on trading days. List all seven to go back to running daily.

This interacts with the horizon above: because no shipped run crosses the 23:45
boundary, weekday-only scheduling loses nothing. If you ever move a time past
23:45 to get advance notice, add `"sun"` to `days` — otherwise Monday's reporters
would have no night-before run to announce them.

## No dedup — every run fires independently

Unlike the monitor's interval polling, the earnings bot's schedule *is* its
trigger — it only runs at the configured `times` on the configured `days`, so
there's no market-hours-style skip logic inside `earnings.py` itself. It also does **not** track same-calendar-date
repetition: each scheduled run re-checks every candidate fresh and fires again on
whatever's true right now (⏳ pending vs ✅ reported, from the provider's own
`is_reported` flag), with no memory of what a previous run already alerted. A
ticker reporting today can show up in more than one run's alerts — duplicates
across the day's runs are accepted, not suppressed.

## Privacy

Earnings dates and last-day price moves are public market data — there is nothing
to redact here the way SELL/BUY alerts redact euro amounts and share counts. The
Telegram card carries only the company name, ticker, and the move percentage.

---

## Verify before trusting it

- **`./sc-agent --offline earnings --force`** runs a full offline pass against
  `tests/fixtures/finance/` — no network call, safe to run anytime.
- **A held ticker with a `finance_symbol` override and a same-day earnings
  fixture** is the fastest way to see a real card end-to-end without waiting for
  an actual earnings date.
- **Finnhub's free tier is US-exchange-only and rate-limited.** A failed or
  403'd lookup for one ticker is logged and skipped — it never crashes the pass
  or blocks the rest of the digest.
