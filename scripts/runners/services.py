"""Turn any registered bot on and off, and ask whether it's running.

Replaces the earlier `scheduler.py` (monitor-only) and `bot_service.py`
(chat-only): each bot was its own near-duplicate of the same cron plumbing,
hardcoded to one name and one log file. Here a bot is a `BotSpec` — a name, a
*shape*, the `sc-agent` subcommand it runs, where its log lives, and which
config key gates it and drives its schedule. `registry()` is the one place
bots are declared; a new bot is one entry, not a new module.

One backend, cron + a tracked background process, covers both macOS and
Linux/WSL — an earlier version split this by platform (launchd on macOS, cron
on Linux) but that meant two things to test, and launchd's `ProgramArguments`
execs a program directly with no shell in between, so it never saw whatever
PATH a real login shell would have (Homebrew's `claude`/`sc` going missing
depending on install location was the concrete case that surfaced this).
Fixed by routing every spawn through `shell_env` — see that module for why
it's two layers, not one.

Three shapes cover every bot we have or are likely to add:

  * ``interval`` — a stateless cycle run every N minutes (the monitor bot):
    a `*/N * * * *` cron line.
  * ``daily``    — fires at a handful of fixed times a day (the earnings
    digest): one cron line per time. The OS *is* the trigger — the bot itself
    doesn't need its own time-of-day gate.
  * ``resident`` — a long-running poller that stays up (the chat bot). Cron
    has no equivalent of "keep this alive," so this module runs it as a
    detached background process and tracks it by pidfile instead. Unlike a
    supervisor (launchd's `KeepAlive`, systemd's `Restart=`), nothing here
    relaunches it if it crashes — `start` again does.

Cron is read-only about *how* it runs a bot: it never alters `sc-agent`'s own
read-only guarantees. Rendering a crontab line never calls `crontab -l`/`-`;
those only run from `start`/`stop`/`status`.
"""

from __future__ import annotations

import os
import shlex
import signal
import subprocess
import sys
import time
from dataclasses import dataclass
from pathlib import Path

from core.config import Config
from core.shell_env import RC_SOURCE_PREFIX, wrap as shell_wrap

# Grace window while waiting for SIGTERM to take effect on a resident bot —
# mechanical process-teardown timing, not a behavioural tunable, so it lives
# here rather than in agent.toml (same reasoning as telegram_api.py's read
# grace period).
_STOP_POLL_SECONDS = 0.1
_STOP_POLL_ATTEMPTS = 20


@dataclass
class Result:
    ok: bool
    message: str
    detail: str = ""


@dataclass(frozen=True)
class BotSpec:
    name: str
    shape: str                       # "interval" | "daily" | "resident"
    argv: tuple[str, ...]            # the sc-agent subcommand, e.g. ("monitor",)
    log: str                         # filename under data/
    enabled_key: str | None          # config gate, or None if always usable
    schedule_key: str | None         # interval-minutes key, or a times-list key
    days_key: str | None = None      # day-name list key, for bots that skip weekends


def registry(cfg: Config) -> dict[str, BotSpec]:
    """Every bot this project knows how to run. Add a bot here — nowhere else.

    The registry key (and `BotSpec.name`) is what a user types —
    `./sc-agent bot monitor start` — and is independent of `argv`, the one-shot
    `sc-agent` subcommand each service actually runs underneath.

    The key doubles as the crontab marker (`# sc-agent-<key>`), which is how
    `stop` finds the line it installed. Renaming a key therefore orphans any
    entry a previous name installed — stop the bot under the old name *before*
    changing it here, or strip the stale marker by hand.
    """
    return {
        "monitor": BotSpec(
            name="monitor", shape="interval", argv=("monitor",), log="monitor.log",
            enabled_key=None, schedule_key="monitor.interval_minutes",
        ),
        "telegram": BotSpec(
            name="telegram", shape="resident", argv=("chat",), log="chat.log",
            enabled_key="chat.enabled", schedule_key=None,
        ),
        "calendar": BotSpec(
            name="calendar", shape="daily", argv=("earnings",), log="earnings.log",
            enabled_key="earnings.enabled", schedule_key="earnings.times",
            days_key="earnings.days",
        ),
    }


