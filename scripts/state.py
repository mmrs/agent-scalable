"""Cooldown ledger — why a stop-loss doesn't shout at you every 30 minutes.

A rule that keeps firing on the same unchanged fact is noise, and noise gets
muted, which is how a real signal ends up ignored. So each (instrument, lot,
rule) remembers when it last fired and at what reading. It re-fires only when
the cooldown has elapsed, or when the reading has moved materially further in
the direction that triggered it — a lot at +21% stays quiet, one running to
+35% speaks up again.
"""

from __future__ import annotations

import json
from dataclasses import dataclass
from datetime import datetime, timedelta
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

    # ── cooldown ─────────────────────────────────────────────────────────────

    def last(self, key: str) -> Firing | None:
        return self._fired.get(key)

    def should_emit(
        self,
        key: str,
        value: float,
        *,
        cooldown_hours: float,
        escalate_pct: float | None,
        refire_up_pct: float | None = None,
        refire_down_pct: float | None = None,
        direction: str = "above",
        now: datetime | None = None,
    ) -> tuple[bool, str]:
        """May this signal be emitted? Returns (decision, reason).

        The re-alert floor (`refire_up_pct` / `refire_down_pct`) is a movement gate
        that must be cleared for *any* re-fire, cooldown-elapsed included. Without
        it a flat, unchanged reading (+10% today, +10% tomorrow) would re-fire every
        time the cooldown lapses. `moved` is measured in the *trigger direction*, so
        for a loss rule ("below") a reading falling further past its threshold counts
        as moving "up" past it.
        """
        now = now or datetime.now()
        previous = self._fired.get(key)
        if previous is None:
            return True, "first time"

        if refire_up_pct is not None or refire_down_pct is not None:
            delta = value - previous.value
            moved = delta if direction == "above" else -delta
            further = refire_up_pct is not None and moved >= refire_up_pct
            back = refire_down_pct is not None and moved <= -refire_down_pct
            if not (further or back):
                return False, (
                    f"unchanged since last alert ({previous.value:+.2f}%, "
                    f"moved {moved:+.2f} < +{refire_up_pct or 0:g}/-{refire_down_pct or 0:g})"
                )

        elapsed = now - previous.when
        if elapsed >= timedelta(hours=cooldown_hours):
            return True, f"cooldown elapsed ({elapsed.total_seconds() / 3600:.1f}h)"

        if escalate_pct is not None and abs(value - previous.value) >= escalate_pct:
            return True, (
                f"escalated {previous.value:+.2f} → {value:+.2f} "
                f"(≥ {escalate_pct:g} pts)"
            )

        remaining = timedelta(hours=cooldown_hours) - elapsed
        return False, f"cooling down, {remaining.total_seconds() / 3600:.1f}h left"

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
