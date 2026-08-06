"""One-at-a-time protection for cron-triggered runs.

Overlapping monitor cycles both load and save alert_state.json, so the later
save drops what the earlier recorded and a suppressed alert fires again. A run
takes a lock; one that can't exits quietly (the next tick is a minute away).

The lock is a pidfile. A lock from a dead process is detected and taken over, so
a crash can't wedge the bot permanently.
"""

from __future__ import annotations

import os
from contextlib import contextmanager
from pathlib import Path


def _running(pid: int) -> bool:
    """True if `pid` is a live process. Ownership by another user still counts."""
    if pid <= 0:
        return False
    try:
        os.kill(pid, 0)
    except ProcessLookupError:
        return False
    except PermissionError:
        return True
    except OSError:
        return False
    return True


def holder(path: Path) -> int | None:
    """The pid currently holding `path`, or None if free or stale."""
    try:
        pid = int(path.read_text(encoding="utf-8").strip())
    except (OSError, ValueError):
        return None
    return pid if _running(pid) else None


@contextmanager
def exclusive(path: Path):
    """Yield True if this process took the lock, False otherwise.

    Only releases a lock it actually took, so a concurrent run can't delete
    the holder's.
    """
    path.parent.mkdir(parents=True, exist_ok=True)
    owner = holder(path)
    if owner is not None and owner != os.getpid():
        yield False
        return
    if owner is None and path.exists():
        path.unlink(missing_ok=True)          # stale: its process is gone
    try:
        # O_EXCL so two runs racing here cannot both believe they won.
        fd = os.open(path, os.O_CREAT | os.O_EXCL | os.O_WRONLY)
    except FileExistsError:
        yield False
        return
    try:
        os.write(fd, str(os.getpid()).encode("ascii"))
        os.close(fd)
        yield True
    finally:
        if holder(path) in (None, os.getpid()):
            path.unlink(missing_ok=True)
