#!/usr/bin/env python3
"""The block-trading hook, in Antigravity CLI's dialect.

The matching logic is `hooks/block-trading.py`'s, imported from there — one regex, two
CLIs. This file only translates the contract: agy hands a PreToolUse hook
`{"toolCall": {"name": ..., "args": {...}}}` on stdin, the shell tool is `run_command` with its
command line under `args.CommandLine`, and a verdict is `{"decision": "deny", "reason": ...}`.

A hook denial leaves agy's envelope clean — exit 0, no `denied_actions` — so this also appends the
tool's name to the file named by AGENT_DENIAL_LOG, which the agent reads after the run. Without
that line a refused trade attempt would be indistinguishable from a clean answer.

Written into the chat child's own root by the agent; __SOURCE__ is substituted with the absolute
path of the shared hook at that moment. Fails closed: anything unparseable is denied.
"""
from __future__ import annotations

import importlib.util
import json
import os
import sys

SOURCE = "__SOURCE__"
SHELL_TOOL = "run_command"


def load_matcher():
    """The shared matcher, or None when it cannot be loaded.

    None is a denial, not a pass: SOURCE is an absolute path written at prepare() time, and if
    the file has moved or been renamed since, this hook is the only thing standing between the
    model and a trade. Raising here exited non-zero with a traceback and no verdict, which the
    CLI reads as a non-blocking error — the layer silently absent while prepare() said ready.
    """
    try:
        spec = importlib.util.spec_from_file_location("block_trading", SOURCE)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        return module
    except (OSError, ImportError, SyntaxError, AttributeError):
        return None


def record(tool: str) -> None:
    """Appends to the denial log, and never lets a failure there cost the verdict.

    Every deny path records before it answers. An exception escaping here would leave main()
    exiting on a traceback with nothing on stdout, which the CLI reads as a non-blocking error —
    so an unwritable log would turn a refused trade into an allowed one. The line is worth
    losing; the denial is not.
    """
    path = os.environ.get("AGENT_DENIAL_LOG")
    if not path:
        return
    try:
        with open(path, "a", encoding="utf-8") as denials:
            denials.write(tool + "\n")
    except OSError:
        pass


def verdict(decision: str, reason: str | None = None) -> int:
    out = {"decision": decision}
    if reason:
        out["reason"] = reason
    json.dump(out, sys.stdout)
    return 0


def abstain() -> int:
    """No verdict at all, which is what `hooks/block-trading.py` answers for a tool it does not judge.

    Defensive rather than live: the hook is registered against `run_command` alone, so nothing
    else reaches it. It matters if that matcher is ever widened — an explicit allow is an opinion
    this hook has no grounds for, and one a CLI may read as a grant that skips `permissions.allow`.
    """
    return 0


def main() -> int:
    try:
        payload = json.load(sys.stdin)
        call = payload.get("toolCall") or {}
        name = call.get("name")
        args = call.get("args") or {}
    except (json.JSONDecodeError, ValueError, AttributeError):
        record("unparseable-tool-call")
        return verdict("deny", "Blocked: the tool call could not be read, so it is refused.")
    if name != SHELL_TOOL:
        return abstain()
    command = args.get("CommandLine")
    if not isinstance(command, str):
        record(SHELL_TOOL)
        return verdict("deny", "Blocked: a shell command without a readable command line.")
    matcher = load_matcher()
    if matcher is None:
        record(SHELL_TOOL)
        return verdict("deny", "Blocked: the trading check could not be loaded, so the "
                               "command is refused. " + SOURCE + " is missing or unreadable.")
    hit = matcher.offending_segment(command)
    if hit:
        record(SHELL_TOOL)
        return verdict("deny", f"{matcher.REASON}\n\nRefused: {hit[:200]}")
    return verdict("allow")


if __name__ == "__main__":
    sys.exit(main())
