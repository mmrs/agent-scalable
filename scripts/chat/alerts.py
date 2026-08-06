"""The channel seam — one alert, many ways to deliver it.

An *alert* is a structured payload (`Alert`); *delivery* is a *channel*, each
with its own on/off switch. A new provider is one `Channel` subclass, one
`CHANNELS` entry, one config table — `monitor.py` never changes.

Two rendering methods enforce a privacy boundary: `local_text()` is the full
picture for the on-device banner; `telegram_text()` carries name, action and
percentage only — no euro amount or share count, since Telegram is a
third-party relay.
"""

from __future__ import annotations

import html
import shutil
import subprocess
from dataclasses import dataclass, field
from pathlib import Path
from typing import Sequence

from chat import telegram_api
from core.config import Config

# Kind → emoji + human noun for the title line.
_KIND_TITLES = {
    "sell": ("💰", "Holding in profit"),
    "buy": ("🩸", "Holding in the dip"),
    "issue": ("⚠️", "Needs attention"),
    "earnings": ("📅", "Reports today"),
    "watch": ("👀", "Watchlist move"),
}

# Corporate suffixes dropped so a remote line reads "SELL Canadian Solar", not
# "SELL Canadian Solar Inc". Identity only — no money or share count ever.
_NAME_NOISE = {
    "inc", "incorporated", "corp", "corporation", "co", "company", "plc", "ltd",
    "limited", "llc", "ag", "se", "nv", "n.v.", "sa", "spa", "oyj", "asa",
    "holding", "holdings", "group", "the", "ord", "adr", "class",
}


def _short_name(name: str) -> str:
    if not name:
        return ""
    words = name.replace(",", " ").split()
    kept = [w for w in words if w.strip(".").lower() not in _NAME_NOISE] or words
    return " ".join(kept[:3])[:28].strip()


def _move_phrase(now_pct: float | None, prev_pct: float | None) -> str:
    """"↑ 2.3 pts (from +11.0%)" — the change since the last alert. Empty on a
    first alert, so it never implies a move it can't substantiate."""
    if now_pct is None or prev_pct is None:
        return ""
    delta = now_pct - prev_pct
    if delta == 0:
        return ""
    arrow = "↑" if delta > 0 else "↓"
    return f"{arrow} {abs(delta):.1f} pts (from {prev_pct:+.1f}%)"


def _group_id(alert) -> str:
    """A macOS notification group distinct per holding — keying on kind alone
    made every SELL collapse onto one banner; a re-alert now updates in place."""
    ident = "".join(ch for ch in (alert.ticker or alert.name or "x") if ch.isalnum())
    return f"sc-agent.{alert.kind}.{ident[:24] or 'x'}"


