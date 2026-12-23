# Scheduling

## There is nothing to schedule

The monitor runs **inside the server**, on a clock-aligned cron (`agent.ingest.snapshot.cron`, every
minute on the :00 second in `agent.market-hours.zone`); the market-hours math reads the gap between
two firings from that same cron, so no second setting can disagree with it. Start the server and
monitoring starts; stop it and monitoring stops.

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

**The earnings digest is one of the other schedules**, and the same guarantee does not cover
it: a lock serialises a task against *itself*, and says nothing about two
different schedules. They share nothing that needs protecting — the digest keeps no
state and writes none — which is why it needs none. It ticks on
`agent.earnings.cron` and fires on the minute matching a configured slot — or late,
when the shared scheduler thread was busy past the slot minute: a slot that fell
between two ticks fires on the next tick rather than never, though never across
midnight and never for slots from before the process started. A once-per-slot guard
keeps sixty ticks inside a minute from becoming sixty cards. See
[Earnings](earnings.md).

### The ingest: what reads the broker, and when

Three datasets, each on its own cron, all live on the console and all read in
`agent.market-hours.zone`:

| Dataset | Cron | Shipped | Floor | What it stores |
|---|---|---|---|---|
| `SNAPSHOT` | `agent.ingest.snapshot.cron` | every minute, market hours | 30s | holdings, watchlist, the account's total and cash; the monitor evaluates its rules on them |
| `TRANSACTIONS` | `agent.ingest.transactions.cron` | every 10 minutes | 2m | trades, cash movements, income, and a few detail reads for tax and prices |
| `SESSION` | `agent.ingest.session.cron` | every 15 minutes | 1m | the session's mode |

`"-"` stops one. The floors are `agent.ingest-floor.*` in `application.yaml`, so the console that sets
a cadence cannot lower them. A changed cron applies from its next firing, with no restart.

Nothing else reads the broker. Console pages, tools, chat, briefs and notices answer from what was
stored, and `ingest_state` holds when each dataset was last tried, last succeeded and why it last
failed. `ingest_refresh` is the one read on request; inside the floor, during a read or during a
pause it returns the stored copy and says so.

**A refusal pauses everything.** When the broker refuses any read for rate, every scheduled read
stops for `agent.monitor.rate-limit-cool-off`. Only time ends the pause.

**A stored dataset tells the open pages.** The console holds a server-sent event stream that names
what was stored; a page re-reads it then, not on a clock.

### Trade history sync

