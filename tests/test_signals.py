"""The verdict engine. A bug here produces a wrong suggestion about real money."""

from __future__ import annotations

import tempfile
import unittest
from pathlib import Path

import helpers
from helpers import AAPL, config

from engine import signals as sig
from engine import state as state_mod
from broker.normalize import Holding, Portfolio, WatchItem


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
        v = self._one(price=107.0)          # +7% vs 100, sell line is +7%
        self.assertEqual(v.action, "SELL")

    def test_hold_just_below_the_sell_line(self):
        v = self._one(price=106.0)          # +6%
        self.assertEqual(v.action, "HOLD")

    def test_buy_when_loss_clears_the_dip_line(self):
        v = self._one(price=90.0)           # -10% vs 100, buy line is -10%
        self.assertEqual(v.action, "BUY")

    def test_hold_just_above_the_dip_line(self):
        v = self._one(price=91.0)           # -9%
        self.assertEqual(v.action, "HOLD")

    def test_sell_respects_the_absolute_floor(self):
        # +7% but only €0.70 of gain (0.1 shares) — below the min_abs_gain floor.
        ctx = context(holdings=[holding(qty=0.1, price=107.0, avg=100.0)])
        self.assertEqual(sig.evaluate(ctx)[0].action, "HOLD")

    def test_pnl_and_lines_are_computed_from_avg_cost(self):
        v = self._one(price=130.0, avg=100.0)
        self.assertAlmostEqual(v.pnl_pct, 30.0)
        self.assertAlmostEqual(v.sell_at, 107.0)   # +7%
        self.assertAlmostEqual(v.buy_at, 90.0)     # -10%

    def test_hold_reports_distance_to_the_nearer_line(self):
        v = self._one(price=105.0)          # +5%: 2 to sell, 20 to buy
        self.assertEqual(v.action, "HOLD")
        self.assertAlmostEqual(v.distance_pct, 2.0)
        self.assertIn("SELL", v.toward)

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


class TestRealertGate(unittest.TestCase):
    """Re-alert only when the reading moves past the direction-specific threshold
    (sell_realert_up_pct / sell_realert_down_pct), no clock."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def _state(self):
        st = state_mod.State(self.dir / "alert_state.json")
        st.is_new = False   # skip baseline seeding
        return st

    def _emit(self, st, price, cfg=None):
        ctx = context(cfg, holdings=[holding(price=price)])   # avg 100 → pnl = price-100 %
        return sig.apply_cooldowns(sig.evaluate(ctx), st, ctx.cfg)

    def _n(self, direction="up"):
        # Moves are expressed relative to the configured delta, so the shipped
        # default can change without rewriting these tests.
        return float(config().verdict().get(f"sell_realert_{direction}_pct"))

    def test_first_alert_fires(self):
        st = self._state()
        self.assertEqual(len(self._emit(st, 130.0)), 1)   # +30%, first time

    def test_unchanged_stays_quiet(self):
        st = self._state()
        self._emit(st, 130.0)                              # alert at +30%
        self.assertEqual(self._emit(st, 130.0), [])        # +30% again → quiet

    def test_small_move_stays_quiet(self):
        st, n = self._state(), self._n("up")
        self._emit(st, 130.0)                              # +30%
        self.assertEqual(self._emit(st, 130.0 + n * 0.4), [])   # up 0.4n < up-threshold → quiet

    def test_move_beyond_delta_realerts(self):
        st, n = self._state(), self._n("up")
        self._emit(st, 130.0)                              # +30%
        self.assertEqual(len(self._emit(st, 130.0 + n * 1.5)), 1)   # up 1.5n >= up-threshold

    def test_reversal_beyond_delta_realerts(self):
        st, n = self._state(), self._n("down")
        self._emit(st, 130.0)                              # +30%
        self.assertEqual(len(self._emit(st, 130.0 - n * 1.5)), 1)   # down 1.5n >= down-threshold

    def test_directions_are_independent(self):
        # Tiny up-threshold, large down-threshold: an equal-sized move re-alerts on a
        # climb but stays quiet on a pullback — proving the two gates are separate.
        cfg = config(self.dir, f"""
