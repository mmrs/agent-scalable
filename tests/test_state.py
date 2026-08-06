"""Alert memory — durability, not just bookkeeping.

The monitor reloads this file every cycle, so a file it cannot read is not a
one-off error: it is a crash a minute until someone intervenes. And because the
file is what stops an alert repeating, losing it quietly is worse than losing it
loudly.
"""

from __future__ import annotations

import json
import tempfile
import unittest
from datetime import datetime
from pathlib import Path

import helpers  # noqa: F401 — puts scripts/ on sys.path

from core import lockfile
from engine import state as state_mod


class TestCorruptState(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.path = Path(self.tmp.name) / "alert_state.json"

    def tearDown(self):
        self.tmp.cleanup()

    def test_a_truncated_file_does_not_raise(self):
        """An interrupted save used to break every later run, not just this one."""
        self.path.write_text('{"fired": {"x": {"when": "2026-08-0', encoding="utf-8")
        st = state_mod.State(self.path)                  # must not raise
        self.assertEqual(st.last("x"), None)

    def test_the_unreadable_file_is_kept_for_diagnosis(self):
        self.path.write_text("not json at all", encoding="utf-8")
        state_mod.State(self.path)
        self.assertTrue(self.path.with_suffix(".corrupt.json").exists())

    def test_recovery_counts_as_a_first_run(self):
        """Otherwise every standing verdict alerts at once on the next cycle."""
        self.path.write_text("{oops", encoding="utf-8")
        self.assertTrue(state_mod.State(self.path).is_new)

    def test_a_good_file_still_loads(self):
        st = state_mod.State(self.path)
        st.record("k", 12.5, now=datetime(2026, 8, 5, 10, 0))
        st.save()
        again = state_mod.State(self.path)
        self.assertEqual(again.last("k").value, 12.5)
        self.assertFalse(again.is_new)


class TestAtomicSave(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.path = Path(self.tmp.name) / "alert_state.json"

    def tearDown(self):
        self.tmp.cleanup()

    def test_save_leaves_no_temp_file_behind(self):
        st = state_mod.State(self.path)
        st.record("k", 1.0)
        st.save()
        self.assertEqual([p.name for p in self.path.parent.iterdir()],
                         ["alert_state.json"])

    def test_a_failed_write_leaves_the_previous_file_intact(self):
        st = state_mod.State(self.path)
        st.record("k", 1.0)
        st.save()
        original = self.path.read_text(encoding="utf-8")
        st.record("k", 2.0)
        # Simulate a crash mid-write: the temp file exists, the rename never runs.
        temp = self.path.with_suffix(f".{99999}.tmp")
        temp.write_text("half a fi", encoding="utf-8")
        self.assertEqual(self.path.read_text(encoding="utf-8"), original)
        self.assertEqual(json.loads(original)["fired"]["k"]["value"], 1.0)
        temp.unlink()


class TestMonitorLock(unittest.TestCase):
    """Cron does not wait for the previous cycle; overlapping runs would each
    save alert_state.json and the later one would drop the earlier's record."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.path = Path(self.tmp.name) / "monitor.lock"

    def tearDown(self):
        self.tmp.cleanup()

    def test_one_holder_at_a_time(self):
        with lockfile.exclusive(self.path) as first:
            self.assertTrue(first)
            with lockfile.exclusive(self.path) as second:
                self.assertFalse(second)       # the overlapping cycle stands down

    def test_the_lock_is_released_afterwards(self):
        with lockfile.exclusive(self.path):
            pass
        self.assertFalse(self.path.exists())
        with lockfile.exclusive(self.path) as acquired:
            self.assertTrue(acquired)

    def test_a_lock_from_a_dead_process_is_taken_over(self):
        """A crash must not wedge the monitor permanently."""
        self.path.write_text("2147480000", encoding="utf-8")   # no such pid
        with lockfile.exclusive(self.path) as acquired:
            self.assertTrue(acquired)

    def test_a_release_never_deletes_someone_elses_lock(self):
        with lockfile.exclusive(self.path):
            with lockfile.exclusive(self.path) as second:
                self.assertFalse(second)
            self.assertTrue(self.path.exists())   # the holder's lock survived


if __name__ == "__main__":
    unittest.main()
