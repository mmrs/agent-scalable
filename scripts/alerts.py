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
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass, field
from pathlib import Path
from typing import Sequence

from config import Config

# Kind → emoji + human noun for the title line.
_KIND_TITLES = {
    "sell": ("💰", "Holding in profit"),
    "buy": ("🩸", "Holding in the dip"),
    "issue": ("⚠️", "Needs attention"),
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
    held: bool = True
    link: Path | None = None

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
            held=True, link=link,
        )

    def local_text(self) -> tuple[str, str]:
        """Full on-device text: (title, body). Nothing withheld — it never leaves the Mac."""
        return self.title, self.body

    def telegram_text(self) -> str:
        """Remote text for Telegram — HTML-formatted, under a strict privacy
        boundary: short name, action and percentage only. A Telegram bot chat is
        not end-to-end encrypted (it transits Telegram's servers), so euro amounts
        and share counts are redacted here. Formatting is presentation, not extra
        disclosure.
        """
        who = _short_name(self.name) or self.ticker or "a holding"
        reading = f"{self.value:+.0f}%" if self.value is not None else ""
        emoji, _ = _KIND_TITLES.get(self.kind, ("•", self.kind))
        up = (self.value or 0) >= 0
        dot = "🟢" if up else "🔴"

        # Line 1: action + name + ticker inline (saves a line vs separate ticker row)
        ticker_part = f"  <code>${html.escape(self.ticker)}</code>" if self.ticker else ""
        lines = [f"{emoji} <b>{html.escape(self.action)}</b>  ·  <b>{html.escape(who)}</b>{ticker_part}"]

        # Line 2: current reading + threshold that fired
        if reading:
            threshold_part = ""
            if self.threshold is not None:
                label = "target" if self.kind == "sell" else "dip line"
                threshold_part = f"  ·  {label} {self.threshold:+.0f}%"
            lines.append(f"{dot} <b>{reading}</b>{threshold_part}")

        # Line 3: move since last alert — omitted on the first-ever alert
        if self.prev is not None and self.value is not None and self.value != self.prev:
            d = self.value - self.prev
            mv_arrow = "↑" if d > 0 else "↓"
            lines.append(f"<i>{mv_arrow} {abs(d):.1f} pts  ·  was {self.prev:+.0f}%</i>")

        return "\n".join(lines)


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
    carries redacted text: name + action + percent only, never money or shares."""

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
        text = alert.telegram_text()
        data = urllib.parse.urlencode({
            "chat_id": chat, "text": text, "parse_mode": "HTML",
            "disable_web_page_preview": "true",
        }).encode("utf-8")
        url = f"https://api.telegram.org/bot{token}/sendMessage"
        timeout = float(cfg.get("alerts.telegram.timeout_seconds"))
        try:
            req = urllib.request.Request(url, data=data)
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                body = resp.read().decode("utf-8", "replace")
        except urllib.error.HTTPError as exc:
            # Telegram puts the real cause in the JSON body (e.g. chat not found,
            # bot blocked, bad token) even on a 4xx — read it, don't just show code.
            try:
                detail = _tg_reason(exc.read().decode("utf-8", "replace"))
            except Exception:  # noqa: BLE001
                detail = ""
            print(f"alerts: telegram delivery failed — HTTP {exc.code}.{detail}")
            return
        except Exception as exc:  # noqa: BLE001 — best-effort; never break the cycle
            print(f"alerts: telegram delivery failed — {exc}")
            return
        if not _tg_ok(body):
            print(f"alerts: telegram not delivered.{_tg_reason(body)}")


def _tg_ok(body: str) -> bool:
    """Telegram replies with JSON {"ok":true,...} on success."""
    return '"ok":true' in (body or "").replace(" ", "").lower()


def _tg_reason(body: str) -> str:
    text = " ".join((body or "").split())
    return f" Telegram: {text[:180]}" if text else " (empty response)"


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
