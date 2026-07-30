"""Assemble everything the signal engine needs into one Context.

Cheap by default: holdings and watchlist are two CLI calls and carry their own
quotes. Chart series are per-instrument and therefore expensive, so they are
cached on disk and refreshed once a day — the intraday loop reuses yesterday's
series for SMA and drawdown, which is correct, since a 20/50-day average does
not meaningfully move between 10:00 and 10:30.
"""

from __future__ import annotations

import json
import time
from dataclasses import dataclass
from datetime import date, datetime
from pathlib import Path

from config import Config, load as load_config
from lots import Ledger, Warning_, build as build_ledger, lot_symbol, reconcile
from normalize import (
    Holding, Portfolio, Series, WatchItem,
    normalize_chart, normalize_holdings, normalize_portfolio, normalize_watchlist,
    prev_close_from_series,
)
from sc_client import ScClient
from signals import Context
from transactions import SyncResult, TransactionStore, sync as sync_transactions


@dataclass
class Snapshot:
    context: Context
    sync: SyncResult
    reconciliation: list[Warning_]
    taken_at: datetime
    calls: int

    @property
    def holdings(self) -> list[Holding]:
        return list(self.context.holdings)

    @property
    def portfolio(self) -> Portfolio:
        return self.context.portfolio

    @property
    def ledger(self) -> Ledger:
        return self.context.ledger


def _series_path(cfg: Config, isin: str, timeframe: str) -> Path:
    return cfg.data_dir / "series" / f"{isin}-{timeframe}.json"


def _load_cached_series(path: Path, isin: str, timeframe: str) -> Series | None:
    if not path.exists():
        return None
    body = json.loads(path.read_text(encoding="utf-8"))
    points = [(date.fromisoformat(d), float(c)) for d, c in body.get("points", [])]
    return Series(isin=isin, timeframe=timeframe, points=points) if points else None


def _save_series(path: Path, series: Series, fetched_at: datetime) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps({
        "isin": series.isin,
        "timeframe": series.timeframe,
        "fetched_at": fetched_at.isoformat(timespec="seconds"),
        "points": [[d.isoformat(), c] for d, c in series.points],
    }), encoding="utf-8")


def load_series(
    client: ScClient,
    cfg: Config,
    isins: list[str],
    *,
    refresh: bool,
    counter: list[int],
    verbose: bool = False,
    budget: int | None = None,
) -> dict[str, Series]:
    """Cached chart data.

    `refresh=True` (the daily pass) re-fetches anything not already fetched
    today. `refresh=False` (the intraday loop) serves from cache — a 20/50-day
    average does not move between 10:00 and 10:30 — *except* when there is no
    cache at all. On a cold start, refusing to fetch would leave `drawdown` and
    `sma_cross` reporting "no history" on every cycle until the next refresh
    hour, which reads as "nothing to see" rather than "not checked".
    """
    timeframe = cfg.rule("sma_cross").get("series")
    out: dict[str, Series] = {}
    today = date.today()
    budget = int(cfg.get("monitor.max_chart_fetches_per_run")) if budget is None else budget
    skipped: list[str] = []
    fetched_any = False

    for isin in isins:
        path = _series_path(cfg, isin, timeframe)
        cached = _load_cached_series(path, isin, timeframe)
        fetched_today = False
        if cached and path.exists():
            body = json.loads(path.read_text(encoding="utf-8"))
            fetched_today = body.get("fetched_at", "")[:10] == today.isoformat()

        if cached and (fetched_today or not refresh):
            out[isin] = cached
            continue
        if not refresh and cached is not None:
            continue
        if budget <= 0:
            skipped.append(isin)
            if cached:
                out[isin] = cached
            continue
        budget -= 1
        if fetched_any:
            # Pace the calls: the backend rate-limits, and a burst of chart
            # requests is the one thing in this system that can trip it.
            time.sleep(int(cfg.get("monitor.chart_fetch_delay_ms")) / 1000.0)
        fetched_any = True

        try:
            raw = client.chart(isin, timeframe)
            counter[0] += 1
            series = normalize_chart(raw, isin=isin, timeframe=timeframe)
            if series.points:
                _save_series(path, series, datetime.now())
                out[isin] = series
            elif cached:
                out[isin] = cached
        except Exception:
            # A missing chart degrades drawdown/sma_cross for one instrument;
            # it must not take down the whole run.
            if cached:
                out[isin] = cached

    if skipped and verbose:
        # A silent cap would read as "drawdown found nothing" when it means
        # "drawdown was never checked for these".
        print(f"  note: chart budget reached — {len(skipped)} instrument(s) have no "
              f"price history this run; drawdown and sma_cross skipped for them. "
              f"Raise monitor.max_chart_fetches_per_run to cover them.")
    return out


