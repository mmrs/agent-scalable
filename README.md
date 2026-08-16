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

# No broker needed — try it against fixture data first. A MongoDB has to be
# running; fixture runs write to <database>-fixtures, never to live state.
docker run -d --rm -p 27017:27017 --name agent-mongo mongo:7.0.28

java -jar target/agent-server-0.0.1-SNAPSHOT.jar \
  --spring.profiles.active=dev \
  --agent.broker.fixtures=tests/fixtures \
  --agent.monitor.enabled=false \
  --agent.security.token=any-token-of-at-least-32-characters

# Against your real account (after sc login --local-read-only). The profile is
# required, and dev expects a MongoDB already running on localhost:27017.
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

The agent is a Spring Boot MCP server — you talk to it through its tools, from Claude
or over Telegram, not through a command line. Java 25 and the
[`sc` CLI](https://github.com/ScalableCapital/scalable-cli) are the only hard requirements;
MongoDB is required — the agent keeps no state of its own, so a launch without one stops at
startup rather than running stateless. See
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
