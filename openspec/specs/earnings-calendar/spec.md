# Earnings calendar

## Purpose

Governs what the agent knows about earnings that are coming and earnings that have just
landed: a forward calendar held locally over a configured horizon, refreshed in the
background, and answered from that store so that a caller asking about any date range —
today, tomorrow, or next week — is answered at once and told plainly how fresh the answer is.

## Requirements

### Requirement: The calendar is held locally, forward and back

The agent SHALL maintain a stored earnings calendar spanning a configured forward horizon
and a configured retention window behind the current date, holding one entry per followed
symbol and reporting date. Each entry SHALL carry the EPS estimate where the provider gives
one, the actual EPS once published, and the time the entry was last fetched. Both bounds
SHALL be configurable and SHALL NOT be literals in code.

An entry whose date has passed SHALL be retained until it falls outside the retention
window, so that the calendar accumulates a record of when each followed name actually
reported. Expiry SHALL be measured from an entry's own reporting date, so that an entry
still ahead of that date is never removed for age.

Retention removing an entry SHALL NOT be observable as the calendar having nothing to say:
freshness is reported from the refresh record rather than inferred from the rows, and an
answer states the earliest date the record covers, so a bounded record reads as bounded
rather than as a name that never reported.

#### Scenario: The horizon bounds what is fetched

- **WHEN** the calendar is refreshed with a horizon of 90 days
- **THEN** entries dated within 90 days ahead of today are stored, and entries beyond it are
  not

#### Scenario: A passed date is kept, not dropped

- **WHEN** a stored entry's date passes and the calendar is refreshed
- **THEN** that entry remains stored, and remains readable as a date the name reported

#### Scenario: Retention bounds what is kept

- **WHEN** a stored entry's date falls further behind today than the retention window
- **THEN** it is removed

#### Scenario: A future entry is never expired for age

- **WHEN** an entry is stored for a date ahead of today
- **THEN** it is not removed while that date is still ahead, however long it has been stored

#### Scenario: An entry records its own age

- **WHEN** any stored entry is read
- **THEN** the time it was fetched is available alongside it, so its freshness can be judged
  without inferring it from anything else

### Requirement: A caller may ask when a ticker last reported

A caller SHALL be able to ask, for one followed symbol, the most recent reporting date the
calendar holds for it, together with the EPS actual and estimate recorded against that date.

The answer SHALL state the earliest date the record covers, and SHALL distinguish *this is
the last time the name reported* from *no reporting date for this name is held*. Where the
record holds nothing for the symbol, the answer SHALL say that the calendar does not reach
back far enough rather than implying the name has not reported. The agent SHALL NOT
substitute a fiscal period end, nor any other date that is not the date the results were
published.

#### Scenario: The last reported date is answered

- **WHEN** a caller asks when a followed symbol last reported, and the calendar holds a
  passed entry for it
- **THEN** the most recent such date is returned, with the EPS actual and estimate recorded
  against it

#### Scenario: A gap is not an answer

- **WHEN** the calendar holds no passed entry for a symbol
- **THEN** the answer says the record does not reach back to it, and names the earliest date
  the record covers

#### Scenario: A fiscal period is never offered as a report date

- **WHEN** the only date available for a past result is the fiscal period it covers
- **THEN** it is not returned as the reporting date, and the answer reports that the
  reporting date is not held

#### Scenario: An unknown symbol is refused plainly

- **WHEN** a caller asks about a symbol that is not followed
- **THEN** the answer says it is not followed, rather than reporting that it has never
  reported

### Requirement: A refresh costs one request per symbol

A refresh SHALL ask the provider for each followed symbol exactly once, over the whole
fetched range, rather than once per symbol per day. Followed symbols SHALL be the held
instruments and, when watchlist coverage is enabled, the watched ones — the same set the
earnings digest already considers. A symbol with no market-data symbol SHALL be skipped
rather than guessed at.

The fetched range SHALL begin a configured settle-back period behind the current date, not
at the current date, because a result's actual EPS is published after its reporting date and
an entry first stored as pending must be revisited to become reported. The settle-back
period SHALL be independent of the retention window: retention governs how long a passed
entry is kept, the settle-back governs how long it keeps being re-asked about.

#### Scenario: A pending entry becomes reported without being re-created

- **WHEN** an entry was stored before its date with no actual EPS, and the provider
  publishes the actual after that date passes