@dataclass
class Alert:
    """A channel-agnostic payload built from one signal (or trade)."""

    kind: str
    action: str
    subject: str          # full display subject, e.g. "Apple Inc (AAPL)"
    name: str             # bare instrument name, e.g. "Apple Inc"
    ticker: str | None
    title: str
    body: str
    detail: str = ""
    value: float | None = None
    threshold: float | None = None
    prev: float | None = None     # last alerted percent, so the card can show the move since
    price: float | None = None    # current market price
    held: bool = True
    link: Path | None = None
    # Earnings-only, kept alongside `body` so _telegram_earnings_text can
    # bold-render the source figures rather than parse the plain body.
    horizon: str = ""
    is_estimate: bool = False
    reported: bool = False
    eps_estimate: float | None = None
    eps_actual: float | None = None
    prev_price: float | None = None
    price_lookback_days: int = 1
    portfolio_pnl_pct: float | None = None
    currency: str | None = None
    is_ath: bool = False   # new high/low since tracking began — mutually exclusive
    is_atl: bool = False

    @classmethod
    def from_verdict(cls, v, cfg: Config, link: Path | None = None, *,
                     is_ath: bool = False, is_atl: bool = False) -> "Alert":
        kind = v.action.lower()
        emoji, noun = _KIND_TITLES.get(kind, ("•", kind))
        reading = f"{v.pnl_pct:+.1f}%" if v.pnl_pct is not None else ""
        threshold = v.sell_pct if v.action == "SELL" else v.buy_pct
        move = _move_phrase(v.pnl_pct, getattr(v, "prev_pct", None))
        title = f"{emoji} {v.action} · {v.subject}"
        lead = f"{noun} — {reading}" + (f"  {move}" if move else "")
        body = f"{lead}. {v.headline}".strip()
        return cls(
            kind=kind, action=v.action, subject=v.subject, name=v.name,
            ticker=v.ticker, title=title, body=body, detail=v.headline,
            value=v.pnl_pct, threshold=threshold, prev=getattr(v, "prev_pct", None),
            price=getattr(v, "price", None), held=True, link=link,
            is_ath=is_ath, is_atl=is_atl,
        )

    @classmethod
    def from_watch(cls, m, cfg: Config, link: Path | None = None, *,
                   is_ath: bool = False, is_atl: bool = False) -> "Alert":
        """Build an alert from one watchlist price move (`signals.WatchMove`,
        duck-typed — this module imports neither signals.py nor earnings.py).

        `value` is the move since the anchor (the price this name last had
        something to say at); `prev_price` carries that anchor itself, so
        `telegram_text` can show "← €12.30" instead of a second percentage —
        a watchlist name has no cost basis for a percentage to be measured
        against the way a holding's `prev` is.
        """
        kind = "watch"
        emoji, noun = _KIND_TITLES.get(kind, ("•", kind))
        arrow = "▲" if m.move_pct >= 0 else "▼"
        title = f"{emoji} WATCH {arrow} {m.subject}"
        body = f"{noun} — {m.move_pct:+.1f}% since the last alert. {m.headline}"
        return cls(
            kind=kind, action="WATCH", subject=m.subject, name=m.name,
            ticker=m.ticker, title=title, body=body, detail=m.headline,
            value=m.move_pct, prev_price=m.anchor,
            # Signed so the card's 🎯 shows the band actually crossed, not just
            # its magnitude: a 5% drop crossed the −5% edge, not the +5% one.
            threshold=m.threshold_pct if m.move_pct >= 0 else -m.threshold_pct,
            price=m.price, held=False, link=link,
            currency=m.currency,
            is_ath=is_ath, is_atl=is_atl,
        )

    @classmethod
    def from_earnings(cls, hit, cfg: Config, link: Path | None = None) -> "Alert":
        """Build an alert from one earnings-calendar hit (`earnings.EarningsHit`,
        duck-typed). Only price and percentages ever land on `hit` — the privacy
        boundary is satisfied by construction, not redaction.

        `horizon` ("today"/"tomorrow") says which calendar day the bot checked,
        so an early-warning "tomorrow" hit never reads as already happened. The
        ✅/⏳ status comes from `hit.reported` (Finnhub's `epsActual` present),
        not the calendar date, which only says a report is scheduled.
        """
        kind = "earnings"
        emoji, _ = _KIND_TITLES.get(kind, ("•", kind))
        status = "✅" if hit.reported else "⏳"
        verb = "Reported" if hit.reported else "Reports"   # past tense once actually out
        noun = f"{verb} {hit.horizon}"
        when = hit.horizon + (" (estimated date)" if hit.is_estimate else "")
        move = (f"{hit.change_pct:+.1f}% last close" if hit.change_pct is not None
               else "last-close move unavailable")
        title = f"{emoji} {hit.subject} — {noun} {status}"
        # Status repeated here since Telegram renders from `body`, not `title`.
        lines = [f"{status} {verb} {when}. {move}."]
        if hit.price is not None and hit.prev_price is not None:
            currency = f"{hit.currency} " if hit.currency else ""
            lines.append(f"{currency}{hit.price:,.2f} now, {currency}{hit.prev_price:,.2f} "
                        f"({-hit.price_lookback_days} day(s) ago)")
        if hit.eps_estimate is not None:
            eps_line = f"EPS estimate {hit.eps_estimate:+.2f}"
            if hit.reported and hit.eps_actual is not None:
                eps_line += f", actual {hit.eps_actual:+.2f}"
            lines.append(eps_line)
        if hit.portfolio_pnl_pct is not None:
            lines.append(f"Portfolio {hit.portfolio_pnl_pct:+.1f}%")
        body = "\n".join(lines)
        return cls(
            kind=kind, action="REPORT", subject=hit.subject, name=hit.name,
            ticker=hit.ticker, title=title, body=body, detail=body,
            value=hit.change_pct, threshold=None, prev=None,
            price=hit.price, held=hit.held, link=link,
            horizon=hit.horizon, is_estimate=hit.is_estimate, reported=hit.reported,
            eps_estimate=hit.eps_estimate, eps_actual=hit.eps_actual,
            prev_price=hit.prev_price, price_lookback_days=hit.price_lookback_days,
            portfolio_pnl_pct=hit.portfolio_pnl_pct, currency=hit.currency,
        )

    def local_text(self) -> tuple[str, str]:
        """Full on-device text: (title, body). Nothing withheld — it never leaves the Mac."""
        return self.title, self.body

    def telegram_text(self) -> str:
        """Remote text for Telegram, HTML-formatted: short name, action,
        percentage, market price — position values, cost basis and share
        counts stay off a third-party relay."""
        if self.kind == "earnings":
            return self._telegram_earnings_text()
        who = _short_name(self.name) or self.ticker or "a holding"
        emoji, _ = _KIND_TITLES.get(self.kind, ("•", self.kind))
        up = (self.value or 0) >= 0
        dot = "🟢" if up else "🔴"

        # Three lines sized for a smart-watch banner: no filler, each value
        # carried by position or an icon so nothing wraps.

        # Line 1: action + name (bold) + ticker (monospace).
        ticker_part = f" <code>${html.escape(self.ticker)}</code>" if self.ticker else ""
        # Holdings carry no `currency` (always base currency, €). A watchlist
        # name keeps its own — labelling a USD price "€" would be wrong.
        price_part = ""
        if self.price is not None:
            code = (self.currency or "EUR").upper()
            money = (f"€{self.price:,.2f}" if code == "EUR"
                     else f"{html.escape(code)} {self.price:,.2f}")
            price_part = f" · {money}"
        extreme_part = " 🔺" if self.is_ath else (" 🔻" if self.is_atl else "")
        lines = [f"{emoji} <b>{html.escape(self.action)} {html.escape(who)}</b>"
                f"{ticker_part}{price_part}{extreme_part}"]

        # Line 2: current ← previous. A holding's "previous" is a percentage
        # (P&L against cost, at the last alert); a watchlist name's is a price
        # (`prev_price`, the anchor) — it has no cost for a percentage to mean
        # anything against. Bold current leads; collapses to current alone on
        # a first alert (no prior point for a holding, never the case for a
        # watch move — the anchor always exists by the time one can fire).
        if self.value is not None:
            now = f"{self.value:+.1f}%"
            if self.prev_price is not None:
                code = (self.currency or "EUR").upper()
                ref = (f"€{self.prev_price:,.2f}" if code == "EUR"
                      else f"{html.escape(code)} {self.prev_price:,.2f}")
                lines.append(f"{dot} <b>{now}</b> ← {ref}")
            elif self.prev is not None:
                lines.append(f"{dot} <b>{now}</b> ← {self.prev:+.1f}%")
            else:
                lines.append(f"{dot} <b>{now}</b>")

        # Line 3: move since last alert + 🎯 target. Omitted for a watch move —
        # `value` already *is* that move, nothing left to diff against.
        third = []
        if (self.prev_price is None and self.prev is not None
                and self.value is not None and self.value != self.prev):
            d = self.value - self.prev
            third.append(f"{'↑' if d > 0 else '↓'}{abs(d):.1f}")
        if self.threshold is not None:
            third.append(f"🎯 {self.threshold:+.0f}%")
        if third:
            lines.append("  ".join(third))

        return "\n".join(lines)

    def _telegram_earnings_text(self) -> str:
        """Earnings card: name + ticker, then the same figures `from_earnings`
        put in `self.body`, rebuilt from the raw fields so every number can be
        bolded (matching the `<b>` convention above)."""
        who = _short_name(self.name) or self.ticker or "a holding"
        ticker_part = f" <code>${html.escape(self.ticker)}</code>" if self.ticker else ""
        status = "✅" if self.reported else "⏳"
        verb = "Reported" if self.reported else "Reports"
        when = self.horizon + (" (estimated date)" if self.is_estimate else "")
        move = (f"<b>{self.value:+.1f}%</b> last close" if self.value is not None
               else "last-close move unavailable")
        lines = [f"{status} {verb} {html.escape(when)}. {move}."]
        if self.price is not None and self.prev_price is not None:
            currency = f"{html.escape(self.currency)} " if self.currency else ""
            lines.append(f"{currency}<b>{self.price:,.2f}</b> now, {currency}"
                        f"<b>{self.prev_price:,.2f}</b> ({-self.price_lookback_days} day(s) ago)")
        if self.eps_estimate is not None:
            eps_line = f"EPS estimate <b>{self.eps_estimate:+.2f}</b>"
            if self.reported and self.eps_actual is not None:
                eps_line += f", actual <b>{self.eps_actual:+.2f}</b>"
            lines.append(eps_line)
        if self.portfolio_pnl_pct is not None:
            lines.append(f"Portfolio <b>{self.portfolio_pnl_pct:+.1f}%</b>")
        body_html = "\n".join(lines)
        return f"📅 <b>{html.escape(who)}</b>{ticker_part}\n{body_html}"


