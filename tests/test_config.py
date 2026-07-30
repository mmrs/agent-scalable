"""agent.toml is the single source of truth — these tests enforce that claim."""

from __future__ import annotations

import re
import tempfile
import unittest
from pathlib import Path

import helpers
from helpers import PROJECT_ROOT, config

import config as config_mod
from config import ConfigError


class TestSingleSourceOfTruth(unittest.TestCase):
    def test_no_threshold_literals_in_the_engine(self):
        """No module may hardcode a percentage that decides a signal.

        Catches the regression where someone "just defaults" a threshold in
        code and the config file quietly stops being authoritative.
        """
        suspicious = re.compile(
            r"(threshold|cooldown|min_abs|step_pct|max_age|interval|"
            r"escalate)\w*\s*(=|,)\s*-?\d+(\.\d+)?"
        )
        # Text inside strings and comments is documentation, not a tunable.
        strings = re.compile(r"""(['"]).*?\1""")
        offenders: list[str] = []
        for path in (PROJECT_ROOT / "scripts").glob("*.py"):
            for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
                code = strings.sub("''", line.split("#")[0]).strip()
                if not code or "None" in code:
                    continue  # `threshold: float | None = None` is a declaration
                if suspicious.search(code):
                    offenders.append(f"{path.name}:{number}: {line.strip()}")
        self.assertEqual(offenders, [], "hardcoded tunables found:\n" + "\n".join(offenders))

    def test_missing_key_raises_rather_than_defaults(self):
        cfg = config()
        with self.assertRaises(ConfigError):
            cfg.get("rules.lot_gain.does_not_exist")
        with self.assertRaises(ConfigError):
            cfg.rule("lot_gain").get("does_not_exist")

    def test_every_implemented_rule_is_configured(self):
        cfg = config()
        import signals

        for name in signals.RULES:
            with self.subTest(rule=name):
                self.assertIsNotNone(cfg.rule(name).action)

    def test_error_message_points_at_the_config_file(self):
        with self.assertRaises(ConfigError) as ctx:
            config().get("nope.not.here")
        self.assertIn("agent.toml", str(ctx.exception))


class TestOverrides(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def test_instrument_override_wins_and_siblings_are_inherited(self):
        cfg = config(self.dir, f"""
[[instrument]]
isin = "{helpers.AAPL}"
lot_gain.threshold_pct = 35.0
""")
        base = cfg.rule("lot_gain")
        override = cfg.rule("lot_gain", helpers.AAPL)
        # Assert the override wins, not a specific number — the shipped default
        # is a setting the user changes, not a fact the test should pin.
        self.assertNotEqual(base.get("threshold_pct"), 35.0)
        self.assertEqual(override.get("threshold_pct"), 35.0)
        self.assertEqual(override.get("min_abs_gain"), base.get("min_abs_gain"))

    def test_suppression_disables_the_rule_and_keeps_the_reason(self):
        cfg = config(self.dir, f"""
[[instrument]]
isin = "{helpers.VWCE}"
note = "core holding"
suppress_rules = ["concentration"]
""")
        rule = cfg.rule("concentration", helpers.VWCE)
        self.assertTrue(rule.suppressed)
        self.assertFalse(rule.enabled)
        self.assertEqual(rule.suppressed_reason, "core holding")
        self.assertNotIn("concentration", [r.name for r in cfg.enabled_rules(helpers.VWCE)])

    def test_suppression_is_scoped_to_the_instrument(self):
        cfg = config(self.dir, f"""
[[instrument]]
isin = "{helpers.VWCE}"
suppress_rules = ["concentration"]
""")
        self.assertFalse(cfg.rule("concentration", helpers.AAPL).suppressed)


class TestValidation(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def test_unknown_rule_is_rejected(self):
        with self.assertRaises(ConfigError) as ctx:
            config(self.dir, "[rules.lot_gian]\nenabled = true\naction = 'SELL'\ncooldown_hours = 1\n")
        self.assertIn("lot_gian", str(ctx.exception))

    def test_unknown_action_is_rejected(self):
        with self.assertRaises(ConfigError):
            config(self.dir, "[rules.cash_drag]\nenabled = true\naction = 'YOLO'\ncooldown_hours = 1\n")

    def test_instrument_override_of_unknown_rule_is_rejected(self):
        with self.assertRaises(ConfigError):
            config(self.dir, f"[[instrument]]\nisin = '{helpers.AAPL}'\nstop_los.threshold_pct = -5.0\n")

    def test_suppressing_unknown_rule_is_rejected(self):
        with self.assertRaises(ConfigError):
            config(self.dir, f"[[instrument]]\nisin = '{helpers.AAPL}'\nsuppress_rules = ['stoploss']\n")

    def test_duplicate_instrument_block_is_rejected(self):
        with self.assertRaises(ConfigError):
            config(self.dir, f"[[instrument]]\nisin = '{helpers.AAPL}'\n\n[[instrument]]\nisin = '{helpers.AAPL}'\n")

    def test_auto_trade_requires_explicit_allow_trading(self):
        source = (PROJECT_ROOT / "config" / "agent.toml").read_text(encoding="utf-8")
        source = source.replace('mode           = "monitor"', 'mode           = "auto-trade"')
        path = self.dir / "agent.toml"
        path.write_text(source, encoding="utf-8")
        with self.assertRaises(ConfigError) as ctx:
            config_mod.Config.load(path)
        self.assertIn("allow_trading", str(ctx.exception))


if __name__ == "__main__":
    unittest.main()
