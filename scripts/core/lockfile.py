"""One-at-a-time protection for cron-triggered runs.

Cron does not care whether the previous run finished. The monitor fires every
minute, and a degraded cycle can take far longer than that — four broker reads,
each with `cli.timeout_seconds` and two retries behind it. Two monitors then
overlap, and because each loads `alert_state.json` at start and writes it at
end, the later save silently discards the earlier one's record of what it just
alerted about. The alert that state existed to suppress fires again.

So a run takes a lock, and a run that cannot take it exits quietly rather than
queueing: the next tick is a minute away, and a skipped cycle is invisible where
a duplicated alert is not.

The lock is a file holding a pid. A lock left behind by a killed process is
detected (its pid no longer exists) and taken over, so a crash can never wedge
the bot permanently — the failure mode a naive lock file usually introduces.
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
    """Yield True if this process took the lock, False if someone else holds it.

    Always yields — the caller decides what skipping means — and only releases a
    lock it actually took, so a concurrent run can never delete the holder's.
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
