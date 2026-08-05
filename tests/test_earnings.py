"""earnings.py — symbol resolution, candidate selection, and the digest pass.

Every network-facing piece (finance.py) runs in fixture mode here — no live
Yahoo call is ever made in this suite."""

from __future__ import annotations

import os
import tempfile
import unittest
from datetime import date, datetime, time
from pathlib import Path
from unittest import mock

import helpers
from helpers import AAPL, NVDA

from chat import alerts as alerts_mod
from runners import earnings as earnings_mod
from market.finance import EarningsInfo, FinanceClient, Quote
from broker.normalize import Holding, WatchItem


def holding(isin=AAPL, ticker="AAPL", name="Apple Inc", day_change_pct=None):
    h = Holding(isin=isin, name=name, ticker=ticker, quantity=10.0, price=110.0,
               currency="EUR", avg_cost=100.0)
    if day_change_pct is not None:
        # day_change_pct is derived from price/prev_close — set prev_close so
        # the property yields exactly the percentage the test wants.
        h.prev_close = h.price / (1 + day_change_pct / 100.0)
    return h


def watch_item(isin=NVDA, ticker="NVDA", name="NVIDIA Corp"):
    return WatchItem(isin=isin, name=name, ticker=ticker, price=50.0, currency="EUR")


def _set_earnings(cfg, **overrides):
    """Mutate [earnings] on an already-loaded cfg in place. Appending a second
    [earnings] TOML table is a duplicate-table parse error — the section
    already exists in the shipped file — so this mirrors test_alerts.py's
    cfg_with() pattern (mutate the parsed tree, not the source text)."""
    section = cfg._raw.setdefault("earnings", {})
    section["enabled"] = overrides.pop("enabled", True)
    section.update(overrides)
    return cfg


class FakeSnapshot:
    def __init__(self, holdings=(), watchlist=()):
        self.holdings = list(holdings)
        self.watchlist = list(watchlist)


class FakeFinance:
    """A finance client double: canned earnings/quote answers, no fixtures,
    no network — for the parts of the pipeline that don't need real parsing."""

    def __init__(self, *, today, now=None, earnings_by_symbol=None,
                quotes_by_symbol=None, fail_symbols=(),
                historical_close_by_symbol=None, historical_fail_symbols=()):
        self._today = today
        # Defaults to 06:29 — before earnings.tomorrow_from in the shipped
        # config regardless of its exact value — so a test that only cares
        # about "today" behaviour doesn't have to think about the horizon at
        # all. Pass `now=` explicitly to exercise the "tomorrow" path.
        self._now = now or datetime.combine(today, time(6, 29))
        self._earnings = earnings_by_symbol or {}
        self._quotes = quotes_by_symbol or {}
        self._fail = set(fail_symbols)
        self._historical_close = historical_close_by_symbol or {}
        self._historical_fail = set(historical_fail_symbols)
        self.historical_close_calls: list[tuple[str, int]] = []

    def today(self):
        return self._today

    def now(self):
        return self._now

    def earnings(self, symbol):
        if symbol in self._fail:
            raise RuntimeError(f"boom on {symbol}")
        return self._earnings.get(symbol)

    def quotes(self, symbols):
        return {s: self._quotes[s] for s in symbols if s in self._quotes}

    def historical_close(self, symbol, trading_days_back):
        self.historical_close_calls.append((symbol, trading_days_back))
        if symbol in self._historical_fail:
            raise RuntimeError(f"boom on {symbol}")
        return self._historical_close.get(symbol)


