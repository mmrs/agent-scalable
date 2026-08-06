# Configuration

## The single source of truth

**`config/agent.toml` is the only place you configure agent behaviour.** No threshold,
cooldown or time window is hardcoded anywhere in `scripts/` — a test enforces this.
To change how the agent decides or alerts, change this file. Nothing else.

## `config/secrets.toml`

Credentials live in a **separate, git-ignored file** — `config/secrets.toml`. The repo
ships `config/secrets.toml.example`; copy it and fill it in:

```bash
cp config/secrets.toml.example config/secrets.toml
```

Never put credentials in `agent.toml`. That file is meant to be committed and shared.

---

## Reference

### `[agent]`

```toml
[agent]
mode           = "monitor"      # "monitor" is the only implemented mode
base_currency  = "EUR"
date_format    = "%d.%m.%Y"
timezone       = "Europe/Berlin"
```

### `[safety]`

These settings are off-limits to the `/instruct` skill and to automated edits.
Change them only by hand, deliberately.

```toml
[safety]
allow_trading       = false    # master gate; the code has no trading path regardless
require_read_only   = true     # expect sc login --local-read-only
on_mode_mismatch    = "warn"   # "warn" keeps running with a badge; "abort" stops
never_auto_login    = true
allow_manual_logout = true

denied_commands = [...]        # checked before allowed_commands; order matters
allowed_commands = [...]       # read-only sc subcommands the agent may call
```

See [Safety Model](safety.md) for what these gates actually do.

### `[cli]`

```toml
[cli]
binary                = "sc"
timeout_seconds       = 30
retries               = 2
retry_backoff_seconds = 3
portfolio_id          = ""     # blank → CLI default
```

### `[market_hours]`

The monitor only fires inside this window (Berlin local time). Outside it, each cycle
exits silently without reading the broker.

```toml
[market_hours]
open  = "07:30"
close = "23:00"
days  = ["mon", "tue", "wed", "thu", "fri"]
```

### `[monitor]`

```toml
[monitor]
interval_minutes        = 1     # how often the cron entry fires
snapshot_retention_days = 90

[monitor.pnl]
enabled = true                  # SELL/BUY verdicts on holdings, vs average cost

[monitor.watch]
enabled  = true                 # price-move alerts on watchlist names
up_pct   = 5.0                  # reading rose ≥ this many points → alert
down_pct = 5.0                  # reading fell ≥ this many points → alert
```

Change `interval_minutes` and re-run `./sc-agent bot monitor start` to apply.

**1 is deliberate here, not a leftover test value.** Cadence decides what the rules
can *see*, not merely when you hear about it: a cycle only knows the price at the
instant it looks, so a name that spikes and falls back inside the interval leaves no
trace at all. At 30 minutes an entire intraday round trip can happen between two
looks. The cost is broker read volume — four read-only calls per cycle, the large
majority of everything the agent does (`./sc-agent stats`).

Don't confuse it with the thresholds: this is how *often* the agent looks, while
`[verdict]` and `[monitor.watch]` decide how *far* something must move before it
speaks.

The monitor bot runs **two independent rules** over the same snapshot, each with
its own switch. Turning one off never affects the other; with both off the cycle
still takes and persists its snapshot, just silently. Neither gate is defaulted in
code — a missing `[monitor.pnl]` or `[monitor.watch]` is a startup error, not a
silent "off".

| | `[monitor.pnl]` | `[monitor.watch]` |
|---|---|---|
| Subjects | holdings | watchlist names |
| Reading is measured from | average cost | the **baseline** price, fixed at first sighting |
| The reading | P&L percentage | percentage move since watching started |
| Re-alert gate compares against | the reading at the last alert | the reading at the last alert |
| Gate thresholds | `[verdict] *_realert_*_pct` | `up_pct` / `down_pct` |
| Emits | `SELL` / `BUY` | `WATCH` — no action implied |
| Alert kind | `sell`, `buy` | `watch` |

The two rules are deliberately the same shape, so the alert card is identical in
layout — current price, current %, previous %, the change between them, and the
line crossed. Only what the percentage *measures* differs.

