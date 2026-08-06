"""Watchlist move alerts — the reading, the ratchet, and staying quiet.

A watchlist name has no cost basis, so the P&L machinery does not apply. It gets
the same *shape* of evidence anyway, from two reference points: a **baseline**
price fixed at first sighting (so the reading means "up X% since I started
watching"), and the **reading at the last alert** (so the card can show where it
came from, and so the re-alert gate has something to compare against).

Both are easy to break by accident. The last-alert reading must advance only when
an alert actually fires, or a slow drift is absorbed and never speaks. And a name
must be baselined silently, or adding one to the watchlist alerts immediately on a
reading that has moved nowhere.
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

    def baseline(self, isin=helpers.AAPL):
        f = self.state.last(sig.watch_base_key(isin))
        return None if f is None else f.value

    def last_alert(self, isin=helpers.AAPL):
        f = self.state.last(sig.watch_key(isin))
        return None if f is None else f.value


class TestFirstSighting(WatchBase):
    def test_a_name_seen_for_the_first_time_does_not_alert(self):
        """Adding a name to the watchlist must not fire on its opening price."""
        self.assertEqual(self.moves([item(price=100.0)]), [])

    def test_but_its_baseline_is_recorded(self):
        self.moves([item(price=100.0)])
        self.assertEqual(self.baseline(), 100.0)
        self.assertIsNone(self.last_alert())

    def test_seeding_records_baselines_without_alerting(self):
        out = sig.watch_moves(self.ctx([item(price=100.0),
                                        item(isin=helpers.MU, price=50.0)]),
                              self.state, seed=True)
        self.assertEqual(out, [])
        self.assertEqual(self.baseline(), 100.0)
        self.assertEqual(self.baseline(helpers.MU), 50.0)

    def test_a_seeding_run_does_not_alert_on_an_existing_baseline(self):
        self.moves([item(price=100.0)])
        out = sig.watch_moves(self.ctx([item(price=200.0)]), self.state, seed=True)
        self.assertEqual(out, [])


class TestTheReading(WatchBase):
    def setUp(self):
        super().setUp()
        self.moves([item(price=100.0)])          # baseline at 100

    def test_a_move_inside_the_band_stays_quiet(self):
        self.assertEqual(self.moves([item(price=103.0)]), [])

    def test_the_first_alert_is_measured_from_the_baseline(self):
        out = self.moves([item(price=106.0)])
        self.assertEqual(len(out), 1)
        m = out[0]
        self.assertAlmostEqual(m.pct, 6.0)
        self.assertAlmostEqual(m.change_pct, 6.0)   # from baseline, so equal
        self.assertIsNone(m.prev_pct)
        self.assertEqual(m.baseline, 100.0)
        self.assertEqual(m.price, 106.0)
        self.assertEqual(m.action, "WATCH")

    def test_a_fall_past_down_pct_alerts(self):
        out = self.moves([item(price=94.0)])
        self.assertEqual(len(out), 1)
        self.assertAlmostEqual(out[0].pct, -6.0)

    def test_exactly_on_the_line_counts_as_crossing(self):
        """Floating point must not make a 5.0% move fail a 5.0% gate."""
        self.assertEqual(len(self.moves([item(price=105.0)])), 1)

    def test_the_reading_stays_cumulative_across_alerts(self):
        """`pct` is always measured from the baseline, never re-based — so the
        card's headline number keeps meaning 'since I started watching'."""
        self.moves([item(price=106.0)])
        out = self.moves([item(price=112.0)])
        self.assertEqual(len(out), 1)
        self.assertAlmostEqual(out[0].pct, 12.0)          # vs baseline 100
        self.assertAlmostEqual(out[0].prev_pct, 6.0)
        self.assertAlmostEqual(out[0].change_pct, 6.0)    # 12 − 6


class TestTheRatchet(WatchBase):
    def setUp(self):
        super().setUp()
        self.moves([item(price=100.0)])

    def test_a_quiet_cycle_does_not_move_the_reference(self):
        """The whole point: two 3% steps must add up to a crossing."""
        self.assertEqual(self.moves([item(price=103.0)]), [])
        self.assertIsNone(self.last_alert())
        self.assertEqual(len(self.moves([item(price=106.0)])), 1)

    def test_alerting_advances_the_reference_so_the_next_needs_a_fresh_move(self):
        self.moves([item(price=106.0)])
        self.assertAlmostEqual(self.last_alert(), 6.0)
        self.assertEqual(self.moves([item(price=108.0)]), [])   # only +1.9 points

    def test_a_round_trip_through_the_band_alerts_twice(self):
        self.assertEqual(len(self.moves([item(price=106.0)])), 1)
        out = self.moves([item(price=100.0)])
        self.assertEqual(len(out), 1)
        self.assertAlmostEqual(out[0].pct, 0.0)
        self.assertAlmostEqual(out[0].change_pct, -6.0)

    def test_the_baseline_never_moves(self):
        self.moves([item(price=106.0)])
        self.moves([item(price=112.0)])
        self.assertEqual(self.baseline(), 100.0)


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
        self.assertIsNone(self.baseline())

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
    def test_a_removed_name_loses_both_memories(self):
        self.moves([item(price=100.0), item(isin=helpers.MU, price=50.0)])
        self.moves([item(price=106.0), item(isin=helpers.MU, price=53.0)])
        dropped = sig.prune_watch_state(self.state, [item(price=106.0)])
        self.assertEqual(dropped, 2)          # MU's baseline and last-alert
        self.assertEqual(self.baseline(), 100.0)
        self.assertIsNone(self.baseline(helpers.MU))
        self.assertIsNone(self.last_alert(helpers.MU))

    def test_an_empty_watchlist_prunes_nothing(self):
        """A successful-but-empty broker response is far likelier than the user
        having cleared the whole watchlist, and wiping on it would silently
        reset every baseline to whatever the price happens to be next cycle."""
        self.moves([item(price=100.0)])
        self.assertEqual(sig.prune_watch_state(self.state, []), 0)
        self.assertEqual(self.baseline(), 100.0)

    def test_holding_memories_are_never_touched(self):
        """Pruning watch state must not disturb SELL/BUY re-alert readings."""
        self.state.record(f"{helpers.MU}|SELL", 11.0)
        self.moves([item(price=100.0)])
        # A non-empty list that simply excludes AAPL — an empty one is guarded.
        sig.prune_watch_state(self.state, [item(isin=helpers.CRWD, price=50.0)])
        self.assertIsNotNone(self.state.last(f"{helpers.MU}|SELL"))
        self.assertIsNone(self.baseline())