class TestSymbolFor(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def test_override_wins(self):
        cfg = helpers.config(self.dir, f"""
[[instrument]]
isin = "{AAPL}"
finance_symbol = "AAPL-OVERRIDE"
""")
        self.assertEqual(earnings_mod._symbol_for(cfg, AAPL, "AAPL"), "AAPL-OVERRIDE")

    def test_falls_back_to_ticker(self):
        cfg = helpers.config()
        self.assertEqual(earnings_mod._symbol_for(cfg, AAPL, "AAPL"), "AAPL")

    def test_neither_is_none(self):
        cfg = helpers.config()
        # AAPL has a real finance_symbol override in the shipped config now —
        # use an isin with no override at all to test the "neither" path.
        self.assertIsNone(earnings_mod._symbol_for(cfg, "XX0000000000", None))


class TestCandidates(unittest.TestCase):
    def test_holdings_always_included(self):
        cfg = helpers.config()
        snap = FakeSnapshot(holdings=[holding()])
        rows = earnings_mod._candidates(cfg, snap)
        self.assertEqual([r.isin for r in rows], [AAPL])
        self.assertTrue(rows[0].held)

    def test_watchlist_gated_by_config(self):
        on = _set_earnings(helpers.config(), watchlist=True)
        off = _set_earnings(helpers.config(), watchlist=False)
        snap = FakeSnapshot(holdings=[holding()], watchlist=[watch_item()])
        self.assertEqual(len(earnings_mod._candidates(on, snap)), 2)
        self.assertEqual(len(earnings_mod._candidates(off, snap)), 1)

    def test_no_symbol_is_skipped_not_guessed(self):
        cfg = helpers.config()
        # AAPL has a real finance_symbol override in the shipped config now —
        # use an isin with no override at all so a missing ticker really means
        # "nothing to look up".
        snap = FakeSnapshot(holdings=[holding(isin="XX0000000000", ticker=None)])
        self.assertEqual(earnings_mod._candidates(cfg, snap), [])


class TestRun(unittest.TestCase):
    """Each test gets its own SC_AGENT_DATA_DIR so runs never touch the real
    data directory — helpers.py's sandbox is shared for the whole test
    session, which this isolates against."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self._env_patch = mock.patch.dict(os.environ, {"SC_AGENT_DATA_DIR": self.tmp.name})
        self._env_patch.start()
        self.today = date(2026, 8, 5)

    def tearDown(self):
        self._env_patch.stop()
        self.tmp.cleanup()

    def _cfg(self, **overrides):
        return _set_earnings(helpers.config(), **overrides)

    def _client(self):
        client = mock.MagicMock()
        client.offline = True
        return client

    def _snapshot_patch(self, holdings=(), watchlist=()):
        return mock.patch("runners.earnings.snapshot_mod.take",
                          return_value=FakeSnapshot(holdings, watchlist))

    def test_disabled_skips_without_force(self):
        cfg = helpers.config()  # ships with earnings.enabled = false
        rc = earnings_mod.run(cfg, self._client(), FakeFinance(today=self.today),
                              force=False, quiet=True)
        self.assertEqual(rc, 0)

    def test_reporting_today_fires_and_dispatches(self):
        cfg = self._cfg()
        finance = FakeFinance(today=self.today,
                              earnings_by_symbol={"AAPL": EarningsInfo(
                                  symbol="AAPL", report_date=self.today, is_estimate=False)})
        with self._snapshot_patch(holdings=[holding(day_change_pct=1.9)]), \
             mock.patch("runners.earnings.alerts_mod.dispatch") as dispatch, \
             mock.patch("runners.earnings.mode_mod.detect") as detect:
            detect.return_value.console.return_value = ""
            rc = earnings_mod.run(cfg, self._client(), finance, force=True, quiet=True)
        self.assertEqual(rc, 0)
        self.assertTrue(dispatch.called)
        payloads = dispatch.call_args[0][0]
        self.assertEqual(len(payloads), 1)
        self.assertEqual(payloads[0].kind, "earnings")

    def test_not_reporting_today_produces_no_hit(self):
        cfg = self._cfg()
        finance = FakeFinance(today=self.today, earnings_by_symbol={
            "AAPL": EarningsInfo(symbol="AAPL", report_date=date(2026, 8, 1)),
        })
        with self._snapshot_patch(holdings=[holding()]), \
             mock.patch("runners.earnings.alerts_mod.dispatch") as dispatch, \
             mock.patch("runners.earnings.mode_mod.detect") as detect:
            detect.return_value.console.return_value = ""
            earnings_mod.run(cfg, self._client(), finance, force=True, quiet=True)
        self.assertFalse(dispatch.called)

    def test_second_run_same_day_fires_again(self):
        """No dedup across runs: each scheduled pass re-checks and re-fires
        independently, regardless of what an earlier run already alerted."""
        cfg = self._cfg()
        finance = FakeFinance(today=self.today, earnings_by_symbol={
            "AAPL": EarningsInfo(symbol="AAPL", report_date=self.today),
        })
        with self._snapshot_patch(holdings=[holding(day_change_pct=1.0)]), \
             mock.patch("runners.earnings.alerts_mod.dispatch") as dispatch, \
             mock.patch("runners.earnings.mode_mod.detect") as detect:
            detect.return_value.console.return_value = ""
            earnings_mod.run(cfg, self._client(), finance, force=True, quiet=True)
            self.assertEqual(dispatch.call_count, 1)
            earnings_mod.run(cfg, self._client(), finance, force=True, quiet=True)
            self.assertEqual(dispatch.call_count, 2)  # fires again — duplicates accepted

    def test_status_change_from_pending_to_reported_re_alerts(self):
        """Three-run-a-day schedule: an early run sees a pending candidate
        (⏳) and alerts; a later run finds it's actually reported (✅) and
        alerts again with the updated status; a third run with the same
        reported state fires again too — no dedup, every run is independent."""
        cfg = self._cfg()
        pending = FakeFinance(today=self.today, earnings_by_symbol={
            "AAPL": EarningsInfo(symbol="AAPL", report_date=self.today,
                                 eps_estimate=4.0, eps_actual=None),
        })
        reported = FakeFinance(today=self.today, earnings_by_symbol={
            "AAPL": EarningsInfo(symbol="AAPL", report_date=self.today,
                                 eps_estimate=4.0, eps_actual=4.3),
        })
        with self._snapshot_patch(holdings=[holding(day_change_pct=1.0)]), \
             mock.patch("runners.earnings.alerts_mod.dispatch") as dispatch, \
             mock.patch("runners.earnings.mode_mod.detect") as detect:
            detect.return_value.console.return_value = ""
            earnings_mod.run(cfg, self._client(), pending, force=True, quiet=True)
            self.assertEqual(dispatch.call_count, 1)
            self.assertFalse(dispatch.call_args_list[0][0][0][0].reported)

            earnings_mod.run(cfg, self._client(), reported, force=True, quiet=True)
            self.assertEqual(dispatch.call_count, 2)  # status changed — re-alerts
            self.assertTrue(dispatch.call_args_list[1][0][0][0].reported)

            earnings_mod.run(cfg, self._client(), reported, force=True, quiet=True)
            self.assertEqual(dispatch.call_count, 3)  # fires again — duplicates accepted

    def test_move_below_threshold_is_filtered(self):
        cfg = self._cfg(move_alert_pct=5.0)
        finance = FakeFinance(today=self.today, earnings_by_symbol={
            "AAPL": EarningsInfo(symbol="AAPL", report_date=self.today),
        })
        with self._snapshot_patch(holdings=[holding(day_change_pct=1.0)]), \
             mock.patch("runners.earnings.alerts_mod.dispatch") as dispatch, \
             mock.patch("runners.earnings.mode_mod.detect") as detect:
            detect.return_value.console.return_value = ""
            earnings_mod.run(cfg, self._client(), finance, force=True, quiet=True)
        self.assertFalse(dispatch.called)

    def test_missing_move_does_not_suppress_the_earnings_hit(self):
        """No move data at all (broker prev_close missing, quote lookup finds
        nothing either) — still worth telling the user it reports today."""
        cfg = self._cfg(move_alert_pct=5.0)
        finance = FakeFinance(today=self.today, earnings_by_symbol={
            "AAPL": EarningsInfo(symbol="AAPL", report_date=self.today),
        })  # no quotes configured — quotes([...]) returns {}
        with self._snapshot_patch(holdings=[holding(day_change_pct=None)]), \
             mock.patch("runners.earnings.alerts_mod.dispatch") as dispatch, \
             mock.patch("runners.earnings.mode_mod.detect") as detect:
            detect.return_value.console.return_value = ""
            earnings_mod.run(cfg, self._client(), finance, force=True, quiet=True)
        self.assertTrue(dispatch.called)
        self.assertIsNone(dispatch.call_args[0][0][0].value)

    def test_earnings_lookup_failure_does_not_crash_the_pass(self):
        cfg = self._cfg()
        finance = FakeFinance(today=self.today, fail_symbols={"AAPL"})
        with self._snapshot_patch(holdings=[holding()]), \
             mock.patch("runners.earnings.alerts_mod.dispatch") as dispatch, \
             mock.patch("runners.earnings.mode_mod.detect") as detect:
            detect.return_value.console.return_value = ""
            rc = earnings_mod.run(cfg, self._client(), finance, force=True, quiet=True)
        self.assertEqual(rc, 0)
        self.assertFalse(dispatch.called)

    def test_quote_fallback_fills_a_missing_broker_move(self):
        cfg = self._cfg()
        finance = FakeFinance(
            today=self.today,
            earnings_by_symbol={"AAPL": EarningsInfo(symbol="AAPL", report_date=self.today)},
            quotes_by_symbol={"AAPL": Quote(symbol="AAPL", price=110.0, previous_close=100.0)},
        )
        with self._snapshot_patch(holdings=[holding(day_change_pct=None)]), \
             mock.patch("runners.earnings.alerts_mod.dispatch") as dispatch, \
             mock.patch("runners.earnings.mode_mod.detect") as detect:
            detect.return_value.console.return_value = ""
            earnings_mod.run(cfg, self._client(), finance, force=True, quiet=True)
        hit = dispatch.call_args[0][0][0]
        self.assertAlmostEqual(hit.value, 10.0)

    def test_late_run_checks_tomorrow_not_today(self):
        """A run after earnings.tomorrow_from evaluates tomorrow's calendar —
        a company reporting today is not re-flagged (the early run already
        covered it), and one reporting tomorrow fires with that label."""
        cfg = self._cfg(tomorrow_from="12:00")  # explicit — independent of the shipped default
        tomorrow = date(2026, 8, 6)
        finance = FakeFinance(
            today=self.today, now=datetime.combine(self.today, time(23, 1)),
            earnings_by_symbol={"AAPL": EarningsInfo(symbol="AAPL", report_date=tomorrow)},
        )
        with self._snapshot_patch(holdings=[holding(day_change_pct=1.0)]), \
             mock.patch("runners.earnings.alerts_mod.dispatch") as dispatch, \
             mock.patch("runners.earnings.mode_mod.detect") as detect:
            detect.return_value.console.return_value = ""
            earnings_mod.run(cfg, self._client(), finance, force=True, quiet=True)
        self.assertTrue(dispatch.called)
        alert = dispatch.call_args[0][0][0]
        self.assertIn("tomorrow", alert.body.lower())

    def test_late_run_does_not_re_flag_todays_reporter(self):
        cfg = self._cfg(tomorrow_from="12:00")  # explicit — independent of the shipped default
        finance = FakeFinance(
            today=self.today, now=datetime.combine(self.today, time(23, 1)),
            earnings_by_symbol={"AAPL": EarningsInfo(symbol="AAPL", report_date=self.today)},
        )
        with self._snapshot_patch(holdings=[holding(day_change_pct=1.0)]), \
             mock.patch("runners.earnings.alerts_mod.dispatch") as dispatch, \
             mock.patch("runners.earnings.mode_mod.detect") as detect:
            detect.return_value.console.return_value = ""
            earnings_mod.run(cfg, self._client(), finance, force=True, quiet=True)
        self.assertFalse(dispatch.called)

    def _run_and_capture_hit(self, cfg, finance, *, holdings=(), watchlist=()):
        """Run the pass and return the `EarningsHit` built for the first
        dispatched alert — `alerts_mod.dispatch` receives `Alert` objects, not
        the hit itself, so this wraps `Alert.from_earnings` (still calling
        through to the real implementation) to capture its raw input."""
        with self._snapshot_patch(holdings=holdings, watchlist=watchlist), \
             mock.patch("runners.earnings.alerts_mod.dispatch"), \
             mock.patch("runners.earnings.alerts_mod.Alert.from_earnings",
                        wraps=alerts_mod.Alert.from_earnings) as from_earnings, \
             mock.patch("runners.earnings.mode_mod.detect") as detect:
            detect.return_value.console.return_value = ""
            earnings_mod.run(cfg, self._client(), finance, force=True, quiet=True)
        self.assertTrue(from_earnings.called)
        return from_earnings.call_args[0][0]

    def test_reported_flag_and_eps_propagate_to_the_hit(self):
        cfg = self._cfg()
        finance = FakeFinance(today=self.today, earnings_by_symbol={
            "AAPL": EarningsInfo(symbol="AAPL", report_date=self.today,
                                 eps_estimate=4.0, eps_actual=4.3),
        })
        hit = self._run_and_capture_hit(cfg, finance, holdings=[holding(day_change_pct=1.0)])
        self.assertTrue(hit.reported)
        self.assertAlmostEqual(hit.eps_estimate, 4.0)
        self.assertAlmostEqual(hit.eps_actual, 4.3)

    def test_not_yet_reported_leaves_actual_none(self):
        cfg = self._cfg()
        finance = FakeFinance(today=self.today, earnings_by_symbol={
            "AAPL": EarningsInfo(symbol="AAPL", report_date=self.today,
                                 eps_estimate=4.0, eps_actual=None),
        })
        hit = self._run_and_capture_hit(cfg, finance, holdings=[holding(day_change_pct=1.0)])
        self.assertFalse(hit.reported)
        self.assertIsNone(hit.eps_actual)

    def test_default_lookback_uses_prev_close_and_never_calls_historical_close(self):
        cfg = self._cfg()  # price_lookback_days defaults to 1 in the shipped config
        finance = FakeFinance(today=self.today, earnings_by_symbol={
            "AAPL": EarningsInfo(symbol="AAPL", report_date=self.today),
        })
        h = holding(day_change_pct=1.0)
        hit = self._run_and_capture_hit(cfg, finance, holdings=[h])
        self.assertEqual(finance.historical_close_calls, [])
        self.assertAlmostEqual(hit.prev_price, h.prev_close)
        self.assertAlmostEqual(hit.price, h.price)

    def test_lookback_over_one_day_calls_historical_close_on_a_confirmed_hit_only(self):
        cfg = self._cfg(price_lookback_days=5)
        finance = FakeFinance(
            today=self.today,
            earnings_by_symbol={
                "AAPL": EarningsInfo(symbol="AAPL", report_date=self.today),
                "NVDA": EarningsInfo(symbol="NVDA", report_date=date(2026, 8, 1)),  # not a hit
            },
            historical_close_by_symbol={"AAPL": 199.5},
        )
        hit = self._run_and_capture_hit(cfg, finance, holdings=[holding(day_change_pct=1.0)],
                                        watchlist=[watch_item()])
        self.assertEqual(finance.historical_close_calls, [("AAPL", 5)])  # NVDA never queried
        self.assertAlmostEqual(hit.prev_price, 199.5)
        self.assertEqual(hit.price_lookback_days, 5)

    def test_historical_close_failure_drops_prev_price_not_the_hit(self):
        cfg = self._cfg(price_lookback_days=5)
        finance = FakeFinance(
            today=self.today,
            earnings_by_symbol={"AAPL": EarningsInfo(symbol="AAPL", report_date=self.today)},
            historical_fail_symbols={"AAPL"},
        )
        hit = self._run_and_capture_hit(cfg, finance, holdings=[holding(day_change_pct=1.0)])
        self.assertIsNone(hit.prev_price)

    def test_portfolio_pnl_included_when_flag_on_for_held(self):
        cfg = self._cfg(include_portfolio_pnl=True)
        finance = FakeFinance(today=self.today, earnings_by_symbol={
            "AAPL": EarningsInfo(symbol="AAPL", report_date=self.today),
        })
        h = holding(day_change_pct=1.0)  # avg_cost=100.0, price=110.0 -> unrealized_pct=10.0
        hit = self._run_and_capture_hit(cfg, finance, holdings=[h])
        self.assertAlmostEqual(hit.portfolio_pnl_pct, 10.0)

    def test_portfolio_pnl_omitted_when_flag_off(self):
        cfg = self._cfg(include_portfolio_pnl=False)
        finance = FakeFinance(today=self.today, earnings_by_symbol={
            "AAPL": EarningsInfo(symbol="AAPL", report_date=self.today),
        })
        hit = self._run_and_capture_hit(cfg, finance, holdings=[holding(day_change_pct=1.0)])
        self.assertIsNone(hit.portfolio_pnl_pct)

    def test_portfolio_pnl_omitted_for_watchlist_only_even_when_flag_on(self):
        cfg = self._cfg(include_portfolio_pnl=True)
        finance = FakeFinance(today=self.today, earnings_by_symbol={
            "NVDA": EarningsInfo(symbol="NVDA", report_date=self.today),
        })
        hit = self._run_and_capture_hit(cfg, finance, watchlist=[watch_item()])
        self.assertFalse(hit.held)
        self.assertIsNone(hit.portfolio_pnl_pct)


class TestOfflineFixtureIntegration(unittest.TestCase):
    """One true end-to-end read against the real FinanceClient in fixture mode
    and the checked-in tests/fixtures/finance/ files (no mocks)."""

    def test_aapl_fixture_parses(self):
        cfg = helpers.config()
        finance = FinanceClient(cfg, fixture_dir=helpers.FIXTURES / "finance")
        # The checked-in fixture is dated for whenever it was recorded — only
        # assert it parses to a real date, not that it's "today" (that would
        # make this test's outcome depend on the calendar date it happens to run).
        info = finance.earnings("AAPL")
        self.assertIsNotNone(info)
        self.assertIsInstance(info.report_date, date)


if __name__ == "__main__":
    unittest.main()
