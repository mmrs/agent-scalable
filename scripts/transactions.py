"""Keep a local mirror of the broker's transaction history.

The point is to notice the trades *you* made in the Scalable app. Any
transaction id the store has not seen before is a new event: a manual buy
becomes a tracked lot, a manual sell consumes one.

Sync is incremental with a deliberate overlap window — settlement can back-date
or restate a transaction after it first appears, so re-reading the recent past
each time is cheaper than being wrong about a purchase price.
"""

from __future__ import annotations

import json
from dataclasses import dataclass, field
from datetime import date, datetime, time, timedelta
from pathlib import Path
from zoneinfo import ZoneInfo

from config import Config, load as load_config
from normalize import Transaction, normalize_transactions, next_cursor, unwrap
from sc_client import ScClient

MAX_PAGES = 200  # a runaway-pagination backstop, not an expected limit


def iso_timestamp(day: date, tz_name: str) -> str:
    """Midnight on `day`, as an offset-aware ISO-8601 timestamp.

    The broker rejects a bare `2026-07-23` with `broker_input_invalid` — it
    requires the timezone. Anchoring to the configured market timezone rather
    than UTC keeps the overlap window aligned with trading days.
    """
    return datetime.combine(day, time.min, tzinfo=ZoneInfo(tz_name)).isoformat()


@dataclass
class SyncResult:
    new: list[Transaction] = field(default_factory=list)
    all: list[Transaction] = field(default_factory=list)
    full_refresh: bool = False
    pages: int = 0

    @property
    def new_trades(self) -> list[Transaction]:
        return [t for t in self.new if t.kind in {"buy", "sell"}]


def _tx_to_dict(tx: Transaction) -> dict:
    return {
        "tx_id": tx.tx_id, "isin": tx.isin, "name": tx.name, "kind": tx.kind,
        "when": tx.when.isoformat(), "quantity": tx.quantity, "price": tx.price,
        "fees": tx.fees, "total": tx.total, "currency": tx.currency,
        "status": tx.status, "raw_type": tx.raw_type,
        "at": tx.at.isoformat() if tx.at else None,
    }


def _tx_from_dict(body: dict) -> Transaction:
    body = dict(body)
    body["when"] = date.fromisoformat(body["when"])
    if body.get("at"):
        body["at"] = datetime.fromisoformat(body["at"])
    return Transaction(**body)


class TransactionStore:
    def __init__(self, path: Path):
        self.path = path
        self._by_id: dict[str, Transaction] = {}
        self.last_synced: str | None = None
        # False until a full refresh has paged all the way to the end. An
        # interrupted first sync — a rate limit, a dropped connection — would
        # otherwise leave a partial history that every later incremental sync
        # treats as complete, silently truncating the lot ledger forever.
        self.history_complete = False
        self._load()

    def _load(self) -> None:
        if not self.path.exists():
            return
        body = json.loads(self.path.read_text(encoding="utf-8"))
        self.last_synced = body.get("last_synced")
        self.history_complete = bool(body.get("history_complete", False))
        for record in body.get("transactions", []):
            tx = _tx_from_dict(record)
            self._by_id[tx.tx_id] = tx

    def save(self) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        body = {
            "last_synced": self.last_synced,
            "history_complete": self.history_complete,
            "count": len(self._by_id),
            "transactions": [_tx_to_dict(t) for t in self.sorted()],
        }
        self.path.write_text(json.dumps(body, indent=2), encoding="utf-8")

    @property
    def empty(self) -> bool:
        return not self._by_id

    @property
    def needs_full_refresh(self) -> bool:
        return self.empty or not self.history_complete

    def sorted(self) -> list[Transaction]:
        return sorted(self._by_id.values(), key=lambda t: (t.when, t.tx_id))

    def latest_date(self) -> date | None:
        return max((t.when for t in self._by_id.values()), default=None)

    def knows(self, tx_id: str) -> bool:
        return tx_id in self._by_id

    def upsert(self, tx: Transaction) -> bool:
        """Returns True if this id had not been seen before."""
        fresh = tx.tx_id not in self._by_id
        self._by_id[tx.tx_id] = tx
        return fresh

    def since(self, when: date) -> list[Transaction]:
        return [t for t in self.sorted() if t.when >= when]