class TestLegacyKeys(WatchBase):
    """The reading key once held a PRICE under the name `|WATCH`, before the
    rule grew a separate baseline. A stored number carries no unit, so a
    leftover price read as a percentage produced a confident, entirely wrong
    alert: €96.10 became "+96.1%", a −95.9 point move, and a card claiming it
    had crossed the −5% band. This happened in production.
    """

    def test_a_legacy_value_is_never_read_as_a_percentage(self):
        self.state.record(f"{helpers.AAPL}|WATCH", 96.10)   # a PRICE, old layout
        self.moves([item(price=125.62)])                    # baseline only
        # +0.16% — nowhere near the band. The old layout would have computed
        # 0.16 − 96.10 = −95.9 and fired.
        self.assertEqual(self.moves([item(price=125.82)]), [])

    def test_a_legacy_key_is_deleted_on_sight(self):
        self.state.record(f"{helpers.AAPL}|WATCH", 96.10)
        sig.prune_watch_state(self.state, [item(price=100.0)])
        self.assertIsNone(self.state.last(f"{helpers.AAPL}|WATCH"))

    def test_deleted_even_when_the_watchlist_comes_back_empty(self):
        """The empty-list guard protects live keys, not garbage ones."""
        self.state.record(f"{helpers.AAPL}|WATCH", 96.10)
        self.assertEqual(sig.prune_watch_state(self.state, []), 1)
        self.assertIsNone(self.state.last(f"{helpers.AAPL}|WATCH"))

    def test_current_keys_are_not_mistaken_for_legacy_ones(self):
        self.moves([item(price=100.0)])
        self.moves([item(price=106.0)])
        sig.prune_watch_state(self.state, [item(price=106.0)])
        self.assertEqual(self.baseline(), 100.0)
        self.assertAlmostEqual(self.last_alert(), 6.0)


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
    def test_a_watch_baseline_and_a_holding_reading_coexist(self):
        """The same instrument can be both held and watched; the memories are
        different quantities and must not share a key."""
        self.state.record(f"{helpers.AAPL}|SELL", 11.0)
        self.moves([item(price=100.0)])
        self.assertEqual(self.state.last(f"{helpers.AAPL}|SELL").value, 11.0)
        self.assertEqual(self.baseline(), 100.0)

    def test_a_watch_move_is_not_a_verdict(self):
        self.moves([item(price=100.0)])
        move = self.moves([item(price=200.0)])[0]
        self.assertFalse(hasattr(move, "pnl_pct"))
        self.assertFalse(hasattr(move, "avg_cost"))
        self.assertEqual(move.subject, "Apple Inc (AAPL)")


class TestTheCard(WatchBase):
    """The payload must carry the same fields a SELL/BUY alert does, so the
    Telegram renderer produces one card shape for both."""

    def setUp(self):
        super().setUp()
        from chat import alerts as alerts_mod
        self.alerts = alerts_mod
        self.moves([item(price=100.0)])

    def test_the_first_card_shows_price_reading_and_target(self):
        m = self.moves([item(price=106.0)])[0]
        text = self.alerts.Alert.from_watch(m, self.cfg).telegram_text()
        self.assertIn("€106.00", text)
        self.assertIn("+6.0%", text)
        self.assertIn("🎯 +5%", text)
        self.assertNotIn("←", text)          # nothing to come from yet

    def test_a_later_card_shows_the_previous_reading_and_the_change(self):
        self.moves([item(price=106.0)])
        m = self.moves([item(price=112.0)])[0]
        text = self.alerts.Alert.from_watch(m, self.cfg).telegram_text()
        self.assertIn("+12.0%", text)        # current reading
        self.assertIn("← +6.0%", text)       # where it came from
        self.assertIn("↑6.0", text)          # the change between them
        self.assertIn("🎯 +5%", text)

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
        self.assertNotIn("€120.00", text)


if __name__ == "__main__":
    unittest.main()
