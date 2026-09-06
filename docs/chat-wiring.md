# How a chat answer is wired

One question arrives from Telegram and one CLI answers it. Everything between those two
points is described here, because it is spread across five files and is otherwise easier to
re-derive than to look up.

## The one path

```
Telegram ─▶ ChatPollerService ─▶ ChatProviderRegistryService ─▶ a backend ─▶ a CLI subprocess
                                   (which provider, per chat)     (argv, envelope, usage)
```

The provider is chosen per chat and stored, so `/use <name>` survives a restart. Changing
a provider's *model* does not: that is configuration, and it takes a redeploy.

## What each child is given

Three things, from three places, and they are easy to confuse:

| | decides | lives in |
|---|---|---|
| **registration** | which MCP servers exist for the child | `.mcp.json`, `mcp/chat/database.json`, `mcp/chat/antigravity.json` |
| **allow-list** | which of their tools it may call | `agent.chat.providers.<name>` |
| **PATH** | which executables it may run | `agent.chat.providers.<name>.executables` |

They are independent. A tool can be registered and not allowed; an executable can be
absent from PATH whatever the tools say. The broker CLI is unreachable because of the
third, not the first two — `sc` is on no child's PATH, wherever it is installed.

## The registration files

Three. `.mcp.json` sits at the root because that is the name Claude Code discovers by
convention, and it is the one file your own sessions read. Everything under `mcp/chat/`
belongs to the chat bridge — the directory says so, so the filenames do not have to.

`.mcp.json` declares this agent's own server. It is the repository's file and your
interactive sessions read it too. `mcp/chat/database.json` declares the database server,
pinned to one version and started `--readOnly`, and is read **only when
`agent.chat.database.uri` holds a credential** — empty means chat has no database at all,
which is the switch for "chat may answer, but not read raw collections".

Neither file holds the credential. It rides in the child's environment as
`MDB_MCP_CONNECTION_STRING`, and it is chat's own read-only user, never the agent's writer.

## Where the files go

- **Claude Code** reads them directly: `--mcp-config <paths> --strict-mcp-config`, so
  nothing registered elsewhere on the machine reaches the child.
- **agy** cannot read that shape, so it has a registration of its own: `mcp/chat/antigravity.json`,
  checked in beside the others in agy's format. `McpRegistrationService.nativeRegistration()`
  fills its `${VAR}` placeholders — agy cannot — and drops the database entry when chat holds
  no credential. The result is written to `.gemini/config/mcp_config.json` inside a private
  home built fresh at each boot, alongside the ported block-trading hook and a link to the
  skills tree.

  The same servers are therefore declared twice, once per format. That duplication is
  deliberate, chosen over a translation that would be a standing guess about a format this
  project does not own. Nothing keeps the two in step but hand and
  `McpRegistrationServiceTest.theTwoFormatsAgree`, which fails the build if one file gains a
  server the other lacks.
- **your own sessions** read `.mcp.json` only. The database server you see in
  `claude mcp list` comes from `~/.claude.json`, user-scoped, and is a different
  registration that happens to share a name.

## The two allow-list syntaxes

Same intent, different spelling, because the CLIs differ:

| provider | written as | example |
|---|---|---|
| claude | `extra-args`, after `--allowedTools` | `mcp__scalable__portfolio_status` |
| antigravity | `permissions` | `mcp(scalable/portfolio_status)` |

`--allowedTools` is variadic and must stay last in `extra-args`; it swallows every token
after it. Both lists name **one tool per line**. A server prefix would pre-approve whatever
tool that server gains next, which is how `broker_session_end` was once reachable from
chat.

## The standing prompt

`StandingPrompt` is two openings over one body. `forSkills` for a CLI that loads the
playbooks as skills; `forPlaybooks` for one that fetches them through `playbook_get`. The
seam is the sentence `BODY_STARTS_AT` names, and everything after it is identical by
construction rather than by two copies staying in sync.

## What costs tokens

Measured, and it is not the prompt. Tool schemas are re-sent on every turn and
dominate: two servers' schemas — forty-five tools between them — cost roughly 10,120 tokens
a turn, against about 1,280 for the standing prompt and about 70 for the answer itself. If
a provider needs to be cheaper, narrow what it is given before trimming any prose.
