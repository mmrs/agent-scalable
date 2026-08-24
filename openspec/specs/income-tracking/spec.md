# income-tracking Specification

## Purpose
The account's non-trade cash records — distributions, interest and standalone tax bookings — are
cached and enriched with the broker's own gross/withheld itemisation, so income can be reported and
reconciled against the broker's display without ever being confused with realized capital gains.

## Requirements

### Requirement: Income records are cached as the broker reports them

The system SHALL cache the account's `DISTRIBUTION`, `INTEREST`, `TAX` and `TAX_RETURN` cash
records, keyed by the broker's own transaction id so that re-reading a record is an upsert rather
than a duplicate. Each cached record SHALL carry the amount, the event time, the kind, the status
and the related instrument identifier where the broker supplies one. Records the broker reports
without a related instrument SHALL be stored with none, never with a guessed or inferred one.

The trade cache SHALL continue to hold only trades: an income record never enters it, and no cached
trade is reclassified by this change.

#### Scenario: A distribution is cached with its instrument

- **WHEN** a sync reads a settled distribution the broker attributes to an instrument
- **THEN** an income record is stored under the broker's transaction id, carrying the amount, the
  event time, the kind, the status and that instrument's identifier

#### Scenario: Interest is cached without an instrument

- **WHEN** a sync reads an interest credit, which the broker reports with no related instrument and
  no description
- **THEN** the record is cached with no instrument attributed, and is still reportable

#### Scenario: Re-reading a record does not duplicate it

- **WHEN** a record already cached is read again by a later sync
- **THEN** the stored record is updated in place, and the collection gains no second copy

### Requirement: An income record carries the broker's gross and withheld figures

For every cached income record the system SHALL fetch the broker's per-transaction detail record — a
read-only command — and store the gross amount and the withheld tax amount exactly as reported.

Income tax SHALL be stored as the single total the broker states for a cash record, never split
into capital-gains, solidarity and church components: the broker does not itemise a cash record that
way, and inventing the split would state a figure nobody reported.

A figure the broker does not report SHALL be stored as absent. Absent MUST NOT be rendered, totalled
or reasoned about as zero, so that an unenriched record can never pose as one on which no tax was
withheld.

A detail record that itemises the payment and states no withholding is a different case: that is the
broker reporting none, not failing to report. Such a record SHALL be treated as enriched with zero
withheld — a payment under a tax-free allowance is a real answer, and re-asking for a figure the
broker has already declined to state costs a call per attempt for ever.

#### Scenario: Enrichment stores gross, withheld and net

- **WHEN** the detail record for a distribution reports a gross amount and a tax amount
- **THEN** both are stored on the cached record, and the net is the amount the broker already
  credited — the three are consistent without any figure being derived by subtraction from a
  reported total

#### Scenario: A payment with no withholding is a known answer

- **WHEN** a detail record carries the payment's own figures but states no withholding
- **THEN** the record counts as enriched with zero withheld, rather than being asked about again
  on every later tick

#### Scenario: A failed detail fetch loses the enrichment, not the record

- **WHEN** the detail call fails or is rate-limited
- **THEN** the income record remains cached and unenriched, a later tick retries it, and the failure
  never blocks the sync

#### Scenario: An unenriched record is never counted as untaxed

- **WHEN** income is totalled while some records are unenriched
- **THEN** the unenriched records contribute no tax figure and are reported as not covered, rather
  than contributing zero withheld

### Requirement: Existing income is backfilled under the broker's limits

Income the account received before this capability existed SHALL be recoverable in full, both the
records and their figures, without an operator emptying any cache.

Records older than what the ordinary sync asks for SHALL be fetchable in a bounded, explicitly
requested pass rather than by re-reading the entire transaction history.

Figures SHALL be filled gradually, paced so that backfill never exceeds the broker's rate limits and
never competes with a live sync or a monitor cycle. Backfill SHALL be resumable: an interrupted run
continues from what is still unenriched rather than restarting.

The number of detail reads one sync may spend SHALL NOT increase because income exists: the existing
per-tick budget is a ceiling across trades and income together, not one budget each.

#### Scenario: History older than the sync's window is recovered

- **WHEN** income exists on the account with event times older than the window the ordinary sync
  asks the broker for
- **THEN** a bounded backfill pass caches those records, and the ordinary sync keeps them current
  from then on

#### Scenario: Income does not raise a tick's detail spend

- **WHEN** a sync runs with both trades and income records awaiting enrichment
- **THEN** the detail reads that sync makes stay within the single configured per-tick budget, and
  the remaining records wait for the next sync

#### Scenario: Backfill of figures is throttled and resumable

