# Configuration

## The shape of it

Two questions decide where a value lives: *is it a credential?* and *may it come from a
database?*

```
settings collection (MongoDB)              every unprotected agent.* tunable
src/main/resources/settings-seed.yaml      its shipped defaults, inserted when missing
src/main/resources/application.yaml        protected settings, host paths; secrets as ${VARIABLE}
src/main/resources/application-dev.yaml    profile override: local database
src/main/resources/application-prod.yaml   profile override: import the secrets
secret/dev.yaml, secret/prod.yaml          the variable values — git-ignored
```

The instrument table is not a file: it lives in the `instruments` MongoDB collection,
seeded by migration 002 and changed through the `instrument_override` tool.

`application.yaml` and the seed together declare **everything the application reads**,
including each secret as a bare `${VARIABLE}` with no value; no key is in both. The profile files gate: dev points at a local
database, prod imports the secrets file. `secret/*.yaml` contains nothing but variable
assignments.

The rule this keeps: nothing tracked ever holds a credential, and a build-failing test
enforces it rather than a comment asking nicely.

### Why not just environment variables?

They work — a real environment variable outranks anything in the files, so a supervisor
that exports `MONGO_URI` needs no secrets file at all. The files exist because relaxed
binding is invisible: nothing on disk would otherwise say *which* variables matter, and
a mistyped name shows up as a server quietly running on the wrong database rather than
as an error.

### No defaults for secrets

`application.yaml` declares them as `${MONGO_URI}`-style references. A parent that
supplies a fallback is a parent that decides what happens when a secret is missing, and
the answer would be wrong for at least one profile — a working localhost default is
exactly how production state lands in the dev database.

---

## Settings in the database

Every `agent.*` tunable that is not protected lives in the `settings` collection, one
document per key: `{_id: "agent.watch.enabled", value: false, changedAt, changedBy}`. A
list is an array, a duration a string such as `"5m"` — the shapes the yaml used.

```
 settings (DB) ──every agent.settings.reconcile ("15m"), and once at start──▶ running config ──▶ services
```

- **At start**, before any bean binds, `SettingsPropertySourceInitializer` inserts every
  key of `settings-seed.yaml` the collection lacks and adds the collection to Spring's
  environment, below the yaml files. An existing key is never overwritten by the seed; a
  default that must change for an existing database ships as a Mongock migration.
