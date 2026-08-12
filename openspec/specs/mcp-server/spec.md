## Purpose

Defines the agent-facing surface of the portfolio monitor — what any MCP host can
ask for, what it gets back, and what the server refuses — so that the brain
driving the system can be replaced without changing what the system guarantees.

## Requirements

### Requirement: The complete current feature surface is available

Every capability reachable today through the terminal interface SHALL be
reachable through the server. The surface comprises: portfolio status with a
verdict per holding; the arithmetic behind a single holding's verdict; the
portfolio, profit-and-loss, and market reports plus the listing of generated
reports; one intraday monitoring cycle; a single foreground chat answer; the
earnings check; chat-bot lifecycle control; the per-day tally of calls made; and
ending the broker session.

No capability may be dropped because it is inconvenient to port.

#### Scenario: Every current capability is reachable

- **WHEN** the server's advertised surface is enumerated
- **THEN** each capability listed above is present
- **AND** any capability absent from the surface is recorded as a deliberate,
  documented removal rather than an omission

#### Scenario: A holding's verdict can be explained

- **WHEN** an explanation is requested for a held instrument
- **THEN** the response includes its purchase basis, current price, computed
  profit or loss, the thresholds that applied, and which rule produced the verdict
- **AND** it states whether the holding is muted

### Requirement: Reports are rendered by the server

Report rendering SHALL be performed by the server from structured input. A caller
supplies findings as data; the server produces the document. The presentation
template MUST NOT be supplied, reproduced, or modified by the caller.

#### Scenario: A report is rendered from findings

- **WHEN** a caller supplies research findings and requests a report
- **THEN** the server renders the document from its own template
- **AND** the presentation is identical to any other render of the same report type

#### Scenario: Findings are absent

- **WHEN** a report is requested with no accompanying findings
- **THEN** the deterministic sections render from broker data
- **AND** the research-dependent sections are omitted, with their omission stated
  in the document

### Requirement: What is announced is written to a local journal

Every alert the agent announces SHALL be appended to a human-readable local journal,
holding the full reading behind it: the quantity, the cost basis, the current price, the movement and
the rule that fired. The record MUST NOT be the message that was sent to a chat service,
which is deliberately reduced, and a failure to write the journal MUST NOT prevent or undo
delivery.

Distinct from "An announcement is recorded before it is sent" below, and deliberately
ordered the other way. That requirement governs the *state* that decides whether an alert
repeats, which is written first so a crash cannot cause duplicates. This one governs the
*journal a person reads*, which is written last so that failing to write it can never cost
an alert. Conflating the two would break whichever guarantee was sacrificed.

#### Scenario: A cycle announces something

- **WHEN** a cycle delivers one or more alerts
- **THEN** a single dated, timestamped entry is appended to the local record
- **AND** it carries the amounts and share counts that the chat message omits
- **AND** verdicts and watchlist movements from that cycle share one entry, because they
  are one event

#### Scenario: A cycle announces nothing

- **WHEN** a cycle completes with no alert to deliver
- **THEN** no entry is written, and no file is created for that day

#### Scenario: Alerts follow an interruption

- **WHEN** a cycle delivers alerts after cycles were missed
- **THEN** the entry states that monitoring resumed and how much was missed
- **AND** that statement precedes the alerts it explains, so a burst is not read as a
  market movement

#### Scenario: The journal cannot be written

- **WHEN** writing the journal fails
- **THEN** the failure is reported
- **AND** the alerts remain delivered and the cycle completes normally

### Requirement: Workflows that require host capabilities declare them

Any workflow the server advertises but cannot itself perform SHALL state the host
capability it depends on. A host lacking that capability MUST be able to fail
visibly rather than substitute invented content.

#### Scenario: A research workflow is offered to a host without web access

- **WHEN** a host retrieves a workflow that requires web research
- **THEN** the workflow states that requirement explicitly before any step
- **AND** it instructs that unavailable research be reported as unavailable,
  never estimated or recalled

### Requirement: The server is reachable only from the local machine

The server SHALL bind to the loopback interface only and SHALL require a bearer
token on every request. It MUST NOT bind to a public interface under any
configuration.

#### Scenario: A request arrives without a token

- **WHEN** a request is made without a valid bearer token
- **THEN** it is rejected
- **AND** no broker call is made

#### Scenario: Public binding is configured

- **WHEN** the server is configured to bind to a non-loopback address
- **THEN** it refuses to start
- **AND** it reports the rejected address

### Requirement: A stale broker session is reported, never repaired

When the broker session is absent or expired, every affected operation SHALL
return a distinguishable error naming the command the user must run. The server
MUST NOT attempt authentication, prompt for credentials, or retry.

#### Scenario: The session has expired

- **WHEN** an operation requiring broker data is invoked with an expired session
- **THEN** the response is an error identifying the cause as an expired session
- **AND** it names the read-only login command the user must run themselves
- **AND** no authentication is attempted

