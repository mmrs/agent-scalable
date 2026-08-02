# Redesign — Simplify to a Position-Level Monitor

## Context

The agent grew a heavy engine — a FIFO **lot ledger**, a **transaction sync**, a
**chart/series cache**, and **10 signal rules** (lot_gain, lot_loss, lot_milestone,
take_profit, stop_loss, move, drawdown, sma_cross, concentration, cash_drag). The
actual need is much smaller: watch each holding at its **blended average price** and
say **SELL / BUY-more / HOLD**, alert when profit crosses a line, and produce two
HTML reports (a portfolio brief and a market brief). The broker's `holdings` call
already returns the average cost per position, so most of that machinery is
unnecessary. This redesign deletes it.

Decisions locked with the user:
1. **Engine:** position-level only. Retire the lot ledger and the multi-rule engine.
2. **Reports:** Claude *skills* do the web research (news, earnings, market); the
   deterministic `./sc-agent report` stays as the no-web, zero-token numbers report.
   Two dated files in `output/`.
3. **Price alerts:** enable Scalable `broker price-alerts add` (create), keep
   `remove` denied. The `[safety]` edit is the user's to make by hand.

Unchanged by request: folder structure, the allow-list mechanism/design, **no
buy/sell trading ever**, WhatsApp security posture.

## New shape

**Deterministic core (Python, no web, no tokens)**
- `snapshot` → holdings + watchlist + cash, straight from the broker (avg cost
  included). No charts, no tx sync, no lots.
- `verdict` → per holding, from blended P/L: `SELL` if profit ≥ `sell_profit_pct`,
  `BUY` if loss ≤ `buy_dip_pct`, else `HOLD`; carries distance-to-sell.
- `report` → dated HTML brief (holdings + watchlist), logos, sortable tables.
- `monitor` → each cycle, alert holdings whose profit crosses the sell line;
  start/stop via launchd. Reuses the existing `alerts.py` channel seam unchanged.

**Claude skills (words + live web data)**
- `/portfolio-report` — runs the deterministic snapshot, then enriches each holding
  with **recent news** and **last/next earnings (financial report) dates** via
  WebSearch, and renders the enriched brief.
- `/market-report` — the standalone market brief (indices incl. SOX, "What's Moving
  Markets", "Watchlist News", sentiment, upcoming earnings) in the specified
  two-column style, saved as `output/YYYYMMDD - Daily Stock Report.html`. Watchlist =
  the live Scalable holdings + watchlist read from the snapshot. Shares via
  `SendUserFile` (no `mcp__cowork__*` here).

## What gets deleted vs. kept

**Delete** (with tests): `scripts/lots.py`, `scripts/transactions.py`, chart/series
code in `scripts/snapshot.py`, the SMA/drawdown/cross/concentration/cash_drag/
milestone/move logic in `scripts/signals.py`, `scripts/scheduler.py`? (keep — it's
the monitor on/off), `backfill`/`activity`/`lots`/`why`(heavy) commands in `sc-agent`,
and the corresponding fixtures/tests. `logos.py` **stays**.

**Rewrite small:** `scripts/signals.py` → a single `evaluate(holdings, cfg) →
[Verdict]` (SELL/BUY/HOLD + distance). `scripts/snapshot.py` → holdings/watchlist/
cash only. `scripts/render_report.py` → drop the lots/multi-rule sections; holdings
table already matches the spec (logo, name, qty, avg, price, P/L €, P/L %, verdict +
distance); watchlist stays informational. `scripts/plain.py` → position verdicts.
`scripts/monitor.py` → build alerts from verdicts (SELL crossings) + keep dispatch.
`config.py` → validation for the new `[verdict]` block instead of `[rules.*]`.

**Keep as-is:** `alerts.py` (macOS + WhatsApp), `secrets.toml` mechanism,
`sc_client.py` (allow-list), `mode.py`, `term.py`, `logos.py`, `session.py`,
`state.py` (cooldown, simplified keys), the block-trading hook, `CLAUDE.md`.

## New config (`config/agent.toml`)

Replace the whole `[rules.*]` section with:
```toml
[verdict]
sell_profit_pct = 10.0    # holding up ≥ this  → SELL (consider taking profit)
buy_dip_pct     = -15.0   # holding down ≤ this → BUY more (averaging down)
min_abs_gain    = 50.0    # ignore trivial € amounts
cooldown_hours  = 24
# else → HOLD
```
Per-instrument overrides keep working via `[[instrument]]` (e.g.
`verdict.sell_profit_pct = 25.0`). `[monitor]` loses the chart keys; `[report]` keeps
logos, drops `lots_shown`. `[alerts]` unchanged. `[safety]` untouched by me.

## Price alerts (Scalable) — your edit

To allow create-only, **you** change `[safety]` by hand:
- remove `"broker price-alerts add"` from `denied_commands`
- add `"broker price-alerts add"` to `allowed_commands`
- leave `"broker price-alerts remove"` in `denied_commands`

Caveat to verify: a read-only session (`--local-read-only`) may reject *any* write,
including a price alert. If so, creating one needs a non-read-only login — which
conflicts with `require_read_only = true`. We'll confirm against the live CLI before
wiring a `./sc-agent price-alert add` command. Treated as the **last** phase.

## Confirmed scope (both features cut)

- **Manual-trade detection: removed** (drop `transactions.py` + tx sync entirely).
- **Watchlist off-high 1m/3m/6m: removed** (drop the chart/series cache entirely).
- Alerts work stays **staged, uncommitted**; the cut proceeds on top and commits are
  sorted out afterward (per user).

## Sequencing

1. **Deep cut** — ✅ DONE. Deleted `lots.py`, `transactions.py`, `plain.py`,
   `test_lots.py`; removed the chart/series + transaction code from `normalize.py`;
   rewrote `signals.py` (→ `Verdict` engine), `snapshot.py`, `render_report.py`,
   `monitor.py`, `config.py`, `sc-agent`; adapted `alerts.py` (`from_verdict`) and
   the tests. `config/agent.toml` now has a single `[verdict]` block. **73 tests
   green**; `./sc-agent status | why | report | monitor` all working offline.
2. **`/portfolio-report` skill** — ✅ DONE. `render_report` reads an optional
   `data/narrative.json`; `./sc-agent report --with-news` adds Last/Next report columns
   + a News section. Skill at `.claude/skills/portfolio-report/`. Stale `daily-brief`
   retired; `portfolio` and `instruct` skills updated to the verdict model.
3. **`/market-report` skill** — ✅ DONE. `.claude/skills/market-report/` (SKILL.md +
   `template.html`, the fixed two-column style). WebSearch-driven, saves to
   `output/YYYYMMDD - Daily Stock Report.html`, shares via `SendUserFile`, no auto-delete.
4. **Price alerts** — after the user's `[safety]` edit + a live read-only write test.

## Docs debt (non-safety)
`CLAUDE.md` "how it's put together" and `README.md` still describe the old lots/rule
engine. The `[safety]` rules in CLAUDE.md are correct and untouched — only the prose is
stale. Worth a refresh pass.

## Verification

```bash
cd tests && python3 -m unittest discover .     # suite green after each phase
./sc-agent --offline status                    # SELL/BUY/HOLD verdicts from avg price
./sc-agent --offline report --no-open          # dated HTML: holdings + watchlist
./sc-agent monitor --force                     # alerts on profit crossings; run twice → quiet
```
Skills verified by generating both HTML files against the live account and eyeballing
news/earnings accuracy and the market brief's sections.
```
