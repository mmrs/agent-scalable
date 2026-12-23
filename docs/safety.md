# Safety model

The agent is designed so that **trading is impossible by construction**, not merely
by convention. Multiple independent layers must all fail simultaneously for any
write operation to reach the broker.

---

## The trust chain

### Layer 1 — Broker CLI flag

`sc login --local-read-only` tells the Scalable Capital CLI itself to reject all
write operations. This constraint lives outside this project entirely. The sign-in prints
`Local read-only mode is active for this session.` and the session file records
`mode: local_read_only` — but no later `sc` command surfaces either, so the badge below reads
that declaration out of the session file rather than out of any command's output.

### Layer 2 — Broker configuration

`[trade_controls]` in `~/.config/scalable-cli/config.toml` can enforce read-only
at the CLI configuration level, independently of the login flag.

### Layer 3 — no trading tool exists

The layer that replaced a rule with an absence, and the reason the migration happened.

The server declares thirty-one MCP tools. None places, cancels or modifies an order, and none
signs out. There is no command string to assemble and nothing to intercept, because there is
nothing to call.

One tool starts a sign-in: `broker_sign_in_read_only`, for the user to ask for in a Claude Code
session (rule 2). It runs a fixed argv, `login --local-read-only`, behind its own gate
(`CommandGuard.checkReadOnlySignIn`, on only where `PortfolioConfiguration` names it), and returns
the link the CLI prints. The user finishes the sign-in in a browser with their own credentials
and MFA, so the agent never holds a password and never completes a sign-in itself. Every other
form of `login` stays denied, and no chat grant names the tool.

`SafetyPerimeterTest` enumerates every declared tool and fails if a trading or login capability ever
appears, apart from that one tool, which it exempts by exact name. It counts **declared** tools
rather than wired ones — an earlier version inspected only the beans in the context, and a tool
behind an unsatisfied condition was invisible to it.

### Layer 4 — the command allow-list

`ScClient` is the only class that runs the broker binary, only the ingest layer may ask it
(`OnlyIngestReadsTheBrokerTest`), and `CommandGuard` checks every
command before a subprocess exists:

- **denied** — checked first, takes precedence unconditionally: the trading verb, the
  authentication verbs.
- **allowed** — only these may proceed. Anything unlisted is rejected.

The two-list design matters: adding a write command to the allow-list by accident does
not enable it, because the deny side wins.

An architecture test proves `ScClient` is the only route to the binary. That is the claim
every other safety property rests on, and it was stated in documentation and checked
nowhere until it was tested.

### Layer 5 — the endpoint itself

The MCP endpoint requires a bearer token of at least 32 characters with **no default**:
absent means the server refuses to start. It binds to loopback only, and a non-loopback
address is refused **in code** rather than merely configured, so overriding the property
cannot expose it.

### Layer 6 — Claude Code hooks

`hooks/block-trading.py` is a `PreToolUse` hook that rejects any shell command
invoking the broker CLI with a trading or authentication verb — including when composed
with `cd &&`, wrapped in `bash -c`, produced by `eval`, or called by absolute path.

**Retained, not replaced.** MCP adds a clean path; it does not close the shell one. The
model still has Bash. When the host's permission entries are updated for MCP, the
Bash-shaped denies must be *added alongside* rather than swapped out — replacing them
would take a trading command typed into a shell from blocked to permitted on the very day
everything else got safer.

The hook is deliberately blunt: it fires on prose as well as commands. Writing this
documentation tripped it, because a sentence quoted the authentication command. That is
the correct trade — a guard that occasionally objects to a paragraph is worth more than
one that can be talked around.

---

## Login is deliberately asymmetric

**Logging in** grants a brokerage session and is never initiated by the agent on its own — not for
setup, not to recover from an expired session. The one read-only sign-in starts only when the user
asks: `broker_sign_in_read_only` in a Claude Code session, or `/login` sent from the authorised
Telegram chat, which the bot's own command handler runs before any model is reached, or the
console's Session page, confirmed with a code sent to that chat. Every way, the user finishes it in
a browser. The session-expiry reminder invites `/login` but never starts one. When a session has
expired and nobody asked, the agent prints the command to run and stops:

```
sc login --local-read-only
```

**Logging out** is the user's own terminal action too. No tool ends the session, and none is
scoped to the operator: a tool only the operator may use would need the server to tell callers
apart, and a tool nobody may use over MCP needs nothing. Asked to log out, the agent prints
the command and stops.

