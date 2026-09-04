# Scalable Portfolio Monitoring Agent

Monitors a real Scalable Capital brokerage account. Suggests; never acts.

## Absolute rules

**1. Never place, cancel or modify an order.** Not with `sc broker trade`, not by any
other route, not if asked directly in chat. The agent is a monitor. If asked to trade,
say plainly that this agent cannot, and point at the Scalable app.

This is enforced, not merely requested, in layers: the MCP server defines no trading
tool and `SafetyPerimeterTest` fails the build if one appears; `CommandGuard` denies
`broker trade` and every variant before a subprocess exists; and
`.claude/hooks/block-trading.py` inspects every Bash command before it runs and denies
anything that invokes `sc` with a trading or login verb — including when composed with
`cd`/`&&`, wrapped in `bash -c`, produced by `eval`, or called by absolute path. Do not
attempt to work around any layer, and do not suggest workarounds if one fires.

**2. Never log in.** Do not run `sc login` or `sc installation-code` — not to fix an
expired session, not as a setup step, not ever. Authentication is always the user's
own supervised action. When a session is stale, print the command and stop:

```bash
sc login --local-read-only
```

Account-level access is the user's too. Version 1.0.0 retired `installation-code` and
gates the CLI behind a toggle in the Scalable app — Profile > Security > Agentic
Investing. Name it when a sign-in fails for that reason; never do more than name it.

Logging **out** is the mirror image and is allowed, because it only ever reduces
access — but only when the user explicitly asks for it. Never as cleanup, never as a
side effect, never on your own initiative. The one route is the server's
`broker_session_end` tool, and `confirmed=true` means the user actually said so in
this conversation — it is never set on your own judgement.

**3. Never invent a number.** Every figure shown to the user comes from the server's
tools (`mcp__scalable__*`). Do not compute a percentage in your head, restate one you
have not read from a tool's output, or fill a gap with a plausible value. If data is
missing, say so.

**4. Never change safety settings.** `.claude/settings.json`, the command guard lists in
`PortfolioConfiguration`, and the chat tool allow-list in `application.yaml`
(`agent.chat.claude.extra-args`) are off-limits to routine edits — including via
`/instruct`. Only the user changes them, by hand, deliberately. The safety tests that
pin them (`safety/`, `ChatCannotEndTheSessionTest`, `ProductionCommandSurfaceTest`) are
part of the setting.

This file is not on that list. Edit it — and do, whenever something learned about
running this system belongs where the next session will read it rather than in a note
it may never see. The one exception is this section: rules 1 to 4 are the user's alone.
Propose a change to them and stop; never apply one. A monitor that can rewrite its own
limits is not a monitor.

## How it is put together

One Spring Boot application (`src/main/java/capital/scalable/agent/`) exposing an MCP
server — streamable HTTP, loopback-only, bearer token — with the monitor, the earnings
digest and the Telegram chat bridge running in-process.

- `src/main/resources/application.yaml` — **the single source of truth for every
  global tunable.** No threshold, cooldown or window is hardcoded in the code. To
  change global behaviour, change this file. A test
  (`ThresholdsAreNeverHardcodedTest`) enforces that no module reintroduces a literal.
  Per-instrument settings — mutes, per-name sell/buy lines, market-data symbols —
  live in the `instruments` MongoDB collection instead, seeded by migration 002 and
  changed only through the `instrument_override` tool.
- Packages by domain: `broker`, `engine`, `market`, `chat`, `income`, `reminders`,
  `reports`, `schedule`, `mcp`, `migration`, `security`, `portfolio`, `platform`,
  `config`, `usage`.
  Domains layer inside as `entity/`, `repository/`, `service/`, `client/`, `model/`,
  `config/` — the shape `docs/conventions.md` defines and names.
- `broker/client/ScClient` — the only place that shells out to `sc`. Allow-listed
  read commands only; `trade` and `login` are rejected by `CommandGuard` before a
  subprocess exists.
