#!/usr/bin/env python3
"""Refuse any shell command that could place, cancel or authorise a trade.

`broker/client/ScClient` and its `CommandGuard` already make trading unreachable *through
the agent*. This closes the other door: a shell command that skips the agent entirely.
Permission globs match a command's prefix, so `sc broker trade buy` is caught
but `cd /tmp && sc broker trade buy` is not. A hook sees the whole string, in
whatever shape it arrives — composed with &&, wrapped in `bash -c`, invoked by
absolute path, or produced by `eval`.

Reads the PreToolUse payload on stdin, writes a permission decision on stdout.
Fails closed: a payload that cannot be read, or a Bash call whose command line is not a
string, is denied rather than waved through. The agy port does the same.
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
    "Read-only data is available through the mcp__scalable__* tools."
)


# The binary held in a variable, then run as `$x ...`.
SC_ASSIGNED = re.compile(r"""=["']?(?:[\w./~-]*/)?sc(?![\w./-])""", re.I)
VARIABLE_BROKER = re.compile(r"\$\{?\w+\}?[\"']?\s+broker\b", re.I)


def offending_segment(command: str) -> str | None:
    """Return the first segment that invokes `sc` with a forbidden verb."""
    # A backslash-newline is one line to the shell.
    joined = command.replace("\\\n", "")
    # Quotes are read twice: as spaces, so `bash -c "..."` shows its command, and
    # as nothing (with backslashes), so a verb split by them is one word again.
    spaced = joined.replace('"', " ").replace("'", " ")
    glued = joined.replace('"', "").replace("'", "").replace("\\", "")
    for reading in (spaced, glued):
        for segment in SEPARATORS.split(reading):
            if FORBIDDEN.search(segment) and (
                SC_INVOCATION.search(segment) or VARIABLE_BROKER.search(segment)
            ):
                return segment.strip()
    if "$" in joined and SC_ASSIGNED.search(joined) and FORBIDDEN.search(glued):
        return joined.strip()
    return None


def deny(reason: str) -> int:
    json.dump({
        "hookSpecificOutput": {
            "hookEventName": "PreToolUse",
            "permissionDecision": "deny",
            "permissionDecisionReason": reason,
        }
    }, sys.stdout)
    return 0


def main() -> int:
    try:
        payload = json.load(sys.stdin)
    except (json.JSONDecodeError, ValueError, AttributeError):
        return deny("Blocked: the tool call could not be read, so it is refused.")

    if not isinstance(payload, dict):
        return deny("Blocked: the tool call could not be read, so it is refused.")

    # Every other tool passes: this hook judges shell commands and nothing else.
    if payload.get("tool_name") != "Bash":
        return 0

    # isinstance, not `or {}`: a tool_input that is a string or a list has a .get()
    # only in the sense that it does not, and the AttributeError escaped main() —
    # exit 1, which the CLI reads as a non-blocking error and runs the command anyway.
    tool_input = payload.get("tool_input")
    if not isinstance(tool_input, dict):
        return deny("Blocked: a shell command whose input could not be read.")

    command = tool_input.get("command")
    if not isinstance(command, str):
        return deny("Blocked: a shell command without a readable command line.")

    hit = offending_segment(command)
    if hit:
        return deny(f"{REASON}\n\nRefused: {hit[:200]}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
