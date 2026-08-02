"""Turn whatever shape `sc --json` emits into the internal model.

The exact field names the CLI uses are not publicly documented, and this was
written before broker access was granted. So every field resolves through an
ordered list of candidate paths. A required field that matches none of them
raises `FieldMappingError` naming the keys actually present — a loud, fixable
failure instead of a silent `None` flowing into a stop-loss calculation.

`scripts/discover.py` prints the real shapes once you have access; reconciling
this file then means editing the candidate tuples below, nothing else.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import date, datetime
from typing import Any, Iterable, Sequence

_MISSING = object()


class FieldMappingError(Exception):
    """A required field matched none of its candidate paths."""


# ── generic access ───────────────────────────────────────────────────────────

def dig(obj: Any, path: str) -> Any:
    """Follow a dotted path. Returns _MISSING rather than raising."""
    node = obj
    for part in path.split("."):
        if isinstance(node, dict) and part in node:
            node = node[part]
        else:
            return _MISSING
    return node


def pick(obj: Any, *paths: str, default: Any = _MISSING) -> Any:
    """First candidate path that resolves to a non-null value."""
    for path in paths:
        value = dig(obj, path)
        if value is not _MISSING and value is not None:
            return value
    if default is _MISSING:
        return _MISSING
    return default


def require(obj: Any, label: str, *paths: str) -> Any:
    value = pick(obj, *paths)
    if value is _MISSING:
        seen = ", ".join(sorted(obj)) if isinstance(obj, dict) else type(obj).__name__
        raise FieldMappingError(
            f"Could not find {label}. Tried: {', '.join(paths)}. "
            f"Keys present: {seen}. "
            f"Run scripts/discover.py and update the candidates in normalize.py."
        )
    return value


def as_number(value: Any) -> float | None:
    """Coerce the several ways a money/quantity value might arrive."""
    if value is None or value is _MISSING:
        return None
    if isinstance(value, bool):
        return None
    if isinstance(value, (int, float)):
        return float(value)
    if isinstance(value, str):
        cleaned = value.replace(" ", "").replace(" ", "").replace(",", "")
        try:
            return float(cleaned)
        except ValueError:
            return None
    if isinstance(value, dict):
        for key in ("value", "amount", "quantity", "price"):
            if key in value:
                return as_number(value[key])
    return None


def as_date(value: Any) -> date | None:
    if value is None or value is _MISSING:
        return None
    if isinstance(value, datetime):
        return value.date()
    if isinstance(value, date):
        return value
    if isinstance(value, (int, float)):
        seconds = value / 1000 if value > 1e11 else value
        return datetime.fromtimestamp(seconds).date()
    if isinstance(value, str):
        text = value.strip().replace("Z", "+00:00")
        for parse in (datetime.fromisoformat, lambda t: datetime.strptime(t, "%Y-%m-%d")):
            try:
                return parse(text).date()
            except (ValueError, TypeError):
                continue
    return None


def as_datetime(value: Any) -> datetime | None:
    if isinstance(value, datetime):
        return value
    if isinstance(value, str):
        try:
            return datetime.fromisoformat(value.strip().replace("Z", "+00:00"))
        except ValueError:
            return None
    d = as_date(value)
    return datetime(d.year, d.month, d.day) if d else None


def body(raw: Any) -> Any:
    """Descend past the per-command wrapper.

    `sc_client` already strips the outer `{ok, command, data}` envelope. Inside
    it, broker commands wrap their payload again in `result`, alongside routing
    metadata (`account_id`, `portfolio_id`, `resolution`). Everything worth
    reading lives under `result`.
    """
    if isinstance(raw, dict) and isinstance(raw.get("result"), (dict, list)):
        return raw["result"]
    return raw


def unwrap(raw: Any, *candidates: str) -> list[dict]:
    """Find the list of records inside whatever envelope the CLI uses."""
    raw = body(raw)
    if isinstance(raw, list):
        return [r for r in raw if isinstance(r, dict)]
    if isinstance(raw, dict):
        for name in candidates:
            value = dig(raw, name)
            if isinstance(value, list):
                return [r for r in value if isinstance(r, dict)]
        # Fall back to the only list-of-dicts in the payload, if unambiguous.
        lists = [
            v for v in raw.values()
            if isinstance(v, list) and v and all(isinstance(i, dict) for i in v)
        ]
        if len(lists) == 1:
            return lists[0]
    return []


# ── field maps ───────────────────────────────────────────────────────────────
#
# First entry in each tuple is the name `sc` 0.5.0 actually uses, confirmed with
# scripts/discover.py against a live account. The rest are kept as fallbacks so a
# field moving in a future release degrades rather than breaks.

ISIN_PATHS = ("isin", "instrument.isin", "security.isin", "instrumentId")
NAME_PATHS = ("name", "description", "instrument.name", "security.name",
              "displayName", "shortName", "title")
TICKER_PATHS = ("ticker", "symbol", "instrument.symbol", "instrument.ticker", "wkn")
PRICE_PATHS = (
    "quote_mid_price", "price", "currentPrice", "lastPrice",
    "quote.price", "quote.last", "quote.currentPrice", "marketPrice", "close",
)
# The broker does not report a previous close on holdings or watchlist; it is
# derived from the cached daily series instead (see prev_close_from_series).
PREV_CLOSE_PATHS = (
    "previousClose", "prevClose", "quote.previousClose", "closePreviousDay",
    "previousDayClose", "referencePrice", "closing_reference_point.mid_price",
)
QUANTITY_PATHS = ("quantity", "shares", "units", "position.quantity")
AVG_COST_PATHS = (
    "fifo_price", "averagePrice", "avgPrice", "averageBuyPrice", "buyPrice",
    "costBasisPerShare", "averageEntryPrice", "purchasePrice",
)
VALUE_PATHS = ("valuation", "marketValue", "value", "currentValue", "positionValue")
CURRENCY_PATHS = ("quote_currency", "valuation_currency", "currency",
                  "quote.currency", "instrument.currency", "currencyCode")
STALE_QUOTE_PATHS = ("quote_is_outdated", "quoteIsOutdated", "stale")
BLOCKED_QTY_PATHS = ("blocked_quantity", "blockedQuantity")
PENDING_QTY_PATHS = ("pending_quantity", "pendingQuantity")

DAY_CHANGE_PCT_PATHS = (
    "changePercent", "dayChangePercent", "quote.changePercent",
    "percentChange", "performanceDay", "changePct",
)
UNREALIZED_ABS_PATHS = ("unrealizedPnl", "unrealizedProfitLoss", "profitLoss", "pnl", "gainLoss")
UNREALIZED_PCT_PATHS = (
    "unrealizedPnlPercent", "profitLossPercent", "totalReturnPercent",
)

CASH_PATHS = ("cash_balance", "cash", "cashBalance", "availableCash", "totalCash",
              "liquidity", "balance")
TOTAL_VALUE_PATHS = ("valuation.total", "totalValue", "portfolioValue", "netWorth",
                     "totalPortfolioValue", "value")
SECURITIES_VALUE_PATHS = ("valuation.securities", "securitiesValue")


# ── model ────────────────────────────────────────────────────────────────────

@dataclass
class Holding:
    isin: str
    name: str
    ticker: str | None
    quantity: float
    price: float
    currency: str
    avg_cost: float | None = None
    prev_close: float | None = None
    value: float | None = None
    unrealized_abs: float | None = None
    unrealized_pct: float | None = None
    stale_quote: bool = False
    blocked_quantity: float = 0.0
    pending_quantity: float = 0.0

    def __post_init__(self) -> None:
        if self.value is None:
            self.value = self.quantity * self.price
        if self.avg_cost is not None and self.avg_cost > 0:
            if self.unrealized_abs is None:
                self.unrealized_abs = (self.price - self.avg_cost) * self.quantity
            if self.unrealized_pct is None:
                self.unrealized_pct = (self.price / self.avg_cost - 1.0) * 100.0

    @property
    def day_change_pct(self) -> float | None:
        if self.prev_close and self.prev_close > 0:
            return (self.price / self.prev_close - 1.0) * 100.0
        return None


@dataclass
class WatchItem:
    isin: str
    name: str
    ticker: str | None
    price: float
    currency: str
    prev_close: float | None = None
    stale_quote: bool = False

    @property
    def day_change_pct(self) -> float | None:
        if self.prev_close and self.prev_close > 0:
            return (self.price / self.prev_close - 1.0) * 100.0
        return None


@dataclass
class Portfolio:
    total_value: float | None
    cash: float | None
    currency: str
    day_change_abs: float | None = None
    day_change_pct: float | None = None
    unrealized_abs: float | None = None
    unrealized_pct: float | None = None


# ── normalizers ──────────────────────────────────────────────────────────────

def _currency(record: dict, fallback: str) -> str:
    value = pick(record, *CURRENCY_PATHS)
    return value if isinstance(value, str) else fallback


def normalize_holdings(raw: Any, *, base_currency: str,
                       issues: list[str] | None = None) -> list[Holding]:
    """Positions the agent can reason about.

    Some real holdings carry no quote at all — fractional entitlements, rights,
    and instruments the broker cannot price. They cannot be evaluated against
    any price rule, so they are excluded here and appended to `issues` instead.
    Excluding them silently would be the bad outcome: a position you own would
    simply never appear, and never firing looks identical to nothing to report.
    """
    out: list[Holding] = []
    for record in unwrap(raw, "items", "holdings", "positions", "data", "results"):
        isin = str(pick(record, *ISIN_PATHS, default="?"))
        name = str(pick(record, *NAME_PATHS, default=isin))
        quantity = as_number(pick(record, *QUANTITY_PATHS))
        if not quantity:
            continue  # a fully-sold position can linger with quantity 0

        price = as_number(pick(record, *PRICE_PATHS))
        if price is None:
            # A valuation without a unit price still yields one.
            value = as_number(pick(record, *VALUE_PATHS))
            price = value / quantity if value else None
        if price is None:
            if issues is not None:
                issues.append(
                    f"{name} ({isin}): {quantity:g} units held but the broker "
                    f"reports no price or valuation — excluded from all signals."
                )
            continue

        out.append(Holding(
            isin=isin,
            name=name,
            ticker=_opt_str(pick(record, *TICKER_PATHS)),
            quantity=quantity,
            price=price,
            currency=_currency(record, base_currency),
            avg_cost=as_number(pick(record, *AVG_COST_PATHS)),
            prev_close=as_number(pick(record, *PREV_CLOSE_PATHS)) or _prev_from_pct(record, price),
            value=as_number(pick(record, *VALUE_PATHS)),
            unrealized_abs=as_number(pick(record, *UNREALIZED_ABS_PATHS)),
            unrealized_pct=as_number(pick(record, *UNREALIZED_PCT_PATHS)),
            stale_quote=bool(pick(record, *STALE_QUOTE_PATHS, default=False)),
            blocked_quantity=as_number(pick(record, *BLOCKED_QTY_PATHS)) or 0.0,
            pending_quantity=as_number(pick(record, *PENDING_QTY_PATHS)) or 0.0,
        ))
    return out


def normalize_watchlist(raw: Any, *, base_currency: str) -> list[WatchItem]:
    out: list[WatchItem] = []
    for record in unwrap(raw, "items", "watchlist", "instruments", "data", "results"):
        price = as_number(pick(record, *PRICE_PATHS))
        if price is None:
            continue  # a watchlist entry without a quote is noise, not an error
        out.append(WatchItem(
            isin=str(require(record, "watchlist ISIN", *ISIN_PATHS)),
            name=str(pick(record, *NAME_PATHS, default="?")),
            ticker=_opt_str(pick(record, *TICKER_PATHS)),
            price=price,
            currency=_currency(record, base_currency),
            prev_close=as_number(pick(record, *PREV_CLOSE_PATHS)) or _prev_from_pct(record, price),
            stale_quote=bool(pick(record, *STALE_QUOTE_PATHS, default=False)),
        ))
    return out


DAY_CHANGE_ABS_PATHS = ("dayChange", "changeAbsolute", "todayChange", "dayPnl")
UNREALIZED_TOTAL_PATHS = ("unrealizedPnl", "unrealizedProfitLoss", "totalPnl", "profitLoss")
UNREALIZED_TOTAL_PCT_PATHS = ("unrealizedPnlPercent", "totalPnlPercent", "performance")


def normalize_portfolio(raw: Any, *, base_currency: str,
                        holdings: Sequence[Holding] = (),
                        cash_raw: Any = None) -> Portfolio:
    """Prefer the broker's own totals; derive only what it does not report.

    `overview` reports valuations but no cash balance — that lives in
    `cash-breakdown`, passed in as `cash_raw`.
    """
    raw = body(raw)
    total = as_number(pick(raw, *TOTAL_VALUE_PATHS))
    cash = as_number(pick(raw, *CASH_PATHS))
    if cash is None and cash_raw is not None:
        cash = as_number(pick(body(cash_raw), *CASH_PATHS))
    if total is None and holdings:
        securities = sum(h.value or 0.0 for h in holdings)
        total = securities + (cash or 0.0)

    day_abs = as_number(pick(raw, *DAY_CHANGE_ABS_PATHS))
    day_pct = as_number(pick(raw, *DAY_CHANGE_PCT_PATHS))
    unrealized = as_number(pick(raw, *UNREALIZED_TOTAL_PATHS))
    unrealized_pct = as_number(pick(raw, *UNREALIZED_TOTAL_PCT_PATHS))

    if day_abs is None and holdings:
        movers = [h for h in holdings if h.prev_close]
        if movers:
            day_abs = sum((h.price - (h.prev_close or h.price)) * h.quantity for h in movers)
    if day_pct is None and day_abs is not None and total:
        opening = total - day_abs
        day_pct = (day_abs / opening * 100.0) if opening else None
    if unrealized is None and holdings:
        unrealized = sum(h.unrealized_abs or 0.0 for h in holdings)
    if unrealized_pct is None and unrealized is not None and holdings:
        cost = sum((h.avg_cost or 0.0) * h.quantity for h in holdings)
        unrealized_pct = (unrealized / cost * 100.0) if cost else None

    currency = base_currency
    if isinstance(raw, dict):
        currency = _currency(raw, base_currency)
    return Portfolio(
        total_value=total, cash=cash, currency=currency,
        day_change_abs=day_abs, day_change_pct=day_pct,
        unrealized_abs=unrealized, unrealized_pct=unrealized_pct,
    )


# ── helpers ──────────────────────────────────────────────────────────────────

def _opt_str(value: Any) -> str | None:
    return str(value) if isinstance(value, (str, int)) and str(value) else None


def _prev_from_pct(record: dict, price: float) -> float | None:
    """Derive previous close from a supplied day-change percentage."""
    pct = as_number(pick(record, *DAY_CHANGE_PCT_PATHS))
    if pct is None or pct <= -100:
        return None
    return price / (1.0 + pct / 100.0)


def describe_shape(raw: Any, prefix: str = "", depth: int = 0) -> Iterable[str]:
    """Flatten a payload to `path: type = sample` lines — used by discover.py."""
    if depth > 4:
        return
    if isinstance(raw, dict):
        for key, value in raw.items():
            path = f"{prefix}.{key}" if prefix else key
            if isinstance(value, (dict, list)):
                yield from describe_shape(value, path, depth + 1)
            else:
                yield f"{path}: {type(value).__name__} = {value!r:.60}"
    elif isinstance(raw, list):
        yield f"{prefix}[]: list[{len(raw)}]"
        if raw:
            yield from describe_shape(raw[0], f"{prefix}[0]", depth + 1)
