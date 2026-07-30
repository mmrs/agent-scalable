"""FIFO lot accounting — the thing that makes per-purchase suggestions possible."""

from __future__ import annotations

import tempfile
import unittest
from datetime import date, datetime
from pathlib import Path

import helpers
from helpers import AAPL, VWCE, client, config

import lots as lots_mod
import normalize
from normalize import Holding, Transaction, normalize_holdings, normalize_transactions


def tx(tx_id, isin, kind, when, qty, price, fees=0.0):
    return Transaction(
        tx_id=tx_id, isin=isin, name=isin, kind=kind, when=when,
        quantity=qty, price=price, fees=fees, total=None, currency="EUR",
    )


class TestFifo(unittest.TestCase):
    def test_partial_sell_consumes_the_oldest_lot(self):
        ledger = lots_mod.build([
            tx("1", AAPL, "buy", date(2025, 1, 12), 5, 100.0),
            tx("2", AAPL, "buy", date(2025, 6, 1), 10, 200.0),
            tx("3", AAPL, "sell", date(2025, 9, 1), 3, 250.0),
        ], symbols={AAPL: "APPLE"})
        open_lots = ledger.open_lots(AAPL)
        self.assertEqual([l.qty_open for l in open_lots], [2.0, 10.0])
        self.assertEqual(ledger.open_quantity(AAPL), 12.0)

    def test_sell_spanning_two_lots(self):
        ledger = lots_mod.build([
            tx("1", AAPL, "buy", date(2025, 1, 12), 5, 100.0),
            tx("2", AAPL, "buy", date(2025, 6, 1), 10, 200.0),
            tx("3", AAPL, "sell", date(2025, 9, 1), 8, 250.0),
        ], symbols={AAPL: "APPLE"})
        self.assertEqual([l.qty_open for l in ledger.open_lots(AAPL)], [7.0])
        self.assertEqual(ledger.open_quantity(AAPL), 7.0)

    def test_fully_closed_position_leaves_no_open_lots(self):
        ledger = lots_mod.build([
            tx("1", AAPL, "buy", date(2025, 1, 12), 5, 100.0),
            tx("2", AAPL, "sell", date(2025, 9, 1), 5, 250.0),
        ], symbols={AAPL: "APPLE"})
        self.assertEqual(ledger.open_lots(AAPL), [])
        self.assertIsNone(ledger.average_cost(AAPL))

    def test_overselling_is_reported_not_silently_clamped(self):
        ledger = lots_mod.build([
            tx("1", AAPL, "buy", date(2025, 1, 12), 5, 100.0),
            tx("2", AAPL, "sell", date(2025, 9, 1), 9, 250.0),
        ], symbols={AAPL: "APPLE"})
        kinds = [w.kind for w in ledger.warnings]
        self.assertIn("unmatched_sell", kinds)
        self.assertEqual(ledger.open_quantity(AAPL), 0.0)

    def test_replay_is_order_independent(self):
        events = [
            tx("3", AAPL, "sell", date(2025, 9, 1), 3, 250.0),
            tx("1", AAPL, "buy", date(2025, 1, 12), 5, 100.0),
            tx("2", AAPL, "buy", date(2025, 6, 1), 10, 200.0),
        ]
        a = lots_mod.build(events, symbols={AAPL: "APPLE"})
        b = lots_mod.build(list(reversed(events)), symbols={AAPL: "APPLE"})
        self.assertEqual([l.qty_open for l in a.open_lots(AAPL)],
                         [l.qty_open for l in b.open_lots(AAPL)])
        self.assertEqual([l.lot_id for l in a.open_lots(AAPL)],
                         [l.lot_id for l in b.open_lots(AAPL)])

    def test_same_day_buys_get_distinct_ids(self):
        ledger = lots_mod.build([
            tx("1", AAPL, "buy", date(2025, 1, 12), 5, 100.0),
            tx("2", AAPL, "buy", date(2025, 1, 12), 5, 110.0),
        ], symbols={AAPL: "APPLE"})
        ids = [l.lot_id for l in ledger.open_lots(AAPL)]
        self.assertEqual(len(set(ids)), 2)
        self.assertEqual(ids, ["APPLE-20250112-01", "APPLE-20250112-02"])

    def test_average_cost_reflects_remaining_lots_only(self):
        ledger = lots_mod.build([
            tx("1", AAPL, "buy", date(2025, 1, 1), 10, 100.0),
            tx("2", AAPL, "buy", date(2025, 2, 1), 10, 200.0),
            tx("3", AAPL, "sell", date(2025, 3, 1), 10, 300.0),
        ], symbols={AAPL: "APPLE"})
        self.assertAlmostEqual(ledger.average_cost(AAPL), 200.0)

    def test_unusable_transactions_are_reported(self):
        ledger = lots_mod.build([
            tx("1", AAPL, "buy", date(2025, 1, 1), 10, None),
            tx("2", AAPL, "buy", date(2025, 2, 1), None, 100.0),
        ], symbols={AAPL: "APPLE"})
        self.assertEqual(len(ledger.warnings), 2)
        self.assertEqual(ledger.open_lots(AAPL), [])

    def test_unknown_method_is_rejected(self):
        with self.assertRaises(ValueError):
            lots_mod.build([], method="lifo")


