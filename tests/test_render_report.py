"""render_report.py — just the report-locating helper (latest_report /
_format_to_glob). The rendering pipeline itself is exercised indirectly via
manual/live checks, not unit tests, matching how this module was tested
before (there was no dedicated test file at all)."""

from __future__ import annotations

import tempfile
import unittest
from pathlib import Path

import helpers

from reports import render_report


class TestFormatToGlob(unittest.TestCase):
    def test_collapses_consecutive_directives_to_one_star(self):
        self.assertEqual(
            render_report._format_to_glob("%Y%m%d - Portfolio Brief.html"),
            "* - Portfolio Brief.html")

    def test_leaves_literal_text_untouched(self):
        self.assertEqual(
            render_report._format_to_glob("Daily Stock Report.html"),
            "Daily Stock Report.html")


class TestLatestReport(unittest.TestCase):
    """Mutates cfg._raw["report"]["output_dir"] on the real shipped config,
    the same pattern the rest of this suite uses (e.g. cfg._raw.setdefault
    ("chat", {})["enabled"] = False) rather than appending a second [report]
    table via helpers.config(extra=...) — [report] is a plain table, not an
    array-of-tables like [[instrument]], so a duplicate would be a TOML
    parse error, not a harmless override."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)
        self.cfg = helpers.config()
        self.cfg._raw["report"]["output_dir"] = str(self.dir)

    def tearDown(self):
        self.tmp.cleanup()

    def test_none_when_output_dir_absent(self):
        self.cfg._raw["report"]["output_dir"] = str(self.dir / "does-not-exist")
        self.assertIsNone(render_report.latest_report(self.cfg, "report.filename_format"))

    def test_none_when_no_file_matches(self):
        self.assertIsNone(render_report.latest_report(self.cfg, "report.filename_format"))

    def test_finds_the_one_match(self):
        (self.dir / "20260101 - Portfolio Brief.html").write_text("x", encoding="utf-8")
        found = render_report.latest_report(self.cfg, "report.filename_format")
        self.assertEqual(found.name, "20260101 - Portfolio Brief.html")

    def test_picks_the_newest_by_name_when_several_exist(self):
        (self.dir / "20260101 - Portfolio Brief.html").write_text("x", encoding="utf-8")
        (self.dir / "20260301 - Portfolio Brief.html").write_text("x", encoding="utf-8")
        (self.dir / "20260201 - Portfolio Brief.html").write_text("x", encoding="utf-8")
        found = render_report.latest_report(self.cfg, "report.filename_format")
        self.assertEqual(found.name, "20260301 - Portfolio Brief.html")

    def test_does_not_match_a_different_report_type(self):
        (self.dir / "20260101 - Daily Stock Report.html").write_text("x", encoding="utf-8")
        self.assertIsNone(render_report.latest_report(self.cfg, "report.filename_format"))


if __name__ == "__main__":
    unittest.main()
