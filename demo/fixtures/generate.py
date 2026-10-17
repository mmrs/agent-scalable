#!/usr/bin/env python3
"""Builds the demo's fixture account: a few years of plausible, internally consistent history.

tests/fixtures is the test suite's ground truth and stays small; this is a separate directory the
demo run points agent.broker.fixtures at, so the screenshots look like an account in use. Nothing
here is real: prices are seeded random walks bent to end at a chosen level, and the trading is a
seeded simulation. Every derived file comes from the one simulation, so holdings are buys less
sells, the cash balance is every movement summed, and the overview total is the two together.

Run from the repository root:  python3 demo/fixtures/generate.py
"""
import json
import math
import random
import shutil
from datetime import date, datetime, timedelta
from pathlib import Path

HERE = Path(__file__).resolve().parent
BASE = HERE.parent.parent / "tests" / "fixtures"
SEED = 20261017
START = date(2023, 1, 2)
END = date(2026, 10, 16)
TAX = 0.26375  # capital gains tax plus solidarity surcharge, on a sale's gain
STAMP = END.isoformat() + "T21:59:00.000Z"

# isin, name, price on START, price on END (EUR), yearly volatility, dividend per share and months
HELD = [
    ("IE00BK5BQT80", "Vanguard FTSE All-World", 98.0, 142.30, 0.13, 0.62, (3, 6, 9, 12)),
    ("US67066G1040", "NVIDIA", 14.6, 182.40, 0.55, 0.01, (3, 6, 9, 12)),
    ("US0378331005", "Apple", 121.0, 214.80, 0.27, 0.23, (2, 5, 8, 11)),
    ("US5949181045", "Microsoft", 221.0, 438.50, 0.25, 0.75, (3, 6, 9, 12)),
    ("US22788C1053", "CrowdStrike", 104.0, 402.10, 0.48, 0.0, ()),
    ("NL0010273215", "ASML Holding", 560.0, 612.80, 0.38, 1.60, (2, 5, 8, 11)),
    ("US5951121038", "Micron Technology", 48.0, 118.65, 0.50, 0.11, (1, 4, 7, 10)),
    ("US4330001060", "Hims & Hers Health", 7.9, 31.95, 0.70, 0.0, ()),
    ("US02079K3059", "Alphabet A", 84.0, 166.20, 0.30, 0.19, (3, 6, 9, 12)),
    ("US0231351067", "Amazon.com", 80.0, 191.40, 0.33, 0.0, ()),
    ("DE0007164600", "SAP", 98.0, 231.50, 0.26, 2.35, (5,)),
    ("US11135F1012", "Broadcom", 52.0, 229.70, 0.42, 0.50, (3, 6, 9, 12)),
    ("US8740391003", "Taiwan Semiconductor Manufact. ADR", 70.0, 176.20, 0.36, 0.55, (1, 4, 7, 10)),
    ("US88160R1014", "Tesla", 112.0, 301.30, 0.60, 0.0, ()),
    ("DE0005557508", "Deutsche Telekom", 18.6, 30.05, 0.18, 0.77, (4,)),
    ("US69608A1088", "Palantir Technologies", 6.2, 152.40, 0.75, 0.0, ()),
]
WATCH = [
    ("US80004C1018", "SanDisk", 30.0, 38.20, 0.55),
    ("US98980G1022", "Zscaler", 105.0, 198.65, 0.45),
    ("CA82509L1076", "Shopify", 38.0, 96.10, 0.55),
    ("US0079031078", "Advanced Micro Devices", 64.0, 141.30, 0.50),
    ("US30303M1027", "Meta Platforms A", 118.0, 603.20, 0.40),
    ("NL0012969182", "Adyen", 1300.0, 1455.00, 0.50),
    ("DE0007030033", "Rheinmetall", 190.0, 1712.00, 0.45),
    ("US64110L1061", "Netflix", 275.0, 1012.00, 0.38),
]
# Names the simulation sells out of completely, so the P&L has closed positions too.
CLOSE_OUT = {"US88160R1014": date(2025, 9, 18), "DE0005557508": date(2026, 2, 11),
             "US69608A1088": date(2026, 6, 23)}
SAVINGS_PLAN = "IE00BK5BQT80"

rng = random.Random(SEED)


def trading_days(a, b):
    day = a
    while day <= b:
        if day.weekday() < 5:
            yield day
        day += timedelta(days=1)


DAYS = list(trading_days(START, END))


def path(start, end, vol):
    """A random walk in log price, bent into a bridge so it ends exactly at `end`."""
    n = len(DAYS)
    step = vol / math.sqrt(252)
    walk = [0.0]
    for _ in range(n - 1):
        walk.append(walk[-1] + rng.gauss(0, step))
    drift = math.log(end / start)
    return {DAYS[i]: round(start * math.exp(drift * i / (n - 1) + walk[i] - walk[-1] * i / (n - 1)), 4)
            for i in range(n)}


