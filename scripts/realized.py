"""FIFO realized profit/loss from a trade history — what you actually made on sales.

Only *sold* shares produce a realized event. Each sell is matched against the
oldest still-open buys for that instrument (FIFO — the method Scalable and German
tax use), and the realized gain is the sell proceeds (net of fees) minus the buy
cost of the matched shares (fees included). Current holdings are ignored entirely:
this answers "did the things I sold make money", not "am I up on paper".

A sell with no matching buy in the history — shares transferred in from another
broker, or predating what the API exposes — has no cost basis, so its gain cannot
be computed. Those are surfaced as `unmatched`, never guessed.
"""

from __future__ import annotations

from collections import defaultdict, deque
from dataclasses import dataclass
from datetime import date
from typing import Sequence

_EPS = 1e-9


@dataclass
class Sale:
    """One realized event: `qty` shares of `isin` sold, matched to their buy cost."""

    when: date
    isin: str
    name: str
    qty: float
    proceeds: float          # net cash received for the matched shares
    cost: float              # buy cost of those shares (FIFO, fees included)

    @property
    def gain(self) -> float:
        return self.proceeds - self.cost

    @property
    def gain_pct(self) -> float | None:
        return (self.proceeds / self.cost - 1.0) * 100.0 if self.cost else None


@dataclass
class Unmatched:
    when: date
    name: str
    qty: float


@dataclass
class Report:
    sales: list[Sale]
    unmatched: list[Unmatched]
    currency: str

    @property
    def total(self) -> float:
        return sum(s.gain for s in self.sales)

    @property
    def realized_count(self) -> int:
        return len(self.sales)

    def by_period(self, granularity: str) -> list[dict]:
        """Per-period realized gain and running cumulative. granularity: month|year."""
        if granularity == "year":
            key = lambda d: f"{d.year:04d}"
        else:
            key = lambda d: f"{d.year:04d}-{d.month:02d}"
        agg: dict[str, float] = defaultdict(float)
        for s in self.sales:
            agg[key(s.when)] += s.gain
        rows, cum = [], 0.0
        for k in sorted(agg):
            cum += agg[k]
            rows.append({"key": k, "gain": agg[k], "cum": cum})
        return rows

    def by_instrument(self) -> list[dict]:
        """Total realized gain per sold instrument, biggest winners/losers first."""
        agg: dict[str, dict] = {}
        for s in self.sales:
            row = agg.setdefault(s.isin, {"name": s.name, "gain": 0.0,
                                          "proceeds": 0.0, "cost": 0.0, "qty": 0.0})
            row["gain"] += s.gain
            row["proceeds"] += s.proceeds
            row["cost"] += s.cost
            row["qty"] += s.qty
        out = list(agg.values())
        out.sort(key=lambda r: -r["gain"])
        return out


def compute(trades: Sequence, currency: str = "EUR") -> Report:
    """Trades must be in chronological order (transactions.fetch already sorts them)."""
    lots: dict[str, deque] = defaultdict(deque)   # isin -> deque([qty, cost_per_share, name])
    sales: list[Sale] = []
    unmatched: list[Unmatched] = []

    for t in trades:
        if not t.quantity:
            continue
        price_per_share = abs(t.amount) / t.quantity

        if t.kind == "buy":
            lots[t.isin].append([t.quantity, price_per_share, t.name])
            continue

        # sell: consume oldest lots first
        remaining, cost, matched = t.quantity, 0.0, 0.0
        queue = lots[t.isin]
        while remaining > _EPS and queue:
            lot = queue[0]
            take = min(remaining, lot[0])
            cost += take * lot[1]
            matched += take
            lot[0] -= take
            remaining -= take
            if lot[0] <= _EPS:
                queue.popleft()

        if matched > _EPS:
            sales.append(Sale(when=t.when, isin=t.isin, name=t.name, qty=matched,
                              proceeds=price_per_share * matched, cost=cost))
        if remaining > _EPS:
            unmatched.append(Unmatched(when=t.when, name=t.name, qty=remaining))

    sales.sort(key=lambda s: s.when)
    return Report(sales=sales, unmatched=unmatched, currency=currency)