class TestLotValuation(unittest.TestCase):
    def setUp(self):
        self.ledger = lots_mod.build([
            tx("1", AAPL, "buy", date(2025, 1, 12), 5, 231.60, fees=0.99),
        ], symbols={AAPL: "APPLE"})

    def test_gain_and_trigger_price(self):
        view = self.ledger.views(AAPL, 292.40, date(2026, 7, 30))[0]
        self.assertAlmostEqual(view.gain_pct, 26.2521, places=3)
        self.assertAlmostEqual(view.gain_abs, 304.00, places=2)
        self.assertEqual(view.days_held, 564)
        self.assertAlmostEqual(view.price_at_pct(20.0), 277.92, places=2)

    def test_cost_open_apportions_fees(self):
        lot = self.ledger.open_lots(AAPL)[0]
        self.assertAlmostEqual(lot.cost_open, 5 * 231.60 + 0.99, places=2)


class TestReconciliation(unittest.TestCase):
    def holding(self, isin, qty):
        return Holding(isin=isin, name=isin, ticker=None, quantity=qty,
                       price=100.0, currency="EUR")

    def test_clean_when_quantities_agree(self):
        ledger = lots_mod.build([tx("1", AAPL, "buy", date(2025, 1, 1), 10, 50.0)],
                                symbols={AAPL: "APPLE"})
        self.assertEqual(lots_mod.reconcile(ledger, [self.holding(AAPL, 10)],
                                            tolerance=0.0001), [])

    def test_mismatch_is_surfaced(self):
        ledger = lots_mod.build([tx("1", AAPL, "buy", date(2025, 1, 1), 10, 50.0)],
                                symbols={AAPL: "APPLE"})
        issues = lots_mod.reconcile(ledger, [self.holding(AAPL, 25)], tolerance=0.0001)
        self.assertEqual([i.kind for i in issues], ["quantity_mismatch"])
        self.assertIn("25", issues[0].message)

    def test_orphan_lots_are_surfaced(self):
        ledger = lots_mod.build([tx("1", AAPL, "buy", date(2025, 1, 1), 10, 50.0)],
                                symbols={AAPL: "APPLE"})
        issues = lots_mod.reconcile(ledger, [], tolerance=0.0001)
        self.assertEqual([i.kind for i in issues], ["orphan_lots"])


class TestLiveShape(unittest.TestCase):
    """Guards for what the live CLI actually returns.

    Every assertion here corresponds to something that was wrong on the first
    real run, when the fixtures still described a shape `sc` never emits.
    """

    def setUp(self):
        self.raw = client().transactions()

    def test_records_live_under_result_items(self):
        from normalize import unwrap

        self.assertIn("result", self.raw)
        self.assertGreater(len(unwrap(self.raw, "items")), 0)

    def test_cancelled_transactions_never_open_a_lot(self):
        """A cancelled order stays in history; treating it as real would invent
        a 99-share Apple purchase and price suggestions against it."""
        raw_items = self.raw["result"]["items"]
        self.assertTrue(any(i["status"] == "CANCELLED" for i in raw_items),
                        "fixture must contain a cancelled order to be meaningful")
        parsed = normalize_transactions(self.raw, base_currency="EUR")
        self.assertNotIn("tx-0020", [t.tx_id for t in parsed])

    def test_pending_transactions_are_excluded_by_default(self):
        parsed = normalize_transactions(self.raw, base_currency="EUR")
        self.assertNotIn("tx-0021", [t.tx_id for t in parsed])
        included = normalize_transactions(self.raw, base_currency="EUR",
                                          include_unsettled=True)
        self.assertIn("tx-0021", [t.tx_id for t in included])

    def test_side_drives_buy_sell_not_a_type_string(self):
        parsed = {t.tx_id: t for t in normalize_transactions(self.raw, base_currency="EUR")}
        self.assertEqual(parsed["tx-0005"].kind, "buy")
        self.assertEqual(parsed["tx-0013"].kind, "sell")

    def test_cash_transactions_are_classified_without_a_side(self):
        parsed = {t.tx_id: t for t in normalize_transactions(self.raw, base_currency="EUR")}
        self.assertNotIn(parsed["tx-0001"].kind, {"buy", "sell"})

    def test_holdings_use_fifo_price_and_quote_mid_price(self):
        holdings = normalize_holdings(client().holdings(), base_currency="EUR")
        apple = next(h for h in holdings if h.isin == AAPL)
        self.assertEqual(apple.avg_cost, 259.19)   # fifo_price
        self.assertEqual(apple.price, 292.40)      # quote_mid_price
        self.assertIsNone(apple.ticker)            # sc exposes no ticker

    def test_cash_comes_from_cash_breakdown_not_overview(self):
        from normalize import normalize_portfolio

        c = client()
        without = normalize_portfolio(c.overview(), base_currency="EUR")
        self.assertIsNone(without.cash)
        with_cash = normalize_portfolio(c.overview(), base_currency="EUR",
                                        cash_raw=c.cash_breakdown())
        self.assertEqual(with_cash.cash, 3180.22)

    def test_previous_close_is_derived_from_the_daily_series(self):
        """No previous close is reported anywhere, so `move` depends on this."""
        from normalize import normalize_chart, prev_close_from_series

        c = client()
        series = normalize_chart(c.chart(AAPL, "6m"), isin=AAPL, timeframe="6m")
        prev = prev_close_from_series(series, helpers.AS_OF)
        self.assertAlmostEqual(prev, 292.66, places=2)


