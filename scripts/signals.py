"""The signal engine — pure, deterministic, no I/O and no network.

Same inputs always produce the same verdicts. Every threshold is read from
config/agent.toml; there is not a single numeric literal in this file that
decides whether something is worth telling you about.

Two design choices worth knowing:

  Every rule is evaluated for every instrument, including the ones that do not
  fire. A non-firing rule carries its distance to trigger, which is what makes
  `sc-agent why AAPL` possible and lets a report say "0.6 pts away" rather than
  only ever showing a binary.

  Suppression is visible. A rule muted for an instrument produces a Signal with
  `suppressed=True` and the reason, so a muted stop-loss can never be mistaken
  for a stop-loss that simply never triggered.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from datetime import date
from typing import Literal, Sequence

from config import Config, ResolvedRule
from lots import Ledger, LotView
from normalize import Holding, Portfolio, Series, WatchItem

Scope = Literal["LOT", "POSITION", "PORTFOLIO"]
Direction = Literal["above", "below"]


@dataclass
class Signal:
    rule: str
    scope: Scope
    action: str
    isin: str
    name: str
    ticker: str | None = None
    lot_id: str | None = None

    fired: bool = False
    suppressed: bool = False
    suppressed_reason: str | None = None
    skipped_reason: str | None = None      # why it could not be evaluated at all

    value: float | None = None             # the measured reading
    threshold: float | None = None
    direction: Direction = "above"
    distance: float | None = None          # signed distance from the threshold
    unit: str = "pts"                      # what `value`/`distance` are measured in
    needs: str | None = None               # human "needs €334.68"
    evidence: dict = field(default_factory=dict)
    headline: str = ""

    # Set by apply_cooldowns()
    emitted: bool = False
    cooldown_reason: str | None = None

    # Set by collapse() — how many sibling lots this one stands in for.
    group_count: int = 1
    group_total_abs: float | None = None
    group_worst: float | None = None

    @property
    def evaluated(self) -> bool:
        return self.skipped_reason is None

    @property
    def actionable(self) -> bool:
        return self.fired and not self.suppressed and self.emitted

    @property
    def subject(self) -> str:
        return f"{self.name} ({self.ticker})" if self.ticker else self.name

    def reading(self) -> str:
        """The measured value, in its own units — days are not percentages."""
        if self.value is None:
            return "—"
        if self.unit == "days":
            return f"{self.value:.0f}d ago"
        return f"{self.value:+.2f}%"

    def threshold_label(self) -> str:
        if self.threshold is None:
            return "—"
        if self.unit == "days":
            return f"≤{self.threshold:.0f}d"
        return f"{self.threshold:+.2f}%"

    def distance_label(self) -> str:
        if self.fired:
            return "firing"
        if not self.evaluated:
            return "not evaluated"
        if self.rule == "sma_cross":
            age = self.evidence.get("age_days")
            if age is None:
                return "no cross in window"
            return f"cross was {age}d ago, limit {self.evidence.get('max_age_days')}d"
        if self.distance is None:
            return "—"
        return f"{abs(self.distance):.1f} {self.unit} to trigger"

    def state_key(self) -> str:
        return f"{self.isin}|{self.lot_id or '-'}|{self.rule}"


@dataclass
class Context:
    cfg: Config
    holdings: Sequence[Holding]
    watchlist: Sequence[WatchItem]
    portfolio: Portfolio
    ledger: Ledger
    series: dict[str, Series]
    as_of: date

    @property
    def currency(self) -> str:
        return self.cfg.currency

    def money(self, amount: float) -> str:
        return f"{self.currency} {amount:,.2f}"

    def when(self, day: date) -> str:
        return day.strftime(self.cfg.date_format)

    def weight(self, holding: Holding) -> float | None:
        total = self.portfolio.total_value
        if not total or total <= 0 or holding.value is None:
            return None
        return holding.value / total * 100.0


# ── shared helpers ───────────────────────────────────────────────────────────

# A lot bought at 100.00 now quoted at 120.00 computes as 19.999999999999996%
# in binary floating point. Without this tolerance a threshold of exactly 20%
# would not fire, which is both wrong and impossible to explain to anyone.
_EPSILON = 1e-9


def _fires(value: float, threshold: float, direction: Direction) -> bool:
    if direction == "above":
        return value >= threshold - _EPSILON
    return value <= threshold + _EPSILON


def _distance(value: float, threshold: float, direction: Direction) -> float:
    """Signed points still needed. Negative once it has fired."""
    return threshold - value if direction == "above" else value - threshold


def _base(rule: ResolvedRule, scope: Scope, isin: str, name: str,
          ticker: str | None, lot_id: str | None = None) -> Signal:
    return Signal(
        rule=rule.name, scope=scope, action=rule.action, isin=isin, name=name,
        ticker=ticker, lot_id=lot_id,
        suppressed=rule.suppressed, suppressed_reason=rule.suppressed_reason,
    )


def _skip(signal: Signal, reason: str) -> Signal:
    signal.skipped_reason = reason
    return signal


# ── lot-scoped rules ─────────────────────────────────────────────────────────

def _lot_threshold_rule(ctx: Context, rule_name: str, direction: Direction,
                        min_abs_key: str) -> list[Signal]:
    out: list[Signal] = []
    for holding in ctx.holdings:
        rule = ctx.cfg.rule(rule_name, holding.isin)
        if not rule.values.get("enabled"):
            continue
        threshold = float(rule.get("threshold_pct"))
        min_abs = rule.get_optional(min_abs_key)

        for view in ctx.ledger.views(holding.isin, holding.price, ctx.as_of):
            signal = _base(rule, "LOT", holding.isin, holding.name,
                           holding.ticker, view.lot.lot_id)
            gain = view.gain_pct
            signal.value = gain
            signal.threshold = threshold
            signal.direction = direction
            signal.distance = _distance(gain, threshold, direction)
            signal.needs = ctx.money(view.price_at_pct(threshold))

            hit = _fires(gain, threshold, direction)
            if hit and min_abs is not None and abs(view.gain_abs) < float(min_abs):
                hit = False
                signal.skipped_reason = (
                    f"{ctx.money(abs(view.gain_abs))} is below the "
                    f"{ctx.money(float(min_abs))} floor for this rule"
                )
            signal.fired = hit and not rule.suppressed

            signal.evidence = {
                "bought": ctx.when(view.lot.when),
                "quantity": view.lot.qty_open,
                "entry": view.lot.price,
                "now": view.price,
                "gain_pct": gain,
                "gain_abs": view.gain_abs,
                "days_held": view.days_held,
                "trigger_price": view.price_at_pct(threshold),
                "lot_value": view.value,
            }
            verb = "up" if gain >= 0 else "down"
            signal.headline = (
                f"You bought {view.lot.qty_open:g} share"
                f"{'s' if view.lot.qty_open != 1 else ''} on "
                f"{ctx.when(view.lot.when)} at {ctx.money(view.lot.price)}. "
                f"Now {ctx.money(view.price)} — {verb} {abs(gain):.1f}% "
                f"({view.gain_abs:+,.2f} {ctx.currency}), held {view.days_held} days."
            )
            out.append(signal)
    return out


def rule_lot_gain(ctx: Context) -> list[Signal]:
    return _lot_threshold_rule(ctx, "lot_gain", "above", "min_abs_gain")


def rule_lot_loss(ctx: Context) -> list[Signal]:
    return _lot_threshold_rule(ctx, "lot_loss", "below", "min_abs_loss")


def rule_lot_milestone(ctx: Context) -> list[Signal]:
    """Informational ping each time a lot clears a fresh round step."""
    out: list[Signal] = []
    for holding in ctx.holdings:
        rule = ctx.cfg.rule("lot_milestone", holding.isin)
        if not rule.values.get("enabled"):
            continue
        step = float(rule.get("step_pct"))
        for view in ctx.ledger.views(holding.isin, holding.price, ctx.as_of):
            signal = _base(rule, "LOT", holding.isin, holding.name,
                           holding.ticker, view.lot.lot_id)
            gain = view.gain_pct
            reached = (int(gain // step) * step) if gain >= step else 0.0
            signal.value = gain
            # When it fires, report the step it *cleared*; otherwise the next one up.
            signal.threshold = reached if reached else step
            signal.direction = "above"
            next_step = reached + step if reached else step
            signal.distance = _distance(gain, next_step, "above")
            signal.needs = ctx.money(view.price_at_pct(next_step))
            signal.fired = reached > 0 and not rule.suppressed
            signal.evidence = {
                "milestone": reached, "step": step, "gain_pct": gain,
                "gain_abs": view.gain_abs, "bought": ctx.when(view.lot.when),
            }
            if reached:
                signal.headline = (
                    f"Lot from {ctx.when(view.lot.when)} has cleared "
                    f"+{reached:g}% ({view.gain_abs:+,.2f} {ctx.currency})."
                )
            out.append(signal)
    return out


# ── position-scoped rules ────────────────────────────────────────────────────

def _position_pnl_rule(ctx: Context, rule_name: str, direction: Direction) -> list[Signal]:
    out: list[Signal] = []
    for holding in ctx.holdings:
        rule = ctx.cfg.rule(rule_name, holding.isin)
        if not rule.values.get("enabled"):
            continue
        signal = _base(rule, "POSITION", holding.isin, holding.name, holding.ticker)
        threshold = float(rule.get("threshold_pct"))
        signal.threshold = threshold
        signal.direction = direction

        if holding.unrealized_pct is None:
            out.append(_skip(signal, "no cost basis available for this position"))
            continue

        pnl = holding.unrealized_pct
        signal.value = pnl
        signal.distance = _distance(pnl, threshold, direction)
        signal.fired = _fires(pnl, threshold, direction) and not rule.suppressed
        if holding.avg_cost:
            trigger = holding.avg_cost * (1.0 + threshold / 100.0)
            signal.needs = ctx.money(trigger)
            signal.evidence["trigger_price"] = trigger
        signal.evidence.update({
            "avg_cost": holding.avg_cost, "now": holding.price,
            "unrealized_pct": pnl, "unrealized_abs": holding.unrealized_abs,
            "quantity": holding.quantity, "lots": len(ctx.ledger.open_lots(holding.isin)),
        })
        lots = len(ctx.ledger.open_lots(holding.isin))
        signal.headline = (
            f"Blended position {'up' if pnl >= 0 else 'down'} {abs(pnl):.1f}% "
            f"({(holding.unrealized_abs or 0):+,.2f} {ctx.currency})"
            f"{f' across {lots} lots' if lots > 1 else ''}."
        )
        out.append(signal)
    return out


def rule_take_profit(ctx: Context) -> list[Signal]:
    return _position_pnl_rule(ctx, "take_profit", "above")


def rule_stop_loss(ctx: Context) -> list[Signal]:
    return _position_pnl_rule(ctx, "stop_loss", "below")


def rule_move(ctx: Context) -> list[Signal]:
    out: list[Signal] = []
    for item in [*ctx.holdings, *ctx.watchlist]:
        rule = ctx.cfg.rule("move", item.isin)
        if not rule.values.get("enabled"):
            continue
        signal = _base(rule, "POSITION", item.isin, item.name, item.ticker)
        threshold = float(rule.get("threshold_pct"))
        signal.threshold = threshold

        day = item.day_change_pct
        if day is None:
            out.append(_skip(signal, "no previous close to compare against"))
            continue
        signal.value = abs(day)
        signal.distance = _distance(abs(day), threshold, "above")
        signal.fired = abs(day) >= threshold and not rule.suppressed
        signal.evidence = {
            "day_change_pct": day, "price": item.price,
            "previous_close": item.prev_close,
            "held": isinstance(item, Holding),
        }
        signal.headline = (
            f"{'Rose' if day >= 0 else 'Fell'} {abs(day):.2f}% "
            f"to {ctx.money(item.price)} on the day."
        )
        out.append(signal)
    return out


def rule_drawdown(ctx: Context) -> list[Signal]:
    out: list[Signal] = []
    for item in [*ctx.holdings, *ctx.watchlist]:
        rule = ctx.cfg.rule("drawdown", item.isin)
        if not rule.values.get("enabled"):
            continue
        signal = _base(rule, "POSITION", item.isin, item.name, item.ticker)
        threshold = float(rule.get("threshold_pct"))
        lookback = rule.get("lookback")
        signal.threshold = threshold

        series = ctx.series.get(item.isin)
        high = series.high() if series else None
        if not high or high <= 0:
            out.append(_skip(signal, f"no {lookback} price history cached"))
            continue

        off_high = (1.0 - item.price / high) * 100.0
        signal.value = off_high
        signal.distance = _distance(off_high, threshold, "above")
        signal.fired = off_high >= threshold and not rule.suppressed
        signal.needs = ctx.money(high * (1.0 - threshold / 100.0))
        signal.evidence = {
            "lookback": lookback, "high": high, "now": item.price,
            "off_high_pct": off_high, "points": len(series.points) if series else 0,
            "held": isinstance(item, Holding),
        }
        signal.headline = (
            f"Trading {off_high:.1f}% below its {lookback} high of {ctx.money(high)}."
        )
        out.append(signal)
    return out


def rule_sma_cross(ctx: Context) -> list[Signal]:
    out: list[Signal] = []
    for item in [*ctx.holdings, *ctx.watchlist]:
        rule = ctx.cfg.rule("sma_cross", item.isin)
        if not rule.values.get("enabled"):
            continue
        signal = _base(rule, "POSITION", item.isin, item.name, item.ticker)
        fast_days = int(rule.get("fast_days"))
        slow_days = int(rule.get("slow_days"))
        confirm = int(rule.get("confirm_days"))
        max_age = int(rule.get("max_age_days"))

        series = ctx.series.get(item.isin)
        if series is None or len(series.points) < slow_days + confirm + 1:
            out.append(_skip(signal, f"need {slow_days + confirm + 1} bars of history"))
            continue

        fast, slow = series.sma(fast_days), series.sma(slow_days)
        if fast is None or slow is None:
            out.append(_skip(signal, "not enough bars for both averages"))
            continue

        age, kind = _find_cross(series, fast_days, slow_days, max_age + confirm)
        spread = (fast / slow - 1.0) * 100.0
        signal.value = float(age) if age is not None else float(max_age + 1)
        signal.threshold = float(max_age)
        signal.direction = "below"
        signal.unit = "days"
        signal.distance = _distance(signal.value, signal.threshold, "below")

        held = age is not None and age >= confirm
        signal.fired = bool(age is not None and age <= max_age and held) and not rule.suppressed
        if signal.fired and kind == "death":
            signal.action = "SELL"
        signal.evidence = {
            "fast_days": fast_days, "slow_days": slow_days,
            "fast": fast, "slow": slow, "spread_pct": spread,
            "cross": kind, "age_days": age, "max_age_days": max_age,
            "held": isinstance(item, Holding),
        }
        if age is None:
            signal.headline = (
                f"No {fast_days}/{slow_days} crossover in the cached window "
                f"(SMA{fast_days} {ctx.money(fast)} vs SMA{slow_days} {ctx.money(slow)})."
            )
        else:
            signal.headline = (
                f"{'Golden' if kind == 'golden' else 'Death'} cross "
                f"{age} session{'s' if age != 1 else ''} ago — SMA{fast_days} "
                f"{ctx.money(fast)} vs SMA{slow_days} {ctx.money(slow)}."
            )
        out.append(signal)
    return out


def _find_cross(series: Series, fast_days: int, slow_days: int,
                horizon: int) -> tuple[int | None, str | None]:
    """Bars since the most recent SMA crossover, and its direction."""
    for offset in range(horizon + 1):
        f_now, s_now = series.sma_at(fast_days, offset), series.sma_at(slow_days, offset)
        f_prev, s_prev = series.sma_at(fast_days, offset + 1), series.sma_at(slow_days, offset + 1)
        if None in (f_now, s_now, f_prev, s_prev):
            return None, None
        if (f_prev - s_prev) * (f_now - s_now) < 0:
            return offset, "golden" if f_now > s_now else "death"
    return None, None


# ── portfolio-scoped rules ───────────────────────────────────────────────────

def rule_concentration(ctx: Context) -> list[Signal]:
    out: list[Signal] = []
    for holding in ctx.holdings:
        rule = ctx.cfg.rule("concentration", holding.isin)
        if not rule.values.get("enabled"):
            continue
        signal = _base(rule, "PORTFOLIO", holding.isin, holding.name, holding.ticker)
        threshold = float(rule.get("threshold_pct"))
        signal.threshold = threshold

        weight = ctx.weight(holding)
        if weight is None:
            out.append(_skip(signal, "portfolio total value unknown"))
            continue
        signal.value = weight
        signal.distance = _distance(weight, threshold, "above")
        signal.fired = weight >= threshold and not rule.suppressed
        signal.evidence = {
            "weight_pct": weight, "value": holding.value,
            "portfolio_total": ctx.portfolio.total_value,
        }
        signal.headline = (
            f"{weight:.1f}% of the portfolio "
            f"({ctx.money(holding.value or 0)} of "
            f"{ctx.money(ctx.portfolio.total_value or 0)})."
        )
        out.append(signal)
    return out


def rule_cash_drag(ctx: Context) -> list[Signal]:
    rule = ctx.cfg.rule("cash_drag")
    if not rule.values.get("enabled"):
        return []
    signal = _base(rule, "PORTFOLIO", "-", "Cash", None)
    threshold = float(rule.get("threshold_pct"))
    signal.threshold = threshold

    total, cash = ctx.portfolio.total_value, ctx.portfolio.cash
    if not total or cash is None or total <= 0:
        return [_skip(signal, "cash or portfolio total unknown")]

    pct = cash / total * 100.0
    signal.value = pct
    signal.distance = _distance(pct, threshold, "above")
    signal.fired = pct >= threshold and not rule.suppressed
    signal.evidence = {"cash": cash, "portfolio_total": total, "cash_pct": pct}
    signal.headline = (
        f"{ctx.money(cash)} sitting in cash — {pct:.1f}% of the portfolio."
    )
    return [signal]


RULES = {
    "lot_gain": rule_lot_gain,
    "lot_loss": rule_lot_loss,
    "lot_milestone": rule_lot_milestone,
    "take_profit": rule_take_profit,
    "stop_loss": rule_stop_loss,
    "move": rule_move,
    "drawdown": rule_drawdown,
    "sma_cross": rule_sma_cross,
    "concentration": rule_concentration,
    "cash_drag": rule_cash_drag,
}


def evaluate(ctx: Context) -> list[Signal]:
    """Run every configured rule. Returns fired and non-fired alike."""
    out: list[Signal] = []
    for name, fn in RULES.items():
        try:
            ctx.cfg.rule(name)
        except Exception:
            continue  # rule not present in this config
        out.extend(fn(ctx))
    return out


def apply_cooldowns(signals: Sequence[Signal], state, cfg: Config, now=None,
                    *, seed: bool | None = None) -> list[Signal]:
    """Decide which fired signals are actually emitted, and remember the ones that are.

    `seed` records every currently-true signal without emitting any of them. It
    defaults to whatever the state says about being brand new: on a first run,
    establishing the baseline quietly beats opening with a wall of alerts about
    things that have been true for months.
    """
    seeding = state.is_new if seed is None else seed
    emitted: list[Signal] = []
    for signal in signals:
        if not signal.fired or signal.suppressed or signal.value is None:
            continue
        rule = cfg.rule(signal.rule, signal.isin)

        if seeding:
            if signal.rule == "lot_milestone":
                state.record_milestone(
                    state.key(signal.rule, signal.isin, signal.lot_id),
                    float(signal.evidence.get("milestone", 0.0)),
                )
            else:
                state.record(signal.state_key(), signal.value, now)
            signal.emitted = False
            signal.cooldown_reason = "baseline (first run)"
            continue

        if signal.rule == "lot_milestone":
            key = state.key(signal.rule, signal.isin, signal.lot_id)
            reached = float(signal.evidence.get("milestone", 0.0))
            if reached <= state.highest_milestone(key):
                signal.cooldown_reason = f"already reported +{reached:g}%"
                continue
            state.record_milestone(key, reached)
            signal.emitted = True
            signal.cooldown_reason = "new milestone"
            emitted.append(signal)
            continue

        key = signal.state_key()
        ok, reason = state.should_emit(
            key, signal.value,
            cooldown_hours=rule.cooldown_hours,
            escalate_pct=rule.get_optional("escalate_pct"),
            now=now,
        )
        signal.emitted = ok
        signal.cooldown_reason = reason
        if ok:
            state.record(key, signal.value, now)
            emitted.append(signal)

    # The baseline exists now, so a later pass in this same process behaves
    # normally instead of silently seeding again.
    state.is_new = False
    return emitted


def collapse(signals: Sequence[Signal]) -> list[Signal]:
    """Fold sibling lot signals into one line per instrument and rule.

    A position built up over thirteen purchases produces thirteen near-identical
    lot_loss signals. Listing them all is not thoroughness — it buries the other
    twenty positions and makes the whole report unreadable. One line carries the
    worst lot, how many tripped, and the combined euro figure; `./sc-agent lots
    TICKER` and `why` still show every individual lot.

    Non-lot signals pass through untouched.
    """
    groups: dict[tuple[str, str], list[Signal]] = {}
    passthrough: list[Signal] = []
    for s in signals:
        if s.lot_id:
            groups.setdefault((s.isin, s.rule), []).append(s)
        else:
            passthrough.append(s)

    out = list(passthrough)
    for members in groups.values():
        # Represent the group by its most extreme member.
        lead = max(members, key=lambda s: abs(s.value or 0.0))
        if len(members) > 1:
            lead.group_count = len(members)
            lead.group_worst = lead.value
            total = sum(float(s.evidence.get("gain_abs") or 0.0) for s in members)
            lead.group_total_abs = total
            qty = sum(float(s.evidence.get("quantity") or 0.0) for s in members)
            direction = "up" if (lead.value or 0) >= 0 else "down"
            lead.headline = (
                f"{len(members)} lots ({qty:g} shares) are {direction} past the "
                f"threshold — worst {abs(lead.value or 0):.1f}% on the "
                f"{lead.evidence.get('bought')} purchase. Combined "
                f"{total:+,.2f} across all {len(members)}."
            )
        out.append(lead)
    return out


ACTION_ORDER = {"SELL": 0, "TRIM": 1, "BUY": 2, "WATCH": 3, "INFO": 4}


def rank(signals: Sequence[Signal]) -> list[Signal]:
    """Most consequential first: action severity, then how far past threshold."""
    return sorted(
        signals,
        key=lambda s: (ACTION_ORDER.get(s.action, 9), -(abs(s.distance or 0.0))),
    )
