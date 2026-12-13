# Scheduling

## There is nothing to schedule

The monitor runs **inside the server**, on a clock-aligned cron (`agent.monitor.cron`,
every minute on the :00 second in `agent.market-hours.zone`); the market-hours math reads the
gap between two firings from that same cron, so no second setting can disagree with it. Start the server and monitoring starts; stop it and monitoring stops.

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

### Trade history sync

**The smallest schedule**: `TradeHistorySyncScheduleService` fires on
`agent.broker.history-sync-cron` (every ten minutes, clock-aligned; status wording reads the
gap between two firings from it) and does one thing — call the same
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

### Scheduled reports

`ReportScheduleService` ticks every minute (`agent.scheduled-reports.tick`) and generates
whichever report kinds have come due on their own crons — `agent.scheduled-reports.pnl`,
`.volume`, `.projection`, `.cash-flow`, `.portfolio`, `.market`, `.alerts` and `.earnings-reaction`,
each switched by `enabled` and read as Berlin wall time. One tick for all eight rather than a timer each: one lock, one thread, and a window measured from
the previous tick, so a firing that lands while a model run takes its minutes is found by the
next tick instead of skipped.

As shipped: the portfolio brief with research and the market brief, both at 16:30 and again at
22:15, after the US close, each rewriting the day's file — the market brief with closing figures,
since intraday index levels are often not findable an hour into the session; the P&L, the trading
volume report, the cash flow report and the alert journal every quarter hour from 06:00 to 23:45,
weekdays — 72 firings each, of which the last two never run because the host is already off; and
the projection hourly at a quarter past, 06:15 to 23:15.

Every one of them fires at 23:15, the first firing after the 23:10 sync — the first to carry
every fill and cash movement up to the 23:00 close — and the last before the 23:30 poweroff, so
the day's last file of each is its closing one. That firing must survive any change to the crons.
When several fall due in one minute they queue: P&L, volume, projection, cash flow.

The volume and cash flow reports read only the store, like the P&L, so a quarter hour costs
nothing; the sync refreshes the store every ten minutes, so firing more often would re-render
unchanged figures. Each run overwrites the day's file rather than adding one.

The projection is the one of these that reads the broker — the total, the cash balance and the
holdings, three reads a run — which is why it is hourly rather than quarter-hourly. A run without
the total writes its page anyway, saying why, and is recorded as failed.

The cash flow report reads only the cash store, which the sync fills from the transaction pages
it already fetches: money paid in and taken out, per day, week, month and year, as the broker
labelled each movement. The headline is Overall — the whole history — then this week, month and
year; there is no Today card, since most days move no cash. Each period carries its cumulative
net, which the chart plots in its own panel above the period's flows, as the P&L does. Where
`agent.projection.excluded-descriptions` leaves movements out of net contribution, the page
names the projection's figure, the gap to Overall and each movement, through the projection's
own rule, so the two reports can differ only by what is listed. It has no MCP tool. Chat sends
the newest file through `report_send`, and takes the figures from `portfolio_cash_flow`.

The earnings reaction report runs twice a weekday. At 23:05: after the 23:00 session close, so every
window it measures has its closing bar, and before the 23:15 mains cut. At 07:45: after the 07:30
calendar refresh, so an actual published overnight is on the page by morning; its windows still wait
for the evening. It reads the stored earnings calendar and the stored daily bars, nothing else: no
broker call beyond the cached session check, no provider request, no tokens. For each report it
shows the change after 1, 5, 10, 20, 30 and 90 trading days, all from the close of the last session
before the reporting date. It is one rolling file, not one per day, since every build holds the
whole history. Held and watched come from the last full calendar sweep, which records them from the
portfolio read it already makes.
The morning digest repeats the 1- and 5-day windows that closed at the last session, and cards
yesterday's reporters; see [earnings.md](earnings.md).

