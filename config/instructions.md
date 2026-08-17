# Standing instructions

Plain language, yours to edit. The portfolio skill reads this file every run and
honours it; `/instruct` routes changes into it.

**What belongs here:** emphasis, framing, what to highlight, what context to research,
what to remind you about.

**What does not:** numbers. Global thresholds, cooldowns and windows live in
`src/main/resources/application.yaml`; per-holding lines and mutes live in the
instruments table, changed through `/instruct`. Say it in chat and `/instruct` routes
it. Nothing here can unblock trading, relax read-only, or change the agent mode.

---

<!-- Add instructions below as bullet points. A few examples to replace: -->

- Lead with anything that changed since yesterday. I don't need the full portfolio
  restated every morning.
- When you suggest selling a lot, show what I'd actually net, not just the percentage.
- If a position is down because of sector-wide news rather than something specific to
  the company, say so — it changes what I'd do about it.
