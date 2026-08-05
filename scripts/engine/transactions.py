"""Fetch the settled buy/sell history — the input for the realized P/L report.

Deliberately lean: it pages through `sc broker transactions` once and normalizes
each settled trade to a `Trade`. No incremental sync, no lot ledger — the
realized-P/L engine (`realized.py`) consumes the list directly. Only genuine
buys and sells are kept; cancellations, transfers, dividends and fees are dropped
because they don't produce a trading gain.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import date, datetime

from core.config import Config, load as load_config
from broker.normalize import as_date, as_datetime, as_number, body, pick
from broker.sc_client import ScClient

MAX_PAGES = 500  # runaway-pagination backstop, not an expected limit

# Only a completed trade moves cash and produces a realized event. This is an
# allow-list on purpose: a deny-list fails open — a still-resting PENDING order
# (or any status a future `sc` release adds) would slip through and be counted
# as a real sale at whatever `amount` it carries. An unfilled limit sell carries
# amount 0, so it lands as a phantom -100% disposal against its FIFO cost basis.
# Dropping anything we can't confirm settled is the safe direction (rule #3):
# omit rather than invent.
_COMPLETED_STATUSES = {"settled", "filled"}


@dataclass
class Trade:
    tx_id: str
    isin: str
    name: str
    kind: str          # "buy" | "sell"
    when: date
    quantity: float
    # Signed cash that moved, fees included: a buy is negative (paid out), a sell
    # positive (received). |amount| / quantity is the per-share price net of fees.
    amount: float
    currency: str
    # Full timestamp. FIFO depends on it: a buy and sell on the SAME day must be
    # matched in clock order, or a same-day round-trip's sell can consume an older
    # lot and report the wrong gain. Ordering by date alone silently mis-costs those.
    at: datetime | None = None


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
