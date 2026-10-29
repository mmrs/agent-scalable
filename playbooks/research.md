---
name: research
description: Answer a chat question about a ticker's news, earnings/financial-report dates, corporate events, or analyst takes — with live web research, cited, in short plain text. Use for "what's the latest on NVDA", "when does Apple report earnings", "why did TSLA drop today", "any analyst take on MSFT", "did Shopify have news this week". For verdicts and your own holdings' numbers, use the `portfolio` skill instead.
---

# Answer a research question

This is the web-research counterpart to `portfolio`. Where `portfolio` reads verdicts
and figures from the server, this one reaches the internet for the things Scalable
cannot know: current news, why a name moved, when it reports, and what analysts are
saying. The answer is a short chat reply — not an HTML file. (For a full styled brief,
that is `portfolio-report` or `market-report`.)

## What this answers

- **Recent news** — earnings surprises, guidance changes, major contracts,
  regulatory/legal action, M&A, executive departures, a clear-catalyst move.
- **Why a holding moved** — the specific catalyst, or "sector-wide, not company-specific".
- **Earnings / financial-report dates** — last and next. **Confirmed dates only.**
- **Analyst takes and notable events** — material, non-routine items with a source.

## How to answer

1. **Load `WebSearch` via ToolSearch first** (and `WebFetch` if you need to open a page).
2. **Search — do not answer from memory.** Prices, news and dates must be current.
   Batch tickers into one query where you can (e.g. `"NVDA AMD earnings date 2026"`).
3. **Cite every claim** with a source URL. No source → don't say it. A bare URL on its
   own line is fine over Telegram.
4. **Keep it phone-sized.** Lead with the answer in a few short lines, then the source.
   No preamble, no restating the question, no headings or tables.
5. **Plain words.** The user found a full analysis too much to follow. Say what happened
   and the one or two reasons in everyday language. No jargon (cRPO, take rate, EBITDA
   margin, adjusted OP); say what the thing means instead, and offer more detail.
6. **Check a results figure at the source.** Profit, guidance or a "beat" goes in only once
   the company's own release shows it: for a US name, the SEC 8-K exhibit, which WebFetch
   reads. A PDF cannot be read here, so a figure only a PDF carries is marked unverified.
   Google AI Mode once gave Fujitsu's half-year profit as ¥142.78B; the company said ¥113.9B.

## Optional portfolio context

If the question is about *the user's own* holdings ("any news on my stuff", "what's
moving in my portfolio"), get the instrument set fresh — never guess what they hold:
call `portfolio_status` and use the **`researchSymbol`** from its `verdicts` and
`watchlist`. That is the field to search on: the broker supplies no `ticker` for most of
this account, and `researchSymbol` falls back through the configured instrument table, so
it carries PLTR where `ticker` is null. Use `name` only when both are absent. Research
only names that appear there.

For "who reports soon", `earnings_calendar` is the server's own answer — use it
rather than searching, then research the *news* around those names if asked.

## Rules

- **Confirmed dates only.** Never guess an earnings date — if it isn't confirmed, say
  the next date isn't confirmed rather than inventing one.
- **Numbers about the user's position come from the server, not the web.** Average cost,
  profit/loss and the SELL/BUY/HOLD verdict are `portfolio`'s job. This skill supplies
  market prices, news and dates — never the user's own P&L figures.
- **This is market context, not investment advice.** Report what happened and why; don't
  editorialise it into a recommendation.
- **Never trade. Never log in.** See CLAUDE.md. If the session is stale, print the login
  command for the user to run themselves, and stop.
