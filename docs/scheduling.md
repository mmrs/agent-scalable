# Scheduling

## There is nothing to schedule

The monitor runs **inside the server**, on a clock-aligned cron (`agent.monitor.cron`,
every minute on the :00 second in the schedule zone) with `agent.monitor.interval` beside
it as the duration the market-hours math reads — a test fails the build if the two ever
disagree. Start the server and monitoring starts; stop it and monitoring stops.

That retires a whole apparatus: a crontab entry, a pidfile, a lockfile, and the four
hundred lines that managed them. It also retires a class of failure that has no
equivalent here — a scheduled job firing against a binary that has been moved, renamed
or deleted.

**Cycles cannot overlap.** Each schedule carries a ShedLock (`@SchedulerLock`), which is
what replaces `monitor.lock` — and unlike the old fixed-rate guarantee it also holds if a
second instance is ever started against the same database. A manual
`monitor_run_cycle` waits for a scheduled one rather than running alongside it — the two
read and write the same alert state, and interleaving them would let one overwrite
readings the other had just taken.

**The earnings digest is one of the other five**, and the same guarantee does not cover
it: a lock serialises a task against *itself*, and says nothing about two
different schedules. They share nothing that needs protecting — the digest keeps no
state and writes none — which is why it needs none. It ticks every
`agent.earnings.tick` and fires on the minute matching a configured slot — or late,
when the shared scheduler thread was busy past the slot minute: a slot that fell
between two ticks fires on the next tick rather than never, though never across
midnight and never for slots from before the process started. A once-per-slot guard
keeps sixty ticks inside a minute from becoming sixty cards. See
[Earnings](earnings.md).

### Trade history sync

**The smallest of the six**: `TradeHistorySyncScheduleService` fires on
`agent.broker.history-sync-cron` (every ten minutes, clock-aligned, with
`history-sync-interval` as the duration status wording reads) and does one thing — call the same
cache-aware fetch a report used to call itself, so the trade history cache stays warm
whether or not anyone has asked for a P&L report lately.

