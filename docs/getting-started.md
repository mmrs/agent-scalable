# Getting Started

## Dependencies

| Dependency | Required for | How to get it |
|---|---|---|
| **Python 3.10+** | Everything | Pre-installed on macOS/Linux; `sudo apt install python3` on WSL |
| **Scalable Capital CLI (`sc`)** | All broker reads | [github.com/ScalableCapital/scalable-cli](https://github.com/ScalableCapital/scalable-cli) |
| **Claude CLI (`claude`)** | Telegram bot (`./sc-agent chat`) | [claude.ai/code](https://claude.ai/code) — requires a Claude Pro/Max subscription |
| **macOS, Linux, or WSL** | Scheduler (`cron`) | Windows users: install WSL, then follow the Linux path |
| **`terminal-notifier`** | macOS banner alerts (optional) | `brew install terminal-notifier` |
| **Telegram bot token + chat id** | Telegram alerts and bot (optional) | [Alerts → Telegram setup](alerts.md#telegram-push-notifications) |

The Python standard library is the only runtime library used — no `pip install`, no virtual environment.

## Installation

Clone the repo and make the entry point executable:

```bash
git clone https://github.com/mmrs/agent-scalable.git
cd agent-scalable
chmod +x sc-agent
```

No virtual environment, no `pip install`. The project uses only the Python standard library.

## Try it offline first

Before connecting a real account you can explore the full UI against synthetic fixture data:

```bash
./sc-agent --offline status
./sc-agent --offline why AAPL
./sc-agent --offline report
./sc-agent --offline report pnl
```

Fixture data lives in `tests/fixtures/`. It is deterministic and contains no real
portfolio information.

## Connect your account

Authentication is always a supervised, human-initiated step. The agent will never
run `sc login` for you — not to set up, not to recover from an expired session.

Log in once in read-only mode:

```bash
sc login --local-read-only
```

The keychain session this creates is machine-bound. You only need to repeat it when
the session expires (the agent will tell you).

Then verify the connection:

```bash
./sc-agent status
```

You should see a green `SC SESSION  READ-ONLY` badge at the top.

## First-time configuration

Open `config/agent.toml`. The defaults are conservative but you will likely want to
adjust the verdict thresholds to match your own strategy:

```toml
[verdict]
sell_profit_pct = 7.0     # up ≥ this % vs avg cost → SELL
buy_dip_pct     = -10.0   # down ≤ this % vs avg cost → BUY
min_abs_gain    = 50.0    # ignore a SELL worth less than this (€)
```

See [Configuration](configuration.md) for the full reference.

## Set up alerts (optional)

To receive macOS banners, no extra setup is needed — alerts are enabled by default.

To receive Telegram push notifications on your phone, follow the steps in
[Alerts](alerts.md).

## Start the monitor (optional)

To run the agent automatically during market hours:

```bash
./sc-agent bot monitor start
```

This installs a cron entry (macOS and Linux/WSL alike). See
[Scheduling](scheduling.md) for the other bots (`telegram`, `calendar`) and the
fleet view (`./sc-agent bot`).
