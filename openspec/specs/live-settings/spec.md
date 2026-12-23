# live-settings Specification

## Purpose
TBD - created by archiving change make-settings-live. Update Purpose after archive.

## Requirements

### Requirement: A live setting applies without a restart

A setting listed as live SHALL be read from the last synced configuration at the moment of use. A
confirmed console change to it SHALL take effect at its next use, and a direct database edit SHALL
take effect at most one sync interval later.

#### Scenario: Desktop alert kinds change at once

- **WHEN** `agent.alerts.desktop-kinds` is changed from the console and confirmed
- **THEN** the next alert is routed by the new list, with no restart

### Requirement: Schedules stay restart

A job's cron, interval and enabled switch SHALL stay restart settings, and the console SHALL show
them as such — except each ingest dataset's cadence, which SHALL be live: a confirmed change SHALL
apply from that dataset's next firing.

#### Scenario: A cron change waits for the start

- **WHEN** a job's cron other than an ingest cadence is changed from the console
- **THEN** it is saved and shown as pending until the next start

#### Scenario: An ingest cadence applies at once

- **WHEN** the snapshot ingest cadence is changed from the console and confirmed
- **THEN** the next snapshot ingest fires on the new cadence without a restart

### Requirement: Live is granted with proof

A key SHALL be listed as live only when a test changes it and observes its reader honour the new
value without a restart. Every other key SHALL stay listed as restart, and the console SHALL say so.

#### Scenario: A key without a test stays restart

- **WHEN** a key has no test that observes its reader
- **THEN** the catalogue lists it as restart, and the console shows it as pending after a change
