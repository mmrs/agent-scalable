# Agent playbooks

## Purpose

Keeps the agent's task playbooks — how to answer a portfolio question, how to research a
ticker, how to build each brief — in one source that every CLI can load, so switching the
chat backend changes how a playbook is fetched but never what it says.

## Requirements

### Requirement: Playbook content has exactly one source

Each playbook SHALL exist as exactly one file. Every route by which a CLI loads it SHALL
resolve to that file rather than to a copy, so no route can drift from another and no
edit can land in one CLI's view of a playbook but not another's.

The file SHALL carry a name and a description in frontmatter that a reader which does not
parse frontmatter can ignore, so the same bytes serve as a native skill and as plain
markdown.

#### Scenario: An edit reaches every route at once

- **WHEN** a playbook's text is changed
- **THEN** every route that serves it returns the changed text, with no regeneration or
  synchronisation step

#### Scenario: A duplicated playbook fails the build

- **WHEN** a playbook's content exists at two paths that can diverge
- **THEN** the build fails naming both

### Requirement: The server serves every playbook, reachable as a tool

The server SHALL serve the full set of playbooks, extending the treatment
`daily_market_brief` already receives to all of them. Because a model's ability to invoke
an MCP prompt on its own initiative varies by CLI, the playbooks SHALL also be reachable
through a tool, which every MCP client exposes to its model.

Playbook retrieval SHALL be within chat scope: a chat answer that cannot read its own
playbook is worse than one that pays a call to fetch it.

#### Scenario: A model with no prompt support still reaches a playbook

- **WHEN** the chat child's model cannot invoke MCP prompts
- **THEN** it can list and fetch the same playbooks through a tool, receiving identical
  content

### Requirement: A CLI with native skill loading uses it

Where a CLI supports description-triggered loading of a playbook, the agent SHALL use
that route in preference to fetching over MCP. Native loading spends no turn on the
decision to fetch and cannot be skipped by a model that does not realise a playbook
applies, so it is the more reliable route as well as the cheaper one.

#### Scenario: Claude Code loads a playbook natively

- **WHEN** a question matching a playbook's description arrives under a CLI with native
  skill support
- **THEN** the playbook is loaded by that CLI's own mechanism, with no fetch over MCP

### Requirement: A CLI without native skill loading is given a routing table

For a CLI that cannot trigger a playbook from its description, the standing prompt SHALL
carry a routing table naming each playbook and the questions it covers, so the model has
the information a native mechanism would have used.

The table SHALL be derived from the playbooks' own frontmatter, never written separately.
Every playbook SHALL appear in it and every entry SHALL name a playbook that exists — a
table naming a playbook that does not exist sends the model to fetch nothing, and the
resulting answer looks complete.

#### Scenario: The table and the playbooks cannot disagree

- **WHEN** a playbook is added, removed, or renamed
- **THEN** the routing table reflects it without a separate edit, and a table entry
  naming no existing playbook fails the build

### Requirement: Playbooks name only fields the server returns

Every tool name and result field a playbook instructs the model to read SHALL exist in
the server. This holds however the playbooks are stored or served: a playbook naming a
field that does not exist yields an answer that is complete-looking and quietly missing
whatever the field was for.

#### Scenario: A playbook naming an absent field fails the build

- **WHEN** a playbook instructs the model to read a result field the server does not
  return
- **THEN** the build fails naming the playbook and the field
