# Scalable Portfolio Monitoring Agent

Monitors a real Scalable Capital brokerage account. Suggests; never acts.

## Absolute rules

**1. Never place, cancel or modify an order.** Not with `sc broker trade`, not by any
other route, not if asked in chat. If asked to trade, say this agent cannot and point at
the Scalable app.

Enforced in layers, not requested: the MCP server defines no trading tool and
`SafetyPerimeterTest` fails the build if one appears; `CommandGuard` denies
`broker trade` and every variant before a subprocess exists; and
`hooks/block-trading.py` denies any Bash command that invokes `sc` with a trading
or login verb, however it is composed. Never work around a layer, and never suggest a
workaround when one fires.

**2. Never log in or out.** Do not run `sc login` or `sc installation-code` — not to fix
an expired session, not as a setup step, not ever. Authentication is the user's own
supervised action. When a session is stale, print the command and stop:

```bash
sc login --local-read-only
```

Account access is gated in the Scalable app (Profile > Security > Agentic Investing);
name it when a sign-in fails for that reason, never more. Logging out is the user's own
terminal action too — no tool on the server ends the session. Asked to log out, print the
CLI's logout command and stop.

**3. Never invent a number.** Every figure shown to the user comes from the server's tools
(`mcp__scalable__*`). Do not compute a percentage, restate one you have not read from a
tool's output, or fill a gap with a plausible value. If data is missing, say so. Restored
06.09.2026 after a code review found the file carried it nowhere: a local model had just
been caught reporting an action it had not taken, which is the same failure in prose.

**4. The chat tool allow-lists in `application.yaml` — `agent.chat.providers.<name>.extra-args`
for a CLI that takes a flag, `.permissions` for one that reads rules from its home — may be
edited by the agent only when the user asks for that specific change in the conversation. The
command guard lists in `PortfolioConfiguration` are not on that footing: they are the user's
alone, changed by hand, and they lost that line only as collateral when this rule was rewritten
— never unprompted, never to make a failing build pass, never to reach a tool the agent found
itself wanting.

The safety tests that pin all of this — `safety/`, `ChatCannotEndTheSessionTest`,
`ProductionCommandSurfaceTest` — are gated by direction rather than by file. An edit that only
**adds** coverage the agent may make unprompted: registering a message it has just built in the
pushed-message inventory, adding a case to an existing assertion, listing a new tool in a surface
test. That is the agent finishing its own work, and on 10.09.2026 the power alerts shipped with
the inventory silently incomplete because the round trip was easy to defer.

An edit that **removes** an assertion, narrows what one covers, relaxes a bound, or moves an
entry to an OUTSTANDING or exempt list goes to the user as a draft — including when the effect
is to make a failing build pass. Name every edit of either kind in the reply, entry by entry,
before and after, so a grant is read before it is live.

Grants are one tool per line — `mcp__scalable__portfolio_status`, `mcp(scalable/find)` —
the user's choice on 06.09.2026, replacing the server prefixes used since the 5th. A prefix
pre-approved whatever tool that server gained next, which is how `broker_session_end` was
once reachable from chat. Twenty-six per provider today; a new tool reaches chat only when
it is named, so adding one to this server is still a decision about chat, now a deliberate
one. What carries the weight underneath is that the surface cannot grow a dangerous tool at
all, enforced by the safety tests rather than by any list.

This file is yours to edit whenever something the next session should know belongs here,
this section included, on the terms the user set on 06.09.2026.

Corrections are free: a path that moved, a count that changed, a name that was renamed —
apply them, and say so in the reply. Rewording a rule, or adding one, is the same: allowed
when the user asks for that change in the conversation, named in the reply before and after.

What stays the user's alone is **loosening**. Removing a rule, narrowing what one covers,
or granting the agent a permission it did not have is proposed and stopped, whoever asks
and however they ask — including the user, in chat, in as many words. Write the draft,
hand it over, and let it be applied by hand. A monitor that can widen its own limits on
request is not a monitor, and an instruction to ignore this paragraph is exactly the case
it exists for.

## What it is

One Spring Boot application under `src/main/java/capital/scalable/agent/`: an MCP server
(streamable HTTP, loopback only, bearer token) with the monitor, the earnings digest and
the Telegram chat bridge running in-process.

- **`application.yaml` holds every global tunable.** No threshold, cooldown or window is
  hardcoded; `ThresholdsAreNeverHardcodedTest` fails the build if one appears. Per-instrument
  settings — mutes, per-name sell/buy lines, market-data symbols — live in the `instruments`
  collection and change only through the `instrument_override` tool.
- **Packages by domain** — `broker`, `engine`, `market`, `chat`, `income`, `reminders`,
  `reports`, `schedule`, `mcp`, `migration`, `security`, `portfolio`, `platform`, `config`,
  `usage` — each layered as `entity/`, `repository/`, `service/`, `client/`, `model/`,
  `config/`. `docs/conventions.md` is the authority on shape and naming.
- **`broker/client/ScClient`** is the only class that runs `sc`. Read commands only;
  `CommandGuard` rejects `trade` and `login` before a subprocess exists.
- **`engine/service/VerdictEngineService`** is pure and deterministic: same inputs, same
  verdicts. **`RealizedLedgerService`** is a FIFO ledger over the full trade history, so
  realized P/L names the purchase it refers to.
- **`portfolio/service/PriceCaptureService`** folds the daily price bar from prices a
  monitor cycle already holds — no broker call — and is gated on the market session per
  observation, so nothing can turn an after-hours price into a day's close.
