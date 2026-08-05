"""One earnings-digest pass: which held/watchlist tickers report today, and how
each moved on the last trading day. No LLM.

The price move is read straight from the same broker snapshot the monitor uses
(`Holding.day_change_pct` / `WatchItem.day_change_pct`) — it's already the
broker's own figure in the account's currency, more trustworthy than a public
quote and free (no extra HTTP call). Only the earnings calendar comes from an
external finance API (`finance.py`), since the broker doesn't carry that at all.
A snapshot entry missing `prev_close` falls back to one quote lookup, batched
across every such ticker in a single request.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import date, datetime, timedelta

from chat import alerts as alerts_mod
from broker import mode as mode_mod
from broker import snapshot as snapshot_mod
from core.config import Config, load as load_config
from market.finance import FinanceClient
from broker.sc_client import ScClient

_EPSILON = 1e-9


@dataclass
class EarningsHit:
    """What `alerts.Alert.from_earnings` renders — duck-typed on purpose, same
    pattern as `signals.Verdict` for `from_verdict`."""

    isin: str
    name: str
    ticker: str
    subject: str
    is_estimate: bool
    change_pct: float | None
    held: bool
    horizon: str    # "today" | "tomorrow" — which calendar day this hit is for
    reported: bool = False
    eps_estimate: float | None = None
    eps_actual: float | None = None
    price: float | None = None
    prev_price: float | None = None
    price_lookback_days: int = 1
    currency: str | None = None
    portfolio_pnl_pct: float | None = None


@dataclass
class _Candidate:
    isin: str
    name: str
    ticker: str | None
    symbol: str
    change_pct: float | None
    held: bool
    price: float = 0.0
    prev_close: float | None = None
    currency: str = ""
    unrealized_pct: float | None = None


def _symbol_for(cfg: Config, isin: str, ticker: str | None) -> str | None:
    """The finance-API symbol for one instrument: an explicit `finance_symbol`
    override wins, otherwise the broker's own ticker. Never guessed — an
    instrument with neither is skipped, not defaulted to something plausible."""
    override = cfg.instrument(isin).get("finance_symbol")
    if override:
        return str(override)
    return ticker or None


def _candidates(cfg: Config, snap) -> list[_Candidate]:
    """Every instrument in scope for today's check: holdings always, watchlist
    names too when `earnings.watchlist` is on. An instrument with no finance
    symbol (no ticker and no override) is left out — there's nothing to look up."""
    rows: list[_Candidate] = []
    for h in snap.holdings:
        symbol = _symbol_for(cfg, h.isin, h.ticker)
        if symbol:
            rows.append(_Candidate(h.isin, h.name, h.ticker, symbol, h.day_change_pct, True,
                                   price=h.price, prev_close=h.prev_close, currency=h.currency,
                                   unrealized_pct=h.unrealized_pct))
    if bool(cfg.get("earnings.watchlist")):
        for w in snap.watchlist:
            symbol = _symbol_for(cfg, w.isin, w.ticker)
            if symbol:
                rows.append(_Candidate(w.isin, w.name, w.ticker, symbol, w.day_change_pct, False,
                                       price=w.price, prev_close=w.prev_close, currency=w.currency,
                                       unrealized_pct=None))
    return rows


def _target_date(cfg: Config, today: date, now: datetime) -> tuple[date, str]:
    """Which calendar day this pass evaluates, and its label.

    The bot fires twice a day: an early run to catch what reports *today*,
    and a late one to give advance notice of what reports *tomorrow*. Which
    of the two a given run is follows purely from the current wall-clock time
    (`now`, from `finance.now()` — the same mockable seam `finance.today()`
    already uses) against `earnings.tomorrow_from` — not from which of the
    configured `earnings.times` happened to fire it — so the boundary stays
    correct even if the times themselves are edited later.
    """
    boundary_h, boundary_m = (int(p) for p in str(cfg.get("earnings.tomorrow_from")).split(":"))
    if (now.hour, now.minute) >= (boundary_h, boundary_m):
        return today + timedelta(days=1), "tomorrow"
    return today, "today"


