# console-settings Specification

## Purpose
Lets the signed-in user see the configuration the agent is running and change it from the
console, behind a Telegram confirmation, with the page saying when each change takes effect, while
protected settings stay out of reach.

## Requirements

### Requirement: Settings show their running value, default and timing

`/console/settings` SHALL list every setting in the store with its running value, its shipped
default, whether it is live or restart, and whether a change to it is pending a restart. Every
value shown SHALL be read from the running configuration or the seed, never restated from
elsewhere.

#### Scenario: A changed setting shows its default

- **WHEN** a setting's value differs from the seed's default
- **THEN** the page shows both, and offers reset to default

#### Scenario: A pending restart is shown as pending

- **WHEN** a restart setting was changed since the last start
- **THEN** the page shows the new value as pending restart and the running value beside it

### Requirement: Protected settings are never shown and never written

No protected setting SHALL appear on the page. A write SHALL be accepted only for a key present in
the store and not covered by the configuration write guard. Anything else SHALL be refused before
a code is sent.

#### Scenario: A crafted request for a protected key is refused

- **WHEN** a request tries to change a chat allow-list or a guard list, bypassing the page
- **THEN** it is refused, no code is sent, and nothing changes

#### Scenario: An unknown key is refused

- **WHEN** a request names a key the store does not hold
- **THEN** it is refused, and no code is sent

### Requirement: A change applies only after a Telegram code

Saving SHALL create a pending change and send a one-time code to the authorised Telegram chat. The
change SHALL be written only when that code is entered before it expires, within the attempt limit.
An expired or exhausted pending change SHALL write nothing. The code SHALL be sent by the
application itself, never by the chat model.

#### Scenario: The correct code applies the change

- **WHEN** the user saves a value and enters the code from Telegram in time
- **THEN** the change is written, and the page says when it takes effect

#### Scenario: A wrong or late code writes nothing

- **WHEN** the code is wrong too many times, or entered after expiry
- **THEN** nothing changes, and the user must save again to get a new code

### Requirement: A value is validated before a code is sent

A proposed value SHALL be checked with the same validation the application applies at startup,
together with every other current value. A value that would fail SHALL be refused with the
validation message, and no code SHALL be sent.

#### Scenario: An invalid value is refused at save

- **WHEN** the user proposes a value the validation rejects
- **THEN** the save is refused with the validation message, and no code is sent

### Requirement: Applying takes effect at once for live settings

A confirmed change to a live setting SHALL be loaded into the running configuration immediately,
without waiting for the next sync, and SHALL take effect at its next use. A confirmed change to a
restart setting SHALL be saved and marked pending. Reset SHALL write the seed's default back
through the same path.

#### Scenario: Watching is switched on live

- **WHEN** the user confirms `agent.watch.enabled = true`
- **THEN** the next monitor cycle announces watchlist moves, with no deploy or restart

#### Scenario: A cron change waits for the restart

- **WHEN** the user confirms a new `agent.monitor.cron`
- **THEN** the page says it is pending restart, and the running schedule is unchanged

### Requirement: The page shows the change history

The page SHALL show recent entries from the settings audit: key, old value, new value, time and
source (console, sync or migration).

#### Scenario: A console change appears with its source

- **WHEN** a change is applied from the console
- **THEN** the history lists it with the source `console`

### Requirement: Only the console writes settings

No MCP tool and no chat path SHALL write the settings store. This SHALL be pinned by a test.

#### Scenario: A new MCP tool writing settings fails the build

- **WHEN** an MCP tool gains a path that writes the settings store
- **THEN** the safety test fails
