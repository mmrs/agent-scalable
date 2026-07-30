"""Build the daily HTML brief.

Every number here comes from the signal engine. The optional narrative layer
(`data/narrative.json`, written by the daily-brief skill) may add prose, news
and market context around those numbers, but it never supplies or restates one:
if the narrative file is absent or incomplete, the brief still renders in full
with those sections marked unavailable. A market-data outage must not be able
to stop you seeing your own portfolio.
"""

from __future__ import annotations

import html
import json
import subprocess
from dataclasses import dataclass
from datetime import date, datetime
from pathlib import Path
from typing import Any, Sequence

import mode as mode_mod
import signals as sig
import snapshot as snapshot_mod
import state as state_mod
import transactions as tx_mod
from config import Config, load as load_config
from sc_client import ScClient

TEMPLATE = "templates/report.html.tmpl"


def esc(value: Any) -> str:
    return html.escape(str(value), quote=True)


def money(value: float | None, currency: str) -> str:
    return "—" if value is None else f"{currency}&nbsp;{value:,.2f}"


def pct(value: float | None, places: int = 2) -> str:
    if value is None:
        return "—"
    css = "pos" if value >= 0 else "neg"
    return f'<span class="{css}">{value:+.{places}f}%</span>'


def money_signed(value: float | None, currency: str) -> str:
    if value is None:
        return "—"
    css = "pos" if value >= 0 else "neg"
    return f'<span class="{css}">{value:+,.2f}&nbsp;{currency}</span>'


@dataclass
class Narrative:
    """Optional prose written by the daily-brief skill."""

    body: dict

    @classmethod
    def load(cls, path: Path) -> Narrative:
        if not path.exists():
            return cls({})
        try:
            return cls(json.loads(path.read_text(encoding="utf-8")))
        except json.JSONDecodeError:
            return cls({})

    @property
    def present(self) -> bool:
        return bool(self.body)

    def for_signal(self, signal: sig.Signal) -> str | None:
        entries = self.body.get("signals", {})
        return entries.get(signal.lot_id or "") or entries.get(signal.isin) or None

    def section(self, name: str) -> Any:
        return self.body.get(name)

    @property
    def generated_at(self) -> str | None:
        return self.body.get("generated_at")


# ── sections ─────────────────────────────────────────────────────────────────

def section_snapshot(ctx, cfg: Config) -> str:
    pf, cur = ctx.portfolio, cfg.currency
    cash_pct = ((pf.cash or 0.0) / pf.total_value * 100.0) if pf.total_value else None
    stats = [
        ("Portfolio value", money(pf.total_value, cur), ""),
        ("Day change", pct(pf.day_change_pct),
         f"<em>{money_signed(pf.day_change_abs, cur)}</em>"),
        ("Unrealised P/L", money_signed(pf.unrealized_abs, cur),
         f"<em>{pct(pf.unrealized_pct)}</em>"),
        ("Cash", money(pf.cash, cur),
         f"<em>({cash_pct:.1f}%)</em>" if cash_pct is not None else ""),
    ]
    cells = "\n".join(
        f'  <div class="stat"><span class="stat-l">{esc(label)}</span>'
        f'<span class="stat-v">{value} {extra}</span></div>'
        for label, value, extra in stats
    )
    return f'<section class="strip">\n{cells}\n</section>'


