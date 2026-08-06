"""Watchlist move alerts — one anchor, and staying quiet between crossings.

A watchlist name has no cost basis, so the P&L machinery doesn't apply. Instead
of a fixed baseline, there's one anchor per name: the price it last had
something to say at — either the first-sighting price (silent) or the price at
its last real alert. Every move is measured straight from that anchor, so the
headline reading and the number that crossed the gate are always the same
figure, not two different percentages that need reconciling.

Two things worth breaking accidentally: the anchor must move only when an
alert actually fires (a quiet cycle must not reset it, or a slow drift never
adds up), and a new name must be anchored silently (or adding one to the
watchlist alerts immediately on a reading that hasn't moved at all).
"""

from __future__ import annotations

import tempfile
import unittest
from pathlib import Path

import helpers  # noqa: F401 — puts scripts/ on sys.path

from broker.normalize import Portfolio, WatchItem
from engine import signals as sig
from engine import state as state_mod


def item(isin=helpers.AAPL, price=100.0, *, ticker="AAPL", name="Apple Inc",
         currency="EUR", stale=False):
    return WatchItem(isin=isin, name=name, ticker=ticker, price=price,
                     currency=currency, prev_close=None, stale_quote=stale)


class WatchBase(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)
        self.cfg = helpers.config()
        self.cfg._raw["monitor"]["watch"] = {"enabled": True, "up_pct": 5.0,
                                             "down_pct": 5.0}
        self.state = state_mod.State(self.dir / "alert_state.json")
        self.state.is_new = False

    def tearDown(self):
        self.tmp.cleanup()

    def ctx(self, items):
        return sig.Context(cfg=self.cfg, holdings=[], watchlist=list(items),
                           portfolio=Portfolio(total_value=0.0, cash=0.0,
                                               currency="EUR"),
                           as_of=helpers.AS_OF)

    def moves(self, items, **kw):
        return sig.watch_moves(self.ctx(items), self.state, seed=False, **kw)

    def anchor(self, isin=helpers.AAPL):
        f = self.state.last(sig.watch_key(isin))
        return None if f is None else f.value


class TestFirstSighting(WatchBase):
    def test_a_name_seen_for_the_first_time_does_not_alert(self):
        """Adding a name to the watchlist must not fire on its opening price."""
        self.assertEqual(self.moves([item(price=100.0)]), [])

    def test_but_its_anchor_is_recorded(self):
        self.moves([item(price=100.0)])
        self.assertEqual(self.anchor(), 100.0)

    def test_seeding_records_anchors_without_alerting(self):
        out = sig.watch_moves(self.ctx([item(price=100.0),
                                        item(isin=helpers.MU, price=50.0)]),
                              self.state, seed=True)
        self.assertEqual(out, [])
        self.assertEqual(self.anchor(), 100.0)
        self.assertEqual(self.anchor(helpers.MU), 50.0)

    def test_a_seeding_run_does_not_alert_on_an_existing_anchor(self):
        self.moves([item(price=100.0)])
        out = sig.watch_moves(self.ctx([item(price=200.0)]), self.state, seed=True)
        self.assertEqual(out, [])


class TestTheReading(WatchBase):
    def setUp(self):
        super().setUp()
        self.moves([item(price=100.0)])          # anchor at 100

    def test_a_move_inside_the_band_stays_quiet(self):
        self.assertEqual(self.moves([item(price=103.0)]), [])

    def test_the_first_alert_is_measured_from_the_anchor(self):
        out = self.moves([item(price=106.0)])
        self.assertEqual(len(out), 1)
        m = out[0]
        self.assertAlmostEqual(m.move_pct, 6.0)
        self.assertEqual(m.anchor, 100.0)
        self.assertEqual(m.price, 106.0)
        self.assertEqual(m.action, "WATCH")

    def test_a_fall_past_down_pct_alerts(self):
        out = self.moves([item(price=94.0)])
        self.assertEqual(len(out), 1)
        self.assertAlmostEqual(out[0].move_pct, -6.0)

    def test_exactly_on_the_line_counts_as_crossing(self):
        """Floating point must not make a 5.0% move fail a 5.0% gate."""
        self.assertEqual(len(self.moves([item(price=105.0)])), 1)

    def test_the_reading_resets_after_each_alert(self):
        """`move_pct` is always measured from the anchor, and the anchor moves
        to wherever the last alert fired — so back-to-back alerts each report
        the move since the PREVIOUS alert, never a cumulative figure."""
        out1 = self.moves([item(price=106.0)])
        self.assertAlmostEqual(out1[0].move_pct, 6.0)
        out2 = self.moves([item(price=112.0)])
        # From the new anchor (106), not from the original 100.
        self.assertAlmostEqual(out2[0].move_pct, (112.0 - 106.0) / 106.0 * 100.0)
        self.assertEqual(out2[0].anchor, 106.0)


