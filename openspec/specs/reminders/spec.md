# reminders Specification

## Purpose
A reminder carries the user's own words forward to a future portfolio event, delivers them while
there is still time to act, and stays silent when it can no longer be timely. Because its anchor
names an instrument rather than a date, one reminder can serve one report, a counted few, or every
report there ever is — decided by a delivery limit and nothing else.

## Requirements

### Requirement: A reminder binds text to a future portfolio event

A reminder SHALL consist of the user's own text, an anchor naming when it is owed, an offset from
that anchor, and a delivery limit. The anchor SHALL be either an absolute instant or the next
earnings report of a followed instrument. No other anchor kind is offered.

An anchor SHALL NOT name a date. The earnings anchor names the instrument, and the date is
resolved from the calendar at evaluation, so one reminder serves every future report of that
instrument without being rewritten.

The delivery limit SHALL be a count of deliveries or unbounded, and it alone decides whether a
reminder recurs: a limit of one is delivered for a single event, a limit of N for at most N, and
an unbounded limit for every event its anchor resolves to. There is no separate repeat setting to
disagree with the count.

#### Scenario: Anchored to the next report

- **WHEN** the user records a reminder for a followed instrument's next earnings report, one day
  before it, in the morning
- **THEN** the reminder is stored against that instrument with that anchor and offset, and is
  owed on the morning before whatever date the calendar then holds for that instrument

#### Scenario: A standing reminder outlives the report it was written for

- **WHEN** a reminder with deliveries remaining has been delivered for an instrument's report,
  and the calendar later holds a further report for that instrument
- **THEN** the same reminder becomes owed again ahead of that later report, carrying the same
  text, without the user recording anything further

#### Scenario: A counted reminder stops at its limit

- **WHEN** a reminder limited to a number of deliveries has been delivered that many times
- **THEN** it is not delivered again, whatever its anchor subsequently resolves to

#### Scenario: An absolute instant is delivered once

- **WHEN** the user records a reminder anchored to an absolute instant with a limit greater than
  one
- **THEN** the reminder is refused, and the refusal states that an instant resolves to a single
  event and only an earnings anchor recurs

#### Scenario: An anchor the agent cannot serve

- **WHEN** the user records a reminder anchored to something that is neither an instant nor a
  followed instrument's earnings report
- **THEN** the reminder is refused, and the refusal names what anchors exist

### Requirement: Due time is resolved at evaluation, never stored

A reminder SHALL store its anchor, not a computed due time. Each evaluation SHALL resolve the
anchor against the calendar as it stands at that moment.

#### Scenario: The reporting date moves

- **WHEN** a reminder is anchored to an instrument's next report, and a later sweep moves that
  date a week later
- **THEN** the reminder becomes owed a week later too, without being rewritten

#### Scenario: The reporting date is withdrawn

- **WHEN** the anchor instrument has no reporting date in the calendar at evaluation
- **THEN** the reminder is not delivered and remains owed, rather than being delivered early or
  discarded

### Requirement: A reminder is delivered at most once per event

A reminder SHALL be delivered at most once for any one resolved event, however many evaluations
follow, and never at all once its delivery limit is exhausted. A reminder with deliveries
remaining SHALL become owed again for the next event its anchor resolves to, and never again for
an event it has already spoken for.

#### Scenario: Repeated evaluation within one event

- **WHEN** a reminder has been delivered for an event and the schedule evaluates it again before
  that event
- **THEN** nothing is sent

#### Scenario: A reminder limited to one delivery is spent

- **WHEN** a reminder limited to a single delivery has been delivered and its instrument later
  reports again
- **THEN** nothing is sent; the reminder is spent and no longer appears among pending reminders

#### Scenario: A reminder with deliveries left speaks for the following report

- **WHEN** a reminder with deliveries remaining has been delivered for one report and the
  calendar holds a later one for the same instrument
- **THEN** it is delivered again ahead of that later report, and not a second time for the report
  it has already spoken for

### Requirement: An exhausted reminder says that it was the last

The delivery that exhausts a reminder's limit SHALL state that it is the last, and how many
deliveries it was given.

A reminder that simply stops is indistinguishable from one that broke. The same reasoning governs
a suppressed signal elsewhere in this system: silence must never be mistakable for a rule that did
not fire.

#### Scenario: The final delivery of a counted reminder

- **WHEN** a reminder limited to four deliveries is delivered for the fourth time
- **THEN** the delivery states that it was the last of four, and the reminder is thereafter spent

#### Scenario: An unbounded reminder never announces an end

- **WHEN** a reminder with an unbounded limit is delivered
- **THEN** no delivery claims to be the last, because none is

### Requirement: A reporting date that moves after delivery is named

Where a reminder has been delivered for a reporting date and that date subsequently moves later,
the reminder SHALL become owed again against the new date, and the delivery SHALL state that the
date moved and what it moved from.

A second card that does not say why it is a second card is indistinguishable from a duplicate.

#### Scenario: The report is postponed after the reminder went out

