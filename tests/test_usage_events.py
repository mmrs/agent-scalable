"""The usage event log + per-day rollup — recording gates and aggregation."""

from __future__ import annotations

import json
import unittest

import helpers

from core import config as config_mod
from core import usage_events


class UsageBase(unittest.TestCase):
    def setUp(self):
        # reload so record()'s cached Config is this instance; data_dir is the
        # test sandbox (helpers sets SC_AGENT_DATA_DIR before anything loads).
        self.cfg = config_mod.load(reload=True)
        self._clear()
        usage_events.set_feature(None)

    def tearDown(self):
        usage_events.set_feature(None)
        self._clear()

    def _clear(self):
        path = usage_events._events_path(self.cfg)
        if path.exists():
            path.unlink()

    def _events(self):
        path = usage_events._events_path(self.cfg)
        if not path.exists():
            return []
        return [json.loads(l) for l in path.read_text(encoding="utf-8").splitlines() if l.strip()]


class TestRecordingGate(UsageBase):
    def test_nothing_recorded_without_a_feature(self):
        usage_events.record("cli", "broker holdings")
        self.assertEqual(self._events(), [])

    def test_records_once_a_feature_is_set(self):
        usage_events.set_feature("status")
        usage_events.record("cli", "broker holdings", offline=True)
        events = self._events()
        self.assertEqual(len(events), 1)
        self.assertEqual(events[0]["feature"], "status")
        self.assertEqual(events[0]["kind"], "cli")
        self.assertEqual(events[0]["name"], "broker holdings")
        self.assertTrue(events[0]["offline"])

    def test_track_off_disables_recording(self):
        self.cfg._raw["usage"]["track"] = False
        usage_events.set_feature("status")
        usage_events.record("cli", "broker holdings")
        self.assertEqual(self._events(), [])

    def test_prune_drops_days_past_retention(self):
        """The log gains thousands of lines a day and had no limit at all."""
        from datetime import datetime, timedelta

        path = usage_events._events_path(self.cfg)
        old = (datetime.now() - timedelta(days=400)).isoformat(timespec="seconds")
        new = datetime.now().isoformat(timespec="seconds")
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(
            json.dumps({"at": old, "feature": "monitor", "kind": "cli", "name": "x"}) + "\n"
            + json.dumps({"at": new, "feature": "monitor", "kind": "cli", "name": "y"}) + "\n",
            encoding="utf-8")
        self.assertEqual(usage_events.prune(self.cfg), 1)
        kept = [json.loads(line) for line in
                path.read_text(encoding="utf-8").splitlines() if line.strip()]
        self.assertEqual([e["name"] for e in kept], ["y"])

    def test_prune_keeps_everything_when_retention_is_zero(self):
        from datetime import datetime, timedelta

        self.cfg._raw["usage"]["retention_days"] = 0
        path = usage_events._events_path(self.cfg)
        old = (datetime.now() - timedelta(days=400)).isoformat(timespec="seconds")
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps({"at": old, "kind": "cli", "name": "x"}) + "\n",
                        encoding="utf-8")
        self.assertEqual(usage_events.prune(self.cfg), 0)
        self.assertIn("x", path.read_text(encoding="utf-8"))

    def test_explicit_feature_overrides_ambient(self):
        usage_events.record("http", "sendMessage", feature="alerts")
        events = self._events()
        self.assertEqual(len(events), 1)
        self.assertEqual(events[0]["feature"], "alerts")

    def test_none_valued_fields_are_dropped(self):
        usage_events.set_feature("bot")
        usage_events.record("api", "claude", tokens_in=10, cost_usd=None)
        rec = self._events()[0]
        self.assertEqual(rec["tokens_in"], 10)
        self.assertNotIn("cost_usd", rec)


class TestRollup(UsageBase):
    def test_groups_by_day_with_totals_and_per_feature(self):
        usage_events.set_feature("bot")
        usage_events.record("api", "claude-sonnet",
                            tokens_in=1200, tokens_out=340, cost_usd=0.0123)
        usage_events.record("http", "sendMessage")
        usage_events.set_feature("monitor")
        usage_events.record("cli", "broker overview")
        usage_events.record("http", "sendMessage")

        report = usage_events.rollup(self.cfg)
        self.assertEqual(len(report["days"]), 1)
        day = next(iter(report["days"].values()))

        totals = day["totals"]
        self.assertEqual(totals["api"], 1)
        self.assertEqual(totals["cli"], 1)
        self.assertEqual(totals["http"], 2)
        self.assertEqual(totals["tokens_in"], 1200)
        self.assertEqual(totals["tokens_out"], 340)
        self.assertEqual(totals["cost_usd"], 0.0123)

        self.assertEqual(day["by_feature"]["bot"]["api"], 1)
        self.assertEqual(day["by_feature"]["bot"]["http"], 1)
        self.assertEqual(day["by_feature"]["bot"]["tokens_out"], 340)
        self.assertEqual(day["by_feature"]["monitor"]["cli"], 1)
        self.assertEqual(day["by_feature"]["monitor"]["http"], 1)
        self.assertEqual(day["by_feature"]["monitor"]["tokens_in"], 0)

    def test_empty_log_rolls_up_to_no_days(self):
        self.assertEqual(usage_events.rollup(self.cfg)["days"], {})

    def test_write_stats_persists_json(self):
        usage_events.set_feature("status")
        usage_events.record("cli", "broker holdings")
        path = usage_events.write_stats(self.cfg, usage_events.rollup(self.cfg))
        self.assertTrue(path.exists())
        self.assertIn("days", json.loads(path.read_text(encoding="utf-8")))


class TestClientIntegration(UsageBase):
    def test_sc_read_is_recorded_under_the_running_feature(self):
        usage_events.set_feature("status")
        helpers.client(self.cfg).run("broker holdings")
        events = [e for e in self._events() if e["kind"] == "cli"]
        self.assertTrue(events)
        self.assertEqual(events[-1]["name"], "broker holdings")
        self.assertEqual(events[-1]["feature"], "status")

    def test_forbidden_command_is_not_recorded(self):
        usage_events.set_feature("status")
        with self.assertRaises(Exception):
            helpers.client(self.cfg).run("broker trade buy", isin=helpers.AAPL)
        self.assertEqual([e for e in self._events() if e["kind"] == "cli"], [])


if __name__ == "__main__":
    unittest.main()
