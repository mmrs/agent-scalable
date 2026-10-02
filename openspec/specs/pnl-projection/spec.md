# pnl-projection Specification

## Purpose
States how much of the account's value is the user's own money, what the account has earned on it
at a money-weighted rate, and where its total goes if that rate or a stated alternative holds —
every figure computed by the server from held data, and every projection labelled as an
extrapolation rather than a forecast.

## Requirements

### Requirement: Net contribution is cash in minus cash out, with non-contributions named

The system SHALL report net contribution as the sum of the account's cash movements — deposits and
cash transfers in, less withdrawals and cash transfers out — over the whole cached history, on the
settlement bases the cash capability defines.

A cash movement whose description matches a configured reclassification pattern SHALL be excluded
from net contribution. Each exclusion SHALL be listed with its date, amount, description and the
pattern it matched. The patterns SHALL be configured, not fixed in code.

The system SHALL report how far back the cash history reaches, and SHALL NOT present net
contribution as complete when the cache does not reach the account's first movement. A cached
trade dated before the first cached movement is the evidence that it does not: no purchase
predates the money that paid for it. While net contribution is incomplete, lifetime P/L and the
rate SHALL NOT be stated.

#### Scenario: A dividend booked as a deposit is not a contribution

- **WHEN** the cash history holds a deposit described as a dividend transfer, and a configured
  pattern matches that description
- **THEN** net contribution excludes it, and the answer lists it under the pattern it matched

#### Scenario: A paired booking nets out and is shown

- **WHEN** a deposit and a withdrawal of equal amount both match a configured pattern
- **THEN** neither counts toward net contribution, and both appear in the exclusion list

#### Scenario: A history that starts late is stated

- **WHEN** the earliest cached cash movement is not the account's first
- **THEN** the answer states the date the history starts, does not call net contribution
  complete, and states neither lifetime P/L nor the rate

### Requirement: Lifetime P/L is the broker's total less net contribution

The system SHALL report lifetime P/L as the broker's own total account value, holdings and cash
together, less net contribution — and SHALL show both inputs beside the result.

When the broker does not supply its total, the system SHALL report lifetime P/L as unavailable and
SHALL NOT substitute a sum of position values.

#### Scenario: Both inputs are shown

- **WHEN** lifetime P/L is reported
- **THEN** the broker total, the net contribution and their difference are all in the answer

#### Scenario: A missing broker total is not replaced

- **WHEN** the broker's total account value is unavailable
- **THEN** lifetime P/L, the return rate and every projection are reported as unavailable, with
  the reason, and net contribution is still reported

### Requirement: Lifetime P/L is broken down into what made it

Wherever lifetime P/L is stated, the system SHALL state beside it what it is made of: realized
profit and loss, as the realized P&L report states it; unrealized profit and loss on the open
positions the broker prices; dividends and interest received; standalone tax bookings; and the
remainder, named as fees and other movements. The parts SHALL add up to lifetime P/L exactly.

The realized part SHALL be the same figure the realized P&L report states, from the same ledger.
Holdings the broker gives no price for, and sales no purchase accounts for, SHALL be counted and
named, since their effect falls in the remainder.

When the open positions cannot be read, the breakdown SHALL be reported as unavailable, with the
reason, and lifetime P/L SHALL still be stated.

#### Scenario: The parts add up to lifetime P/L

- **WHEN** lifetime P/L is stated
- **THEN** realized, unrealized, dividends and interest, tax bookings and the remainder are stated
  beside it, and they sum to it

#### Scenario: The realized part matches the P&L report

- **WHEN** the projection and the realized P&L report are generated over the same cached trades
- **THEN** the projection's realized part equals the P&L report's realized total

#### Scenario: Unreadable positions leave lifetime P/L standing

- **WHEN** the holdings read fails
- **THEN** lifetime P/L is still stated, and the breakdown says it is unavailable and why

### Requirement: The return rate is money-weighted and solved deterministically

The system SHALL report the annualised money-weighted return implied by the dated, non-excluded
cash flows and today's broker total. The same inputs SHALL always produce the same rate.

When no rate within the configured bounds satisfies the cash flows, the system SHALL say so and
SHALL NOT report a rate.

#### Scenario: Irregular deposits are handled by their dates

- **WHEN** deposits and withdrawals occur at irregular intervals, with months containing none
- **THEN** the rate is computed from each movement's own date, and no regular schedule is assumed

#### Scenario: An unsolvable history yields no rate