PRICES = {isin: path(p0, p1, vol) for isin, _, p0, p1, vol, *_ in HELD}
PRICES.update({isin: path(p0, p1, vol) for isin, _, p0, p1, vol in WATCH})
NAMES = {isin: name for isin, name, *_ in HELD + WATCH}

items = []
counter = [0]
cash = [0.0]
lots = {}  # isin -> [[qty, cost per share], ...] oldest first


def stamp(day, hour=0, minute=0, second=0):
    return datetime(day.year, day.month, day.day, hour, minute, second).strftime("%Y-%m-%dT%H:%M:%S.000Z")


def tx_id():
    counter[0] += 1
    return f"tx-d{counter[0]:05d}"


def cash_tx(day, kind, amount, description, status="SETTLED", related=None):
    amount = round(amount, 2)
    cash[0] += amount if status == "SETTLED" else 0.0
    items.append({"id": tx_id(), "isin": None, "description": description, "side": None,
                  "status": status, "type": "CASH_TRANSACTION",
                  "summary_type": "BrokerCashTransactionSummary", "cash_transaction_type": kind,
                  "security_transaction_type": None, "quantity": None, "amount": amount,
                  "limit_price": None, "stop_price": None, "currency": "EUR",
                  "last_event_datetime": stamp(day), "is_cancellation": False,
                  "related_isin": related, "custodian": "BAADER", "documents": []})


def held(isin):
    return sum(q for q, _ in lots.get(isin, []))


