"""The launchd agent is rendered from config — the interval has one source of
truth. These tests cover the rendering only; they never call launchctl."""

from __future__ import annotations

import re
import unittest

from helpers import config

import scheduler


class TestRender(unittest.TestCase):
    def setUp(self):
        self.cfg = config()

    def test_no_placeholders_survive(self):
        out = scheduler.render(self.cfg)
        self.assertNotIn("__PROJECT_DIR__", out)
        self.assertNotIn("__INTERVAL_SECONDS__", out)

    def test_interval_comes_from_config(self):
        out = scheduler.render(self.cfg)
        seconds = int(re.search(
            r"<key>StartInterval</key>\s*<integer>(\d+)</integer>", out).group(1))
        expected = int(float(self.cfg.get("monitor.interval_minutes")) * 60)
        self.assertEqual(seconds, expected)

    def test_interval_never_below_a_minute(self):
        # launchd rejects sub-60s intervals; the floor protects against a typo.
        self.assertGreaterEqual(scheduler.interval_seconds(self.cfg), 60)

    def test_project_dir_is_substituted(self):
        out = scheduler.render(self.cfg)
        self.assertIn(str(self.cfg.project_root), out)


if __name__ == "__main__":
    unittest.main()
