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

from dataclasses import dataclass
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


WATCH_RULE = "WATCHPCT"
WATCH_BASE_RULE = "WATCHBASE"

# The reading key was once `|WATCH` and held a PRICE, before the rule grew a
# separate baseline. Renaming it rather than reusing it is the point: a stored
# number carries no unit, so a leftover price read as a percentage produces a
# confident, entirely wrong alert (a €96.10 price became "+96.1%", a −95.9 point
# move, and a card claiming it had crossed the −5% band). A key whose name
# encodes its meaning cannot be misread that way — the old one is now unknown,
# and `prune_watch_state` deletes it on sight.
LEGACY_WATCH_RULE = "WATCH"


def watch_key(isin: str) -> str:
    """State key for the last percentage this watchlist name alerted at."""
    return f"{isin}|{WATCH_RULE}"


def watch_base_key(isin: str) -> str:
    """State key for the name's baseline price — fixed at first sighting.

    Both are deliberately distinct from `Verdict.state_key()` (`ISIN|SELL`,
    `ISIN|BUY`) so an instrument that is both held and watched keeps entirely
    separate memories.
    """
    return f"{isin}|{WATCH_BASE_RULE}"


@dataclass
class WatchMove:
    """One watchlist name whose reading has moved past the band.

    Not a `Verdict` — a watchlist name has no cost basis, no quantity and no
    P&L, so there is nothing to suggest, only "this moved". But it carries the
    same *shape* of evidence a verdict does, so the card reads identically:

      * `pct`      — the current reading, measured from `baseline` (the price
                     when the name was first seen). The watchlist analogue of a
                     holding's P&L%: cumulative, and comparable across alerts.
      * `prev_pct` — the reading at the previous alert, or None for the first.
      * `change_pct` — points moved since then, the re-alert gate's input.
      * `threshold_pct` — the band that gate used.

    Using a fixed baseline for `pct` and the last alerted reading for the gate
    is what keeps both numbers meaningful: the first says how far it has come
    overall, the second why it is speaking up now.
    """

    isin: str
    name: str
    ticker: str | None
    price: float
    baseline: float                  # price when first seen; `pct` is measured from it
    pct: float                       # current reading vs baseline
    change_pct: float                # points moved since the last alert
    threshold_pct: float             # the gate this move crossed, for display
    prev_pct: float | None = None    # reading at the last alert; None on the first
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


def _watch_headline(m: WatchMove, currency: str) -> str:
    direction = "up" if m.pct >= 0 else "down"
    base = (f"{currency} {m.price:,.2f} — {direction} {abs(m.pct):.1f}% from "
            f"{currency} {m.baseline:,.2f}, its price when watching started.")
    if m.prev_pct is not None:
        base += (f" Last alerted at {m.prev_pct:+.1f}%, "
                 f"{m.change_pct:+.1f} points ago.")
    return base + " Watchlist only: not held, so there is no position and no P&L."


def rank_moves(moves: Sequence[WatchMove]) -> list[WatchMove]:
    """Biggest reading first. Separate from `rank`, which sorts verdicts by
    money — a watch move has no money attached to sort by."""
    return sorted(moves, key=lambda m: -abs(m.pct))