That needs **two** reference points for a watchlist name. The **baseline** is the
price when the name was first seen; it never moves, so the headline percentage
always means "since I started watching this". The **last alerted reading** is what
the gate compares against, so speaking up again takes another full band of
movement. That makes it a ratchet rather than a day-move filter: two 3% steps add
up and eventually speak, while a name oscillating inside the band stays quiet
indefinitely.

A name is baselined *silently* the first time it is seen, so adding one to your
watchlist never fires immediately. Removing a name drops both memories, and
re-adding it starts a fresh baseline — it is a new thing to watch.

Add `"watch"` to `alerts.<channel>.kinds` to receive these — they are gated per
channel exactly like `sell`/`buy`/`earnings`.

### `[verdict]`

The core rules:

```toml
[verdict]
sell_profit_pct            = 7.0   # profit ≥ this % vs avg cost → SELL
buy_dip_pct                = -10.0 # loss ≤ this % vs avg cost → BUY
min_abs_gain               = 50.0  # minimum absolute gain (€) for a SELL to fire
sell_realert_up_pct        = 0.7   # SELL: reading rose ≥ this many pts → re-alert
sell_realert_down_pct      = 0.5   # SELL: reading fell ≥ this many pts → re-alert
buy_realert_up_pct         = 1.5   # BUY: reading rose (recovering) ≥ this → re-alert
buy_realert_down_pct       = 3.0   # BUY: reading fell (deeper dip) ≥ this → re-alert
```

There is no time-based cooldown. A holding sitting flat never re-alerts; one that
keeps moving speaks up again once it crosses the threshold for that direction — so a
climb and a pullback can be gated independently (chase gains, ignore small dips, or
the reverse).

### `[alerts]`

```toml
[alerts]
enabled = true
kinds   = ["sell", "buy"]   # default for every channel; override per channel below
```

#### `[alerts.macos]`

```toml
[alerts.macos]
enabled                   = true
kinds                     = ["sell", "buy"]
sender                    = "com.apple.Terminal"
open_target               = "alerts_md"   # click opens that day's alert log
prefer_terminal_notifier  = true          # falls back to osascript if not installed
sound                     = "default"     # "" = silent; try "Ping", "Glass", "Hero"
```

#### `[alerts.telegram]`

```toml
[alerts.telegram]
enabled         = false          # flip to true after adding credentials to secrets.toml
kinds           = ["sell"]       # keep volume low; macOS handles BUY-dip
timeout_seconds = 6
```

Credentials go in `config/secrets.toml`:

```toml
[secrets]
TELEGRAM_BOT_TOKEN = "123456:ABC-DEF"
TELEGRAM_CHAT_ID   = "123456789"
```

See [Alerts](alerts.md) for setup instructions.

### `[chat]`

```toml
[chat]
enabled                = true
backend                = "claude"          # "claude" (default) | "ollama" (not wired yet)
model                  = "claude-haiku-4-5-20251001"
redact                 = true              # omit euro amounts + share counts in replies
format                 = "html"            # "html" → bold/links rendered | "plain" → flat text
header                 = true              # prepend the checked "Mode: … · Model: …" line
header_cache_seconds   = 300               # re-check the session mode at most this often
expire_replies_after_seconds = 7200        # >0 → bot deletes its own reply after N seconds (0 = keep)
audit                  = true              # log every question + answer to data/bot_audit.log
poll_timeout_seconds   = 30
answer_timeout_seconds = 120
reply_timeout_seconds  = 10
error_backoff_seconds  = 5

[chat.claude]
command    = "claude"
extra_args = ["--allowedTools", "Bash", "Read", "Glob", "Grep", "Skill", "WebSearch", "WebFetch"]
```

See [Telegram bot](bot.md) for the backend model, safety chain, and audit log.

### `[earnings]`

