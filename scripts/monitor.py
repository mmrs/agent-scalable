"""One intraday cycle. No LLM, no tokens — this is what launchd runs.

Cheap by design: two CLI calls for quotes, a transaction sync only every Nth
cycle, and chart series read from yesterday's cache. Silent unless something
actually crosses a threshold.
"""

from __future__ import annotations

import hashlib
import json
import subprocess
from datetime import datetime, time
from pathlib import Path
from zoneinfo import ZoneInfo

import mode as mode_mod
import signals as sig
import snapshot as snapshot_mod
import state as state_mod
import transactions as tx_mod
from config import Config, load as load_config
from sc_client import ScClient

DAY_NAMES = ["mon", "tue", "wed", "thu", "fri", "sat", "sun"]
CYCLE_FILE = "cycle.json"
ISSUES_FILE = "issues.json"


def _read_issue_fingerprint(cfg: Config) -> str:
    path = cfg.data_dir / ISSUES_FILE
    if not path.exists():
        return ""
    return json.loads(path.read_text(encoding="utf-8")).get("fingerprint", "")


def _write_issue_fingerprint(cfg: Config, fingerprint: str) -> None:
    path = cfg.data_dir / ISSUES_FILE
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps({"fingerprint": fingerprint}), encoding="utf-8")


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


def notify(title: str, message: str) -> None:
    """macOS banner. Best-effort — a missing osascript must not break the run."""
    try:
        subprocess.run(
            ["osascript", "-e",
             f'display notification {json.dumps(message)} with title {json.dumps(title)}'],
            capture_output=True, timeout=5, check=False,
        )
    except (FileNotFoundError, subprocess.TimeoutExpired):
        pass


def append_alerts(cfg: Config, status, emitted, new_trades, issues, ledger=None) -> Path:
    directory = cfg.path_for("report.alerts_dir")
    directory.mkdir(parents=True, exist_ok=True)
    path = directory / f"{datetime.now():%Y-%m-%d}.md"
    cur = cfg.currency

    new_file = not path.exists()
    lines: list[str] = []
    if new_file:
        lines += [f"# Alerts — {datetime.now():%A, %d %B %Y}", "",
                  status.markdown(), ""]
    lines.append(f"## {datetime.now():%H:%M}")
    lines.append("")

    for tx in new_trades:
        lines.append(
            f"- 🆕 **Manual {tx.kind.upper()} detected** — "
            f"{tx_mod.describe(tx, currency=cur, date_format=cfg.date_format, include_label=False)}"
        )
        lot = next((l for l in (ledger.lots if ledger else []) if l.tx_id == tx.tx_id), None)
        if lot:
            lines.append(f"  Now tracked as lot `{lot.lot_id}` · "
                         f"{tx_mod.triggers_for(lot, cfg)}")
    if new_trades:
        lines.append("")

    for s in sig.rank(sig.collapse(emitted)):
        where = f" · lot `{s.lot_id}`" if s.lot_id else ""
        lines.append(f"- **{s.action}** — {s.subject}{where} · `{s.rule}`  ")
        lines.append(f"  {s.headline}")
        if s.needs and not s.fired:
            lines.append(f"  _needs {s.needs}_")
    if emitted:
        lines.append("")

    for issue in issues:
        lines.append(f"- ⚠️ {issue.message}")
    if issues:
        lines.append("")

    lines.append("_Suggestions only — no orders were placed. Not investment advice._")
    lines.append("")

    with path.open("a", encoding="utf-8") as fh:
        fh.write("\n".join(lines) + "\n")
    return path


def run(cfg: Config | None = None, client: ScClient | None = None,
        *, force: bool = False, quiet: bool = False) -> int:
    cfg = cfg or load_config()
    client = client or ScClient(cfg)

    def say(text: str = "") -> None:
        if not quiet:
            print(text)

    open_now, reason = within_market_hours(cfg)
    if not open_now and not force:
        say(f"skipped — {reason}")
        return 0

    status = mode_mod.detect(cfg, client)
    say(status.console())

    cycle = _bump_cycle(cfg)
    every = int(cfg.get("monitor.transaction_sync_every_n_cycles"))
    sync_now = force or cycle % every == 1 or every == 1

    # Is this the first run? Ask before taking the snapshot, because the
    # baseline is only meaningful if every instrument has price history. With
    # the normal per-run budget the cache fills 20 at a time, and each later
    # cycle 'discovers' rules it simply could not evaluate before — alerting
    # on facts that were true all along.
    seeding = state_mod.State(cfg.data_dir / "state.json").is_new
    refresh_charts = seeding or datetime.now().hour == int(cfg.get("monitor.chart_refresh_hour"))
    budget = int(cfg.get("monitor.baseline_chart_fetches")) if seeding else None
    if seeding:
        say("first run — downloading price history for every instrument, "
            "this takes a minute…")
    snap = snapshot_mod.take(cfg, client, with_charts=refresh_charts,
                             sync_txs=sync_now, chart_budget=budget)
    snapshot_mod.persist(snap, cfg)
    snapshot_mod.prune_snapshots(cfg)

    signals = sig.evaluate(snap.context)
    st = state_mod.State(cfg.data_dir / "state.json")
    emitted = sig.apply_cooldowns(signals, st, cfg)
    st.save()

    new_trades = [t for t in snap.sync.new if tx_mod.is_alertable(t, cfg)] if sync_now else []

    # Reconciliation warnings describe a standing condition, not an event. Left
    # unguarded they re-alert on every cycle — 26 identical blocks a day, which
    # is how a genuine warning becomes wallpaper. Only speak up when the set of
    # problems actually changes.
    issues = snap.reconciliation if cfg.get("activity.reconciliation_warnings") else []
    fingerprint = hashlib.sha256(
        "\n".join(sorted(i.message for i in issues)).encode()
    ).hexdigest()[:16]
    issues_changed = fingerprint != _read_issue_fingerprint(cfg)
    if not issues_changed:
        issues = []

    if seeding:
        _write_issue_fingerprint(cfg, fingerprint)
        firing = len([s for s in signals if s.fired and not s.suppressed])
        say(f"baseline established — {firing} existing signal(s) recorded, none alerted. "
            f"From now on you'll only hear about changes.")
        return 0

    if not (emitted or new_trades or issues):
        say(f"cycle {cycle} · nothing new · {snap.calls} CLI calls")
        return 0

    _write_issue_fingerprint(cfg, fingerprint)
    path = append_alerts(cfg, status, emitted, new_trades, issues, snap.ledger)
    say(f"cycle {cycle} · {len(emitted)} signal(s), {len(new_trades)} trade(s) → {path}")

    if cfg.get("monitor.notify"):
        for tx in new_trades:
            notify("Trade detected",
                   tx_mod.describe(tx, currency=cfg.currency,
                                   date_format=cfg.date_format))
        top = sig.rank(emitted)[:3]
        for s in top:
            reading = f"{s.value:+.1f}%" if s.value is not None else ""
            notify(f"{s.action} · {s.subject}", f"{s.rule} {reading} — {s.headline[:90]}")
        if len(emitted) > len(top):
            notify("More signals", f"{len(emitted) - len(top)} more in {path.name}")

    return 0


if __name__ == "__main__":
    import sys

    raise SystemExit(run(force="--force" in sys.argv))
