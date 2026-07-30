"""FIFO lot ledger — every purchase tracked as its own position.

This is what lets the agent say "you bought 5 Apple on 12.01.2025 at €231.60,
it's now €292.40, +26.2%" instead of only knowing a blended average cost. A
single position can hold lots that are simultaneously deep in profit and
underwater; a blended average hides exactly the ones worth acting on.

Sells consume the oldest open lot first (FIFO), which matches German tax
treatment and Scalable's own reporting.

The ledger never guesses. If the transaction history is incomplete — a position
transferred in from another broker, or history the API does not reach back far
enough to cover — the quantities will not reconcile against `holdings`, and that
is reported as a warning rather than papered over.
"""

from __future__ import annotations

import json
from dataclasses import dataclass, field, asdict
from datetime import date, datetime
from pathlib import Path
from typing import Iterable, Sequence

from normalize import Holding, Transaction


@dataclass
class Lot:
    lot_id: str
    isin: str
    name: str
    tx_id: str
    when: date
    qty_bought: float
    qty_open: float
    price: float          # per-share entry price, fees excluded
    fees: float
    currency: str

    @property
    def closed(self) -> bool:
        return self.qty_open <= 1e-9

    @property
    def cost_open(self) -> float:
        """What the still-open shares cost, fees apportioned."""
        if self.qty_bought <= 0:
            return 0.0
        share = self.qty_open / self.qty_bought
        return self.qty_open * self.price + self.fees * share

    def days_held(self, as_of: date | None = None) -> int:
        # Settlement can date a transaction slightly ahead of "today"; a lot held
        # for -2 days is nonsense to show anyone.
        return max(0, ((as_of or date.today()) - self.when).days)

    def to_dict(self) -> dict:
        body = asdict(self)
        body["when"] = self.when.isoformat()
        return body

    @classmethod
    def from_dict(cls, body: dict) -> Lot:
        body = dict(body)
        body["when"] = date.fromisoformat(body["when"])
        return cls(**body)


@dataclass
class LotView:
    """A lot valued against the current quote."""

    lot: Lot
    price: float
    as_of: date

    @property
    def gain_pct(self) -> float:
        if self.lot.price <= 0:
            return 0.0
        return (self.price / self.lot.price - 1.0) * 100.0

    @property
    def gain_abs(self) -> float:
        return (self.price - self.lot.price) * self.lot.qty_open

    @property
    def value(self) -> float:
        return self.price * self.lot.qty_open

    @property
    def days_held(self) -> int:
        return self.lot.days_held(self.as_of)

    def price_at_pct(self, pct: float) -> float:
        """The price this lot would need for a given gain — 'needs €334.68'."""
        return self.lot.price * (1.0 + pct / 100.0)


@dataclass
class Warning_:
    kind: str
    isin: str | None
    message: str


@dataclass
class Ledger:
    lots: list[Lot] = field(default_factory=list)
    warnings: list[Warning_] = field(default_factory=list)
    built_at: str = ""

    # ── queries ──────────────────────────────────────────────────────────────

    def open_lots(self, isin: str | None = None) -> list[Lot]:
        out = [l for l in self.lots if not l.closed]
        if isin:
            out = [l for l in out if l.isin == isin]
        return sorted(out, key=lambda l: l.when)

    def by_isin(self) -> dict[str, list[Lot]]:
        grouped: dict[str, list[Lot]] = {}
        for lot in self.open_lots():
            grouped.setdefault(lot.isin, []).append(lot)
        return grouped

    def open_quantity(self, isin: str) -> float:
        return sum(l.qty_open for l in self.open_lots(isin))

    def average_cost(self, isin: str) -> float | None:
        lots = self.open_lots(isin)
        qty = sum(l.qty_open for l in lots)
        if qty <= 0:
            return None
        return sum(l.cost_open for l in lots) / qty

    def views(self, isin: str, price: float, as_of: date) -> list[LotView]:
        return [LotView(lot=l, price=price, as_of=as_of) for l in self.open_lots(isin)]

    # ── persistence ──────────────────────────────────────────────────────────

    def save(self, path: Path) -> None:
        path.parent.mkdir(parents=True, exist_ok=True)
        body = {
            "built_at": self.built_at,
            "lots": [l.to_dict() for l in self.lots],
            "warnings": [asdict(w) for w in self.warnings],
        }
        path.write_text(json.dumps(body, indent=2), encoding="utf-8")

    @classmethod
    def load(cls, path: Path) -> Ledger:
        if not path.exists():
            return cls()
        body = json.loads(path.read_text(encoding="utf-8"))
        return cls(
            lots=[Lot.from_dict(l) for l in body.get("lots", [])],
            warnings=[Warning_(**w) for w in body.get("warnings", [])],
            built_at=body.get("built_at", ""),
        )


