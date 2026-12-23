# research-store Specification

## Purpose

Model-backed research — the market brief and the per-holding portfolio research — is kept in the
database with its provenance, so the console can show the latest and past research without files
and without re-running a model.

## Requirements

### Requirement: Research runs are stored, not written to files

A market brief or portfolio research run SHALL store its result as one research record: its kind,
the date and instant it was produced, the provider and model that produced it, the session mode and
agent mode at that time, and its structured findings. It SHALL NOT write a file.

#### Scenario: A scheduled market brief

- **WHEN** the 16:30 market brief run completes
- **THEN** one market research record for that day exists with the provider, model and modes that
  applied, and nothing is written under the output directory

### Requirement: Research carries findings, not figures

A research record SHALL hold findings as text with their sources, dates and the instruments they
concern. Portfolio figures shown beside research SHALL be read from stored data when the page is
viewed, and SHALL NOT be taken from the model's text.

#### Scenario: Prices beside a news item

- **WHEN** the console shows yesterday's research for a holding
- **THEN** the holding's price and P/L beside it are today's stored figures, labelled with their
  age, and the research text is shown as written

### Requirement: The console shows the latest and past research

The console SHALL show the latest research of each kind, and SHALL let the user open earlier records
by date. Each record SHALL show its provider, model, session mode, agent mode and time. A run that
failed SHALL be shown as failed with its reason, and SHALL NOT be replaced by an empty record.

#### Scenario: A failed run

- **WHEN** the 22:15 market brief run fails because the provider's limit is spent
- **THEN** the console shows the 16:30 record as the latest and the 22:15 failure with its reason

### Requirement: Research has its own schedule configuration

Each research kind SHALL have its own switch and cron under `agent.research`, separate from ingest
cadences, together with the model provider and effort the runs use. A confirmed console change to
any of them SHALL apply from the next firing, without a restart.

#### Scenario: Running the market brief more often

- **WHEN** the user changes the market brief from twice a day to three times a day and confirms
- **THEN** the third firing runs that same day, and the ingest cadences are unchanged

### Requirement: Every shown record states when it was produced and for which day

Every research record and every report page SHALL show when its data was last written and which
day or period it covers.

#### Scenario: Yesterday's research opened this morning

- **WHEN** the user opens the market brief at 08:00 and the last one ran at 22:15 the day before
- **THEN** the page states it was produced at 22:15 on the previous day, for that day

### Requirement: Research records are kept for a configured window

Research records SHALL be kept for a configured retention period and then removed.

#### Scenario: Expiry

- **WHEN** a research record is older than the retention period
- **THEN** it no longer appears in the console