[[instrument]]
isin = "{AAPL}"
verdict.sell_realert_up_pct = 0.5
verdict.sell_realert_down_pct = 5.0
""")
        st = self._state()
        self._emit(st, 130.0, cfg)                         # +30% baseline
        self.assertEqual(self._emit(st, 129.0, cfg), [])       # down 1.0 < 5.0 → quiet
        self.assertEqual(len(self._emit(st, 131.0, cfg)), 1)   # up 1.0 >= 0.5 → re-alert

    def test_seeding_records_without_emitting(self):
        ctx = context(holdings=[holding(price=130.0)])
        st = state_mod.State(self.dir / "alert_state.json")  # is_new True
        self.assertEqual(sig.apply_cooldowns(sig.evaluate(ctx), st, ctx.cfg), [])


class TestPruningHoldingReadings(unittest.TestCase):
    """A sold position's remembered reading must not gate a re-bought one.

    Left in place, buying the same instrument again is measured against the old
    position's percentage — a number belonging to a position that no longer
    exists — and the new holding's first alert is suppressed as "not moved
    enough".
    """

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.st = state_mod.State(Path(self.tmp.name) / "alert_state.json")
        self.st.is_new = False

    def tearDown(self):
        self.tmp.cleanup()

    def test_a_sold_position_loses_its_reading(self):
        self.st.record(f"{AAPL}|SELL", 11.0)
        self.assertEqual(sig.prune_holding_readings(self.st, [holding(isin="X")]), 1)
        self.assertIsNone(self.st.last(f"{AAPL}|SELL"))

    def test_a_still_held_position_keeps_its_reading(self):
        self.st.record(f"{AAPL}|SELL", 11.0)
        self.assertEqual(sig.prune_holding_readings(self.st, [holding(isin=AAPL)]), 0)
        self.assertEqual(self.st.last(f"{AAPL}|SELL").value, 11.0)

    def test_both_directions_are_dropped(self):
        self.st.record(f"{AAPL}|SELL", 11.0)
        self.st.record(f"{AAPL}|BUY", -16.0)
        self.assertEqual(sig.prune_holding_readings(self.st, [holding(isin="X")]), 2)

    def test_watch_memories_are_never_touched(self):
        self.st.record(sig.watch_base_key(AAPL), 100.0)
        self.st.record(sig.watch_key(AAPL), 6.0)
        sig.prune_holding_readings(self.st, [holding(isin="X")])
        self.assertIsNotNone(self.st.last(sig.watch_base_key(AAPL)))
        self.assertIsNotNone(self.st.last(sig.watch_key(AAPL)))

    def test_an_empty_holdings_list_prunes_nothing(self):
        """A successful-but-empty broker response is far likelier than the user
        having sold everything, and wiping on it loses every reading silently."""
        self.st.record(f"{AAPL}|SELL", 11.0)
        self.assertEqual(sig.prune_holding_readings(self.st, []), 0)
        self.assertEqual(self.st.last(f"{AAPL}|SELL").value, 11.0)

    def test_a_re_bought_holding_alerts_fresh_after_pruning(self):
        """The end-to-end point of the prune, not just the bookkeeping."""
        cfg = config()
        held = context(cfg, holdings=[holding(price=130.0)])       # +30%
        self.assertEqual(len(sig.apply_cooldowns(sig.evaluate(held), self.st, cfg)), 1)
        # Sold: holdings no longer carry it, so the reading goes.
        sig.prune_holding_readings(self.st, [holding(isin="X")])
        # Bought again, still +30%: without the prune this would be suppressed.
        again = context(cfg, holdings=[holding(price=130.0)])
        self.assertEqual(len(sig.apply_cooldowns(sig.evaluate(again), self.st, cfg)), 1)


if __name__ == "__main__":
    unittest.main()
