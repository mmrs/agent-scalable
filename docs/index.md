# Documentation

A read-only portfolio monitoring agent for [Scalable Capital](https://de.scalable.capital),
built on top of the official [`sc` CLI](https://github.com/ScalableCapital/scalable-cli).

It gives each of your holdings a single verdict — **SELL / BUY / HOLD** — from the
blended average cost the broker reports, watches your watchlist for price moves against
a rolling anchor — the last level it told you about, not where you first saw it — and
pushes alerts to your desktop and/or Telegram.
It never places, cancels or modifies an order, and never signs in on your behalf: at most it
starts a read-only sign-in you asked for, which you finish yourself.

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

## What it is now: an MCP server

The agent began as a Python CLI (`./sc-agent`) and is now a **Spring Boot MCP server**.
That is not a reimplementation for its own sake — it moves the safety rules from prose
into code. Two of the four absolute rules used to be enforced by a Claude Code hook
and a permissions file, neither of which any other MCP host reads and neither of which
can be unit-tested. A third had no enforcement at all.

In the server, "never trade" is enforced by there being no trading tool to call, and a
test that enumerates the tool surface and fails if one ever appears.

**What this means for you day to day:** there is no CLI to type into. You ask the agent,
in Claude or over Telegram, and it reaches the portfolio through MCP tools. The engine
behind the verdicts is the same one, held to the previous implementation's output
character for character by frozen parity baselines.

---

## Contents

| Document | What it covers |
|---|---|
| [Getting started](getting-started.md) | Prerequisites, building the server, first run |
| [Installation](installation.md) | The host build: what is installed, why, and the PATH traps |
| [The console](console.md) | The web console: sign-in, its pages, and the walls that keep it from the broker |
| [The report browser](report-browser.md) | Reading the reports from another machine: login, sessions, addresses |
| [Configuration](configuration.md) | `application.yaml` reference, profiles, secrets, per-holding overrides |
| [The Java MCP server](java-server.md) | What it exposes, how it is configured, how it differs from the CLI |
| [Commands](commands.md) | The MCP tools and what each answers |
| [Alerts](alerts.md) | Desktop banners, Telegram, the redaction boundary |
| [Telegram bot](bot.md) | Two-way Telegram Q&A, answered by Claude Code under the project's skills and rules |
| [Chat wiring](chat-wiring.md) | What each chat child is given — registration, allow-list, PATH — and which file decides |
| [Earnings digest](earnings.md) | Who reports today/tomorrow + last trading day's move, no LLM |
| [Usage stats](usage.md) | Per-day tally of the cli / api / http calls the agent makes |
| [Scheduling](scheduling.md) | How the monitor runs, and how the server is supervised |
| [Safety model](safety.md) | How trading and login are blocked — the full trust chain |
| [Architecture](architecture.md) | Codebase tour, module responsibilities, design decisions |
| [Contributing](contributing.md) | Development setup, running tests, fixtures and parity baselines |
| [Conventions](conventions.md) | How the code is shaped: layer naming, Spring Data, comments, tests |
| [Limitations](limitations.md) | What the agent does not do, and which figures mislead |
| [Privacy](privacy.md) | Where data lives, what leaves your machine, and the redaction boundary |
| [Legal & Disclaimer](legal.md) | No investment advice, no affiliation, liability notice |

---

## Quick orientation

```
src/main/java/…/agent/
  broker/                     ← the only code that runs `sc`; allow-listed reads only
  engine/                     ← pure, deterministic rule engine
  portfolio/                  ← the snapshot and the daily price store
  income/                     ← distributions, interest, tax bookings
  market/                     ← market data, logos, the earnings calendar
  reminders/                  ← what you asked to be told, and when
  chat/                       ← Telegram, both directions
  mcp/                        ← the tools a host can call
  reports/                    ← the three rendered documents
  schedule/                   ← the eight in-process schedules
  migration/                  ← Mongock change units
src/main/resources/
  application.yaml            ← protected settings, host paths, every declared secret variable
  settings-seed.yaml          ← defaults for every other tunable; the `settings` collection rules
  application-{dev,prod}.yaml
secret/{dev,prod}.yaml        ← variable values only, git-ignored
tests/fixtures/               ← recorded broker envelopes; no real data
tests/baselines/              ← frozen outputs the port is held to
output/                       ← index.html, and each report kind in its own folder (git-ignored)
data/                         ← logo cache, daily server logs (git-ignored)
```

Java 25 and Maven, both via the wrapper — no global install. The `sc` CLI is the only
external binary, and the agent shells out to it for reads alone.
