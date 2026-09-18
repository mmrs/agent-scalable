# cash-flow-tracking Specification

## Purpose

The account's cash movements — money paid in and money taken out — are the one input no stored
figure carries, so the agent can say what a position is worth but not what was contributed to reach
it. This capability caches those movements as the broker reports them and answers what went in and
out over a period, always on a stated settlement basis.

## Requirements

### Requirement: Cash movements are cached as the broker reports them

The system SHALL store the account's cash movements — deposits, withdrawals and the cash transfer
kinds — under the broker's own transaction id, carrying the amount, the event date, the broker's
cash type, the status and the description as reported. The kinds counted SHALL be configured, not
fixed in code, and a cash type the configuration does not name SHALL be left unstored rather than
admitted under a kind nobody chose.

A cash movement names no instrument. The system SHALL NOT attach one by inference.

#### Scenario: A deposit is stored under the broker's id

- **WHEN** the sync reads a deposit from the broker's transaction feed
- **THEN** a cash record is stored under the broker's transaction id carrying its amount, event
  date, cash type, status and description, and no instrument

#### Scenario: The same record observed twice is one record

- **WHEN** a cash movement already stored is returned again by a later sync or by the backfill
- **THEN** the stored record is updated in place and the store gains no second copy

#### Scenario: An unconfigured cash type is not stored

- **WHEN** the feed carries a cash type the configuration does not name
- **THEN** the record is not stored, and no total the system reports includes it

### Requirement: Caching cash costs no additional broker call

Cash movements SHALL be taken from the transaction pages the sync already fetches. The system SHALL
NOT issue a per-tick broker call whose purpose is cash.

#### Scenario: A sync tick fetches cash without asking for it

- **WHEN** a sync tick pages the broker's transaction feed
- **THEN** the cash movements on those pages are stored, and the number of broker calls the tick
  makes is unchanged from before this capability existed

### Requirement: Cash movements older than the sync window are backfilled on request

Cash movements predating the sync's refetch window SHALL be fetchable by an explicitly requested
backfill that asks the broker only for the configured cash kinds, rather than paging the whole
transaction history. The backfill SHALL be safe to run repeatedly, and SHALL report what it
fetched, what it wrote and what was already held.

The backfill SHALL never run automatically.

#### Scenario: A first backfill seeds the history

- **WHEN** the backfill is requested against an account whose cash history predates the sync
- **THEN** the older cash movements are stored, and the result states how many were fetched and
  how many written

#### Scenario: A second backfill writes nothing new

- **WHEN** the backfill is requested again with no new cash movements since
- **THEN** every record is reported as already held and the store is unchanged

### Requirement: Cash totals state their settlement basis

A cash movement carries the broker's status, and a settled movement is not the same fact as a
confirmed one. Every total the system reports over cash SHALL state which basis it is on, and
SHALL report the settled figure and the all-status figure separately whenever the two differ.

The system SHALL NOT silently choose one basis, and SHALL NOT sum across bases into a single
unlabelled number.

#### Scenario: An unsettled deposit is reported on both bases

- **WHEN** a period contains a confirmed-but-unsettled deposit
- **THEN** the answer states the settled net and the all-status net as separate figures, each
  labelled with its basis

#### Scenario: A fully settled period reports one figure

- **WHEN** every cash movement in the period is settled
- **THEN** the two bases agree and the answer says so rather than repeating the same number
  without explanation

### Requirement: Cash flow over a period is reportable

The system SHALL answer, for a requested period, how much cash entered the account, how much left
it, and the net of the two, from stored records rather than from a figure computed elsewhere. The
answer SHALL identify the period it covers and SHALL list the movements it summed.

Where the stored history does not reach back to the start of the requested period, the answer SHALL
say so rather than presenting a total over a partial record as if it were complete.

#### Scenario: A month's net new cash is reported

- **WHEN** cash flow is requested for a calendar month
- **THEN** the answer gives cash in, cash out and the net for that month, on both settlement bases,
  with the individual movements listed

#### Scenario: A period reaching before the stored history is flagged

- **WHEN** cash flow is requested for a period starting before the earliest stored cash record
- **THEN** the answer states that the history does not cover the whole period, naming the earliest
  record it holds, rather than reporting a total as complete

### Requirement: Cash movements are never counted as income or as trades

A deposit is not income and not a trade. The system SHALL keep cash movements distinct from both in
every figure it reports: no cash movement SHALL appear in an income total, in realized profit and
loss, or in any FIFO matching of sales against purchases.

#### Scenario: Income totals exclude cash movements

- **WHEN** an income total is reported for a period containing deposits and withdrawals
- **THEN** the income figure covers only the income kinds, and no deposit or withdrawal is added to
  it

#### Scenario: Realized P&L is unaffected by cash movements

- **WHEN** realized profit and loss is computed over a history containing cash movements
- **THEN** the FIFO matching pairs sales against purchases only, and every realized figure is
  identical to what it would be with no cash movement stored at all
