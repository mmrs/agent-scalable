# Demo

![The agent in use](showcase.gif)

What the agent looks like in use. **No image shows a real account.** The console and its reports
come from `demo/fixtures/`, a simulated account; the mockups from the shipped fixture data
(`tests/fixtures/`) and the frozen parity baselines (`tests/baselines/`).

The console and report pictures are the real server, started with
`agent.broker.fixtures=demo/fixtures` and photographed in a browser. `demo/fixtures/` is written by
`demo/fixtures/generate.py`: almost four years of a seeded, simulated account, with monthly
deposits, an ETF savings plan, a few hundred buys and sells, sales taxed on their gain, dividends,
interest and the odd withdrawal. Holdings, cash and the account total are all derived from that one
history, so they agree. `tests/fixtures/` stays small because the suite pins its every figure.

The phone, watch and desktop images are mockups of where a message arrives. The words are exactly
what the parity baselines pin; the device frames are illustrations, drawn on a design canvas.

Company names and logos are trademarks of their respective owners, shown only to identify the
instruments; no affiliation or endorsement. Logos from [Parqet](https://parqet.com).

## Alerts

| | |
| --- | --- |
| ![Telegram alerts](agent/telegram-alerts.png) | **Telegram alerts** (`telegram-alerts.png`). A SELL past its take-profit line, a SELL re-alert with the movement since the last alert and an all-time-high flag, a BUY past its dip line, a first alert landing on a running high, a watchlist move, and a late-day re-alert of a retreating gain that still names the reading it alerted at before (`+9.5% ← +14.0%`, `↓4.5`). Telegram messages are redacted by design: percentage, price and threshold — never share counts or amounts. |
| ![macOS notifications](agent/macos-notifications.png) | **macOS notifications** (`macos-notifications.png`). The desktop banner is the unredacted counterpart — it never leaves the machine, so it carries the share count, cost basis and euro amount. |
| ![Apple Watch](agent/apple-watch-notification.png) | **Apple Watch** (`apple-watch-notification.png`). The Telegram alert as it arrives on a wrist — nothing extra to configure, it is the same bot chat mirrored by the Watch. A first alert beside a re-alert at a running high naming its previous reading, so the wrist shows the same states as the phone. |

## Chat

![Telegram chat](agent/telegram-chat.png)

**Two-way chat** (`telegram-chat.png`). Ask a question, get an answer. Every
figure comes from the server's tools, never from the model's memory, and a muted
holding is reported as muted, distinguishable from calm. Every reply opens with the
header block the bot builds (`agent.chat.header` is on). It shows the checked session
mode, the agent mode, and the model and provider that actually answered, because `/use`
can change them. A fixture run adds the `🧪 Data: fixtures — not live` line.

## Earnings digest

![Earnings digest](agent/earnings-digest.png)

**Scheduled earnings digest** (`earnings-digest.png`). Who reports today, pushed
at the configured slots: pending reporters with the last close move, held names
flagged `❗HOLDING`, and reported ones with EPS estimate against actual.

## Reminders

![Reminders](agent/reminders.png)

**Reminder cards** (`reminders.png`). Things you asked to be told, in your own
words — the note comes back verbatim, attributed to the day you wrote it, with a
price snapshot from the store (named as observed, never implied to be live). The
card admits its own standing: the second one's reporting date moved and it says
from where; a late card and the last of a series say so too. Reminders reach Telegram
and the browsers that turned notifications on; the desktop banner is off until
`desktop-kinds` names it. Both cards read exactly as `ReminderCardTest` pins them.

## Reports

A report is a console page, built from the stored data each time it is opened, so there is no file
to keep or send. The two briefs differ: their research is stored once per run, and the page shows
it. Each image shows one page twice: 1280 px wide on the left, a 390 px phone on the right. A long
page is cut at the foot.

| | |
| --- | --- |
| ![Portfolio overview](reports/report-portfolio-overview.png) | **Portfolio overview** (`report-portfolio-overview.png`). The account as it stands now: totals, the names past their sell or buy line with the arithmetic behind each, the allocation, every holding, the watchlist and the coming earnings. |
| ![Portfolio brief](reports/report-portfolio-brief.png) | **Portfolio brief** (`report-portfolio-brief.png`). One run's news on the holdings, each item marked Positive, Negative or Neutral by the model that read it, beside that day's price change. |
| ![Realized P&L](reports/report-realized-pnl.png) | **Realized P&L** (`report-realized-pnl.png`). First in, first out: each sale is paired with the oldest shares still held. By day, week, month and year. |
| ![Trading volume](reports/report-trading-volume.png) | **Trading volume** (`report-trading-volume.png`). Money in and out per day, week, month and year. A buy is money going in, not a loss, so it is not coloured as one. |
| ![Cash flow](reports/report-cash-flow.png) | **Cash flow** (`report-cash-flow.png`). Money paid in and taken out, as the broker labelled each movement, with the cumulative net. |
| ![Projection](reports/report-projection.png) | **Projection** (`report-projection.png`). Lifetime P/L split into its parts, the money-weighted return over the whole cash history, and where the total goes at that rate and at zero. An extrapolation, and it says so. |
| ![Earnings reaction](reports/report-earnings-reaction.png) | **Earnings reaction** (`report-earnings-reaction.png`). How each followed name moved in the days after it reported. |
| ![Market brief](reports/report-market-daily.png) | **Market brief** (`report-market-daily.png`). The indices, the large companies, what is moving markets and the watchlist's news, each item marked Positive, Negative or Neutral. The model researches; the server checks and stores. These are public figures of 22 December 2026, with news researched for ASML and SAP only. |

## Console

![The console](console.gif)

`console.gif` walks the console alone, made by `tools/make_console_gif.py`.

The browser side of the agent: a small signed-in web app on its own port, installable on a
phone's home screen. Each image shows the desktop page at 1280 px beside the same page on a
390 px phone.

| | |
| --- | --- |
| ![Sign in](console/console-login.png) | **Sign in** (`console-login.png`). No password: a six-digit code goes to Telegram, or by email when a sender is configured, for the one address allowed. |
| ![The menu](console/console-drawer.png) | **The menu** (`console-drawer.png`). Every page in one drawer: Browse, Manage and System, the signed-in address and sign-out at its foot. |
| ![Reports](console/console-reports.png) | **Reports** (`console-reports.png`). Every report and brief, each with a star that pins it to the menu. |
| ![Holdings and watchlist](console/console-holdings.png) | **Holdings & Watchlist** (`console-holdings.png`). Every instrument with stored prices, tagged holding, watch or sold, searchable and starrable. The page updates by itself when a new read is stored. Stored figures only. |
| ![Holdings, dark](console/console-holdings-dark.png) | **The same page in dark** (`console-holdings-dark.png`). Every page follows the system theme. |
| ![A holding's history](console/console-holdings-detail.png) | **A holding's history** (`console-holdings-detail.png`). One opens beside the list, or as a popup on a phone: its closes over a chosen range, a day's open, high, low and close, and its last and next report dates. |
| ![The last 24 hours](console/console-holdings-day.png) | **The last 24 hours** (`console-holdings-day.png`). 24h and 1W draw the price at each cycle, 1M one an hour. The prices between two closes in this capture were seeded for the demo. |
| ![Transactions](console/console-transactions.png) | **Transactions** (`console-transactions.png`). Every stored deposit, withdrawal, dividend, interest, tax and fee row, filtered by type, direction, name or ISIN, and dates. Stored figures only — the page never asks the broker. |
| ![Calendar](console/console-calendar.png) | **Calendar** (`console-calendar.png`). The month's stored report dates, held names marked apart from watched ones. |
| ![Settings](console/console-settings.png) | **Settings** (`console-settings.png`). Every tunable, grouped. ⚡ live keys apply at once, the rest at the next start; each change waits for a code sent to Telegram, and **Restart the agent** applies the waiting ones. |
| ![Who answers in Telegram](console/console-settings-chat.png) | **Who answers in Telegram** (`console-settings-chat.png`). The chat's provider, picked like any other setting and confirmed with a Telegram code: `/use`, from the console. |
| ![Settings, dark](console/console-settings-dark.png) | **Settings, dark** (`console-settings-dark.png`). |
| ![Health](console/console-health.png) | **Health** (`console-health.png`). Setup first — each optional part on or off and the secret that turns it on, never its value — then the process, host, database, settings sync, jobs and power, refreshed every second. |
| ![Session](console/console-session.png) | **Session** (`console-session.png`). The broker sign-in as last recorded: whether it declared read-only, its estimated end and reminder, and the read-only sign-in of `/login`, behind a Telegram code. A sign-in that is not read-only shows ⚠️ and is reported to Telegram once. |
| ![Jobs](console/console-jobs.png) | **Jobs** (`console-jobs.png`). Every scheduled job: its schedule, last runs with their warnings, and the next run. |
| ![Activity](console/console-activity.png) | **Activity** (`console-activity.png`). Sign-ins by device, settings changes, security events, the agent's own changes, and each start and stop. The events in this capture were seeded for the demo. |
| ![Profile](console/console-profile.png) | **Profile** (`console-profile.png`). Signed-in devices and signing out of one or all, and browser notifications — alerts that arrive with the console closed. Each subscribed browser has its own options: the kinds it takes, a test, a pause (here the Mac, paused for eight hours), and removing it; a Home Screen app is listed apart from its browser. |

## Editing the mockups

The device mockups are artboards on the "Agent Delivery Surfaces" design canvas,
and each PNG here is a 2x headless-Chrome capture of one artboard at exactly the
frame size the canvas gives it:

```bash
chrome --headless --hide-scrollbars --force-device-scale-factor=2 \
  --window-size=<frame-w>,<frame-h> --screenshot=out.png "file://$PWD/<Artboard>.dc.html"
```

Rules:

- The artboard root sizes `border-box`, with an explicit width and height equal to
  both the canvas frame and the capture window. A content-box root grows past the
  frame by its own padding and the capture cuts it off on the right.
- An alert state added to one surface goes to every surface that shows alerts —
  the Telegram list, the macOS banners and the Watch. They tell one story.
- Every word comes from a parity baseline or the real formatter
  (`tests/baselines/alerts`, `AlertTextService`, the earnings cards as
  `EarningsTextParityTest` pins them), and numbers come from `tests/fixtures`
  where one fits. Nothing on a mockup is free-hand copy.
- No fake device chrome: no painted status bar or keyboard. The real ones render
  on top of a notification, so a painted one doubles up.

## Running it yourself

`demo/run.sh`, from the repository root, starts the console on the simulated account in one command;
the [quick start](../README.md#quick-start) says what to open.

## Reproducing the pictures

Build, start a local MongoDB, and run the server on the simulated account:

```bash
./mvnw package -DskipTests      # needs frontend/ built into the jar, as bin/deploy.sh does
docker run -d --rm -p 127.0.0.1:27017:27017 --name agent-dev-mongo mongo:7.0.28
java -jar target/agent-server-0.0.1-SNAPSHOT.jar --spring.profiles.active=dev \
  --agent.broker.fixtures=demo/fixtures --agent.monitor.enabled=false --agent.chat.enabled=false \
  --agent.research.portfolio.enabled=false --agent.research.market.enabled=false \
  --agent.market-hours.days=MONDAY,TUESDAY,WEDNESDAY,THURSDAY,FRIDAY,SATURDAY,SUNDAY \
  --TELEGRAM_BOT_TOKEN= --TELEGRAM_CHAT_ID= --CONSOLE_EMAIL=demo@example.com \
  --agent.security.token=any-32-character-demo-token-here-x --server.port=8899
```

**Blank the Telegram credentials.** The `dev` profile imports `secret/dev.yaml`, which holds the
real bot token, and Telegram allows one poller per token: a demo run that keeps it silences
production's chat until it stops.

The fixture guard renames the database to `agent-scalable-fixtures`, so a demo run cannot touch
live state, and with fixtures set no `sc` process is ever created.

Then, through any MCP client on port 8899:

1. `ingest_refresh` with `dataset` `SNAPSHOT`, then `portfolio_backfill_prices`, `portfolio_backfill_cash`,
   `portfolio_backfill_income` and `portfolio_backfill_account_value`. Without them Transactions is
   empty and the projection has no contribution and no history.
2. `report_market` and `report_portfolio` with their research, dated today. The research is written
   by hand from public sources, since the scheduled runs are off.

The Telegram chat row in Settings shows only with the chat on. For the pictures, start the server
again with a made-up token and a proxy nothing listens on, so no message can leave the machine:
`--agent.chat.enabled=true --TELEGRAM_BOT_TOKEN=0:demo --TELEGRAM_CHAT_ID=1`, and
`-Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=9` before `-jar`.

And take every picture in one go, from the console on port 7180:

```bash
demo/tools/shoot.sh /tmp/shots 2026-12-22   # every picture; the day the briefs were stored, else today
python3 demo/tools/make_console_gif.py demo/console demo/assets/logo.jpg demo/console.gif
python3 demo/tools/make_gif.py . demo/console demo/showcase.gif
```

`shoot.sh` seeds what a fixture run cannot make (`seed.js`: a broker sign-in on record, two
subscribed browsers, a day of activity, the prices between two closes) and a remembered console sign-in, straight into the
fixtures database. `capture.sh` and `cdp.mjs` drive headless Chrome through all pages in one browser
session, because a second one would present the replaced token and sign every device out.
`compose.py` lays each desktop and phone pair side by side.

**The "Report Browser" canvas comes first, then this folder.** The canvas is where the screens are
browsed and shared, and it holds the same captures: a phone's first screen at 390×844, a desktop
page at 1280 wide, and dark at 1280×900. Upload the captures as assets, point each artboard's
`<img>` at its new upload, set its frame to the capture's size, and add an artboard in each row for
a report that is new.

Two gaps in the pictures are honest, not faults. The P&L's **Tax withheld** is empty, because a
fixture run keeps no trade cache and so never stores the tax each sale's detail record states. The
day change is zero, as is each price change in the brief, because the simulated account has a single reading for the day.

The account runs to 21 December 2026 (`END` in `generate.py`; seeded, so the same account comes out
every time). The Reports, menu, Portfolio overview and brief
pictures were taken on 25.12.2026, the rest on 23.12.2026, all with the briefs of 22.12.2026. Those briefs were
stored before news carried a mark, so theirs were added by hand.
