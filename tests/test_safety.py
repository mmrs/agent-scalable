"""The agent must not be able to trade, and must not be able to log in.

These are the tests that matter most. Everything else here produces a wrong
number; a failure in this file produces a wrong *action*.
"""

from __future__ import annotations

import json
import unittest

import helpers
from helpers import config, client

from broker import sc_client


class TestCannotTrade(unittest.TestCase):
    def test_every_trade_command_is_refused(self):
        c = client()
        for command in ("broker trade", "broker trade buy", "broker trade sell",
                        "broker trade cancel"):
            with self.subTest(command=command):
                with self.assertRaises(sc_client.ForbiddenCommand):
                    c.run(command, isin=helpers.AAPL, amount=100)

    def test_write_commands_are_refused(self):
        """Every command in safety.denied_commands beyond the trade/login
        cases above — the destructive/mutating ones, not the two additive
        reads (watchlist add, price-alerts add) the config deliberately
        allows; see test_additive_write_commands_are_allowed below."""
        c = client()
        for command in ("broker watchlist remove", "broker price-alerts remove",
                        "broker savings-plans add", "broker savings-plans remove"):
            with self.subTest(command=command):
                with self.assertRaises(sc_client.ForbiddenCommand):
                    c.run(command, isin=helpers.AAPL)

    def test_additive_write_commands_are_allowed(self):
        """`broker watchlist add` / `broker price-alerts add` are a deliberate
        exception, not an oversight: adding a ticker to the watchlist or
        setting a price alert isn't a trade and isn't destructive, unlike
        every other write command here — config/agent.toml's safety.
        allowed_commands lists them explicitly. This only asserts the
        config's own allow/deny boundary (a change here is a real change to
        [safety], which CLAUDE.md reserves for the user to make by hand) —
        it doesn't exercise a live/fixture call, which would need its own
        recorded fixture for a command this project never actually runs."""
        cfg = config()
        denied = set(cfg.get("safety.denied_commands"))
        allowed = set(cfg.get("safety.allowed_commands"))
        for command in ("broker watchlist add", "broker price-alerts add"):
            with self.subTest(command=command):
                self.assertNotIn(command, denied)
                self.assertIn(command, allowed)

    def test_unknown_command_is_refused(self):
        with self.assertRaises(sc_client.ForbiddenCommand):
            client().run("broker search")

    def test_refusal_happens_before_any_subprocess(self):
        """No `sc` binary is needed to be told no."""
        cfg = config()
        offline = sc_client.ScClient(cfg)  # no fixture dir → would really exec
        self.assertFalse(offline.offline)
        with self.assertRaises(sc_client.ForbiddenCommand):
            offline.run("broker trade buy", isin=helpers.AAPL)

    def test_denylist_wins_over_allowlist(self):
        """Adding a trade command to the allowlist must not be enough to enable it."""
        cfg = config()
        c = sc_client.ScClient(cfg, fixture_dir=helpers.FIXTURES)
        c._allowed = frozenset({*c._allowed, "broker trade buy", "login"})
        with self.assertRaises(sc_client.ForbiddenCommand):
            c.run("broker trade buy", isin=helpers.AAPL)
        with self.assertRaises(sc_client.SupervisedCommand):
            c.run("login")


class TestCannotAuthenticate(unittest.TestCase):
    def test_login_is_supervised(self):
        for command in ("login", "logout", "installation-code"):
            with self.subTest(command=command):
                with self.assertRaises(sc_client.SupervisedCommand) as ctx:
                    client().run(command)
                self.assertIn("supervised", str(ctx.exception).lower())

    def test_supervised_is_a_forbidden_command(self):
        """Callers catching ForbiddenCommand must also catch the auth case."""
        self.assertTrue(issubclass(sc_client.SupervisedCommand,
                                   sc_client.ForbiddenCommand))

    # Captured verbatim from `sc broker holdings --json` on 0.5.0 with no session.
    NO_SESSION = {
        "ok": False,
        "command": "broker.holdings",
        "error": {"code": "no_session", "message": "No active session. Run 'sc login'."},
        "hints": ["Run 'sc login' first to create a session."],
    }

    def test_expired_session_does_not_self_heal(self):
        """An auth failure tells the human what to run; it never runs it."""
        with self.assertRaises(sc_client.SessionExpired) as ctx:
            sc_client.ScClient._raise_for_envelope(
                "broker holdings", self.NO_SESSION, sc_client.EXIT_AUTH_OR_CONFIG)
        message = str(ctx.exception)
        self.assertIn("sc login --local-read-only", message)
        self.assertIn("will not attempt", message)

    def test_not_allowlisted_is_distinguished(self):
        envelope = {"ok": False, "error": {"code": "not_allowlisted",
                                           "message": "client is not allow-listed"}}
        with self.assertRaises(sc_client.NotAllowlisted):
            sc_client.ScClient._raise_for_envelope("broker holdings", envelope, 20)


class TestEnvelope(unittest.TestCase):
    """The CLI reports failure in the JSON body, not only in the exit code."""

    def test_failure_envelope_is_not_mistaken_for_data(self):
        """`sc` can exit 0 with ok:false — trusting the exit code alone would
        hand a failure payload to the signal engine as if it were holdings."""
        envelope = sc_client.ScClient._parse(
            "whoami", json.dumps(TestCannotAuthenticate.NO_SESSION), "", 0)
        self.assertIs(envelope["ok"], False)

    def test_success_envelope_unwraps_to_data(self):
        c = client()
        holdings = c.holdings()
        # The envelope is stripped; the per-command `result` wrapper is not —
        # normalize.body() handles that, and forgetting it is what made the
        # first live run report zero positions.
        self.assertNotIn("ok", holdings)
        self.assertIn("result", holdings)
        self.assertIn("items", holdings["result"])

    def test_non_json_output_is_a_clear_error(self):
        with self.assertRaises(sc_client.ScError) as ctx:
            sc_client.ScClient._parse("whoami", "command not found", "", 1)
        self.assertIn("JSON envelope", str(ctx.exception))

    def test_empty_output_reports_the_exit_code(self):
        with self.assertRaises(sc_client.ScError) as ctx:
            sc_client.ScClient._parse("whoami", "", "boom", 20)
        self.assertIn("20", str(ctx.exception))


class TestSafetyConfig(unittest.TestCase):
    def test_trading_is_off(self):
        self.assertFalse(config().get("safety.allow_trading"))

    def test_agent_is_in_monitor_mode(self):
        self.assertEqual(config().get("agent.mode"), "monitor")

    def test_auth_commands_are_on_the_denylist(self):
        denied = set(config().get("safety.denied_commands"))
        for command in ("login", "logout", "broker trade buy", "broker trade sell"):
            self.assertIn(command, denied)

    def test_never_auto_login_is_set(self):
        self.assertTrue(config().get("safety.never_auto_login"))

    def test_no_trade_command_in_allowlist(self):
        for command in config().get("safety.allowed_commands"):
            self.assertNotIn("trade", command)
            self.assertNotIn("login", command)


if __name__ == "__main__":
    unittest.main()
