# Installation

What is on the machine this agent runs on, how it got there, and which parts are load-bearing.

[Getting started](getting-started.md) is the short path to a running server. This page is the
longer one: it records the actual host build, so a replacement machine can be brought to the
same state without rediscovering the parts that are easy to get wrong.

The host was rebuilt on **15 August 2026**, moving off WSL onto native Ubuntu. Everything below
was installed during or after that migration.

---

## The host

| | |
|---|---|
| OS | Ubuntu 26.04 LTS, kernel 7.0.0 |
| Login shell | zsh 5.9.2 (Homebrew), with oh-my-zsh |
| Package managers | Homebrew 6.0.17 (`/home/linuxbrew/.linuxbrew`), apt, SDKMAN |

**Homebrew is the default choice** for anything it has a formula for. apt is used where brew
cannot help — a system service such as the Docker engine — and SDKMAN owns the JDK because it
handles multiple versions better than either.

---

## The toolchain

| Tool | Version | Installed via | Needed for |
|---|---|---|---|
| **JDK** | 26.0.2-amzn | SDKMAN | Everything. The build targets Java 25 (`<java.version>25</java.version>`), so a newer JDK compiles against the older release — that is expected, not drift. |
| **Maven** | 3.9.11, wrapper only | `./mvnw` downloads it | The build. There is deliberately **no system `mvn`**; the wrapper pins the version. |
| **`sc` CLI** | 1.0.0 | manual, `~/.local/bin` | Every broker read. Not on brew *here* — the `ScalableCapital/tap` formula is macOS-only, so Linux installs by hand. Replacing the binary drops the stored session, so an upgrade always costs a supervised sign-in — see [Connect your account](getting-started.md). |
| **`claude` CLI** | 2.1.224 | Homebrew | The Telegram chat backend answers by running `claude -p`. |
| **Docker engine** | 28.5.2, service enabled | apt (Docker's own repo) | The test suite and the local dev database. |
| **mongosh** | 2.10.0 | apt | Inspecting Atlas and local databases by hand. |
| **MongoDB Compass** | 1.49.14 | apt | Optional GUI for the same. |
| **git** | 2.53.0 | apt | — |
| **node** | 26.7.0 | Homebrew | Tooling only; the server itself needs none. |
| **python3** | 3.14.7 | Homebrew / pyenv | Hooks — `hooks/block-trading.py` runs on every Bash command. |
| **openspec** | 1.9.0 | npm, global | Optional; backs the `opsx` skills. Not a brew formula — `npm i -g @fission-ai/openspec` links it into Homebrew's node prefix, which is why it sits under `/home/linuxbrew`. |

**There is no MongoDB server installed locally.** `mongosh` is a client. The dev database runs
as a container (see below), and production is Atlas.

---

## Docker is not optional

Two things depend on it, and both fail loudly rather than quietly:

- **The test suite.** Database-backed tests start MongoDB with Testcontainers and **fail** when
  the daemon is absent — `no test database: Docker has to be running for the database-backed
  tests`. They used to skip, which left the durability guarantees unverified while the build
  stayed green.
- **The dev profile.** It expects MongoDB on `localhost:27017`, started by hand:

```bash
docker run -d --rm -p 27017:27017 --name agent-mongo mongo:7.0.28
```

Docker Desktop is **not** needed on native Linux — that was a WSL constraint. The engine runs as
a system service and Testcontainers talks to `/var/run/docker.sock` directly. The user must be in
the `docker` group (`sudo usermod -aG docker $USER`, then log out and back in).

---

## PATH is the thing that breaks

The server is launched from a **non-login shell**, so nothing sources the profile and `PATH` has
to be built explicitly. `bin/run-prod.sh` does this, and the reason it lives in the repository
rather than in someone's home directory is that each missing entry fails as a *different and
misleading* symptom:

| Missing from PATH | Symptom | What it looks like |
|---|---|---|
| `~/.local/bin` (`sc`) | Every broker read fails | "CLI NOT INSTALLED ⛔", suggesting a reinstall — when the CLI is installed and the session is valid |
| Homebrew (`claude`) | Chat consumes questions and answers nothing | Silence, with no error logged |
| SDKMAN (`java`) | Nothing starts | — |

Secrets must be exported as **real environment variables**, not left as Spring properties:
`.mcp.json` expands `${AGENT_TOKEN}` from the OS environment, so without the export the spawned
`claude` sends an empty bearer and reports the agent's own MCP server as unreachable. Spring is
satisfied either way, which is what hides it.

---

## Verifying a fresh host

```bash
./mvnw test
```

Needs Docker and no broker session. Then, without touching the real account:

```bash
docker run -d --rm -p 27017:27017 --name agent-mongo mongo:7.0.28

java -jar target/agent-server-0.0.1-SNAPSHOT.jar \
  --spring.profiles.active=dev \
  --agent.broker.fixtures=tests/fixtures \
  --agent.monitor.enabled=false \
  --agent.security.token=any-token-of-at-least-32-characters
```

A fixture run writes to `agent-scalable-fixtures`, never to live state — enforced for every
launch by `FixtureDatabaseEnvironmentPostProcessor`, so a forgotten flag cannot reach the real
database.

---

## The systemd units

All three user units live in `systemd/` and are tracked here. What is under
`~/.config/systemd/user/` is a **symlink to each**, so there is one copy of every unit and
no second file to keep in step — edit here, `systemctl --user daemon-reload`, done.

| Unit | What it runs |
|---|---|
| `agent-scalable.service` | `bin/run-prod.sh` — the account monitor |
| `agent-reports.service` | `bin/report-server.py` — the report browser |
| `claude-remote.service` | the Remote Control tmux session, ordered after the agent |

Installing them on a fresh host is the symlink plus an enable:

```bash
for u in agent-scalable agent-reports claude-remote; do
  ln -sf "$PWD/systemd/$u.service" ~/.config/systemd/user/$u.service
done
systemctl --user daemon-reload
systemctl --user enable --now agent-scalable agent-reports claude-remote
loginctl enable-linger "$USER"      # so they start at boot with nobody logged in
```

A symlinked unit file is ordinary to systemd, but it does mean **moving or deleting this
repository breaks all three**, along with the absolute paths inside them.

## The report browser

`agent-reports.service` runs `bin/report-server.py`, which serves `output/` behind a login on
port 7000, on the LAN and the tailnet. Everything about it — addresses, credentials, sessions,
sign-out — is in [The report browser](report-browser.md).

Moving this repository breaks the symlink and the two absolute paths in the unit.

---

## Known host quirks

- **Closing the lid suspends the machine**, which freezes the agent rather than killing it: the
  process survives, but monitor cycles and Telegram polls stop for the duration. `logind`'s
  defaults apply; a drop-in under `/etc/systemd/logind.conf.d/` changes it.
- **Snap applications refuse signals** from some confined AppArmor labels even as root. Stop
  their systemd scope instead of signalling the process.
- **The MongoDB MCP server** is the capability behind ad-hoc questions — see
  [Commands](commands.md#asking-the-database-directly). `mongosh` remains the fallback.
