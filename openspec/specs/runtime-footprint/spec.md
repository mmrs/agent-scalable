# runtime-footprint Specification

## Purpose

Over time, only the database grows. What the application writes to local disk is bounded and either
regenerable or disposable, so the agent can move to another host or a cloud container by moving the
database alone.

## Requirements

### Requirement: No dated output files

The application SHALL NOT write any file whose number or size grows with time or use, other than
the log, which is bounded separately. Reports, research and settings SHALL live in the database.

#### Scenario: A month of running

- **WHEN** the agent runs for thirty days with every schedule on
- **THEN** no new file has appeared under the output directory except log files within their cap
  and logo cache entries

### Requirement: The logo cache is disposable

The logo cache SHALL be safe to delete at any time. A missing logo SHALL be fetched again on next
use, and its absence SHALL never fail a page.

#### Scenario: Fresh host

- **WHEN** the agent starts on a host with an empty logo directory
- **THEN** pages render, and logos fill in as they are fetched

### Requirement: Logs are capped

File logging SHALL have a total size cap as well as a history window, both in configuration. A
profile SHALL be able to log to standard output only, writing no log file.

#### Scenario: The cap holds

- **WHEN** logs reach the total size cap
- **THEN** the oldest log files are removed and total log size stays under the cap

#### Scenario: Container profile

- **WHEN** the agent runs with file logging switched off
- **THEN** logs go to standard output and no log file is written

### Requirement: Scratch files do not outlive their use

Temporary files made for a broker or chat-provider call SHALL be removed when the call ends,
whether it succeeded, failed or timed out.

#### Scenario: A timed-out chat run

- **WHEN** a chat-provider call times out
- **THEN** none of its temporary input, output or error files remain
