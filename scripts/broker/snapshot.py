"""Assemble the current portfolio into one Context.

Cheap and stateless: holdings and watchlist are two CLI calls and carry their own
quotes; overview and cash-breakdown add two more. No transaction sync, no lot
ledger, no chart cache — the blended average cost the broker reports on each
holding is all the verdict engine needs.
"""

from __future__ import annotations

import json
from dataclasses import dataclass, field
from datetime import date, datetime
from pathlib import Path

from core.config import Config, load as load_config
from broker.normalize import (
    Holding, Portfolio, WatchItem,
    normalize_holdings, normalize_portfolio, normalize_watchlist,
)
from broker.sc_client import ScClient
from engine.signals import Context


@dataclass
class Snapshot:
    context: Context
    taken_at: datetime
    calls: int
    issues: list[str] = field(default_factory=list)  # unpriced holdings, etc.

    @property
    def holdings(self) -> list[Holding]:
        return list(self.context.holdings)

    @property
    def watchlist(self) -> list[WatchItem]:
        return list(self.context.watchlist)

    @property
    def portfolio(self) -> Portfolio:
        return self.context.portfolio


def take(
    cfg: Config | None = None,
    client: ScClient | None = None,
    *,
    as_of: date | None = None,
) -> Snapshot:
    cfg = cfg or load_config()
    client = client or ScClient(cfg)
    calls = 0
    now = datetime.now()

    raw_holdings = client.holdings(); calls += 1
    raw_watchlist = client.watchlist(); calls += 1
    unpriced: list[str] = []
    holdings = normalize_holdings(raw_holdings, base_currency=cfg.currency,
                                  issues=unpriced)
    watchlist = normalize_watchlist(raw_watchlist, base_currency=cfg.currency)

    raw_overview: object = {}
    raw_cash: object = None
    try:
        raw_overview = client.overview(); calls += 1
    except Exception:
        pass
    try:
        raw_cash = client.cash_breakdown(); calls += 1
    except Exception:
        pass
    portfolio = normalize_portfolio(raw_overview, base_currency=cfg.currency,
                                    holdings=holdings, cash_raw=raw_cash)

    context = Context(
        cfg=cfg, holdings=holdings, watchlist=watchlist, portfolio=portfolio,
        as_of=as_of or date.today(),
    )
    return Snapshot(context=context, taken_at=now, calls=calls, issues=unpriced)


def persist(snapshot: Snapshot, cfg: Config) -> Path:
    """Write a point-in-time record, for history and for debugging a past call."""
    directory = cfg.data_dir / "snapshots"
    directory.mkdir(parents=True, exist_ok=True)
    path = directory / f"{snapshot.taken_at:%Y-%m-%dT%H%M}.json"
    ctx = snapshot.context
    path.write_text(json.dumps({
        "taken_at": snapshot.taken_at.isoformat(timespec="seconds"),
        "calls": snapshot.calls,
        "portfolio": {
            "total_value": ctx.portfolio.total_value,
            "cash": ctx.portfolio.cash,
            "currency": ctx.portfolio.currency,
        },
        "holdings": [
            {
                "isin": h.isin, "name": h.name, "ticker": h.ticker,
                "quantity": h.quantity, "price": h.price, "prev_close": h.prev_close,
                "avg_cost": h.avg_cost, "value": h.value,
                "unrealized_abs": h.unrealized_abs, "unrealized_pct": h.unrealized_pct,
            } for h in ctx.holdings
        ],
        "watchlist": [
            {"isin": w.isin, "name": w.name, "ticker": w.ticker,
             "price": w.price, "prev_close": w.prev_close} for w in ctx.watchlist
        ],
        "issues": snapshot.issues,
    }, indent=2), encoding="utf-8")
    return path


def prune_snapshots(cfg: Config) -> int:
    keep_days = int(cfg.get("monitor.snapshot_retention_days"))
    directory = cfg.data_dir / "snapshots"
    if not directory.exists():
        return 0
    cutoff = datetime.now().timestamp() - keep_days * 86400
    removed = 0
    for path in directory.glob("*.json"):
        if path.stat().st_mtime < cutoff:
            path.unlink()
            removed += 1
    return removed
