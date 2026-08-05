"""Build the daily portfolio brief — deterministic HTML, no web, no tokens.

Every number comes from the verdict engine over the broker's own figures. The
`/portfolio-report` skill layers news and earnings dates on top; this module is
the numbers-only base that always renders, even offline.
"""

from __future__ import annotations

import html
import json
import re
import subprocess
import webbrowser
from datetime import date, datetime
from pathlib import Path
from typing import Sequence

from market import logos
from broker import mode as mode_mod
from engine import signals as sig
from broker import snapshot as snapshot_mod
from core.config import Config, load as load_config
from broker.sc_client import ScClient

TEMPLATE = "templates/report.html.tmpl"

# Verdict → (pill class, plain label).
_ADVICE = {
    "SELL": ("tag-SELL", "Consider taking profit"),
    "BUY": ("tag-BUY", "Consider averaging down"),
    "HOLD": ("tag-INFO", "Hold"),
}


def esc(value) -> str:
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


def logo_img(cfg: Config, isin: str, name: str, ticker: str | None = None,
             *, allow_fetch: bool = True, size: int = 30, cls: str = "logo") -> str:
    """An embedded, self-contained logo tag — never raises, never a broken image."""
    try:
        path = logos.resolve(cfg, isin, name, ticker, allow_fetch=allow_fetch)
        uri = logos.data_uri(path)
    except Exception:
        return ""
    return f'<img class="{cls}" src="{uri}" alt="" width="{size}" height="{size}">'


def load_narrative(cfg: Config) -> dict:
    """News + earnings dates written by the /portfolio-report skill.

    Purely additive: the skill supplies words and dates, never a number. If the
    file is absent or malformed, the report renders in full without it — a web
    lookup failing must never stop you seeing your own portfolio.

    Shape: {"generated_at": "...", "holdings": {ISIN: {"news": [{headline, source,
    url}], "last_earnings": "YYYY-MM-DD", "next_earnings": "YYYY-MM-DD"}}}.
    """
    path = cfg.data_dir / "narrative.json"
    if not path.exists():
        return {}
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (json.JSONDecodeError, OSError):
        return {}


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


def _distance_note(v: sig.Verdict) -> str:
    # Only the "how far to a trigger" hint on a HOLD; a fired SELL/BUY is explained
    # by its badge and headline already.
    if v.action != "HOLD" or v.distance_pct is None:
        return ""
    return f'<span class="dim">{v.distance_pct:.1f}% {esc(v.toward)}</span>'


def _verdict_body_html(v: sig.Verdict, cur: str) -> str:
    """The plain sentence, with the figures highlighted: bold prices, red/green P/L."""
    if v.pnl_pct is None or v.pnl_abs is None:
        return (f'You own <span class="amt">{v.quantity:g}</span> shares at '
                f'<span class="amt">{money(v.price, cur)}</span> — no cost basis reported.')
    verb = "up" if v.pnl_abs >= 0 else "down"
    css = "pos" if v.pnl_abs >= 0 else "neg"
    s = "s" if v.quantity != 1 else ""
    return (f'You own <span class="amt">{v.quantity:g}</span> share{s}, bought around '
            f'<span class="amt">{money(v.avg_cost, cur)}</span> — now '
            f'<span class="amt">{money(v.price, cur)}</span>, '
            f'<span class="pnl {css}">{verb} {abs(v.pnl_pct):.1f}% '
            f'({v.pnl_abs:+,.2f}&nbsp;{cur})</span>.')


def _verdict_why_html(v: sig.Verdict, cur: str) -> str:
    if v.action == "SELL":
        return (f'Past your {v.sell_pct:+g}% take-profit line — take-profit at '
                f'<span class="amt">{money(v.sell_at, cur)}</span>.')
    return (f'Past your {v.buy_pct:+g}% dip line — could average down; buy line at '
            f'<span class="amt">{money(v.buy_at, cur)}</span>.')