- **THEN** a later refresh updates that same entry to reported, rather than leaving it
  pending or storing a second one

#### Scenario: Retention is not re-fetched

- **WHEN** the retention window is a year and the settle-back is a week
- **THEN** a refresh asks the provider only from a week behind today, and the rest of the
  retained year is neither re-requested nor discarded

#### Scenario: Horizon length does not change request count

- **WHEN** the horizon is widened from 30 days to 90
- **THEN** the number of provider requests a refresh makes is unchanged

#### Scenario: One failing symbol does not lose the sweep

- **WHEN** the provider refuses one symbol during a refresh
- **THEN** that symbol is left as it was, the failure is recorded, and every other symbol is
  still refreshed

### Requirement: A refresh is authoritative ahead of today and additive behind it

For each symbol a refresh successfully fetched, entries dated after the current date SHALL be
replaced by what the provider returned: an entry the provider no longer carries SHALL be
removed, so that a rescheduled or cancelled report does not survive as a date on which
nothing happens.

Entries dated on or before the current date SHALL NOT be removed merely because the provider
stopped carrying them. They SHALL be updated where the provider still returns them, and left
untouched otherwise. The provider drops past entries, and the record of when a name reported
is built precisely from what it drops.

A symbol whose fetch failed SHALL have none of its entries removed, since a failed lookup
carries no information about what the provider holds.

#### Scenario: A rescheduled report does not leave a phantom

- **WHEN** a future entry's date moves, and a refresh returns only the new date
- **THEN** the old date is removed and the new one stored, so no date is retained on which
  the name did not report

#### Scenario: A past entry survives the provider forgetting it

- **WHEN** an entry's date has passed and the provider no longer returns it within the
  fetched range
- **THEN** the entry remains stored, and continues to answer when that name reported

#### Scenario: A failed symbol keeps everything it had

- **WHEN** a refresh cannot fetch one symbol
- **THEN** none of that symbol's entries are removed, whatever their dates

#### Scenario: An estimate revision overwrites in place

- **WHEN** a refresh returns a different EPS estimate for an entry already stored
- **THEN** the stored entry carries the new estimate and the new fetch time, and is not
  duplicated

### Requirement: Answers come from the store, never the network

A caller asking the agent for earnings SHALL be answered from the stored calendar alone. No
such request SHALL cause a provider call, and none SHALL block on one. This holds however
cold or stale the store is.

#### Scenario: An answer does not wait on the provider

- **WHEN** a caller asks for earnings while a refresh is running, or while the provider is
  unreachable
- **THEN** the caller is answered from what is stored, without waiting for the provider

#### Scenario: An empty store still answers

- **WHEN** a caller asks for earnings before any refresh has ever run
- **THEN** the caller receives an answer saying the calendar is cold, not an error and not a
  wait

### Requirement: A caller may ask about any range within the horizon

A caller SHALL be able to ask for earnings over a date range, not merely today or the day
after. A range extending beyond what is covered SHALL be answered for the part that is
covered, and SHALL say that the remainder is not. A range beginning before the record starts
SHALL likewise say so rather than report nothing scheduled there. A range whose start is
after its end SHALL be refused, naming the fault.

The forward edge SHALL be the furthest date a completed refresh actually received, not the
configured horizon. The horizon is only what was asked for: the provider stops publishing
about nine months ahead, so treating it as the edge would answer "nothing is scheduled" for
months nobody can see into.

#### Scenario: Next week is answerable

- **WHEN** a caller asks which followed names report over the coming week
- **THEN** the answer covers every day of that week from the stored calendar

#### Scenario: A range past the edge says so

- **WHEN** the last refresh received nothing beyond 120 days out, and a caller asks about a
  range ending 280 days out
- **THEN** the answer names 120 days as the edge, whatever the configured horizon says

#### Scenario: A range before the record says so

- **WHEN** the record begins in August and a caller asks about the preceding January
- **THEN** the answer names where the record begins, rather than reporting that nothing was
  scheduled then

### Requirement: Silence is distinguished from ignorance

An answer SHALL distinguish *no followed name reports in this range* from *the stored
calendar cannot be trusted to say*. The calendar SHALL be treated as stale when its most
recent refresh is older than a configured threshold, and as cold when no refresh has
completed. Every answer SHALL state when the calendar was last refreshed. An answer SHALL
NOT present a cold or stale calendar as an empty one.

#### Scenario: Nothing scheduled reads as nothing scheduled

