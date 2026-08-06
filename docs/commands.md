# Commands

All commands are run via the `./sc-agent` entry point. Add `--offline` to any command
to use fixture data instead of a live broker connection.

---

## `status`

```bash
./sc-agent status
./sc-agent --offline status
```

Prints portfolio value, day change, and a SELL/BUY/HOLD verdict for every holding.
Holdings that crossed a threshold are listed first, ranked by absolute gain/loss.
Holdings that are muted in config appear in the "Holding" summary line but not in the
action list.

---

## `why TICKER`

```bash
./sc-agent why AAPL
./sc-agent why "Canadian Solar"
./sc-agent why US0378331005    # ISIN also accepted
```

Shows the full arithmetic behind one holding's verdict: quantity, average cost,
current price, profit/loss (absolute and percent), the sell and buy trigger prices,
and how far the holding is from the line that matters.

---

## `report`

```bash
./sc-agent report                         # every report: type, latest file
./sc-agent report list                    # same as above, explicit

./sc-agent report portfolio               # today's HTML brief
./sc-agent report portfolio --with-news   # + news/earnings dates from data/narrative.json
./sc-agent report portfolio --no-open     # write the file, skip the browser

./sc-agent report pnl                     # realized profit/loss
./sc-agent report pnl --no-open

./sc-agent report market                  # fresh market brief — costs real Claude usage
./sc-agent report market --no-open        # and can take a few minutes; see below
```

One command builds every report. Bare `report` (or `report list`) shows all three
types with their most recent file — nothing is built until you name one.

**`portfolio`** — an HTML brief in `output/`: all holdings (logo, avg cost, current
price, P/L, verdict), a "what to look at" section listing SELL/BUY candidates, and
the watchlist. `--with-news` adds news and earnings dates per holding from
`data/narrative.json`, written by the `/portfolio-report` Claude skill — without it
the report is fully offline. Deterministic Python, `scripts/reports/render_report.py`.

**`pnl`** — an interactive realized profit/loss report from your transaction
history: monthly/yearly toggle, a bar chart overlaid with a cumulative P/L line,
date-range pickers, sortable by-period and by-instrument tables. FIFO with fees
included; current unsold holdings are excluded (realized P/L only). Deterministic
Python, entirely offline, `scripts/reports/render_pnl.py`.

**`market`** — indices, mega-caps, "what's moving", watchlist news, sentiment, and
upcoming watchlist earnings. Unlike the other two this is **not deterministic
Python** — it runs the `/market-report` Claude skill's live web research headlessly
(`claude -p`, the same mechanism the [Telegram bot](bot.md) uses), so every run
costs real Claude usage and can take a few minutes. Refuses under `--offline` —
there's no way to fake live market research. See `scripts/reports/market_report.py` and
`[report.market]` in `config/agent.toml` for the timeout and allowed tools.

`--no-open` writes the file but does not launch the browser, for all three types.

---

## `monitor`

```bash
./sc-agent monitor
./sc-agent monitor --force    # ignore market hours
./sc-agent monitor --quiet    # suppress terminal output
./sc-agent monitor --reset    # forget past alerts; re-fire all current SELL/BUY
./sc-agent monitor --seed-extremes   # one-time: seed high/low from broker chart history
```

Runs one monitoring cycle: takes a single broker snapshot, then applies three
independent rules to it. This is what the `monitor` bot runs on every tick — see
`./sc-agent bot` below to schedule it.

1. **Holdings** — a SELL/BUY verdict from average cost, alerting when a holding
   crosses a threshold and has moved enough since its last alert. Gated by
   `[monitor.pnl]`.
2. **Watchlist** — a price move against the name's baseline, alerting when that
   reading moves a further band. No action is implied; these names aren't held.
   Gated by `[monitor.watch]`.
3. **Extremes** — tracks each instrument's highest/lowest price since tracking
   began, and marks a new one (🔺/🔻) on a SELL/BUY/WATCH alert's first line.
   Never fires an alert by itself. Gated by `[monitor.extremes]`.

Any can be switched off without affecting the others. With all off the cycle
still snapshots and persists, just silently. Neither the watchlist nor the
extremes rule costs extra broker calls per cycle — both read from the same
snapshot the holdings rule already takes.

`--reset` clears the remembered readings and immediately re-alerts everything that
currently crosses a threshold. Useful after a config change where you want to see
the effect straight away.

`--seed-extremes` is a one-time bootstrap against the real broker account only
(refuses to run under `--offline`) — see
[Configuration](configuration.md#monitor) for what it fetches and why it's real
but sparse history, not a true all-time figure.

---

## `chat`

```bash
./sc-agent chat    # foreground; Ctrl-C to stop
```

Two-way Telegram Q&A — you message it, it answers, using the same `./sc-agent`
figures as every other command. Never runs `sc` itself. See
[Telegram bot](bot.md) for the backend, safety model, and audit log. Run as a
background service with `./sc-agent bot telegram start`.

---

## `earnings`

```bash
./sc-agent earnings
./sc-agent earnings --force    # run even if earnings.enabled is false
./sc-agent earnings --quiet
```

No LLM: checks your held and watched tickers for two things — does it report
earnings today (or tomorrow, for a run past `earnings.tomorrow_from`), and how
did it move on the last trading day — and delivers a short card per name through
the same alert channels the monitor uses. See [Earnings digest](earnings.md).
Run as a scheduled service with `./sc-agent bot calendar start` — weekdays only,
at `earnings.times`.

---

## `bot`

```bash
./sc-agent bot                          # every registered bot: shape, enabled, running, log tail
./sc-agent bot list                     # same as above, explicit

./sc-agent bot <name>                   # that bot's status (name: monitor | telegram | calendar)
./sc-agent bot <name> start
./sc-agent bot <name> stop
./sc-agent bot <name> status

./sc-agent bot all start                # start every bot that's enabled in config
./sc-agent bot all stop                 # stop everything
```

One command manages every bot: `pnl` (the P&L monitor, `./sc-agent monitor` on a
schedule), `telegram` (the chat bot, `./sc-agent chat` as a background service),
and `calendar` (the earnings digest, `./sc-agent earnings` at `earnings.times`).
See [Scheduling](scheduling.md).

---

## `logout`

```bash
./sc-agent logout
./sc-agent logout --yes        # skip the confirmation prompt
./sc-agent logout --purge      # also delete snapshots and cooldown state
```

Ends the Scalable Capital session. Asks for confirmation unless `--yes` is passed.

`--purge` also removes `data/snapshots/` and `data/alert_state.json`. Reports and alert
logs in `output/` are always kept.

After logging out, use `--offline` until you log in again yourself:

```bash
sc login --local-read-only
```
