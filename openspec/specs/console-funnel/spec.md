# console-funnel Specification

## Purpose
Publishes the console at the machine's permanent Tailscale address, reachable from any browser with
no VPN on the visitor's side, while nothing else on the machine becomes public.

## Requirements

### Requirement: Funnel publishes the console port and nothing else

The machine's Funnel configuration SHALL forward public HTTPS on its Tailscale hostname to the
console port only. It SHALL NOT forward to the MCP port, or to any other local service. TLS SHALL
terminate on this machine. The configuration SHALL be shipped in the repository and applied by the
host installer, which SHALL report drift.

#### Scenario: The console is reachable from the internet

- **WHEN** a browser off the tailnet opens the machine's Funnel address
- **THEN** it reaches the console's sign-in page over HTTPS

#### Scenario: MCP is not reachable through Funnel

- **WHEN** a request for `/mcp` arrives through Funnel
- **THEN** it is refused, because Funnel forwards to the console port, which refuses `/mcp`

#### Scenario: Drift is reported

- **WHEN** the live Funnel configuration differs from the shipped one
- **THEN** the host installer's check names the difference

### Requirement: The address is permanent

The public address SHALL NOT change across application restarts, deploys, or machine reboots.
Links to console pages sent earlier SHALL keep working.

#### Scenario: A reboot keeps the address

- **WHEN** the machine reboots and the application starts again
- **THEN** the console answers at the same address as before
