# console Specification

## Purpose
The console is the application's browser-facing part: a separate loopback port that serves the
report archive and a profile page, kept apart from the MCP endpoint so that nothing reachable from a
browser can reach MCP or a broker call.

## Requirements

### Requirement: The console has its own loopback port

The application SHALL serve the console on a second port, separate from the MCP port, both taken
from configuration. Both ports SHALL bind a loopback address only. The application SHALL refuse to
start if either would bind a non-loopback or wildcard address.

#### Scenario: Both parts listen after startup

- **WHEN** the application starts with the configured MCP and console ports
- **THEN** the MCP endpoint answers on the MCP port and the console answers on the console port,
  each on the loopback address only

#### Scenario: A non-loopback console address is refused

- **WHEN** the console address is configured as a LAN address or `0.0.0.0`
- **THEN** the application refuses to start and names the offending setting

### Requirement: Each port serves only its own part

The MCP port SHALL serve only the MCP endpoint, behind the bearer token as today. The console port
SHALL serve only paths under `/console/` and a redirect from `/` to the console's home page. Every
other path SHALL be refused on each port. Every console path except the sign-in pages SHALL require
a signed-in session.

#### Scenario: MCP is not reachable on the console port

- **WHEN** a request for the MCP endpoint arrives on the console port, with or without a valid
  bearer token
- **THEN** it is refused and no MCP handler runs

#### Scenario: The console is not reachable on the MCP port

- **WHEN** a request for any `/console/` path arrives on the MCP port
- **THEN** it is refused

#### Scenario: A console page without a session leads to sign-in

- **WHEN** a request without a valid session asks for any console page other than sign-in
- **THEN** no page content is returned and the browser is sent to the sign-in page

#### Scenario: The console root leads to the reports

- **WHEN** a signed-in browser requests `/` on the console port
- **THEN** it is redirected to the console's home page, which links every report page

### Requirement: The console cannot reach the broker, trading or MCP

Nothing served by the console SHALL invoke the broker CLI, any trading path, or an MCP tool. This
SHALL be enforced by a test that fails the build when console code depends on them.

#### Scenario: A console dependency on the broker fails the build

- **WHEN** console code gains a dependency on the broker CLI client, the command guard or an MCP tool
  class
- **THEN** the safety test fails

### Requirement: The profile page shows the account and its sessions

`/console/profile` SHALL show the signed-in address, every active session with when it started and
when it was last used, and controls to end one session or all of them. Ending a session SHALL make
it unusable at once, on every device that held it. The profile SHALL NOT trigger any broker call.

#### Scenario: The sessions are listed

- **WHEN** the user is signed in on two devices and opens the profile on one
- **THEN** both sessions are listed, and the current one is marked

#### Scenario: Ending every session signs out everywhere

- **WHEN** the user ends all sessions
- **THEN** the next request from either device is sent to sign-in

### Requirement: The console shows how fresh the stored data is

The console SHALL show, for every ingested dataset, its cadence, the time of its last success, and
its last error with that error's time, read from the store. It SHALL offer no control that causes an
ingest. It SHALL let a signed-in user change each cadence through the settings flow that already
confirms changes with a code.

#### Scenario: Seeing a stale dataset

- **WHEN** the trade-history ingest has failed for the last thirty minutes
- **THEN** the console shows its last success thirty minutes ago and the error that followed
