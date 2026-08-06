"""Alert memory — why a holding doesn't shout at you every 5 minutes.

Each alerting subject remembers the reading it last alerted at; the re-alert
decision (`signals.apply_cooldowns`) speaks up again only once that reading has
moved far enough, no clock involved. This module just stores and returns it.
"""

from __future__ import annotations

import json
import os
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


@dataclass
class Extreme:
    """Highest/lowest price seen for one instrument since tracking began. Not
    `Firing` — a high/low only ratchets outward, never gets overwritten
    smaller, so it needs two values plus two timestamps."""

    high: float          # highest price seen
    when_high: datetime  # when THIS PROJECT recorded it — not the true all-time moment
    low: float           # lowest price seen
    when_low: datetime   # same caveat as when_high

    def to_dict(self) -> dict:
        return {"high": self.high, "when_high": self.when_high.isoformat(),
                "low": self.low, "when_low": self.when_low.isoformat()}

    @classmethod
    def from_dict(cls, body: dict) -> Extreme:
        return cls(high=float(body["high"]), when_high=datetime.fromisoformat(body["when_high"]),
                   low=float(body["low"]), when_low=datetime.fromisoformat(body["when_low"]))


class State:
    def __init__(self, path: Path):
        self.path = path
        self._fired: dict[str, Firing] = {}
        self._milestones: dict[str, float] = {}
        self._extremes: dict[str, Extreme] = {}
        # True on the first run — otherwise every standing verdict fires at once.
        self.is_new = not path.exists()
        self._load()

    @staticmethod
    def key(rule: str, isin: str, lot_id: str | None = None) -> str:
        return f"{isin}|{lot_id or '-'}|{rule}"

    def _load(self) -> None:
        """Read the remembered readings, surviving a file that isn't readable.
        A bad file is set aside (for diagnosis) and treated as a first run,
        rather than crashing every cycle until someone deletes it by hand."""
        if not self.path.exists():
            return
        try:
            body = json.loads(self.path.read_text(encoding="utf-8"))
            self._fired = {k: Firing.from_dict(v) for k, v in body.get("fired", {}).items()}
            self._milestones = {k: float(v) for k, v in body.get("milestones", {}).items()}
            self._extremes = {k: Extreme.from_dict(v) for k, v in body.get("extremes", {}).items()}
        except (ValueError, KeyError, TypeError, OSError) as exc:
            spoiled = self.path.with_suffix(".corrupt.json")
            try:
                self.path.replace(spoiled)
            except OSError:
                pass
            print(f"[state] {self.path.name} was unreadable ({exc}); "
                  f"kept a copy at {spoiled.name} and starting fresh.", flush=True)
            self._fired, self._milestones, self._extremes = {}, {}, {}
            self.is_new = True

    def save(self) -> None:
        """Write atomically via a sibling temp file + rename, so a kill
        mid-write can't leave the half file `_load` has to recover from."""
        self.path.parent.mkdir(parents=True, exist_ok=True)
        body = {
            "fired": {k: v.to_dict() for k, v in self._fired.items()},
            "milestones": self._milestones,
            "extremes": {k: v.to_dict() for k, v in self._extremes.items()},
            "saved_at": datetime.now().isoformat(timespec="seconds"),
        }
        temp = self.path.with_suffix(f".{os.getpid()}.tmp")
        try:
            temp.write_text(json.dumps(body, indent=2), encoding="utf-8")
            temp.replace(self.path)
        finally:
            temp.unlink(missing_ok=True)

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

    def keys(self) -> list[str]:
        """Every remembered key, so a caller can prune entries whose subject is
        gone (a watchlist name you removed, a lot you closed)."""
        return list(self._fired)

    def drop(self, key: str) -> bool:
        """Forget exactly one key. Returns whether there was anything to forget."""
        return self._fired.pop(key, None) is not None

    def forget(self, prefix: str) -> int:
        """Drop entries for closed lots so state doesn't grow forever."""
        stale = [k for k in self._fired if k.startswith(prefix)]
        for k in stale:
            del self._fired[k]
        return len(stale)

    # ── extremes (high/low since tracking began) ────────────────────────────
    # Keyed by plain ISIN, not `isin|RULE`: one record per instrument regardless
    # of held/watched, unlike `_fired` which needs SELL/BUY/WATCH kept distinct.

    def extreme(self, isin: str) -> Extreme | None:
        return self._extremes.get(isin)

    def set_extreme(self, isin: str, value: Extreme) -> None:
        self._extremes[isin] = value

    def extreme_keys(self) -> list[str]:
        return list(self._extremes)

    def drop_extreme(self, isin: str) -> bool:
        return self._extremes.pop(isin, None) is not None
