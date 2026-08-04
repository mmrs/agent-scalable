"""Alert memory — why a holding doesn't shout at you every 5 minutes.

A verdict that keeps firing on the same unchanged reading is noise, and noise
gets muted, which is how a real alert ends up ignored. So each alerting subject
remembers the reading it last alerted at. The re-alert decision lives in
`signals.apply_cooldowns`: it speaks up again only once the reading has moved a
configured number of points away from that remembered value — no clock involved.
This module just stores and returns that last reading.
"""

from __future__ import annotations

import json
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path


@dataclass
class Firing:
    when: datetime
    value: float

    def to_dict(self) -> dict:
        return {"when": self.when.isoformat(), "value": self.value}

    @classmethod
    def from_dict(cls, body: dict) -> Firing:
        return cls(when=datetime.fromisoformat(body["when"]), value=float(body["value"]))


class State:
    def __init__(self, path: Path):
        self.path = path
        self._fired: dict[str, Firing] = {}
        self._milestones: dict[str, float] = {}
        # True on the very first run, before any history exists. Everything that
        # is already true about the portfolio would otherwise fire at once — a
        # 30-alert wall on day one, which teaches you to ignore alerts.
        self.is_new = not path.exists()
        self._load()

    @staticmethod
    def key(rule: str, isin: str, lot_id: str | None = None) -> str:
        return f"{isin}|{lot_id or '-'}|{rule}"

    def _load(self) -> None:
        if not self.path.exists():
            return
        body = json.loads(self.path.read_text(encoding="utf-8"))
        self._fired = {k: Firing.from_dict(v) for k, v in body.get("fired", {}).items()}
        self._milestones = {k: float(v) for k, v in body.get("milestones", {}).items()}

    def save(self) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        body = {
            "fired": {k: v.to_dict() for k, v in self._fired.items()},
            "milestones": self._milestones,
            "saved_at": datetime.now().isoformat(timespec="seconds"),
        }
        self.path.write_text(json.dumps(body, indent=2), encoding="utf-8")

    # ── last-alerted reading ─────────────────────────────────────────────────

    def last(self, key: str) -> Firing | None:
        return self._fired.get(key)

    def record(self, key: str, value: float, now: datetime | None = None) -> None:
        self._fired[key] = Firing(when=now or datetime.now(), value=value)

    # ── milestones ───────────────────────────────────────────────────────────

    def highest_milestone(self, key: str) -> float:
        return self._milestones.get(key, 0.0)

    def record_milestone(self, key: str, step: float) -> None:
        if step > self._milestones.get(key, 0.0):
            self._milestones[key] = step

    def forget(self, prefix: str) -> int:
        """Drop entries for closed lots so state doesn't grow forever."""
        stale = [k for k in self._fired if k.startswith(prefix)]
        for k in stale:
            del self._fired[k]
        return len(stale)