def spec_for(cfg: Config, name: str) -> BotSpec:
    reg = registry(cfg)
    if name not in reg:
        raise KeyError(f"no such bot: {name!r}. Known: {', '.join(sorted(reg))}")
    return reg[name]


def is_enabled(cfg: Config, spec: BotSpec) -> bool:
    return spec.enabled_key is None or bool(cfg.get(spec.enabled_key))


# ── schedule helpers ─────────────────────────────────────────────────────────

def interval_minutes(cfg: Config, spec: BotSpec) -> int:
    return max(1, int(float(cfg.get(spec.schedule_key))))


def interval_seconds(cfg: Config, spec: BotSpec) -> int:
    return interval_minutes(cfg, spec) * 60


def daily_times(cfg: Config, spec: BotSpec) -> list[str]:
    return [str(t) for t in cfg.get(spec.schedule_key)]


def _parse_hhmm(text: str) -> tuple[int, int]:
    hour, minute = (int(p) for p in text.split(":"))
    return hour, minute


# cron's own numbering: Sunday is 0, Saturday is 6.
_CRON_DOW = {"sun": 0, "mon": 1, "tue": 2, "wed": 3, "thu": 4, "fri": 5, "sat": 6}


def _day_pairs(cfg: Config, spec: BotSpec) -> list[tuple[str, str]]:
    """(as written in the config, normalized) for each configured day.

    The original is kept so an error can quote what the user actually typed —
    telling them `mnd` is unknown when they wrote `mnday` sends them looking for
    a string that isn't in their file.
    """
    if not spec.days_key:
        return []
    return [(str(d), str(d).strip().lower()[:3]) for d in cfg.get(spec.days_key)]


def days(cfg: Config, spec: BotSpec) -> list[str]:
    """The day names a bot runs on — empty list meaning 'every day'."""
    return [normalized for _written, normalized in _day_pairs(cfg, spec)]


def _cron_dow(cfg: Config, spec: BotSpec) -> str:
    """The day-of-week field: `*` for all seven, else `1-5` / `1,3,5`.

    Ranges are collapsed purely so `crontab -l` stays readable — a person
    checking what the agent installed should be able to see 'weekdays' at a
    glance rather than decode a list.
    """
    pairs = _day_pairs(cfg, spec)
    # Fail loudly on a name we don't know. Dropping it would silently narrow the
    # schedule (a typo'd "mnday" and Monday's digest never fires again), and
    # dropping *every* name would widen it to all seven — a config that says
    # "weekdays only" quietly running on Sundays is the worst of the three.
    unknown = [written for written, normalized in pairs if normalized not in _CRON_DOW]
    if unknown:
        raise ValueError(
            f"{spec.days_key} has unknown day name(s): {', '.join(sorted(unknown))}. "
            f"Use any of: {', '.join(_CRON_DOW)}.")
    numbers = sorted({_CRON_DOW[normalized] for _written, normalized in pairs})
    if not numbers or len(numbers) == 7:
        return "*"
    parts: list[str] = []
    start = previous = numbers[0]
    for number in numbers[1:] + [None]:
        if number is not None and number == previous + 1:
            previous = number
            continue
        parts.append(str(start) if start == previous else
                     f"{start}-{previous}" if previous > start + 1 else
                     f"{start},{previous}")
        if number is not None:
            start = previous = number
    return ",".join(parts)


def _start_message(cfg: Config, spec: BotSpec) -> str:
    label = spec.name.capitalize()
    if spec.shape == "interval":
        return f"{label} is on — every {interval_minutes(cfg, spec)} min."
    if spec.shape == "daily":
        times = ", ".join(daily_times(cfg, spec))
        when = days(cfg, spec)
        on = f" on {', '.join(d.capitalize() for d in when)}" if _cron_dow(cfg, spec) != "*" else ""
        return f"{label} is on — at {times} {cfg.timezone}{on}."
    return f"{label} is on."


