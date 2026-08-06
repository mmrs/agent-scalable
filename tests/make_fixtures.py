"""Generate all fixtures in the *real* `sc` 0.5.0 response shape.

The data is synthetic — no real portfolio is committed here — but the structure
is exactly what the live CLI returns, confirmed with scripts/broker/discover.py:

    {"ok": true, "command": "broker.holdings",
     "data": {"account_id": ..., "portfolio_id": ..., "resolution": {...},
              "result": {"count": N, "items": [...]}}}

Fixtures in a shape the CLI never emits are worse than no fixtures: the suite
goes green while the live path is broken, which is precisely what happened
before this file existed.

Run:  python3 tests/make_fixtures.py
"""

from __future__ import annotations

import json
import math
from datetime import date, datetime, timedelta
from pathlib import Path

FIXTURES = Path(__file__).parent / "fixtures"
ACCOUNT = "acct_0000000000000000"
PORTFOLIO = "pf_00000000000000000"
END = date(2026, 7, 29)
CHART_DAYS = 130

# isin, name, qty, fifo_price, price(today), prev_close(series end), shape, magnitude, crest
HOLDINGS = [
    ("IE00BK5BQT80", "Vanguard FTSE All-World", 120, 115.25, 142.30, 143.88, "flat", 1.028, None),
    ("US67066G1040", "NVIDIA", 40, 141.05, 165.30, 169.49, "slide", 1.185, None),
    ("US22788C1053", "CrowdStrike", 15, 291.20, 402.10, 357.74, "breakout", 1.000, None),
    ("NL0010273215", "ASML Holding", 6, 702.55, 612.80, 666.81, "drop", 1.289, None),
    ("US5951121038", "Micron Technology", 30, 131.00, 118.65, 125.16, "drop", 1.243, 0.87),
    ("US0378331005", "Apple", 12, 259.19, 292.40, 292.66, "flat", 1.030, None),
    ("US5949181045", "Microsoft", 8, 270.30, 338.50, 340.92, "flat", 1.045, None),
    ("US4330001060", "Hims & Hers Health", 60, 26.75, 31.95, 33.07, "slide", 1.220, None),
]

WATCHLIST = [
    ("US80004C1018", "SanDisk", 38.20, 43.66, "drop", 1.458, None),
    ("US98980G1022", "Zscaler", 198.65, 194.56, "flat", 1.073, None),
    ("US69608A1088", "Palantir Technologies", 152.40, 155.19, "flat", 1.044, None),
    ("CA82509L1076", "Shopify", 96.10, 98.36, "slide", 1.106, None),
]

# id, isin, name, side, qty, amount(signed, fees included), date, status
TRANSACTIONS = [
    ("tx-0018", "US5951121038", "Micron Technology", "BUY", 20, -2503.99, "2026-07-28T14:32:11.000Z", "SETTLED"),
    ("tx-0017", "IE00BK5BQT80", "Vanguard FTSE All-World", None, None, 41.28, "2026-07-29T09:00:00.000Z", "SETTLED"),
    ("tx-0016", "US5951121038", "Micron Technology", "BUY", 10, -1428.99, "2026-06-15T10:04:52.000Z", "SETTLED"),
    ("tx-0015", "NL0010273215", "ASML Holding", "BUY", 6, -4216.29, "2026-05-12T11:20:00.000Z", "SETTLED"),
    ("tx-0014", "US22788C1053", "CrowdStrike", "BUY", 5, -1684.99, "2026-04-20T15:41:33.000Z", "SETTLED"),
    ("tx-0013", "IE00BK5BQT80", "Vanguard FTSE All-World", "SELL", 20, 2759.01, "2026-03-10T13:15:00.000Z", "SETTLED"),
    ("tx-0012", "US4330001060", "Hims & Hers Health", "BUY", 60, -1605.99, "2026-02-20T09:55:00.000Z", "SETTLED"),
    ("tx-0011", "US67066G1040", "NVIDIA", "BUY", 20, -3278.99, "2026-01-15T16:02:18.000Z", "SETTLED"),
    ("tx-0010", "US0378331005", "Apple", "BUY", 7, -1953.29, "2025-11-03T10:31:07.000Z", "SETTLED"),
    ("tx-0009", "US22788C1053", "CrowdStrike", "BUY", 10, -2684.99, "2025-09-08T14:12:44.000Z", "SETTLED"),
    ("tx-0008", "IE00BK5BQT80", "Vanguard FTSE All-World", "BUY", 40, -5264.99, "2025-06-18T08:45:00.000Z", "SETTLED"),
    ("tx-0007", "US5949181045", "Microsoft", "BUY", 8, -2163.39, "2025-03-14T12:00:00.000Z", "SETTLED"),
    ("tx-0006", "US67066G1040", "NVIDIA", "BUY", 20, -2364.99, "2025-02-10T09:30:00.000Z", "SETTLED"),
    ("tx-0005", "US0378331005", "Apple", "BUY", 5, -1158.99, "2025-01-12T11:11:11.000Z", "SETTLED"),
    ("tx-0004", "IE00BK5BQT80", "Vanguard FTSE All-World", "BUY", 50, -5620.99, "2024-11-12T10:00:00.000Z", "SETTLED"),
    ("tx-0002", "IE00BK5BQT80", "Vanguard FTSE All-World", "BUY", 50, -4910.99, "2024-03-05T09:15:00.000Z", "SETTLED"),
    # Must never open a lot: a cancelled order and a pending one.
    ("tx-0020", "US0378331005", "Apple", "BUY", 99, -29000.00, "2026-07-27T09:00:00.000Z", "CANCELLED"),
    ("tx-0021", "US5949181045", "Microsoft", "SELL", 4, 1354.00, "2026-07-29T16:45:00.000Z", "PENDING"),
]

