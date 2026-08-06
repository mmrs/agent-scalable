# Architecture

## Module map

```
sc-agent                  CLI entry point; parses args and dispatches to commands
scripts/
  core/                   Config, terminal output, and the plumbing everything leans on
    config.py             Loads agent.toml and secrets.toml; dot-path accessor
    term.py               Terminal colour/formatting helpers
    shell_env.py          Shared PATH fix for every headless claude/sc subprocess call
    usage_events.py       Per-day tally of cli/api/http calls (`./sc-agent stats`)
  broker/                 Everything that talks to `sc`, and the shapes it returns
    sc_client.py          The only module that shells out to `sc`; enforces the allowlist
    normalize.py          Parses broker JSON into typed dataclasses (Portfolio, Holding, …)
    snapshot.py           One broker read — holdings + portfolio + watchlist bundled together
    mode.py               Detects SC session mode (READ-ONLY / READ-WRITE / NO SESSION)
    discover.py           Resolves ISIN → ticker for holdings the broker doesn't name
    session.py            Logout logic; never called automatically
  engine/                 Deterministic analysis — same inputs, same verdicts
    signals.py            Pure rule engine: SELL/BUY/HOLD on holdings from avg cost,
                          plus WATCH moves on watchlist names from a baseline price
    state.py              Persists the last alerted reading per subject, and the
                          baseline price per watchlist name
    transactions.py       Fetches settled trade history for the realized P/L report
    realized.py           FIFO P/L engine; pairs buys and sells chronologically
  market/                 Public market data Scalable doesn't provide
    finance.py            The only module that calls a public finance API (Finnhub)
    logos.py              Fetches and caches company logos by ISIN
  chat/                   The Telegram surface — alerts out, questions in
    alerts.py             Alert payload + channel dispatch (macOS, Telegram)
    telegram_api.py       The one place that speaks HTTP to Telegram, both directions
    telegram_bot.py       The inbound poller — one question in, one answer out
    telegram_format.py    Model Markdown → Telegram HTML (+ the plain-text fallback)
    chat_backends.py      Pluggable Q&A "brain"; default is Claude Code headless (`claude -p`)
  reports/                The rendered artifacts
    render_report.py      Builds the HTML portfolio brief
    render_pnl.py         Builds the interactive realized P/L HTML report
    market_report.py      Runs the /market-report skill headlessly for `report market`
  runners/                One-shot cycles, and the registry that schedules them
    monitor.py            One intraday cycle: snapshot → signals → alerts → log
    earnings.py           One earnings-digest pass: who reports today + last-day move
    services.py           Generic bot registry: one cron / nohup+pidfile backend per bot
templates/
  report.html.tmpl        Jinja-free HTML template for the portfolio brief
```

Imports name the package they cross into — `from broker import sc_client`,
`from engine.signals import verdict_for` — so a module's dependencies read as
domains rather than as a flat list of 27 peers. `scripts/` itself is on
`sys.path` (set once in `sc-agent` and once in `tests/helpers.py`), which is why
the packages are imported as top-level names and not as `scripts.broker`.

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

### Bots are declared, not hand-wired

Every bot — `monitor`, `telegram`, `calendar` — is one `BotSpec` in
`services.registry()`: a name, a *shape* (`interval` / `daily` / `resident`), the
`sc-agent` subcommand it runs, its log file, and which config keys gate and
schedule it. The registry key (`monitor`/`telegram`/`calendar` — what you type as
`./sc-agent bot <name> start`) is independent of the one-shot subcommand it runs
underneath (`monitor`/`chat`/`earnings`). One backend — cron, or for a resident
bot a tracked background process — covers macOS and Linux/WSL identically; an
earlier version split this by platform (launchd on macOS) but that meant two
things to test, and it had the PATH problem described next. Adding a bot is
one registry entry — the CLI dispatch and `./sc-agent bot` all pick it up
without further code changes. See [Scheduling](scheduling.md).

