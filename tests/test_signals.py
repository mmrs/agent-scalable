"""The signal engine. A bug here produces a wrong suggestion about real money."""

from __future__ import annotations

import tempfile
import unittest
from datetime import date, datetime, timedelta
from pathlib import Path

import helpers
from helpers import AAPL, ASML, CRWD, MU, NVDA, SNDK, VWCE, config, find

import lots as lots_mod
import signals as sig
import state as state_mod
from normalize import Holding, Portfolio, Series, Transaction, WatchItem


def holding(isin=AAPL, *, qty=10.0, price=100.0, avg=80.0, prev=None, name="Test Co"):
    return Holding(isin=isin, name=name, ticker="TST", quantity=qty, price=price,
                   currency="EUR", avg_cost=avg, prev_close=prev)


def buy(isin, when, qty, price, tx_id="t1"):
    return Transaction(tx_id=tx_id, isin=isin, name=isin, kind="buy", when=when,
                       quantity=qty, price=price, fees=0.0, total=None, currency="EUR")


def series(isin, closes, end=date(2026, 7, 29)):
    points = [(end - timedelta(days=len(closes) - 1 - i), c) for i, c in enumerate(closes)]
    return Series(isin=isin, timeframe="6m", points=points)


def context(cfg=None, *, holdings=(), watchlist=(), txs=(), charts=None,
            total=None, cash=0.0):
    cfg = cfg or config()
    ledger = lots_mod.build(txs, symbols={h.isin: "TST" for h in holdings})
    value = total if total is not None else sum((h.value or 0.0) for h in holdings) + cash
    return sig.Context(
        cfg=cfg, holdings=list(holdings), watchlist=list(watchlist),
        portfolio=Portfolio(total_value=value, cash=cash, currency="EUR"),
        ledger=ledger, series=charts or {}, as_of=helpers.AS_OF,
    )


class TestLotRules(unittest.TestCase):
    def lot_ctx(self, entry, price, qty=5.0):
        h = holding(price=price, qty=qty, avg=entry)
        return context(holdings=[h], txs=[buy(AAPL, date(2025, 1, 12), qty, entry)])

    def test_lot_gain_fires_at_threshold(self):
        ctx = self.lot_ctx(100.0, 120.0)  # exactly +20%
        s = find(sig.rule_lot_gain(ctx), "lot_gain", AAPL)
        self.assertTrue(s.fired)
        self.assertEqual(s.action, "SELL")
        self.assertAlmostEqual(s.value, 20.0)

    def test_lot_gain_does_not_fire_just_below(self):
        threshold = float(config().rule("lot_gain").get("threshold_pct"))
        ctx = self.lot_ctx(100.0, 100.0 * (1 + (threshold - 0.1) / 100))
        s = find(sig.rule_lot_gain(ctx), "lot_gain", AAPL)
        self.assertFalse(s.fired)
        self.assertAlmostEqual(s.distance, 0.1, places=4)
        self.assertIn("to trigger", s.distance_label())

    def test_lot_gain_respects_absolute_floor(self):
        """A 20% gain on a tiny lot is not worth interrupting anyone for."""
        ctx = self.lot_ctx(1.0, 1.2, qty=5.0)  # +20% but only EUR 1.00
        s = find(sig.rule_lot_gain(ctx), "lot_gain", AAPL)
        self.assertFalse(s.fired)
        self.assertIn("floor", s.skipped_reason)

    def test_lot_loss_fires_downward(self):
        ctx = self.lot_ctx(100.0, 84.0)  # -16%
        s = find(sig.rule_lot_loss(ctx), "lot_loss", AAPL)
        self.assertTrue(s.fired)
        self.assertFalse(find(sig.rule_lot_gain(ctx), "lot_gain", AAPL).fired)

    def test_lot_loss_does_not_fire_just_above(self):
        ctx = self.lot_ctx(100.0, 85.5)  # -14.5%
        self.assertFalse(find(sig.rule_lot_loss(ctx), "lot_loss", AAPL).fired)

    def test_evidence_carries_the_purchase_facts(self):
        ctx = self.lot_ctx(231.60, 292.40)
        s = find(sig.rule_lot_gain(ctx), "lot_gain", AAPL)
        self.assertEqual(s.evidence["bought"], "12.01.2025")
        self.assertEqual(s.evidence["quantity"], 5.0)
        self.assertAlmostEqual(s.evidence["entry"], 231.60)
        self.assertAlmostEqual(s.evidence["gain_abs"], 304.0, places=2)
        self.assertEqual(s.evidence["days_held"], 564)
        self.assertIn("12.01.2025", s.headline)
        self.assertIn("5 shares", s.headline)

    def test_needs_price_is_computed_from_the_lot_not_the_position(self):
        ctx = context(
            holdings=[holding(price=292.40, qty=12.0, avg=259.19)],
            txs=[buy(AAPL, date(2025, 1, 12), 5, 231.60, "a"),
                 buy(AAPL, date(2025, 11, 3), 7, 278.90, "b")],
        )
        results = sig.rule_lot_gain(ctx)
        second = [s for s in results if s.lot_id.endswith("20251103-01")][0]
        # Derived from that lot's own entry price, not the position average.
        threshold = float(config().rule("lot_gain").get("threshold_pct"))
        expected = 278.90 * (1 + threshold / 100)
        self.assertIn(f"{expected:,.2f}", second.needs)

    def test_each_open_lot_is_evaluated_separately(self):
        ctx = context(
            holdings=[holding(price=292.40, qty=12.0, avg=259.19)],
            txs=[buy(AAPL, date(2025, 1, 12), 5, 231.60, "a"),
                 buy(AAPL, date(2025, 11, 3), 7, 278.90, "b")],
        )
        results = sig.rule_lot_gain(ctx)
        self.assertEqual(len(results), 2)
        self.assertEqual([s.fired for s in results], [True, False])

    def test_milestone_reports_the_step_it_cleared(self):
        ctx = self.lot_ctx(100.0, 130.0)  # +30% clears the 25% step
        s = find(sig.rule_lot_milestone(ctx), "lot_milestone", AAPL)
        self.assertTrue(s.fired)
        self.assertEqual(s.evidence["milestone"], 25.0)
        self.assertEqual(s.threshold, 25.0)