`report_pnl` and its page never talk to the broker; they read what the transactions ingest last
wrote. The fetch once ran inside the report request, so a report nobody had asked for in a while
could miss a trade that aged out of the live window between two requests — see
[Configuration](configuration.md#broker-market-notifications) for the window and cache settings.

Once the trades are stored the read counts as done. A detail read refused after that ends the
batch, and pauses the broker if it was refused for rate, but does not mark the trades stale.

A tick that fails logs a warning and returns rather than throwing: a scheduled task that throws is
never rescheduled, which would end syncing with one log line to show it. The next tick tries again.

### The other five

`EarningsCalendarScheduleService` sweeps the stored earnings calendar hourly
(`agent.earnings.calendar.cron`), so a reporting date the provider moves is followed
rather than believed once. `ReminderScheduleService` ticks every minute
(`agent.reminders.cron`) and delivers whatever came due, inside `agent.reminders.grace`
of its slot — see [Configuration](configuration.md#reminders--what-the-user-asked-to-be-told).

`SessionExpiryScheduleService` reads the `sc` session file every five minutes
(`agent.broker.session-expiry.cron`), with no broker call. A sign-in lasts seven days from when
it began, and nothing reports that end, so the agent records when it first sees each sign-in
and reminds the chat `remind-before` ahead of the estimated end. When the file stops holding a
session, it says the session has ended. Both messages invite `/login`; neither signs in. It is
boot-ticked so a sign-in's countdown starts at launch, except where `cron` is `"-"`: the dev
profile reads the real session file with the real bot token, and its boot tick would remind twice.

`PowerScheduleService` reads the host's own power source every `agent.power.poll` and
warns the chat once the machine has been on battery for `agent.power.alert-after`. It is
the one ticker with no `@SchedulerLock`: that lock stops two instances doing one job
twice, and this reading is the host's own.

`DailyPnlNoticeService` fires once after the close (`agent.pnl-notice.cron`, 23:15 Berlin — after
the 23:10 sync that carries the last fills, and on the minute the smart socket cuts mains, which the
host rides out on battery until 23:30) on `agent.pnl-notice.days` and pushes what the day realized —
the same Daily row the P&L page shows, read from `PnlReport` rather than summed again.
`agent.pnl-notice.amounts` decides whether the euro figure travels: it is the one pushed message
that carries one, and false redacts it the way every verdict alert is redacted unconditionally.
`agent.pnl-notice.when-nothing-sold` keeps the notice on a day with no sales, so silence stays
diagnostic rather than ambiguous — and the running line below is carried there too, so a quiet day
still says where the month stands.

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

### Scheduled reports

`ResearchScheduleService` ticks every minute (`agent.research.tick`) and runs whichever of the two
model-backed briefs has come due on its own crons, `agent.research.portfolio` and
`agent.research.market`, read as Berlin wall time. As shipped both run at 16:30, an hour into the US
session, and at 22:15, after its close, on weekdays; the two queue in the same minute, never overlap.

They run on the provider named by `agent.research.model-provider`, on that provider's report model
and `agent.research.model-effort` (see [Configuration](configuration.md#scheduled-reports)), fresh
and never resuming the chat's conversation, under the same allow-list chat uses with that provider.
Each run is recorded in `chat_audit` as `scheduled-<kind>-<date>` and shares that provider's account
limit. The prompt carries the time in Berlin and New York and the names to research, so the child
needs no portfolio tool; if the names cannot be read, no model is started.

Each run is one record in `research`, kept `agent.research.retention`, and the console lists every one.
A run counts only if it stored its result: one that ended without, or never reached its model, is a
failed row with the reason, never an empty page. Opening a brief shows its findings beside figures
read from the store at that moment. Nothing is sent to chat. `background_status` folds the
next times into its `reports` line and names a run only when it failed; the deploy notice shows
the same times.

Two guarantees keep it from spending twice. A brief of that kind already stored after the
firing time counts as the firing's run, so a restart cannot repeat it. And the window opens at
construction, so a firing missed while the host was off is not caught up.

**The other reports have no schedule.** Realized P&L, trading volume, cash flow, projection, earnings
reaction and the alert journal are console pages built from the stores each time one is opened, so
each is as fresh as the data under it.

Every scheduled job has its own thread (`spring.task.scheduling.pool.size`). Boot's
default of one thread for all of them queued the monitor's one-minute cycle behind the
ten-minute sync; `SchedulerHasAThreadPerJobTest` fails the build when a job is added without
raising the pool.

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
`secret/prod.yaml` — see [Deploying](../AGENTS.md). The descriptor stays the generic
form for a host that has neither. `loginctl enable-linger` is set, so the unit starts
at boot rather than at login; without it nothing monitors until somebody logs in.

---

## Launch from the repository root

Whatever supervises it, the working directory must be the repository root: `output/`,
`playbooks/` and `mcp/chat/` are relative to it.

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
  open: "06:00"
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
- **`background_status`** reports the monitor, the earnings digest and its coverage, the briefs'
  schedule, the chat poller, market data, the trade-history sync, reminders and the host's power,
  each with whether it is configured and why it is in that state, so "off" is never ambiguous.
- **A deployment announces itself to the chat, on the prod profile only.** One message when
  the application is ready, covering the same components the tool reports and reading
  the same `BackgroundStatusService` — so which components are working is decided in one
  place and the two cannot disagree about it.

  The *wording* is deliberately different, as the desktop banner's is from Telegram's. The tool is
  read by a model diagnosing a fault, so it states configuration, such as `a key is set`. The notice
  is read by a person on a phone, so it is a short monospace table: each working component with a
  plain phrase — `watching your holdings`, `digest on report days` — and the briefs' times as a
  column under `reports`. A component that is **not** working leaves the table and follows it with
  its full diagnostic, because that is the moment the configuration is the answer, and a long reason
  would break the columns. The mode line on top is the chat header's own, `🔐 READ-ONLY ✅ · 🤖
  MONITOR`.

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