def render_evidence(signal: sig.Signal, cfg: Config) -> str:
    cur = cfg.currency
    money_keys = {"entry", "now", "trigger_price", "avg_cost", "high", "fast", "slow",
                  "lot_value", "value", "portfolio_total", "cash", "gain_abs",
                  "unrealized_abs"}
    pct_keys = {"gain_pct", "unrealized_pct", "day_change_pct", "off_high_pct",
                "weight_pct", "cash_pct", "spread_pct", "milestone", "step"}
    parts = []
    for key, value in signal.evidence.items():
        if value is None or key == "held":
            continue
        label = key.replace("_", " ")
        if isinstance(value, (int, float)) and not isinstance(value, bool):
            if key in money_keys:
                text = money(float(value), cur)
            elif key in pct_keys:
                text = f"{float(value):+.2f}%"
            elif key == "quantity":
                text = f"{value:g}"
            else:
                text = f"{value:g}" if isinstance(value, float) else str(value)
        else:
            text = esc(value)
        parts.append(f"<span><em>{esc(label)}</em>{text}</span>")
    if signal.needs and not signal.fired:
        parts.append(f"<span><em>needs</em>{esc(signal.needs)}</span>")
    return f'<div class="evidence">{"".join(parts)}</div>' if parts else ""


def section_signals(signals: Sequence[sig.Signal], suppressed: Sequence[sig.Signal],
                    narrative: Narrative, cfg: Config) -> str:
    ranked = sig.rank(sig.collapse(signals))
    blocks = []
    for s in ranked:
        scope = (f'<span class="scope">lot <code>{esc(s.lot_id)}</code></span>'
                 if s.lot_id else f'<span class="scope">{esc(s.scope.lower())}</span>')
        prose = narrative.for_signal(s)
        narrative_html = (
            f'<p class="narrative"><span class="narrative-label">Context</span>'
            f'{esc(prose)}</p>' if prose else ""
        )
        blocks.append(f"""
<article class="signal sig-{esc(s.action)}">
  <div class="sig-top">
    <span class="tag tag-{esc(s.action)}">{esc(s.action)}</span>
    <span class="sig-name">{esc(s.name)}</span>
    <span class="tick">{esc(s.ticker or '')}</span>
    {scope}
    <span class="rule">rule <code>{esc(s.rule)}</code> · {esc(s.threshold_label())}</span>
  </div>
  <p class="sig-body">{esc(s.headline)}</p>
  {render_evidence(s, cfg)}
  {narrative_html}
</article>""")

    muted = ""
    if suppressed:
        items = "; ".join(
            f"<code>{esc(s.rule)}</code> on {esc(s.subject)} "
            f"({esc(s.suppressed_reason or 'muted in agent.toml')})"
            for s in suppressed
        )
        muted = (f'<div class="muted-note"><strong>{len(suppressed)} suppressed</strong> '
                 f'— {items}. These would otherwise be firing.</div>')

    if not blocks:
        body = ('<p class="unavailable">Nothing is firing. Every rule was evaluated '
                'and none crossed its threshold.</p>')
    else:
        body = "".join(blocks)

    return f"""
<section class="card">
  <h2 class="section-title">Signals
    <span class="count">{len(ranked)} firing · {len(suppressed)} suppressed</span></h2>
  {body}
  {muted}
</section>"""


def section_activity(snap, cfg: Config) -> str:
    cur = cfg.currency
    trades = [t for t in snap.sync.new if t.kind in {"buy", "sell"}]
    others = [t for t in snap.sync.new if t.kind not in {"buy", "sell"}]
    ledger = snap.ledger

    rows = []
    for tx in trades:
        lot = next((l for l in ledger.lots if l.tx_id == tx.tx_id), None)
        detail = ""
        if lot:
            gain_rule = cfg.rule("lot_gain", tx.isin or "")
            loss_rule = cfg.rule("lot_loss", tx.isin or "")
            up = lot.price * (1 + float(gain_rule.get("threshold_pct")) / 100.0)
            down = lot.price * (1 + float(loss_rule.get("threshold_pct")) / 100.0)
            detail = (f'Tracked as lot <code>{esc(lot.lot_id)}</code>. '
                      f'Take-profit trigger {money(up, cur)}, '
                      f'stop-loss {money(down, cur)}.')
        rows.append(f"""
  <div class="activity">
    <span class="tag tag-NEW">MANUAL {esc(tx.kind.upper())}</span>
    <div><strong>{esc(tx_mod.describe(tx, currency=cur, date_format=cfg.date_format))}</strong>
      <div class="sub">{detail}</div></div>
  </div>""")

    for tx in others:
        rows.append(f"""
  <div class="activity">
    <span class="tag tag-INFO">{esc(tx.kind.upper())}</span>
    <div>{esc(tx_mod.describe(tx, currency=cur, date_format=cfg.date_format))}
      <div class="sub">Recorded, not alerted.</div></div>
  </div>""")

    if not rows:
        rows.append('<p class="unavailable">No new transactions since the last sync.</p>')

    if snap.reconciliation:
        checks = "".join(
            f'<div class="warn-note">⚠️ {esc(i.message)}</div>' for i in snap.reconciliation)
    else:
        checks = (f'<div class="ok-note">✓ Reconciliation OK — lot quantities match '
                  f'broker holdings for all {len(snap.holdings)} positions.</div>')

    return f"""
<section class="card">
  <h2 class="section-title">Recent activity
    <span class="count">detected since the last sync</span></h2>
  {"".join(rows)}
  {checks}
</section>"""