class TestPositionRules(unittest.TestCase):
    def test_take_profit_uses_blended_pnl(self):
        ctx = context(holdings=[holding(price=130.0, avg=100.0)])
        s = find(sig.rule_take_profit(ctx), "take_profit", AAPL)
        self.assertTrue(s.fired)
        self.assertEqual(s.action, "TRIM")
        self.assertAlmostEqual(s.value, 30.0)

    def test_stop_loss_fires_below(self):
        ctx = context(holdings=[holding(price=84.0, avg=100.0)])
        self.assertTrue(find(sig.rule_stop_loss(ctx), "stop_loss", AAPL).fired)

    def test_position_rule_skips_without_cost_basis(self):
        ctx = context(holdings=[holding(price=100.0, avg=None)])
        s = find(sig.rule_take_profit(ctx), "take_profit", AAPL)
        self.assertFalse(s.evaluated)
        self.assertIn("cost basis", s.skipped_reason)

    def test_move_is_absolute_and_covers_watchlist(self):
        h = holding(price=95.0, prev=100.0)                      # -5%
        w = WatchItem(isin=SNDK, name="W", ticker="W", price=104.0,
                      currency="EUR", prev_close=100.0)          # +4%
        results = sig.rule_move(context(holdings=[h], watchlist=[w]))
        self.assertTrue(find(results, "move", AAPL).fired)
        self.assertTrue(find(results, "move", SNDK).fired)
        self.assertAlmostEqual(find(results, "move", AAPL).value, 5.0)

    def test_move_skips_without_previous_close(self):
        ctx = context(holdings=[holding(price=95.0, prev=None)])
        s = find(sig.rule_move(ctx), "move", AAPL)
        self.assertFalse(s.evaluated)

    def test_drawdown_measures_against_the_series_high(self):
        ctx = context(holdings=[holding(price=80.0, avg=50.0)],
                      charts={AAPL: series(AAPL, [100.0] * 60 + [80.0])})
        s = find(sig.rule_drawdown(ctx), "drawdown", AAPL)
        self.assertTrue(s.fired)
        self.assertAlmostEqual(s.value, 20.0)
        self.assertEqual(s.action, "BUY")

    def test_drawdown_skips_without_history(self):
        ctx = context(holdings=[holding(price=80.0)])
        s = find(sig.rule_drawdown(ctx), "drawdown", AAPL)
        self.assertFalse(s.evaluated)
        self.assertIn("history", s.skipped_reason)


