# Getting started

## Dependencies

| Dependency | Required for | How to get it |
|---|---|---|
| **Java 25 or newer** | Everything | `brew install openjdk@25`, or any JDK 25+ build (this host runs 26). Maven comes with the wrapper. |
| **Scalable Capital CLI (`sc`)** | All broker reads | [github.com/ScalableCapital/scalable-cli](https://github.com/ScalableCapital/scalable-cli) |
| **MongoDB** | All agent state | Local for development; a hosted cluster for real use. Required — the agent has no in-memory mode, so it will not start without one. |
| **Claude CLI (`claude`)** | Telegram answers | [claude.ai/code](https://claude.ai/code) — requires a Claude subscription |
| **`terminal-notifier`** | Desktop banners on macOS (optional; the channel ships off) | `brew install terminal-notifier` |
| **Telegram bot token + chat id** | Telegram alerts and Q&A (optional) | [Alerts → Telegram](alerts.md#telegram) |

## Build it

```bash
git clone https://github.com/mmrs/agent-scalable.git
cd agent-scalable
./mvnw test
```

The test suite needs no broker session, but it does need a running Docker daemon: the
database-backed tests start MongoDB in a container and fail rather than skip when they
cannot. If it passes, everything below is a configuration problem rather than a build one.

## Try it offline first

Before connecting a real account, run the server against synthetic fixtures. **Launch
from the repository root**, not from the application: the report output directory is relative,
and from the wrong directory the reports land somewhere `report_list` will not look.

```bash
java -jar target/agent-server-0.0.1-SNAPSHOT.jar \
  --spring.profiles.active=dev \
  --agent.broker.fixtures=tests/fixtures \
  --agent.monitor.enabled=false \
  --agent.security.token=any-token-of-at-least-32-characters
```

With `agent.broker.fixtures` set, **no `sc` process is ever created** — the recorded
envelopes in `tests/fixtures/` are read instead. They are deterministic and contain no
real portfolio information.

## Connect your account

`sc` 1.0.0 gates CLI access per account. Open the Scalable app, go to **Profile > Security >
Agentic Investing** and enable it there first; without that the sign-in below cannot complete.
That toggle is yours alone, as is everything on this page.

Authentication is always a supervised, human-initiated step. The agent will never sign in
on its own, not to set up and not to recover from an expired session. Run the command below
yourself, ask for it in a Claude Code session, or send `/login` to the Telegram bot: the
`broker_sign_in_read_only` tool and the bot's `/login` start this same read-only sign-in and
hand you its link, and you finish it in your browser with your own credentials and MFA.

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
above stamps `SC SESSION READ-ONLY` on every report, and `🔐 READ-ONLY ✅` on chat replies and the
deploy notice — meaning the CLI was told to refuse writes and does, not that the broker narrowed
the token.

Sign in without it and nothing declares a scope, so the badge reads `UNKNOWN` rather than
guessing: a badge claiming read-only when nothing verified it is worse than no badge. Orders
are blocked by the command allow-list regardless of what the badge says.

## Configure it

Thresholds live in the `settings` collection in MongoDB, one document per key, seeded
on first start from `src/main/resources/settings-seed.yaml`:

```yaml
agent:
  verdict:
    sell-profit-pct: 5.0      # up ≥ this % vs avg cost → SELL
    buy-dip-pct: -7.0         # down ≤ this % vs avg cost → BUY
    min-abs-gain: 25.0        # ignore a SELL worth less than this (€)
```

Change a value on the console's **Settings** page (below), not in the seed — see
[Settings in the database](configuration.md#settings-in-the-database). Credentials do **not**
go there. Every secret is declared in `application.yaml` as a
bare `${VARIABLE}` and supplied by `secret/dev.yaml` or `secret/prod.yaml`, which are
git-ignored:

```bash
cp secret/dev.yaml.example secret/dev.yaml
```

See [Configuration](configuration.md) for the full reference and the profile split.

## Run it for real

```bash
bin/run-prod.sh
```

Not `java -jar` directly: the script builds the PATH a supervised process never inherits
and exports `secret/prod.yaml` into the environment, without which the chat bridge
authenticates against nothing and reports the agent's own server as unreachable.

Once it works, hand it to a supervisor rather than a terminal — a run tied to a shell
dies with the shell. See [Scheduling](scheduling.md); on this machine that is already
done, and the deployed form is in [CLAUDE.md](../CLAUDE.md).

One caution about reading the startup log: the Mongo driver connects lazily, so lines
logged while beans are wired do not prove the database answered. The markers that do are
the boot-tick ones — `Instrument table ready` fires only after the seed migration and the
synchronous boot ticks have actually read and written the store. The full set of markers
a healthy launch shows is in [CLAUDE.md](../CLAUDE.md) under Deploying.

The monitor then runs itself on the configured interval during market hours. There is no
scheduler to install: the JVM keeps its own time. The supervisor above only starts the
process and restarts it if it dies — supervision rather than timing.

## Open the console

The console is the agent's browser side: reports, transactions, settings, health, jobs, the
broker session and browser notifications. It listens on `127.0.0.1:7100` (7180 on the dev
profile) and has no password: a six-digit code goes by email or to the Telegram chat.

1. Set `CONSOLE_EMAIL` in `secret/prod.yaml` to the one address that may sign in.
2. For codes by email, add a **dedicated** Gmail sender: `CONSOLE_MAIL_USER` and an App
   password in `CONSOLE_MAIL_PASSWORD`. Without it, codes go to Telegram only.
3. To reach it from a phone, publish port 7100 (this host uses Tailscale Funnel, see
   [Installation](installation.md)) and set `CONSOLE_PUBLIC_URL` to that address.

Changing a setting or restarting the agent from the console asks for a code sent to
Telegram, so the Telegram bot is what makes the console more than read-only.

Once signed in, **Health → Setup** lists every optional part, on or off, and the secret that
turns each one on. Start there when something seems missing.

## Set up alerts (optional)

Desktop banners need no setup beyond turning the channel on — it ships off
(`agent.alerts.desktop-kinds: []`), since Telegram carries the same kinds. For
Telegram push notifications and two-way questions, follow [Alerts](alerts.md) and
[Telegram bot](bot.md).

For notifications in the browser, on a computer or a phone, generate a key pair once and paste
the lines it prints into `secret/prod.yaml`:

```bash
bin/vapid-keys.sh
```

Restart, then turn notifications on from the console's **Profile** page in each browser that
should receive them. On an iPhone, add the console to the Home Screen first. See
[Alerts → Browser notifications](alerts.md).
