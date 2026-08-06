"""One intraday cycle. No LLM, no tokens — this is what the monitor bot runs on
a cron schedule.

Cheap by design: a handful of read-only CLI calls, a verdict per holding from its
average cost, and an alert only when a holding crosses your sell or buy line.
Silent otherwise.
"""

from __future__ import annotations

import json
from datetime import datetime, time
from pathlib import Path
from zoneinfo import ZoneInfo

from chat import alerts as alerts_mod
from core import lockfile
from broker import mode as mode_mod
from engine import signals as sig
from broker import snapshot as snapshot_mod
from engine import state as state_mod
from core.config import Config, load as load_config
from broker.sc_client import ScClient

DAY_NAMES = ["mon", "tue", "wed", "thu", "fri", "sat", "sun"]
CYCLE_FILE = "cycle.json"
STATE_FILE = "alert_state.json"


def _parse_time(text: str) -> time:
    hour, minute = (int(p) for p in text.split(":"))
    return time(hour, minute)


def within_market_hours(cfg: Config, now: datetime | None = None) -> tuple[bool, str]:
    tz = ZoneInfo(cfg.timezone)
    now = now.astimezone(tz) if now else datetime.now(tz)
    days = [d.lower() for d in cfg.get("market_hours.days")]
    if DAY_NAMES[now.weekday()] not in days:
        return False, f"{DAY_NAMES[now.weekday()]} is not a trading day"
    opens = _parse_time(cfg.get("market_hours.open"))
    closes = _parse_time(cfg.get("market_hours.close"))
    if not (opens <= now.time() <= closes):
        return False, (f"{now:%H:%M} {cfg.timezone} is outside "
                       f"{opens:%H:%M}–{closes:%H:%M}")
    return True, f"{now:%H:%M} {cfg.timezone}"


def _cycle_path(cfg: Config) -> Path:
    return cfg.data_dir / CYCLE_FILE


def _state_path(cfg: Config, client: ScClient) -> Path:
    """Where alert memory lives — separately for fixture runs.

    `--offline` swaps the broker for fixtures, but everything downstream stayed
    real, so a smoke test wrote fixture prices straight into the same
    alert_state.json the scheduled bot reads. That is not a hypothetical: one
    `--offline monitor --force` left a fixture price behind, and the next live
    cycle read it as a percentage and fired three confidently wrong alerts.

    Fixture data must never be able to reach a real alert. Different file.
    """
    if client.offline:
        return cfg.data_dir / "alert_state.offline.json"
    return cfg.data_dir / STATE_FILE


def _bump_cycle(cfg: Config) -> int:
    path = _cycle_path(cfg)
    count = 0
    if path.exists():
        count = int(json.loads(path.read_text(encoding="utf-8")).get("count", 0))
    count += 1
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps({"count": count,
                                "at": datetime.now().isoformat(timespec="seconds")}),
                    encoding="utf-8")
    return count


def append_alerts(cfg: Config, status, emitted, issues, moves=()) -> Path:
    directory = cfg.path_for("report.alerts_dir")
    directory.mkdir(parents=True, exist_ok=True)
    path = directory / f"{datetime.now():%Y-%m-%d}.md"

    new_file = not path.exists()
    lines: list[str] = []
    if new_file:
        lines += [f"# Alerts — {datetime.now():%A, %d %B %Y}", "",
                  status.markdown(), ""]
    lines.append(f"## {datetime.now():%H:%M}")
    lines.append("")

    for v in sig.rank(emitted):
        lines.append(f"- **{v.action}** — {v.subject}  ")
        lines.append(f"  {v.headline}")
    if emitted:
        lines.append("")

    # Watchlist moves are listed separately, never mixed in with verdicts: these
    # are names you don't own, so "SELL"/"BUY" would be nonsense beside them.
    for m in sig.rank_moves(moves):
        lines.append(f"- **WATCH** — {m.subject}  ")
        lines.append(f"  {m.headline}")
    if moves:
        lines.append("")

    for issue in issues:
        lines.append(f"- ⚠️ {issue}")
    if issues:
        lines.append("")

    lines.append("_Suggestions only — no orders were placed. Not investment advice._")
    lines.append("")

    with path.open("a", encoding="utf-8") as fh:
        fh.write("\n".join(lines) + "\n")
    return path


