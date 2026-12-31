# Getting started

## Dependencies

| Dependency | Required for | How to get it |
|---|---|---|
| **Java 25 or newer** | Everything | [SDKMAN](https://sdkman.io): `sdk install java 26.0.2-amzn`, the version `bin/common.sh` pins. Any JDK 25+ works if you set `JAVA_HOME` yourself. Maven comes with the wrapper. |
| **Node.js 24.15 or newer** | Building the console | [nodejs.org](https://nodejs.org) or `brew install node`; `npm` comes with it |
| **Docker** | The test suite (Testcontainers) and the local MongoDB below | Docker Engine; on Linux add yourself to the `docker` group and log in again |
| **MongoDB** | All agent state | The Docker container below for trying it; a hosted cluster for real use. Required — there is no in-memory mode. |
| **Scalable Capital CLI (`sc`)** | Reading a real account (not needed for the offline run) | [github.com/ScalableCapital/scalable-cli](https://github.com/ScalableCapital/scalable-cli) |
| **Claude CLI (`claude`)** | Telegram answers and the researched briefs (optional) | [claude.ai/code](https://claude.ai/code) — requires a Claude subscription |
| **Telegram bot token + chat id** | Telegram alerts, chat and console codes (optional, but see the console below) | [Alerts → Telegram](alerts.md#telegram) |
| **`openssl`, `xxd`** | `bin/vapid-keys.sh`, for browser notifications (optional) | Usually present; `xxd` ships with `vim-common` |
| **`terminal-notifier`** | Desktop banners on macOS (optional; the channel ships off) | `brew install terminal-notifier` |

## Build it

```bash
git clone https://github.com/mmrs/agent-scalable.git
cd agent-scalable
. bin/common.sh            # sets JAVA_HOME to the pinned JDK; with another JDK 25+, export JAVA_HOME yourself
./mvnw package             # runs the tests, then builds target/agent-server-0.0.1-SNAPSHOT.jar
```

The test suite needs no broker session, but it does need a running Docker daemon: the
database-backed tests start MongoDB in a container and fail rather than skip when they
cannot. If it passes, everything below is a configuration problem rather than a build one.
(`./mvnw -DskipTests package` builds the jar alone.)

## Try it offline first

`demo/run.sh` does all of this in one go, console and sign-in included, on a simulated account. By
hand, for the server alone: start a local
MongoDB, then **launch from the repository root** — `secret/`, `playbooks/` and `output/` are
looked up from there:

```bash
docker run -d --rm -p 127.0.0.1:27017:27017 --name agent-mongo mongo:7.0.28

java -jar target/agent-server-0.0.1-SNAPSHOT.jar \
  --spring.profiles.active=dev \
  --agent.broker.fixtures=tests/fixtures \
  --agent.monitor.enabled=false \
  --agent.security.token=any-token-of-at-least-32-characters
```

With `agent.broker.fixtures` set, **no `sc` process is ever created** — the recorded
envelopes in `tests/fixtures/` are read instead. They are deterministic and contain no
real portfolio information, and the run uses its own `agent-scalable-fixtures` database.

- **Ports:** MCP on `8080`, the console on `7180`. If either is taken, add
  `--server.port=<n> --agent.console.port=<m>`.
- **Reach it from Claude Code** (the checked-in `.mcp.json` names the deployed server on 8721):

  ```bash
  claude mcp add --transport http scalable-dev http://127.0.0.1:8080/mcp \
    --header "Authorization: Bearer any-token-of-at-least-32-characters"
  ```

- **What healthy looks like:** `Instrument table ready` in the log, and `Registered tools: 29` —
  the two monitor tools drop out with the monitor off; a full run registers 31.
- **The console's pages** are built apart from `./mvnw`. Before packaging:

  ```bash
  (cd frontend && npm ci && npm run build)
  mkdir -p target/classes/static/console/app
  cp frontend/dist/* target/classes/static/console/app/
  ```

  `bin/deploy.sh` does this itself.
- **Signing in to the console in a fixture run** takes an email sender (`CONSOLE_EMAIL`,
  `CONSOLE_MAIL_USER`, `CONSOLE_MAIL_PASSWORD`): nothing is sent to Telegram while fixtures are read.
  `demo/run.sh` shows how to point it at a mail catcher instead of Gmail.

## Configure it

Secrets never go in the repository. Every one is declared in `application.yaml` as a bare
`${VARIABLE}` and supplied by `secret/dev.yaml` or `secret/prod.yaml`, which git ignores. Copy
the examples and fill them in; each key is explained inline:

```bash
cp secret/dev.yaml.example secret/dev.yaml     # development: ./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
cp secret/prod.yaml.example secret/prod.yaml   # the real account: bin/run-prod.sh
```

At least `MONGO_URI` and `AGENT_TOKEN` (the bearer token MCP clients send, 32 characters or
more) must be set before a profile starts.

Thresholds are not secrets: they live in the `settings` collection in MongoDB, one document per
key, seeded on first start from `src/main/resources/settings-seed.yaml`:

```yaml
agent:
  verdict:
    sell-profit-pct: 5.0      # up ≥ this % vs avg cost → SELL
    buy-dip-pct: -7.0         # down ≤ this % vs avg cost → BUY
    min-abs-gain: 25.0        # ignore a SELL worth less than this (€)
```

Change a value on the console's **Settings** page (below), not in the seed — see
[Settings in the database](configuration.md#settings-in-the-database) and
[Configuration](configuration.md) for the full reference and the profile split.

## Connect your account

`sc` 1.0.0 gates CLI access per account. Open the Scalable app, go to **Profile > Security >
Agentic Investing** and enable it there first; without that the sign-in below cannot complete.
That toggle is yours alone, as is everything on this page.

Authentication is always a supervised, human-initiated step. The agent will never sign in
on its own, not to set up and not to recover from an expired session. Run the command below
yourself, ask for it in a Claude Code session, send `/login` to the Telegram bot, or press
**Start a read-only sign-in** on the console's Session page: the `broker_sign_in_read_only` tool,
the bot's `/login` and the console start this same read-only sign-in and hand you its link, and
you finish it in your browser with your own credentials and MFA. A sign-in that is not
read-only, as one from a terminal without the flag, is flagged on the Session page and once in
Telegram.

```bash
sc login --local-read-only
```

The session this creates is written to `~/.config/scalable-cli/session.json` (mode 0600) and is
machine-bound. Repeat it when the session expires — or after replacing the `sc` binary, which
drops it — and the agent will say `NOT LOGGED IN` rather than guess.

One thing worth knowing: **no `sc` command reports the *scope* of a session.** The sign-in
prints `Local read-only mode is active for this session.` once, and the session file records
`mode: local_read_only`; every later command answers in an `{ok, command, data}` envelope that
says nothing about scope. That file is where the agent reads it, so signing in with the flag
above puts `🔐 READ-ONLY ✅` on chat replies and the deploy notice, and the mode on the console's
Session page — meaning the CLI was told to refuse writes and does, not that the broker narrowed
the token.

Sign in without it and nothing declares a scope, so the badge reads `UNKNOWN` rather than
guessing: a badge claiming read-only when nothing verified it is worse than no badge. Orders
are blocked by the command allow-list regardless of what the badge says.

## Run it for real

```bash
bin/run-prod.sh
```

Not `java -jar` directly: the script builds the PATH a supervised process never inherits
and exports `secret/prod.yaml` into the environment, without which the chat bridge
authenticates against nothing and reports the agent's own server as unreachable.

Once it works, hand it to a supervisor rather than a terminal — a run tied to a shell dies
with the shell. On Linux, install the user unit from `systemd/` ([Installation → The systemd
units](installation.md#the-systemd-units)), then ship every change with `bin/deploy.sh`: it tests, packages,
publishes the jar to `output/deploy/` and restarts the unit. `bin/rollback.sh` steps back to an
earlier jar.

One caution about reading the startup log: the Mongo driver connects lazily, so lines
logged while beans are wired do not prove the database answered. The markers that do are
the boot-tick ones — `Instrument table ready` fires only after the migrations and the
synchronous boot ticks have actually read and written the store. The full set of markers
a healthy launch shows is in [AGENTS.md](../AGENTS.md) under Deploying.

The monitor then runs itself on `agent.ingest.snapshot.cron` during market hours. There is no
scheduler to install: the JVM keeps its own time. The supervisor above only starts the
process and restarts it if it dies — supervision rather than timing.

## Open the console

The console is the agent's browser side: holdings, reports, transactions, the calendar, settings,
health, jobs, the broker session and browser notifications. It listens on `127.0.0.1:7100` (7180 on
the dev profile) and has no password: a six-digit code goes by email or to the Telegram chat.

1. Set `CONSOLE_EMAIL` in `secret/prod.yaml` (or `dev.yaml`) to the one address that may sign
   in. Empty refuses every sign-in.
2. A code has to reach you: either the Telegram bot (`TELEGRAM_BOT_TOKEN`, `TELEGRAM_CHAT_ID`) or
   a **dedicated** Gmail sender (`CONSOLE_MAIL_USER` and an App password in
   `CONSOLE_MAIL_PASSWORD`). With neither, the sign-in page waits for a code that never arrives.
3. Open `http://127.0.0.1:7100/` on the machine itself. That is all a first sign-in needs.
4. Optional — from a phone or anywhere else: publish port 7100, for example with Tailscale
   Funnel under the app's name ([Installation → Console from a phone](installation.md#console-from-a-phone-optional)), and set
   `CONSOLE_PUBLIC_URL` to the host's address, such as `https://<machine>.<tailnet>.ts.net` — the
   app's name (`/agent-scalable`) is added for you when the sign-in email's link is built.

Changing a setting or restarting the agent from the console asks for a code sent to
Telegram, so the Telegram bot is what makes the console more than read-only.

Once signed in, **Health → Setup** lists every optional part, on or off, and the secret that
turns each one on. Start there when something seems missing.

## Set up alerts (optional)

**Telegram** carries alerts and two-way questions, and its codes confirm every console change.
Create a bot, then set `TELEGRAM_BOT_TOKEN` and `TELEGRAM_CHAT_ID` in `secret/prod.yaml`; see
[Alerts → Setup](alerts.md#setup) for each step and [Telegram bot](bot.md) for the chat.

**Browser notifications**, on a computer or a phone: generate a key pair once and paste the three
lines it prints into `secret/prod.yaml`, editing the `mailto:` address in the third — without
`PUSH_VAPID_SUBJECT` the channel stays off:

```bash
bin/vapid-keys.sh
```

Restart, then turn notifications on from the console's **Profile** page in each browser that
should receive them. On an iPhone, add the console to the Home Screen first. See
[Alerts → Browser notifications](alerts.md#browser-notifications).

**Desktop banners** are the legacy offline channel, raised on the machine itself. They ship off
(`agent.alerts.desktop-kinds: []`); name kinds there on the Settings page to turn them on.

## Tell it how to write (optional)

How you want briefs framed — what to lead with, what to highlight — goes in plain language in
`ai-instructions/instructions.md`. Copy `ai-instructions/instructions.example.md` to start; your
copy stays out of git. Numbers never go there: thresholds are on the Settings page.

## Where its files go

Everything the agent generates is under `output/`, which git ignores: `output/logs/`,
`output/logos/` and `output/deploy/`, the published jars a service runs.