`report_pnl` no longer talks to the broker at all; it only reads what this sync
last wrote. That split exists because the fetch used to run inline inside the report
request, which meant a report nobody had asked for in a while could silently miss a
trade that aged out of the live window between two requests — see
[Configuration](configuration.md#broker-market-notifications) for what the window and
cache settings mean now that they answer to this schedule instead.

A tick that fails logs a warning and returns rather than throwing, for the same reason
the monitor's cycle does: a scheduled task that throws is never rescheduled, which
would end syncing entirely with nothing but that one log line to show it happened. The
next tick simply tries again.

### The other four

`EarningsCalendarScheduleService` sweeps the stored earnings calendar hourly
(`agent.earnings.calendar.cron`), so a reporting date the provider moves is followed
rather than believed once. `ReminderScheduleService` ticks every minute
(`agent.reminders.cron`) and delivers whatever came due, inside `agent.reminders.grace`
of its slot — see [Configuration](configuration.md#reminders--what-the-user-asked-to-be-told).

`PowerScheduleService` reads the host's own power source every `agent.power.poll` and
warns the chat once the machine has been on battery for `agent.power.alert-after`. It is
the one ticker with no `@SchedulerLock`: that lock stops two instances doing one job
twice, and this reading is the host's own.

`DailyPnlNoticeService` fires once after the close (`agent.pnl-notice.cron`, 23:15 Berlin —
after the 23:10 sync that carries the last fills, and on the minute the smart socket cuts
mains, which the host rides out on battery until 23:30)
on `agent.pnl-notice.days` and pushes what the day realized — the same Daily row the P&L
report renders, read from `PnlReport` rather than summed again. `agent.pnl-notice.amounts`
decides whether the euro figure travels: it is the one pushed message that carries one, and
false redacts it the way every verdict alert is redacted unconditionally.
`agent.pnl-notice.when-nothing-sold` keeps the notice on a day with no sales, so silence
stays diagnostic rather than ambiguous — and the running line below is carried there too, so
a quiet day still says where the month stands.

`agent.pnl-notice.running` is the period the day is read against, on the 📅 line: MONTH since
23.09.2026, WEEK or YEAR if that reads better, and never DAY, which the binding rejects
because the day is already the line above it. It is absent rather than zero when no sale has
landed in the period at all. `agent.pnl-notice.closes` adds a 🏁 line for each longer period
ending that day — the week on a Friday, the month on its last weekday, the year on 31
December — as extra lines on the one message rather than extra messages, since nothing else
should fire into the 23:15 window. It is empty as shipped, so the notice is the day and the
month it sits in; a period named in both keys reports once, as a result, and the running line
gives way.

It is also boot-ticked, and harmless there because it refuses to send before
`agent.market-hours.close`: a daytime restart says nothing, and a restart between the close
and midnight still sends the day its cron already missed.

Seven `@Scheduled` methods, and `spring.task.scheduling.pool.size` is set to match. Boot's
default of one thread for all of them queued the monitor's one-minute cycle behind the
ten-minute trade-history sync; an eighth job added without raising the pool reintroduces
that for whichever job loses the race.

---

## What the operating system is still for

Starting the JVM at login, and restarting it if it dies. **Supervision, not timing** —
and the distinction is the one worth being precise about, because the same tool does both
jobs on macOS and the previous system used it for the other one.

| | Retired job | Supervisor |
|---|---|---|
| macOS | `StartInterval 60` — launchd *is* the clock | `KeepAlive` — launchd restarts the process |
| Frequency | spawns a fresh process every minute | starts one process, once |
| Who keeps time | launchd | the JVM, with `@Scheduled` |

A `StartInterval` creeping into the supervisor definition would spawn a second server
every minute, each monitoring the same account. A test asserts it is absent.

`SupervisorDescriptorService` renders the definition for the platform it is on — a launchd
agent on macOS, a systemd unit on Linux. Those are the two the server runs on; any
other host gets instructions to start it by hand rather than a supervisor file. One
seam, and the values are escaped for each: XML entities for the plist,
doubled `%` for systemd, because a directory named `R&D` is legal on a filesystem and
fatal in an unescaped plist.

**The application never touches the supervisor.** Nothing in it runs `launchctl` or
`systemctl`, writes into `~/Library/LaunchAgents`, or checks what is loaded; the server
behaves identically whether launchd, systemd or a terminal started it.
`SupervisorDescriptorService` only renders the text — no command emits the file, so installing
supervision means writing the definition out yourself and loading it, the operator's own
deliberate action. The commands below assume that file is already in place.

### macOS

A **LaunchAgent**, not a LaunchDaemon. A daemon runs outside the user session, so it never sees
the user's `~/.config/scalable-cli/` — which is where `sc` keeps the session it authenticates with.

```bash
launchctl load ~/Library/LaunchAgents/com.scalable-agent.server.plist
launchctl list | grep scalable
```

The definition sets `PATH` explicitly. A supervised process never sees a login shell's
environment, and `java` is usually not on the bare one — which presents as a service that
starts and immediately dies.

### Linux

```bash
systemctl --user enable --now agent-scalable
journalctl --user -u agent-scalable -f
```

`Restart=always`, `RestartSec=10`, and the working directory set explicitly.

The deployed unit runs `bin/run-prod.sh` rather than the `java -jar` line
`SupervisorDescriptorService` renders, because that script already owns PATH and reads
`secret/prod.yaml` — see [Deploying](../CLAUDE.md). The descriptor stays the generic
form for a host that has neither. `loginctl enable-linger` is set, so the unit starts
at boot rather than at login; without it nothing monitors until somebody logs in.

---

## Launch from the repository root

Whatever supervises it, the working directory must be the repository root.
`agent.reports.output-dir` is relative: launched from anywhere else, reports land beside
the real archive rather than in it, and `report_list` returns nothing while the files sit
somewhere else entirely.

The same applies to `secret/`: the profile files import `./secret/dev.yaml`, one candidate
path only. There were two — the second was a `../secret/` fallback from when the project
lived in a subdirectory and the suite ran from there, and it silently loaded the real
credentials into tests. Moving the project to the root removed the directory that made two
candidates seem necessary.

---

## Market hours

```yaml
market-hours:
  zone: "Europe/Berlin"
  open: "07:30"
  close: "23:00"
  days: [MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY]
```

Outside the window a cycle is skipped rather than run and discarded. The zone is carried
explicitly rather than inherited from the host, so a laptop that travels does not change
when the market appears to open.

This also defines what counts as a missed cycle: coverage is measured in market hours, so
a weekend is not an outage and a missed trading day is.

---

## Knowing it is actually running

The failure that matters is not a crash — it is a monitor that stopped quietly while
everything else kept answering.

- **`portfolio_status`** carries `monitoringCurrent` and a sentence saying how
  current the figures are. It is computed from the stored last-cycle timestamp, so it is
  answerable *while* the monitor is down.
- **`background_status`** reports the monitor, the earnings digest, report output, the
  chat poller, market data, the trade-history sync and reminders, each with whether it is
  configured and why it is in that state, so "off" is never ambiguous.
- **A deployment announces itself to the chat, on the prod profile only.** One message when
  the application is ready, covering the same components the tool reports and reading
  the same `BackgroundStatusService` — so which components are working is decided in one
  place and the two cannot disagree about it.

  The *wording* is deliberately different, as the desktop banner's is from Telegram's. The
  tool is read by a model diagnosing a fault, so it states configuration: `writing to
  output`, `a key is set`. The notice is read by a person on a phone, so a working component
  says what they can now do — `ask me for the portfolio, P&L or market brief`. A component
  that is **not** working keeps the diagnostic instead, because that is the moment the
  configuration is the answer.

  The header counts what needs attention rather than always claiming health: a notification
  preview shows the first line and nothing else, so a header that always read "all
  operational" would be the bug. It carries the session and agent mode like any other pushed
  message, and that check doubles as the cheapest proof the broker CLI works at all on a
  machine that has just been redeployed.
- **The monitor alarms once when it breaks and once when it recovers.** Only a cycle that
  actually ran counts as recovery. A continuing outage stays quiet rather than repeating
  itself every interval.
- **The host says when it is running out of power**, which is the one outage that is not a
  fault: a laptop off main power shuts itself down, and before this the first sign was the
  agent going quiet — indistinguishable from a crash. Same once-and-once shape as the monitor
  alarm, and the all-clear is sent only if the warning was.
- **A stop announces itself too**, on `ContextClosedEvent` and on the prod profile only. It
  carries the uptime and the host's power state and infers nothing from them — the agent is
  never told why it was stopped. What it removes is the ambiguity after an ON BATTERY warning:
  a notice means the host went down as arranged, and silence still means something went wrong.
  It cannot cover a `SIGKILL`, an OOM, or a plug pulled from the wall.

Because the cycle clock lives in the database, a restart does not reset any of this. That
is the point of storing it there: the server is redeployed, and alert state that lived in
the process would mean every open position announcing itself again on the next boot — a
burst of alerts caused by a deployment rather than by the market.
