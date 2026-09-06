# Chat backend portability

## Purpose

Defines what any chat backend must do to be usable — the behaviour every one shares, and
the way a backend declares an ability it lacks — so a second CLI can be adopted on
evidence rather than on hope that it behaves like the first.

## Requirements

### Requirement: A backend declares what it can do

Each backend SHALL declare its abilities rather than having them inferred: whether it can
resume a prior conversation, whether it reports the monetary cost of a run, and how its
CLI reports a refused tool call. A declared inability SHALL be stated wherever the missing
ability would otherwise be assumed present, and SHALL NOT be simulated, estimated, or
filled with a plausible value.

#### Scenario: A backend that cannot resume does not pretend to

- **WHEN** the configured backend declares no resume support
- **THEN** every question is answered fresh, the conversation window is reported as
  inactive rather than applied, and no stored pointer implies continuity the backend
  cannot provide

#### Scenario: A backend that reports no cost reports none

- **WHEN** the configured backend's output carries token counts but no monetary cost
- **THEN** usage reporting shows the token figures and states that cost is unavailable
  for this backend, rather than showing zero

### Requirement: A backend that cannot meet the safety contract does not start

Startup SHALL fail, naming the backend and the unmet condition, when the configured
backend cannot meet the conditions the perimeter depends on. A backend whose refusals
cannot be distinguished from successes **by the agent** — through the CLI's envelope, its
diagnostics, or a record the agent's own hooks write — or whose environment cannot be
constructed by the agent, SHALL NOT be startable — a monitor that answers questions it cannot vouch for is worse
than one that does not start.

#### Scenario: An unverified backend is refused at startup

- **WHEN** a backend is configured that cannot report a refused tool call distinguishably
- **THEN** startup fails naming the backend and that condition, and no chat bridge runs

#### Scenario: An unknown backend name is refused, not guessed

- **WHEN** the configured backend name matches no registered backend
- **THEN** the bridge refuses to answer and says which names are available

### Requirement: Every backend meets one behavioural contract

The behaviour that does not depend on which CLI is spawned SHALL be identical across
backends and SHALL be verified against each one: a run that exceeds its timeout is killed
rather than orphaned; a refused resume degrades to a fresh answer exactly once, while a
failure unrelated to resuming is final on the first attempt; a failure reported inside an
output envelope is a failure rather than the answer; tokens burned by a failed run are
recorded, and a run that reached no model records nothing.

Verification SHALL exercise each backend's own process handling rather than a stand-in
for it, so that the contract is checked where the differences between CLIs actually live.

#### Scenario: A new backend is held to the same contract

- **WHEN** a backend is added
- **THEN** it is verified against the same behavioural contract as the existing one, and
  is not usable until it passes

#### Scenario: A backend whose timeout leaves an orphan fails verification

- **WHEN** a backend's process handling leaves the model run alive after the timeout kills
  its wrapper
- **THEN** verification fails for that backend

### Requirement: The invocation timeout is the agent's, not the CLI's default

Where a CLI applies its own ceiling to a non-interactive run, the backend SHALL set that
ceiling from the agent's configured answer timeout rather than accepting the CLI's
default. A brief that researches the web before rendering can outlive five minutes, so a
CLI defaulting below the configured timeout ends answers the agent is still waiting for,
and reports it as the CLI's failure rather than as a misconfiguration.

#### Scenario: A CLI's shorter default does not truncate an answer

- **WHEN** a backend runs under a CLI whose own run ceiling defaults below the configured
  answer timeout
- **THEN** the invocation carries the configured timeout, and a long answer completes