def section_holdings(ctx, signals: Sequence[sig.Signal], cfg: Config) -> str:
    cur = cfg.currency
    flagged = {s.isin for s in signals}
    rows = []
    for h in sorted(ctx.holdings, key=lambda x: -(x.value or 0)):
        weight = ctx.weight(h)
        rows.append(f"""
    <tr class="{'hi' if h.isin in flagged else ''}">
      <td>{esc(h.name)} <span class="tick">{esc(h.ticker or '')}</span></td>
      <td class="r">{h.quantity:g}</td>
      <td class="r">{money(h.avg_cost, cur)}</td>
      <td class="r">{money(h.price, cur)}</td>
      <td class="r">{pct(h.day_change_pct)}</td>
      <td class="r">{money(h.value, cur)}</td>
      <td class="r">{f'{weight:.1f}%' if weight is not None else '—'}</td>
      <td class="r">{money_signed(h.unrealized_abs, cur)}</td>
      <td class="r">{len(ctx.ledger.open_lots(h.isin))}</td>
    </tr>""")
    return f"""
<section class="card">
  <h2 class="section-title">Holdings <span class="count">{len(ctx.holdings)} positions</span></h2>
  <div class="scroll"><table>
    <thead><tr><th>Position</th><th class="r">Qty</th><th class="r">Avg cost</th>
      <th class="r">Price</th><th class="r">Day</th><th class="r">Value</th>
      <th class="r">Weight</th><th class="r">Unrealised</th><th class="r">Lots</th></tr></thead>
    <tbody>{"".join(rows)}</tbody>
  </table></div>
  <div class="note">Highlighted rows have a firing signal.</div>
</section>"""


