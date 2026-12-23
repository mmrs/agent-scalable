# The Java MCP server

One Spring Boot application exposing the monitor as an MCP server: what it enforces, how it is
configured, what it exposes and how it is deployed.

---

## Why it exists

Two of the four absolute rules in `AGENTS.md` were enforced by prose and by Claude Code-specific
config — `.claude/settings.json`, which points at `hooks/block-trading.py`. Neither is read by any other
MCP host, and neither can be unit-tested. Rule 4 had no enforcement at all.

Exposing the system as an MCP server moves that perimeter from the host into code:

| Rule | Before | Now |
|---|---|---|
| 1 Never trade | hook + permission globs + allow-list | no trading tool is **defined**; `SafetyPerimeterTest` enumerates the surface and fails if one appears |
| 2 Never log in or out on your own | same | no logout tool exists; the one sign-in tool, `broker_sign_in_read_only`, runs a fixed read-only argv the user asked for and returns the link for the user to finish; the bot's `/login` starts the same one from its command handler, never through the chat model |
| 3 Never invent a number | prose only | tools return typed values; an absent figure is `null`, never `0` |
| 4 Never change safety settings | prose only | `ConfigWriteGuard` refuses `[safety]`, the mode, and the command lists in code |

Rule 3 is structural rather than a check the model has to remember: a caller cannot mistake
"not reported" for "zero", because the two are different values.

The hook is **retained**. MCP adds a clean path; it does not close the Bash one.

---

## Running it

```bash
./mvnw test          # no broker required; Docker is, for the database tests
./mvnw spring-boot:run
```

Configuration lives in two places: the `settings` collection for every tunable, and
`application.yaml` for what must not come from a database. The yaml wins for any key it
holds; see [Settings in the database](configuration.md#settings-in-the-database).

```
application.yaml   protected settings and host paths
                   + every secret declared as ${VARIABLE}, no values
settings-seed.yaml defaults for every other agent.* key — the agent section's
                   30 bound keys among them — seeded into the `settings`
                   collection, which is what binds
M002SeedInstruments  the 78-entry instrument table, inserted into MongoDB on first run
                   and changed after that only through instrument_override
```

Every key the agent section binds is live. `AgentProperties` and the sections beside it hold all
33 of them, with CLI invocation and safety settings under Spring's own names (`agent.broker.*`,
`agent.security.*`). A key that looks live and is ignored is worse than no key, which is why the
count above is pinned by a test rather than left to drift.

`agent.chat.*` is bound separately, by `ChatProperties` — **20 chat keys**, plus the bot token and
the chat id, which are credentials and carry no default. Counting it apart keeps each number
vouching for one thing. The chat tool allow-list is worth reading closely, because three of its
entries are deliberate and easy to undo by accident:

- `Bash` is absent, so there is no route by which a chat answer can invoke the broker CLI.
  Portfolio figures come from `mcp__scalable__*` instead, which means the tools depend on the MCP
  server being registered under the name `scalable` — register it under any other name and chat
  can still research the open web but cannot read the portfolio.
- The server's tools are listed **one by one**, not allowed by the `mcp__scalable` prefix. The
  prefix pre-approves everything the server advertises, which once included a
  `broker_session_end` tool, leaving "never log out on your own" resting on the model's own
  judgement. No such tool exists: no caller can end the session over MCP, and
  `ChatCannotEndTheSessionTest` fails the build if a session-ending tool or the prefix reappears.
- `ToolSearch` is listed. Three skills open by loading `WebSearch` through it; without it, in
  headless mode those instructions are denied without a prompt and the model answers from
  training knowledge, which looks exactly like a correct answer.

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
| `agent.monitor.enabled` | `false` disables the scheduled cycle and its two tools, and with them the scheduled read of holdings, watchlist and cash; `ingest_refresh` still reads them on request. Trades and the session keep their own schedules. |
| `agent.ingest.*` | How often each broker dataset is read: `snapshot`, `transactions`, `session`, each a `cron`, live. `agent.ingest-floor.*`, in the yaml alone, is the fastest each may be set. |
| `agent.research.*` | When the two researched briefs run: `portfolio` and `market`, each with `enabled` and Berlin-time `cron` entries. `tick: "-"` turns both off for a context. A cron that does not parse refuses to start, naming its key. |
| `spring.mongodb.uri` | The database. Note the prefix — Spring Boot 4 binds `spring.mongodb`, not `spring.data.mongodb`, which now carries only gridfs and index settings. Set under the old name it binds nothing and the driver quietly uses localhost. |

