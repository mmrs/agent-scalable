# The Java MCP server

Status: **this is the system.** The Python agent it replaced has been retired; what remains
of it is `tests/fixtures/` and `tests/baselines/`, which the Java suite reads.

---

## Why it exists

Three of the four absolute rules in `CLAUDE.md` were enforced by prose and by Claude Code-specific
config — `.claude/hooks/block-trading.py` and `.claude/settings.json`. Neither is read by any other
MCP host, and neither can be unit-tested. Rule 4 had no enforcement at all.

Exposing the system as an MCP server moves that perimeter from the host into code:

| Rule | Before | Now |
|---|---|---|
| 1 Never trade | hook + permission globs + allow-list | no trading tool is **defined**; `SafetyPerimeterTest` enumerates the surface and fails if one appears |
| 2 Never log in | same | no login tool exists; logout lives in `SessionTerminatorService`, which nothing else references |
| 3 Never invent a number | prose in `CLAUDE.md` | tools return typed values; absent figures are `null`, never `0` |
| 4 Never change safety settings | prose only | `ConfigWriteGuard` refuses `[safety]`, the mode, and the command lists in code |

The hook is **retained**. MCP adds a clean path; it does not close the Bash one.

---

## Running it

```bash
./mvnw test          # no broker required; Docker is, for the database tests
./mvnw spring-boot:run
```

Configuration lives in one place. It used to be a chain — `config/agent.toml` translated by
a generator into `agent-generated.yaml`, imported so it outranked the hand-maintained
section — which existed so both systems read one source of truth while running in parallel.
Deleting that import was the cutover flip, and the generator, the TOML and the two tests
that policed the chain retired with the Python system.

```
application.yaml   the agent section: 26 bound keys
                   + every secret declared as ${VARIABLE}, no values
M002SeedInstruments  the 78-entry instrument table, inserted into MongoDB on first run
                   and changed after that only through set_instrument_override
```

The agent section is deliberately **not** a full conversion of the TOML. The TOML it succeeded held 90 keys; `AgentProperties` binds 26. CLI invocation and safety settings live under Spring's own
names (`agent.broker.*`, `agent.security.*`). A key that looks live and is ignored is worse than
no key.

`agent.chat.*` is bound separately, by `ChatProperties` — **19 chat keys**, plus the bot token and
the chat id, which are credentials and carry no default. It is counted apart from the 26 on
purpose: those 26 were what the retired generator had to reproduce, while the chat settings were
CLI-side and never passed through it. The tool allow-list differs from the TOML it came from in
three ways, each deliberate:

- `chat.claude.extra_args` listed `Bash` so the model could run `./sc-agent` for portfolio
  figures. Those now come from `mcp__scalable__*`, so `Bash` is gone — there is no route left by
  which a chat answer can invoke the broker CLI. This depends on the MCP server being registered
  under the name `scalable` (cutover task 10.6); until it is, chat can research but cannot read
  the portfolio.
- The server's tools are listed **one by one**, not allowed by the `mcp__scalable` prefix. The
  prefix pre-approved everything the server advertises, `end_broker_session` included, which left
  "never log out on your own" resting on the model's own judgement and on a `confirmed` flag the
  same model sets. `ChatCannotEndTheSessionTest` fails the build if the prefix or the tool
  reappears in the list.
- `ToolSearch` is added. Three skills open by loading `WebSearch` through it, and it was missing
  from the old list — so in headless mode those instructions were denied without a prompt and the
  model answered from training knowledge, which looks exactly like a correct answer.

### Profiles

Every launch names its profile; there is no default. **dev** is local MongoDB (started by hand,
on `localhost:27017`), database `agent-scalable`, no cloud capacity consumed, no secrets required —
and it has to be asked for with `-Dspring-boot.run.profiles=dev`, because a launch naming no profile
resolves no `MONGO_URI` and stops at startup rather than quietly becoming a development server.
**prod** takes the Atlas URI from the environment or from
gitignored `secret/prod.yaml`, and `ProdDatabaseGuard` refuses startup if neither supplied
it or if it points at localhost — Spring's silent default would otherwise write production state to
the dev database. Secrets are yaml files; the only thing that makes them secret files is that git
never sees them, and a build-failing test keeps credential shapes out of every tracked yaml.

### Required settings

| Property | Meaning |
|---|---|
| `agent.security.token` | Bearer token, min 32 chars. **No default** — absent means the server refuses to start. |
| `server.address` | Must be a loopback address. A non-loopback value refuses to start, naming the address. |
| `agent.broker.fixtures` | When set, no `sc` process is ever created; recorded envelopes are read instead. |
| `agent.monitor.enabled` | `false` disables the scheduled cycle. Everything else keeps working. |
| `agent.reports.output-dir` | Where briefs are written **and read back from**. Relative, so it resolves against the working directory: start the server from the repository root, or it writes beside the real archive and `list_reports` returns nothing while the files sit elsewhere. |
| `agent.reports.watchlist-day-change` | Day change in the brief, for watched names and the portfolio total. Neither broker response carries a previous close, so the figure costs one quote call per name — around ninety reads and twenty seconds on this account. Off, the watchlist column is omitted rather than shown as a column of dashes. |
| `spring.mongodb.uri` | The database. Note the prefix — Spring Boot 4 binds `spring.mongodb`, not `spring.data.mongodb`, which now carries only gridfs and index settings. Set under the old name it binds nothing and the driver quietly uses localhost. |

