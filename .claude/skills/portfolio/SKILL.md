---
name: portfolio
description: Answer questions about the user's Scalable portfolio — current positions, why a buy/sell suggestion fired, what a specific purchase is worth now, what they bought recently. Use for "how am I doing", "why are you telling me to sell Apple", "show me my Apple lots", "what did I buy this week", "what's closest to triggering".
---

# Answer a portfolio question

The engine already has the answer. Your job is to run the right command, read it, and
explain it — never to compute a figure yourself.

## Commands

| Question | Command |
|---|---|
| Where do I stand? | `./sc-agent status` |
| What's firing, with evidence? | `./sc-agent signals` |
| Why this suggestion? What's close? | `./sc-agent why TICKER` |
| What is each purchase worth now? | `./sc-agent lots [TICKER]` |
| What did I buy or sell recently? | `./sc-agent activity` |

`why` is the important one: it prints every rule for an instrument — the ones that
fired *and* the ones that did not, each with its distance to trigger. That is where
"15.2 points away, needs €334.68" comes from.

## Rules

- **Never state a number you did not read from the output.** No mental arithmetic, no
  rounding a figure into something tidier, no filling a gap with a plausible value.
- **A lot-level signal is not a position-level one.** If Apple's *position* is up 12.8%
  but one *lot* is up 26.2%, say exactly that. Conflating them misrepresents what is
  being suggested.
- **Report suppression explicitly.** "That rule is muted for Apple per your instruction"
  is a different answer from "that rule didn't trigger".
- **Report unavailability explicitly.** A rule that could not be evaluated — no cost
  basis, no cached price history — is not a rule that passed.
- **Never trade. Never log in.** See CLAUDE.md. To end a session, the user runs
  `./sc-agent logout` themselves.
- If the session is stale, print the login command and stop. Do not run it.

## Adding value beyond the numbers

Once the figures are on the table, useful context includes: why the instrument moved
(WebSearch, cited), whether a catalyst like earnings is imminent, and what FIFO means
for a partial sale — the oldest lot goes first, so a partial sell realises that lot's
gain specifically.

Read `config/instructions.md` and honour any standing preferences about framing.

Keep answers short. Lead with the answer, then the evidence.

## Scope

These are mechanical threshold rules over the user's own position data. They surface
*"look at this now"*, not *"this is correct"*. Do not editorialise them into
conviction, and do not offer investment advice.