The P&L is generated through the day rather than once at the end of it: realized P/L moves
whenever a sale settles. It costs no broker call at all — the trades come from the store the
10-minute sync keeps warm, the FIFO matching is pure, and the session badge is served from the
cache the monitor refreshes every minute. It took a full snapshot until that snapshot was found
to supply only a configured currency and two badges. Its 23:15 firing is load-bearing and must stay in whatever set the
cron produces: it follows the 23:10 sync, it is the last before the host powers off at 23:30,
and the close notice is written beside it.

The alert journal is the odd one: it runs no model and reads no portfolio, because it renders
journal rows the monitor already wrote. Its whole broker cost is the `sc whoami` behind its
session badge. That is why it can run seventy times a day where the others run once.

The quarter matters for the alert journal: the market window ends inclusively, so the 23:00
cycle still runs and journals, and the 23:00 firing renders the day without it. It is 23:15 that
renders the day complete. A half-hourly cron has no firing between 23:00 and the 23:30 poweroff,
so it needs an offset — `0 10/30` — to say the same thing.

The alert journal was inlined in `index.html` before, which is rewritten only when a report
is written — so the alert table stood still from one model-written report to the next,
the hours it is the only thing on that page that changes.

The P&L and a research-free brief call the report tools in-process and spend no tokens. Portfolio research and the market brief run through the chat
provider named by `agent.scheduled-reports.model-provider`, on its report model and the reports'
own effort (see [Configuration](configuration.md#scheduled-reports)), fresh and never resuming the
chat's conversation, under the same allow-list chat uses with that provider; each run is recorded in `chat_audit` as `scheduled-<kind>-<date>`. A run only counts if
the file appears — a failed research run falls back to the research-free brief, a failed
market brief writes nothing. Nothing is sent to chat: each file lands in its kind's folder
under `output/reports/` (`output/reports/Cash Flow/`, `output/reports/Realized P&L/` …) and on the root's
`index.html`. There is no separate status line for them: `background_status` folds the
times into its `reports` line (`auto: brief 16:30, P&L next 14:45, alerts next 14:45,
market next 16:30`) and adds a run
only when it failed or fell back — a success is silent. The deploy notice shows the same times
as a column of its table. A kind that fires again within the day is written `next 14:45` rather
than `14:45`: four runs an hour have a next firing, not a slot, and the bare time invited the
reader to expect one run.

Two guarantees keep it from spending twice. A report of that kind already written after the
firing time counts as the firing's run, so a restart cannot repeat it. And the window opens at
construction, so the boot tick finds nothing due and a firing missed while the host was off —
the socket's 23:15–07:25 window — is not caught up. The P&L's 23:15 sits inside the battery
window; past 23:30 it would never run on a weeknight.

Ten `@Scheduled` methods, and `spring.task.scheduling.pool.size` is set to match. Boot's
default of one thread for all of them queued the monitor's one-minute cycle behind the
ten-minute trade-history sync; an eleventh job added without raising the pool reintroduces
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
- **`background_status`** reports the monitor, the earnings digest and its coverage, report
  output with the report schedule, the chat poller, market data, the trade-history sync,
  reminders and the host's power, each with whether it is configured and why it is in that
  state, so "off" is never ambiguous.
- **A deployment announces itself to the chat, on the prod profile only.** One message when
  the application is ready, covering the same components the tool reports and reading
  the same `BackgroundStatusService` — so which components are working is decided in one
  place and the two cannot disagree about it.

  The *wording* is deliberately different, as the desktop banner's is from Telegram's. The
  tool is read by a model diagnosing a fault, so it states configuration: `writing to
  output`, `a key is set`. The notice is read by a person on a phone, so it is a short
  monospace table: each working component with a plain phrase — `watching your holdings`,
  `digest on report days` — and the report times as a column under `reports`. A component
  that is **not** working leaves the table and follows it with its full diagnostic, because
  that is the moment the configuration is the answer, and a long reason would break the
  columns. The mode line on top is the chat header's own, `🔐 READ-ONLY ✅ · 🤖 MONITOR`.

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
