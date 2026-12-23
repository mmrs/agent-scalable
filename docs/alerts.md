# Alerts

An alert is a structured payload; delivery is a channel. The two are independent:
enabling or disabling one channel has no effect on the other, and a new channel can
be added without touching the monitor loop.

Each channel has its own `kinds` list so you can control which alert kinds it
receives. The desktop might carry everything; Telegram might take SELL only.

The desktop banner is the offline option: it is raised on the machine itself and never
leaves it, with no Telegram bot and no browser push service involved. Browser
notifications reach a phone and need neither a terminal nor extra tools, but travel
through the browser maker's push service; keep the banner for alerts that must stay local.

There are five kinds, produced by three different schedules:

| Kind | Subject | Fires when | Produced by |
|---|---|---|---|
| `sell` | a holding | P&L clears `agent.verdict.sell-profit-pct` | monitor |
| `buy` | a holding | P&L falls past `agent.verdict.buy-dip-pct` | monitor |
| `watch` | a watchlist name | its reading moves past `agent.watch`'s band | monitor |
| `earnings` | either | the name reports today | earnings digest |
| `reminder` | either | a reminder you created comes due | reminders |

`reminder` is the one kind that is not rule-driven: the text is the user's own, and the
agent's only judgement is whether it is still in time to be worth sending. See
[Tools → Reminders](commands.md#reminders).

`sell`, `buy` and `watch` share one card layout — price, current reading, a
reference to compare it against, and the line crossed — but what fills the
reference line differs. A holding shows its previous percentage reading
(`← +6.0%`); a watchlist name has no cost basis for a percentage to mean
anything against, so it shows the anchor price instead (`← €12.30`, the price
it last had something to say at), and skips the redundant "change since"
line a holding card carries below it (see
[Configuration](configuration.md#ingest--how-often-the-broker-is-read)).

Any of the three also carries a 🔺/🔻 marker right after the price on line 1 when
that price is a new high/low since tracking began — not a true all-time figure, see
[Configuration](configuration.md#ingest--how-often-the-broker-is-read). Extreme tracking always runs and has no
switch. The marker never fires an alert on its own; it only decorates a
`sell`/`buy`/`watch` alert that was already going out.

---

## Browser notifications

A notification in every browser that turned them on — Chrome, Edge and Firefox on a
desktop or Android, Safari on a Mac or an iPhone. On an iPhone, Share → *Add to Home Screen*
installs the console as an app with its own icon (the console serves a web app manifest),
and that app turns notifications on for itself; it signs in separately from Safari. It
arrives while the browser runs, the console open or not.

**Turning it on:** the console's Profile page, *Turn on for this browser*, then allow
notifications when the browser asks. The same page lists every subscribed browser, marks this
one 🔔, and sends a test to all. A Home Screen app is listed apart from its browser, as
`iPhone · Safari · app`, since both notify.

**Per browser,** under *Options for this browser*: which kinds it takes (SELL, BUY, WATCH, EARNINGS,
REMINDER), a test to that browser alone, a pause for an hour, eight, a day or a week, and removing
it. The kinds narrow `agent.alerts.browser-kinds`, never widen it: a kind off there reaches no
browser. A pause holds alerts, it does not queue them; a test still arrives. The server needs a
VAPID key pair first — `bin/vapid-keys.sh`, then `secret/prod.yaml`; see
[configuration](configuration.md#push--browser-notifications).

**What it says:** the kind, the holding and the percentage as the title, `💰 SELL · Apple (AAPL) ·
+12.8%`, and the current and average buy price as the body, `Now €292.40, Average buy €259.19.`; a
watch move puts its price in the title, `👀 WATCH ▲ Shopify (SHOP) · $106.20`, and `Change +6.2%,
Previous $100.00.` below — never a share count, a position value or a euro P/L. It is encrypted to
the browser on the way, but it lands on lock screens, so it carries what Telegram does and less than
the desktop. Tapping it opens the console. A newer alert for the same holding replaces the older
one.

**What it does not do:** nothing in a fixture run, as for Telegram; and nothing for a
browser that is closed for longer than `push.ttl`.

## macOS banners

**Off in the shipped configuration** — silenced at the user's request, since Telegram
already carries the same kinds. Like every channel, it is off while its kinds are empty:
name kinds in `agent.alerts.desktop-kinds` (Settings → Notification channels) to turn it
on; nothing else is needed.

```yaml
alerts:
  desktop-kinds: []           # e.g. [BUY, SELL] turns banners on for those kinds

notifications:
  timeout: "5s"
  prefer-terminal-notifier: true
  sender: "com.apple.Terminal"
  sound: "default"            # "" = silent; try "Ping", "Glass", "Hero"
```

Banners are delivered via `terminal-notifier` if it is installed, otherwise via
`osascript`. The difference is attribution: an `osascript` banner is filed under
Script Editor and carries its icon. Both respect the `sound` setting.

Install `terminal-notifier` with Homebrew if you want clickable banners:

```bash
brew install terminal-notifier
```

`agent.notifications.prefer-terminal-notifier` must be `true` (the default)
for this to take effect. `sound`, `sender` and `prefer-terminal-notifier` are set in
`application.yaml`, not on the console: the Linux host reads none of them, so a console edit
saved a value that changed nothing. `timeout` is set there too.

---

## Linux banners

Delivered via `notify-send` (libnotify). The platform is read from the JVM's
`os.name`: macOS and Linux each get their notifier; anything else — Windows
included — gets no banner and no error, because an agent that cannot pop a
banner must still monitor.

The desktop channel's routing is shared across platforms: empty `desktop-kinds` raises no banner,
and each delivery attempt is bounded by the notifier's timeout — a hung `notify-send` is
force-killed and that banner is dropped, not retried.

The invocation is a plain `notify-send -- <title> <body>`, with the title and
body passed as arguments, never through a shell. The macOS options do not carry
over: `sound`, the sender attribution and `prefer-terminal-notifier` are
macOS-only, and there is no banner grouping, so a re-alert on the same
instrument stacks a new banner rather than replacing its predecessor.

`notify-send` is looked up the same way as `terminal-notifier` on macOS: the
Homebrew directories first — `/home/linuxbrew/.linuxbrew/bin` included, since a
supervised service inherits no login shell's PATH — then the service's own
PATH. A missing binary fails quietly: the attempt returns false and the monitor
cycle continues. Install it from your distribution's repositories:

```bash
sudo apt install libnotify-bin
```

---

## Telegram

Free, reliable, no meaningful rate cap. Alerts arrive as push notifications on any
device where you have Telegram installed.

### Privacy model

A Telegram bot message transits Telegram's servers and is **not end-to-end encrypted**.
For that reason, the Telegram text is strictly redacted:

- ✅ Short company name, ticker, action (SELL/BUY), percentage reading
- ✅ The current market price, and the configured threshold that fired
- ✅ Move since the last alerted reading (e.g. `↑ 1.5 pts`)
- ❌ Euro amounts — never sent
- ❌ Share counts — never sent
- ❌ Average cost — never sent

The full picture (amounts, quantities) is available in the desktop banner, which never
leaves your device.

### Setup

**1. Create a bot**

Open Telegram and message [@BotFather](https://t.me/BotFather):

```
/newbot
```

Follow the prompts. BotFather gives you a token like `123456789:AAF...`.

**2. Find your chat ID**

Open your new bot in Telegram and send it any message. Then fetch:

```
https://api.telegram.org/bot<TOKEN>/getUpdates
```

Look for `"chat":{"id": 123456789}` in the response. That number is your chat ID.

**3. Add credentials**

In `secret/<profile>.yaml` (git-ignored; see `secret/prod.yaml.example`):

```yaml
TELEGRAM_BOT_TOKEN: "123456789:AAF..."
TELEGRAM_CHAT_ID: "123456789"
```

**4. Choose what reaches it**

In the `settings` collection, `agent.alerts.telegram-kinds` names the kinds this channel
receives (see below; the shipped default is in `settings-seed.yaml`). It is live: change it
on the console's settings page and the next alert follows it, with no restart.

---

## Re-alert logic

The agent does not use a time-based cooldown. Instead, it re-alerts when the
reading has moved far enough since the last delivered alert, with a separate
gate **ladder** per direction. "up" means the reading rose (a SELL gaining more, a BUY
recovering out of its dip); "down" means it fell (a SELL slipping back, a BUY
dipping deeper). SELL uses `realert.sell.up` / `realert.sell.down`; BUY uses
`realert.buy.up` / `realert.buy.down` (under `agent.verdict`).

Each list is indexed by the count of consecutive same-direction alerts — the
streak, or *run*. The first continuation faces the first entry, the next the
second, and the last entry repeats forever, so a deepening run can be tracked
more closely rung by rung. A run ends three ways, all movement-based: a fire the
other way, losing standing (the holding falls back to HOLD, or is muted), or the
retrace — giving back `realert.run-reset-retrace-pct` percent of the run's
travel, measured from the run's start to the furthest reading seen since. An
alert fired under a ladder names its streak ("3rd consecutive rise (gate 0.5)"),
and the journal records the count, rung and gate beside the headline.

This means:
- A holding sitting flat never re-alerts regardless of how long it has been there.
- A holding that keeps running (or reverses) speaks up again as soon as it moves
  enough — and, with a deeper ladder, on smaller moves the longer the run holds.

Each alert shows the move since the last one (e.g. `↑ 2.0 pts  ·  was +11%`) so
you can see at a glance whether the situation is developing.

---

## Per-channel kinds

Each channel independently controls which alert kinds it receives, under
`agent.alerts` in the `settings` collection (defaults in `settings-seed.yaml`):

```yaml
alerts:
  desktop-kinds: []                             # banners: off as shipped; [BUY, SELL] for both decisions
  telegram-kinds: [SELL, BUY, WATCH, EARNINGS, REMINDER]   # the phone gets everything
  browser-kinds: [SELL, BUY, WATCH, EARNINGS, REMINDER]    # subscribed browsers, prices, no share count or euro P/L
```

A kind reaches a channel **only** if named for it — there is no inherited default,
and both lists are required, so a channel that is silent is silent because the file
says so. An empty list is a deliberately quiet channel. Adding a new kind to the
code never starts delivering it on its own.

On-request messages are not routed by this: a sample alert
and a monitor health notice arrive regardless, because something the user asked
for is not something to filter. Nor are the notices the agent sends about itself
and its host — a deployment, a shutdown, a coverage gap, a machine running on
battery — since filtering those by alert kind would let a quiet channel hide the
agent going down.

`WATCH` is the one to think about before enabling: it applies to every name on
your watchlist, which is typically far more instruments than you hold. Start with
a wide band in `agent.watch` and narrow it once you have seen the volume.