class Channel:
    name = ""   # subclass's key under alerts.<name> and CHANNELS

    def enabled(self, cfg: Config) -> bool:
        raise NotImplementedError

    def kinds(self, cfg: Config) -> set[str]:
        """Alert kinds this channel delivers — its own `alerts.<name>.kinds`
        if set, else the global `alerts.kinds` default."""
        section = cfg.get(f"alerts.{self.name}")
        if isinstance(section, dict) and "kinds" in section:
            return set(section["kinds"])
        return set(cfg.get("alerts.kinds"))

    def dedup_key(self, alert: Alert) -> str:
        """Identity of an alert as this channel renders it, so two signals
        that collapse to the same message deliver only once."""
        raise NotImplementedError

    def deliver(self, alert: Alert, cfg: Config) -> None:
        raise NotImplementedError


class MacChannel(Channel):
    name = "macos"

    def enabled(self, cfg: Config) -> bool:
        return bool(cfg.get("alerts.macos.enabled"))

    def dedup_key(self, alert: Alert) -> str:
        title, body = alert.local_text()
        return f"{title}\n{body}"

    def deliver(self, alert: Alert, cfg: Config) -> None:
        title, body = alert.local_text()
        sound = str(cfg.get("alerts.macos.sound") or "").strip()
        prefer = bool(cfg.get("alerts.macos.prefer_terminal_notifier"))
        tn = shutil.which("terminal-notifier") if prefer else None
        if tn:
            args = [tn, "-title", title, "-message", body,
                    "-group", _group_id(alert),
                    "-sender", str(cfg.get("alerts.macos.sender"))]
            if sound:
                args += ["-sound", sound]
            if alert.link is not None and cfg.get("alerts.macos.open_target") != "none":
                args += ["-open", Path(alert.link).resolve().as_uri()]
            subprocess.run(args, capture_output=True, timeout=8, check=False)
            return
        # Fallback: non-clickable but never fails.
        import json as _json
        script = f"display notification {_json.dumps(body)} with title {_json.dumps(title)}"
        if sound:
            script += f" sound name {_json.dumps(sound)}"
        subprocess.run(
            ["osascript", "-e", script],
            capture_output=True, timeout=5, check=False,
        )