- **WHEN** the calendar is fresh and no followed name reports in the range asked for
- **THEN** the answer says nothing is scheduled, and gives the refresh time

#### Scenario: Freshness reflects full verification only

- **WHEN** only some symbols have been re-checked since the last complete refresh
- **THEN** the calendar's reported freshness is unchanged by that partial check, so a
  complete refresh that has stopped running still surfaces as stale

#### Scenario: A stale calendar says so

- **WHEN** the last refresh is older than the configured staleness threshold
- **THEN** the answer is marked stale and gives the refresh time, whether or not it found
  entries

#### Scenario: Cold is not empty

- **WHEN** no refresh has ever completed and a caller asks about any range
- **THEN** the answer says the calendar is cold, and does not state that nothing is scheduled

### Requirement: Coverage may not silently narrow

The stored calendar SHALL be built from a source that covers every followed symbol,
including instruments whose market-data symbol is an over-the-counter depositary receipt. A
source that omits followed symbols SHALL NOT be used, however much cheaper it is, because a
name absent from the source is indistinguishable in the result from a name that is not
reporting.

Where a gap is nonetheless tolerated — a symbol the provider refuses on the current plan —
every answer SHALL name it. A refused symbol is absent from the results exactly as a
non-reporting one is, so tolerating the gap obliges the agent to say where it is, and asking
about one SHALL report the refusal rather than a gap in the record.

#### Scenario: A holding on an OTC receipt is still covered

- **WHEN** a held instrument's market-data symbol reports on a given date
- **THEN** that date is in the stored calendar, whether or not the symbol is main-listed

#### Scenario: A refused symbol is named on every answer

- **WHEN** the provider refuses one followed symbol and a caller asks about any range
- **THEN** the answer names that symbol as uncovered, so an empty result cannot be read as
  complete

#### Scenario: A refused symbol is not explained as missing history

- **WHEN** a caller asks when a refused symbol last reported
- **THEN** the answer says the provider refuses it on the current plan, and does not attribute
  the absence to the record not reaching far enough back

### Requirement: An instrument that never reports is excluded, not refused

An instrument that does not report earnings at all SHALL be excluded from the refresh rather
than fetched and recorded as a failure. A fund is the case: no market-data symbol would ever
answer for one, so counting it as missing coverage fills the one list that exists to say where
coverage is genuinely absent with an entry nobody can act on.

An excluded instrument SHALL still be named as excluded. One that merely vanished from the
refresh would read as covered and quiet, which is the confusion the store exists to prevent.
Every reader that resolves followed instruments SHALL honour the exclusion, so that the set
one component sweeps and the set another reports on cannot diverge.

#### Scenario: A fund is neither fetched nor counted as a gap

- **WHEN** an instrument is marked as never reporting and a refresh runs
- **THEN** the provider is not asked about it, and it does not appear among the refused

#### Scenario: An excluded instrument is still visible

- **WHEN** an answer or a health report describes coverage
- **THEN** the excluded instrument is named as excluded, distinct from both covered and refused

#### Scenario: The digest agrees about what is followed

- **WHEN** a scheduled digest pass resolves its candidates
- **THEN** an excluded instrument is not among them, and is not counted as a name checked

### Requirement: History follows the instrument, not the symbol it was known by

A market-data symbol is corrected from time to time — the plan may refuse a home-exchange
listing where it serves the US one. Stored reporting dates SHALL be reachable through the
instrument rather than through the symbol they were recorded under, so that a correction does
not orphan everything accumulated before it.

#### Scenario: A corrected symbol keeps its earlier dates

- **WHEN** an instrument's market-data symbol is changed and a caller asks when it last
  reported
- **THEN** dates recorded under the previous symbol are still found

### Requirement: A refresh is not repeated inside its interval

A full refresh SHALL run when one is owed, judged against the time the last one completed, and
SHALL NOT run again merely because the process restarted. Deployments are frequent and a
refresh costs one provider request per followed symbol; repeating it on each restart spends
that budget on data already held.

A record of the last refresh that is not credible — one stamped ahead of the current time —
SHALL be treated as owing a refresh rather than as recently completed, since the alternative
suspends refreshing until real time overtakes it.

#### Scenario: A restart does not repeat a recent refresh

- **WHEN** the process restarts an hour after a refresh completed
- **THEN** no refresh runs

#### Scenario: A cold store refreshes at once

