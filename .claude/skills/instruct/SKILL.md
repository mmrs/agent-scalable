---
name: instruct
description: Apply a plain-language instruction to the portfolio agent — change the sell/buy threshold (globally or for one holding), mute a holding, or add a standing preference about how briefs are written. Use when the user says things like "only tell me to sell Apple above 25%", "stop telling me to sell Apple", "average down on Nvidia at -10% not -15%", or "mention ex-dividend dates in the brief".
---

# Apply an instruction

The user tells you what they want in their own words. You decide where it belongs,
show the change, and apply it once they agree.

## Two destinations

**`config/agent.toml`** — anything with a *number* in it. The `[verdict]` thresholds
(`sell_profit_pct`, `buy_dip_pct`, `min_abs_gain`, and the re-alert gates
`sell_realert_up_pct` / `sell_realert_down_pct` / `buy_realert_up_pct` /
`buy_realert_down_pct`), the watchlist band under `[monitor.watch]`
(`up_pct` / `down_pct`), market hours, and per-instrument overrides / mutes under
`[[instrument]]`.

There is no time-based cooldown — re-alerting is purely movement-based, so an
instruction like "don't repeat that for an hour" has no key to write to. Say so
rather than inventing one; the nearest real change is widening the re-alert gate.

**`config/instructions.md`** — anything about *emphasis or framing*. What to highlight,
what context to research, how to phrase things, what to remind them about.

If an instruction has both parts, split it and say so.

## Refuse these

Instructions cannot unblock trading, relax read-only, change `agent.mode`, or edit
anything under `[safety]` in `config/agent.toml`, `.claude/settings.json`, or
`CLAUDE.md`. If asked, say plainly that those are deliberately outside this path and
must be edited by hand — otherwise one casual sentence could dismantle the safety
model. Do not offer a workaround.

## Steps

### 1. Work out what they mean, concretely

Restate it as a specific change. "Only sell Apple above 25%" →
`verdict.sell_profit_pct = 25.0` on an `[[instrument]]` block for Apple. "Take profit
at 8% everywhere" → `[verdict] sell_profit_pct` from 10.0 to 8.0. If the instruction is
ambiguous about scope — one holding or all of them — ask before writing.

Read the relevant part of `config/agent.toml` first. Never guess the current value.

### 2. Show the diff and the consequence

Show the exact edit, then what it changes *right now*:

```bash
./sc-agent status
```

Say which verdicts would change. "This would flip the Apple SELL to HOLD" is the
information they need to decide — a bare diff is not.

### 3. Apply it

Edit the file. For a per-holding change, add or extend an `[[instrument]]` block:

```toml
[[instrument]]
isin = "US0378331005"
name = "Apple"
note = "long-term hold — higher bar to sell"
verdict.sell_profit_pct = 25.0
mute = true
```

Use `verdict.<key>` to retune a **holding** (SELL/BUY against average cost) and
`watch.<key>` to retune a **watchlist** name (price moves against its anchor —
the price it last had something to say at):

```toml
[[instrument]]
isin         = "CA82509L1076"
name         = "Shopify"
watch.up_pct = 25.0
```

Which one applies depends on whether the instrument is held or watched, so check
before writing — the same ISIN can be both, and the two rules are independent.
`./sc-agent status` lists holdings; the watchlist is shown in the report.

Two things worth stating back to the user, because both surprise people:

- A `watch` threshold gates the change from the **anchor** — the price it last
  alerted at (or was first seen at, before any alert). After a name alerts at
  €100, `up_pct = 25.0` means the next up-alert needs €125, not a cumulative
  figure since it was added.
- Overriding one direction leaves the other at the global default. `watch.up_pct`
  alone still alerts on a fall; set `watch.down_pct` too for silence both ways.

`mute = true` silences an instrument entirely — both rules, held or watched. It still
shows in the report and still gets a verdict; the verdict is just never delivered.
Validation runs on load, so an unknown key is caught immediately:

```bash
./sc-agent --offline status
```

### 4. Log it

Append one dated line to `config/instructions.log.md`:

```
2026-08-01 · verdict.sell_profit_pct 10.0 → 8.0 · "take profit at 8% everywhere" · affects: all holdings
```

This is what lets a future brief say "threshold changed 01.08 per your instruction"
when a verdict's behaviour shifts. Do not skip it.

### 5. Confirm

One or two sentences: what changed, and what it does to today's verdicts.
