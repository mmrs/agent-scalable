# aligned-scheduling Specification

## Purpose
Background work fires at clock-aligned, configuration-declared times in the one civil zone,
so the next run of any ticker is predictable from a wall clock — and no two runs of the same
ticker can ever execute concurrently, even if a second instance appears.

## Requirements

### Requirement: Tickers fire on configured cron expressions in the civil zone

Each background ticker — each ingest dataset (the portfolio snapshot, the session mode and the
transaction history), the earnings digest tick, the earnings calendar sweep, the reminder tick, and
the report-schedule tick — SHALL fire according to a cron expression declared in configuration,
evaluated in the configured market-hours zone. No firing time is derived from process start. An
ingest ticker SHALL read its cron again before computing each next firing.

#### Scenario: Sync lands on the boundary

- **WHEN** the transaction-history ingest is configured for every tenth minute
- **THEN** it fires at :00, :10, :20, :30, :40 and :50 of each hour in the market-hours
  zone, regardless of when the application started

#### Scenario: A restart does not move the schedule

- **WHEN** the application restarts between two boundaries
- **THEN** the next firing of every ticker is the next boundary, not an interval measured
  from boot — and no ticker fires between startup and its next boundary

#### Scenario: A reminder is owed while the process is restarting

- **WHEN** a reminder falls due during a restart
- **THEN** the reminder tick's next firing is its next boundary, and the reminder is delivered
  or recorded as missed by that firing according to its own grace period — not replayed from a
  schedule computed before the restart

#### Scenario: A scheduled report is owed while the process is restarting

- **WHEN** a research kind's cron time passes while the application is down
- **THEN** the report-schedule tick does not run it after startup; that kind's next run is its
  next cron firing

#### Scenario: An ingest cadence changes between firings

- **WHEN** the snapshot ingest fires at 10:00 on a one-minute cadence and the cadence becomes five
  minutes at 10:00:30
- **THEN** the next snapshot ingest fires at 10:05

### Requirement: Cadence stays in configuration only

The firing cadence of every ticker SHALL come from configuration; no cadence is hardcoded.
The interval durations that other behavior reads (market-hours arithmetic, status wording,
earnings validation) SHALL remain configured beside the cron expressions.

#### Scenario: Changing a cadence needs no code change

- **WHEN** the operator edits a ticker's cron expression in configuration and restarts
- **THEN** the ticker fires on the new expression, and no source change was required

### Requirement: A tick runs exclusively, across instances

A ticker's run SHALL be guarded by a lock shared through the database, held at most for a
configured maximum. While one instance holds the lock, the same tick on any other instance
does not execute.

#### Scenario: A second instance stays quiet

- **WHEN** two instances of the application share one database and one tick fires on both
- **THEN** exactly one instance runs the tick; the other skips it without error

#### Scenario: A crashed holder cannot wedge the schedule

- **WHEN** an instance dies while holding a tick's lock
- **THEN** the lock expires after the configured maximum and later ticks run normally

### Requirement: Missed ticks self-heal, not replay

A tick that could not fire (downtime, a busy scheduler thread, an expired lock window) SHALL
NOT be replayed. The next firing performs whatever work is owed, exactly as the tickers
already derive it from state.

#### Scenario: Downtime across boundaries

- **WHEN** the application is down across three sync boundaries
- **THEN** the first sync after startup runs once and covers the gap through its refetch
  window, and no catch-up firings occur

### Requirement: Every ticker has a thread of its own

The scheduler SHALL provide at least as many threads as there are tickers, so that no ticker's
run can be delayed by another's. Adding a ticker SHALL raise that provision with it.

This is stated because it has failed: on a shared pool the monitor's one-minute cycle queues
behind the ten-minute trade-history sync and misses consecutive cycles, taking every price capture
inside them with it. A ticker that cannot start on time is indistinguishable from one that is not
configured.

#### Scenario: A slow ticker does not delay a fast one

- **WHEN** a long-running ticker is executing and a one-minute ticker's boundary arrives
- **THEN** the one-minute ticker runs at its boundary rather than waiting for the long-running
  one to finish

#### Scenario: A ticker is added

- **WHEN** a new ticker is introduced
- **THEN** the scheduler's thread provision covers it, and a provision that no longer covers
  every ticker fails the build rather than silently queueing them
