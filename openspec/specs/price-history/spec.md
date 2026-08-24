# price-history Specification

## Purpose
The agent keeps the daily closing price of every instrument it tracks, taken from prices it
already observes rather than bought from the broker, so change over any window it holds history
for is answerable without a broker call — and so a day-over-day gap large enough to mean a
corporate action is recognised as one instead of being reported as a crash.

## Requirements

### Requirement: Daily closes are captured from prices already observed

The system SHALL record, for every held and watched instrument, the last price it observed on
each trading day, and SHALL do so without issuing any broker request of its own. The prices are
those the monitor's existing read already returns; capture never adds a call, and a day on which
the agent did not run simply has no row.

Capture SHALL be idempotent within a day: repeated observation overwrites that day's row rather
than accumulating, so a missed cycle costs nothing and the final observation of a session stands
as that day's close.

The day's close is defined as **the last price observed within that day's market session**. This
definition SHALL hold regardless of how often cycles run, how many run, or what triggered them —
scheduled, manual, or at start-up. The system SHALL NOT depend on any particular polling cadence
to identify the close, and changing the cadence SHALL change only the precision of the recorded
prices, never their correctness.

An observation taken outside the market session SHALL NOT be recorded, and SHALL NOT alter a row
already written for that day. A session that produced no observation at all has no row, which is
distinct from a row whose close happens to equal its open.

A row SHALL be filed under the civil date of the market zone, not under a raw timestamp and not
under UTC, so that an evening observation is never filed against the following day.

#### Scenario: A day's close is recorded without a broker call

- **WHEN** the monitor completes a cycle during a trading session
- **THEN** every held and watched instrument has that cycle's price stored against today's civil
  date, and the number of broker calls the cycle made is unchanged from before this capability
  existed

#### Scenario: The last observation of the day wins

- **WHEN** many cycles run across one session
- **THEN** exactly one row exists for that instrument and date, holding the price from the last
  cycle of the session

#### Scenario: The close does not depend on the polling cadence

- **WHEN** the same sequence of session prices is observed across a single cycle, a handful of
  cycles, or hundreds of them
- **THEN** the recorded close is the last in-session price in every case, and the open, high and
  low are those of the prices actually observed

#### Scenario: A cycle outside the session does not become a close

- **WHEN** a cycle runs before the session opens, after it closes, or on a non-trading day —
  whether scheduled, triggered manually, or run at start-up
- **THEN** nothing is written for that instrument, and any row already recorded for that day is
  left exactly as it was

#### Scenario: The session boundary decides, to the minute

- **WHEN** one observation falls in the final minute of the session and another falls in the first
  minute after it closes
- **THEN** the first is recorded as that day's close and the second is discarded

#### Scenario: A quote the broker marks outdated is not recorded

- **WHEN** an instrument's price arrives flagged as stale
- **THEN** no row is written for it that day, because a frozen quote is not a close

### Requirement: A day's row records the range observed, not only its close

Alongside the close, each day's row SHALL carry the first price observed that day and the highest
and lowest observed across it, so that a move which reverses between two reports still leaves a
trace.

These are **observed** extremes, sampled at the monitor's cadence — not the exchange's official
high and low. A move that both begins and ends between two consecutive observations is not
recorded, and the system SHALL describe these figures as observed wherever it presents them,
never as the day's true range.

#### Scenario: A spike that reverses within the day is still visible

- **WHEN** an instrument rises sharply mid-session and falls back before the session ends
- **THEN** the day's row shows a high above both its first and last observed price, and the close
  is unaffected by the excursion

#### Scenario: The extremes never narrow within a day

- **WHEN** further prices are observed for a day that already has a row
- **THEN** the recorded high never decreases and the recorded low never increases, whatever order
  the observations arrive in, and the first observed price of the day is not overwritten

### Requirement: Change over a window is served from stored history

Day, week, month, year-to-date and one-year change SHALL be computed against stored rows. The
system SHALL NOT request a per-instrument quote to obtain a baseline, and the cost of producing a
report SHALL NOT scale with the number of instruments tracked.

#### Scenario: A report costs a constant number of broker calls

- **WHEN** a portfolio brief is built for any number of held and watched instruments
- **THEN** the broker calls it makes are those of the portfolio read itself, with none added per
  instrument, and the count is stated on the report as it always has been

### Requirement: A window without enough history is declared, not guessed

A change figure SHALL be presented only when the store holds a baseline for that window. Where it
does not, the system SHALL state that the figure is unavailable together with the reason, and
SHALL NOT render it as a blank, a zero, or a figure derived from the nearest available date
without saying so.

#### Scenario: A freshly deployed agent has no baselines

- **WHEN** a report is built on the day capture begins
- **THEN** every change column reads as unavailable with the reason given, and no figure is
  presented as if it were measured

#### Scenario: Windows become available as history accumulates

- **WHEN** capture has been running for longer than a window but not longer than the next
- **THEN** the shorter window presents a figure and the longer one still reads as unavailable
  with its reason

### Requirement: An implausible day-over-day gap is classified and recorded

When an instrument's price differs from its previous stored close by more than a configured
proportion, the system SHALL record that fact against the day's row rather than silently
accepting it, and SHALL classify it:

- where the ratio between the two prices falls within a configured tolerance of a simple whole
  ratio, it SHALL be recorded as a **suspected split**, because that is what a split does to a
  price and a genuine market move has no reason to land there;
- otherwise it SHALL be recorded as a **price shock**, meaning the move is taken to be real.

Classification SHALL depend only on the two prices and the configured thresholds, so the same
inputs always produce the same classification.

#### Scenario: A clean ratio is read as a corporate action

- **WHEN** a price falls to a tenth of the previous close
- **THEN** the day is recorded as a suspected split, retaining both prices and the ratio observed

#### Scenario: An arbitrary large move is read as a real one

- **WHEN** a price falls by a quarter overnight
- **THEN** the day is recorded as a price shock, and no stored price is altered or suppressed

#### Scenario: The comparison is only made against the preceding trading day

- **WHEN** the previous stored row is older than the preceding trading day, because the agent was
  not running
- **THEN** no classification is made, since a multi-day move cannot be judged against a
  single-day threshold

#### Scenario: A newly tracked instrument is not flagged

- **WHEN** an instrument is observed for the first time and has no previous close
- **THEN** its first row is recorded with no anomaly

### Requirement: A suspected split suppresses the windows it corrupts

A suspected split means stored prices on either side of that date are expressed on different
scales, so any change measured across it is wrong by the split ratio. The system SHALL suppress
every change figure for that instrument whose window spans a suspected split, and SHALL state
that suppression and its reason.

Suppression SHALL be distinguishable from absent history: a window suppressed because of a
suspected split must not read the same as a window that simply has no baseline yet.

A price shock SHALL NOT suppress anything, because the stored series remains correct.

#### Scenario: Windows spanning a split are withheld

- **WHEN** a suspected split is recorded and a report covers windows both spanning and not
  spanning that date
- **THEN** the spanning windows read as suppressed with the suspected split named as the reason,
  and the windows lying entirely after it present their figures normally

#### Scenario: A price shock leaves every window intact

- **WHEN** a price shock is recorded
- **THEN** all change figures continue to be presented, and the shock is surfaced alongside them
