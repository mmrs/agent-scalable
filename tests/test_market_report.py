"""market_report.py — headless-Claude command construction and the
success/failure checks around it. The subprocess call itself is always
mocked here, same policy chat_backends.ClaudeBackend implies (it has no
direct subprocess-mocking tests either — telegram_bot.py's own tests inject
a fake backend instead); a real invocation is a live/manual check, not
something to run from the test suite."""

from __future__ import annotations

import json
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import helpers

from reports import market_report


class TestCommand(unittest.TestCase):
    """_command() wraps the real claude invocation in `/bin/bash -ilc "source
    ~/.bashrc; exec ..."` (the same PATH fix services.py uses for cron/the
    resident bot — a plain subprocess call otherwise inherits whatever PATH
    the *calling* shell had, and Homebrew's `claude` only lands on PATH via
    an interactive shell's ~/.bashrc), so the actual claude command lives
    inside cmd[2] as one shell-quoted string, not as separate list elements."""

    def test_wrapped_in_an_interactive_login_shell(self):
        cfg = helpers.config()
        cmd = market_report._command(cfg)
        self.assertEqual(cmd[:2], ["/bin/bash", "-ilc"])
        self.assertIn("source ~/.bashrc", cmd[2])
        self.assertIn("exec ", cmd[2])

    def test_includes_model_and_output_format(self):
        cfg = helpers.config()
        inner = market_report._command(cfg)[2]
        self.assertIn(str(cfg.get("chat.claude.command")), inner)
        self.assertIn("--model", inner)
        self.assertIn(str(cfg.get("chat.model")), inner)
        self.assertIn("--output-format", inner)
        self.assertIn("json", inner)

    def test_prompt_names_the_skill_and_skips_delivery(self):
        cfg = helpers.config()
        inner = market_report._command(cfg)[2]
        self.assertIn("/market-report", inner)
        self.assertIn("output/", inner)

    def test_extra_args_are_appended_last(self):
        cfg = helpers.config()
        inner = market_report._command(cfg)[2]
        extra = cfg.get("report.market.extra_args")
        self.assertTrue(inner.endswith(str(extra[-1])),
                        f"expected {extra[-1]!r} last in: {inner!r}")


class TestGenerate(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)
        self.cfg = helpers.config()
        self.cfg._raw["report"]["output_dir"] = str(self.dir)

    def tearDown(self):
        self.tmp.cleanup()

    def _envelope(self, text="Wrote output/x.html"):
        return json.dumps({"result": text, "usage": {"input_tokens": 10,
                          "output_tokens": 20}, "total_cost_usd": 0.01, "num_turns": 3})

    def test_offline_refuses_without_touching_the_subprocess(self):
        with mock.patch("reports.market_report.subprocess.run") as run:
            with self.assertRaises(market_report.MarketReportError) as ctx:
                market_report.generate(self.cfg, offline=True)
        run.assert_not_called()
        self.assertIn("offline", str(ctx.exception).lower())

    def test_missing_claude_binary_raises_clear_error(self):
        with mock.patch("reports.market_report.subprocess.run", side_effect=FileNotFoundError):
            with self.assertRaises(market_report.MarketReportError) as ctx:
                market_report.generate(self.cfg)
        self.assertIn("PATH", str(ctx.exception))

    def test_timeout_raises_clear_error(self):
        with mock.patch("reports.market_report.subprocess.run",
                        side_effect=subprocess.TimeoutExpired(cmd="claude", timeout=300)):
            with self.assertRaises(market_report.MarketReportError) as ctx:
                market_report.generate(self.cfg)
        self.assertIn("300", str(ctx.exception))

    def test_success_returns_the_new_file_and_records_usage(self):
        (self.dir / "20260101 - Daily Stock Report.html").write_text("old", encoding="utf-8")
        # A distinct, newer file — same-day reruns overwrite the same name,
        # so latest_report() alone can't prove freshness; generate() checks
        # mtime, which a brand-new file with a later date also satisfies.
        def fake_run(*a, **k):
            (self.dir / "20260201 - Daily Stock Report.html").write_text("new", encoding="utf-8")
            return mock.MagicMock(returncode=0, stdout=self._envelope(), stderr="")
        with mock.patch("reports.market_report.subprocess.run", side_effect=fake_run), \
             mock.patch("reports.market_report.usage_events.record") as record:
            path = market_report.generate(self.cfg)
        self.assertEqual(path.name, "20260201 - Daily Stock Report.html")
        record.assert_called_once()
        self.assertEqual(record.call_args[0][0], "api")

    def test_no_new_file_is_an_error_even_on_exit_zero(self):
        with mock.patch("reports.market_report.subprocess.run",
                        return_value=mock.MagicMock(returncode=0, stdout=self._envelope(),
                                                    stderr="")):
            with self.assertRaises(market_report.MarketReportError) as ctx:
                market_report.generate(self.cfg)
        self.assertIn("no market report file appeared", str(ctx.exception).lower())

    def test_same_day_rerun_that_writes_nothing_is_an_error(self):
        """A same-day rerun overwrites the *same* filename, so a bare "does a
        file exist" check would miss a claude run that reported success but
        never actually touched the file — this is the mtime-comparison path."""
        existing = self.dir / "20260101 - Daily Stock Report.html"
        existing.write_text("old", encoding="utf-8")
        with mock.patch("reports.market_report.subprocess.run",
                        return_value=mock.MagicMock(returncode=0, stdout=self._envelope(),
                                                    stderr="")):
            with self.assertRaises(market_report.MarketReportError) as ctx:
                market_report.generate(self.cfg)
        self.assertIn("wasn't actually rewritten", str(ctx.exception))

    def test_nonzero_exit_with_no_text_raises_with_stderr_detail(self):
        with mock.patch("reports.market_report.subprocess.run",
                        return_value=mock.MagicMock(returncode=1, stdout="",
                                                    stderr="boom")):
            with self.assertRaises(market_report.MarketReportError) as ctx:
                market_report.generate(self.cfg)
        self.assertIn("boom", str(ctx.exception))


if __name__ == "__main__":
    unittest.main()