def trade(day, isin, side, qty):
    price = PRICES[isin][day]
    qty = round(qty, 3)
    if qty <= 0:
        return
    gross = qty * price
    if side == "BUY":
        if gross > cash[0]:
            return
        lots.setdefault(isin, []).append([qty, price])
        amount = -gross
    else:
        remaining, basis = qty, 0.0
        queue = lots[isin]
        while remaining > 1e-9:
            take = min(remaining, queue[0][0])
            basis += take * queue[0][1]
            queue[0][0] -= take
            remaining -= take
            if queue[0][0] <= 1e-9:
                queue.pop(0)
        amount = gross - TAX * max(0.0, gross - basis)
    amount = round(amount, 2)
    cash[0] += amount
    t = rng.randint(8 * 3600, 19 * 3600)
    items.append({"id": tx_id(), "isin": isin, "description": NAMES[isin], "side": side,
                  "status": "SETTLED", "type": "SECURITY_TRANSACTION",
                  "summary_type": "BrokerSecurityTransactionSummary",
                  "security_transaction_type": "SINGLE", "quantity": qty, "amount": amount,
                  "limit_price": round(price, 4), "stop_price": None, "currency": "EUR",
                  "last_event_datetime": stamp(day, t // 3600, t % 3600 // 60, t % 60),
                  "is_cancellation": False, "custodian": "BAADER", "documents": []})


def shares_for(isin, day, euros):
    price = PRICES[isin][day]
    return math.floor(euros / price) if price < 150 else math.floor(euros / price * 1000) / 1000


# The opening deposit, then the month by month life of the account.
cash_tx(START, "DEPOSIT", 12000, "Scalable Capital Broker first deposit")
month_seen = set()
weights = [(isin, w) for isin, w in zip([h[0] for h in HELD],
                                         [3, 3, 2, 2, 2, 1, 2, 1, 2, 2, 1, 2, 2, 1, 1, 1])]
for day in DAYS:
    key = (day.year, day.month)
    if key not in month_seen:
        month_seen.add(key)
        source = rng.choice(["Sent from Revolut", "Sent from Revolut", "Sent from Vivid Money"])
        cash_tx(day, "DEPOSIT", rng.choice([800, 1000, 1000, 1200, 1500]), source)
        if day != START:
            cash_tx(day, "INTEREST", max(0.01, cash[0] * 0.02 / 12), "")
        trade(day, SAVINGS_PLAN, "BUY", shares_for(SAVINGS_PLAN, day, 300))
        if rng.random() < 0.18 and cash[0] > 1500:
            cash_tx(day + timedelta(days=rng.randint(3, 20)) if day + timedelta(days=20) <= END else day,
                    "WITHDRAWAL", -rng.choice([200, 300, 500, 750, 1000]),
                    "Scalable Capital Broker withdrawal")
    for isin, months, dps in [(h[0], h[6], h[5]) for h in HELD]:
        if dps and day.month in months and day.day <= 7 and day.weekday() == 2 and held(isin) > 0:
            gross = held(isin) * dps
            cash_tx(day, "DISTRIBUTION", gross * (1 - TAX), NAMES[isin], related=isin)
    for isin, when in CLOSE_OUT.items():
        if day == when and held(isin) > 0:
            trade(day, isin, "SELL", held(isin))
    if rng.random() < 0.32:
        open_names = [i for i, _ in weights if held(i) > 0 and i != SAVINGS_PLAN]
        if open_names and rng.random() < 0.38:
            isin = rng.choice(open_names)
            trade(day, isin, "SELL", held(isin) * rng.choice([0.25, 0.33, 0.5, 0.5, 1.0]))
        else:
            pool = [i for i, w in weights for _ in range(w)
                    if not (i in CLOSE_OUT and day >= CLOSE_OUT[i] - timedelta(days=120))]
            isin = rng.choice(pool)
            budget = min(cash[0] * 0.55, rng.uniform(400, 2600))
            trade(day, isin, "BUY", shares_for(isin, day, budget))
    if day.month == 1 and day.day <= 7 and day.weekday() == 0 and day.year > START.year:
        cash_tx(day, "TAX_RETURN", rng.uniform(8, 60), "")

# The last deposit is still on its way, as one usually is.
cash_tx(END - timedelta(days=1), "DEPOSIT", 1000, "Sent from Revolut", status="CONFIRMED")


def envelope(command, result):
    return {"ok": True, "command": command,
            "data": {"account_id": "acct_0000000000000000", "portfolio_id": "pf_00000000000000000",
                     "resolution": {"account": "EXPLICIT_SINGLE", "portfolio": "EXPLICIT_SINGLE"},
                     "result": {"account_id": "acct_0000000000000000",
                                "portfolio_id": "pf_00000000000000000", **result}}}


def write(name, body):
    (HERE / name).write_text(json.dumps(body, indent=1, ensure_ascii=False) + "\n")


# Start from the test fixtures for everything this does not model, then overwrite.
for old in HERE.glob("*.json"):
    old.unlink()
for source in BASE.iterdir():
    if source.is_file() and not source.name.startswith(("broker-chart-", "broker-transaction-details-")):
        shutil.copy(source, HERE / source.name)
shutil.rmtree(HERE / "finance", ignore_errors=True)
shutil.copytree(BASE / "finance", HERE / "finance")

items.sort(key=lambda it: it["last_event_datetime"], reverse=True)
write("broker-transactions.json", envelope("broker.transactions", {
    "count": len(items), "cursor": None,
    "input": {"cursor": None, "fromTime": None, "pageSize": 100, "toTime": None}, "items": items}))

holdings = []
for isin, name, *_ in HELD:
    qty = held(isin)
    if qty <= 1e-9:
        continue
    cost = sum(q * p for q, p in lots[isin]) / qty
    last = PRICES[isin][END]
    holdings.append({"isin": isin, "name": name, "quantity": round(qty, 3),
                     "fifo_price": round(cost, 4), "quote_mid_price": last, "quote_currency": "EUR",
                     "quote_is_outdated": False, "quote_timestamp_utc": STAMP,
                     "security_type": "STOCK", "valuation": round(qty * last, 2),
                     "valuation_currency": "EUR", "blocked_quantity": 0, "pending_quantity": 0})
holdings.sort(key=lambda h: h["valuation"], reverse=True)
write("broker-holdings.json", envelope("broker.holdings", {"count": len(holdings), "items": holdings}))

securities = round(sum(h["valuation"] for h in holdings), 2)
balance = round(cash[0], 2)
overview = json.loads((BASE / "broker-overview.json").read_text())
overview["data"]["result"]["valuation"] = {"total": round(securities + balance, 2),
                                           "securities": securities, "crypto": 0}
overview["data"]["result"]["timestamps"] = {"inventory_timestamp_utc": STAMP,
                                            "valuation_timestamp_utc": STAMP}
write("broker-overview.json", overview)

breakdown = json.loads((BASE / "broker-cash-breakdown.json").read_text())
for key in ("cash_balance", "buying_power", "buying_power_without_credit"):
    breakdown["data"]["result"][key] = balance
write("broker-cash-breakdown.json", breakdown)

watch = [{"isin": isin, "name": name, "quote_mid_price": PRICES[isin][END], "quote_currency": "EUR",
          "quote_is_outdated": False, "quote_timestamp_utc": STAMP, "security_type": "STOCK"}
         for isin, name, *_ in WATCH + [h for h in HELD if h[0] in CLOSE_OUT]]
write("broker-watchlist.json", envelope("broker.watchlist", {"count": len(watch), "items": watch}))

for isin in PRICES:
    for frame, days in (("3m", 65), ("6m", 130)):
        points = [{"mid_price": PRICES[isin][d], "timestamp_utc": d.isoformat() + "T21:59:00.000Z"}
                  for d in DAYS[-days:]]
        write(f"broker-chart-isin-{isin}-timeframe-{frame}.json", {
            "ok": True, "command": "broker.chart",
            "data": {"isin": isin, "currency": "EUR", "timeframe": frame, "source": "FIXTURE",
                     "point_count": len(points), "closing_reference_point": points[0],
                     "data_points": points}})

print(f"{len(items)} transactions, {len(holdings)} holdings, {len(watch)} watched; "
      f"securities {securities:,.2f} + cash {balance:,.2f} = {securities + balance:,.2f}")
