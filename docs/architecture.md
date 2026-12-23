# Architecture

## Module map

```
src/main/java/capital/scalable/agent/
  broker/     the only code that runs `sc` — allow-listed reads and the read-only sign-in
  ingest/     the only layer that asks it: each dataset read on its cadence, stored, its age recorded
  engine/     pure rule engine: verdicts, re-alert gate, watch bands, FIFO ledger
  portfolio/  the snapshot, the daily price bar and the windows read off it
  income/     distributions, interest and the tax bookings beside them
  cash/       deposits and withdrawals, the cash-flow history and the projection maths
  market/     the market-data client, the logo cache, the earnings calendar store
  reminders/  what the user asked to be told, and when it comes due
  chat/       Telegram in both directions, and the text each audience gets
  mcp/        the thirty-one MCP tools and six prompts a host can call
  reports/    the reports, built from the stores as `ReportDocument`s the console draws
  research/   the market and portfolio briefs a model wrote, one record per run
  schedule/   the in-process schedules, market hours, coverage, health
  migration/  Mongock M00N change units applying entity-declared indexes
  security/   bearer token, loopback guard, prod database guard
  config/     every tunable, bound and validated in one place
  platform/   what differs per operating system, behind one seam
  usage/      the outbound-call tally
  console/    the web console: sign-in, its pages, and the settings write path
  activity/   the account's history of sign-ins, security events and agent changes
  transactions/  the console's store-only read of the stored transaction history
  holdings/      the console's store-only read of stored prices and report dates, per instrument
  jobs/       each scheduled job's runs, kept for the console's Jobs page
  health/     this process, its host and its database, for the console's Health page
  push/       browser notifications: the subscribed browsers, and Web Push to them
```

Each package answers one question. The boundaries are load-bearing rather than tidy: three
of them exist so that a rule can be enforced by structure instead of by discipline.

Domains that mix kinds of code are layered inside: `model/` for the value types passed
between layers, `service/` for the logic, `client/` where the domain wraps an external
system (`sc`, Telegram, the market API), `exception/` for the domain's failures,
`config/` for the Spring assembly class, `entity/` for database-mapped classes with
their `@Indexed`/`@CompoundIndex` declarations (`usage/entity/UsageEventEntity` is the
first), and `repository/` for their persistence — an interface plus its Mongo
implementation. There are no in-memory implementations: MongoDB is required, and a
fixture run is separated by writing to a `-fixtures` database of its own, applied for
every launch by `config/FixtureDatabaseEnvironmentPostProcessor` so the safety rule
cannot drift between domains. The root-level
`migration` package follows one strategy: `@EnableMongock`, a
`ConnectionDriver` from `MongockConfiguration`, an explicit client from `MongoConfiguration`, and
`M00N` change units extending `AbstractCreateIndex<T>`, which applies the indexes an
entity declares. There is no `dto` layer: records serve the purpose, and inventing
wrappers for them would be ceremony.

---

## Key design decisions

### The rule engine is pure

`engine/` takes holdings and thresholds and returns verdicts. No I/O, no clock, no
configuration lookups, no logging. The same inputs always produce the same verdicts, which
is what makes the parity baselines meaningful — they compare two implementations against
frozen expectations rather than against each other's mood.

An architecture test forbids the engine from reading the environment, because a single
`System.getenv` would quietly end that property.

### `ScClient` is the only I/O boundary to the broker

Every broker read goes through one class, and `CommandGuard` checks the command against a
deny list and an allow list before a subprocess exists. The deny side wins.

This is the claim every safety property rests on, so it is a test rather than a convention:
an architecture rule fails the build if anything else reaches the binary. It was documented
and unchecked for most of this project's life.

### One layer reads the broker; everything else reads the store

`ingest/` reads three datasets, each on its own live cadence — the snapshot (holdings, watchlist,
totals, cash), the transactions and the session's mode — and stores them with the time it did.
Console pages, tools, chat, briefs and notices answer from the store and say how old it is.
`OnlyIngestReadsTheBrokerTest` fails the build if a reader reaches the broker.

Two rules keep the broker from being pressed. `agent.ingest-floor.*` is the fastest a cadence may be
set and is not a console setting. And a refusal for rate anywhere pauses every read for
`agent.monitor.rate-limit-cool-off`; only time ends the pause. A dataset is read once at a time,
whoever asked.

A stored dataset announces itself: an open console page holds a server-sent event stream
(`/console/api/events`) that names what was stored, and re-reads it. No figure travels on the stream.

### No threshold is written in code

Every window, percentage and cooldown is bound through `AgentProperties` and validated at
startup, so a missing one fails the context by name. The complementary half — that a number
does not creep back into a service — is an architecture test, since no amount of validation
can see a literal typed inline somewhere else.

### Trading is prevented by absence, not by a check

There is no tool that places an order and no tool that establishes a session. A test
enumerates the **declared** tool surface and fails if one appears — declared rather than
wired, because a tool behind an unsatisfied condition was invisible to the earlier version
of that check.