class TestTheRatchet(WatchBase):
    def setUp(self):
        super().setUp()
        self.moves([item(price=100.0)])

    def test_a_quiet_cycle_does_not_move_the_anchor(self):
        """The whole point: two 3% steps must add up to a crossing."""
        self.assertEqual(self.moves([item(price=103.0)]), [])
        self.assertEqual(self.anchor(), 100.0)
        self.assertEqual(len(self.moves([item(price=106.0)])), 1)

    def test_alerting_moves_the_anchor_so_the_next_needs_a_fresh_move(self):
        self.moves([item(price=106.0)])
        self.assertEqual(self.anchor(), 106.0)
        self.assertEqual(self.moves([item(price=108.0)]), [])   # only +1.9% from 106

    def test_a_round_trip_through_the_band_alerts_twice(self):
        self.assertEqual(len(self.moves([item(price=106.0)])), 1)
        out = self.moves([item(price=100.0)])
        self.assertEqual(len(out), 1)
        self.assertAlmostEqual(out[0].move_pct, (100.0 - 106.0) / 106.0 * 100.0)
        self.assertEqual(self.anchor(), 100.0)


class TestDirectionsAreIndependent(WatchBase):
    def setUp(self):
        super().setUp()
        self.cfg._raw["monitor"]["watch"].update({"up_pct": 2.0, "down_pct": 20.0})
        self.moves([item(price=100.0)])

    def test_a_small_rise_alerts_when_up_pct_is_tight(self):
        self.assertEqual(len(self.moves([item(price=103.0)])), 1)

    def test_the_same_sized_fall_stays_quiet_when_down_pct_is_wide(self):
        self.assertEqual(self.moves([item(price=97.0)]), [])

    def test_the_card_reports_the_gate_it_actually_crossed(self):
        self.assertEqual(self.moves([item(price=103.0)])[0].threshold_pct, 2.0)


class TestSuppression(WatchBase):
    def test_a_stale_quote_is_skipped_entirely(self):
        """It unfreezes in one jump, which is not a move that happened."""
        self.assertEqual(self.moves([item(price=100.0, stale=True)]), [])
        self.assertIsNone(self.anchor())

    def test_a_zero_price_is_skipped(self):
        self.assertEqual(self.moves([item(price=0.0)]), [])

    def test_the_rule_switches_off_on_its_own(self):
        self.moves([item(price=100.0)])
        self.cfg._raw["monitor"]["watch"]["enabled"] = False
        self.assertEqual(self.moves([item(price=200.0)]), [])

    def test_a_muted_instrument_never_alerts(self):
        with tempfile.TemporaryDirectory() as tmp:
            cfg = helpers.config(Path(tmp), extra=f'''
[[instrument]]
isin = "{helpers.AAPL}"
name = "Apple Inc"
mute = true
''')
            cfg._raw["monitor"]["watch"] = {"enabled": True, "up_pct": 5.0,
                                            "down_pct": 5.0}
            self.cfg = cfg
            self.moves([item(price=100.0)])
            self.assertEqual(self.moves([item(price=200.0)]), [])


class TestPerInstrumentOverride(WatchBase):
    def _cfg_with(self, extra: str, tmp: str):
        cfg = helpers.config(Path(tmp), extra=extra)
        cfg._raw["monitor"]["watch"] = {"enabled": True, "up_pct": 5.0,
                                        "down_pct": 5.0}
        return cfg

    def test_a_volatile_name_can_carry_its_own_band(self):
        with tempfile.TemporaryDirectory() as tmp:
            self.cfg = self._cfg_with(f'''
[[instrument]]
isin = "{helpers.AAPL}"
name = "Apple Inc"
watch.up_pct = 25.0
''', tmp)
            self.moves([item(price=100.0)])
            # 10% clears the global 5% gate but not this name's own 25%.
            self.assertEqual(self.moves([item(price=110.0)]), [])
            self.assertEqual(len(self.moves([item(price=130.0)])), 1)

    def test_overriding_one_direction_leaves_the_other_global(self):
        """The trap worth a test: `watch.up_pct` alone still alerts on a fall."""
        with tempfile.TemporaryDirectory() as tmp:
            self.cfg = self._cfg_with(f'''
[[instrument]]
isin = "{helpers.AAPL}"
name = "Apple Inc"
watch.up_pct = 25.0
''', tmp)
            self.moves([item(price=100.0)])
            self.assertEqual(len(self.moves([item(price=93.0)])), 1)

    def test_the_override_does_not_leak_to_other_names(self):
        with tempfile.TemporaryDirectory() as tmp:
            self.cfg = self._cfg_with(f'''
[[instrument]]
isin = "{helpers.AAPL}"
name = "Apple Inc"
watch.up_pct = 25.0
''', tmp)
            other = dict(isin=helpers.MU, ticker="MU", name="Micron")
            self.moves([item(price=100.0, **other)])
            self.assertEqual(len(self.moves([item(price=110.0, **other)])), 1)