def lot_symbol(name: str | None, isin: str) -> str:
    """A short, readable label for lot ids.

    Scalable exposes no ticker, so this is derived from the instrument name —
    `APPLE-20250112-01` beats `1005-20250112-01` when the whole point is that
    you can recognise which purchase is being talked about.
    """
    for word in (name or "").split():
        letters = "".join(c for c in word if c.isalnum())
        if len(letters) >= 2:
            return letters[:6].upper()
    return isin[-4:]


def _lot_id(symbol: str, when: date, seq: int) -> str:
    return f"{symbol}-{when:%Y%m%d}-{seq:02d}"


def build(
    transactions: Iterable[Transaction],
    *,
    symbols: dict[str, str] | None = None,
    method: str = "fifo",
) -> Ledger:
    """Replay the transaction history into a lot ledger.

    Deterministic: same transactions in, same ledger out, regardless of the
    order they arrived from the API.
    """
    if method != "fifo":
        raise ValueError(f"Unsupported lot method {method!r}; only 'fifo' is implemented.")

    symbols = symbols or {}
    ledger = Ledger(built_at=datetime.now().isoformat(timespec="seconds"))

    relevant = [t for t in transactions if t.isin and t.kind in {"buy", "sell"}]
    # Replay in clock order. Sorting by date alone put same-day sells
    # ahead of the buys that supplied them, silently dropping the shares.
    relevant.sort(key=lambda t: t.sort_key)

    seq_by_key: dict[tuple[str, date], int] = {}
    open_by_isin: dict[str, list[Lot]] = {}

    for tx in relevant:
        assert tx.isin is not None
        if tx.quantity is None or tx.quantity <= 0:
            ledger.warnings.append(Warning_(
                kind="unusable_transaction", isin=tx.isin,
                message=f"{tx.kind} {tx.tx_id} on {tx.when} has no usable quantity — skipped.",
            ))
            continue

        if tx.kind == "buy":
            if tx.price is None:
                ledger.warnings.append(Warning_(
                    kind="unusable_transaction", isin=tx.isin,
                    message=f"buy {tx.tx_id} on {tx.when} has no price — skipped.",
                ))
                continue
            symbol = symbols.get(tx.isin) or lot_symbol(tx.name, tx.isin)
            key = (tx.isin, tx.when)
            seq_by_key[key] = seq_by_key.get(key, 0) + 1
            lot = Lot(
                lot_id=_lot_id(symbol, tx.when, seq_by_key[key]),
                isin=tx.isin,
                name=tx.name or tx.isin,
                tx_id=tx.tx_id,
                when=tx.when,
                qty_bought=tx.quantity,
                qty_open=tx.quantity,
                price=tx.price,
                fees=tx.fees,
                currency=tx.currency,
            )
            ledger.lots.append(lot)
            open_by_isin.setdefault(tx.isin, []).append(lot)
            continue

        # sell — consume oldest open lots first
        remaining = tx.quantity
        queue = sorted(open_by_isin.get(tx.isin, []), key=lambda l: (l.when, l.lot_id))
        for lot in queue:
            if remaining <= 1e-9:
                break
            take = min(lot.qty_open, remaining)
            lot.qty_open -= take
            remaining -= take
        if remaining > 1e-6:
            ledger.warnings.append(Warning_(
                kind="unmatched_sell", isin=tx.isin,
                message=(
                    f"Sell {tx.tx_id} on {tx.when} disposed of {remaining:g} more "
                    f"{tx.name or tx.isin} than the known history accounts for. "
                    f"Lot-level figures for this instrument are incomplete — most "
                    f"likely the position predates the transaction history, or was "
                    f"transferred in."
                ),
            ))

    return ledger


def reconcile(
    ledger: Ledger,
    holdings: Sequence[Holding],
    *,
    tolerance: float,
) -> list[Warning_]:
    """Do the lots add up to what the broker says you own?

    A mismatch is surfaced, never silently resolved in favour of either side.
    """
    issues: list[Warning_] = []
    held = {h.isin: h for h in holdings}

    for isin, holding in held.items():
        tracked = ledger.open_quantity(isin)
        if abs(tracked - holding.quantity) > tolerance:
            issues.append(Warning_(
                kind="quantity_mismatch", isin=isin,
                message=(
                    f"{holding.name}: broker reports {holding.quantity:g} shares, "
                    f"lot ledger accounts for {tracked:g}. Lot-scoped signals for "
                    f"this position may be incomplete."
                ),
            ))

    for isin in ledger.by_isin():
        if isin not in held:
            issues.append(Warning_(
                kind="orphan_lots", isin=isin,
                message=(
                    f"Ledger holds open lots for {isin} but it is not in current "
                    f"holdings. Likely a sale the sync has not picked up yet."
                ),
            ))

    return issues