def _log_tail(cfg: Config, spec: BotSpec, lines: int = 6) -> str:
    log = cfg.data_dir / spec.log
    if not log.exists():
        return ""
    return "\n".join(log.read_text(encoding="utf-8", errors="replace").splitlines()[-lines:])


# ── cron backend (interval + daily) ─────────────────────────────────────────

_CRON_MARKER_PREFIX = "# sc-agent-"


def _cron_marker(spec: BotSpec) -> str:
    return f"{_CRON_MARKER_PREFIX}{spec.name}"


def _cron_command(cfg: Config, spec: BotSpec) -> str:
    """The shell command cron runs. Every path is quoted.

    A repo at `/mnt/d/My Work/agent-scalable` rendered unquoted becomes
    `cd /mnt/d/My Work/…`, which `cd` rejects as two arguments — the `&&` chain
    stops and the bot silently never runs, while `./sc-agent bot` still says ON
    because the crontab line exists. `%` is escaped separately: cron reads an
    unescaped one as a newline and feeds the remainder to the job as stdin,
    quoting or not.
    """
    python = shlex.quote(sys.executable)
    project = shlex.quote(str(cfg.project_root))
    log = shlex.quote(str(cfg.data_dir / spec.log))
    command = (f"{RC_SOURCE_PREFIX}cd {project} && {python} sc-agent "
               f"{' '.join(shlex.quote(a) for a in spec.argv)} >> {log} 2>&1")
    return command.replace("%", r"\%")


def _cron_lines(cfg: Config, spec: BotSpec) -> list[str]:
    marker = _cron_marker(spec)
    cmd = _cron_command(cfg, spec)
    if spec.shape == "interval":
        mins = interval_minutes(cfg, spec)
        schedule = "* * * * *" if mins <= 1 else f"*/{mins} * * * *"
        return [f"{schedule} /bin/bash -ilc '{cmd}' {marker}"]
    if spec.shape == "daily":
        dow = _cron_dow(cfg, spec)
        lines = []
        for hhmm in daily_times(cfg, spec):
            hour, minute = _parse_hhmm(hhmm)
            lines.append(f"{minute} {hour} * * {dow} /bin/bash -ilc '{cmd}' {marker}")
        return lines
    raise ValueError(f"cron backend does not support shape: {spec.shape!r}")


class CrontabUnreadable(RuntimeError):
    """`crontab -l` failed for a reason other than 'you have no crontab'."""


def _crontab_read() -> str:
    """The user's crontab, or "" when they genuinely have none.

    `crontab -l` exits non-zero for *both* "no crontab for user" and real
    failures (spool permissions, cron not installed). Treating every non-zero
    exit as an empty table is what makes the next `crontab -` write destroy
    every unrelated job the user has — so anything that isn't the recognised
    "no crontab" message raises instead, and the caller declines to write.
    """
    r = subprocess.run(["crontab", "-l"], capture_output=True, text=True)
    if r.returncode == 0:
        return r.stdout
    stderr = (r.stderr or "").strip()
    if "no crontab" in stderr.lower():
        return ""
    raise CrontabUnreadable(
        f"`crontab -l` failed (exit {r.returncode}): {stderr or 'no output'}. "
        f"Refusing to rewrite the crontab without knowing what is in it.")


def _crontab_write(content: str) -> None:
    subprocess.run(["crontab", "-"], input=content, text=True, check=True)


def _is_loaded_cron(spec: BotSpec) -> bool:
    return _cron_marker(spec) in _crontab_read()


