# Scalable Portfolio Monitoring Agent

A read-only monitor for a [Scalable Capital](https://de.scalable.capital) account. It gives each
holding a single verdict — **SELL / BUY / HOLD** — against what *you* paid, watches your
watchlist for moves, and tells you on Telegram, in your browser or on your phone.

It never places, cancels or modifies an order, and it never signs in on its own. It watches and
it tells you.

## What it looks like

![The agent in use: console, Telegram alerts and chat, reports](demo/showcase.gif)

Telegram alerts and chat, the reports and the console, all built from a simulated
account — no real figures. Every screen, desktop and phone, is in [`demo/`](demo/README.md).

Company names and logos are trademarks of their respective owners, shown only to identify the
instruments; no affiliation or endorsement. Logos from [Parqet](https://parqet.com).

## Features

**Monitoring**

- **Position-aware verdicts.** Every holding is judged against your own average cost, with
  global or per-holding sell and buy lines. A muted holding reports as muted, never as calm.
- **Intraday monitoring** every minute during market hours, with laddered re-alerts: a holding
  that keeps moving speaks again only past progressively tighter gates.
- **Watchlist moves** against a rolling anchor, so each alert reports the move since the last.
- **Earnings digest** for the names you hold or watch: who reports today, and how the last report
  moved the price.
- **Reminders in your own words** — "wanted to buy near the earnings date" comes back as a card
  before the report, with your note verbatim and a price snapshot.

**Where you hear about it**

- **Telegram** alerts and two-way chat, answered by Claude against the agent's own tools: every
  figure comes from the server, never from the model's memory. `/login` starts the read-only
  broker sign-in when the session runs out.
- **Browser notifications** (Web Push) in every browser you turn them on in, an iPhone included
  once the console is added to the Home Screen.
- **Desktop banners**, the legacy offline channel: raised on the machine itself, never leaving it.
- Telegram and browser messages are redacted by design — percentages and prices, never share
  counts or amounts.

**Reports**

- The portfolio overview, a portfolio brief of news on your holdings, a market brief, realized
  P&L from a FIFO ledger with withheld tax and income, trading volume, cash flow, a projection, the alert journal and the earnings reaction.
- They are pages of the console, built from the stored data each time one is opened. The two
  briefs are researched by a model on weekday schedules and every run is kept, failed ones with
  their reason.

**The console**

A web app for the phone and the desktop, installable as an app on either, with passwordless sign-in
by a code sent to email or Telegram:

- **Holdings** (prices, charts and report dates per name), **Reports**, **Transactions** (every
  stored trade, deposit, dividend, interest, tax and fee row, with filters) and a **Calendar** of
  earnings dates and reminders. An open page updates when new data is stored.
- **Settings**, grouped, each saved in place after a Telegram code; live settings apply at once,
  the rest after **Restart the agent**, itself behind a code.
- **Session**: the broker sign-in, whether it is read-only, and a button that starts the
  read-only sign-in. A sign-in that is not read-only is flagged here and in Telegram.
- **Health**, **Jobs**, **Activity** and **Profile** (signed-in devices, browser notifications).

See [the console](docs/console.md).

**Read-only by construction**

- Every broker read goes through the official `sc` CLI. There is no trading tool to call, a test
  fails the build if one appears, and a command guard and a hook refuse trading and sign-in verbs
  before any process starts. See [the safety model](docs/safety.md).
- One layer reads the broker, on schedules you set, and stores what it read in MongoDB. Pages,
  chat and reports answer from there and say how old the data is, so opening a page never costs a
  broker call.

## Quick start

See the whole agent, console included, on a simulated account. No Scalable account, no Telegram and no
secrets needed:

```bash
git clone https://github.com/mmrs/agent-scalable.git
cd agent-scalable
demo/run.sh
```

The first run builds the Angular front end and the Java server, then starts MongoDB and a mail
catcher in Docker. When it is ready:

1. Open the console at **http://127.0.0.1:7180** and ask for a code as `demo@example.com`, by email.
2. Read the code at **http://127.0.0.1:8025**, where the demo's mail lands instead of a real inbox.
3. Ctrl-C stops everything and removes the containers. `demo/run.sh --build` builds again after a change.

It needs Java 25 or newer (`sdk install java 26.0.2-amzn`, or your own `JAVA_HOME`), Node.js 24.15
or newer, and Docker.

| Part | Where | Address in the demo |
|---|---|---|
| Server: monitor, alerts, MCP tools | `src/`, Java and Spring Boot | `http://127.0.0.1:8080/mcp` |
| Console: the web app | `frontend/`, Angular, built into the same jar | `http://127.0.0.1:7180` |
| Database | MongoDB | `127.0.0.1:27018` |

To run the server alone, or build each part by hand, see [Getting
started](docs/getting-started.md#try-it-offline-first).

### With your own account

A real account also needs a MongoDB of your own and the [`sc`
CLI](https://github.com/ScalableCapital/scalable-cli).

1. **Secrets.** Copy `secret/prod.yaml.example` to `secret/prod.yaml`; fill in `MONGO_URI` and
   `AGENT_TOKEN`.
2. **Your account.** Switch CLI access on in the Scalable app, then sign in yourself, read-only:
   [Connect your account](docs/getting-started.md#connect-your-account).
3. **A Telegram bot.** Two minutes with @BotFather, step by step in [Alerts →
   Setup](docs/alerts.md#setup). It carries the alerts, and the codes that confirm console changes.
4. **Start it.** [Run it for real](docs/getting-started.md#run-it-for-real), then hand it to systemd
   so it survives a restart.
5. **The console.** Set `CONSOLE_EMAIL` and [open it](docs/getting-started.md#open-the-console) on
   the machine itself.
6. **From anywhere, if you like.** [Publish the console](docs/installation.md#console-from-a-phone-optional)
   and add it to your Home Screen.

Only steps 1, 2 and 4 are needed for the monitor to run. Afterwards **Health → Setup** in the
console lists what is on, what is off, and the secret that turns each part on.

## Documentation

| | |
|---|---|
| [Getting started](docs/getting-started.md) | Build, first run, connect your account, the console, alerts |
| [The console](docs/console.md) | Sign-in, every page, and what it can never do |
| [Alerts](docs/alerts.md) | Telegram, browser notifications, desktop banners |
| [Configuration](docs/configuration.md) | Every setting, profiles and secrets |
| [Safety model](docs/safety.md) | How trading and signing in are blocked |
| [Privacy](docs/privacy.md) | Where data lives and what leaves the machine |
| [All documentation](docs/index.md) | The full index |

## Where things live

| Folder | What it holds |
|---|---|
| `output/` | Everything the agent generates, git-ignored: `logs/`, `logos/`, `deploy/` |
| `secret/` | Your secrets, git-ignored; `*.yaml.example` shows each one |
| `ai-instructions/` | How you want briefs written; copy the example, your copy stays out of git |
| `playbooks/` | How the AI answers each kind of question |

---

Not affiliated with or endorsed by Scalable Capital GmbH. These are mechanical threshold verdicts,
not investment advice. See [Legal & Disclaimer](docs/legal.md).

Licensed under a [Personal Use License](LICENSE): use and change it for yourself, personal and
non-commercial only; no redistribution and no commercial use. Forks and pull requests here are fine.
