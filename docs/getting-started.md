# Getting Started

## Dependencies

| Dependency | Required for | How to get it |
|---|---|---|
| **Java 25** | Everything | `brew install openjdk@25`, or any JDK 25 build. Maven comes with the wrapper. |
| **Scalable Capital CLI (`sc`)** | All broker reads | [github.com/ScalableCapital/scalable-cli](https://github.com/ScalableCapital/scalable-cli) |
| **MongoDB** | All agent state | Local for development; a hosted cluster for real use. Required — the agent has no in-memory mode, so it will not start without one. |
| **Claude CLI (`claude`)** | Telegram answers | [claude.ai/code](https://claude.ai/code) — requires a Claude subscription |
| **`terminal-notifier`** | Desktop banners on macOS (optional) | `brew install terminal-notifier` |
| **Telegram bot token + chat id** | Telegram alerts and Q&A (optional) | [Alerts → Telegram setup](alerts.md#telegram-push-notifications) |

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
and from the wrong directory the reports land somewhere `list_reports` will not look.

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

Authentication is always a supervised, human-initiated step. The agent will never run
`sc login` for you — not to set up, not to recover from an expired session.

```bash
sc login --local-read-only
```

The keychain session this creates is machine-bound. Repeat it when the session expires;
the agent will say `NOT LOGGED IN` rather than guess.

One thing worth knowing: `sc` does not always report the *scope* of a session. When it
does not, every artifact is stamped `SC SESSION UNKNOWN` rather than `READ-ONLY`. That
is deliberate — a badge claiming read-only when nothing verified it is worse than no
badge. Orders are blocked by the command allow-list regardless of what the badge says.

## Configure it

Thresholds live in `src/main/resources/application.yaml`:

```yaml
agent:
  verdict:
    sell-profit-pct: 5.0      # up ≥ this % vs avg cost → SELL
    buy-dip-pct: -10.0        # down ≤ this % vs avg cost → BUY
    min-abs-gain: 50.0        # ignore a SELL worth less than this (€)
```

Credentials do **not** go there. Every secret is declared in `application.yaml` as a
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

Two lines in the startup log are worth reading rather than skimming:

- `Alert state is persisted to MongoDB` says the repository is the database-backed one.
  It does **not** say the database answered — it appears verbatim against a hostname
  that does not resolve, because the driver connects lazily.
- `Retention: usage_events expires after 90 days.` **does** mean the database answered,
  because applying that index is the first operation that actually talks to it.

The monitor then runs itself on the configured interval during market hours. There is no
scheduler to install: the JVM keeps its own time. The supervisor above only starts the
process and restarts it if it dies — supervision rather than timing.

## Set up alerts (optional)

Desktop banners need no setup; they are raised whenever a cycle announces something, and
they do not depend on Telegram being configured. For Telegram push notifications and
two-way questions, follow [Alerts](alerts.md) and [Telegram bot](bot.md).