- **Every 15 minutes**, and at once after a console save, `SettingsService` re-reads the whole collection. A change is validated
  by binding every record as startup does, then applied whole and written to
  `settings_audit` with source `sync`, and `output/reports/Settings/Settings.txt` is rewritten with
  every value — one file, always the latest, as the copy outside the database (the history is
  `settings_audit`'s). An invalid change is refused, the previous values stay in force,
  and `background_status` says so under `settings`.
- **Live or restart.** Most keys are read at the moment of use, so a change applies at
  their next use: the watch band, the verdict lines and ladders, alert routing, prices,
  projection, earnings, reminders, market hours, report names and sizes, and the P/L
  notice's content, each scheduled report's on/off switch and times, the power warning's
  delay, the session-expiry reminder's lifetime and lead, and the rate-limit cool-off.
  `SettingsCatalogue.LIVE` lists them, each proven by a test that changes it and reads it back from its reader.
  The other crons, intervals, the other job switches, the zones and connection settings (broker and
  market clients, notifier, power watch) apply at the next start; `background_status` and the console list such a change as pending until
  then.
- **Protected keys** stay in `application.yaml`, which beats the database: chat and its
  allow-lists, `security`, `console`, `power.shutdown-after`, the read-only `broker.sign-in`,
  the broker CLI and session paths, `broker.fixtures`, `market.api-key`,
  `reports.output-dir` and `reports.logo-cache-dir`, and `settings.reconcile` itself. A
  document for one of them is skipped and logged. `SettingsSeedTest` fails the build if
  one reaches the seed. Profile files sit above the database too, so a key the dev or
  test profile overrides keeps its profile value.

**From the console**, `/console/settings` lists every stored key with its value, the seed's
default, live or restart, and whether it waits for a restart. Saving checks the value against what
is stored, as the next sync and the next start bind it (less any key already refused there), and
only then sends a six-digit code to the authorised Telegram chat; the change is written when that code comes back, within `console.login.code-ttl`
and `attempts-per-code`. The write goes to the database, then the sync runs at once, so a live key
is in force before the page reloads. A value that would break a stored set that binds today is
refused before any code. If the stored set is already refused over another key (a bad mongosh
edit), the value is still saved, and the page says it is not in force yet and why: repair each bad
key in turn, and the held change applies with the sync that binds, recorded as the console's. A
value that adds a problem of its own is always refused. While the stored set is refused the next
start fails too, since startup binds what is stored: the page and `background_status` say so, and
the repair is due before the nightly power cycle. A key that is not stored, is protected, or is held by a profile
file or an environment variable is refused before any code. "Reset to default" writes the seed's
value through the same code. The page's history is `settings_audit`, where a console change has
source `console`. No MCP tool and no chat path writes settings; `OnlyTheConsoleWritesSettingsTest`
fails the build if one could.

The page groups its sections under Alerts, Earnings & reminders, Reports & data and System, a
section's on/off switch first, with a search across names and descriptions. Each value gets a
control that fits it: on/off, chips for a list of kinds or days, a stepper for a number, an amount
and a unit for a duration, a time picker, and one field per entry for a list, with ＋ and ✕. After
saving, confirming or cancelling, the page returns to that setting with its section open, and the
code is asked for right under it. The page shows the latest five changes; the whole history is on
the Activity page.

The console's **Activity** page (`/console/activity`, 📜 in the drawer) reads two collections
together, newest first, twenty to a page and grouped by day: `settings_audit` for settings changes
and `activity_events` for everything else. That is what happened to the account (a sign-in and the
device it named, a sign-out, a device's sign-in ended from the profile, signing out everywhere, a
replayed token, the hour's sign-in codes running out), what the agent changed on request (an
instrument override with the sentence that asked for it, a reminder set or stopped), and each start
and stop of the production agent with the jar it ran. Filters narrow it to settings, sign-ins,
security, the agent or the system, each with its count. The page only reads; an event never holds
the address or a code, and a failed write is logged and never stops the action it describes.

The **Holdings & Watchlist** page (`/console/holdings`, 📈 in the drawer) lists every instrument the
price store holds a day for, tagged Holding (open units in the stored trades, or held at the last
earnings sweep), Watch (priced, never bought) or Sold, each with its newest stored price — on a trading day the
last one the monitor saw — and a search by name, symbol or ISIN that filters as it is typed. Chips pick the view — All,
Holdings, Watchlist, Sold, or ★ Starred, the names starred with the star on each row; the starred
names and the view last used are kept in that browser, and the page opens on that view. The
prices, and an open popup, refresh every thirty seconds while the page is in view. One
opens in a popup over the list, with its logo where a report has already cached one, its stored
daily prices as a line with the day's observed range, over presets or a chosen
from and to date; hovering or tapping a day on the chart or in the table shows that day's open, high, low and
close exactly as stored. Days seeded from the broker's chart show a close only, and a suspected
split is marked. Beside it sit the last and next report dates from the stored earnings calendar, and the report
dates inside the range are dotted on the chart.
It reads the database through the `holdings` package and never asks the broker.

The **Transactions** page (`/console/transactions`, 💸 in the drawer) lists every stored row of
`broker_transactions` — buys, sells, deposits, withdrawals, dividends, interest, tax and tax refunds,
and any kind the broker adds later — newest first, grouped by day, twenty-five to a page. It filters
by type (the kinds actually stored), money in or out (the stored amount's sign), name or ISIN, and a
date range. It shows the stored figures only: the amount, the units, and the tax, fees and gross
amount where the detail record was read; nothing is computed. It reads the database through the
`transactions` package and never asks the broker, so it shows what the syncs last wrote;
`ConsoleIsWalledOffTest` keeps that package away from the broker client, its services, MCP and chat.

The **Jobs** page (`/console/jobs`, ⏱️) lists every scheduled job from Spring's own registry, in
one fixed order so a refresh never moves a card, and each scheduled report as a job of its own
right after the report tick that runs it: its schedule, its next run, and its last ten runs, each
with its length and outcome, and how many of the last day's ran clean, warned or failed. Every run
is stored in `job_runs` and removed `agent.jobs.keep-runs-for` after it started (set in `application.yaml`,
seven days: every job together writes about thirteen thousand rows a day), so the history survives
a restart; the last day's runs are also held in memory, loaded on a scheduler thread as runs
finish, so the page reads no database at all and refreshes every second even while it is
unreachable. Runs are recorded by a decorator on the scheduler, and the warnings and errors a run
logs are kept with it: most jobs here catch their own failures to stay scheduled, so a logged
warning is how a failed run shows. A report runs as a nested run inside the tick: it shows as
running while it generates (the 'running now' count names the report, not the tick around it),
keeps its own warnings, and its outcome is stated by the scheduler, not read from its text, though
a run that logged a warning reads as one, the warning as its note; with the tick off, or the report
switched off, it shows as Off. The scheduler pushes the reports' names, crons and switches to the
page's monitor, so a page view never calls into the scheduler. Any other job switched off in its
settings is not scheduled and does not appear. The **Health** page, which like Jobs refreshes
itself every second, (`/console/health`, 🩺) shows this process (profile, uptime, jar, Java), its
memory, the host (load, CPU, memory, disk), the database (a ping every refresh, its size at most
once a minute, its version once), the settings sync, the jobs and the power source. Neither looks
at the broker or its session: the `jobs` and `health` packages are kept from the broker client, its
services, MCP and chat by `ConsoleIsWalledOffTest`, like `transactions`, and from the `schedule`
package too.

What a setting means comes from `settings-descriptions.yaml`, written for the person changing it,
or else from the comment above the key in `settings-seed.yaml`. Every start writes the description
into the key's document, and never its value. `SettingsStoreTest` fails the build if the
descriptions file names a key that does not exist.

To change a value by hand:

```js
use agent-scalable
db.settings.updateOne({_id: "agent.watch.enabled"},
                      {$set: {value: true, changedAt: new Date(), changedBy: "mongosh"}})
```

`changedAt` is for the reader; the sync compares values, so an edit that forgets it is
still seen. Rolling back to a jar from before this change reads the yaml again and ignores
the collection, which stays.

## Secrets

```bash
cp secret/dev.yaml.example secret/dev.yaml     # the dev profile
cp secret/prod.yaml.example secret/prod.yaml   # the real account
```

| Variable | What it is |
|---|---|
| `MONGO_URI` | The database. Dev supplies localhost itself; prod requires this. |
| `AGENT_TOKEN` | Bearer token for the MCP endpoint. **Minimum 32 characters, no default** — absent means the server refuses to start. |
| `TELEGRAM_BOT_TOKEN` | The bot. Set it only on the machine that owns alert delivery. |
| `TELEGRAM_CHAT_ID` | The one chat the agent answers. Exact match, not a prefix or a list. |
| `FINNHUB_API_KEY` | Earnings and quotes. Empty is a working state: no market data rather than a startup failure. |
| `CONSOLE_EMAIL` | The one address that may sign in to the console. Empty refuses every sign-in — never "anyone". |
| `CONSOLE_MAIL_USER` | A **dedicated** Gmail account that sends sign-in codes; never your own. |
| `CONSOLE_MAIL_PASSWORD` | That account's App password (2-Step Verification on). Empty leaves Telegram codes only. |
| `CONSOLE_PUBLIC_URL` | The console's outside address, for the link in a sign-in email — the host only; the app's name is appended. Empty sends no link. |
| `MONGO_CHAT_URI` | A read-only database user for the chat child's Mongo tools. Empty: chat has no database access. |
| `PUSH_VAPID_PUBLIC_KEY`, `PUSH_VAPID_PRIVATE_KEY` | The Web Push key pair, printed by `bin/vapid-keys.sh`. Empty leaves browser notifications off. |
| `PUSH_VAPID_SUBJECT` | A `mailto:` or `https:` contact the push services require. Empty leaves browser notifications off. |

**One poller per token.** Telegram permits exactly one `getUpdates` caller per bot token.
If two machines both have it, the second gets a 409 and answers nothing — while every
status surface reports it healthy. During any overlap, leave `TELEGRAM_BOT_TOKEN` unset
on the machine that is not delivering alerts.

**The database name is not in the URI.** `application.yaml` sets
`spring.mongodb.database`, so the connection string Atlas issues can be pasted exactly
as given. Atlas ends its string at `/?retryWrites=…` with nothing between the slash and
the question mark, and Spring rejects that with `Database name must not be empty` — an
error that does not obviously point at a missing path segment.

---

## Profiles

Every launch must name its profile. There is no default: it was `dev`, so a jar started without
`--spring.profiles.active` came up as a development agent, and `ProdDatabaseGuard` — being
`@Profile("prod")` — never ran to say otherwise. Naming no profile now resolves no `MONGO_URI` and
stops at placeholder resolution.

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

**dev** expects a MongoDB already listening on `localhost:27017` — the local container is started by
hand, and without it Mongock waits out the driver's server-selection timeout (~30s) and then ends the
context. There is no database-less mode — see the fixture command in the README, which starts one.

| | dev | prod |
|---|---|---|
| Database | `mongodb://localhost:27017/agent-scalable` | from `MONGO_URI` |
| Secrets file | `secret/dev.yaml` | `secret/prod.yaml` |
| If the URI is missing | cannot happen; the profile supplies it | **refuses to start** |

`ProdDatabaseGuard` refuses the prod profile when the URI is missing or points at
localhost. Without it, Spring's silent default would write production state to the dev
database and every log line would still read as success.

---

## Reference

Every value below is a key under `agent:`. The tunables live in the `settings` collection, seeded
from `settings-seed.yaml` and changed on the console's settings page; only the protected ones
(chat, security, the console, secrets, host paths, the TTL windows, and the plumbing: broker
timeouts, retries and cache windows, the calendar sweep's pacing, price-backfill batches, internal
tick schedules, logo fetching) stay in `application.yaml`, which wins over the
database, so a tunable copied there is locked against the console.

### `verdict` — what turns a holding into a signal

```yaml
verdict:
  sell-profit-pct: 5.0        # up ≥ this % vs avg cost → SELL
  buy-dip-pct: -7.0           # down ≤ this % vs avg cost → BUY
  min-abs-gain: 25.0          # ignore a SELL worth less than this
  realert:
    sell:
      up: [2.0, 1.5, 1.2]   # each list is a ladder — see below
      down: [1.5, 1.2, 1.0]
    buy:
      up: [3.0, 2.5, 2.0]
      down: [5.0, 4.0, 3.0]
    run-reset-retrace-pct: 50
```

The re-alert gate is **pure movement, no clock**. After a holding alerts at reading V it
stays quiet until the reading moves far enough *away* from V — with a separate ladder
per direction, so you can chase gains while ignoring small pullbacks. "Up" means the P&L
reading rose; "down" means it fell.

Each list is a **ladder** indexed by the streak — the count of consecutive
same-direction alerts. `up: [1.0, 0.7, 0.5]` asks 1.0 of the first continuation, 0.7 of
the second, then 0.5 forever: the last entry repeats, so a one-element list is exactly a
constant gate. The streak ends on a fire the other way, on losing standing (HOLD or
mute), or when the reading gives back `run-reset-retrace-pct` percent of the streak's
travel (start to furthest point since, sub-gate readings included) — checked every
cycle, silently. Never by time. The ladders are tuned against the monitor's cadence (`monitor.cron`):
retuning one means rethinking the other.

`min-abs-gain` suppresses a small SELL and deliberately does **not** touch a small BUY: a
handful of euros of gain is noise, a dip worth averaging down into is not.

### `monitor` — how often it looks

```yaml
monitor:
  cron: "0 * * * * *"
  rate-limit-cool-off: "15m"
```

One-minute polling is deliberate, not a leftover test setting. Cadence decides what the
rules can *see*, not merely when you hear about it: a cycle only ever knows the price at
the instant it looks, so a name that spikes and falls back inside the interval leaves no
trace at all. At thirty minutes an entire intraday round trip can happen between two
looks.

The cost is broker read volume, which is the large majority of everything the agent does.

`rate-limit-cool-off` is how long the monitor stops entirely once the broker refuses a read,
and it is not the cron's window: `cron` is how often to look when looking is allowed,
this is how long to stop when it is not. Without it, being refused makes the agent press
harder — thousands of broker calls, with the monitor down.

### `watch` — the watchlist band

```yaml
watch:
  enabled: true
  up: [6.0, 5.0, 4.0]
  down: [8.0, 6.0, 5.0]
  run-reset-retrace-pct: 50
```

A watched name has no cost basis, so the only thing sayable about it is that it moved.
Both gate the change from the **anchor** — the price it last spoke at — not from
where you first saw it. The lists are ladders exactly as under `verdict.realert`,
in percent of the price; the retrace here measures price travel.

### `alerts` — which kinds reach which channel

```yaml
alerts:
  desktop-kinds: []   # off; empty kinds is how any channel is turned off
  telegram-kinds: [SELL, BUY, WATCH, EARNINGS, REMINDER]
  browser-kinds: [SELL, BUY, WATCH, EARNINGS, REMINDER]
```

A kind reaches a channel only if named for it; an empty list is a deliberately quiet
channel, and every list is required. `browser-kinds` reaches the browsers that turned
notifications on (see `push` below) with a title only, never an amount. On-request messages — samples, reports, health
notices — bypass this. See [Alerts](alerts.md#per-channel-kinds).

### `push` — browser notifications

```yaml
push:
  public-key: "${PUSH_VAPID_PUBLIC_KEY:}"
  private-key: "${PUSH_VAPID_PRIVATE_KEY:}"
  subject: "${PUSH_VAPID_SUBJECT:}"   # mailto: or https:, the push services' contact
  ttl: "6h"
  timeout: "10s"
```

Web Push to every browser that turned notifications on from the console's Profile page,
for the kinds in `alerts.browser-kinds`. Protected: `application.yaml` only. The key pair
is a VAPID pair, made by `bin/vapid-keys.sh` and kept in `secret/*.yaml`; a new pair ends
every subscription, so make one per server and keep it. With either key empty the channel
is off and the Profile page says so.

Each message is encrypted to its browser (RFC 8291), so the push service relaying it —
Google's for Chrome, Mozilla's, Microsoft's for Edge, Apple's — sees ciphertext and the
browser's address, nothing more. Only those four services are ever dialled. `ttl` is how
long a service holds a message for a browser that is not running; `timeout` bounds one
request. A browser its service reports gone is forgotten. Subscriptions live in
`push_subscriptions`.

### `power` — the host's own power supply

```yaml
power:
  enabled: true
  poll: "15s"
  alert-after: "5m"
  read-timeout: "5s"
  shutdown-after: "15m"
```

Not a portfolio signal, but it reaches the same chat: the agent watches whether the
machine it runs on is on main power or on battery, and says so once it has been on
battery for `alert-after`. An all-clear follows when main power returns — but **only if the warning was
actually sent**, so a brief unplug nobody was told about does not produce a dangling
"restored".

`poll` is how often the source is read. On Linux that is two small files under
`/sys/class/power_supply` and costs nothing, so set it by how promptly the warning should
land rather than by what a read costs. `read-timeout` bounds the macOS `pmset` call only;
a sysfs read cannot hang, but a subprocess can, and a wedged one would hold a scheduler
thread.

`enabled` is opt-out the way `monitor.enabled` is, because a running poll pushes to a real
chat. It is off in the test profile, and off in the dev profile so two JVMs on one laptop
do not report the same unplugged cable twice.

`shutdown-after` is what the warning quotes as the deadline: with it set, the message says
both the rule ("powers itself off 15 minutes after losing main power if the lid is
closed") and the remainder ("about 10 minutes from now"). Set it to `0s` and the warning names the
condition and no figure — which is the right setting for a host with no such rule, since
naming no deadline beats naming a wrong one.

> **This is a copy.** The number that actually powers the machine off is `DELAY` in
> `/usr/local/sbin/ac-loss-shutdown`, installed as root from `systemd/host/` by
> `bin/install-host.sh` — and the copy is quoted in the last message the user reads before
> the machine goes down. `ShutdownDeadlineMatchesTheHostTest` compares this figure with the
> shipped script on every host, and the installed script with the shipped one where it
> exists. Change one, change the other — see
> [the power-loss shutdown](installation.md#the-power-loss-shutdown).

### `console` — the browser-facing part

```yaml
console:
  address: 127.0.0.1
  port: 7100
  public-url: "${CONSOLE_PUBLIC_URL:}"   # e.g. https://<machine>.<tailnet>.ts.net; the app name is appended
  login:
    email: "${CONSOLE_EMAIL:}"
    code-ttl: "5m"
    attempts-per-code: 5
    codes-per-hour: 5
    settings-codes-per-hour: 20
    codes-per-day: 10
    requests-per-window: 20
    window: "10m"
    remember-for: "14d"
    rotation-grace: "10s"
    sign-in-recheck: "1m"
    tracked-clients: 10000
```

A second loopback port beside MCP's 8721. It answers `/console/**` only and MCP's port answers
`/mcp` only; `LoopbackOnlyGuard` refuses a non-loopback `address`. Tailscale Funnel publishes it
at the machine's ts.net name.

`public-url` is where the link in a sign-in email points. It is configured rather than read from
the request, whose `Host` header a caller controls: taken from the request, a forged host would
put an attacker's address in a link carrying the user's code. Empty sends the code without a link.

Sign-in has no password. `login.email` is the one address that may sign in; a code for it goes by
email through the `spring.mail` sender or, on the page's second button, to the authorised
Telegram chat. Any other address gets the same "check your email" page and nothing is sent.

`codes-per-day` caps the sign-in codes over a rolling day as well, so someone who knows the address cannot guess hour after hour indefinitely: at most `codes-per-day` × `attempts-per-code` guesses a day. Settings codes have their own cap, `settings-codes-per-hour`, per signed-in user: only a session can ask for one, so it is looser than the sign-in cap. The guesses are not: wrong settings codes are held to `attempts-per-code` × `codes-per-hour` an hour across all codes (the budget before settings had a cap of their own), and past it the code dies and no new one is sent until the hour moves on.
A code works once, for `code-ttl`, and `attempts-per-code` wrong tries kill it. `codes-per-hour`
caps how many are issued, so a scanner cannot flood the inbox; `requests-per-window` per `window`
caps sign-in posts per client. `codes-per-hour` counts the configured address alone; another
address gets no code and leaves nothing behind, so no flood of them can reach that count. Every
request is answered with the same page, whether a code went out, the address is not the one, or the
window's codes are spent, and no database write or send happens before the answer for any of them;
what differs is microseconds of in-memory work. A send that fails is logged, and the code page says
to ask again, or wait, if nothing arrives. Anyone who knows the address can spend its codes, and
keep doing so window after window: the cap protects the inbox and the code, not the owner's access.
The owner is told on Telegram when the codes are spent, at most once an hour, and each attempt is
logged; a notice that fails is tried again at the next refused request, one attempt at a time. A
second lockout within the hour of a delivered notice is neither told nor logged. If that was not
them, changing `CONSOLE_EMAIL` and restarting ends it. The limits
live in memory, so a restart resets them — which costs nothing, since it takes a minute and codes
expire in five.

A device stays signed in for `remember-for`, across deploys, however often it is used: its
remember-me token rotates on every use and is stored only as a hash in `console_sign_ins`. The
token replaced last, sent again, ends that device's sign-in only, since a browser that lost a
renewal's cookie sends exactly that; an older replayed token ends every sign-in. The token from just before a rotation still counts for
`rotation-grace`, so two requests in flight together are not mistaken for theft. Each request's
sign-in check trusts what it last read for `sign-in-recheck`: an end made in the console applies at
once, a row deleted by hand within that. While the database is out, a sign-in already known keeps
its last answer until the database is back. The per-client limit and the settings code cap each
track at most `tracked-clients` entries. The in-memory session behind it ends after
`server.servlet.session.timeout` idle and is silently restored while the sign-in lasts. The
profile page lists each device's sign-in, named from what its browser says it is ("iPhone ·
Safari"), and ends one or all. Signing in again in the same browser replaces that browser's sign-in
rather than adding a second. The settings page is described under
[Settings in the database](#settings-in-the-database).

With no mail sender configured, the sign-in page offers Telegram alone; email returns once
`CONSOLE_MAIL_USER` and `CONSOLE_MAIL_PASSWORD` are set. A signed-in visitor sent to a sign-in page,
by the back button or a bookmark, is passed on to the reports.

The console is published under the app's own name, `spring.application.name` (`agent-scalable`):
`https://<host>/agent-scalable/console/...`, so other apps can share the machine's ts.net name, each
under its own. Funnel strips its mount path and does not say what it was, so the console takes it
from that name: on its own port each request reads as if it arrived under `/agent-scalable`, and
every link, form, redirect and the sign-in email's link carry it. `MOUNT` in
`systemd/host/console-funnel.conf` must be `/` plus the same name; `ConsoleFunnelMatchesConfigTest`
fails the build if they differ. An empty name gives the console the host's root.

A name is not a wall. Every app under the same ts.net name shares one origin: its pages can call the
console's with the user's cookies, and its server receives the console's `__Host-` cookies. Put
only apps you trust under the same name; give anything less trusted its own Funnel port (443, 8443
or 10000), which is a separate origin.

`/console/reports` shows the report archive in a frame below the console's top bar and navigation
drawer; the archive's own files stay untouched and are served under `/console/report/`.

**Behind Funnel.** Funnel and Serve forward plain HTTP from loopback with `X-Forwarded-Proto` and
`X-Forwarded-For`. `server.forward-headers-strategy: native` trusts those two from a loopback
proxy only, so the visitor's address is the rightmost untrusted hop and a forged
`X-Forwarded-For` cannot dodge the rate limit. `X-Forwarded-Host` and `-Port` are not trusted, and
`server.tomcat.use-relative-redirects` keeps every redirect relative, so no header a request
carries can choose where a redirect points.

**Headers and failures.** Console pages carry a Content-Security-Policy (`form-action 'self'`,
`frame-ancestors 'self'`, `object-src 'none'`; only Google Fonts loads from outside),
`Referrer-Policy: same-origin`, `X-Frame-Options: SAMEORIGIN` and HSTS. A form from before a
restart carries a token the server no longer knows: it is sent back to its page marked expired,
not refused with a bare 403. A request with no token at all is still refused. Errors show the
console's own page with the status and a way back, never exception text.

### `reminders` — what the user asked to be told

```yaml
reminders:
  enabled: true
  grace: "8h"
  cron: "0 * * * * *"
  morning-before:
    days-before: 1
    at: "08:00"
  before-close:
    days-before: 0
    at: "21:00"
```

The two **leads** a `reminder_create` call picks between by name, each a number of
trading days before the anchor and a time of day in `market-hours.zone`. A reminder may
override either per name; these are what it inherits when it does not.

`grace` is how late a card may still be delivered after its slot passed — a schedule that
was down over the slot minute delivers rather than dropping, and the card says it is late.
Past that it is recorded as missed instead, because a reminder for an event that has
already happened is worse than none.

### `market-hours`

```yaml
market-hours:
  zone: "Europe/Berlin"
  open: "06:00"
  close: "23:00"
  days: [MONDAY, …, FRIDAY]
```

Carried explicitly rather than taken from the host, so a travelling laptop does not
silently change when the market appears to open.

### `usage` — retention

```yaml
usage:
  retention: "90d"
```

Declared on the `UsageEventEntity` entity (`@Indexed`, window through the `${agent.usage.retention}`
placeholder — no literal in code) and applied by migration `M001`: `@EnableMongock` runs
`M00N` change units once each, recorded in `mongockChangeLog`.
Usage events, the chat transcript and the alert journal are the three collections that grow
without bound, so their windows are what decide how large the database gets. The journal's is
`agent.reports.journal-retention`, a year — it is the smallest of the three, since a silent
cycle writes nothing, and the one most worth reading months later. Editing any of them after first deployment
requires a new `M00N` migration, because a live index cannot be re-created with different options.
So all three, with the earnings calendar's `agent.earnings.calendar.retention`, are protected and
live in `application.yaml`, not on the console: an edit there saved a value that reached no index.
M040 removed their copies from the `settings` collection.

### `chat.audit-retention` — how long the transcript is kept

```yaml
chat:
  audit: true
  audit-retention: "90d"
```

The full question and the full answer, in the `chat_audit` collection — the fullest text the
agent stores, and a record of what was asked about a real account. Declared on `ChatAuditEntity`
and applied by migration `M005`, on the same window as the usage journal so a question and what
it cost fall out of the database together.

Alert state, the cycle clock and the lot ledger deliberately have **no** TTL. Expiring
those corrupts behaviour rather than reclaiming space — re-firing alerts you have seen,
erasing the timestamp used to detect missed cycles. A test fails the build if one is
ever added.

### `reports`

```yaml
reports:
  output-dir: "output"
  max-news-per-instrument: 2
  upcoming-earnings-within: "21d"
  table-page-size: 25
  portfolio-filename: "yyyyMMdd' - Portfolio Brief.html'"
  pnl-filename: "yyyyMMdd' - Realized P&L.html'"
  volume-filename: "yyyyMMdd' - Trading Volume.html'"
  projection-filename: "yyyyMMdd' - Projection.html'"
  cash-flow-filename: "yyyyMMdd' - Cash Flow.html'"
  market-filename: "yyyyMMdd' - Daily Stock Report.html'"
  alerts-filename: "yyyyMMdd' - Alert Journal.html'"
  earnings-reaction-filename: "'Earnings Reaction.html'"
```

`output-dir` is relative to the working directory, so **start the server from the
repository root**. `index.html` sits at its root and each kind in a folder of its own, named for
the filename's literal: `output/reports/Realized P&L/20261016 - Realized P&L.html`. Launched from anywhere else it writes beside the real archive rather than
into it, and `report_list` finds nothing.

`max-news-per-instrument` is enforced when the report is built, not requested of whoever
did the research. The previous system had the same setting with only a skill instruction
behind it, so the number in configuration and the number in the brief were unrelated.

`upcoming-earnings-within` is how far ahead the portfolio and market briefs list reporting
dates, for held and watched names alike, in one shared format. They are read from the stored
earnings calendar, so a brief whose research came back empty still carries them; in the portfolio
brief a date the researcher supplies fills in only for a holding the calendar has none for. The
market brief takes followed and held from the last sweep's record, so it needs no broker read.

`alerts-filename` names the alert journal's page, one file per day like the others.
It used to be rendered inside `index.html`, which is rewritten only when a report is written —
so the one thing on that page that changed hourly stood still from one model-written report to
the next.

`table-page-size` is how many rows a report table shows before it pages — the holdings, the
watchlist and the per-instrument totals all grow with the account, and a brief that opens on
two hundred rows is read by scrolling past it. Every table a reader can sort is paged, and one
shorter than a page gets no controls at all.

Paging is held back from viewers that run no script, exactly as click-to-sort is: the controls
are built by the page, so a reader in Telegram's viewer keeps the whole table rather than a
pager that does nothing. It hides rows and never removes them — every row is in the file, on
every page, whoever opens it.

The filename patterns are date formats, so the day a report was written is in its own name and
a folder sorts chronologically. Changing one changes what `report_list` finds and the folder
the kind is written to, which is why the pattern lives here rather than in each writer.

The brief's day change has no setting. Neither broker response carries a previous close, so
recovering it would cost one quote call per name — roughly ninety extra reads and twenty
seconds on this account. The price store answers it for nothing instead, so there is nothing
to gate and the column is always rendered. See `prices` below.

### Account value (no setting)

The account's total and cash per day, for the projection report's *Lifetime P/L over time*
chart, always kept. Like the price bars it costs **no** broker call: it keeps the broker total and cash the
monitor cycle's snapshot already read. Every cycle overwrites the day's row, so a day keeps the
last total read — one small write a minute, far inside the free tier's 100 operations a second.
There is no session gate: an after-hours move is the account's real value, and a closed market's
cycle reads no snapshot anyway. It is the monitor that writes, not the report: a report switched
off leaves the series whole. Net contribution is not stored — it is recomputed per day from the cash history — so
lifetime P/L per day is the kept total less what had been paid in by then.

Days before capture began are filled once by `portfolio_backfill_account_value`, into
`account_value_history` beside the kept days and never over them: the broker's own totals as
archived Portfolio Briefs and Projections printed them, and a rebuild from the trade history at
stored closes with cash walked back from the broker's own. The rebuild leaves out order fees and
skips any day with an unpriced holding; the chart draws it dashed and states its gap to the
reports.

### `prices`

```yaml
prices:
  implausible-move-pct: 35
  split-ratio-tolerance: 0.03
  change-windows: [1, 7, 30, 90, 180, 365]
  default-columns: 2
  backfill-timeframe: "6m"
  backfill-batch: 5
  backfill-pause: "1s"
  backfill-coverage-pct: 90
```

The daily price bar the monitor records for every held and watched name. It costs **no**
broker call: the cycle's holdings and watchlist reads already carry every price, and this
only stops them being thrown away. That is what took a portfolio brief from 97 CLI calls to
about five, and what makes week, month, year-to-date and one-year change answerable at all.

`implausible-move-pct` is the day-over-day move beyond which a gap is examined rather than
believed. It must stay below 50, and startup refuses a larger value: a 2-for-1 split halves
the price exactly, so a threshold at or above 50 would never look at the commonest split
there is.

`split-ratio-tolerance` is how near the ratio between the two prices must fall to a whole
number — or its reciprocal — before the gap is read as a split rather than a real move. Never
zero, because a split lands on an ordinary trading day and carries that day's drift with it.

The distinction matters more than it looks. A suspected split means the stored prices either
side of that day are on different scales, so every window spanning it is withheld with the
reason stated. A price shock means the move was real, the series is sound, and the brief
surfaces it. A 4-for-1 split and a 75% collapse are the same size; only the shape of the
ratio separates them, and an exact split ratio is deliberately read as a split — withholding
figures beats publishing a −75% year that may never have happened.

`change-windows` is the set of look-back spans, in days, the brief can offer. Year-to-date is
always offered alongside them and is deliberately not in the list: it measures from 31
December, which no number of days expresses, and 365 here is a **rolling** year — a different
figure in every month but January. `default-columns` is how many of those windows a brief
shows unasked; every window also offers an observed high/low range, off by default, because a
range is a second question about the same span.

The four `backfill-*` settings govern the one-time seed and the top-up behind
`portfolio_backfill_prices`. `backfill-timeframe` is how far back to reach, `backfill-batch`
how many names per broker call, and `backfill-pause` the wait between calls — it costs only
wall time, and only for a job run by hand, since the seed runs on the request thread rather
than the scheduler's, so a slow one cannot delay a cycle. `backfill-coverage-pct` is the share
of expected days a name must reach to count as covered; it sits below 100 because the expected
count comes from calendar days — 180 days is 128 weekdays, the broker returns 127, and the
difference is exchange holidays the agent keeps no calendar of. Zero timeframe switches the
top-up off; the seed tool stays available either way.

### `chat`

```yaml
chat:
  enabled: true
  default-provider: "claude"
  providers:
    claude:
      cli: "claude"
      command: "claude"
      model: "claude-haiku-5-5"
      executables: [ "claude", "bash", "sh", "env", "python3", "node", "npx", "git" ]
      extra-args: [ "--allowedTools", … ]
    antigravity:
      cli: "antigravity"
      command: "agy"
      model: "gemini-3.8-flash"
      executables: [ "agy", "python3" ]
      permissions: []
  database:
    uri: "${MONGO_CHAT_URI:}"
  redact: false
  header: true
  expire-replies-after: "0s"
  session-window: "2h"
  audit: true
  poll-timeout: "30s"
  answer-timeout: "10m"
  reply-timeout: "10s"
  error-backoff: "5s"
  max-error-backoff: "5m"
  send-retries: 2
  send-retry-backoff: "3s"
```

`redact` omits euro amounts and share counts from replies, the way alerts are redacted —
a reply arrives on a lock screen.

`header` puts the checked session mode, the agent mode, and the provider and model that
produced the reply above every answer. On, since more than one provider can answer;
`header-cache` bounds how often the session mode behind it is re-checked, and nothing else
in the block is ever cached.

`expire-replies-after` deletes the bot's **own** replies after that long; `0s` — the
default — keeps every reply. Three limits,
all real: your question stays (Telegram lets a bot delete only its own messages), timing
is approximate (the sweep runs once per poll), and the full exchange remains in the audit
log while that is on.

`session-window` is how long a conversation stays resumable, measured from the last
answer's delivery: a follow-up inside the window is answered in the same headless
session, so the model sees the prior turns; a later question starts fresh. `0s` switches
continuity off.

`2h` rather than a whole trading day, because per-answer cost grows across a conversation: on
the metered provider a first question costs ~7.7k fresh input tokens and an eighth ~65k, since
every follow-up re-sends the conversation and only about two thirds returns from cache. The audit log's usage figures are where that shows. The trade is memory:
a follow-up past the window starts fresh.

A resume the CLI refuses silently becomes a fresh session, marked `degraded` in the
audit log; any other failure is final on the first attempt, since it would fail fresh
too. Switching `redact` severs the stored conversation — a transcript written under the
old posture is never resumed under the new one.

The timeouts are three different waits. `poll-timeout` is the long-poll held open against
Telegram; `answer-timeout` is how long one question may take, set at `10m` because a report
rebuild researches the web before rendering and outlives `5m` — and because the
poller takes one question at a time, it is also how long a wedged run blocks the next;
`reply-timeout` is the much shorter wait on the send itself.

`error-backoff` and `max-error-backoff` are the growing wait while the bridge keeps failing,
so a Telegram outage is not retried every five seconds for its whole duration.

`send-retries` and `send-retry-backoff` apply to **file** sends only. Text sends are
deliberately not retried: a 504 there may mean the message did arrive, and a duplicate alert
is worse than a missing one, while a duplicate report file is only a nuisance. That asymmetry
is the point of the setting.

`playbooks` is the directory holding the one source of each playbook the chat model
follows. `.claude/skills/<name>/SKILL.md` is a link into it, so Claude Code loads the same
file natively; `playbook_list` and `playbook_get` serve it to any other CLI. Relative to
the working directory, like the reports directory.

`default-provider` and `providers` are the CLIs that may answer. Each entry under
`providers.<name>` holds only what cannot be the same for two CLIs — `cli` (the adapter,
`claude` or `antigravity`), `command`, `model`, `executables`, and the tool arguments —
so `/use <name>` in the chat changes which CLI answers and nothing else; every setting
above stays global. The default must name an entry, every entry must be complete, and
nothing is filled in from code: startup fails naming the entry and the setting otherwise.
A provider's *model* is configuration and takes a restart to change; the provider itself
does not, and the chat's choice is stored per chat, so it survives one.

`providers.<name>.executables` is what that child may *run*: its PATH names one private directory
holding links to exactly these names, resolved from the server's own PATH when the bridge
starts, and the bridge refuses to start naming any that is missing. It is an allow-list
rather than "everything but the broker CLI", so `sc` is unreachable from the child
wherever it is installed — including beside `claude` itself, where a brew install would put
it. The defaults cover the CLI's own scripts (`bash`, `sh`, `env`), the hooks (`python3`),
stdio MCP servers (`node`, `npx`) and the repository context the CLI reads (`git`).

`providers.claude.extra-args` is the tool allow-list passed to `claude -p`. `--allowedTools` is
variadic and **must stay last** — it swallows every token after it. `Bash` is
deliberately absent: portfolio figures come from `mcp__scalable__*`, so a chat answer has
no route to the broker CLI at all.

The server's own tools are named individually rather than allowed by the `mcp__scalable`
prefix. A prefix grants every tool the server advertises, including whatever it gains next —
which is how a `broker_session_end` tool, ending a session only you could re-establish, once
reached chat. No such tool exists now, and the one-by-one list stays, because adding a new
tool takes a deliberate line here, which is the trade being made.

`providers.antigravity.permissions` is that CLI's counterpart: `agy` takes no tool flag and
reads its permission rules from the home it runs in, so the agent writes the rules listed
here into a home of the child's own (with the agent's MCP registration and the ported
block-trading hook) and nothing else, beside `toolPermission: "request-review"`. Of the
CLI's four policies (`always-proceed`, `request-review`, `strict`, `proceed-in-sandbox`)
that is the one whose allow-list actually decides: `strict` sounds safer and is not — it
denies every tool needing confirmation without reading the list at all, so the CLI answers
while reaching nothing. Shipped empty, so every MCP call is
refused — and named in the reply — until you grant one. A rule is `category(target)` and the
target may name a single tool: `mcp(scalable/portfolio_status)` grants that tool alone,
`mcp(scalable/*)` a whole server, `mcp(*)` everything — so prefer one tool at a time, as the
Claude list above is written. No `command` rule is ever written, so the child has no shell at all. The
provider is unavailable until you have signed the CLI in to its file token store, and
`/use antigravity` is refused with that reason until then; no restart is needed after.

There is no third adapter for a local model. One was tried and the wiring held — tools reached
the model, the containment worked — but the only machine this agent runs on has no GPU, and no
locally-runnable model was usable: a 3B never called a tool at all, and a 7B called one
correctly and then reported an action it had not taken.

The measurement that outlived it is worth keeping: a child's tool schemas are re-sent on
every turn, and they dominate the prompt. Two servers' schemas — forty-five tools between
them — cost roughly 10,120 tokens a turn against about 70 for the answer being asked for. If a provider ever needs to be made
cheaper, narrowing what it is given beats trimming any prompt.

`database` is the database as chat may read it, and it is global: a credential belongs to
the bridge, not to a CLI, so every provider's child gets the same one. `uri` is the
connection string of a **read-only** Atlas user made for chat — `MONGO_CHAT_URI` in
`secret/prod.yaml` — never the agent's writer, which no chat child inherits (`MONGO_URI`
is withheld from the child's environment outright). Empty leaves the database server
registered but unable to connect. The server is declared in each CLI's registration,
`mcp/chat/claude.json` and `mcp/chat/antigravity.json`, so the pinned version and the `--readOnly` flag are reviewable in
git rather than assembled in code. The flag is the second layer; the credential is the guard —
specifically the *role* granted to that Atlas user, which lives in the Atlas console and is
pinned nowhere in this repository, so widening it is a change nothing here will notice. Each chat
child reads its own CLI's file — Claude Code through `--mcp-config` with `--strict-mcp-config`,
so nothing registered elsewhere reaches it; agy from the home of its own. Reaching the tools still takes an
allow-list entry per tool, which is yours: the Claude list under `providers.claude.extra-args`,
the agy rules under `providers.antigravity.permissions`.

### `broker`, `market`, `notifications`

```yaml
broker:
  executable: "sc"
  timeout: "30s"
  session-mode-ttl: "15m"
  session-file: "${user.home}/.config/scalable-cli/session.json"
  sign-in:
    link-wait: "30s"
    timeout: "15m"
  session-expiry:
    lifetime: "7d"
    remind-before: "24h"
    cron: "0 */5 * * * *"
  history-cache: "30d"
  reconcile-every: "24h"
  history-refetch-window: "36h"
  history-sync-cron: "0 */10 * * * *"
  retry-attempts: 3
  retry-backoff: "2s"
  retry-multiplier: 4
  enrichment-batch: 5
  income-kinds: "DISTRIBUTION,INTEREST,TAX,TAX_RETURN"
  cash-kinds: "DEPOSIT,WITHDRAWAL,CASH_TRANSFER_IN,CASH_TRANSFER_OUT"
  fixtures: ""
```

The three `retry-*` settings wrap a broker read. The multiplier makes the wait grow between
attempts, so a rate-limited window is backed off rather than hammered — the per-read
counterpart to `monitor.rate-limit-cool-off`, which stops the whole cycle.

`fixtures` set to a directory means **no `sc` process is ever created**. That is the
offline mode.

`session-file` is where the session badge gets its answer. No `sc` command reports the scope
of a session — the CLI says it once, at sign-in — so the mode recorded in that file is the
only evidence there is, and without it every artifact could only ever read
`SC SESSION UNKNOWN`. What the CLI reports still wins where it reports anything; the file is
consulted only where it does not.

The file also holds the broker tokens, so exactly one class opens it,
`SessionFileModeService`, and it takes only the mode string — a test fails the build if any
other production class so much as names the path. Set it empty to switch the probe off, which
the test profile does so no test reads a real session; the badge then falls back to UNKNOWN.

`sign-in` bounds the read-only sign-in the user asks for, through `broker_sign_in_read_only` in
Claude Code or `/login` in the Telegram chat (rule 2). `link-wait` is how long to wait for the
CLI to print its link; `timeout` is how long the started sign-in waits for the user to finish it
in the browser before it is stopped.

`session-expiry` is the reminder before the broker session ends and the notice when it has.
A sign-in lasts `lifetime`, seven days as observed, because `sc` writes the refresh token's
lifetime nowhere. The end is estimated from when the agent first saw the sign-in, so the
reminder goes out `remind-before` ahead of that estimate. `cron` is how often the session file is
read, which costs no broker call; the test and dev profiles set it to `"-"`. Both messages invite
the user to reply `/login`; neither starts a sign-in.

Trade history has its own schedule, separate from the monitor and the earnings digest —
see [Scheduling](scheduling.md#trade-history-sync). With caching on, `report_pnl`
only ever reads what that sync last wrote; it never calls the broker itself. Three
settings bound it:

- `history-refetch-window` is re-asked on every sync tick, sliding from "now" rather
  than anchored to a calendar day — a trade inside it can still settle or be corrected
  between two ticks, so it is never trusted to the cache until it ages out of this.
  It slides on the timestamp the broker stamps a record with, not on when the record
  reached the feed, so a record that appears backdated by longer than this window is
  never picked up by a warm tick at all — only by the `history-cache` rebuild. That is
  why it is hours wide rather than minutes — and a day and a half rather than half a
  day, because cash and income are stamped midnight UTC and can reach the feed late
  that same afternoon.
- `history-sync-cron` is when that tick runs, which is the entire answer to
  "how soon does a report reflect a trade I just made" — tighten this, not the report.
- `history-cache` is the age at which the whole cache is rebuilt from scratch, for the
  one thing a sliding window cannot catch: an OLD trade cancelled or corrected long
  after it was already cached.
- `reconcile-every` is how much time must pass between those rebuilds. It is a stamp in
  the database rather than a timer, so a deploy neither re-runs a pass already done nor
  pushes the next one out. Zero switches the deep pass off entirely.

Zero disables caching entirely — the sync then has nothing to do and ticks as a no-op,
and `report_pnl` goes back to paging the full history itself on every call, which
is the one case where it does still talk to the broker directly.

`income-kinds` names the cash records counted as income. That sync tick's call carries **no
type filter**, so these records already arrive with the trades — income costs no extra
broker call per tick, and there is deliberately no income refetch window or reconcile
cadence to set: income rides `history-refetch-window` and `history-cache` above. The list
is also what the one-time `portfolio_backfill_income` tool asks the broker for, which is the
only place a type filter is used.

Everything else the feed carries — `FEE`, `SWAP_*`, `TRANSFER_*` — is neither, and stays
dropped. Adding one to either list would put it in a table it does not belong in.

`cash-kinds` names the cash records counted as money entering or leaving the account, as
opposed to money it earned. A dividend is income; a deposit is a contribution, and a total
mixing them answers "how much did I pay in" with a figure the bank never moved.

It works exactly as `income-kinds` does: these rows arrive on the same unfiltered call, so
cash costs no extra broker call per tick, and the list is also what the one-time
`portfolio_backfill_cash` tool asks the broker for.

Neither setting is the allow-list, and this is worth being exact about. What decides whether
a row is stored is the `IncomeKind` / `CashFlowKind` enum in code; these settings only shape
what the broker is asked for in the one filtered backfill call. Naming a kind here that the
enum does not know means the broker returns it and every row is discarded — so
`portfolio_backfill_cash` refuses outright, naming the kinds, rather than reporting
`fetched: 0` with no explanation.

A cash type in neither the setting nor the enum is left unstored — visible nowhere rather
than admitted under a name nobody chose — which means a `CASH_TRANSFER_IN` on an account that
starts receiving them is absent from totals until both are updated.

`enrichment-batch` is how many per-transaction detail reads one sync tick may spend
attaching figures: withheld tax and fees to settled sales, and gross and withheld to income
records. It is **one ceiling across both**, not one each — sales take slots first and income
takes what is left — so a tick's detail spend does not grow because income exists. Backfill
of existing history takes as many ticks as this allows.

```yaml
market:
  api-key: "${FINNHUB_API_KEY:}"
  timeout: "10s"
  min-request-interval: "1100ms"
```

`min-request-interval` is the floor between consecutive market-data requests. An
earnings pass covers every configured symbol, most needing two calls; unpaced, the
tail of the pass hits the provider's per-minute cap and those reporters silently
vanish from the digest.

```yaml
notifications:
  timeout: "5s"
  prefer-terminal-notifier: true
  sender: "com.apple.Terminal"
  sound: "default"
```

How a desktop banner is raised. *Whether* it is, and for which kinds, is `alerts.desktop-kinds`,
which ships empty — off, at the user's request, since Telegram already carries the same kinds.
Every key here is protected and set in `application.yaml`. Every one but `timeout` is macOS only:
the Linux notifier takes none of them. See [Alerts](alerts.md).

```yaml
reports:
  logos-enabled: true
  logo-url-template: "https://assets.parqet.com/logos/isin/{isin}"
  logo-cache-dir: "output/logos"
  logo-timeout: "6s"
  logo-max-bytes: 262144
```

Logos are fetched once per instrument, cached on disk, and embedded in the portfolio
brief as data URIs — the brief is a file and must not depend on a CDN being up to
render. Fixture runs never fetch; a missing logo is simply omitted, never a broken
image.

---

### `earnings.calendar`, `schedule`

```yaml
earnings:
  calendar:
    settle-back: "7d"
    stale-after: "36h"
schedule:
  lock-at-most-for: "15m"
```

`settle-back` is how far back a sweep revisits entries first stored as pending, so a date
that has since reported stops reading as scheduled. It must be shorter than the calendar's
retention — a settle-back reaching past it would re-fetch rows already pruned and churn them
in and out — and startup refuses a value that does not hold.

`stale-after` is how long a stored calendar stays trusted before `earnings_calendar` calls it
stale. Only the **full** sweep sets the clock it is measured against: a near refresh verifies
three symbols, and letting that mark the whole calendar fresh would let a sweep failing for
days hide behind it.

### `earnings.reaction`

```yaml
earnings:
  reaction:
    windows: [1, 5, 10, 20, 30, 90]
    active-until: 30
    digest-windows: [1, 5]
    same-report-within: "7d"
    eps-mismatch-ratio: 3
    eps-check-min-quarters: 2
```

What the earnings reaction report measures. `windows` are trading days after the report, one column
each, all from the close of the last session before the reporting date. A report before the open
or during market hours counts the reporting date as day 1; one after the close, or at a time the
provider does not give, counts the next session. 90 is longer than a quarter, so that column can span the next report,
and the page says so. `active-until` is the window whose close moves a report from Active to
History; it must be one of `windows`, and stays at 30 so the 90 column keeps filling in under
History rather than holding every report in Active for months. Each row and History group also
names the next stored reporting date for that name. `digest-windows` are the ones the digest's first
slot names on the morning after they close, and each must be one of `windows`.
`same-report-within` treats a name's entries this close together as one report: the earliest with
an actual EPS is measured and the rest are set aside. `eps-mismatch-ratio` marks an estimate
or actual more than this many times the largest actual of the stock's earlier quarters as not
comparable. Those quarters come from the provider's per-symbol endpoint, asked once by the sweep
after each report and kept in `earnings_history`. A fall is never marked, and a report with fewer
than `eps-check-min-quarters` earlier quarters held reads as not checked: one quarter is no scale,
and SpaceX's first profit after a single small loss was marked at one. Both figures stay shown,
and nothing is converted.

`lock-at-most-for` is the ShedLock ceiling — how long a tick's lock may outlive a crashed
holder before the schedule frees itself. Above the slowest cycle, below two sync boundaries.
Per-ticker overrides are the optional keys named on each `@SchedulerLock`.

## Projection

```yaml
projection:
  horizons-months: [3, 6, 12, 24, 60]
  scenario-rates: []
  excluded-descriptions:
    - "Dividend * (Transfer *)"
```

What `report_projection` states and how far ahead. `scenario-rates` are annual fractions
(`0.05` is 5%) projected beside the measured rate and zero, and labelled *configured* wherever
they appear. `excluded-descriptions` are case-insensitive globs over a cash movement's
description; a match is not new money and leaves both net contribution and the rate. Only
dividends transferred in from another bank ship; "Scalable Broker PRIME*" was dropped on
17.10.2026, since those credits refund a fee paid from outside the account. "Migration
Cash" is deliberately absent: only its withdrawal carries that text, so excluding it would leave
the matching deposit counted alone. The rate is looked for between −99% and +1000% a year, fixed
in code (`ProjectionProperties.Solver.DEFAULT`) — a root outside that is undetermined, not clamped.

## Scheduled reports

```yaml
scheduled-reports:
  tick: "0 * * * * *"
  pnl:        { enabled: true, cron: ["0 0/15 6-23 * * MON-FRI"] }
  volume:     { enabled: true, cron: ["0 0/15 6-23 * * MON-FRI"] }
  projection: { enabled: true, cron: ["0 15 6-23 * * MON-FRI"] }
  cash-flow:  { enabled: true, cron: ["0 0/15 6-23 * * MON-FRI"] }
  portfolio:  { enabled: true, cron: ["0 30 16 * * MON-FRI", "0 15 22 * * MON-FRI"], research: true }
  market:     { enabled: true, cron: ["0 30 16 * * MON-FRI", "0 15 22 * * MON-FRI"] }
  alerts:     { enabled: true, cron: ["0 0/15 6-23 * * MON-FRI"] }
  earnings-reaction:
    enabled: true
    cron:
      - "0 45 7 * * MON-FRI"
      - "0 5 23 * * MON-FRI"
  model-provider: "antigravity"
  model-effort: "LOW"
  # application.yaml only, protected, shaped like agent.chat.providers:
  providers:
    claude:      { model: "claude-sonnet-5-5" }
    antigravity: { model: "gemini-4-hydrogen" }
```

Which reports write themselves. Every cron is Berlin wall time, following summer and winter
time; `enabled: false` stops one kind, `tick: "-"` stops them all — the test and dev profiles
do that, so a suite or a dev run never spends model tokens. A cron that does not parse refuses
to start, naming its key, whether or not that kind is enabled.

Each kind's `cron` is a list, one expression per item, and the kind fires at every one. Write the
list even for a single time: a bare string binds split at its commas, so `"0 5,45 7 * * MON-FRI"`
written bare becomes two broken expressions — refused at start, never run.

`portfolio.research` decides whether the brief carries per-holding news and earnings dates.
They are researched by the chat model, so it costs tokens; false writes the numbers-only
brief, which states the omission. The market brief is always researched and is the costliest,
and runs twice: an hour into the US session, then at 22:15 after the close, rewriting the day's
file — intraday index levels are often not findable, closing ones are.
A research-free brief spends no tokens but reads the broker, like the tools. The P&L and the
volume report read neither: both are built from the store.

The P&L runs every quarter hour through market hours rather than once after the close, because
realized P/L moves whenever a sale settles and it costs no broker call to say so. Its 23:15
firing must survive any change to that
cron: it follows the 23:10 sync, it is the last before the host powers off at 23:30, and the
close notice is written beside it.

`volume` runs every quarter hour on the P&L's cadence: it reads the same trade cache, so more
often would only re-render unchanged figures, and each run overwrites the day's file. Its 23:15
firing must stay: it follows the 23:10 sync, which carries every fill up to the close.

`projection` runs hourly at a quarter past by default, its 23:15 firing after the close so the
day's last file carries the closing total. It spends no tokens, and while the monitor runs it
reuses the monitor's last read of the total, cash and holdings, so a tighter schedule costs no
broker call; outside those hours a run reads the three itself, beside the cached session check. A run without the total still writes its page, saying why,
and is recorded as failed in `background_status`.

`cash-flow` runs every quarter hour, like `volume`, keeping the 23:15 firing after the 23:10
sync that carries the day's cash movements. It reads only the cash store: no broker call beyond the cached session check, no tokens, no chat
message. Week, month and year run unbroken from the first stored movement, so a month with
nothing in it is a zero row; a day with nothing in it has no row.

`earnings-reaction` runs twice a weekday: at 07:45, after the 07:30 calendar refresh, so an actual
published overnight shows by morning; and at 23:05, after the 23:00 session close and before the
23:15 mains cut, when its windows get their closing bars. It reads the stored calendar and bars
only. Its filename pattern is all literal, so the one file is rewritten in place rather than dated.

`alerts` is the cheapest of the eight: it renders journal rows the monitor already wrote, so it
spends no tokens and reads no portfolio — the session badge comes from the cache the monitor
keeps warm — and runs every quarter hour instead of once a day. Bounded to market hours because
that is when alerts fire. The quarter past is what makes the round cron safe: the 23:00 cycle
still journals, and 23:15 is what renders the day with it.

The model-backed kinds — the researched brief and the market brief — run on their own provider,
apart from chat. `model-provider` names one of `agent.chat.providers` (blank: chat's default
provider), `model-effort` is `LOW`, `MEDIUM`, `HIGH` or `XHIGH`; both are console settings read at
each run, and Telegram's `/use` moves neither. The model comes from `providers.<name>.model` in
`application.yaml`, protected, so it is never edited from the console; every chat provider needs an
entry, or startup fails naming it. The CLI, its allow-list and permissions are still the chat
entry's.

A firing missed while the host is off is not caught up, and a report already written after
its firing time is not generated again. See [Scheduling](scheduling.md#scheduled-reports).

## Per-holding overrides

Per-instrument settings live in the `instruments` MongoDB collection, not in a file.
The 78-row shipped table is seeded once by migration 002; after that there are two
write paths. Discovery records any ISIN a snapshot sees that the table does not
cover, resolving its market-data symbol by exact ISIN lookup when a Finnhub key is
set (see [earnings.md](earnings.md)). Everything a person changes goes through the
`instrument_override` tool — a mute, a per-name sell or buy line, or a
corrected market-data symbol, stored with the sentence that asked for it:

```
instrument_override(isin="US0378331005", sellProfitPct=25,
    reason="only tell me to sell Apple above 25%")
```

`financeSymbol` is what earnings and quote lookups use — held instruments carry no
ticker from the broker, so without it there are no earnings at all while everything
appears to work.

`muted` silences an instrument entirely, held or watched. It still receives a
verdict and still appears in reports; the verdict is simply never delivered, and the
status marks it `muted` so suppression stays distinguishable from calm.

The table refresh interval is `agent.instrument-table.refresh` — the ceiling on how
stale a change made from another machine can be.

**Two things have no per-instrument key**, and saying so beats writing one that binds to
nothing: watch bands, and re-alert gates. Only the sell and buy lines exist per
instrument.

---

## After you change something

Spring binding **silently ignores an unknown key** where the previous TOML loader refused
it, and a document whose `_id` is misspelt is exactly that. So verify rather than assuming:

1. For a restart key, restart the server and confirm it starts; for a live one, wait up to
   15 minutes (`agent.settings.reconcile`) and check `background_status` shows `settings` in step and nothing refused.
2. Call `threshold_list` and check the value is what you wrote.
3. Call `portfolio_status` and check the verdict changed the way you expected.

A typo will not error. This check is the only thing that catches it.
