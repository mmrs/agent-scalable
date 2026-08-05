"""Realized profit/loss report — an interactive HTML page for `./sc-agent report pnl`.

Every figure comes from `realized.compute` over your transaction history; the page
adds only presentation — a monthly/yearly toggle, a bars + cumulative-line chart,
and tables. Deterministic and offline: no web, no tokens.
"""

from __future__ import annotations

import html
import json
import subprocess
import webbrowser
from datetime import date, datetime
from pathlib import Path

from broker import mode as mode_mod
from engine import realized as realized_mod
from engine import transactions as tx_mod
from core.config import Config, load as load_config
from broker.sc_client import ScClient


def esc(v) -> str:
    return html.escape(str(v), quote=True)


def _money(v: float, cur: str) -> str:
    return f"{cur} {v:,.2f}"


def _signed(v: float, cur: str) -> str:
    css = "pos" if v >= 0 else "neg"
    return f'<span class="{css}">{v:+,.2f} {cur}</span>'


def _open_report(path: Path) -> None:
    try:
        win = subprocess.run(["wslpath", "-w", str(path)], capture_output=True, text=True, check=True)
        subprocess.run(["powershell.exe", "-NoProfile", "-Command",
                        f"Start-Process '{win.stdout.strip()}'"], check=False, capture_output=True)
    except (FileNotFoundError, subprocess.CalledProcessError):
        webbrowser.open(path.as_uri())


def build(cfg: Config | None = None, client: ScClient | None = None,
          *, open_browser: bool = False) -> Path:
    cfg = cfg or load_config()
    client = client or ScClient(cfg)
    status = mode_mod.detect(cfg, client)

    trades = tx_mod.fetch(cfg, client)
    rep = realized_mod.compute(trades, cfg.currency)
    cur = cfg.currency

    monthly = rep.by_period("month")
    yearly = rep.by_period("year")
    instruments = rep.by_instrument()

    total = rep.total
    total_css = "pos" if total >= 0 else "neg"
    wins = sum(1 for s in rep.sales if s.gain >= 0)
    losses = rep.realized_count - wins

    inst_rows = "".join(
        f'<tr><td>{esc(r["name"])}</td><td class="r">{r["qty"]:g}</td>'
        f'<td class="r">{_money(r["proceeds"], cur)}</td>'
        f'<td class="r">{_money(r["cost"], cur)}</td>'
        f'<td class="r">{_signed(r["gain"], cur)}</td></tr>'
        for r in instruments
    ) or '<tr><td colspan="5" class="dim">No completed sales in your history yet.</td></tr>'

    unmatched_note = ""
    if rep.unmatched:
        names = ", ".join(sorted({u.name for u in rep.unmatched}))
        unmatched_note = (
            f'<div class="warn">⚠️ {len(rep.unmatched)} sale(s) had no matching '
            f'buy in the history (transferred in, or older than the API exposes), so their '
            f'gain can\'t be computed and is excluded: {esc(names)}.</div>'
        )

    today = date.today()
    disclaimer = (
        f"Realized gains only — matched FIFO, fees included. Current holdings and their "
        f"unrealized P/L are deliberately excluded. Figures from the Scalable CLI "
        f"({status.session.value}). Not investment advice."
    )

    page = _TEMPLATE.format(
        title=esc(f"Realized P&L — {today:%d %B %Y}"),
        heading=esc(f"Realized P&L — {today:%d %B %Y}"),
        dateline=esc(f"{len(trades)} trades · {rep.realized_count} realized sales "
                     f"({wins} up, {losses} down) · generated {datetime.now():%H:%M}"),
        badges=status.html_badges(),
        total_css=total_css,
        total=f"{total:+,.2f} {cur}",
        total_label="net realized profit" if total >= 0 else "net realized loss",
        inst_rows=inst_rows,
        unmatched_note=unmatched_note,
        disclaimer=esc(disclaimer),
        data_json=json.dumps({"month": monthly, "year": yearly}),
        currency=esc(cur),
    )

    out_dir = cfg.path_for("report.output_dir")
    out_dir.mkdir(parents=True, exist_ok=True)
    path = out_dir / today.strftime(cfg.get("report.pnl_format"))
    path.write_text(page, encoding="utf-8")

    if open_browser and cfg.get("report.open_in_browser") and not status.offline:
        _open_report(path)
    return path