class TestSmaCross(unittest.TestCase):
    """`decline` controls how recently the 20/50 averages crossed."""

    def cross_ctx(self, decline):
        closes = ([100.0 + i for i in range(110 - decline)]
                  + [100.0 + (110 - decline) - 4 * i for i in range(decline)])
        return context(holdings=[holding(price=closes[-1], avg=50.0)],
                       charts={AAPL: series(AAPL, closes)}, total=100_000.0)

    def signal(self, decline):
        return find(sig.rule_sma_cross(self.cross_ctx(decline)), "sma_cross", AAPL)

    def test_death_cross_flips_the_action_to_sell(self):
        s = self.signal(20)
        self.assertEqual(s.evidence["cross"], "death")
        self.assertEqual(s.evidence["age_days"], 5)
        self.assertTrue(s.fired)
        self.assertEqual(s.action, "SELL")  # rule's configured action is BUY

    def test_unconfirmed_cross_waits(self):
        """A cross one bar old has not held long enough to be worth acting on."""
        s = self.signal(16)
        self.assertEqual(s.evidence["age_days"], 1)
        self.assertFalse(s.fired)

    def test_cross_beyond_the_window_does_not_fire(self):
        """A cross from months ago is history, not a signal."""
        s = self.signal(30)
        self.assertFalse(s.fired)
        self.assertIn("no cross in window", s.distance_label())

    def test_insufficient_history_is_skipped_not_guessed(self):
        ctx = context(holdings=[holding(price=100.0)],
                      charts={AAPL: series(AAPL, [100.0] * 20)})
        s = find(sig.rule_sma_cross(ctx), "sma_cross", AAPL)
        self.assertFalse(s.evaluated)

    def test_distance_is_labelled_in_days_not_points(self):
        s = self.signal(30)
        self.assertEqual(s.unit, "days")
        self.assertNotIn("pts", s.distance_label())


class TestPortfolioRules(unittest.TestCase):
    def test_concentration_uses_portfolio_weight(self):
        big = holding(isin=VWCE, price=100.0, qty=45.0, avg=50.0)   # 90%
        small = holding(isin=AAPL, price=100.0, qty=5.0, avg=50.0)  # 10%
        results = sig.rule_concentration(context(holdings=[big, small]))
        self.assertTrue(find(results, "concentration", VWCE).fired)
        self.assertFalse(find(results, "concentration", AAPL).fired)
        self.assertAlmostEqual(find(results, "concentration", VWCE).value, 90.0)

    def test_cash_drag(self):
        ctx = context(holdings=[holding(price=100.0, qty=8.0)], cash=200.0)
        s = sig.rule_cash_drag(ctx)[0]
        self.assertTrue(s.fired)
        self.assertAlmostEqual(s.value, 20.0)

    def test_cash_drag_skips_when_total_unknown(self):
        ctx = context(holdings=[], cash=None, total=0.0)
        self.assertFalse(sig.rule_cash_drag(ctx)[0].evaluated)


