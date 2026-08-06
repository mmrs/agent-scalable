"""Price extremes — the highest/lowest an instrument has seen since tracking
began, and the 🔺/🔻 marker it puts on a SELL/BUY/WATCH alert.

Not a true all-time high/low — the broker has no such field, and this project
never invents a number. What's tracked is real, just bounded by when tracking
started (or, with `--seed-extremes`, by the broker's own sparse chart
history). The two things worth breaking accidentally, same as the watch rule's
baseline: a first sighting must stay silent (it's a starting point, not a
crossing), and the record must only ever ratchet outward, never backward.
"""

from __future__ import annotations

import tempfile
import unittest
from datetime import datetime, timedelta
from pathlib import Path

import helpers
from helpers import AAPL, MU, config

from core import config as config_mod
from core.config import ConfigError
from engine import signals as sig
from engine import state as state_mod
from engine.state import Extreme, State
from broker.normalize import Holding, WatchItem
from chat import alerts as alerts_mod


def holding(isin=AAPL, *, price=110.0, name="Test Co"):
    return Holding(isin=isin, name=name, ticker="TST", quantity=10.0, price=price,
                   currency="EUR", avg_cost=100.0)


def watch_item(isin=MU, *, price=50.0, name="Watched Co"):
    return WatchItem(isin=isin, name=name, ticker="WTC", price=price,
                     currency="EUR", prev_close=None, stale_quote=False)


