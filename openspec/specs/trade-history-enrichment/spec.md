# trade-history-enrichment Specification

## Purpose
The trade cache carries what the broker itemises per trade beyond the feed record — tax and
fees — so realized P&L can state what a sale actually netted, and the cache keeps that
enrichment permanently instead of discarding it on periodic rebuilds.

## Requirements

### Requirement: A settled sale carries its itemised tax and fees

When a sale reaches settled status, the system SHALL fetch the broker's per-transaction
detail record (a read-only command) and store its itemised tax and fee amounts on the cached
trade. Fields the broker reports empty are stored as absent, never as zero.

#### Scenario: Settlement enriches the trade

- **WHEN** a sale's status flips from filled to settled during a sync
- **THEN** the cached trade gains the broker's itemised capital-gains tax, solidarity tax,
  church tax and fee amounts as reported, and the settled proceeds

#### Scenario: Detail fetch failure does not lose the trade

- **WHEN** the detail call fails or is rate-limited
- **THEN** the trade remains cached un-enriched and a later sync retries the enrichment;
  the failure never blocks the sync itself

### Requirement: Historical sales are backfilled under the broker's limits

Sales cached before enrichment existed SHALL be enriched gradually, paced so backfill never
exceeds the broker's rate limits and never competes with a live sync or monitor cycle.

#### Scenario: Backfill is throttled

- **WHEN** hundreds of historical sales await enrichment
- **THEN** the system enriches them in small paced batches over multiple sync intervals,
  and stops for the configured cool-off when the broker signals rate limiting

### Requirement: P&L states settled cash and derives the pre-withholding gross

Settled trade amounts are cash after the broker's withholding, and the realized P&L SHALL
present its totals as exactly that. For every sale whose enrichment is stored, the P&L
SHALL derive the before-withholding gross by adding the stored tax back — never by
subtracting tax from a settled amount, which counts it twice — and SHALL mark sales
without stored tax as settled-only. The system never fabricates a tax figure by assumption
or arithmetic on missing data.

#### Scenario: Mixed enrichment stays honest

- **WHEN** the P&L is built while some sales are enriched and some are not
- **THEN** enriched sales carry a derivable before-withholding gross, unenriched sales show
  their settled amounts labeled as such, and totals state which sales the derivation covers

### Requirement: The cache reconciles a rolling window instead of wiping

The periodic full cache clear SHALL be replaced by a rolling deep reconciliation: at a
configured cadence the system re-fetches the configured deep window from the broker and
replaces that slice of the cache, so trades absent from the fresh fetch disappear and
corrections land. Trades older than the window, and their enrichment, are permanent.

#### Scenario: A cancelled trade inside the window disappears

- **WHEN** a trade cached last week no longer appears in the broker's feed for the deep
  window
- **THEN** the reconciliation removes it from the cache

#### Scenario: Enrichment outlives every reconciliation

- **WHEN** a sale older than the deep window was enriched
- **THEN** no scheduled process ever removes or re-fetches it; only an operator emptying
  the collection forces a cold rebuild, which re-pages the full history

#### Scenario: A restated amount invalidates stored enrichment

- **WHEN** a re-observed trade carries a different amount than the cached one it replaces
- **THEN** the stored tax and fees are dropped rather than carried onto figures they no
  longer describe, and the sale re-enters the backfill work list for a fresh detail fetch

### Requirement: Realized P&L never totals across currencies

A trade SHALL carry the currency the broker reported for it, stored as reported. Figures in
different currencies SHALL NOT be added together, and the system SHALL NOT convert between them:
a converted figure states a rate nobody supplied.

Trades the realized P&L cannot total alongside the rest SHALL be reported as excluded, with their
number stated, rather than silently dropped or silently summed. This is the rule `income-tracking`
already states for income; it applies to realized gains on the same terms.

A trade whose currency was never observed SHALL be stored with none. The system SHALL NOT record
the account's configured currency in its place — a stored value that was never read from the
broker is indistinguishable from one that was, and the guard then passes on an assumption.

#### Scenario: A foreign sale is named, not summed

- **WHEN** the realized P&L is built over a history containing a sale in a currency other than the
  one the report totals in
- **THEN** that sale is left out of every total and the number of excluded sales is stated, rather
  than being added to a total printing a single currency's sign

#### Scenario: An unobserved currency is not invented

- **WHEN** a cached trade carries no currency, because it was stored before currency was observed
- **THEN** it is treated as the report's own currency for totalling, and no value is written to the
  record to make it look observed

#### Scenario: Every reported figure still traces to the broker

- **WHEN** a trade record arrives from the broker with no currency stated
- **THEN** the record is stored with none rather than defaulting to the account's currency