class TestSuppression(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.cfg = config(Path(self.tmp.name), f"""
[[instrument]]
isin = "{AAPL}"
note = "long-term hold"
suppress_rules = ["take_profit"]
""")

    def tearDown(self):
        self.tmp.cleanup()

    def test_suppressed_rule_is_visible_not_absent(self):
        """A muted stop must never look like a stop that simply didn't trigger."""
        ctx = context(self.cfg, holdings=[holding(price=200.0, avg=100.0)])
        s = find(sig.rule_take_profit(ctx), "take_profit", AAPL)
        self.assertIsNotNone(s)
        self.assertTrue(s.suppressed)
        self.assertFalse(s.fired)
        self.assertFalse(s.actionable)
        self.assertEqual(s.suppressed_reason, "long-term hold")

    def test_other_rules_still_fire(self):
        ctx = context(self.cfg, holdings=[holding(price=200.0, avg=100.0)],
                      txs=[buy(AAPL, date(2025, 1, 12), 10, 100.0)])
        self.assertTrue(find(sig.rule_lot_gain(ctx), "lot_gain", AAPL).fired)


class TestCooldown(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.path = Path(self.tmp.name) / "state.json"
        self.cfg = config()
        self.ctx = context(self.cfg, holdings=[holding(price=130.0, avg=100.0)])
        self.now = datetime(2026, 7, 30, 9, 0)

    def tearDown(self):
        self.tmp.cleanup()

    def evaluate(self):
        return sig.evaluate(self.ctx)

    def test_first_run_seeds_the_baseline_silently(self):
        st = state_mod.State(self.path)
        self.assertTrue(st.is_new)
        emitted = sig.apply_cooldowns(self.evaluate(), st, self.cfg, self.now)
        self.assertEqual(emitted, [])
        st.save()
        self.assertFalse(state_mod.State(self.path).is_new)

    def test_unchanged_reading_stays_quiet(self):
        st = state_mod.State(self.path)
        sig.apply_cooldowns(self.evaluate(), st, self.cfg, self.now, seed=True)
        again = sig.apply_cooldowns(self.evaluate(), st, self.cfg,
                                    self.now + timedelta(hours=1))
        self.assertEqual(again, [])

    def test_cooldown_expiry_allows_refiring(self):
        st = state_mod.State(self.path)
        sig.apply_cooldowns(self.evaluate(), st, self.cfg, self.now, seed=True)
        later = sig.apply_cooldowns(self.evaluate(), st, self.cfg,
                                    self.now + timedelta(hours=72))
        self.assertIn("take_profit", [s.rule for s in later])

    def test_material_escalation_breaks_the_cooldown(self):
        st = state_mod.State(self.path)
        sig.apply_cooldowns(self.evaluate(), st, self.cfg, self.now, seed=True)
        worse = context(self.cfg, holdings=[holding(price=180.0, avg=100.0)])
        emitted = sig.apply_cooldowns(sig.evaluate(worse), st, self.cfg,
                                      self.now + timedelta(hours=1))
        self.assertIn("take_profit", [s.rule for s in emitted])
        self.assertIn("escalated", find(emitted, "take_profit", AAPL).cooldown_reason)

    def test_milestone_does_not_repeat(self):
        ctx = context(self.cfg, holdings=[holding(price=130.0, avg=100.0)],
                      txs=[buy(AAPL, date(2025, 1, 12), 10, 100.0)])
        st = state_mod.State(self.path)
        first = sig.apply_cooldowns(sig.evaluate(ctx), st, self.cfg, self.now, seed=False)
        second = sig.apply_cooldowns(sig.evaluate(ctx), st, self.cfg,
                                     self.now + timedelta(days=30))
        self.assertIn("lot_milestone", [s.rule for s in first])
        self.assertNotIn("lot_milestone", [s.rule for s in second])


class TestEverythingIsEvaluated(unittest.TestCase):
    """`why` depends on non-firing rules being present, with their distances."""

    def test_non_firing_rules_are_still_returned(self):
        ctx = context(
            holdings=[holding(price=101.0, avg=100.0, prev=100.5)],
            txs=[buy(AAPL, date(2025, 1, 12), 10, 100.0)],
            charts={AAPL: series(AAPL, [100.0 + i * 0.01 for i in range(130)])},
            # A single holding would otherwise be 100% of the portfolio and trip
            # `concentration`; size the portfolio so nothing at all fires.
            total=20000.0, cash=1000.0,
        )
        results = sig.evaluate(ctx)
        rules = {s.rule for s in results}
        self.assertEqual(rules, set(sig.RULES))
        self.assertFalse(any(s.fired for s in results))
        for s in results:
            if s.evaluated and s.rule != "sma_cross":
                self.assertIsNotNone(s.distance, f"{s.rule} has no distance")


class TestAgainstFixtures(unittest.TestCase):
    """End-to-end over the shipped demo portfolio."""

    @classmethod
    def setUpClass(cls):
        cls.cfg = config()
        cls.snap = helpers.snapshot(cls.cfg)
        cls.signals = sig.evaluate(cls.snap.context)

    def fired(self, rule, isin, lot=None):
        s = find([x for x in self.signals if x.fired], rule, isin, lot)
        return s is not None

    def test_apple_lot_gain_fires_on_the_old_lot_only(self):
        self.assertTrue(self.fired("lot_gain", AAPL, "APPLE-20250112-01"))
        self.assertFalse(self.fired("lot_gain", AAPL, "APPLE-20251103-01"))

    def test_micron_is_flagged_for_loss_and_a_fresh_death_cross(self):
        self.assertTrue(self.fired("lot_loss", MU, "MICRON-20260615-01"))
        cross = find(self.signals, "sma_cross", MU)
        self.assertTrue(cross.fired)
        self.assertEqual(cross.action, "SELL")

    def test_asml_and_sandisk_show_drawdown_buys(self):
        self.assertTrue(self.fired("drawdown", ASML))
        self.assertTrue(self.fired("drawdown", SNDK))

    def test_crowdstrike_take_profit(self):
        self.assertTrue(self.fired("take_profit", CRWD))

    def test_apple_position_rules_stay_quiet(self):
        # take_profit is deliberately absent: whether a +12.8% position trips it
        # depends on the user's configured threshold, which is theirs to move.
        for rule in ("stop_loss", "move", "concentration"):
            with self.subTest(rule=rule):
                self.assertFalse(self.fired(rule, AAPL))

    def test_vwce_concentration_fires_when_not_suppressed(self):
        self.assertTrue(self.fired("concentration", VWCE))

    def test_ranking_puts_sells_first(self):
        emitted = [s for s in self.signals if s.fired and not s.suppressed]
        ranked = sig.rank(emitted)
        actions = [s.action for s in ranked]
        self.assertEqual(actions, sorted(actions, key=lambda a: sig.ACTION_ORDER[a]))


if __name__ == "__main__":
    unittest.main()