- **WHEN** dozens of historical income records await enrichment
- **THEN** the system enriches them in small paced batches across successive ticks, stops for the
  configured cool-off when the broker signals rate limiting, and continues from the remaining
  unenriched records after a restart

### Requirement: Income is corrected and retracted the way trades are

The income cache SHALL be re-read over a rolling recent window on each sync, and reconciled over a
deeper window at a configured cadence, so that a record the broker corrects or retracts is updated
or disappears rather than lingering. Enrichment already stored for records outside the reconciled
window SHALL be permanent.

Income records the broker reports with an event time older than the rolling window at the moment
they first appear SHALL still be reachable — through the deeper reconciliation, a backfill, or
both — so that a record surfacing later than the time it is stamped with is not lost.

#### Scenario: A record that surfaces after its own window is still cached

- **WHEN** a record stamped with an event time older than the rolling window first appears in the
  broker's feed
- **THEN** it is cached by the deeper reconciliation rather than being permanently missed

#### Scenario: A retracted distribution disappears

- **WHEN** a record inside the reconciled window is absent from a fresh read of that window
- **THEN** it is removed from the cache and stops contributing to every income figure

### Requirement: The P&L report states income separately from realized gains

The realized profit-and-loss report SHALL present income in its own section, stating gross, withheld
and net.

Within that section, distributions SHALL be presented grouped by the instrument that paid them, and
income the broker reports without a related instrument — interest, and standalone tax bookings —
SHALL be presented separately rather than as instrument-less rows inside that grouping. Income of
every kind SHALL also be presented per year.

Standalone tax bookings SHALL NOT be counted as income. Their amount is tax charged or refunded
rather than a payment received, so it SHALL be reported through the withheld figures — sign-inverted,
so cash leaving reads as tax taken and a refund as negative withholding — and SHALL NOT be added to
any net income total. Their number SHALL be stated, so a reader can see the section covers them.

Beyond that, no kind SHALL be omitted because it does not fit the instrument grouping: a total
labelled as income covers every cached income record, or states which it covers.

The per-year withheld figure SHALL include both parts — what was held back from the payments and
what the standalone bookings charged or refunded in that year — because that is the figure a tax
return is checked against.

Income SHALL NOT be added into the realized capital-gains figures, and no total combining the two
SHALL be presented: a dividend is not a capital gain, and one number spanning both corresponds to
nothing the broker or a tax form states. The existing realized figures keep their present meaning.

The report SHALL state how much of the income it covers — how many records are enriched against how
many are cached — in the same way it states unmatched sales, so a total can be judged rather than
assumed complete.

#### Scenario: A tax refund is not reported as income earned

- **WHEN** the cache holds a distribution and a standalone tax refund
- **THEN** net income is the distribution alone, the refund appears as negative withholding in the
  year it falls in, and the number of tax bookings the section covers is stated

#### Scenario: Interest is reported without being forced into the instrument grouping

- **WHEN** the report is built for an account holding both distributions and interest
- **THEN** the distributions appear grouped by the instrument that paid each, the interest appears
  in its own presentation with no instrument attributed, and neither is dropped from the section's
  stated totals

#### Scenario: Income appears beside realized gains, not inside them

- **WHEN** the P&L report is built for an account with both sales and distributions
- **THEN** the realized tables and their totals are exactly what they would have been without any
  income record, and the income section reports gross, withheld and net on its own

#### Scenario: Partial coverage is stated, not hidden

- **WHEN** the report is built while some cached income records are unenriched
- **THEN** the income section states the covered and cached counts, and its withheld total is
  explicitly the total over the covered records only

#### Scenario: An account with no income

- **WHEN** the report is built for an account the broker reports no income records for
- **THEN** the income section states that there are none, rather than presenting zeroes that read as
  a measured result

### Requirement: Income figures come from the broker, never from arithmetic on missing data

Every income figure the system reports SHALL trace to a value the broker stated. The system SHALL
NOT derive a gross from a net by applying a tax rate, infer a withholding rate from other records,
or fill a missing figure with a plausible value.

Figures in different currencies SHALL NOT be added together, and the system SHALL NOT convert
between them: a converted figure states a rate nobody supplied. Income the report cannot total
alongside the rest SHALL be reported as excluded rather than silently dropped or silently summed.

#### Scenario: Income in another currency is named, not summed

- **WHEN** the cache holds income in a currency other than the one the report totals in
- **THEN** those records are left out of every total and their number is stated, rather than being
  added to a total that prints a single currency's sign

#### Scenario: A missing gross is reported missing

- **WHEN** a record's detail response omits the gross amount
- **THEN** that record is reported as unenriched, and no gross is computed for it from its net
