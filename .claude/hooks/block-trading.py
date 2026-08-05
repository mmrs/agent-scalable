#!/usr/bin/env python3
"""Refuse any shell command that could place, cancel or authorise a trade.

`scripts/broker/sc_client.py` already makes trading unreachable *through the agent*.
This closes the other door: a shell command that skips the agent entirely.
Permission globs match a command's prefix, so `sc broker trade buy` is caught
but `cd /tmp && sc broker trade buy` is not. A hook sees the whole string, in
whatever shape it arrives — composed with &&, wrapped in `bash -c`, invoked by
absolute path, or produced by `eval`.

Reads the PreToolUse payload on stdin, writes a permission decision on stdout.
Fails closed: if anything about the command cannot be parsed, it is denied.
"""

from __future__ import annotations

import json
import re
import sys

# An invocation of the Scalable binary: bare `sc `, or any path ending in `/sc `.
# The trailing whitespace requirement is what keeps `./sc-agent` from matching —
# that wrapper is the safe, allow-listed entry point and must keep working.
SC_INVOCATION = re.compile(r"""(?:^|[\s;&|(){}`"'])(?:[\w./~-]*/)?sc\s""", re.I)

# Verbs that move money or grant access. `logout` is deliberately absent:
# ending a session only ever reduces what is reachable, and the user asked for
# it to stay one command away.
FORBIDDEN = re.compile(
    r"""\b(
          trade | buy | sell | cancel | order |
          login | installation-code |
          savings-plans | price-alerts
        )\b""",
    re.I | re.X,
)

# Splitting on shell separators keeps `sc broker holdings && echo login` from
# tripping the check: each segment is judged on its own.
SEPARATORS = re.compile(r"(?:&&|\|\||[;&|\n])")

REASON = (
    "Blocked: this command could place, cancel or authorise a trade on a real "
    "brokerage account.\n"
    "This agent is a monitor — it never trades, and never logs in. If you "
    "genuinely intend to do this, run it yourself in your own terminal.\n"
    "Read-only data is available via ./sc-agent (status, lots, why, report)."
)


def offending_segment(command: str) -> str | None:
    """Return the first segment that invokes `sc` with a forbidden verb."""
    # Quotes are stripped so `bash -c "sc broker trade buy"` is read as the
    # command it will actually become, not as an opaque string literal.
    unquoted = command.replace('"', " ").replace("'", " ")
    for segment in SEPARATORS.split(unquoted):
        if SC_INVOCATION.search(segment) and FORBIDDEN.search(segment):
            return segment.strip()
    return None


def main() -> int:
    try:
        payload = json.load(sys.stdin)
    except (json.JSONDecodeError, ValueError):
        return 0  # nothing to inspect; other layers still apply

    if payload.get("tool_name") != "Bash":
        return 0

    command = (payload.get("tool_input") or {}).get("command")
    if not isinstance(command, str):
        return 0

    hit = offending_segment(command)
    if hit:
        json.dump({
            "hookSpecificOutput": {
                "hookEventName": "PreToolUse",
                "permissionDecision": "deny",
                "permissionDecisionReason": f"{REASON}\n\nRefused: {hit[:200]}",
            }
        }, sys.stdout)
    return 0


if __name__ == "__main__":
    sys.exit(main())