def run(cfg: Config | None = None, client: ScClient | None = None,
        *, force: bool = False, quiet: bool = False, reset: bool = False) -> int:
    cfg = cfg or load_config()
    client = client or ScClient(cfg)

    def say(text: str = "") -> None:
        if not quiet:
            print(text)

    # Cron fires this every minute regardless of whether the previous cycle
    # finished, and a degraded one (retries × timeouts across four reads) can
    # easily outlast the interval. Overlapping cycles both load alert_state.json
    # and both save it, so the later write drops what the earlier one just
    # recorded and the suppressed alert fires twice. Skip instead of queue: the
    # next tick is a minute away.
    with lockfile.exclusive(cfg.data_dir / "monitor.lock") as acquired:
        if not acquired:
            say("skipped — the previous cycle is still running")
            return 0
        return _cycle(cfg, client, say, force=force, reset=reset)


def _cycle(cfg: Config, client: ScClient, say, *, force: bool, reset: bool) -> int:

    # A reset re-fires every current SELL/BUY now: it ignores market hours and
    # forgets the remembered readings, but — unlike deleting alert_state.json — it does
    # NOT re-seed a silent baseline. It's the "make it shout again" switch.
    if reset:
        force = True

    open_now, reason = within_market_hours(cfg)
    if not open_now and not force:
        say(f"skipped — {reason}")
        return 0

    status = mode_mod.detect(cfg, client)
    say(status.console())

    cycle = _bump_cycle(cfg)
    state_path = _state_path(cfg, client)
    seeding = state_mod.State(state_path).is_new and not reset

    snap = snapshot_mod.take(cfg, client)
    # Same reasoning as `_state_path`: a fixture snapshot in the real history is
    # indistinguishable from a real one after the fact, and would misreport any
    # figure read back from it.
    if not client.offline:
        snapshot_mod.persist(snap, cfg)
        snapshot_mod.prune_snapshots(cfg)

    # Two independent rules over the one snapshot: P&L verdicts on holdings, and
    # price moves on watchlist names. Either can be switched off without touching
    # the other; with both off the cycle still snapshots, just silently.
    pnl_on = bool(cfg.get("monitor.pnl.enabled"))

    verdicts = sig.evaluate(snap.context) if pnl_on else []
    st = state_mod.State(state_path)
    if reset:
        st.forget("")           # drop every remembered reading
        st.is_new = False       # ...but do not treat this as a first-run baseline
    emitted = (sig.apply_cooldowns(verdicts, st, cfg, seed=False if reset else None)
               if pnl_on else [])
    # `seed` is passed explicitly rather than left to `state.is_new`: apply_cooldowns
    # clears that flag, so on a first run the watch rule would otherwise see False
    # and alert on readings it has never seen before.
    moves = sig.watch_moves(snap.context, st, seed=False if reset else seeding)
    # Both run after the rules above, so this cycle's own records are never the
    # thing being dropped. A subject that has gone away takes its memory with it:
    # otherwise a sold position's stale reading would gate the first alert of a
    # re-bought one, and dropped watchlist names would accumulate forever.
    sig.prune_watch_state(st, snap.watchlist)
    sig.prune_holding_readings(st, snap.holdings)
    st.save()

    if seeding:
        recorded = len(sig.actionable(verdicts))
        anchored = sum(1 for k in st.keys() if k.endswith(f"|{sig.WATCH_BASE_RULE}"))
        say(f"baseline established — {recorded} standing verdict(s) and {anchored} "
            f"watchlist baseline(s) recorded, none alerted. From now on you'll only "
            f"hear about changes.")
        return 0

    if not emitted and not moves:
        say(f"cycle {cycle} · nothing new · {snap.calls} CLI calls")
        return 0

    path = append_alerts(cfg, status, emitted, snap.issues, moves)
    counted = " · ".join(
        part for part in (f"{len(emitted)} verdict(s)" if emitted else "",
                          f"{len(moves)} watch move(s)" if moves else "") if part)
    say(f"cycle {cycle} · {counted} → {path}")

    if cfg.get("alerts.enabled"):
        payloads = [alerts_mod.Alert.from_verdict(v, cfg, link=path)
                    for v in sig.rank(emitted)]
        payloads += [alerts_mod.Alert.from_watch(m, cfg, link=path)
                     for m in sig.rank_moves(moves)]
        alerts_mod.dispatch(payloads, cfg, offline=client.offline)

    return 0


if __name__ == "__main__":
    import sys

    raise SystemExit(run(force="--force" in sys.argv))
