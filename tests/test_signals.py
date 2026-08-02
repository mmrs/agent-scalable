"""The verdict engine. A bug here produces a wrong suggestion about real money."""

from __future__ import annotations

import tempfile
import unittest
from datetime import datetime
from pathlib import Path

import helpers
from helpers import AAPL, config

import signals as sig
import state as state_mod
from normalize import Holding, Portfolio, WatchItem


def holding(isin=AAPL, *, qty=10.0, price=110.0, avg=100.0, name="Test Co"):
    return Holding(isin=isin, name=name, ticker="TST", quantity=qty, price=price,
                   currency="EUR", avg_cost=avg)


def context(cfg=None, *, holdings=(), watchlist=()):
    cfg = cfg or config()
    total = sum((h.value or 0.0) for h in holdings)
    return sig.Context(
        cfg=cfg, holdings=list(holdings), watchlist=list(watchlist),
        portfolio=Portfolio(total_value=total, cash=0.0, currency="EUR"),
        as_of=helpers.AS_OF,
    )


class TestVerdict(unittest.TestCase):
    def _one(self, price, avg=100.0, cfg=None):
        ctx = context(cfg, holdings=[holding(price=price, avg=avg)])
        return sig.evaluate(ctx)[0]

    def test_sell_when_profit_clears_the_line(self):
        v = self._one(price=110.0)          # +10% vs 100, sell line is +10%
        self.assertEqual(v.action, "SELL")

    def test_hold_just_below_the_sell_line(self):
        v = self._one(price=109.0)          # +9%
        self.assertEqual(v.action, "HOLD")

    def test_buy_when_loss_clears_the_dip_line(self):
        v = self._one(price=85.0)           # -15% vs 100, buy line is -15%
        self.assertEqual(v.action, "BUY")

    def test_hold_just_above_the_dip_line(self):
        v = self._one(price=86.0)           # -14%
        self.assertEqual(v.action, "HOLD")

    def test_sell_respects_the_absolute_floor(self):
        # +10% but only €1 of gain (0.1 shares) — below the min_abs_gain floor.
        ctx = context(holdings=[holding(qty=0.1, price=110.0, avg=100.0)])
        self.assertEqual(sig.evaluate(ctx)[0].action, "HOLD")

    def test_pnl_and_lines_are_computed_from_avg_cost(self):
        v = self._one(price=130.0, avg=100.0)
        self.assertAlmostEqual(v.pnl_pct, 30.0)
        self.assertAlmostEqual(v.sell_at, 110.0)   # +10%
        self.assertAlmostEqual(v.buy_at, 85.0)     # -15%

    def test_hold_reports_distance_to_the_nearer_line(self):
        v = self._one(price=105.0)          # +5%: 5 pts to sell, 20 to buy
        self.assertEqual(v.action, "HOLD")
        self.assertAlmostEqual(v.distance_pct, 5.0)
        self.assertIn("sell", v.toward)

    def test_no_cost_basis_is_hold_not_a_guess(self):
        h = Holding(isin=AAPL, name="X", ticker="X", quantity=5, price=100.0,
                    currency="EUR", avg_cost=None)
        v = sig.evaluate(context(holdings=[h]))[0]
        self.assertEqual(v.action, "HOLD")
        self.assertIsNone(v.pnl_pct)

    def test_watchlist_names_get_no_verdict(self):
        w = WatchItem(isin="X", name="W", ticker="W", price=10.0, currency="EUR")
        ctx = context(holdings=[holding()], watchlist=[w])
        self.assertEqual(len(sig.evaluate(ctx)), 1)   # only the holding


class TestOverrides(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def test_per_instrument_sell_threshold_wins(self):
        cfg = config(self.dir, f"""
[[instrument]]
isin = "{AAPL}"
verdict.sell_profit_pct = 35.0
""")
        # +30% would SELL by default (10%), but this holding's line is 35%.
        ctx = context(cfg, holdings=[holding(price=130.0, avg=100.0)])
        self.assertEqual(sig.evaluate(ctx)[0].action, "HOLD")

    def test_mute_keeps_the_verdict_but_blocks_action(self):
        cfg = config(self.dir, f"""
[[instrument]]
isin = "{AAPL}"
mute = true
""")
        v = sig.evaluate(context(cfg, holdings=[holding(price=130.0)]))[0]
        self.assertEqual(v.action, "SELL")     # still computed
        self.assertTrue(v.muted)
        self.assertFalse(v.actionable)         # ...but never alerts


class TestCooldown(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def _state(self):
        st = state_mod.State(self.dir / "state.json")
        st.is_new = False   # skip baseline seeding
        return st

    def test_emits_then_stays_quiet_when_unchanged(self):
        ctx = context(holdings=[holding(price=130.0)])   # +30% SELL
        verdicts = sig.evaluate(ctx)
        st = self._state()
        now = datetime(2026, 7, 30, 10, 0)
        first = sig.apply_cooldowns(verdicts, st, ctx.cfg, now=now)
        self.assertEqual(len(first), 1)
        # Same reading, well past cooldown → the re-alert floor keeps it quiet.
        later = datetime(2026, 8, 5, 10, 0)
        second = sig.apply_cooldowns(sig.evaluate(ctx), st, ctx.cfg, now=later)
        self.assertEqual(second, [])

    def test_seeding_records_without_emitting(self):
        ctx = context(holdings=[holding(price=130.0)])
        st = state_mod.State(self.dir / "state.json")  # is_new True
        emitted = sig.apply_cooldowns(sig.evaluate(ctx), st, ctx.cfg)
        self.assertEqual(emitted, [])


if __name__ == "__main__":
    unittest.main()