_TEMPLATE = """<!DOCTYPE html>
<html lang="en"><head><meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>{title}</title>
<style>
  :root {{ --bg:#f7f7f5; --card:#fff; --ink:#1a1a1a; --muted:#6b6b6b; --border:#e6e4df;
    --accent:#c1440e; --green:#1a7f37; --green-bg:#e9f7ee; --red:#cf222e; --red-bg:#fdeeee;
    --text:'Verdana','Geneva','Tahoma',sans-serif;
    --mono:'Consolas','SF Mono','Menlo','DejaVu Sans Mono','Roboto Mono',ui-monospace,monospace; }}
  * {{ box-sizing:border-box; }}
  body {{ margin:0; padding:40px 32px; background:var(--bg); color:var(--ink);
    font-family:var(--text); line-height:1.5; }}
  .wrap {{ max-width:960px; margin:0 auto; }}
  .kicker {{ font-family:var(--text); text-transform:uppercase;
    letter-spacing:.09em; font-size:12px; font-weight:700; color:var(--accent); }}
  h1 {{ font-size:34px; font-weight:700; margin:4px 0 6px; }}
  .dateline {{ color:var(--muted); font-size:14px; font-family:var(--text); }}
  .badges {{ margin:10px 0 22px; }}
  .card {{ background:var(--card); border:1px solid var(--border); border-radius:10px;
    padding:22px; margin-bottom:22px; }}
  .headline {{ font-family:var(--mono); font-size:40px; font-weight:700; letter-spacing:-.01em;
    font-variant-numeric:tabular-nums; }}
  .headline .lab {{ display:block; font-family:var(--text);
    font-size:12px; font-weight:700; text-transform:uppercase; letter-spacing:.06em;
    color:var(--muted); margin-bottom:4px; }}
  .pos {{ color:var(--green); }} .neg {{ color:var(--red); }}
  h2 {{ font-family:var(--text); font-size:13px; text-transform:uppercase;
    letter-spacing:.07em; color:var(--muted); font-weight:700; margin:0 0 14px; }}
  .toggle {{ float:right; margin-top:-4px; }}
  .tog {{ font-family:var(--text); font-size:12px; font-weight:700;
    border:1px solid var(--border); background:#faf9f7; color:var(--muted); padding:5px 12px;
    cursor:pointer; }}
  .tog:first-child {{ border-radius:6px 0 0 6px; }} .tog:last-child {{ border-radius:0 6px 6px 0; border-left:0; }}
  .tog.on {{ background:var(--accent); color:#fff; border-color:var(--accent); }}
  .range {{ font-family:var(--text); font-size:12px; color:var(--muted); margin:0 0 14px;
    display:flex; align-items:center; gap:10px; flex-wrap:wrap; }}
  .range label {{ display:inline-flex; align-items:center; gap:5px; }}
  .range input {{ font-family:var(--mono); font-size:12px; padding:3px 6px; color:var(--ink);
    border:1px solid var(--border); border-radius:6px; background:#faf9f7; }}
  #chart svg {{ width:100%; height:auto; display:block; }}
  #chart {{ position:relative; }}
  #chart .tip {{ position:absolute; pointer-events:none; z-index:3; opacity:0;
    transform:translate(-50%,-100%); transition:none; background:#1c1b19;
    color:#fff; font-family:var(--text); font-size:15px;
    line-height:1.5; padding:10px 14px; border-radius:9px; white-space:nowrap;
    box-shadow:0 6px 20px rgba(0,0,0,.28); }}
  #chart .tip b {{ font-weight:700; font-size:16px; }}
  #chart .tip .k {{ color:#b8b5ae; font-size:12px; }}
  #chart .tip .v {{ font-family:var(--mono); font-weight:600; font-variant-numeric:tabular-nums; }}
  .guide {{ stroke:#c9c6c0; stroke-width:1; stroke-dasharray:3 3; }}
  .hit {{ fill:transparent; cursor:crosshair; }}
  .hot {{ stroke:#fff; stroke-width:2; }}
  .grid {{ stroke:#f0efec; stroke-width:1; }}
  .zero {{ stroke:#d8d5cf; stroke-width:1.5; }}
  .bar-pos {{ fill:var(--green); opacity:.85; }} .bar-neg {{ fill:var(--red); opacity:.85; }}
  .gainarea {{ stroke:none; opacity:.14; }}
  .gainline {{ fill:none; stroke:var(--green); stroke-width:2.5;
    stroke-linejoin:round; stroke-linecap:round; }}
  .gaindot {{ stroke:#fff; stroke-width:1.5; }}
  .cumline {{ fill:none; stroke:var(--accent); stroke-width:2.5; }}
  .cumdot {{ fill:#fff; stroke:var(--accent); stroke-width:2; }}
  .ylab {{ font-family:var(--mono); font-size:14px; font-weight:500; fill:#57534e; text-anchor:end; }}
  .xlab {{ font-family:var(--mono); font-size:14px; font-weight:500; fill:#57534e; text-anchor:middle; }}
  .legend {{ font-family:var(--text); font-size:12px; color:var(--muted); margin-top:8px; }}
  .legend .sw {{ display:inline-block; width:11px; height:11px; border-radius:2px; vertical-align:-1px; margin:0 5px 0 14px; }}
  table {{ width:100%; border-collapse:collapse; }}
  th {{ font-family:var(--text); font-size:11px; text-transform:uppercase;
    letter-spacing:.05em; color:var(--muted); font-weight:700; text-align:right; padding:0 0 8px;
    border-bottom:1px solid var(--border); }}
  th:first-child {{ text-align:left; }}
  th.sort {{ cursor:pointer; user-select:none; white-space:nowrap; }}
  th.sort:hover {{ color:var(--accent); }}
  th.sort::after {{ content:"\\2195"; opacity:.35; margin-left:4px; font-size:9px; }}
  th.sort.asc::after {{ content:"\\2191"; opacity:.9; }}
  th.sort.desc::after {{ content:"\\2193"; opacity:.9; }}
  td {{ padding:9px 0; border-bottom:1px solid #f0efec; font-size:15px; text-align:right;
    font-family:var(--mono); font-variant-numeric:tabular-nums; }}
  td:first-child {{ text-align:left; font-family:var(--text); }}
  td.r {{ text-align:right; }} tr:last-child td {{ border-bottom:0; }}
  .dim {{ color:var(--muted); }}
  .warn {{ background:#fff8ec; border:1px solid #eaddc7; border-radius:8px; padding:11px 14px;
    font-size:13px; color:#7a5a1e; margin-bottom:22px; }}
  footer {{ font-family:var(--text); font-size:12px; color:var(--muted);
    border-top:1px solid var(--border); padding-top:14px; }}
</style></head>
<body><div class="wrap">
  <div class="kicker">Scalable Portfolio Agent</div>
  <h1>{heading}</h1>
  <div class="dateline">{dateline}</div>
  <div class="badges">{badges}</div>

  <section class="card">
    <div class="headline {total_css}"><span class="lab">{total_label}</span>{total}</div>
  </section>

  {unmatched_note}

  <section class="card">
    <div class="toggle">
      <button class="tog on" data-g="month" onclick="setGran('month')">Monthly</button>
      <button class="tog" data-g="year" onclick="setGran('year')">Yearly</button>
    </div>
    <h2>Realized P&amp;L over time</h2>
    <div class="range">
      <label>From <input type="month" id="from" onchange="onRange()"></label>
      <label>To <input type="month" id="to" onchange="onRange()"></label>
      <button class="tog" id="rangeAll" onclick="resetRange()">All</button>
    </div>
    <div id="chart"></div>
    <div class="legend"><span class="sw" style="background:var(--green)"></span>gain per period
      <span class="sw" style="background:var(--accent)"></span>cumulative</div>
  </section>

  <section class="card">
    <h2>By period</h2>
    <table class="sortable"><thead><tr>
      <th class="sort" data-type="text">Period</th>
      <th class="sort r" data-type="num">Realized</th>
      <th class="sort r" data-type="num">Cumulative</th></tr></thead>
      <tbody id="ptbody"></tbody></table>
  </section>

  <section class="card">
    <h2>By instrument (sold)</h2>
    <table class="sortable"><thead><tr>
      <th class="sort" data-type="text">Instrument</th>
      <th class="sort r" data-type="num">Qty</th>
      <th class="sort r" data-type="num">Proceeds</th>
      <th class="sort r" data-type="num">Cost</th>
      <th class="sort r" data-type="num">Realized</th></tr></thead>
      <tbody>{inst_rows}</tbody></table>
  </section>

  <footer>{disclaimer}</footer>
</div>
<script>
const DATA = {data_json};
const CUR = "{currency}";
let gran = "month";
let fromKey = "", toKey = "";
function addMonths(ym, delta){{
  let p=ym.split('-').map(Number); const t=(p[0]*12+(p[1]-1))+delta;
  return `${{Math.floor(t/12)}}-${{String(t%12+1).padStart(2,'0')}}`;
}}
function monthBound(key){{ return gran==="year" ? key.slice(0,4) : key; }}
function inRange(key){{
  if(fromKey && key < monthBound(fromKey)) return false;
  if(toKey && key > monthBound(toKey)) return false;
  return true;
}}
function defaultRange(){{
  const months=(DATA.month||[]).map(d=>d.key);
  if(!months.length){{ fromKey=toKey=""; return; }}
  toKey=months[months.length-1];
  const earliest=months[0];
  fromKey=addMonths(toKey,-23);
  if(fromKey<earliest) fromKey=earliest;
  document.getElementById('from').value=fromKey;
  document.getElementById('to').value=toKey;
}}
function onRange(){{
  fromKey=document.getElementById('from').value||"";
  toKey=document.getElementById('to').value||"";
  draw();
}}
function resetRange(){{
  fromKey=toKey="";
  document.getElementById('from').value="";
  document.getElementById('to').value="";
  draw();
}}
function fmt(v){{ return (v>=0?"+":"") + v.toLocaleString(undefined,{{minimumFractionDigits:2,maximumFractionDigits:2}}) + " " + CUR; }}
function draw(){{
  const data = (DATA[gran] || []).filter(d=>inRange(d.key));
  const W=860, H=360, ml=86, mr=18, mt=20, mb=54;
  const iw=W-ml-mr, ih=H-mt-mb, n=data.length;
  const chart=document.getElementById('chart');
  if(!n){{ chart.innerHTML='<p class="dim" style="font-family:var(--text)">No realized sales to chart yet.</p>'; document.getElementById('ptbody').innerHTML=''; return; }}
  const gains=data.map(d=>d.gain), cums=data.map(d=>d.cum);
  let lo=Math.min(0,...gains,...cums), hi=Math.max(0,...gains,...cums);
  if(lo===hi) hi=lo+1;
  const pad=(hi-lo)*0.08; lo-=pad; hi+=pad;
  const y=v=> mt + ih*(1-(v-lo)/(hi-lo));
  const xc=i=> ml + iw*((i+0.5)/n);
  const skip=Math.ceil(n/12);
  let s='';
  for(let t=0;t<=5;t++){{ const val=lo+(hi-lo)*t/5, yy=y(val);
    s+=`<line x1=${{ml}} y1=${{yy}} x2=${{W-mr}} y2=${{yy}} class="grid"/>`;
    s+=`<text x=${{ml-10}} y=${{yy+5}} class="ylab">${{Math.abs(val)>=1000 ? (val/1000).toLocaleString(undefined,{{maximumFractionDigits:1}})+'k' : Math.round(val).toLocaleString()}}</text>`; }}
  s+=`<line x1=${{ml}} y1=${{y(0)}} x2=${{W-mr}} y2=${{y(0)}} class="zero"/>`;
  const pts=data.map((d,i)=>[xc(i), y(d.gain)]);
  if(n>0){{
    const area=`${{ml}},${{y(0)}} `+pts.map(p=>p[0]+','+p[1]).join(' ')+` ${{xc(n-1)}},${{y(0)}}`;
    const col=data[data.length-1].gain>=0?'var(--green)':'var(--red)';
    s+=`<polygon points="${{area}}" class="gainarea" style="fill:${{col}}"/>`;
    s+=`<polyline points="${{pts.map(p=>p[0]+','+p[1]).join(' ')}}" class="gainline"/>`;
    data.forEach((d,i)=>{{ s+=`<circle cx=${{xc(i)}} cy=${{y(d.gain)}} r=3.5 class="gaindot" style="fill:${{d.gain>=0?'var(--green)':'var(--red)'}}"/>`; }});
  }}
  data.forEach((d,i)=>{{ if(i%skip===0) s+=`<text x=${{xc(i)}} y=${{H-mb+26}} class="xlab">${{d.key}}</text>`; }});
  s+=`<polyline points="${{data.map((d,i)=>xc(i)+','+y(d.cum)).join(' ')}}" class="cumline"/>`;
  data.forEach((d,i)=>{{ s+=`<circle cx=${{xc(i)}} cy=${{y(d.cum)}} r=3 class="cumdot"/>`; }});
  s+=`<line id="guide" class="guide" x1=0 y1=${{mt}} x2=0 y2=${{H-mb}} style="opacity:0"/>`;
  s+=`<circle id="hotG" r=5 class="hot" style="opacity:0"/>`;
  s+=`<circle id="hotC" r=5 class="hot" style="opacity:0"/>`;
  s+=`<rect class="hit" x=${{ml}} y=${{mt}} width=${{iw}} height=${{ih}} />`;
  chart.innerHTML=`<svg id="svg" viewBox="0 0 ${{W}} ${{H}}" preserveAspectRatio="xMidYMid meet">${{s}}</svg><div class="tip" id="tip"></div>`;
  const svg=document.getElementById('svg'), tip=document.getElementById('tip');
  const guide=document.getElementById('guide'), hotG=document.getElementById('hotG'), hotC=document.getElementById('hotC');
  function show(i){{
    const d=data[i], gx=xc(i);
    guide.setAttribute('x1',gx); guide.setAttribute('x2',gx); guide.style.opacity=1;
    hotG.setAttribute('cx',gx); hotG.setAttribute('cy',y(d.gain));
    hotG.style.stroke=d.gain>=0?'var(--green)':'var(--red)'; hotG.style.opacity=1;
    hotC.setAttribute('cx',gx); hotC.setAttribute('cy',y(d.cum));
    hotC.style.stroke='var(--accent)'; hotC.style.opacity=1;
    const r=svg.getBoundingClientRect();
    tip.style.left=(r.width*gx/W)+'px';
    tip.style.top=(r.height*(Math.min(y(d.gain),y(d.cum))-10)/H)+'px';
    tip.innerHTML=`<b>${{d.key}}</b><br><span class="k">gain</span> <span class="v">${{fmt(d.gain)}}</span><br><span class="k">cumulative</span> <span class="v">${{fmt(d.cum)}}</span>`;
    tip.style.opacity=1;
  }}
  function hide(){{ tip.style.opacity=0; guide.style.opacity=0; hotG.style.opacity=0; hotC.style.opacity=0; }}
  function at(ev){{
    const r=svg.getBoundingClientRect(), px=(ev.touches?ev.touches[0].clientX:ev.clientX)-r.left;
    const vx=px/r.width*W;
    let best=0,bd=1e9; for(let i=0;i<n;i++){{ const dd=Math.abs(xc(i)-vx); if(dd<bd){{bd=dd;best=i;}} }}
    show(best);
  }}
  const hit=svg.querySelector('.hit');
  hit.addEventListener('mouseenter',at); hit.addEventListener('mousemove',at); hit.addEventListener('mouseleave',hide);
  hit.addEventListener('touchstart',at); hit.addEventListener('touchmove',at);
  document.getElementById('ptbody').innerHTML = data.map(d=>
    `<tr><td>${{d.key}}</td><td class="r ${{d.gain>=0?'pos':'neg'}}">${{fmt(d.gain)}}</td>`+
    `<td class="r ${{d.cum>=0?'pos':'neg'}}">${{fmt(d.cum)}}</td></tr>`).join('');
  reapplySort(document.getElementById('ptbody').closest('table'));
}}
function setGran(g){{ gran=g; document.querySelectorAll('.toggle .tog').forEach(b=>b.classList.toggle('on', b.dataset.g===g)); draw(); }}

function cellNum(td){{
  const t=(td.textContent||"").replace(/[^0-9.\\-]/g,"");
  const v=parseFloat(t); return isNaN(v)?-Infinity:v;
}}
function sortTable(table, idx, type, dir){{
  const tb=table.tBodies[0];
  const rows=[...tb.rows].filter(r=>!r.querySelector('[colspan]'));
  if(rows.length<2 && !table.tBodies[0].querySelector('[colspan]')) {{}}
  rows.sort((a,b)=>{{
    if(type==="num") return (cellNum(a.cells[idx])-cellNum(b.cells[idx]))*dir;
    return a.cells[idx].textContent.localeCompare(b.cells[idx].textContent)*dir;
  }});
  rows.forEach(r=>tb.appendChild(r));
}}
function markHeader(table, idx, dir){{
  table.tHead.querySelectorAll('th.sort').forEach((th,i)=>{{
    th.classList.remove('asc','desc');
    if(i===idx) th.classList.add(dir>0?'asc':'desc');
  }});
}}
function wireSorting(){{
  document.querySelectorAll('table.sortable').forEach(table=>{{
    table.tHead.querySelectorAll('th.sort').forEach((th,idx)=>{{
      th.addEventListener('click',()=>{{
        const type=th.dataset.type||"text";
        const dir=th.classList.contains('asc')?-1:1;
        table._sort={{idx,type,dir}};
        sortTable(table,idx,type,dir);
        markHeader(table,idx,dir);
      }});
    }});
  }});
}}
function reapplySort(table){{
  if(table && table._sort){{
    const {{idx,type,dir}}=table._sort;
    sortTable(table,idx,type,dir);
    markHeader(table,idx,dir);
  }}
}}
function applyDefaultSorts(){{
  const tbls=[...document.querySelectorAll('table.sortable')];
  const period=document.getElementById('ptbody').closest('table');
  const inst=tbls.find(t=>t!==period);
  if(period) period._sort={{idx:0,type:"text",dir:-1}};       // by Period, descending (newest first)
  if(inst){{                                                   // by Realized, largest first
    const idx=inst.tHead.querySelectorAll('th.sort').length-1;
    inst._sort={{idx,type:"num",dir:-1}};
    reapplySort(inst);
  }}
}}

wireSorting();
applyDefaultSorts();
defaultRange();
draw();
</script>
</body></html>
"""
