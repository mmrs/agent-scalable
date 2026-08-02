"""Turn the intraday monitor on and off.

The monitor itself is one stateless cycle (`scripts/monitor.py`). Running it
*repeatedly* is launchd's job on macOS: a LaunchAgent fires `./sc-agent monitor`
every `monitor.interval_minutes`. This module renders that agent from the
committed template — filling in the project path and the interval from config, so
the cadence has a single source of truth — then loads or unloads it.

It only ever touches the user's own LaunchAgent for this project. It never runs a
trading or login command; it schedules the same read-only monitor the user could
run by hand.
"""

from __future__ import annotations

import subprocess
from dataclasses import dataclass
from pathlib import Path

from config import Config

LABEL = "com.scalable-agent.monitor"
TEMPLATE = "launchd/com.scalable-agent.monitor.plist.template"


def plist_path() -> Path:
    return Path.home() / "Library" / "LaunchAgents" / f"{LABEL}.plist"


def interval_seconds(cfg: Config) -> int:
    return max(60, int(float(cfg.get("monitor.interval_minutes")) * 60))


def render(cfg: Config) -> str:
    template = (cfg.project_root / TEMPLATE).read_text(encoding="utf-8")
    return (template
            .replace("__PROJECT_DIR__", str(cfg.project_root))
            .replace("__INTERVAL_SECONDS__", str(interval_seconds(cfg))))


@dataclass
class Result:
    ok: bool
    message: str
    detail: str = ""


def _launchctl(*args: str) -> subprocess.CompletedProcess:
    return subprocess.run(["launchctl", *args], capture_output=True, text=True)


def is_loaded() -> bool:
    return _launchctl("list", LABEL).returncode == 0


def start(cfg: Config) -> Result:
    """Write the agent and load it. Idempotent — reloads if already present."""
    path = plist_path()
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(render(cfg), encoding="utf-8")

    if is_loaded():
        _launchctl("unload", str(path))  # so the new interval takes effect
    loaded = _launchctl("load", str(path))
    if loaded.returncode != 0:
        return Result(False, "Could not load the monitor agent.",
                      loaded.stderr.strip() or loaded.stdout.strip())
    mins = interval_seconds(cfg) // 60
    return Result(True, f"Monitor is on — every {mins} min while the market is open.",
                  f"agent: {path}")


def stop(cfg: Config) -> Result:
    path = plist_path()
    if not path.exists() and not is_loaded():
        return Result(True, "Monitor was already off.")
    if path.exists():
        _launchctl("unload", str(path))
    else:
        _launchctl("remove", LABEL)
    if is_loaded():
        return Result(False, "Tried to stop the monitor but it is still loaded.",
                      "Try: launchctl remove " + LABEL)
    return Result(True, "Monitor is off.")


def status(cfg: Config) -> Result:
    loaded = is_loaded()
    log = cfg.data_dir / "monitor.log"
    tail = ""
    if log.exists():
        lines = log.read_text(encoding="utf-8", errors="replace").splitlines()
        tail = "\n".join(lines[-6:])
    mins = interval_seconds(cfg) // 60
    if loaded:
        return Result(True, f"Monitor is ON — every {mins} min (while the market is open).",
                      tail)
    return Result(True, "Monitor is OFF.", tail)
