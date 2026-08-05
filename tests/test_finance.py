"""finance.py — the Finnhub client's arithmetic, parsing, and offline fixtures.

Live HTTP is mocked the same way test_alerts.py mocks telegram_api: patch
`finance.urllib.request.urlopen`, never touch the network."""

from __future__ import annotations

import json
import tempfile
import unittest
from datetime import date
from pathlib import Path
from unittest import mock

import helpers

from market import finance as finance_mod


def _fake_urlopen(body: str):
    resp = mock.MagicMock()
    resp.read.return_value = body.encode("utf-8")
    ctx = mock.MagicMock()
    ctx.__enter__.return_value = resp
    return mock.MagicMock(return_value=ctx)


def _cfg_with_key(key: str = "test-finnhub-key"):
    cfg = helpers.config()
    cfg._secrets = {**cfg._secrets, "FINNHUB_API_KEY": key}
    return cfg


class TestQuoteArithmetic(unittest.TestCase):
    def test_change_pct_computed_not_taken_from_api(self):
        q = finance_mod.Quote(symbol="AAPL", price=110.0, previous_close=100.0)
        self.assertAlmostEqual(q.change_pct, 10.0)

    def test_negative_move(self):
        q = finance_mod.Quote(symbol="AAPL", price=90.0, previous_close=100.0)
        self.assertAlmostEqual(q.change_pct, -10.0)

    def test_missing_price_is_none(self):
        q = finance_mod.Quote(symbol="AAPL", price=None, previous_close=100.0)
        self.assertIsNone(q.change_pct)

    def test_zero_previous_close_is_none(self):
        # A zero prior close would divide by zero — treated as "no data", not a
        # crash and not an infinite/undefined percentage.
        q = finance_mod.Quote(symbol="AAPL", price=10.0, previous_close=0.0)
        self.assertIsNone(q.change_pct)


class TestEarningsInfoIsToday(unittest.TestCase):
    def test_matches_exact_date(self):
        info = finance_mod.EarningsInfo(symbol="AAPL", report_date=date(2026, 8, 5))
        self.assertTrue(info.is_today(date(2026, 8, 5)))

    def test_does_not_match_other_dates(self):
        info = finance_mod.EarningsInfo(symbol="AAPL", report_date=date(2026, 8, 4))
        self.assertFalse(info.is_today(date(2026, 8, 5)))

    def test_no_report_date_never_matches(self):
        info = finance_mod.EarningsInfo(symbol="AAPL", report_date=None)
        self.assertFalse(info.is_today(date(2026, 8, 5)))


class TestEarningsInfoIsReported(unittest.TestCase):
    def test_eps_actual_present_means_reported(self):
        info = finance_mod.EarningsInfo(symbol="AAPL", report_date=date(2026, 8, 5),
                                        eps_actual=4.3)
        self.assertTrue(info.is_reported)

    def test_no_eps_actual_means_not_reported(self):
        info = finance_mod.EarningsInfo(symbol="AAPL", report_date=date(2026, 8, 5),
                                        eps_estimate=4.0, eps_actual=None)
        self.assertFalse(info.is_reported)