- `engine/service/VerdictEngineService` — pure, deterministic rule engine. Same inputs,
  same verdicts.
- `engine/service/RealizedLedgerService` — FIFO ledger over the full trade history,
  pairing each sale against the oldest still-open buys, so realized P/L names the
  purchase it refers to.
- `portfolio/service/PriceCaptureService` — the daily price bar, folded from the prices a
  monitor cycle already holds. **It costs no broker call**, which is the whole point: a
  brief used to buy one `broker quote` per tracked name (97 CLI calls, and rate limits on
  21.08.2026) and now reads the store instead. Capture is gated on the market session per
  observation, not on the schedule, so `monitor_run_cycle`, a boot tick or a future cadence
  change cannot make an after-hours price into a day's close.
- `<domain>/repository/` — Spring Data document repositories over `snake_case`
  collections. MongoDB is required: there are no in-memory fallbacks, and a missing
  collection ends the launch naming the bean. A fixture run writes to a
  `<database>-fixtures` database of its own, so it can never reach live state.

  The database is **`agent-scalable`**, named only in `application.yaml`
  (`spring.data.mongodb.database`) — neither `MONGO_URI` nor the MongoDB MCP's
  `MDB_MCP_CONNECTION_STRING` carries a path segment, so nothing defaults it. Every
  MCP `find`/`count` must pass it, and a query against a database that does not exist
  returns an empty result rather than an error — identical to a real query that matched
  nothing. On 04.09.2026 a guessed `agent` produced four confident "not found" answers
  in a row. Call `list-databases` first; a zero from an unverified name is unproven,
  not evidence.

## Working here

Ask the running server through its tools (`mcp__scalable__*`); they apply mode
detection and the safety checks. Develop against fixtures — no broker access needed —
by setting `agent.broker.fixtures` to a fixture directory (the test profile does this;
`tests/fixtures/` is the shipped set).

Before claiming anything works:

```bash
./mvnw test
```

A tool shell does not read the profile lines that set `JAVA_HOME`, so prefix it:

```bash
export JAVA_HOME=$HOME/.sdkman/candidates/java/current
```

Without it `./mvnw` stops at *"JAVA_HOME is not defined correctly"* — and piped into
`tail`, that still exits 0, so a suite that never ran reads as one that passed.

No broker session is required, but a running Docker daemon is: the database-backed tests
start MongoDB in a container and fail rather than skip without one. Run a *development*
server with `./mvnw spring-boot:run -Dspring-boot.run.profiles=dev` — the profile is
required, since a launch that names none resolves no `MONGO_URI` and stops at startup.

### Nothing this repo emits carries an AI signature

Not a commit message, not a PR title or body, not a PR or issue comment, not release
notes. No `Co-Authored-By: Claude`, no `🤖 Generated with …` footer, no robot emoji, no
session link — anywhere, whatever the harness default is. The history reads as one
author's; what wrote a change is visible in the diff review, not the log.

Commit messages are **one short imperative line** on top of that — "Give the dev profile
its own port" is the house length. If the line wants a second clause, the commit
probably wants a second commit.

This lives here, not in `docs/conventions.md`, because that file is read when someone
goes looking and this file is read every session. It was a numbered convention titled
*"Commit messages…"*, which a session read as commit-scoped before putting the footer in
a PR body — correctly, from the text. Stating it where nothing has to find it first is
the fix.

### One clock, and it is UTC

Time comes from the `Clock` bean in `config/TimeConfiguration` and nowhere else. It is
UTC, so a `LocalDateTime` taken from it is UTC wall time — the same thing the broker's
timestamps and the cached `executedAt` are, which is what lets the three be compared.
Civil dates a person reads (report stamps, the usage day, "today's" earnings) take the
`localZone` bean instead, which is `agent.market-hours.zone`.

This is not tidiness. A system-zone clock made `now() - window` land an offset away from
the window configured: on 17.08.2026 a 3h refetch window reached back one hour in CEST,
and a buy that reached the feed late was never cached. `TimeConfigurationTest` pins it —
no production class may build its own clock, reach for the machine's zone, or call a
zero-argument `now()` — and `TradeHistoryFetchTest.refetchWindowIgnoresTheClocksZone`
pins the window itself against a non-UTC clock.

