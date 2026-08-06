"""Ending a session — the one write the agent is allowed to help with.

Login/logout are deliberately asymmetric: login grants access and `sc_client`
refuses it outright; logout only ever reduces access, so it stays available,
one command away, on explicit user instruction. This module is reachable only
from the `logout` subcommand — nothing else imports it, so no automated path
can end a session as a side effect.
"""

from __future__ import annotations

import shutil
import subprocess
import sys
from dataclasses import dataclass

from core.config import Config, load as load_config

PURGEABLE = ("snapshots", "logos")
PURGEABLE_FILES = ("alert_state.json", "cycle.json")


@dataclass
class LogoutResult:
    logged_out: bool
    message: str
    purged: list[str]


def is_permitted(cfg: Config) -> bool:
    return bool(cfg.get("safety.allow_manual_logout"))


def purge_local(cfg: Config) -> list[str]:
    """Delete the local mirror: snapshots, cached logos, cooldown state.
    Leaves `output/` alone — past briefs are the user's records, not session data."""
    removed: list[str] = []
    data = cfg.data_dir
    for name in PURGEABLE:
        target = data / name
        if target.exists():
            shutil.rmtree(target)
            removed.append(f"data/{name}/")
    for name in PURGEABLE_FILES:
        target = data / name
        if target.exists():
            target.unlink()
            removed.append(f"data/{name}")
    return removed


def logout(cfg: Config | None = None, *, purge: bool = False,
           dry_run: bool = False) -> LogoutResult:
    """Run `sc logout`. Only ever called from the explicit CLI subcommand."""
    cfg = cfg or load_config()

    if not is_permitted(cfg):
        return LogoutResult(False, "safety.allow_manual_logout is false in agent.toml.", [])

    binary = cfg.get("cli.binary")
    if dry_run:
        return LogoutResult(False, f"would run: {binary} logout", [])

    try:
        proc = subprocess.run(
            [binary, "logout"], capture_output=True, text=True,
            timeout=float(cfg.get("cli.timeout_seconds")), check=False,
        )
    except FileNotFoundError:
        return LogoutResult(
            False,
            f"`{binary}` is not on PATH — there is no session on this machine to end.",
            purge_local(cfg) if purge else [],
        )
    except subprocess.TimeoutExpired:
        return LogoutResult(False, f"`{binary} logout` timed out.", [])

    purged = purge_local(cfg) if purge else []
    output = f"{proc.stdout or ''} {proc.stderr or ''}".strip()
    had_none = any(phrase in output.lower() for phrase in
                   ("no active session", "not logged in", "no session"))

    if proc.returncode == 0:
        # `sc logout` exits 0 either way — don't claim a session ended if none existed.
        return LogoutResult(
            True,
            "No active session — nothing to end." if had_none else "Scalable session ended.",
            purged,
        )

    if had_none:
        return LogoutResult(True, "No active session — nothing to end.", purged)
    return LogoutResult(False,
                        f"`{binary} logout` exited {proc.returncode}: {output[:300]}",
                        purged)


def confirm(prompt: str) -> bool:
    if not sys.stdin.isatty():
        return False
    try:
        return input(f"{prompt} [y/N] ").strip().lower() in {"y", "yes"}
    except (EOFError, KeyboardInterrupt):
        return False