def section_actions(ctx, verdicts: Sequence[sig.Verdict], cfg: Config,
                    allow_fetch: bool = True) -> str:
    """Cards for the holdings that crossed a line — SELL and BUY, most money first."""
    acting = sig.rank([v for v in verdicts if v.action in ("SELL", "BUY") and not v.muted])
    cur = cfg.currency
    if not acting:
        body = ('<p class="unavailable">Nothing crossed a line. Every holding is '
                'within the range you set — hold.</p>')
    else:
        cards = []
        for v in acting:
            tag, label = _ADVICE[v.action]
            logo = logo_img(cfg, v.isin, v.name, v.ticker, allow_fetch=allow_fetch, size=40)
            cards.append(f"""
<article class="signal sig-{esc(v.action)}">
  <div class="sig-top">
    {logo}
    <span class="tag {tag}">{esc(label)}</span>
    <span class="sig-name">{esc(v.name)}</span>
    <span class="tick">{esc(v.ticker or '')}</span>
  </div>
  <p class="sig-body">{_verdict_body_html(v, cur)}</p>
  <p class="sig-why">{_verdict_why_html(v, cur)}</p>
</article>""")
        body = "".join(cards)
    return f"""
<section class="card">
  <h2 class="section-title">What to look at
    <span class="count">{len(acting)} of {len(verdicts)} holdings</span></h2>
  {body}
</section>"""


def _earnings(narrative: dict, isin: str) -> tuple[str, str]:
    e = narrative.get("holdings", {}).get(isin, {}) if narrative else {}
    return e.get("last_earnings") or "—", e.get("next_earnings") or "—"


def section_holdings(ctx, verdicts: Sequence[sig.Verdict], cfg: Config,
                     allow_fetch: bool = True, narrative: dict | None = None) -> str:
    cur = cfg.currency
    show_earnings = bool(narrative)   # only when the skill has supplied the dates
    rows = []
    for v in sig.rank(verdicts):
        h_logo = logo_img(cfg, v.isin, v.name, v.ticker, allow_fetch=allow_fetch)
        tag, label = _ADVICE.get(v.action, ("tag-INFO", v.action))
        verdict_cell = (f'<span class="tag {tag}">{esc(label)}</span> '
                        f'{_distance_note(v)}')
        earnings_cells = ""
        if show_earnings:
            last, nxt = _earnings(narrative, v.isin)
            earnings_cells = (f'<td class="r dim">{esc(last)}</td>'
                              f'<td class="r dim">{esc(nxt)}</td>')
        rows.append(f"""
    <tr class="{'hi' if v.action in ('SELL', 'BUY') and not v.muted else ''}">
      <td class="named">{h_logo}<span>{esc(v.name)} <span class="tick">{esc(v.ticker or '')}</span></span></td>
      <td class="r">{v.quantity:g}</td>
      <td class="r">{money(v.avg_cost, cur)}</td>
      <td class="r">{money(v.price, cur)}</td>
      <td class="r">{money_signed(v.pnl_abs, cur)} {pct(v.pnl_pct)}</td>
      {earnings_cells}
      <td>{verdict_cell}</td>
    </tr>""")
    earnings_headers = ('<th class="r">Last report</th><th class="r">Next report</th>'
                        if show_earnings else "")
    return f"""
<section class="card">
  <h2 class="section-title">Holdings <span class="count">{len(verdicts)} positions</span></h2>
  <div class="scroll"><table>
    <thead><tr><th>Position</th><th class="r">Qty</th><th class="r">Avg cost</th>
      <th class="r">Price</th><th class="r">Profit / loss</th>{earnings_headers}<th>Verdict</th></tr></thead>
    <tbody>{"".join(rows)}</tbody>
  </table></div>
  <div class="note">Green is profit, red is loss. SELL / BUY are the levels you set — not advice.</div>
</section>"""