def run(cfg: Config | None = None, client: ScClient | None = None,
        finance: FinanceClient | None = None,
        *, force: bool = False, quiet: bool = False) -> int:
    cfg = cfg or load_config()
    client = client or ScClient(cfg)
    finance = finance or FinanceClient(cfg)

    def say(text: str = "") -> None:
        if not quiet:
            print(text)

    if not bool(cfg.get("earnings.enabled")) and not force:
        say("skipped — earnings.enabled is false")
        return 0

    status = mode_mod.detect(cfg, client)
    say(status.console())

    snap = snapshot_mod.take(cfg, client)
    rows = _candidates(cfg, snap)
    if not rows:
        say("no candidates — no holding/watchlist ticker maps to a finance symbol")
        return 0

    # Fill in a move only where the broker snapshot didn't already carry one,
    # batched into a single quote request across every such ticker.
    missing = [row.symbol for row in rows if row.change_pct is None]
    quotes: dict[str, object] = {}
    if missing:
        try:
            quotes = finance.quotes(missing)
        except Exception as exc:  # noqa: BLE001 — one bad batch must not break the pass
            say(f"quote lookup failed: {exc}")

    move_threshold = float(cfg.get("earnings.move_alert_pct"))
    lookback_days = int(cfg.get("earnings.price_lookback_days"))
    include_pnl = bool(cfg.get("earnings.include_portfolio_pnl"))
    today = finance.today()
    target_date, horizon = _target_date(cfg, today, finance.now())

    hits: list[EarningsHit] = []
    for row in rows:
        change_pct = row.change_pct
        if change_pct is None and row.symbol in quotes:
            change_pct = quotes[row.symbol].change_pct
        try:
            info = finance.earnings(row.symbol)
        except Exception as exc:  # noqa: BLE001 — one bad lookup must not break the pass
            say(f"{row.symbol}: earnings lookup failed — {exc}")
            continue
        if info is None or not info.is_today(target_date):
            continue
        if change_pct is not None and abs(change_pct) < move_threshold - _EPSILON:
            continue
        # No dedup across runs: every scheduled pass (pre-open / post-close /
        # heads-up) re-checks and re-fires independently on whatever's true
        # right now (⏳ pending vs ✅ reported, from `info.is_reported`) —
        # duplicate alerts across the day's runs are accepted, not suppressed.

        if lookback_days <= 1:
            prev_price = row.prev_close
        else:
            try:
                prev_price = finance.historical_close(row.symbol, lookback_days)
            except Exception as exc:  # noqa: BLE001 — a bad candle call drops the
                # previous-price field, not the whole hit
                say(f"{row.symbol}: historical close lookup failed — {exc}")
                prev_price = None

        hits.append(EarningsHit(
            isin=row.isin, name=row.name, ticker=row.ticker or row.symbol,
            subject=f"{row.name} ({row.ticker or row.symbol})",
            is_estimate=info.is_estimate, change_pct=change_pct, held=row.held,
            horizon=horizon, reported=info.is_reported,
            eps_estimate=info.eps_estimate, eps_actual=info.eps_actual,
            price=row.price, prev_price=prev_price, price_lookback_days=lookback_days,
            currency=row.currency,
            portfolio_pnl_pct=row.unrealized_pct if (row.held and include_pnl) else None,
        ))

    if not hits:
        say(f"nothing new · {len(rows)} candidate(s) checked ({horizon})")
        return 0

    say(f"{len(hits)} reporting {horizon}")
    if cfg.get("alerts.enabled"):
        payloads = [alerts_mod.Alert.from_earnings(h, cfg) for h in hits]
        alerts_mod.dispatch(payloads, cfg, offline=client.offline)
    return 0


if __name__ == "__main__":
    import sys

    raise SystemExit(run(force="--force" in sys.argv))
