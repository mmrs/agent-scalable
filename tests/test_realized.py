"""Realized (FIFO) profit/loss — the money math on positions you've sold."""

from __future__ import annotations

import unittest
from datetime import date

import helpers

from engine import realized
from engine import transactions as txmod


def T(kind, when, qty, amount, isin="X", name="X"):
    return txmod.Trade(tx_id="t", isin=isin, name=name, kind=kind, when=when,
                       quantity=qty, amount=amount, currency="EUR")


class TestFIFO(unittest.TestCase):
    def test_simple_gain(self):
        rep = realized.compute([
            T("buy", date(2026, 1, 10), 10, -1000.0),   # €100/share
            T("sell", date(2026, 2, 10), 5, 650.0),     # €130/share
        ])
        self.assertEqual(len(rep.sales), 1)
        self.assertAlmostEqual(rep.sales[0].cost, 500.0)
        self.assertAlmostEqual(rep.sales[0].proceeds, 650.0)
        self.assertAlmostEqual(rep.sales[0].gain, 150.0)
        self.assertAlmostEqual(rep.total, 150.0)

    def test_fifo_matches_oldest_lots_first(self):
        rep = realized.compute([
            T("buy", date(2026, 1, 1), 5, -500.0),      # €100
            T("buy", date(2026, 1, 2), 5, -600.0),      # €120
            T("sell", date(2026, 3, 1), 8, 1040.0),     # €130 × 8
        ])
        # 5@100 + 3@120 = 860 cost; proceeds 1040 → +180
        self.assertAlmostEqual(rep.sales[0].cost, 860.0)
        self.assertAlmostEqual(rep.sales[0].gain, 180.0)

    def test_partial_sells_leave_the_lot_open(self):
        rep = realized.compute([
            T("buy", date(2026, 1, 1), 10, -1000.0),
            T("sell", date(2026, 2, 1), 4, 520.0),      # +120
            T("sell", date(2026, 3, 1), 6, 660.0),      # +60
        ])
        self.assertEqual(len(rep.sales), 2)
        self.assertAlmostEqual(rep.total, 180.0)

    def test_sell_with_no_buy_is_unmatched_not_guessed(self):
        rep = realized.compute([T("sell", date(2026, 1, 1), 5, 500.0)])
        self.assertEqual(rep.sales, [])
        self.assertEqual(len(rep.unmatched), 1)
        self.assertAlmostEqual(rep.unmatched[0].qty, 5)

    def test_a_loss_is_negative(self):
        rep = realized.compute([
            T("buy", date(2026, 1, 1), 10, -1000.0),
            T("sell", date(2026, 2, 1), 10, 800.0),
        ])
        self.assertAlmostEqual(rep.total, -200.0)


class TestAggregation(unittest.TestCase):
    def _rep(self):
        return realized.compute([
            T("buy", date(2026, 1, 1), 10, -1000.0),
            T("sell", date(2026, 2, 1), 5, 600.0),      # Feb +100
            T("sell", date(2027, 3, 1), 5, 700.0),      # Mar 2027 +200
        ])

    def test_monthly_periods_and_cumulative(self):
        m = self._rep().by_period("month")
        self.assertEqual([r["key"] for r in m], ["2026-02", "2027-03"])
        self.assertAlmostEqual(m[0]["gain"], 100.0)
        self.assertAlmostEqual(m[1]["cum"], 300.0)

    def test_yearly_rolls_up(self):
        y = self._rep().by_period("year")
        self.assertEqual([r["key"] for r in y], ["2026", "2027"])
        self.assertAlmostEqual(y[1]["cum"], 300.0)


class TestAgainstFixture(unittest.TestCase):
    def test_fetch_and_compute_end_to_end(self):
        from broker import sc_client

        cfg = helpers.config()
        client = sc_client.ScClient(cfg, fixture_dir=helpers.FIXTURES)
        trades = txmod.fetch(cfg, client)
        rep = realized.compute(trades, cfg.currency)
        self.assertGreaterEqual(rep.realized_count, 1)
        self.assertEqual(rep.unmatched, [])
        # The fixture's one PENDING sell (Microsoft, +272.31) is excluded; only
        # the settled Vanguard sale remains. If this reverts to 1066.92, the
        # status filter has started counting unfilled orders as real trades.
        self.assertAlmostEqual(rep.total, 794.61, places=2)


class _FakeClient:
    """Minimal stand-in for ScClient.fetch — returns one page, no cursor."""

    offline = True

    def __init__(self, rows):
        self._rows = rows

    def transactions(self, **flags):
        return {"result": {"items": self._rows, "cursor": None}}


class TestStatusFilter(unittest.TestCase):
    def _row(self, side, status, amount, qty=10, isin="US5949181045"):
        return {"id": f"{side}-{status}", "isin": isin, "description": "Widget Co",
                "side": side, "status": status, "quantity": qty, "amount": amount,
                "currency": "EUR", "last_event_datetime": "2026-06-26T07:15:39Z"}

    def test_pending_sell_is_ignored(self):
        cfg = helpers.config()
        trades = txmod.fetch(cfg, _FakeClient([
            self._row("BUY", "SETTLED", -1000.0),          # 10 @ €100
            self._row("SELL", "PENDING", 0.0),             # unfilled limit — €0
        ]))
        # The unfilled sell must vanish, not become a €0-proceeds disposal.
        self.assertEqual([t.kind for t in trades], ["buy"])
        rep = realized.compute(trades, cfg.currency)
        self.assertEqual(rep.sales, [])
        self.assertEqual(rep.unmatched, [])

    def test_only_settled_and_filled_survive(self):
        cfg = helpers.config()
        trades = txmod.fetch(cfg, _FakeClient([
            self._row("BUY", "SETTLED", -100.0),
            self._row("BUY", "FILLED", -100.0),
            self._row("SELL", "PENDING", 0.0),
            self._row("SELL", "CANCELLED", 0.0),
            self._row("SELL", "REJECTED", 0.0),
            self._row("SELL", "EXPIRED", 0.0),
        ]))
        self.assertEqual(len(trades), 2)
        self.assertTrue(all(t.kind == "buy" for t in trades))


if __name__ == "__main__":
    unittest.main()