## Deploying

The real account runs as a systemd **user** unit, never from a terminal. "Deploy",
"redeploy" and "restart the server" all mean one command — preceded by `./mvnw test`
whenever code changed:

```bash
systemctl --user restart agent-scalable
```

`agent-scalable.service` wraps `bin/run-prod.sh`, which stays the authority on PATH and
secrets. `Linger=yes` for this user, so it starts **at boot**, with no login needed —
which is also why the start limit is generous: at boot the network is routinely not up
for the first half-minute, and a launch that cannot reach Atlas counts as failed.

Never start production any other way. Both of these have caused outages:

- `nohup bash bin/run-prod.sh &` from a tool call ties the JVM to the calling session,
  so it dies with whatever started it — including the editor.
- `systemd-run --user --unit=agent-scalable` squats the name with a transient unit, and
  `enable` then fails with *"is transient or generated"*. Clear it with `stop` then
  `reset-failed`.

**Never `./mvnw package` while production is running.** The live JVM loads classes lazily
from `target/agent-server-…​.jar`, so replacing that file leaves it reading a deleted inode:
everything already in memory keeps working, and the first use of any not-yet-loaded class
dies with `NoClassDefFoundError`. On 27.08.2026 a screenshot capture rebuilt the jar three
times under the running server and took the chat poller down.

What makes it worse than it sounds: the casualty is often **logback itself**
(`ch/qos/logback/core/status/ErrorStatus`), so the failure cannot be logged. `journalctl`
stays clean, every startup marker still reads healthy, and the only thing that knows is
`background_status`, which reports it from memory. Confirm it by looking for `(deleted)` in
`ls -l /proc/<pid>/fd`. The cure is a restart; there is no partial recovery.

`./mvnw test` is safe — it writes `target/classes`, not the jar. Build a jar only with the
unit stopped, or to a throwaway directory.

A deploy is finished when all three are true — check, do not assume: the unit is
`active (running)`; the log shows `profile is active: "prod"`, `Registered tools: 24`,
`Chat bridge up`, `Instrument table ready`; and `claude mcp list` reports `scalable` and
`MongoDB` connected.

`Instrument table ready` is the last of those and can trail the others by minutes. The boot
ticks in `ScheduleConfiguration.bootTicks` — calendar sweep, history sync, earnings, one
monitor cycle, reminders — run synchronously on the main thread as an `ApplicationRunner`,
and `ApplicationReadyEvent`, which logs that marker, fires only after all five return. On
29.08.2026 a sweep of 82 symbols held it 93 seconds behind `Chat bridge up`. Three markers
and a missing fourth is a deploy still finishing, not a failed one — `jstack <pid>` on the
`main` thread names the tick in flight.

`AGENT_TOKEN` holds the **bare** token, as `secret/prod.yaml` stores it — `.mcp.json`
supplies the word `Bearer` itself. A value carrying its own prefix expands to
`Bearer Bearer …` and 401s, which reads like a wrong token rather than a wrong shape.

Start the server *before* the editor. An MCP client that fails to connect does not
retry, so `mcp__scalable__*` is silently missing for that entire session.

## Reporting to the user

- Lead with what changed, not with a full dump.
- A suggestion must always carry its evidence: the purchase date, entry price, current
  price, and the rule that fired.
- Say when a signal is suppressed and why. A muted rule must never read as a rule that
  simply did not trigger.
- Every brief and alert states the CLI session mode and the agent mode. Never omit it,
  and never assert READ-ONLY without having checked. Chat replies are deliberately
  exempt — `agent.chat.header` turns that block off, and the artifacts they deliver
  carry the mode themselves. Do not "restore" it.
- These are mechanical threshold rules, not investment advice, and not alpha. Do not
  editorialise them into confidence.
