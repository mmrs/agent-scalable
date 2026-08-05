# Safety Model

The agent is designed so that **trading is impossible by construction**, not merely
by convention. Multiple independent layers must all fail simultaneously for any
write operation to reach the broker.

---

## The trust chain

### Layer 1 — Broker CLI flag

`sc login --local-read-only` tells the Scalable Capital CLI itself to reject all
write operations. This constraint lives outside this project entirely.

### Layer 2 — Broker configuration

`[trade_controls]` in `~/.config/scalable-cli/config.toml` can enforce read-only
at the CLI configuration level, independently of the login flag.

### Layer 3 — `sc_client.py` allowlist and denylist

`scripts/broker/sc_client.py` is the only module that shells out to `sc`. Before spawning
any subprocess it checks the requested command against two lists in `config/agent.toml`:

- `denied_commands` — checked first; takes precedence unconditionally. `broker trade`,
  `login`, `logout`, and others appear here.
- `allowed_commands` — only commands on this list may proceed. Everything not listed
  is rejected before a process is ever created.

The two-list design matters: adding a write command to `allowed_commands` by accident
is not enough to enable it if it is already in `denied_commands`. The deny side wins.

### Layer 4 — Claude Code hooks

`.claude/hooks/block-trading.py` is a `PreToolUse` hook that runs before every Bash
tool call inside the Claude Code session. It rejects any shell command that invokes
`sc` with a trading or authentication verb — including when composed with `cd &&`,
wrapped in `bash -c`, produced by `eval`, or called by absolute path. It also rejects
`sc login` and `sc installation-code`.

`.claude/settings.json` reinforces this at the harness level.

---

## Login is deliberately asymmetric

**Logging in** grants a brokerage session and is never initiated by the agent — not
for setup, not to recover from an expired session, not ever. When a session has
expired the agent prints the command to run and stops:

```
sc login --local-read-only
```

**Logging out** only ever reduces access. It is always available to the user via
`./sc-agent logout`. It is never called automatically, never called as cleanup, and
never called as a side effect of anything else.

---

## The agent never invents data

Every number shown to the user comes from `scripts/` reading the broker's own
output. The agent does not estimate, interpolate or fill gaps with plausible values.
If data is missing, it says so.

---

## Mode badge

Every command output and every alert includes a badge showing:

- **SC SESSION** — `READ-ONLY` (green), `READ-WRITE` (yellow), `NO SESSION` (red),
  or `UNKNOWN` (yellow)
- **AGENT** — `MONITOR` (the only implemented mode)

When the mode cannot be determined, the badge reads `UNKNOWN` — never the reassuring
answer. `on_mode_mismatch = "warn"` keeps the agent running with a yellow badge;
`"abort"` stops it outright.

---

## What the safety config covers

```toml
[safety]
allow_trading       = false    # master gate (no trading path exists regardless)
require_read_only   = true     # warn or abort if session is not read-only
on_mode_mismatch    = "warn"

denied_commands = [
  "login", "logout", "installation-code",
  "broker trade", "broker trade buy", "broker trade sell", "broker trade cancel",
  "broker watchlist remove", "broker price-alerts remove",
  "broker savings-plans add", "broker savings-plans remove",
]

allowed_commands = [
  "capabilities", "whoami",
  "broker overview", "broker holdings", "broker watchlist",
  "broker quote", "broker chart", "broker transactions", "broker cash-breakdown",
]
```

These settings are off-limits to the `/instruct` skill and to any automated process.
Only the user may change them, by hand, deliberately.
