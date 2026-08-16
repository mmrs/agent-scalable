# Alerts

An alert is a structured payload; delivery is a channel. The two are independent:
enabling or disabling one channel has no effect on the other, and a new channel can
be added without touching the monitor loop.

Each channel has its own `kinds` list so you can control which alert kinds it
receives. macOS might carry everything; Telegram might take SELL only.

There are four kinds, produced by two different bots:

| Kind | Subject | Fires when | Produced by |
|---|---|---|---|
| `sell` | a holding | P&L clears `verdict.sell_profit_pct` | monitor |
| `buy` | a holding | P&L falls past `verdict.buy_dip_pct` | monitor |
| `watch` | a watchlist name | its reading moves past `[monitor.watch]`'s band | monitor |
| `earnings` | either | the name reports today | calendar |

`sell`, `buy` and `watch` share one card layout — price, current reading, a
reference to compare it against, and the line crossed — but what fills the
reference line differs. A holding shows its previous percentage reading
(`← +6.0%`); a watchlist name has no cost basis for a percentage to mean
anything against, so it shows the anchor price instead (`← €12.30`, the price
it last had something to say at), and skips the redundant "change since"
line a holding card carries below it (see
[Configuration](configuration.md#monitor)).

Any of the three also carries a 🔺/🔻 marker right after the price on line 1, when
`[monitor.extremes]` is on and that price is a new high/low since tracking began —
not a true all-time figure, see [Configuration](configuration.md#monitor). It never
fires an alert on its own; it only decorates a `sell`/`buy`/`watch` alert that was
already going out.

---

## macOS banners

Enabled by default. No setup required.

```toml
[alerts.macos]
enabled = true
kinds   = ["sell", "buy"]
sound   = "default"           # "" = silent; try "Ping", "Glass", "Hero"
```

Banners are delivered via `terminal-notifier` if it is installed, otherwise via
`osascript`. The difference is attribution: an `osascript` banner is filed under
Script Editor and carries its icon. Both respect the `sound` setting.

Install `terminal-notifier` with Homebrew if you want clickable banners:

```bash
brew install terminal-notifier
```

The `prefer_terminal_notifier` flag in the desktop notifier must be `true` (the default)
for this to take effect.

---

## Telegram

Free, reliable, no meaningful rate cap. Alerts arrive as push notifications on any
device where you have Telegram installed.

### Privacy model

A Telegram bot message transits Telegram's servers and is **not end-to-end encrypted**.
For that reason, the Telegram text is strictly redacted:

- ✅ Short company name, ticker, action (SELL/BUY), percentage reading
- ✅ The configured threshold that fired
- ✅ Move since the last alerted reading (e.g. `↑ 1.5 pts`)
- ❌ Euro amounts — never sent
- ❌ Share counts — never sent
- ❌ Average cost or current price — never sent

The full picture (amounts, quantities) is available in the macOS banner, which never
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

In `application.yaml`, `agent.alerts.telegram-kinds` names the kinds this channel
receives (see below). Configuration is read at startup, so restart the server after
changing it.

---

## Re-alert logic

The agent does not use a time-based cooldown. Instead, it re-alerts when the
reading has moved far enough since the last delivered alert, with a separate
threshold per direction. "up" means the reading rose (a SELL gaining more, a BUY
recovering out of its dip); "down" means it fell (a SELL slipping back, a BUY
dipping deeper). SELL uses `sell_realert_up_pct` / `sell_realert_down_pct`; BUY uses
`buy_realert_up_pct` / `buy_realert_down_pct`.

This means:
- A holding sitting flat never re-alerts regardless of how long it has been there.
- A holding that keeps running (or reverses) speaks up again as soon as it moves
  enough.

Each alert shows the move since the last one (e.g. `↑ 2.0 pts  ·  was +11%`) so
you can see at a glance whether the situation is developing.

---

## Per-channel kinds

Each channel independently controls which alert kinds it receives, under
`agent.alerts` in `application.yaml`:

```yaml
alerts:
  desktop-kinds: [BUY]                          # banners: BUY only
  telegram-kinds: [SELL, BUY, WATCH, EARNINGS]  # the phone gets everything
```

A kind reaches a channel **only** if named for it — there is no inherited default,
and both lists are required, so a channel that is silent is silent because the file
says so. An empty list is a deliberately quiet channel. Adding a new kind to the
code never starts delivering it on its own.

On-request messages are not routed by this: a sample alert, a report sent to chat
and a monitor health notice arrive regardless, because something the user asked
for is not something to filter.

`WATCH` is the one to think about before enabling: it applies to every name on
your watchlist, which is typically far more instruments than you hold. Start with
a wide band in `agent.watch` and narrow it once you have seen the volume.