class TestIncrementalSyncFormat(unittest.TestCase):
    """The broker rejects `from_time` without a timezone offset.

    It answers `broker_input_invalid`, which surfaces only on the *second* sync —
    the first is a full refresh and sends no `from_time` at all. Easy to ship
    green and break a day later.
    """

    def test_from_time_carries_a_timezone_offset(self):
        import transactions as tx_mod

        stamp = tx_mod.iso_timestamp(date(2026, 7, 23), "Europe/Berlin")
        self.assertEqual(stamp, "2026-07-23T00:00:00+02:00")
        parsed = datetime.fromisoformat(stamp)
        self.assertIsNotNone(parsed.tzinfo)

    def test_offset_follows_daylight_saving(self):
        import transactions as tx_mod

        self.assertTrue(
            tx_mod.iso_timestamp(date(2026, 1, 15), "Europe/Berlin").endswith("+01:00"))

    def test_interrupted_history_forces_a_full_refresh(self):
        """A sync that never reached the end must not enable incremental mode.

        This cost 178 lots on the first live run: a rate limit interrupted the
        first full refresh, and every sync afterwards asked only for the last
        few days, so the ledger silently reported a fraction of the portfolio.
        """
        import transactions as tx_mod

        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "transactions.json"
            store = tx_mod.TransactionStore(path)
            self.assertTrue(store.needs_full_refresh)

            tx_mod.sync(client(), config(), store)
            store.save()
            self.assertTrue(store.history_complete)
            self.assertFalse(tx_mod.TransactionStore(path).needs_full_refresh)

            # Simulate the interrupted case: rows present, never exhausted.
            body = __import__("json").loads(path.read_text(encoding="utf-8"))
            body["history_complete"] = False
            path.write_text(__import__("json").dumps(body), encoding="utf-8")
            self.assertTrue(tx_mod.TransactionStore(path).needs_full_refresh)

    def test_incremental_sync_sends_a_valid_from_time(self):
        """Sync twice against fixtures and inspect what the second call sent."""
        import transactions as tx_mod

        cfg = config()
        c = client(cfg)
        sent: list[dict] = []
        original = c.transactions

        def spy(**flags):
            sent.append(flags)
            return original(**flags)

        c.transactions = spy
        with tempfile.TemporaryDirectory() as tmp:
            store = tx_mod.TransactionStore(Path(tmp) / "transactions.json")
            tx_mod.sync(c, cfg, store)          # full refresh — no from_time
            tx_mod.sync(c, cfg, store)          # incremental — must be offset-aware
        self.assertNotIn("from_time", sent[0])
        self.assertIn("from_time", sent[-1])
        parsed = datetime.fromisoformat(sent[-1]["from_time"])
        self.assertIsNotNone(parsed.tzinfo, "from_time must carry a timezone offset")


