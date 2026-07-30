"""Ending a session — the one write the agent is allowed to help with.

Login and logout are deliberately asymmetric:

  **Login** grants a real brokerage session to this machine. The agent never
  initiates it, never as a retry, never as a setup step. `sc_client` refuses it.

  **Logout** revokes access. It only ever reduces what the agent can reach, and
  being unable to stop something is its own hazard — so it stays one command
  away, on the user's explicit instruction.

The asymmetry is the point: this module is reachable *only* from the `logout`
subcommand a human typed. Nothing in the monitor, the report or the signal
engine imports it, so no automated path can end a session as a side effect.
"""

from __future__ import annotations

import shutil
import subprocess
import sys
from dataclasses import dataclass
from pathlib import Path

from config import Config, load as load_config

PURGEABLE = ("snapshots", "series")
PURGEABLE_FILES = ("transactions.json", "lots.json", "state.json", "cycle.json",
                   "narrative.json")


@dataclass
class LogoutResult:
    logged_out: bool
    message: str
    purged: list[str]


def is_permitted(cfg: Config) -> bool:
    return bool(cfg.get("safety.allow_manual_logout"))


def purge_local(cfg: Config) -> list[str]:
    """Delete the local mirror: snapshots, cached series, lots, cooldown state.

    Deliberately leaves `output/` alone — past briefs and alerts are the user's
    records, not session data.
    """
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
        # `sc logout` exits 0 whether or not there was anything to end. Saying
        # "session ended" when there was no session is a quiet lie about state.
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
