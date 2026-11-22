# earnings-reaction-report Specification

## Purpose
Shows what a followed instrument's price did in the trading days after it reported earnings, beside
what it reported, as one rolling file built from the stored calendar and stored prices alone.

## Requirements

### Requirement: One row per earnings event, for held and watched names

The report SHALL hold one row per measured earnings event, covering every instrument the calendar
holds entries for, whether currently held, currently watched, or neither. Each row SHALL name the
instrument and its ticker. It SHALL carry the reporting date, the time of day the report landed as
the calendar records it, and the EPS estimate and actual as stored. It SHALL be tagged held,
watched, or no longer followed, according to the followed set the last completed calendar sweep
recorded. The page SHALL state when that sweep completed. Where no sweep has recorded the split
between held and watched, every row SHALL read as status unknown rather than as no longer followed.

#### Scenario: A held and a watched name report in the same week

- **WHEN** one held instrument and one watched instrument each have a reported entry that week
- **THEN** both appear as rows, one tagged held and one tagged watched

#### Scenario: A sold instrument keeps its rows

- **WHEN** an instrument with measured events is sold and leaves the watchlist
- **THEN** its rows remain in the report, tagged no longer followed, and no new rows are added
  for it

#### Scenario: The tag is as old as the last sweep

- **WHEN** a watched instrument is bought at 14:00, and the last sweep completed at 09:00 that day
- **THEN** that evening's report still tags it watched, and states that the tags date from 09:00

#### Scenario: No sweep has recorded the split yet

- **WHEN** the stored sweep record predates held and watched being recorded
- **THEN** every row reads as status unknown, and none reads as no longer followed

#### Scenario: A stock that reports four times has four rows

- **WHEN** the calendar holds four reported entries for one instrument across a year
- **THEN** the report holds four rows for it, one per entry

### Requirement: Every window is measured from the last close before the report

Each row SHALL present the price change after each configured window of trading days, shipped as
1, 5, 10, 20, 30 and 90. Every window in a row SHALL be measured from the same base and counted in the
venue's trading days, not calendar days. The windows SHALL be configuration, not literals in code.

The base SHALL always be the close of the last trading day before the reporting date, whatever the
time of day. The venue trades until after the US close, so a report landing after the close is
already partly priced into the reporting date's own close, and a base taken there would miss the
first of the reaction. The time of day SHALL decide only which day counts as trading day 1:

- before the open, or during market hours: the reporting date;
- after the close, or time of day unknown: the next trading day after it.

A row whose day 1 is not the reporting date SHALL say so, because its 1-day change then spans two
sessions. A row whose time of day is unknown SHALL say that too, so a reader knows day 1 was assumed
rather than known.

#### Scenario: A report after the close

- **WHEN** an instrument reports after the close on a Tuesday
- **THEN** its 1-day change is Wednesday's close against Monday's close, and the row says it spans
  the reporting day and the next

#### Scenario: A report before the open

- **WHEN** an instrument reports before the open on a Tuesday
- **THEN** its 1-day change is Tuesday's close against Monday's close

#### Scenario: A weekend does not count

- **WHEN** an instrument reports before the open on a Thursday
- **THEN** its 5-day window ends on the following Wednesday's close, the weekend not counted

#### Scenario: Unknown timing is stated, not hidden

- **WHEN** an entry carries no time of day
- **THEN** it is measured as a report after the close, and the row says the timing is unknown

### Requirement: A window not yet reached, or not measurable, says why

A window whose last trading day has not yet closed SHALL read as not yet reached. A window SHALL
read as unavailable when the store holds no bar at its base or at its end, and SHALL read as
suppressed when it spans a suspected split. Each of these states SHALL be distinguishable from the
others and from a measured change of zero, and none SHALL be rendered as a blank or a figure.

#### Scenario: Columns fill in as days pass

- **WHEN** an instrument reported three trading days ago, after the close
- **THEN** its 1-day window shows a change, and its 5-, 10-, 20- and 30-day windows read as not
  yet reached

#### Scenario: A split inside a window

- **WHEN** a suspected split is recorded on trading day 8 after a report
- **THEN** the 1- and 5-day windows show their changes, and the 10-, 20- and 30-day windows read as
  suppressed with the suspected split named

#### Scenario: A missing bar

- **WHEN** the store holds no bar for an event's base close
- **THEN** every window of that row reads as unavailable, with the missing base named as the
  reason

### Requirement: Only one entry is measured per report

Where the calendar holds several entries for one instrument within a configured span, the report
SHALL measure only one of them. That SHALL be the earliest entry carrying an actual EPS. The other
entries SHALL be set aside rather than measured, and counted on the page with the reason. A passed
entry with no actual and no such neighbour SHALL be measured as the calendar holds it.

#### Scenario: A rescheduled date that had already passed

- **WHEN** an instrument has an entry on 28 September without an actual, and one on 1 October with
  an actual
- **THEN** only the 1 October entry is measured, and the 28 September entry is counted as set
  aside, superseded by a later date

#### Scenario: Two adjacent dates for one report

- **WHEN** an instrument has entries on 14 and 15 October, and only the 15 October entry carries an
  actual
- **THEN** only the 15 October entry is measured

### Requirement: An EPS pair on different scales is flagged, not compared