def take(
    cfg: Config | None = None,
    client: ScClient | None = None,
    *,
    with_charts: bool = False,
    sync_txs: bool = True,
    as_of: date | None = None,
    verbose: bool = False,
    chart_budget: int | None = None,
) -> Snapshot:
    cfg = cfg or load_config()
    client = client or ScClient(cfg)
    calls = [0]
    now = datetime.now()

    raw_holdings = client.holdings(); calls[0] += 1
    raw_watchlist = client.watchlist(); calls[0] += 1
    unpriced: list[str] = []
    holdings = normalize_holdings(raw_holdings, base_currency=cfg.currency,
                                  issues=unpriced)
    watchlist = normalize_watchlist(raw_watchlist, base_currency=cfg.currency)

    raw_overview: object = {}
    raw_cash: object = None
    try:
        raw_overview = client.overview(); calls[0] += 1
    except Exception:
        pass
    try:
        raw_cash = client.cash_breakdown(); calls[0] += 1
    except Exception:
        pass
    portfolio = normalize_portfolio(raw_overview, base_currency=cfg.currency,
                                    holdings=holdings, cash_raw=raw_cash)

    store = TransactionStore(cfg.data_dir / "transactions.json")
    if sync_txs:
        result, store = sync_transactions(client, cfg, store)
        calls[0] += result.pages
        store.save()
    else:
        result = SyncResult(all=store.sorted())

    symbols = {h.isin: (h.ticker or lot_symbol(h.name, h.isin)) for h in holdings}
    ledger = build_ledger(result.all, symbols=symbols, method=cfg.get("lots.method"))
    ledger.save(cfg.data_dir / "lots.json")

    issues = [Warning_(kind="unpriced_holding", isin=None, message=m) for m in unpriced]
    if cfg.get("activity.reconciliation_warnings"):
        issues += reconcile(ledger, holdings,
                            tolerance=float(cfg.get("lots.reconcile_tolerance")))

    isins = [h.isin for h in holdings] + [w.isin for w in watchlist]
    series = load_series(client, cfg, isins, refresh=with_charts, counter=calls,
                         verbose=verbose, budget=chart_budget)

    # Neither holdings nor watchlist reports a previous close, so the `move`
    # rule would never evaluate. Derive it from the daily series already cached
    # for SMA and drawdown — free, and consistent across both surfaces.
    today = as_of or date.today()
    for item in [*holdings, *watchlist]:
        if item.prev_close is None and item.isin in series:
            item.prev_close = prev_close_from_series(series[item.isin], today)

    # Recompute now that previous closes exist: the portfolio was first built
    # before the series were loaded, so its day change was necessarily unknown.
    portfolio = normalize_portfolio(raw_overview, base_currency=cfg.currency,
                                    holdings=holdings, cash_raw=raw_cash)

    context = Context(
        cfg=cfg, holdings=holdings, watchlist=watchlist, portfolio=portfolio,
        ledger=ledger, series=series, as_of=as_of or date.today(),
    )
    return Snapshot(context=context, sync=result, reconciliation=issues,
                    taken_at=now, calls=calls[0])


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
        "reconciliation": [
            {"kind": i.kind, "isin": i.isin, "message": i.message}
            for i in snapshot.reconciliation
        ],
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
