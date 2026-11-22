# console-transactions Specification

## Purpose
TBD - created by archiving change add-transactions-page. Update Purpose after archive.

## Requirements

### Requirement: The console lists every stored transaction

The console SHALL serve a Transactions page listing every row of the stored transaction history,
whatever its kind, newest first, a page at a time. It SHALL show the stored figures only and SHALL
NOT compute any. It SHALL read the database alone and SHALL NOT reach the broker.

#### Scenario: Every kind is listed

- **WHEN** buys, sells, deposits and dividends are stored
- **THEN** the page lists all of them newest first, each with its stored amount, signed

### Requirement: The list can be filtered

The page SHALL filter by kind, by money in or out, by name or ISIN, and by a date range, and SHALL
keep the filters across pages.

#### Scenario: Money out only

- **WHEN** the owner chooses debit
- **THEN** only rows with a negative stored amount are listed
