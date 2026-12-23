# console-reports Specification

## Purpose

The deterministic reports — realized P&L, trading volume, cash flow, projection, earnings reaction
and the alert journal — are console pages built from stored data whenever they are opened, so they
are always current, cost no broker call and leave no files behind.

## Requirements

### Requirement: Each deterministic report is a console page

The console SHALL serve the realized P&L, trading volume, cash flow, projection, earnings reaction
and alert journal reports as pages rendered when requested, from stored data only. Each page SHALL
present the same figures, groupings and statements its report capability requires. No page SHALL
write a file.

#### Scenario: Opening the P&L

- **WHEN** the signed-in user opens the P&L page
- **THEN** the report is rendered from the trade and income stores, no broker call is made, and
  nothing is written to disk

#### Scenario: Refreshing costs nothing

- **WHEN** the user reloads the volume page ten times in a minute
- **THEN** the broker invocation count is unchanged

### Requirement: Every report page states its modes and the age of its data

Each report page SHALL state the stored session mode with the time it was checked, the agent mode,
and the last successful ingest time of each dataset it reads.

#### Scenario: Stale trades are visible

- **WHEN** the trade-history ingest last succeeded two hours ago
- **THEN** the P&L page states that its trades are as of two hours ago

### Requirement: MCP report tools answer with figures, not files

The MCP report tools SHALL return the report's figures built from stored data, and SHALL NOT write
a file or return a file path. No tool SHALL send a report to the chat.

#### Scenario: Asking for the volume in chat

- **WHEN** chat asks for this week's volume
- **THEN** the tool returns the figures from stored trades and no file is written or sent
