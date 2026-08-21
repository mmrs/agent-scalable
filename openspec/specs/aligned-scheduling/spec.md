# aligned-scheduling Specification

## Purpose
Background work fires at clock-aligned, configuration-declared times in the one civil zone,
so the next run of any ticker is predictable from a wall clock — and no two runs of the same
ticker can ever execute concurrently, even if a second instance appears.

## Requirements

### Requirement: Tickers fire on configured cron expressions in the civil zone

Each background ticker — the monitor cycle, the trade-history sync, the earnings digest tick,
and the earnings calendar sweep — SHALL fire according to a cron expression declared in
configuration, evaluated in the configured market-hours zone. No firing time is derived from
process start.

#### Scenario: Sync lands on the boundary

- **WHEN** the trade-history sync is configured for every tenth minute
- **THEN** it fires at :00, :10, :20, :30, :40 and :50 of each hour in the market-hours
  zone, regardless of when the application started

#### Scenario: A restart does not move the schedule

- **WHEN** the application restarts between two boundaries
- **THEN** the next firing of every ticker is the next boundary, not an interval measured
  from boot — and no ticker fires between startup and its next boundary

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
