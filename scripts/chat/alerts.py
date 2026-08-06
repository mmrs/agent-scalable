"""The channel seam — one alert, many ways to deliver it.

An *alert* is a structured payload (`Alert`); *delivery* is a *channel*. The
monitor builds alerts from fired signals and hands them to `dispatch`, which asks
every registered channel whether it is enabled and, if so, delivers to it. macOS
and Telegram each carry their own on/off switch, so either, both, or neither can
be live at once. A new provider is one `Channel` subclass, one `CHANNELS` entry
and one config table — `monitor.py` never changes.

Two rendering methods enforce a privacy boundary: `local_text()` is the full
picture (amounts, names) for the on-device banner; `telegram_text()` carries the
short company name, action and percentage only — never a euro amount or a share
count, because Telegram is a third-party relay and the message text transits
their server. The money/quantity redaction lives in the formatter, not in config.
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
    """"↑ 2.3 pts (from +11.0%)" — the change since the last alert on this holding.

    Empty when there's no prior reading (the first alert for a holding), so a
    fresh alert doesn't imply a move it can't substantiate. Leads with an arrow so
    it stays legible even where a macOS banner truncates the sentence that follows.
    """
    if now_pct is None or prev_pct is None:
        return ""
    delta = now_pct - prev_pct
    if delta == 0:
        return ""
    arrow = "↑" if delta > 0 else "↓"
    return f"{arrow} {abs(delta):.1f} pts (from {prev_pct:+.1f}%)"


def _group_id(alert) -> str:
    """A macOS notification group that is distinct per holding.

    terminal-notifier treats same-group banners as *updates*, so keying on the
    kind alone made every SELL collapse onto one banner. Keying on the holding
    keeps different holdings as separate, persistent notifications, while a
    re-alert on the same holding still updates in place (the latest reading, not
    a growing stack of stale ones).
    """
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
    # Earnings-only: kept alongside `body` (plain text, for the macOS card) so
    # `_telegram_earnings_text` can build its own bold-numbers HTML rendering
    # straight from the source figures instead of parsing the plain body.
    horizon: str = ""
    is_estimate: bool = False
    reported: bool = False
    eps_estimate: float | None = None
    eps_actual: float | None = None
    prev_price: float | None = None
    price_lookback_days: int = 1
    portfolio_pnl_pct: float | None = None
    currency: str | None = None

    @classmethod
    def from_verdict(cls, v, cfg: Config, link: Path | None = None) -> "Alert":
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
        )

    @classmethod
    def from_watch(cls, m, cfg: Config, link: Path | None = None) -> "Alert":
        """Build an alert from one watchlist price move — see `signals.WatchMove`.

        `m` is duck-typed (isin, name, ticker, subject, price, anchor, move_pct,
        threshold_pct, currency, headline), the same pattern `from_verdict` and
        `from_earnings` use — this module imports neither signals.py nor
        earnings.py.

        The payload deliberately carries the *same* fields a SELL/BUY alert does,
        so `telegram_text` renders one card shape for both and the reader learns a
        single layout: `value` is the current reading, `prev` the reading at the
        last alert (the renderer derives the change between them), `threshold` the
        line that was crossed, `price` the current price.

        What differs is only what the reading measures. A holding's is P&L against
        average cost; a watchlist name has no cost, so its reading is the move
        against the baseline price recorded when watching started. Only price and
        percentages reach the payload — with no position there is no value or share
        count to leak.
        """
        kind = "watch"
        emoji, noun = _KIND_TITLES.get(kind, ("•", kind))
        arrow = "▲" if m.pct >= 0 else "▼"
        title = f"{emoji} WATCH {arrow} {m.subject}"
        body = f"{noun} — {m.pct:+.1f}% overall, {m.change_pct:+.1f} since the "
        body += "last alert. " if m.prev_pct is not None else "baseline. "
        body += m.headline
        return cls(
            kind=kind, action="WATCH", subject=m.subject, name=m.name,
            ticker=m.ticker, title=title, body=body, detail=m.headline,
            value=m.pct, prev=m.prev_pct,
            # Signed so the card's 🎯 shows the band actually crossed, not just
            # its magnitude: a 5% drop crossed the −5% edge, not the +5% one.
            threshold=m.threshold_pct if m.change_pct >= 0 else -m.threshold_pct,
            price=m.price, held=False, link=link,
            currency=m.currency,
        )

    @classmethod
    def from_earnings(cls, hit, cfg: Config, link: Path | None = None) -> "Alert":
        """Build an alert from one earnings-calendar hit — see earnings.py.

        `hit` is duck-typed (name, ticker, subject, is_estimate, change_pct, held,
        horizon, reported, eps_estimate, eps_actual, price, prev_price,
        price_lookback_days, currency, portfolio_pnl_pct), the same pattern
        `from_verdict` uses for its `v` — this module never imports earnings.py,
        just as it never imports signals.py. Only price and percentages ever
        land on `hit` — never an absolute money value or a share count — so the
        Telegram privacy boundary (see `telegram_text`) is satisfied by
        construction rather than by redaction.

        `horizon` ("today" | "tomorrow") says which the bot actually checked —
        the two scheduled runs cover different calendar days, and the card must
        say which one or an early-warning "tomorrow" hit would read as if it
        already happened.

        The status marker (✅ published / ⏳ pending) comes from `hit.reported`,
        which earnings.py derives from Finnhub's `epsActual` field actually
        being present — not from the calendar date, which only says a report is
        *scheduled*, not that it has happened.
        """
        kind = "earnings"
        emoji, _ = _KIND_TITLES.get(kind, ("•", kind))
        status = "✅" if hit.reported else "⏳"
        # Past tense once the report is actually out — "Reports today" read as
        # still-pending even while the card showed the actual EPS beside it.
        verb = "Reported" if hit.reported else "Reports"
        noun = f"{verb} {hit.horizon}"
        when = hit.horizon + (" (estimated date)" if hit.is_estimate else "")
        move = (f"{hit.change_pct:+.1f}% last close" if hit.change_pct is not None
               else "last-close move unavailable")
        title = f"{emoji} {hit.subject} — {noun} {status}"
        # The status marker also opens the first body line — `body` is what
        # actually reaches Telegram (`_telegram_earnings_text` never reads
        # `title`), so a marker parked only in the title would never appear there.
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
        """Remote text for Telegram — HTML-formatted, under a strict privacy
        boundary: short name, action, percentage, and market price only.
        Position values, cost basis, and share counts are redacted because
        Telegram is a third-party relay and the message text transits their
        server. Market price is public data and safe to include.
        Formatting is presentation, not extra disclosure.
        """
        if self.kind == "earnings":
            return self._telegram_earnings_text()
        who = _short_name(self.name) or self.ticker or "a holding"
        emoji, _ = _KIND_TITLES.get(self.kind, ("•", self.kind))
        up = (self.value or 0) >= 0
        dot = "🟢" if up else "🔴"

        # A three-line card sized for a smart-watch banner: no filler words, each
        # value carried by position or an icon so nothing wraps on a small screen.

        # Line 1: action + name (bold) + ticker (monospace) — the title.
        ticker_part = f" <code>${html.escape(self.ticker)}</code>" if self.ticker else ""
        # Holdings are reported in the account's base currency and carry no
        # `currency` of their own, so they keep the euro sign. A watchlist name
        # can be quoted in its own currency (`normalize_watchlist` preserves it),
        # and labelling a USD price "€" would be wrong — show the code instead of
        # guessing a symbol.
        price_part = ""
        if self.price is not None:
            code = (self.currency or "EUR").upper()
            money = (f"€{self.price:,.2f}" if code == "EUR"
                     else f"{html.escape(code)} {self.price:,.2f}")
            price_part = f" · {money}"
        lines = [f"{emoji} <b>{html.escape(self.action)} {html.escape(who)}</b>{ticker_part}{price_part}"]

        # Line 2: trajectory, current ← previous. Current (bold) leads so the eye
        # lands on it first; the ← points back at where it came from, standing in
        # for "was". First-ever alert (no prior point) collapses to current alone.
        if self.value is not None:
            now = f"{self.value:+.1f}%"
            if self.prev is not None:
                lines.append(f"{dot} <b>{now}</b> ← {self.prev:+.1f}%")
            else:
                lines.append(f"{dot} <b>{now}</b>")

        # Line 3: momentum + the line it crossed. "↑7.5" is the move since the last
        # alert (omitted on the first); 🎯 is the sell target / buy dip line, icon
        # in place of the word. Emitted only when it carries something.
        third = []
        if self.prev is not None and self.value is not None and self.value != self.prev:
            d = self.value - self.prev
            third.append(f"{'↑' if d > 0 else '↓'}{abs(d):.1f}")
        if self.threshold is not None:
            third.append(f"🎯 {self.threshold:+.0f}%")
        if third:
            lines.append("  ".join(third))

        return "\n".join(lines)

    def _telegram_earnings_text(self) -> str:
        """Earnings card: name + ticker header, then the same figures
        `from_earnings` put in `self.body` (reporting status, price vs. the
        lookback price, EPS, portfolio PnL%) — rebuilt here from the raw
        fields (not by escaping `self.body`) so every number can be bolded
        for the Telegram card, matching the `<b>` convention already used
        above for SELL/BUY figures. All of it is price and percentage data —
        market price is public and already shown for SELL/BUY alerts on this
        channel (see `telegram_text` above); no absolute money value or share
        count is ever put on an earnings `hit` (see `Alert.from_earnings`),
        so the privacy boundary holds here too."""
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
    # Set by each subclass; also the key under `alerts.<name>` and in CHANNELS.
    # (Plain class attribute, not a dataclass field — a field default would be
    # written onto every instance and shadow the subclass's value.)
    name = ""

    def enabled(self, cfg: Config) -> bool:
        raise NotImplementedError

    def kinds(self, cfg: Config) -> set[str]:
        """Alert kinds this channel delivers.

        Each channel is independently configurable: a `kinds` key under the
        channel's own table (`alerts.<name>.kinds`) wins; absent that, the global
        `alerts.kinds` is the default. So macOS can carry everything while Telegram
        takes SELL only, and either can be re-tuned in config without code."""
        section = cfg.get(f"alerts.{self.name}")
        if isinstance(section, dict) and "kinds" in section:
            return set(section["kinds"])
        return set(cfg.get("alerts.kinds"))

    def dedup_key(self, alert: Alert) -> str:
        """Identity of an alert *as this channel renders it* — so two signals that
        collapse to the same message are only delivered once."""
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
        # Fallback: the old osascript banner. Not clickable, but never crashes.
        import json as _json
        script = f"display notification {_json.dumps(body)} with title {_json.dumps(title)}"
        if sound:
            script += f" sound name {_json.dumps(sound)}"
        subprocess.run(
            ["osascript", "-e", script],
            capture_output=True, timeout=5, check=False,
        )


class TelegramChannel(Channel):
    """Push to a private Telegram bot chat. Free, no rate cap worth worrying about,
    and rich (emoji + HTML formatting) — but still a third-party relay, so it
    carries redacted text: name, action, percentage, and market price only.
    Position values, cost basis, and share counts are never included."""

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
    """Deliver each alert to every enabled channel. Kind filtering is per channel
    (Telegram may take a narrower set than macOS), so it happens inside the loop.
    One channel failing never stops another, nor the monitor cycle."""
    if not alerts:
        return
    for key, factory in CHANNELS.items():
        channel = factory()
        try:
            if not channel.enabled(cfg):
                continue
            # Remote channels stay hermetic offline, like logos.py.
            if offline and key != "macos":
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