**No caller can reach what is not there.** While the tool existed, the only thing between
a chat reply and a logout was the headless model's allow-list — and before that list named
tools one by one it used the `mcp__scalable` prefix, which granted every tool advertised.
That is how a session was once lost with no way to tell how. The list still names tools
one by one, and a test fails the build if the prefix returns, because the next tool added
would be pre-approved the same way.

The CLI route stays closed as it always was: `CommandGuard` refuses the logout verb before
a subprocess exists, and a test pins that refusal.

---

## The agent never invents data

Every number comes from the engine reading the broker's own output. The agent does not
estimate, interpolate, or fill a gap with a plausible value.

This is structural rather than a promise. Tools return **typed values**, and a figure the
broker did not supply comes back as `null` rather than `0` — so a caller cannot mistake
"not reported" for "zero". A holding with no cost basis says so instead of printing a
percentage it cannot compute; a position that cost nothing yields no return percentage
rather than an infinity; the day-change row reads as a dash when no previous close was
reported, because zero would be a claim that the price did not move.

A `BigDecimal` engine also removed the epsilon the float one needed: a position bought at
11.00 and quoted at 12.10 computes as 9.999999999999986% in IEEE-754, so a 10% rule did
not fire without a fudge factor.

---

## Mode badge

Every stored brief, chat reply and deploy notice states two things; the console shows the same on its
Session page:

- **the session** — `READ-ONLY`, `READ-WRITE`, `NOT LOGGED IN`, or `UNKNOWN`
- **the agent** — `MONITOR`, which is the only mode there is

A chat reply and the
deploy notice open with the same facts as one line, `🔐 READ-ONLY ✅ · 🤖 MONITOR` — ✅ for
`READ-ONLY`, ⚠️ for `READ-WRITE` or `UNKNOWN`, ⛔ for anything that cannot read. Recurring
pushed alerts carry neither: they are frequent, and a stamp on every one trains the eye past it.

`READ-ONLY` means the session file records the scope declared at sign-in, which the CLI
enforces. It is the client's constraint rather than the broker's — the token itself is
unchanged — and it is read from that file because no `sc` command reports scope at all.

`UNKNOWN` is a real answer, not a placeholder for one. It appears when nothing declared a
scope — no session file to read, or a mode this project has never seen — and it is **never**
softened into `READ-ONLY`: a badge claiming a guarantee nobody verified is worse than no
badge. Orders are blocked by the allow-list regardless of what the badge says, and the badge
says so.

The mode is stored with the time it was checked, and every stamp states that time. A read the
broker refuses for a session reason stores the new mode at once, so a signed-out session is
noticed by the next read of anything, not at the next scheduled check.

---

## The two lists, in code

They moved out of configuration and into `PortfolioConfiguration`, and that is the point:
a list in a settings file can be edited by anything that can write settings, including a
model following an instruction. A list in a compiled class cannot.

```java
DENIED = login, logout, installation-code,
         broker trade{,buy,sell,cancel},
         broker watchlist add/remove,
         broker price-alerts add/remove,
         broker savings-plans add/remove

ALLOWED = capabilities, whoami, broker overview, broker holdings,
          broker watchlist, broker quote, broker transactions,
          broker transaction details, broker cash-breakdown, broker chart
```

The allow-list **is the entire reachable broker surface**, and every entry is a read.

Note that `broker watchlist add` is denied while `broker watchlist` is allowed. The agent
reads your watchlist and never edits it — a written watchlist entry is a change to your
account, even though it moves no money.

---

## What remains off-limits to automation

`ConfigWriteGuard` refuses writes to the safety settings, the agent mode and the command
lists, in code. `.claude/settings.json`, the guard lists in `PortfolioConfiguration` and the
chat tool allow-list in `application.yaml` are off-limits to any automated path: only the
user changes those, by hand, deliberately.

`AGENTS.md` is off-limits to `/instruct` too, and that is a narrower rule than it looks.
The file is ordinarily editable — a session that learns something about running this system
is meant to write it there. What `/instruct` must not do is reach it from a sentence typed
in chat, because the skill's whole purpose is turning plain language into a stored change,
and the one file that states the limits is the one file that path may not rewrite. The four
absolute rules are stricter still: they are the user's alone by any route, proposed and
never applied.

This was the fourth absolute rule, and before the migration it was the one with **no
enforcement at all** — prose asking politely. It is now a class that says no.
