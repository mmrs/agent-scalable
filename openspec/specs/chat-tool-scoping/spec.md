# Chat tool scoping

## Purpose

Decides what a chat answer can reach — on this server, on the broker, on the database — and
puts every limit where the agent controls it rather than requesting it of whichever CLI the
backend spawns, so the perimeter holds when the child ignores, softens, or spells its
allow-list differently.

## Requirements

### Requirement: No tool on the server ends the broker session

The server SHALL expose no tool whose effect is to end or reduce the user's own broker
access. Ending the session is the user's own supervised action, performed in their own
terminal; the agent SHALL print the command when asked and stop, as it does for signing
in.

The absence SHALL be structural, not a refusal: the capability is not advertised, so no
caller — chat child, interactive operator, or a CLI that grants its model every tool it can
see — has anything to invoke. A caller needs no identity for this to hold, and the server
keeps none.

#### Scenario: The tool list carries no session-ending tool

- **WHEN** any authenticated caller lists the server's tools
- **THEN** no tool that ends the broker session appears, and a call to the retired name is
  an unknown tool

#### Scenario: A permissive CLI cannot reach what does not exist

- **WHEN** the chat child runs under a CLI configuration that approves every tool call
- **THEN** the session is still not endable from chat, because there is no tool to approve

#### Scenario: Asked to log out, the agent points at the terminal

- **WHEN** a chat question asks the agent to end the broker session
- **THEN** the reply names the command the user runs themselves and performs nothing

### Requirement: The chat child's environment carries no route to the broker

The subprocess environment handed to a chat backend SHALL NOT place the broker CLI on its
executable search path. A shell or command tool reachable from any child CLI SHALL
therefore find no broker executable to invoke, independently of the block-trading hook,
of `CommandGuard`, and of whether the child's own tool list happens to exclude a shell.

#### Scenario: A shell tool in the child finds no broker CLI

- **WHEN** the chat child resolves the broker executable by name on its inherited path
- **THEN** it is not found, and no broker process is created

### Requirement: Chat holds a narrower credential to every backing service

For each backing service the chat child can reach, it SHALL hold a credential that cannot
perform what chat is not permitted to perform, so that the restriction survives a
misconfigured client, a dropped flag, and a CLI that ignores its own tool list.

Where the chat child is given database access, it SHALL connect as a read-only user
distinct from the credential the agent itself writes with. A read-only mode requested of
the tool server SHALL NOT be the only thing preventing a write: it is a second layer over
the credential, never a substitute for it.

The agent SHALL NOT rely on a client-side tool list to keep a chat answer from reaching a
capability, where that capability's own credential could withhold it instead.

#### Scenario: A write is refused by the database, not by the tool list

- **WHEN** the chat child attempts a database write, however it was permitted to call the
  tool
- **THEN** the write fails because the credential cannot perform it

#### Scenario: A dropped read-only flag does not grant writes

- **WHEN** the chat child's database tool server is configured without its read-only mode
- **THEN** writes still fail, because the credential is the guard

### Requirement: A soft-denied tool call is never delivered as a clean answer

When a backend's CLI refuses a tool call but still completes successfully — reporting the
refusal out of band while exiting zero — the agent SHALL treat the answer as incomplete
rather than delivering it as though every source were reached. The refusal SHALL reach
the audit record, and the reply SHALL say which part could not be obtained.

An answer whose figures were to come from a refused tool SHALL NOT be delivered as if
they had been read. This is the failure that cannot be spotted downstream: a denied tool
has produced a confident reply citing a rule that does not exist.

#### Scenario: A soft-denied run is not passed off as complete

- **WHEN** a backend completes with a success status while reporting that a tool call was
  refused
- **THEN** the exchange is treated as degraded, the refusal is recorded, and the reply
  states what could not be obtained

#### Scenario: A clean run is unaffected

- **WHEN** a backend completes with no refusal reported
- **THEN** the answer is delivered as it is today, with nothing added to it
