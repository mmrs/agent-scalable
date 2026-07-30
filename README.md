# Scalable Portfolio Monitoring Agent

Watches a real Scalable Capital account, tracks every purchase as its own lot, and
suggests when one is worth acting on:

> **SELL — Apple (AAPL)** · lot `AAPL-20250112-01`
> You bought 5 shares on 12.01.2025 at EUR 231.60. Now EUR 292.40 — up 26.3%
> (+304.00 EUR), held 564 days.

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
| `./sc-agent status` | portfolio, day change, everything firing |
| `./sc-agent signals` | firing signals with full evidence |
| `./sc-agent lots [TICKER]` | every open lot: date, entry, now, gain, distance to trigger |
| `./sc-agent why TICKER` | every rule for one instrument — fired *and* not fired |
| `./sc-agent activity` | trades detected since the last sync |
| `./sc-agent report` | build today's HTML brief into `output/` |
| `./sc-agent monitor` | one intraday cycle (what launchd runs) |
| `./sc-agent logout` | end the session; `--purge` also wipes the local mirror |

Add `--offline` to any of them to use sample data.

## Configuration

**`config/agent.toml` is the single source of truth for every tunable.** No threshold,
cooldown or window is hardcoded anywhere in `scripts/` — a test enforces it. Change
behaviour there, or describe it in plain language and let the `instruct` skill route it.

Per-instrument overrides and suppressions live in the same file:

```toml
[[instrument]]
isin = "IE00BK5BQT80"
note = "core holding — never flag for concentration"
suppress_rules = ["concentration"]
lot_gain.threshold_pct = 35.0
```

`config/instructions.md` holds standing preferences about *how briefs are written* —
emphasis and framing, never numbers.

## Rules

Lot-scoped rules evaluate each purchase separately, so a position that looks flat on
average can still contain a lot worth selling.

| Rule | Fires when | Default |
|---|---|---|
| `lot_gain` | a single lot is up ≥ threshold since its own entry | +20%, ≥ €50 |
| `lot_loss` | a single lot is down ≤ threshold | −15% |
| `lot_milestone` | a lot clears a fresh round step | every 25% |
| `take_profit` / `stop_loss` | blended position P/L past threshold | +25% / −15% |
| `move` | absolute day move vs previous close | 3% |
| `drawdown` | price this far below its 3-month high | 10% |
| `sma_cross` | 20/50-day crossover within the last 10 sessions | — |
| `concentration` | one position exceeds this share of the portfolio | 20% |
| `cash_drag` | cash exceeds this share of the portfolio | 15% |

Every rule is evaluated for every instrument, **including the ones that don't fire** —
that is what makes `why` able to say "15.2 points away, needs €334.68".

Cooldowns stop a rule repeating on an unchanged fact. The first run establishes a
baseline silently rather than opening with a wall of alerts about things that have been
true for months.

## Safety

Four independent layers, in order of who has to fail for a trade to happen:

1. `sc login --local-read-only` — the CLI itself refuses writes.
2. `[trade_controls]` in `~/.config/scalable-cli/config.toml`.
3. `scripts/sc_client.py` — a denylist checked *before* the allowlist, so adding a
   trade command to the allowlist by accident is not enough to enable it. `trade` never
   reaches a subprocess.
4. `.claude/settings.json` — denies the commands at the harness level.

**Login and logout are deliberately asymmetric.** Logging in grants a brokerage session
and is never something the agent initiates — not even to recover from an expired token.
Logging out only ever reduces access, so it stays one command away.

Every brief and alert carries a badge stating the CLI session mode and the agent mode.
When the mode cannot be determined it reports `UNKNOWN`, never the reassuring answer.

## Scheduling

Intraday monitor (pure Python, no tokens):

```bash
sed "s|__PROJECT_DIR__|$PWD|g" launchd/com.scalable-agent.monitor.plist.template > ~/Library/LaunchAgents/com.scalable-agent.monitor.plist && launchctl load ~/Library/LaunchAgents/com.scalable-agent.monitor.plist
```

The daily brief is a scheduled Claude Code task invoking the `daily-brief` skill. It
must run locally — the keychain session is machine-bound, so a cloud routine cannot
reach `sc`.

## Development

```bash
cd tests && python3 -m unittest discover .
```

Stdlib only, no dependencies. Regenerate the deterministic chart fixtures with
`python3 tests/make_chart_fixtures.py`.

## Not investment advice

These are mechanical threshold rules over your own position data. They surface *"look
at this now"*, not *"this is correct"*.