- **WHEN** a reminder has been delivered ahead of a report dated 30.11, and a later sweep moves
  that report to 07.12
- **THEN** the reminder is delivered again ahead of 07.12, and that delivery states that the date
  moved from 30.11

#### Scenario: The report is brought forward past the reminder

- **WHEN** a report moves earlier, to a date whose offset has already passed
- **THEN** the reminder is treated as owed and late, and is delivered or recorded as missed by
  the same grace rule as any other late reminder

### Requirement: A reminder that can no longer be timely is not delivered

A reminder owed but not delivered within a configured grace period SHALL be recorded as missed
and SHALL NOT be sent. A reminder whose value was its timing, arriving after the moment it named,
reports a miss rather than prompting action.

#### Scenario: Delivered late but still useful

- **WHEN** the agent is unavailable at the moment a reminder falls due and resumes within the
  grace period
- **THEN** the reminder is delivered, and the delivery states that it is late

#### Scenario: Past the grace period

- **WHEN** the agent is unavailable across a reminder's whole grace period
- **THEN** the reminder is recorded as missed and never sent, and the miss is visible when
  reminders are listed

### Requirement: An offset resolves to a trading day

An offset expressed in days before an anchor SHALL resolve to a trading day. An offset landing on
a day the market does not trade SHALL move to the preceding trading day.

#### Scenario: The day before a Monday report

- **WHEN** a reminder is owed one day before a report dated on a Monday
- **THEN** it is delivered on the preceding Friday, not on the Sunday

### Requirement: Reminders are owed by time alone

A reminder SHALL be evaluated against the clock and the calendar only. No reminder SHALL be
delivered because of a price level, a threshold crossing, or any other market condition; those
remain the alerting engine's.

#### Scenario: Price moves through a level while a reminder is pending

- **WHEN** the anchor instrument crosses a buy or sell line before the reminder is owed
- **THEN** the reminder is not delivered early, and the crossing is reported by the existing
  alerting path unchanged

### Requirement: A delivered reminder carries the user's words and the instrument's figures

A delivery SHALL reproduce the user's text verbatim, attributed to the day it was recorded, and
SHALL accompany it with the instrument's price and the configured window changes and observed
ranges the store can support.

Every figure shown SHALL come from the agent's own stored data, and SHALL NOT be estimated,
inferred, or carried over from a window that does not back it. The price SHALL name the day it was
observed on, because it is the newest stored bar and not a live quote.

A window the store cannot support at all SHALL be omitted rather than shown empty. Stating the
reason on the card was tried and withdrawn on 27.08.2026: until capture accumulates it is the same
sentence on every delivery, longer than the figures beside it, and it pushed the user's own note
down the message. What the omission must never become is a *shown* figure that is not backed —
that is the half of this requirement with teeth.

#### Scenario: The store cannot back a window at all

- **WHEN** a reminder is delivered for an instrument whose stored history backs neither the change
  nor the observed range for some window
- **THEN** that window does not appear, and the windows the store can back are shown

#### Scenario: The store backs a change but not a range

- **WHEN** a window's change is backed but its observed high and low are not
- **THEN** the change is shown and the range is left empty, rather than the window being dropped
  or the range being filled from a shorter span

#### Scenario: The price is not a live quote

- **WHEN** a reminder is delivered
- **THEN** the price is the newest stored bar and the delivery names the day it was observed on

#### Scenario: The text is the user's

- **WHEN** a reminder is delivered
- **THEN** the user's text appears as recorded and attributed to its date, and is not rewritten,
  summarised, or presented as the agent's own suggestion

#### Scenario: A standing reminder shows its age

- **WHEN** a reminder is delivered for a report well after the one it was written for
- **THEN** the delivery states when the text was recorded and how many times it has been
  delivered, so a reminder written about a long-past price does not read as a fresh one

### Requirement: Reminders route as their own kind

A reminder SHALL be routed as a distinct alert kind, so a channel may carry reminders without
carrying the earnings digest, or the reverse.

#### Scenario: A channel takes reminders only

- **WHEN** a channel is configured for reminders and not for the earnings digest
- **THEN** reminders reach it and digest cards do not

### Requirement: A reminder can be listed and cancelled

Reminders SHALL be listable with their text, anchor, deliveries used against their limit, the date
their anchor currently resolves to, when they were last delivered, and their state. Any reminder
still capable of being delivered SHALL be cancellable.

Because an unbounded reminder has no natural end, cancelling is the only thing that stops it, and
listing is how the user finds one they no longer want.

#### Scenario: Cancelling before delivery

- **WHEN** a pending reminder is cancelled
- **THEN** it is never delivered, and it no longer appears among pending reminders

#### Scenario: Cancelling a reminder that has already fired

- **WHEN** a reminder with deliveries remaining, already delivered one or more times, is
  cancelled
- **THEN** it is not delivered for any later event

#### Scenario: A reminder whose instrument is no longer followed

- **WHEN** a reminder's instrument is no longer followed, so its anchor resolves to no date
- **THEN** the reminder remains listed, showing that its anchor resolves to nothing, and is not
  silently discarded
