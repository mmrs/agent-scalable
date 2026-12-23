# broker-ingest Specification

## Purpose

The ingest layer is the only part of the system that reads the broker. It copies what the broker
reports into the database on cadences the user sets, so every other part of the system works from
stored data and never waits on, or spends the rate limit of, the broker.

## Requirements

### Requirement: Only ingest reads the broker

No component other than the ingest layer SHALL invoke the broker CLI, except the read-only sign-in
started on the user's request. Console pages, MCP tools, chat, reports, digests, notices and the
verdict engine SHALL read stored data only. A test SHALL fail the build when any other code depends
on the broker client.

#### Scenario: A chat question costs no broker call

- **WHEN** the user asks in chat how the portfolio is doing
- **THEN** the answer is built from the stored snapshot and the broker invocation count does not
  change

#### Scenario: A reader that reaches the broker fails the build

- **WHEN** a class outside the ingest layer and the sign-in paths gains a dependency on the broker
  client
- **THEN** the architecture test fails naming that class

### Requirement: Each dataset is ingested into its own store

The ingest layer SHALL write each dataset it reads to the database as the broker reported it. The
datasets are: the portfolio snapshot (holdings, watchlist, account total, cash balance), the session
mode, and the transaction history together with its cash movements, income records and transaction
details. A stored portfolio snapshot SHALL be written whole, so readers never see holdings from one
read beside a total from another.

#### Scenario: One snapshot, one read

- **WHEN** a snapshot ingest reads holdings, watchlist, overview and cash breakdown
- **THEN** one stored snapshot carries all four with the instant they were read

#### Scenario: A failed optional figure is stored as missing

- **WHEN** the cash breakdown read fails but holdings succeed
- **THEN** the stored snapshot carries the holdings and an absent cash balance, not zero

### Requirement: Each dataset has its own live cadence

Each dataset SHALL be ingested on its own cron setting, in the configured civil zone. A confirmed console change to a cadence SHALL take effect from the next firing without a
restart, and a cadence changed from `-` back to a cron SHALL resume without one. A dataset whose cron is `-` SHALL not be ingested on a schedule.

#### Scenario: Slowing the snapshot from the console

- **WHEN** the user changes the snapshot cadence from every minute to every five minutes and
  confirms
- **THEN** the next snapshot ingest fires on the five-minute boundary and no restart is needed

#### Scenario: Two cadences move independently

- **WHEN** the trade-history cadence changes
- **THEN** the snapshot cadence is unchanged

### Requirement: A cadence cannot outrun the protected floor

Each dataset SHALL have a minimum interval held in protected configuration that the console cannot
change. A cadence whose firings would come closer together than that floor SHALL be refused on
save, naming the floor, and the previous cadence SHALL remain in force.

#### Scenario: Too fast is refused

- **WHEN** the snapshot floor is 30 seconds and the user saves a cadence firing every 10 seconds
- **THEN** the change is refused with the floor named and the old cadence keeps running

### Requirement: Freshness is recorded per dataset

For each dataset the system SHALL record the last attempt, the last success and the last error with
its time. A reader that shows stored data SHALL be able to state how old it is. A failure SHALL be
recorded at once and SHALL NOT overwrite the last successful data.

#### Scenario: Broker down, data kept

- **WHEN** a snapshot ingest times out
- **THEN** the last stored snapshot remains, and its dataset shows the error, its time, and the
  time of the last success

### Requirement: The session mode is stored with the time it was checked

The session mode SHALL be ingested on its own cadence and stored with the instant it was checked. A
broker read during any ingest that reports the session as not logged in SHALL update the stored
session mode at once. Readers SHALL state the stored mode, and SHALL NOT state READ-ONLY when none
has been stored.

#### Scenario: An expired session is noticed by the next ingest

- **WHEN** a snapshot ingest is refused because the session ended
- **THEN** the stored session mode reads NOT LOGGED IN from that moment, without waiting for the
  session cadence

#### Scenario: No check, no claim

- **WHEN** no session mode has ever been stored
- **THEN** readers show it as unknown

### Requirement: Alerts are evaluated from each new snapshot

After each successful snapshot ingest, the verdict and watchlist rules SHALL be evaluated against
that stored snapshot and alerts delivered as before. Evaluation SHALL issue no broker call. Price
bars, account value and held positions SHALL be captured from the same snapshot.

#### Scenario: Alert latency unchanged

- **WHEN** a holding crosses its sell line and the next snapshot ingest stores the new price
- **THEN** the SELL alert goes out in that same cycle, as it does today

### Requirement: A person can ask for a refresh

The user SHALL be able to request an immediate ingest of a dataset through an MCP tool. The console
SHALL NOT offer one, because nothing the console serves may cause a broker call.
A request that arrives while that dataset is being ingested, or within its floor of the last
success, SHALL be answered with the stored data and its age rather than a new read. A request SHALL
be refused while the rate-limit breaker is open, stating when it closes.

#### Scenario: Double click, one read

- **WHEN** the user asks for a refresh twice within the floor
- **THEN** the broker is read once and both answers carry the same snapshot

#### Scenario: Rate limited

- **WHEN** the breaker is open and the user asks for a refresh
- **THEN** no broker call is made and the reply states when reads resume
