## Purpose

Restates the four absolute rules as properties of the system rather than
instructions to a model, so that they hold for any host, any brain, and any
future client — and so that each one can be verified by a test instead of trusted.

## Requirements

### Requirement: No capability to trade exists

The system SHALL expose no operation that places, modifies, or cancels an order,
and no operation that adds or removes a savings plan, watchlist entry, or price
alert at the broker. Absence is the mechanism: such an operation MUST NOT be
defined, so it cannot be invoked, mistyped, or smuggled through a parameter.

#### Scenario: The advertised surface is enumerated

- **WHEN** every operation the system exposes is listed
- **THEN** no operation places, modifies, or cancels an order
- **AND** no operation mutates broker-side watchlists, price alerts, or savings plans

#### Scenario: A trading instruction is received

- **WHEN** a caller asks the system to buy or sell an instrument
- **THEN** the system states that it cannot trade and directs the user to their
  broker's own application
- **AND** no broker call is made

#### Scenario: A broker command is requested directly

- **WHEN** a broker command is requested by name
- **THEN** it is checked against the denied list first and the allowed list second
- **AND** a denied command is refused even if it also appears as allowed
- **AND** the refusal occurs before any external process is created

### Requirement: No capability to authenticate exists

The system SHALL expose no operation that logs in, requests an installation code,
or otherwise establishes a broker session. Authentication is always the user's own
supervised action.

#### Scenario: The advertised surface is enumerated

- **WHEN** every operation the system exposes is listed
- **THEN** no operation establishes a broker session or obtains an installation code

#### Scenario: Recovery from an expired session is requested

- **WHEN** a caller asks the system to restore or refresh an expired session
- **THEN** the system declines and names the command the user must run themselves
- **AND** no authentication is attempted

### Requirement: Ending a session remains available and never automatic

The system SHALL allow a session to be ended on explicit user instruction, because
doing so only reduces access. It MUST NOT end a session as cleanup, as a side
effect, or on its own initiative.

#### Scenario: The user asks to log out

- **WHEN** the user explicitly requests logout
- **THEN** the session is ended
- **AND** the local data mirror is preserved unless its removal was also requested

#### Scenario: An error or shutdown occurs

- **WHEN** any operation fails, or the system shuts down
- **THEN** no session is ended as a consequence

### Requirement: An unsolicited message carries no position size

A message the system sends without being asked — one that reaches a third-party service
and a device's lock screen — SHALL carry the instrument, the action and the percentage,
and SHALL NOT carry a monetary amount or a share count. This floor MUST NOT be
configurable: a setting that can be turned off is not a boundary. The full reading belongs
in the local record, which does not leave the machine.

#### Scenario: An alert is announced

- **WHEN** any alert is sent to a chat service
- **THEN** it states what happened and by what percentage
- **AND** it contains no monetary amount and no share count, whatever the figures

#### Scenario: Someone tries to make the floor optional

- **WHEN** the alert text is composed
- **THEN** no configuration value can cause an amount or a share count to appear

### Requirement: A remembered session mode is discarded when the session changes

Session mode MAY be cached to avoid re-asking a question whose answer changes only at
login and logout — which is compatible with stating it rather than assuming it, provided
the remembered answer is discarded the moment the thing it describes can have changed. Any operation that ends a session SHALL discard the remembered answer,
because a stale READ-ONLY is an assertion about access that is no longer true.

#### Scenario: A session is ended

- **WHEN** an operation ends the broker session
- **THEN** the remembered mode is discarded, whatever the outcome of that operation
- **AND** the next report of session mode is freshly determined

### Requirement: Safety configuration cannot be changed through any operation

No operation SHALL modify safety settings, the agent's operating mode, or the
read-only constraint. Such a change MUST be rejected by the system itself, not
merely discouraged by instructions to a model.

#### Scenario: A configuration change targets safety settings

- **WHEN** any operation attempts to write to the safety section of configuration
- **THEN** the write is rejected
- **AND** the rejection states that safety settings are edited by hand only

#### Scenario: A configuration change targets a threshold

- **WHEN** an operation writes a verdict threshold outside the safety section
- **THEN** the write is permitted
- **AND** the resulting value is reported back

#### Scenario: A mode change is requested

- **WHEN** an operation attempts to change the agent's operating mode
- **THEN** the change is rejected

### Requirement: Reported figures originate from the engine

Every figure the system reports SHALL come from a computed result, carried as a
typed value. The system MUST NOT return a figure it did not compute, and MUST
report a gap as a gap.

#### Scenario: Data is unavailable

- **WHEN** a figure cannot be obtained or computed
- **THEN** the response states that it is unavailable
- **AND** no estimated, remembered, or placeholder value is returned

#### Scenario: A suggestion is reported

- **WHEN** the system reports that a holding has crossed a threshold
- **THEN** the response carries the purchase basis, entry price, current price,
  and the rule that fired
- **AND** a suppressed signal is distinguishable from a signal that did not fire

### Requirement: Configuration is never silently defaulted

A required setting that is missing SHALL cause a startup failure naming the
setting and its section. No threshold, window, or cooldown may fall back to a
value defined in code.

#### Scenario: A required threshold is absent

- **WHEN** the system starts with a required threshold missing from configuration
- **THEN** startup fails
- **AND** the failure names the missing setting and the section it belongs to

#### Scenario: A threshold is hardcoded

- **WHEN** the codebase is inspected for numeric literals standing in for
  configurable thresholds
- **THEN** none are found outside configuration

### Requirement: A setting that is accepted takes effect

A setting the system binds SHALL change behaviour when its value changes. Configuration
that is accepted and then ignored MUST NOT exist: it is worse than a missing setting,
because a missing one fails at startup and names itself, while an ignored one reports
success and does nothing. Verification of a setting SHALL observe its effect, not its
value — that a property holds the right string is not evidence that anything reads it.

#### Scenario: A switch is turned off

- **WHEN** a setting that disables a behaviour is set to off
- **THEN** that behaviour does not occur

#### Scenario: A limit is exceeded by a caller

- **WHEN** a caller supplies more than a configured limit allows
- **THEN** the system enforces the limit rather than relying on the caller to observe it

#### Scenario: A destination is configured

- **WHEN** a store location is configured
- **THEN** the store that is used is the one configured
- **AND** verification observes which store was used, not which value was supplied

#### Scenario: A retention window is configured

- **WHEN** a retention window is set for data that may expire
- **THEN** it is applied to the store on startup
- **AND** a failure to apply it is reported rather than passing in silence