def sync(
    client: ScClient,
    cfg: Config | None = None,
    store: TransactionStore | None = None,
) -> tuple[SyncResult, TransactionStore]:
    cfg = cfg or load_config()
    store = store or TransactionStore(cfg.data_dir / "transactions.json")

    page_size = int(cfg.get("lots.transaction_page_size"))
    overlap = int(cfg.get("lots.resync_overlap_days"))
    currency = cfg.currency

    full_refresh = store.needs_full_refresh
    flags: dict[str, object] = {"page_size": page_size}
    if not full_refresh:
        anchor = store.latest_date()
        if anchor:
            flags["from_time"] = iso_timestamp(anchor - timedelta(days=overlap),
                                               cfg.timezone)

    result = SyncResult(full_refresh=full_refresh)
    cursor: str | None = None
    exhausted = False

    for _ in range(MAX_PAGES):
        page_flags = dict(flags)
        if cursor:
            page_flags["cursor"] = cursor
        raw = client.transactions(**page_flags)

        # How many rows the page actually held, before cancelled and pending
        # ones are filtered out. Paging must be driven by this, not by the
        # filtered result: a page of nothing but cancelled orders is a normal
        # page, and treating it as the end of history silently truncates the
        # ledger — which is exactly how 128 transactions went missing.
        raw_count = len(unwrap(raw, "items", "transactions", "data", "results"))

        batch = normalize_transactions(raw, base_currency=currency)
        result.pages += 1
        for tx in batch:
            if store.upsert(tx):
                result.new.append(tx)

        cursor = next_cursor(raw)
        if not cursor or raw_count == 0:
            exhausted = True
            break
        if client.offline:
            exhausted = True
            break  # fixtures are a single page by construction

    # Only claim the history is complete if we actually reached the end of it.
    if exhausted:
        store.history_complete = True
    store.last_synced = datetime.now().isoformat(timespec="seconds")
    result.all = store.sorted()
    result.new.sort(key=lambda t: (t.when, t.tx_id))
    return result, store


def describe(tx: Transaction, *, currency: str, date_format: str,
             include_label: bool = True) -> str:
    """One-line human description of a detected trade."""
    when = tx.when.strftime(date_format)
    label = "BUY" if tx.kind == "buy" else "SELL" if tx.kind == "sell" else tx.kind.upper()
    if tx.quantity is not None and tx.price is not None:
        body = f"{tx.quantity:g} × {tx.name or tx.isin} @ {currency} {tx.price:,.2f}"
    elif tx.total is not None:
        body = f"{tx.name or tx.isin} — {currency} {tx.total:,.2f}"
    else:
        body = tx.name or tx.isin or tx.tx_id
    return f"{label} · {body} on {when}" if include_label else f"{body} on {when}"


def triggers_for(lot, cfg) -> str:
    """The prices at which this new lot would start suggesting something."""
    gain = cfg.rule("lot_gain", lot.isin)
    loss = cfg.rule("lot_loss", lot.isin)
    up = lot.price * (1 + float(gain.get("threshold_pct")) / 100.0)
    down = lot.price * (1 + float(loss.get("threshold_pct")) / 100.0)
    cur = cfg.currency
    return (f"take-profit {cur} {up:,.2f} "
            f"({float(gain.get('threshold_pct')):+g}%), "
            f"stop-loss {cur} {down:,.2f} "
            f"({float(loss.get('threshold_pct')):+g}%)")


def is_alertable(tx: Transaction, cfg: Config) -> bool:
    mapping = {
        "buy": "activity.alert_on_buy",
        "sell": "activity.alert_on_sell",
        "dividend": "activity.alert_on_dividend",
        "fee": "activity.alert_on_fee",
    }
    key = mapping.get(tx.kind)
    return bool(cfg.get(key)) if key else False
