# Architecture

## Module map

```
sc-agent                  CLI entry point; parses args and dispatches to commands
scripts/
  config.py               Loads agent.toml and secrets.toml; dot-path accessor
  sc_client.py            The only module that shells out to `sc`; enforces the allowlist
  normalize.py            Parses broker JSON into typed dataclasses (Portfolio, Holding, …)
  snapshot.py             One broker read — holdings + portfolio + watchlist bundled together
  signals.py              Pure verdict engine: SELL/BUY/HOLD from avg cost and thresholds
  state.py                Persists cooldown state (last alerted reading per holding)
  alerts.py               Alert payload + channel dispatch (macOS, Telegram)
  monitor.py              One intraday cycle: snapshot → signals → alerts → log
  scheduler.py            Installs/removes the launchd job (macOS) or cron entry (Linux)
  mode.py                 Detects SC session mode (READ-ONLY / READ-WRITE / NO SESSION)
  session.py              Logout logic; never called automatically
  transactions.py         Fetches settled trade history for the realized P/L report
  realized.py             FIFO P/L engine; pairs buys and sells chronologically
  render_report.py        Builds the HTML portfolio brief
  render_pnl.py           Builds the interactive realized P/L HTML report
  logos.py                Fetches and caches company logos by ISIN
  discover.py             Resolves ISIN → ticker for holdings the broker doesn't name
  term.py                 Terminal colour/formatting helpers
templates/
  report.html.tmpl        Jinja-free HTML template for the portfolio brief
```

---

## Key design decisions

### `config/agent.toml` is the only source of truth

No numeric threshold appears as a literal anywhere in `scripts/`. A test
(`tests/test_config.py::TestSingleSourceOfTruth::test_no_threshold_literals_in_the_engine`)
enforces this. If a refactor reintroduces a hardcoded percentage, the build fails.

### `sc_client.py` is the only I/O boundary for broker data

All calls to the `sc` CLI go through one module. Everything else is pure functions
or file I/O. This makes the whole system testable without a broker: set
`SC_FIXTURE_DIR` or pass `fixture_dir=` to `ScClient`, and every module works on
recorded JSON.

### Verdict engine is pure

`signals.evaluate()` takes a `Context` (holdings + config) and returns `Verdict`
objects. No I/O, no randomness, no time dependency. The same inputs always produce
the same verdicts. This is why the test suite can verify signal logic without mocking
anything.

### Alerts are a channel, not a decision

The monitor evaluates verdicts and decides what to alert. `alerts.dispatch()` just
delivers them. Adding a new channel (email, Slack, etc.) means adding a `Channel`
subclass, a `CHANNELS` entry, and a config table. `monitor.py` never changes.

### Privacy is in the formatter, not in config

`Alert.telegram_text()` enforces the redaction boundary in code. There is no config
flag that enables sending euro amounts or share counts over Telegram. The distinction
is intentional: privacy constraints that can be toggled off in a config file are not
really constraints.

### Re-alert is delta-based, not time-based

`state.py` stores the last alerted percentage reading per holding. Re-alerting
happens when the reading moves far enough from that stored value, with a separate
threshold per direction: `sell_realert_up_pct` / `sell_realert_down_pct` for SELL and
`buy_realert_up_pct` / `buy_realert_down_pct` for BUY ("up" = the reading rose, "down"
= it fell). A holding stuck at exactly 7.1% never re-alerts; one that climbs past its
up-threshold — or slips past its down-threshold — does. This prevents alert storms on
volatile days while still notifying on genuine moves, and lets a climb and a pullback
be gated independently.

### FIFO realized P/L uses an allow-list on transaction status

`transactions.py` accepts only `settled` and `filled` statuses. The deny-list approach
(skip `CANCELLED`, `PENDING`, etc.) was discarded because a new status from a future
`sc` release would silently pass through as a €0 disposal — an unfilled limit-sell
order would appear as a 100% loss. The allow-list fails safe: unknown statuses are
excluded.

---

## Data flow

```
broker (sc CLI)
    │
    ▼
sc_client.ScClient
    │  raw JSON
    ▼
normalize.py
    │  Portfolio, Holding[], WatchItem[]
    ▼
snapshot.py (Context)
    │
    ├──► signals.evaluate() → Verdict[]
    │                              │
    │                              ├──► state.py (filter by delta)
    │                              │
    │                              └──► alerts.dispatch() → macOS / Telegram
    │
    └──► render_report.build() → output/*.html
```

For realized P/L:

```
sc broker transactions (paginated)
    │
    ▼
transactions.fetch() → Trade[]
    │
    ▼
realized.compute() → Report (FIFO-matched SalePair[])
    │
    ▼
render_pnl.build() → output/*.html
```