def section_news(ctx, cfg: Config, narrative: dict, allow_fetch: bool = True) -> str:
    """One card per holding with recent news — only when the skill supplied it."""
    entries = narrative.get("holdings", {}) if narrative else {}
    held = {h.isin: h for h in ctx.holdings}
    cards = []
    for isin, h in held.items():
        items = entries.get(isin, {}).get("news") or []
        if not items:
            continue
        logo = logo_img(cfg, isin, h.name, h.ticker, allow_fetch=allow_fetch, size=28)
        bullets = "".join(
            f'<li>{esc(it.get("headline", ""))}'
            + (f' <a href="{esc(it["url"])}">{esc(it.get("source", "source"))}</a>'
               if it.get("url") else
               (f' <span class="dim">{esc(it["source"])}</span>' if it.get("source") else ""))
            + '</li>'
            for it in items
        )
        cards.append(f"""
<article class="signal">
  <div class="sig-top">{logo}<span class="sig-name">{esc(h.name)}</span>
    <span class="tick">{esc(h.ticker or '')}</span></div>
  <ul class="news">{bullets}</ul>
</article>""")
    if not cards:
        return ""
    return f"""
<section class="card">
  <h2 class="section-title">News &amp; what's changed <span class="count">{len(cards)} with news</span></h2>
  {"".join(cards)}
</section>"""


def section_watchlist(ctx, cfg: Config, allow_fetch: bool = True) -> str:
    if not cfg.get("report.watchlist_shown") or not ctx.watchlist:
        return ""
    cur = cfg.currency
    ordered = sorted(ctx.watchlist,
                     key=lambda w: (w.day_change_pct is None, w.day_change_pct or 0.0))
    rows = []
    for w in ordered:
        logo = logo_img(cfg, w.isin, w.name, w.ticker, allow_fetch=allow_fetch)
        rows.append(f"""
    <tr>
      <td class="named">{logo}<span>{esc(w.name)} <span class="tick">{esc(w.ticker or '')}</span></span></td>
      <td class="r">{money(w.price, cur)}</td>
      <td class="r">{pct(w.day_change_pct)}</td>
    </tr>""")
    return f"""
<section class="card">
  <h2 class="section-title">Watchlist <span class="count">{len(ctx.watchlist)} instruments</span></h2>
  <div class="scroll"><table>
    <thead><tr><th>Instrument</th><th class="r">Price</th><th class="r">Day</th></tr></thead>
    <tbody>{"".join(rows)}</tbody>
  </table></div>
</section>"""


# ── assembly ─────────────────────────────────────────────────────────────────

def open_report(path: Path) -> None:
    """Open an HTML report in the browser — WSL-aware (falls back to a plain
    `webbrowser.open` elsewhere). Public: reused by sc-agent's `report market`
    branch, not just this module's own `build()`."""
    try:
        win = subprocess.run(["wslpath", "-w", str(path)], capture_output=True, text=True, check=True)
        subprocess.run(["powershell.exe", "-NoProfile", "-Command",
                        f"Start-Process '{win.stdout.strip()}'"], check=False, capture_output=True)
    except (FileNotFoundError, subprocess.CalledProcessError):
        webbrowser.open(path.as_uri())


