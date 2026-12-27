# Re-alert ladder

## Purpose

Governs how often an already-alerted instrument speaks again: consecutive same-direction
alerts face progressively tighter gates drawn from a configured ladder, and a run of them
resets on reversal, retrace, or loss of standing — never on elapsed time.

## Requirements

### Requirement: Ladder gates replace scalar re-alert gates

The re-alert gate for a direction SHALL be a configured non-empty list of positive
values (a ladder). The gate in force SHALL be the ladder entry indexed by the count of
consecutive prior fires in the same direction, with indexes past the end held at the
last entry. Both gate paths SHALL use ladders: verdict re-alerts (gating points of P&L)
and watch bands (gating percent of price). A configured ladder that is empty or contains
a non-positive value SHALL fail startup naming the offending property.

#### Scenario: Consecutive rises face tightening gates

- **WHEN** a SELL with ladder up `[1.0, 0.7, 0.5]` fires three times in a row upward
- **THEN** the first continuation required a move of 1.0, the second 0.7, the third 0.5

#### Scenario: The last rung repeats

- **WHEN** the same run reaches its fifth consecutive upward fire
- **THEN** the gate is still 0.5 — the final entry, with no further tightening

#### Scenario: A one-element ladder reproduces the scalar gate

- **WHEN** every ladder is configured with exactly one value, matching the previous scalars
- **THEN** the emitted alert sequence for any reading sequence is identical to the
  behaviour before ladders existed

#### Scenario: An invalid ladder refuses to start

- **WHEN** a ladder is configured empty, or contains zero or a negative value
- **THEN** startup fails naming the property, and no default is substituted

### Requirement: A run is built from fires, not from readings

A run SHALL consist of a direction and the count of consecutive fires in that direction,
advanced only when an alert actually fires. A reading whose move does not clear the gate
SHALL leave the run unchanged. A move of exactly zero SHALL neither fire nor advance a
run. A fire in the opposite direction SHALL replace the run: new direction, count one,
and the run origin set to the reading the reversal was measured from.

#### Scenario: Sub-gate wobbles do not advance the run

- **WHEN** an instrument in an upward run produces several readings whose moves are all
  smaller than the gate in force
- **THEN** no alert fires and the run's direction and count are unchanged

#### Scenario: A reversal fire starts the opposite run

- **WHEN** an instrument with an upward run of three fires downward
- **THEN** that alert is gated by the first rung of the downward ladder, and afterwards
  the run is downward with count one

### Requirement: A retrace silently ends the run

On every evaluation — not only when an alert fires — the run SHALL be ended (direction
cleared, count zeroed, last-fired reading kept) if the current reading has given back at
least the configured retrace fraction of the run's travel. Travel is the distance from
the run's origin to the run's extreme: the furthest reading observed in the run's
direction since the run began, updated on every evaluation whether or not it fired —
the trailing-stop convention, not the distance to the last fire. Ending a run this way
SHALL NOT itself produce an alert. The retrace fraction SHALL be configured, with no
default in code.

#### Scenario: A quiet drift back resets the run

- **WHEN** an upward run has travelled 4.0 points and the reading then falls 40% of that
  travel without any move large enough to fire
- **THEN** the run is cleared silently, and the next fire in any direction is gated by
  the first rung of its ladder

#### Scenario: The extreme includes readings that never fired

- **WHEN** an upward run's reading rises further by less than the gate in force — no
  fire — and later falls back
- **THEN** the retrace is judged against the highest reading reached, not against the
  lower reading of the last fire

#### Scenario: A retrace does not re-announce

- **WHEN** a run is ended by retrace
- **THEN** no alert is emitted by the reset itself, and the reading the instrument last
  alerted at is unchanged

### Requirement: Losing standing ends the run

When an instrument stops qualifying for re-alert evaluation — its verdict is no longer
actionable, or it is muted — its run SHALL be ended while the last-fired reading is
kept. When the instrument later qualifies again, its first alert SHALL be gated by the
first rung. An actionable verdict of the opposite kind SHALL forget the reading as well,
so a later return alerts at once. When an instrument leaves the portfolio and watchlist entirely, its state
SHALL be forgotten wholesale, as pruning does today.

#### Scenario: A HOLD gap resets the run

- **WHEN** a SELL with an upward run of four falls below the sell line, stays HOLD for
  some cycles, then crosses the sell line again
- **THEN** its re-entry alert is gated by the first rung, not the floor rung

#### Scenario: The opposite verdict forgets the reading

- **WHEN** a SELL falls to a BUY and later crosses the sell line again
- **THEN** the SELL alerts at once, whatever the earlier SELL reading was

#### Scenario: Unmute starts from the widest gate

- **WHEN** an instrument is muted while carrying a run and later unmuted
- **THEN** its next alert is gated by the first rung

### Requirement: Elapsed time is never an input

No gate selection, run advance, or run reset SHALL depend on a clock, the spacing of
readings in time, or the time since any event. Identical reading sequences SHALL produce
identical alert sequences regardless of when the readings occurred. Run state SHALL
survive a restart unchanged.

#### Scenario: Spacing does not change the outcome

- **WHEN** the same sequence of readings is evaluated once with minutes between readings
  and once with days between them
- **THEN** the fired alerts and final run state are identical

#### Scenario: A restart resumes runs mid-streak

- **WHEN** the server restarts while an instrument carries a run
- **THEN** the run continues from its persisted direction, count, origin and extreme

### Requirement: Alerts carry their run evidence

An alert emitted under a ladder SHALL state the run it fired under: the consecutive-fire
count, and the gate that was in force. The verdict explanation and the alert journal
SHALL carry the same run evidence, so the question "why did this name speak now" is
answerable later from the record alone.

#### Scenario: The alert names its rung

- **WHEN** the third consecutive upward fire of a SELL is emitted with gate 0.5 in force
- **THEN** the alert text states it is the third consecutive rise and names the 0.5 gate

#### Scenario: Persisted state without run fields reads as no run

- **WHEN** alert state persisted before this capability existed is loaded
- **THEN** every reading loads with no run, and behaves exactly as a freshly seeded key
