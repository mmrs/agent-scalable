---
name: instruct
description: Apply a plain-language instruction to the portfolio agent — change the sell/buy threshold (globally or for one holding), mute a holding, or add a standing preference about how briefs are written. Use when the user says things like "only tell me to sell Apple above 25%", "stop telling me to sell Apple", "average down on Nvidia at -10% not -15%", or "mention ex-dividend dates in the brief".
---

# Apply an instruction

The user tells you what they want in their own words. You decide where it belongs, show the
change, and apply it once they agree.

## Three destinations

**One holding or watched name → the `instrument_override` tool.** Muting, unmuting, a
per-name sell or buy line, or a wrong market-data symbol. This is a stored change: it applies
on every machine, needs no restart, and takes effect on the next monitor cycle. Four fields are
writable — `muted`, `sellProfitPct`, `buyDipPct`, `financeSymbol` — and a `reason` is required,
because it is what a later brief cites when the holding behaves differently. To put a holding back
on the global sell and buy lines, pass `useGlobalLines: true` instead of a line of its own;
to keep one of its two lines, pass that line with it.

**Everything global → the `settings` collection, changed by the user on the console's
Settings page.** The `agent.verdict` thresholds (`sell-profit-pct`, `buy-dip-pct`,
`min-abs-gain`, and the re-alert ladders `verdict.realert.sell.up` / `.sell.down` / `.buy.up` /
`.buy.down` — each a list of gates, tightening with consecutive same-direction alerts — plus
`verdict.realert.run-reset-retrace-pct`), the watchlist band under `agent.watch` (`up` / `down`
ladders and `run-reset-retrace-pct`), and market hours. These are live: a confirmed change
applies at the next monitor cycle, no restart. The agent cannot make it — no tool or chat path
writes settings, by design — and must never edit `application.yaml` for it: a key there wins
over the database and locks the console's row.

**Emphasis or framing → `ai-instructions/instructions.md`.** What to highlight, what context to
research, how to phrase things, what to remind them about. The file is the user's own and stays
out of git; if it does not exist yet, start it from `ai-instructions/instructions.example.md`. Add a
dated line for every change to `ai-instructions/instructions.log.md`.

If an instruction has both a global and a per-name part, split it and say so.

There is no time-based cooldown — re-alerting is purely movement-based, so "don't repeat that
for an hour" has no key to write to. Say so rather than inventing one; the nearest real change
is widening the re-alert gate.

## What this system does not support

Say so plainly instead of writing something that binds to nothing:

- **Per-instrument watch bands.** "Alert Shopify only above 25%" has no per-name home — the
  honest options are the global `agent.watch` band, or a mute.
- **Per-instrument re-alert gates or min-abs-gain.** Only the sell and buy lines are per name.
- **Temporary mutes.** The stored row has an `expiresAt`, but nothing writes it yet, so a mute
  is until it is undone.

## Refuse these

Instructions cannot unblock trading, relax read-only, change the agent's mode, or edit
`agent.security.*`, `agent.broker.*`, `.claude/settings.json`, or `CLAUDE.md`. If asked, say
plainly that those are deliberately outside this path and must be edited by hand — otherwise
one casual sentence could dismantle the safety model. Do not offer a workaround.

## Steps

### 1. Work out what they mean, concretely

Restate it as a specific change. "Only sell Apple above 25%" → `sellProfitPct: 25` on Apple's
ISIN. "Take profit at 8% everywhere" → `agent.verdict.sell-profit-pct` from its current value
to 8.0. If the instruction is ambiguous about scope — one holding or all of them — ask before
writing.

Get the ISIN and the current values from `portfolio_status`. Never guess either; the tool
refuses anything that is not an ISIN, so a name or a ticker will simply fail.

### 2. Show the change and the consequence

State the exact change, then what it does *right now*: which verdicts move. "This would flip
the Apple SELL to HOLD" is the information they need to decide — a bare diff is not.

### 3. Apply it

For one instrument, call the tool. Pass the user's own sentence as `reason`:

```
instrument_override(isin="US0378331005", sellProfitPct=25, reason="only tell me to sell Apple above 25%")
```

Pass `expectedVersion` when you are changing a row you just read and the answer matters — the
tool then tells you if the other machine changed the same row in between, instead of one of you
silently losing.

`muted: true` silences an instrument entirely — held or watched. It still shows in the report
and still gets a verdict; the verdict is just never delivered, and the status marks it `muted`
so suppression stays distinguishable from calm.

For a global change, name the exact key and value, and send the user to
the console's Settings page (`/agent-scalable/console/settings` under the console's public
address, `agent.console.public-url`): they save it there and
confirm it with the code Telegram sends. Say that it applies at the next monitor cycle.

### 4. Confirm from the tool's answer, not from the request

The tool returns the effective settings after the write. Report those. If they are not what was
asked for, say so — that is the case worth catching, and it is the reason the tool answers with
values rather than "ok".

A global change is the user's to save, so verify it once they say it is done: call
`threshold_list` for the value in force, then `portfolio_status` to check the changed verdict is
what you promised. Never report it applied before that.