def section_lots(ctx, signals: Sequence[sig.Signal], cfg: Config) -> str:
    shown = cfg.get("report.lots_shown")
    if shown == "none":
        return ""
    cur = cfg.currency
    fired = {(s.isin, s.lot_id): s for s in signals if s.lot_id}
    distances = {
        (s.isin, s.lot_id): s for s in
        [x for x in signals if x.rule == "lot_gain" and x.lot_id]
    }

    rows, total_lots = [], 0
    for h in sorted(ctx.holdings, key=lambda x: -(x.value or 0)):
        views = ctx.ledger.views(h.isin, h.price, ctx.as_of)
        total_lots += len(views)
        signalling = any((h.isin, v.lot.lot_id) in fired for v in views)
        if shown == "signalling" and not signalling:
            continue
        for v in sorted(views, key=lambda x: -x.gain_pct):
            signal = fired.get((h.isin, v.lot.lot_id))
            if signal:
                status = f'<span class="tag tag-{esc(signal.action)}">{esc(signal.action)}</span>'
            else:
                near = distances.get((h.isin, v.lot.lot_id))
                status = (f'<span class="dim">— {abs(near.distance):.1f} pts to trigger</span>'
                          if near and near.distance is not None else "")
            rows.append(f"""
    <tr class="{'hi' if signal else ''}">
      <td><code>{esc(v.lot.lot_id)}</code></td>
      <td>{esc(v.lot.when.strftime(cfg.date_format))}</td>
      <td>{esc(h.ticker or h.name[:14])}</td>
      <td class="r">{v.lot.qty_open:g}</td>
      <td class="r">{money(v.lot.price, cur)}</td>
      <td class="r">{money(v.price, cur)}</td>
      <td class="r">{pct(v.gain_pct)}</td>
      <td class="r">{money_signed(v.gain_abs, cur)}</td>
      <td class="r">{v.days_held}d</td>
      <td>{status}</td>
    </tr>""")

    if not rows:
        return ""
    label = "signalling positions" if shown == "signalling" else "all positions"
    return f"""
<section class="card">
  <h2 class="section-title">Open lots
    <span class="count">{total_lots} total · showing {esc(label)}</span></h2>
  <div class="scroll"><table>
    <thead><tr><th>Lot</th><th>Bought</th><th>Instrument</th><th class="r">Qty open</th>
      <th class="r">Entry</th><th class="r">Now</th><th class="r">Gain</th>
      <th class="r">Value</th><th class="r">Held</th><th>Status</th></tr></thead>
    <tbody>{"".join(rows)}</tbody>
  </table></div>
</section>"""


def section_watchlist(ctx, signals: Sequence[sig.Signal], cfg: Config) -> str:
    if not cfg.get("report.watchlist_shown") or not ctx.watchlist:
        return ""
    cur = cfg.currency
    fired = {s.isin: s for s in signals}
    drawdowns = {s.isin: s for s in signals if s.rule == "drawdown"}
    by_isin: dict[str, sig.Signal] = {}
    for s in signals:
        if s.rule == "drawdown":
            by_isin[s.isin] = s

    rows = []
    for w in ctx.watchlist:
        signal = fired.get(w.isin)
        off = by_isin.get(w.isin)
        status = (f'<span class="tag tag-{esc(signal.action)}">{esc(signal.action)}</span> '
                  f'<span class="dim">{esc(signal.rule)}</span>' if signal
                  else '<span class="dim">—</span>')
        rows.append(f"""
    <tr class="{'hi' if signal else ''}">
      <td>{esc(w.name)} <span class="tick">{esc(w.ticker or '')}</span></td>
      <td class="r">{money(w.price, cur)}</td>
      <td class="r">{pct(w.day_change_pct)}</td>
      <td class="r">{pct(-off.value) if off and off.value is not None else '—'}</td>
      <td>{status}</td>
    </tr>""")
    return f"""
<section class="card">
  <h2 class="section-title">Watchlist <span class="count">{len(ctx.watchlist)} instruments</span></h2>
  <div class="scroll"><table>
    <thead><tr><th>Instrument</th><th class="r">Price</th><th class="r">Day</th>
      <th class="r">Off 3m high</th><th>Signal</th></tr></thead>
    <tbody>{"".join(rows)}</tbody>
  </table></div>
</section>"""


def section_market(narrative: Narrative, cfg: Config) -> str:
    if not cfg.get("report.market_context"):
        return ""
    indices = narrative.section("indices")
    commentary = narrative.section("market_commentary")

    if not indices and not commentary:
        return """
<section class="card">
  <h2 class="section-title">Market context <span class="count">web research</span></h2>
  <p class="unavailable">Not available — this section is written by the daily-brief
  skill from web research, and no narrative was generated for this run.
  Portfolio figures above are unaffected.</p>
</section>"""

    table_html = ""
    if indices:
        rows = "".join(
            f'<tr><td>{esc(i.get("name", "?"))}</td>'
            f'<td class="r">{esc(i.get("level", "—"))}</td>'
            f'<td class="r">{pct(i.get("change_pct"))}</td></tr>'
            for i in indices
        )
        table_html = (f'<div class="scroll"><table><thead><tr><th>Index</th>'
                      f'<th class="r">Level</th><th class="r">Change</th></tr></thead>'
                      f'<tbody>{rows}</tbody></table></div>')

    prose = ""
    for item in (commentary or []):
        sources = item.get("sources") or []
        source_html = (f'<span class="source">Sources: {esc(", ".join(sources))}</span>'
                       if sources else "")
        prose += (f'<p class="body"><strong>{esc(item.get("headline", ""))}</strong> '
                  f'{esc(item.get("body", ""))}{source_html}</p>')

    return f"""
<section class="card">
  <h2 class="section-title">Market context
    <span class="count">web research — not from Scalable</span></h2>
  {table_html}
  {'<h3 class="sub">Why your portfolio moved</h3>' if prose else ''}
  {prose}
</section>"""