class TestPruning(WatchBase):
    def test_a_removed_name_loses_its_anchor(self):
        self.moves([item(price=100.0), item(isin=helpers.MU, price=50.0)])
        self.moves([item(price=106.0), item(isin=helpers.MU, price=53.0)])
        dropped = sig.prune_watch_state(self.state, [item(price=106.0)])
        self.assertEqual(dropped, 1)
        self.assertEqual(self.anchor(), 106.0)   # AAPL's alert already moved it
        self.assertIsNone(self.anchor(helpers.MU))

    def test_an_empty_watchlist_prunes_nothing(self):
        """A successful-but-empty broker response is far likelier than the user
        having cleared the whole watchlist, and wiping on it would silently
        reset every anchor to whatever the price happens to be next cycle."""
        self.moves([item(price=100.0)])
        self.assertEqual(sig.prune_watch_state(self.state, []), 0)
        self.assertEqual(self.anchor(), 100.0)

    def test_holding_memories_are_never_touched(self):
        """Pruning watch state must not disturb SELL/BUY re-alert readings."""
        self.state.record(f"{helpers.MU}|SELL", 11.0)
        self.moves([item(price=100.0)])
        # A non-empty list that simply excludes AAPL — an empty one is guarded.
        sig.prune_watch_state(self.state, [item(isin=helpers.CRWD, price=50.0)])
        self.assertIsNotNone(self.state.last(f"{helpers.MU}|SELL"))
        self.assertIsNone(self.anchor())


class TestFixtureRunsAreQuarantined(unittest.TestCase):
    """An `--offline` smoke test wrote fixture prices into the live alert
    memory, and the next real cycle alerted on them. Fixture data must not be
    able to reach a real alert at all."""

    def setUp(self):
        from runners import monitor
        self.monitor = monitor
        self.cfg = helpers.config()

    def _path(self, offline: bool):
        class FakeClient:
            pass
        client = FakeClient()
        client.offline = offline
        return self.monitor._state_path(self.cfg, client)

    def test_a_live_run_uses_the_real_state_file(self):
        self.assertEqual(self._path(False).name, "alert_state.json")

    def test_an_offline_run_uses_a_separate_file(self):
        self.assertEqual(self._path(True).name, "alert_state.offline.json")

    def test_the_two_never_collide(self):
        self.assertNotEqual(self._path(True), self._path(False))


class TestSeparationFromVerdicts(WatchBase):
    def test_a_watch_anchor_and_a_holding_reading_coexist(self):
        """The same instrument can be both held and watched; the memories are
        different quantities and must not share a key."""
        self.state.record(f"{helpers.AAPL}|SELL", 11.0)
        self.moves([item(price=100.0)])
        self.assertEqual(self.state.last(f"{helpers.AAPL}|SELL").value, 11.0)
        self.assertEqual(self.anchor(), 100.0)

    def test_a_watch_move_is_not_a_verdict(self):
        self.moves([item(price=100.0)])
        move = self.moves([item(price=200.0)])[0]
        self.assertFalse(hasattr(move, "pnl_pct"))
        self.assertFalse(hasattr(move, "avg_cost"))
        self.assertEqual(move.subject, "Apple Inc (AAPL)")


class TestTheCard(WatchBase):
    """The card shows a price reference (`← €…`), not a second percentage —
    a watchlist name has no cost basis for a percentage to mean anything
    against, unlike a holding's `prev`."""

    def setUp(self):
        super().setUp()
        from chat import alerts as alerts_mod
        self.alerts = alerts_mod
        self.moves([item(price=100.0)])

    def test_the_first_card_shows_price_reading_and_anchor(self):
        m = self.moves([item(price=106.0)])[0]
        text = self.alerts.Alert.from_watch(m, self.cfg).telegram_text()
        self.assertIn("€106.00", text)         # current price, line 1
        self.assertIn("+6.0%", text)           # current reading
        self.assertIn("← €100.00", text)       # the anchor it moved from
        self.assertIn("🎯 +5%", text)
        self.assertNotIn("↑", text)            # no redundant delta line

    def test_a_later_card_shows_the_new_anchor_not_a_cumulative_figure(self):
        self.moves([item(price=106.0)])
        m = self.moves([item(price=112.0)])[0]
        text = self.alerts.Alert.from_watch(m, self.cfg).telegram_text()
        self.assertIn("← €106.00", text)       # the PREVIOUS alert's price, not 100
        self.assertNotIn("+12.0%", text)       # not the cumulative-since-100 figure

    def test_a_downward_crossing_shows_the_negative_band(self):
        m = self.moves([item(price=93.0)])[0]
        text = self.alerts.Alert.from_watch(m, self.cfg).telegram_text()
        self.assertIn("🎯 -5%", text)
        self.assertIn("🔴", text)

    def test_a_non_euro_name_is_labelled_with_its_currency(self):
        self.moves([item(isin=helpers.MU, price=100.0, currency="USD")])
        m = self.moves([item(isin=helpers.MU, price=120.0, currency="USD")])[0]
        text = self.alerts.Alert.from_watch(m, self.cfg).telegram_text()
        self.assertIn("USD 120.00", text)
        self.assertIn("← USD 100.00", text)
        self.assertNotIn("€120.00", text)


if __name__ == "__main__":
    unittest.main()
