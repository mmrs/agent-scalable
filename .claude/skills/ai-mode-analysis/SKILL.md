---
name: ai-mode-analysis
description: Deep market or ticker analysis in a terminal Claude Code session — research the question with web search first, then put those findings to Google AI Mode in the user's logged-in Chrome as a sharper follow-up, and report both with every disagreement named. Use for "analyse Seagate", "what's happening in the market", "how does X trade around earnings", "use AI mode". Needs Claude in Chrome, so it is not for the Telegram chat — there, `research` answers.
---

# Analyse with web research, then Google AI Mode

Google blocks API calls to AI Mode, but the user's own logged-in Chrome reaches it. AI Mode
synthesises well and also makes mistakes: it put a May CEO comment on "yesterday", and gave a
Q3 close as $595.86 in its table and $579.03 in its prose. It also agrees too readily. So it is
never the only source. Do the research first, then use AI Mode to challenge and extend it.

## Steps

1. **Position first, if the question touches a holding.** Call `portfolio_explain_verdict`
   for that instrument, or `portfolio_status` for the whole book, plus `earnings_calendar`
   for the report date. These are the only source of the user's numbers.
2. **Research it yourself.** Load `WebSearch` (and `WebFetch`) via ToolSearch. Search the
   catalysts, dates and analyst moves, and note each claim with its source URL and date.
3. **Open AI Mode.** Load the Chrome tools in one ToolSearch call: `tabs_context_mcp`,
   `navigate`, `computer`, `get_page_text`, `find`, `browser_batch`, `tabs_close_mcp`.
   - If `tabs_context_mcp` says the extension is not connected, Chrome has usually exited.
     Relaunch it detached, wait a few seconds, then retry:
     ```bash
     systemd-run --user --collect --unit=chrome-launch-$(date +%s) \
       --setenv=WAYLAND_DISPLAY=wayland-0 --setenv=DISPLAY=:0 \
       --setenv=XDG_RUNTIME_DIR=/run/user/1000 \
       --setenv=DBUS_SESSION_BUS_ADDRESS=unix:path=/run/user/1000/bus \
       /usr/bin/google-chrome-stable
     ```
   - Start a conversation with
     `https://www.google.com/search?udm=50&q=<url-encoded question>`.
4. **Ask the follow-up.** Summarise what step 2 found, quote where it disagrees with AI
   Mode's first answer, and ask a sharper question (reconcile X, the bull and bear case for Y).
   - Typing: click the "Ask anything" box **by coordinate**, at the bottom centre of the
     page. Clicking its `find` ref did not focus it, and the text was silently lost.
   - Before pressing Return, zoom on the box to confirm the text is there.
5. **Read with `get_page_text` only.** No screenshots, except when the text itself shows
   something is wrong.
   - The answer is complete once "AI responses may include mistakes" follows it. If that
     line is missing, wait and read again.
   - "Unusual traffic" or a captcha: stop and tell the user. Never solve one.
   - A sign-in prompt: the user signs in. Never type credentials.
6. **Keep the tab open** for the user's next question. Ask follow-ups in the same thread, so
   AI Mode keeps the context.

## Reporting

- **Three sections, kept apart:** what the web search found (with links), what AI Mode
  says (labelled "per Google AI Mode", with the sources it names), and the user's position
  from the server tools.
- **Name every disagreement:** between the two sources, within one AI Mode answer, or
  between AI Mode and the server (for example, an EPS estimate that differs from
  `earnings_calendar`).
- **Mark what is unverified.** A new figure AI Mode adds while agreeing with you is still
  unverified until a search confirms it.
- **Never mix the figures.** Server prices carry no currency, and AI Mode quotes USD. Do not
  compare them, and do not compute across them (CLAUDE.md rule 3).
- **No prediction of when to buy or sell.** A handful of past earnings reactions is history,
  not a forecast. Report the pattern and its sample size, and say what would break it.
  These are mechanical threshold rules and market context, not investment advice.
- **Never trade. Never log in.** See CLAUDE.md.
- **Reply language:** the user's mix of Bangla and English.