def section_earnings(narrative: Narrative, cfg: Config) -> str:
    if not cfg.get("report.earnings_calendar"):
        return ""
    entries = narrative.section("earnings")
    if not entries:
        return """
<section class="card">
  <h2 class="section-title">Upcoming earnings <span class="count">web research</span></h2>
  <p class="unavailable">Not available — earnings dates come from web research and no
  narrative was generated for this run.</p>
</section>"""
    rows = "".join(
        f'<tr><td>{esc(e.get("date", ""))}</td><td>{esc(e.get("name", ""))} '
        f'<span class="tick">{esc(e.get("ticker", ""))}</span></td>'
        f'<td>{esc(e.get("when", ""))}</td></tr>'
        for e in entries
    )
    return f"""
<section class="card">
  <h2 class="section-title">Upcoming earnings
    <span class="count">your positions &amp; watchlist</span></h2>
  <div class="scroll"><table>
    <thead><tr><th>Date</th><th>Instrument</th><th>Session</th></tr></thead>
    <tbody>{rows}</tbody></table></div>
</section>"""


# ── assembly ─────────────────────────────────────────────────────────────────

def build(cfg: Config | None = None, client: ScClient | None = None,
          *, open_browser: bool = False, as_of: date | None = None) -> Path:
    cfg = cfg or load_config()
    client = client or ScClient(cfg)

    status = mode_mod.detect(cfg, client)
    snap = snapshot_mod.take(cfg, client, with_charts=True, as_of=as_of)
    signals = sig.evaluate(snap.context)
    snapshot_mod.persist(snap, cfg)

    st = state_mod.State(cfg.data_dir / "state.json")
    sig.apply_cooldowns(signals, st, cfg)
    st.save()

    firing = [s for s in signals if s.fired and not s.suppressed]
    if cfg.get("report.signals_shown") == "actionable":
        firing = [s for s in firing if s.action != "INFO"]
    # Only list a suppressed rule if it would actually have fired — a muted rule
    # that was nowhere near its threshold is not worth a line in the brief.
    suppressed = [s for s in signals if s.suppressed and s.value is not None
                  and s.threshold is not None
                  and sig._fires(s.value, s.threshold, s.direction)]

    narrative = Narrative.load(cfg.data_dir / "narrative.json")
    ctx = snap.context

    body = "\n".join(filter(None, [
        section_snapshot(ctx, cfg),
        section_signals(firing, suppressed, narrative, cfg),
        section_activity(snap, cfg),
        section_holdings(ctx, firing, cfg),
        section_lots(ctx, firing, cfg),
        section_watchlist(ctx, firing, cfg),
        section_market(narrative, cfg),
        section_earnings(narrative, cfg),
    ]))

    today = as_of or date.today()
    disclaimer = (
        f"The agent ran in {status.agent.value} mode against a "
        f"{status.session.value} CLI session and cannot place or cancel orders. "
        f"Signals are mechanical threshold rules over your own position data — "
        f"not investment advice. Portfolio figures from the Scalable CLI at "
        f"{snap.taken_at:%H:%M}. "
    )
    if status.offline:
        disclaimer += ("<strong>This run used sample fixtures, not your real "
                       "portfolio.</strong> ")
    if not narrative.present:
        disclaimer += ("Market context and earnings sections were not generated for "
                       "this run. ")

    template = (cfg.project_root / TEMPLATE).read_text(encoding="utf-8")
    page = (template
            .replace("{{TITLE}}", esc(f"Portfolio Brief — {today:%d %B %Y}"))
            .replace("{{HEADING}}", esc(f"Portfolio Brief — {today:%d %B %Y}"))
            .replace("{{DATELINE}}", esc(
                f"{today:%A, %d %B %Y} · generated {snap.taken_at:%H:%M} · "
                f"{snap.calls} CLI calls · {len(ctx.ledger.open_lots())} open lots"))
            .replace("{{BADGES}}", status.html_badges())
            .replace("{{BODY}}", body)
            .replace("{{DISCLAIMER}}", disclaimer))

    out_dir = cfg.path_for("report.output_dir")
    out_dir.mkdir(parents=True, exist_ok=True)
    path = out_dir / today.strftime(cfg.get("report.filename_format"))
    path.write_text(page, encoding="utf-8")

    write_index(cfg, out_dir)

    if open_browser and cfg.get("report.open_in_browser") and not status.offline:
        subprocess.run(["open", str(path)], check=False, capture_output=True)
    return path


