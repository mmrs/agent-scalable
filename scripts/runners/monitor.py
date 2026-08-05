"""One intraday cycle. No LLM, no tokens — this is what the pnl bot runs on a
cron schedule.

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
from broker import mode as mode_mod
from engine import signals as sig
from broker import snapshot as snapshot_mod
from engine import state as state_mod
from core.config import Config, load as load_config
from broker.sc_client import ScClient

DAY_NAMES = ["mon", "tue", "wed", "thu", "fri", "sat", "sun"]
CYCLE_FILE = "cycle.json"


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


def append_alerts(cfg: Config, status, emitted, issues) -> Path:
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
    seeding = state_mod.State(cfg.data_dir / "alert_state.json").is_new and not reset

    snap = snapshot_mod.take(cfg, client)
    snapshot_mod.persist(snap, cfg)
    snapshot_mod.prune_snapshots(cfg)

    verdicts = sig.evaluate(snap.context)
    st = state_mod.State(cfg.data_dir / "alert_state.json")
    if reset:
        st.forget("")           # drop every remembered reading
        st.is_new = False       # ...but do not treat this as a first-run baseline
    emitted = sig.apply_cooldowns(verdicts, st, cfg, seed=False if reset else None)
    st.save()

    if seeding:
        recorded = len(sig.actionable(verdicts))
        say(f"baseline established — {recorded} standing verdict(s) recorded, none "
            f"alerted. From now on you'll only hear about changes.")
        return 0

    if not emitted:
        say(f"cycle {cycle} · nothing new · {snap.calls} CLI calls")
        return 0

    path = append_alerts(cfg, status, emitted, snap.issues)
    say(f"cycle {cycle} · {len(emitted)} verdict(s) → {path}")

    if cfg.get("alerts.enabled"):
        payloads = [alerts_mod.Alert.from_verdict(v, cfg, link=path)
                    for v in sig.rank(emitted)]
        alerts_mod.dispatch(payloads, cfg, offline=client.offline)

    return 0


if __name__ == "__main__":
    import sys

    raise SystemExit(run(force="--force" in sys.argv))
