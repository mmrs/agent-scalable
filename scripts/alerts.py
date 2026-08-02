"""The channel seam — one alert, many ways to deliver it.

An *alert* is a structured payload (`Alert`); *delivery* is a *channel*. The
monitor builds alerts from fired signals and hands them to `dispatch`, which asks
every registered channel whether it is enabled and, if so, delivers to it. macOS
and WhatsApp each carry their own on/off switch, so either, both, or neither can
be live at once. A new provider is one `Channel` subclass, one `CHANNELS` entry
and one config table — `monitor.py` never changes.

Two rendering methods enforce a privacy boundary: `local_text()` is the full
picture (amounts, names) for the on-device banner; `whatsapp_text()` carries the
short company name, action and percentage only — never a euro amount or a share
count, because CallMeBot is a third-party relay and the message text transits
their server. The money/quantity redaction lives in the formatter, not in config.
"""

from __future__ import annotations

import shutil
import subprocess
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

# Corporate suffixes dropped so a WhatsApp line reads "SELL Canadian Solar", not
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
    held: bool = True
    link: Path | None = None

    @classmethod
    def from_verdict(cls, v, cfg: Config, link: Path | None = None) -> "Alert":
        kind = v.action.lower()
        emoji, noun = _KIND_TITLES.get(kind, ("•", kind))
        reading = f"{v.pnl_pct:+.1f}%" if v.pnl_pct is not None else ""
        threshold = v.sell_pct if v.action == "SELL" else v.buy_pct
        title = f"{emoji} {v.action} · {v.subject}"
        body = f"{noun} — {reading}. {v.headline}".strip()
        return cls(
            kind=kind, action=v.action, subject=v.subject, name=v.name,
            ticker=v.ticker, title=title, body=body, detail=v.headline,
            value=v.pnl_pct, threshold=threshold, held=True, link=link,
        )

    def local_text(self) -> tuple[str, str]:
        """Full on-device text: (title, body). Nothing withheld — it never leaves the Mac."""
        return self.title, self.body

    def whatsapp_text(self) -> str:
        """Remote text: short company name, action and percentage only.

        The instrument's identity (name) and its percentage are sent; a euro
        amount or a share count never is, because CallMeBot relays the message
        through a third party. That money/quantity redaction is deliberate and not
        configurable.
        """
        who = _short_name(self.name) or self.ticker or "a holding"
        reading = f"{self.value:+.0f}%" if self.value is not None else ""
        return f"{self.action} {who} {reading}".strip()


@dataclass
class Channel:
    name: str = ""

    def enabled(self, cfg: Config) -> bool:
        raise NotImplementedError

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
        prefer = bool(cfg.get("alerts.macos.prefer_terminal_notifier"))
        tn = shutil.which("terminal-notifier") if prefer else None
        if tn:
            args = [tn, "-title", title, "-message", body,
                    "-group", f"sc-agent.{alert.kind}",
                    "-sender", str(cfg.get("alerts.macos.sender"))]
            if alert.link is not None and cfg.get("alerts.macos.open_target") != "none":
                args += ["-open", Path(alert.link).resolve().as_uri()]
            subprocess.run(args, capture_output=True, timeout=8, check=False)
            return
        # Fallback: the old osascript banner. Not clickable, but never crashes.
        import json as _json
        subprocess.run(
            ["osascript", "-e",
             f"display notification {_json.dumps(body)} with title {_json.dumps(title)}"],
            capture_output=True, timeout=5, check=False,
        )


class WhatsAppChannel(Channel):
    name = "whatsapp"

    def enabled(self, cfg: Config) -> bool:
        return bool(cfg.get("alerts.whatsapp.enabled"))

    def dedup_key(self, alert: Alert) -> str:
        return alert.whatsapp_text()

    def deliver(self, alert: Alert, cfg: Config) -> None:
        phone = cfg.secret("CALLMEBOT_WHATSAPP_NO").strip()
        apikey = cfg.secret("CALLMEBOT_API_KEY").strip()
        if not phone or not apikey:
            print("alerts: whatsapp enabled but CALLMEBOT_WHATSAPP_NO / "
                  "CALLMEBOT_API_KEY missing from config/secrets.toml — skipping.")
            return
        text = alert.whatsapp_text()
        query = urllib.parse.urlencode({"phone": phone, "text": text, "apikey": apikey})
        url = f"https://api.callmebot.com/whatsapp.php?{query}"
        timeout = float(cfg.get("alerts.whatsapp.timeout_seconds"))
        try:
            with urllib.request.urlopen(url, timeout=timeout):
                pass
        except Exception as exc:  # noqa: BLE001 — best-effort; never break the cycle
            print(f"alerts: whatsapp delivery failed — {exc}")


CHANNELS: dict[str, type[Channel]] = {
    "macos": MacChannel,
    "whatsapp": WhatsAppChannel,
}


def dispatch(alerts: Sequence[Alert], cfg: Config, *, offline: bool = False) -> None:
    """Deliver each alert to every enabled channel. One channel failing never
    stops another, nor the monitor cycle."""
    if not alerts:
        return
    kinds = set(cfg.get("alerts.kinds"))
    payloads = [a for a in alerts if a.kind in kinds]
    if not payloads:
        return
    for key, factory in CHANNELS.items():
        channel = factory()
        try:
            if not channel.enabled(cfg):
                continue
            # Remote channels stay hermetic offline, like logos.py.
            if offline and key != "macos":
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