def write_index(cfg: Config, out_dir: Path) -> Path:
    """A browsable archive so output/ stays navigable as briefs accumulate."""
    briefs = sorted(out_dir.glob("*Portfolio Brief.html"), reverse=True)
    items = "\n".join(
        f'    <li><a href="{esc(p.name)}">{esc(p.stem)}</a> '
        f'<span class="dim">{datetime.fromtimestamp(p.stat().st_mtime):%d.%m.%Y %H:%M}</span></li>'
        for p in briefs
    )
    alerts_dir = cfg.path_for("report.alerts_dir")
    alerts = sorted(alerts_dir.glob("*.md"), reverse=True) if alerts_dir.exists() else []
    alert_items = "\n".join(
        f'    <li><a href="alerts/{esc(p.name)}">{esc(p.stem)}</a></li>' for p in alerts[:30]
    )
    page = f"""<!DOCTYPE html>
<html lang="en"><head><meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Portfolio Briefs</title>
<style>
 body {{ font-family: Georgia, serif; background:#f7f7f5; color:#1a1a1a;
        margin:0; padding:40px 32px; }}
 .wrap {{ max-width:820px; margin:0 auto; }}
 h1 {{ font-weight:400; font-size:34px; margin:0 0 6px; }}
 .kicker {{ font-family:-apple-system,sans-serif; text-transform:uppercase;
           letter-spacing:.08em; font-size:12px; font-weight:700; color:#c1440e; }}
 h2 {{ font-family:-apple-system,sans-serif; font-size:12px; text-transform:uppercase;
      letter-spacing:.07em; color:#6b6b6b; margin:32px 0 10px; }}
 ul {{ list-style:none; padding:0; margin:0; }}
 li {{ padding:10px 0; border-bottom:1px solid #e6e4df; font-size:15px; }}
 a {{ color:#1a1a1a; text-decoration:none; }}
 a:hover {{ color:#c1440e; }}
 .dim {{ color:#6b6b6b; font-size:12px; font-family:-apple-system,sans-serif; }}
</style></head>
<body><div class="wrap">
  <div class="kicker">Scalable Portfolio Agent</div>
  <h1>Briefs &amp; alerts</h1>
  <h2>Daily briefs</h2>
  <ul>
{items or '    <li class="dim">None yet.</li>'}
  </ul>
  <h2>Alert log</h2>
  <ul>
{alert_items or '    <li class="dim">None yet.</li>'}
  </ul>
</div></body></html>
"""
    path = out_dir / "index.html"
    path.write_text(page, encoding="utf-8")
    return path


if __name__ == "__main__":
    print(build(open_browser=False))
