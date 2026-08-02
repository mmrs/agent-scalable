# Scalable Portfolio Monitoring Agent

Watches a real Scalable Capital account and gives each holding a single, plain verdict
from its blended average cost:

> **SELL — Apple (AAPL)**
> 12 shares, bought around EUR 259.19 — now EUR 292.40, up 12.8% (+398.52 EUR).
> Past your +10% take-profit line.

It **never places or cancels an order**, and it **never logs in**. It monitors and
tells you.

## Quick start

No broker access needed — everything runs against recorded fixtures:

```bash
./sc-agent --offline status
```

Against your real account, once `sc login --local-read-only` has been run **by you**:

```bash
./sc-agent status
```

## Commands

| | |
|---|---|
| `./sc-agent status` | portfolio value, day change, and a SELL/BUY/HOLD verdict per holding |
| `./sc-agent why TICKER` | the arithmetic behind one holding — avg cost, price, P/L, sell/buy lines, distance |
| `./sc-agent report` | build today's HTML brief into `output/` (`--with-news` adds the skill's news/earnings) |
| `./sc-agent monitor` | one intraday cycle (what launchd runs); `--start` / `--stop` / `--status` control scheduling |
| `./sc-agent logout` | end the session; `--purge` also wipes the local mirror |

Add `--offline` to any of them to use sample data.

## The verdict

Each holding gets one verdict from its blended average cost:

| Verdict | When | Default |
|---|---|---|
| **SELL** | profit ≥ `sell_profit_pct` (and worth ≥ `min_abs_gain`) | +10%, ≥ €50 |
| **BUY** | loss ≤ `buy_dip_pct` — consider averaging down | −15% |
| **HOLD** | anywhere in between | — |

The average cost comes straight from the broker's `holdings` call, so there is no lot
ledger and no transaction sync to keep — the number the agent judges is the number
Scalable reports. `why` shows the sell and buy **prices** and how far the holding is
from the nearer line.

## Configuration

**`config/agent.toml` is the single source of truth for every tunable.** No threshold,
cooldown or window is hardcoded anywhere in `scripts/` — a test enforces it. Change
behaviour there, or describe it in plain language and let the `instruct` skill route it.

```toml
[verdict]
sell_profit_pct = 10.0
buy_dip_pct     = -15.0
min_abs_gain    = 50.0
cooldown_hours  = 24
```

Per-holding overrides and mutes live in the same file:

```toml
[[instrument]]
isin = "IE00BK5BQT80"
note = "long-term core — higher bar to sell"
verdict.sell_profit_pct = 35.0
mute = true          # still shown in the report, never alerts
```

`config/instructions.md` holds standing preferences about *how briefs are written* —
emphasis and framing, never numbers.

## Reports

- **`./sc-agent report`** — deterministic HTML brief in `output/`: holdings (logo, avg
  cost, price, P/L €/%, verdict), a "what to look at" section, and the watchlist. No web,
  no tokens, works offline.
- **`/portfolio-report` skill** — runs that report, then adds recent **news** and
  **last/next earnings dates** per holding via WebSearch (`report --with-news`). The
  numbers still come only from the engine; the skill adds words and dates.
- **`/market-report` skill** — a same-day markets brief (indices incl. SOX, "what's
  moving", watchlist news, sentiment, upcoming earnings) in a fixed two-column style,
  saved as `output/YYYYMMDD - Daily Stock Report.html`.

## Alerts

An alert is a payload; delivery is a channel. Each channel has its own on/off in
`[alerts]`, so **macOS notifications** and **WhatsApp** run independently — one, both, or
neither. Credentials live in a git-ignored `config/secrets.toml` (see
`config/secrets.toml.example`), never in `agent.toml`. The WhatsApp text is hardcoded to
ticker + percent only — no euro amounts, share counts, or full names — because it
transits a third-party relay.

## Scheduling

Intraday monitor (pure Python, no tokens). The CLI renders the launchd agent from the
template — filling the interval from `monitor.interval_minutes` — and loads it:

```bash
./sc-agent monitor --start      # --stop, --status
```

The interval is whatever `monitor.interval_minutes` says in `config/agent.toml`; change
it there and re-run `--start`. Logs stream to `data/monitor.log`. The report skills run
locally too — the keychain session is machine-bound, so a cloud routine cannot reach `sc`.

## Safety

Layers, in order of who has to fail for a trade to happen:

1. `sc login --local-read-only` — the CLI itself refuses writes.
2. `[trade_controls]` in `~/.config/scalable-cli/config.toml`.
3. `scripts/sc_client.py` — a denylist checked *before* the allowlist, so adding a trade
   command to the allowlist by accident is not enough to enable it. `trade` never reaches
   a subprocess.
4. `.claude/settings.json` and `.claude/hooks/block-trading.py` — deny trading/auth
   commands at the harness level, even when shell-composed.

**Login and logout are deliberately asymmetric.** Logging in grants a brokerage session
and is never something the agent initiates — not even to recover from an expired token.
Logging out only ever reduces access, so it stays one command away.

Every brief and alert carries a badge stating the CLI session mode and the agent mode.
When the mode cannot be determined it reports `UNKNOWN`, never the reassuring answer.

## Development

```bash
cd tests && python3 -m unittest discover .
```

Stdlib only, no dependencies. Regenerate the deterministic fixtures with
`python3 tests/make_fixtures.py`.

## Not investment advice

These are mechanical threshold verdicts over your own average cost. They surface *"look
at this now"*, not *"this is correct"*.