#### Scenario: The installation is not allow-listed

- **WHEN** the broker reports that this installation is not allow-listed
- **THEN** the response distinguishes this from an expired session
- **AND** it states the allow-listing step the user must complete

### Requirement: Session mode is stated, never assumed

Every artifact the server produces SHALL state the broker session mode and the
agent mode. An undeterminable session mode MUST be reported as unknown; it MUST
NOT default to read-only.

#### Scenario: Session scope cannot be determined

- **WHEN** the broker does not report session scope
- **THEN** the session mode is stated as unknown
- **AND** it is not stated as read-only

### Requirement: An announcement is recorded before it is sent

The state that decides whether an alert repeats SHALL be persisted before the alert is
delivered. If that state cannot be stored, nothing is sent — an alert delivered without a
record of it would be re-derived and re-sent on every subsequent cycle until the store
recovered, turning one outage into a stream of duplicates.

#### Scenario: The store is unavailable

- **WHEN** alert state cannot be persisted
- **THEN** no alert is delivered for that cycle
- **AND** the failure is reported

#### Scenario: Delivery fails after the state was stored

- **WHEN** the state is persisted and delivery then fails
- **THEN** the stored state stands
- **AND** the cycle completes, because re-deriving the alert later is worse than missing it
  once

### Requirement: Cycles do not overlap

A monitoring cycle SHALL NOT run while another is in progress, whether the second was
scheduled or requested manually. The two read and write the same alert state, and
interleaving them would let one overwrite readings the other has just taken.

#### Scenario: A manual run arrives during a scheduled one

- **WHEN** a cycle is requested while another is running
- **THEN** it waits for the first to finish rather than running alongside it


### Requirement: An alert reaches the machine even when no chat is configured

An announced verdict or watchlist move SHALL raise a desktop notification independently of
whether a chat destination is configured. The two channels answer to different conditions:
the chat needs a token and an authorised chat id, and the machine the agent runs on needs
neither. Making the local notification depend on the remote one produces an installation
that alerts nowhere while reporting itself healthy, which is the failure a monitor exists
to prevent.

#### Scenario: No bot token is configured

- **WHEN** a cycle announces a verdict and no chat token is set
- **THEN** a desktop notification is raised
- **AND** nothing is sent to any chat

#### Scenario: The platform has no notifier

- **WHEN** the desktop notification cannot be raised
- **THEN** the cycle completes normally and the chat delivery is unaffected

### Requirement: The local alert carries what the remote one withholds

The desktop notification SHALL carry the full reading — share count, cost basis and amount —
and the chat message SHALL carry none of them. The distinction is the destination, not the
message: one is drawn on the user's own screen and the other crosses a third party. A single
shared text would necessarily either disclose amounts to the relay or withhold them from the
person the alert is for.

#### Scenario: The same verdict goes to both channels

- **WHEN** a verdict is announced
- **THEN** the desktop notification states the share count and the amount
- **AND** the chat message states neither

### Requirement: A question is answered only for the configured chat

An inbound chat message SHALL be answered only when its chat id exactly matches the
configured one. A message from any other chat SHALL NOT reach the model at all, and SHALL be
recorded rather than discarded — an unauthorised message is the first evidence that a bot
token has escaped, and dropping it silently destroys that evidence.

#### Scenario: A message arrives from an unconfigured chat

- **WHEN** a message arrives whose chat id is not the configured one
- **THEN** no answer is produced or sent
- **AND** the attempt is recorded

#### Scenario: No chat is configured at all

- **WHEN** no chat id is configured
- **THEN** the bridge answers nobody, rather than answering everybody

### Requirement: A question is answered at most once

The position in the inbound queue SHALL be persisted and SHALL only move forward. When the
stored position cannot be read, whatever is queued SHALL be skipped rather than replayed:
losing an unanswered question is a nuisance, while answering a day of old questions at once
is a malfunction that costs real model calls and that the user cannot interrupt.

#### Scenario: A malformed message is received

- **WHEN** one message in a batch cannot be handled
- **THEN** the position still advances past it, so the batch does not repeat forever

#### Scenario: The stored position is unreadable

- **WHEN** the stored position cannot be read
- **THEN** the queued messages are skipped and the new position is persisted immediately

### Requirement: A reply is delivered even when its formatting is refused

When the chat service rejects a reply's markup, the reply SHALL be resent as plain text, and
only the part that did not arrive SHALL be resent. A formatting fault must cost the
formatting, never the answer, and a retry that repeats what already arrived delivers the
first half twice.

#### Scenario: The markup is rejected outright

- **WHEN** the service refuses the reply's markup
- **THEN** the same answer is sent as plain text

#### Scenario: The reply is rejected part-way through a multi-part send

- **WHEN** some parts arrive and a later one is refused
- **THEN** only the unsent remainder is retried
