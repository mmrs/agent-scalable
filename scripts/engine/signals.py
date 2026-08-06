"""The verdict engine — pure, deterministic, no I/O and no network.

One verdict per holding, from its blended average cost:

    profit ≥ sell_profit_pct   → SELL
    loss  ≤ buy_dip_pct        → BUY
    otherwise                  → HOLD

Every threshold comes from `[verdict]` in config/agent.toml — no literal here
decides an action. A muted holding still gets a verdict (for the report) but
never alerts.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import date, datetime
from typing import Sequence

from core.config import Config
from broker.normalize import Holding, Portfolio, WatchItem
from engine.state import Extreme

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
    sell_pct: float                  # configured thresholds, for display
    buy_pct: float
    sell_at: float | None = None     # price at which SELL triggers
    buy_at: float | None = None      # price at which BUY triggers
    distance_pct: float | None = None  # signed pts to the line that matters
    toward: str = ""                 # "to sell line" | "to buy line" | "past …"
    prev_pct: float | None = None    # last alerted reading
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


WATCH_RULE = "WATCHANCHOR"


def watch_key(isin: str) -> str:
    """State key for the price this watchlist name last had something to say
    at — either the first-sighting price (silent) or the last alert's price.
    Distinct from `Verdict.state_key()` so a held+watched instrument keeps
    separate memories."""
    return f"{isin}|{WATCH_RULE}"


@dataclass
class WatchMove:
    """One watchlist name whose price has moved past the band since the
    anchor — the price it last had something to say at.

    Not a `Verdict` — no cost basis, no quantity, no P&L, only "this moved".
    `move_pct` is the change from `anchor` to `price`; it's both the headline
    reading and exactly what the gate tested, since the anchor always sits at
    wherever this name last alerted (or was first seen, before any alert)."""

    isin: str
    name: str
    ticker: str | None
    price: float
    anchor: float                    # price at the last alert, or first sighting
    move_pct: float                  # change from anchor to price
    threshold_pct: float             # the gate this move crossed, for display
    currency: str = ""
    headline: str = ""

    action = "WATCH"                 # class attribute, not a field — always this

    @property
    def subject(self) -> str:
        return f"{self.name} ({self.ticker})" if self.ticker else self.name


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
            # HOLD: distance to the nearer trigger, always positive; toward names it.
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


def _watch_headline(m: WatchMove, currency: str) -> str:
    direction = "up" if m.move_pct >= 0 else "down"
    return (f"{currency} {m.price:,.2f} — {direction} {abs(m.move_pct):.1f}% "
            f"since it last had something to say, at {currency} {m.anchor:,.2f}. "
            f"Watchlist only: not held, so there is no position and no P&L.")


def rank_moves(moves: Sequence[WatchMove]) -> list[WatchMove]:
    """Biggest reading first. Separate from `rank`, which sorts verdicts by
    money — a watch move has no money attached to sort by."""
    return sorted(moves, key=lambda m: -abs(m.move_pct))


def watch_moves(ctx: Context, state, *, seed: bool | None = None,
                now=None) -> list[WatchMove]:
    """Watchlist names whose price has moved past the band since the anchor.

    One anchor per name, a price, moved to the current price every time it
    fires — so the next move is always measured from the last thing this name
    said, not from a fixed starting point. Silent on a new name (just records
    the anchor) and on a seeding run, unlike `apply_cooldowns`, which emits on
    first sighting — a first price here means nothing yet, no threshold has
    been crossed.
    """
    if not bool(ctx.cfg.get("monitor.watch.enabled")):
        return []
    seeding = state.is_new if seed is None else seed
    moves: list[WatchMove] = []
    for w in ctx.watchlist:
        settings = ctx.cfg.watch(w.isin)
        # A stale quote is skipped rather than compared: it unfreezes in one
        # jump, which would read as a move that never happened intraday.
        if settings.muted or w.stale_quote or not w.price or w.price <= 0:
            continue
        key = watch_key(w.isin)
        anchor = state.last(key)
        if anchor is None or anchor.value <= 0:
            state.record(key, w.price, now)   # first sighting — silent
            continue
        if seeding:
            continue
        move = (w.price - anchor.value) / anchor.value * 100.0
        gate = float(settings.get("up_pct" if move >= 0 else "down_pct"))
        if abs(move) < gate - _EPSILON:
            continue
        m = WatchMove(isin=w.isin, name=w.name, ticker=w.ticker, price=w.price,
                      anchor=anchor.value, move_pct=move, threshold_pct=gate,
                      currency=w.currency)
        m.headline = _watch_headline(m, w.currency or ctx.cfg.currency)
        state.record(key, w.price, now)   # anchor moves to the alerting price
        moves.append(m)
    return moves


def _prune(state, suffixes: tuple[str, ...], live: set[str], subjects: int) -> int:
    """Drop remembered keys whose subject is gone. Guarded against an empty
    subject list — a successful-but-empty broker response is more likely a
    blip than "removed everything", and wiping on it would silently reset
    every baseline. Left-behind keys are inert and clear on the next prune
    with subjects present."""
    if subjects == 0:
        return 0
    stale = [k for k in state.keys() if k.endswith(suffixes) and k not in live]
    for key in stale:
        state.drop(key)
    return len(stale)


def prune_watch_state(state, watchlist: Sequence[WatchItem]) -> int:
    """Drop the anchor for names no longer on the watchlist, so state doesn't
    grow forever. Re-adding a name starts a fresh anchor — the honest
    reading: it's a new thing to watch."""
    live = {watch_key(w.isin) for w in watchlist}
    return _prune(state, (f"|{WATCH_RULE}",), live, len(watchlist))