### Alerts are a channel, not a decision

The engine decides; `chat/` delivers. Delivery failures never propagate: the alert state is
committed *before* anything is sent, so a failed send loses one message instead of repeating
it forever. Letting the exception escape would undo that by failing a cycle whose work was
already done.

### Privacy lives in the formatter

Two texts for two audiences, and the split is the mechanism rather than a convention.
`LocalAlertTextService` carries the share count, cost basis and amount — it is drawn on the user's
own screen. `AlertTextService` carries none of them — it crosses a third party. A test asserts both
directions, because a later refactor that "unified" them would either leak amounts to the
relay or hide them from the person the alert is for, and both would pass every other test.

### Re-alerting is movement-based, not time-based

After a holding alerts at reading V it stays quiet until the reading moves far enough away
from V, with a separate threshold per direction. There is no cooldown clock anywhere. A
time-based gate answers "has it been long enough", which is not the question — the question
is whether anything changed.

### The monitor runs in-process

`@Scheduled` replaces a crontab entry, a pidfile and the lockfile that went with them —
each schedule fires on a clock-aligned cron expression, and a ShedLock per schedule
guarantees a task never runs beside itself, which is what retires `monitor.lock`. Two
*different* schedules could still overlap, so anything they share needs its own protection.

### State that must survive a restart lives in MongoDB

Alert state, the cycle clock, the stored snapshot, the briefs, usage tallies and the chat queue
position. The everyday reason
is redeployment: state in the process means every open position announcing itself again on
the next boot, a burst of alerts caused by a deploy rather than by the market. The
occasional reason is moving between machines.

Only the broker credential, the logs and the logo cache stay local. The chat
transcript moved to the database with the rest: it is the record of what was asked about a
real account, and a 90-day TTL is what bounds holding it there.

The usage journal and the chat transcript expire after 90 days, the alert journal after a
year — longer, because it is what explains an old alert — and each cycle's own prices after ten days,
an hour's after forty, when only the day's bar remains. Alert state, the cycle clock and the
ledger deliberately carry no TTL, and a test fails the build if one is added: expiring those
corrupts behaviour rather than reclaiming space.

### The server builds; the host researches

`report_portfolio` and `report_market` take news and earnings as parameters. The server cannot
search the web, so it cannot invent a headline; the caller researches and the server stores exactly
what it was handed, capped at the configured number of items per instrument, and the console shows
it beside figures read from the store when the page is opened. The `daily_market_brief` prompt lives
beside the tool it feeds so instructions and tool cannot drift.

### Absent figures are `null`, never `0`

Tools return typed values. A holding with no cost basis says so rather than printing a
percentage it cannot compute; a position that cost nothing yields no return rather than an
infinity; the day-change row reads as a dash when no previous close was reported, because
zero would claim the price did not move.

`BigDecimal` also removed the epsilon the float engine needed: 11.00 to 12.10 computes as
9.999999999999986% in IEEE-754, so a 10% rule did not fire without a fudge factor.

### Realized P/L is recomputed, never stored

A FIFO ledger over the broker's own transaction history, pairing each sale against the
oldest still-open lots. There is no lot file to drift from reality. Sales with no matching
purchase are reported as unmatched and never given an invented basis — a total that quietly
excluded them would read as complete.

The transactions themselves are cached (`broker_transactions`, kept warm by the ingest),
but each row is stored as the broker reported it — status and cancellation included — and
reduced to a ledger trade on read. What is never stored is a conclusion: the pairing is
recomputed every time, so a cached row is re-judged rather than trusted.

### One seam per platform difference

`Platform` and `SupervisorDescriptorService` are where "what operating system is this" lives. A
launchd agent and a systemd unit come out of one class, with
each one's escaping applied — XML entities for the plist, doubled `%` for systemd, because a
directory named `R&D` is legal on a filesystem and fatal in an unescaped plist.

---

## Data flow

```
sc CLI ──▶ ScClient ──▶ ingest ──▶ NormaliserService ──▶ MongoDB: portfolio_snapshot,
              (guard)   (cadence,                         broker_transactions, session_state …
                         floor, pause)                         │
                                                               ▼
                    VerdictEngineService ◀── Holding / WatchItem ──▶ console, tools, chat, briefs
                               │
                    ┌──────────┴───────────┐
                    ▼                      ▼
          RealertGateService        AlertJournalService (state, persisted before delivery)
                    │                      │
                    ▼                      ▼
          AlertDeliveryService        alert_journal
              ├── DesktopNotifierService  full detail, stays local
              ├── BrowserPushService      redacted, encrypted to the browser
              └── TelegramClient          redacted, crosses a relay
```

The ordering in `MonitorCycleService` is not incidental. State is persisted before anything is
sent, and the previous readings are captured **before** the re-alert gate runs — reversing
either turns a delivery failure into a repeating alert, or loses the figure an alert is
supposed to compare against.