- **WHEN** the process starts and no refresh has ever completed
- **THEN** a refresh runs immediately, whatever the interval

#### Scenario: A timestamp in the future does not suspend refreshing

- **WHEN** the recorded completion time is ahead of the current time
- **THEN** a refresh runs

### Requirement: The provider's calendar is stored as given

Entries SHALL be stored as the provider reports them. Where the provider carries two
adjacent dates for one report, both SHALL be stored rather than one being chosen. Sparse
forward coverage SHALL NOT be treated as an error: a range with few or no entries is an
answer about the provider's calendar, not a failure of the refresh. An entry SHALL count as
reported when, and only when, the provider has published an actual EPS for it.

#### Scenario: Two adjacent dates are both kept

- **WHEN** the provider reports one company's results against two consecutive dates
- **THEN** both entries are stored, and neither is silently dropped

#### Scenario: A thin week is not a failure

- **WHEN** a refresh completes and the horizon contains very few entries
- **THEN** the refresh is recorded as successful, and answers over that horizon report what
  little there is

#### Scenario: Pending and reported are told apart

- **WHEN** an entry has an estimate but no published actual
- **THEN** it reads as pending; once an actual is published, it reads as reported

#### Scenario: A passed entry with no actual is neither pending nor invented

- **WHEN** an entry's date has passed and no actual was ever published for it before the
  provider stopped carrying it
- **THEN** it reads as having reported on that date with the actual not held, and no figure
  is supplied in its place

### Requirement: The digest reads the same calendar

The scheduled earnings digest SHALL take its entries from the stored calendar rather than
asking the provider itself, so that a symbol is not fetched once per scheduled pass. The
cards it delivers SHALL be unchanged in content by this.

#### Scenario: Scheduled passes stop re-fetching

- **WHEN** the three scheduled digest passes run on one day
- **THEN** the provider is asked for a given symbol by the refresh, not once by each pass

#### Scenario: The digest is unchanged in what it says

- **WHEN** a digest pass runs against a fresh calendar
- **THEN** it delivers the same cards, for the same names, as it did when it fetched
  directly

#### Scenario: A pass that could not look delivers nothing

- **WHEN** a scheduled pass runs while the calendar has never been refreshed
- **THEN** nothing is delivered — an empty calendar is not an empty day, and announcing one as
  the other is a false report on the channel the user actually reads

### Requirement: An entry records when in the day the report lands

Each stored entry SHALL carry the time of day the provider gives for the report — before the open,
during market hours, or after the close — where the provider gives one, and SHALL record it as
unknown where the provider gives none or gives a value outside those three. A refresh SHALL update
the time of day in place, as it does the estimate. Entries stored before the field existed SHALL
read as unknown, and SHALL NOT be assigned a time of day by inference.

#### Scenario: The provider names the time

- **WHEN** the provider returns an entry marked as after the close
- **THEN** the stored entry reads as after the close

#### Scenario: The provider says nothing

- **WHEN** the provider returns an entry with no time of day, or an unrecognised one
- **THEN** the stored entry reads as unknown, and the refresh is not treated as failed

#### Scenario: An entry stored before the change

- **WHEN** an entry was stored before entries carried a time of day, and the provider no longer
  returns it
- **THEN** it reads as unknown, and no time of day is supplied in its place

#### Scenario: A revised time overwrites in place

- **WHEN** a refresh returns a different time of day for an entry already stored
- **THEN** the stored entry carries the new time of day and is not duplicated

### Requirement: A full sweep records which followed names were held and which watched

A completed full sweep SHALL record, beside the symbols it swept, the instruments that were held
and the instruments that were watched in the portfolio read it already made. It SHALL make no
additional broker call to do so. A sweep that does not complete SHALL leave the previous record
in place. A record written before this field existed SHALL read as not knowing the split, rather
than as holding and watching nothing.

#### Scenario: A sweep records the split

- **WHEN** a full sweep runs with two held instruments and three watched ones
- **THEN** the sweep record names the two as held and the three as watched, and the broker calls
  made are those of the one portfolio read the sweep already makes

#### Scenario: A failed sweep keeps the last split

- **WHEN** a sweep fails at the portfolio read because the session has expired
- **THEN** the held and watched record from the previous completed sweep is unchanged

#### Scenario: An old record does not claim an empty portfolio

- **WHEN** the sweep record was written before held and watched were recorded
- **THEN** reading it reports the split as unknown, not as no held and no watched instruments