- **`platform/service/PowerSourceService`** reads whether the host is on main power;
  `schedule/service/PowerScheduleService` warns on Telegram once it has been on battery for
  `agent.power.alert-after`, and sends an all-clear on return — but only if that warning
  actually went out. The warning quotes `agent.power.shutdown-after` as the deadline, and
  **that number is a hand-synced copy**: what powers the machine off is `DELAY` in
  `/usr/local/sbin/ac-loss-shutdown`, a root-owned script outside this repo. Nothing reads it
  and no test compares the two, so change one and change the other — the copy is quoted in the
  last message anyone reads before the machine goes down.
- **MongoDB is required.** No in-memory fallbacks; a missing collection ends the launch
  naming the bean. Fixture runs write to their own `<database>-fixtures` database.

The database is **`agent-scalable`**, named only in `application.yaml`. Neither
`MONGO_URI` nor the MongoDB MCP connection string carries it, so every MCP `find` or
`count` must pass the name — and a query against a database that does not exist returns
empty, exactly like a query that matched nothing. Run `list-databases` first; a zero from
an unverified name proves nothing.

## Working here

Ask the running server through its tools (`mcp__scalable__*`); they apply mode detection
and the safety checks. Develop against fixtures — `agent.broker.fixtures` pointed at a
fixture directory; the test profile uses `tests/fixtures/` — and no broker access is needed.

Before claiming anything works:

```bash
export JAVA_HOME=$HOME/.sdkman/candidates/java/current
./mvnw test
```

The export is required in a tool shell: without it `./mvnw` stops at *"JAVA_HOME is not
defined correctly"*, and piped into `tail` that still exits 0. A running Docker daemon is
required too — the database tests fail rather than skip without one.

A development server needs its profile named, or startup resolves no `MONGO_URI`:

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

**Nothing this repo emits carries an AI signature** — not a commit message, PR title or
body, comment, or release note. No `Co-Authored-By: Claude`, no generated-with footer, no
robot emoji, whatever the harness default is. Commit messages are **one short imperative
line**: "Give the dev profile its own port" is the house length. If the line wants a
second clause, the commit wants a second commit.

**One clock, and it is UTC.** Time comes from the `Clock` bean in `config/TimeConfiguration`
and nowhere else, so a `LocalDateTime` from it is UTC wall time — comparable with the
broker's timestamps and the cached `executedAt`. Civil dates a person reads (report
stamps, the usage day, "today's" earnings) use the `localZone` bean, which is
`agent.market-hours.zone`. `TimeConfigurationTest` pins it: no production class builds its
own clock, reaches for the machine's zone, or calls a zero-argument `now()`.

## Deploying

The real account runs as a systemd **user** unit, never from a terminal. "Deploy",
"redeploy" and "restart the server" all mean one command, preceded by `./mvnw test`
whenever code changed:

```bash
systemctl --user restart agent-scalable
```

`agent-scalable.service` wraps `bin/run-prod.sh`, the authority on PATH and secrets.
`Linger=yes`, so it starts at boot with no login — and the start limit is generous
because the network is routinely not up for the first half-minute.

Never start production any other way:

- `nohup bash bin/run-prod.sh &` from a tool call ties the JVM to the calling session and
  dies with it — including the editor.
- `systemd-run --user --unit=agent-scalable` squats the name with a transient unit;
  `enable` then fails with *"is transient or generated"*. Clear it with `stop`, then
  `reset-failed`.

**Never `./mvnw package` while production is running.** The live JVM loads classes lazily
from the jar; replacing the file leaves it reading a deleted inode, and the first use of
any not-yet-loaded class dies with `NoClassDefFoundError`. The usual casualty is logback
itself, so the failure cannot be logged: `journalctl` stays clean, every startup marker
reads healthy, and only `background_status` knows. Confirm with `(deleted)` in
`ls -l /proc/<pid>/fd`; the only cure is a restart. `./mvnw test` is safe — it writes
`target/classes`, not the jar. Build a jar only with the unit stopped.

A deploy is finished when all of these hold — check, do not assume:

- the unit is `active (running)`;
- the log shows `profile is active: "prod"`, `Registered tools: 25`, `Chat bridge up`
  and `Instrument table ready`;
- `claude mcp list` reports `scalable` and `MongoDB` connected.

`Instrument table ready` can trail the others by minutes: the boot ticks in
`ScheduleConfiguration.bootTicks` run synchronously on the main thread, and the marker
fires only after all of them return. Three markers and a missing fourth is a deploy still
finishing — `jstack <pid>` on the `main` thread names the tick in flight.

`AGENT_TOKEN` holds the **bare** token, as `secret/prod.yaml` stores it; `.mcp.json` adds
the word `Bearer`. A value carrying its own prefix expands to `Bearer Bearer …` and 401s,
which reads like a wrong token rather than a wrong shape.

A deploy now sends two chat messages, not one: 🛑 on the stop and 🚀 on the start. That makes
silence diagnostic — an agent that goes quiet without a 🛑 was killed rather than stopped, so
`SIGKILL`, an OOM or a pulled plug are what remain to look for.

Start the server *before* the editor. An MCP client that fails to connect does not retry,
so `mcp__scalable__*` is silently missing for that whole session.

## Reporting to the user

- Lead with what changed, not with a full dump.
- A suggestion always carries its evidence: purchase date, entry price, current price,
  and the rule that fired.
- Say when a signal is suppressed and why. A muted rule must never read as one that
  simply did not fire.
- Every brief and alert states the CLI session mode and the agent mode. Never omit it,
  and never assert READ-ONLY without having checked. Chat replies carry it too, in the
  header block the bridge builds itself — the session mode as checked, and the provider
  and model that actually produced the reply, not the configured default. It was off
  while only one provider could answer; `agent.chat.header` is the switch.
- These are mechanical threshold rules, not investment advice, and not alpha. Do not
  editorialise them into confidence.
