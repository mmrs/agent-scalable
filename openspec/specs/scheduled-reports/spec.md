# scheduled-reports Specification

## Purpose
Reports are generated automatically on a schedule the user configures per report kind, so the
archive fills itself without anyone asking — and a kind that costs model tokens can be kept off.

## Requirements

### Requirement: A malformed schedule stops the launch

An enabled kind whose cron expression does not parse SHALL fail startup with a message naming
the configuration key, rather than starting with that report silently unscheduled.

#### Scenario: A typo in a cron expression

- **WHEN** `agent.scheduled-reports.pnl.cron` holds an expression that does not parse
- **THEN** the application refuses to start and the error names that key

### Requirement: A failed market brief is reported, not substituted

When a market brief or portfolio research run fails or finishes without storing its result, the
system SHALL NOT store any substitute record, and SHALL record the failure with its reason where
the schedule's status and the console's research page are read.

#### Scenario: The run writes nothing

- **WHEN** the market brief fires and the provider's run ends without storing a record
- **THEN** no market research record exists for that firing, and the schedule status and the
  console show the failure

#### Scenario: Portfolio research fails

- **WHEN** the portfolio research fires and the chat provider is unavailable
- **THEN** no portfolio research record is stored for that firing, and the failure is shown with
  the reason

### Requirement: No run is repeated for the same firing

A scheduled kind SHALL be run at most once per firing. A research record of that kind stored
after the firing's scheduled time SHALL count as that firing's run, whether it was stored by the
schedule or by hand. A record stored before the scheduled time SHALL NOT suppress the firing.

#### Scenario: A restart right after a firing

- **WHEN** the market brief fired at 22:30, was stored at 22:34, and the server restarts at 22:36
- **THEN** no second market brief run starts for the 22:30 firing

#### Scenario: A morning report does not suppress the evening one

- **WHEN** the user requested a market brief at 10:00 and the market brief is scheduled for 22:15
- **THEN** the market brief runs again at 22:15

### Requirement: Missed firings are not caught up

A firing whose time passed while the application was not running SHALL NOT be generated after
startup. The next generation of that kind SHALL be its next scheduled firing.

#### Scenario: The machine was powered off at the scheduled time

- **WHEN** the market brief is scheduled for 23:20 and the host was powered off from 23:15 to
  07:25
- **THEN** no market brief is generated at startup, and the next one is the next day's 23:20
  firing

### Requirement: Scheduled reports run one at a time, token-free first

When several scheduled kinds are due together, the system SHALL run them sequentially. A kind
that falls due while another is still running SHALL still be run once that run ends, not
skipped.

#### Scenario: Two reports due in the same minute

- **WHEN** the portfolio research and the market brief are both due at 16:30
- **THEN** one runs after the other and both are stored

#### Scenario: A report falls due during a long run

- **WHEN** the market brief runs from 22:30 to 22:35 and the portfolio research is due at 22:32
- **THEN** the portfolio research runs after the market brief finishes, for its 22:32 firing

### Requirement: Scheduled reports are written, not sent

A scheduled run SHALL be stored in the research store, where the console shows it, and SHALL NOT
be sent to the chat or anywhere else.

#### Scenario: A scheduled brief is generated

- **WHEN** the scheduled market brief completes
- **THEN** it appears on the console's research page and no chat message or file is sent

### Requirement: Model-backed runs stay inside the chat provider's existing permissions

A token-costing scheduled report SHALL run through the chat provider named by
`agent.scheduled-reports.model-provider`, or the default chat provider when that is blank, under the
same named-tool allow-list chat uses with that provider. Chat's own provider choice SHALL NOT
change it. The schedule SHALL NOT widen that allow-list, and a run
SHALL NOT be able to place, cancel or modify an order, or sign in or out.

#### Scenario: The allow-list is unchanged

- **WHEN** scheduled reports are enabled
- **THEN** the chat provider's allow-list is the same list chat uses, with no entry added

### Requirement: The schedule's state is visible

The background status SHALL show the schedule on its reports line, not as a separate
component: each scheduled kind's firing time of day, or that it is off, with no date. It SHALL add
a kind's last scheduled run only when that run failed, with the reason; a successful run SHALL add
nothing. The deploy notice SHALL show the same times.

#### Scenario: Checking what ran

- **WHEN** the user asks for the background status after the evening firings, and the market
  brief failed
- **THEN** the reports line lists each kind's time and the market brief's failure with its
  reason, and says nothing about the runs that succeeded

### Requirement: Each research kind has its own switch and schedule

The system SHALL let the market brief and the portfolio research each be enabled or disabled
independently, and SHALL run an enabled kind at the times of its own cron expression in the
configured civil zone, following daylight saving. A disabled kind SHALL never be run by the
schedule. Requesting research manually SHALL be unaffected by its schedule setting.

#### Scenario: A disabled kind stays quiet

- **WHEN** the market brief is disabled and its cron time passes
- **THEN** no market brief is run and no model tokens are spent

#### Scenario: Enabled kinds fire at their own times

- **WHEN** the market brief is scheduled for 16:30 and the portfolio research for 08:00 on weekdays
- **THEN** on a weekday the portfolio research runs at 08:00 and the market brief at 16:30

#### Scenario: Times follow Berlin summer and winter time

- **WHEN** the market brief is scheduled for 22:15 and Berlin changes between CET and CEST
- **THEN** it keeps firing at 22:15 Berlin time on both sides of the change

#### Scenario: Manual research still works with the schedule off

- **WHEN** a kind is disabled in the schedule and the user asks for that research in chat
- **THEN** the research is run and stored as before

### Requirement: Scheduled runs store research, not files

Every scheduled run SHALL store its result in the research store and SHALL NOT write a file. The
token-free reports — realized P&L, trading volume, cash flow, projection, earnings reaction and
alert journal — SHALL NOT be scheduled.

#### Scenario: Token-free reports have no schedule

- **WHEN** the server runs through a weekday
- **THEN** no P&L, volume, cash flow, projection, earnings reaction or alert journal file is
  written

### Requirement: Shipped defaults schedule both research kinds

The shipped configuration SHALL enable the portfolio research and the market brief, each on
weekdays.

#### Scenario: A fresh install

- **WHEN** the server starts with the shipped configuration
- **THEN** the portfolio research and the market brief are both scheduled