class TestOfflineFixtures(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def _client(self) -> finance_mod.FinanceClient:
        return finance_mod.FinanceClient(helpers.config(), fixture_dir=self.dir)

    def test_offline_is_true_when_fixture_dir_set(self):
        self.assertTrue(self._client().offline)

    def test_quotes_reads_fixture_keyed_by_symbol(self):
        (self.dir / "quote.json").write_text(
            json.dumps({"AAPL": {"price": 232.5, "previous_close": 228.1}}),
            encoding="utf-8")
        result = self._client().quotes(["AAPL", "MSFT"])
        self.assertIn("AAPL", result)
        self.assertNotIn("MSFT", result)  # absent from fixture — omitted, not guessed
        self.assertAlmostEqual(result["AAPL"].price, 232.5)

    def test_quotes_missing_fixture_file_raises(self):
        with self.assertRaises(finance_mod.FinanceError):
            self._client().quotes(["AAPL"])

    def test_quotes_empty_symbol_list_short_circuits(self):
        self.assertEqual(self._client().quotes([]), {})

    def test_earnings_reads_per_symbol_fixture(self):
        (self.dir / "earnings-AAPL.json").write_text(
            json.dumps({"report_date": "2026-08-05", "is_estimate": False, "timing": "amc"}),
            encoding="utf-8")
        info = self._client().earnings("AAPL")
        self.assertEqual(info.report_date, date(2026, 8, 5))
        self.assertFalse(info.is_estimate)
        self.assertEqual(info.timing, "amc")

    def test_earnings_fixture_reads_eps_fields(self):
        (self.dir / "earnings-AAPL.json").write_text(
            json.dumps({"report_date": "2026-08-05", "eps_estimate": 4.0, "eps_actual": 4.3}),
            encoding="utf-8")
        info = self._client().earnings("AAPL")
        self.assertAlmostEqual(info.eps_estimate, 4.0)
        self.assertAlmostEqual(info.eps_actual, 4.3)
        self.assertTrue(info.is_reported)

    def test_earnings_fixture_without_eps_fields_leaves_them_none(self):
        (self.dir / "earnings-AAPL.json").write_text(
            json.dumps({"report_date": "2026-08-05"}), encoding="utf-8")
        info = self._client().earnings("AAPL")
        self.assertIsNone(info.eps_estimate)
        self.assertIsNone(info.eps_actual)
        self.assertFalse(info.is_reported)

    def test_earnings_missing_fixture_returns_none_not_error(self):
        self.assertIsNone(self._client().earnings("MSFT"))


class TestHistoricalCloseOffline(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def _client(self) -> finance_mod.FinanceClient:
        return finance_mod.FinanceClient(helpers.config(), fixture_dir=self.dir)

    def test_one_day_back_never_reads_a_fixture(self):
        # No candle-AAPL.json written — would raise/return None if it tried.
        self.assertIsNone(self._client().historical_close("AAPL", 1))

    def test_reads_nth_close_from_the_end(self):
        (self.dir / "candle-AAPL.json").write_text(
            json.dumps({"closes": [220.0, 221.0, 222.0, 223.0, 224.0]}), encoding="utf-8")
        self.assertAlmostEqual(self._client().historical_close("AAPL", 2), 223.0)

    def test_too_short_a_series_returns_none(self):
        (self.dir / "candle-AAPL.json").write_text(
            json.dumps({"closes": [220.0]}), encoding="utf-8")
        self.assertIsNone(self._client().historical_close("AAPL", 5))

    def test_missing_fixture_returns_none_not_error(self):
        self.assertIsNone(self._client().historical_close("MSFT", 3))


class TestLiveQuotes(unittest.TestCase):
    def setUp(self):
        self.cfg = _cfg_with_key()

    def test_parses_quote_response(self):
        body = json.dumps({"c": 232.5, "pc": 228.1, "o": 230.0, "h": 233.0, "l": 229.0})
        with mock.patch("market.finance.urllib.request.urlopen", _fake_urlopen(body)):
            result = finance_mod.FinanceClient(self.cfg).quotes(["AAPL"])
        self.assertAlmostEqual(result["AAPL"].price, 232.5)
        self.assertAlmostEqual(result["AAPL"].previous_close, 228.1)

    def test_all_zero_fields_means_unrecognised_symbol(self):
        """Finnhub answers an unknown symbol with a 200 and all-zero fields,
        not an error — must be treated as absent, not a real $0 quote."""
        body = json.dumps({"c": 0, "d": 0, "dp": 0, "h": 0, "l": 0, "o": 0, "pc": 0, "t": 0})
        with mock.patch("market.finance.urllib.request.urlopen", _fake_urlopen(body)):
            result = finance_mod.FinanceClient(self.cfg).quotes(["NOPE"])
        self.assertEqual(result, {})

    def test_multiple_symbols_each_get_their_own_request(self):
        body = json.dumps({"c": 100.0, "pc": 90.0})
        fake = _fake_urlopen(body)
        with mock.patch("market.finance.urllib.request.urlopen", fake):
            result = finance_mod.FinanceClient(self.cfg).quotes(["AAPL", "MSFT"])
        self.assertEqual(fake.call_count, 2)
        self.assertEqual(set(result), {"AAPL", "MSFT"})

    def test_malformed_response_raises_finance_error(self):
        with mock.patch("market.finance.urllib.request.urlopen", _fake_urlopen("not json")):
            with self.assertRaises(finance_mod.FinanceError):
                finance_mod.FinanceClient(self.cfg).quotes(["AAPL"])

    def test_http_error_raises_finance_error(self):
        import urllib.error
        with mock.patch("market.finance.urllib.request.urlopen",
                        side_effect=urllib.error.HTTPError(
                            "url", 429, "Too Many Requests", {}, None)):
            with self.assertRaises(finance_mod.FinanceError):
                finance_mod.FinanceClient(self.cfg).quotes(["AAPL"])

    def test_requests_are_paced_to_the_configured_interval(self):
        """A full pass checks dozens of symbols — back-to-back requests would
        blow through Finnhub's free-tier 60/min cap and lose tail-end tickers
        to silent 429s, so every request sleeps off the configured gap first."""
        body = json.dumps({"c": 100.0, "pc": 90.0})
        client = finance_mod.FinanceClient(self.cfg)
        with mock.patch("market.finance.urllib.request.urlopen", _fake_urlopen(body)), \
             mock.patch("market.finance.time.sleep") as sleep, \
             mock.patch("market.finance.time.monotonic", side_effect=[0.0, 0.2, 0.2]):
            client.quotes(["AAPL", "MSFT"])
        sleep.assert_called_once()
        waited = sleep.call_args[0][0]
        interval = float(self.cfg.get("earnings.min_request_interval_seconds"))
        self.assertAlmostEqual(waited, interval - 0.2, places=3)

    def test_first_request_never_waits(self):
        body = json.dumps({"c": 100.0, "pc": 90.0})
        with mock.patch("market.finance.urllib.request.urlopen", _fake_urlopen(body)), \
             mock.patch("market.finance.time.sleep") as sleep:
            finance_mod.FinanceClient(self.cfg).quotes(["AAPL"])
        sleep.assert_not_called()

    def test_missing_api_key_raises_a_clear_error(self):
        cfg = helpers.config()
        cfg._secrets = {**cfg._secrets, "FINNHUB_API_KEY": ""}
        with self.assertRaises(finance_mod.FinanceError) as ctx:
            finance_mod.FinanceClient(cfg).quotes(["AAPL"])
        self.assertIn("FINNHUB_API_KEY", str(ctx.exception))

    def test_api_key_never_appears_in_an_error_message(self):
        """The key rides on the request URL — it must never leak into a raised
        error (which the CLI prints, and which the scheduled bot logs to disk)."""
        import urllib.error
        cfg = _cfg_with_key("super-secret-token")
        with mock.patch("market.finance.urllib.request.urlopen",
                        side_effect=urllib.error.HTTPError(
                            "url", 401, "Unauthorized", {}, None)):
            with self.assertRaises(finance_mod.FinanceError) as ctx:
                finance_mod.FinanceClient(cfg).quotes(["AAPL"])
        self.assertNotIn("super-secret-token", str(ctx.exception))


class TestLiveEarnings(unittest.TestCase):
    def setUp(self):
        self.cfg = _cfg_with_key()

    def test_parses_earnings_calendar_entry(self):
        body = json.dumps({"earningsCalendar": [
            {"date": "2026-08-05", "symbol": "AAPL", "hour": "amc",
             "epsEstimate": 1.42, "epsActual": None, "quarter": 3, "year": 2026},
        ]})
        with mock.patch("market.finance.urllib.request.urlopen", _fake_urlopen(body)):
            info = finance_mod.FinanceClient(self.cfg).earnings("AAPL")
        self.assertEqual(info.report_date, date(2026, 8, 5))
        self.assertEqual(info.timing, "amc")
        self.assertAlmostEqual(info.eps_estimate, 1.42)
        self.assertIsNone(info.eps_actual)
        self.assertFalse(info.is_reported)

    def test_parses_eps_actual_once_reported(self):
        body = json.dumps({"earningsCalendar": [
            {"date": "2026-08-05", "symbol": "AAPL", "hour": "amc",
             "epsEstimate": 1.42, "epsActual": 1.55},
        ]})
        with mock.patch("market.finance.urllib.request.urlopen", _fake_urlopen(body)):
            info = finance_mod.FinanceClient(self.cfg).earnings("AAPL")
        self.assertAlmostEqual(info.eps_actual, 1.55)
        self.assertTrue(info.is_reported)

    def test_empty_calendar_returns_none(self):
        body = json.dumps({"earningsCalendar": []})
        with mock.patch("market.finance.urllib.request.urlopen", _fake_urlopen(body)):
            info = finance_mod.FinanceClient(self.cfg).earnings("AAPL")
        self.assertIsNone(info)

    def test_malformed_response_raises_finance_error(self):
        with mock.patch("market.finance.urllib.request.urlopen", _fake_urlopen("{}")):
            with self.assertRaises(finance_mod.FinanceError):
                finance_mod.FinanceClient(self.cfg).earnings("AAPL")

    def test_request_is_scoped_to_today(self):
        """from/to/symbol are filled from the client's own today() — not a
        wide range that would need extra date-matching logic."""
        fc = finance_mod.FinanceClient(self.cfg)
        today_iso = fc.today().isoformat()
        captured = {}

        def _capture(req, timeout=None):
            captured["url"] = req.full_url
            resp = mock.MagicMock()
            resp.read.return_value = json.dumps({"earningsCalendar": []}).encode("utf-8")
            ctx = mock.MagicMock()
            ctx.__enter__.return_value = resp
            return ctx

        with mock.patch("market.finance.urllib.request.urlopen", side_effect=_capture):
            fc.earnings("AAPL")
        self.assertIn(f"from={today_iso}", captured["url"])
        self.assertIn(f"to={today_iso}", captured["url"])
        self.assertIn("symbol=AAPL", captured["url"])


class TestLiveHistoricalClose(unittest.TestCase):
    def setUp(self):
        self.cfg = _cfg_with_key()

    def test_one_day_back_never_fires_a_request(self):
        with mock.patch("market.finance.urllib.request.urlopen") as urlopen:
            result = finance_mod.FinanceClient(self.cfg).historical_close("AAPL", 1)
        self.assertIsNone(result)
        urlopen.assert_not_called()

    def test_parses_nth_close_from_ok_response(self):
        body = json.dumps({"s": "ok", "c": [220.0, 221.0, 222.0, 223.0, 224.0]})
        with mock.patch("market.finance.urllib.request.urlopen", _fake_urlopen(body)):
            result = finance_mod.FinanceClient(self.cfg).historical_close("AAPL", 3)
        self.assertAlmostEqual(result, 222.0)

    def test_non_ok_status_returns_none(self):
        body = json.dumps({"s": "no_data"})
        with mock.patch("market.finance.urllib.request.urlopen", _fake_urlopen(body)):
            result = finance_mod.FinanceClient(self.cfg).historical_close("AAPL", 3)
        self.assertIsNone(result)

    def test_too_short_series_returns_none(self):
        body = json.dumps({"s": "ok", "c": [220.0]})
        with mock.patch("market.finance.urllib.request.urlopen", _fake_urlopen(body)):
            result = finance_mod.FinanceClient(self.cfg).historical_close("AAPL", 5)
        self.assertIsNone(result)


if __name__ == "__main__":
    unittest.main()