class TelegramChannel(Channel):
    """Push to a private Telegram bot chat — redacted text only (see `telegram_text`)."""

    name = "telegram"

    def enabled(self, cfg: Config) -> bool:
        return bool(cfg.get("alerts.telegram.enabled"))

    def dedup_key(self, alert: Alert) -> str:
        return alert.telegram_text()

    def deliver(self, alert: Alert, cfg: Config) -> None:
        token = cfg.secret("TELEGRAM_BOT_TOKEN").strip()
        chat = cfg.secret("TELEGRAM_CHAT_ID").strip()
        if not token or not chat:
            print("alerts: telegram enabled but TELEGRAM_BOT_TOKEN / "
                  "TELEGRAM_CHAT_ID missing from config/secrets.toml — skipping.")
            return
        timeout = float(cfg.get("alerts.telegram.timeout_seconds"))
        try:
            telegram_api.send_message(token, chat, alert.telegram_text(), timeout=timeout)
        except telegram_api.TelegramError as exc:
            print(f"alerts: telegram not delivered. {exc}")
        except Exception as exc:  # noqa: BLE001 — best-effort; never break the cycle
            print(f"alerts: telegram delivery failed — {exc}")


CHANNELS: dict[str, type[Channel]] = {
    "macos": MacChannel,
    "telegram": TelegramChannel,
}


def dispatch(alerts: Sequence[Alert], cfg: Config, *, offline: bool = False) -> None:
    """Deliver each alert to every enabled channel. One channel failing never
    stops another or the monitor cycle."""
    if not alerts:
        return
    for key, factory in CHANNELS.items():
        channel = factory()
        try:
            if not channel.enabled(cfg):
                continue
            if offline and key != "macos":   # remote channels stay hermetic offline
                continue
            kinds = channel.kinds(cfg)
            payloads = [a for a in alerts if a.kind in kinds]
            if not payloads:
                continue
            seen: set[str] = set()
            for alert in payloads:
                dk = channel.dedup_key(alert)
                if dk in seen:
                    continue
                seen.add(dk)
                try:
                    channel.deliver(alert, cfg)
                except Exception as exc:  # noqa: BLE001
                    print(f"alerts: {key} delivery error — {exc}")
        except Exception as exc:  # noqa: BLE001
            print(f"alerts: {key} channel error — {exc}")
