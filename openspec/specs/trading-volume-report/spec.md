# trading-volume-report Specification

## Purpose
States how much the account traded — bought, sold and their total, in the report currency — per
day, week, month and year, as a report file and as figures a chat answer can quote.

## Requirements

### Requirement: Volume is the value of the trades

The system SHALL count a buy at its trade amount and a sale at its value before the tax the broker
withheld at settlement. Volume for a period SHALL be Bought plus Sold for that period. Fees SHALL
NOT be counted, since the broker bills them as separate cash transactions.

#### Scenario: A sale with tax withheld

- **WHEN** a sale settled at €1,180 after €70 of tax was withheld
- **THEN** it counts as €1,250 sold

#### Scenario: A period's volume

- **WHEN** a month holds €1,000 of buys and €1,250 of sales
- **THEN** that month shows Bought €1,000, Sold €1,250 and Volume €2,250

### Requirement: A sale without its tax detail is counted and disclosed

When a sale's tax detail has not been fetched yet, the system SHALL count it at its settled amount
and SHALL state on the report how many sales in the report were counted that way. It SHALL NOT
estimate the missing tax.

#### Scenario: One sale awaiting enrichment

- **WHEN** one sale in the history has no tax detail yet
- **THEN** it counts at its settled amount and the report says one sale was counted before its tax
  detail arrived

#### Scenario: Every sale enriched

- **WHEN** every sale carries its tax detail
- **THEN** the report carries no such notice

### Requirement: Only settled trades in the report currency count

The system SHALL count every filled buy and sale in the report currency, savings-plan purchases
included. It SHALL exclude cancelled and pending trades. It SHALL exclude trades in any other
currency without converting them, and SHALL state how many were excluded.

#### Scenario: A USD trade

- **WHEN** the history holds two trades in USD and the report currency is EUR
- **THEN** neither is counted and the report says two trades in another currency were excluded

#### Scenario: A cancelled order

- **WHEN** a buy was cancelled
- **THEN** it counts toward nothing

### Requirement: The report groups by day, week, month and year

The report SHALL show one row per period with Volume, Bought, Sold and the trade count, switchable
between Day, Week, Month and Year groupings without script. It SHALL offer a From–To date range
filter where the viewer runs script. A period with no trades SHALL not appear as a zero row.

#### Scenario: Switching the grouping

- **WHEN** the reader switches from Month to Week in a viewer that strips script
- **THEN** the weekly rows and chart show

#### Scenario: Weeks are ISO weeks

- **WHEN** trades fall on Sunday 4 October and Monday 5 October 2026
- **THEN** they land in two different weeks

### Requirement: The chart plots Volume, Bought and Sold

The report SHALL chart each grouping's periods oldest first with three series — Volume, Bought and
Sold — distinguishable without colour, and drawn without script. The chart and the table SHALL
plot the same rounded figures.

#### Scenario: Read on the phone

- **WHEN** the report is opened in Telegram's viewer
- **THEN** the chart renders with all three series and a legend

### Requirement: The report is built without the broker

The report SHALL be built from the stored trade history and the stored session mode, making no
broker call, and SHALL carry the session mode and agent mode like every report.

#### Scenario: Built while the broker is rate-limited

- **WHEN** the broker refuses calls and the volume page is opened
- **THEN** the page is built from the stored trades and states the stored session mode with the
  time it was checked

### Requirement: Volume figures are available on request

The system SHALL offer a tool that returns Volume, Bought, Sold and the trade count for today, this
week, this month and this year, built from stored trades. A period with no trades SHALL be returned
as absent, not as zero volume. The returned figures SHALL be the ones the console page shows. The
tool SHALL write no file.

#### Scenario: Asked in chat how much was traded this week

- **WHEN** the user asks in chat how much they traded this week
- **THEN** the answer quotes this week's Volume, Bought and Sold from the tool and sends no file

#### Scenario: Asked in chat for the report

- **WHEN** the user asks in chat for the volume report
- **THEN** the answer gives the figures from the tool, names the console's volume page, and sends
  no file

#### Scenario: Nothing traded today

- **WHEN** no trade filled today
- **THEN** today is returned as absent and the answer says nothing was traded today
