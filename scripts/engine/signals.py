"""The verdict engine — pure, deterministic, no I/O and no network.

One verdict per holding, from its blended average cost:

    profit ≥ sell_profit_pct   → SELL   (consider taking profit)
    loss  ≤ buy_dip_pct        → BUY    (consider averaging down)
    otherwise                  → HOLD

Every threshold is read from `[verdict]` in config/agent.toml (with per-instrument
overrides); there is not a single numeric literal here that decides an action. A
holding muted in config still gets a verdict (so the report can show it) but is
marked `muted` so it never alerts.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from datetime import date
from typing import Sequence

from core.config import Config
from broker.normalize import Holding, Portfolio, WatchItem

# A position bought at 100.00 now quoted at 110.00 computes as 9.999999999999998%
# in binary floating point; without this tolerance a threshold of exactly 10%
# would not fire, which is impossible to explain to anyone.
_EPSILON = 1e-9


@dataclass
class Verdict:
    """What to do about one holding, and why — the whole output of the engine."""

    isin: str
    name: str
    ticker: str | None
    action: str                      # SELL | BUY | HOLD
    quantity: float
    price: float
    avg_cost: float | None
    value: float | None
    pnl_abs: float | None
    pnl_pct: float | None
    sell_pct: float                  # the configured thresholds, for display
    buy_pct: float
    sell_at: float | None = None     # price at which SELL would trigger
    buy_at: float | None = None      # price at which BUY would trigger
    distance_pct: float | None = None  # signed pts to the line that matters
    toward: str = ""                 # "to sell line" | "to buy line" | "past …"
    prev_pct: float | None = None    # last alerted reading, so an alert can show the move since
    muted: bool = False
    note: str | None = None
    headline: str = ""

    @property
    def subject(self) -> str:
        return f"{self.name} ({self.ticker})" if self.ticker else self.name

    @property
    def actionable(self) -> bool:
        return self.action in ("SELL", "BUY") and not self.muted

    def state_key(self) -> str:
        return f"{self.isin}|{self.action}"


@dataclass
class Context:
    """Everything the engine and the renderers read — no lots, no charts."""

    cfg: Config
    holdings: Sequence[Holding]
    watchlist: Sequence[WatchItem]
    portfolio: Portfolio
    as_of: date

    @property
    def currency(self) -> str:
        return self.cfg.currency

    def money(self, amount: float | None) -> str:
        return "—" if amount is None else f"{self.currency} {amount:,.2f}"

    def weight(self, holding: Holding) -> float | None:
        total = self.portfolio.total_value
        if not total or total <= 0 or holding.value is None:
            return None
        return holding.value / total * 100.0


def _verdict_for(holding: Holding, cfg: Config) -> Verdict:
    rv = cfg.verdict(holding.isin)
    sell_pct = float(rv.get("sell_profit_pct"))
    buy_pct = float(rv.get("buy_dip_pct"))
    min_abs = rv.get_optional("min_abs_gain")

    pnl_pct = holding.unrealized_pct
    pnl_abs = holding.unrealized_abs
    avg = holding.avg_cost

    action = "HOLD"
    distance: float | None = None
    toward = ""
    if pnl_pct is not None:
        clears_floor = (min_abs is None or pnl_abs is None
                        or abs(pnl_abs) >= float(min_abs))
        if pnl_pct >= sell_pct - _EPSILON and clears_floor:
            action, distance, toward = "SELL", pnl_pct - sell_pct, "past your sell level"
        elif pnl_pct <= buy_pct + _EPSILON:
            action, distance, toward = "BUY", buy_pct - pnl_pct, "past your buy level"
        else:
            # HOLD: how much further it must move to become an action. `distance`
            # is always a positive magnitude; `toward` names the action it heads to.
            to_sell, to_buy = sell_pct - pnl_pct, pnl_pct - buy_pct
            if to_sell <= to_buy:
                distance, toward = to_sell, "gain from a SELL"
            else:
                distance, toward = to_buy, "drop from a BUY"

    sell_at = avg * (1.0 + sell_pct / 100.0) if avg else None
    buy_at = avg * (1.0 + buy_pct / 100.0) if avg else None

    v = Verdict(
        isin=holding.isin, name=holding.name, ticker=holding.ticker,
        action=action, quantity=holding.quantity, price=holding.price,
        avg_cost=avg, value=holding.value, pnl_abs=pnl_abs, pnl_pct=pnl_pct,
        sell_pct=sell_pct, buy_pct=buy_pct, sell_at=sell_at, buy_at=buy_at,
        distance_pct=distance, toward=toward,
        muted=rv.muted, note=rv.note,
    )
    v.headline = _headline(v, cfg.currency)
    return v


def _headline(v: Verdict, currency: str) -> str:
    if v.pnl_pct is None or v.pnl_abs is None:
        return f"{v.quantity:g} shares at {currency} {v.price:,.2f} — no cost basis reported."
    verb = "up" if v.pnl_abs >= 0 else "down"
    base = (f"{v.quantity:g} share{'s' if v.quantity != 1 else ''}, bought around "
            f"{currency} {(v.avg_cost or 0):,.2f} — now {currency} {v.price:,.2f}, "
            f"{verb} {abs(v.pnl_pct):.1f}% ({v.pnl_abs:+,.2f} {currency}).")
    if v.action == "SELL":
        return base + f" Past your {v.sell_pct:+g}% take-profit line."
    if v.action == "BUY":
        return base + f" Past your {v.buy_pct:+g}% dip line — could average down."
    if v.distance_pct is not None:
        return base + f" {v.distance_pct:.1f}% {v.toward}."
    return base


def evaluate(ctx: Context) -> list[Verdict]:
    """A verdict for every holding. Watchlist names have no cost basis, so no verdict."""
    return [_verdict_for(h, ctx.cfg) for h in ctx.holdings]


_ACTION_ORDER = {"SELL": 0, "BUY": 1, "HOLD": 2}


def rank(verdicts: Sequence[Verdict]) -> list[Verdict]:
    """Most consequential first: SELL, then BUY, then HOLD; larger money within each."""
    return sorted(
        verdicts,
        key=lambda v: (_ACTION_ORDER.get(v.action, 9), -abs(v.pnl_abs or 0.0)),
    )


def actionable(verdicts: Sequence[Verdict]) -> list[Verdict]:
    return [v for v in verdicts if v.actionable]


def apply_cooldowns(verdicts: Sequence[Verdict], state, cfg: Config, now=None,
                    *, seed: bool | None = None) -> list[Verdict]:
    """Decide which actionable verdicts are actually emitted, and remember them.

    Pure movement gate, no clock: after a holding alerts at reading V, it stays
    quiet until the reading moves far enough away from V — with a SEPARATE threshold
    per direction. "up" means the P&L reading rose (a SELL gaining more, a BUY
    recovering out of its dip); "down" means it fell (a SELL slipping back, a BUY
    dipping deeper). So a SELL at +11% can re-alert on a small climb to +12% while
    staying quiet on a wobble down to +10%, or vice versa — the thresholds are
    `{sell,buy}_realert_{up,down}_pct`. `seed` records every currently-true verdict
    without emitting any, so a first run establishes the baseline quietly instead of
    opening with a wall of alerts.
    """
    seeding = state.is_new if seed is None else seed
    emitted: list[Verdict] = []
    for v in verdicts:
        if not v.actionable or v.pnl_pct is None:
            continue
        verdict_cfg = cfg.verdict(v.isin)
        key = v.state_key()
        if seeding:
            state.record(key, v.pnl_pct, now)
            continue
        prev = state.last(key)
        if prev is None:
            v.prev_pct = None
            state.record(key, v.pnl_pct, now)
            emitted.append(v)
            continue
        move = v.pnl_pct - prev.value
        prefix = "buy" if v.action == "BUY" else "sell"
        direction = "up" if move >= 0 else "down"
        threshold = float(verdict_cfg.get(f"{prefix}_realert_{direction}_pct"))
        if abs(move) >= threshold - _EPSILON:
            v.prev_pct = prev.value
            state.record(key, v.pnl_pct, now)
            emitted.append(v)
    state.is_new = False
    return emitted
