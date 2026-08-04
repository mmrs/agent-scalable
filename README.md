# Scalable Portfolio Monitoring Agent

A read-only monitor for [Scalable Capital](https://de.scalable.capital) accounts.
Gives each holding a single verdict — **SELL / BUY / HOLD** — from the blended average
cost the broker reports, and pushes alerts to your Mac and/or Telegram.

It never places or cancels an order. It never logs in on your behalf. It monitors and tells you.

## Motivation

Built for personal use. Scalable Capital has price alerts, but they work at the
ticker level — a fixed price target, not your actual position. There is no built-in
way to get alerted based on what *you* paid, how much *you* are up or down, or when
a specific holding in *your* portfolio crosses a threshold that matters to you.

This project fills that gap: it reads your real holdings and average costs from the
broker and evaluates each one against thresholds you set. The result is a SELL/BUY/HOLD
verdict per position, not per ticker — and alerts that reflect your portfolio, not the
market in general.

## Quick start

```bash
git clone https://github.com/mmrs/agent-scalable.git
cd agent-scalable && chmod +x sc-agent

# No broker needed — try it against fixture data first:
./sc-agent --offline status

# Against your real account (after sc login --local-read-only):
./sc-agent status
```

No pip install, no virtual environment. Python 3.10+ and the
[`sc` CLI](https://github.com/ScalableCapital/scalable-cli) are the only requirements.

## Documentation

Full documentation lives in [`docs/`](docs/index.md):

| | |
|---|---|
| [Getting Started](docs/getting-started.md) | Installation, first run, connecting your account |
| [Configuration](docs/configuration.md) | `agent.toml` reference, secrets, per-holding overrides |
| [Commands](docs/commands.md) | Every CLI command with examples |
| [Alerts](docs/alerts.md) | macOS banners, Telegram setup, privacy model |
| [Scheduling](docs/scheduling.md) | Automated intraday monitoring |
| [Safety Model](docs/safety.md) | How trading and login are blocked |
| [Architecture](docs/architecture.md) | Codebase tour and design decisions |
| [Contributing](docs/contributing.md) | Dev setup, tests, PR conventions |
| [Limitations](docs/limitations.md) | What this tool does not do |
| [Legal & Disclaimer](docs/legal.md) | No investment advice, no affiliation, liability |

## Not investment advice

These are mechanical threshold verdicts over your own average cost. They surface
*"look at this now"*, not *"this is correct"*. See [Legal & Disclaimer](docs/legal.md).

---

Not affiliated with or endorsed by Scalable Capital GmbH.
Licensed under the [MIT License](LICENSE).