def _ensure_cron_running() -> str:
    """Best-effort nudge, not a guarantee.

    `crontab -l`/`-` succeeding only means the *table* was written — it says
    nothing about whether the cron daemon itself is up to act on it. Detecting
    that is portable (`pgrep` for a `cron`/`crond` process, present on both
    macOS and Linux); the fix is not — it's a different command per init
    system (systemd, sysvinit, macOS's launchd-managed system cron), so this
    only names one when it's confident, and otherwise just flags the problem.
    """
    try:
        running = (subprocess.run(["pgrep", "-x", "cron"], capture_output=True).returncode == 0
                   or subprocess.run(["pgrep", "-x", "crond"], capture_output=True).returncode == 0)
    except OSError:
        return ""  # no pgrep — can't tell either way, don't warn on a guess
    if running:
        return ""
    if sys.platform == "darwin":
        return ("cron doesn't appear to be running — on macOS it's managed by "
                "launchd; check `sudo launchctl list | grep cron` and that "
                "Terminal/cron has Full Disk Access in Privacy & Security settings.")
    return "cron doesn't appear to be running — start it with: sudo service cron start"


def _start_cron(cfg: Config, spec: BotSpec) -> Result:
    # Two `bot … start` runs at once would each rewrite the whole table from the
    # copy they read, so the later write drops the earlier bot's line. `bot all
    # start` runs them in sequence for exactly this reason.
    try:
        tab = _crontab_read()
    except CrontabUnreadable as exc:
        return Result(False, f"Could not start {spec.name}.", str(exc))
    marker = _cron_marker(spec)
    lines = [line for line in tab.splitlines() if marker not in line]
    lines.extend(_cron_lines(cfg, spec))
    _crontab_write("\n".join(lines) + "\n")
    warn = _ensure_cron_running()
    return Result(True, _start_message(cfg, spec), warn or f"log: {cfg.data_dir / spec.log}")


def _stop_cron(cfg: Config, spec: BotSpec) -> Result:
    try:
        tab = _crontab_read()
    except CrontabUnreadable as exc:
        return Result(False, f"Could not stop {spec.name}.", str(exc))
    marker = _cron_marker(spec)
    if marker not in tab:
        return Result(True, f"{spec.name.capitalize()} was already off.")
    lines = [line for line in tab.splitlines() if marker not in line]
    _crontab_write("\n".join(lines) + "\n")
    return Result(True, f"{spec.name.capitalize()} is off.")


def _status_cron(cfg: Config, spec: BotSpec) -> Result:
    label = spec.name.capitalize()
    tail = _log_tail(cfg, spec)
    try:
        loaded = _is_loaded_cron(spec)
    except CrontabUnreadable as exc:
        # "I couldn't look" must not print as "OFF" — that reads as a fact.
        return Result(False, f"{label}: cannot tell (crontab unreadable).", str(exc))
    return Result(True, f"{label} is {'ON' if loaded else 'OFF'}.", tail)


# ── resident backend (nohup + pidfile — no cron equivalent) ────────────────

def _pid_path(cfg: Config, spec: BotSpec) -> Path:
    return cfg.data_dir / f"{spec.name}.pid"


def _read_pid(path: Path) -> int | None:
    if not path.exists():
        return None
    try:
        return int(path.read_text(encoding="utf-8").strip())
    except ValueError:
        return None


def _pid_running(pid: int) -> bool:
    """True if `pid` refers to a live process.

    Reaps it first via a non-blocking `waitpid` if it happens to be *our own*
    child — otherwise a process this same interpreter spawned lingers as a
    zombie after it exits, and `kill(pid, 0)` reports a zombie as "alive"
    (its PID is still allocated until reaped). In the real CLI flow, start
    and stop are separate short-lived `sc-agent` invocations, so the target
    is never our own child — the kernel reparents it to init on our exit,
    and init reaps it — but tests (and anything else driving start/stop from
    one long-lived process) collapse that gap, so this has to handle both.
    """
    try:
        reaped_pid, _ = os.waitpid(pid, os.WNOHANG)
        if reaped_pid == pid:
            return False  # was our child; it had already exited — now reaped
    except ChildProcessError:
        pass  # not our child — the ordinary cross-process case; fall through
    try:
        os.kill(pid, 0)
    except ProcessLookupError:
        return False
    except PermissionError:
        return True  # exists, owned by someone else — still "running" from here
    return True


