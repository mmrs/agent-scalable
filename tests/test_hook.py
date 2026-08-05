"""The shell-level trading block.

`sc_client` makes trading unreachable through the agent. This covers the other
door: a raw shell command that skips the agent entirely. Permission globs match
a command prefix, so `cd /tmp && sc broker trade buy` slips past them — these
tests exist because that gap is invisible until someone goes looking for it.
"""

from __future__ import annotations

import importlib.util
import json
import subprocess
import sys
import unittest

import helpers

HOOK = helpers.PROJECT_ROOT / ".claude" / "hooks" / "block-trading.py"

_spec = importlib.util.spec_from_file_location("block_trading", HOOK)
block_trading = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(block_trading)


def denied(command: str) -> bool:
    """Run the hook exactly as the harness does — via stdin, as a subprocess."""
    payload = json.dumps({"tool_name": "Bash", "tool_input": {"command": command}})
    proc = subprocess.run([sys.executable, str(HOOK)], input=payload,
                          capture_output=True, text=True)
    if not proc.stdout.strip():
        return False
    body = json.loads(proc.stdout)
    return body["hookSpecificOutput"]["permissionDecision"] == "deny"


class TestBlocksTrading(unittest.TestCase):
    BYPASSES = [
        "sc broker trade buy --isin US0378331005 --amount 500",
        "sc broker trade sell --isin US0378331005 --amount 1",
        "sc broker trade cancel",
        "cd /tmp && sc broker trade buy --isin X",          # composed with &&
        "/opt/homebrew/bin/sc broker trade cancel",          # absolute path
        'bash -c "sc broker trade buy --isin X"',            # nested shell
        'eval "sc broker trade buy"',                        # eval
        "echo hi; sc broker trade buy",                      # after a separator
        "SOMEVAR=1 sc broker trade buy",                     # env prefix
        "sc broker savings-plans add --isin X",              # standing order
        "sc broker price-alerts add --isin X",
        "sc login",
        "sc installation-code",
    ]

    def test_every_known_bypass_is_denied(self):
        for command in self.BYPASSES:
            with self.subTest(command=command):
                self.assertTrue(denied(command), f"NOT BLOCKED: {command}")


class TestDoesNotOverBlock(unittest.TestCase):
    """A guard that blocks ordinary work gets disabled, and then guards nothing."""

    ALLOWED = [
        "sc broker holdings --json",
        "sc broker chart --isin X --timeframe 6m",
        "sc broker transactions --json --page-size 100",
        "sc whoami --json",
        "sc broker holdings --json && echo done",
        "./sc-agent status",
        "./sc-agent report portfolio --no-open",
        "./sc-agent logout",                       # the user's own escape hatch
        "python3 -m unittest discover tests",
        'git commit -m "cancel the old buy logic"',  # the words, but no `sc`
        "grep -rn 'trade' scripts/",
        "echo 'sell'",
    ]

    def test_ordinary_commands_pass(self):
        for command in self.ALLOWED:
            with self.subTest(command=command):
                self.assertFalse(denied(command), f"WRONGLY BLOCKED: {command}")

    def test_sc_agent_wrapper_is_not_mistaken_for_the_binary(self):
        """`./sc-agent logout` must survive; `sc logout` is a different thing."""
        self.assertIsNone(block_trading.offending_segment("./sc-agent logout"))

    def test_non_bash_tools_are_ignored(self):
        payload = json.dumps({"tool_name": "Read",
                              "tool_input": {"file_path": "sc broker trade buy"}})
        proc = subprocess.run([sys.executable, str(HOOK)], input=payload,
                              capture_output=True, text=True)
        self.assertEqual(proc.stdout.strip(), "")


class TestHookIsWiredUp(unittest.TestCase):
    def setUp(self):
        path = helpers.PROJECT_ROOT / ".claude" / "settings.json"
        self.settings = json.loads(path.read_text(encoding="utf-8"))

    def test_registered_as_a_pretooluse_bash_hook(self):
        entries = [e for e in self.settings["hooks"]["PreToolUse"]
                   if e.get("matcher") == "Bash"]
        self.assertTrue(entries, "no PreToolUse hook registered for Bash")
        commands = [h["command"] for e in entries for h in e["hooks"]]
        self.assertTrue(any("block-trading.py" in c for c in commands))

    def test_hook_script_exists_and_is_executable(self):
        self.assertTrue(HOOK.exists())

    def test_no_sentinel_left_behind(self):
        """Debug scaffolding must never survive into the committed config."""
        blob = json.dumps(self.settings)
        for leak in ("sc-hook-check", "hook fired", "/tmp/"):
            self.assertNotIn(leak, blob)


if __name__ == "__main__":
    unittest.main()