class ExtremesBase(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.state = State(Path(self.tmp.name) / "alert_state.json")
        self.state.is_new = False

    def tearDown(self):
        self.tmp.cleanup()

    def update(self, prices: dict[str, float], **kw):
        return sig.update_extremes(self.state, prices, seed=False, **kw)


class TestFirstSighting(ExtremesBase):
    def test_a_price_seen_for_the_first_time_flags_nothing(self):
        """The only data point there is cannot be "a new high" yet."""
        self.assertEqual(self.update({AAPL: 100.0}), {})

    def test_but_it_is_recorded_as_both_the_high_and_the_low(self):
        self.update({AAPL: 100.0})
        ext = self.state.extreme(AAPL)
        self.assertEqual(ext.high, 100.0)
        self.assertEqual(ext.low, 100.0)

    def test_a_seeding_run_records_without_flagging_even_with_history(self):
        """Belt-and-suspenders: a fresh/reset state file must never open with
        a wall of "new high" alerts just because every instrument is new to it."""
        self.update({AAPL: 100.0})
        out = sig.update_extremes(self.state, {AAPL: 500.0}, seed=True)
        self.assertEqual(out, {})
        # Seeding also does not ratchet the existing record.
        self.assertEqual(self.state.extreme(AAPL).high, 100.0)


class TestTheRatchet(ExtremesBase):
    def setUp(self):
        super().setUp()
        self.update({AAPL: 100.0})   # high=100, low=100

    def test_a_price_inside_the_known_range_flags_neither(self):
        self.assertEqual(self.update({AAPL: 100.0}), {})

    def test_a_higher_price_flags_a_new_high_and_ratchets_it(self):
        out = self.update({AAPL: 110.0})
        self.assertEqual(out[AAPL], (True, False))
        ext = self.state.extreme(AAPL)
        self.assertEqual(ext.high, 110.0)
        self.assertEqual(ext.low, 100.0)   # low untouched

    def test_a_lower_price_flags_a_new_low_and_ratchets_it(self):
        out = self.update({AAPL: 90.0})
        self.assertEqual(out[AAPL], (False, True))
        ext = self.state.extreme(AAPL)
        self.assertEqual(ext.low, 90.0)
        self.assertEqual(ext.high, 100.0)   # high untouched

    def test_the_record_never_moves_backward(self):
        """A ratchet, not a "last seen" tracker: dropping back inside a range
        that has already been exceeded must not narrow it again."""
        self.update({AAPL: 120.0})
        self.update({AAPL: 80.0})
        self.update({AAPL: 105.0})   # back inside [80, 120] — flags nothing
        ext = self.state.extreme(AAPL)
        self.assertEqual((ext.high, ext.low), (120.0, 80.0))

    def test_exactly_on_the_recorded_high_is_not_a_new_one(self):
        self.assertEqual(self.update({AAPL: 100.0 + 1e-12}), {})

    def test_timestamps_advance_only_for_the_side_that_moved(self):
        t0 = self.state.extreme(AAPL).when_high
        later = datetime.now() + timedelta(days=1)
        self.update({AAPL: 110.0}, now=later)
        ext = self.state.extreme(AAPL)
        self.assertEqual(ext.when_high, later)
        self.assertNotEqual(ext.when_high, t0)


class TestSkipsAndIndependence(ExtremesBase):
    def test_a_zero_or_none_price_is_skipped(self):
        self.assertEqual(self.update({AAPL: 0.0}), {})
        self.assertIsNone(self.state.extreme(AAPL))
        self.assertEqual(self.update({AAPL: None}), {})

    def test_each_instrument_has_its_own_independent_record(self):
        self.update({AAPL: 100.0, MU: 50.0})
        out = self.update({AAPL: 110.0, MU: 50.0})
        self.assertEqual(set(out), {AAPL})

    def test_a_held_and_watched_instrument_share_one_record(self):
        """Extremes track the underlying instrument's price, not "the holding's
        price" vs "the watched price" — there is only one real price."""
        self.update({AAPL: 100.0})
        out = self.update({AAPL: 110.0})
        self.assertIn(AAPL, out)
        self.assertEqual(self.state.extreme(AAPL).high, 110.0)


class TestPruning(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.state = State(Path(self.tmp.name) / "alert_state.json")
        self.state.is_new = False

    def tearDown(self):
        self.tmp.cleanup()

    def test_a_removed_instrument_loses_its_extreme(self):
        sig.update_extremes(self.state, {AAPL: 100.0, MU: 50.0}, seed=False)
        dropped = sig.prune_extremes(self.state, [holding(AAPL)], [])
        self.assertEqual(dropped, 1)
        self.assertIsNotNone(self.state.extreme(AAPL))
        self.assertIsNone(self.state.extreme(MU))

    def test_an_instrument_still_watched_is_kept_even_if_no_longer_held(self):
        sig.update_extremes(self.state, {AAPL: 100.0}, seed=False)
        dropped = sig.prune_extremes(self.state, [], [watch_item(AAPL)])
        self.assertEqual(dropped, 0)
        self.assertIsNotNone(self.state.extreme(AAPL))

    def test_both_lists_empty_prunes_nothing(self):
        """Same reasoning as the watch/holding prune guards: a successful but
        empty broker response must not be read as "removed everything"."""
        sig.update_extremes(self.state, {AAPL: 100.0}, seed=False)
        self.assertEqual(sig.prune_extremes(self.state, [], []), 0)
        self.assertIsNotNone(self.state.extreme(AAPL))


class TestStatePersistence(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.path = Path(self.tmp.name) / "alert_state.json"

    def tearDown(self):
        self.tmp.cleanup()

    def test_extremes_survive_a_save_and_reload(self):
        st = State(self.path)
        st.set_extreme(AAPL, Extreme(high=120.0, when_high=datetime(2026, 1, 1),
                                     low=80.0, when_low=datetime(2026, 2, 1)))
        st.save()
        again = State(self.path)
        ext = again.extreme(AAPL)
        self.assertEqual((ext.high, ext.low), (120.0, 80.0))

    def test_extremes_do_not_interfere_with_fired_or_milestones(self):
        st = State(self.path)
        st.record(f"{AAPL}|SELL", 11.0)
        st.set_extreme(AAPL, Extreme(high=120.0, when_high=datetime.now(),
                                     low=80.0, when_low=datetime.now()))
        st.save()
        again = State(self.path)
        self.assertEqual(again.last(f"{AAPL}|SELL").value, 11.0)
        self.assertEqual(again.extreme(AAPL).high, 120.0)

    def test_a_corrupt_file_loses_extremes_the_same_way_it_loses_everything_else(self):
        self.path.write_text("not json", encoding="utf-8")
        st = State(self.path)   # must not raise
        self.assertIsNone(st.extreme(AAPL))
        self.assertTrue(st.is_new)


class TestConfigValidation(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def test_the_shipped_config_has_the_section(self):
        cfg = config()
        self.assertTrue(cfg.get("monitor.extremes.enabled"))

    def test_a_missing_extremes_section_is_rejected(self):
        source = (helpers.PROJECT_ROOT / "config" / "agent.toml").read_text(encoding="utf-8")
        source = source.replace("[monitor.extremes]\nenabled = true",
                                "# removed for this test")
        path = self.dir / "agent.toml"
        path.write_text(source, encoding="utf-8")
        with self.assertRaises(ConfigError) as ctx:
            config_mod.Config.load(path)
        self.assertIn("monitor.extremes", str(ctx.exception))

    def test_a_missing_enabled_key_is_rejected(self):
        source = (helpers.PROJECT_ROOT / "config" / "agent.toml").read_text(encoding="utf-8")
        source = source.replace("[monitor.extremes]\nenabled = true",
                                "[monitor.extremes]\n# enabled removed")
        path = self.dir / "agent.toml"
        path.write_text(source, encoding="utf-8")
        with self.assertRaises(ConfigError) as ctx:
            config_mod.Config.load(path)
        self.assertIn("enabled", str(ctx.exception))


class TestCardRendering(unittest.TestCase):
    """The card the user actually asked for: the marker on line 1, right
    after the price, present only when genuinely flagged."""

    def _verdict(self):
        from engine.signals import Verdict
        return Verdict(
            isin=AAPL, name="Apple Inc", ticker="AAPL", action="SELL",
            quantity=12, price=292.40, avg_cost=259.0, value=3508.8,
            pnl_abs=2488.0, pnl_pct=11.0, sell_pct=10.0, buy_pct=-15.0,
            headline="12 shares, up.",
        )

    def _watch_move(self):
        from engine.signals import WatchMove
        return WatchMove(isin=MU, name="Micron", ticker="MU", price=125.62,
                         anchor=100.0, move_pct=25.6,
                         threshold_pct=5.0, currency="EUR", headline="moved.")

    def test_no_marker_when_neither_flag_is_set(self):
        text = alerts_mod.Alert.from_verdict(self._verdict(), config()).telegram_text()
        line1 = text.splitlines()[0]
        self.assertNotIn("🔺", line1)
        self.assertNotIn("🔻", line1)

    def test_new_high_marker_sits_right_after_the_price_on_line_1(self):
        text = alerts_mod.Alert.from_verdict(self._verdict(), config(),
                                             is_ath=True).telegram_text()
        line1 = text.splitlines()[0]
        self.assertTrue(line1.endswith("€292.40 🔺"), line1)

    def test_new_low_marker_sits_right_after_the_price_on_line_1(self):
        text = alerts_mod.Alert.from_verdict(self._verdict(), config(),
                                             is_atl=True).telegram_text()
        line1 = text.splitlines()[0]
        self.assertTrue(line1.endswith("€292.40 🔻"), line1)

    def test_the_watch_card_gets_the_same_marker(self):
        text = alerts_mod.Alert.from_watch(self._watch_move(), config(),
                                           is_ath=True).telegram_text()
        line1 = text.splitlines()[0]
        self.assertIn("🔺", line1)

    def test_both_flags_true_prefers_high_over_low(self):
        """Should never happen in practice (update_extremes never returns
        both), but the renderer must still pick one deterministically rather
        than showing both or neither."""
        text = alerts_mod.Alert.from_verdict(self._verdict(), config(),
                                             is_ath=True, is_atl=True).telegram_text()
        line1 = text.splitlines()[0]
        self.assertIn("🔺", line1)
        self.assertNotIn("🔻", line1)


if __name__ == "__main__":
    unittest.main()
