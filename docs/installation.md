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

`output/` is served over HTTP so a brief can be read from another machine.

It serves two named addresses from one process, one socket each — the LAN and the tailnet
— and refuses a wildcard, so it is never on docker0 or on an interface added later.

**Neither address is written down**, so a DHCP change needs no edit at all. The LAN one is
the source address of the default route (`ip route get`) — whatever this machine would use
to reach the network it is actually on, which is not `hostname -I`, since that lists
docker0 and the tailnet too. The tailnet one comes from `tailscale ip -4`, because
re-adding this node mints a new `100.x`.

The unit passes the names `lan` and `tailnet`, and the script looks them up itself, again on
every retry, for up to 90s at start — a lookup done once by the unit was frozen, and a DHCP
lease two seconds late once left the LAN unserved all morning. Each address is served the
moment it binds, so a late tailnet costs the tailnet and not the reports; whatever is still
missing after 90s is named in the journal and skipped until the next restart. Binding nothing at all is what stops the start, and `Restart=always` tries again.

What the journal prints on every start is the answer to "where is it":

```bash
journalctl --user -u agent-reports -n 5      # prints every address it bound
```

From another machine the hostname works as well as the address —
`http://thinkpad.local:7000/` resolves through mDNS (avahi), which is worth preferring for
the same reason the addresses are no longer written down. It does not resolve *on* this
machine, where `thinkpad` is `127.0.1.1` in `/etc/hosts` and nothing is bound there.

Credentials are `REPORTS_USER` and `REPORTS_PASSWORD` in `secret/prod.yaml`, gitignored,
beside the server's own; an exported `REPORTS_*` variable outranks the file. Missing either
one stops the start — these pages carry the whole account, so unauthenticated is not a
fallback.

There are two ways in, because one of them is not always offered. A **form** at `/login`
sets a signed cookie and is what a browser gets; a managed Mac can have the Basic-auth
prompt disabled by policy, and there the popup never appears at all. **Basic auth** is still
accepted, for `curl` and for anything that prefers it — a request that carries an
`Authorization` header gets `401` rather than the form, so a script still fails like a
script.

The cookie is signed with the password and a nonce in `secret/reports-session.key`
(gitignored, `0600`). It survives a restart of this process, and **Sign out really ends it**:
signing out rotates the nonce, so every cookie issued under the old one stops verifying at
once. Without that, the button only asked the browser to forget a value that stayed valid
server-side for its whole week.

One nonce, so signing out anywhere signs out everywhere — the honest reading of the button
for a single reader. Because it ends every session, signing out is a POST from a signed-in
page: a link to `/logout` just goes home, and an unauthenticated POST changes nothing.

The cookie is `SameSite=Lax`. It was `Strict`, which withheld it whenever a report was opened
from a link in Telegram or another app — so the password was asked for almost every time, while
a reload of the same page worked. Lax still keeps it off cross-site POSTs and subresources. The
redirect to the form carries the page as `next`, so a login lands where it was going, and a
browser already holding a valid cookie skips the form. The fields are named `username` and
`password` with the matching `autocomplete` hints, which is what password managers save and
fill; on plain HTTP some browsers fill only after a tap in the field. The cookie belongs to the
host it was set on, so the LAN address and the tailnet name each need their own login.

Sessions expire after a week; changing `REPORTS_PASSWORD` also ends them all. The button itself is injected into every page on the way out, since the reports are
written by the agent and are not this server's to change on disk.

It used to run `python -m http.server` bound to the tailnet, where the network was the
access control. That is why a password had to come first: the bind address could not move
to the LAN while it was the only thing protecting the reports. Basic auth is base64, not
encryption — on the LAN the password and the pages are both readable by anyone who can see
the traffic. A lock on the door, not a tunnel.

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
