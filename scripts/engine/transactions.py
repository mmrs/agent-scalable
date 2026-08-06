"""Fetch the settled buy/sell history — the input for the realized P/L report.

Pages through `sc broker transactions` once, normalizing each settled trade to
a `Trade`. No incremental sync, no lot ledger. Cancellations, transfers,
dividends and fees are dropped — they don't produce a trading gain.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import date, datetime

from core.config import Config, load as load_config
from broker.normalize import as_date, as_datetime, as_number, body, pick
from broker.sc_client import ScClient

MAX_PAGES = 500  # runaway-pagination backstop, not an expected limit

# Allow-list, not a deny-list: a deny-list lets an unknown/PENDING status slip
# through as a real sale — an unfilled limit sell carries amount 0, which lands
# as a phantom -100% disposal. Unconfirmed-settled is always dropped, never guessed.
_COMPLETED_STATUSES = {"settled", "filled"}


@dataclass
class Trade:
    tx_id: str
    isin: str
    name: str
    kind: str          # "buy" | "sell"
    when: date
    quantity: float
    amount: float       # signed, fees included: buy negative, sell positive
    currency: str
    at: datetime | None = None   # full timestamp — FIFO needs clock order for same-day trades


def _kind(side: str) -> str:
    s = (side or "").strip().lower()
    if "buy" in s:
        return "buy"
    if "sell" in s:
        return "sell"
    return "other"


def _cursor(raw) -> str | None:
    value = pick(body(raw), "cursor", "nextCursor", "paging.nextCursor",
                 "pageInfo.endCursor", "next")
    return value if isinstance(value, str) and value else None


def fetch(cfg: Config | None = None, client: ScClient | None = None) -> list[Trade]:
    cfg = cfg or load_config()
    client = client or ScClient(cfg)

    out: list[Trade] = []
    cursor: str | None = None
    for _ in range(MAX_PAGES):
        flags: dict = {"page_size": 100}
        if cursor:
            flags["cursor"] = cursor
        raw = client.transactions(**flags)

        rows = _rows(raw)
        for r in rows:
            if pick(r, "is_cancellation", "isCancellation", default=False) is True:
                continue
            status = str(pick(r, "status", "state", default="") or "").lower()
            if status not in _COMPLETED_STATUSES:
                continue
            kind = _kind(str(pick(r, "side", "direction", default="") or ""))
            if kind == "other":
                continue  # transfers, dividends, fees — no trading gain
            date_raw = pick(r, "last_event_datetime", "date", "executedAt",
                            "timestamp", "tradeDate", "settlementDate", "createdAt")
            when = as_date(date_raw)
            at = as_datetime(date_raw)
            qty = as_number(pick(r, "quantity", "shares", "units"))
            amount = as_number(pick(r, "amount", "total", "totalAmount",
                                    "netAmount", "grossAmount"))
            isin = pick(r, "isin", "instrument.isin", "security.isin", default=None)
            if when is None or not qty or amount is None or isin is None:
                continue
            out.append(Trade(
                tx_id=str(pick(r, "id", "transactionId", "reference", "uuid", default="?")),
                isin=str(isin),
                name=str(pick(r, "description", "name", "instrument.name", default=isin)),
                kind=kind, when=when, quantity=abs(qty), amount=amount,
                currency=str(pick(r, "currency", "currencyCode", default=cfg.currency)),
                at=at,
            ))

        cursor = _cursor(raw)
        if not cursor or not rows or client.offline:
            break

    out.sort(key=lambda t: (t.at or datetime(t.when.year, t.when.month, t.when.day),
                            t.tx_id))
    return out


def _rows(raw) -> list[dict]:
    from broker.normalize import unwrap
    return unwrap(raw, "items", "transactions", "data", "results")
