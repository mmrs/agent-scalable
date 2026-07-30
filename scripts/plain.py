"""Turn signals into sentences a person can act on.

The engine speaks in rules and thresholds because that is what makes it
testable. Nobody should have to read that. This module is the only place that
decides how a finding is *said* — one instrument at a time, in money first and
percentages second, because "down €2,488" lands where "-58.10% vs -15.00%"
does not.

Rule of thumb here: if a sentence needs the reader to know what `lot_loss`
means, it is written wrong.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Sequence

from signals import Signal

# What each rule means, said plainly. `{}` placeholders are filled per signal.
PHRASES = {
    "lot_loss": "past the point where you said you'd want to think about selling",
    "stop_loss": "past the point where you said you'd want to think about selling",
    "lot_gain": "past the profit level where you said you'd want to consider taking money off the table",
    "take_profit": "past the profit level where you said you'd want to consider taking money off the table",
    "drawdown": "well below its recent high — cheaper than it has been for months",
    "sma_cross": "its short-term average price has crossed its long-term one, which often marks a change of direction",
    "move": "moved sharply today",
    "concentration": "a big enough slice of everything you own that one bad day hurts",
    "cash_drag": "sitting in cash rather than invested",
    "lot_milestone": "passed a round-number profit mark",
}

ADVICE = {
    "SELL": "Worth reviewing",
    "TRIM": "Worth considering taking some profit",
    "BUY": "Worth a look if you want more",
    "WATCH": "Just so you know",
    "INFO": "For information",
}


@dataclass
class Item:
    """Everything worth saying about one instrument, gathered together."""

    isin: str
    name: str
    signals: list[Signal] = field(default_factory=list)
    price: float | None = None
    quantity: float | None = None
    cost: float | None = None
    value: float | None = None
    lots: int = 0

    @property
    def profit(self) -> float | None:
        if self.value is None or self.cost is None:
            return None
        return self.value - self.cost

    @property
    def profit_pct(self) -> float | None:
        if self.cost in (None, 0) or self.value is None:
            return None
        return (self.value / self.cost - 1.0) * 100.0

    @property
    def held(self) -> bool:
        return self.quantity is not None

    @property
    def action(self) -> str:
        actions = {s.action for s in self.signals}
        if not self.held:
            # You cannot sell or trim what you do not own. A death cross on a
            # watchlist name is a reason not to buy yet, not a reason to sell.
            if "BUY" in actions:
                return "BUY"
            return "WATCH"
        for a in ("SELL", "TRIM", "BUY", "WATCH", "INFO"):
            if a in actions:
                return a
        return "INFO"

    @property
    def discount(self) -> float | None:
        """How far below its recent high — the reason a watchlist name is here."""
        for s in self.signals:
            if s.rule == "drawdown" and s.value is not None:
                return s.value
        return None

    @property
    def weight(self) -> float:
        """Money at stake, for things you own.

        Watchlist names always score zero here, which is why they must be
        ranked separately — sorting them into the same list buries every
        buying idea beneath every loss.
        """
        return abs(self.profit or 0.0)


def split(items: Sequence[Item]) -> tuple[list[Item], list[Item]]:
    """Things you own vs. things you're watching.

    They answer different questions — "should I do something about this?" and
    "is this worth buying?" — and they rank on different scales, so mixing them
    in one list means one of the two is always invisible.
    """
    owned = sorted((i for i in items if i.held), key=lambda i: -i.weight)
    watching = sorted((i for i in items if not i.held),
                      key=lambda i: -(i.discount or 0.0))
    return owned, watching


def describe_opportunity(item: Item, currency: str) -> str:
    """One line for a watchlist name — the discount is the whole point."""
    price = money(item.price, currency, 2)
    if item.discount is not None:
        return f"{price} — about {item.discount:.0f}% below its recent high."
    return f"{price} today."


def gather(signals: Sequence[Signal], ctx) -> list[Item]:
    """Group signals by instrument and attach the money behind each one."""
    holdings = {h.isin: h for h in ctx.holdings}
    watch = {w.isin: w for w in ctx.watchlist}
    items: dict[str, Item] = {}

    for s in signals:
        if s.isin not in items:
            held = holdings.get(s.isin)
            item = Item(isin=s.isin, name=s.name)
            if held:
                item.price = held.price
                item.quantity = held.quantity
                item.value = held.value
                item.lots = len(ctx.ledger.open_lots(s.isin))
                # The broker's own FIFO cost is authoritative — it accounts
                # for corporate actions and transfers the transaction feed
                # may not express. The ledger is for per-purchase detail.
                avg = held.avg_cost or ctx.ledger.average_cost(s.isin)
                item.cost = avg * held.quantity if avg else None
            elif s.isin in watch:
                item.price = watch[s.isin].price
            items[s.isin] = item
        items[s.isin].signals.append(s)

    return sorted(items.values(), key=lambda i: -i.weight)


def money(value: float | None, currency: str, decimals: int = 0) -> str:
    if value is None:
        return "—"
    return f"{currency} {value:,.{decimals}f}"


def describe(item: Item, currency: str) -> str:
    """One sentence saying what happened and what it's worth."""
    held = item.quantity is not None
    if held and item.profit is not None:
        direction = "up" if item.profit >= 0 else "down"
        return (
            f"You own {item.quantity:,.0f} share{'s' if item.quantity != 1 else ''}, "
            f"bought for {money(item.cost, currency)}. "
            f"They're worth {money(item.value, currency)} now — "
            f"{direction} {money(abs(item.profit), currency)} "
            f"({item.profit_pct:+.0f}%)."
        )
    if held:
        return f"You own {item.quantity:,.0f} shares, now worth {money(item.value, currency)}."
    return f"On your watchlist, currently {money(item.price, currency, 2)}."


def reason(item: Item) -> str:
    """Why the agent raised it — in words, not rule names."""
    rules = [s.rule for s in item.signals]
    seen: list[str] = []
    for rule in rules:
        phrase = PHRASES.get(rule)
        if phrase and phrase not in seen:
            seen.append(phrase)
    if not seen:
        return ""
    if len(seen) == 1:
        return f"It's {seen[0]}."
    return f"It's {seen[0]}, and {seen[1]}."


def lot_note(item: Item, currency: str) -> str | None:
    """Say something about individual purchases only when it adds information."""
    lot_signals = [s for s in item.signals if s.lot_id]
    if not lot_signals:
        return None
    worst = max(lot_signals, key=lambda s: abs(s.value or 0))
    count = max((s.group_count for s in lot_signals), default=1)
    if count > 1 and item.lots:
        if count >= item.lots:
            return f"Every one of your {item.lots} purchases is affected."
        return f"{count} of your {item.lots} purchases are affected."
    bought = worst.evidence.get("bought")
    if bought:
        return (f"The purchase from {bought} is the one that stands out "
                f"({worst.value:+.0f}%).")
    return None
