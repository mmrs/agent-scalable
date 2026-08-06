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
    """Where alert memory lives — separately for fixture runs, so fixture
    data can never reach a real alert (`--offline monitor --force` once left
    a fixture price behind, misread as a percentage on the next live cycle)."""
    if client.offline:
        return cfg.data_dir / "alert_state.offline.json"
    return cfg.data_dir / STATE_FILE


def _chart_extreme(points: list[dict]) -> tuple[float, str, float, str] | None:
    """(high, when_high, low, when_low) from a chart response's data_points.
    Each point is `{"mid_price": ..., "timestamp_utc": ...}` — no OHLC, so this
    is only ever as fine as the broker's own sampling (see --seed-extremes)."""
    priced = [(p["mid_price"], p["timestamp_utc"]) for p in points
             if p.get("mid_price") is not None]
    if not priced:
        return None
    high_price, high_when = max(priced, key=lambda t: t[0])
    low_price, low_when = min(priced, key=lambda t: t[0])
    return high_price, high_when, low_price, low_when


def _seed_extremes(cfg: Config, client: ScClient, say) -> int:
    """One-time bootstrap: seed each instrument's high/low from the broker's
    longest chart history (`--timeframe max`) instead of starting cold. Real
    but sparse — ~120 points regardless of range, no intraday high/low.
    Idempotent: only fills instruments with no record, never overwrites
    backward. Refuses to run offline — no fixture for `broker chart`."""
    if client.offline:
        say("skipped — --seed-extremes needs the real broker, not fixtures")
        return 0

    state_path = _state_path(cfg, client)
    st = state_mod.State(state_path)
    snap = snapshot_mod.take(cfg, client)
    isins = sorted({h.isin for h in snap.holdings} | {w.isin for w in snap.watchlist})

    seeded = skipped = failed = 0
    for isin in isins:
        if st.extreme(isin) is not None:
            skipped += 1
            continue
        try:
            raw = client.chart(isin, "max")
        except Exception as exc:  # noqa: BLE001 — one bad ISIN must not break the pass
            say(f"  {isin}: chart lookup failed — {exc}")
            failed += 1
            continue
        points = (raw.get("data") or {}).get("data_points") or []
        extreme = _chart_extreme(points)
        if extreme is None:
            say(f"  {isin}: no chart data returned")
            failed += 1
            continue
        high, high_when, low, low_when = extreme
        st.set_extreme(isin, state_mod.Extreme(
            high=high, when_high=datetime.fromisoformat(high_when.replace("Z", "+00:00")),
            low=low, when_low=datetime.fromisoformat(low_when.replace("Z", "+00:00")),
        ))
        seeded += 1

    st.save()
    say(f"extremes bootstrap — seeded {seeded}, already tracked {skipped}, "
        f"failed {failed} (of {len(isins)})")
    return 0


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

    # Separate from verdicts — these are names you don't own, no SELL/BUY.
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
        *, force: bool = False, quiet: bool = False, reset: bool = False,
        seed_extremes: bool = False) -> int:
    cfg = cfg or load_config()
    client = client or ScClient(cfg)

    def say(text: str = "") -> None:
        if not quiet:
            print(text)

    # A one-off bootstrap, not a cycle: no market-hours gate, no verdicts, just
    # seeds extreme records then stops. Still takes the lock — writes the same
    # alert_state.json a concurrent live cycle might be saving.
    if seed_extremes:
        with lockfile.exclusive(cfg.data_dir / "monitor.lock") as acquired:
            if not acquired:
                say("skipped — a monitor cycle is currently running")
                return 0
            return _seed_extremes(cfg, client, say)

    # Overlapping cycles both load+save alert_state.json, so the later write
    # drops the earlier one's record. Skip instead of queue: next tick is a minute away.
    with lockfile.exclusive(cfg.data_dir / "monitor.lock") as acquired:
        if not acquired:
            say("skipped — the previous cycle is still running")
            return 0
        return _cycle(cfg, client, say, force=force, reset=reset)


def _cycle(cfg: Config, client: ScClient, say, *, force: bool, reset: bool) -> int:

    # A reset re-fires every current SELL/BUY, forgetting readings but not
    # re-seeding a silent baseline — the "make it shout again" switch.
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
    if not client.offline:   # a fixture snapshot in real history is indistinguishable later
        snapshot_mod.persist(snap, cfg)
        snapshot_mod.prune_snapshots(cfg)

    # Three independent rules over the one snapshot: P&L verdicts on holdings,
    # price moves on watchlist names, and a running price high/low. Any can be
    # switched off without touching the others; with all off the cycle still
    # snapshots, just silently.
    pnl_on = bool(cfg.get("monitor.pnl.enabled"))

    verdicts = sig.evaluate(snap.context) if pnl_on else []
    st = state_mod.State(state_path)
    if reset:
        st.forget("")           # drop every remembered reading
        st.is_new = False       # ...but do not treat this as a first-run baseline

    # Runs every cycle regardless of whether an alert fires, so the record
    # stays accurate on a quiet cycle. Never causes an alert itself — the
    # flags below only decorate one already firing.
    extremes_on = bool(cfg.get("monitor.extremes.enabled"))
    extreme_flags: dict[str, tuple[bool, bool]] = {}
    if extremes_on:
        prices = {h.isin: h.price for h in snap.holdings}
        prices.update({w.isin: w.price for w in snap.watchlist
                      if not w.stale_quote and w.price})
        extreme_flags = sig.update_extremes(st, prices, seed=False if reset else seeding)

    emitted = (sig.apply_cooldowns(verdicts, st, cfg, seed=False if reset else None)
               if pnl_on else [])
    # `seed` passed explicitly: apply_cooldowns clears state.is_new, so watch_moves
    # would otherwise see False and alert on readings never seen before.
    moves = sig.watch_moves(snap.context, st, seed=False if reset else seeding)
    # Pruning runs after the rules above so this cycle's own records survive.
    sig.prune_watch_state(st, snap.watchlist)
    sig.prune_holding_readings(st, snap.holdings)
    sig.prune_extremes(st, snap.holdings, snap.watchlist)
    st.save()

    if seeding:
        recorded = len(sig.actionable(verdicts))
        anchored = sum(1 for k in st.keys() if k.endswith(f"|{sig.WATCH_RULE}"))
        tracked = len(st.extreme_keys())
        say(f"baseline established — {recorded} standing verdict(s), {anchored} "
            f"watchlist anchor(s) and {tracked} price extreme(s) recorded, none "
            f"alerted. From now on you'll only hear about changes.")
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
        no_extreme = (False, False)
        payloads = [alerts_mod.Alert.from_verdict(
                        v, cfg, link=path,
                        is_ath=extreme_flags.get(v.isin, no_extreme)[0],
                        is_atl=extreme_flags.get(v.isin, no_extreme)[1])
                    for v in sig.rank(emitted)]
        payloads += [alerts_mod.Alert.from_watch(
                        m, cfg, link=path,
                        is_ath=extreme_flags.get(m.isin, no_extreme)[0],
                        is_atl=extreme_flags.get(m.isin, no_extreme)[1])
                     for m in sig.rank_moves(moves)]
        alerts_mod.dispatch(payloads, cfg, offline=client.offline)

    return 0


if __name__ == "__main__":
    import sys

    raise SystemExit(run(force="--force" in sys.argv))