def watch_moves(ctx: Context, state, *, seed: bool | None = None,
                now=None) -> list[WatchMove]:
    """Watchlist names whose reading has moved past the band since their last alert.

    Structurally the mirror of `apply_cooldowns`, over different subjects and a
    different reading. A holding's reading is its P&L% against average cost; a
    watchlist name has no cost, so its reading is the move against `baseline` —
    the price recorded the first time the name was seen. Once that reading
    exists, everything downstream is identical: the gate compares it against the
    reading at the previous alert, as a point difference, with a separate
    threshold per direction.

    Two silent cases, both necessary:

      * No baseline yet — the name is new to the watchlist. Record the price and
        say nothing; there is no reading to report, only a starting point. This
        differs on purpose from `apply_cooldowns`, which *does* emit on a first
        sighting: there a verdict appearing means a threshold was genuinely
        crossed, here a first price means nothing at all.
      * A seeding run, where the whole state file is being established.

    After that the first alert fires when the reading itself clears the band
    (i.e. it has moved that far from the baseline), and each later one when the
    reading has moved another full band from where it last alerted. The anchor
    advances only on an alert, so a slow drift accumulates rather than being
    quietly absorbed.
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
        base_key, alert_key = watch_base_key(w.isin), watch_key(w.isin)
        base = state.last(base_key)
        if base is None or base.value <= 0:
            state.record(base_key, w.price, now)
            continue
        if seeding:
            continue
        pct = (w.price - base.value) / base.value * 100.0
        prev = state.last(alert_key)
        # First alert is measured from the baseline (prev is None → the reading
        # *is* the move); later ones from the reading at the previous alert.
        change = pct if prev is None else pct - prev.value
        gate = float(settings.get("up_pct" if change >= 0 else "down_pct"))
        if abs(change) < gate - _EPSILON:
            continue
        state.record(alert_key, pct, now)
        m = WatchMove(isin=w.isin, name=w.name, ticker=w.ticker, price=w.price,
                      baseline=base.value, pct=pct, change_pct=change,
                      threshold_pct=gate,
                      prev_pct=None if prev is None else prev.value,
                      currency=w.currency)
        m.headline = _watch_headline(m, w.currency or ctx.cfg.currency)
        moves.append(m)
    return moves


def _prune(state, suffixes: tuple[str, ...], live: set[str], subjects: int) -> int:
    """Drop remembered keys whose subject is gone. Shared by both prune helpers.

    Guarded against an empty subject list. Pruning trusts the broker's response
    completely, and a *successful but empty* one is indistinguishable from "the
    user removed everything" — except that the first is far more likely than the
    second. Wiping on it would silently drop every baseline, so the next cycle
    re-baselines at whatever the price happens to be — losing the reference
    points with no error anywhere. A hard CLI failure is already safe (it raises
    before this runs); this covers the plausible-but-wrong case.

    The cost of the guard is that genuinely emptying a list leaves its memories
    behind. They are inert — nothing reads a key whose subject is absent — and
    the next prune with at least one subject present clears them.
    """
    if subjects == 0:
        return 0
    stale = [k for k in state.keys() if k.endswith(suffixes) and k not in live]
    for key in stale:
        state.drop(key)
    return len(stale)


def prune_watch_state(state, watchlist: Sequence[WatchItem]) -> int:
    """Drop the baseline and last-alert memory for names no longer on the
    watchlist, so state doesn't grow forever. Only watch keys are considered —
    holding memories are untouched. Re-adding a name therefore starts a fresh
    baseline, which is the honest reading: it is a new thing to watch.

    Also deletes any surviving `|WATCH` key unconditionally. Those hold a price
    under a name the current rule no longer uses; leaving one in place risks it
    being read as a percentage by anything that assumes the old layout.
    """
    live: set[str] = set()
    for w in watchlist:
        live.add(watch_key(w.isin))
        live.add(watch_base_key(w.isin))
    dropped = sum(state.drop(k) for k in state.keys()
                  if k.endswith(f"|{LEGACY_WATCH_RULE}"))
    return dropped + _prune(state, (f"|{WATCH_RULE}", f"|{WATCH_BASE_RULE}"),
                            live, len(watchlist))


def prune_holding_readings(state, holdings: Sequence[Holding]) -> int:
    """Drop SELL/BUY readings for instruments no longer held.

    Without this a sold position keeps its last alerted reading forever, and
    buying the same instrument again is measured against the *old* position's
    percentage: the new one's first alert is compared to a number from a
    position that no longer exists, and is suppressed as "not moved enough".
    Dropping the reading means a re-bought holding alerts fresh, the same as any
    other new holding (`apply_cooldowns` emits on a first sighting).
    """
    live = {f"{h.isin}|{action}" for h in holdings for action in ("SELL", "BUY")}
    return _prune(state, ("|SELL", "|BUY"), live, len(holdings))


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
