# Chat provider switching

## Purpose

Lets the user route later chat replies to a different AI provider from within the chat,
without a restart, and makes each reply say which provider produced it — so a switch is
both possible and visible at the moment its answers are read.

## Requirements

### Requirement: The provider is chosen by a control command, never by the model

A control command in the chat SHALL select which provider answers subsequent questions.
It SHALL be recognised and applied before any model is invoked, and SHALL NOT be
forwarded to a model, so that which CLI answers is never a model's decision, suggestion,
or inference from the text of a question.

The command SHALL be accepted only from the one authorised chat, on the same basis as
every other message the bridge acts on. A question that merely mentions a provider SHALL
NOT change the selection.

#### Scenario: The command routes the next reply

- **WHEN** the authorised chat sends the switch command naming an available provider
- **THEN** the selection changes, the chat is told which provider is now answering, and no
  model was invoked to decide it

#### Scenario: Prose does not switch providers

- **WHEN** a question's text discusses or asks about another provider
- **THEN** the selection is unchanged and the question is answered normally

### Requirement: A switch takes effect without a restart and persists across one

The selection SHALL apply from the next question onward with no restart of the agent. It
SHALL be persisted, so a deliberate switch survives a restart rather than reverting to the
configured default at the next deploy.

Selecting a model *within* a provider is configuration and MAY require a restart. Each
provider SHALL carry its own model setting; one model name SHALL NOT be shared across
providers, since a name valid for one is meaningless to another.

#### Scenario: The next question uses the new provider

- **WHEN** a question arrives after a switch
- **THEN** it is answered by the newly selected provider, with no restart having occurred

#### Scenario: A restart keeps the chosen provider

- **WHEN** the agent restarts after a switch
- **THEN** the chosen provider still answers, rather than the configured default

### Requirement: Each provider is configured under its own name and validated at startup

Provider settings SHALL be declared per provider under that provider's name, so that
adding one is a configuration entry rather than an edit to shared settings. A setting
SHALL be declared per provider only where the same value cannot be correct for every
provider; settings describing the chat bridge rather than the CLI SHALL remain global, so
that switching provider cannot change behaviour the user did not intend it to.

Startup SHALL fail naming the offending key when no provider is configured, when the
configured default names a provider that is not declared, or when a declared provider
omits a setting it requires. A provider SHALL NOT be completed from defaults written in
code.

#### Scenario: A default naming no provider refuses to start

- **WHEN** the configured default names a provider absent from the provider settings
- **THEN** startup fails naming both the default and the provider it could not find

#### Scenario: An incomplete provider refuses to start

- **WHEN** a declared provider omits a setting it requires
- **THEN** startup fails naming the provider and the missing setting, rather than
  supplying a default

#### Scenario: A switch does not change bridge-wide behaviour

- **WHEN** the provider changes
- **THEN** redaction, message format, audit retention and the conversation window are
  unchanged, because they belong to the bridge rather than to a provider

### Requirement: An unavailable provider is refused, not approximated

The command SHALL refuse a provider that is unknown, unregistered, or that does not meet
the conditions required to run — naming what is available. It SHALL NOT fall back to
another provider, and SHALL leave the current selection in place.

A provider that could not be started, or that fails to meet the safety contract, SHALL NOT
be selectable from the chat. The chat SHALL NOT be a route to running a backend that
startup would have refused.

#### Scenario: An unknown provider leaves the selection alone

- **WHEN** the command names a provider that is not registered
- **THEN** the chat is told which providers are available, and the current one keeps
  answering

#### Scenario: A backend refused at startup cannot be selected

- **WHEN** the command names a registered provider that failed its startup conditions
- **THEN** the switch is refused naming the unmet condition

### Requirement: A switch cannot widen what chat may do

Switching providers SHALL NOT change the credential the chat child holds to any backing
service, the tools the server permits it, or the environment it runs in. The perimeter
SHALL be identical under every provider, so that the command changes which CLI answers
and nothing else.

#### Scenario: The scoped tools stay scoped after a switch

- **WHEN** a question is answered by a newly selected provider
- **THEN** the same tools are refused, the same credentials are held, and the broker
  executable is still unreachable

### Requirement: A provider change severs the conversation

A change of provider SHALL end the current conversation. The next question SHALL be
answered fresh, and no stored resume pointer SHALL be presented to a provider other than
the one that issued it — a conversation identifier belongs to one CLI's own store and
means nothing in another's.

A stored conversation SHALL record which provider issued it, and one that does not record
a provider SHALL NOT be resumed — an unattributed pointer cannot be shown to be safe to
present, and presenting it to the wrong provider is what this requirement prevents.

Forgetting a refused conversation SHALL NOT change the selected provider. The two are
independent: a pointer the CLI rejected says nothing about which provider the user chose.

#### Scenario: A follow-up after a switch starts fresh

- **WHEN** a switch happens inside the session window and a follow-up arrives
- **THEN** it is answered in a fresh conversation under the new provider, carrying no
  prior turns

#### Scenario: A refused resume does not reset the provider

- **WHEN** a stored conversation is refused by the CLI and forgotten
- **THEN** the selected provider is unchanged, and the fresh answer comes from it

#### Scenario: An unattributed conversation is not resumed

- **WHEN** a stored conversation records no provider
- **THEN** the next question is answered fresh rather than resumed

### Requirement: Each reply states the provider that produced it

Chat replies SHALL carry a header stating the provider and model that produced the answer,
alongside the session mode and agent mode. The header SHALL describe the run that actually
happened — not the configured default — so a reply produced by a provider the user forgot
they selected is not read as coming from another.

Every provider's model name SHALL be rendered legibly; a name belonging to no recognised
family SHALL be shown as it is rather than omitted.

#### Scenario: The header names the provider that answered

- **WHEN** a reply is produced after a switch
- **THEN** its header names the provider and model that produced it

#### Scenario: A degraded answer is still attributed

- **WHEN** a reply is produced by a fallback after a refused resume
- **THEN** the header still names the provider and model that produced the delivered answer
