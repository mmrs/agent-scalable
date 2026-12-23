# Documentation

A read-only portfolio monitoring agent for [Scalable Capital](https://de.scalable.capital),
built on the official [`sc` CLI](https://github.com/ScalableCapital/scalable-cli).

It gives each holding a single verdict — **SELL / BUY / HOLD** — from the blended average cost
the broker reports, watches your watchlist for price moves against a rolling anchor (the last
level it told you about), and pushes alerts to Telegram, your browsers and, optionally, the
desktop. It never places, cancels or modifies an order, and never signs in on your behalf: at
most it starts a read-only sign-in you asked for, which you finish yourself.

---

## Contents

### Get started

| Document | What it covers |
|---|---|
| [Getting started](getting-started.md) | Dependencies, building, a first run on fixtures, connecting your account |
| [Installation](installation.md) | The host build: what is installed, why, and the PATH traps |

### Use it

| Document | What it covers |
|---|---|
| [The console](console.md) | The web console: sign-in, every page, and the walls that keep it from the broker |
| [Alerts](alerts.md) | Telegram, browser notifications, desktop banners, and what each may carry |
| [Telegram bot](bot.md) | Two-way questions in Telegram, answered by Claude under the project's rules |
| [Commands](commands.md) | The 31 MCP tools and what each answers |
| [Earnings digest](earnings.md) | Who reports today and tomorrow, and how the last report moved the price |

### Configure

| Document | What it covers |
|---|---|
| [Configuration](configuration.md) | Every setting, the profiles, secrets, and per-holding overrides |
| [Chat wiring](chat-wiring.md) | What each chat child is given — registration, allow-list, PATH — and which file decides |

### Operate

| Document | What it covers |
|---|---|
| [Scheduling](scheduling.md) | The in-process schedules, the scheduled briefs, and how the server is supervised |
| [Usage stats](usage.md) | The per-day tally of CLI, API and HTTP calls the agent makes |
| [The Java MCP server](java-server.md) | What the server exposes and how it is configured |

### Reference

| Document | What it covers |
|---|---|
| [Safety model](safety.md) | How trading and signing in are blocked — the full trust chain |
| [Privacy](privacy.md) | Where data lives, what leaves your machine, and the redaction boundary |
| [Limitations](limitations.md) | What the agent does not do, and which figures can mislead |
| [Architecture](architecture.md) | A tour of the code, module responsibilities and design decisions |

### Project

| Document | What it covers |
|---|---|
| [Contributing](contributing.md) | Development setup, tests, fixtures and parity baselines |
| [Conventions](conventions.md) | How the code is shaped: layer naming, Spring Data, comments, tests |
| [Legal & Disclaimer](legal.md) | No investment advice, no affiliation, the licence |

---

## Why it exists

Built for personal use. Scalable Capital has price alerts, but they work at the ticker level — a
fixed price target with no awareness of your position. There is no built-in alert based on what
you paid, how far you are up or down, or when a holding crosses a threshold that means something
to you as the buyer.

This project fills that gap. It reads your holdings and average costs from the broker and
evaluates each one against thresholds you set. The verdict is per position, not per ticker: it
knows you bought Apple at €259, that it is now at €292, and that this puts you 12.8% above your
cost — past your sell line. Scalable's own price alert knows none of that.

## How you talk to it

The agent is a **Spring Boot MCP server**. There is no command line to type into: you ask it, in
Claude or over Telegram, and it reaches the portfolio through MCP tools; the console shows its
state in a browser. It began as a Python CLI, and moving to a server moved the safety rules from
prose into code: "never trade" is enforced by there being no trading tool to call, and a test
that enumerates the tool surface fails the build if one ever appears. The engine behind the
verdicts is held to the old implementation's output, character for character, by frozen parity
baselines.

---

## Repository layout

```
src/main/java/…/agent/
  broker/         the only code that runs `sc`; allow-listed reads and the read-only sign-in
  ingest/         the only layer that asks it: each dataset read on its cadence and stored
  engine/         the pure, deterministic rule engine and the FIFO ledger
  portfolio/      the snapshot and the daily price store
  income/         distributions, interest and tax bookings
  cash/           deposits and withdrawals, the cash-flow history, the projection
  market/         market data, logos, the earnings calendar
  reminders/      what you asked to be told, and when
  chat/           Telegram, both directions
  mcp/            the tools a host can call
  reports/        the reports, built from the stores as documents the console draws
  research/       the market and portfolio briefs a model wrote, one record per run
  schedule/       the in-process schedules
  console/        the web console and its sign-in
  push/           browser notifications (Web Push)
  activity/       the history of sign-ins, security events and agent changes
  transactions/   the console's read of the stored transactions
  holdings/       the console's read of stored prices and report dates
  jobs/           each scheduled job's runs, for the Jobs page
  health/         the process, host and database, for the Health page
  usage/          the outbound-call tally
  platform/       what differs per operating system, and the service restart
  security/       bearer token, loopback guard, prod database guard
  config/         every tunable, bound and validated; the settings store
  migration/      Mongock change units
frontend/                     the console's Angular front end, built into the jar
src/main/resources/
  application.yaml            protected settings, host paths, every declared secret variable
  settings-seed.yaml          defaults for every other tunable; the `settings` collection rules
  application-{dev,prod}.yaml
playbooks/                    how the AI answers each kind of question, read live
ai-instructions/              your standing brief instructions; only the example is tracked
secret/{dev,prod}.yaml        variable values only, git-ignored
systemd/                      the user units and every host customisation
tests/fixtures/               recorded broker envelopes; no real data
tests/baselines/              frozen outputs the engine is held to
output/                       everything generated, git-ignored:
  logs/                         daily server logs (prod)
  logos/                        the company logo cache
  deploy/                       published jars and the pointer prod runs
```

Java 25 or newer (SDKMAN; `bin/common.sh` pins the version) and Maven via the wrapper. The `sc` CLI
is the only external binary the agent needs, and it shells out to it for reads alone.
