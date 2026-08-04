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
./sc-agent report
./sc-agent report --with-news
./sc-agent report --no-open
```

Builds an HTML portfolio brief in `output/` and opens it in the browser. The report
includes all holdings (logo, avg cost, current price, P/L, verdict), a "what to look
at" section listing SELL/BUY candidates, and the watchlist.

`--with-news` adds news and earnings dates per holding from `data/narrative.json`,
which is written by the `/portfolio-report` Claude skill. Without `--with-news` the
report is fully offline.

`--no-open` writes the file but does not launch the browser.

---

## `pnl`

```bash
./sc-agent pnl
./sc-agent pnl --no-open
```

Builds an interactive realized profit/loss report from your transaction history and
opens it in the browser. The report features:

- Monthly and yearly view with a toggle
- A bar chart (period gain) overlaid with a cumulative P/L line
- Date-range pickers defaulting to the last two years
- Sortable by-period and by-instrument tables

Gains are computed FIFO with fees included. Current, unsold holdings are excluded —
this is realized P/L only. The report is built entirely offline from the broker's
transaction history; no estimation or rounding is performed.

---

## `monitor`

### Single cycle

```bash
./sc-agent monitor
./sc-agent monitor --force    # ignore market hours
./sc-agent monitor --quiet    # suppress terminal output
./sc-agent monitor --reset    # forget past alerts; re-fire all current SELL/BUY
```

Runs one monitoring cycle: fetches the portfolio, evaluates verdicts, fires alerts
for any holding that crossed a threshold and has moved enough since the last alert.
This is what the scheduler runs on every tick.

`--reset` clears the cooldown state and immediately re-alerts everything that
currently crosses a threshold. Useful after a config change where you want to see
the effect straight away.

### Scheduling

```bash
./sc-agent monitor --start    # install LaunchAgent (macOS) or cron entry (Linux)
./sc-agent monitor --stop     # remove it
./sc-agent monitor --status   # is it running? show last log lines
```

The interval is `monitor.interval_minutes` in `config/agent.toml`. Change it there
and re-run `--start` to apply.

Logs stream to `data/monitor.log`:

```bash
tail -f data/monitor.log
```

---

## `logout`

```bash
./sc-agent logout
./sc-agent logout --yes        # skip the confirmation prompt
./sc-agent logout --purge      # also delete snapshots and cooldown state
```

Ends the Scalable Capital session. Asks for confirmation unless `--yes` is passed.

`--purge` also removes `data/snapshots/` and `data/state.json`. Reports and alert
logs in `output/` are always kept.

After logging out, use `--offline` until you log in again yourself:

```bash
sc login --local-read-only
```