def build(cfg: Config | None = None, client: ScClient | None = None,
          *, open_browser: bool = False, as_of: date | None = None,
          with_narrative: bool = False) -> Path:
    cfg = cfg or load_config()
    client = client or ScClient(cfg)

    status = mode_mod.detect(cfg, client)
    snap = snapshot_mod.take(cfg, client, as_of=as_of)
    snapshot_mod.persist(snap, cfg)
    ctx = snap.context
    verdicts = sig.evaluate(ctx)
    narrative = load_narrative(cfg) if with_narrative else {}

    fetch = not status.offline
    body = "\n".join(filter(None, [
        section_snapshot(ctx, cfg),
        section_actions(ctx, verdicts, cfg, allow_fetch=fetch),
        section_holdings(ctx, verdicts, cfg, allow_fetch=fetch, narrative=narrative),
        section_news(ctx, cfg, narrative, allow_fetch=fetch) if narrative else "",
        section_watchlist(ctx, cfg, allow_fetch=fetch),
    ]))

    today = as_of or date.today()
    disclaimer = (
        f"The agent ran in {status.agent.value} mode against a "
        f"{status.session.value} CLI session and cannot place or cancel orders. "
        f"Verdicts are mechanical thresholds over your own average cost — not "
        f"investment advice. Figures from the Scalable CLI at {snap.taken_at:%H:%M}. "
    )
    if status.offline:
        disclaimer += ("<strong>This run used sample fixtures, not your real "
                       "portfolio.</strong> ")
    if snap.issues:
        disclaimer += f"{len(snap.issues)} holding(s) had no price and were excluded. "

    template = (cfg.project_root / TEMPLATE).read_text(encoding="utf-8")
    page = (template
            .replace("{{TITLE}}", esc(f"Portfolio Brief — {today:%d %B %Y}"))
            .replace("{{HEADING}}", esc(f"Portfolio Brief — {today:%d %B %Y}"))
            .replace("{{DATELINE}}", esc(
                f"{today:%A, %d %B %Y} · generated {snap.taken_at:%H:%M} · "
                f"{snap.calls} CLI calls · {len(ctx.holdings)} holdings"
                + (f" · news as of {narrative['generated_at']}"
                   if narrative.get("generated_at") else "")))
            .replace("{{BADGES}}", status.html_badges())
            .replace("{{BODY}}", body)
            .replace("{{DISCLAIMER}}", disclaimer))

    out_dir = cfg.path_for("report.output_dir")
    out_dir.mkdir(parents=True, exist_ok=True)
    path = out_dir / today.strftime(cfg.get("report.filename_format"))
    path.write_text(page, encoding="utf-8")

    write_index(cfg, out_dir)

    if open_browser and cfg.get("report.open_in_browser") and not status.offline:
        open_report(path)
    return path


def _format_to_glob(fmt: str) -> str:
    """A `report.*_format` strftime pattern, as a glob matching any date it
    could have produced — a run of consecutive `%X` directives collapses to
    one `*` (so "%Y%m%d - X.html" becomes "* - X.html", not "***  - X.html")."""
    return re.sub(r"(%[A-Za-z])+", "*", fmt)


def latest_report(cfg: Config, format_key: str) -> Path | None:
    """The newest file under report.output_dir matching a `report.<x>_format`
    pattern — the one place "what's the latest report of type X" is answered,
    so the archive index, the CLI fleet view, and the market-report generator
    all agree on the same file instead of each hardcoding their own glob."""
    out_dir = cfg.path_for("report.output_dir")
    if not out_dir.exists():
        return None
    matches = sorted(out_dir.glob(_format_to_glob(str(cfg.get(format_key)))), reverse=True)
    return matches[0] if matches else None


def write_index(cfg: Config, out_dir: Path) -> Path:
    """A browsable archive so output/ stays navigable as briefs accumulate."""
    briefs = sorted(out_dir.glob(_format_to_glob(str(cfg.get("report.filename_format")))),
                    reverse=True)
    market = sorted(out_dir.glob(_format_to_glob(str(cfg.get("report.market_report_format")))),
                    reverse=True)
    items = "\n".join(
        f'    <li><a href="{esc(p.name)}">{esc(p.stem)}</a> '
        f'<span class="dim">{datetime.fromtimestamp(p.stat().st_mtime):%d.%m.%Y %H:%M}</span></li>'
        for p in briefs
    )
    market_items = "\n".join(
        f'    <li><a href="{esc(p.name)}">{esc(p.stem)}</a></li>' for p in market[:30]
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
  <h1>Briefs &amp; reports</h1>
  <h2>Portfolio briefs</h2>
  <ul>
{items or '    <li class="dim">None yet.</li>'}
  </ul>
  <h2>Market reports</h2>
  <ul>
{market_items or '    <li class="dim">None yet.</li>'}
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
