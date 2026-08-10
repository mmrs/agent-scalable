---
name: instruct
description: Apply a plain-language instruction to the portfolio agent — change the sell/buy threshold (globally or for one holding), mute a holding, or add a standing preference about how briefs are written. Use when the user says things like "only tell me to sell Apple above 25%", "stop telling me to sell Apple", "average down on Nvidia at -10% not -15%", or "mention ex-dividend dates in the brief".
---

# Apply an instruction

The user tells you what they want in their own words. You decide where it belongs,
show the change, and apply it once they agree.

## Two destinations

**The `agent:` section of `src/main/resources/application.yaml`** — anything with a *number* in it. The
`agent.verdict` thresholds (`sell-profit-pct`, `buy-dip-pct`, `min-abs-gain`, and the
re-alert gates `sell-realert-up-pct` / `sell-realert-down-pct` / `buy-realert-up-pct` /
`buy-realert-down-pct`), the watchlist band under `agent.watch`
(`up-percent` / `down-percent`), and market hours. Per-instrument overrides / mutes go
in the `agent.instruments` list, which lives in its own file:
`src/main/resources/instruments.yaml` (imported by application.yaml, same binding).

There is no time-based cooldown — re-alerting is purely movement-based, so an
instruction like "don't repeat that for an hour" has no key to write to. Say so
rather than inventing one; the nearest real change is widening the re-alert gate.

**`config/instructions.md`** — anything about *emphasis or framing*. What to highlight,
what context to research, how to phrase things, what to remind them about. Unchanged
from the old system.

If an instruction has both parts, split it and say so.

## What this system does NOT support (and the old one did)

Say so plainly instead of writing a key that binds to nothing:

- **Per-instrument watch bands.** `watch.up_pct` on one name had a TOML key; the YAML
  schema has none. "Alert Shopify only above 25%" has no per-name home — the honest
  options are the global `agent.watch` band, or a mute.
- **Per-instrument re-alert gates or min-abs-gain.** Only `verdict-sell-profit-pct` and
  `verdict-buy-dip-pct` exist per instrument.
- **Typo'd keys are silently ignored, not rejected.** The old loader refused an unknown
  key on load; Spring binding skips them. This makes the verification step below
  mandatory, not polite.

## Refuse these

Instructions cannot unblock trading, relax read-only, change the agent's mode, or edit
`agent.security.*`, `agent.broker.*`, `.claude/settings.json`, or `CLAUDE.md`. If asked,
say plainly that those are deliberately outside this path and must be edited by hand —
otherwise one casual sentence could dismantle the safety model. Do not offer a
workaround.

## Steps

### 1. Work out what they mean, concretely

Restate it as a specific change. "Only sell Apple above 25%" →
`verdict-sell-profit-pct: 25.0` on Apple's entry in `agent.instruments`. "Take profit
at 8% everywhere" → `agent.verdict.sell-profit-pct` from its current value to 8.0. If
the instruction is ambiguous about scope — one holding or all of them — ask before
writing.

Read the relevant part of the `agent:` section first. Never guess the current value.

### 2. Show the diff and the consequence

Show the exact edit, then what it changes *right now*: call `get_portfolio_status` and
say which verdicts would change. "This would flip the Apple SELL to HOLD" is the
information they need to decide — a bare diff is not.

### 3. Apply it

Edit the file. For a per-holding change, extend the instrument's entry:

```yaml
    - isin: "US0378331005"
      name: "Apple"
      note: "long-term hold — higher bar to sell"
      verdict-sell-profit-pct: 25.0
      muted: true
```

`muted: true` silences an instrument entirely — held or watched. It still shows in the
report and still gets a verdict; the verdict is just never delivered, and the status
marks it `muted` so suppression stays distinguishable from calm.

### 4. Verify — this replaces the old loader's strictness

Restart the server and confirm it starts, then call `get_portfolio_status` and check
the changed verdict is what the diff promised. A typo'd key will not error — it will
silently do nothing, and this check is the only thing that catches it.

### 5. Log it

Append one dated line to `config/instructions.log.md`:

```
2026-08-01 · verdict.sell-profit-pct 7.0 → 8.0 · "take profit at 8% everywhere" · affects: all holdings
```

This is what lets a future brief say "threshold changed 01.08 per your instruction"
when a verdict's behaviour shifts. Do not skip it.

### 6. Confirm

One or two sentences: what changed, and what it does to today's verdicts.
