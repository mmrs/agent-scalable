# Scalable Portfolio Monitoring Agent

A read-only monitor for [Scalable Capital](https://de.scalable.capital) accounts.
Gives each holding a single verdict — **SELL / BUY / HOLD** — from the blended average
cost the broker reports, watches your watchlist for price moves against a rolling
anchor — the last level it told you about, so each alert reports the move since the
previous one — and pushes alerts to Telegram, your browser or phone, and/or the desktop.

It never places or cancels an order. It never logs in on your behalf. It monitors and tells you.

## What it does

- **Position-aware verdicts.** Every holding gets SELL / BUY / HOLD against *your* entry
  price — thresholds are global or per name, and a muted name reports as muted, never as calm.
- **Intraday monitoring** on a one-minute clock during market hours, with laddered re-alerts:
  a name that keeps moving speaks again only past progressively tighter gates.
- **Alerts where you are** — Telegram and browser notifications (a phone included), both
  redacted by design (percentages and prices, never share counts or amounts); desktop banners on
  macOS or Linux with full figures, the offline option that never leaves the machine.
- **Two-way Telegram chat**, answered by Claude running against the agent's own tools — every
  figure from the server, never from the model's memory.
- **Reports**: the daily portfolio brief with price-window changes, a market brief, and realized
  P&L from a FIFO ledger — with per-sale withheld tax and, since 08.2026, dividend and interest
  income with the broker's own gross/withheld figures. Each writes itself on its own weekday
  schedule — brief and market brief at 16:30 and 22:15, P&L every quarter hour — and each
  can be switched off; the researched brief and the market brief spend model tokens.
- **An earnings digest** for the names that report, on your calendar.
- **Reminders in your own words** — "wanted to buy near the earnings date" comes back as a
  card the trading day before the report (or an hour before the US close), with your note
  verbatim and a price snapshot. Created and stopped from chat; a moved reporting date or a
  late card says so on the card itself.
- **A web console** for the phone, installable on the Home Screen: reports, every transaction
  with filters, the settings (each change, and a restart for those that need one, confirmed with
  a Telegram code), the broker session and its read-only sign-in, live health with a setup
  checklist, jobs, browser notifications and an activity history. Passwordless sign-in by code,
  and walled off in code from the broker but for that one sign-in. See [the console](docs/console.md).
- **Everything asks the broker read-only** through the official `sc` CLI, and the trade history,
  prices and income it has seen are cached in MongoDB — which also makes the database itself
  queryable: ad-hoc questions ("what did I pay in tax in 2026?") need no report to exist.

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
digest, reminder cards, the rendered reports and the password-protected report browser — all shown in
[`demo/`](demo/README.md), built entirely from fixture data.

## Documentation

Full documentation in [`docs/`](docs/index.md).

---

Not affiliated with or endorsed by Scalable Capital GmbH.
These are mechanical threshold verdicts, not investment advice. See [Legal & Disclaimer](docs/legal.md).
Licensed under a [Personal Use License](LICENSE) — use and change it for yourself, personal and
non-commercial only; no redistribution and no commercial use. Forks and pull requests here are fine.
