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
| Login shell | zsh 5.9.3 (Homebrew), with oh-my-zsh |
| Package managers | Homebrew 7.0.21 (`/home/linuxbrew/.linuxbrew`), apt, SDKMAN |
| Remote access | Tailscale (apt), with Tailscale SSH on: `sudo tailscale set --ssh`. No sshd |

**Homebrew is the default choice** for anything it has a formula for. apt is used where brew
cannot help — a system service such as the Docker engine — and SDKMAN owns the JDK because it
handles multiple versions better than either.

---

## The toolchain

| Tool | Version | Installed via | Needed for |
|---|---|---|---|
| **JDK** | 26.0.2-amzn | SDKMAN | Everything. The build targets Java 25 (`<java.version>25</java.version>`), so a newer JDK compiles against the older release — that is expected, not drift. |
| **Maven** | 3.9.11, wrapper only | `./mvnw` downloads it | The build. There is deliberately **no system `mvn`**; the wrapper pins the version. |
| **`sc` CLI** | 1.1.0 | manual, `~/.local/bin` | Every broker read. Not on brew *here* — the `ScalableCapital/tap` formula is macOS-only, so Linux installs by hand. The upgrade to 1.1.0 kept the stored session; if one is lost, sign in again — see [Connect your account](getting-started.md). |
| **`claude` CLI** | 2.1.358 | Homebrew, `claude-code@latest` | The Telegram chat backend answers by running `claude -p`. |
| **Docker engine** | 28.5.2, service enabled | apt (Docker's own repo) | The test suite and the local dev database. |
| **mongosh** | 2.10.0 | apt | Inspecting Atlas and local databases by hand. |
| **MongoDB Compass** | 1.49.14 | apt | Optional GUI for the same. |
| **git** | 2.56.1 | Homebrew | — |
| **node** | 26.15.1 | Homebrew | `npm` builds the console's front end into the jar at a deploy. The running server needs none. |
| **python3** | 3.15.3 | Homebrew / pyenv | Hooks — `hooks/block-trading.py` runs on every Bash command. |
| **openspec** | 2.4.1 | brew | Optional development tooling, not needed to build or run the agent; backs the `openspec-*` skills used to plan changes (in `.agents/skills/`, linked from `.claude/skills/`; chat is given only the playbook skills). `brew install openspec`; `openspec update` in the repo refreshes the generated skills. |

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
. bin/common.sh
./mvnw package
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

The user units live in `systemd/` and are tracked here. What is under
`~/.config/systemd/user/` is a **symlink to each**, so there is one copy of every unit and
no second file to keep in step — edit here, `systemctl --user daemon-reload`, done.

| Unit | What it runs |
|---|---|
| `agent-scalable.service` | `bin/run-prod.sh` — the account monitor |
| `claude-remote.service` | the Remote Control tmux session, ordered after the agent |
| `agent-backup.timer`, `agent-backup.service` | `bin/backup-db.sh` — the daily database backup |

The agent's unit assumes the clone at `~/workspace/agent-scalable` (`WorkingDirectory=` in
`systemd/agent-scalable.service`); clone there, or edit that line. Installing them on a fresh host
is the symlink plus an enable:

```bash
for u in agent-scalable.service claude-remote.service agent-backup.service agent-backup.timer; do
  ln -sf "$PWD/systemd/$u" ~/.config/systemd/user/$u
done
systemctl --user daemon-reload
systemctl --user enable --now agent-scalable claude-remote agent-backup.timer
loginctl enable-linger "$USER"      # so they start at boot with nobody logged in
```

Chat and the researched briefs can run on a long-lived Claude Code token: put
`CLAUDE_CODE_OAUTH_TOKEN` (from `claude setup-token`) in `secret/prod.yaml`, which `run-prod.sh`
exports. Nothing else gets it: the remote session needs the stored login (`claude auth login`)
for Remote Control, and the token would take precedence over it.

A symlinked unit file is ordinary to systemd, but it does mean **moving or deleting this
repository breaks them all**, along with the absolute paths inside them.

## The database backup

`bin/backup-db.sh` dumps the real database to `output/backups/` daily at 12:00, or at the next
start when the host was off, and keeps the newest seven. It needs Docker. The copies are on this
machine only. The Health page shows the newest one's age and warns once it is two days old; why a
run failed is in `systemctl --user status agent-backup`.

To restore, set `MONGO_URI` from `secret/prod.yaml`, stop the agent and load one archive. `--drop`
replaces each collection it holds:

```bash
systemctl --user stop agent-scalable
docker run --rm -i -v "$PWD/output/backups:/b:ro" mongo:7.0.28 \
  mongorestore --uri="$MONGO_URI" --drop --gzip --archive=/b/<file>
systemctl --user start agent-scalable
```

## The power-loss shutdown

The host powers itself off fifteen minutes after losing mains, if the lid is closed — the
smart socket cuts mains on weeknights, and this is what turns that into a clean shutdown.
It runs as root, so its files live in `systemd/host/` and are **copied** into place, not
symlinked: root should not execute a file the user account can edit.

Everything else customised on this host for an always-on server sits beside them: lid,
Wi-Fi and the desktop's own power settings. A host setting changed by hand belongs in
`systemd/host/` too.

| File | Installed to | What it does |
|---|---|---|
| `90-ac-loss-shutdown.rules` | `/etc/udev/rules.d/` | starts the unit when `AC/online` drops to 0, stops it when it returns to 1 |
| `ac-loss-shutdown.service` | `/etc/systemd/system/` | runs the script under a sleep inhibitor |
| `ac-loss-shutdown` | `/usr/local/sbin/` | waits `DELAY` (900s), then powers off — unless mains is back, the lid is open, or `/run/no-ac-shutdown` exists |
| `10-agent-lid.conf` | `/etc/systemd/logind.conf.d/` | closing the lid does nothing, so the agent keeps running with it shut |
| `wifi-powersave-off.conf` | `/etc/NetworkManager/conf.d/` | keeps the Wi-Fi card from dozing; it sorts after Ubuntu's `default-wifi-powersave-on.conf`, so it wins |
| `cfg80211.conf` | `/etc/modprobe.d/` | sets the Wi-Fi regulatory domain to `DE` |
| `gnome-power.dconf` | the user's dconf, `/org/gnome/settings-daemon/plugins/power/` | no idle suspend on AC or battery, and the power button does nothing |
| `console-funnel.conf` | `tailscale funnel` | publishes the console's `127.0.0.1:7100` at `https://<machine>.<tailnet>.ts.net/agent-scalable` |

Install or update them, and see what has drifted:

```bash
bin/install-host.sh --check    # name what differs, change nothing
bin/install-host.sh            # install what differs, reload systemd and udev
```

Plugging back in cancels a shutdown outright, since udev stops the unit. An open lid holds it
for as long as it stays open, checking again every minute. To hold it off for the rest of
this boot, `sudo touch /run/no-ac-shutdown`. Every branch can be tried without unplugging
anything — the script's header names the variables that override its paths and delays, and
`AC_LOSS_DRY_RUN=1` prints the verdict instead of acting on it. What it decided is in
`journalctl -t ac-loss-shutdown`.

**The sleep inhibitor is load-bearing.** At the GDM login screen — after a boot with nobody
signed in — the greeter suspends after 900s on battery, the same second as `DELAY`, and a
suspend in progress makes logind refuse the poweroff. Three nights ended asleep that way
before the unit took `systemd-inhibit --what=sleep:idle --mode=block`.

`DELAY` is quoted by the agent as `agent.power.shutdown-after`; change both together.
`ShutdownDeadlineMatchesTheHostTest` fails the build if they disagree, or if the installed
script differs from the shipped one.

---

## Console from a phone (optional)

The console works on loopback with nothing more. To reach it from a phone, publish port 7100
under the app's name — Tailscale Funnel is what this host uses, and the mount must match
`spring.application.name`:

```bash
sudo tailscale funnel --bg --https=443 --set-path /agent-scalable http://127.0.0.1:7100
```

Funnel must first be allowed for the node in the tailnet's admin console. `bin/install-host.sh`
applies the same from `systemd/host/console-funnel.conf`, together with the host's power files;
this one command is all the console needs. Then set `CONSOLE_PUBLIC_URL` to
`https://<machine>.<tailnet>.ts.net`. Never publish MCP's port 8721.

## Known host quirks

- **Closing the lid does not suspend the machine** — `10-agent-lid.conf` from
  [the power-loss shutdown](#the-power-loss-shutdown) says so. Without it logind suspends on
  lid close, which freezes the agent rather than killing it: the process survives, but monitor
  cycles and Telegram polls stop for the duration.
- **Snap applications refuse signals** from some confined AppArmor labels even as root. Stop
  their systemd scope instead of signalling the process.
- **The MongoDB MCP server** is the capability behind ad-hoc questions — see
  [Commands](commands.md#asking-the-database-directly). `mongosh` remains the fallback.