CASH_TRANSACTIONS = [
    ("tx-0003", "Scalable Capital Broker fee", -2.99, "2024-06-01T00:00:00.000Z"),
    ("tx-0001", "Sent from Revolut", 25000.00, "2024-03-01T08:00:00.000Z"),
]

CASH_BALANCE = 3180.22


def envelope(command: str, result: dict) -> dict:
    return {
        "ok": True,
        "command": command,
        "data": {
            "account_id": ACCOUNT,
            "portfolio_id": PORTFOLIO,
            "resolution": {"account": "EXPLICIT_SINGLE", "portfolio": "EXPLICIT_SINGLE"},
            "result": {"account_id": ACCOUNT, "portfolio_id": PORTFOLIO, **result},
        },
    }


def write(name: str, body: dict) -> None:
    (FIXTURES / name).write_text(json.dumps(body, indent=1), encoding="utf-8")


# ── charts ───────────────────────────────────────────────────────────────────

def trading_days(end: date, count: int) -> list[date]:
    days, cursor = [], end
    while len(days) < count:
        if cursor.weekday() < 5:
            days.append(cursor)
        cursor -= timedelta(days=1)
    return list(reversed(days))


def curve(shape: str, t: float, magnitude: float, crest: float) -> float:
    if shape == "drop":
        f = (math.sin(math.pi / 2 * t / crest) if t <= crest
             else math.cos(math.pi / 2 * (t - crest) / (1.0 - crest)))
        return 1.0 + (magnitude - 1.0) * f
    if shape == "breakout":
        trough, floor = 0.66, 0.74
        if t <= trough:
            return floor + 0.04 * math.sin(3.1 * math.pi * t)
        return floor + (1.0 - floor) * ((t - trough) / (1.0 - trough)) ** 0.85
    if shape == "slide":
        return 1.0 + (magnitude - 1.0) * (1.0 - t) ** 1.4
    return 1.0 + (magnitude - 1.0) * (0.5 + 0.5 * math.cos(2.2 * math.pi * t))


def chart(isin: str, prev_close: float, shape: str, magnitude: float,
          crest: float | None) -> None:
    """The daily series ends at the PREVIOUS close, not today's quote.

    That is how the live data behaves — `chart` gives settled daily bars while
    `holdings` carries a live mid price — and it is what lets the agent derive a
    previous close, and therefore a day move, without an extra call per symbol.
    """
    days = trading_days(END, CHART_DAYS)
    points = []
    for i, day in enumerate(days):
        t = i / (CHART_DAYS - 1)
        wobble = 1.0 + 0.004 * math.sin(i * 1.7) + 0.002 * math.cos(i * 0.9)
        close = prev_close * curve(shape, t, magnitude, crest or 0.72) * wobble
        points.append({
            "mid_price": round(close, 4),
            "timestamp_utc": f"{day.isoformat()}T21:59:00.000Z",
        })
    points[-1]["mid_price"] = prev_close

    for timeframe in ("6m", "3m"):
        subset = points if timeframe == "6m" else points[-65:]
        write(f"broker-chart-isin-{isin}-timeframe-{timeframe}.json", {
            "ok": True, "command": "broker.chart",
            "data": {
                "isin": isin, "currency": "EUR", "timeframe": timeframe,
                "source": "FIXTURE", "point_count": len(subset),
                "closing_reference_point": {
                    "mid_price": subset[0]["mid_price"],
                    "timestamp_utc": subset[0]["timestamp_utc"],
                },
                "data_points": subset,
            },
        })


