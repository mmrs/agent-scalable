# Scalable Portfolio Monitoring Agent

A read-only monitor for [Scalable Capital](https://de.scalable.capital) accounts.
Gives each holding a single verdict — **SELL / BUY / HOLD** — from the blended average
cost the broker reports, watches your watchlist for price moves against the level you
first saw them at, and pushes alerts to your Mac and/or Telegram.

It never places or cancels an order. It never logs in on your behalf. It monitors and tells you.

## Quick start

```bash
git clone https://github.com/mmrs/agent-scalable.git
cd agent-scalable && ./mvnw package

# No broker needed — try it against fixture data first:
java -jar target/agent-server-0.0.1-SNAPSHOT.jar \
  --agent.broker.fixtures=tests/fixtures \
  --agent.monitor.enabled=false

# Against your real account (after sc login --local-read-only):
./mvnw spring-boot:run
```

The agent is a Spring Boot MCP server — you talk to it through its tools, from Claude
or over Telegram, not through a command line. Java 25 and the
[`sc` CLI](https://github.com/ScalableCapital/scalable-cli) are the only hard requirements;
MongoDB is optional (state is kept in memory without it). See
[Getting started](docs/getting-started.md).

## What it looks like

Alerts on the phone, watch and desktop, the two-way Telegram chat, the earnings
digest and the rendered reports — all shown in [`demo/`](demo/README.md), built
entirely from fixture data.

## Documentation

Full documentation in [`docs/`](docs/index.md).

---

Not affiliated with or endorsed by Scalable Capital GmbH.
These are mechanical threshold verdicts, not investment advice. See [Legal & Disclaimer](docs/legal.md).
Licensed under a [Personal Use License](LICENSE) — personal, non-commercial use only; no redistribution.