Where the stored estimate or actual is more than a configured ratio times the largest actual of
the stock's earlier quarters, the quarter the report covers left out, the row SHALL mark the pair
as not comparable. A figure below that scale SHALL NOT be marked. Where no earlier quarter is held
the pair SHALL read as not checked, and the page SHALL count such reports. Neither figure SHALL be
withheld, and the price windows SHALL be presented as usual. The report SHALL NOT present EPS
surprise as a percentage.

The earlier quarters SHALL come from the provider's per-symbol earnings endpoint, asked by the
calendar sweep once for each report after the calendar holds its actual, and stored; the report
build SHALL NOT call the provider. A refused request SHALL be retried on a later sweep.

#### Scenario: An actual five times every earlier quarter

- **WHEN** an entry's actual is 148.94, its earlier quarters' actuals 27.25, 22.08 and 19.51, and
  the configured ratio 3
- **THEN** the row shows both figures marked as not comparable, and its price windows are
  unaffected

#### Scenario: A deep miss on a small estimate

- **WHEN** an entry's estimate is −0.11 and its actual −1.40, and an earlier quarter's actual is
  −1.275
- **THEN** the pair is not marked, since the stock has reported a figure of that size before

#### Scenario: A collapse in earnings

- **WHEN** an entry's actual is far below every earlier quarter's
- **THEN** the pair is not marked

#### Scenario: No earlier quarter held

- **WHEN** no earlier quarter is stored for the stock
- **THEN** the pair reads as not checked, is not marked, and is counted as not checked

### Requirement: Active events lead, history follows by stock

The report SHALL present two sections. *Active* SHALL hold the events whose configured active
window, shipped as 30 trading days and one of the windows, has not yet closed, newest reporting date
first. *History* SHALL hold the rest, grouped by instrument with its events newest first. An event
SHALL move from Active to History on the first build after its active window closes. Longer windows
SHALL keep filling in under History. Where a window is longer than a quarter, the page SHALL say it
can span the next report.

Each Active row and each History group SHALL name the soonest stored reporting date after today
for that instrument, or say that none is held. That date SHALL NOT be inferred from past dates.

#### Scenario: An event completes its active window

- **WHEN** an event's 30th trading day closes
- **THEN** the next build shows it under its instrument in History and not in Active

#### Scenario: The 90-day column fills in under History

- **WHEN** an event in History has closed its 30-day window but not its 90-day window
- **THEN** its 90-day window reads as not yet, and fills in on a later build

#### Scenario: The next report date is shown

- **WHEN** the calendar holds an entry for the instrument dated after today
- **THEN** the row or group names the soonest such date; with none held it says so

### Requirement: The report claims nothing beyond its figures

The report SHALL NOT present an average, a tendency, a forecast, a ranking by reaction, or any
statement linking a beat or a miss to a price change. Change columns SHALL be labelled as the
change after a number of trading days, not as the effect of earnings. The page SHALL state that the
changes are raw, with no adjustment for the market or currency.

#### Scenario: A stock with several rising reactions

- **WHEN** an instrument's History shows four events, each followed by a rise
- **THEN** the report shows the four rows and nothing that summarises them

### Requirement: One rolling file, built without the broker

The report SHALL be a single file in its own folder under the output directory, rewritten in place
on each build. It SHALL NOT be written once per day. It SHALL be built from the stored calendar and
stored prices alone, with no broker call beyond the session check every report makes, and no
request to the market-data provider. It SHALL carry the session and agent mode stamps, the date the
calendar record begins, and a coverage section counting entries set aside, entries without an
actual, events with unknown timing, and windows unavailable or suppressed.

#### Scenario: Two builds on one day

- **WHEN** the report is built twice on one day, and again the next day
- **THEN** one file exists after all three builds, holding the last build

#### Scenario: Building costs no provider request

- **WHEN** the report is built for any number of instruments
- **THEN** no market-data provider request is made, and the broker calls are those of the
  session check alone

#### Scenario: The record's start is stated

- **WHEN** the earliest stored calendar entry is dated 12 August 2026
- **THEN** the page states that the record begins on that date

### Requirement: The digest's first slot names reactions completed at the last close

The first configured digest slot of each day SHALL include one block listing every event whose
1-day or 5-day window closed on the previous trading day, with that window's change, holdings
first. The windows the digest lists SHALL be configuration, separate from the report's. No block
SHALL be included when no listed window closed. Later slots that day SHALL NOT repeat the block,
and the digest's existing cards SHALL be unchanged.

#### Scenario: A morning after a report

- **WHEN** a held instrument reported after Monday's close, and Tuesday's close has been recorded
- **THEN** Wednesday's first digest slot lists it with its 1-day change, marked as a holding

#### Scenario: A week on

- **WHEN** the same instrument's 5th trading day closes
- **THEN** the next morning's first slot lists it with its 5-day change, and its 10-day change
  never appears in the digest

#### Scenario: A quiet morning

- **WHEN** no 1-day or 5-day window closed on the previous trading day
- **THEN** the first slot carries no reaction block and its cards are as before

#### Scenario: Later slots stay as they were

- **WHEN** the second and third slots run on a day whose first slot carried a reaction block
- **THEN** neither carries the block
