"""Session/agent mode detection — the badge stamped on every artifact.

The rule these tests protect: the mode shown is the mode that was *checked*.
UNKNOWN is never quietly upgraded to READ-ONLY, and the two very different
reasons for UNKNOWN — "the CLI has nothing to say about scope" and "the check
itself failed" — are never given the same words.
"""

from __future__ import annotations

import unittest

import helpers
from helpers import config

from broker import mode
from broker.sc_client import ScError


class FakeClient:
    """Stands in for ScClient: `detect` only ever calls whoami() and reads offline."""

    def __init__(self, payload=None, error=None, offline=False):
        self.payload = payload if payload is not None else {}
        self.error = error
        self.offline = offline

    def whoami(self):
        if self.error:
            raise self.error
        return self.payload


def detect(payload=None, *, error=None, offline=False):
    return mode.detect(config(), FakeClient(payload, error, offline))


class TestSessionDetection(unittest.TestCase):
    def test_read_only_flag_is_believed(self):
        status = detect({"readOnly": True})
        self.assertIs(status.session, mode.SessionMode.READ_ONLY)
        self.assertIsNone(status.warning)
        self.assertTrue(status.ok)

    def test_write_scope_is_read_write(self):
        status = detect({"scopes": ["broker.read", "broker.trade"]})
        self.assertIs(status.session, mode.SessionMode.READ_WRITE)
        self.assertIn("READ-WRITE", status.warning)

    def test_person_details_only_yields_unknown(self):
        """The real `sc` 0.5.0 shape: whoami carries no scope information."""
        status = detect({"result": {"personOverview": {"id": "x", "locale": "en_DE"}}})
        self.assertIs(status.session, mode.SessionMode.UNKNOWN)
        self.assertEqual(status.detail, mode.NO_SCOPE_REPORTED)

    def test_unknown_is_never_upgraded_to_read_only(self):
        self.assertIsNot(detect({}).session, mode.SessionMode.READ_ONLY)


class TestUnknownWording(unittest.TestCase):
    """Two causes, two messages — an amber badge that never clears must at least
    say why, or it trains the eye to skip it."""

    def test_missing_scope_names_the_cli_not_a_failure(self):
        warning = detect({"result": {"personOverview": {"id": "x"}}}).warning
        self.assertIn("does not report session scope", warning)
        self.assertIn("allow-list", warning)
        self.assertNotIn("could not confirm", warning)

    def test_a_failed_check_keeps_the_cautious_wording(self):
        warning = detect(error=ScError("boom")).warning
        self.assertIn("could not confirm", warning)
        self.assertNotIn("does not report session scope", warning)

    def test_both_still_fail_the_safety_check(self):
        """Wording changed; the verdict did not. Neither counts as confirmed."""
        self.assertFalse(detect({"result": {"personOverview": {"id": "x"}}}).ok)
        self.assertFalse(detect(error=ScError("boom")).ok)


class TestRenderings(unittest.TestCase):
    def test_telegram_keeps_session_and_agent_on_separate_lines(self):
        lines = detect({"readOnly": True}).telegram().splitlines()
        self.assertIn("CLI session:", lines[0])
        self.assertIn("Agent mode:", lines[1])

    def test_fixture_mode_is_disclosed_on_every_surface(self):
        status = detect({"readOnly": True}, offline=True)
        self.assertIn("FIXTURE", status.console())
        self.assertIn("fixtures", status.telegram())
        self.assertIn("fixture", status.html_badges())


if __name__ == "__main__":
    unittest.main()