class TestAgainstFixtures(unittest.TestCase):
    """The shipped fixtures must reconcile exactly — they are the demo data."""

    def setUp(self):
        cfg = config()
        c = client(cfg)
        self.holdings = normalize_holdings(c.holdings(), base_currency="EUR")
        txs = normalize_transactions(c.transactions(), base_currency="EUR")
        symbols = {h.isin: (h.ticker or lots_mod.lot_symbol(h.name, h.isin))
                   for h in self.holdings}
        self.ledger = lots_mod.build(txs, symbols=symbols)
        self.cfg = cfg

    def test_fixture_portfolio_reconciles(self):
        issues = lots_mod.reconcile(self.ledger, self.holdings, tolerance=0.0001)
        self.assertEqual([i.message for i in issues], [])
        self.assertEqual(self.ledger.warnings, [])

    def test_vwce_partial_sell_consumed_the_oldest_lot(self):
        open_lots = self.ledger.open_lots(VWCE)
        self.assertEqual([l.qty_open for l in open_lots], [30.0, 50.0, 40.0])
        self.assertEqual([l.qty_bought for l in open_lots], [50.0, 50.0, 40.0])

    def test_apple_lots_match_the_documented_example(self):
        views = self.ledger.views(AAPL, 292.40, helpers.AS_OF)
        first = views[0]
        self.assertEqual(first.lot.lot_id, "APPLE-20250112-01")
        self.assertEqual(first.lot.when, date(2025, 1, 12))
        self.assertEqual(first.lot.qty_open, 5)
        self.assertAlmostEqual(first.gain_pct, 26.15, places=1)
        self.assertEqual(first.days_held, 564)

    def test_entry_price_includes_fees(self):
        """`sc` reports no per-share price, so it comes from |amount| / quantity.

        That amount is what actually left the account, so the derived entry
        price already carries the fee — 1158.99 / 5 = 231.798, not 231.60. It is
        the number a cost basis should use, and it makes every gain slightly
        more conservative than a fee-free price would.
        """
        lot = self.ledger.open_lots(AAPL)[0]
        self.assertAlmostEqual(lot.price, 1158.99 / 5, places=4)
        self.assertGreater(lot.price, 231.60)


if __name__ == "__main__":
    unittest.main()


class TestNonTradeAndOrdering(unittest.TestCase):
    """Two bugs that silently inflated the ledger against a real account."""

    def dt(self, y, m, d, hh=0, mm=0):
        return datetime(y, m, d, hh, mm)

    def tx_at(self, tx_id, isin, kind, at, qty, price, raw_type="SECURITY_TRANSACTION"):
        return Transaction(
            tx_id=tx_id, isin=isin, name=isin, kind=kind, when=at.date(),
            quantity=qty, price=price, fees=0.0, total=None, currency="EUR",
            raw_type=raw_type, at=at,
        )

    def test_non_trade_transfers_never_open_a_lot(self):
        """A transfer out and back in carries a quantity and no `side`.

        The old fallback — "positive quantity, so call it a buy" — turned one
        matched 466-share pair into 932 phantom GoPro purchases.
        """
        self.assertEqual(
            normalize.classify_transaction(
                "", "NON_TRADE_SECURITY_TRANSACTION", "GoPro", 466.0, 724.63),
            "transfer")
        ledger = lots_mod.build([
            self.tx_at("1", AAPL, "buy", self.dt(2025, 1, 12), 10, 100.0),
            self.tx_at("2", AAPL, "transfer", self.dt(2025, 2, 1), 466, None),
        ], symbols={AAPL: "APPLE"})
        self.assertEqual(ledger.open_quantity(AAPL), 10.0)

    def test_same_day_sell_after_buy_is_ordered_by_clock(self):
        """Sorting by date alone let a sell run before the buy that supplied it.

        The transaction id decided the order, so the sell found nothing to
        consume, its shares were dropped, and the buy stayed open — 17 shares
        of Canadian Solar, 3 of ServiceNow, 7 of SK Hynix.
        """
        # Ids deliberately reversed: the sell sorts first alphabetically.
        events = [
            self.tx_at("zzz-buy", AAPL, "buy", self.dt(2026, 1, 13, 9, 0), 20, 100.0),
            self.tx_at("aaa-sell", AAPL, "sell", self.dt(2026, 1, 13, 15, 30), 17, 110.0),
        ]
        ledger = lots_mod.build(events, symbols={AAPL: "APPLE"})
        self.assertEqual(ledger.open_quantity(AAPL), 3.0)
        self.assertEqual([w.kind for w in ledger.warnings], [])

    def test_without_timestamps_it_still_falls_back_to_the_date(self):
        ledger = lots_mod.build([
            tx("1", AAPL, "buy", date(2025, 1, 12), 10, 100.0),
            tx("2", AAPL, "sell", date(2025, 6, 1), 4, 120.0),
        ], symbols={AAPL: "APPLE"})
        self.assertEqual(ledger.open_quantity(AAPL), 6.0)