```toml
[earnings]
enabled          = true
times            = ["07:30", "15:15", "22:45"]  # Berlin local — heads-up, pre-US-open, post-US-close
days             = ["mon", "tue", "wed", "thu", "fri"]   # cron day-of-week; weekends never fire
tomorrow_from    = "23:45"                # a run at/after this checks TOMORROW's calendar;
                                          # before it, today's. Every shipped time is before
                                          # it, so all three runs evaluate today — see
                                          # Earnings digest
timeout_seconds  = 8
min_request_interval_seconds = 1.1       # paces Finnhub calls under its free-tier rate limit
move_alert_pct   = 0.0                   # only card a move whose |%| ≥ this
watchlist        = true

[earnings.source]
base_url      = "https://finnhub.io/api/v1"
quote_path    = "/quote?symbol={symbol}"
earnings_path = "/calendar/earnings?from={from_date}&to={to_date}&symbol={symbol}"
```

Requires a free `FINNHUB_API_KEY` in `config/secrets.toml`. Delivery is gated the
same way as SELL/BUY — add `"earnings"` to `alerts.<channel>.kinds` to receive it.
See [Earnings digest](earnings.md).

### `[report]`

```toml
[report]
output_dir             = "output"
filename_format        = "%Y%m%d - Portfolio Brief.html"        # ./sc-agent report portfolio
market_report_format   = "%Y%m%d - Daily Stock Report.html"     # ./sc-agent report market
pnl_format             = "%Y%m%d - Realized P&L.html"           # ./sc-agent report pnl
alerts_dir             = "output/alerts"
open_in_browser        = true
watchlist_shown        = true
max_news_per_holding   = 2         # used by the /portfolio-report skill
logos_enabled          = true
logo_url_template      = "https://assets.parqet.com/logos/isin/{isin}"
logo_timeout_seconds   = 6
logo_max_bytes         = 262144    # refuse logos larger than 256 KB

[report.market]
timeout_seconds = 300              # headless Claude run for `report market` — web
                                    # research takes longer than a chat answer
extra_args = ["--allowedTools", "Bash", "Read", "Glob", "Grep", "Skill",
              "WebSearch", "WebFetch", "Write"]
```

`[report.market]` config is used only by `./sc-agent report market`
(`scripts/reports/market_report.py`) — see [Commands](commands.md#report).

---

## Per-holding overrides

Any `[verdict]` key can be overridden for a single ISIN. Add one or more
`[[instrument]]` blocks at the bottom of `agent.toml`:

```toml
[[instrument]]
isin                    = "IE00BK5BQT80"
name                    = "Vanguard FTSE All-World"
note                    = "long-term core — high bar to sell"
verdict.sell_profit_pct = 35.0
verdict.buy_dip_pct     = -25.0

[[instrument]]
isin = "US0231351067"
name = "Amazon"
mute = true   # still shown in reports, never alerts

[[instrument]]
isin           = "CA82509L1076"
name           = "Shopify"
finance_symbol = "SHOP"   # sc broker holdings/watchlist return no ticker at all,
                          # so this is the only way the earnings bot checks an instrument
```

A `watch.<key>` override does the same for `[monitor.watch]`, for a watchlist name
whose normal volatility makes the global band too noisy:

```toml
[[instrument]]
isin         = "US0378331005"
name         = "Apple"
watch.up_pct = 25.0   # stay silent until it is 25% above where it LAST ALERTED
```

Two things to know about that number. It gates the **change since the last alert**,
not the headline reading — so after Apple alerts at +30%, the next alert needs it
to reach +55% (or fall to +5%). Before any alert has fired, the change is measured
from the baseline, so the *first* one needs 25% from the price when watching
started. Never from your cost — a watchlist name has none. And overriding one
direction leaves the other at the global default: the block above still alerts on a
5% *fall*, so set `watch.down_pct` too if you want silence both ways.

Which key applies depends on whether the instrument is **held or watched**. The
watch rule only ever looks at watchlist names, so for a holding the equivalent
"don't tell me until it's up 25%" is `verdict.sell_profit_pct = 25.0` instead.

`mute = true` suppresses alerts for an instrument entirely — both rules, held or
watched. It still appears in every report and still gets a verdict; the verdict is
just never delivered.

`finance_symbol` is used only by the [earnings digest](earnings.md), to resolve an
instrument to a finance-API (Finnhub) symbol.