def _is_alive(pid_path: Path) -> bool:
    pid = _read_pid(pid_path)
    return pid is not None and _pid_running(pid)


def _start_resident(cfg: Config, spec: BotSpec) -> Result:
    pid_path = _pid_path(cfg, spec)
    if _is_alive(pid_path):
        return Result(True, f"{spec.name.capitalize()} is already on.",
                      f"pid {_read_pid(pid_path)}")
    log_path = cfg.data_dir / spec.log
    log_path.parent.mkdir(parents=True, exist_ok=True)
    # shell_wrap's `exec` hands off to python3 in the same process (same pid)
    # once the PATH fix runs — so the pidfile below still records the process
    # actually doing the work, not a wrapper shell sitting in front of it.
    argv = shell_wrap([sys.executable, str(cfg.project_root / "sc-agent"), *spec.argv])
    with log_path.open("a", encoding="utf-8") as logf:
        proc = subprocess.Popen(
            argv, cwd=str(cfg.project_root),
            stdout=logf, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL,
            start_new_session=True,  # detach from this process's session — nohup-equivalent
        )
    pid_path.parent.mkdir(parents=True, exist_ok=True)
    pid_path.write_text(str(proc.pid), encoding="utf-8")
    return Result(True, f"{spec.name.capitalize()} is on — listening in the background.",
                  f"pid {proc.pid} · log: {log_path}")


def _stop_resident(cfg: Config, spec: BotSpec) -> Result:
    pid_path = _pid_path(cfg, spec)
    pid = _read_pid(pid_path)
    if pid is None or not _pid_running(pid):
        pid_path.unlink(missing_ok=True)
        return Result(True, f"{spec.name.capitalize()} was already off.")
    try:
        os.kill(pid, signal.SIGTERM)
    except ProcessLookupError:
        pass
    for _ in range(_STOP_POLL_ATTEMPTS):
        if not _pid_running(pid):
            break
        time.sleep(_STOP_POLL_SECONDS)
    pid_path.unlink(missing_ok=True)
    if _pid_running(pid):
        return Result(False, f"Tried to stop {spec.name} but it may still be running.",
                      f"pid {pid}")
    return Result(True, f"{spec.name.capitalize()} is off.")


def _status_resident(cfg: Config, spec: BotSpec) -> Result:
    pid_path = _pid_path(cfg, spec)
    tail = _log_tail(cfg, spec)
    label = spec.name.capitalize()
    if _is_alive(pid_path):
        detail = f"pid {_read_pid(pid_path)}" + (f"\n{tail}" if tail else "")
        return Result(True, f"{label} is ON.", detail)
    return Result(True, f"{label} is OFF.", tail)


# ── public API ───────────────────────────────────────────────────────────────

def is_loaded(cfg: Config, name: str) -> bool:
    """Whether the bot is installed/running. False when the crontab can't be
    read — callers that need to tell "off" from "couldn't look" use `status`."""
    spec = spec_for(cfg, name)
    if spec.shape == "resident":
        return _is_alive(_pid_path(cfg, spec))
    try:
        return _is_loaded_cron(spec)
    except CrontabUnreadable:
        return False


def start(cfg: Config, name: str) -> Result:
    spec = spec_for(cfg, name)
    if not is_enabled(cfg, spec):
        return Result(False, f"{spec.name.capitalize()} is disabled.",
                      f"Set {spec.enabled_key} = true in config/agent.toml to run it.")
    if spec.shape == "resident":
        return _start_resident(cfg, spec)
    return _start_cron(cfg, spec)


def stop(cfg: Config, name: str) -> Result:
    spec = spec_for(cfg, name)
    if spec.shape == "resident":
        return _stop_resident(cfg, spec)
    return _stop_cron(cfg, spec)


def status(cfg: Config, name: str) -> Result:
    spec = spec_for(cfg, name)
    if spec.shape == "resident":
        return _status_resident(cfg, spec)
    return _status_cron(cfg, spec)


def status_all(cfg: Config) -> dict[str, Result]:
    return {name: status(cfg, name) for name in registry(cfg)}
