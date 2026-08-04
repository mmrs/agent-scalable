"""Turn the inbound Telegram bot on and off as a background service.

Unlike the monitor (a periodic cycle that cron can drive), the bot is a
*long-running* poller, so on macOS it runs under launchd with KeepAlive —
launchd relaunches it if it exits. There is no cron equivalent (cron schedules,
it does not supervise); on Linux run `./sc-agent bot` under systemd or a process
manager of your choice.

The API mirrors scheduler.py (start / stop / status → Result) so the CLI treats
the two services the same way.
"""

from __future__ import annotations

import subprocess
import sys
from pathlib import Path

from config import Config
from scheduler import Result

LABEL = "com.scalable-agent.bot"
TEMPLATE = "launchd/com.scalable-agent.bot.plist.template"

_IS_LINUX = sys.platform == "linux"
_LINUX_HINT = "On Linux run `./sc-agent bot` under systemd or nohup — the bot is long-running, not a cron job."


def _plist_path() -> Path:
    return Path.home() / "Library" / "LaunchAgents" / f"{LABEL}.plist"


def _render(cfg: Config) -> str:
    template = (cfg.project_root / TEMPLATE).read_text(encoding="utf-8")
    return template.replace("__PROJECT_DIR__", str(cfg.project_root))


def _launchctl(*args: str) -> subprocess.CompletedProcess:
    return subprocess.run(["launchctl", *args], capture_output=True, text=True)


def _is_loaded() -> bool:
    return _launchctl("list", LABEL).returncode == 0


def _log_tail(cfg: Config) -> str:
    log = cfg.data_dir / "bot.log"
    if not log.exists():
        return ""
    return "\n".join(log.read_text(encoding="utf-8", errors="replace").splitlines()[-6:])


def start(cfg: Config) -> Result:
    if _IS_LINUX:
        return Result(False, "The bot service is macOS-only.", _LINUX_HINT)
    path = _plist_path()
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(_render(cfg), encoding="utf-8")
    if _is_loaded():
        _launchctl("unload", str(path))
    loaded = _launchctl("load", str(path))
    if loaded.returncode != 0:
        return Result(False, "Could not load the bot agent.",
                      loaded.stderr.strip() or loaded.stdout.strip())
    return Result(True, "Bot is on — listening for your messages.", f"agent: {path}")


def stop(cfg: Config) -> Result:
    if _IS_LINUX:
        return Result(False, "The bot service is macOS-only.", _LINUX_HINT)
    path = _plist_path()
    if not path.exists() and not _is_loaded():
        return Result(True, "Bot was already off.")
    if path.exists():
        _launchctl("unload", str(path))
    else:
        _launchctl("remove", LABEL)
    if _is_loaded():
        return Result(False, "Tried to stop the bot but it is still loaded.",
                      "Try: launchctl remove " + LABEL)
    return Result(True, "Bot is off.")


def status(cfg: Config) -> Result:
    if _IS_LINUX:
        return Result(True, "The bot service is macOS-only.", _log_tail(cfg) or _LINUX_HINT)
    if _is_loaded():
        return Result(True, "Bot is ON — listening for your messages.", _log_tail(cfg))
    return Result(True, "Bot is OFF.", _log_tail(cfg))