def update_extremes(state, prices: dict[str, float], *, seed: bool | None = None,
                    now: datetime | None = None) -> dict[str, tuple[bool, bool]]:
    """Track each instrument's highest/lowest price since tracking began, and
    report which just set a new one this cycle. Runs every cycle regardless
    of whether an alert fires, so the record stays accurate on a quiet cycle
    too — it never causes an alert itself, only decorates one already firing.

    First sighting seeds silently (one observation isn't "a new high"), same
    as `watch_moves`'s baseline. `seed` covers a first-run/reset state file,
    including one already bootstrapped via `--seed-extremes`.
    """
    seeding = state.is_new if seed is None else seed
    when = now or datetime.now()
    flags: dict[str, tuple[bool, bool]] = {}
    for isin, price in prices.items():
        if price is None or price <= 0:
            continue
        existing = state.extreme(isin)
        if existing is None:
            state.set_extreme(isin, Extreme(high=price, when_high=when,
                                            low=price, when_low=when))
            continue
        if seeding:
            continue
        is_ath = price > existing.high + _EPSILON
        is_atl = price < existing.low - _EPSILON
        if not (is_ath or is_atl):
            continue
        state.set_extreme(isin, Extreme(
            high=price if is_ath else existing.high,
            when_high=when if is_ath else existing.when_high,
            low=price if is_atl else existing.low,
            when_low=when if is_atl else existing.when_low,
        ))
        flags[isin] = (is_ath, is_atl)
    return flags


def prune_extremes(state, holdings: Sequence[Holding],
                   watchlist: Sequence[WatchItem]) -> int:
    """Drop extreme records for instruments no longer held or watched at all.
    Same empty-guard reasoning as `_prune`: a successful-but-empty broker
    response must never be read as "sold/removed everything"."""
    live = {h.isin for h in holdings} | {w.isin for w in watchlist}
    subjects = len(holdings) + len(watchlist)
    if subjects == 0:
        return 0
    stale = [isin for isin in state.extreme_keys() if isin not in live]
    for isin in stale:
        state.drop_extreme(isin)
    return len(stale)


def prune_holding_readings(state, holdings: Sequence[Holding]) -> int:
    """Drop SELL/BUY readings for instruments no longer held. Otherwise a
    re-bought holding is measured against a stale reading from the sold
    position and its first alert is wrongly suppressed as "not moved enough"."""
    live = {f"{h.isin}|{action}" for h in holdings for action in ("SELL", "BUY")}
    return _prune(state, ("|SELL", "|BUY"), live, len(holdings))


def apply_cooldowns(verdicts: Sequence[Verdict], state, cfg: Config, now=None,
                    *, seed: bool | None = None) -> list[Verdict]:
    """Decide which actionable verdicts are actually emitted, and remember them.

    Pure movement gate, no clock: after alerting at reading V, stays quiet until
    the reading moves far enough from V, with a separate threshold per direction
    (`{sell,buy}_realert_{up,down}_pct`) — a SELL can re-alert on a small climb
    while staying quiet on a wobble down, or vice versa. `seed` records every
    current verdict without emitting, so a first run doesn't open with a wall
    of alerts.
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
