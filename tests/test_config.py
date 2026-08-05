"""agent.toml is the single source of truth — these tests enforce that claim."""

from __future__ import annotations

import re
import tempfile
import unittest
from pathlib import Path

import helpers
from helpers import PROJECT_ROOT, config

from core import config as config_mod
from core.config import ConfigError


class TestSingleSourceOfTruth(unittest.TestCase):
    def test_no_threshold_literals_in_the_engine(self):
        """No module may hardcode a percentage that decides a verdict."""
        suspicious = re.compile(
            r"(threshold|cooldown|min_abs|step_pct|max_age|interval|"
            r"escalate|sell_profit|buy_dip|refire)\w*\s*(=|,)\s*-?\d+(\.\d+)?"
        )
        strings = re.compile(r"""(['"]).*?\1""")
        offenders: list[str] = []
        # rglob, not glob: the engine lives in domain subpackages now, and a
        # scan that silently covered nothing would retire this guarantee without
        # anyone noticing.
        scanned = 0
        for path in (PROJECT_ROOT / "scripts").rglob("*.py"):
            scanned += 1
            for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
                code = strings.sub("''", line.split("#")[0]).strip()
                if not code or "None" in code:
                    continue
                if suspicious.search(code):
                    offenders.append(f"{path.parent.name}/{path.name}:{number}: {line.strip()}")
        self.assertEqual(offenders, [], "hardcoded tunables found:\n" + "\n".join(offenders))
        self.assertGreater(scanned, 20, "the scan found almost no modules — did the tree move?")

    def test_missing_key_raises_rather_than_defaults(self):
        cfg = config()
        with self.assertRaises(ConfigError):
            cfg.get("verdict.does_not_exist")
        with self.assertRaises(ConfigError):
            cfg.verdict().get("does_not_exist")

    def test_error_message_points_at_the_config_file(self):
        with self.assertRaises(ConfigError) as ctx:
            config().get("nope.not.here")
        self.assertIn("agent.toml", str(ctx.exception))


class TestVerdictOverrides(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def test_instrument_override_wins_and_siblings_are_inherited(self):
        cfg = config(self.dir, f"""
[[instrument]]
isin = "{helpers.AAPL}"
verdict.sell_profit_pct = 35.0
""")
        base = cfg.verdict()
        override = cfg.verdict(helpers.AAPL)
        self.assertNotEqual(base.get("sell_profit_pct"), 35.0)
        self.assertEqual(override.get("sell_profit_pct"), 35.0)
        # a sibling key not overridden is inherited from the global block
        self.assertEqual(override.get("buy_dip_pct"), base.get("buy_dip_pct"))

    def test_mute_is_scoped_to_the_instrument(self):
        cfg = config(self.dir, f"""
[[instrument]]
isin = "{helpers.VWCE}"
note = "core holding"
mute = true
""")
        self.assertTrue(cfg.verdict(helpers.VWCE).muted)
        self.assertEqual(cfg.verdict(helpers.VWCE).note, "core holding")
        self.assertFalse(cfg.verdict(helpers.AAPL).muted)


class TestValidation(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def test_unknown_instrument_key_is_rejected(self):
        with self.assertRaises(ConfigError):
            config(self.dir, f"[[instrument]]\nisin = '{helpers.AAPL}'\nbogus = 1\n")

    def test_unknown_verdict_override_key_is_rejected(self):
        with self.assertRaises(ConfigError):
            config(self.dir,
                   f"[[instrument]]\nisin = '{helpers.AAPL}'\nverdict.nope = 5.0\n")

    def test_duplicate_instrument_block_is_rejected(self):
        with self.assertRaises(ConfigError):
            config(self.dir, f"[[instrument]]\nisin = '{helpers.AAPL}'\n\n"
                             f"[[instrument]]\nisin = '{helpers.AAPL}'\n")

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
