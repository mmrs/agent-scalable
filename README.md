# Scalable Portfolio Monitoring Agent

A read-only monitor for [Scalable Capital](https://de.scalable.capital) accounts.
Gives each holding a single verdict — **SELL / BUY / HOLD** — from the blended average
cost the broker reports, watches your watchlist for price moves against the level you
first saw them at, and pushes alerts to your Mac and/or Telegram.

It never places or cancels an order. It never logs in on your behalf. It monitors and tells you.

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
[`sc` CLI](https://github.com/ScalableCapital/scalable-cli) are the only hard requirements.

## Documentation

Full documentation in [`docs/`](docs/index.md).

---

Not affiliated with or endorsed by Scalable Capital GmbH.
These are mechanical threshold verdicts, not investment advice. See [Legal & Disclaimer](docs/legal.md).
Licensed under the [MIT License](LICENSE).
