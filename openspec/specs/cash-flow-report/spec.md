# cash-flow-report Specification

## Purpose
States how much cash entered and left the account, and the net of the two, per day, week, month
and year. It is a daily report file built from the cached cash movements, so the user can see over
time how much new money they are putting in.

## Requirements

### Requirement: The report groups cash flow by day, week, month and year

The report SHALL show one row per period with Cash in, Cash out, Net and the movement count. It
SHALL be switchable between Day, Week, Month and Year groupings without script, and SHALL open on
Month. It SHALL offer a From–To date range filter where the viewer runs script. Weeks SHALL be ISO
weeks. Every figure SHALL come from the same period totals the system reports for cash flow over a
period. Cash out SHALL keep the broker's negative sign, and Net SHALL be Cash in plus Cash out.

#### Scenario: A month with a deposit and a withdrawal

- **WHEN** a month holds a €1,000 deposit and a €200 withdrawal
- **THEN** that month shows Cash in €1,000, Cash out −€200, Net €800 and two movements

#### Scenario: Switching the grouping in a viewer that strips script

- **WHEN** the reader switches from Month to Week in a viewer that runs no script
- **THEN** the weekly rows and chart show

#### Scenario: Weeks are ISO weeks

- **WHEN** movements fall on Sunday 4 October and Monday 5 October 2026
- **THEN** they land in two different weeks

### Requirement: Empty periods are shown, except by day

In the Week, Month and Year groupings, the report SHALL show every period from the one holding the
earliest stored movement up to the current one, and a period with no movement SHALL appear as a
zero row with a movement count of zero. The Day grouping SHALL show only days that hold a movement.

#### Scenario: A month with no movement

- **WHEN** no deposit or withdrawal falls in August, and July and September hold some
- **THEN** the Month grouping shows an August row with Cash in, Cash out and Net of zero and no
  movements

#### Scenario: A day with no movement

- **WHEN** no movement falls on a given day
- **THEN** the Day grouping has no row for that day

#### Scenario: The current period has no movement yet

- **WHEN** the report is built on the first day of a month and nothing has moved that day
- **THEN** the Month grouping shows the current month as a zero row

### Requirement: The movements are listed as the broker reported them

The report SHALL list every movement it summed, with its date, kind, amount, status and the
broker's description, newest first. It SHALL NOT reclassify, merge or hide a movement on account of
its description. A movement the broker labelled a deposit SHALL count as cash in, even where its
description suggests something else.

#### Scenario: A pair that cancels out

- **WHEN** the broker reports a deposit and a withdrawal of the same amount, both described as
  "Migration Cash"
- **THEN** both are listed and counted, each in its own direction, and the period's Net is
  unchanged by the pair

#### Scenario: A dividend the broker filed as a deposit

- **WHEN** a movement of kind deposit carries the description "Dividend … (Transfer Baader Bank)"
- **THEN** it is listed and counted as cash in with that description shown, and it is not moved
  into income

### Requirement: The report states its settlement basis

The report SHALL state which settlement basis its figures are on. Where any period's settled and
all-status figures differ, the report SHALL show both figures for that period, each labelled. Where
they agree for every period, the report SHALL say so once instead of repeating the figures.

#### Scenario: Every movement settled

- **WHEN** every stored movement is settled
- **THEN** the report shows one set of figures and states that the settled and all-status bases
  agree

#### Scenario: A deposit confirmed but not settled

- **WHEN** a deposit in the current week is confirmed but not yet settled
- **THEN** that week shows its settled and its all-status figures separately, each labelled with
  its basis

### Requirement: The report names the start of its history

The report SHALL state the date of the earliest stored movement as the start of the history it
covers. Where no movement is stored, it SHALL say so and show no periods, rather than showing zero
rows.

#### Scenario: History from the first deposit

- **WHEN** the earliest stored movement is on 28 July 2022
- **THEN** the report says its history begins on 28 July 2022, and its first Month row is July 2022

#### Scenario: Nothing stored

- **WHEN** no cash movement has been stored
- **THEN** the report says no cash movements are stored, and points to the cash backfill, instead
  of showing a table of zeros

### Requirement: The headline leads with the whole history

The report's headline SHALL show, in order, Overall — every stored movement — then this week, this
month and this year, each with Net, Cash in, Cash out and the movement count. It SHALL NOT show a
card for today alone.

#### Scenario: A day with no movement

- **WHEN** the report is built on a day that moved no cash
- **THEN** the headline shows Overall, this week, this month and this year, and no Today card

### Requirement: Each period carries its cumulative net

Every period row SHALL show the cumulative net from the earliest stored movement through that
period, summed before rounding, so the newest row's cumulative equals Overall's net. A period with
no movement SHALL carry the cumulative of the period before it.

#### Scenario: An empty month

- **WHEN** July nets €800 and August holds no movement
- **THEN** August shows a Net of zero and a cumulative of €800

### Requirement: The chart plots the cumulative net apart from the period's flows

The report SHALL chart each grouping's periods oldest first in two panels on one time axis: the
cumulative net as a line in the upper panel, and below it Cash in drawn above zero, Cash out below
it, and the period's Net as a line across both. The series SHALL be distinguishable without colour
and drawn without script. The chart and the table SHALL plot the same rounded figures.

#### Scenario: Read on the phone

- **WHEN** the report is opened in Telegram's viewer
- **THEN** the chart renders both panels with a legend naming In, Out, Net and the cumulative net

### Requirement: The report reconciles with the projection's net contribution

Where the projection's configured exclusions leave movements out of net contribution, the report
SHALL state the projection's net contribution, how far it falls below Overall's net, and list each
excluded movement with the rule that excluded it, using the projection's own rule over the same
movements. The list SHALL be closed until the reader opens it, without script. Where nothing is
excluded, the report SHALL carry no such note.

#### Scenario: Dividend transfers excluded by the projection

- **WHEN** the projection excludes two dividend transfers of €6.77 and €0.22
- **THEN** the report says the projection's net contribution is €6.99 below Overall and lists both,
  each with its rule

#### Scenario: Nothing excluded

- **WHEN** no configured rule matches any stored movement
- **THEN** the report shows no reconciliation note

### Requirement: Only the account currency is summed

The report SHALL sum only movements in the account currency. It SHALL leave a movement in any other
currency out without converting it, and SHALL state how many were left out.

#### Scenario: A movement in USD

- **WHEN** one stored movement is in USD and the account currency is EUR
- **THEN** it is in no total, and the report says one movement in another currency was left out

### Requirement: The report is built without the broker

The report SHALL be built from the stored cash movements. It SHALL make no broker call beyond the
session check every report makes, and SHALL carry the session mode and agent mode like every
report.

#### Scenario: Built while the broker is rate-limited

- **WHEN** the broker refuses calls and the report is generated
- **THEN** the report is written from the stored movements and states the session mode as checked

### Requirement: The report is sendable from chat

The report SHALL be a report kind that the existing report listing and sending can name, so that
asking in chat for the cash flow report sends the newest one written. Asking in chat for cash flow
figures SHALL be answered from the existing cash flow tool, not from the file.

#### Scenario: Asked in chat for the report

- **WHEN** the user asks in chat for the cash flow report
- **THEN** the newest Cash Flow file is sent, and the reply names the date it was written

#### Scenario: Asked in chat how much went in this month

- **WHEN** the user asks in chat how much they paid in this month
- **THEN** the answer quotes the figures the cash flow tool returns for this month and sends no
  file
