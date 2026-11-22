# settings-store Specification

## Purpose
Keeps the agent's tunables in the database rather than in the jar, so they can be changed without
a deploy, while the settings that bound what the agent may do stay out of the database's reach.

## Requirements

### Requirement: The database holds every unprotected tunable

Every `agent.*` setting that is not protected SHALL be read from the `settings` collection. A
setting SHALL NOT be defined both in the collection and in `application.yaml`, except where a
development or test profile file overrides it. The production profile SHALL carry no tunable.

#### Scenario: A tunable comes from the database

- **WHEN** the `settings` document for `agent.watch.enabled` holds `false`
- **THEN** the running configuration has watching off, and no yaml file holds that key

#### Scenario: A test profile still overrides

- **WHEN** a test profile sets a tunable
- **THEN** the test runs with the profile's value, whatever the database holds

### Requirement: Missing settings are seeded from the shipped defaults

At startup, before any configuration is bound, every unprotected key in the shipped seed that has
no document SHALL be inserted with its default. An existing document SHALL NOT be changed by
seeding. Seeding SHALL be idempotent.

#### Scenario: A fresh database starts with the defaults

- **WHEN** the application starts against a database with no `settings`
- **THEN** every seed key is inserted with its default, and the application starts

#### Scenario: A user's value survives a restart and a new release

- **WHEN** a key was changed in the database and a new release ships a different default for it
- **THEN** the user's value is kept, and only a migration may change it

#### Scenario: A new key arrives with its default

- **WHEN** a release adds a key to the seed
- **THEN** that key is inserted at the next start, and no existing key changes

### Requirement: Protected settings never come from the database

The protected settings SHALL be read from `application.yaml` or code only. These are the chat tool
allow-lists, the command guard lists, safety and agent mode, tokens and secrets, the host-coupled
shutdown deadline, and the console's addresses and sign-in limits. A protected key SHALL NOT be in
the seed. A document for a protected key SHALL be ignored, and reported at startup and on every
sync. The yaml value SHALL win over any database value for any key yaml still holds.

#### Scenario: A protected key planted in the database has no effect

- **WHEN** a `settings` document names a chat allow-list or a guard list
- **THEN** the running configuration keeps the yaml value, and the document is reported as ignored

#### Scenario: The seed cannot carry a protected key

- **WHEN** a protected key is added to the seed
- **THEN** a safety test fails the build

### Requirement: Settings are validated before they are used

The values from the database SHALL be bound with the same validation the application applies
today. At startup, an invalid value SHALL stop the launch, naming the key. On a sync, an invalid
value SHALL be refused and reported, and the last valid configuration SHALL stay in force.

#### Scenario: A bad value at startup names the key

- **WHEN** a `settings` document holds a value its validation rejects
- **THEN** the application refuses to start and names that key

#### Scenario: A bad value on sync changes nothing

- **WHEN** a direct database edit introduces an invalid value while the application runs
- **THEN** the next sync refuses it, reports it, and the running configuration is unchanged

### Requirement: The application syncs from the database every interval

The application SHALL hold the settings in memory and re-read the collection every
`agent.settings.reconcile`. A changed **live** key SHALL take effect at its next use after the sync.
A changed **restart** key SHALL be recorded as pending and take effect at the next start. Every
key SHALL carry which of the two it is.

#### Scenario: A direct database edit to a live key is picked up

- **WHEN** `agent.watch.enabled` is changed in the database with mongosh
- **THEN** within one reconcile interval the next monitor cycle uses the new value, without a
  restart

#### Scenario: A restart key waits for the restart

- **WHEN** `agent.monitor.cron` is changed in the database
- **THEN** the running schedule is unchanged, the key is reported as pending restart, and the next
  start uses the new value

### Requirement: Every change is audited

Each change to a setting, whether by the application or picked up on a sync, SHALL be recorded
with the key, the old value, the new value, the time, and the source (console, sync or migration).

#### Scenario: A direct edit appears in the audit

- **WHEN** a sync picks up a value changed directly in the database
- **THEN** the audit records the key, old and new values, the time, and the source `sync`