# ── main ─────────────────────────────────────────────────────────────────────

def main() -> None:
    FIXTURES.mkdir(parents=True, exist_ok=True)
    for old in FIXTURES.glob("*.json"):
        old.unlink()

    stamp = "2026-07-29T21:59:00.000Z"

    write("broker-holdings.json", envelope("broker.holdings", {
        "count": len(HOLDINGS),
        "items": [{
            "isin": isin, "name": name, "quantity": qty,
            "fifo_price": fifo, "quote_mid_price": price,
            "quote_currency": "EUR", "quote_is_outdated": False,
            "quote_timestamp_utc": stamp, "security_type": "STOCK",
            "valuation": round(price * qty, 2), "valuation_currency": "EUR",
            "blocked_quantity": 0, "pending_quantity": 0,
        } for isin, name, qty, fifo, price, _prev, *_ in HOLDINGS],
    }))

    write("broker-watchlist.json", envelope("broker.watchlist", {
        "count": len(WATCHLIST),
        "items": [{
            "isin": isin, "name": name, "quote_mid_price": price,
            "quote_currency": "EUR", "quote_is_outdated": False,
            "quote_timestamp_utc": stamp, "security_type": "STOCK",
        } for isin, name, price, _prev, *_ in WATCHLIST],
    }))

    securities = round(sum(price * qty for _i, _n, qty, _f, price, *_ in HOLDINGS), 2)
    write("broker-overview.json", envelope("broker.overview", {
        "valuation": {"total": round(securities + CASH_BALANCE, 2),
                      "securities": securities, "crypto": 0},
        "performance": [{"timeframe": tf, "performance": 0, "simpleAbsoluteReturn": 0}
                        for tf in ("INTRADAY", "TWO_DAYS", "ONE_WEEK", "ONE_MONTH",
                                   "THREE_MONTHS", "SIX_MONTHS", "ONE_YEAR", "MAX")],
        "timestamps": {"inventory_timestamp_utc": stamp, "valuation_timestamp_utc": stamp},
    }))

    write("broker-cash-breakdown.json", envelope("broker.cash-breakdown", {
        "cash_balance": CASH_BALANCE, "buying_power": CASH_BALANCE,
        "buying_power_without_credit": CASH_BALANCE, "available_credit_line": 0,
        "available_for_derivatives": 0, "derivatives_buying_power": 0,
        "loaned": 0, "pending_buy_orders_amount": 0, "possible_taxes": 0,
    }))

    items = [{
        "id": tx_id, "isin": isin, "description": name, "side": side,
        "status": status, "type": "SECURITY_TRANSACTION",
        "summary_type": "BrokerSecurityTransactionSummary",
        "security_transaction_type": "SINGLE",
        "quantity": qty, "amount": amount,
        "limit_price": round(abs(amount) / qty, 4) if qty else None,
        "stop_price": None, "currency": "EUR",
        "last_event_datetime": when, "is_cancellation": status == "CANCELLED",
        "custodian": "BAADER", "documents": [],
    } for tx_id, isin, name, side, qty, amount, when, status in TRANSACTIONS]

    items += [{
        "id": tx_id, "isin": None, "description": desc, "side": None,
        "status": "SETTLED", "type": "CASH_TRANSACTION",
        "summary_type": "BrokerCashTransactionSummary",
        "security_transaction_type": None,
        "quantity": None, "amount": amount, "limit_price": None, "stop_price": None,
        "currency": "EUR", "last_event_datetime": when,
        "is_cancellation": False, "custodian": "BAADER", "documents": [],
    } for tx_id, desc, amount, when in CASH_TRANSACTIONS]

    write("broker-transactions.json", envelope("broker.transactions", {
        "count": len(items), "cursor": None,
        "input": {"cursor": None, "fromTime": None, "pageSize": 100, "toTime": None},
        "items": items,
    }))

    write("whoami.json", {
        "ok": True, "command": "whoami",
        "data": {"result": {"personOverview": {
            "id": "person_00000000000000", "externalId": None, "locale": "en-DE",
            "personalDetails": {"firstName": "Fixture", "lastName": "User"},
        }}},
    })

    for isin, _n, _q, _f, _p, prev, shape, magnitude, crest in HOLDINGS:
        chart(isin, prev, shape, magnitude, crest)
    for isin, _n, _p, prev, shape, magnitude, crest in WATCHLIST:
        chart(isin, prev, shape, magnitude, crest)

    print(f"wrote {len(list(FIXTURES.glob('*.json')))} fixtures in the live "
          f"`sc` 0.5.0 shape → {FIXTURES}")


if __name__ == "__main__":
    main()
