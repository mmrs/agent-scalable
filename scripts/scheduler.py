"""Turn the intraday monitor on and off.

The monitor itself is one stateless cycle (`scripts/monitor.py`). Running it
*repeatedly* is the scheduler's job: on macOS a LaunchAgent fires every
`monitor.interval_minutes`; on Linux a cron job does the same. Both backends
expose the same start / stop / status API so the CLI doesn't need to care.
"""

from __future__ import annotations

import subprocess
import sys
from dataclasses import dataclass
from pathlib import Path

from config import Config

# ── macOS constants ──────────────────────────────────────────────────────────
LABEL = "com.scalable-agent.monitor"
TEMPLATE = "launchd/com.scalable-agent.monitor.plist.template"

# ── Linux cron marker — identifies our entry in the crontab ─────────────────
_CRON_MARKER = "# sc-agent-monitor"

_IS_LINUX = sys.platform == "linux"


@dataclass
class Result:
    ok: bool
    message: str
    detail: str = ""


# ── shared ───────────────────────────────────────────────────────────────────

def interval_minutes(cfg: Config) -> int:
    return max(1, int(float(cfg.get("monitor.interval_minutes"))))


def interval_seconds(cfg: Config) -> int:
    return interval_minutes(cfg) * 60


# ── macOS / launchd backend ──────────────────────────────────────────────────

def _plist_path() -> Path:
    return Path.home() / "Library" / "LaunchAgents" / f"{LABEL}.plist"


def _render(cfg: Config) -> str:
    template = (cfg.project_root / TEMPLATE).read_text(encoding="utf-8")
    return (template
            .replace("__PROJECT_DIR__", str(cfg.project_root))
            .replace("__INTERVAL_SECONDS__", str(interval_seconds(cfg))))


def _launchctl(*args: str) -> subprocess.CompletedProcess:
    return subprocess.run(["launchctl", *args], capture_output=True, text=True)


def _is_loaded_launchd() -> bool:
    return _launchctl("list", LABEL).returncode == 0


def _start_launchd(cfg: Config) -> Result:
    path = _plist_path()
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(_render(cfg), encoding="utf-8")
    if _is_loaded_launchd():
        _launchctl("unload", str(path))
    loaded = _launchctl("load", str(path))
    if loaded.returncode != 0:
        return Result(False, "Could not load the monitor agent.",
                      loaded.stderr.strip() or loaded.stdout.strip())
    mins = interval_minutes(cfg)
    return Result(True, f"Monitor is on — every {mins} min while the market is open.",
                  f"agent: {path}")


def _stop_launchd(cfg: Config) -> Result:
    path = _plist_path()
    if not path.exists() and not _is_loaded_launchd():
        return Result(True, "Monitor was already off.")
    if path.exists():
        _launchctl("unload", str(path))
    else:
        _launchctl("remove", LABEL)
    if _is_loaded_launchd():
        return Result(False, "Tried to stop the monitor but it is still loaded.",
                      "Try: launchctl remove " + LABEL)
    return Result(True, "Monitor is off.")


def _status_launchd(cfg: Config) -> Result:
    loaded = _is_loaded_launchd()
    log = cfg.data_dir / "monitor.log"
    tail = "\n".join(log.read_text(encoding="utf-8", errors="replace").splitlines()[-6:]) if log.exists() else ""
    mins = interval_minutes(cfg)
    if loaded:
        return Result(True, f"Monitor is ON — every {mins} min (while the market is open).", tail)
    return Result(True, "Monitor is OFF.", tail)


# ── Linux / cron backend ─────────────────────────────────────────────────────

def _crontab_read() -> str:
    r = subprocess.run(["crontab", "-l"], capture_output=True, text=True)
    return r.stdout if r.returncode == 0 else ""


def _crontab_write(content: str) -> None:
    subprocess.run(["crontab", "-"], input=content, text=True, check=True)


def _cron_line(cfg: Config) -> str:
    mins = interval_minutes(cfg)
    schedule = "* * * * *" if mins <= 1 else f"*/{mins} * * * *"
    python = sys.executable
    project = cfg.project_root
    cmd = f"cd {project} && {python} sc-agent monitor >> data/monitor.log 2>&1"
    return f"{schedule} /bin/bash -l -c '{cmd}' {_CRON_MARKER}"


def _is_loaded_cron() -> bool:
    return _CRON_MARKER in _crontab_read()


def _ensure_cron_running() -> str:
    """Try to start the cron service; return a warning string if it fails."""
    r = subprocess.run(["sudo", "-n", "service", "cron", "start"],
                       capture_output=True, text=True)
    if r.returncode != 0:
        return "cron service may not be running — start it with: sudo service cron start"
    return ""


def _start_cron(cfg: Config) -> Result:
    tab = _crontab_read()
    lines = [l for l in tab.splitlines() if _CRON_MARKER not in l]
    lines.append(_cron_line(cfg))
    _crontab_write("\n".join(lines) + "\n")
    warn = _ensure_cron_running()
    mins = interval_minutes(cfg)
    return Result(True, f"Monitor is on — every {mins} min while the market is open.",
                  warn or f"log: {cfg.data_dir / 'monitor.log'}")


def _stop_cron(cfg: Config) -> Result:
    tab = _crontab_read()
    if _CRON_MARKER not in tab:
        return Result(True, "Monitor was already off.")
    lines = [l for l in tab.splitlines() if _CRON_MARKER not in l]
    _crontab_write("\n".join(lines) + "\n")
    return Result(True, "Monitor is off.")


def _status_cron(cfg: Config) -> Result:
    loaded = _is_loaded_cron()
    log = cfg.data_dir / "monitor.log"
    tail = "\n".join(log.read_text(encoding="utf-8", errors="replace").splitlines()[-6:]) if log.exists() else ""
    mins = interval_minutes(cfg)
    if loaded:
        return Result(True, f"Monitor is ON — every {mins} min (while the market is open).", tail)
    return Result(True, "Monitor is OFF.", tail)


# ── public API ───────────────────────────────────────────────────────────────

def is_loaded() -> bool:
    return _is_loaded_cron() if _IS_LINUX else _is_loaded_launchd()


def start(cfg: Config) -> Result:
    return _start_cron(cfg) if _IS_LINUX else _start_launchd(cfg)


def stop(cfg: Config) -> Result:
    return _stop_cron(cfg) if _IS_LINUX else _stop_launchd(cfg)


def status(cfg: Config) -> Result:
    return _status_cron(cfg) if _IS_LINUX else _status_launchd(cfg)


# kept for compatibility — the plist render is macOS-only
def render(cfg: Config) -> str:
    return _render(cfg)


def plist_path() -> Path:
    return _plist_path()