---

## What it exposes

Nineteen MCP tools and one prompt. Ten of the tools carry over a terminal subcommand, and
`FeatureSurfaceTest` maps those against the CLI and fails naming anything claimed but missing;
the other nine — `get_thresholds`, `get_session_status`, `get_background_status`,
`get_usage_total`, `send_earnings_digest`, `send_sample_alert`, `send_report`,
`get_last_earnings_report` and `set_instrument_override` — answer questions the CLI never had a
command for. `set_instrument_override` is the only one
that writes anything: a mute, a per-name threshold or a corrected market-data symbol, all
per-instrument, with no path from it to a safety setting.

- `get_portfolio_status`, `explain_verdict` — holdings and the arithmetic behind a verdict
- `build_portfolio_report`, `build_pnl_report`, `build_market_report`, `list_reports`,
  `send_report` — the last sends a built report to the chat as a file, by kind rather
  than by path, so a chat answer cannot name an arbitrary file to upload
- `run_monitor_cycle`, `send_sample_alert`, `get_background_status`
- `get_session_status`, `end_broker_session`
- `get_thresholds`, `get_usage_today`, `get_usage_total`, `get_earnings_calendar`,
  `get_last_earnings_report`, `send_earnings_digest`

**The chat bridge is built and runs in this server.** It answers by running `claude -p` inside
the repository, so `CLAUDE.md`, the skills and the hook apply to a chat answer exactly as they do
to an interactive one — deliberately borrowed rather than reimplemented, since re-creating that
perimeter in Java is the kind of work whose subtle failure is the thing this project exists to
prevent. `ChatPollerService` handles the transport; its formatter is held to the retired one character
for character by 151 frozen cases.

---

## Differences from the Python system, and why

**`_EPSILON` is deleted, not ported.** The Python engine computes
`(price / avg_cost - 1) * 100` in IEEE-754, where a mathematically exact +10% can land just below
the threshold: a position bought at 11.00 and quoted at 12.10 computes as 9.999999999999986%, so a
10% rule does not fire without a fudge factor. (Not every case — 100.00 to 110.00 computes as
10.000000000000009 and fires without help, which is exactly what makes the bug hard to see.)
`BigDecimal` computes it exactly. This is *not* general: non-terminating division still
rounds, so derived money is compared within a tolerance, never bit-for-bit.

**No cron, no pidfile, no lockfile.** `@Scheduled` runs the monitor in-process.
`scheduleAtFixedRate` guarantees a task never runs beside itself whatever the pool size — which is
what retires `monitor.lock`. Two *different* schedules can still overlap, so anything they share
needs its own protection. There are three: the monitor, the earnings digest that pushes a card
per reporter at the configured times, and the trade-history sync (see
[Scheduling](scheduling.md#trade-history-sync)). The digest keeps no state and writes none,
which is why it needs nothing beyond its own once-per-slot guard.

**The server tells its host how to research.** `build_market_report` takes indices, stories and
earnings as parameters — the server renders and cannot search. The `daily_market_brief` MCP prompt
(under `prompts/list`) tells the host what to gather and insists on live web search over training
knowledge, names the two things it must *not* research (`get_portfolio_status` and
`get_earnings_calendar` are the server's own answers), and prefers an omitted section to an invented
figure. A brief built from memory is indistinguishable from a correct one, which is the one failure
nothing downstream can catch.

**Persist before delivering.** `AlertJournalService` records the new alert state *before* anything is
sent. A save failure means nothing is sent, so the next run sends once rather than twice; the
reverse ordering turns one failed write into the same alerts every cycle until the store recovers.

**Retention is a TTL index** on usage events, the alert journal and the chat audit only — never on alert state, cycle state
or the lot ledger, where expiry would re-fire sent alerts, erase the missed-cycle timestamp, or
destroy FIFO cost basis. `NoTtlOnDurableStateTest` fails the build if one is ever added.

**One platform seam.** `Platform` is the only place the application knows what OS it is on:
the supervisor descriptor and desktop notifications. No scheduling lives in either.

---

## Deployment

Local only. `sc` is a closed beta with **per-installation** allow-listing, and it reads its
credential from the OS keyring — so a container has neither, and a second machine needs its own
approval emailed to Scalable. Task 1.1 verified `sc` can reach the keychain from a **LaunchAgent**
(not a LaunchDaemon, which runs outside the user session).

`SupervisorDescriptorService` generates launchd and systemd definitions from one definition — the
server runs on macOS and Linux only, and any other host renders instructions to start it by
hand. Each sets an explicit absolute `PATH`, because a supervisor never sees a login shell's.
It only renders the text — installing and loading the file is the operator's own action, never the
application's. See [Scheduling](scheduling.md).
