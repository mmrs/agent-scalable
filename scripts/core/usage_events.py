"""Append-only event log for every outbound call, and a per-day rollup over it.

Three kinds, each at its one chokepoint: ``cli`` (ScClient.run), ``api``
(ClaudeBackend.answer), ``http`` (Telegram, logo CDN). Recording only happens
inside a real sc-agent invocation — the CLI stamps the running subcommand as
the *feature* (`set_feature`), and unit tests never set one, so they never write.

Writing is best-effort and never raises: telemetry must not break a real call.
"""

from __future__ import annotations

import json
import os
from datetime import datetime, timedelta
from pathlib import Path
from typing import Any

from core import config as config_mod

KINDS = ("cli", "api", "http")

_feature: str | None = None


def set_feature(name: str | None) -> None:
    """Name the sc-agent subcommand now running; every event is tagged with it."""
    global _feature
    _feature = name or None


def current_feature() -> str | None:
    return _feature


def _now_iso() -> str:
    return datetime.now().isoformat(timespec="seconds")


def _events_path(cfg: config_mod.Config) -> Path:
    return cfg.data_dir / "usage_events.log"


def _stats_path(cfg: config_mod.Config) -> Path:
    return cfg.data_dir / "usage_stats.json"


def _enabled(cfg: config_mod.Config) -> bool:
    try:
        return bool(cfg.get("usage.track"))
    except config_mod.ConfigError:
        return False


def record(kind: str, name: str, *, feature: str | None = None, **fields: Any) -> None:
    """Append one call event. No-op unless a feature is set and tracking is on."""
    feat = feature or _feature
    if feat is None:
        return
    try:
        cfg = config_mod.load()   # cached at module level: one parse per process
        if not _enabled(cfg):
            return
        entry: dict[str, Any] = {
            "at": _now_iso(), "feature": feat, "kind": kind, "name": name,
        }
        for key, value in fields.items():
            if value is not None:
                entry[key] = value
        path = _events_path(cfg)
        path.parent.mkdir(parents=True, exist_ok=True)
        with path.open("a", encoding="utf-8") as fh:
            fh.write(json.dumps(entry, ensure_ascii=False) + "\n")
    except Exception:  # noqa: BLE001 — telemetry must never break a real call
        pass


# ── rollup ───────────────────────────────────────────────────────────────────

def _zero() -> dict[str, Any]:
    bucket = {kind: 0 for kind in KINDS}
    bucket.update(tokens_in=0, tokens_out=0, cost_usd=0.0)
    return bucket


def _add(bucket: dict[str, Any], event: dict[str, Any]) -> None:
    kind = event.get("kind")
    if kind in bucket:
        bucket[kind] += 1
    bucket["tokens_in"] += int(event.get("tokens_in") or 0)
    bucket["tokens_out"] += int(event.get("tokens_out") or 0)
    bucket["cost_usd"] = round(bucket["cost_usd"] + float(event.get("cost_usd") or 0.0), 6)


def rollup(cfg: config_mod.Config) -> dict[str, Any]:
    """Group the event log by day → totals + per-feature breakdown. Streamed
    line by line — the file gains ~5,000 lines/day at a 1-minute interval."""
    path = _events_path(cfg)
    days: dict[str, Any] = {}
    if path.exists():
        with path.open(encoding="utf-8") as fh:
            for line in fh:
                if not line.strip():
                    continue
                try:
                    event = json.loads(line)
                except (ValueError, json.JSONDecodeError):
                    continue
                day = (event.get("at") or "")[:10] or "unknown"
                feature = event.get("feature") or "unknown"
                entry = days.setdefault(day, {"totals": _zero(), "by_feature": {}})
                _add(entry["totals"], event)
                _add(entry["by_feature"].setdefault(feature, _zero()), event)
    return {"generated_at": _now_iso(), "days": days}


def prune(cfg: config_mod.Config) -> int:
    """Drop events older than `usage.retention_days`. Returns lines removed."""
    try:
        keep_days = int(cfg.get("usage.retention_days"))
    except config_mod.ConfigError:
        return 0
    path = _events_path(cfg)
    if keep_days <= 0 or not path.exists():
        return 0
    cutoff = (datetime.now() - timedelta(days=keep_days)).date().isoformat()
    kept, dropped = [], 0
    with path.open(encoding="utf-8") as fh:
        for line in fh:
            stamp = ""
            try:
                stamp = (json.loads(line).get("at") or "")[:10]
            except (ValueError, json.JSONDecodeError):
                pass
            if stamp and stamp < cutoff:
                dropped += 1
            else:
                kept.append(line)
    if dropped:
        temp = path.with_suffix(f".{os.getpid()}.tmp")
        temp.write_text("".join(kept), encoding="utf-8")
        temp.replace(path)
    return dropped


def write_stats(cfg: config_mod.Config, report: dict[str, Any]) -> Path:
    path = _stats_path(cfg)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n",
                    encoding="utf-8")
    return path