### One shared PATH fix for every headless subprocess call

`services.py` (cron, the resident bot), `market_report.py` (`report market`),
and `chat_backends.ClaudeBackend` (the Telegram bot's default backend) all
shell out to `claude` and/or `sc` — and a plain `subprocess.run([...])` call
only sees whatever PATH the *calling* process happened to inherit, which
commonly doesn't include wherever those tools actually got installed. This
surfaced as a real, reproducible bug: Homebrew-installed `claude` going
missing depending on how a bot happened to be started. `shell_env.py` is the
one place this gets fixed, and all three modules route through its `wrap()`
rather than each carrying their own guess. Two layers, because neither alone
covers both platforms this project runs on:

1. An explicit PATH prepend for the well-known install prefixes (Homebrew on
   Apple Silicon macOS, Homebrew on Intel macOS / Linuxbrew, per-user
   pip/pipx) — doesn't depend on any shell config file existing, which
   matters on a Mac specifically: zsh, not bash, has been the default
   interactive shell since Catalina, and Homebrew's own installer writes its
   PATH setup into `~/.zprofile`/`~/.zshrc`, not `~/.bashrc`.
2. `source ~/.bashrc` as a catch-all for anything else (nvm, a custom
   dotfile) — needs `-i` (interactive) on the wrapping `bash` invocation,
   since Debian/Ubuntu's default `~/.bashrc` returns immediately for a
   non-interactive shell.

### The earnings bot reuses the broker's own price move — it does not refetch it

`Holding.day_change_pct` / `WatchItem.day_change_pct` are already computed from
the broker's own `price` / `prev_close` in the same snapshot the monitor takes.
`earnings.py` reads that directly instead of asking Finnhub for a quote — one
fewer network call, and the account's own figure is more trustworthy than a
public one. Finnhub (`finance.py`) is used only for the earnings calendar, which
the broker doesn't have; a snapshot entry missing `prev_close` falls back to a
quote request per such ticker.

### The earnings bot's horizon is time-based, not slot-based

The bot fires at two configured `times`, but `earnings._target_date()` decides
whether a given run checks today's or tomorrow's calendar purely from the current
wall-clock time against `earnings.tomorrow_from` — never from which of the two
`times` triggered it. That keeps the logic correct even if the times are edited
later, and it's testable the same way `finance.today()` already is: `now` comes
from `finance.now()`, a seam a fake finance client controls in tests instead of
the real wall clock.

### Reports are one CLI verb, but only two of the three are deterministic

`./sc-agent report <type>` (`portfolio`, `pnl`, `market`) is one dispatch point
in `sc-agent`, but `portfolio`/`pnl` and `market` sit on opposite sides of a real
boundary. `render_report.py`/`render_pnl.py` are pure functions of the broker's
own data — same inputs, same HTML, no network beyond `sc`/logos, safe to run
`--offline`. `market_report.py` has no script-only path at all: the report is
live web research (indices, news, sentiment, upcoming earnings) an LLM does, via
the `/market-report` skill, so `report market` shells out to `claude -p`
headlessly — the same mechanism `chat_backends.ClaudeBackend` already uses for
the Telegram bot — and refuses outright under `--offline` rather than pretend a
stale or fabricated file is a fresh report. `render_report.latest_report()` is
the one place all three types' "what's the newest file" question gets answered,
so the CLI fleet view, the output/ archive index, and the market generator's
own before/after freshness check all agree on the same file.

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

For the earnings digest:

```
snapshot.py (Context)
    │  Holding[] / WatchItem[]  (ticker, day_change_pct)
    ▼
earnings._candidates() → symbol resolution (ticker, or finance_symbol override)
    │
    ├──► finance.py (Finnhub) → earnings calendar (+ a quote fallback if prev_close is missing)
    │
    ├──► state.py (same-day dedup)
    │
    └──► alerts.dispatch() → macOS / Telegram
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
