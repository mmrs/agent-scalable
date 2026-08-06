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
        """Read the remembered readings, surviving a file that isn't readable.

        A truncated or malformed state file used to raise here — and since the
        monitor reloads it every cycle, one interrupted write meant a crash a
        minute, forever, until someone deleted the file by hand. Instead the bad
        file is set aside (kept, for diagnosis) and this run starts empty. The
        run is then treated as a *first* run, so the day-one suppression applies
        and the portfolio's whole standing truth doesn't arrive as one wall of
        alerts.
        """
        if not self.path.exists():
            return
        try:
            body = json.loads(self.path.read_text(encoding="utf-8"))
            self._fired = {k: Firing.from_dict(v) for k, v in body.get("fired", {}).items()}
            self._milestones = {k: float(v) for k, v in body.get("milestones", {}).items()}
        except (ValueError, KeyError, TypeError, OSError) as exc:
            spoiled = self.path.with_suffix(".corrupt.json")
            try:
                self.path.replace(spoiled)
            except OSError:
                pass
            print(f"[state] {self.path.name} was unreadable ({exc}); "
                  f"kept a copy at {spoiled.name} and starting fresh.", flush=True)
            self._fired, self._milestones = {}, {}
            self.is_new = True

    def save(self) -> None:
        """Write atomically: a kill mid-write must not leave a half file.

        `write_text` truncates first, so an interrupted save is exactly the
        corruption `_load` now has to recover from. Writing a sibling temp file
        and renaming it makes the swap atomic on POSIX and Windows alike.
        """
        self.path.parent.mkdir(parents=True, exist_ok=True)
        body = {
            "fired": {k: v.to_dict() for k, v in self._fired.items()},
            "milestones": self._milestones,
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
