---
name: instruct
description: Apply a plain-language instruction to the portfolio agent — change a threshold, mute a rule for one instrument, or add a standing preference about how briefs are written. Use when the user says things like "alert me at 5% moves not 3%", "stop telling me to sell Apple", "don't suggest selling near earnings", or "mention ex-dividend dates in the brief".
---

# Apply an instruction

The user tells you what they want in their own words. You decide where it belongs,
show the change, and apply it once they agree.

## Two destinations

**`config/agent.toml`** — anything with a *number* in it, or anything rule-specific.
Thresholds, cooldowns, market hours, per-instrument overrides and suppressions.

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

Restate it as a specific change. "Alert me at 5% moves" → `rules.move.threshold_pct`
from 3.0 to 5.0. If the instruction is ambiguous about scope — one instrument or all
of them, one rule or several — ask before writing.

Read the relevant part of `config/agent.toml` first. Never guess the current value.

### 2. Show the diff and the consequence

Show the exact edit, then what it changes *right now*:

```bash
./sc-agent status
```

Say which signals would start or stop firing. "This would suppress the Apple SELL,
which is currently firing" is the information they need to decide — a bare diff is not.

### 3. Apply it

Edit the file. For a per-instrument change, add or extend an `[[instrument]]` block:

```toml
[[instrument]]
isin = "US0378331005"
name = "Apple"
note = "long-term hold — don't push me to sell"
suppress_rules = ["take_profit", "lot_gain"]
```

Use `suppress_rules` to mute, and a rule-prefixed key like `lot_gain.threshold_pct`
to retune. Validation runs on load, so a typo in a rule name is caught immediately:

```bash
./sc-agent --offline status
```

### 4. Log it

Append one dated line to `config/instructions.log.md`:

```
2026-07-30 · rules.move.threshold_pct 3.0 → 5.0 · "alert me at 5% moves not 3%" · affects: all instruments
```

This is what lets a future brief say "threshold changed 30.07 per your instruction"
when a signal's behaviour shifts. Do not skip it.

### 5. Confirm

One or two sentences: what changed, and what it does to today's signals.
