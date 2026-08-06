# Scheduling

Every bot — [monitor](commands.md#monitor), [telegram](bot.md), [calendar](earnings.md)
— is declared once in a registry (`scripts/runners/services.py`) and managed the same way:

```bash
./sc-agent bot <name> start    # install and start
./sc-agent bot <name> stop     # remove
./sc-agent bot <name> status   # is it running? last log lines
./sc-agent bot                 # every bot at a glance, or `bot all start` / `bot all stop`
```

One backend, cron plus a tracked background process for `resident` bots, covers
macOS and Linux/WSL identically — adding a new bot means adding one entry to the
registry; the CLI wiring and `./sc-agent bot` pick it up automatically, nothing
else changes. An earlier version split this by platform (launchd on macOS, cron
on Linux): two things to test instead of one, and since launchd's
`ProgramArguments` execs a program directly with no shell in between, it never
saw whatever PATH a real login shell would have — a concrete case of this was
the chat bot's `claude` (Homebrew-installed) going missing depending on how the
bot happened to be started. Every spawn now routes through `scripts/core/shell_env.py`
to fix that — see [Architecture](architecture.md#one-shared-path-fix-for-every-headless-subprocess-call)
for why it's two layers, not a single guessed prefix.

---

## Three shapes

Each bot has a *shape*, which decides how it gets triggered:

| Shape | Meaning | Example | Cron / process |
|---|---|---|---|
| `interval` | runs every N minutes | `monitor` | `*/N * * * *` |
| `daily` | fires at a handful of fixed times a day | `calendar` | one cron line per time |
| `resident` | a long-running process that stays up | `telegram` | detached background process, tracked by pidfile |

For `interval` and `daily` bots, the OS *is* the trigger — the bot code itself
doesn't need its own time-of-day gate (the monitor's market-hours check, and the
earnings bot's today/tomorrow horizon, are separate, additional logic on top, not
a substitute for scheduling).

---

## Cron (interval + daily)

`interval` and `daily` bots use cron, one marked line per bot
(`# sc-agent-<name>`), so starting one bot never disturbs another's entry:

```
*/1 * * * * /bin/bash -ilc '...'   # sc-agent-monitor
30 7 * * 1-5 /bin/bash -ilc '...'  # sc-agent-calendar
15 15 * * 1-5 /bin/bash -ilc '...' # sc-agent-calendar
15 22 * * 1-5 /bin/bash -ilc '...' # sc-agent-calendar
```

The `1-5` is the day-of-week field, rendered from `earnings.days`: companies
report on trading days, so a digest run that would land on a Saturday never
fires at all. The two bots reach the same place by different routes — `monitor` is
woken every minute and decides in-run whether the market window in
`[market] days` is open, while a `daily` bot has no such loop, so its weekends
are excluded by cron itself. A bot with no `days_key` in the registry keeps `*`.

Each line runs through `shell_env.wrap()`: an explicit PATH prepend for the
well-known Homebrew/Linuxbrew/pip-user install prefixes, then bash with `-i`
(interactive) so `.bashrc` actually executes as a catch-all for anything else
— Debian/Ubuntu's default `.bashrc` returns immediately for a non-interactive
shell otherwise. To change a bot's schedule (e.g. `monitor.interval_minutes` or
`earnings.times`), edit `config/agent.toml` and re-run `./sc-agent bot <name>
start` — the old line is replaced, not duplicated.

```bash
./sc-agent bot monitor status       # is the cron line installed? + last log lines
tail -f data/monitor.log        # live log stream
```

## Resident (telegram)

`resident` bots have no cron equivalent — cron can't "keep something alive."
`start` instead spawns it as a detached background process (via the same
interactive-shell wrapper, for the same PATH reason) and tracks it by a pidfile
under `data/`; `stop` sends it `SIGTERM` and confirms it exited. Unlike a real
process supervisor, nothing here restarts it if it crashes — `start` again does.

On WSL, the `sc` CLI session is scoped to the Windows keychain. Reports open via
`wslpath + powershell.exe` when `wslview` or `xdg-open` are not available.

---

## Fleet view

```bash
./sc-agent bot
```

Lists every registered bot (`monitor`, `telegram`, `calendar`) with its shape, whether
it's enabled in config, whether it's currently running, and its last few log
lines — one place to see everything, instead of checking each bot's `status`
individually.

```bash
./sc-agent bot all start   # start every bot that's enabled in config
./sc-agent bot all stop    # stop everything
```

`bot all start` skips (and says so) any bot that's disabled in config, rather than
starting something you haven't turned on.

---

## Market hours (monitor bot only)

```toml
[market_hours]
open  = "07:30"
close = "23:00"
days  = ["mon", "tue", "wed", "thu", "fri"]
timezone = "Europe/Berlin"   # inherited from [agent]
```

This is checked on every monitor cycle, independent of scheduling — the monitor
skips the broker call entirely outside this window, so a 1-minute interval is
cheap even if you forget to set reasonable hours.

To run outside market hours for testing:

```bash
./sc-agent monitor --force
```

---

## Today/tomorrow horizon (calendar only)

The earnings bot fires at each of `earnings.times`, but which calendar day a run
checks is decided independently, by `earnings.tomorrow_from`: a run at or after
that wall-clock time checks **tomorrow's** earnings calendar; before it,
**today's**. The shipped times (07:30 / 15:15 / 22:45) all sit before the 23:45
boundary, so every run currently evaluates today — see
[Earnings digest](earnings.md).

---

## Logs

Each bot writes to its own log under `data/` (`monitor.log`, `chat.log`,
`earnings.log`, …). None are rotated automatically; rotate manually or with
`logrotate` if they grow large.

```bash
tail -f data/monitor.log
grep "SELL\|BUY" data/monitor.log
```
