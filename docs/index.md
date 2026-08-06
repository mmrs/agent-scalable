# Documentation

A read-only portfolio monitoring agent for [Scalable Capital](https://de.scalable.capital),
built on top of the official [`sc` CLI](https://github.com/ScalableCapital/scalable-cli).

It gives each of your holdings a single verdict — **SELL / BUY / HOLD** — from the
blended average cost the broker reports, watches your watchlist for price moves against
the level you first saw them at, and pushes alerts to your Mac and/or Telegram.
It never places, cancels or modifies an order, and never logs in on your behalf.

---

## Motivation

Built for personal use. Scalable Capital has price alerts, but they work at the
ticker level — a fixed price target with no awareness of your position. There is no
built-in alert based on what you paid, how much you are up or down, or when a specific
holding in your portfolio crosses a threshold that is meaningful to you as the buyer.

This project fills that gap. It reads your real holdings and average costs directly
from the broker and evaluates each one against thresholds you set. The verdict is
per position, not per ticker: it knows you bought Apple at €259, that it is now at
€292, and that this puts you 12.8% above your cost — past your configured sell line.
Scalable's own price alert does not know any of that.

The agent was later extended with scheduled intraday monitoring, Telegram push
notifications, and a realized P/L report — but the core motivation remains the same:
portfolio-aware alerts based on your own entry prices.

---

## Contents

| Document | What it covers |
|---|---|
| [Getting Started](getting-started.md) | Prerequisites, installation, first run |
| [Configuration](configuration.md) | `config/agent.toml` reference, secrets, per-holding overrides |
| [Commands](commands.md) | Every CLI command with examples and flags |
| [Alerts](alerts.md) | macOS banners, Telegram bot setup, privacy model |
| [Telegram bot](bot.md) | Two-way Telegram Q&A, answered by Claude Code under the project's skills and rules |
| [Earnings digest](earnings.md) | Who reports today/tomorrow + last trading day's move, no LLM |
| [Usage stats](usage.md) | Per-day tally of the cli / api / http calls the agent makes, per feature and in total |
| [Scheduling](scheduling.md) | How every bot (monitor, telegram, calendar) gets started, stopped, and scheduled on macOS and Linux/WSL |
| [Safety Model](safety.md) | How trading and login are blocked — the full trust chain |
| [Architecture](architecture.md) | Codebase tour, module responsibilities, design decisions |
| [Contributing](contributing.md) | Development setup, running tests, fixture generation, PR conventions |
| [Limitations](limitations.md) | Honest list of what this tool does not do |
| [Privacy](privacy.md) | Where data lives, what leaves your machine, and the redaction boundary |
| [Legal & Disclaimer](legal.md) | No investment advice, no affiliation, liability notice |

---

## Quick orientation

```
sc-agent            ← CLI entry point (one file, no install)
scripts/            ← all logic, grouped by domain: core, broker, engine,
                      market, chat, reports, runners (see Architecture)
config/agent.toml   ← single source of truth for every tunable
config/secrets.toml ← credentials only (git-ignored; see secrets.toml.example)
tests/              ← stdlib unittest; fixtures are synthetic, no real data
output/             ← generated HTML reports (git-ignored)
data/               ← snapshots, cooldown state, logo cache (git-ignored)
```

The project has **no runtime dependencies beyond the Python standard library** and the
`sc` CLI. No pip install, no virtual environment required.