- **WHEN** no rate within the configured bounds balances the cash flows against today's total
- **THEN** the answer states that the rate could not be determined, and the projection reports
  only the scenarios that do not depend on it

#### Scenario: Same inputs, same rate

- **WHEN** the rate is computed twice over identical cash flows and an identical total
- **THEN** both answers carry the identical rate

### Requirement: Projections compound today's total under stated scenarios

The system SHALL project today's broker total forward over each configured horizon, under each of
these scenarios: the measured money-weighted rate, a rate of zero, and each configured scenario
rate. An annual rate SHALL be converted to a monthly one by compounding, not by division.

The caller SHALL be able to supply a monthly contribution, negative included; when none is
supplied, the projection SHALL assume none.

When a scenario reaches zero or below within a horizon, the system SHALL report the month it does
and SHALL NOT report a negative value.

#### Scenario: No future deposits by default

- **WHEN** a projection is requested without a monthly contribution
- **THEN** each value is today's total compounded at the scenario's rate alone, and the answer
  states that no future contribution was assumed

#### Scenario: A zero rate is answered without dividing by zero

- **WHEN** a scenario's rate is zero
- **THEN** each projected value is today's total plus the contributions over the horizon

#### Scenario: A draining scenario reports depletion

- **WHEN** a negative monthly contribution would take a scenario's value to zero within a horizon
- **THEN** that scenario reports the month the account is exhausted instead of a value

### Requirement: Every projection states what it is

Every answer carrying a rate or a projection SHALL state that it extrapolates past cash flows and
is not a forecast or advice, that it is pre-tax on unrealized gains, the date range of the history
it rests on, which scenarios are measured and which are configured, and the monthly contribution
assumed.

#### Scenario: A projection carries its basis

- **WHEN** any projection is returned
- **THEN** it carries the extrapolation notice, the pre-tax notice, the history's date range and
  the assumed monthly contribution

### Requirement: A generation costs three broker reads and no transaction call

The system SHALL compute net contribution, realized P/L and income from the stores the sync
already fills. A generation SHALL read from the broker only the account total, the cash balance
and the holdings, beside the cached session check every report makes, and SHALL NOT issue a
transaction or cash-history call.

#### Scenario: A projection request reads only the totals

- **WHEN** a projection is generated, on schedule or on request
- **THEN** the broker calls made are the account-total, cash-balance and holdings reads and at
  most the session check, and no transaction call is made

### Requirement: The projection is rendered as an archived report

Each generation SHALL write an HTML report into the report archive and list it on the archive
index under its own kind. The report SHALL show net contribution, broker total and lifetime P/L with its breakdown,
a chart of every scenario over the longest configured horizon, the horizon-by-scenario table, the
exclusion list, and every notice the basis requirement names. It SHALL state the CLI session mode
and the agent mode.

Every figure on the page SHALL come from the server. The page SHALL NOT compute or recompute a
figure in the browser.

#### Scenario: The report carries its stamps and basis

- **WHEN** the report is written
- **THEN** it states the session mode, the agent mode, the extrapolation and pre-tax notices, the
  history's date range and the assumed monthly contribution

The archived page SHALL always assume no monthly contribution, so a day's report means one thing
whoever asked for it. A projection requested with a contribution SHALL return its figures without
writing or replacing an archived page.

#### Scenario: A what-if leaves the day's report alone

- **WHEN** a projection is requested with a monthly contribution after the day's report was written
- **THEN** the figures for that contribution are returned, and the archived page for the day is
  unchanged

#### Scenario: The report is sent on request

- **WHEN** the user asks for the projection report to be sent
- **THEN** the latest projection report is delivered as a file, as the other report kinds are

### Requirement: The report is generated daily after the market close

On every trading day the system SHALL generate the projection report once, after the market
close, at a time configured in the scheduled-report settings, with no monthly contribution. The
schedule SHALL have its own switch. A scheduled generation SHALL NOT push a message.

A scheduled generation that fails SHALL record the reason where background status reports it, and
SHALL NOT be retried in place.

#### Scenario: A trading day gets one report after the close

- **WHEN** a trading day's configured post-close time arrives and the schedule is enabled
- **THEN** a projection report for that day is written to the archive, and no chat message is sent

#### Scenario: A weekend gets none

- **WHEN** the day is not a trading day
- **THEN** no scheduled projection report is generated

#### Scenario: A failed run is visible

- **WHEN** the scheduled generation fails because the broker total cannot be read
- **THEN** background status names the projection report and the reason