---

## What it exposes

31 MCP tools and six prompts — the daily market brief, and one per playbook. Nine of the tools carry
over a terminal subcommand, and `FeatureSurfaceTest` maps those against the CLI and fails naming
anything claimed but missing; the other twenty-two — `playbook_list`, `playbook_get`,
`threshold_list`, `broker_session_status`, `broker_sign_in_read_only`, `background_status`,
`usage_total`, `earnings_digest_send`, `monitor_sample_alert`, `ingest_refresh`, `report_volume`,
`report_earnings_reaction`, `report_projection`, `earnings_last_report`, `instrument_override`,
`reminder_create`, `reminder_list`, `reminder_stop`, `portfolio_backfill_income`,
`portfolio_backfill_prices`, `portfolio_cash_flow`, `portfolio_backfill_cash` and
`portfolio_backfill_account_value` — answer questions the CLI never had a command for.

Seven of them write. `instrument_override` sets a mute, a per-name threshold or a corrected
market-data symbol, all per-instrument; `reminder_create` and `reminder_stop` record and withdraw
messages the agent sends back to the user. None of those three reaches a safety setting or the
broker.

The four backfills write to the agent's own store like the rest. Three of them, with
`ingest_refresh`, get what they write by reading the broker through the ingest layer, so they are
the only tools that cost a broker call besides `monitor_run_cycle`. `portfolio_backfill_account_value`
reads only the store. `report_portfolio` and `report_market` store a brief in `research`; no other
report tool writes anything.

- `portfolio_status`, `portfolio_explain_verdict` — holdings and the arithmetic behind a verdict
- `report_portfolio`, `report_market` — store a researched brief for the console to show
- `report_pnl`, `report_volume`, `report_projection`, `report_earnings_reaction`,
  `portfolio_cash_flow` — figures from the stores, the same the console's pages show
- `ingest_refresh` — one dataset read from the broker now, within its floor
- `monitor_run_cycle`, `monitor_sample_alert`, `background_status`
- `broker_session_status`, `broker_sign_in_read_only` — the second only when the user asks, from
  Claude Code; it returns a read-only sign-in link for the user to finish
- `threshold_list`, `usage_today`, `usage_total`, `earnings_calendar`,
  `earnings_last_report`, `earnings_digest_send`
- `playbook_list`, `playbook_get` — the playbooks the chat model follows, as text; the
  route a CLI with no skill mechanism and no MCP prompts still has

**The chat bridge is built and runs in this server.** It answers by running a configured CLI
headless: Claude Code inside the repository, where `AGENTS.md`, the skills and the hook apply to
a chat answer exactly as they do to an interactive one; `agy` inside a private home the bridge
builds for it, with its own allow-list and the hook's port. Each perimeter is borrowed rather
than reimplemented, since re-creating one in Java is the kind of work whose subtle failure is the
thing this project exists to prevent. `ChatPollerService` handles the transport; its formatter is
pinned character for character by 37 frozen cases.

---

## Deployment

Local only. `sc` 1.0.0 gates CLI access per account — enabled by hand in the Scalable app under
**Profile > Security > Agentic Investing** — and keeps the session as a machine-bound file under
`~/.config/scalable-cli/`. A container has neither, and a second machine needs its own supervised
sign-in. The backend is set to `file` rather than the OS keyring on purpose: a unit that starts at
boot has no graphical session to unlock a keyring with, and reading the file works in both worlds.
On macOS that still means a **LaunchAgent** and not a LaunchDaemon, which runs outside the user
session and never sees that directory.

`SupervisorDescriptorService` generates launchd and systemd definitions from one definition — the
server runs on macOS and Linux only, and any other host renders instructions to start it by
hand. Each sets an explicit absolute `PATH`, because a supervisor never sees a login shell's.
It only renders the text — installing and loading the file is the operator's own action, never the
application's. See [Scheduling](scheduling.md).
